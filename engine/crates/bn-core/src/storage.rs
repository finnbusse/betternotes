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
//! is what makes pages with thousands of strokes open in a few milliseconds.
//!
//! # Integrity
//!
//! Every file since version 1.0 of the app carries a CRC-32 of its compressed body, and every
//! header field is validated, so truncation, bit flips and foreign content are detected
//! ([`decode`], [`check_file`]). The format version is still 1: files written today are read by
//! every released version of the app, and files of every released version are read here.
//!
//! # Files of one page
//!
//! ```text
//! <page>.bnp                    the page
//! <page>.bnp.prev               the page as it was before the last save (previous generation)
//! <page>.bnp.damaged-<unix ms>  a file that could not be read, kept for a later repair
//! <page>.bnp.tmp-<pid>-<n>      a save in progress
//! <page>.bnp.log                what was written since the last save, see [`crate::journal`]
//! ```
//!
//! [`save`] writes the new content next to the target, syncs it, keeps the current file as the
//! previous generation and renames the new file over the target, so the page file always exists
//! and is always complete. A file that fails verification is never overwritten and never
//! deleted: it is renamed to `…damaged-<time>` first. Opening falls back to the previous
//! generation when the page file is damaged and reports what it found as a [`Health`].

use std::ffi::OsString;
use std::fs::File;
use std::io::{self, Read};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};

use crate::disk::{parent_dir, Disk, RealDisk};
use crate::error::{EngineError, Result};
use crate::geom::{vec2, Affine};
use crate::journal::{self, Content, FilePrint, Log, LOG_SUFFIX};
use crate::model::{kind, quantum, BoxElement, Brush, Element, ElementList, Sample, ShapeKind, ShapeMeta, Stroke, StrokeData};

const MAGIC: [u8; 4] = *b"BNPG";
/// Current file format version.
pub const FORMAT_VERSION: u16 = 1;
const HEADER_LEN: usize = 20;
/// Upper bound of the decompressed body; larger values are treated as corruption.
const MAX_RAW_LEN: usize = 1 << 30;
/// Upper bound of the compression ratio of an LZ4 block (a match costs at least 1/255 of its length).
const MAX_LZ4_RATIO: usize = 255;
/// Appended to the page file name: the page as it was before the last save.
pub const PREVIOUS_SUFFIX: &str = ".prev";
/// Appended (followed by the time in Unix milliseconds) to a file that could not be read.
pub const DAMAGED_SUFFIX: &str = ".damaged-";
/// Appended (followed by process id and a counter) to a file that is being written.
pub const TEMP_SUFFIX: &str = ".tmp-";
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
pub(crate) struct Writer {
    pub(crate) buf: Vec<u8>,
}

impl Writer {
    pub(crate) fn u8(&mut self, v: u8) {
        self.buf.push(v);
    }

    pub(crate) fn u32(&mut self, v: u32) {
        self.buf.extend_from_slice(&v.to_le_bytes());
    }

    /// Writes a number the way [`Reader::finite`] accepts it. The engine lets no other number
    /// onto a page; if one got there regardless, it must not cost everything else on the page.
    pub(crate) fn finite(&mut self, v: f32) {
        let v = if v.is_nan() { 0.0 } else { v.clamp(f32::MIN, f32::MAX) };
        self.buf.extend_from_slice(&v.to_le_bytes());
    }

    /// Length and content.
    pub(crate) fn bytes(&mut self, bytes: &[u8]) {
        self.varint(bytes.len() as u64);
        self.buf.extend_from_slice(bytes);
    }

    pub(crate) fn varint(&mut self, mut v: u64) {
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

pub(crate) struct Reader<'a> {
    buf: &'a [u8],
    pos: usize,
}

impl<'a> Reader<'a> {
    pub(crate) fn new(buf: &'a [u8]) -> Reader<'a> {
        Reader { buf, pos: 0 }
    }

    pub(crate) fn remaining(&self) -> usize {
        self.buf.len() - self.pos
    }

    pub(crate) fn take(&mut self, n: usize) -> Result<&'a [u8]> {
        if self.remaining() < n {
            return Err(EngineError::corrupt("unexpected end of data"));
        }
        let slice = &self.buf[self.pos..self.pos + n];
        self.pos += n;
        Ok(slice)
    }

    pub(crate) fn u8(&mut self) -> Result<u8> {
        Ok(self.take(1)?[0])
    }

    pub(crate) fn u32(&mut self) -> Result<u32> {
        let b = self.take(4)?;
        Ok(u32::from_le_bytes([b[0], b[1], b[2], b[3]]))
    }

    pub(crate) fn u64(&mut self) -> Result<u64> {
        let (low, high) = (self.u32()?, self.u32()?);
        Ok(u64::from(low) | u64::from(high) << 32)
    }

    fn f32(&mut self) -> Result<f32> {
        Ok(f32::from_bits(self.u32()?))
    }

    /// A number that is an index or a length in memory.
    pub(crate) fn index(&mut self) -> Result<usize> {
        u32::try_from(self.varint()?).map(|v| v as usize).map_err(|_| EngineError::corrupt("number out of range"))
    }

    /// Length and UTF-8 text.
    pub(crate) fn text(&mut self) -> Result<String> {
        let len = self.count(1)?;
        Ok(std::str::from_utf8(self.take(len)?).map_err(|_| EngineError::corrupt("payload is not UTF-8"))?.to_owned())
    }

    pub(crate) fn finite(&mut self) -> Result<f32> {
        let v = self.f32()?;
        if v.is_finite() {
            Ok(v)
        } else {
            Err(EngineError::corrupt("non-finite number"))
        }
    }

    pub(crate) fn varint(&mut self) -> Result<u64> {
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
    pub(crate) fn count(&mut self, min_size: usize) -> Result<usize> {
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
    w.finite(s.width);
    w.u8((s.sensitivity * 255.0).round() as u8);
    w.u8(s.flags);
    w.zigzag(s.created_ms);
    match &s.shape {
        None => w.u8(0),
        Some(shape) => {
            w.u8(shape.kind as u8);
            w.varint(shape.points.len() as u64);
            for p in &shape.points {
                w.finite(p.x);
                w.finite(p.y);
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
        w.finite(v);
    }
    w.finite(b.w);
    w.finite(b.h);
    w.zigzag(b.created_ms);
    w.bytes(b.payload.as_bytes());
}

/// Writes one element with its tag.
pub(crate) fn encode_element(w: &mut Writer, element: &Element) {
    match element {
        Element::Stroke(stroke) => encode_stroke(w, stroke.data()),
        Element::Box(b) => encode_box(w, b),
    }
}

/// Serialises a page into the bytes of a `.bnp` file.
pub fn encode(elements: &ElementList, next_id: u64) -> Vec<u8> {
    let mut w = Writer::default();
    w.varint(next_id);
    w.varint(elements.len() as u64);
    elements.iter().for_each(|element| encode_element(&mut w, element));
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
    let payload = r.text()?;
    Ok(BoxElement { id, kind: kind_bit, matrix: Affine::from_array(m), w, h, payload, created_ms })
}

/// Reads the element whose `tag` was just read.
pub(crate) fn decode_element(tag: u8, r: &mut Reader<'_>) -> Result<Element> {
    match tag {
        TAG_STROKE => Ok(Element::Stroke(Stroke::new(decode_stroke(r)?))),
        TAG_BOX => Ok(Element::Box(decode_box(r)?)),
        _ => Err(EngineError::corrupt("unknown element tag")),
    }
}

/// Checks the envelope of a page file and returns its unpacked body: magic, version, reserved
/// field, compressed length and checksum, and finally the uncompressed length by unpacking.
/// After this every bit of the file is accounted for: the body by the checksum, each header
/// field by its own check. What can still fail afterwards is only the meaning of the body.
fn container(bytes: &[u8]) -> Result<Vec<u8>> {
    if bytes.len() < HEADER_LEN || bytes[..4] != MAGIC {
        return Err(EngineError::corrupt("not a page file"));
    }
    let version = u16::from_le_bytes([bytes[4], bytes[5]]);
    if version == 0 {
        return Err(EngineError::corrupt("format version 0"));
    }
    if version > FORMAT_VERSION {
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
    // An LZ4 block never expands to 255 times its size or more; a larger claim is damage in the
    // (unchecksummed) length field and must not make us allocate that much.
    if raw_len > MAX_RAW_LEN || raw_len > packed.len().saturating_mul(MAX_LZ4_RATIO) {
        return Err(EngineError::corrupt("implausible size"));
    }
    let raw = lz4_flex::block::decompress(packed, raw_len).map_err(|e| EngineError::corrupt(format!("lz4: {e}")))?;
    if raw.len() != raw_len {
        return Err(EngineError::corrupt("size mismatch"));
    }
    Ok(raw)
}

fn decode_body(raw: &[u8]) -> Result<PageData> {
    let mut r = Reader::new(raw);
    let mut next_id = r.varint()?;
    let count = r.count(2)?;
    let mut elements = ElementList::new();
    for _ in 0..count {
        let tag = r.u8()?;
        let element = decode_element(tag, &mut r)?;
        // Ids must stay unique even if the stored counter is stale.
        next_id = next_id.max(element.id().saturating_add(1));
        elements.push_back(Arc::new(element));
    }
    if r.remaining() != 0 {
        return Err(EngineError::corrupt("trailing data"));
    }
    Ok(PageData { elements, next_id: next_id.max(1) })
}

/// Parses the bytes of a `.bnp` file. Never panics; damaged input yields an error.
pub fn decode(bytes: &[u8]) -> Result<PageData> {
    decode_body(&container(bytes)?)
}

/// Checks the envelope of a page file (magic, version, lengths, checksum, unpacked size)
/// without interpreting its content.
pub fn verify(bytes: &[u8]) -> Result<()> {
    container(bytes).map(|_| ())
}

// ---------------------------------------------------------------------------------------------
// Files
// ---------------------------------------------------------------------------------------------

pub(crate) fn io_error(path: &Path, source: io::Error) -> EngineError {
    EngineError::Io { path: path.to_owned(), source }
}

/// What opening a page found on disk.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Health {
    /// The page file was read as it was written, or there is none yet (an empty page).
    Ok = 0,
    /// The page file was damaged or missing and the page was restored from its previous
    /// generation. The damaged file was kept as `…damaged-<time>`. The page is writable.
    Restored = 1,
    /// The page file is damaged and there is no readable previous generation. The page is
    /// empty and **read-only**; the files stay where they are.
    Damaged = 2,
    /// The page file is intact but was written by a newer engine (a higher format version, or
    /// content this version does not know). The page is empty and **read-only**.
    Newer = 3,
}

impl Health {
    /// True when the engine must not change or save the page.
    pub fn is_read_only(self) -> bool {
        matches!(self, Health::Damaged | Health::Newer)
    }
}

/// Result of [`check_file`].
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum FileCheck {
    /// There is no such file.
    Missing = 0,
    /// The file is a complete page file with a correct checksum.
    Valid = 1,
    /// The file is truncated, altered or not a page file.
    Damaged = 2,
    /// The file has a newer format version.
    Newer = 3,
    /// The file exists but could not be read (I/O error).
    Unreadable = 4,
}

/// What the log of a page ([`crate::journal`]) did for its content when it was opened.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct Recovery {
    /// The page holds something the page file does not have: it has to be saved.
    pub recovered: bool,
    /// Something in a log could not be brought onto the page. That log was kept as
    /// `<page>.bnp.log.damaged-<time>`.
    pub kept: bool,
}

/// A page read by [`open_on`].
#[derive(Debug)]
pub(crate) struct Opened {
    /// The content; empty when the page is read-only.
    pub content: Content,
    /// Where the content comes from.
    pub health: Health,
    /// What the page file (or its previous generation) holds.
    pub file: Content,
    /// The bytes [`Opened::file`] was read from.
    pub print: FilePrint,
    /// What the log had to say.
    pub recovery: Recovery,
    /// There is a log on disk that everything not yet saved is in.
    pub log_left: bool,
    /// There is something at the place of the log that could be neither read nor moved.
    pub log_foreign: bool,
}

/// The file `<path><suffix>` next to `path`.
pub(crate) fn sibling(path: &Path, suffix: &str) -> PathBuf {
    let mut name: OsString = path.file_name().map(|n| n.to_owned()).unwrap_or_default();
    name.push(suffix);
    path.with_file_name(name)
}

/// Path of the previous generation of the page file `path`.
pub fn previous_path(path: &Path) -> PathBuf {
    sibling(path, PREVIOUS_SUFFIX)
}

/// Reads a whole file; `None` when it does not exist.
fn read_optional(disk: &dyn Disk, path: &Path) -> Result<Option<Vec<u8>>> {
    match disk.read(path) {
        Ok(bytes) => Ok(Some(bytes)),
        Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(None),
        Err(e) => Err(io_error(path, e)),
    }
}

/// Decodes `bytes`, telling damage (`Health::Damaged`) from intact files of a newer engine
/// (`Health::Newer`): a file whose checksum is correct holds exactly what an engine wrote, so
/// if this version cannot make sense of it, a newer one wrote it.
fn classify(bytes: &[u8]) -> std::result::Result<PageData, Health> {
    let envelope = match container(bytes) {
        Ok(envelope) => envelope,
        Err(EngineError::UnsupportedVersion(_)) => return Err(Health::Newer),
        Err(_) => return Err(Health::Damaged),
    };
    decode_body(&envelope).map_err(|_| Health::Newer)
}

/// Loads a page file strictly: a missing file is an empty page, anything unreadable an error.
/// Nothing on disk is touched, and the log is not looked at. Use [`crate::page::Page::open`] to
/// open a page for editing.
pub fn load(path: &Path) -> Result<PageData> {
    match read_optional(&RealDisk, path)? {
        Some(bytes) => decode(&bytes),
        None => Ok(PageData::empty()),
    }
}

/// Like [`load`], but a missing file is an error as well.
pub fn load_existing(path: &Path) -> Result<PageData> {
    match read_optional(&RealDisk, path)? {
        Some(bytes) => decode(&bytes),
        None => Err(io_error(path, io::ErrorKind::NotFound.into())),
    }
}

/// Whether the page files `a` and `b` hold the same elements in the same order. The id the next
/// element would get does not count. False when either cannot be read whole.
pub fn same_content(a: &Path, b: &Path) -> bool {
    let raw = |path: &Path| read_optional(&RealDisk, path).ok().flatten().and_then(|bytes| container(&bytes).ok());
    let (Some(a), Some(b)) = (raw(a), raw(b)) else {
        return false;
    };
    let elements = |raw: &[u8]| {
        let mut r = Reader { buf: raw, pos: 0 };
        r.varint().ok().map(|_| r.pos)
    };
    matches!((elements(&a), elements(&b)), (Some(i), Some(j)) if a[i..] == b[j..])
}

/// Classifies the file at `path` without building a page. With `full` the whole file is read
/// and verified ([`verify`]); without, only the header is read and compared with the file size
/// (a quick test that finds truncated, empty and foreign files).
pub fn check_file(path: &Path, full: bool) -> FileCheck {
    let check = |bytes: &[u8]| match container(bytes) {
        Ok(_) => FileCheck::Valid,
        Err(EngineError::UnsupportedVersion(_)) => FileCheck::Newer,
        Err(_) => FileCheck::Damaged,
    };
    if full {
        return match read_optional(&RealDisk, path) {
            Ok(Some(bytes)) => check(&bytes),
            Ok(None) => FileCheck::Missing,
            Err(_) => FileCheck::Unreadable,
        };
    }
    let mut file = match File::open(path) {
        Ok(file) => file,
        Err(e) if e.kind() == io::ErrorKind::NotFound => return FileCheck::Missing,
        Err(_) => return FileCheck::Unreadable,
    };
    let Ok(len) = file.metadata().map(|m| m.len()) else {
        return FileCheck::Unreadable;
    };
    let mut header = [0u8; HEADER_LEN];
    let mut filled = 0;
    while filled < HEADER_LEN {
        match file.read(&mut header[filled..]) {
            Ok(0) => break,
            Ok(n) => filled += n,
            Err(e) if e.kind() == io::ErrorKind::Interrupted => {}
            Err(_) => return FileCheck::Unreadable,
        }
    }
    if filled < HEADER_LEN || header[..4] != MAGIC {
        return FileCheck::Damaged;
    }
    let version = u16::from_le_bytes([header[4], header[5]]);
    if version > FORMAT_VERSION {
        return FileCheck::Newer;
    }
    let packed_len = u64::from(u32::from_le_bytes([header[12], header[13], header[14], header[15]]));
    if version == 0 || header[6] != 0 || header[7] != 0 || len != HEADER_LEN as u64 + packed_len {
        return FileCheck::Damaged;
    }
    FileCheck::Valid
}

/// Opens the page stored at `path` for editing. Never fails because of what a file contains:
///
/// | page file | previous generation | result |
/// | --- | --- | --- |
/// | readable | any | its content, [`Health::Ok`] |
/// | missing | missing | an empty page, [`Health::Ok`] |
/// | damaged or missing | readable | the previous generation, [`Health::Restored`]; a damaged page file is renamed to `…damaged-<time>` and the page file is written again from the previous generation |
/// | damaged | missing or unreadable | what the log holds when that is the whole page, [`Health::Restored`]; otherwise an empty read-only page, [`Health::Damaged`], and nothing is touched |
/// | missing | unreadable | the same |
/// | newer format | any | an empty read-only page, [`Health::Newer`]; nothing is touched |
///
/// What the log of the page ([`crate::journal`]) adds to the file that was read is brought onto the
/// page then, see [`Recovery`].
///
/// Only an I/O error while reading the page file itself is returned as an error: it may be
/// temporary, so nothing is concluded from it and nothing is touched.
pub(crate) fn open_on(disk: &dyn Disk, path: &Path) -> Result<Opened> {
    let read_only = |health| {
        let content = Content::of(&PageData::empty());
        let print = FilePrint::NONE;
        Ok(Opened { file: content.clone(), content, health, print, recovery: Recovery::default(), log_left: false, log_foreign: false })
    };
    let main = read_optional(disk, path)?;
    if let Some(bytes) = &main {
        match classify(bytes) {
            Ok(data) => return Ok(with_log(disk, path, data, FilePrint::of(bytes), Health::Ok)),
            Err(Health::Newer) => return read_only(Health::Newer),
            Err(_) => {}
        }
    }
    // The page file is damaged or missing: is there a readable previous generation?
    let replaced = if main.is_some() { interrupted_save(disk, path) } else { None };
    let previous = replaced.or_else(|| read_optional(disk, &previous_path(path)).unwrap_or(None));
    match previous {
        Some(previous) => match classify(&previous) {
            Ok(data) => {
                let opened = with_log(disk, path, data, FilePrint::of(&previous), Health::Restored);
                // Put the disk in order right away, unless the log had more: then the next save
                // does. If it fails (storage full, read-only) the page still opens with the
                // restored content, and `save` repeats these steps before it writes: a file that
                // fails verification is never overwritten.
                if !opened.recovery.recovered {
                    let _ = repair(disk, path, main.is_some(), &previous);
                }
                Ok(opened)
            }
            // Something is there that nobody can read right now: keep everything for a repair.
            Err(health) => match whole_in_log(disk, path).filter(|_| health == Health::Damaged) {
                Some(opened) => {
                    // The next saves write a previous generation again; this one is not replaced.
                    let _ = set_aside_on(disk, &previous_path(path));
                    Ok(opened)
                }
                None => read_only(Health::Damaged),
            },
        },
        None if main.is_some() => match whole_in_log(disk, path) {
            Some(opened) => Ok(opened),
            None => read_only(Health::Damaged),
        },
        None => Ok(with_log(disk, path, PageData::empty(), FilePrint::NONE, Health::Ok)),
    }
}

/// The file a save replaced when it ended right before that became the previous generation: it still
/// has the temporary name then. It counts only when the log leads on from it and not from the
/// previous generation.
fn interrupted_save(disk: &dyn Disk, path: &Path) -> Option<Vec<u8>> {
    let log = Log::parse(&disk.read(&journal::log_path(path)).ok()?);
    let named = |file: &Path| disk.read(file).ok().filter(|bytes| container(bytes).is_ok() && log.names(&FilePrint::of(bytes)));
    if named(&previous_path(path)).is_some() {
        return None;
    }
    let dir = parent_dir(path);
    let prefix = format!("{}{TEMP_SUFFIX}", path.file_name()?.to_str()?);
    disk.list(&dir).iter().filter(|name| name.to_str().is_some_and(|name| name.starts_with(&prefix))).find_map(|name| named(&dir.join(name)))
}

/// The page from its log alone, when no page file can be read: that is possible while the log goes
/// back to the empty page, which it does until the page was saved a second time. What cannot be
/// read stays on the disk; the next save sets the page file aside.
fn whole_in_log(disk: &dyn Disk, path: &Path) -> Option<Opened> {
    let log_path = journal::log_path(path);
    let bytes = disk.read(&log_path).ok()?;
    let log = Log::parse(&bytes);
    let content = journal::settle_drafts(log.whole()?);
    let kept = log.damaged && write_atomic_on(disk, &aside_path(disk, &log_path), &bytes).is_ok();
    Some(Opened {
        content,
        health: Health::Restored,
        file: Content::of(&PageData::empty()),
        print: FilePrint::NONE,
        recovery: Recovery { recovered: true, kept },
        log_left: true,
        log_foreign: false,
    })
}

/// Completes the content `data` of a page file with what its log holds. A log that only repeats
/// what the file has goes; one that belongs to another file, or that cannot be read to its end,
/// is kept under another name. Without a log, or when it cannot be read, the page is its file.
fn with_log(disk: &dyn Disk, path: &Path, data: PageData, print: FilePrint, health: Health) -> Opened {
    let file = Content::of(&data);
    let mut opened =
        Opened { content: file.clone(), file, health, print, recovery: Recovery::default(), log_left: false, log_foreign: false };
    let log_path = journal::log_path(path);
    let bytes = match disk.read(&log_path) {
        Ok(bytes) => bytes,
        Err(e) => {
            opened.log_foreign = e.kind() != io::ErrorKind::NotFound;
            return opened;
        }
    };
    let log = Log::parse(&bytes);
    let replayed = log.replay(&print, &data).map(journal::settle_drafts);
    if log.damaged && replayed.is_some() {
        // What came before the damage is brought onto the page and saved with it. The log goes
        // then; this copy has the rest.
        let copy = aside_path(disk, &log_path);
        opened.recovery.kept = write_atomic_on(disk, &copy, &bytes).is_ok();
    }
    let delete_log = || {
        // The page file may have got its name from a process that ended before that was on the
        // disk: a power cut must not take the file back and leave the log deleted.
        disk.sync_dir(&parent_dir(path));
        disk.remove(&log_path).is_err()
    };
    match replayed {
        Some(content) if content.is(&opened.file) => opened.log_left = delete_log(),
        Some(content) => {
            opened.content = content;
            opened.recovery.recovered = true;
            opened.log_left = true;
        }
        None if !log.damaged && log.is_part_of(&data) => opened.log_left = delete_log(),
        None => match set_aside_on(disk, &log_path) {
            Ok(_) => opened.recovery.kept = true,
            Err(_) => opened.log_foreign = true,
        },
    }
    opened
}

/// Sets the damaged page file aside and writes the page file again from `previous`.
fn repair(disk: &dyn Disk, path: &Path, damaged_exists: bool, previous: &[u8]) -> Result<()> {
    if damaged_exists {
        set_aside_on(disk, path)?;
    }
    write_atomic_on(disk, path, previous)
}

/// A free name for setting `path` aside: `<path>.damaged-<unix ms>`.
fn aside_path(disk: &dyn Disk, path: &Path) -> PathBuf {
    let now = SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis()).unwrap_or(0);
    let mut target = sibling(path, &format!("{DAMAGED_SUFFIX}{now}"));
    let mut attempt = 0u32;
    while disk.exists(&target) {
        attempt += 1;
        target = sibling(path, &format!("{DAMAGED_SUFFIX}{now}-{attempt}"));
    }
    target
}

/// Renames `path` to `<path>.damaged-<unix ms>` (never overwriting an earlier one) and returns
/// the new path.
pub(crate) fn set_aside_on(disk: &dyn Disk, path: &Path) -> Result<PathBuf> {
    let target = aside_path(disk, path);
    disk.rename(path, &target).map_err(|e| io_error(path, e))?;
    disk.sync_dir(&parent_dir(path));
    Ok(target)
}

/// Sets aside whatever unreadable files the page at `path` has (page file and previous
/// generation) and its log, so that the page can start again empty. Files with a newer format
/// version are not damaged and make this fail. Returns the number of files that were set aside.
pub(crate) fn set_aside_damaged(disk: &dyn Disk, path: &Path) -> Result<usize> {
    let mut moved = 0;
    for file in [path.to_owned(), previous_path(path)] {
        let damaged = match read_optional(disk, &file) {
            Ok(None) => false,
            Ok(Some(bytes)) => match container(&bytes) {
                Ok(_) => false,
                Err(EngineError::UnsupportedVersion(_)) => return Err(EngineError::corrupt("the page file has a newer format version")),
                Err(_) => true,
            },
            Err(_) => true,
        };
        if damaged {
            set_aside_on(disk, &file)?;
            moved += 1;
        }
    }
    let log = journal::log_path(path);
    if disk.exists(&log) {
        set_aside_on(disk, &log)?;
        moved += 1;
    }
    Ok(moved)
}

/// Saves `bytes` as the page file `path`, keeping the current file as the previous generation.
///
/// 1. The new content is written to a temporary file next to `path` and synced. If that fails
///    (storage full), nothing else has happened.
/// 2. The current page file is read and verified. Unverifiable, it is renamed to
///    `…damaged-<time>`; if that fails, so does the save. A file with a newer format version is
///    never replaced.
/// 3. The temporary file and the page file change places, and the replaced file, which has the
///    temporary name now, is renamed to `<path>.prev`. The directory is synced.
///
/// Where the platform cannot exchange two files (before Android 11, and whenever it reports an
/// error) step 3 is: the current file is copied to `<path>.prev` (best effort: a failure here does
/// not stop the save), the temporary file is renamed over `path`, and the directory is synced.
///
/// At every instant `path` is either the complete old or the complete new file. With `sweep`,
/// temporary files that an earlier, interrupted save of this page left behind are removed after
/// the new file is in place.
pub fn save(path: &Path, bytes: &[u8], sweep: bool) -> Result<()> {
    prepare(&RealDisk, path, bytes)?.commit()?;
    if sweep {
        sweep_temp_files(&RealDisk, path);
    }
    Ok(())
}

/// A save between its steps 2 and 3: the new file is on the disk under a temporary name, the page
/// file is still the old one.
pub(crate) struct Prepared<'a> {
    disk: &'a dyn Disk,
    path: &'a Path,
    temp: PathBuf,
    /// The bytes of the page file when there is one that can be read.
    current: Option<Vec<u8>>,
}

/// Steps 1 and 2 of [`save`].
pub(crate) fn prepare<'a>(disk: &'a dyn Disk, path: &'a Path, bytes: &[u8]) -> Result<Prepared<'a>> {
    let temp = write_temp(disk, path, bytes)?;
    let look_at_current = || -> Result<Option<Vec<u8>>> {
        let Some(current) = read_optional(disk, path)? else {
            return Ok(None);
        };
        match container(&current) {
            Ok(_) => Ok(Some(current)),
            Err(EngineError::UnsupportedVersion(version)) => Err(EngineError::UnsupportedVersion(version)),
            Err(_) => set_aside_on(disk, path).map(|_| None),
        }
    };
    match look_at_current() {
        Ok(current) => Ok(Prepared { disk, path, temp, current }),
        Err(e) => {
            let _ = disk.remove(&temp);
            Err(e)
        }
    }
}

impl Prepared<'_> {
    /// Step 3 of [`save`]. Returns false when the file that was replaced could not be kept as the
    /// previous generation; the page is saved all the same.
    pub fn commit(self) -> Result<bool> {
        let Prepared { disk, path, temp, current } = self;
        let Some(current) = current else {
            commit_temp(disk, &temp, path)?;
            return Ok(true);
        };
        let previous = previous_path(path);
        let exchanged = match disk.exchange(&temp, path) {
            Ok(()) => true,
            Err(e) if e.kind() == io::ErrorKind::Unsupported => false,
            // An error is not taken for a proof that nothing was done.
            Err(e) => disk.read(&temp).map_err(|_| io_error(path, e))? == current,
        };
        if !exchanged {
            let kept = write_atomic_on(disk, &previous, &current).is_ok();
            commit_temp(disk, &temp, path)?;
            return Ok(kept);
        }
        // The page is saved. The replaced file only needs its name; should it not get it, its
        // bytes are still here.
        let kept = disk.rename(&temp, &previous).is_ok() || {
            let _ = disk.remove(&temp);
            write_atomic_on(disk, &previous, &current).is_ok()
        };
        disk.sync_dir(&parent_dir(path));
        Ok(kept)
    }

    /// The page file stays as it is.
    pub fn discard(self) {
        let _ = self.disk.remove(&self.temp);
    }
}

static TEMP_COUNTER: AtomicU64 = AtomicU64::new(0);

/// Writes `bytes` to a new synced temporary file next to `path` and returns its path.
fn write_temp(disk: &dyn Disk, path: &Path, bytes: &[u8]) -> Result<PathBuf> {
    let dir = parent_dir(path);
    disk.make_dirs(&dir).map_err(|e| io_error(&dir, e))?;
    let temp = sibling(path, &format!("{TEMP_SUFFIX}{}-{}", std::process::id(), TEMP_COUNTER.fetch_add(1, Ordering::Relaxed)));
    if let Err(e) = disk.create(&temp, bytes) {
        let _ = disk.remove(&temp);
        return Err(io_error(path, e));
    }
    Ok(temp)
}

/// Renames the temporary file over `path` and syncs the directory.
fn commit_temp(disk: &dyn Disk, temp: &Path, path: &Path) -> Result<()> {
    if let Err(e) = disk.rename(temp, path) {
        let _ = disk.remove(temp);
        return Err(io_error(path, e));
    }
    disk.sync_dir(&parent_dir(path));
    Ok(())
}

/// Writes `bytes` to `path` atomically: temp file in the same directory, fsync, rename.
pub fn write_atomic(path: &Path, bytes: &[u8]) -> Result<()> {
    write_atomic_on(&RealDisk, path, bytes)
}

pub(crate) fn write_atomic_on(disk: &dyn Disk, path: &Path, bytes: &[u8]) -> Result<()> {
    let temp = write_temp(disk, path, bytes)?;
    commit_temp(disk, &temp, path)
}

/// Removes temporary files of the page file `path`, of its previous generation and of its log.
/// Only called right after a save of that page succeeded, when anything such a file holds is
/// older than what was just written, and while nobody writes the log.
pub(crate) fn sweep_temp_files(disk: &dyn Disk, path: &Path) {
    let Some(name) = path.file_name().and_then(|n| n.to_str()) else {
        return;
    };
    let prefixes = ["", PREVIOUS_SUFFIX, LOG_SUFFIX].map(|of| format!("{name}{of}{TEMP_SUFFIX}"));
    let dir = parent_dir(path);
    for file in disk.list(&dir) {
        if file.to_str().is_some_and(|n| prefixes.iter().any(|prefix| n.starts_with(prefix.as_str()))) {
            let _ = disk.remove(&dir.join(&file));
        }
    }
}

#[cfg(test)]
mod tests {
    use std::fs;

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
