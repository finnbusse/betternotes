//! Writing is never a shape.
//!
//! A letter can look exactly like a figure: the o is a circle and the l a line. What tells them apart is their size
//! next to that of the writing around them, and how much it takes to say what they are: a figure is said in a few
//! numbers, a word is not, however large it is written and however well a line with many bends goes along it.

/// How high (mm on the glass) the writing of someone is who has written nothing near by yet, and how high at least,
/// for a dot or an accent says little about it and drawings nothing.
const LARGE: f64 = 8.0;
const SMALL: f64 = 4.6;
/// A figure is larger than the writing around it. By how much (as a logarithm): for every number that it takes, ...
const NUMBER: f64 = 0.079;
/// ... when it goes around once, like an o, ...
const ROUND: f64 = 0.3;
/// ... by this power of how far the drawn line is off it, ...
const UNLIKE: f64 = 0.26;
/// ... and by this one of how flat it is: words lie along a line, and so do dashes.
const FLAT: f64 = 0.32;
/// Nothing counts as flatter than this.
const FLATTEST: f64 = 0.15;
/// The fewest numbers there are.
const FEWEST: f64 = -1.5;

/// How large (mm on the glass) a figure is at least that takes so many `numbers`, near writing of the height `near`:
/// 0 when there are only drawings, `None` when there is nothing. What is higher than writing usually is may as well be
/// drawn by hand, so it does not ask for more than an empty page does.
fn least(near: Option<f64>, numbers: f64) -> f64 {
    near.unwrap_or(LARGE).clamp(SMALL, LARGE) * (NUMBER * numbers).exp()
}

/// Whether a line of this size (mm on the glass) is writing whatever it looks like.
pub(super) fn is_surely_writing(size: f64, near: Option<f64>) -> bool {
    size < least(near, FEWEST)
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
    /// How many numbers it takes to say what it is.
    pub price: f64,
    /// How far the line is off it, in units of what is usual, squared.
    pub off: f64,
    pub round: bool,
}

impl Evidence {
    /// Whether it rather is a letter or a word.
    pub fn is_writing(&self) -> bool {
        let flat = (self.height / self.size).max(FLATTEST);
        let round = if self.round { ROUND } else { 0.0 };
        self.size * flat.powf(FLAT) < least(self.near, self.price) * round.exp() * (1.0 + self.off).powf(UNLIKE)
    }
}
