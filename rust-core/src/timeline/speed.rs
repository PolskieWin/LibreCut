//! Speed curve presets and integral timeline-to-source time mapping.

use super::model::{SpeedConfig, SpeedPoint};

pub fn preset_points(name: &str) -> Vec<SpeedPoint> {
    match name {
        "montage" => vec![
            SpeedPoint { t: 0.0, speed: 0.8 },
            SpeedPoint { t: 0.25, speed: 3.5 },
            SpeedPoint { t: 0.5, speed: 0.5 },
            SpeedPoint { t: 0.75, speed: 4.0 },
            SpeedPoint { t: 1.0, speed: 1.0 },
        ],
        "hero" => vec![
            SpeedPoint { t: 0.0, speed: 1.0 },
            SpeedPoint { t: 0.3, speed: 2.5 },
            SpeedPoint { t: 0.5, speed: 0.3 },
            SpeedPoint { t: 0.7, speed: 2.5 },
            SpeedPoint { t: 1.0, speed: 1.0 },
        ],
        "bullet" => vec![
            SpeedPoint { t: 0.0, speed: 4.0 },
            SpeedPoint { t: 0.2, speed: 0.25 },
            SpeedPoint { t: 0.8, speed: 0.25 },
            SpeedPoint { t: 1.0, speed: 4.0 },
        ],
        "jump_cut" => vec![
            SpeedPoint { t: 0.0, speed: 1.0 },
            SpeedPoint { t: 0.2, speed: 6.0 },
            SpeedPoint { t: 0.35, speed: 1.0 },
            SpeedPoint { t: 0.65, speed: 6.0 },
            SpeedPoint { t: 0.8, speed: 1.0 },
            SpeedPoint { t: 1.0, speed: 1.0 },
        ],
        "flash_in" => vec![
            SpeedPoint { t: 0.0, speed: 5.0 },
            SpeedPoint { t: 0.35, speed: 1.0 },
            SpeedPoint { t: 1.0, speed: 1.0 },
        ],
        "flash_out" => vec![
            SpeedPoint { t: 0.0, speed: 1.0 },
            SpeedPoint { t: 0.65, speed: 1.0 },
            SpeedPoint { t: 1.0, speed: 5.0 },
        ],
        _ => Vec::new(),
    }
}

fn active_points(cfg: &SpeedConfig) -> Vec<SpeedPoint> {
    if cfg.curve_preset == "custom" && cfg.curve_points.len() >= 2 {
        let mut pts = cfg.curve_points.clone();
        pts.sort_by(|a, b| a.t.partial_cmp(&b.t).unwrap_or(std::cmp::Ordering::Equal));
        return pts;
    }
    if cfg.curve_preset != "normal" {
        return preset_points(&cfg.curve_preset);
    }
    Vec::new()
}

pub fn sample_speed_at(points: &[SpeedPoint], t: f32) -> f32 {
    if points.is_empty() {
        return 1.0;
    }
    let tc = t.clamp(0.0, 1.0);
    if tc <= points[0].t {
        return points[0].speed.clamp(0.1, 100.0);
    }
    let last = &points[points.len() - 1];
    if tc >= last.t {
        return last.speed.clamp(0.1, 100.0);
    }
    for w in points.windows(2) {
        if tc >= w[0].t && tc <= w[1].t {
            let span = (w[1].t - w[0].t).max(1e-5);
            let alpha = (tc - w[0].t) / span;
            let s = w[0].speed + (w[1].speed - w[0].speed) * alpha;
            return s.clamp(0.1, 100.0);
        }
    }
    1.0
}

/// Computes the timeline duration produced by consuming `raw_span_us` of source media.
pub fn effective_duration_us(raw_span_us: i64, cfg: &SpeedConfig) -> i64 {
    if raw_span_us <= 0 {
        return 0;
    }
    let pts = active_points(cfg);
    if pts.is_empty() {
        let rate = cfg.constant_rate.clamp(0.1, 100.0) as f64;
        return ((raw_span_us as f64) / rate).round().max(1.0) as i64;
    }

    // Trapezoidal integral of (1 / speed(u)) over normalized source span u in [0, 1].
    const STEPS: usize = 64;
    let du = 1.0 / STEPS as f64;
    let mut factor = 0.0f64;
    for i in 0..STEPS {
        let u0 = i as f32 / STEPS as f32;
        let u1 = (i + 1) as f32 / STEPS as f32;
        let s0 = sample_speed_at(&pts, u0) as f64;
        let s1 = sample_speed_at(&pts, u1) as f64;
        factor += 0.5 * (1.0 / s0 + 1.0 / s1) * du;
    }
    let base_rate = cfg.constant_rate.clamp(0.1, 100.0) as f64;
    ((raw_span_us as f64) * factor / base_rate).round().max(1.0) as i64
}

/// Maps a clip-local timeline offset (0..=effective_duration) to a source offset (0..=raw_span).
pub fn timeline_to_source_offset_us(raw_span_us: i64, cfg: &SpeedConfig, local_timeline_us: i64) -> i64 {
    if raw_span_us <= 0 || local_timeline_us <= 0 {
        return 0;
    }
    let pts = active_points(cfg);
    if pts.is_empty() {
        let rate = cfg.constant_rate.clamp(0.1, 100.0) as f64;
        return ((local_timeline_us as f64) * rate).round().clamp(0.0, raw_span_us as f64) as i64;
    }

    let eff = effective_duration_us(raw_span_us, cfg).max(1) as f64;
    let target_frac = (local_timeline_us as f64 / eff).clamp(0.0, 1.0);

    const STEPS: usize = 64;
    let du = 1.0 / STEPS as f64;
    let mut weights = [0.0f64; STEPS];
    let mut total = 0.0f64;
    for i in 0..STEPS {
        let u0 = i as f32 / STEPS as f32;
        let u1 = (i + 1) as f32 / STEPS as f32;
        let s0 = sample_speed_at(&pts, u0) as f64;
        let s1 = sample_speed_at(&pts, u1) as f64;
        let w = 0.5 * (1.0 / s0 + 1.0 / s1) * du;
        weights[i] = w;
        total += w;
    }
    if total <= 1e-9 {
        return 0;
    }
    let target_w = target_frac * total;
    let mut acc = 0.0f64;
    for i in 0..STEPS {
        if acc + weights[i] >= target_w {
            let inside = if weights[i] > 1e-9 {
                (target_w - acc) / weights[i]
            } else {
                0.0
            };
            let u = (i as f64 + inside) / STEPS as f64;
            return (u * raw_span_us as f64).round().clamp(0.0, raw_span_us as f64) as i64;
        }
        acc += weights[i];
    }
    raw_span_us
}
