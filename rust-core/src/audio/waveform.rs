//! Fast waveform peak extraction and energy-flux auto beat detector.

pub fn compute_waveform_peaks(samples: &[f32], channels: usize, buckets: usize) -> Vec<f32> {
    if samples.is_empty() || buckets == 0 {
        return Vec::new();
    }
    let ch = channels.clamp(1, 2);
    let total_frames = samples.len() / ch;
    if total_frames == 0 {
        return vec![0.0; buckets];
    }
    let frames_per_bucket = (total_frames as f64 / buckets as f64).max(1.0);
    let mut peaks = Vec::with_capacity(buckets);
    let mut max_peak = 1e-6f32;

    for b in 0..buckets {
        let start = (b as f64 * frames_per_bucket) as usize;
        let end = (((b + 1) as f64 * frames_per_bucket) as usize).min(total_frames);
        let mut p = 0.0f32;
        for f in start..end {
            let mut sum = 0.0f32;
            for c in 0..ch {
                sum += samples[f * ch + c].abs();
            }
            let avg = sum / ch as f32;
            if avg > p {
                p = avg;
            }
        }
        if p > max_peak {
            max_peak = p;
        }
        peaks.push(p);
    }

    for p in &mut peaks {
        *p = (*p / max_peak).clamp(0.0, 1.0);
    }
    peaks
}

/// Detects musical beat timestamps (microseconds) using positive energy flux over 23 ms windows.
pub fn detect_beats_us(samples: &[f32], channels: usize, sample_rate: u32) -> Vec<i64> {
    if samples.is_empty() || sample_rate == 0 {
        return Vec::new();
    }
    let ch = channels.clamp(1, 2);
    let total_frames = samples.len() / ch;
    let hop = ((sample_rate as f32) * 0.023).round().max(128.0) as usize;
    if total_frames < hop * 4 {
        return Vec::new();
    }

    let mut energies = Vec::with_capacity(total_frames / hop);
    let mut pos = 0usize;
    while pos + hop <= total_frames {
        let mut e = 0.0f32;
        for f in pos..pos + hop {
            let mut mono = 0.0f32;
            for c in 0..ch {
                mono += samples[f * ch + c];
            }
            mono /= ch as f32;
            e += mono * mono;
        }
        energies.push((e / hop as f32).sqrt());
        pos += hop;
    }

    let mut flux = vec![0.0f32; energies.len()];
    for i in 1..energies.len() {
        flux[i] = (energies[i] - energies[i - 1]).max(0.0);
    }

    let window = 16usize;
    let min_gap_hops = ((sample_rate as f32 * 0.25) / hop as f32).ceil() as usize;
    let mut beats = Vec::new();
    let mut last_beat_hop: Option<usize> = None;

    for i in 1..flux.len().saturating_sub(1) {
        let start = i.saturating_sub(window);
        let end = (i + window).min(flux.len());
        let slice = &flux[start..end];
        let mean: f32 = slice.iter().sum::<f32>() / slice.len().max(1) as f32;
        let var: f32 = slice.iter().map(|v| (v - mean) * (v - mean)).sum::<f32>() / slice.len().max(1) as f32;
        let threshold = mean + var.sqrt() * 1.4 + 0.015;

        let is_peak = flux[i] > threshold && flux[i] >= flux[i - 1] && flux[i] >= flux[i + 1];
        if !is_peak {
            continue;
        }
        if let Some(prev) = last_beat_hop {
            if i.saturating_sub(prev) < min_gap_hops {
                continue;
            }
        }
        last_beat_hop = Some(i);
        let t_us = ((i * hop) as i128 * 1_000_000i128 / sample_rate as i128) as i64;
        beats.push(t_us);
    }
    beats
}
