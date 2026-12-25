//! The printed lines of pages (`NativePdf.textRows`).

mod common;

use std::time::Instant;

use bn_pdf::geometry::Matrix;
use bn_pdf::rows::{self, TextRow};
use bn_pdf::{doc, text, text_rows_json};
use common::*;
use lopdf::{dictionary, Dictionary, Document, Object, ObjectId, Stream};

/// Sets the entries of `extra` in `dict`.
fn with(mut dict: Dictionary, extra: Dictionary) -> Dictionary {
    extra.into_iter().for_each(|(key, value)| dict.set(key, value));
    dict
}

/// A PDF whose pages share the fonts
/// - `F1`: Helvetica, without widths
/// - `F2`: every code is half as wide as high; the blank is code 32
/// - `F3`: two byte codes 0x01..=0x1A for the letters a to z and 0x20 for the blank, with a
///   character map; every letter is 0.6 wide, the blank 0.25
/// - `F4`: `Type3` with a glyph space of 100 units
/// - `F5`: the letters a to z with the widths [`letter_width`], the blank 0.25
struct Pdf {
    doc: Document,
    pages: ObjectId,
    kids: Vec<Object>,
    fonts: Dictionary,
}

impl Pdf {
    fn new() -> Pdf {
        let mut doc = Document::with_version("1.7");
        let pages = doc.new_object_id();
        let simple = |doc: &mut Document, extra: Dictionary| {
            Object::from(doc.add_object(with(dictionary! { "Type" => "Font", "Subtype" => "Type1", "BaseFont" => "Helvetica" }, extra)))
        };
        let halves = |count: usize, width: i64| Object::Array(vec![width.into(); count]);
        let f1 = simple(&mut doc, Dictionary::new());
        let f2 = simple(&mut doc, dictionary! { "BaseFont" => "Half", "FirstChar" => 32, "LastChar" => 255, "Widths" => halves(224, 500) });
        let map = b"/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n/CMapName /Adobe-Identity-UCS def\n/CMapType 2 def\n\
            1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n1 beginbfrange\n<0001> <001A> <0061>\nendbfrange\n\
            1 beginbfchar\n<0020> <00A0>\nendbfchar\nendcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n"
            .to_vec();
        let map = doc.add_object(Stream::new(dictionary! {}, map));
        let descendant = dictionary! {
            "Type" => "Font", "Subtype" => "CIDFontType2", "BaseFont" => "Wide", "DW" => 600,
            "W" => vec![32.into(), vec![250.into()].into()],
            "FontDescriptor" => dictionary! { "Type" => "FontDescriptor", "Ascent" => 694, "Descent" => -194 },
        };
        let f3 = simple(&mut doc, dictionary! { "Subtype" => "Type0", "Encoding" => "Identity-H", "ToUnicode" => map, "DescendantFonts" => vec![descendant.into()] });
        let f4 = simple(&mut doc, dictionary! {
            "Subtype" => "Type3", "FirstChar" => 32, "LastChar" => 122, "Widths" => halves(91, 50),
            "FontMatrix" => vec![Object::Real(0.01), 0.into(), 0.into(), Object::Real(0.01), 0.into(), 0.into()],
            "FontBBox" => vec![0.into(), (-22).into(), 90.into(), 75.into()],
            "CharProcs" => Dictionary::new(), "Encoding" => dictionary! { "Type" => "Encoding", "Differences" => vec![32.into(), Object::Name(b"space".to_vec())] },
        });
        let widths = (b' '..=b'z').map(|code| if code == b' ' { 250.into() } else { Object::Real(letter_width(code) as f32 * 1000.0) });
        let f5 = simple(&mut doc, dictionary! { "BaseFont" => "Any", "FirstChar" => 32, "LastChar" => 122, "Widths" => widths.collect::<Vec<_>>() });
        Pdf { doc, pages, kids: Vec::new(), fonts: dictionary! { "F1" => f1, "F2" => f2, "F3" => f3, "F4" => f4, "F5" => f5 } }
    }

    fn stream(&mut self, dict: Dictionary, content: impl Into<Vec<u8>>) -> ObjectId {
        self.doc.add_object(Stream::new(dict, content.into()))
    }

    fn resources(&self, xobjects: Dictionary) -> Dictionary {
        dictionary! { "Font" => self.fonts.clone(), "XObject" => xobjects }
    }

    /// Adds a page of 600 x 800 pt; `extra` replaces its entries.
    fn page(&mut self, content: impl Into<Vec<u8>>, extra: Dictionary) -> &mut Pdf {
        let content = self.stream(dictionary! {}, content);
        let page = dictionary! {
            "Type" => "Page", "Parent" => self.pages, "Contents" => content, "Resources" => self.resources(Dictionary::new()),
            "MediaBox" => vec![0.into(), 0.into(), 600.into(), 800.into()],
        };
        let page = self.doc.add_object(with(page, extra));
        self.kids.push(page.into());
        self
    }

    fn save(&mut self, name: &str) -> String {
        let count = self.kids.len() as i64;
        let pages = dictionary! { "Type" => "Pages", "Kids" => self.kids.clone(), "Count" => count };
        self.doc.objects.insert(self.pages, pages.into());
        let catalog = self.doc.add_object(dictionary! { "Type" => "Catalog", "Pages" => self.pages });
        self.doc.trailer.set("Root", catalog);
        let path = temp_dir(name).join("file.pdf");
        self.doc.save(&path).unwrap();
        path_str(&path)
    }
}

fn letter_width(code: u8) -> f64 {
    0.25 + (code as u32 * 37 % 50) as f64 / 100.0
}

fn text_rows(path: &str, page: i64) -> Result<Vec<TextRow>, String> {
    Ok(rows::text_rows(path, &[page])?.remove(0))
}

/// The rows of a page with this content.
fn rows_of(name: &str, content: &str) -> Vec<TextRow> {
    let path = Pdf::new().page(content, Dictionary::new()).save(name);
    text_rows(&path, 0).unwrap()
}

fn row(l: f64, t: f64, r: f64, b: f64, w: &[f64]) -> TextRow {
    TextRow { l, t, r, b, w: w.to_vec() }
}

/// Left ends of the rows and their numbers of words.
fn shape(rows: &[TextRow]) -> Vec<(f64, usize)> {
    rows.iter().map(|row| (row.l, row.w.len() / 2)).collect()
}

#[track_caller]
fn assert_rows(rows: &[TextRow], expected: &[TextRow]) {
    let is_close = |a: f64, b: f64| (a - b).abs() <= 0.02;
    let same = |(a, b): (&TextRow, &TextRow)| {
        a.w.len() == b.w.len()
            && a.w.iter().chain([&a.l, &a.t, &a.r, &a.b]).zip(b.w.iter().chain([&b.l, &b.t, &b.r, &b.b])).all(|(a, b)| is_close(*a, *b))
    };
    assert!(rows.len() == expected.len() && rows.iter().zip(expected).all(same), "{rows:#?}\ninstead of {expected:#?}");
}

#[test]
fn lines_are_found_with_their_words() {
    // The widths of Helvetica: H 0.722, a 0.556, l 0.222, o 0.556, blank 0.278, W 0.944, …
    let rows = rows_of("rows-lines", "BT /F1 10 Tf 72 700 Td (Hallo Welt) Tj 0 -14 Td (\\304pfel) Tj ET");
    assert_rows(
        &rows,
        &[
            row(72.0, 92.5, 117.56, 102.2, &[72.0, 94.78, 97.56, 117.56]),
            row(72.0, 106.5, 94.79, 116.2, &[72.0, 94.79]),
        ],
    );
}

#[test]
fn the_ways_to_place_words_make_no_difference() {
    let expected = [row(100.0, 192.5, 165.0, 202.2, &[100.0, 120.0, 125.0, 135.0, 140.0, 165.0])];
    let ways = [
        "BT /F2 10 Tf 100 600 Td (aber ob warum) Tj ET",
        // Without blanks.
        "BT /F2 10 Tf 100 600 Td (aber) Tj 25 0 Td (ob) Tj 15 0 Td (warum) Tj ET",
        "BT /F2 10 Tf 100 600 Td [(aber) -500 (ob) -500 (warum)] TJ ET",
        // Kerned, in several fonts, letter by letter, from right to left.
        "BT /F2 10 Tf 100 600 Td [(ab) 30 (er) -530 (ob) -500 (war) -30 (um) 30] TJ ET",
        "BT /F2 10 Tf 100 600 Td (ab) Tj /F1 10 Tf ET BT /F2 10 Tf 110 600 Td (er ob warum) Tj ET",
        "BT /F2 10 Tf 100 600 Td [(a) 0 (b) 0 (e) 0 (r) -500 (o) 0 (b) -500 (w) 0 (a) 0 (r) 0 (u) 0 (m)] TJ ET",
        "BT /F2 10 Tf 140 600 Td (warum) Tj ET BT /F2 10 Tf 125 600 Td (ob) Tj ET BT /F2 10 Tf 100 600 Td (aber) Tj ET",
        // Printed twice to look bold.
        "BT /F2 10 Tf 100 600 Td (aber ob warum) Tj ET BT /F2 10 Tf 100.01 600 Td (aber ob warum) Tj ET",
        // Scaled in every way.
        "BT /F2 1 Tf 10 0 0 10 100 600 Tm (aber ob warum) Tj ET",
        "0.1 0 0 0.1 0 0 cm BT /F2 100 Tf 1000 6000 Td (aber ob warum) Tj ET",
        "BT /F2 10 Tf 50 Tz 2 0 0 1 100 600 Tm (aber ob warum) Tj ET",
        "BT /F2 -10 Tf -1 0 0 -1 100 600 Tm (aber ob warum) Tj ET",
        "1 0 0 -1 0 800 cm BT /F2 10 Tf 1 0 0 -1 100 200 Tm (aber ob warum) Tj ET",
        // Slanted letters, by the matrix.
        "BT /F2 10 Tf 1 0 0.2 1 100 600 Tm (aber ob warum) Tj ET",
        // The operators for lines.
        "BT /F2 10 Tf 12 TL 100 612 Td T* (aber ob warum) Tj ET",
        "BT /F2 10 Tf 12 TL 100 612 Td (aber ob warum) ' ET",
        "BT /F2 10 Tf 12 TL 100 612 Td 0 0 (aber ob warum) \" ET",
        "BT /F2 10 Tf 100 612 Td 0 -12 TD (aber ob warum) Tj ET",
        "q 1 0 0 1 100 600 cm BT /F2 10 Tf (aber ob warum) Tj ET Q",
    ];
    for way in ways {
        let rows = rows_of("rows-ways", way);
        let is_close = |(a, b): (&f64, &f64)| (a - b).abs() <= 0.35;
        assert!(rows.len() == 1 && rows[0].w.len() == 6 && rows[0].w.iter().zip(&expected[0].w).all(is_close), "{way}: {rows:?}");
        assert!((rows[0].t - 192.5).abs() < 0.01 && (rows[0].b - 202.2).abs() < 0.01, "{way}: {rows:?}");
    }
}

#[test]
fn justified_and_spaced_text_keeps_its_words() {
    // Wider blanks, wider gaps, and blanks squeezed to a fifth of the size.
    let rows = rows_of(
        "rows-justified",
        "BT /F2 10 Tf 3 Tw 100 600 Td (aa bb cc) Tj 0 Tw 0 -14 Td [(aa) -900 (bb) -900 (cc)] TJ 0 -14 Td [(aa) -200 (bb) -200 (cc)] TJ ET",
    );
    let words = |rows: &[TextRow]| rows.iter().map(|row| row.w.clone()).collect::<Vec<_>>();
    assert_eq!(
        words(&rows),
        [[100.0, 110.0, 118.0, 128.0, 136.0, 146.0], [100.0, 110.0, 119.0, 129.0, 138.0, 148.0], [100.0, 110.0, 112.0, 122.0, 124.0, 134.0]]
    );
    // Spaced letters: by the spacing of the text state, and set one by one.
    let rows = rows_of(
        "rows-spaced",
        "BT /F2 10 Tf 3 Tc 100 600 Td (abcde fgh) Tj 0 Tc 0 -30 Td [(a) -300 (b) -300 (c) -300 (d) -300 (e) -1100 (f) -300 (g) -300 (h) -300 (i)] TJ ET",
    );
    assert_eq!(words(&rows), [vec![100.0, 137.0, 148.0, 169.0], vec![100.0, 137.0, 148.0, 177.0]]);
    // Letters with blanks between them, two between the words; the second font has a character map.
    let rows = rows_of("rows-spaced-heading", "BT /F2 10 Tf 100 600 Td (E I N L E I T U N G  A B C) Tj ET");
    assert_eq!(words(&rows), [vec![100.0, 195.0, 205.0, 230.0]]);
    let letters = [5, 9, 14, 12, 5, 9, 20, 21, 14].map(|code| format!("{code:04x}")).join("0020");
    assert_eq!(shape(&rows_of("rows-spaced-map", &format!("BT /F3 10 Tf 100 600 Td <{letters}> Tj ET"))), [(100.0, 1)]);
}

/// The gaps of a term are as equal as those between spaced letters.
#[test]
fn terms_and_equations_keep_their_words() {
    for (text, words) in [
        ("a + b + c = d", 7),
        ("a + b + c + d = e", 9),
        ("3 * x + 5 = 2 * x - 7", 11),
        ("6 C + 6 H > 2 A + 3 B + 4 D", 14),
        ("1 2 3 4 5 6 7 8 9", 9),
        ("1 , 1 , 2 , 3 , 5 , 8", 11),
        ("( a + b ) * ( a - b ) = ?", 13),
    ] {
        for font in ["F1", "F2"] {
            let rows = rows_of("rows-terms", &format!("BT /{font} 12 Tf 100 600 Td ({}) Tj ET", text.replace('(', "\\(").replace(')', "\\)")));
            assert_eq!(shape(&rows), [(100.0, words)], "{text} in {font}");
        }
    }
    // As TeX sets it, without a blank.
    let sign = |sign: &str, gap: i32| format!("{gap} ({sign}) {gap} ");
    let [times, plus, equal] = [sign("*", -222), sign("+", -222), sign("=", -278)];
    let term = format!("BT /F2 10 Tf 100 600 Td [(3) {times} (x) {plus} (5) {equal} (2) {times} (x) {plus} (7)] TJ ET");
    assert_eq!(shape(&rows_of("rows-terms-tex", &term)), [(100.0, 11)]);
}

#[test]
fn small_print_belongs_to_the_line_it_is_at() {
    // x², H₂O with moved lines, a footnote mark by text rise, and an initial over two lines.
    let content = "BT /F2 10 Tf 100 600 Td (und x) Tj /F2 7 Tf 25 4 Td (2) Tj /F2 10 Tf 8.5 -4 Td (H) Tj /F2 7 Tf 5 -2 Td (2) Tj /F2 10 Tf 3.5 2 Td (O) Tj \
        /F2 7 Tf 4 Ts (1) Tj ET \
        BT /F2 10 Tf 100 588 Td (zweite Zeile) Tj ET \
        BT /F2 30 Tf 70 588 Td (D) Tj ET";
    let rows = rows_of("rows-small", content);
    assert_rows(
        &rows,
        &[
            row(100.0, 192.5, 150.5, 202.2, &[100.0, 115.0, 120.0, 128.5, 133.5, 150.5]),
            row(70.0, 189.5, 85.0, 218.6, &[70.0, 85.0]),
            row(100.0, 204.5, 160.0, 214.2, &[100.0, 130.0, 135.0, 160.0]),
        ],
    );
    // As a browser sets it: small print at 83 %, and so much of it that it makes the mean size of
    // the line smaller.
    let mut x = 57.0;
    let mut part = |text: &str| {
        let (text, size, y) = match text.split_at(1) {
            ("_", low) => (low, 9.17, 597.8),
            ("^", high) => (high, 9.17, 603.8),
            _ => (text, 11.0, 600.0),
        };
        x += text.len() as f64 * 0.5 * size;
        format!("/F2 {size} Tf 1 0 0 1 {} {y} Tm ({text}) Tj ", x - text.len() as f64 * 0.5 * size)
    };
    let formula: String = "6 CO|_2| + 6 H|_2|O + C|_6|H|_12|O|_6| und x|^2| + 3x|^n+1| = 5|^2| und a|_1| - a|_2".split('|').map(&mut part).collect();
    let rows = rows_of("rows-browser", &format!("BT {formula} ET"));
    assert_eq!(rows.len(), 1, "{rows:#?}");
    assert_eq!((rows[0].t, rows[0].b, rows[0].w.len() / 2), (191.75, 202.42, 17), "{rows:#?}");
    // Letters of two sizes on one baseline: one line, as high as the large ones.
    let rows = rows_of("rows-sizes", "BT /F2 10 Tf 100 600 Td (klein) Tj /F2 16 Tf 30 0 Td (gross) Tj ET");
    assert_rows(&rows, &[row(100.0, 188.0, 170.0, 203.52, &[100.0, 125.0, 130.0, 170.0])]);
}

#[test]
fn columns_are_parted_and_list_markers_are_not() {
    let words = |count: usize| "abcd ".repeat(count);
    // Two columns 10 pt apart, with baselines at the same height.
    let line = |i: usize| format!("BT /F2 10 Tf 50 {y} Td ({}) Tj ET BT /F2 10 Tf 310 {y} Td ({}) Tj ET ", words(10), words(9), y = 700 - 12 * i);
    let heading = "BT /F2 10 Tf 50 730 Td (".to_string() + &words(20) + ") Tj ET ";
    let page = heading.clone() + &(0..6).map(line).collect::<String>();
    let rows = rows_of("rows-columns", &page);
    let mut expected = vec![(50.0, 20)];
    expected.extend([(50.0, 10), (310.0, 9)].repeat(6));
    assert_eq!(shape(&rows), expected);
    assert!(rows[1..].iter().all(|row| row.r <= 295.0 || row.l >= 310.0));

    // A single line with such a gap is one line, one with a wider gap is not.
    assert_eq!(shape(&rows_of("rows-gap", &(heading.clone() + &line(0)))), [(50.0, 20), (50.0, 19)]);
    assert_eq!(shape(&rows_of("rows-wide-gap", "BT /F2 10 Tf 50 700 Td (Name:) Tj 60 0 Td (Klasse:) Tj ET")), [(50.0, 1), (110.0, 1)]);

    // The lines of the columns are at different heights, and only one pair is level.
    let left = (0..8).map(|i| format!("BT /F2 10 Tf 50 {} Td ({}) Tj ET ", 700.0 - 12.0 * i as f64, words(10)));
    let right = (0..8).map(|i| format!("BT /F2 10 Tf 302 {} Td ({}) Tj ET ", 706.0 - 14.0 * i as f64, words(9)));
    let rows = rows_of("rows-uneven", &left.chain(right).collect::<String>());
    assert_eq!(rows.len(), 16);
    assert!(rows.iter().all(|row| row.r <= 295.0 || row.l >= 302.0), "{rows:#?}");

    // Items with their markers.
    let item = |i: usize| format!("BT /F2 10 Tf 50 {} Td ({}.) Tj 20 0 Td ({}) Tj ET ", 700 - 12 * i, i + 1, words(5));
    assert_eq!(shape(&rows_of("rows-list", &(0..6).map(item).collect::<String>())), [(50.0, 6); 6]);
}

#[test]
fn cells_of_a_table_are_rows_of_their_own() {
    let cells = [["Stoff", "Dichte in kg", "Farbe"], ["Eisen", "7.87", "grau"], ["Aluminium", "2.70", "silber"], ["Blei", "11.34", "blaugrau"], ["Gold", "19.3", "gelb"]];
    let mut content = String::new();
    for (i, row) in cells.iter().enumerate() {
        for (cell, x) in row.iter().zip([50, 105, 180]) {
            content += &format!("BT /F2 10 Tf {x} {} Td ({cell}) Tj ET ", 700 - 20 * i);
        }
    }
    let rows = rows_of("rows-table", &content);
    let expected: Vec<(f64, usize)> = cells.iter().flat_map(|row| row.iter().zip([50.0, 105.0, 180.0]).map(|(cell, x)| (x, cell.split(' ').count()))).collect();
    assert_eq!(shape(&rows), expected);
}

/// Dots and strokes in a row are there to write on, or lead the eye to a page number.
#[test]
fn lines_to_write_on_are_no_print() {
    for line in ["______________", "..............", "....", "- - - - - - - -", ". . . . . . .", "\\274\\274\\274\\274", "________  ________", "___.___"] {
        assert_eq!(rows_of("rows-rule", &format!("BT /F1 10 Tf 100 600 Td ({line}) Tj ET")), [], "{line}");
        // What stands before and behind it is all that is left of the line, whether it touches it or not.
        for gap in ["", " "] {
            let rows = rows_of("rows-rule", &format!("BT /F2 10 Tf 100 600 Td (Name:{gap}) Tj /F1 10 Tf ({line}) Tj /F2 10 Tf ({gap}Klasse 9) Tj ET"));
            let words = rows.iter().flat_map(|row| row.w.chunks(2)).map(|word| (word[1] - word[0]).round()).collect::<Vec<_>>();
            assert_eq!((rows[0].l, rows[0].w[1], words), (100.0, 125.0, vec![25.0, 30.0, 5.0]), "{gap}{line}: {rows:?}");
        }
    }
    // Line by line, each on its own.
    let lines: String = (0..6).map(|i| format!("BT /F1 10 Tf 100 {} Td (__________________) Tj ET ", 600 - 20 * i)).collect();
    assert_eq!(rows_of("rows-rules", &(lines + "BT /F2 10 Tf 100 700 Td (Antwort) Tj ET")).len(), 1);
    // Signs that belong to the text stay with it.
    for (text, words) in [("und dann ... kam er", 5), ("a - b - c = d", 7), ("Ende.", 1), ("datei_name_neu", 1), ("3,14 \\264 10", 3), ("--", 1), ("\\274", 1)] {
        assert_eq!(shape(&rows_of("rows-signs", &format!("BT /F2 10 Tf 100 600 Td ({text}) Tj ET"))), [(100.0, words)], "{text}");
    }
}

/// The numbers of the lines in the margin of a text that is to be discussed.
#[test]
fn numbers_in_the_margin_are_rows_of_their_own() {
    let words = |count: usize| "abcd ".repeat(count);
    let text = |i: usize, x: usize, count: usize| format!("BT /F2 10 Tf {x} {} Td ({}) Tj ET ", 700 - 13 * i, words(count));
    let number = |i: usize, x: usize| format!("BT /F2 10 Tf {x} {} Td ({}) Tj ET ", 700 - 13 * i, i + 1);
    let lines: String = (0..15).map(|i| text(i, 62, 14 + i % 3)).collect();
    for x in [44, 480] {
        let page = lines.clone() + &[4, 9, 14].map(|i| number(i, x)).concat();
        let rows = rows_of("rows-margin", &page);
        assert_eq!(rows.iter().filter(|row| row.l == 62.0 && row.w.len() / 2 >= 14).count(), 15, "{x}: {rows:#?}");
        assert_eq!(rows.iter().filter(|row| row.l == x as f64).count(), 3, "{x}: {rows:#?}");
    }
    // Every line has one.
    let rows = rows_of("rows-margin-all", &(lines.clone() + &(0..15).map(|i| number(i, 44)).collect::<String>()));
    assert_eq!(rows.len(), 30, "{rows:#?}");
    // A year that begins or ends a line is part of the text, however wide the gaps in it are.
    let year = |i: usize| format!("BT /F2 10 Tf 5 Tw 62 {} Td (1945 {}1949) Tj ET ", 700 - 13 * i, words(9));
    assert_eq!(shape(&rows_of("rows-years", &(0..8).map(year).collect::<String>())), [(62.0, 11); 8]);
    let one = lines + "BT /F2 10 Tf 62 505 Td (1945 abcd abcd) Tj ET";
    assert!(rows_of("rows-year", &one).iter().all(|row| row.l == 62.0));
}

#[test]
fn rotation_and_crop_box_are_applied() {
    // Pages that all look the same: a line at (100, 200) of a page of 400 x 500 pt.
    let expected = [row(100.0, 192.5, 165.0, 202.2, &[100.0, 120.0, 125.0, 135.0, 140.0, 165.0])];
    let cases = [
        (0, [30, 40, 430, 540], [1.0, 0.0, 0.0, 1.0, 130.0, 340.0]),
        (90, [30, 40, 530, 440], [0.0, 1.0, -1.0, 0.0, 230.0, 140.0]),
        (180, [30, 40, 430, 540], [-1.0, 0.0, 0.0, -1.0, 330.0, 240.0]),
        (270, [30, 40, 530, 440], [0.0, -1.0, 1.0, 0.0, 330.0, 340.0]),
        (-90, [30, 40, 530, 440], [0.0, -1.0, 1.0, 0.0, 330.0, 340.0]),
    ];
    for (rotate, crop, tm) in cases {
        let tm = tm.map(|v: f64| v.to_string()).join(" ");
        let content = format!(
            "BT /F2 10 Tf {tm} Tm (aber ob warum) Tj ET \
             BT /F2 10 Tf 10 20 Td (ausserhalb) Tj ET BT /F2 10 Tf 0.7 0.7 -0.7 0.7 200 200 Tm (schr\\344g) Tj ET"
        );
        let crop: Vec<Object> = crop.iter().map(|v| (*v).into()).collect();
        let path = Pdf::new().page(content, dictionary! { "Rotate" => rotate, "CropBox" => crop }).save("rows-rotated");
        assert_rows(&text_rows(&path, 0).unwrap(), &expected);
    }
    // Text that is not upright on the page as shown.
    let sideways = "BT /F2 10 Tf 100 600 Td (aber ob warum) Tj ET";
    for rotate in [90, 180, 270] {
        let path = Pdf::new().page(sideways, dictionary! { "Rotate" => rotate }).save("rows-sideways");
        assert_eq!(text_rows(&path, 0).unwrap(), []);
    }
    for tm in ["-1 0 0 1 300 600", "1 0 0 -1 100 600", "0 1 1 0 100 600", "1 0.05 -0.05 1 100 600"] {
        assert_eq!(rows_of("rows-mirrored", &format!("BT /F2 10 Tf {tm} Tm (aber) Tj ET")), [], "{tm}");
    }
}

#[test]
fn pages_scanned_a_little_askew_have_whole_lines() {
    let line = |i: usize| format!("BT /F2 10 Tf 0.9999 -0.0157 0.0157 0.9999 60 {} Tm ({}) Tj ET ", 700 - 13 * i, "abcd ".repeat(19));
    // An upright line at the bottom, like a stamp of the scanner.
    let page = (0..5).map(line).collect::<String>() + "BT /F2 10 Tf 60 500 Td (gescannt am) Tj ET";
    let rows = rows_of("rows-askew", &page);
    assert_eq!(shape(&rows), [(60.0, 19), (60.0, 19), (60.0, 19), (60.0, 19), (60.0, 19), (60.0, 2)]);
    // The box is that of the middle: the line falls by 1.6 % of the 236 pt to it.
    assert!((rows[0].t - (92.5 + 3.7)).abs() < 0.3 && (rows[5].t - 292.5).abs() < 0.01, "{rows:?}");
}

#[test]
fn text_in_forms_is_where_the_form_is_drawn() {
    let mut pdf = Pdf::new();
    let fonts = pdf.resources(Dictionary::new());
    let matrix = |m: [i64; 6]| Object::Array(m.iter().map(|v| (*v).into()).collect());
    let form = |resources: Dictionary, m: [i64; 6]| dictionary! { "Type" => "XObject", "Subtype" => "Form", "Matrix" => matrix(m), "Resources" => resources };
    let inner = pdf.stream(form(fonts, [2, 0, 0, 2, 0, 0]), "BT /F2 5 Tf 10 10 Td (innen) Tj ET");
    let outer = pdf.stream(form(dictionary! { "XObject" => dictionary! { "In" => inner } }, [1, 0, 0, 1, 0, 100]), "/In Do 1 0 0 1 200 0 cm /In Do");
    let resources = pdf.resources(dictionary! { "Out" => outer });
    let path = pdf.page("q 1 0 0 1 100 0 cm /Out Do Q /Out Do", dictionary! { "Resources" => resources }).save("rows-forms");
    assert_eq!(shape(&text_rows(&path, 0).unwrap()), [(20.0, 1), (120.0, 1), (220.0, 1), (320.0, 1)]);
}

#[test]
fn fonts_of_all_kinds() {
    // Two byte codes with a character map, and the heights given in the font.
    let rows = rows_of("rows-cid", "BT /F3 10 Tf 100 600 Td <000100020020000300040005> Tj ET");
    let height = |up: f64, down: f64| (200.0 - up, 200.0 + down);
    let (t, b) = height(7.5, 2.2);
    assert_rows(&rows, &[row(100.0, t, 132.5, b, &[100.0, 112.0, 114.5, 132.5])]);
    // A `Type3` font with letters as large as the font size.
    let rows = rows_of("rows-type3", "BT /F4 10 Tf 100 600 Td (ab cde) Tj ET");
    assert_rows(&rows, &[row(100.0, t, 130.0, b, &[100.0, 110.0, 115.0, 130.0])]);
    // The invisible text of a scan, a ligature (one wide code), a code without a character.
    assert_eq!(shape(&rows_of("rows-invisible", "BT 3 Tr /F1 10 Tf 100 600 Td (Scan mit Text) Tj ET")), [(100.0, 3)]);
    assert_eq!(rows_of("rows-ligature", "BT /F2 10 Tf 100 600 Td (\\256nden \\001\\002) Tj ET")[0].w, [100.0, 125.0, 130.0, 140.0]);
}

#[test]
fn font_heights_are_used_when_they_are_those_of_letters() {
    for (ascent, descent, cap_height, up, down) in
        [(694, -194, 683, 6.94, 1.94), (905, -212, 716, 7.16, 2.12), (905, 212, 0, 7.5, 2.12), (0, 0, 0, 7.5, 2.2), (1200, -900, 90, 7.5, 2.2)]
    {
        let mut pdf = Pdf::new();
        let descriptor = dictionary! { "Type" => "FontDescriptor", "Ascent" => ascent, "Descent" => descent, "CapHeight" => cap_height };
        let font = dictionary! { "Type" => "Font", "Subtype" => "TrueType", "BaseFont" => "Any", "FontDescriptor" => descriptor };
        let resources = dictionary! { "Font" => dictionary! { "F" => font } };
        let path = pdf.page("BT /F 10 Tf 100 600 Td (Text) Tj ET", dictionary! { "Resources" => resources }).save("rows-heights");
        let rows = text_rows(&path, 0).unwrap();
        assert_eq!((rows[0].t, rows[0].b), (200.0 - up, 200.0 + down), "{ascent} {descent}");
    }
}

#[test]
fn pages_without_readable_text_have_no_rows() {
    let empty = ["", "1 0 0 rg 72 600 100 20 re f", "BT /F1 10 Tf 100 600 Td (   ) Tj ET", "BT (Ohne Schrift) Tj /F9 10 Tf (Fehlt) Tj ET", "BT /F1 0 Tf (Null) Tj ET"];
    for content in empty {
        assert_eq!(rows_of("rows-empty", content), [], "{content}");
    }
    let path = Pdf::new().page("BT /F1 10 Tf 100 600 Td (Seite) Tj ET", Dictionary::new()).save("rows-index");
    assert_eq!(text_rows_json(&path, &[-1, 1, i64::MAX, i64::MIN]).unwrap(), "[[],[],[],[]]");
    assert_eq!(text_rows_json(&path, &[]).unwrap(), "[]");
    assert_eq!(text_rows_json(&path, &[7, 0]).unwrap(), r#"[[],[{"l":100.0,"t":192.5,"r":122.79,"b":202.2,"w":[100.0,122.79]}]]"#);
    // Only a file that cannot be read is an error.
    let dir = temp_dir("rows-files");
    write_encrypted(&dir.join("locked.pdf"));
    std::fs::write(dir.join("garbage.pdf"), b"no pdf").unwrap();
    for file in ["locked.pdf", "garbage.pdf", "missing.pdf"] {
        assert!(text_rows_json(&path_str(&dir.join(file)), &[0]).is_err(), "{file}");
    }
}

#[test]
fn the_fixture_document_has_its_lines() {
    let path = temp_dir("rows-source").join("source.pdf");
    write_source(&path);
    let path = path_str(&path);
    let words = |page: i64| text_rows(&path, page).unwrap().iter().map(|row| row.w.len() / 2).collect::<Vec<_>>();
    assert_eq!(words(0), [2, 1, 2]);
    // Turned by 90, 180 and 270 degrees, with text that was not turned along.
    assert!((1..4).all(|page| words(page).is_empty()));
}

/// Several pages at once are the same as one after the other, in the order asked for.
#[test]
fn pages_are_read_together() {
    let mut pdf = Pdf::new();
    for text in ["eins", "zwei zwei", "drei drei drei"] {
        pdf.page(format!("BT /F2 10 Tf 100 600 Td ({text}) Tj ET"), Dictionary::new());
    }
    let path = pdf.save("rows-together");
    let words = |pages: &[i64]| rows::text_rows(&path, pages).unwrap().iter().map(|page| page.iter().map(|row| row.w.len() / 2).sum()).collect::<Vec<usize>>();
    assert_eq!(words(&[2, 0, 9, 1, 2]), [3, 1, 0, 2, 3]);
}

/// Of a scanned book only the text is taken along, and what is found is the same.
#[test]
fn pictures_stay_in_the_file() {
    let mut pdf = Pdf::new();
    let picture = pdf.stream(dictionary! { "Type" => "XObject", "Subtype" => "Image", "Width" => 1000, "Height" => 300 }, vec![7; 300_000]);
    let resources = pdf.resources(dictionary! { "Im" => picture });
    let path = pdf.page("q 600 0 0 800 0 0 cm /Im Do Q BT 3 Tr /F3 10 Tf 100 600 Td <00010002> Tj ET", dictionary! { "Resources" => resources }).save("rows-pictures");
    let bytes = |pdf: &doc::LoadedPdf| pdf.doc.objects.values().filter_map(|object| object.as_stream().ok()).map(|stream| stream.content.len()).sum::<usize>();
    let (all, light) = (doc::load(&path).unwrap(), doc::load_text(&path).unwrap());
    assert!(bytes(&all) > 300_000 && bytes(&light) < 5_000, "{} {}", bytes(&all), bytes(&light));
    assert_eq!(rows::page_rows(&light, light.pages[0]), rows::page_rows(&all, all.pages[0]));
    assert_eq!(shape(&text_rows(&path, 0).unwrap()), [(100.0, 1)]);

    // The list of the objects is where the file says, but they are not where the list says.
    let mut file = std::fs::read(&path).unwrap();
    let find = |file: &[u8], text: &[u8]| file.windows(text.len()).position(|part| part == text).unwrap();
    let end = find(&file, b"startxref");
    let list: usize = String::from_utf8_lossy(&file[end..]).split_whitespace().nth(1).unwrap().parse().unwrap();
    file.splice(end.., format!("startxref\n{}\n%%EOF", list + 300).into_bytes());
    let begin = find(&file, b"1 0 obj");
    file.splice(begin..begin, [b' '; 300]);
    std::fs::write(&path, file).unwrap();
    assert_eq!(doc::load_text(&path).unwrap().pages.len(), 1);
    assert_eq!(shape(&text_rows(&path, 0).unwrap()), [(100.0, 1)]);
}

/// Content that is cut off or damaged gives the lines before the damage, or none.
#[test]
fn damaged_content_does_no_harm() {
    let good = "q 1 0 0 1 0 0 cm BT /F1 10 Tf 100 600 Td [(Hallo) -300 (Welt)] TJ 0 -20 Td (Zweite) Tj ET Q ";
    for end in 0..good.len() {
        assert!(rows_of("rows-cut", &good[..end]).len() <= 2);
    }
    let odd = [
        "Q Q Q ET ET", "BT Td Tm Tf TJ Tj ' \" Tc ET", "1e39 0 0 1e39 0 0 cm", "0 0 0 0 0 0 cm", "BT /F1 1e30 Tf (x) Tj ET", "BT /F1 10 Tf 1e38 1e38 Td (x) Tj ET",
        "BT /F1 10 Tf 1e38 Tc (xxxx) Tj -1e38 Tc (xxxx) Tj ET", "BT /F1 10 Tf 0 Tz (xxxx) Tj -100 Tz (yy) Tj ET", "BT /F1 10 Tf [(a) 1e38 (b) -1e38 (c) (d)] TJ ET", "/Fehlt Do",
        "BT /F3 10 Tf <01> Tj <000> Tj () Tj ET", "BI /W 1 /H 1 ID xx EI", "<< /A", "BT /F1 10 Tf 1 0 0 1 Tm (a) Tj ET",
    ];
    for odd in odd {
        let rows = rows_of("rows-odd", &format!("q {odd} Q {good}"));
        assert!(rows.iter().all(|row| row.w.iter().chain([&row.t, &row.b]).all(|v| v.is_finite())), "{odd}: {rows:?}");
    }
    // Fonts whose entries have the wrong types.
    for key in ["Widths", "FirstChar", "FontDescriptor", "Encoding", "ToUnicode", "DescendantFonts", "FontMatrix", "FontBBox", "BaseFont", "Subtype"] {
        for value in [Object::Null, 7.into(), "Name".into(), vec![Object::Null].into(), Dictionary::new().into()] {
            for font in ["F1", "F2", "F3", "F4"] {
                let mut pdf = Pdf::new();
                let id = pdf.fonts.get(font.as_bytes()).unwrap().as_reference().unwrap();
                pdf.doc.get_object_mut(id).unwrap().as_dict_mut().unwrap().set(key, value.clone());
                let path = pdf.page(format!("BT /{font} 10 Tf 100 600 Td (abc de) Tj ET"), Dictionary::new()).save("rows-font");
                assert!(text_rows(&path, 0).unwrap().len() <= 1);
            }
        }
    }
}

#[test]
fn the_work_per_page_is_bounded() {
    // Forms that draw the next one ten times: 10^6 strings if nothing stopped it.
    let mut pdf = Pdf::new();
    let resources = pdf.resources(Dictionary::new());
    let mut form = pdf.stream(dictionary! { "Subtype" => "Form", "Resources" => resources }, "BT /F1 10 Tf 100 600 Td (Ende) Tj ET 0 0 1 rg");
    for _ in 0..5 {
        let resources = dictionary! { "XObject" => dictionary! { "Next" => form } };
        form = pdf.stream(dictionary! { "Subtype" => "Form", "Resources" => resources }, "/Next Do 0 -0.001 Td ".repeat(10));
    }
    // One that draws itself.
    let own = pdf.doc.new_object_id();
    let resources = dictionary! { "Font" => pdf.fonts.clone(), "XObject" => dictionary! { "Own" => own } };
    let itself = Stream::new(dictionary! { "Subtype" => "Form", "Resources" => resources }, b"BT /F1 10 Tf 100 500 Td (Selbst) Tj ET /Own Do".to_vec());
    pdf.doc.objects.insert(own, itself.into());
    let resources = pdf.resources(dictionary! { "Tree" => form, "Own" => own });
    pdf.page("/Tree Do ".repeat(10), dictionary! { "Resources" => resources.clone() }).page("/Own Do", dictionary! { "Resources" => resources });
    // More words than a page has, all over the place, in columns, and on one line.
    let word = |x: f64, y: f64| format!("BT /F2 1.5 Tf {x} {y} Td (ab) Tj ET ");
    let scattered: String = (0..20_000).map(|i| word((i * 7919 % 5_900) as f64 / 10.0, (i * 104_729 % 79_000) as f64 / 100.0)).collect();
    let columns: String = (0..20_000).map(|i| word((i % 40) as f64 * 14.0, 799.0 - (i / 40) as f64 * 1.6)).collect();
    let single: String = (0..20_000).map(|i| word(i as f64 * 0.029, 400.0)).collect();
    pdf.page(scattered, Dictionary::new()).page(columns, Dictionary::new()).page(single, Dictionary::new());
    let path = pdf.save("rows-bounded");
    let counts: Vec<usize> = (0..5)
        .map(|page| {
            let start = Instant::now();
            let rows = text_rows(&path, page).unwrap();
            assert!(start.elapsed().as_secs() < 5, "page {page}: {:?}", start.elapsed());
            rows.iter().map(|row| row.w.len() / 2).sum()
        })
        .collect();
    assert_eq!(counts[..2], [1, 1]);
    assert!((3_000..=5_000).contains(&counts[2]) && counts[3] == 5_000 && counts[4] == 1, "{counts:?}");
}

/// Deterministic numbers.
struct Rng(u64);

impl Rng {
    fn below(&mut self, n: usize) -> usize {
        self.0 = self.0.wrapping_mul(6_364_136_223_846_793_005).wrapping_add(1_442_695_040_888_963_407);
        (self.0 >> 33) as usize % n
    }

    fn range(&mut self, from: f64, to: f64) -> f64 {
        from + (to - from) * self.below(10_000) as f64 / 10_000.0
    }
}

/// Generated pages with one to three justified columns, set in different ways and turned in
/// all directions: every line is found, with every word within 1 pt.
#[test]
fn generated_pages_have_the_lines_they_were_made_of() {
    let mut rng = Rng(13);
    for page in 0..150 {
        let columns = 1 + rng.below(3);
        let size = rng.range(6.0, 16.0 - 2.5 * columns as f64);
        let gutter = rng.range(1.0, 2.5) * size;
        let width = (500.0 - gutter * (columns - 1) as f64) / columns as f64;
        let rotate = [0, 90, 180, 270][rng.below(4)];
        // From the page as shown (y down, 600 x 800) to the space of the file.
        let to_file = match rotate {
            0 => Matrix::new(1.0, 0.0, 0.0, -1.0, 0.0, 800.0),
            90 => Matrix::new(0.0, 1.0, 1.0, 0.0, 0.0, 0.0),
            180 => Matrix::new(-1.0, 0.0, 0.0, 1.0, 600.0, 0.0),
            _ => Matrix::new(0.0, -1.0, -1.0, 0.0, 800.0, 600.0),
        };
        let mut expected: Vec<TextRow> = Vec::new();
        let mut content = String::new();
        for column in 0..columns {
            let l = 50.0 + column as f64 * (width + gutter);
            // Half of the pages have the lines of the columns at the same heights.
            let mut y = if page % 2 == 0 { 60.0 } else { rng.range(60.0, 75.0) };
            while y < 740.0 {
                let mut words: Vec<(String, f64)> = Vec::new();
                let mut free = width;
                loop {
                    let word: String = (0..1 + rng.below(9)).map(|_| (b'a' + rng.below(26) as u8) as char).collect();
                    let length = word.bytes().map(letter_width).sum::<f64>() * size;
                    if free - length < words.len() as f64 * 0.22 * size {
                        break;
                    }
                    free -= length;
                    words.push((word, length));
                }
                let gap = if rng.below(6) == 0 || words.len() < 3 { 0.25 * size } else { free / (words.len() - 1) as f64 };
                let tm = Matrix::new(1.0, 0.0, 0.0, -1.0, l, y).then(&to_file).to_array().map(|v| format!("{v:.4}")).join(" ");
                content += &format!("BT /F5 {size:.4} Tf {tm} Tm ");
                match rng.below(3) {
                    0 => {
                        let strings: Vec<String> = words.iter().map(|(word, _)| format!("({word})")).collect();
                        content += &format!("[{}] TJ ", strings.join(&format!(" {:.3} ", -gap / size * 1000.0)));
                    }
                    1 => content += &format!("{:.4} Tw ({}) Tj 0 Tw ", gap - 0.25 * size, words.iter().map(|(word, _)| word.as_str()).collect::<Vec<_>>().join(" ")),
                    _ => words.iter().for_each(|(word, length)| content += &format!("({word}) Tj {:.4} 0 Td ", length + gap)),
                }
                content += "ET\n";
                let mut ends = Vec::new();
                let mut x = l;
                for (_, length) in &words {
                    ends.extend([x, x + length]);
                    x += length + gap;
                }
                expected.push(TextRow { l, t: y - 0.75 * size, r: ends[ends.len() - 1], b: y + 0.22 * size, w: ends });
                y += size * 1.2;
            }
        }
        let media: Vec<Object> = if rotate % 180 == 0 { [0, 0, 600, 800] } else { [0, 0, 800, 600] }.iter().map(|v| (*v).into()).collect();
        let path = Pdf::new().page(content, dictionary! { "Rotate" => rotate, "MediaBox" => media }).save("rows-generated");
        let rows = text_rows(&path, 0).unwrap();
        assert!(rows.windows(2).all(|pair| pair[0].b <= pair[1].b + 0.01), "from top to bottom");
        for line in &expected {
            let is_line = |row: &&TextRow| {
                let ends = |row: &TextRow| [row.l, row.t, row.r, row.b].into_iter().chain(row.w.clone()).collect::<Vec<f64>>();
                row.w.len() == line.w.len() && ends(row).iter().zip(ends(line)).all(|(a, b)| (a - b).abs() <= 1.0)
            };
            let around = || rows.iter().filter(|row| (row.t - line.t).abs() < size).collect::<Vec<_>>();
            assert!(rows.iter().any(|row| is_line(&row)), "page {page}, {columns} columns, size {size}, turned by {rotate}: {line:?} is not in {:#?}", around());
        }
        assert_eq!(rows.len(), expected.len(), "page {page}");
    }
}

/// The text of all these pages is extracted as before.
#[test]
fn plain_text_is_not_affected() {
    let mut pdf = Pdf::new();
    pdf.page("BT /F3 10 Tf 100 600 Td <00010002002000030004> Tj /F1 10 Tf 60 0 Td (Text) Tj ET BT /F4 10 Tf (Drei) Tj ET", Dictionary::new());
    pdf.page("BT /F2 10 Tf 100 600 Td [(ab) 30 (er) -530 (ob)] TJ 0 -14 Td (x) Tj /F2 7 Tf 5 4 Td (2) Tj ET", Dictionary::new());
    assert_eq!(text::extract_text(&pdf.save("rows-text"), 0, 2), ["ab\u{a0}cd Text Drei".split_whitespace().collect::<Vec<_>>().join(" "), "aber ob x2".into()]);
}

/// `cargo test --release -p bn-pdf --test rows bench -- --ignored --nocapture`
#[test]
#[ignore = "benchmark"]
fn bench_rows() {
    let line = |y: usize| format!("BT /F1 9 Tf 50 {y} Td ({}) Tj ET ", "Die Lehrkraft gibt das Heft ".repeat(3));
    let content: String = (0..70).map(|i| line(790 - i * 11)).collect();
    let mut pdf = Pdf::new();
    for _ in 0..500 {
        pdf.page(content.clone(), Dictionary::new());
    }
    let path = pdf.save("rows-bench");
    let start = Instant::now();
    let loaded = bn_pdf::doc::load(&path).unwrap();
    println!("load {} pages, {} kB: {:?}", loaded.pages.len(), std::fs::metadata(&path).unwrap().len() / 1024, start.elapsed());
    let start = Instant::now();
    let words: usize = (0..100).map(|i| bn_pdf::rows::page_rows(&loaded, loaded.pages[i]).iter().map(|row| row.w.len() / 2).sum::<usize>()).sum();
    println!("rows of a page with {} words: {:?}", words / 100, start.elapsed() / 100);
}
