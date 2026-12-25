//! Draws a coordinate system: two arrows, ticks, numbers and the names of the axes.
//!
//! Arrows and ticks are the shapes of the shape tool, everything written is made of the strokes
//! of [`super::digits`]. Every number has fourteen places: five along its axis on the usual side,
//! five on the other one, and two further away on each side. It takes the first that no graph runs
//! through, see [`super::places`]; without one it is left out, as long as a scale remains.
//! [`super::read`] relies on this form when a graph is added later.

use std::f64::consts::PI;

use super::digits;
use super::places::{Places, WRITING_GAP};
use super::spec::{Frame, Key, Side};
use crate::error::{EngineError, Result};
use crate::geom::{dvec2, DVec2};

/// Half the length of a tick in pt.
pub(super) const TICK: f64 = 2.4;
/// Length of the barbs of an arrow head in pt, and their angle to the axis in radians.
pub(super) const BARB: f64 = 7.0;
const BARB_ANGLE: f64 = 0.42;
/// Space between an axis and its last tick on the side of the arrow, and on the other side.
const HEAD_ROOM: f64 = 14.0;
const TAIL_ROOM: f64 = 5.0;
/// How far a tick may reach into that space in pt: the ends of the axes arrive rounded.
const ROOM_SLACK: f64 = 0.01;
/// Height of the digits as a share of the smaller tick distance, and its limits in pt.
const DIGIT_SHARE: f64 = 0.25;
const DIGIT_HEIGHT: (f64, f64) = (5.5, 7.6);
/// Space between the ticks and their numbers in pt, under the x axis and beside the y axis.
const GAP: (f64, f64) = (2.2, 3.2);
/// The places of a number along its axis in digit heights, in the order in which they are tried:
/// to the right on the x axis, down on the y axis.
const SHIFTS_X: [f64; 5] = [0.0, -0.35, 0.35, -0.7, 0.7];
const SHIFTS_Y: [f64; 5] = [0.0, 0.35, -0.35, 0.7, -0.7];
/// The last places, for when the near ones on both sides of the axis are taken: a wave has a zero
/// at every multiple of π.
const FAR_SHIFTS: [f64; 2] = [-1.0, 1.0];
/// Least space around a number at a far place, in pt: closer to its neighbour it would not be clear
/// which tick it belongs to.
const FAR_GAP: f64 = 5.0;
/// Number of places of a number: all shifts on both sides of its axis, the near ones first.
pub(super) const PLACES: usize = NEAR_PLACES + 2 * FAR_SHIFTS.len();
const NEAR_PLACES: usize = 2 * SHIFTS_X.len();
/// The stem of a 1 is at its right edge, so a 1 alone stands further left to look centred.
const LONE_ONE: f64 = 0.09;
/// An axis with fewer numbers has no scale that could be read off.
const MIN_NUMBERS: usize = 2;
/// Least space between two numbers side by side and one above the other, in digit heights.
const SPACE_BESIDE: f64 = 0.8;
const SPACE_ABOVE: f64 = 0.4;
/// Names are this much larger than the numbers. Those of the axes stand this far beyond the tips,
/// in pt.
pub(super) const NAME_SCALE: f64 = 1.15;
const NAME_GAP: f64 = 3.4;
/// Numbers have at most this many decimals ...
const DECIMALS: u32 = 4;
const DECIMAL_PARTS: i64 = 10i64.pow(DECIMALS);
/// ... or are multiples of π / 12, of which the whole multiples of π get a number, ...
pub(super) const PI_PARTS: i64 = 12;
/// ... or some of another part of π, at most so many.
const OTHER_PI_PARTS: [i64; 6] = [5, 7, 8, 9, 10, 11];
const MOST_OTHER: i64 = 12;
/// Largest unit in parts, far from the end of the integers.
const MAX_PARTS: f64 = 1e12;

/// The numbers at the ticks of one axis, in whole parts so that nothing is ever rounded.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(super) enum Scale {
    /// The first tick stands for this many units of the last decimal.
    Decimal(i64),
    /// The first tick stands for this many parts of π, of which π has so many.
    Pi(i64, i64),
}

impl Scale {
    /// The scale with `unit` per tick, `None` when that cannot be written as a short number.
    pub fn new(unit: f64) -> Option<Scale> {
        // A unit that went through a float still counts as what it was.
        let whole = |parts: f64| {
            let near = parts.round();
            ((parts - near).abs() <= (2e-7 * parts).min(1e-2) && (1.0..=MAX_PARTS).contains(&near)).then_some(near as i64)
        };
        let pi = |of: i64| whole(unit / PI * of as f64).and_then(|parts| Scale::pi(parts, of));
        whole(unit * DECIMAL_PARTS as f64).map(Scale::Decimal).or_else(|| pi(PI_PARTS)).or_else(|| OTHER_PI_PARTS.into_iter().find_map(pi))
    }

    /// The scale with `parts` times π / `of` per tick.
    pub fn pi(parts: i64, of: i64) -> Option<Scale> {
        let is_possible = of == PI_PARTS && parts > 0 || OTHER_PI_PARTS.contains(&of) && (1..=MOST_OTHER).contains(&parts);
        is_possible.then_some(Scale::Pi(parts, of))
    }

    /// The scale on which the number `label` stands at the `k`-th tick. Anything that is no
    /// number, or does not fit on a scale of [`Scale::new`], gives `None`; everything else must
    /// still be compared with [`Scale::label`].
    pub fn from_label(label: &str, k: i64) -> Option<Scale> {
        let digits = label.trim_start_matches('-');
        let k = k.checked_abs().filter(|k| *k > 0)?;
        let unit = |parts: i64| (parts % k == 0 && (1..=MAX_PARTS as i64).contains(&(parts / k))).then_some(parts / k);
        let Some(factor) = digits.strip_suffix('π') else {
            let (whole, rest) = digits.split_once([',', '.']).unwrap_or((digits, ""));
            let missing = DECIMALS.checked_sub(rest.len() as u32)?;
            let parts = format!("{whole}{rest}").parse::<i64>().ok()?.checked_mul(10i64.pow(missing))?;
            return unit(parts).map(Scale::Decimal);
        };
        let factor = if factor.is_empty() { 1 } else { factor.parse::<i64>().ok()? };
        let pi = |of: i64| unit(factor.checked_mul(of)?).and_then(|parts| Scale::pi(parts, of));
        pi(PI_PARTS).or_else(|| OTHER_PI_PARTS.into_iter().find_map(pi))
    }

    /// What the first tick stands for.
    pub fn unit(self) -> f64 {
        match self {
            Scale::Decimal(parts) => parts as f64 / DECIMAL_PARTS as f64,
            Scale::Pi(parts, of) => parts as f64 * PI / of as f64,
        }
    }

    /// The number at the `k`-th tick, `None` where there is none (`π/2`).
    pub fn label(self, k: i64, decimal: char) -> Option<String> {
        let sign = if k < 0 { "-" } else { "" };
        match self {
            Scale::Decimal(parts) => {
                let value = parts.checked_mul(k.abs())?;
                let (whole, rest) = (value / DECIMAL_PARTS, value % DECIMAL_PARTS);
                if rest == 0 {
                    return Some(format!("{sign}{whole}"));
                }
                let digits = format!("{rest:0width$}", width = DECIMALS as usize);
                Some(format!("{sign}{whole}{decimal}{}", digits.trim_end_matches('0')))
            }
            Scale::Pi(parts, of) => {
                let value = parts.checked_mul(k.abs())?;
                match value / of {
                    _ if value % of != 0 => None,
                    1 => Some(format!("{sign}π")),
                    n => Some(format!("{sign}{n}π")),
                }
            }
        }
    }
}

/// A coordinate system as lines, relative to the origin.
#[derive(Debug, Default)]
pub(super) struct Drawing {
    /// Start, tip and the ends of the two barbs of each axis, x first.
    pub arrows: Vec<(Key, [DVec2; 4])>,
    pub ticks: Vec<(Key, [DVec2; 2])>,
    /// The strokes of the numbers and names.
    pub writing: Vec<(Key, Vec<Vec<DVec2>>)>,
}

/// Where the numbers of a coordinate system stand, relative to the origin.
#[derive(Clone, Copy, Debug)]
pub(super) struct Layout {
    pub tick: DVec2,
    /// Height of a digit in pt.
    pub height: f64,
}

impl Layout {
    /// The layout for a distance of two ticks.
    pub fn new(tick: DVec2) -> Layout {
        Layout::with_digits(tick, DIGIT_SHARE)
    }

    /// The layout with digits as high as `share` of the smaller tick distance.
    pub fn with_digits(tick: DVec2, share: f64) -> Layout {
        Layout { tick, height: (share * tick.x.min(tick.y)).clamp(DIGIT_HEIGHT.0, DIGIT_HEIGHT.1) }
    }

    /// The places of the number `text` at the `k`-th tick of the x axis, as starts of its baseline.
    /// Its digits are centred under the tick, a minus sign hangs over to the left; then they are
    /// moved sideways, then they stand above the axis.
    pub fn at_x(&self, text: &str, k: i64) -> [DVec2; PLACES] {
        let digits = text.trim_start_matches('-');
        let lone = if digits == "1" { LONE_ONE } else { 0.0 };
        let x = k as f64 * self.tick.x - (digits::width(text) - 0.5 * digits::width(digits) + lone) * self.height;
        let (below, above) = (TICK + GAP.0 + self.height, -TICK - GAP.0);
        places(&SHIFTS_X).map(|(usual, shift)| dvec2(x + shift * self.height, if usual { below } else { above }))
    }

    /// The places of the number `text` at the `k`-th tick of the y axis: right-aligned to the left
    /// of the axis with its digits as far above the tick as below, then moved up and down, then to
    /// the right of the axis.
    pub fn at_y(&self, text: &str, k: i64) -> [DVec2; PLACES] {
        let y = 0.5 * self.height - k as f64 * self.tick.y;
        let (left, right) = (-TICK - GAP.1 - digits::width(text) * self.height, TICK + GAP.1);
        places(&SHIFTS_Y).map(|(usual, shift)| dvec2(if usual { left } else { right }, y + shift * self.height))
    }
}

/// The places of a number in their order: whether it is on the usual side of its axis, and its shift
/// along it. First come the `near` shifts on both sides, then the far ones.
fn places(near: &[f64; 5]) -> [(bool, f64); PLACES] {
    std::array::from_fn(|i| match i.checked_sub(NEAR_PLACES) {
        None => (i < near.len(), near[i % near.len()]),
        Some(far) => (far < FAR_SHIFTS.len(), FAR_SHIFTS[far % FAR_SHIFTS.len()]),
    })
}

fn arrow(from: DVec2, tip: DVec2) -> [DVec2; 4] {
    let length = from.distance(tip);
    let (dx, dy) = ((from.x - tip.x) / length, (from.y - tip.y) / length);
    let (sin, cos) = BARB_ANGLE.sin_cos();
    let barb = |sin: f64| dvec2(tip.x + BARB * (dx * cos - dy * sin), tip.y + BARB * (dx * sin + dy * cos));
    [from, tip, barb(sin), barb(-sin)]
}

/// The ticks between `from` and `to` (distances from the origin in the direction of the arrow)
/// that are neither the origin nor under the arrow head.
fn tick_numbers(from: f64, to: f64, tick: f64) -> impl Iterator<Item = i64> {
    let first = ((from + TAIL_ROOM - ROOM_SLACK) / tick).ceil() as i64;
    let last = ((to - HEAD_ROOM + ROOM_SLACK) / tick).floor() as i64;
    (first..=last).filter(|k| *k != 0)
}

/// Whether an axis that begins at `from` has no tick before the origin.
pub(super) fn begins_at_origin(from: f64, tick: f64) -> bool {
    ((from + TAIL_ROOM - ROOM_SLACK) / tick).ceil() >= 0.0
}

/// Every how many ticks there is a number: 1, 2, 5, 10, 20, … ticks, the first of them for which
/// two numbers `fit` side by side, given the width of the widest one.
fn label_step(labels: &[(i64, String)], fit: impl Fn(i64, f64) -> bool) -> i64 {
    let steps = (0..6).flat_map(|decade| [1, 2, 5].map(|n| n * 10i64.pow(decade)));
    let widest = |step: i64| {
        let shown = labels.iter().filter(|(k, _)| k % step == 0);
        shown.map(|(_, text)| digits::width(text)).fold(0.0, f64::max)
    };
    // There are fewer ticks than the last step, so nothing is left that could not fit.
    steps.clone().find(|step| fit(*step, widest(*step))).or(steps.last()).unwrap_or(1)
}

/// The numbers of one axis with their ticks and places.
pub(super) type Numbers = Vec<(i64, String, [DVec2; PLACES])>;

/// The numbers at the ticks `ticks` of an axis, as far as there is room for them side by side.
pub(super) fn numbers(frame: &Frame, side: Side, scale: Scale, decimal: char) -> Numbers {
    let layout = Layout::new(frame.tick);
    let height = layout.height;
    let labels: Vec<(i64, String)> = ticks(frame, side).filter_map(|k| Some((k, scale.label(k, decimal)?))).collect();
    let step = label_step(&labels, |step, widest| match side {
        Side::X => (widest + SPACE_BESIDE) * height <= step as f64 * frame.tick.x,
        Side::Y => (1.0 + SPACE_ABOVE) * height <= step as f64 * frame.tick.y,
    });
    let shown = labels.into_iter().filter(|(k, _)| k % step == 0);
    shown
        .map(|(k, text)| {
            let at = if side == Side::X { layout.at_x(&text, k) } else { layout.at_y(&text, k) };
            (k, text, at)
        })
        .collect()
}

fn ticks(frame: &Frame, side: Side) -> impl Iterator<Item = i64> {
    match side {
        Side::X => tick_numbers(frame.left, frame.right, frame.tick.x),
        Side::Y => tick_numbers(-frame.bottom, -frame.top, frame.tick.y),
    }
}

/// Writes the numbers of an axis, each at the first free one of its places. A number without any is
/// left out; when fewer than [`MIN_NUMBERS`] remain, those come back that cover the least of the
/// graphs.
fn write_numbers(places: &mut Places, numbers: &Numbers, height: f64) -> Vec<(i64, Vec<Vec<DVec2>>)> {
    let mut writing = Vec::new();
    let mut left_out = Vec::new();
    for (k, text, at) in numbers {
        let (near, far) = at.split_at(NEAR_PLACES);
        let mut lines = places.write_at_first(text, near, WRITING_GAP, height);
        if lines.is_empty() {
            lines = places.write_at_first(text, far, FAR_GAP, height);
        }
        if lines.is_empty() {
            left_out.push((k, text, at));
        } else {
            writing.push((*k, lines));
        }
    }
    for _ in writing.len()..MIN_NUMBERS {
        let mut clearest = None;
        for (i, (_, text, at)) in left_out.iter().enumerate() {
            let least = clearest.map_or(f64::INFINITY, |(_, (covered, _))| covered);
            clearest = places.clearest(text, *at, height, least).map(|found| (i, found)).or(clearest);
        }
        // With other writing at all of them the first place of the first number is as good as any.
        let first = || left_out.first().map(|(_, _, at)| (0, (0.0, at[0])));
        let Some((i, (_, at))) = clearest.or_else(first) else {
            break;
        };
        let (k, text, _) = left_out.remove(i);
        writing.push((*k, places.write(text, at, height)));
    }
    writing
}

/// Draws the axes of `frame`, with their numbers at free `places`. Fails when a unit cannot be
/// written as a short number, because a scale that nobody can read off must not be drawn.
pub(super) fn draw(frame: &Frame, decimal: char, places: &mut Places) -> Result<Drawing> {
    let scale = |unit: f64| Scale::new(unit).ok_or_else(|| EngineError::arg(format!("{unit} per tick cannot be written as a short number")));
    let (across, up) = (scale(frame.unit.x)?, scale(frame.unit.y)?);
    let height = Layout::new(frame.tick).height;
    let mut drawing = Drawing::default();
    drawing.arrows.push((Key::Axis(Side::X), arrow(dvec2(frame.left, 0.0), dvec2(frame.right, 0.0))));
    drawing.arrows.push((Key::Axis(Side::Y), arrow(dvec2(0.0, frame.bottom), dvec2(0.0, frame.top))));

    // The names stand on the lines of their axes: x behind its arrow, y above it.
    let name = NAME_SCALE * height;
    drawing.writing.push((Key::AxisName(Side::X), places.write("x", dvec2(frame.right + NAME_GAP, 0.33 * name), name)));
    let above = dvec2(-0.5 * digits::width("y") * name, frame.top - NAME_GAP - 0.3 * name);
    drawing.writing.push((Key::AxisName(Side::Y), places.write("y", above, name)));

    for (side, scale) in [(Side::X, across), (Side::Y, up)] {
        drawing.ticks.extend(ticks(frame, side).map(|k| {
            let line = match side {
                Side::X => [-TICK, TICK].map(|y| dvec2(k as f64 * frame.tick.x, y)),
                Side::Y => [-TICK, TICK].map(|x| dvec2(x, -k as f64 * frame.tick.y)),
            };
            (Key::Tick(side, k), line)
        }));
        let written = write_numbers(places, &numbers(frame, side, scale, decimal), height);
        drawing.writing.extend(written.into_iter().map(|(k, lines)| (Key::Number(side, k), lines)));
    }
    Ok(drawing)
}
