//! What the rows need to know about a font: widths, height, and which codes are blanks and letters.

use lopdf::{Dictionary, Document, Object};

use super::widths::standard_widths;
use super::MAX_BYTES;
use crate::doc;
use crate::text::{self, Widths};

/// Height of the letters above and below the baseline when the font does not say it.
const UP: f64 = 0.75;
const DOWN: f64 = 0.22;
/// Characters a row of which is a line to write on, or leads the eye to a page number.
const RULES: [char; 9] = ['_', '.', '\u{2026}', '\u{B7}', '\u{2022}', '-', '\u{2013}', '\u{2014}', '\u{203E}'];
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
    characters: Characters,
    /// The code of the blank unless the font has another character there.
    usual_blank: u32,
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
            usual_blank: if widths.two_byte { 3 } else { ' ' as u32 },
            characters: Characters::new(doc, font, widths.two_byte),
            widths,
        }
    }

    pub fn is_blank(&self, code: u32) -> bool {
        self.characters.of(code).map_or(code == self.usual_blank, |character| BLANKS.contains(&character))
    }

    /// True when the code is known to stand for a letter, not for a digit or a sign.
    pub fn is_letter(&self, code: u32) -> bool {
        self.character(code).is_some_and(char::is_alphabetic)
    }

    pub fn is_digit(&self, code: u32) -> bool {
        self.character(code).is_some_and(|character| character.is_ascii_digit())
    }

    /// True for the dots and strokes that lines are made of.
    pub fn is_rule(&self, code: u32) -> bool {
        self.character(code).is_some_and(|character| RULES.contains(&character))
    }

    fn character(&self, code: u32) -> Option<char> {
        self.characters.of(code).and_then(char::from_u32)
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

/// What the codes of a font stand for, as far as the font says it.
#[derive(Default)]
struct Characters {
    /// In the order of their first codes; of two with the same one, the later one counts.
    ranges: Vec<Range>,
}

/// The codes from `first` to `last` stand for `character` and those that follow it.
struct Range {
    first: u32,
    last: u32,
    character: u32,
}

/// Ranges lie one behind the other. Only so many are looked at where a font has them nested.
const NESTED: usize = 8;

impl Characters {
    fn new(doc: &Document, font: &Dictionary, two_byte: bool) -> Characters {
        if let Some(Object::Stream(stream)) = doc::get(doc, font, b"ToUnicode") {
            return Characters::of_map(&stream.decompressed_content_with_limit(MAX_BYTES).unwrap_or_else(|_| stream.content.clone()));
        }
        let encoding = if two_byte { None } else { font.get_font_encoding_with_limit(doc, MAX_BYTES).ok() };
        let Some(encoding) = encoding else { return Characters::default() };
        let character = |code: u8| Document::decode_text(&encoding, &[code]).unwrap_or_default().chars().next();
        let range = |code: u8| Some(Range { first: code.into(), last: code.into(), character: character(code)?.into() });
        Characters { ranges: (0..=255).filter_map(range).collect() }
    }

    /// Reads the `bfchar` and `bfrange` sections of a `/ToUnicode` map: `<code> <character>` and
    /// `<first> <last> <character>` or `<first> <last> [<character> …]`.
    fn of_map(map: &[u8]) -> Characters {
        let mut ranges = Vec::new();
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
                    // Several characters (a ligature) are neither a blank nor a single letter.
                    let character = if count <= 4 { value } else { u32::MAX };
                    let (first, last) = (codes[0], codes[needed - 1]);
                    if in_array {
                        ranges.push(Range { first, last: first, character });
                        codes[0] = first.saturating_add(1);
                    } else {
                        ranges.push(Range { first, last, character });
                        codes.clear();
                    }
                }
                _ => {}
            }
        }
        ranges.sort_by_key(|range| range.first);
        Characters { ranges }
    }

    fn of(&self, code: u32) -> Option<u32> {
        let begun = self.ranges.partition_point(|range| range.first <= code);
        let range = self.ranges[..begun].iter().rev().take(NESTED).find(|range| range.last >= code)?;
        range.character.checked_add(code - range.first)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The codes up to `last` that stand for blanks in this map.
    fn blanks(map: &[u8], last: u32) -> Vec<u32> {
        let characters = Characters::of_map(map);
        (0..=last).filter(|code| characters.of(*code).is_some_and(|c| BLANKS.contains(&c))).collect()
    }

    #[test]
    fn characters_are_found_in_character_maps() {
        let map = b"/CIDInit /ProcSet findresource begin << /Registry (Adobe) >> def\n\
            1 begincodespacerange <0000> <FFFF> endcodespacerange\n\
            3 beginbfchar <0001> <0041> <0007><0020> <0009> <00200041> endbfchar\n\
            3 beginbfrange <0010> <0012> <001f> <0030> <0032> [<0041> <00A0> <0042>]\n\
            <0040> <0041> <0061> endbfrange";
        assert_eq!(blanks(map, 0xFFFF), [0x07, 0x11, 0x31]);
        let characters = Characters::of_map(map);
        let found = [0x01, 0x03, 0x12, 0x30, 0x32, 0x33, 0x40, 0x41, 0x42].map(|code| characters.of(code).and_then(char::from_u32));
        assert_eq!(found, [Some('A'), None, Some('!'), Some('A'), Some('B'), None, Some('a'), Some('b'), None]);
        assert_eq!(blanks(b"beginbfrange <00> <ffffffff> <0000> endbfrange", 0xFFFF).len(), BLANKS.len());
        // The later one of two entries counts, and one inside of a range.
        let twice = b"beginbfrange <00> <3f> <0041> <10> <10> <0020> endbfrange beginbfchar <00> <0020> endbfchar";
        assert_eq!(blanks(twice, 0xFF), [0x00, 0x10]);
        assert_eq!(Characters::of_map(twice).of(0x11), Some(0x52));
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
        assert_eq!(blanks(map.as_bytes(), 2 * count).len(), count as usize);
        assert!(start.elapsed().as_secs() < 5, "{:?}", start.elapsed());
    }

    #[test]
    fn damaged_character_maps_do_no_harm() {
        for map in [&b""[..], b"<", b"beginbfchar <", b"beginbfchar <zz", b"beginbfrange <ff> <00> <20> ] [ <20> <ffffffffffffffffffff>"] {
            assert_eq!(blanks(map, 0xFFFF), Vec::<u32>::new(), "{map:?}");
        }
    }
}
