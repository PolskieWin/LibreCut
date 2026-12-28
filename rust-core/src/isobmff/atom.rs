//! Streaming ISOBMFF (MP4 / MOV) box reader & writer helpers.

use std::io::{self, Read, Seek, SeekFrom};

/// Parsed ISOBMFF box header.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct BoxHeader {
    pub fourcc: [u8; 4],
    /// Byte offset where this box starts in the file or parent slice.
    pub start: u64,
    /// Byte offset where the payload starts (after header).
    pub payload_start: u64,
    /// Total box size including header.
    pub total_size: u64,
}

impl BoxHeader {
    pub fn end(&self) -> u64 {
        self.start.saturating_add(self.total_size)
    }

    pub fn payload_size(&self) -> u64 {
        self.end().saturating_sub(self.payload_start)
    }

    pub fn fourcc_str(&self) -> String {
        String::from_utf8_lossy(&self.fourcc).into_owned()
    }
}

/// Reads a single box header starting at the current stream position within `limit_end`.
pub fn read_box_header<R: Read + Seek>(reader: &mut R, limit_end: u64) -> io::Result<Option<BoxHeader>> {
    let start = reader.stream_position()?;
    if start >= limit_end || limit_end - start < 8 {
        return Ok(None);
    }

    let mut hdr = [0u8; 8];
    reader.read_exact(&mut hdr)?;
    let size32 = u32::from_be_bytes([hdr[0], hdr[1], hdr[2], hdr[3]]) as u64;
    let fourcc = [hdr[4], hdr[5], hdr[6], hdr[7]];

    let (total_size, header_len) = if size32 == 1 {
        if limit_end - start < 16 {
            return Err(io::Error::new(io::ErrorKind::UnexpectedEof, "truncated 64-bit box header"));
        }
        let mut ext = [0u8; 8];
        reader.read_exact(&mut ext)?;
        (u64::from_be_bytes(ext), 16u64)
    } else if size32 == 0 {
        (limit_end - start, 8u64)
    } else {
        (size32, 8u64)
    };

    if total_size < header_len || start.saturating_add(total_size) > limit_end {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            format!("invalid box size {} for {}", total_size, String::from_utf8_lossy(&fourcc)),
        ));
    }

    Ok(Some(BoxHeader {
        fourcc,
        start,
        payload_start: start + header_len,
        total_size,
    }))
}

/// Iterates direct child box headers within `[start, end)`.
pub fn list_child_boxes<R: Read + Seek>(reader: &mut R, start: u64, end: u64) -> io::Result<Vec<BoxHeader>> {
    let mut boxes = Vec::new();
    reader.seek(SeekFrom::Start(start))?;
    while let Some(hdr) = read_box_header(reader, end)? {
        let next = hdr.end();
        boxes.push(hdr);
        if next <= hdr.start {
            break;
        }
        reader.seek(SeekFrom::Start(next))?;
    }
    Ok(boxes)
}

/// Finds all direct child boxes matching `fourcc` in a byte slice.
pub fn find_boxes_in_slice<'a>(data: &'a [u8], fourcc: [u8; 4]) -> Vec<&'a [u8]> {
    let mut out = Vec::new();
    let mut pos = 0usize;
    while pos + 8 <= data.len() {
        let size32 = u32::from_be_bytes([data[pos], data[pos + 1], data[pos + 2], data[pos + 3]]) as u64;
        let kind = [data[pos + 4], data[pos + 5], data[pos + 6], data[pos + 7]];
        let (total, hdr_len) = if size32 == 1 {
            if pos + 16 > data.len() {
                break;
            }
            let s = u64::from_be_bytes([
                data[pos + 8],
                data[pos + 9],
                data[pos + 10],
                data[pos + 11],
                data[pos + 12],
                data[pos + 13],
                data[pos + 14],
                data[pos + 15],
            ]);
            (s as usize, 16usize)
        } else if size32 == 0 {
            (data.len() - pos, 8usize)
        } else {
            (size32 as usize, 8usize)
        };
        if total < hdr_len || pos + total > data.len() {
            break;
        }
        if kind == fourcc {
            out.push(&data[pos + hdr_len..pos + total]);
        }
        pos += total;
    }
    out
}

pub fn find_first_box_in_slice<'a>(data: &'a [u8], fourcc: [u8; 4]) -> Option<&'a [u8]> {
    find_boxes_in_slice(data, fourcc).into_iter().next()
}

pub fn read_u16_be(b: &[u8], off: usize) -> Option<u16> {
    let s = b.get(off..off + 2)?;
    Some(u16::from_be_bytes([s[0], s[1]]))
}

pub fn read_u32_be(b: &[u8], off: usize) -> Option<u32> {
    let s = b.get(off..off + 4)?;
    Some(u32::from_be_bytes([s[0], s[1], s[2], s[3]]))
}

pub fn read_i32_be(b: &[u8], off: usize) -> Option<i32> {
    let s = b.get(off..off + 4)?;
    Some(i32::from_be_bytes([s[0], s[1], s[2], s[3]]))
}

pub fn read_u64_be(b: &[u8], off: usize) -> Option<u64> {
    let s = b.get(off..off + 8)?;
    Some(u64::from_be_bytes([s[0], s[1], s[2], s[3], s[4], s[5], s[6], s[7]]))
}

/// Builds a standard 32-bit-size box from fourcc and payload.
pub fn write_box(fourcc: &[u8; 4], payload: &[u8]) -> Vec<u8> {
    let total = 8u64 + payload.len() as u64;
    if total <= u32::MAX as u64 {
        let mut out = Vec::with_capacity(total as usize);
        out.extend_from_slice(&(total as u32).to_be_bytes());
        out.extend_from_slice(fourcc);
        out.extend_from_slice(payload);
        out
    } else {
        let total64 = 16u64 + payload.len() as u64;
        let mut out = Vec::with_capacity(total64 as usize);
        out.extend_from_slice(&1u32.to_be_bytes());
        out.extend_from_slice(fourcc);
        out.extend_from_slice(&total64.to_be_bytes());
        out.extend_from_slice(payload);
        out
    }
}

/// Builds a FullBox with 1-byte version and 3-byte flags.
pub fn write_full_box(fourcc: &[u8; 4], version: u8, flags: u32, body: &[u8]) -> Vec<u8> {
    let mut payload = Vec::with_capacity(4 + body.len());
    payload.push(version);
    payload.extend_from_slice(&flags.to_be_bytes()[1..4]);
    payload.extend_from_slice(body);
    write_box(fourcc, &payload)
}
