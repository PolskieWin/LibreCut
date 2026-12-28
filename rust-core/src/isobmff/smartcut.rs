//! Frame-accurate Smart Cut planner and live lossless eligibility analyzer.

use std::collections::HashMap;

use serde::{Deserialize, Serialize};

use crate::timeline::model::{Clip, EffectType, MaskShape, Project, TrackKind, TransitionType, VoiceFx};

use super::index::{can_lossless_concat, MediaFileIndex};

/// Tolerance around keyframe timestamps when deciding if a cut point is keyframe-aligned.
pub const KEYFRAME_ALIGN_TOLERANCE_US: i64 = 40_000;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ExportStrategy {
    PureLossless,
    SmartCut,
    FullGpuRender,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum SmartCutSegment {
    StreamCopy {
        source_path: String,
        in_us: i64,
        out_us: i64,
        sample_start: usize,
        sample_end: usize,
    },
    ReencodeEdgeGop {
        source_path: String,
        keyframe_us: i64,
        trim_in_us: i64,
        trim_out_us: i64,
    },
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CutPlan {
    pub strategy: ExportStrategy,
    pub segments: Vec<SmartCutSegment>,
    /// Fraction of total timeline duration that will be stream-copied verbatim (0.0..=1.0).
    pub lossless_copy_ratio: f32,
    pub total_duration_us: i64,
    pub reencode_reasons: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LosslessReport {
    pub strategy: ExportStrategy,
    pub lossless_copy_ratio: f32,
    pub eligible_clip_ids: Vec<String>,
    pub summary: String,
    pub reasons: Vec<String>,
}

fn clip_requires_gpu_render(clip: &Clip) -> Vec<String> {
    let mut reasons = Vec::new();
    if !clip.color_grading.is_neutral() {
        reasons.push("Color grading or LUT active".to_string());
    }
    if clip.effect.effect_type != EffectType::None && clip.effect.intensity > 0.001 {
        reasons.push(format!("Video effect active: {:?}", clip.effect.effect_type));
    }
    if clip.mask.shape != MaskShape::None {
        reasons.push("Mask active".to_string());
    }
    if clip.chroma_key.enabled {
        reasons.push("Chroma key active".to_string());
    }
    if !clip.transform.is_identity() {
        reasons.push("Transform or crop active".to_string());
    }
    if (clip.speed.constant_rate - 1.0).abs() > 0.001 || clip.speed.curve_preset != "normal" {
        reasons.push("Speed change active".to_string());
    }
    if clip.reversed {
        reasons.push("Reversed clip active".to_string());
    }
    if clip.is_freeze_frame {
        reasons.push("Freeze frame active".to_string());
    }
    if clip.ai_cutout_enabled {
        reasons.push("AI cutout active".to_string());
    }
    if clip.animation.is_active() {
        reasons.push("Clip animation active".to_string());
    }
    let a = &clip.audio;
    if a.muted
        || (a.volume - 1.0).abs() > 0.01
        || a.fade_in_us > 0
        || a.fade_out_us > 0
        || a.eq_low_db.abs() > 0.05
        || a.eq_mid_db.abs() > 0.05
        || a.eq_high_db.abs() > 0.05
        || a.voice_fx != VoiceFx::None
        || a.noise_reduce > 0.01
        || a.normalize_lufs
    {
        reasons.push("Audio edit active".to_string());
    }
    if clip.transition_in.transition_type != TransitionType::None
        && clip.transition_in.duration_us > 0
    {
        reasons.push("Transition active".to_string());
    }
    if !clip.keyframes.is_empty() {
        reasons.push("Keyframes active".to_string());
    }
    reasons
}

/// Computes the fastest lossless-preserving export plan for `project`.
pub fn plan_smart_cut(project: &Project, media_indices: &HashMap<String, MediaFileIndex>) -> CutPlan {
    let mut reasons: Vec<String> = Vec::new();
    let main_clips: Vec<&Clip> = project
        .tracks
        .iter()
        .filter(|t| t.kind == TrackKind::MainVideo && !t.muted)
        .flat_map(|t| t.clips.iter())
        .collect();

    if main_clips.is_empty() {
        return CutPlan {
            strategy: ExportStrategy::FullGpuRender,
            segments: Vec::new(),
            lossless_copy_ratio: 0.0,
            total_duration_us: 0,
            reencode_reasons: vec!["No clips on main video track".to_string()],
        };
    }

    // Check global non-video overlay tracks.
    for track in &project.tracks {
        if track.muted || track.clips.is_empty() {
            continue;
        }
        match track.kind {
            TrackKind::Overlay => reasons.push("Overlay/PiP track active".to_string()),
            TrackKind::Text => reasons.push("Text/caption track active".to_string()),
            TrackKind::Sticker => reasons.push("Sticker track active".to_string()),
            TrackKind::Audio => reasons.push("Extra audio track active".to_string()),
            TrackKind::MainVideo => {}
        }
    }

    // Check individual main-track clips.
    let mut used_indices = Vec::new();
    for clip in &main_clips {
        for r in clip_requires_gpu_render(clip) {
            if !reasons.contains(&r) {
                reasons.push(r);
            }
        }
        match media_indices.get(&clip.source_path) {
            Some(idx) => used_indices.push(idx.clone()),
            None => reasons.push(format!("Media index unavailable for {}", clip.source_name)),
        }
    }

    let total_duration_us: i64 = main_clips.iter().map(|c| c.duration_us()).sum();
    if reasons.is_empty() && used_indices.len() > 1 {
        if let Err(err) = can_lossless_concat(&used_indices) {
            reasons.push(err);
        }
    }

    if !reasons.is_empty() {
        return CutPlan {
            strategy: ExportStrategy::FullGpuRender,
            segments: Vec::new(),
            lossless_copy_ratio: 0.0,
            total_duration_us,
            reencode_reasons: reasons,
        };
    }

    let mut segments = Vec::new();
    let mut copy_us = 0i64;
    let mut has_reencode_edge = false;

    for clip in &main_clips {
        let idx = &media_indices[&clip.source_path];
        let Some(v) = idx.primary_video() else {
            return CutPlan {
                strategy: ExportStrategy::FullGpuRender,
                segments: Vec::new(),
                lossless_copy_ratio: 0.0,
                total_duration_us,
                reencode_reasons: vec![format!("No video track in {}", clip.source_name)],
            };
        };

        let in_us = clip.source_in_us.max(0);
        let out_us = clip.source_out_us.min(v.duration_us);
        if out_us <= in_us {
            continue;
        }

        let in_aligned = v.is_near_keyframe(in_us, KEYFRAME_ALIGN_TOLERANCE_US);
        let out_aligned = v.is_near_keyframe(out_us, KEYFRAME_ALIGN_TOLERANCE_US);

        if in_aligned && out_aligned {
            let (s_start, s_end) = v.sample_range_for_time(in_us, out_us, true);
            segments.push(SmartCutSegment::StreamCopy {
                source_path: clip.source_path.clone(),
                in_us,
                out_us,
                sample_start: s_start,
                sample_end: s_end,
            });
            copy_us += out_us - in_us;
            continue;
        }

        // Split mid-GOP cuts into edge re-encode segments + interior keyframe stream-copy.
        let inner_start_kf = if in_aligned {
            v.nearest_keyframe(in_us).unwrap_or(0)
        } else {
            v.ceil_keyframe(in_us).unwrap_or(v.samples.len())
        };
        let inner_end_kf = if out_aligned {
            v.nearest_keyframe(out_us).unwrap_or(v.samples.len())
        } else {
            v.floor_keyframe(out_us).unwrap_or(0)
        };

        if inner_start_kf >= inner_end_kf || inner_start_kf >= v.samples.len() {
            // Cut lies completely inside one or two adjacent GOPs.
            let kf_before = v.floor_keyframe(in_us).unwrap_or(0);
            has_reencode_edge = true;
            segments.push(SmartCutSegment::ReencodeEdgeGop {
                source_path: clip.source_path.clone(),
                keyframe_us: v.samples[kf_before].pts_us,
                trim_in_us: in_us,
                trim_out_us: out_us,
            });
        } else {
            let inner_start_us = v.samples[inner_start_kf].pts_us;
            let inner_end_us = if inner_end_kf < v.samples.len() {
                v.samples[inner_end_kf].pts_us
            } else {
                v.duration_us
            };

            if !in_aligned && inner_start_us > in_us {
                let kf_before = v.floor_keyframe(in_us).unwrap_or(0);
                has_reencode_edge = true;
                segments.push(SmartCutSegment::ReencodeEdgeGop {
                    source_path: clip.source_path.clone(),
                    keyframe_us: v.samples[kf_before].pts_us,
                    trim_in_us: in_us,
                    trim_out_us: inner_start_us,
                });
            }

            if inner_end_us > inner_start_us {
                segments.push(SmartCutSegment::StreamCopy {
                    source_path: clip.source_path.clone(),
                    in_us: inner_start_us,
                    out_us: inner_end_us,
                    sample_start: inner_start_kf,
                    sample_end: inner_end_kf,
                });
                copy_us += inner_end_us - inner_start_us;
            }

            if !out_aligned && out_us > inner_end_us {
                has_reencode_edge = true;
                segments.push(SmartCutSegment::ReencodeEdgeGop {
                    source_path: clip.source_path.clone(),
                    keyframe_us: inner_end_us,
                    trim_in_us: inner_end_us,
                    trim_out_us: out_us,
                });
            }
        }
    }

    let ratio = if total_duration_us > 0 {
        (copy_us as f32 / total_duration_us as f32).clamp(0.0, 1.0)
    } else {
        0.0
    };

    CutPlan {
        strategy: if has_reencode_edge {
            ExportStrategy::SmartCut
        } else {
            ExportStrategy::PureLossless
        },
        segments,
        lossless_copy_ratio: ratio,
        total_duration_us,
        reencode_reasons: Vec::new(),
    }
}

/// Builds a concise eligibility report for Studio badges & timeline rails.
pub fn analyze_lossless_report(
    project: &Project,
    media_indices: &HashMap<String, MediaFileIndex>,
) -> LosslessReport {
    let plan = plan_smart_cut(project, media_indices);
    let eligible_clip_ids: Vec<String> = project
        .tracks
        .iter()
        .filter(|t| t.kind == TrackKind::MainVideo)
        .flat_map(|t| t.clips.iter())
        .filter(|c| clip_requires_gpu_render(c).is_empty())
        .map(|c| c.id.clone())
        .collect();

    let summary = match plan.strategy {
        ExportStrategy::PureLossless => "Lossless stream copy".to_string(),
        ExportStrategy::SmartCut => format!("Smart Cut {}% lossless", (plan.lossless_copy_ratio * 100.0).round() as i32),
        ExportStrategy::FullGpuRender => "GPU render".to_string(),
    };

    LosslessReport {
        strategy: plan.strategy,
        lossless_copy_ratio: plan.lossless_copy_ratio,
        eligible_clip_ids,
        summary,
        reasons: plan.reencode_reasons,
    }
}
