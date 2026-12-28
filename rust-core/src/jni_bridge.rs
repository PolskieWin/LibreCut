//! Panic-safe JNI bridge exposing `org.librecut.nativecore.NativeCore`.
//! Every method name is camelCase with zero underscores to prevent JNI symbol mangling bugs.

use std::collections::HashMap;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::{Mutex, OnceLock};

use jni::objects::{JClass, JFloatArray, JString};
use jni::sys::{jboolean, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

use crate::audio::dsp::{apply_eq_3band, apply_noise_gate, apply_voice_fx, normalize_loudness_lufs};
use crate::audio::waveform::{compute_waveform_peaks, detect_beats_us};
use crate::color::lut::builtin_lut_list;
use crate::isobmff::index::{parse_media_index, MediaFileIndex};
use crate::isobmff::lossless::{lossless_concat_mp4, lossless_cut_mp4, TimeRangeUs};
use crate::isobmff::smartcut::{analyze_lossless_report, plan_smart_cut};
use crate::renderer::probe::probe_gpu_backend;
use crate::timeline::evaluator::evaluate_scene;
use crate::timeline::model::{Project, VoiceFx};
use crate::timeline::srt::{parse_srt, write_srt, SrtEntry};
use crate::timeline::storage::{delete_project, list_projects, load_project, save_project_atomic};

fn get_str(env: &mut JNIEnv, s: &JString) -> Result<String, String> {
    env.get_string(s)
        .map(|js| js.into())
        .map_err(|e| format!("JNI string error: {}", e))
}

fn to_jstring(env: &mut JNIEnv, value: &str) -> jstring {
    env.new_string(value)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

fn json_ok<T: serde::Serialize>(value: &T) -> String {
    serde_json::to_string(value).unwrap_or_else(|e| format!("{{\"error\":\"{}\"}}", e))
}

fn json_err(msg: &str) -> String {
    serde_json::json!({ "error": msg }).to_string()
}

fn clear_pending_exception(env: &mut JNIEnv) {
    if env.exception_check().unwrap_or(false) {
        let _ = env.exception_clear();
    }
}

fn guard_json<F>(env: &mut JNIEnv, f: F) -> jstring
where
    F: FnOnce(&mut JNIEnv) -> String,
{
    let result = catch_unwind(AssertUnwindSafe(|| f(env)));
    clear_pending_exception(env);
    let out = match result {
        Ok(s) => s,
        Err(_) => json_err("Native Rust core panic caught safely"),
    };
    to_jstring(env, &out)
}

#[no_mangle]
pub extern "system" fn Java_org_librecut_nativecore_NativeCore_coreVersion<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jstring {
    guard_json(&mut env, |_| "2.0.0-mit".to_string())
}

#[no_mangle]
pub extern "system" fn Java_org_librecut_nativecore_NativeCore_probeGpu<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jstring {
    guard_json(&mut env, |_| json_ok(&probe_gpu_backend()))
}

#[no_mangle]
pub extern "system" fn Java_org_librecut_nativecore_NativeCore_listBuiltinLuts<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jstring {
    guard_json(&mut env, |_| json_ok(&builtin_lut_list()))
}

#[no_mangle]
pub extern "system" fn Java_org_librecut_nativecore_NativeCore_inspectMedia<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
) -> jstring {
    guard_json(&mut env, |env| {
        let p = match get_str(env, &path) {
            Ok(v) => v,
            Err(e) => return json_err(&e),
        };
        match parse_media_index(&p) {
            Ok(idx) => json_ok(&idx),
            Err(e) => json_err(&e.to_string()),
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_org_librecut_nativecore_NativeCore_losslessCut<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    src_path: JString<'local>,
    dst_path: JString<'local>,
    ranges_json: JString<'local>,
    snap_to_keyframe: jboolean,
) -> jstring {
    guard_json(&mut env, |env| {
        let src = match get_str(env, &src_path) {
            Ok(v) => v,
            Err(e) => return json_err(&e),
        };
        let dst = match get_str(env, &dst_path) {
            Ok(v) => v,
            Err(e) => return json_err(&e),
        };
        let rjson = match get_str(env, &ranges_json) {
            Ok(v) => v,
            Err(e) => return json_err(&e),
        };
        let ranges: Vec<TimeRangeUs> = match serde_json::from_str(&rjson) {
            Ok(r) => r,
            Err(e) => return json_err(&format!("Invalid ranges JSON: {}", e)),
        };
        match lossless_cut_mp4(&src, &dst, &ranges, snap_to_keyframe == JNI_TRUE) {
            Ok(stats) => json_ok(&stats),
            Err(e) => json_err(&e.to_string()),
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_org_librecut_nativecore_NativeCore_losslessConcat<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    src_paths_json: JString<'local>,
    dst_path: JString<'local>,
) -> jstring {
    guard_json(&mut env, |env| {
        let list_json = match get_str(env, &src_paths_json) {
            Ok(v) => v,
            Err(e) => return json_err(&e),
        };
        let dst = match get_str(env, &dst_path) {
            Ok(v) => v,
            Err(e) => return json_err(&e),
        };
        let paths: Vec<String> = match serde_json::from_str(&list_json) {
            Ok(p) => p,
            Err(e) => return json_err(&format!("Invalid paths JSON: {}", e)),
        };
        match lossless_concat_mp4(&paths, &dst) {
            Ok(stats) => json_ok(&stats),
            Err(e) => json_err(&e.to_string()),
        }
    })
}

fn media_index_cache() -> &'static Mutex<HashMap<String, (u64, MediaFileIndex)>> {
    static CACHE: OnceLock<Mutex<HashMap<String, (u64, MediaFileIndex)>>> = OnceLock::new();
    CACHE.get_or_init(|| Mutex::new(HashMap::new()))
}

fn index_project_media(project: &Project) -> HashMap<String, MediaFileIndex> {
    let mut map = HashMap::new();
    let cache = media_index_cache();
    for t in &project.tracks {
        for c in &t.clips {
            if c.source_path.is_empty() || map.contains_key(&c.source_path) {
                continue;
            }
            let file_size = std::fs::metadata(&c.source_path).map(|m| m.len()).unwrap_or(0);
            if file_size == 0 {
                continue;
            }
            if let Ok(guard) = cache.lock() {
                if let Some((cached_size, idx)) = guard.get(&c.source_path) {
                    if *cached_size == file_size {
                        map.insert(c.source_path.clone(), idx.clone());
                        continue;
                    }
                }
            }
            if let Ok(idx) = parse_media_index(&c.source_path) {
                if let Ok(mut guard) = cache.lock() {
                    if guard.len() > 64 {
                        guard.clear();
                    }
                    guard.insert(c.source_path.clone(), (file_size, idx.clone()));
                }
                map.insert(c.source_path.clone(), idx);
            }
        }
    }
    map
}

#[no_mangle]
pub extern "system" fn Java_org_librecut_nativecore_NativeCore_planSmartCut<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    project_json: JString<'local>,
) -> jstring {
    guard_json(&mut env, |env| {
        let pj = match get_str(env, &project_json) {
            Ok(v) => v,
            Err(e) => return json_err(&e),
        };
        let project: Project = match serde_json::from_str(&pj) {
            Ok(p) => p,
            Err(e) => return json_err(&format!("Invalid project JSON: {}", e)),
        };
        let indices = index_project_media(&project);
        json_ok(&plan_smart_cut(&project, &indices))
    })
}

#[no_mangle]
pub extern "system" fn Java_org_librecut_nativecore_NativeCore_analyzeLossless<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    project_json: JString<'local>,
) -> jstring {
    guard_json(&mut env, |env| {
        let pj = match get_str(env, &project_json) {
            Ok(v) => v,
            Err(e) => return json_err(&e),
        };
        let project: Project = match serde_json::from_str(&pj) {
            Ok(p) => p,
            Err(e) => return json_err(&format!("Invalid project JSON: {}", e)),
        };
        let indices = index_project_media(&project);
        json_ok(&analyze_lossless_report(&project, &indices))
    })
}

#[no_mangle]
pub extern "system" fn Java_org_librecut_nativecore_NativeCore_evaluateScene<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    project_json: JString<'local>,
    timestamp_us: jlong,
) -> jstring {
    guard_json(&mut env, |env| {
        let pj = match get_str(env, &project_json) {
            Ok(v) => v,
            Err(e) => return json_err(&e),
        };
        let project: Project = match serde_json::from_str(&pj) {
            Ok(p) => p,
            Err(e) => return json_err(&format!("Invalid project JSON: {}", e)),
        };
        json_ok(&evaluate_scene(&project, timestamp_us))
    })
}

#[no_mangle]
pub extern "system" fn Java_org_librecut_nativecore_NativeCore_saveProject<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    dir_path: JString<'local>,
    project_json: JString<'local>,
) -> jboolean {
    let ok = catch_unwind(AssertUnwindSafe(|| {
        let Ok(dir) = get_str(&mut env, &dir_path) else { return false };
        let Ok(pj) = get_str(&mut env, &project_json) else { return false };
        let Ok(project) = serde_json::from_str::<Project>(&pj) else { return false };
        save_project_atomic(dir, &project).is_ok()
    }))
    .unwrap_or(false);
    clear_pending_exception(&mut env);
    if ok { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_org_librecut_nativecore_NativeCore_loadProject<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    dir_path: JString<'local>,
    project_id: JString<'local>,
) -> jstring {
    guard_json(&mut env, |env| {
        let dir = match get_str(env, &dir_path) {
            Ok(v) => v,
            Err(e) => return json_err(&e),
        };
        let id = match get_str(env, &project_id) {
            Ok(v) => v,
            Err(e) => return json_err(&e),
        };
        match load_project(dir, &id) {
            Ok(p) => json_ok(&p),
            Err(e) => json_err(&e.to_string()),
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_org_librecut_nativecore_NativeCore_listProjects<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    dir_path: JString<'local>,
) -> jstring {
    guard_json(&mut env, |env| {
        let dir = match get_str(env, &dir_path) {
            Ok(v) => v,
            Err(e) => return json_err(&e),
        };
        match list_projects(dir) {
            Ok(list) => json_ok(&list),
            Err(e) => json_err(&e.to_string()),
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_org_librecut_nativecore_NativeCore_deleteProject<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    dir_path: JString<'local>,
    project_id: JString<'local>,
) -> jboolean {
    let ok = catch_unwind(AssertUnwindSafe(|| {
        let Ok(dir) = get_str(&mut env, &dir_path) else { return false };
        let Ok(id) = get_str(&mut env, &project_id) else { return false };
        delete_project(dir, &id).is_ok()
    }))
    .unwrap_or(false);
    clear_pending_exception(&mut env);
    if ok { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_org_librecut_nativecore_NativeCore_parseSrt<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    srt_text: JString<'local>,
) -> jstring {
    guard_json(&mut env, |env| {
        let txt = match get_str(env, &srt_text) {
            Ok(v) => v,
            Err(e) => return json_err(&e),
        };
        json_ok(&parse_srt(&txt))
    })
}

#[no_mangle]
pub extern "system" fn Java_org_librecut_nativecore_NativeCore_exportSrt<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    entries_json: JString<'local>,
) -> jstring {
    guard_json(&mut env, |env| {
        let ej = match get_str(env, &entries_json) {
            Ok(v) => v,
            Err(e) => return json_err(&e),
        };
        let entries: Vec<SrtEntry> = match serde_json::from_str(&ej) {
            Ok(v) => v,
            Err(e) => return json_err(&e.to_string()),
        };
        write_srt(&entries)
    })
}

#[no_mangle]
pub extern "system" fn Java_org_librecut_nativecore_NativeCore_extractWaveform<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    pcm_samples: JFloatArray<'local>,
    channels: jint,
    buckets: jint,
) -> jstring {
    guard_json(&mut env, |env| {
        let len = env.get_array_length(&pcm_samples).unwrap_or(0).max(0) as usize;
        if len == 0 || buckets <= 0 {
            return "[]".to_string();
        }
        let mut buf = vec![0.0f32; len];
        if env.get_float_array_region(&pcm_samples, 0, &mut buf).is_err() {
            return json_err("Failed to read PCM float array");
        }
        json_ok(&compute_waveform_peaks(&buf, channels.max(1) as usize, buckets as usize))
    })
}

#[no_mangle]
pub extern "system" fn Java_org_librecut_nativecore_NativeCore_detectBeats<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    pcm_samples: JFloatArray<'local>,
    channels: jint,
    sample_rate: jint,
) -> jstring {
    guard_json(&mut env, |env| {
        let len = env.get_array_length(&pcm_samples).unwrap_or(0).max(0) as usize;
        if len == 0 || sample_rate <= 0 {
            return "[]".to_string();
        }
        let mut buf = vec![0.0f32; len];
        if env.get_float_array_region(&pcm_samples, 0, &mut buf).is_err() {
            return json_err("Failed to read PCM float array");
        }
        json_ok(&detect_beats_us(&buf, channels.max(1) as usize, sample_rate as u32))
    })
}

#[no_mangle]
pub extern "system" fn Java_org_librecut_nativecore_NativeCore_processAudioDsp<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    pcm_samples: JFloatArray<'local>,
    channels: jint,
    sample_rate: jint,
    low_db: f32,
    mid_db: f32,
    high_db: f32,
    voice_fx_name: JString<'local>,
) -> jboolean {
    let ok = catch_unwind(AssertUnwindSafe(|| {
        let len = env.get_array_length(&pcm_samples).unwrap_or(0).max(0) as usize;
        if len == 0 {
            return true;
        }
        let mut buf = vec![0.0f32; len];
        if env.get_float_array_region(&pcm_samples, 0, &mut buf).is_err() {
            return false;
        }
        let fx_str = get_str(&mut env, &voice_fx_name).unwrap_or_else(|_| "none".to_string());
        let fx = match fx_str.as_str() {
            "deep" => VoiceFx::Deep,
            "chipmunk" => VoiceFx::Chipmunk,
            "robot" => VoiceFx::Robot,
            "echo" => VoiceFx::Echo,
            "phone" => VoiceFx::Phone,
            "megaphone" => VoiceFx::Megaphone,
            _ => VoiceFx::None,
        };
        let sr = sample_rate.max(8000) as f32;
        let ch = channels.max(1) as usize;
        apply_eq_3band(&mut buf, ch, sr, low_db, mid_db, high_db);
        apply_voice_fx(&mut buf, ch, sr, fx);
        env.set_float_array_region(&pcm_samples, 0, &buf).is_ok()
    }))
    .unwrap_or(false);
    clear_pending_exception(&mut env);
    if ok { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_org_librecut_nativecore_NativeCore_cleanAndNormalizeAudio<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    pcm_samples: JFloatArray<'local>,
    channels: jint,
    noise_reduce: f32,
    normalize_lufs: jboolean,
) -> jboolean {
    let ok = catch_unwind(AssertUnwindSafe(|| {
        let len = env.get_array_length(&pcm_samples).unwrap_or(0).max(0) as usize;
        if len == 0 {
            return true;
        }
        let mut buf = vec![0.0f32; len];
        if env.get_float_array_region(&pcm_samples, 0, &mut buf).is_err() {
            return false;
        }
        if noise_reduce > 0.01 {
            apply_noise_gate(&mut buf, channels.max(1) as usize, noise_reduce);
        }
        if normalize_lufs == JNI_TRUE {
            normalize_loudness_lufs(&mut buf, -14.0);
        }
        env.set_float_array_region(&pcm_samples, 0, &buf).is_ok()
    }))
    .unwrap_or(false);
    clear_pending_exception(&mut env);
    if ok { JNI_TRUE } else { JNI_FALSE }
}
