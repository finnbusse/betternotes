//! What the rows need to know about a font: widths, height, and which codes are blank.

use std::collections::BTreeSet;

use lopdf::{Dictionary, Document, Object};

use super::widths::standard_widths;
use super::MAX_BYTES;
use crate::doc;
use crate::text::{self, Widths};

/// Height of the letters above and below the baseline when the font does not say it.
const UP: f64 = 0.75;
const DOWN: f64 = 0.22;
/// The characters that are blanks.
const BLANKS: [u32; 17] = [
    0x09, 0x20, 0xA0, 0x2000, 0x2001, 0x2002, 0x2003, 0x2004, 0x2005, 0x2006, 0x2007, 0x2008, 0x2009, 0x200A, 0x202F, 0x205F, 0x3000,
];

pub(super) struct Font {
    /// The widths of the codes, for `Type3` fonts too in 1/1000 of the font size.
    pub widths: Widths,
    /// The font is set from top to bottom.
    pub is_vertical: bool,
    /// Size of the letters for the font size 1; the letters of `Type3` fonts have any size.
    pub em: f64,
    /// Height of the letters above and below the baseline in em.
    pub up: f64,
    pub down: f64,
    /// The codes of its blanks in ascending order.
    blanks: Vec<u32>,
}

impl Font {
    pub fn new(doc: &Document, font: &Dictionary) -> Font {
        let mut widths = text::widths(doc, font);
        let mut em = 1.0;
        let descriptor = doc::get_dict(doc, font, b"FontDescriptor");
        if doc::get_name(doc, font, b"Subtype") == Some(b"Type3") {
            em = scale_glyph_space(doc, font, &mut widths);
        } else if !widths.two_byte && !widths.widths.iter().any(|w| *w > 0.0) {
            let name = doc::get_name(doc, font, b"BaseFont").map(String::from_utf8_lossy).unwrap_or_default();
            let flags = descriptor.and_then(|d| doc::get_number(doc, d, b"Flags")).unwrap_or(0.0) as i64;
            widths.first_char = 0;
            widths.widths = standard_widths(&name, flags & 1 != 0, flags & 2 != 0);
        }
        let (up, down) = descriptor.map_or((UP, DOWN), |descriptor| letter_heights(doc, descriptor));
        Font {
            is_vertical: widths.two_byte && doc::get_name(doc, font, b"Encoding").is_some_and(|name| name.ends_with(b"-V")),
            em,
            up,
            down,
            // The blank is glyph 3 in most TrueType fonts.
            blanks: blanks(doc, font, if widths.two_byte { 3 } else { ' ' as u32 }, widths.two_byte),
            widths,
        }
    }

    pub fn is_blank(&self, code: u32) -> bool {
        self.blanks.binary_search(&code).is_ok()
    }
}

/// Converts the widths of a `Type3` font to 1/1000 of the font size and returns the size of its
/// letters for the font size 1.
fn scale_glyph_space(doc: &Document, font: &Dictionary, widths: &mut Widths) -> f64 {
    let (scale_x, scale_y) = match doc::get(doc, font, b"FontMatrix") {
        Some(Object::Array(m)) if m.len() == 6 => (doc::number(doc, &m[0]).unwrap_or(0.0).abs(), doc::number(doc, &m[3]).unwrap_or(0.0).abs()),
        _ => (0.001, 0.001),
    };
    widths.widths.iter_mut().for_each(|w| *w *= scale_x * 1000.0);
    let given = || widths.widths.iter().filter(|w| **w > 0.0);
    // Letters are about half as wide as high.
    let mean = given().sum::<f64>() / given().count().max(1) as f64;
    widths.default_width = mean;
    let bounds = font.get(b"FontBBox").ok().and_then(|bounds| doc::rect(doc, bounds));
    match bounds.map(|bounds| bounds.height() * scale_y) {
        Some(height) if height > 0.0 => height / (UP + DOWN),
        _ => mean / 500.0,
    }
}

/// Height of the letters above and below the baseline. Ascents beyond that of the letters are
/// line spacing or leave room for accents.
fn letter_heights(doc: &Document, descriptor: &Dictionary) -> (f64, f64) {
    let given = |key: &[u8], range: std::ops::RangeInclusive<f64>| doc::get_number(doc, descriptor, key).map(|v| v.abs() / 1000.0).filter(|v| range.contains(v));
    let up = given(b"Ascent", 0.65..=0.8).or(given(b"CapHeight", 0.65..=0.8)).unwrap_or(UP);
    (up, given(b"Descent", 0.15..=0.3).unwrap_or(DOWN))
}

/// The codes of a font that are blanks, in ascending order. `usual` is one of them unless the
/// font says otherwise.
fn blanks(doc: &Document, font: &Dictionary, usual: u32, two_byte: bool) -> Vec<u32> {
    if let Some(Object::Stream(stream)) = doc::get(doc, font, b"ToUnicode") {
        let map = stream.decompressed_content_with_limit(MAX_BYTES).unwrap_or_else(|_| stream.content.clone());
        return blanks_of_map(&map, usual);
    }
    let mut blanks = BTreeSet::from([usual]);
    let encoding = if two_byte { None } else { font.get_font_encoding_with_limit(doc, MAX_BYTES).ok() };
    let Some(encoding) = encoding else { return vec![usual] };
    for code in 0..=255u8 {
        let text = Document::decode_text(&encoding, &[code]).unwrap_or_default();
        if let Some(character) = text.chars().next() {
            set_characters(&mut blanks, code as u32, code as u32, character as u32);
        }
    }
    blanks.into_iter().collect()
}

/// The codes `first..=last` stand for the characters from `character` on.
fn set_characters(blanks: &mut BTreeSet<u32>, first: u32, last: u32, character: u32) {
    // Every code found so far is looked at only when it changes: a map can have a million entries.
    while let Some(known) = blanks.range(first..).next().copied().filter(|code| *code <= last) {
        blanks.remove(&known);
    }
    let blank_characters = BLANKS.iter().filter_map(|blank| blank.checked_sub(character));
    blanks.extend(blank_characters.filter_map(|offset| first.checked_add(offset)).filter(|code| *code <= last));
}

/// Finds the blanks in the `bfchar` and `bfrange` sections of a `/ToUnicode` map:
/// `<code> <character>` and `<first> <last> <character>` or `<first> <last> [<character> …]`.
fn blanks_of_map(map: &[u8], usual: u32) -> Vec<u32> {
    let mut blanks = BTreeSet::from([usual]);
    // Codes before the character in the current section, and those of the current entry.
    let mut needed = 0;
    let mut codes: Vec<u32> = Vec::new();
    let mut in_array = false;
    let mut at = 0;
    while let Some(byte) = map.get(at) {
        let rest = &map[at..];
        let is_string = *byte == b'<' && rest.get(1) != Some(&b'<');
        at += if rest.starts_with(b"<<") { 2 } else { 1 };
        match byte {
            b'b' if rest.starts_with(b"beginbfchar") => (needed, codes) = (1, Vec::new()),
            b'b' if rest.starts_with(b"beginbfrange") => (needed, codes) = (2, Vec::new()),
            b'e' if rest.starts_with(b"endbf") => needed = 0,
            b'[' => in_array = true,
            b']' => {
                in_array = false;
                codes.clear();
            }
            b'<' if is_string && needed > 0 => {
                let digits = rest[1..].iter().take_while(|b| **b != b'>');
                let (mut value, mut count) = (0u32, 0);
                for digit in digits.filter_map(|b| (*b as char).to_digit(16)) {
                    value = value << 4 | digit;
                    count += 1;
                }
                if codes.len() < needed {
                    codes.push(value);
                    continue;
                }
                // Several characters (a ligature) are no blank.
                let character = if count <= 4 { value } else { u32::MAX };
                let (first, last) = (codes[0], codes[needed - 1]);
                if in_array {
                    set_characters(&mut blanks, first, first, character);
                    codes[0] = first.saturating_add(1);
                } else {
                    set_characters(&mut blanks, first, last, character);
                    codes.clear();
                }
            }
            _ => {}
        }
    }
    blanks.into_iter().collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn blanks_are_found_in_character_maps() {
        let map = b"/CIDInit /ProcSet findresource begin << /Registry (Adobe) >> def\n\
            1 begincodespacerange <0000> <FFFF> endcodespacerange\n\
            3 beginbfchar <0001> <0041> <0007><0020> <0009> <00200041> endbfchar\n\
            3 beginbfrange <0010> <0012> <001f> <0030> <0032> [<0041> <00A0> <0042>]\n\
            <0040> <0041> <0061> endbfrange";
        assert_eq!(blanks_of_map(map, 3), [3, 0x07, 0x11, 0x31]);
        // The usual blank is a letter in this font.
        assert_eq!(blanks_of_map(b"1 beginbfrange <00> <1f> <0041> endbfrange", 3), Vec::<u32>::new());
        assert_eq!(blanks_of_map(b"beginbfrange <00> <ffffffff> <0000> endbfrange", 3).len(), BLANKS.len());
    }

    /// Every code its own entry, all of them blanks: a small file once took minutes.
    #[test]
    fn maps_full_of_blanks_are_read_in_time() {
        let mut map = String::from("beginbfrange ");
        let count = 300_000u32;
        for code in 0..count {
            map += &format!("<{code:x}><{code:x}><20>");
        }
        let start = std::time::Instant::now();
        let blanks = blanks_of_map(map.as_bytes(), 3);
        assert_eq!(blanks.len(), count as usize);
        assert!(start.elapsed().as_secs() < 5, "{:?}", start.elapsed());
    }

    #[test]
    fn damaged_character_maps_do_no_harm() {
        for map in [&b""[..], b"<", b"beginbfchar <", b"beginbfchar <zz", b"beginbfrange <ff> <00> <20> ] [ <20> <ffffffffffffffffffff>"] {
            assert_eq!(blanks_of_map(map, 32).first(), Some(&32), "{map:?}");
        }
    }
}
