//! Draws a coordinate system: two arrows, ticks, numbers and the names of the axes.
//!
//! Arrows and ticks are the shapes of the shape tool, everything written is made of the strokes
//! of [`super::digits`]. [`super::read`] relies on this form when a graph is added later.

use std::f64::consts::PI;

use super::digits;
use super::polyline::{point, Point};
use super::spec::Frame;
use crate::error::{EngineError, Result};

/// Half the length of a tick in pt.
pub(super) const TICK: f64 = 2.4;
/// Length of the barbs of an arrow head in pt, and their angle to the axis in radians.
const BARB: f64 = 7.0;
const BARB_ANGLE: f64 = 0.42;
/// Space between an axis and its last tick on the side of the arrow, and on the other side.
const HEAD_ROOM: f64 = BARB + 3.0;
const TAIL_ROOM: f64 = 2.0;
/// Height of the digits as a share of the smaller tick distance, and its limits in pt.
const DIGIT_SHARE: f64 = 0.27;
const DIGIT_HEIGHT: (f64, f64) = (5.5, 7.6);
/// Space between the ticks and their numbers in pt, under the x axis and beside the y axis.
const GAP: (f64, f64) = (2.2, 3.2);
/// Least space between two numbers side by side and one above the other, in digit heights.
const SPACE_BESIDE: f64 = 0.8;
const SPACE_ABOVE: f64 = 0.4;
/// Names of the axes are this much larger than the numbers.
const NAME_SCALE: f64 = 1.15;
/// Numbers have at most this many decimals ...
const DECIMALS: u32 = 4;
const DECIMAL_PARTS: i64 = 10i64.pow(DECIMALS);
/// ... or are multiples of π / 12, of which the whole multiples of π get a number.
const PI_PARTS: i64 = 12;
/// Largest unit in parts, far from the end of the integers.
const MAX_PARTS: f64 = 1e12;

/// The numbers at the ticks of one axis, in whole parts so that nothing is ever rounded.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(super) enum Scale {
    /// The first tick stands for this many units of the last decimal.
    Decimal(i64),
    /// The first tick stands for this many twelfths of π.
    Pi(i64),
}

impl Scale {
    /// The scale with `unit` per tick, `None` when that cannot be written as a short number.
    pub fn new(unit: f64) -> Option<Scale> {
        // A unit that went through a float still counts as what it was.
        let whole = |parts: f64| {
            let near = parts.round();
            ((parts - near).abs() <= (2e-7 * parts).min(1e-2) && (1.0..=MAX_PARTS).contains(&near)).then_some(near as i64)
        };
        whole(unit * DECIMAL_PARTS as f64).map(Scale::Decimal).or_else(|| whole(unit / PI * PI_PARTS as f64).map(Scale::Pi))
    }

    /// The scale on which the number `label` stands at the `k`-th tick. Anything that is no
    /// number, or does not fit on a scale of [`Scale::new`], gives `None`; everything else must
    /// still be compared with [`Scale::label`].
    pub fn from_label(label: &str, k: i64) -> Option<Scale> {
        let digits = label.trim_start_matches('-');
        // Parts of the number, and how many of them the unit has for k = 1.
        let (scale, parts): (fn(i64) -> Scale, i64) = match digits.strip_suffix('π') {
            Some("") => (Scale::Pi, PI_PARTS),
            Some(factor) => (Scale::Pi, factor.parse::<i64>().ok()?.checked_mul(PI_PARTS)?),
            None => {
                let (whole, rest) = digits.split_once([',', '.']).unwrap_or((digits, ""));
                let missing = DECIMALS.checked_sub(rest.len() as u32)?;
                (Scale::Decimal, format!("{whole}{rest}").parse::<i64>().ok()?.checked_mul(10i64.pow(missing))?)
            }
        };
        let k = k.checked_abs().filter(|k| *k > 0)?;
        (parts % k == 0 && (1..=MAX_PARTS as i64).contains(&(parts / k))).then(|| scale(parts / k))
    }

    /// What the first tick stands for.
    pub fn unit(self) -> f64 {
        match self {
            Scale::Decimal(parts) => parts as f64 / DECIMAL_PARTS as f64,
            Scale::Pi(parts) => parts as f64 * PI / PI_PARTS as f64,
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
            Scale::Pi(parts) => {
                let value = parts.checked_mul(k.abs())?;
                match value / PI_PARTS {
                    _ if value % PI_PARTS != 0 => None,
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
    pub arrows: Vec<[Point; 4]>,
    pub ticks: Vec<[Point; 2]>,
    /// The strokes of the numbers and names.
    pub writing: Vec<Vec<Point>>,
}

/// Where the numbers of a coordinate system stand, relative to the origin.
#[derive(Clone, Copy, Debug)]
pub(super) struct Layout {
    tick: Point,
    /// Height of a digit in pt.
    pub height: f64,
}

impl Layout {
    /// The layout for a distance of two ticks.
    pub fn new(tick: Point) -> Layout {
        Layout { tick, height: (DIGIT_SHARE * tick.x.min(tick.y)).clamp(DIGIT_HEIGHT.0, DIGIT_HEIGHT.1) }
    }

    /// Start of the baseline of the number `text` at the `k`-th tick of the x axis. Its digits
    /// are centred under the tick, a minus sign hangs over to the left.
    pub fn below(&self, text: &str, k: i64) -> Point {
        let digits = digits::width(text.trim_start_matches('-'));
        point(k as f64 * self.tick.x - (digits::width(text) - 0.5 * digits) * self.height, self.baseline())
    }

    /// Start of the baseline of the number `text` at the `k`-th tick of the y axis: right-aligned,
    /// its digits as far above the tick as below.
    pub fn beside(&self, text: &str, k: i64) -> Point {
        point(self.margin() - digits::width(text) * self.height, 0.5 * self.height - k as f64 * self.tick.y)
    }

    /// Baseline of everything under the x axis.
    fn baseline(&self) -> f64 {
        TICK + GAP.0 + self.height
    }

    /// Right margin of everything beside the y axis.
    fn margin(&self) -> f64 {
        -TICK - GAP.1
    }
}

fn arrow(from: Point, tip: Point) -> [Point; 4] {
    let length = from.distance(tip);
    let (dx, dy) = ((from.x - tip.x) / length, (from.y - tip.y) / length);
    let (sin, cos) = BARB_ANGLE.sin_cos();
    let barb = |sin: f64| point(tip.x + BARB * (dx * cos - dy * sin), tip.y + BARB * (dx * sin + dy * cos));
    [from, tip, barb(sin), barb(-sin)]
}

/// The ticks between `from` and `to` (distances from the origin in the direction of the arrow)
/// that are neither the origin nor under the arrow head.
fn tick_numbers(from: f64, to: f64, tick: f64) -> impl Iterator<Item = i64> {
    let first = ((from + TAIL_ROOM) / tick).ceil() as i64;
    let last = ((to - HEAD_ROOM) / tick).floor() as i64;
    (first..=last).filter(|k| *k != 0)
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

/// Draws the axes of `frame`. Fails when a unit cannot be written as a short number, because a
/// scale that nobody can read off must not be drawn.
pub(super) fn draw(frame: &Frame, decimal: char) -> Result<Drawing> {
    let scale = |unit: f64| Scale::new(unit).ok_or_else(|| EngineError::arg(format!("{unit} per tick cannot be written as a short number")));
    let (across, up) = (scale(frame.unit.x)?, scale(frame.unit.y)?);
    let layout = Layout::new(frame.tick);
    let height = layout.height;
    let name = NAME_SCALE * height;
    let mut drawing = Drawing::default();

    // The x axis. Its name stands under the arrow, where the next number would be.
    drawing.arrows.push(arrow(point(frame.left, 0.0), point(frame.right, 0.0)));
    let name_x = frame.right - digits::width("x") * name;
    let mut labels = Vec::new();
    for k in tick_numbers(frame.left, frame.right, frame.tick.x) {
        let x = k as f64 * frame.tick.x;
        drawing.ticks.push([point(x, -TICK), point(x, TICK)]);
        labels.extend(across.label(k, decimal).map(|text| (k, text)));
    }
    let step = label_step(&labels, |step, widest| (widest + SPACE_BESIDE) * height <= step as f64 * frame.tick.x);
    for (k, text) in labels.iter().filter(|(k, _)| k % step == 0) {
        let at = layout.below(text, *k);
        if at.x + (digits::width(text) + SPACE_BESIDE) * height <= name_x {
            drawing.writing.extend(digits::write(text, at, height));
        }
    }
    drawing.writing.extend(digits::write("x", point(name_x, layout.baseline()), name));

    // The y axis. Its name stands beside the arrow.
    drawing.arrows.push(arrow(point(0.0, frame.bottom), point(0.0, frame.top)));
    let name_y = frame.top + 0.75 * name;
    let mut labels = Vec::new();
    for k in tick_numbers(-frame.bottom, -frame.top, frame.tick.y) {
        let y = -k as f64 * frame.tick.y;
        drawing.ticks.push([point(-TICK, y), point(TICK, y)]);
        labels.extend(up.label(k, decimal).map(|text| (k, text)));
    }
    let step = label_step(&labels, |step, _| (1.0 + SPACE_ABOVE) * height <= step as f64 * frame.tick.y);
    for (k, text) in labels.iter().filter(|(k, _)| k % step == 0) {
        let at = layout.beside(text, *k);
        if at.y - height >= name_y + SPACE_ABOVE * height {
            drawing.writing.extend(digits::write(text, at, height));
        }
    }
    drawing.writing.extend(digits::write("y", point(layout.margin() - digits::width("y") * name, name_y), name));
    Ok(drawing)
}
