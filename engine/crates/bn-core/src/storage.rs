//! Page file format (`.bnp`): a small header followed by an LZ4 block.
//!
//! ```text
//! header  "BNPG" | u16 version | u16 reserved | u32 raw_len | u32 packed_len | u32 crc32(packed)
//! body    varint next_id | varint element_count | element*
//! stroke  0 | varint id | u8 brush | u32 argb | f32 width | u8 sensitivity | u8 flags
//!           | varint created_ms (zigzag) | shape | varint n | n * sample delta
//! shape   0   or   u8 kind | varint n | n * (f32 x, f32 y)
//! sample  zigzag varint deltas of the lattice values x, y, pressure, tilt, time
//! box     1 | varint id | u8 kind | 6 * f32 matrix | f32 w | f32 h | varint created_ms (zigzag)
//!           | varint len | utf-8 payload
//! ```
//!
//! All integers are little endian. Samples are stored on the lattice of [`crate::model::quantum`],
//! so decoding reproduces the in-memory values bit for bit. Saving is atomic: the file is written
//! next to the target, synced and renamed over it.

use std::fs::{self, File};
use std::io::{self, Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;

use crate::error::{EngineError, Result};
use crate::geom::{vec2, Affine};
use crate::model::{kind, BoxElement, Brush, Element, ElementList, Sample, ShapeKind, ShapeMeta, Stroke, StrokeData};

const MAGIC: [u8; 4] = *b"BNPG";
/// Current file format version.
pub const FORMAT_VERSION: u16 = 1;
const HEADER_LEN: usize = 20;
/// Upper bound of the decompressed body; larger values are treated as corruption.
const MAX_RAW_LEN: usize = 1 << 30;

const TAG_STROKE: u8 = 0;
const TAG_BOX: u8 = 1;

/// Decoded contents of a page file.
#[derive(Debug)]
pub struct PageData {
    /// Elements in z-order.
    pub elements: ElementList,
    /// Next id to hand out; ids below it may have been used before.
    pub next_id: u64,
}

impl PageData {
    /// A page without content.
    pub fn empty() -> PageData {
        PageData { elements: ElementList::new(), next_id: 1 }
    }
}

// ---------------------------------------------------------------------------------------------
// Primitive encoding
// ---------------------------------------------------------------------------------------------

#[derive(Default)]
struct Writer {
    buf: Vec<u8>,
}

impl Writer {
    fn u8(&mut self, v: u8) {
        self.buf.push(v);
    }

    fn u32(&mut self, v: u32) {
        self.buf.extend_from_slice(&v.to_le_bytes());
    }

    fn f32(&mut self, v: f32) {
        self.buf.extend_from_slice(&v.to_le_bytes());
    }

    fn varint(&mut self, mut v: u64) {
        while v >= 0x80 {
            self.buf.push((v as u8) | 0x80);
            v >>= 7;
        }
        self.buf.push(v as u8);
    }

    fn zigzag(&mut self, v: i64) {
        self.varint(((v << 1) ^ (v >> 63)) as u64);
    }
}

struct Reader<'a> {
    buf: &'a [u8],
    pos: usize,
}

impl<'a> Reader<'a> {
    fn remaining(&self) -> usize {
        self.buf.len() - self.pos
    }

    fn take(&mut self, n: usize) -> Result<&'a [u8]> {
        if self.remaining() < n {
            return Err(EngineError::corrupt("unexpected end of data"));
        }
        let slice = &self.buf[self.pos..self.pos + n];
        self.pos += n;
        Ok(slice)
    }

    fn u8(&mut self) -> Result<u8> {
        Ok(self.take(1)?[0])
    }

    fn u32(&mut self) -> Result<u32> {
        let b = self.take(4)?;
        Ok(u32::from_le_bytes([b[0], b[1], b[2], b[3]]))
    }

    fn f32(&mut self) -> Result<f32> {
        Ok(f32::from_bits(self.u32()?))
    }

    fn finite(&mut self) -> Result<f32> {
        let v = self.f32()?;
        if v.is_finite() {
            Ok(v)
        } else {
            Err(EngineError::corrupt("non-finite number"))
        }
    }

    fn varint(&mut self) -> Result<u64> {
        let mut value = 0u64;
        for shift in (0..64).step_by(7) {
            let byte = self.u8()?;
            value |= u64::from(byte & 0x7F) << shift;
            if byte & 0x80 == 0 {
                return Ok(value);
            }
        }
        Err(EngineError::corrupt("varint too long"))
    }

    fn zigzag(&mut self) -> Result<i64> {
        let v = self.varint()?;
        Ok(((v >> 1) as i64) ^ -((v & 1) as i64))
    }

    /// Reads an element count and checks it against the bytes left (`min_size` bytes per item),
    /// so corrupt counts cannot trigger huge allocations.
    fn count(&mut self, min_size: usize) -> Result<usize> {
        let n = self.varint()?;
        if n > (self.remaining() / min_size.max(1)) as u64 {
            return Err(EngineError::corrupt("count exceeds data"));
        }
        Ok(n as usize)
    }
}

// ---------------------------------------------------------------------------------------------
// Encoding
// ---------------------------------------------------------------------------------------------

fn encode_stroke(w: &mut Writer, s: &StrokeData) {
    w.u8(TAG_STROKE);
    w.varint(s.id);
    w.u8(s.brush as u8);
    w.u32(s.argb);
    w.f32(s.width);
    w.u8((s.sensitivity * 255.0).round() as u8);
    w.u8(s.flags);
    w.zigzag(s.created_ms);
    match &s.shape {
        None => w.u8(0),
        Some(shape) => {
            w.u8(shape.kind as u8);
            w.varint(shape.points.len() as u64);
            for p in &shape.points {
                w.f32(p.x);
                w.f32(p.y);
            }
        }
    }
    w.varint(s.samples.len() as u64);
    let mut prev = (0i32, 0i32, 0u32, 0u32, 0u32);
    for sample in &s.samples {
        let cur = sample.to_lattice();
        w.zigzag(i64::from(cur.0) - i64::from(prev.0));
        w.zigzag(i64::from(cur.1) - i64::from(prev.1));
        w.zigzag(i64::from(cur.2) - i64::from(prev.2));
        w.zigzag(i64::from(cur.3) - i64::from(prev.3));
        w.zigzag(i64::from(cur.4) - i64::from(prev.4));
        prev = cur;
    }
}

fn encode_box(w: &mut Writer, b: &BoxElement) {
    w.u8(TAG_BOX);
    w.varint(b.id);
    w.u8(b.kind as u8);
    for v in b.matrix.to_array() {
        w.f32(v);
    }
    w.f32(b.w);
    w.f32(b.h);
    w.zigzag(b.created_ms);
    w.varint(b.payload.len() as u64);
    w.buf.extend_from_slice(b.payload.as_bytes());
}

/// Serialises a page into the bytes of a `.bnp` file.
pub fn encode(elements: &ElementList, next_id: u64) -> Vec<u8> {
    let mut w = Writer::default();
    w.varint(next_id);
    w.varint(elements.len() as u64);
    for element in elements {
        match element.as_ref() {
            Element::Stroke(stroke) => encode_stroke(&mut w, stroke.data()),
            Element::Box(b) => encode_box(&mut w, b),
        }
    }
    let packed = lz4_flex::block::compress(&w.buf);
    let mut out = Vec::with_capacity(HEADER_LEN + packed.len());
    out.extend_from_slice(&MAGIC);
    out.extend_from_slice(&FORMAT_VERSION.to_le_bytes());
    out.extend_from_slice(&0u16.to_le_bytes());
    out.extend_from_slice(&(w.buf.len() as u32).to_le_bytes());
    out.extend_from_slice(&(packed.len() as u32).to_le_bytes());
    out.extend_from_slice(&crc32fast::hash(&packed).to_le_bytes());
    out.extend_from_slice(&packed);
    out
}

// ---------------------------------------------------------------------------------------------
// Decoding
// ---------------------------------------------------------------------------------------------

fn lattice_i32(value: i64) -> Result<i32> {
    i32::try_from(value).map_err(|_| EngineError::corrupt("sample out of range"))
}

fn lattice_u32(value: i64) -> Result<u32> {
    u32::try_from(value).map_err(|_| EngineError::corrupt("sample out of range"))
}

fn decode_stroke(r: &mut Reader<'_>) -> Result<StrokeData> {
    let id = r.varint()?;
    let brush = Brush::from_code(i64::from(r.u8()?)).map_err(|_| EngineError::corrupt("unknown brush"))?;
    let argb = r.u32()?;
    let width = r.finite()?;
    let sensitivity = f32::from(r.u8()?) / 255.0;
    let flags = r.u8()?;
    let created_ms = r.zigzag()?;
    let shape = match r.u8()? {
        0 => None,
        code => {
            let kind = ShapeKind::from_code(i64::from(code)).ok_or_else(|| EngineError::corrupt("unknown shape"))?;
            let n = r.count(8)?;
            let mut points = Vec::with_capacity(n);
            for _ in 0..n {
                points.push(vec2(r.finite()?, r.finite()?));
            }
            Some(ShapeMeta { kind, points })
        }
    };
    let n = r.count(5)?;
    let mut samples = Vec::with_capacity(n);
    let mut prev = (0i64, 0i64, 0i64, 0i64, 0i64);
    for _ in 0..n {
        prev = (
            prev.0 + r.zigzag()?,
            prev.1 + r.zigzag()?,
            prev.2 + r.zigzag()?,
            prev.3 + r.zigzag()?,
            prev.4 + r.zigzag()?,
        );
        samples.push(Sample::from_lattice(
            lattice_i32(prev.0)?,
            lattice_i32(prev.1)?,
            lattice_u32(prev.2)?,
            lattice_u32(prev.3)?,
            lattice_u32(prev.4)?,
        ));
    }
    Ok(StrokeData { id, brush, argb, width, sensitivity, flags, created_ms, samples, shape })
}

fn decode_box(r: &mut Reader<'_>) -> Result<BoxElement> {
    let id = r.varint()?;
    let kind_bit = u32::from(r.u8()?);
    if kind_bit != kind::IMAGE && kind_bit != kind::TEXT {
        return Err(EngineError::corrupt("unknown box kind"));
    }
    let mut m = [0f32; 6];
    for v in &mut m {
        *v = r.finite()?;
    }
    let w = r.finite()?;
    let h = r.finite()?;
    let created_ms = r.zigzag()?;
    let len = r.count(1)?;
    let payload = std::str::from_utf8(r.take(len)?).map_err(|_| EngineError::corrupt("payload is not UTF-8"))?.to_owned();
    Ok(BoxElement { id, kind: kind_bit, matrix: Affine::from_array(m), w, h, payload, created_ms })
}

/// Parses the bytes of a `.bnp` file. Never panics; damaged input yields an error.
pub fn decode(bytes: &[u8]) -> Result<PageData> {
    if bytes.len() < HEADER_LEN || bytes[..4] != MAGIC {
        return Err(EngineError::corrupt("not a page file"));
    }
    let version = u16::from_le_bytes([bytes[4], bytes[5]]);
    if version == 0 || version > FORMAT_VERSION {
        return Err(EngineError::UnsupportedVersion(version));
    }
    if bytes[6] != 0 || bytes[7] != 0 {
        return Err(EngineError::corrupt("reserved header field is set"));
    }
    let field = |at: usize| u32::from_le_bytes([bytes[at], bytes[at + 1], bytes[at + 2], bytes[at + 3]]);
    let raw_len = field(8) as usize;
    let packed_len = field(12) as usize;
    let crc = field(16);
    let packed = &bytes[HEADER_LEN..];
    if packed.len() != packed_len {
        return Err(EngineError::corrupt("truncated file"));
    }
    if crc32fast::hash(packed) != crc {
        return Err(EngineError::corrupt("checksum mismatch"));
    }
    if raw_len > MAX_RAW_LEN {
        return Err(EngineError::corrupt("implausible size"));
    }
    let raw = lz4_flex::block::decompress(packed, raw_len).map_err(|e| EngineError::corrupt(format!("lz4: {e}")))?;
    if raw.len() != raw_len {
        return Err(EngineError::corrupt("size mismatch"));
    }

    let mut r = Reader { buf: &raw, pos: 0 };
    let mut next_id = r.varint()?;
    let count = r.count(2)?;
    let mut elements = ElementList::new();
    for _ in 0..count {
        let element = match r.u8()? {
            TAG_STROKE => Element::Stroke(Stroke::new(decode_stroke(&mut r)?)),
            TAG_BOX => Element::Box(decode_box(&mut r)?),
            _ => return Err(EngineError::corrupt("unknown element tag")),
        };
        // Ids must stay unique even if the stored counter is stale.
        next_id = next_id.max(element.id().saturating_add(1));
        elements.push_back(Arc::new(element));
    }
    if r.remaining() != 0 {
        return Err(EngineError::corrupt("trailing data"));
    }
    Ok(PageData { elements, next_id: next_id.max(1) })
}

// ---------------------------------------------------------------------------------------------
// Files
// ---------------------------------------------------------------------------------------------

fn io_error(path: &Path, source: io::Error) -> EngineError {
    EngineError::Io { path: path.to_owned(), source }
}

/// Loads a page file; a missing file is an empty page.
pub fn load(path: &Path) -> Result<PageData> {
    let mut file = match File::open(path) {
        Ok(file) => file,
        Err(e) if e.kind() == io::ErrorKind::NotFound => return Ok(PageData::empty()),
        Err(e) => return Err(io_error(path, e)),
    };
    let mut bytes = Vec::new();
    file.read_to_end(&mut bytes).map_err(|e| io_error(path, e))?;
    decode(&bytes)
}

static TEMP_COUNTER: AtomicU64 = AtomicU64::new(0);

/// Writes `bytes` to `path` atomically: temp file in the same directory, fsync, rename.
pub fn write_atomic(path: &Path, bytes: &[u8]) -> Result<()> {
    let dir = path.parent().filter(|p| !p.as_os_str().is_empty()).map(Path::to_owned).unwrap_or_else(|| PathBuf::from("."));
    fs::create_dir_all(&dir).map_err(|e| io_error(&dir, e))?;
    let mut name = path.file_name().map(|n| n.to_owned()).unwrap_or_default();
    name.push(format!(".tmp-{}-{}", std::process::id(), TEMP_COUNTER.fetch_add(1, Ordering::Relaxed)));
    let temp = dir.join(name);

    let write = || -> io::Result<()> {
        let mut file = File::create(&temp)?;
        file.write_all(bytes)?;
        file.sync_all()?;
        drop(file);
        fs::rename(&temp, path)
    };
    if let Err(e) = write() {
        let _ = fs::remove_file(&temp);
        return Err(io_error(path, e));
    }
    // Make the rename durable where the platform allows syncing a directory.
    if let Ok(dir_file) = File::open(&dir) {
        let _ = dir_file.sync_all();
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testutil::{temp_dir, wavy_stroke};

    fn sample_page() -> (ElementList, u64) {
        let mut elements = ElementList::new();
        for i in 0..40u64 {
            let mut data = wavy_stroke(i + 1, Brush::Fountain, 20.0 + i as f32 * 3.0, 50.0 + i as f32, 1.4);
            if i % 7 == 0 {
                data.shape = Some(ShapeMeta { kind: ShapeKind::Line, points: vec![vec2(1.0, 2.0), vec2(30.5, 4.25)] });
                data.brush = Brush::Shape;
            }
            elements.push_back(Arc::new(Element::Stroke(Stroke::new(data))));
        }
        elements.push_back(Arc::new(Element::Box(BoxElement {
            id: 41,
            kind: kind::TEXT,
            matrix: Affine { a: 1.0, b: 0.25, c: -0.25, d: 1.0, tx: 100.0, ty: 200.0 },
            w: 120.0,
            h: 80.0,
            payload: "{\"text\":\"Grüße \\\"quoted\\\" \u{1F600}\"}".to_owned(),
            created_ms: 1_700_000_000_123,
        })));
        (elements, 57)
    }

    fn assert_same(a: &ElementList, b: &ElementList) {
        assert_eq!(a.len(), b.len());
        for (x, y) in a.iter().zip(b.iter()) {
            match (x.as_ref(), y.as_ref()) {
                (Element::Stroke(s), Element::Stroke(t)) => assert_eq!(s.data(), t.data()),
                (Element::Box(s), Element::Box(t)) => assert_eq!(s, t),
                _ => panic!("element kinds differ"),
            }
        }
    }

    #[test]
    fn round_trip_is_lossless() {
        let (elements, next_id) = sample_page();
        let bytes = encode(&elements, next_id);
        let page = decode(&bytes).expect("decodes");
        assert_eq!(page.next_id, next_id);
        assert_same(&elements, &page.elements);
        // Encoding the decoded page yields identical bytes.
        assert_eq!(encode(&page.elements, page.next_id), bytes);
    }

    #[test]
    fn stale_next_id_is_repaired() {
        let (elements, _) = sample_page();
        let page = decode(&encode(&elements, 3)).expect("decodes");
        assert_eq!(page.next_id, 42);
    }

    #[test]
    fn corruption_is_detected_and_never_panics() {
        let (elements, next_id) = sample_page();
        let bytes = encode(&elements, next_id);
        for len in 0..bytes.len() {
            assert!(decode(&bytes[..len]).is_err(), "truncation at {len} must fail");
        }
        for at in (0..bytes.len()).step_by(3) {
            let mut damaged = bytes.clone();
            damaged[at] ^= 0x5A;
            assert!(decode(&damaged).is_err(), "bit flip at {at} must fail");
        }
        let mut future = bytes.clone();
        future[4] = 99;
        assert!(matches!(decode(&future), Err(EngineError::UnsupportedVersion(99))));
        assert!(decode(b"definitely not a page file").is_err());
    }

    #[test]
    fn garbage_bodies_with_valid_checksum_are_rejected() {
        // A syntactically valid container around a nonsense body must be rejected by the body
        // parser (the checksum only guards against accidental damage).
        let mut seed = 0x1234_5678_9ABC_DEF0u64;
        for round in 0..200 {
            let len = 1 + round % 60;
            let body: Vec<u8> = (0..len)
                .map(|_| {
                    seed ^= seed << 13;
                    seed ^= seed >> 7;
                    seed ^= seed << 17;
                    seed as u8
                })
                .collect();
            let packed = lz4_flex::block::compress(&body);
            let mut file = Vec::new();
            file.extend_from_slice(&MAGIC);
            file.extend_from_slice(&FORMAT_VERSION.to_le_bytes());
            file.extend_from_slice(&0u16.to_le_bytes());
            file.extend_from_slice(&(body.len() as u32).to_le_bytes());
            file.extend_from_slice(&(packed.len() as u32).to_le_bytes());
            file.extend_from_slice(&crc32fast::hash(&packed).to_le_bytes());
            file.extend_from_slice(&packed);
            let _ = decode(&file); // must not panic; most bodies are invalid
        }
        // A huge element count without data behind it fails cleanly.
        let mut w = Writer::default();
        w.varint(1);
        w.varint(u64::MAX / 2);
        let packed = lz4_flex::block::compress(&w.buf);
        let mut file = Vec::new();
        file.extend_from_slice(&MAGIC);
        file.extend_from_slice(&FORMAT_VERSION.to_le_bytes());
        file.extend_from_slice(&0u16.to_le_bytes());
        file.extend_from_slice(&(w.buf.len() as u32).to_le_bytes());
        file.extend_from_slice(&(packed.len() as u32).to_le_bytes());
        file.extend_from_slice(&crc32fast::hash(&packed).to_le_bytes());
        file.extend_from_slice(&packed);
        assert!(decode(&file).is_err());
    }

    #[test]
    fn atomic_write_and_missing_file() {
        let dir = temp_dir("storage");
        let path = dir.join("nested/dir/page.bnp");
        assert!(load(&path).expect("missing file is an empty page").elements.is_empty());
        let (elements, next_id) = sample_page();
        write_atomic(&path, &encode(&elements, next_id)).expect("write");
        write_atomic(&path, &encode(&elements, next_id)).expect("overwrite");
        let page = load(&path).expect("load");
        assert_same(&elements, &page.elements);
        let siblings: Vec<_> = fs::read_dir(path.parent().expect("parent")).expect("dir").collect();
        assert_eq!(siblings.len(), 1, "no temp files may be left behind");
        fs::write(&path, b"garbage").expect("write garbage");
        assert!(load(&path).is_err());
    }
}
