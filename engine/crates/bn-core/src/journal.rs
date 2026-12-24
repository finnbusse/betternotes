//! The page log (`<page>.bnp.log`): what was written since the page file was saved.
//!
//! The page file is written again after a pause of the pen ([`crate::storage::save`]), a few
//! seconds later at most. Until then a finished stroke, an erase, a move or an undo exists in
//! memory only. The log closes that gap: right after each of them the difference to what the log
//! holds already is appended and forced to the disk. A stroke costs a few hundred bytes; writing
//! the page file that often would cost its whole size each time.
//!
//! ```text
//! file     head | record*
//! head     "BNPL" | u16 version | u16 reserved | u64 salt | u32 crc32(head before)
//! record   B5 'r' 'e' 'c' | u32 length | u32 sequence | u32 crc32(salt, sequence, length, payload) | payload
//! payload  0 | body    or    1 | varint length of body | lz4(body)
//! change   1 | state                         the page now
//! mark     2 | u8 exists | u64 length | u32 crc32 | state
//!                                            a page file with these bytes, and what the page is
//!                                            now as a difference to that file
//! state    varint next_id | varint n | part* | varint n | draft*
//! part     2 | varint first | varint count   elements of the state before (of the file, in a mark)
//!          or an element as in the page file
//! draft    varint element id | f32 height | varint length | utf-8 payload
//! ```
//!
//! # Which page file a log belongs to
//!
//! A log says so itself. Before the page file is replaced, a *mark* with the length and checksum
//! of the new file goes into the log and is forced to the disk; the log starts with a mark for
//! the file that was there when it was made. So whichever of the files is on disk after a crash
//! (the old one, the new one, or the previous generation when the page file is damaged) the log
//! names it and leads from it to everything that was written. There is no moment in which neither
//! file nor log holds a stroke, and no order in which they contradict each other.
//!
//! A page file no mark names was written by somebody else (an older version of the app, a
//! restored backup). The log is never applied to it. When everything it holds is on the page
//! anyway it is deleted, otherwise it is kept as `<page>.bnp.log.damaged-<time>`.
//!
//! # What reading relies on
//!
//! The replay ends at the first record that does not verify: after a power cut the end of the log
//! may be missing, cut off or zero. What came before is unaffected. A log is a safety net: when it
//! is missing, unreadable or cannot be written, everything works as it did without one.

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};

use crate::disk::{parent_dir, Appender, Disk};
use crate::error::{EngineError, Result};
use crate::model::{BoxElement, Element, ElementList};
use crate::storage::{self, io_error, sibling, PageData, Reader, Writer as Encoder};

/// Appended to the page file name: what was written since the page file was saved.
pub const LOG_SUFFIX: &str = ".log";

const MAGIC: [u8; 4] = *b"BNPL";
const VERSION: u16 = 1;
const HEAD_LEN: usize = 20;
const RECORD_MAGIC: [u8; 4] = [0xB5, b'r', b'e', b'c'];
const RECORD_HEAD: usize = 16;
/// Upper bound of one unpacked record; larger values are treated as damage.
const MAX_BODY: usize = 1 << 30;

/// Upper bound of the elements of a page [`Log::is_part_of`] looks into.
const MAX_ELEMENTS: usize = 1 << 22;

const BODY_CHANGE: u8 = 1;
const BODY_MARK: u8 = 2;
/// A run of elements of the state before; 0 and 1 are the element tags of the page file.
const PART_RUN: u8 = 2;

/// A log that grew beyond this is started again with only what the files on disk lack. (A log
/// that starts large, after moving thousands of strokes, may grow to four times that size.)
pub(crate) const LOG_LIMIT: u64 = 256 * 1024;

/// Text typed into an open text box that is not part of the page yet.
#[derive(Debug, Clone, PartialEq)]
pub struct Draft {
    /// The text box.
    pub id: u64,
    /// What its payload would become now; empty when the box would go.
    pub payload: String,
    /// The height the box would get, or 0 to leave it.
    pub height: f32,
}

/// Everything about a page that must not get lost.
#[derive(Debug, Clone)]
pub(crate) struct Content {
    pub elements: ElementList,
    pub next_id: u64,
    pub drafts: Arc<Vec<Draft>>,
}

impl Content {
    pub fn of(data: &PageData) -> Content {
        Content { elements: data.elements.clone(), next_id: data.next_id, drafts: Arc::default() }
    }

    /// What of it a page file has: text that is being typed is never in one.
    fn in_file(&self) -> Content {
        Content { drafts: Arc::default(), ..self.clone() }
    }

    /// True when `other` is the same content, compared by identity of the elements.
    pub fn is(&self, other: &Content) -> bool {
        self.next_id == other.next_id && self.drafts == other.drafts && same_elements(&self.elements, &other.elements)
    }
}

fn same_elements(a: &ElementList, b: &ElementList) -> bool {
    a.ptr_eq(b) || (a.len() == b.len() && a.iter().zip(b.iter()).all(|(x, y)| Arc::ptr_eq(x, y)))
}

/// Identifies the bytes of a page file, or its absence.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) struct FilePrint {
    exists: bool,
    len: u64,
    crc: u32,
}

impl FilePrint {
    /// There is no page file (yet).
    pub const NONE: FilePrint = FilePrint { exists: false, len: 0, crc: 0 };

    pub fn of(bytes: &[u8]) -> FilePrint {
        FilePrint { exists: true, len: bytes.len() as u64, crc: crc32fast::hash(bytes) }
    }
}

// ---------------------------------------------------------------------------------------------
// Encoding
// ---------------------------------------------------------------------------------------------

/// Writes `new` as runs of `old` and elements of its own.
fn encode_parts(w: &mut Encoder, old: &ElementList, new: &ElementList) {
    let same = |a: &Arc<Element>, b: &Arc<Element>| Arc::ptr_eq(a, b);
    let prefix = if old.ptr_eq(new) { new.len() } else { old.iter().zip(new.iter()).take_while(|(a, b)| same(a, b)).count() };
    let rest = old.len().min(new.len()) - prefix;
    let suffix = old.iter().rev().zip(new.iter().rev()).take(rest).take_while(|(a, b)| same(a, b)).count();
    let old_middle: HashMap<usize, usize> =
        old.iter().enumerate().skip(prefix).take(old.len() - prefix - suffix).map(|(i, e)| (Arc::as_ptr(e) as usize, i)).collect();

    enum Part<'a> {
        Run(usize, usize),
        Own(&'a Element),
    }
    let mut parts: Vec<Part<'_>> = Vec::new();
    let run = |parts: &mut Vec<Part<'_>>, first: usize, count: usize| match parts.last_mut() {
        _ if count == 0 => {}
        Some(Part::Run(start, len)) if *start + *len == first => *len += count,
        _ => parts.push(Part::Run(first, count)),
    };
    run(&mut parts, 0, prefix);
    for element in new.iter().skip(prefix).take(new.len() - prefix - suffix) {
        match old_middle.get(&(Arc::as_ptr(element) as usize)) {
            Some(&index) => run(&mut parts, index, 1),
            None => parts.push(Part::Own(element)),
        }
    }
    run(&mut parts, old.len() - suffix, suffix);

    w.varint(parts.len() as u64);
    for part in parts {
        match part {
            Part::Run(first, count) => {
                w.u8(PART_RUN);
                w.varint(first as u64);
                w.varint(count as u64);
            }
            Part::Own(element) => storage::encode_element(w, element),
        }
    }
}

fn encode_state(w: &mut Encoder, old: &ElementList, now: &Content) {
    w.varint(now.next_id);
    encode_parts(w, old, &now.elements);
    w.varint(now.drafts.len() as u64);
    for draft in now.drafts.iter() {
        w.varint(draft.id);
        w.finite(draft.height);
        w.bytes(draft.payload.as_bytes());
    }
}

fn change_body(old: &ElementList, now: &Content) -> Vec<u8> {
    let mut w = Encoder::default();
    w.u8(BODY_CHANGE);
    encode_state(&mut w, old, now);
    w.buf
}

fn mark_body(print: &FilePrint, file: &Content, now: &Content) -> Vec<u8> {
    let mut w = Encoder::default();
    w.u8(BODY_MARK);
    w.u8(u8::from(print.exists));
    w.buf.extend_from_slice(&print.len.to_le_bytes());
    w.u32(print.crc);
    encode_state(&mut w, &file.elements, now);
    w.buf
}

fn record_crc(salt: u64, sequence: u32, payload: &[u8]) -> u32 {
    let mut hasher = crc32fast::Hasher::new();
    hasher.update(&salt.to_le_bytes());
    hasher.update(&sequence.to_le_bytes());
    hasher.update(&(payload.len() as u32).to_le_bytes());
    hasher.update(payload);
    hasher.finalize()
}

fn push_record(out: &mut Vec<u8>, salt: u64, sequence: u32, body: &[u8]) {
    let packed = lz4_flex::block::compress(body);
    let mut payload = Encoder::default();
    if packed.len() < body.len() {
        payload.u8(1);
        payload.varint(body.len() as u64);
        payload.buf.extend_from_slice(&packed);
    } else {
        payload.u8(0);
        payload.buf.extend_from_slice(body);
    }
    out.extend_from_slice(&RECORD_MAGIC);
    out.extend_from_slice(&(payload.buf.len() as u32).to_le_bytes());
    out.extend_from_slice(&sequence.to_le_bytes());
    out.extend_from_slice(&record_crc(salt, sequence, &payload.buf).to_le_bytes());
    out.extend_from_slice(&payload.buf);
}

/// Appends a record that verifies and holds nonsense to the log `bytes` with two records.
#[cfg(test)]
pub(crate) fn push_garbage_for_tests(bytes: &mut Vec<u8>, rng: &mut crate::testutil::Rng) {
    let salt = u64::from_le_bytes(bytes[8..16].try_into().expect("salt"));
    let mut body = vec![BODY_CHANGE + (rng.unit() * 2.0) as u8];
    body.extend((0..(rng.unit() * 60.0) as usize).map(|_| if rng.unit() < 0.6 { (rng.unit() * 5.0) as u8 } else { (rng.unit() * 256.0) as u8 }));
    let sequence = Log::parse(bytes).records.len() as u32;
    push_record(bytes, salt, sequence, &body);
}

fn head(salt: u64) -> Vec<u8> {
    let mut out = MAGIC.to_vec();
    out.extend_from_slice(&VERSION.to_le_bytes());
    out.extend_from_slice(&0u16.to_le_bytes());
    out.extend_from_slice(&salt.to_le_bytes());
    let crc = crc32fast::hash(&out);
    out.extend_from_slice(&crc.to_le_bytes());
    out
}

/// Tells the records of one log from those of another that was in its place before.
fn new_salt() -> u64 {
    static COUNTER: AtomicU64 = AtomicU64::new(0);
    let now = SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_nanos() as u64).unwrap_or(0);
    let mut x = now ^ (u64::from(std::process::id()) << 40) ^ COUNTER.fetch_add(1, Ordering::Relaxed).wrapping_mul(0x9E37_79B9_7F4A_7C15);
    x = (x ^ (x >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
    x ^ (x >> 27)
}

// ---------------------------------------------------------------------------------------------
// Reading
// ---------------------------------------------------------------------------------------------

enum Part {
    Run(usize, usize),
    Own(Arc<Element>),
}

struct State {
    next_id: u64,
    parts: Vec<Part>,
    drafts: Vec<Draft>,
}

impl State {
    /// The list this state describes, given the one it refers to. `None` when it refers to
    /// something that is not there.
    fn apply<T: Clone>(&self, old: &[T], own: impl Fn(&Arc<Element>) -> T) -> Option<Vec<T>> {
        let mut new = Vec::with_capacity(old.len() + self.parts.len());
        for part in &self.parts {
            match part {
                Part::Run(first, count) => new.extend_from_slice(old.get(*first..first.checked_add(*count)?)?),
                Part::Own(element) => new.push(own(element)),
            }
        }
        Some(new)
    }
}

enum Record {
    Change(State),
    Mark(FilePrint, State),
}

impl Record {
    fn state(&self) -> &State {
        match self {
            Record::Change(state) | Record::Mark(_, state) => state,
        }
    }
}

/// The records of a log that verify.
pub(crate) struct Log {
    records: Vec<Record>,
    /// Something in the log cannot be read although it was complete once: damage before its end,
    /// or content of a newer version. (An end that is cut off is normal: nobody was told yet that
    /// it is safe.)
    pub damaged: bool,
}

fn decode_state(r: &mut Reader<'_>) -> Result<State> {
    let next_id = r.varint()?;
    let count = r.count(2)?;
    let mut parts = Vec::with_capacity(count);
    for _ in 0..count {
        parts.push(match r.u8()? {
            PART_RUN => Part::Run(r.index()?, r.index()?),
            tag => Part::Own(Arc::new(storage::decode_element(tag, r)?)),
        });
    }
    let count = r.count(6)?;
    let mut drafts = Vec::with_capacity(count);
    for _ in 0..count {
        drafts.push(Draft { id: r.varint()?, height: r.finite()?, payload: r.text()? });
    }
    Ok(State { next_id, parts, drafts })
}

fn decode_payload(payload: &[u8]) -> Result<Record> {
    let mut r = Reader::new(payload);
    let unpacked;
    let body = match r.u8()? {
        0 => &payload[1..],
        1 => {
            let len = r.index()?;
            let packed = r.take(r.remaining())?;
            if len > MAX_BODY || len > packed.len().saturating_mul(255) {
                return Err(EngineError::corrupt("implausible size"));
            }
            unpacked = lz4_flex::block::decompress(packed, len).map_err(|e| EngineError::corrupt(format!("lz4: {e}")))?;
            &unpacked[..]
        }
        _ => return Err(EngineError::corrupt("unknown packing")),
    };
    let mut r = Reader::new(body);
    let record = match r.u8()? {
        BODY_CHANGE => Record::Change(decode_state(&mut r)?),
        BODY_MARK => {
            let exists = r.u8()? != 0;
            let len = r.u64()?;
            let print = FilePrint { exists, len, crc: r.u32()? };
            Record::Mark(print, decode_state(&mut r)?)
        }
        _ => return Err(EngineError::corrupt("unknown record")),
    };
    if r.remaining() != 0 {
        return Err(EngineError::corrupt("trailing data"));
    }
    Ok(record)
}

/// The payload of the record at `at` when it is complete and intact, with its sequence number.
fn record_at(bytes: &[u8], at: usize, salt: u64) -> Option<(u32, &[u8])> {
    let head = bytes.get(at..at + RECORD_HEAD)?;
    let field = |i: usize| u32::from_le_bytes([head[i], head[i + 1], head[i + 2], head[i + 3]]);
    if head[..4] != RECORD_MAGIC {
        return None;
    }
    let payload = bytes.get(at + RECORD_HEAD..(at + RECORD_HEAD).checked_add(field(4) as usize)?)?;
    (record_crc(salt, field(8), payload) == field(12)).then_some((field(8), payload))
}

impl Log {
    /// Reads the bytes of a log. Never fails: what cannot be read ends it.
    pub fn parse(bytes: &[u8]) -> Log {
        let mut log = Log { records: Vec::new(), damaged: false };
        if bytes.iter().all(|b| *b == 0) {
            return log;
        }
        let intact = bytes.len() >= HEAD_LEN && bytes[..4] == MAGIC && crc32fast::hash(&bytes[..16]).to_le_bytes() == bytes[16..20];
        if !intact || bytes[4..6] != VERSION.to_le_bytes() {
            log.damaged = true;
            return log;
        }
        let salt = u64::from_le_bytes(bytes[8..16].try_into().unwrap_or_default());
        let mut at = HEAD_LEN;
        while at < bytes.len() {
            let sequence = log.records.len() as u32;
            let Some((_, payload)) = record_at(bytes, at, salt).filter(|(found, _)| *found == sequence) else {
                // An intact record here or behind this place was written after what is missing.
                log.damaged = (at..bytes.len()).any(|i| record_at(bytes, i, salt).is_some());
                break;
            };
            match decode_payload(payload) {
                Ok(record) => log.records.push(record),
                Err(_) => {
                    log.damaged = true;
                    break;
                }
            }
            at += RECORD_HEAD + payload.len();
        }
        log
    }

    /// True when the log leads on from the page file with print `print`.
    pub fn names(&self, print: &FilePrint) -> bool {
        self.records.iter().any(|r| matches!(r, Record::Mark(p, _) if p == print))
    }

    /// What the page was at the end of the log, given the page file with print `print` and
    /// content `file`. `None` when the log does not name that file.
    pub fn replay(&self, print: &FilePrint, file: &PageData) -> Option<Content> {
        // The last mark for these bytes: whatever led back to them is over.
        let start = self.records.iter().rposition(|r| matches!(r, Record::Mark(p, _) if p == print))?;
        self.replay_from(start, file)
    }

    /// The page at the end of the log without any page file: from the last record that describes
    /// all of it. `None` when every record relies on a file.
    pub fn whole(&self) -> Option<Content> {
        let nothing = PageData::empty();
        let own = |e: &Arc<Element>| e.clone();
        let start = self.records.iter().rposition(|r| r.state().apply(&[], own).is_some())?;
        self.replay_from(start, &nothing)
    }

    fn replay_from(&self, start: usize, file: &PageData) -> Option<Content> {
        let own = |e: &Arc<Element>| e.clone();
        let base: Vec<Arc<Element>> = file.elements.iter().cloned().collect();
        let mut state = self.records[start].state();
        let mut elements = state.apply(&base, own)?;
        for record in &self.records[start + 1..] {
            if let Record::Change(change) = record {
                let Some(next) = change.apply(&elements, own) else { break };
                (elements, state) = (next, change);
            }
        }
        // Ids must stay unique whatever the counters say.
        let next_id = elements.iter().map(|e| e.id().saturating_add(1)).fold(state.next_id.max(file.next_id), u64::max);
        Some(Content { elements: elements.into_iter().collect(), next_id, drafts: Arc::new(state.drafts.clone()) })
    }

    /// True when everything the log holds at its end is on the page `file` as well, although it
    /// does not name that file. What it took over from its own file cannot be told and is not
    /// asked for.
    pub fn is_part_of(&self, file: &PageData) -> bool {
        let Some(first) = self.records.first() else { return true };
        // The page file the log began with, as elements nobody knows.
        let known = |part: &Part| if let Part::Run(first, count) = part { first.saturating_add(*count) } else { 0 };
        let unknown = first.state().parts.iter().map(known).max().unwrap_or(0);
        if unknown > MAX_ELEMENTS {
            return false;
        }
        let own = |e: &Arc<Element>| Some(e.clone());
        let mut state = first.state();
        let Some(mut elements) = state.apply(&vec![None; unknown], own) else { return false };
        for record in &self.records[1..] {
            if let Record::Change(change) = record {
                let Some(next) = change.apply(&elements, own) else { return false };
                (elements, state) = (next, change);
            }
        }
        let bytes = |element: &Element| {
            let mut w = Encoder::default();
            storage::encode_element(&mut w, element);
            w.buf
        };
        let page: HashMap<u64, &Arc<Element>> = file.elements.iter().map(|e| (e.id(), e)).collect();
        elements.iter().flatten().all(|mine| page.get(&mine.id()).is_some_and(|theirs| bytes(mine) == bytes(theirs)))
            && state.drafts.iter().all(|draft| match page.get(&draft.id).and_then(|e| e.as_box()) {
                Some(on_page) => on_page.payload == draft.payload,
                None => draft.payload.is_empty(),
            })
    }
}

/// Puts text that was being typed when the app went away into its boxes.
pub(crate) fn settle_drafts(content: Content) -> Content {
    if content.drafts.is_empty() {
        return content;
    }
    let mut elements = content.elements.clone();
    for draft in content.drafts.iter() {
        let Some(index) = elements.iter().position(|e| e.id() == draft.id) else { continue };
        let Some(old) = elements[index].as_box() else { continue };
        if draft.payload.is_empty() {
            elements.remove(index);
        } else {
            let h = if draft.height > 0.0 { draft.height } else { old.h };
            elements.set(index, Arc::new(Element::Box(BoxElement { payload: draft.payload.clone(), h, ..old.clone() })));
        }
    }
    Content { elements, next_id: content.next_id, drafts: Arc::default() }
}

// ---------------------------------------------------------------------------------------------
// Writing
// ---------------------------------------------------------------------------------------------

struct OpenLog {
    file: Arc<dyn Appender>,
    salt: u64,
    sequence: u32,
    /// Bytes that count; what a failed write left behind them does not.
    len: u64,
    /// Bytes known to be on the disk.
    synced: u64,
    /// The page as the log has it.
    content: Content,
    /// Size at which the log is started again.
    limit: u64,
}

/// A piece of the log that still has to be forced to the disk ([`PageLog::confirm`]).
pub(crate) struct Unsynced {
    file: Arc<dyn Appender>,
    salt: u64,
    len: u64,
}

impl Unsynced {
    /// Waits until the disk has it. Done without the lock of the log, so that a stroke finished
    /// meanwhile is written at once.
    pub fn sync(&self) -> std::io::Result<()> {
        self.file.sync()
    }
}

/// The log of an open page.
pub(crate) struct PageLog {
    disk: Arc<dyn Disk>,
    page: PathBuf,
    path: PathBuf,
    /// What the page file and its previous generation can be after a crash at this moment, the
    /// latest last. A log names all of them.
    files: Vec<(FilePrint, Content)>,
    open: Option<OpenLog>,
    /// There is a log on disk that is not open: it is replaced as a whole by the next one, which
    /// holds everything it holds.
    leftover: bool,
    /// There is a file at the log's place that nobody could read or move. It is not replaced.
    foreign: bool,
    /// The page file has its name on the disk. The one that was opened may have got it from a
    /// process that ended in the middle of a save.
    settled: bool,
}

/// Path of the log of the page file `page`.
pub fn log_path(page: &Path) -> PathBuf {
    sibling(page, LOG_SUFFIX)
}

impl PageLog {
    pub fn new(disk: Arc<dyn Disk>, page: &Path, print: FilePrint, file: Content, leftover: bool, foreign: bool) -> PageLog {
        PageLog { disk, page: page.to_owned(), path: log_path(page), files: vec![(print, file)], open: None, leftover, foreign, settled: false }
    }

    /// What the page file has.
    pub fn page_file(&self) -> &Content {
        &self.files.last().expect("the page file is always known").1
    }

    /// Appends whatever `now` has that the log and the page file do not have. The result has to be
    /// synced and confirmed; `None` when everything is on the disk already.
    pub fn write(&mut self, now: &Content) -> Result<Option<Unsynced>> {
        self.look();
        match &self.open {
            None if !self.leftover && self.files.last().is_some_and(|(_, file)| file.is(now)) => return Ok(None),
            None => self.start(now)?,
            Some(log) if log.content.is(now) => {}
            Some(log) => {
                let mut bytes = Vec::new();
                push_record(&mut bytes, log.salt, log.sequence, &change_body(&log.content.elements, now));
                self.append(&bytes, 1, now)?;
            }
        }
        Ok(self.unsynced())
    }

    /// Announces that the page file is about to be replaced by one with print `print` that is
    /// written from `file`, while the page is `now`. Once this is on the disk (see
    /// [`PageLog::write`]) the new page file may take its place; [`PageLog::saved`] or
    /// [`PageLog::not_saved`] follows.
    pub fn announce(&mut self, print: FilePrint, file: &Content, now: &Content) -> Result<Option<Unsynced>> {
        self.look();
        let file = file.in_file();
        let written = match &self.open {
            Some(log) => {
                let mut bytes = Vec::new();
                let mut records = 0;
                if !log.content.is(now) {
                    push_record(&mut bytes, log.salt, log.sequence, &change_body(&log.content.elements, now));
                    records = 1;
                }
                push_record(&mut bytes, log.salt, log.sequence + records, &mark_body(&print, &file, now));
                self.files.push((print, file));
                self.append(&bytes, records + 1, now)
            }
            None => {
                let complete = file.is(now);
                self.files.push((print, file));
                if self.leftover || !complete {
                    self.start(now)
                } else {
                    // No log will name the new file. One that was deleted before must not come back
                    // beside it when the power fails.
                    self.disk.sync_dir(&parent_dir(&self.path));
                    Ok(())
                }
            }
        };
        if let Err(e) = written {
            self.files.pop();
            return Err(e);
        }
        Ok(self.unsynced())
    }

    /// The page file is the announced one. Its predecessor is the previous generation now, or, when
    /// that did not work (`kept` is false), the previous generation is what it was before.
    pub fn saved(&mut self, kept: bool) {
        if !kept {
            self.files.remove(self.files.len() - 2);
        }
        let older = self.files.len().saturating_sub(2);
        self.files.drain(..older);
        self.settled = true;
    }

    /// The announced page file was not written.
    pub fn not_saved(&mut self) {
        self.files.pop();
    }

    /// The page file was replaced by one that was written from `page`, with everything the log
    /// holds, without telling the log (it could not be written).
    pub fn overtaken(&mut self, print: FilePrint, page: Content, kept: bool) {
        let drafts = !page.drafts.is_empty();
        self.files.push((print, page.in_file()));
        self.saved(kept);
        self.open = None;
        self.leftover = drafts || !self.delete();
    }

    /// The page is closed. When the page file holds everything (`clean`) the log goes.
    pub fn close(&mut self, clean: bool) {
        if self.open.take().is_some() {
            self.leftover = true;
        }
        if clean && self.leftover {
            self.leftover = !self.delete();
        }
    }

    /// `part` is on the disk, or could not be written (`ok` is false): then the log is started again.
    /// Returns whether everything up to `part` is safe.
    pub fn confirm(&mut self, part: &Unsynced, ok: bool) -> bool {
        match self.open.as_mut() {
            Some(log) if log.salt == part.salt && ok => {
                log.synced = log.synced.max(part.len);
                true
            }
            Some(log) if log.salt == part.salt => {
                // What the disk has of it is anybody's guess, and asking again would not tell.
                self.open = None;
                self.leftover = true;
                false
            }
            // Started again since, with everything there was.
            Some(_) => true,
            // Somebody else was told that the disk does not have it; such an error is told only once.
            None => false,
        }
    }

    /// Notices that the open log was taken away: its page was deleted and came back while it was
    /// open. Nobody would find what is appended to it.
    fn look(&mut self) {
        if self.open.as_ref().is_some_and(|log| !log.file.is_at(&self.path)) {
            self.open = None;
            self.leftover = self.disk.exists(&self.path);
        }
    }

    fn unsynced(&self) -> Option<Unsynced> {
        let log = self.open.as_ref().filter(|log| log.synced < log.len)?;
        Some(Unsynced { file: log.file.clone(), salt: log.salt, len: log.len })
    }

    fn append(&mut self, bytes: &[u8], records: u32, now: &Content) -> Result<()> {
        let Some(log) = self.open.as_mut() else { return Ok(()) };
        if log.len + bytes.len() as u64 > log.limit {
            return self.start(now);
        }
        if let Err(e) = log.file.write_at(log.len, bytes) {
            // Nothing may follow a record that is only partly there.
            if log.file.truncate(log.len).is_err() {
                self.open = None;
                self.leftover = true;
            }
            return Err(io_error(&self.path, e));
        }
        log.len += bytes.len() as u64;
        log.sequence += records;
        log.content = now.clone();
        Ok(())
    }

    /// Starts a new log that leads from each file that can be on disk to `now`, and puts it in the
    /// place of the one before in one step.
    fn start(&mut self, now: &Content) -> Result<()> {
        if self.foreign {
            storage::set_aside_on(&*self.disk, &self.path)?;
            self.foreign = false;
        }
        if self.leftover || !self.settled {
            // The log that is replaced names files this one does not: the page file must have its
            // name on the disk before the only log that leads on from its predecessor goes. And a
            // power cut must not leave this log beside a predecessor it does not name.
            self.disk.sync_dir(&parent_dir(&self.path));
            self.settled = true;
        }
        if self.files.iter().all(|(print, _)| print.exists) && !self.disk.exists(&self.page) {
            // The page file was taken away: the log has to hold all of the page.
            self.files.insert(0, (FilePrint::NONE, Content::of(&PageData::empty())));
        }
        let salt = new_salt();
        let mut bytes = head(salt);
        for (i, (print, file)) in self.files.iter().enumerate() {
            push_record(&mut bytes, salt, i as u32, &mark_body(print, file, now));
        }
        storage::write_atomic_on(&*self.disk, &self.path, &bytes)?;
        let len = bytes.len() as u64;
        // From here on the log on disk is the new one, whether it can be opened or not.
        self.open = None;
        self.leftover = true;
        let file = self.disk.append_to(&self.path, len).map_err(|e| io_error(&self.path, e))?;
        self.open = Some(OpenLog {
            file,
            salt,
            sequence: self.files.len() as u32,
            len,
            synced: len,
            content: now.clone(),
            limit: LOG_LIMIT.max(4 * len),
        });
        self.leftover = false;
        Ok(())
    }

    fn delete(&self) -> bool {
        self.disk.remove(&self.path).is_ok() || !self.disk.exists(&self.path)
    }
}
