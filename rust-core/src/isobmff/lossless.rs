//! Pure-Rust zero-reencode lossless MP4 cutter and concatenator.
//! Outputs fast-start (`ftyp` + `moov` + `mdat`) files with 256 KB buffered stream copy.

use std::fs::File;
use std::io::{self, BufReader, BufWriter, Read, Seek, SeekFrom, Write};
use std::path::Path;

use serde::{Deserialize, Serialize};

use super::atom::{write_box, write_full_box};
use super::index::{
    can_lossless_concat, parse_media_index, ticks_to_us, us_to_ticks, MediaFileIndex, SampleInfo,
    TrackIndex, TrackMediaType,
};

const COPY_BUF_SIZE: usize = 256 * 1024;

#[derive(Debug, Clone, Copy, Serialize, Deserialize)]
pub struct TimeRangeUs {
    pub start_us: i64,
    pub end_us: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LosslessOutputStats {
    pub output_path: String,
    pub output_bytes: u64,
    pub video_samples_copied: usize,
    pub audio_samples_copied: usize,
    pub duration_us: i64,
    pub zero_reencode: bool,
}

struct OutputSample {
    source_idx: usize,
    file_offset: u64,
    size: u32,
    duration_ticks: u32,
    cto_ticks: i32,
    is_keyframe: bool,
}

struct OutputTrack {
    meta: TrackIndex,
    samples: Vec<OutputSample>,
    has_cto: bool,
}

/// Cuts one or more time ranges from `src_path` into `dst_path` without re-encoding.
pub fn lossless_cut_mp4<P: AsRef<Path>, Q: AsRef<Path>>(
    src_path: P,
    dst_path: Q,
    ranges_us: &[TimeRangeUs],
    snap_to_keyframe: bool,
) -> io::Result<LosslessOutputStats> {
    if ranges_us.is_empty() {
        return Err(io::Error::new(io::ErrorKind::InvalidInput, "no time ranges specified"));
    }
    let idx = parse_media_index(&src_path)?;
    let primary_video = idx
        .primary_video()
        .ok_or_else(|| io::Error::new(io::ErrorKind::InvalidData, "source has no video track"))?;

    let mut out_video = OutputTrack {
        meta: primary_video.clone(),
        samples: Vec::new(),
        has_cto: false,
    };
    let mut out_audio = idx.primary_audio().map(|a| OutputTrack {
        meta: a.clone(),
        samples: Vec::new(),
        has_cto: false,
    });

    for range in ranges_us {
        if range.end_us <= range.start_us {
            continue;
        }
        let (v_start, v_end) = primary_video.sample_range_for_time(range.start_us, range.end_us, snap_to_keyframe);
        if v_start >= v_end {
            continue;
        }
        let actual_start_us = primary_video.samples[v_start].dts_us;
        let last_v = &primary_video.samples[v_end - 1];
        let actual_end_us = last_v.dts_us + ticks_to_us(last_v.duration_ticks as i64, primary_video.timescale);

        push_samples(&mut out_video, 0, &primary_video.samples[v_start..v_end]);

        if let (Some(src_a), Some(dst_a)) = (idx.primary_audio(), out_audio.as_mut()) {
            let (a_start, a_end) = src_a.sample_range_for_time(actual_start_us, actual_end_us, false);
            if a_start < a_end {
                push_samples(dst_a, 0, &src_a.samples[a_start..a_end]);
            }
        }
    }

    if out_video.samples.is_empty() {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "selected range contains zero video samples"));
    }

    let mut tracks = vec![out_video];
    if let Some(a) = out_audio {
        if !a.samples.is_empty() {
            tracks.push(a);
        }
    }

    write_fast_start_mp4(&[idx], &mut tracks, dst_path)
}

/// Concatenates multiple codec-compatible MP4 files into one fast-start MP4 with zero re-encoding.
pub fn lossless_concat_mp4<P: AsRef<Path>, Q: AsRef<Path>>(
    src_paths: &[P],
    dst_path: Q,
) -> io::Result<LosslessOutputStats> {
    if src_paths.is_empty() {
        return Err(io::Error::new(io::ErrorKind::InvalidInput, "no source paths provided"));
    }
    let mut indices = Vec::with_capacity(src_paths.len());
    for p in src_paths {
        indices.push(parse_media_index(p)?);
    }
    can_lossless_concat(&indices)
        .map_err(|msg| io::Error::new(io::ErrorKind::InvalidData, msg))?;

    let first = &indices[0];
    let mut out_video = OutputTrack {
        meta: first.primary_video().unwrap().clone(),
        samples: Vec::new(),
        has_cto: false,
    };
    let mut out_audio = first.primary_audio().map(|a| OutputTrack {
        meta: a.clone(),
        samples: Vec::new(),
        has_cto: false,
    });

    for (src_i, idx) in indices.iter().enumerate() {
        if let Some(v) = idx.primary_video() {
            push_samples(&mut out_video, src_i, &v.samples);
        }
        if let (Some(a), Some(dst_a)) = (idx.primary_audio(), out_audio.as_mut()) {
            push_samples(dst_a, src_i, &a.samples);
        }
    }

    let mut tracks = vec![out_video];
    if let Some(a) = out_audio {
        if !a.samples.is_empty() {
            tracks.push(a);
        }
    }

    write_fast_start_mp4(&indices, &mut tracks, dst_path)
}

fn push_samples(dst: &mut OutputTrack, source_idx: usize, src_samples: &[SampleInfo]) {
    for s in src_samples {
        if s.cto_ticks != 0 {
            dst.has_cto = true;
        }
        dst.samples.push(OutputSample {
            source_idx,
            file_offset: s.file_offset,
            size: s.size,
            duration_ticks: s.duration_ticks,
            cto_ticks: s.cto_ticks,
            is_keyframe: s.is_keyframe,
        });
    }
}

fn write_fast_start_mp4<Q: AsRef<Path>>(
    sources: &[MediaFileIndex],
    tracks: &mut [OutputTrack],
    dst_path: Q,
) -> io::Result<LosslessOutputStats> {
    let ftyp_payload = if !sources[0].raw_ftyp_payload.is_empty() {
        sources[0].raw_ftyp_payload.clone()
    } else {
        let mut p = Vec::with_capacity(16);
        p.extend_from_slice(b"isom");
        p.extend_from_slice(&0x00000200u32.to_be_bytes());
        p.extend_from_slice(b"isomiso2avc1mp41");
        p
    };
    let ftyp_box = write_box(b"ftyp", &ftyp_payload);

    let mdat_payload_size: u64 = tracks
        .iter()
        .flat_map(|t| t.samples.iter())
        .map(|s| s.size as u64)
        .sum();
    let mdat_header_len: u64 = if mdat_payload_size + 8 > u32::MAX as u64 { 16 } else { 8 };

    // First pass builds moov with placeholder zero offsets so we know exact moov size before deciding stco vs co64.
    let placeholder_offsets: Vec<Vec<u64>> = tracks
        .iter()
        .map(|t| vec![0u64; t.samples.len()])
        .collect();
    let mvhd_timescale = sources[0].mvhd_timescale.max(1000);
    let moov_stco_probe = build_moov(tracks, &placeholder_offsets, mvhd_timescale, false);
    let use_co64 = (ftyp_box.len() as u64 + moov_stco_probe.len() as u64 + mdat_header_len + mdat_payload_size) > u32::MAX as u64;
    let moov_placeholder = if use_co64 {
        build_moov(tracks, &placeholder_offsets, mvhd_timescale, true)
    } else {
        moov_stco_probe
    };
    let mdat_payload_start = ftyp_box.len() as u64 + moov_placeholder.len() as u64 + mdat_header_len;

    // Assign final absolute file offsets using interleaved ~0.5s groups so playback doesn't seek-thrash.
    let mut write_order: Vec<(usize, usize, u64)> = Vec::new(); // (track_i, sample_i, approx_dts_us)
    for (ti, t) in tracks.iter().enumerate() {
        let mut ticks = 0u64;
        for (si, s) in t.samples.iter().enumerate() {
            let dts_us = ticks_to_us(ticks as i64, t.meta.timescale).max(0) as u64;
            write_order.push((ti, si, dts_us));
            ticks = ticks.saturating_add(s.duration_ticks as u64);
        }
    }
    const INTERLEAVE_BUCKET_US: u64 = 500_000;
    write_order.sort_by_key(|&(ti, si, dts_us)| (dts_us / INTERLEAVE_BUCKET_US, ti, si));

    let mut final_offsets: Vec<Vec<u64>> = tracks.iter().map(|t| vec![0u64; t.samples.len()]).collect();
    let mut cursor = mdat_payload_start;
    for &(ti, si, _) in &write_order {
        final_offsets[ti][si] = cursor;
        cursor = cursor.saturating_add(tracks[ti].samples[si].size as u64);
    }

    let moov_final = build_moov(tracks, &final_offsets, mvhd_timescale, use_co64);
    if moov_placeholder.len() != moov_final.len() {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "moov size mismatch during fast-start offset patch"));
    }

    let out_file = File::create(&dst_path)?;
    let mut writer = BufWriter::with_capacity(COPY_BUF_SIZE, out_file);
    writer.write_all(&ftyp_box)?;
    writer.write_all(&moov_final)?;

    // Write mdat header.
    if mdat_header_len == 16 {
        writer.write_all(&1u32.to_be_bytes())?;
        writer.write_all(b"mdat")?;
        writer.write_all(&(mdat_payload_size + 16).to_be_bytes())?;
    } else {
        writer.write_all(&((mdat_payload_size + 8) as u32).to_be_bytes())?;
        writer.write_all(b"mdat")?;
    }

    // Open readers once and stream-copy sample payloads verbatim in interleaved order.
    let mut readers: Vec<BufReader<File>> = Vec::with_capacity(sources.len());
    for s in sources {
        readers.push(BufReader::with_capacity(COPY_BUF_SIZE, File::open(&s.path)?));
    }

    let mut copy_buf = vec![0u8; COPY_BUF_SIZE];
    let mut video_samples_copied = 0usize;
    let mut audio_samples_copied = 0usize;

    for &(ti, si, _) in &write_order {
        let s = &tracks[ti].samples[si];
        let r = &mut readers[s.source_idx];
        r.seek(SeekFrom::Start(s.file_offset))?;
        let mut remaining = s.size as usize;
        while remaining > 0 {
            let to_read = remaining.min(copy_buf.len());
            r.read_exact(&mut copy_buf[..to_read])?;
            writer.write_all(&copy_buf[..to_read])?;
            remaining -= to_read;
        }
        match tracks[ti].meta.media_type {
            TrackMediaType::Video => video_samples_copied += 1,
            TrackMediaType::Audio => audio_samples_copied += 1,
            TrackMediaType::Other => {}
        }
    }

    writer.flush()?;
    let output_bytes = ftyp_box.len() as u64 + moov_final.len() as u64 + mdat_header_len + mdat_payload_size;
    let duration_us = tracks
        .iter()
        .map(|t| {
            let ticks: u64 = t.samples.iter().map(|s| s.duration_ticks as u64).sum();
            ticks_to_us(ticks as i64, t.meta.timescale)
        })
        .max()
        .unwrap_or(0);

    Ok(LosslessOutputStats {
        output_path: dst_path.as_ref().to_string_lossy().into_owned(),
        output_bytes,
        video_samples_copied,
        audio_samples_copied,
        duration_us,
        zero_reencode: true,
    })
}

fn build_moov(
    tracks: &[OutputTrack],
    sample_offsets: &[Vec<u64>],
    mvhd_timescale: u32,
    use_co64: bool,
) -> Vec<u8> {
    let max_duration_us = tracks
        .iter()
        .map(|t| {
            let ticks: u64 = t.samples.iter().map(|s| s.duration_ticks as u64).sum();
            ticks_to_us(ticks as i64, t.meta.timescale)
        })
        .max()
        .unwrap_or(0);
    let mvhd_duration = us_to_ticks(max_duration_us, mvhd_timescale);
    let next_track_id = (tracks.len() as u32) + 1;

    let mut moov_payload = Vec::new();
    moov_payload.extend_from_slice(&build_mvhd(mvhd_timescale, mvhd_duration, next_track_id));

    for (i, t) in tracks.iter().enumerate() {
        let track_id = (i as u32) + 1;
        let track_ticks: u64 = t.samples.iter().map(|s| s.duration_ticks as u64).sum();
        let track_dur_us = ticks_to_us(track_ticks as i64, t.meta.timescale);
        let tkhd_dur = us_to_ticks(track_dur_us, mvhd_timescale);
        moov_payload.extend_from_slice(&build_trak(
            t,
            track_id,
            tkhd_dur,
            track_ticks,
            &sample_offsets[i],
            use_co64,
        ));
    }

    write_box(b"moov", &moov_payload)
}

fn build_mvhd(timescale: u32, duration: u64, next_track_id: u32) -> Vec<u8> {
    let use_v1 = duration > u32::MAX as u64;
    let mut b = Vec::with_capacity(if use_v1 { 108 } else { 96 });
    if use_v1 {
        b.extend_from_slice(&0u64.to_be_bytes()); // creation time
        b.extend_from_slice(&0u64.to_be_bytes()); // modification time
        b.extend_from_slice(&timescale.to_be_bytes());
        b.extend_from_slice(&duration.to_be_bytes());
    } else {
        b.extend_from_slice(&0u32.to_be_bytes()); // creation time
        b.extend_from_slice(&0u32.to_be_bytes()); // modification time
        b.extend_from_slice(&timescale.to_be_bytes());
        b.extend_from_slice(&(duration as u32).to_be_bytes());
    }
    b.extend_from_slice(&0x00010000u32.to_be_bytes()); // rate 1.0
    b.extend_from_slice(&0x0100u16.to_be_bytes()); // volume 1.0
    b.extend_from_slice(&[0u8; 10]); // reserved
    b.extend_from_slice(&identity_matrix());
    b.extend_from_slice(&[0u8; 24]); // pre_defined
    b.extend_from_slice(&next_track_id.to_be_bytes());
    write_full_box(b"mvhd", if use_v1 { 1 } else { 0 }, 0, &b)
}

fn build_trak(
    t: &OutputTrack,
    track_id: u32,
    tkhd_duration: u64,
    mdhd_duration: u64,
    offsets: &[u64],
    use_co64: bool,
) -> Vec<u8> {
    let mut trak_payload = Vec::new();
    trak_payload.extend_from_slice(&build_tkhd(&t.meta, track_id, tkhd_duration));
    trak_payload.extend_from_slice(&build_mdia(t, mdhd_duration, offsets, use_co64));
    write_box(b"trak", &trak_payload)
}

fn build_tkhd(meta: &TrackIndex, track_id: u32, duration: u64) -> Vec<u8> {
    let use_v1 = duration > u32::MAX as u64;
    let mut b = Vec::with_capacity(if use_v1 { 92 } else { 80 });
    if use_v1 {
        b.extend_from_slice(&0u64.to_be_bytes()); // creation
        b.extend_from_slice(&0u64.to_be_bytes()); // modification
        b.extend_from_slice(&track_id.to_be_bytes());
        b.extend_from_slice(&0u32.to_be_bytes()); // reserved
        b.extend_from_slice(&duration.to_be_bytes());
    } else {
        b.extend_from_slice(&0u32.to_be_bytes()); // creation
        b.extend_from_slice(&0u32.to_be_bytes()); // modification
        b.extend_from_slice(&track_id.to_be_bytes());
        b.extend_from_slice(&0u32.to_be_bytes()); // reserved
        b.extend_from_slice(&(duration as u32).to_be_bytes());
    }
    b.extend_from_slice(&[0u8; 8]); // reserved
    b.extend_from_slice(&0u16.to_be_bytes()); // layer
    b.extend_from_slice(&0u16.to_be_bytes()); // alternate_group
    let vol: u16 = if meta.media_type == TrackMediaType::Audio { 0x0100 } else { 0 };
    b.extend_from_slice(&vol.to_be_bytes());
    b.extend_from_slice(&0u16.to_be_bytes()); // reserved
    // Preserve original display/rotation matrix so portrait phone videos stay upright.
    b.extend_from_slice(&meta.tkhd_matrix);
    b.extend_from_slice(&(meta.width << 16).to_be_bytes());
    b.extend_from_slice(&(meta.height << 16).to_be_bytes());
    write_full_box(b"tkhd", if use_v1 { 1 } else { 0 }, 0x03, &b)
}

fn build_mdia(t: &OutputTrack, mdhd_duration: u64, offsets: &[u64], use_co64: bool) -> Vec<u8> {
    let use_v1 = mdhd_duration > u32::MAX as u64;
    let mut mdhd = Vec::with_capacity(if use_v1 { 32 } else { 20 });
    if use_v1 {
        mdhd.extend_from_slice(&0u64.to_be_bytes());
        mdhd.extend_from_slice(&0u64.to_be_bytes());
        mdhd.extend_from_slice(&t.meta.timescale.to_be_bytes());
        mdhd.extend_from_slice(&mdhd_duration.to_be_bytes());
    } else {
        mdhd.extend_from_slice(&0u32.to_be_bytes());
        mdhd.extend_from_slice(&0u32.to_be_bytes());
        mdhd.extend_from_slice(&t.meta.timescale.to_be_bytes());
        mdhd.extend_from_slice(&(mdhd_duration as u32).to_be_bytes());
    }
    mdhd.extend_from_slice(&t.meta.language);
    mdhd.extend_from_slice(&0u16.to_be_bytes());

    let handler = match t.meta.media_type {
        TrackMediaType::Video => b"vide",
        TrackMediaType::Audio => b"soun",
        TrackMediaType::Other => b"hint",
    };
    let mut hdlr = Vec::with_capacity(32);
    hdlr.extend_from_slice(&0u32.to_be_bytes()); // pre_defined
    hdlr.extend_from_slice(handler);
    hdlr.extend_from_slice(&[0u8; 12]); // reserved
    let name = if t.meta.handler_name.is_empty() {
        "LibreCut"
    } else {
        &t.meta.handler_name
    };
    hdlr.extend_from_slice(name.as_bytes());
    hdlr.push(0);

    let mut minf_payload = Vec::new();
    match t.meta.media_type {
        TrackMediaType::Video => {
            minf_payload.extend_from_slice(&write_full_box(b"vmhd", 0, 1, &[0u8; 8]));
        }
        TrackMediaType::Audio => {
            minf_payload.extend_from_slice(&write_full_box(b"smhd", 0, 0, &[0u8; 4]));
        }
        TrackMediaType::Other => {
            minf_payload.extend_from_slice(&write_full_box(b"nmhd", 0, 0, &[]));
        }
    }

    let mut dref_body = Vec::with_capacity(16);
    dref_body.extend_from_slice(&1u32.to_be_bytes());
    dref_body.extend_from_slice(&write_full_box(b"url ", 0, 1, &[]));
    let dinf = write_box(b"dinf", &write_full_box(b"dref", 0, 0, &dref_body));
    minf_payload.extend_from_slice(&dinf);

    minf_payload.extend_from_slice(&build_stbl(t, offsets, use_co64));

    let mut mdia_payload = Vec::new();
    mdia_payload.extend_from_slice(&write_full_box(b"mdhd", if use_v1 { 1 } else { 0 }, 0, &mdhd));
    mdia_payload.extend_from_slice(&write_full_box(b"hdlr", 0, 0, &hdlr));
    mdia_payload.extend_from_slice(&write_box(b"minf", &minf_payload));
    write_box(b"mdia", &mdia_payload)
}

fn build_stbl(t: &OutputTrack, offsets: &[u64], use_co64: bool) -> Vec<u8> {
    let mut p = Vec::new();
    p.extend_from_slice(&write_box(b"stsd", &t.meta.raw_stsd));

    // stts (run-length encoded)
    let mut stts_runs: Vec<(u32, u32)> = Vec::new();
    for s in &t.samples {
        if let Some(last) = stts_runs.last_mut() {
            if last.1 == s.duration_ticks {
                last.0 += 1;
                continue;
            }
        }
        stts_runs.push((1, s.duration_ticks));
    }
    let mut stts = Vec::with_capacity(4 + stts_runs.len() * 8);
    stts.extend_from_slice(&(stts_runs.len() as u32).to_be_bytes());
    for (cnt, delta) in stts_runs {
        stts.extend_from_slice(&cnt.to_be_bytes());
        stts.extend_from_slice(&delta.to_be_bytes());
    }
    p.extend_from_slice(&write_full_box(b"stts", 0, 0, &stts));

    // ctts (only when any sample has non-zero composition time offset)
    if t.has_cto {
        let mut ctts_runs: Vec<(u32, i32)> = Vec::new();
        for s in &t.samples {
            if let Some(last) = ctts_runs.last_mut() {
                if last.1 == s.cto_ticks {
                    last.0 += 1;
                    continue;
                }
            }
            ctts_runs.push((1, s.cto_ticks));
        }
        let version = if t.samples.iter().any(|s| s.cto_ticks < 0) { 1u8 } else { 0u8 };
        let mut ctts = Vec::with_capacity(4 + ctts_runs.len() * 8);
        ctts.extend_from_slice(&(ctts_runs.len() as u32).to_be_bytes());
        for (cnt, off) in ctts_runs {
            ctts.extend_from_slice(&cnt.to_be_bytes());
            ctts.extend_from_slice(&off.to_be_bytes());
        }
        p.extend_from_slice(&write_full_box(b"ctts", version, 0, &ctts));
    }

    // stss (video sync samples only)
    if t.meta.media_type == TrackMediaType::Video {
        let kfs: Vec<u32> = t
            .samples
            .iter()
            .enumerate()
            .filter_map(|(i, s)| if s.is_keyframe { Some((i as u32) + 1) } else { None })
            .collect();
        let mut stss = Vec::with_capacity(4 + kfs.len() * 4);
        stss.extend_from_slice(&(kfs.len() as u32).to_be_bytes());
        for k in kfs {
            stss.extend_from_slice(&k.to_be_bytes());
        }
        p.extend_from_slice(&write_full_box(b"stss", 0, 0, &stss));
    }

    // stsc (1 sample per chunk for exact random access & simple rebuild)
    let mut stsc = Vec::with_capacity(16);
    stsc.extend_from_slice(&1u32.to_be_bytes());
    stsc.extend_from_slice(&1u32.to_be_bytes()); // first_chunk
    stsc.extend_from_slice(&1u32.to_be_bytes()); // samples_per_chunk
    stsc.extend_from_slice(&1u32.to_be_bytes()); // sample_description_index
    p.extend_from_slice(&write_full_box(b"stsc", 0, 0, &stsc));

    // stsz
    let mut stsz = Vec::with_capacity(8 + t.samples.len() * 4);
    stsz.extend_from_slice(&0u32.to_be_bytes()); // variable sample sizes
    stsz.extend_from_slice(&(t.samples.len() as u32).to_be_bytes());
    for s in &t.samples {
        stsz.extend_from_slice(&s.size.to_be_bytes());
    }
    p.extend_from_slice(&write_full_box(b"stsz", 0, 0, &stsz));

    // stco or co64
    if use_co64 {
        let mut co64 = Vec::with_capacity(4 + offsets.len() * 8);
        co64.extend_from_slice(&(offsets.len() as u32).to_be_bytes());
        for &o in offsets {
            co64.extend_from_slice(&o.to_be_bytes());
        }
        p.extend_from_slice(&write_full_box(b"co64", 0, 0, &co64));
    } else {
        let mut stco = Vec::with_capacity(4 + offsets.len() * 4);
        stco.extend_from_slice(&(offsets.len() as u32).to_be_bytes());
        for &o in offsets {
            stco.extend_from_slice(&(o as u32).to_be_bytes());
        }
        p.extend_from_slice(&write_full_box(b"stco", 0, 0, &stco));
    }

    write_box(b"stbl", &p)
}

fn identity_matrix() -> [u8; 36] {
    let mut m = [0u8; 36];
    m[0..4].copy_from_slice(&0x00010000u32.to_be_bytes());
    m[16..20].copy_from_slice(&0x00010000u32.to_be_bytes());
    m[32..36].copy_from_slice(&0x40000000u32.to_be_bytes());
    m
}
