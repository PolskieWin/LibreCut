//! Atomic project persistence (write temp file + fsync + rename).

use std::fs::{self, File};
use std::io::{self, Write};
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

use super::model::Project;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ProjectSummary {
    pub id: String,
    pub name: String,
    pub updated_at_ms: i64,
    pub duration_us: i64,
    pub clip_count: usize,
    pub aspect_ratio: String,
}

fn project_path(dir: &Path, id: &str) -> PathBuf {
    let safe: String = id
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || *c == '_' || *c == '-')
        .collect();
    dir.join(format!("{}.json", safe))
}

use std::sync::atomic::{AtomicU64, Ordering};

static TMP_SEQ: AtomicU64 = AtomicU64::new(1);

pub fn save_project_atomic<P: AsRef<Path>>(dir: P, project: &Project) -> io::Result<()> {
    let dir_ref = dir.as_ref();
    fs::create_dir_all(dir_ref)?;
    let target = project_path(dir_ref, &project.id);
    let seq = TMP_SEQ.fetch_add(1, Ordering::Relaxed);
    let tmp = target.with_extension(format!("json.{}.{}.tmp", std::process::id(), seq));
    let data = serde_json::to_vec_pretty(project)
        .map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))?;

    let write_res = (|| -> io::Result<()> {
        let mut f = File::create(&tmp)?;
        f.write_all(&data)?;
        f.sync_all()?;
        Ok(())
    })();
    if let Err(e) = write_res {
        let _ = fs::remove_file(&tmp);
        return Err(e);
    }
    fs::rename(&tmp, &target)?;
    Ok(())
}

pub fn load_project<P: AsRef<Path>>(dir: P, id: &str) -> io::Result<Project> {
    let path = project_path(dir.as_ref(), id);
    let bytes = fs::read(path)?;
    serde_json::from_slice(&bytes)
        .map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))
}

pub fn delete_project<P: AsRef<Path>>(dir: P, id: &str) -> io::Result<()> {
    let path = project_path(dir.as_ref(), id);
    if path.exists() {
        fs::remove_file(path)?;
    }
    Ok(())
}

pub fn list_projects<P: AsRef<Path>>(dir: P) -> io::Result<Vec<ProjectSummary>> {
    let dir_ref = dir.as_ref();
    if !dir_ref.exists() {
        return Ok(Vec::new());
    }
    let mut out = Vec::new();
    for entry in fs::read_dir(dir_ref)? {
        let entry = entry?;
        let path = entry.path();
        if path.extension().and_then(|e| e.to_str()) != Some("json") {
            continue;
        }
        if let Ok(bytes) = fs::read(&path) {
            if let Ok(p) = serde_json::from_slice::<Project>(&bytes) {
                let clip_count: usize = p.tracks.iter().map(|t| t.clips.len()).sum();
                let ar = serde_json::to_value(p.aspect_ratio)
                    .ok()
                    .and_then(|v| v.as_str().map(|s| s.to_string()))
                    .unwrap_or_else(|| "9:16".to_string());
                out.push(ProjectSummary {
                    id: p.id.clone(),
                    name: p.name.clone(),
                    updated_at_ms: p.updated_at_ms,
                    duration_us: p.total_duration_us(),
                    clip_count,
                    aspect_ratio: ar,
                });
            }
        }
    }
    out.sort_by(|a, b| b.updated_at_ms.cmp(&a.updated_at_ms));
    Ok(out)
}
