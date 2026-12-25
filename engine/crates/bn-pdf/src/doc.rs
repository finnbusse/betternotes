//! Loading documents and resolving page attributes, destinations and text strings.

use std::collections::{HashMap, HashSet};

use lopdf::{Dictionary, Document, LoadOptions, Object, ObjectId};

use crate::geometry::{PageGeometry, Rect};

/// Upper bound for following reference chains, parent links and tree depths.
const MAX_DEPTH: usize = 64;

/// Upper bound for the decompressed size of one page's content.
pub const MAX_CONTENT_BYTES: usize = 128 * 1024 * 1024;

/// A loaded PDF with its page list.
pub struct LoadedPdf {
    pub doc: Document,
    /// Page object ids in page order.
    pub pages: Vec<ObjectId>,
    /// Page object id → zero based page index.
    pub page_index: HashMap<ObjectId, usize>,
    /// True when the file is encrypted and cannot be opened without a password.
    pub locked: bool,
}

impl LoadedPdf {
    pub fn page(&self, index: i64) -> Result<ObjectId, String> {
        usize::try_from(index)
            .ok()
            .and_then(|i| self.pages.get(i).copied())
            .ok_or_else(|| format!("page {index} does not exist (the file has {} pages)", self.pages.len()))
    }
}

/// Loads a PDF. Encrypted files that open with the empty user password are decrypted;
/// files that need a password come back with `locked = true` and no pages.
pub fn load(path: &str) -> Result<LoadedPdf, String> {
    load_with(path, LoadOptions::default())
}

/// [`load`] for those who want to know what is written on a page: the pictures, nearly all of a
/// scanned book, are left in the file. So it takes the memory of the file once, not twice.
pub fn load_text(path: &str) -> Result<LoadedPdf, String> {
    let pdf = load_with(path, LoadOptions::with_filter(without_pictures))?;
    // A file whose list of objects is wrong is only repaired when everything is asked for.
    if pdf.pages.is_empty() && !pdf.locked {
        return load(path);
    }
    Ok(pdf)
}

/// Keeps every object that is no picture.
fn without_pictures(id: ObjectId, object: &mut Object) -> Option<(ObjectId, Object)> {
    match object {
        Object::Stream(stream) if stream.dict.get(b"Subtype").and_then(Object::as_name).is_ok_and(|name| name == b"Image") => None,
        // What is returned for a stream is not looked at, only whether it is kept.
        Object::Stream(_) => Some((id, Object::Null)),
        _ => Some((id, object.clone())),
    }
}

fn load_with(path: &str, options: LoadOptions) -> Result<LoadedPdf, String> {
    let doc = Document::load_with_options(path, options).map_err(|e| format!("cannot read PDF {path}: {e}"))?;
    let locked = doc.trailer.has(b"Encrypt");
    let pages: Vec<ObjectId> = if locked { Vec::new() } else { doc.page_iter().collect() };
    let page_index = pages.iter().enumerate().map(|(i, id)| (*id, i)).collect();
    Ok(LoadedPdf { doc, pages, page_index, locked })
}

/// Follows references until a non-reference object is reached.
pub fn deref<'a>(doc: &'a Document, mut object: &'a Object) -> Option<&'a Object> {
    for _ in 0..MAX_DEPTH {
        match object {
            Object::Reference(id) => object = doc.get_object(*id).ok()?,
            other => return Some(other),
        }
    }
    None
}

pub fn get<'a>(doc: &'a Document, dict: &'a Dictionary, key: &[u8]) -> Option<&'a Object> {
    deref(doc, dict.get(key).ok()?)
}

pub fn get_dict<'a>(doc: &'a Document, dict: &'a Dictionary, key: &[u8]) -> Option<&'a Dictionary> {
    match get(doc, dict, key)? {
        Object::Dictionary(d) => Some(d),
        Object::Stream(s) => Some(&s.dict),
        _ => None,
    }
}

pub fn get_name<'a>(doc: &'a Document, dict: &'a Dictionary, key: &[u8]) -> Option<&'a [u8]> {
    match get(doc, dict, key)? {
        Object::Name(n) => Some(n.as_slice()),
        _ => None,
    }
}

pub fn get_number(doc: &Document, dict: &Dictionary, key: &[u8]) -> Option<f64> {
    number(doc, dict.get(key).ok()?)
}

pub fn number(doc: &Document, object: &Object) -> Option<f64> {
    match deref(doc, object)? {
        Object::Integer(i) => Some(*i as f64),
        Object::Real(r) if r.is_finite() => Some(*r as f64),
        _ => None,
    }
}

pub fn as_dict<'a>(doc: &'a Document, object: &'a Object) -> Option<&'a Dictionary> {
    match deref(doc, object)? {
        Object::Dictionary(d) => Some(d),
        Object::Stream(s) => Some(&s.dict),
        _ => None,
    }
}

pub fn rect(doc: &Document, object: &Object) -> Option<Rect> {
    let Object::Array(items) = deref(doc, object)? else { return None };
    if items.len() < 4 {
        return None;
    }
    let v: Vec<f64> = items.iter().take(4).filter_map(|o| number(doc, o)).collect();
    if v.len() != 4 {
        return None;
    }
    let r = Rect::from_corners(v[0], v[1], v[2], v[3]);
    r.is_finite().then_some(r)
}

/// Looks up an inheritable page attribute (`MediaBox`, `CropBox`, `Rotate`, `Resources`),
/// walking up the page tree.
pub fn inherited<'a>(doc: &'a Document, page_id: ObjectId, key: &[u8]) -> Option<&'a Object> {
    let mut node = doc.get_dictionary(page_id).ok()?;
    let mut seen = HashSet::new();
    for _ in 0..MAX_DEPTH {
        if let Ok(value) = node.get(key) {
            if let Some(resolved) = deref(doc, value) {
                if !matches!(resolved, Object::Null) {
                    return Some(resolved);
                }
            }
        }
        let parent = node.get(b"Parent").ok()?.as_reference().ok()?;
        if !seen.insert(parent) {
            return None;
        }
        node = doc.get_dictionary(parent).ok()?;
    }
    None
}

/// Display geometry of a page.
pub fn page_geometry(doc: &Document, page_id: ObjectId) -> PageGeometry {
    let media = inherited(doc, page_id, b"MediaBox").and_then(|o| rect(doc, o));
    let crop = inherited(doc, page_id, b"CropBox").and_then(|o| rect(doc, o));
    let rotate = inherited(doc, page_id, b"Rotate").and_then(|o| number(doc, o)).unwrap_or(0.0) as i64;
    PageGeometry::new(media, crop, rotate)
}

/// The resource dictionary that applies to a page (possibly inherited).
pub fn page_resources(doc: &Document, page_id: ObjectId) -> Option<&Dictionary> {
    match inherited(doc, page_id, b"Resources")? {
        Object::Dictionary(d) => Some(d),
        _ => None,
    }
}

/// Resolves a destination (explicit array, name, string, or a dictionary with `/D`) to its
/// explicit destination array.
pub fn resolve_dest<'a>(doc: &'a Document, dest: &'a Object) -> Option<&'a Vec<Object>> {
    let mut current = dest;
    for _ in 0..8 {
        match deref(doc, current)? {
            Object::Array(items) => return Some(items),
            Object::Dictionary(d) => current = d.get(b"D").ok()?,
            Object::Name(name) => current = lookup_named_dest(doc, name, true)?,
            Object::String(name, _) => current = lookup_named_dest(doc, name, false)?,
            _ => return None,
        }
    }
    None
}

/// Finds a named destination: names in the catalog's `/Dests` dictionary (PDF 1.1) and strings
/// in the `/Names /Dests` name tree; both places are searched for either kind as producers mix
/// them up.
fn lookup_named_dest<'a>(doc: &'a Document, name: &[u8], prefer_dests_dict: bool) -> Option<&'a Object> {
    let catalog = doc.catalog().ok()?;
    let from_dict = || get_dict(doc, catalog, b"Dests").and_then(|d| d.get(name).ok());
    let from_tree = || {
        let names = get_dict(doc, catalog, b"Names")?;
        let root = get_dict(doc, names, b"Dests")?;
        name_tree_lookup(doc, root, name, 0)
    };
    if prefer_dests_dict {
        from_dict().or_else(from_tree)
    } else {
        from_tree().or_else(from_dict)
    }
}

fn name_tree_lookup<'a>(doc: &'a Document, node: &'a Dictionary, key: &[u8], depth: usize) -> Option<&'a Object> {
    if depth > MAX_DEPTH {
        return None;
    }
    if let Some(Object::Array(names)) = get(doc, node, b"Names") {
        for pair in names.chunks(2) {
            if let [k, v] = pair {
                if let Some(Object::String(bytes, _)) = deref(doc, k) {
                    if bytes.as_slice() == key {
                        return Some(v);
                    }
                }
            }
        }
    }
    if let Some(Object::Array(kids)) = get(doc, node, b"Kids") {
        for kid in kids {
            let Some(kid_dict) = as_dict(doc, kid) else { continue };
            if let Some(Object::Array(limits)) = get(doc, kid_dict, b"Limits") {
                if let (Some(Object::String(lo, _)), Some(Object::String(hi, _))) =
                    (limits.first().and_then(|o| deref(doc, o)), limits.get(1).and_then(|o| deref(doc, o)))
                {
                    if key < lo.as_slice() || key > hi.as_slice() {
                        continue;
                    }
                }
            }
            if let Some(found) = name_tree_lookup(doc, kid_dict, key, depth + 1) {
                return Some(found);
            }
        }
    }
    None
}

/// Zero based page index of an explicit destination array.
pub fn dest_page(pdf: &LoadedPdf, dest: &[Object]) -> Option<usize> {
    match dest.first()? {
        Object::Reference(id) => pdf.page_index.get(id).copied(),
        // Some producers write page numbers instead of references for local destinations.
        Object::Integer(i) => usize::try_from(*i).ok().filter(|i| *i < pdf.pages.len()),
        _ => None,
    }
}

/// Destination of a link annotation or outline item: `/Dest`, or `/A` with a `GoTo` action.
pub fn item_dest<'a>(doc: &'a Document, item: &'a Dictionary) -> Option<&'a Vec<Object>> {
    if let Ok(dest) = item.get(b"Dest") {
        return resolve_dest(doc, dest);
    }
    let action = get_dict(doc, item, b"A")?;
    if get_name(doc, action, b"S")? != b"GoTo" {
        return None;
    }
    resolve_dest(doc, action.get(b"D").ok()?)
}

/// Decodes a PDF text string (UTF-16BE/LE with BOM, UTF-8 with BOM, or PDFDocEncoding).
pub fn decode_text_string(bytes: &[u8]) -> String {
    if bytes.len() >= 2 && bytes[0] == 0xFE && bytes[1] == 0xFF {
        let units: Vec<u16> = bytes[2..].chunks_exact(2).map(|c| u16::from_be_bytes([c[0], c[1]])).collect();
        return String::from_utf16_lossy(&units);
    }
    if bytes.len() >= 2 && bytes[0] == 0xFF && bytes[1] == 0xFE {
        let units: Vec<u16> = bytes[2..].chunks_exact(2).map(|c| u16::from_le_bytes([c[0], c[1]])).collect();
        return String::from_utf16_lossy(&units);
    }
    if bytes.len() >= 3 && bytes[..3] == [0xEF, 0xBB, 0xBF] {
        return String::from_utf8_lossy(&bytes[3..]).into_owned();
    }
    bytes.iter().map(|b| pdf_doc_char(*b)).collect()
}

/// PDFDocEncoding → Unicode (differs from Latin-1 in 0x18..0x1F and 0x80..0xA0).
fn pdf_doc_char(b: u8) -> char {
    const HIGH: [char; 33] = [
        '\u{2022}', '\u{2020}', '\u{2021}', '\u{2026}', '\u{2014}', '\u{2013}', '\u{0192}', '\u{2044}', '\u{2039}',
        '\u{203A}', '\u{2212}', '\u{2030}', '\u{201E}', '\u{201C}', '\u{201D}', '\u{2018}', '\u{2019}', '\u{201A}',
        '\u{2122}', '\u{FB01}', '\u{FB02}', '\u{0141}', '\u{0152}', '\u{0160}', '\u{0178}', '\u{017D}', '\u{0131}',
        '\u{0142}', '\u{0153}', '\u{0161}', '\u{017E}', '\u{FFFD}', '\u{20AC}',
    ];
    const LOW: [char; 8] = ['\u{02D8}', '\u{02C7}', '\u{02C6}', '\u{02D9}', '\u{02DD}', '\u{02DB}', '\u{02DA}', '\u{02DC}'];
    match b {
        0x18..=0x1F => LOW[(b - 0x18) as usize],
        0x80..=0xA0 => HIGH[(b - 0x80) as usize],
        _ => b as char,
    }
}

/// Encodes a text string for the PDF: plain ASCII stays a literal, everything else becomes
/// UTF-16BE with a byte order mark.
pub fn encode_text_string(text: &str) -> Object {
    if text.bytes().all(|b| (0x20..0x7F).contains(&b)) {
        Object::string_literal(text.as_bytes().to_vec())
    } else {
        let mut bytes = vec![0xFE, 0xFF];
        for unit in text.encode_utf16() {
            bytes.extend_from_slice(&unit.to_be_bytes());
        }
        Object::String(bytes, lopdf::StringFormat::Hexadecimal)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn text_strings_round_trip() {
        assert_eq!(decode_text_string(b"Hello"), "Hello");
        assert_eq!(decode_text_string(&[0x80, 0x41]), "\u{2022}A");
        assert_eq!(decode_text_string(&[0xE4]), "ä");
        let Object::String(bytes, _) = encode_text_string("Grüße ✓") else { panic!() };
        assert_eq!(decode_text_string(&bytes), "Grüße ✓");
        let Object::String(ascii, _) = encode_text_string("Plain (text)") else { panic!() };
        assert_eq!(ascii, b"Plain (text)");
    }
}
