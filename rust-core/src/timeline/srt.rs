//! Pure-Rust SRT subtitle parser and writer for local captions import/export.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SrtEntry {
    pub index: usize,
    pub start_us: i64,
    pub end_us: i64,
    pub text: String,
}

pub fn parse_srt(input: &str) -> Vec<SrtEntry> {
    let normalized = input.replace("\r\n", "\n");
    let mut entries = Vec::new();
    for block in normalized.split("\n\n") {
        let lines: Vec<&str> = block.lines().map(|l| l.trim()).filter(|l| !l.is_empty()).collect();
        if lines.len() < 2 {
            continue;
        }
        let (ts_line_idx, index) = if lines[0].contains("-->") {
            (0, entries.len() + 1)
        } else if lines.len() >= 3 && lines[1].contains("-->") {
            (1, lines[0].parse::<usize>().unwrap_or(entries.len() + 1))
        } else {
            continue;
        };
        let mut parts = lines[ts_line_idx].split("-->");
        let (Some(a), Some(b)) = (parts.next(), parts.next()) else {
            continue;
        };
        let (Some(start_us), Some(end_us)) = (parse_timestamp(a.trim()), parse_timestamp(b.trim())) else {
            continue;
        };
        let text = lines[ts_line_idx + 1..].join("\n");
        entries.push(SrtEntry {
            index,
            start_us,
            end_us: end_us.max(start_us + 100_000),
            text,
        });
    }
    entries
}

pub fn write_srt(entries: &[SrtEntry]) -> String {
    let mut out = String::new();
    for (i, e) in entries.iter().enumerate() {
        out.push_str(&format!(
            "{}\n{} --> {}\n{}\n\n",
            i + 1,
            format_timestamp(e.start_us),
            format_timestamp(e.end_us),
            e.text.trim()
        ));
    }
    out
}

fn parse_timestamp(s: &str) -> Option<i64> {
    let s = s.replace(',', ".");
    let mut hms_ms = s.split(':');
    let h: i64 = hms_ms.next()?.parse().ok()?;
    let m: i64 = hms_ms.next()?.parse().ok()?;
    let sec_part = hms_ms.next()?;
    let mut sec_ms = sec_part.split('.');
    let sec: i64 = sec_ms.next()?.parse().ok()?;
    let ms_str = sec_ms.next().unwrap_or("0");
    let ms_prefix: String = ms_str.chars().filter(|c| c.is_ascii_digit()).take(3).collect();
    let ms: i64 = format!("{:0<3}", ms_prefix).parse().ok()?;
    Some((h * 3600 + m * 60 + sec) * 1_000_000 + ms * 1_000)
}

fn format_timestamp(us: i64) -> String {
    let clamped = us.max(0);
    let total_ms = clamped / 1_000;
    let ms = total_ms % 1_000;
    let total_s = total_ms / 1_000;
    let s = total_s % 60;
    let total_m = total_s / 60;
    let m = total_m % 60;
    let h = total_m / 60;
    format!("{:02}:{:02}:{:02},{:03}", h, m, s, ms)
}
