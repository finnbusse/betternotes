//! Glyph widths of the standard fonts, which PDF files may leave out.

/// Widths of the printable ASCII characters (codes 32 to 126) in 1/1000 of the font size.
type Ascii = [u16; 95];

#[rustfmt::skip]
const HELVETICA: Ascii = [
    278, 278, 355, 556, 556, 889, 667, 191, 333, 333, 389, 584, 278, 333, 278, 278, 556, 556, 556, 556, 556, 556,
    556, 556, 556, 556, 278, 278, 584, 584, 584, 556, 1015, 667, 667, 722, 722, 667, 611, 778, 722, 278, 500, 667,
    556, 833, 722, 778, 667, 778, 722, 667, 611, 722, 667, 944, 667, 667, 611, 278, 278, 278, 469, 556, 333, 556,
    556, 500, 556, 556, 278, 556, 556, 222, 222, 500, 222, 833, 556, 556, 556, 556, 333, 500, 278, 556, 500, 722,
    500, 500, 500, 334, 260, 334, 584,
];
#[rustfmt::skip]
const HELVETICA_BOLD: Ascii = [
    278, 333, 474, 556, 556, 889, 722, 238, 333, 333, 389, 584, 278, 333, 278, 278, 556, 556, 556, 556, 556, 556,
    556, 556, 556, 556, 333, 333, 584, 584, 584, 611, 975, 722, 722, 722, 722, 667, 611, 778, 722, 278, 556, 722,
    611, 833, 722, 778, 667, 778, 722, 667, 611, 722, 667, 944, 667, 667, 611, 333, 278, 333, 584, 556, 333, 556,
    611, 556, 611, 556, 333, 611, 611, 278, 278, 556, 278, 889, 611, 611, 611, 611, 389, 556, 333, 611, 556, 778,
    556, 556, 500, 389, 280, 389, 584,
];
#[rustfmt::skip]
const TIMES: Ascii = [
    250, 333, 408, 500, 500, 833, 778, 180, 333, 333, 500, 564, 250, 333, 250, 278, 500, 500, 500, 500, 500, 500,
    500, 500, 500, 500, 278, 278, 564, 564, 564, 444, 921, 722, 667, 667, 722, 611, 556, 722, 722, 333, 389, 722,
    611, 889, 722, 722, 556, 722, 667, 556, 611, 722, 722, 944, 722, 722, 611, 333, 278, 333, 469, 500, 333, 444,
    500, 444, 500, 444, 333, 500, 500, 278, 278, 500, 278, 778, 500, 500, 500, 500, 333, 389, 278, 500, 500, 722,
    500, 500, 444, 480, 200, 480, 541,
];
#[rustfmt::skip]
const TIMES_BOLD: Ascii = [
    250, 333, 555, 500, 500, 1000, 833, 278, 333, 333, 500, 570, 250, 333, 250, 278, 500, 500, 500, 500, 500, 500,
    500, 500, 500, 500, 333, 333, 570, 570, 570, 500, 930, 722, 667, 722, 722, 667, 611, 778, 778, 389, 500, 778,
    667, 944, 722, 778, 611, 778, 722, 556, 667, 722, 722, 1000, 722, 722, 667, 333, 278, 333, 581, 500, 333, 500,
    556, 444, 556, 444, 333, 500, 556, 278, 333, 556, 278, 833, 556, 500, 556, 556, 444, 389, 333, 556, 500, 722,
    500, 500, 444, 394, 220, 394, 520,
];
#[rustfmt::skip]
const TIMES_ITALIC: Ascii = [
    250, 333, 420, 500, 500, 833, 778, 214, 333, 333, 500, 675, 250, 333, 250, 278, 500, 500, 500, 500, 500, 500,
    500, 500, 500, 500, 333, 333, 675, 675, 675, 500, 920, 611, 611, 667, 722, 611, 611, 722, 722, 333, 444, 667,
    556, 833, 667, 722, 611, 722, 611, 500, 556, 722, 611, 833, 611, 556, 556, 389, 278, 389, 422, 500, 333, 500,
    500, 444, 500, 444, 278, 500, 500, 278, 278, 444, 278, 722, 500, 500, 500, 500, 389, 389, 278, 500, 444, 667,
    444, 444, 389, 400, 275, 400, 541,
];
#[rustfmt::skip]
const TIMES_BOLD_ITALIC: Ascii = [
    250, 389, 555, 500, 500, 833, 778, 278, 333, 333, 500, 570, 250, 333, 250, 278, 500, 500, 500, 500, 500, 500,
    500, 500, 500, 500, 333, 333, 570, 570, 570, 500, 832, 667, 667, 667, 722, 667, 667, 722, 778, 389, 500, 667,
    611, 889, 722, 722, 611, 722, 667, 556, 611, 722, 667, 889, 667, 611, 611, 333, 278, 333, 570, 500, 333, 500,
    500, 444, 500, 444, 333, 500, 556, 278, 278, 500, 278, 778, 556, 500, 500, 500, 389, 389, 278, 556, 444, 667,
    500, 444, 389, 348, 220, 348, 570,
];

/// ASCII characters that are about as wide as those with the codes 128 to 255 in
/// `WinAnsiEncoding`.
const STAND_INS: &[u8; 128] = b"0(,0\"@00(@P(@(T((ii\"\"(0@(@s(m(cA \
(0000|0(D(0+-D(\"+(((00.(((0mmm?\
AAAAAA@CEEEEIIIIDNOOOOO+OUUUUYPn\
aaaaaamceeee////dnooooo+ouuuuypy";

/// Widths of the codes 0 to 255 of a standard font, or of the one that is most like it.
pub(super) fn standard_widths(name: &str, is_fixed: bool, is_serif: bool) -> Vec<f64> {
    let has = |parts: &[&str]| parts.iter().any(|part| name.contains(part));
    if is_fixed || has(&["Courier", "Mono", "Consolas"]) {
        return vec![600.0; 256];
    }
    let is_bold = has(&["Bold", "Black", "Heavy"]);
    let is_italic = has(&["Italic", "Oblique"]);
    let ascii = match (is_serif || has(&["Times"]), is_bold, is_italic) {
        (false, false, _) => &HELVETICA,
        (false, true, _) => &HELVETICA_BOLD,
        (true, false, false) => &TIMES,
        (true, true, false) => &TIMES_BOLD,
        (true, false, true) => &TIMES_ITALIC,
        (true, true, true) => &TIMES_BOLD_ITALIC,
    };
    let width = |code: u8| ascii[(code.clamp(32, 126) - 32) as usize] as f64;
    let mut widths: Vec<f64> = (0..=255u8).map(|code| width(if code < 128 { code } else { STAND_INS[code as usize - 128] })).collect();
    if std::ptr::eq(ascii, &HELVETICA) {
        // Nothing is as wide as the German sharp s in both Helvetica and Times.
        widths[0xDF] = 611.0;
    }
    widths
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn standard_fonts_have_their_widths() {
        let widths = |name: &str, text: &[u8]| {
            let widths = standard_widths(name, false, false);
            text.iter().map(|code| widths[*code as usize]).collect::<Vec<f64>>()
        };
        assert_eq!(widths("Helvetica", b"Wi \xe4\xd6"), [944.0, 222.0, 278.0, 556.0, 778.0]);
        assert_eq!(widths("ABCDEF+Arial-BoldMT", b"W."), [944.0, 278.0]);
        assert_eq!(widths("Times-Roman", b"Wi~\xfc\xa0"), [944.0, 278.0, 541.0, 500.0, 250.0]);
        assert_eq!(widths("Times-BoldItalic", b"W"), [889.0]);
        assert_eq!(widths("Courier-Bold", b"Wi"), [600.0, 600.0]);
    }
}
