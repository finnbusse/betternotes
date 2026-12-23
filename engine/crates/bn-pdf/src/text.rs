//! Best-effort plain text extraction for the search index, and the walk over the text of a page
//! that it shares with [`rows`](crate::rows).
//!
//! [`Walker`] follows the content stream (including form XObjects) and hands every shown string
//! with its font and position to a [`Sink`]. The sink for plain text decodes the strings through
//! the fonts' encodings / `ToUnicode` maps and inserts word breaks from the glyph positions, so
//! words positioned with `Td`/`Tm`/`TJ` offsets are separated even without space characters.

use std::collections::{HashMap, HashSet};
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::rc::Rc;
use std::sync::LazyLock;

use lopdf::content::Content;
use lopdf::{dictionary, Dictionary, Document, Encoding, Object, ObjectId};

use crate::doc::{self, LoadedPdf, MAX_CONTENT_BYTES};
use crate::geometry::Matrix;

const MAX_FORM_DEPTH: usize = 6;
/// Text beyond this many characters per page is dropped (the index does not need more).
const MAX_PAGE_CHARS: usize = 200_000;
const MAX_CID_WIDTHS: usize = 65_536;
/// What reading a content stream costs at least, however short it is.
const MIN_COST: usize = 256;
/// Stands for a font whose `/ToUnicode` map cannot be read; it has the standard encoding.
static UNKNOWN_FONT: LazyLock<Dictionary> = LazyLock::new(|| dictionary! { "Type" => "Font" });

/// Text of pages `[from, to)`; one string per page, empty when nothing could be extracted.
/// Never fails: unreadable files or pages yield empty strings.
pub fn extract_text(path: &str, from: i64, to: i64) -> Vec<String> {
    let count = to.saturating_sub(from).clamp(0, 1_000_000) as usize;
    let loaded = catch_unwind(|| doc::load(path)).ok().and_then(Result::ok);
    let Some(pdf) = loaded.filter(|p| !p.locked) else { return vec![String::new(); count] };
    (0..count)
        .map(|offset| {
            let index = usize::try_from(from + offset as i64).ok();
            match index.and_then(|i| pdf.pages.get(i)) {
                Some(page_id) => catch_unwind(AssertUnwindSafe(|| page_text(&pdf, *page_id))).unwrap_or_default(),
                None => String::new(),
            }
        })
        .collect()
}

/// Text of one page with whitespace collapsed.
pub fn page_text(pdf: &LoadedPdf, page_id: ObjectId) -> String {
    let d = &pdf.doc;
    let Ok(content) = d.get_page_content_with_limit(page_id, MAX_CONTENT_BYTES) else { return String::new() };
    let mut walker = Walker::new(d, PlainText { out: String::new(), last: None }, usize::MAX);
    walker.run(&content, doc::page_resources(d, page_id), Matrix::IDENTITY, 0);
    let collapsed: String = walker.sink.out.split_whitespace().collect::<Vec<_>>().join(" ");
    collapsed.chars().filter(|c| !c.is_control()).collect()
}

/// The glyph widths of a font.
pub(crate) struct Widths {
    /// Codes are two bytes long (`Type0` fonts).
    pub two_byte: bool,
    pub first_char: i64,
    /// Widths of the codes from `first_char` on, in 1/1000 of the font size.
    pub widths: Vec<f64>,
    pub cid_widths: HashMap<u32, f64>,
    /// Width of the codes that have none.
    pub default_width: f64,
}

impl Widths {
    pub fn width(&self, code: u32) -> f64 {
        if self.two_byte {
            return self.cid_widths.get(&code).copied().unwrap_or(self.default_width);
        }
        let index = code as i64 - self.first_char;
        if index >= 0 {
            if let Some(w) = self.widths.get(index as usize) {
                if *w > 0.0 {
                    return *w;
                }
            }
        }
        self.default_width
    }
}

#[derive(Clone, Copy)]
pub(crate) struct TextState {
    pub char_spacing: f64,
    pub word_spacing: f64,
    pub h_scale: f64,
    pub leading: f64,
    pub size: f64,
}

/// A string as it is shown on the page.
pub(crate) struct Run<'r> {
    pub bytes: &'r [u8],
    pub state: &'r TextState,
    /// The text matrix at its start.
    pub tm: Matrix,
    pub ctm: Matrix,
}

impl Run<'_> {
    /// Calls `each` with the code of every glyph and the place where it starts, in text space
    /// before horizontal scaling, and returns the place where the next string starts.
    pub fn glyphs(&self, widths: &Widths, mut each: impl FnMut(u32, f64)) -> f64 {
        let mut at = 0.0;
        for code in self.bytes.chunks(if widths.two_byte { 2 } else { 1 }) {
            let code = code.iter().fold(0, |code, byte| code << 8 | *byte as u32);
            each(code, at);
            at += widths.width(code) / 1000.0 * self.state.size + self.state.char_spacing;
            if !widths.two_byte && code == b' ' as u32 {
                at += self.state.word_spacing;
            }
        }
        at
    }
}

/// Receives the text of a page from a [`Walker`].
pub(crate) trait Sink<'a> {
    /// What the sink has to know about a font.
    type Font;

    fn font(&mut self, doc: &'a Document, font: &'a Dictionary) -> Self::Font;

    /// Takes a string and returns its length in text space before horizontal scaling
    /// ([`Run::glyphs`]).
    fn show(&mut self, run: &Run, font: &Self::Font) -> f64;

    /// The text object ended.
    fn end_text(&mut self) {}

    /// True when the sink needs no more text of the page.
    fn is_full(&self) -> bool;
}

/// Follows a content stream with its form XObjects and keeps track of the text state.
pub(crate) struct Walker<'a, S: Sink<'a>> {
    doc: &'a Document,
    pub sink: S,
    /// Bytes of content that may still be read.
    budget: usize,
    /// The fonts used so far, by the address of their dictionary in `doc`.
    fonts: HashMap<*const Dictionary, Rc<S::Font>>,
    visited_forms: HashSet<ObjectId>,
}

impl<'a, S: Sink<'a>> Walker<'a, S> {
    /// `budget` is the number of bytes of content to read in all; what goes beyond is left out.
    pub fn new(doc: &'a Document, sink: S, budget: usize) -> Walker<'a, S> {
        Walker { doc, sink, budget, fonts: HashMap::new(), visited_forms: HashSet::new() }
    }

    fn font(&mut self, resources: Option<&'a Dictionary>, name: &[u8]) -> Option<Rc<S::Font>> {
        let fonts = doc::get_dict(self.doc, resources?, b"Font")?;
        let dict = doc::as_dict(self.doc, fonts.get(name).ok()?)?;
        if let Some(font) = self.fonts.get(&std::ptr::from_ref(dict)) {
            return Some(font.clone());
        }
        let font = Rc::new(self.sink.font(self.doc, dict));
        self.fonts.insert(dict, font.clone());
        Some(font)
    }

    /// Follows one content stream whose user space is mapped by `base_ctm`.
    pub fn run(&mut self, content: &[u8], resources: Option<&'a Dictionary>, base_ctm: Matrix, depth: usize) {
        let Some(budget) = self.budget.checked_sub(content.len().max(MIN_COST)) else { return };
        self.budget = budget;
        let Ok(content) = Content::decode(content) else { return };
        let d = self.doc;

        let mut ctm = base_ctm;
        let mut stack = Vec::new();
        let mut state = TextState { char_spacing: 0.0, word_spacing: 0.0, h_scale: 1.0, leading: 0.0, size: 0.0 };
        let mut font: Option<Rc<S::Font>> = None;
        let mut tm = Matrix::IDENTITY;
        let mut tlm = Matrix::IDENTITY;

        let num = |o: Option<&Object>| o.and_then(|o| doc::number(d, o)).unwrap_or(0.0);

        for op in &content.operations {
            if self.sink.is_full() {
                return;
            }
            let operands = &op.operands;
            match op.operator.as_str() {
                "q" => stack.push((ctm, state, font.clone())),
                "Q" => {
                    if let Some((c, s, f)) = stack.pop() {
                        ctm = c;
                        state = s;
                        font = f;
                    }
                }
                "cm" if operands.len() == 6 => {
                    let v: Vec<f64> = operands.iter().map(|o| num(Some(o))).collect();
                    ctm = Matrix::new(v[0], v[1], v[2], v[3], v[4], v[5]).then(&ctm);
                }
                "BT" => {
                    tm = Matrix::IDENTITY;
                    tlm = Matrix::IDENTITY;
                }
                "ET" => self.sink.end_text(),
                "Tf" => {
                    font = operands.first().and_then(|o| o.as_name().ok()).and_then(|name| self.font(resources, name));
                    state.size = num(operands.get(1));
                }
                "Tc" => state.char_spacing = num(operands.first()),
                "Tw" => state.word_spacing = num(operands.first()),
                "Tz" => state.h_scale = num(operands.first()) / 100.0,
                "TL" => state.leading = num(operands.first()),
                "Td" | "TD" => {
                    let (tx, ty) = (num(operands.first()), num(operands.get(1)));
                    if op.operator == "TD" {
                        state.leading = -ty;
                    }
                    tlm = Matrix::translate(tx, ty).then(&tlm);
                    tm = tlm;
                }
                "Tm" if operands.len() == 6 => {
                    let v: Vec<f64> = operands.iter().map(|o| num(Some(o))).collect();
                    tlm = Matrix::new(v[0], v[1], v[2], v[3], v[4], v[5]);
                    tm = tlm;
                }
                "T*" => {
                    tlm = Matrix::translate(0.0, -state.leading).then(&tlm);
                    tm = tlm;
                }
                "Tj" | "'" | "\"" | "TJ" => {
                    if op.operator == "'" || op.operator == "\"" {
                        tlm = Matrix::translate(0.0, -state.leading).then(&tlm);
                        tm = tlm;
                    }
                    let Some(font) = &font else { continue };
                    let shown: Vec<&Object> = match op.operator.as_str() {
                        "\"" => operands.get(2).into_iter().collect(),
                        "TJ" => match operands.first() {
                            Some(Object::Array(items)) => items.iter().collect(),
                            _ => Vec::new(),
                        },
                        _ => operands.first().into_iter().collect(),
                    };
                    for item in shown {
                        match item {
                            Object::String(bytes, _) => {
                                let advance = self.sink.show(&Run { bytes, state: &state, tm, ctm }, font);
                                tm = Matrix::translate(advance * state.h_scale, 0.0).then(&tm);
                            }
                            Object::Integer(_) | Object::Real(_) => {
                                let adjust = num(Some(item));
                                let dx = -adjust / 1000.0 * state.size * state.h_scale;
                                tm = Matrix::translate(dx, 0.0).then(&tm);
                            }
                            _ => {}
                        }
                    }
                }
                "Do" if depth < MAX_FORM_DEPTH => {
                    let Some(name) = operands.first().and_then(|o| o.as_name().ok()) else { continue };
                    self.form(name, resources, ctm, depth);
                }
                _ => {}
            }
        }
    }

    fn form(&mut self, name: &[u8], resources: Option<&'a Dictionary>, ctm: Matrix, depth: usize) {
        let d = self.doc;
        let Some(xobjects) = resources.and_then(|r| doc::get_dict(d, r, b"XObject")) else { return };
        let Ok(Object::Reference(id)) = xobjects.get(name) else { return };
        if !self.visited_forms.insert(*id) {
            return;
        }
        let Ok(Object::Stream(stream)) = d.get_object(*id) else { return };
        if doc::get_name(d, &stream.dict, b"Subtype") != Some(b"Form") {
            return;
        }
        let Ok(content) = stream.decompressed_content_with_limit(MAX_CONTENT_BYTES.min(self.budget)).or_else(|_| {
            if stream.dict.has(b"Filter") {
                Err(())
            } else {
                Ok(stream.content.clone())
            }
        }) else {
            return;
        };
        let matrix = match doc::get(d, &stream.dict, b"Matrix") {
            Some(Object::Array(v)) if v.len() == 6 => {
                let n: Vec<f64> = v.iter().map(|o| doc::number(d, o).unwrap_or(0.0)).collect();
                Matrix::new(n[0], n[1], n[2], n[3], n[4], n[5])
            }
            _ => Matrix::IDENTITY,
        };
        let form_resources = doc::get_dict(d, &stream.dict, b"Resources").or(resources);
        self.run(&content, form_resources, matrix.then(&ctm), depth + 1);
        self.visited_forms.remove(id);
    }
}

/// Plain text with word breaks.
struct PlainText {
    out: String,
    /// Device position and font size where the previous glyph run ended.
    last: Option<(f64, f64, f64)>,
}

struct TextFont<'a> {
    encoding: Option<Encoding<'a>>,
    widths: Widths,
}

impl PlainText {
    fn separate(&mut self) {
        if !self.out.ends_with(' ') && !self.out.is_empty() {
            self.out.push(' ');
        }
    }
}

impl<'a> Sink<'a> for PlainText {
    type Font = TextFont<'a>;

    fn font(&mut self, doc: &'a Document, font: &'a Dictionary) -> TextFont<'a> {
        TextFont { encoding: encoding(doc, font), widths: widths(doc, font) }
    }

    fn show(&mut self, run: &Run, font: &TextFont<'a>) -> f64 {
        let to_device = run.tm.then(&run.ctm);
        let (x, y) = to_device.apply(0.0, 0.0);
        let (dx, dy) = to_device.apply_vector(1.0, 0.0);
        let dir_len = (dx * dx + dy * dy).sqrt();
        let size = (run.state.size.abs() * to_device.determinant().abs().sqrt()).max(0.1);
        if let Some((lx, ly, last_size)) = self.last {
            let reference = size.max(last_size);
            let (gx, gy) = (x - lx, y - ly);
            let (along, across) = if dir_len > 1e-9 {
                ((gx * dx + gy * dy) / dir_len, (gx * dy - gy * dx) / dir_len)
            } else {
                (gx, gy)
            };
            if across.abs() > 0.5 * reference || along > 0.15 * reference || along < -0.5 * reference {
                self.separate();
            }
        }

        if let Some(encoding) = &font.encoding {
            if let Ok(text) = Document::decode_text(encoding, run.bytes) {
                self.out.push_str(&text);
            }
        }

        let advance = run.glyphs(&font.widths, |_, _| {});
        let end = Matrix::translate(advance * run.state.h_scale, 0.0).then(&run.tm).then(&run.ctm).apply(0.0, 0.0);
        self.last = Some((end.0, end.1, size));
        advance
    }

    fn end_text(&mut self) {
        self.separate();
    }

    fn is_full(&self) -> bool {
        self.out.len() > MAX_PAGE_CHARS
    }
}

/// How the codes of a font are decoded; a `/ToUnicode` map takes precedence over `/Encoding`.
fn encoding<'a>(d: &'a Document, font: &'a Dictionary) -> Option<Encoding<'a>> {
    if font.has(b"ToUnicode") {
        let mut font = font.clone();
        font.remove(b"Encoding");
        return match font.get_font_encoding_with_limit(d, MAX_CONTENT_BYTES) {
            Ok(Encoding::UnicodeMapEncoding(map)) => Some(Encoding::UnicodeMapEncoding(map)),
            Ok(_) => UNKNOWN_FONT.get_font_encoding(d).ok(),
            Err(_) => None,
        };
    }
    // Two byte fonts without a ToUnicode map (and without a Unicode CMap) cannot be decoded;
    // the standard encoding fallback would only produce garbage.
    let is_decodable = !is_two_byte(d, font) || doc::get_name(d, font, b"Encoding").is_some_and(|n| n.starts_with(b"Uni"));
    is_decodable.then(|| font.get_font_encoding_with_limit(d, MAX_CONTENT_BYTES).ok()).flatten()
}

fn is_two_byte(d: &Document, font: &Dictionary) -> bool {
    doc::get_name(d, font, b"Subtype") == Some(b"Type0")
}

/// The glyph widths given in a font dictionary.
pub(crate) fn widths(d: &Document, font: &Dictionary) -> Widths {
    let two_byte = is_two_byte(d, font);
    let mut info = Widths {
        two_byte,
        first_char: 0,
        widths: Vec::new(),
        cid_widths: HashMap::new(),
        default_width: if two_byte { 1000.0 } else { 500.0 },
    };
    if two_byte {
        let descendant = match doc::get(d, font, b"DescendantFonts") {
            Some(Object::Array(items)) => items.first().and_then(|o| doc::as_dict(d, o)),
            _ => None,
        };
        if let Some(cid_font) = descendant {
            if let Some(dw) = doc::get_number(d, cid_font, b"DW") {
                info.default_width = dw;
            }
            if let Some(Object::Array(w)) = doc::get(d, cid_font, b"W") {
                parse_cid_widths(d, w, &mut info.cid_widths);
            }
        }
    } else {
        info.first_char = doc::get_number(d, font, b"FirstChar").unwrap_or(0.0) as i64;
        if let Some(Object::Array(w)) = doc::get(d, font, b"Widths") {
            info.widths = w.iter().map(|o| doc::number(d, o).unwrap_or(0.0)).collect();
        }
        if let Some(descriptor) = doc::get_dict(d, font, b"FontDescriptor") {
            if let Some(missing) = doc::get_number(d, descriptor, b"MissingWidth").filter(|w| *w > 0.0) {
                info.default_width = missing;
            }
        }
    }
    info
}

/// Parses a CIDFont `/W` array: `c [w1 w2 …]` or `c_first c_last w`.
fn parse_cid_widths(d: &Document, w: &[Object], out: &mut HashMap<u32, f64>) {
    let mut i = 0;
    while i < w.len() && out.len() < MAX_CID_WIDTHS {
        let Some(first) = doc::number(d, &w[i]) else { return };
        match w.get(i + 1).and_then(|o| doc::deref(d, o)) {
            Some(Object::Array(list)) => {
                for (k, value) in list.iter().enumerate() {
                    if let Some(width) = doc::number(d, value) {
                        out.insert(first as u32 + k as u32, width);
                    }
                }
                i += 2;
            }
            Some(_) => {
                let (Some(last), Some(width)) = (doc::number(d, &w[i + 1]), w.get(i + 2).and_then(|o| doc::number(d, o))) else {
                    return;
                };
                let (first, last) = (first as u32, last as u32);
                for code in first..=last.min(first.saturating_add(MAX_CID_WIDTHS as u32)) {
                    out.insert(code, width);
                }
                i += 3;
            }
            None => return,
        }
    }
}
