//! Packs clip shader parameters into a tightly aligned 28-float uniform buffer matching
//! both Vulkan `composite.comp` and OpenGL ES 3.0 `composite.frag`.

use crate::timeline::evaluator::EvaluatedLayer;

/// 8 vec4 slots (32 floats = 128 bytes) matching `shaders/vulkan/composite.comp` and GLES `composite.frag`.
pub fn pack_composite_uniforms(layer: &EvaluatedLayer, time_sec: f32) -> [f32; 32] {
    let g = &layer.color_grading;
    let m = &layer.mask;
    let ck = &layer.chroma_key;
    [
        // vec4 u_grade0
        g.brightness,
        g.contrast,
        g.saturation,
        g.exposure,
        // vec4 u_grade1
        g.sharpen,
        g.highlights,
        g.shadows,
        g.temperature,
        // vec4 u_grade2
        g.tint,
        g.vignette,
        g.grain,
        g.fade,
        // vec4 u_effect
        layer.effect.effect_type.index() as f32,
        layer.effect.intensity,
        time_sec,
        layer.transform.opacity,
        // vec4 u_mask0
        m.shape.index() as f32,
        m.center_x,
        m.center_y,
        m.size_x,
        // vec4 u_mask1
        m.size_y,
        m.rotation_deg.to_radians(),
        m.feather,
        if m.invert { 1.0 } else { 0.0 },
        // vec4 u_chroma
        if ck.enabled { 1.0 } else { 0.0 },
        ck.similarity,
        ck.smoothness,
        ck.spill,
        // vec4 u_keyRgb
        ck.r,
        ck.g,
        ck.b,
        layer.transform.blend_mode.index() as f32,
    ]
}
