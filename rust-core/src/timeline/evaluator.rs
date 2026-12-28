//! Sub-millisecond scene evaluator for timeline timestamp `t_us`.

use serde::{Deserialize, Serialize};

use super::keyframes::evaluate_property;
use super::model::{
    ChromaKeyConfig, ColorGrading, KeyframeProperty, MaskConfig, Project, StickerConfig,
    TextConfig, TrackKind, Transform, TransitionType, VideoEffect,
};
use super::speed::timeline_to_source_offset_us;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct EvaluatedLayer {
    pub clip_id: String,
    pub track_kind: TrackKind,
    pub source_path: String,
    pub source_time_us: i64,
    pub clip_local_time_us: i64,
    pub is_freeze_frame: bool,
    pub transform: Transform,
    pub color_grading: ColorGrading,
    pub effect: VideoEffect,
    pub mask: MaskConfig,
    pub chroma_key: ChromaKeyConfig,
    pub text: Option<TextConfig>,
    pub sticker: Option<StickerConfig>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct EvaluatedTransition {
    pub transition_type: TransitionType,
    pub progress: f32,
    pub from_clip_id: String,
    pub from_source_path: String,
    pub from_source_time_us: i64,
    pub to_clip_id: String,
    pub to_source_path: String,
    pub to_source_time_us: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct EvaluatedAudioLayer {
    pub clip_id: String,
    pub source_path: String,
    pub source_time_us: i64,
    pub gain: f32,
    pub eq_low_db: f32,
    pub eq_mid_db: f32,
    pub eq_high_db: f32,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RenderScene {
    pub timestamp_us: i64,
    pub video_layers: Vec<EvaluatedLayer>,
    pub active_transition: Option<EvaluatedTransition>,
    pub overlay_layers: Vec<EvaluatedLayer>,
    pub audio_layers: Vec<EvaluatedAudioLayer>,
}

pub fn evaluate_scene(project: &Project, timestamp_us: i64) -> RenderScene {
    let mut video_layers = Vec::new();
    let mut active_transition = None;
    let mut overlay_layers = Vec::new();
    let mut audio_layers = Vec::new();

    for track in &project.tracks {
        if track.muted {
            continue;
        }
        for (i, clip) in track.clips.iter().enumerate() {
            let start = clip.timeline_start_us;
            let end = clip.timeline_end_us();
            if timestamp_us < start || timestamp_us >= end {
                continue;
            }
            let local_us = timestamp_us - start;
            let src_off = if clip.is_freeze_frame {
                0
            } else {
                timeline_to_source_offset_us(clip.raw_source_span_us(), &clip.speed, local_us)
            };
            let source_time_us = if clip.reversed && !clip.is_freeze_frame {
                (clip.source_out_us - src_off).clamp(clip.source_in_us, clip.source_out_us)
            } else {
                (clip.source_in_us + src_off).clamp(clip.source_in_us, clip.source_out_us)
            };

            let mut tr = clip.transform.clone();
            tr.x = evaluate_property(&clip.keyframes, KeyframeProperty::X, local_us, tr.x);
            tr.y = evaluate_property(&clip.keyframes, KeyframeProperty::Y, local_us, tr.y);
            tr.scale = evaluate_property(&clip.keyframes, KeyframeProperty::Scale, local_us, tr.scale);
            tr.rotation_deg = evaluate_property(&clip.keyframes, KeyframeProperty::Rotation, local_us, tr.rotation_deg);
            tr.opacity = evaluate_property(&clip.keyframes, KeyframeProperty::Opacity, local_us, tr.opacity);

            let mut grading = clip.color_grading.clone();
            grading.brightness = evaluate_property(&clip.keyframes, KeyframeProperty::Brightness, local_us, grading.brightness);
            grading.contrast = evaluate_property(&clip.keyframes, KeyframeProperty::Contrast, local_us, grading.contrast);
            grading.saturation = evaluate_property(&clip.keyframes, KeyframeProperty::Saturation, local_us, grading.saturation);

            match track.kind {
                TrackKind::MainVideo => {
                    if clip.transition_in.transition_type != TransitionType::None
                        && clip.transition_in.duration_us > 0
                        && local_us < clip.transition_in.duration_us
                        && i > 0
                    {
                        let prev = &track.clips[i - 1];
                        let progress = (local_us as f32 / clip.transition_in.duration_us as f32).clamp(0.0, 1.0);
                        active_transition = Some(EvaluatedTransition {
                            transition_type: clip.transition_in.transition_type,
                            progress,
                            from_clip_id: prev.id.clone(),
                            from_source_path: prev.source_path.clone(),
                            from_source_time_us: prev.source_out_us.saturating_sub(16_666),
                            to_clip_id: clip.id.clone(),
                            to_source_path: clip.source_path.clone(),
                            to_source_time_us: source_time_us,
                        });
                    }
                    video_layers.push(EvaluatedLayer {
                        clip_id: clip.id.clone(),
                        track_kind: track.kind,
                        source_path: clip.source_path.clone(),
                        source_time_us,
                        clip_local_time_us: local_us,
                        is_freeze_frame: clip.is_freeze_frame,
                        transform: tr,
                        color_grading: grading,
                        effect: clip.effect.clone(),
                        mask: clip.mask.clone(),
                        chroma_key: clip.chroma_key.clone(),
                        text: None,
                        sticker: None,
                    });
                }
                TrackKind::Overlay | TrackKind::Text | TrackKind::Sticker => {
                    overlay_layers.push(EvaluatedLayer {
                        clip_id: clip.id.clone(),
                        track_kind: track.kind,
                        source_path: clip.source_path.clone(),
                        source_time_us,
                        clip_local_time_us: local_us,
                        is_freeze_frame: clip.is_freeze_frame,
                        transform: tr,
                        color_grading: grading,
                        effect: clip.effect.clone(),
                        mask: clip.mask.clone(),
                        chroma_key: clip.chroma_key.clone(),
                        text: clip.text.clone(),
                        sticker: clip.sticker.clone(),
                    });
                }
                TrackKind::Audio => {}
            }

            if !clip.audio.muted && !clip.source_path.is_empty() && !clip.is_freeze_frame {
                let mut vol = evaluate_property(&clip.keyframes, KeyframeProperty::Volume, local_us, clip.audio.volume);
                if clip.audio.fade_in_us > 0 && local_us < clip.audio.fade_in_us {
                    let f = (local_us as f32 / clip.audio.fade_in_us as f32).clamp(0.0, 1.0);
                    vol *= f;
                }
                let remaining = end - timestamp_us;
                if clip.audio.fade_out_us > 0 && remaining < clip.audio.fade_out_us {
                    let f = (remaining as f32 / clip.audio.fade_out_us as f32).clamp(0.0, 1.0);
                    vol *= f;
                }
                audio_layers.push(EvaluatedAudioLayer {
                    clip_id: clip.id.clone(),
                    source_path: clip.source_path.clone(),
                    source_time_us,
                    gain: vol.max(0.0),
                    eq_low_db: clip.audio.eq_low_db,
                    eq_mid_db: clip.audio.eq_mid_db,
                    eq_high_db: clip.audio.eq_high_db,
                });
            }
        }
    }

    RenderScene {
        timestamp_us,
        video_layers,
        active_transition,
        overlay_layers,
        audio_layers,
    }
}
