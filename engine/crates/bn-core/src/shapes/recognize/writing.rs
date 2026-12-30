//! Writing is never a shape.
//!
//! A letter can look exactly like a figure: the o is a circle and the l a line. What tells them apart is
//! their size, next to that of the writing around them, and how much of a figure they are.

/// How large the letters of someone are who has written nothing near by yet, and how large they are at least
/// where there are only drawings (mm on the glass).
const LARGE: f64 = 9.0;
const SMALL: f64 = 2.6;
/// A line of this size (mm) next to letters of the same size is as likely drawn as written; next to letters of
/// another size that is where the mean of both, multiplied, is the same.
const SURELY: f64 = 32.0;
/// A letter has about as many pieces. What has more is larger or a word, ...
const LETTER: f64 = 3.0;
const MORE: f64 = 0.36;
/// ... and that is as large as it is high, times this.
const WORD: f64 = 1.43;
/// What is badly drawn is rather written.
const UNLIKE: f64 = 0.2;
/// By how much (as a logarithm) smaller may be: for every number that follows from others, what is closed, what
/// goes around, and an arrow.
const REGULAR: f64 = 0.05;
const CLOSED: f64 = 0.33;
const ROUND: f64 = 0.5;
const ARROW: f64 = 0.26;
/// The most of it there can be, for what has not been looked at yet.
const CLEAREST: f64 = 1.0;

/// How large a line with few pieces is that is drawn, near what was written so high (mm on the glass):
/// 0 when there are only drawings, `None` when there is nothing.
fn drawn(near: Option<f64>) -> f64 {
    (near.unwrap_or(LARGE).max(SMALL) * SURELY).sqrt()
}

/// Whether a line of this size (mm on the glass) is writing whatever it looks like.
pub(super) fn is_surely_writing(size: f64, near: Option<f64>) -> bool {
    size < drawn(near) * (-CLEAREST).exp()
}

/// What is known about a figure that might be writing.
#[derive(Clone, Copy, Debug)]
pub(super) struct Evidence {
    /// Its size, and its height on the page (mm on the glass).
    pub size: f64,
    pub height: f64,
    /// The height of what was written near by (mm), 0 when there are only drawings, `None` when there is
    /// nothing.
    pub near: Option<f64>,
    /// How many pieces it has, and how far the line is off each, in units of what is usual, squared.
    pub pieces: f64,
    pub off: f64,
    /// How many of its numbers follow from others.
    pub saved: f64,
    pub closed: bool,
    pub round: bool,
    pub arrow: bool,
}

impl Evidence {
    /// Whether it rather is a letter or a word.
    pub fn is_writing(&self) -> bool {
        let is_word = !self.closed && self.pieces >= LETTER;
        let size = if is_word { self.size.min(WORD * self.height) } else { self.size };
        let kind = if self.round { ROUND } else if self.closed { CLOSED } else if self.arrow { ARROW } else { 0.0 };
        let clear = (REGULAR * self.saved + kind).min(CLEAREST);
        size < drawn(self.near) * (self.pieces / LETTER).max(1.0).powf(MORE) * (1.0 + self.off).powf(UNLIKE) * (-clear).exp()
    }
}
