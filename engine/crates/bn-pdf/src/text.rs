//! Best-effort plain text extraction for the search index.
//!
//! Walks the content stream (including form XObjects), decodes strings through the fonts'
//! encodings / `ToUnicode` maps and inserts word breaks from the glyph positions, so words
//! positioned with `Td`/`Tm`/`TJ` offsets are separated even without space characters.

use std::collections::{HashMap, HashSet};
use std::panic::{catch_unwind, AssertUnwindSafe};

use lopdf::content::Content;
use lopdf::{Dictionary, Document, Encoding, Object, ObjectId};

use crate::doc::{self, LoadedPdf, MAX_CONTENT_BYTES};
use crate::geometry::Matrix;

const MAX_FORM_DEPTH: usize = 6;
/// Text beyond this many characters per page is dropped (the index does not need more).
const MAX_PAGE_CHARS: usize = 200_000;
const MAX_CID_WIDTHS: usize = 65_536;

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
    let resources = doc::page_resources(d, page_id);
    let mut extractor = Extractor { doc: d, out: String::new(), last: None, visited_forms: HashSet::new() };
    extractor.run(&content, resources, Matrix::IDENTITY, 0);
    let collapsed: String = extractor.out.split_whitespace().collect::<Vec<_>>().join(" ");
    collapsed.chars().filter(|c| !c.is_control()).collect()
}

struct FontInfo<'a> {
    encoding: Option<Encoding<'a>>,
    two_byte: bool,
    first_char: i64,
    widths: Vec<f64>,
    cid_widths: HashMap<u32, f64>,
    default_width: f64,
}

impl FontInfo<'_> {
    fn width(&self, code: u32) -> f64 {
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
struct TextState {
    char_spacing: f64,
    word_spacing: f64,
    h_scale: f64,
    leading: f64,
    size: f64,
}

struct Extractor<'a> {
    doc: &'a Document,
    out: String,
    /// Device position and font size where the previous glyph run ended.
    last: Option<(f64, f64, f64)>,
    visited_forms: HashSet<ObjectId>,
}

impl<'a> Extractor<'a> {
    fn run(&mut self, content: &[u8], resources: Option<&'a Dictionary>, base_ctm: Matrix, depth: usize) {
        let Ok(content) = Content::decode(content) else { return };
        let d = self.doc;

        // Font dictionaries are cloned so ToUnicode can take precedence over /Encoding.
        let mut font_dicts: Vec<(Vec<u8>, Dictionary)> = Vec::new();
        if let Some(fonts) = resources.and_then(|r| doc::get_dict(d, r, b"Font")) {
            for (name, value) in fonts.iter() {
                if let Some(font) = doc::as_dict(d, value) {
                    let mut font = font.clone();
                    if font.has(b"ToUnicode") {
                        font.remove(b"Encoding");
                    }
                    font_dicts.push((name.clone(), font));
                }
            }
        }
        let fonts: HashMap<&[u8], FontInfo> = font_dicts.iter().map(|(name, dict)| (name.as_slice(), font_info(d, dict))).collect();

        let mut ctm = base_ctm;
        let mut stack: Vec<(Matrix, TextState, Option<&[u8]>)> = Vec::new();
        let mut state = TextState { char_spacing: 0.0, word_spacing: 0.0, h_scale: 1.0, leading: 0.0, size: 0.0 };
        let mut font: Option<&[u8]> = None;
        let mut tm = Matrix::IDENTITY;
        let mut tlm = Matrix::IDENTITY;

        let num = |o: Option<&Object>| o.and_then(|o| doc::number(d, o)).unwrap_or(0.0);

        for op in &content.operations {
            if self.out.len() > MAX_PAGE_CHARS {
                return;
            }
            let operands = &op.operands;
            match op.operator.as_str() {
                "q" => stack.push((ctm, state, font)),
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
                "ET" => self.separate(),
                "Tf" => {
                    font = operands.first().and_then(|o| o.as_name().ok());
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
                    let Some(info) = font.and_then(|f| fonts.get(f)) else { continue };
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
                            Object::String(bytes, _) => self.show(bytes, info, &state, &mut tm, &ctm),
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
        let Ok(content) = stream.decompressed_content_with_limit(MAX_CONTENT_BYTES).or_else(|_| {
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

    fn separate(&mut self) {
        if !self.out.ends_with(' ') && !self.out.is_empty() {
            self.out.push(' ');
        }
    }

    fn show(&mut self, bytes: &[u8], info: &FontInfo, state: &TextState, tm: &mut Matrix, ctm: &Matrix) {
        let to_device = tm.then(ctm);
        let (x, y) = to_device.apply(0.0, 0.0);
        let (dx, dy) = to_device.apply_vector(1.0, 0.0);
        let dir_len = (dx * dx + dy * dy).sqrt();
        let size = (state.size.abs() * to_device.determinant().abs().sqrt()).max(0.1);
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

        if let Some(encoding) = &info.encoding {
            if let Ok(text) = Document::decode_text(encoding, bytes) {
                self.out.push_str(&text);
            }
        }

        // Advance the text matrix by the glyph widths.
        let mut advance = 0.0;
        if info.two_byte {
            for pair in bytes.chunks(2) {
                let code = if pair.len() == 2 { u16::from_be_bytes([pair[0], pair[1]]) as u32 } else { pair[0] as u32 };
                advance += info.width(code) / 1000.0 * state.size + state.char_spacing;
            }
        } else {
            for b in bytes {
                advance += info.width(*b as u32) / 1000.0 * state.size + state.char_spacing;
                if *b == b' ' {
                    advance += state.word_spacing;
                }
            }
        }
        *tm = Matrix::translate(advance * state.h_scale, 0.0).then(tm);
        let end = tm.then(ctm).apply(0.0, 0.0);
        self.last = Some((end.0, end.1, size));
    }
}

fn font_info<'a>(d: &'a Document, font: &'a Dictionary) -> FontInfo<'a> {
    let two_byte = doc::get_name(d, font, b"Subtype") == Some(b"Type0");
    // Two byte fonts without a ToUnicode map (and without a Unicode CMap) cannot be decoded;
    // the standard encoding fallback would only produce garbage.
    let decodable = !two_byte || font.has(b"ToUnicode") || doc::get_name(d, font, b"Encoding").is_some_and(|n| n.starts_with(b"Uni"));
    let encoding = if decodable { font.get_font_encoding_with_limit(d, MAX_CONTENT_BYTES).ok() } else { None };
    let mut info = FontInfo {
        encoding,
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
