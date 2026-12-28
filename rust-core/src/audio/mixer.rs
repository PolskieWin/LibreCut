//! Multi-track float PCM mixer with soft-clip limiting.

pub fn mix_buffers(tracks: &[(&[f32], f32)], out_len: usize) -> Vec<f32> {
    let mut out = vec![0.0f32; out_len];
    for &(buf, gain) in tracks {
        if gain.abs() < 1e-5 {
            continue;
        }
        let n = buf.len().min(out_len);
        for i in 0..n {
            out[i] += buf[i] * gain;
        }
    }
    for s in &mut out {
        *s = soft_limit(*s);
    }
    out
}

#[inline]
pub fn soft_limit(x: f32) -> f32 {
    if x.abs() <= 0.92 {
        x
    } else {
        x.signum() * (0.92 + 0.08 * ((x.abs() - 0.92) * 3.0).tanh())
    }
}

pub fn apply_fades(samples: &mut [f32], channels: usize, sample_rate: f32, fade_in_us: i64, fade_out_us: i64) {
    let ch = channels.clamp(1, 2);
    let total_frames = samples.len() / ch;
    if total_frames == 0 {
        return;
    }
    let in_frames = ((fade_in_us.max(0) as f64 * sample_rate as f64) / 1_000_000.0) as usize;
    let out_frames = ((fade_out_us.max(0) as f64 * sample_rate as f64) / 1_000_000.0) as usize;

    for f in 0..in_frames.min(total_frames) {
        let g = (f as f32 / in_frames.max(1) as f32 * std::f32::consts::FRAC_PI_2).sin();
        for c in 0..ch {
            samples[f * ch + c] *= g;
        }
    }
    for k in 0..out_frames.min(total_frames) {
        let f = total_frames - 1 - k;
        let g = (k as f32 / out_frames.max(1) as f32 * std::f32::consts::FRAC_PI_2).sin();
        for c in 0..ch {
            samples[f * ch + c] *= g;
        }
    }
}
