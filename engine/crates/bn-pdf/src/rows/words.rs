//! Cuts the shown text of a page into words by its blanks and by the gaps between its glyphs.

use lopdf::{Dictionary, Document};

use super::font::Font;
use crate::text::{Run, Sink};

/// Words of a page that are looked at; the densest pages have about 2,000.
const MAX_WORDS: usize = 5000;
/// Print that climbs or falls more than 2 degrees is left out.
const MAX_SLOPE: f64 = 0.035;
/// Font sizes on the page, in pt; smaller or larger ones are no text to read.
const SIZES: std::ops::RangeInclusive<f64> = 1.0..=1000.0;
/// Glyphs further apart than this belong to different words, in font sizes. Blanks that are
/// squeezed in justified text have about 0.2, kerning stays below 0.1.
const WORD_GAP: f64 = 0.16;
/// Glyphs that go back further than this start a new word, in font sizes.
const MAX_OVERLAP: f64 = 0.5;
/// Letter spacing up to this keeps a word together, in font sizes.
const MAX_LETTER_SPACING: f64 = 0.6;
/// So many dots or strokes side by side are no signs of the text …
const RULE: usize = 4;
/// … when they are not further apart than this, in font sizes.
const RULE_GAP: f64 = 2.0;

/// A word, or a part of one that is set in one size, in display space.
#[derive(Clone, Copy, Debug)]
pub(super) struct Word {
    pub l: f64,
    pub r: f64,
    /// Height of the baseline at `l`.
    pub y: f64,
    /// How much the baseline falls per pt.
    pub slope: f64,
    /// Font size.
    pub size: f64,
    /// Height of the letters above and below the baseline.
    pub up: f64,
    pub down: f64,
    /// Number of glyphs, and whether the first one is a letter: no digit, sign or unknown character.
    pub letters: usize,
    pub is_letter: bool,
    /// It has nothing but digits.
    pub is_number: bool,
}

/// Dots or strokes side by side, and what the page had before them.
struct Rule {
    count: usize,
    /// The last one of them.
    last: Word,
    words: usize,
    open: Option<Word>,
}

/// Collects the words of a page.
pub(super) struct Words {
    /// Width and height of the page.
    page: (f64, f64),
    words: Vec<Word>,
    /// The word that may still go on.
    open: Option<Word>,
    /// The dots or strokes the text ends with so far.
    rule: Option<Rule>,
}

impl Words {
    pub fn new(page: (f64, f64)) -> Words {
        Words { page, words: Vec::new(), open: None, rule: None }
    }

    /// The words in the order they are drawn.
    pub fn finish(mut self) -> Vec<Word> {
        self.end_rule();
        self.close();
        self.words
    }

    /// Adds a glyph; it goes on with the open word when it is at most `gap` away from it.
    fn add(&mut self, glyph: Word, gap: f64) {
        if let Some(word) = &mut self.open {
            let same_line = (glyph.y - word.y - word.slope * (glyph.l - word.l)).abs() <= 0.05 * word.size;
            let same_size = (glyph.size - word.size).abs() <= 0.05 * word.size;
            if same_line && same_size && glyph.l <= word.r + gap && glyph.l >= word.r - MAX_OVERLAP * word.size {
                word.r = word.r.max(glyph.r);
                word.letters += 1;
                word.is_number &= glyph.is_number;
                return;
            }
        }
        self.close();
        self.open = Some(glyph);
    }

    /// Adds one of the dots or strokes that lines are made of. As long as they may still be signs
    /// of the text they are part of it.
    fn add_rule(&mut self, glyph: Word, gap: f64) {
        let goes_on = |rule: &Rule| {
            let (last, size) = (rule.last, glyph.size);
            (glyph.y - last.y).abs() <= 0.05 * size && glyph.l <= last.r + RULE_GAP * size && glyph.l >= last.r - MAX_OVERLAP * size
        };
        match self.rule.as_mut().filter(|rule| goes_on(rule)) {
            Some(rule) => (rule.count, rule.last) = (rule.count + 1, glyph),
            None => {
                self.end_rule();
                self.rule = Some(Rule { count: 1, last: glyph, words: self.words.len(), open: self.open });
            }
        }
        self.add(glyph, gap);
    }

    /// Something else comes. If there were enough of them, the page is what it was before them.
    fn end_rule(&mut self) {
        if let Some(rule) = self.rule.take().filter(|rule| rule.count >= RULE) {
            self.words.truncate(rule.words);
            self.open = rule.open;
            self.close();
        }
    }

    /// Ends the open word and keeps it when it is on the page.
    fn close(&mut self) {
        let Some(word) = self.open.take().filter(|_| self.words.len() < MAX_WORDS) else { return };
        let (width, height) = self.page;
        let (x, y) = ((word.l + word.r) * 0.5, word.y - word.up * 0.5);
        if word.r > word.l && (0.0..=width).contains(&x) && (0.0..=height).contains(&y) {
            self.words.push(Word { l: word.l.max(0.0), r: word.r.min(width), ..word });
        }
    }
}

impl<'a> Sink<'a> for Words {
    type Font = Font;

    fn font(&mut self, doc: &'a Document, font: &'a Dictionary) -> Font {
        Font::new(doc, font)
    }

    fn show(&mut self, run: &Run, font: &Font) -> f64 {
        let (state, to_page) = (run.state, run.tm.then(&run.ctm));
        // The font size in the direction of writing, and upwards.
        let (dx, dy) = to_page.apply_vector(state.size * state.h_scale, 0.0);
        let (ux, uy) = to_page.apply_vector(0.0, state.size);
        let slope = dy / dx;
        let size = (uy - ux * slope).abs() * font.em;
        let is_upright = dx > 0.0 && uy < 0.0 && slope.abs() <= MAX_SLOPE && SIZES.contains(&size) && !font.is_vertical;
        if !is_upright {
            self.close();
            return run.glyphs(&font.widths, |_, _| {});
        }
        let spacing = to_page.apply_vector(state.char_spacing * state.h_scale, 0.0).0;
        let gap = WORD_GAP * size + spacing.clamp(0.0, MAX_LETTER_SPACING * size);
        run.glyphs(&font.widths, |code, at| {
            if font.is_blank(code) {
                return self.close();
            }
            let (l, y) = to_page.apply(at * state.h_scale, 0.0);
            let r = l + font.widths.width(code) / 1000.0 * dx;
            if !(l.is_finite() && y.is_finite() && r.is_finite()) {
                return;
            }
            let (up, down) = (font.up * size, font.down * size);
            let glyph = Word { l, r, y, slope, size, up, down, letters: 1, is_letter: font.is_letter(code), is_number: font.is_digit(code) };
            if font.is_rule(code) {
                self.add_rule(glyph, gap);
            } else {
                self.end_rule();
                self.add(glyph, gap);
            }
        })
    }

    fn is_full(&self) -> bool {
        self.words.len() >= MAX_WORDS
    }
}
