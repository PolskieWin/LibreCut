//! 3-band Biquad EQ and Voice FX processors operating on interleaved stereo f32 PCM at 48 kHz.

use std::f32::consts::PI;

use crate::timeline::model::VoiceFx;

#[derive(Debug, Clone, Copy)]
struct Biquad {
    b0: f32,
    b1: f32,
    b2: f32,
    a1: f32,
    a2: f32,
    z1: [f32; 2],
    z2: [f32; 2],
}

impl Biquad {
    fn identity() -> Self {
        Self { b0: 1.0, b1: 0.0, b2: 0.0, a1: 0.0, a2: 0.0, z1: [0.0; 2], z2: [0.0; 2] }
    }

    fn low_shelf(sample_rate: f32, freq: f32, db: f32) -> Self {
        if db.abs() < 0.05 {
            return Self::identity();
        }
        let a = 10.0f32.powf(db / 40.0);
        let w0 = 2.0 * PI * (freq / sample_rate).clamp(0.001, 0.45);
        let (sin_w, cos_w) = w0.sin_cos();
        let alpha = sin_w / 2.0 * (2.0f32).sqrt();
        let two_sqrt_a_alpha = 2.0 * a.sqrt() * alpha;
        let b0 = a * ((a + 1.0) - (a - 1.0) * cos_w + two_sqrt_a_alpha);
        let b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cos_w);
        let b2 = a * ((a + 1.0) - (a - 1.0) * cos_w - two_sqrt_a_alpha);
        let a0 = (a + 1.0) + (a - 1.0) * cos_w + two_sqrt_a_alpha;
        let a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cos_w);
        let a2 = (a + 1.0) + (a - 1.0) * cos_w - two_sqrt_a_alpha;
        Self { b0: b0 / a0, b1: b1 / a0, b2: b2 / a0, a1: a1 / a0, a2: a2 / a0, z1: [0.0; 2], z2: [0.0; 2] }
    }

    fn high_shelf(sample_rate: f32, freq: f32, db: f32) -> Self {
        if db.abs() < 0.05 {
            return Self::identity();
        }
        let a = 10.0f32.powf(db / 40.0);
        let w0 = 2.0 * PI * (freq / sample_rate).clamp(0.001, 0.45);
        let (sin_w, cos_w) = w0.sin_cos();
        let alpha = sin_w / 2.0 * (2.0f32).sqrt();
        let two_sqrt_a_alpha = 2.0 * a.sqrt() * alpha;
        let b0 = a * ((a + 1.0) + (a - 1.0) * cos_w + two_sqrt_a_alpha);
        let b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cos_w);
        let b2 = a * ((a + 1.0) + (a - 1.0) * cos_w - two_sqrt_a_alpha);
        let a0 = (a + 1.0) - (a - 1.0) * cos_w + two_sqrt_a_alpha;
        let a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cos_w);
        let a2 = (a + 1.0) - (a - 1.0) * cos_w - two_sqrt_a_alpha;
        Self { b0: b0 / a0, b1: b1 / a0, b2: b2 / a0, a1: a1 / a0, a2: a2 / a0, z1: [0.0; 2], z2: [0.0; 2] }
    }

    fn peaking(sample_rate: f32, freq: f32, q: f32, db: f32) -> Self {
        if db.abs() < 0.05 {
            return Self::identity();
        }
        let a = 10.0f32.powf(db / 40.0);
        let w0 = 2.0 * PI * (freq / sample_rate).clamp(0.001, 0.45);
        let (sin_w, cos_w) = w0.sin_cos();
        let alpha = sin_w / (2.0 * q);
        let b0 = 1.0 + alpha * a;
        let b1 = -2.0 * cos_w;
        let b2 = 1.0 - alpha * a;
        let a0 = 1.0 + alpha / a;
        let a1 = -2.0 * cos_w;
        let a2 = 1.0 - alpha / a;
        Self { b0: b0 / a0, b1: b1 / a0, b2: b2 / a0, a1: a1 / a0, a2: a2 / a0, z1: [0.0; 2], z2: [0.0; 2] }
    }

    #[inline]
    fn process(&mut self, ch: usize, x: f32) -> f32 {
        let y = self.b0 * x + self.z1[ch];
        self.z1[ch] = self.b1 * x - self.a1 * y + self.z2[ch];
        self.z2[ch] = self.b2 * x - self.a2 * y;
        y
    }
}

pub fn apply_eq_3band(samples: &mut [f32], channels: usize, sample_rate: f32, low_db: f32, mid_db: f32, high_db: f32) {
    if low_db.abs() < 0.05 && mid_db.abs() < 0.05 && high_db.abs() < 0.05 {
        return;
    }
    let ch_count = channels.max(1);
    let frames = samples.len() / ch_count;
    for c in 0..ch_count {
        let mut low = Biquad::low_shelf(sample_rate, 180.0, low_db.clamp(-12.0, 12.0));
        let mut mid = Biquad::peaking(sample_rate, 1200.0, 1.0, mid_db.clamp(-12.0, 12.0));
        let mut high = Biquad::high_shelf(sample_rate, 4800.0, high_db.clamp(-12.0, 12.0));
        for f in 0..frames {
            let i = f * ch_count + c;
            let mut s = samples[i];
            s = low.process(0, s);
            s = mid.process(0, s);
            s = high.process(0, s);
            samples[i] = s.clamp(-1.5, 1.5);
        }
    }
}

pub fn apply_voice_fx(samples: &mut [f32], channels: usize, sample_rate: f32, fx: VoiceFx) {
    let ch = channels.max(1);
    match fx {
        VoiceFx::None => {}
        VoiceFx::Deep => {
            apply_eq_3band(samples, ch, sample_rate, 9.0, -2.0, -7.0);
        }
        VoiceFx::Chipmunk => {
            apply_eq_3band(samples, ch, sample_rate, -9.0, 3.0, 10.0);
        }
        VoiceFx::Robot => {
            let mod_hz = 65.0 / sample_rate;
            let frames = samples.len() / ch;
            for f in 0..frames {
                let carrier = (2.0 * PI * mod_hz * f as f32).sin();
                for c in 0..ch {
                    let i = f * ch + c;
                    samples[i] = (samples[i] * carrier * 1.15).clamp(-1.0, 1.0);
                }
            }
        }
        VoiceFx::Echo => {
            let delay_frames = (sample_rate * 0.22) as usize;
            let delay_len = delay_frames * ch;
            if delay_len < samples.len() {
                for i in delay_len..samples.len() {
                    samples[i] = (samples[i] + samples[i - delay_len] * 0.42).clamp(-1.0, 1.0);
                }
            }
        }
        VoiceFx::Phone => {
            apply_eq_3band(samples, ch, sample_rate, -12.0, 6.0, -10.0);
        }
        VoiceFx::Megaphone => {
            apply_eq_3band(samples, ch, sample_rate, -10.0, 9.0, -4.0);
            for s in samples.iter_mut() {
                *s = (*s * 2.2).tanh();
            }
        }
    }
}

/// Smooth soft-knee noise gate attenuating low-level background hiss/hum.
pub fn apply_noise_gate(samples: &mut [f32], channels: usize, strength: f32) {
    let s = strength.clamp(0.0, 1.0);
    if s < 0.01 || samples.is_empty() {
        return;
    }
    let ch = channels.max(1);
    let thresh = 0.008 + s * 0.045;
    let frames = samples.len() / ch;
    let mut env = 0.0f32;
    for f in 0..frames {
        let mut peak = 0.0f32;
        for c in 0..ch {
            let a = samples[f * ch + c].abs();
            if a > peak {
                peak = a;
            }
        }
        let target_gain = if peak >= thresh { 1.0 } else { (peak / thresh).powf(2.0 * (1.0 + s)) };
        env = env * 0.92 + target_gain * 0.08;
        for c in 0..ch {
            samples[f * ch + c] *= env;
        }
    }
}

/// Approximated RMS/LUFS loudness normalizer (defaults to -14 dB target for social video).
pub fn normalize_loudness_lufs(samples: &mut [f32], target_db: f32) {
    if samples.is_empty() {
        return;
    }
    let sum_sq: f64 = samples.iter().map(|&x| (x as f64) * (x as f64)).sum();
    let rms = (sum_sq / samples.len() as f64).sqrt();
    if rms < 1e-5 {
        return;
    }
    let current_db = 20.0 * rms.log10();
    let gain_db = (target_db as f64 - current_db).clamp(-18.0, 18.0);
    let gain = 10.0f64.powf(gain_db / 20.0) as f32;
    for x in samples.iter_mut() {
        let v = *x * gain;
        *x = if v.abs() <= 0.92 { v } else { v.signum() * (0.92 + 0.08 * ((v.abs() - 0.92) * 3.0).tanh()) };
    }
}
