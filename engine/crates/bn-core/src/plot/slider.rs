//! A slider: what a letter stands for, shown as a filled knob on a piece of number line, with the name
//! and the value above its left end.
//!
//! The knob is a ring whose line is so wide that it fills it: every version shows that as a disc, and
//! unlike a single dot it tells its size and whether an eraser has been there. Line, ticks and numbers
//! go on below it, so nothing of them changes with the value.
//!
//! It is a coordinate system with one axis: a tick is 1 cm long whatever the axes of the plot do. All
//! of it is drawn in lines of even width without a shape, also the ticks: such lines keep the times
//! of their points when they are cut, and those say to which plot they belong ([`super::link`]).

use super::axes::{Scale, NAME_SCALE, TICK};
use super::digits;
use super::draw::{ring, Part, Pen, NAME_WIDTH};
use super::letters::Parameter;
use super::memory::short;
use super::polyline::without_gaps;
use super::spec::{number, Frame, Ink, Key, VALUE_DECIMALS};
use crate::geom::{dvec2, DVec2};

/// Distance of two ticks in pt: 1 cm.
pub(super) const CM: f64 = 72.0 / 2.54;
/// Radius of the ring, to the middle of its line, and the width of that, in pt.
pub(super) const RADIUS: f64 = 2.4;
pub(super) const KNOB_WIDTH: f64 = 5.2;
/// Height of the numbers, and space between them and the ticks, in pt.
const HEIGHT: f64 = 0.25 * CM;
const GAP: f64 = 7.0;
/// How far the baseline of name and value is above the line, in pt.
const RISE: f64 = 10.0;
/// The lines of a slider without axes as a share of the width it is described with, and their limits in
/// pt.
const THIN_SHARE: f64 = 0.5;
const THIN: (f64, f64) = (0.6, 1.0);
/// Points on a stroke are at most this far apart in pt, and there are at least so many: whatever an
/// eraser leaves of it still says to which plot it belongs.
const STEP: f64 = 1.5;
const LEAST_POINTS: usize = 8;
/// Farthest tick, and parts of the last decimal of a value that a tick must stand for: a tenth of a
/// tick is a value too.
const MAX_TICKS: i64 = 100;
const TENTHS: i64 = 10;

/// The slider of a letter.
#[derive(Clone, Debug, PartialEq)]
pub(super) struct Slider {
    pub letter: Parameter,
    /// The colour of everything, and a width: without axes the thin lines go by it.
    pub ink: Ink,
    /// The first and the last tick, counted from the 0.
    pub from: i64,
    pub to: i64,
    /// What a tick stands for.
    pub unit: f64,
    /// Place of the 0 on the page.
    pub origin: DVec2,
    /// How much longer everything is on the page.
    pub stretch: DVec2,
    /// What has been rubbed out of the line, in ticks.
    pub gaps: Vec<[f64; 2]>,
}

impl Slider {
    /// Whether its ends and what a tick stands for can be drawn and read off.
    pub fn is_possible(&self) -> bool {
        let is_unit = matches!(Scale::new(self.unit), Some(Scale::Decimal(parts)) if parts % TENTHS == 0);
        is_unit && self.from <= 0 && self.to >= 0 && self.from < self.to && self.from >= -MAX_TICKS && self.to <= MAX_TICKS
    }

    /// Whether the ring of this value stands on the line.
    pub fn contains(&self, value: f64) -> bool {
        let tick = value / self.unit;
        tick >= self.from as f64 - 1e-9 && tick <= self.to as f64 + 1e-9
    }

    /// The words that describe it behind `slider`.
    pub fn words(&self) -> Vec<String> {
        let mut words = vec![
            format!("{:08x}", self.ink.argb),
            self.ink.width.to_string(),
            self.letter.symbol().into(),
            self.from.to_string(),
            self.to.to_string(),
            self.unit.to_string(),
            number(self.origin.x),
            number(self.origin.y),
        ];
        if self.stretch != dvec2(1.0, 1.0) {
            words.extend([number(self.stretch.x), number(self.stretch.y)]);
        }
        words
    }

    /// How it lies on the page, its line as the x axis.
    pub fn frame(&self) -> Frame {
        Frame {
            origin: self.origin,
            stretch: self.stretch,
            tick: dvec2(CM, CM),
            unit: dvec2(self.unit, 1.0),
            left: self.from as f64 * CM,
            top: -RISE - NAME_SCALE * HEIGHT,
            right: self.to as f64 * CM,
            bottom: TICK + GAP + HEIGHT,
        }
    }

    /// The middle of the ring for this value, before the slider was stretched.
    pub fn ring(&self, value: f64) -> DVec2 {
        dvec2(value / self.unit * CM, 0.0)
    }

    /// The value as it is written: with more decimals than can stay, as while the ring is pulled, it is
    /// the nearest tenth of a tick.
    fn value_text(&self, value: f64, decimal: char) -> String {
        let written = short(value, VALUE_DECIMALS as usize);
        let is_exact = written.parse::<f64>().is_ok_and(|read| read == value);
        let step = self.unit / TENTHS as f64;
        let text = if is_exact { written } else { short((value / step).round() * step, VALUE_DECIMALS as usize) };
        text.replace('.', &decimal.to_string())
    }

    /// Name and value, left and right end and the baseline of what is written, before it was stretched.
    pub fn writing(&self, value: f64, decimal: char) -> (String, [f64; 2], f64) {
        let text = format!("{} = {}", self.letter.symbol(), self.value_text(value, decimal));
        let left = self.from as f64 * CM;
        let right = left + digits::width(&text) * NAME_SCALE * HEIGHT;
        (text, [left, right], -RISE)
    }

    /// Its parts for this value from the bottom to the top. `thin` is the width of the axes before the plot
    /// was stretched, when there are some, and `flags` are those all strokes have.
    pub fn parts(&self, value: f64, thin: Option<f64>, decimal: char, flags: u8) -> Vec<Part> {
        let frame = self.frame();
        let scale = frame.scale();
        let thin = thin.unwrap_or_else(|| (THIN_SHARE * f64::from(self.ink.width) / scale).clamp(THIN.0, THIN.1));
        let ink = |width: f64| Ink { width: (width * scale) as f32, ..self.ink };
        let mut pen = Pen { frame: &frame, flags, strokes: Vec::new() };
        let mut parts = Vec::new();
        let gaps: Vec<[f64; 2]> = self.gaps.iter().map(|gap| gap.map(|tick| tick * CM)).collect();
        let line = [dvec2(frame.left, 0.0), dvec2(frame.right, 0.0)];
        without_gaps(&line, &gaps).iter().for_each(|piece| pen.line(ink(thin), &dense(piece)));
        parts.push(pen.part(Key::Rail(self.letter)));
        for (k, x) in (self.from..=self.to).map(|k| (k, k as f64 * CM)) {
            pen.line(ink(thin), &dense(&[dvec2(x, -TICK), dvec2(x, TICK)]));
            parts.push(pen.part(Key::Notch(self.letter, k)));
        }
        for (k, text) in self.numbers(decimal) {
            // The minus hangs over, so that the digits stand below their tick.
            let half = digits::width(&text) - 0.5 * digits::width(text.trim_start_matches('-'));
            let at = dvec2(k as f64 * CM - half * HEIGHT, frame.bottom);
            digits::write(&text, at, HEIGHT).iter().for_each(|line| pen.line(ink(thin), &dense(line)));
            parts.push(pen.part(Key::NotchNumber(self.letter, k)));
        }
        let (text, [left, _], baseline) = self.writing(value, decimal);
        digits::write(&text, dvec2(left, baseline), NAME_SCALE * HEIGHT).iter().for_each(|line| pen.line(ink(f64::from(NAME_WIDTH)), &dense(line)));
        parts.push(pen.part(Key::Value(self.letter)));
        pen.line(ink(KNOB_WIDTH), &ring(self.ring(value), RADIUS));
        parts.push(pen.part(Key::Ring(self.letter)));
        parts
    }

    /// The numbers at the first tick, at the 0 and at the last tick.
    fn numbers(&self, decimal: char) -> Vec<(i64, String)> {
        let mut ticks = vec![self.from, 0, self.to];
        ticks.dedup();
        let scale = Scale::new(self.unit);
        ticks.into_iter().filter_map(|k| Some((k, scale?.label(k, decimal)?))).collect()
    }
}

/// The same line with more points on it.
fn dense(line: &[DVec2]) -> Vec<DVec2> {
    let length: f64 = line.windows(2).map(|w| w[0].distance(w[1])).sum();
    let step = STEP.min(length / (LEAST_POINTS - 1) as f64).max(1e-6);
    let mut points = Vec::with_capacity(line.len().max((length / step) as usize) + 2);
    for w in line.windows(2) {
        // A whole number of steps may come out a little longer.
        let pieces = (w[0].distance(w[1]) / step - 1e-9).ceil().max(1.0) as usize;
        points.extend((0..pieces).map(|i| w[0].lerp(w[1], i as f64 / pieces as f64)));
    }
    points.extend(line.last());
    points
}
