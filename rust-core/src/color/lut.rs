//! Adobe `.cube` 3D LUT parser and 12 built-in mathematically generated MIT film LUTs.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Lut3D {
    pub id: String,
    pub name: String,
    pub size: usize,
    /// Flat RGB triplets of length `size * size * size * 3` in [0.0, 1.0].
    pub data: Vec<f32>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LutMeta {
    pub id: String,
    pub name: String,
}

pub fn builtin_lut_list() -> Vec<LutMeta> {
    vec![
        LutMeta { id: "none".into(), name: "Original".into() },
        LutMeta { id: "cinema_warm".into(), name: "Cinema warm".into() },
        LutMeta { id: "teal_orange".into(), name: "Teal & orange".into() },
        LutMeta { id: "nordic_cold".into(), name: "Nordic cold".into() },
        LutMeta { id: "kodak_gold".into(), name: "Gold 200".into() },
        LutMeta { id: "matte_fade".into(), name: "Matte fade".into() },
        LutMeta { id: "noir_bw".into(), name: "Noir".into() },
        LutMeta { id: "contrast_bw".into(), name: "Silver high".into() },
        LutMeta { id: "bleach_bypass".into(), name: "Bleach bypass".into() },
        LutMeta { id: "golden_hour".into(), name: "Golden hour".into() },
        LutMeta { id: "cyber_dusk".into(), name: "Dusk".into() },
        LutMeta { id: "pastel_soft".into(), name: "Soft pastel".into() },
        LutMeta { id: "fuji_vivid".into(), name: "Vivid film".into() },
    ]
}

pub fn parse_cube_lut(id: String, name: String, content: &str) -> Result<Lut3D, String> {
    let mut size = 0usize;
    let mut data = Vec::new();
    for raw_line in content.lines() {
        let line = raw_line.trim();
        if line.is_empty() || line.starts_with('#') || line.starts_with("TITLE") || line.starts_with("DOMAIN_") {
            continue;
        }
        if let Some(rest) = line.strip_prefix("LUT_3D_SIZE") {
            size = rest.trim().parse::<usize>().map_err(|_| "Invalid LUT_3D_SIZE".to_string())?;
            if size < 2 || size > 65 {
                return Err(format!("Unsupported LUT size: {}", size));
            }
            continue;
        }
        let parts: Vec<&str> = line.split_whitespace().collect();
        if parts.len() == 3 {
            if let (Ok(r), Ok(g), Ok(b)) = (parts[0].parse::<f32>(), parts[1].parse::<f32>(), parts[2].parse::<f32>()) {
                data.push(r.clamp(0.0, 1.0));
                data.push(g.clamp(0.0, 1.0));
                data.push(b.clamp(0.0, 1.0));
            }
        }
    }
    let expected = size * size * size * 3;
    if size == 0 || data.len() != expected {
        return Err(format!("Expected {} LUT values for size {}, got {}", expected, size, data.len()));
    }
    Ok(Lut3D { id, name, size, data })
}

pub fn generate_builtin_lut(id: &str, size: usize) -> Option<Lut3D> {
    let s = size.clamp(4, 33);
    let name = builtin_lut_list().into_iter().find(|m| m.id == id)?.name;
    let mut data = Vec::with_capacity(s * s * s * 3);
    for bi in 0..s {
        for gi in 0..s {
            for ri in 0..s {
                let r = ri as f32 / (s - 1) as f32;
                let g = gi as f32 / (s - 1) as f32;
                let b = bi as f32 / (s - 1) as f32;
                let (nr, ng, nb) = transform_rgb(id, r, g, b);
                data.push(nr.clamp(0.0, 1.0));
                data.push(ng.clamp(0.0, 1.0));
                data.push(nb.clamp(0.0, 1.0));
            }
        }
    }
    Some(Lut3D { id: id.to_string(), name, size: s, data })
}

fn s_curve(x: f32, amount: f32) -> f32 {
    let smooth = x * x * (3.0 - 2.0 * x);
    x + (smooth - x) * amount
}

fn transform_rgb(id: &str, r: f32, g: f32, b: f32) -> (f32, f32, f32) {
    let luma = 0.2126 * r + 0.7152 * g + 0.0722 * b;
    match id {
        "cinema_warm" => (
            s_curve(r * 1.05 + 0.015, 0.35),
            s_curve(g * 1.01, 0.35),
            s_curve(b * 0.90, 0.35),
        ),
        "teal_orange" => {
            let shadow = 1.0 - luma;
            let nr = s_curve(r + luma * 0.08 - shadow * 0.06, 0.45);
            let ng = s_curve(g + shadow * 0.02, 0.40);
            let nb = s_curve(b + shadow * 0.11 - luma * 0.08, 0.45);
            (nr, ng, nb)
        }
        "nordic_cold" => {
            let sat = 0.82;
            (
                s_curve(luma + (r - luma) * sat - 0.02, 0.25),
                s_curve(luma + (g - luma) * sat + 0.01, 0.25),
                s_curve(luma + (b - luma) * sat + 0.06, 0.25),
            )
        }
        "kodak_gold" => (
            s_curve(r * 1.07 + 0.02, 0.30),
            s_curve(g * 1.03 + 0.01, 0.28),
            s_curve(b * 0.88 + 0.02, 0.25),
        ),
        "matte_fade" => {
            let lift = 0.07;
            (
                lift + r * 0.88,
                lift + g * 0.87,
                lift + b * 0.89,
            )
        }
        "noir_bw" => {
            let v = s_curve(luma, 0.55);
            (v, v, v)
        }
        "contrast_bw" => {
            let v = s_curve(luma, 0.90);
            (v, v, v)
        }
        "bleach_bypass" => {
            let desat = 0.45;
            (
                s_curve(luma + (r - luma) * desat, 0.75),
                s_curve(luma + (g - luma) * desat, 0.75),
                s_curve(luma + (b - luma) * desat, 0.75),
            )
        }
        "golden_hour" => (
            (r * 1.12 + 0.03).min(1.0),
            (g * 1.02 + 0.01).min(1.0),
            (b * 0.82).min(1.0),
        ),
        "cyber_dusk" => (
            s_curve(r * 1.04 + (1.0 - luma) * 0.05, 0.45),
            s_curve(g * 0.92, 0.45),
            s_curve(b * 1.10 + luma * 0.04, 0.45),
        ),
        "pastel_soft" => (
            0.05 + (luma + (r - luma) * 0.78) * 0.93,
            0.05 + (luma + (g - luma) * 0.78) * 0.93,
            0.06 + (luma + (b - luma) * 0.78) * 0.92,
        ),
        "fuji_vivid" => {
            let sat = 1.28;
            (
                s_curve(luma + (r - luma) * sat, 0.35),
                s_curve(luma + (g - luma) * sat, 0.35),
                s_curve(luma + (b - luma) * sat, 0.35),
            )
        }
        _ => (r, g, b),
    }
}
