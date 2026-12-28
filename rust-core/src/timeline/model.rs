//! Non-destructive multi-track timeline data model for LibreCut.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
pub enum AspectRatio {
    #[default]
    #[serde(rename = "9:16")]
    Portrait9x16,
    #[serde(rename = "16:9")]
    Landscape16x9,
    #[serde(rename = "1:1")]
    Square1x1,
    #[serde(rename = "4:5")]
    Portrait4x5,
    #[serde(rename = "4:3")]
    Classic4x3,
    #[serde(rename = "21:9")]
    Cinema21x9,
}

impl AspectRatio {
    pub fn dimensions(&self, short_edge: u32) -> (u32, u32) {
        let round_even = |v: f32| -> u32 { (((v / 2.0).round() as u32) * 2).max(2) };
        match self {
            AspectRatio::Portrait9x16 => (round_even(short_edge as f32), round_even(short_edge as f32 * 16.0 / 9.0)),
            AspectRatio::Landscape16x9 => (round_even(short_edge as f32 * 16.0 / 9.0), round_even(short_edge as f32)),
            AspectRatio::Square1x1 => (round_even(short_edge as f32), round_even(short_edge as f32)),
            AspectRatio::Portrait4x5 => (round_even(short_edge as f32), round_even(short_edge as f32 * 5.0 / 4.0)),
            AspectRatio::Classic4x3 => (round_even(short_edge as f32 * 4.0 / 3.0), round_even(short_edge as f32)),
            AspectRatio::Cinema21x9 => (round_even(short_edge as f32 * 21.0 / 9.0), round_even(short_edge as f32)),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "mode", rename_all = "snake_case")]
pub enum CanvasBackground {
    Fit,
    Fill,
    Blur { radius: f32 },
    SolidColor { argb: u32 },
}

impl Default for CanvasBackground {
    fn default() -> Self {
        CanvasBackground::Fit
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TrackKind {
    MainVideo,
    Overlay,
    Text,
    Sticker,
    Audio,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum BlendMode {
    #[default]
    Normal,
    Screen,
    Multiply,
    Overlay,
    Darken,
    Lighten,
    Add,
}

impl BlendMode {
    pub fn index(&self) -> i32 {
        match self {
            BlendMode::Normal => 0,
            BlendMode::Screen => 1,
            BlendMode::Multiply => 2,
            BlendMode::Overlay => 3,
            BlendMode::Darken => 4,
            BlendMode::Lighten => 5,
            BlendMode::Add => 6,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Transform {
    pub x: f32,
    pub y: f32,
    pub scale: f32,
    pub rotation_deg: f32,
    pub opacity: f32,
    pub flip_h: bool,
    pub flip_v: bool,
    pub blend_mode: BlendMode,
}

impl Default for Transform {
    fn default() -> Self {
        Self {
            x: 0.0,
            y: 0.0,
            scale: 1.0,
            rotation_deg: 0.0,
            opacity: 1.0,
            flip_h: false,
            flip_v: false,
            blend_mode: BlendMode::Normal,
        }
    }
}

impl Transform {
    pub fn is_identity(&self) -> bool {
        self.x.abs() < 1e-4
            && self.y.abs() < 1e-4
            && (self.scale - 1.0).abs() < 1e-4
            && self.rotation_deg.abs() < 1e-3
            && (self.opacity - 1.0).abs() < 1e-4
            && !self.flip_h
            && !self.flip_v
            && self.blend_mode == BlendMode::Normal
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Default)]
pub struct ColorGrading {
    pub brightness: f32,
    pub contrast: f32,
    pub saturation: f32,
    pub exposure: f32,
    pub sharpen: f32,
    pub highlights: f32,
    pub shadows: f32,
    pub temperature: f32,
    pub tint: f32,
    pub vignette: f32,
    pub grain: f32,
    pub fade: f32,
    pub lut_id: Option<String>,
    pub lut_intensity: f32,
}

impl ColorGrading {
    pub fn is_neutral(&self) -> bool {
        let eps = 1e-4;
        self.brightness.abs() < eps
            && self.contrast.abs() < eps
            && self.saturation.abs() < eps
            && self.exposure.abs() < eps
            && self.sharpen.abs() < eps
            && self.highlights.abs() < eps
            && self.shadows.abs() < eps
            && self.temperature.abs() < eps
            && self.tint.abs() < eps
            && self.vignette.abs() < eps
            && self.grain.abs() < eps
            && self.fade.abs() < eps
            && (self.lut_id.as_deref().unwrap_or("none") == "none" || self.lut_intensity.abs() < eps)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum EffectType {
    #[default]
    None,
    Glitch,
    RgbSplit,
    Blur,
    VhsRetro,
    Shake,
    ZoomPulse,
    BlackWhite,
    Sepia,
    EdgeGlow,
    Halation,
}

impl EffectType {
    pub fn index(&self) -> i32 {
        match self {
            EffectType::None => 0,
            EffectType::Glitch => 1,
            EffectType::RgbSplit => 2,
            EffectType::Blur => 3,
            EffectType::VhsRetro => 4,
            EffectType::Shake => 5,
            EffectType::ZoomPulse => 6,
            EffectType::BlackWhite => 7,
            EffectType::Sepia => 8,
            EffectType::EdgeGlow => 9,
            EffectType::Halation => 10,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct VideoEffect {
    pub effect_type: EffectType,
    pub intensity: f32,
}

impl Default for VideoEffect {
    fn default() -> Self {
        Self {
            effect_type: EffectType::None,
            intensity: 0.0,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum TransitionType {
    #[default]
    None,
    Dissolve,
    FadeBlack,
    FadeWhite,
    SlideLeft,
    SlideRight,
    SlideUp,
    SlideDown,
    ZoomIn,
    ZoomOut,
    WipeLeft,
    WipeRight,
    RadialBlur,
    GlitchCut,
}

impl TransitionType {
    pub fn index(&self) -> i32 {
        match self {
            TransitionType::None => 0,
            TransitionType::Dissolve => 1,
            TransitionType::FadeBlack => 2,
            TransitionType::FadeWhite => 3,
            TransitionType::SlideLeft => 4,
            TransitionType::SlideRight => 5,
            TransitionType::SlideUp => 6,
            TransitionType::SlideDown => 7,
            TransitionType::ZoomIn => 8,
            TransitionType::ZoomOut => 9,
            TransitionType::WipeLeft => 10,
            TransitionType::WipeRight => 11,
            TransitionType::RadialBlur => 12,
            TransitionType::GlitchCut => 13,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Transition {
    pub transition_type: TransitionType,
    pub duration_us: i64,
}

impl Default for Transition {
    fn default() -> Self {
        Self {
            transition_type: TransitionType::None,
            duration_us: 0,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum MaskShape {
    #[default]
    None,
    Linear,
    Circle,
    Rectangle,
    Mirror,
}

impl MaskShape {
    pub fn index(&self) -> i32 {
        match self {
            MaskShape::None => 0,
            MaskShape::Linear => 1,
            MaskShape::Circle => 2,
            MaskShape::Rectangle => 3,
            MaskShape::Mirror => 4,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct MaskConfig {
    pub shape: MaskShape,
    pub center_x: f32,
    pub center_y: f32,
    pub size_x: f32,
    pub size_y: f32,
    pub rotation_deg: f32,
    pub feather: f32,
    pub invert: bool,
}

impl Default for MaskConfig {
    fn default() -> Self {
        Self {
            shape: MaskShape::None,
            center_x: 0.5,
            center_y: 0.5,
            size_x: 0.5,
            size_y: 0.5,
            rotation_deg: 0.0,
            feather: 0.05,
            invert: false,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ChromaKeyConfig {
    pub enabled: bool,
    pub r: f32,
    pub g: f32,
    pub b: f32,
    pub similarity: f32,
    pub smoothness: f32,
    pub spill: f32,
}

impl Default for ChromaKeyConfig {
    fn default() -> Self {
        Self {
            enabled: false,
            r: 0.0,
            g: 1.0,
            b: 0.0,
            similarity: 0.3,
            smoothness: 0.1,
            spill: 0.5,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct SpeedPoint {
    pub t: f32,
    pub speed: f32,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct SpeedConfig {
    pub constant_rate: f32,
    pub preserve_pitch: bool,
    pub curve_preset: String,
    pub curve_points: Vec<SpeedPoint>,
}

impl Default for SpeedConfig {
    fn default() -> Self {
        Self {
            constant_rate: 1.0,
            preserve_pitch: true,
            curve_preset: "normal".to_string(),
            curve_points: Vec::new(),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum VoiceFx {
    #[default]
    None,
    Deep,
    Chipmunk,
    Robot,
    Echo,
    Phone,
    Megaphone,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct AudioConfig {
    pub volume: f32,
    pub muted: bool,
    pub fade_in_us: i64,
    pub fade_out_us: i64,
    pub eq_low_db: f32,
    pub eq_mid_db: f32,
    pub eq_high_db: f32,
    pub voice_fx: VoiceFx,
    pub beat_markers_us: Vec<i64>,
    #[serde(default)]
    pub noise_reduce: f32,
    #[serde(default)]
    pub normalize_lufs: bool,
}

impl Default for AudioConfig {
    fn default() -> Self {
        Self {
            volume: 1.0,
            muted: false,
            fade_in_us: 0,
            fade_out_us: 0,
            eq_low_db: 0.0,
            eq_mid_db: 0.0,
            eq_high_db: 0.0,
            voice_fx: VoiceFx::None,
            beat_markers_us: Vec::new(),
            noise_reduce: 0.0,
            normalize_lufs: false,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ClipAnimation {
    #[serde(default = "default_none")]
    pub in_type: String,
    #[serde(default = "default_anim_dur")]
    pub in_duration_us: i64,
    #[serde(default = "default_none")]
    pub out_type: String,
    #[serde(default = "default_anim_dur")]
    pub out_duration_us: i64,
    #[serde(default = "default_none")]
    pub combo_type: String,
}

fn default_none() -> String {
    "none".to_string()
}

fn default_anim_dur() -> i64 {
    450_000
}

fn default_width() -> u32 {
    1080
}

fn default_height() -> u32 {
    1920
}

impl Default for ClipAnimation {
    fn default() -> Self {
        Self {
            in_type: default_none(),
            in_duration_us: default_anim_dur(),
            out_type: default_none(),
            out_duration_us: default_anim_dur(),
            combo_type: default_none(),
        }
    }
}

impl ClipAnimation {
    pub fn is_active(&self) -> bool {
        self.in_type != "none" || self.out_type != "none" || self.combo_type != "none"
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct TextConfig {
    pub text: String,
    pub font_family: String,
    pub size_sp: f32,
    pub color_argb: u32,
    pub stroke_color_argb: u32,
    pub stroke_width: f32,
    pub background_argb: u32,
    pub alignment: String,
    pub animation: String,
}

impl Default for TextConfig {
    fn default() -> Self {
        Self {
            text: "Caption".to_string(),
            font_family: "sans-serif".to_string(),
            size_sp: 28.0,
            color_argb: 0xFFFFFFFF,
            stroke_color_argb: 0xFF000000,
            stroke_width: 0.0,
            background_argb: 0x00000000,
            alignment: "center".to_string(),
            animation: "none".to_string(),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct StickerConfig {
    pub sticker_id: String,
    pub label: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum KeyframeProperty {
    X,
    Y,
    Scale,
    Rotation,
    Opacity,
    Volume,
    Brightness,
    Contrast,
    Saturation,
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize, Default)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum EasingCurve {
    #[default]
    Linear,
    EaseIn,
    EaseOut,
    EaseInOut,
    CubicBezier {
        x1: f32,
        y1: f32,
        x2: f32,
        y2: f32,
    },
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Keyframe {
    pub id: String,
    pub property: KeyframeProperty,
    /// Offset relative to clip start in microseconds.
    pub time_us: i64,
    pub value: f32,
    pub easing: EasingCurve,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Clip {
    pub id: String,
    pub source_uri: String,
    pub source_path: String,
    pub source_name: String,
    pub timeline_start_us: i64,
    pub source_in_us: i64,
    pub source_out_us: i64,
    pub source_duration_us: i64,
    #[serde(default = "default_width")]
    pub source_width: u32,
    #[serde(default = "default_height")]
    pub source_height: u32,
    #[serde(default)]
    pub rotation_deg: i32,
    pub reversed: bool,
    pub is_freeze_frame: bool,
    #[serde(default)]
    pub ai_cutout_enabled: bool,
    #[serde(default)]
    pub animation: ClipAnimation,
    pub transform: Transform,
    pub color_grading: ColorGrading,
    pub effect: VideoEffect,
    pub transition_in: Transition,
    pub mask: MaskConfig,
    pub chroma_key: ChromaKeyConfig,
    pub speed: SpeedConfig,
    pub audio: AudioConfig,
    pub text: Option<TextConfig>,
    pub sticker: Option<StickerConfig>,
    pub keyframes: Vec<Keyframe>,
}

impl Clip {
    pub fn raw_source_span_us(&self) -> i64 {
        (self.source_out_us - self.source_in_us).max(0)
    }

    pub fn duration_us(&self) -> i64 {
        crate::timeline::speed::effective_duration_us(self.raw_source_span_us(), &self.speed)
    }

    pub fn timeline_end_us(&self) -> i64 {
        self.timeline_start_us.saturating_add(self.duration_us())
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Track {
    pub id: String,
    pub name: String,
    pub kind: TrackKind,
    pub muted: bool,
    pub locked: bool,
    pub clips: Vec<Clip>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Project {
    pub id: String,
    pub name: String,
    pub created_at_ms: i64,
    pub updated_at_ms: i64,
    pub aspect_ratio: AspectRatio,
    pub fps: u32,
    pub background: CanvasBackground,
    pub tracks: Vec<Track>,
}

impl Project {
    pub fn new(id: String, name: String, now_ms: i64) -> Self {
        Self {
            id,
            name,
            created_at_ms: now_ms,
            updated_at_ms: now_ms,
            aspect_ratio: AspectRatio::Portrait9x16,
            fps: 30,
            background: CanvasBackground::Fit,
            tracks: vec![
                Track {
                    id: "track_main".to_string(),
                    name: "Video".to_string(),
                    kind: TrackKind::MainVideo,
                    muted: false,
                    locked: false,
                    clips: Vec::new(),
                },
                Track {
                    id: "track_overlay".to_string(),
                    name: "Overlay".to_string(),
                    kind: TrackKind::Overlay,
                    muted: false,
                    locked: false,
                    clips: Vec::new(),
                },
                Track {
                    id: "track_text".to_string(),
                    name: "Text".to_string(),
                    kind: TrackKind::Text,
                    muted: false,
                    locked: false,
                    clips: Vec::new(),
                },
                Track {
                    id: "track_sticker".to_string(),
                    name: "Stickers".to_string(),
                    kind: TrackKind::Sticker,
                    muted: false,
                    locked: false,
                    clips: Vec::new(),
                },
                Track {
                    id: "track_audio".to_string(),
                    name: "Audio".to_string(),
                    kind: TrackKind::Audio,
                    muted: false,
                    locked: false,
                    clips: Vec::new(),
                },
            ],
        }
    }

    pub fn total_duration_us(&self) -> i64 {
        self.tracks
            .iter()
            .flat_map(|t| t.clips.iter())
            .map(|c| c.timeline_end_us())
            .max()
            .unwrap_or(0)
    }

    pub fn find_clip_mut(&mut self, clip_id: &str) -> Option<(&mut Track, usize)> {
        for track in &mut self.tracks {
            if let Some(pos) = track.clips.iter().position(|c| c.id == clip_id) {
                return Some((track, pos));
            }
        }
        None
    }

    pub fn find_clip(&self, clip_id: &str) -> Option<(&Track, &Clip)> {
        for track in &self.tracks {
            if let Some(clip) = track.clips.iter().find(|c| c.id == clip_id) {
                return Some((track, clip));
            }
        }
        None
    }

    pub fn repack_main_track(&mut self) {
        if let Some(main) = self.tracks.iter_mut().find(|t| t.kind == TrackKind::MainVideo) {
            let mut cursor = 0i64;
            for clip in &mut main.clips {
                clip.timeline_start_us = cursor;
                cursor = cursor.saturating_add(clip.duration_us());
            }
        }
    }
}
