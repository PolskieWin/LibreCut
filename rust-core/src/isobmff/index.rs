//! ISOBMFF media index: sample tables, timestamps, GOP boundaries, and codec fingerprints.

use std::fs::File;
use std::io::{self, BufReader, Read, Seek, SeekFrom};
use std::path::Path;

use serde::{Deserialize, Serialize};

use super::atom::{
    find_boxes_in_slice, find_first_box_in_slice, list_child_boxes, read_i32_be, read_u16_be,
    read_u32_be, read_u64_be,
};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TrackMediaType {
    Video,
    Audio,
    Other,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SampleInfo {
    pub index: u32,
    pub dts_ticks: u64,
    pub pts_ticks: i64,
    pub dts_us: i64,
    pub pts_us: i64,
    pub duration_ticks: u32,
    pub cto_ticks: i32,
    pub file_offset: u64,
    pub size: u32,
    pub is_keyframe: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct GopRange {
    pub gop_index: usize,
    pub start_sample: usize,
    /// Exclusive sample index.
    pub end_sample: usize,
    pub start_us: i64,
    pub end_us: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TrackIndex {
    pub track_id: u32,
    pub media_type: TrackMediaType,
    pub handler_name: String,
    pub timescale: u32,
    pub duration_us: i64,
    pub width: u32,
    pub height: u32,
    pub rotation_deg: i32,
    #[serde(skip, default = "default_identity_matrix")]
    pub tkhd_matrix: [u8; 36],
    pub codec_fourcc: String,
    #[serde(skip)]
    pub raw_stsd: Vec<u8>,
    pub raw_stsd_hash: u64,
    pub language: [u8; 2],
    pub sample_count: usize,
    pub keyframe_count: usize,
    pub is_all_intra: bool,
    pub samples: Vec<SampleInfo>,
    pub gops: Vec<GopRange>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct MediaFileIndex {
    pub path: String,
    pub file_size: u64,
    pub duration_us: i64,
    pub mvhd_timescale: u32,
    pub has_ftyp: bool,
    pub major_brand: String,
    #[serde(skip)]
    pub raw_ftyp_payload: Vec<u8>,
    pub tracks: Vec<TrackIndex>,
}

fn default_identity_matrix() -> [u8; 36] {
    let mut m = [0u8; 36];
    m[0..4].copy_from_slice(&0x00010000u32.to_be_bytes());
    m[16..20].copy_from_slice(&0x00010000u32.to_be_bytes());
    m[32..36].copy_from_slice(&0x40000000u32.to_be_bytes());
    m
}

fn matrix_rotation_deg(m: &[u8; 36]) -> i32 {
    let a = i32::from_be_bytes([m[0], m[1], m[2], m[3]]);
    let b = i32::from_be_bytes([m[4], m[5], m[6], m[7]]);
    if a == 0 && b > 0 {
        90
    } else if a < 0 && b == 0 {
        180
    } else if a == 0 && b < 0 {
        270
    } else {
        0
    }
}

impl TrackIndex {
    pub fn nearest_keyframe(&self, target_us: i64) -> Option<usize> {
        self.samples
            .iter()
            .enumerate()
            .filter(|(_, s)| s.is_keyframe)
            .min_by_key(|(_, s)| (s.pts_us - target_us).abs())
            .map(|(i, _)| i)
    }

    pub fn floor_keyframe(&self, target_us: i64) -> Option<usize> {
        let mut best: Option<usize> = None;
        for (i, s) in self.samples.iter().enumerate() {
            if s.is_keyframe && s.pts_us <= target_us {
                best = Some(i);
            } else if s.dts_us > target_us && best.is_some() {
                break;
            }
        }
        best.or_else(|| self.samples.iter().position(|s| s.is_keyframe))
    }

    pub fn ceil_keyframe(&self, target_us: i64) -> Option<usize> {
        self.samples
            .iter()
            .enumerate()
            .find(|(_, s)| s.is_keyframe && s.pts_us >= target_us)
            .map(|(i, _)| i)
    }

    pub fn is_near_keyframe(&self, target_us: i64, tolerance_us: i64) -> bool {
        if target_us <= tolerance_us || target_us >= self.duration_us.saturating_sub(tolerance_us) {
            return true;
        }
        self.samples
            .iter()
            .any(|s| s.is_keyframe && (s.pts_us - target_us).abs() <= tolerance_us)
    }

    pub fn sample_range_for_time(&self, start_us: i64, end_us: i64, snap_to_keyframe: bool) -> (usize, usize) {
        if self.samples.is_empty() {
            return (0, 0);
        }
        const NEAR_KF_TOL_US: i64 = 40_000;
        let s_idx = if snap_to_keyframe && self.media_type == TrackMediaType::Video {
            if self.is_near_keyframe(start_us, NEAR_KF_TOL_US) {
                self.nearest_keyframe(start_us).unwrap_or(0)
            } else {
                self.floor_keyframe(start_us).unwrap_or(0)
            }
        } else {
            self.samples
                .iter()
                .position(|s| s.dts_us + ticks_to_us(s.duration_ticks as i64, self.timescale) > start_us)
                .unwrap_or(0)
        };
        let e_idx = if snap_to_keyframe && self.media_type == TrackMediaType::Video {
            if end_us >= self.duration_us.saturating_sub(NEAR_KF_TOL_US) {
                self.samples.len()
            } else if self.is_near_keyframe(end_us, NEAR_KF_TOL_US) {
                self.nearest_keyframe(end_us).unwrap_or(self.samples.len())
            } else {
                self.ceil_keyframe(end_us).unwrap_or(self.samples.len())
            }
        } else {
            self.samples
                .iter()
                .position(|s| s.dts_us >= end_us)
                .unwrap_or(self.samples.len())
        };
        let clamped_start = s_idx.min(self.samples.len());
        let clamped_end = e_idx.max(clamped_start).min(self.samples.len());
        (clamped_start, clamped_end)
    }
}

impl MediaFileIndex {
    pub fn primary_video(&self) -> Option<&TrackIndex> {
        self.tracks.iter().find(|t| t.media_type == TrackMediaType::Video)
    }

    pub fn primary_audio(&self) -> Option<&TrackIndex> {
        self.tracks.iter().find(|t| t.media_type == TrackMediaType::Audio)
    }
}

pub fn ticks_to_us(ticks: i64, timescale: u32) -> i64 {
    if timescale == 0 {
        return 0;
    }
    ((ticks as i128 * 1_000_000i128) / timescale as i128) as i64
}

pub fn us_to_ticks(us: i64, timescale: u32) -> u64 {
    if us <= 0 || timescale == 0 {
        return 0;
    }
    ((us as i128 * timescale as i128) / 1_000_000i128) as u64
}

fn fnv1a_64(bytes: &[u8]) -> u64 {
    let mut hash = 0xcbf29ce484222325u64;
    for &b in bytes {
        hash ^= b as u64;
        hash = hash.wrapping_mul(0x100000001b3);
    }
    hash
}

/// Parses an MP4 / MOV file into a complete sample & keyframe index without decoding media.
pub fn parse_media_index<P: AsRef<Path>>(path: P) -> io::Result<MediaFileIndex> {
    let path_ref = path.as_ref();
    let file = File::open(path_ref)?;
    let file_size = file.metadata()?.len();
    let mut reader = BufReader::with_capacity(64 * 1024, file);

    let top_boxes = list_child_boxes(&mut reader, 0, file_size)?;
    let mut has_ftyp = false;
    let mut major_brand = "isom".to_string();
    let mut raw_ftyp_payload = Vec::new();
    let mut moov_bytes: Option<Vec<u8>> = None;

    for b in top_boxes {
        match &b.fourcc {
            b"ftyp" => {
                has_ftyp = true;
                let len = b.payload_size() as usize;
                let mut buf = vec![0u8; len];
                reader.seek(SeekFrom::Start(b.payload_start))?;
                reader.read_exact(&mut buf)?;
                if buf.len() >= 4 {
                    major_brand = String::from_utf8_lossy(&buf[0..4]).into_owned();
                }
                raw_ftyp_payload = buf;
            }
            b"moov" => {
                let len = b.payload_size() as usize;
                if len > 256 * 1024 * 1024 {
                    return Err(io::Error::new(io::ErrorKind::InvalidData, "moov atom exceeds 256 MB"));
                }
                let mut buf = vec![0u8; len];
                reader.seek(SeekFrom::Start(b.payload_start))?;
                reader.read_exact(&mut buf)?;
                moov_bytes = Some(buf);
            }
            _ => {}
        }
    }

    let moov = moov_bytes.ok_or_else(|| io::Error::new(io::ErrorKind::InvalidData, "missing moov box"))?;
    let (mvhd_timescale, mvhd_duration_us) = parse_mvhd(&moov).unwrap_or((1000, 0));

    let mut tracks = Vec::new();
    for trak in find_boxes_in_slice(&moov, *b"trak") {
        if let Some(t) = parse_trak(trak) {
            tracks.push(t);
        }
    }

    let max_track_dur = tracks.iter().map(|t| t.duration_us).max().unwrap_or(0);
    let duration_us = if mvhd_duration_us > 0 { mvhd_duration_us } else { max_track_dur };

    Ok(MediaFileIndex {
        path: path_ref.to_string_lossy().into_owned(),
        file_size,
        duration_us,
        mvhd_timescale: mvhd_timescale.max(1),
        has_ftyp,
        major_brand,
        raw_ftyp_payload,
        tracks,
    })
}

fn parse_mvhd(moov: &[u8]) -> Option<(u32, i64)> {
    let mvhd = find_first_box_in_slice(moov, *b"mvhd")?;
    let version = *mvhd.first()?;
    if version == 1 {
        let timescale = read_u32_be(mvhd, 20)?;
        let duration = read_u64_be(mvhd, 24)?;
        Some((timescale, ticks_to_us(duration as i64, timescale)))
    } else {
        let timescale = read_u32_be(mvhd, 12)?;
        let duration = read_u32_be(mvhd, 16)? as i64;
        Some((timescale, ticks_to_us(duration, timescale)))
    }
}

fn parse_trak(trak: &[u8]) -> Option<TrackIndex> {
    let tkhd = find_first_box_in_slice(trak, *b"tkhd")?;
    let tkhd_ver = *tkhd.first()?;
    let (track_id, matrix_off, width_off) = if tkhd_ver == 1 {
        (read_u32_be(tkhd, 20)?, 52usize, 88usize)
    } else {
        (read_u32_be(tkhd, 12)?, 40usize, 76usize)
    };
    let mut tkhd_matrix = default_identity_matrix();
    if let Some(m) = tkhd.get(matrix_off..matrix_off + 36) {
        tkhd_matrix.copy_from_slice(m);
    }
    let rotation_deg = matrix_rotation_deg(&tkhd_matrix);
    let width = read_u32_be(tkhd, width_off).unwrap_or(0) >> 16;
    let height = read_u32_be(tkhd, width_off + 4).unwrap_or(0) >> 16;

    let mdia = find_first_box_in_slice(trak, *b"mdia")?;
    let mdhd = find_first_box_in_slice(mdia, *b"mdhd")?;
    let mdhd_ver = *mdhd.first()?;
    let (timescale, _mdhd_dur, lang_off) = if mdhd_ver == 1 {
        (read_u32_be(mdhd, 20)?, read_u64_be(mdhd, 24)?, 32usize)
    } else {
        (read_u32_be(mdhd, 12)?, read_u32_be(mdhd, 16)? as u64, 20usize)
    };
    let language = [
        *mdhd.get(lang_off).unwrap_or(&0x55),
        *mdhd.get(lang_off + 1).unwrap_or(&0xC4),
    ];

    let hdlr = find_first_box_in_slice(mdia, *b"hdlr")?;
    let handler_type = hdlr.get(8..12)?;
    let media_type = match handler_type {
        b"vide" => TrackMediaType::Video,
        b"soun" => TrackMediaType::Audio,
        _ => TrackMediaType::Other,
    };
    let handler_name = if hdlr.len() > 24 {
        String::from_utf8_lossy(&hdlr[24..])
            .trim_end_matches('\0')
            .to_string()
    } else {
        String::new()
    };

    let minf = find_first_box_in_slice(mdia, *b"minf")?;
    let stbl = find_first_box_in_slice(minf, *b"stbl")?;

    let raw_stsd = find_first_box_in_slice(stbl, *b"stsd")?.to_vec();
    let codec_fourcc = if raw_stsd.len() >= 16 {
        String::from_utf8_lossy(&raw_stsd[12..16]).into_owned()
    } else {
        "unkn".to_string()
    };
    let raw_stsd_hash = fnv1a_64(&raw_stsd);

    let stsz_sizes = parse_stsz(find_first_box_in_slice(stbl, *b"stsz")?)?;
    let sample_count = stsz_sizes.len();
    let stts_deltas = parse_stts(find_first_box_in_slice(stbl, *b"stts")?, sample_count);
    let ctts_offsets = find_first_box_in_slice(stbl, *b"ctts")
        .map(|b| parse_ctts(b, sample_count))
        .unwrap_or_else(|| vec![0i32; sample_count]);
    let stss_box = find_first_box_in_slice(stbl, *b"stss");
    let keyframes = parse_stss(stss_box, sample_count, media_type);
    let chunk_offsets = if let Some(stco) = find_first_box_in_slice(stbl, *b"stco") {
        parse_stco(stco)?
    } else if let Some(co64) = find_first_box_in_slice(stbl, *b"co64") {
        parse_co64(co64)?
    } else {
        return None;
    };
    let stsc_entries = parse_stsc(find_first_box_in_slice(stbl, *b"stsc")?)?;
    let sample_offsets = compute_sample_offsets(&stsz_sizes, &chunk_offsets, &stsc_entries)?;

    let mut samples = Vec::with_capacity(sample_count);
    let mut dts_ticks = 0u64;
    let mut keyframe_count = 0usize;
    let mut gops: Vec<GopRange> = Vec::new();
    let mut max_end_ticks = 0i64;

    for i in 0..sample_count {
        let dur = *stts_deltas.get(i).unwrap_or(&0);
        let cto = *ctts_offsets.get(i).unwrap_or(&0);
        let pts_ticks = dts_ticks as i64 + cto as i64;
        let is_kf = keyframes[i];
        if is_kf {
            keyframe_count += 1;
            if media_type == TrackMediaType::Video {
                if let Some(last) = gops.last_mut() {
                    last.end_sample = i;
                    last.end_us = ticks_to_us(dts_ticks as i64, timescale);
                }
                gops.push(GopRange {
                    gop_index: gops.len(),
                    start_sample: i,
                    end_sample: sample_count,
                    start_us: ticks_to_us(dts_ticks as i64, timescale),
                    end_us: 0,
                });
            }
        }
        samples.push(SampleInfo {
            index: i as u32,
            dts_ticks,
            pts_ticks,
            dts_us: ticks_to_us(dts_ticks as i64, timescale),
            pts_us: ticks_to_us(pts_ticks, timescale),
            duration_ticks: dur,
            cto_ticks: cto,
            file_offset: sample_offsets[i],
            size: stsz_sizes[i],
            is_keyframe: is_kf,
        });
        dts_ticks = dts_ticks.saturating_add(dur as u64);
        max_end_ticks = max_end_ticks.max(dts_ticks as i64);
    }

    let duration_us = ticks_to_us(max_end_ticks, timescale);
    if let Some(last) = gops.last_mut() {
        last.end_sample = sample_count;
        last.end_us = duration_us;
    }

    let is_all_intra = sample_count > 0 && keyframe_count == sample_count;

    Some(TrackIndex {
        track_id,
        media_type,
        handler_name,
        timescale: timescale.max(1),
        duration_us,
        width,
        height,
        rotation_deg,
        tkhd_matrix,
        codec_fourcc,
        raw_stsd,
        raw_stsd_hash,
        language,
        sample_count,
        keyframe_count,
        is_all_intra,
        samples,
        gops,
    })
}

fn parse_stsz(b: &[u8]) -> Option<Vec<u32>> {
    let default_size = read_u32_be(b, 4)?;
    let count = read_u32_be(b, 8)? as usize;
    if default_size == 0 {
        let max_entries = b.len().saturating_sub(12) / 4;
        if count > max_entries {
            return None;
        }
    } else if count > 10_000_000 {
        return None;
    }
    let mut out = Vec::with_capacity(count);
    if default_size != 0 {
        out.resize(count, default_size);
    } else {
        for i in 0..count {
            out.push(read_u32_be(b, 12 + i * 4)?);
        }
    }
    Some(out)
}

fn parse_stts(b: &[u8], sample_count: usize) -> Vec<u32> {
    let Some(entry_count) = read_u32_be(b, 4) else {
        return vec![0; sample_count];
    };
    let mut out = Vec::with_capacity(sample_count);
    for i in 0..entry_count as usize {
        let base = 8 + i * 8;
        let (Some(cnt), Some(delta)) = (read_u32_be(b, base), read_u32_be(b, base + 4)) else {
            break;
        };
        let take = (cnt as usize).min(sample_count.saturating_sub(out.len()));
        out.extend(std::iter::repeat_n(delta, take));
    }
    while out.len() < sample_count {
        out.push(*out.last().unwrap_or(&0));
    }
    out
}

fn parse_ctts(b: &[u8], sample_count: usize) -> Vec<i32> {
    let version = b.first().copied().unwrap_or(0);
    let Some(entry_count) = read_u32_be(b, 4) else {
        return vec![0; sample_count];
    };
    let mut out = Vec::with_capacity(sample_count);
    for i in 0..entry_count as usize {
        let base = 8 + i * 8;
        let Some(cnt) = read_u32_be(b, base) else {
            break;
        };
        let cto = if version == 1 {
            read_i32_be(b, base + 4).unwrap_or(0)
        } else {
            read_u32_be(b, base + 4).unwrap_or(0) as i32
        };
        let take = (cnt as usize).min(sample_count.saturating_sub(out.len()));
        out.extend(std::iter::repeat_n(cto, take));
    }
    while out.len() < sample_count {
        out.push(0);
    }
    out
}

fn parse_stss(stss: Option<&[u8]>, sample_count: usize, media_type: TrackMediaType) -> Vec<bool> {
    if media_type != TrackMediaType::Video {
        return vec![true; sample_count];
    }
    let Some(b) = stss else {
        // Absence of stss means every video sample is a sync sample (all-intra).
        return vec![true; sample_count];
    };
    let Some(count) = read_u32_be(b, 4) else {
        return vec![true; sample_count];
    };
    let mut out = vec![false; sample_count];
    for i in 0..count as usize {
        if let Some(sample_num_1based) = read_u32_be(b, 8 + i * 4) {
            if let Some(idx) = sample_num_1based.checked_sub(1) {
                if (idx as usize) < sample_count {
                    out[idx as usize] = true;
                }
            }
        }
    }
    out
}

fn parse_stco(b: &[u8]) -> Option<Vec<u64>> {
    let count = read_u32_be(b, 4)? as usize;
    let max_entries = b.len().saturating_sub(8) / 4;
    if count > max_entries {
        return None;
    }
    let mut out = Vec::with_capacity(count);
    for i in 0..count {
        out.push(read_u32_be(b, 8 + i * 4)? as u64);
    }
    Some(out)
}

fn parse_co64(b: &[u8]) -> Option<Vec<u64>> {
    let count = read_u32_be(b, 4)? as usize;
    let max_entries = b.len().saturating_sub(8) / 8;
    if count > max_entries {
        return None;
    }
    let mut out = Vec::with_capacity(count);
    for i in 0..count {
        out.push(read_u64_be(b, 8 + i * 8)?);
    }
    Some(out)
}

fn parse_stsc(b: &[u8]) -> Option<Vec<(u32, u32)>> {
    let count = read_u32_be(b, 4)? as usize;
    let max_entries = b.len().saturating_sub(8) / 12;
    if count > max_entries {
        return None;
    }
    let mut out = Vec::with_capacity(count);
    for i in 0..count {
        let base = 8 + i * 12;
        let first_chunk = read_u32_be(b, base)?;
        let samples_per_chunk = read_u32_be(b, base + 4)?;
        out.push((first_chunk, samples_per_chunk));
    }
    Some(out)
}

fn compute_sample_offsets(
    stsz_sizes: &[u32],
    chunk_offsets: &[u64],
    stsc: &[(u32, u32)],
) -> Option<Vec<u64>> {
    let mut offsets = Vec::with_capacity(stsz_sizes.len());
    let mut sample_idx = 0usize;
    let mut stsc_idx = 0usize;

    for (chunk_i, &chunk_off) in chunk_offsets.iter().enumerate() {
        let chunk_num_1 = (chunk_i + 1) as u32;
        while stsc_idx + 1 < stsc.len() && stsc[stsc_idx + 1].0 <= chunk_num_1 {
            stsc_idx += 1;
        }
        let samples_in_chunk = stsc.get(stsc_idx)?.1 as usize;
        let mut cursor = chunk_off;
        for _ in 0..samples_in_chunk {
            if sample_idx >= stsz_sizes.len() {
                break;
            }
            offsets.push(cursor);
            cursor = cursor.saturating_add(stsz_sizes[sample_idx] as u64);
            sample_idx += 1;
        }
    }
    if offsets.len() < stsz_sizes.len() {
        return None;
    }
    Some(offsets)
}

/// Checks if two parsed MP4 files share compatible codecs and parameters for lossless concat.
pub fn can_lossless_concat(indices: &[MediaFileIndex]) -> Result<(), String> {
    if indices.is_empty() {
        return Err("No source clips provided".to_string());
    }
    if indices.len() == 1 {
        return Ok(());
    }
    let first = &indices[0];
    let first_v = first
        .primary_video()
        .ok_or_else(|| "First clip has no video track".to_string())?;
    let first_a = first.primary_audio();

    for (i, idx) in indices.iter().enumerate().skip(1) {
        let v = idx
            .primary_video()
            .ok_or_else(|| format!("Clip {} has no video track", i + 1))?;
        if v.codec_fourcc != first_v.codec_fourcc {
            return Err(format!(
                "Video codec mismatch between clip 1 ({}) and clip {} ({})",
                first_v.codec_fourcc,
                i + 1,
                v.codec_fourcc
            ));
        }
        if v.width != first_v.width || v.height != first_v.height {
            return Err(format!(
                "Resolution mismatch between clip 1 ({}x{}) and clip {} ({}x{})",
                first_v.width,
                first_v.height,
                i + 1,
                v.width,
                v.height
            ));
        }
        if v.timescale != first_v.timescale {
            return Err(format!(
                "Video timescale mismatch between clip 1 ({}) and clip {} ({})",
                first_v.timescale,
                i + 1,
                v.timescale
            ));
        }
        if v.tkhd_matrix != first_v.tkhd_matrix {
            return Err(format!(
                "Video rotation matrix mismatch between clip 1 ({}°) and clip {} ({}°)",
                first_v.rotation_deg,
                i + 1,
                v.rotation_deg
            ));
        }
        if v.raw_stsd_hash != first_v.raw_stsd_hash {
            return Err(format!(
                "Video decoder config (SPS/PPS/VPS) differs on clip {}",
                i + 1
            ));
        }
        match (first_a, idx.primary_audio()) {
            (Some(a0), Some(ai)) => {
                if a0.codec_fourcc != ai.codec_fourcc || a0.timescale != ai.timescale {
                    return Err(format!(
                        "Audio codec/sample-rate mismatch between clip 1 and clip {}",
                        i + 1
                    ));
                }
            }
            (None, None) => {}
            _ => {
                return Err(format!(
                    "Audio stream presence differs on clip {}",
                    i + 1
                ));
            }
        }
    }
    Ok(())
}

// Keep helper used by tests and downstream modules cleanly exported.
#[allow(dead_code)]
fn _unused_check() {
    let _ = read_u16_be;
}
