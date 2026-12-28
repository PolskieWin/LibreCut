pub mod audio;
pub mod color;
pub mod isobmff;
pub mod jni_bridge;
pub mod renderer;
pub mod timeline;

#[cfg(test)]
mod tests {
    use std::collections::HashMap;
    use std::fs::{self, File};
    use std::io::Write;
    use std::path::PathBuf;

    use crate::audio::dsp::{apply_eq_3band, apply_voice_fx};
    use crate::audio::mixer::{apply_fades, mix_buffers};
    use crate::audio::waveform::{compute_waveform_peaks, detect_beats_us};
    use crate::color::lut::{builtin_lut_list, generate_builtin_lut, parse_cube_lut};
    use crate::isobmff::atom::{write_box, write_full_box};
    use crate::isobmff::index::parse_media_index;
    use crate::isobmff::lossless::{lossless_concat_mp4, lossless_cut_mp4, TimeRangeUs};
    use crate::isobmff::smartcut::{plan_smart_cut, ExportStrategy};
    use crate::renderer::probe::probe_gpu_backend;
    use crate::renderer::uniforms::pack_composite_uniforms;
    use crate::timeline::commands::EditorSession;
    use crate::timeline::evaluator::evaluate_scene;
    use crate::timeline::keyframes::{eval_easing, evaluate_property};
    use crate::timeline::model::{
        EasingCurve, EffectType, Keyframe, KeyframeProperty, Project, TrackKind, VoiceFx,
    };
    use crate::timeline::speed::{effective_duration_us, timeline_to_source_offset_us};
    use crate::timeline::srt::{parse_srt, write_srt};
    use crate::timeline::storage::{list_projects, load_project, save_project_atomic};

    fn test_temp_dir(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("librecut_test_{}_{}", name, std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    /// Writes a spec-valid MP4 with 1 video track (avc1) + 1 audio track (mp4a), deterministic sample payloads.
    fn write_synthetic_mp4(path: &PathBuf, video_frames: usize, gop_size: usize, fps: u32, payload_tag: u8) {
        write_synthetic_mp4_rotated(path, video_frames, gop_size, fps, payload_tag, false);
    }

    fn write_synthetic_mp4_rotated(path: &PathBuf, video_frames: usize, gop_size: usize, fps: u32, payload_tag: u8, rotate_90: bool) {
        let v_timescale = 90_000u32;
        let v_delta = v_timescale / fps;
        let a_timescale = 48_000u32;
        let a_frames = (video_frames * 48) / fps as usize;
        let a_delta = 1000u32;

        let mut v_samples: Vec<Vec<u8>> = Vec::with_capacity(video_frames);
        let mut v_kfs: Vec<u32> = Vec::new();
        for i in 0..video_frames {
            let is_kf = i % gop_size == 0;
            if is_kf {
                v_kfs.push((i + 1) as u32);
            }
            let size = if is_kf { 64 } else { 32 };
            let mut data = vec![payload_tag; size];
            data[0] = (i & 0xFF) as u8;
            data[1] = if is_kf { 0x65 } else { 0x41 };
            v_samples.push(data);
        }

        let mut a_samples: Vec<Vec<u8>> = Vec::with_capacity(a_frames);
        for i in 0..a_frames {
            a_samples.push(vec![payload_tag ^ 0xA5, (i & 0xFF) as u8, 0x11, 0x22]);
        }

        let mut ftyp_p = Vec::new();
        ftyp_p.extend_from_slice(b"isom");
        ftyp_p.extend_from_slice(&0x200u32.to_be_bytes());
        ftyp_p.extend_from_slice(b"isomavc1mp41");
        let ftyp = write_box(b"ftyp", &ftyp_p);

        let build_moov_with = |v_offs: &[u32], a_offs: &[u32]| -> Vec<u8> {
            let dur_ms = (video_frames as u64 * 1000) / fps as u64;
            let mut mvhd = Vec::new();
            mvhd.extend_from_slice(&[0u8; 8]);
            mvhd.extend_from_slice(&1000u32.to_be_bytes());
            mvhd.extend_from_slice(&(dur_ms as u32).to_be_bytes());
            mvhd.extend_from_slice(&0x00010000u32.to_be_bytes());
            mvhd.extend_from_slice(&0x0100u16.to_be_bytes());
            mvhd.extend_from_slice(&[0u8; 10]);
            let mut mat = [0u8; 36];
            mat[0..4].copy_from_slice(&0x00010000u32.to_be_bytes());
            mat[16..20].copy_from_slice(&0x00010000u32.to_be_bytes());
            mat[32..36].copy_from_slice(&0x40000000u32.to_be_bytes());
            mvhd.extend_from_slice(&mat);
            mvhd.extend_from_slice(&[0u8; 24]);
            mvhd.extend_from_slice(&3u32.to_be_bytes());

            // Video trak
            let mut v_tkhd = Vec::new();
            v_tkhd.extend_from_slice(&[0u8; 8]);
            v_tkhd.extend_from_slice(&1u32.to_be_bytes());
            v_tkhd.extend_from_slice(&0u32.to_be_bytes());
            v_tkhd.extend_from_slice(&(dur_ms as u32).to_be_bytes());
            v_tkhd.extend_from_slice(&[0u8; 16]);
            let mut v_mat = mat;
            if rotate_90 {
                // 90-degree clockwise rotation matrix (a=0, b=+1.0, c=-1.0, d=0)
                v_mat[0..4].copy_from_slice(&0i32.to_be_bytes());
                v_mat[4..8].copy_from_slice(&0x00010000i32.to_be_bytes());
                v_mat[12..16].copy_from_slice(&(-0x00010000i32).to_be_bytes());
                v_mat[16..20].copy_from_slice(&0i32.to_be_bytes());
            }
            v_tkhd.extend_from_slice(&v_mat);
            v_tkhd.extend_from_slice(&(1080u32 << 16).to_be_bytes());
            v_tkhd.extend_from_slice(&(1920u32 << 16).to_be_bytes());

            let mut v_mdhd = Vec::new();
            v_mdhd.extend_from_slice(&[0u8; 8]);
            v_mdhd.extend_from_slice(&v_timescale.to_be_bytes());
            v_mdhd.extend_from_slice(&((video_frames as u32) * v_delta).to_be_bytes());
            v_mdhd.extend_from_slice(&[0x55, 0xC4, 0, 0]);

            let mut v_hdlr = vec![0u8; 4];
            v_hdlr.extend_from_slice(b"vide");
            v_hdlr.extend_from_slice(&[0u8; 12]);
            v_hdlr.extend_from_slice(b"VideoHandler\0");

            let mut v_stsd = vec![0u8; 8];
            v_stsd[7] = 1;
            let avc_entry = vec![0u8; 78];
            v_stsd.extend_from_slice(&write_box(b"avc1", &avc_entry));

            let mut v_stts = Vec::new();
            v_stts.extend_from_slice(&1u32.to_be_bytes());
            v_stts.extend_from_slice(&(video_frames as u32).to_be_bytes());
            v_stts.extend_from_slice(&v_delta.to_be_bytes());

            let mut v_stss = Vec::new();
            v_stss.extend_from_slice(&(v_kfs.len() as u32).to_be_bytes());
            for k in &v_kfs {
                v_stss.extend_from_slice(&k.to_be_bytes());
            }

            let mut v_stsc = Vec::new();
            v_stsc.extend_from_slice(&1u32.to_be_bytes());
            v_stsc.extend_from_slice(&1u32.to_be_bytes());
            v_stsc.extend_from_slice(&1u32.to_be_bytes());
            v_stsc.extend_from_slice(&1u32.to_be_bytes());

            let mut v_stsz = Vec::new();
            v_stsz.extend_from_slice(&0u32.to_be_bytes());
            v_stsz.extend_from_slice(&(video_frames as u32).to_be_bytes());
            for s in &v_samples {
                v_stsz.extend_from_slice(&(s.len() as u32).to_be_bytes());
            }

            let mut v_stco = Vec::new();
            v_stco.extend_from_slice(&(v_offs.len() as u32).to_be_bytes());
            for o in v_offs {
                v_stco.extend_from_slice(&o.to_be_bytes());
            }

            let mut v_stbl = Vec::new();
            v_stbl.extend_from_slice(&write_box(b"stsd", &v_stsd));
            v_stbl.extend_from_slice(&write_full_box(b"stts", 0, 0, &v_stts));
            v_stbl.extend_from_slice(&write_full_box(b"stss", 0, 0, &v_stss));
            v_stbl.extend_from_slice(&write_full_box(b"stsc", 0, 0, &v_stsc));
            v_stbl.extend_from_slice(&write_full_box(b"stsz", 0, 0, &v_stsz));
            v_stbl.extend_from_slice(&write_full_box(b"stco", 0, 0, &v_stco));

            let mut v_minf = Vec::new();
            v_minf.extend_from_slice(&write_full_box(b"vmhd", 0, 1, &[0u8; 8]));
            v_minf.extend_from_slice(&write_box(b"stbl", &v_stbl));

            let mut v_mdia = Vec::new();
            v_mdia.extend_from_slice(&write_full_box(b"mdhd", 0, 0, &v_mdhd));
            v_mdia.extend_from_slice(&write_full_box(b"hdlr", 0, 0, &v_hdlr));
            v_mdia.extend_from_slice(&write_box(b"minf", &v_minf));

            let mut v_trak = Vec::new();
            v_trak.extend_from_slice(&write_full_box(b"tkhd", 0, 3, &v_tkhd));
            v_trak.extend_from_slice(&write_box(b"mdia", &v_mdia));

            // Audio trak
            let mut a_tkhd = Vec::new();
            a_tkhd.extend_from_slice(&[0u8; 8]);
            a_tkhd.extend_from_slice(&2u32.to_be_bytes());
            a_tkhd.extend_from_slice(&0u32.to_be_bytes());
            a_tkhd.extend_from_slice(&(dur_ms as u32).to_be_bytes());
            a_tkhd.extend_from_slice(&[0u8; 12]);
            a_tkhd.extend_from_slice(&0x0100u16.to_be_bytes());
            a_tkhd.extend_from_slice(&0u16.to_be_bytes());
            a_tkhd.extend_from_slice(&mat);
            a_tkhd.extend_from_slice(&[0u8; 8]);

            let mut a_mdhd = Vec::new();
            a_mdhd.extend_from_slice(&[0u8; 8]);
            a_mdhd.extend_from_slice(&a_timescale.to_be_bytes());
            a_mdhd.extend_from_slice(&((a_frames as u32) * a_delta).to_be_bytes());
            a_mdhd.extend_from_slice(&[0x55, 0xC4, 0, 0]);

            let mut a_hdlr = vec![0u8; 4];
            a_hdlr.extend_from_slice(b"soun");
            a_hdlr.extend_from_slice(&[0u8; 12]);
            a_hdlr.extend_from_slice(b"SoundHandler\0");

            let mut a_stsd = vec![0u8; 8];
            a_stsd[7] = 1;
            a_stsd.extend_from_slice(&write_box(b"mp4a", &[0u8; 28]));

            let mut a_stts = Vec::new();
            a_stts.extend_from_slice(&1u32.to_be_bytes());
            a_stts.extend_from_slice(&(a_frames as u32).to_be_bytes());
            a_stts.extend_from_slice(&a_delta.to_be_bytes());

            let mut a_stsc = Vec::new();
            a_stsc.extend_from_slice(&1u32.to_be_bytes());
            a_stsc.extend_from_slice(&1u32.to_be_bytes());
            a_stsc.extend_from_slice(&1u32.to_be_bytes());
            a_stsc.extend_from_slice(&1u32.to_be_bytes());

            let mut a_stsz = Vec::new();
            a_stsz.extend_from_slice(&0u32.to_be_bytes());
            a_stsz.extend_from_slice(&(a_frames as u32).to_be_bytes());
            for s in &a_samples {
                a_stsz.extend_from_slice(&(s.len() as u32).to_be_bytes());
            }

            let mut a_stco = Vec::new();
            a_stco.extend_from_slice(&(a_offs.len() as u32).to_be_bytes());
            for o in a_offs {
                a_stco.extend_from_slice(&o.to_be_bytes());
            }

            let mut a_stbl = Vec::new();
            a_stbl.extend_from_slice(&write_box(b"stsd", &a_stsd));
            a_stbl.extend_from_slice(&write_full_box(b"stts", 0, 0, &a_stts));
            a_stbl.extend_from_slice(&write_full_box(b"stsc", 0, 0, &a_stsc));
            a_stbl.extend_from_slice(&write_full_box(b"stsz", 0, 0, &a_stsz));
            a_stbl.extend_from_slice(&write_full_box(b"stco", 0, 0, &a_stco));

            let mut a_minf = Vec::new();
            a_minf.extend_from_slice(&write_full_box(b"smhd", 0, 0, &[0u8; 4]));
            a_minf.extend_from_slice(&write_box(b"stbl", &a_stbl));

            let mut a_mdia = Vec::new();
            a_mdia.extend_from_slice(&write_full_box(b"mdhd", 0, 0, &a_mdhd));
            a_mdia.extend_from_slice(&write_full_box(b"hdlr", 0, 0, &a_hdlr));
            a_mdia.extend_from_slice(&write_box(b"minf", &a_minf));

            let mut a_trak = Vec::new();
            a_trak.extend_from_slice(&write_full_box(b"tkhd", 0, 3, &a_tkhd));
            a_trak.extend_from_slice(&write_box(b"mdia", &a_mdia));

            let mut mp = Vec::new();
            mp.extend_from_slice(&write_full_box(b"mvhd", 0, 0, &mvhd));
            mp.extend_from_slice(&write_box(b"trak", &v_trak));
            mp.extend_from_slice(&write_box(b"trak", &a_trak));
            write_box(b"moov", &mp)
        };

        let dummy_moov = build_moov_with(&vec![0u32; video_frames], &vec![0u32; a_frames]);
        let mut cursor = (ftyp.len() + dummy_moov.len() + 8) as u32;
        let mut v_offs = Vec::with_capacity(video_frames);
        for s in &v_samples {
            v_offs.push(cursor);
            cursor += s.len() as u32;
        }
        let mut a_offs = Vec::with_capacity(a_frames);
        for s in &a_samples {
            a_offs.push(cursor);
            cursor += s.len() as u32;
        }
        let final_moov = build_moov_with(&v_offs, &a_offs);

        let mut mdat_payload = Vec::new();
        for s in &v_samples {
            mdat_payload.extend_from_slice(s);
        }
        for s in &a_samples {
            mdat_payload.extend_from_slice(s);
        }
        let mdat = write_box(b"mdat", &mdat_payload);

        let mut f = File::create(path).unwrap();
        f.write_all(&ftyp).unwrap();
        f.write_all(&final_moov).unwrap();
        f.write_all(&mdat).unwrap();
    }

    #[test]
    fn test_isobmff_lossless_cut_preserves_payload_bytes() {
        let dir = test_temp_dir("lossless_cut");
        let src = dir.join("src.mp4");
        let dst = dir.join("cut.mp4");
        write_synthetic_mp4(&src, 120, 30, 30, 0x42);

        let idx = parse_media_index(&src).unwrap();
        let v = idx.primary_video().unwrap();
        assert_eq!(v.sample_count, 120);
        assert_eq!(v.keyframe_count, 4);
        assert_eq!(v.gops.len(), 4);

        // Cut GOP 1..3 (1s to 3s -> frames 30..90).
        let stats = lossless_cut_mp4(
            &src,
            &dst,
            &[TimeRangeUs { start_us: 1_000_000, end_us: 3_000_000 }],
            true,
        )
        .unwrap();
        assert!(stats.zero_reencode);
        assert_eq!(stats.video_samples_copied, 60);
        assert!(stats.audio_samples_copied > 0);

        let cut_idx = parse_media_index(&dst).unwrap();
        let cv = cut_idx.primary_video().unwrap();
        assert_eq!(cv.sample_count, 60);
        assert_eq!(cv.keyframe_count, 2);

        // Verify exact sample byte payload match (frame 30 of src == frame 0 of cut).
        let src_bytes = fs::read(&src).unwrap();
        let dst_bytes = fs::read(&dst).unwrap();
        let s30 = &v.samples[30];
        let d0 = &cv.samples[0];
        assert_eq!(
            &src_bytes[s30.file_offset as usize..(s30.file_offset + s30.size as u64) as usize],
            &dst_bytes[d0.file_offset as usize..(d0.file_offset + d0.size as u64) as usize]
        );
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn test_isobmff_lossless_concat() {
        let dir = test_temp_dir("concat");
        let a = dir.join("a.mp4");
        let b = dir.join("b.mp4");
        let out = dir.join("joined.mp4");
        write_synthetic_mp4(&a, 60, 30, 30, 0x11);
        write_synthetic_mp4(&b, 60, 30, 30, 0x22);

        let stats = lossless_concat_mp4(&[&a, &b], &out).unwrap();
        assert_eq!(stats.video_samples_copied, 120);
        let idx = parse_media_index(&out).unwrap();
        assert_eq!(idx.primary_video().unwrap().sample_count, 120);
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn test_smart_cut_planner_all_three_strategies() {
        let dir = test_temp_dir("smartcut");
        let src = dir.join("src.mp4");
        write_synthetic_mp4(&src, 180, 30, 30, 0x33); // 6s video, keyframes every 1s
        let idx = parse_media_index(&src).unwrap();
        let mut map = HashMap::new();
        map.insert(src.to_string_lossy().into_owned(), idx);

        // 1. Keyframe-aligned untouched clip -> PureLossless
        let mut session = EditorSession::new(Project::new("p1".into(), "Demo".into(), 100));
        let cid = session
            .add_media_clip(TrackKind::MainVideo, "uri".into(), src.to_string_lossy().into_owned(), "src.mp4".into(), 6_000_000, 0, 100)
            .unwrap();
        session.trim_clip(&cid, 1_000_000, 5_000_000, 101).unwrap();
        let plan_pure = plan_smart_cut(&session.project, &map);
        assert_eq!(plan_pure.strategy, ExportStrategy::PureLossless);
        assert!((plan_pure.lossless_copy_ratio - 1.0).abs() < 0.01);

        // 2. Mid-GOP cut (1.5s to 4.5s) -> SmartCut (edge GOPs re-encoded, 2.0s..4.0s copied = 2/3 = 66%)
        session.trim_clip(&cid, 1_500_000, 4_500_000, 102).unwrap();
        let plan_smart = plan_smart_cut(&session.project, &map);
        assert_eq!(plan_smart.strategy, ExportStrategy::SmartCut);
        assert_eq!(plan_smart.segments.len(), 3);
        assert!((plan_smart.lossless_copy_ratio - (2.0 / 3.0)).abs() < 0.05);

        // 3. Apply visual effect -> FullGpuRender
        let mut eff = session.project.tracks[0].clips[0].effect.clone();
        eff.effect_type = EffectType::Glitch;
        eff.intensity = 0.6;
        session.update_effect(&cid, eff, 103).unwrap();
        let plan_gpu = plan_smart_cut(&session.project, &map);
        assert_eq!(plan_gpu.strategy, ExportStrategy::FullGpuRender);
        assert!(!plan_gpu.reencode_reasons.is_empty());

        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn test_timeline_undo_redo_keyframes_speed_and_storage() {
        let dir = test_temp_dir("storage");
        let mut s = EditorSession::new(Project::new("proj_1".into(), "Cut".into(), 10));
        let cid = s
            .add_media_clip(TrackKind::MainVideo, "u".into(), "p".into(), "clip.mp4".into(), 10_000_000, 0, 11)
            .unwrap();
        let right_id = s.split_clip(&cid, 4_000_000, 12).unwrap();
        assert_eq!(s.project.tracks[0].clips.len(), 2);
        assert!(s.undo());
        assert_eq!(s.project.tracks[0].clips.len(), 1);
        assert!(s.redo());
        assert_eq!(s.project.tracks[0].clips[1].id, right_id);

        // Bezier keyframe check
        let kfs = vec![
            Keyframe { id: "k1".into(), property: KeyframeProperty::Scale, time_us: 0, value: 1.0, easing: EasingCurve::CubicBezier { x1: 0.4, y1: 0.0, x2: 0.2, y2: 1.0 } },
            Keyframe { id: "k2".into(), property: KeyframeProperty::Scale, time_us: 1_000_000, value: 2.0, easing: EasingCurve::Linear },
        ];
        let mid = evaluate_property(&kfs, KeyframeProperty::Scale, 500_000, 1.0);
        assert!(mid > 1.3 && mid < 1.9);
        assert!((eval_easing(EasingCurve::EaseInOut, 0.5) - 0.5).abs() < 0.01);

        // Speed curve integral mapping
        let mut sp = s.project.tracks[0].clips[0].speed.clone();
        sp.curve_preset = "hero".to_string();
        let eff_d = effective_duration_us(4_000_000, &sp);
        assert!(eff_d > 0);
        let mapped = timeline_to_source_offset_us(4_000_000, &sp, eff_d / 2);
        assert!(mapped > 0 && mapped < 4_000_000);

        // Scene evaluator + 32-float uniforms (8 vec4 matching composite.comp)
        let scene = evaluate_scene(&s.project, 500_000);
        assert_eq!(scene.video_layers.len(), 1);
        let u = pack_composite_uniforms(&scene.video_layers[0], 0.5);
        assert_eq!(u.len(), 32);

        // Atomic storage roundtrip
        save_project_atomic(&dir, &s.project).unwrap();
        let loaded = load_project(&dir, "proj_1").unwrap();
        assert_eq!(loaded.name, "Cut");
        let list = list_projects(&dir).unwrap();
        assert_eq!(list.len(), 1);

        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn test_srt_luts_audio_and_gpu_probe() {
        let srt = "1\n00:00:01,000 --> 00:00:03,500\nHello LibreCut\n\n2\n00:00:04,000 --> 00:00:06,000\nLossless\n";
        let entries = parse_srt(srt);
        assert_eq!(entries.len(), 2);
        assert_eq!(entries[0].start_us, 1_000_000);
        let exported = write_srt(&entries);
        assert!(exported.contains("Hello LibreCut"));

        assert_eq!(builtin_lut_list().len(), 13);
        let lut = generate_builtin_lut("teal_orange", 8).unwrap();
        assert_eq!(lut.data.len(), 8 * 8 * 8 * 3);
        let cube = "LUT_3D_SIZE 2\n0 0 0\n1 0 0\n0 1 0\n1 1 0\n0 0 1\n1 0 1\n0 1 1\n1 1 1\n";
        assert!(parse_cube_lut("t".into(), "T".into(), cube).is_ok());

        let mut pcm = vec![0.0f32; 48_000 * 2];
        for i in 0..48_000 {
            let amp = if (i % 12_000) < 800 { 0.9 } else { 0.05 };
            let v = amp * (i as f32 * 0.05).sin();
            pcm[i * 2] = v;
            pcm[i * 2 + 1] = v;
        }
        let peaks = compute_waveform_peaks(&pcm, 2, 32);
        assert_eq!(peaks.len(), 32);
        let beats = detect_beats_us(&pcm, 2, 48_000);
        assert!(!beats.is_empty());

        apply_eq_3band(&mut pcm, 2, 48_000.0, 3.0, -2.0, 4.0);
        apply_voice_fx(&mut pcm, 2, 48_000.0, VoiceFx::Echo);
        apply_fades(&mut pcm, 2, 48_000.0, 50_000, 50_000);
        let mixed = mix_buffers(&[(&pcm, 0.8)], pcm.len());
        assert_eq!(mixed.len(), pcm.len());

        let probe = probe_gpu_backend();
        assert!(!probe.reason.is_empty());

        // UTF-8 safe SRT timestamp parsing (must not panic)
        let utf8_srt = "1\n00:00:01,é00 --> 00:00:02,000\nSafe\n";
        let _ = parse_srt(utf8_srt);
    }

    #[test]
    fn test_rotation_matrix_preserved_and_nearest_keyframe_and_lut_none() {
        let dir = test_temp_dir("rot_and_kf");
        let src = dir.join("portrait.mp4");
        let dst = dir.join("portrait_cut.mp4");
        write_synthetic_mp4_rotated(&src, 120, 30, 30, 0x55, true);

        let src_idx = parse_media_index(&src).unwrap();
        assert_eq!(src_idx.primary_video().unwrap().rotation_deg, 90);

        // Cut slightly BEFORE keyframe at 1.0s (0.97s) -> must snap to 1.0s (frame 30), NOT 0.0s!
        let stats = lossless_cut_mp4(
            &src,
            &dst,
            &[TimeRangeUs { start_us: 970_000, end_us: 3_020_000 }],
            true,
        )
        .unwrap();
        assert_eq!(stats.video_samples_copied, 60);

        let cut_idx = parse_media_index(&dst).unwrap();
        assert_eq!(cut_idx.primary_video().unwrap().rotation_deg, 90);

        // lut_id = Some("none") with non-zero intensity must still be neutral (eligible for lossless)
        let mut session = EditorSession::new(Project::new("p_lut".into(), "Lut".into(), 1));
        let cid = session
            .add_media_clip(TrackKind::MainVideo, "u".into(), src.to_string_lossy().into_owned(), "p.mp4".into(), 4_000_000, 0, 2)
            .unwrap();
        let mut g = session.project.tracks[0].clips[0].color_grading.clone();
        g.lut_id = Some("none".to_string());
        g.lut_intensity = 0.8;
        assert!(g.is_neutral());
        session.update_color_grading(&cid, g, 3).unwrap();

        let mut map = HashMap::new();
        map.insert(src.to_string_lossy().into_owned(), src_idx);
        assert_eq!(plan_smart_cut(&session.project, &map).strategy, ExportStrategy::PureLossless);

        // Extra audio track must force FullGpuRender so audio is never silently dropped
        session
            .add_media_clip(TrackKind::Audio, "au".into(), "music.mp3".into(), "music.mp3".into(), 2_000_000, 0, 4)
            .unwrap();
        assert_eq!(plan_smart_cut(&session.project, &map).strategy, ExportStrategy::FullGpuRender);

        let _ = fs::remove_dir_all(dir);
    }
}
