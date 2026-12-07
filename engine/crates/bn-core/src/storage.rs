//! Page file format (`.bnp`): a small header followed by an LZ4 block.
//!
//! ```text
//! header  "BNPG" | u16 version | u16 reserved | u32 raw_len | u32 packed_len | u32 crc32(packed)
//! body    varint next_id | varint element_count | element*
//! stroke  0 | varint id | u8 brush | u32 argb | f32 width | u8 sensitivity | u8 flags
//!           | varint created_ms (zigzag) | shape | samples
//! shape   0   or   u8 kind | varint n | n * (f32 x, f32 y)
//! samples varint n | first sample: 5 zigzag varints (lattice x, y, pressure, tilt, time)
//!           | 5 channels: u8 width (0, 1, 2 or 4) | (n - 1) signed deltas of `width` bytes
//! box     1 | varint id | u8 kind | 6 * f32 matrix | f32 w | f32 h | varint created_ms (zigzag)
//!           | varint len | utf-8 payload
//! ```
//!
//! All integers are little endian. Samples are stored on the lattice of [`crate::model::quantum`],
//! so decoding reproduces the in-memory values bit for bit. The channels of a stroke are stored
//! as columns of fixed-width deltas: that compresses well and decodes with simple loops, which
//! is what makes pages with thousands of strokes open in a few milliseconds. Saving is atomic: the file is written
//! next to the target, synced and renamed over it.

use std::fs::{self, File};
use std::io::{self, Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;

use crate::error::{EngineError, Result};
use crate::geom::{vec2, Affine};
use crate::model::{kind, quantum, BoxElement, Brush, Element, ElementList, Sample, ShapeKind, ShapeMeta, Stroke, StrokeData};

const MAGIC: [u8; 4] = *b"BNPG";
/// Current file format version.
pub const FORMAT_VERSION: u16 = 1;
const HEADER_LEN: usize = 20;
/// Upper bound of the decompressed body; larger values are treated as corruption.
const MAX_RAW_LEN: usize = 1 << 30;
/// Upper bound of the samples of one stroke.
const MAX_SAMPLES: u64 = 1 << 24;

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

    /// Decodes one sample channel: `n - 1` fixed-width deltas following the value `first` of
    /// the first sample. `store` receives the sample index and the running lattice value.
    fn channel(&mut self, n: usize, first: i32, mut store: impl FnMut(usize, i32)) -> Result<()> {
        let width = usize::from(self.u8()?);
        if !matches!(width, 0 | 1 | 2 | 4) {
            return Err(EngineError::corrupt("invalid channel width"));
        }
        let deltas = self.take((n - 1) * width)?;
        let mut value = first;
        store(0, value);
        match width {
            0 => (1..n).for_each(|i| store(i, value)),
            1 => {
                for (i, d) in deltas.iter().enumerate() {
                    value = value.wrapping_add(i32::from(*d as i8));
                    store(i + 1, value);
                }
            }
            2 => {
                for (i, d) in deltas.chunks_exact(2).enumerate() {
                    value = value.wrapping_add(i32::from(i16::from_le_bytes([d[0], d[1]])));
                    store(i + 1, value);
                }
            }
            _ => {
                for (i, d) in deltas.chunks_exact(4).enumerate() {
                    value = value.wrapping_add(i32::from_le_bytes([d[0], d[1], d[2], d[3]]));
                    store(i + 1, value);
                }
            }
        }
        Ok(())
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
    encode_samples(w, &s.samples);
}

fn encode_samples(w: &mut Writer, samples: &[Sample]) {
    w.varint(samples.len() as u64);
    if samples.is_empty() {
        return;
    }
    let lattice: Vec<[i32; 5]> = samples
        .iter()
        .map(|sample| {
            let (x, y, pressure, tilt, time) = sample.to_lattice();
            [x, y, pressure as i32, tilt as i32, time as i32]
        })
        .collect();
    for value in lattice[0] {
        w.zigzag(i64::from(value));
    }
    for channel in 0..5 {
        let deltas = || lattice.windows(2).map(move |pair| pair[1][channel].wrapping_sub(pair[0][channel]));
        let (min, max) = deltas().fold((0, 0), |(lo, hi), d| (lo.min(d), hi.max(d)));
        if (min, max) == (0, 0) {
            w.u8(0);
        } else if min >= i32::from(i8::MIN) && max <= i32::from(i8::MAX) {
            w.u8(1);
            w.buf.extend(deltas().map(|d| d as i8 as u8));
        } else if min >= i32::from(i16::MIN) && max <= i32::from(i16::MAX) {
            w.u8(2);
            deltas().for_each(|d| w.buf.extend_from_slice(&(d as i16).to_le_bytes()));
        } else {
            w.u8(4);
            deltas().for_each(|d| w.buf.extend_from_slice(&d.to_le_bytes()));
        }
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

fn decode_samples(r: &mut Reader<'_>) -> Result<Vec<Sample>> {
    // Every sample costs at least... nothing (all-constant channels), so the count is checked
    // against a generous absolute limit instead of the remaining bytes.
    let n = r.varint()?;
    if n > MAX_SAMPLES {
        return Err(EngineError::corrupt("implausible sample count"));
    }
    let n = n as usize;
    if n == 0 {
        return Ok(Vec::new());
    }
    let mut first = [0i32; 5];
    for value in &mut first {
        *value = i32::try_from(r.zigzag()?).map_err(|_| EngineError::corrupt("sample out of range"))?;
    }
    let mut samples = vec![Sample { x: 0.0, y: 0.0, pressure: 0.0, tilt: 0.0, dt_ms: 0.0 }; n];
    r.channel(n, first[0], |i, v| samples[i].x = quantum::position(v))?;
    r.channel(n, first[1], |i, v| samples[i].y = quantum::position(v))?;
    r.channel(n, first[2], |i, v| samples[i].pressure = quantum::pressure(v.max(0) as u32))?;
    r.channel(n, first[3], |i, v| samples[i].tilt = quantum::tilt(v.max(0) as u32))?;
    r.channel(n, first[4], |i, v| samples[i].dt_ms = quantum::time(v.max(0) as u32))?;
    Ok(samples)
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
    let samples = decode_samples(r)?;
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

    /// A page written by version 1.0 of the app, before the pencil existed: five strokes (one
    /// per brush of that version, the last one a line shape) and a text box.
    const PAGE_1_0: &[u8] = include_bytes!("../testdata/page-1.0.bnp");

    #[test]
    fn pages_written_before_the_pencil_stay_readable() {
        let page = decode(PAGE_1_0).expect("a 1.0 page decodes");
        assert_eq!((page.elements.len(), page.next_id), (6, 9));
        let strokes: Vec<&StrokeData> = page.elements.iter().filter_map(|e| e.as_stroke()).map(|s| s.data()).collect();
        let brushes = [Brush::Fountain, Brush::Ballpoint, Brush::Felt, Brush::Highlighter, Brush::Shape];
        assert_eq!(strokes.iter().map(|s| s.brush).collect::<Vec<_>>(), brushes);
        for (i, stroke) in strokes.iter().enumerate() {
            assert_eq!((stroke.id, stroke.argb, stroke.width), (1 + i as u64, 0xFF10_2030 + i as u32, 1.0 + i as f32));
            assert!(!stroke.has_grain());
        }
        let (first, last) = (strokes[0].samples[0], strokes[0].samples[112]);
        assert_eq!(strokes[0].samples.len(), 113);
        assert_eq!((first.x, first.y, first.tilt, first.dt_ms), (-0.019_531_25, 308.011_72, 0.296_875, 0.0));
        assert!((first.pressure - 0.084_066_47).abs() < 1e-6 && (last.pressure - 0.427_175).abs() < 1e-6);
        assert_eq!((last.x, last.y, last.dt_ms), (60.007_813, 311.289_06, 466.625));
        let line = ShapeMeta { kind: ShapeKind::Line, points: vec![vec2(1.0, 2.0), vec2(30.5, 4.25)] };
        assert_eq!((strokes[4].shape.as_ref(), strokes[4].samples.len()), (Some(&line), 2));
        let Some(Element::Box(text)) = page.elements.iter().next_back().map(Arc::as_ref) else {
            panic!("the last element is the text box");
        };
        let expected = BoxElement {
            id: 6,
            kind: kind::TEXT,
            matrix: Affine { a: 1.0, b: 0.25, c: -0.25, d: 1.0, tx: 100.0, ty: 200.0 },
            w: 120.0,
            h: 80.0,
            payload: "{\"text\":\"legacy\"}".to_owned(),
            created_ms: 1_700_000_000_123,
        };
        assert_eq!(text, &expected);
        // Saving such a page again without changes writes the same bytes.
        assert_eq!(encode(&page.elements, page.next_id), PAGE_1_0);
    }

    #[test]
    fn pencil_strokes_round_trip() {
        let mut elements = ElementList::new();
        for (i, argb) in [0x9E26_2628u32, 0x59C6_2828, 0xE61F_5FBF].into_iter().enumerate() {
            let mut data = wavy_stroke(i as u64 + 1, Brush::Pencil, 20.0, 40.0 * i as f32, 1.0 + i as f32);
            data.argb = argb;
            if i == 2 {
                data.shape = Some(ShapeMeta { kind: ShapeKind::Line, points: vec![vec2(3.0, 4.0), vec2(80.0, 9.5)] });
                data.samples.truncate(2);
            }
            elements.push_back(Arc::new(Element::Stroke(Stroke::new(data))));
        }
        let bytes = encode(&elements, 4);
        let page = decode(&bytes).expect("decodes");
        assert_same(&elements, &page.elements);
        for (i, stroke) in page.elements.iter().filter_map(|e| e.as_stroke()).enumerate() {
            assert!(stroke.has_grain() && stroke.kind_bit() == kind::STROKE);
            assert_eq!(stroke.is_polyline(), i == 2, "a pencil shape stays a pencil stroke");
        }
        assert_eq!(encode(&page.elements, page.next_id), bytes);
        // The brush code after the pencil does not exist: such a file is reported as corrupt.
        assert!(Brush::from_code(5).is_ok_and(|b| b == Brush::Pencil) && Brush::from_code(6).is_err());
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
