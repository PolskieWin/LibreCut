//! Keyframe interpolation with Linear, EaseIn/Out/InOut, and Cubic Bezier curves.

use super::model::{EasingCurve, Keyframe, KeyframeProperty};

pub fn eval_easing(curve: EasingCurve, t: f32) -> f32 {
    let x = t.clamp(0.0, 1.0);
    match curve {
        EasingCurve::Linear => x,
        EasingCurve::EaseIn => x * x * x,
        EasingCurve::EaseOut => {
            let inv = 1.0 - x;
            1.0 - inv * inv * inv
        }
        EasingCurve::EaseInOut => {
            if x < 0.5 {
                4.0 * x * x * x
            } else {
                let p = -2.0 * x + 2.0;
                1.0 - (p * p * p) / 2.0
            }
        }
        EasingCurve::CubicBezier { x1, y1, x2, y2 } => solve_cubic_bezier(x1, y1, x2, y2, x),
    }
}

/// Evaluates cubic-bezier(x1, y1, x2, y2) at input progress `x` via Newton-Raphson + bisection.
pub fn solve_cubic_bezier(x1: f32, y1: f32, x2: f32, y2: f32, x: f32) -> f32 {
    if x <= 0.0 {
        return 0.0;
    }
    if x >= 1.0 {
        return 1.0;
    }
    let sample_x = |u: f32| {
        let inv = 1.0 - u;
        3.0 * inv * inv * u * x1 + 3.0 * inv * u * u * x2 + u * u * u
    };
    let sample_dx = |u: f32| {
        let inv = 1.0 - u;
        3.0 * inv * inv * x1 + 6.0 * inv * u * (x2 - x1) + 3.0 * u * u * (1.0 - x2)
    };
    let sample_y = |u: f32| {
        let inv = 1.0 - u;
        3.0 * inv * inv * u * y1 + 3.0 * inv * u * u * y2 + u * u * u
    };

    let mut u = x;
    for _ in 0..8 {
        let err = sample_x(u) - x;
        if err.abs() < 1e-5 {
            return sample_y(u);
        }
        let d = sample_dx(u);
        if d.abs() < 1e-6 {
            break;
        }
        u = (u - err / d).clamp(0.0, 1.0);
    }

    let mut lo = 0.0f32;
    let mut hi = 1.0f32;
    u = x;
    for _ in 0..16 {
        let val = sample_x(u);
        if (val - x).abs() < 1e-5 {
            break;
        }
        if val < x {
            lo = u;
        } else {
            hi = u;
        }
        u = 0.5 * (lo + hi);
    }
    sample_y(u)
}

/// Evaluates `property` from `keyframes` at clip-local `time_us`, falling back to `default_value`.
pub fn evaluate_property(
    keyframes: &[Keyframe],
    property: KeyframeProperty,
    time_us: i64,
    default_value: f32,
) -> f32 {
    let mut matching: Vec<&Keyframe> = keyframes
        .iter()
        .filter(|k| k.property == property)
        .collect();
    if matching.is_empty() {
        return default_value;
    }
    matching.sort_by_key(|k| k.time_us);

    if time_us <= matching[0].time_us {
        return matching[0].value;
    }
    let last = matching[matching.len() - 1];
    if time_us >= last.time_us {
        return last.value;
    }

    for pair in matching.windows(2) {
        let a = pair[0];
        let b = pair[1];
        if time_us >= a.time_us && time_us <= b.time_us {
            let span = (b.time_us - a.time_us).max(1) as f32;
            let raw_t = (time_us - a.time_us) as f32 / span;
            let eased = eval_easing(a.easing, raw_t);
            return a.value + (b.value - a.value) * eased;
        }
    }
    default_value
}
