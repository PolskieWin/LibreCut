//! Unlimited Undo/Redo editing session over a non-destructive LibreCut project.

use std::sync::atomic::{AtomicU64, Ordering};

use super::model::{
    AspectRatio, AudioConfig, CanvasBackground, ChromaKeyConfig, Clip, ColorGrading, EasingCurve,
    Keyframe, KeyframeProperty, MaskConfig, Project, SpeedConfig, StickerConfig, TextConfig,
    TrackKind, Transform, Transition, VideoEffect,
};
use super::speed::timeline_to_source_offset_us;

static ID_COUNTER: AtomicU64 = AtomicU64::new(1);

pub fn next_id(prefix: &str) -> String {
    let n = ID_COUNTER.fetch_add(1, Ordering::Relaxed);
    format!("{}_{}", prefix, n)
}

#[derive(Debug, Clone)]
pub struct EditorSession {
    pub project: Project,
    undo_stack: Vec<Project>,
    redo_stack: Vec<Project>,
    max_history: usize,
}

impl EditorSession {
    pub fn new(project: Project) -> Self {
        Self {
            project,
            undo_stack: Vec::new(),
            redo_stack: Vec::new(),
            max_history: 200,
        }
    }

    pub fn can_undo(&self) -> bool {
        !self.undo_stack.is_empty()
    }

    pub fn can_redo(&self) -> bool {
        !self.redo_stack.is_empty()
    }

    pub fn undo_count(&self) -> usize {
        self.undo_stack.len()
    }

    pub fn redo_count(&self) -> usize {
        self.redo_stack.len()
    }

    fn snapshot(&mut self, now_ms: i64) {
        if self.undo_stack.len() >= self.max_history {
            self.undo_stack.remove(0);
        }
        self.undo_stack.push(self.project.clone());
        self.redo_stack.clear();
        self.project.updated_at_ms = now_ms;
    }

    pub fn undo(&mut self) -> bool {
        let Some(prev) = self.undo_stack.pop() else {
            return false;
        };
        let curr = std::mem::replace(&mut self.project, prev);
        self.redo_stack.push(curr);
        true
    }

    pub fn redo(&mut self) -> bool {
        let Some(next) = self.redo_stack.pop() else {
            return false;
        };
        let curr = std::mem::replace(&mut self.project, next);
        self.undo_stack.push(curr);
        true
    }

    pub fn set_aspect_ratio(&mut self, ratio: AspectRatio, now_ms: i64) {
        self.snapshot(now_ms);
        self.project.aspect_ratio = ratio;
    }

    pub fn set_background(&mut self, bg: CanvasBackground, now_ms: i64) {
        self.snapshot(now_ms);
        self.project.background = bg;
    }

    pub fn set_fps(&mut self, fps: u32, now_ms: i64) {
        self.snapshot(now_ms);
        self.project.fps = fps.clamp(15, 120);
    }

    pub fn add_media_clip(
        &mut self,
        track_kind: TrackKind,
        source_uri: String,
        source_path: String,
        source_name: String,
        duration_us: i64,
        start_us: i64,
        now_ms: i64,
    ) -> Result<String, String> {
        let dur = duration_us.max(100_000);
        self.snapshot(now_ms);
        let id = next_id("clip");
        let clip = Clip {
            id: id.clone(),
            source_uri,
            source_path,
            source_name,
            timeline_start_us: start_us.max(0),
            source_in_us: 0,
            source_out_us: dur,
            source_duration_us: dur,
            source_width: 1080,
            source_height: 1920,
            rotation_deg: 0,
            reversed: false,
            is_freeze_frame: false,
            ai_cutout_enabled: false,
            animation: Default::default(),
            transform: Transform::default(),
            color_grading: ColorGrading::default(),
            effect: VideoEffect::default(),
            transition_in: Transition::default(),
            mask: MaskConfig::default(),
            chroma_key: ChromaKeyConfig::default(),
            speed: SpeedConfig::default(),
            audio: AudioConfig::default(),
            text: None,
            sticker: None,
            keyframes: Vec::new(),
        };

        let track = self
            .project
            .tracks
            .iter_mut()
            .find(|t| t.kind == track_kind)
            .ok_or_else(|| "Track not found".to_string())?;
        if track.locked {
            return Err("Track is locked".to_string());
        }
        track.clips.push(clip);
        if track_kind == TrackKind::MainVideo {
            self.project.repack_main_track();
        }
        Ok(id)
    }

    pub fn add_text_clip(&mut self, text: TextConfig, start_us: i64, duration_us: i64, now_ms: i64) -> Result<String, String> {
        self.snapshot(now_ms);
        let id = next_id("txt");
        let dur = duration_us.max(200_000);
        let clip = Clip {
            id: id.clone(),
            source_uri: String::new(),
            source_path: String::new(),
            source_name: text.text.chars().take(24).collect(),
            timeline_start_us: start_us.max(0),
            source_in_us: 0,
            source_out_us: dur,
            source_duration_us: dur,
            source_width: 1080,
            source_height: 1920,
            rotation_deg: 0,
            reversed: false,
            is_freeze_frame: false,
            ai_cutout_enabled: false,
            animation: Default::default(),
            transform: Transform::default(),
            color_grading: ColorGrading::default(),
            effect: VideoEffect::default(),
            transition_in: Transition::default(),
            mask: MaskConfig::default(),
            chroma_key: ChromaKeyConfig::default(),
            speed: SpeedConfig::default(),
            audio: AudioConfig::default(),
            text: Some(text),
            sticker: None,
            keyframes: Vec::new(),
        };
        let track = self
            .project
            .tracks
            .iter_mut()
            .find(|t| t.kind == TrackKind::Text)
            .ok_or_else(|| "Text track not found".to_string())?;
        track.clips.push(clip);
        Ok(id)
    }

    pub fn add_sticker_clip(&mut self, sticker: StickerConfig, start_us: i64, duration_us: i64, now_ms: i64) -> Result<String, String> {
        self.snapshot(now_ms);
        let id = next_id("stk");
        let dur = duration_us.max(200_000);
        let clip = Clip {
            id: id.clone(),
            source_uri: String::new(),
            source_path: String::new(),
            source_name: sticker.label.clone(),
            timeline_start_us: start_us.max(0),
            source_in_us: 0,
            source_out_us: dur,
            source_duration_us: dur,
            source_width: 1080,
            source_height: 1920,
            rotation_deg: 0,
            reversed: false,
            is_freeze_frame: false,
            ai_cutout_enabled: false,
            animation: Default::default(),
            transform: Transform::default(),
            color_grading: ColorGrading::default(),
            effect: VideoEffect::default(),
            transition_in: Transition::default(),
            mask: MaskConfig::default(),
            chroma_key: ChromaKeyConfig::default(),
            speed: SpeedConfig::default(),
            audio: AudioConfig::default(),
            text: None,
            sticker: Some(sticker),
            keyframes: Vec::new(),
        };
        let track = self
            .project
            .tracks
            .iter_mut()
            .find(|t| t.kind == TrackKind::Sticker)
            .ok_or_else(|| "Sticker track not found".to_string())?;
        track.clips.push(clip);
        Ok(id)
    }

    /// Splits the clip at `playhead_us` into two consecutive clips preserving timing & keyframes.
    pub fn split_clip(&mut self, clip_id: &str, playhead_us: i64, now_ms: i64) -> Result<String, String> {
        let Some((track_idx, clip_idx)) = self.find_indices(clip_id) else {
            return Err("Clip not found".to_string());
        };
        let orig = self.project.tracks[track_idx].clips[clip_idx].clone();
        let start = orig.timeline_start_us;
        let end = orig.timeline_end_us();
        if playhead_us <= start + 50_000 || playhead_us >= end - 50_000 {
            return Err("Playhead is too close to clip edge".to_string());
        }

        self.snapshot(now_ms);
        let local_tl = playhead_us - start;
        let split_src_off = timeline_to_source_offset_us(orig.raw_source_span_us(), &orig.speed, local_tl);
        let split_src_us = orig.source_in_us + split_src_off;

        let mut left = orig.clone();
        left.source_out_us = split_src_us;
        left.keyframes.retain(|k| k.time_us <= local_tl);

        let right_id = next_id("clip");
        let mut right = orig;
        right.id = right_id.clone();
        right.source_in_us = split_src_us;
        right.timeline_start_us = playhead_us;
        right.transition_in = Transition::default();
        right.keyframes = right
            .keyframes
            .into_iter()
            .filter_map(|mut k| {
                if k.time_us >= local_tl {
                    k.time_us -= local_tl;
                    Some(k)
                } else {
                    None
                }
            })
            .collect();

        let track = &mut self.project.tracks[track_idx];
        track.clips[clip_idx] = left;
        track.clips.insert(clip_idx + 1, right);
        if track.kind == TrackKind::MainVideo {
            self.project.repack_main_track();
        }
        Ok(right_id)
    }

    pub fn trim_clip(&mut self, clip_id: &str, new_source_in_us: i64, new_source_out_us: i64, now_ms: i64) -> Result<(), String> {
        let Some((t_idx, c_idx)) = self.find_indices(clip_id) else {
            return Err("Clip not found".to_string());
        };
        let src_dur = self.project.tracks[t_idx].clips[c_idx].source_duration_us;
        let in_us = new_source_in_us.clamp(0, src_dur.saturating_sub(100_000));
        let out_us = new_source_out_us.clamp(in_us + 100_000, src_dur);
        self.snapshot(now_ms);
        let clip = &mut self.project.tracks[t_idx].clips[c_idx];
        clip.source_in_us = in_us;
        clip.source_out_us = out_us;
        if self.project.tracks[t_idx].kind == TrackKind::MainVideo {
            self.project.repack_main_track();
        }
        Ok(())
    }

    pub fn delete_clip(&mut self, clip_id: &str, now_ms: i64) -> Result<(), String> {
        let Some((t_idx, c_idx)) = self.find_indices(clip_id) else {
            return Err("Clip not found".to_string());
        };
        self.snapshot(now_ms);
        self.project.tracks[t_idx].clips.remove(c_idx);
        if self.project.tracks[t_idx].kind == TrackKind::MainVideo {
            self.project.repack_main_track();
        }
        Ok(())
    }

    pub fn duplicate_clip(&mut self, clip_id: &str, now_ms: i64) -> Result<String, String> {
        let Some((t_idx, c_idx)) = self.find_indices(clip_id) else {
            return Err("Clip not found".to_string());
        };
        self.snapshot(now_ms);
        let mut copy = self.project.tracks[t_idx].clips[c_idx].clone();
        let new_id = next_id("clip");
        copy.id = new_id.clone();
        copy.timeline_start_us = copy.timeline_end_us();
        self.project.tracks[t_idx].clips.insert(c_idx + 1, copy);
        if self.project.tracks[t_idx].kind == TrackKind::MainVideo {
            self.project.repack_main_track();
        }
        Ok(new_id)
    }

    pub fn move_main_clip(&mut self, clip_id: &str, delta: isize, now_ms: i64) -> Result<(), String> {
        let Some(main_idx) = self.project.tracks.iter().position(|t| t.kind == TrackKind::MainVideo) else {
            return Err("Main track missing".to_string());
        };
        let len = self.project.tracks[main_idx].clips.len() as isize;
        let Some(pos) = self.project.tracks[main_idx].clips.iter().position(|c| c.id == clip_id) else {
            return Err("Clip not on main track".to_string());
        };
        let target = (pos as isize + delta).clamp(0, len - 1) as usize;
        if target == pos {
            return Ok(());
        }
        self.snapshot(now_ms);
        let clip = self.project.tracks[main_idx].clips.remove(pos);
        self.project.tracks[main_idx].clips.insert(target, clip);
        self.project.repack_main_track();
        Ok(())
    }

    pub fn toggle_reverse(&mut self, clip_id: &str, now_ms: i64) -> Result<bool, String> {
        let Some((t_idx, c_idx)) = self.find_indices(clip_id) else {
            return Err("Clip not found".to_string());
        };
        self.snapshot(now_ms);
        let c = &mut self.project.tracks[t_idx].clips[c_idx];
        c.reversed = !c.reversed;
        Ok(c.reversed)
    }

    pub fn insert_freeze_frame(&mut self, clip_id: &str, playhead_us: i64, freeze_duration_us: i64, now_ms: i64) -> Result<String, String> {
        let Some((t_idx, c_idx)) = self.find_indices(clip_id) else {
            return Err("Clip not found".to_string());
        };
        let orig = self.project.tracks[t_idx].clips[c_idx].clone();
        if playhead_us < orig.timeline_start_us || playhead_us > orig.timeline_end_us() {
            return Err("Playhead outside clip".to_string());
        }
        self.snapshot(now_ms);
        let local = playhead_us - orig.timeline_start_us;
        let src_pt = orig.source_in_us + timeline_to_source_offset_us(orig.raw_source_span_us(), &orig.speed, local);
        let mut freeze = orig;
        let id = next_id("frz");
        freeze.id = id.clone();
        freeze.source_in_us = src_pt;
        freeze.source_out_us = src_pt + freeze_duration_us.max(500_000);
        freeze.source_duration_us = freeze.source_duration_us.max(freeze.source_out_us);
        freeze.is_freeze_frame = true;
        freeze.audio.muted = true;
        freeze.transition_in = Transition::default();
        self.project.tracks[t_idx].clips.insert(c_idx + 1, freeze);
        if self.project.tracks[t_idx].kind == TrackKind::MainVideo {
            self.project.repack_main_track();
        }
        Ok(id)
    }

    pub fn extract_audio(&mut self, clip_id: &str, now_ms: i64) -> Result<String, String> {
        let Some((t_idx, c_idx)) = self.find_indices(clip_id) else {
            return Err("Clip not found".to_string());
        };
        let orig = self.project.tracks[t_idx].clips[c_idx].clone();
        if orig.source_path.is_empty() {
            return Err("Clip has no media source".to_string());
        }
        self.snapshot(now_ms);
        self.project.tracks[t_idx].clips[c_idx].audio.muted = true;
        let id = next_id("aud");
        let mut audio_clip = orig;
        audio_clip.id = id.clone();
        audio_clip.audio.muted = false;
        audio_clip.text = None;
        audio_clip.sticker = None;
        let audio_track = self
            .project
            .tracks
            .iter_mut()
            .find(|t| t.kind == TrackKind::Audio)
            .ok_or_else(|| "Audio track missing".to_string())?;
        audio_track.clips.push(audio_clip);
        Ok(id)
    }

    pub fn update_transform(&mut self, clip_id: &str, t: Transform, now_ms: i64) -> Result<(), String> {
        self.mutate_clip(clip_id, now_ms, |c| c.transform = t)
    }

    pub fn update_color_grading(&mut self, clip_id: &str, g: ColorGrading, now_ms: i64) -> Result<(), String> {
        self.mutate_clip(clip_id, now_ms, |c| c.color_grading = g)
    }

    pub fn update_effect(&mut self, clip_id: &str, e: VideoEffect, now_ms: i64) -> Result<(), String> {
        self.mutate_clip(clip_id, now_ms, |c| c.effect = e)
    }

    pub fn update_transition(&mut self, clip_id: &str, tr: Transition, now_ms: i64) -> Result<(), String> {
        self.mutate_clip(clip_id, now_ms, |c| c.transition_in = tr)
    }

    pub fn update_mask(&mut self, clip_id: &str, m: MaskConfig, now_ms: i64) -> Result<(), String> {
        self.mutate_clip(clip_id, now_ms, |c| c.mask = m)
    }

    pub fn update_chroma_key(&mut self, clip_id: &str, ck: ChromaKeyConfig, now_ms: i64) -> Result<(), String> {
        self.mutate_clip(clip_id, now_ms, |c| c.chroma_key = ck)
    }

    pub fn update_speed(&mut self, clip_id: &str, sp: SpeedConfig, now_ms: i64) -> Result<(), String> {
        let Some((t_idx, c_idx)) = self.find_indices(clip_id) else {
            return Err("Clip not found".to_string());
        };
        self.snapshot(now_ms);
        self.project.tracks[t_idx].clips[c_idx].speed = sp;
        if self.project.tracks[t_idx].kind == TrackKind::MainVideo {
            self.project.repack_main_track();
        }
        Ok(())
    }

    pub fn update_audio(&mut self, clip_id: &str, a: AudioConfig, now_ms: i64) -> Result<(), String> {
        self.mutate_clip(clip_id, now_ms, |c| c.audio = a)
    }

    pub fn update_text(&mut self, clip_id: &str, txt: TextConfig, now_ms: i64) -> Result<(), String> {
        self.mutate_clip(clip_id, now_ms, |c| {
            c.source_name = txt.text.chars().take(24).collect();
            c.text = Some(txt);
        })
    }

    pub fn upsert_keyframe(
        &mut self,
        clip_id: &str,
        property: KeyframeProperty,
        time_us: i64,
        value: f32,
        easing: EasingCurve,
        now_ms: i64,
    ) -> Result<String, String> {
        let Some((t_idx, c_idx)) = self.find_indices(clip_id) else {
            return Err("Clip not found".to_string());
        };
        self.snapshot(now_ms);
        let clip = &mut self.project.tracks[t_idx].clips[c_idx];
        let clamped_t = time_us.clamp(0, clip.duration_us());
        if let Some(existing) = clip
            .keyframes
            .iter_mut()
            .find(|k| k.property == property && (k.time_us - clamped_t).abs() <= 20_000)
        {
            existing.value = value;
            existing.easing = easing;
            return Ok(existing.id.clone());
        }
        let id = next_id("kf");
        clip.keyframes.push(Keyframe {
            id: id.clone(),
            property,
            time_us: clamped_t,
            value,
            easing,
        });
        clip.keyframes.sort_by_key(|k| k.time_us);
        Ok(id)
    }

    pub fn remove_keyframe(&mut self, clip_id: &str, keyframe_id: &str, now_ms: i64) -> Result<(), String> {
        self.mutate_clip(clip_id, now_ms, |c| {
            c.keyframes.retain(|k| k.id != keyframe_id);
        })
    }

    fn mutate_clip<F>(&mut self, clip_id: &str, now_ms: i64, f: F) -> Result<(), String>
    where
        F: FnOnce(&mut Clip),
    {
        let Some((t_idx, c_idx)) = self.find_indices(clip_id) else {
            return Err("Clip not found".to_string());
        };
        self.snapshot(now_ms);
        f(&mut self.project.tracks[t_idx].clips[c_idx]);
        Ok(())
    }

    fn find_indices(&self, clip_id: &str) -> Option<(usize, usize)> {
        for (ti, t) in self.project.tracks.iter().enumerate() {
            if let Some(ci) = t.clips.iter().position(|c| c.id == clip_id) {
                return Some((ti, ci));
            }
        }
        None
    }
}
