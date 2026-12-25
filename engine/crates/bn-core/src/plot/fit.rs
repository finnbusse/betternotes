//! Units and ends of the axes with which everything worth seeing of the functions is on them
//! (`NativeEngine.plotFit`).
//!
//! The number of ticks stays, so the coordinate system keeps its size on the paper. What is on the
//! axes already stays as it is, and a second look changes nothing.

use std::f64::consts::{FRAC_PI_2, PI};

use super::expr::{Evaluator, Term};
use super::special::{places_of, Place, BEND, HIGH, LOW, MOST_OTHERS, Y_AXIS, ZERO};

/// Units of the x axis; those of the y axis are 1, 2 and 5 times these powers of ten.
const UNITS_X: [f64; 8] = [0.5, 1.0, 2.0, 5.0, 10.0, 20.0, 50.0, 100.0];
const POWERS_Y: std::ops::Range<i32> = -2..7;
/// The functions are looked at this far to both sides, one after the other, each time with so many
/// dots: small things must be found in a large window as well.
const WINDOWS: [f64; 6] = [5.0, 10.0, 20.0, 50.0, 100.0, 200.0];
const DOTS: usize = 4096;
/// Whether a function has values at all is asked at so many places, a little beside round numbers.
const LOOKS: i32 = 8000;
const ASIDE: f64 = 0.0123;
/// The heights of a curve are taken at so many places.
const HEIGHTS: usize = 512;
/// Most ticks of an axis, as for a plot.
const MOST_TICKS: i32 = 1000;
/// This part of a tick stays free beyond the outermost place.
const FREE: f64 = 0.25;
/// With a larger unit the places take up at least so many ticks.
const WIDE: f64 = 3.0;
/// A window counts as many places for a stretch that is too restless to tell them apart.
const RESTLESS: usize = 1000;

/// The ticks of an axis from left (below) to right (above), and what one of them stands for.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Axis {
    /// The first tick, counted from the origin.
    pub from: i32,
    /// The last one.
    pub to: i32,
    /// What a tick stands for.
    pub unit: f64,
}

impl Axis {
    /// The axis of `NativeEngine.plotFit`: first tick, last tick, unit. `None` when it is none.
    pub fn from_array([from, to, unit]: [f64; 3]) -> Option<Axis> {
        let is_tick = |tick: f64| tick.fract() == 0.0 && tick.abs() <= f64::from(MOST_TICKS);
        let is_axis = is_tick(from) && is_tick(to) && from <= 0.0 && to >= 0.0 && from < to;
        (is_axis && unit.is_finite() && unit > 0.0).then_some(Axis { from: from as i32, to: to as i32, unit })
    }

    /// The layout of [`Axis::from_array`].
    pub fn to_array(self) -> [f64; 3] {
        [f64::from(self.from), f64::from(self.to), self.unit]
    }

    fn ends(&self) -> (f64, f64) {
        (f64::from(self.from) * self.unit, f64::from(self.to) * self.unit)
    }

    /// Whole ticks around `low..high`, with `unit` and as many as this axis has; its own when these are
    /// enough. `None` when they are too few.
    fn around(&self, low: f64, high: f64, unit: f64) -> Option<Axis> {
        let (low, high) = (low / unit, high / unit);
        let mut from = (low + 1e-9).floor();
        if low < -1e-9 && low - from < FREE {
            from -= 1.0;
        }
        let mut to = (high - 1e-9).ceil();
        if high > 1e-9 && to - high < FREE {
            to += 1.0;
        }
        let ticks = self.to - self.from;
        if to - from > f64::from(ticks) {
            return None;
        }
        let (mut from, mut to) = (from as i32, to as i32);
        if from >= self.from && to <= self.to {
            return Some(Axis { unit, ..*self });
        }
        while to - from < ticks {
            // The ticks that are left over go where they were.
            if from <= self.from || (to < self.to && self.to - to >= from - self.from) {
                to += 1;
            } else {
                from -= 1;
            }
        }
        Some(Axis { from, to, unit })
    }

    /// The largest of the `units` with which `low..high` still takes up some ticks, otherwise the
    /// smallest with which it is on the axis.
    fn pick(&self, low: f64, high: f64, units: &[f64]) -> Axis {
        let mut best = None;
        for unit in units {
            let Some(axis) = self.around(low, high, *unit) else {
                continue;
            };
            if best.is_none() || (high - low) / unit >= WIDE {
                best = Some(axis);
            }
        }
        best.unwrap_or(Axis { unit: units[units.len() - 1], ..*self })
    }
}

/// Smallest and largest of `values` and 0.
fn range(values: impl Iterator<Item = f64>) -> (f64, f64) {
    values.fold((0.0, 0.0), |(low, high): (f64, f64), v| (low.min(v), high.max(v)))
}

/// The places of all functions in all windows, and how many there are in each.
struct Seen {
    places: Vec<Place>,
    counts: [usize; WINDOWS.len()],
}

impl Seen {
    fn new(terms: &[Term]) -> Option<Seen> {
        let mut seen = Seen { places: Vec::new(), counts: [0; WINDOWS.len()] };
        for (count, window) in seen.counts.iter_mut().zip(WINDOWS) {
            for (i, term) in terms.iter().enumerate() {
                // Every crossing once.
                let others: Vec<(usize, Term)> = terms[i + 1..].iter().take(MOST_OTHERS).cloned().enumerate().collect();
                let found = places_of(term, &others, -window, window, DOTS)?;
                let places = found.places.iter().filter(|p| p.kinds != Y_AXIS);
                *count += places.clone().count() + RESTLESS * found.dense.len();
                seen.places.extend(places);
            }
        }
        seen.places.sort_by(|a, b| a.x.total_cmp(&b.x));
        seen.places.dedup_by(|a, b| (a.x - b.x).abs() < 1e-6 * a.x.abs().max(1.0));
        Some(seen)
    }

    /// The window from which on they go on and on: twice in a row the next larger one has as many more
    /// as it is wider, or nearly so.
    fn endless(&self) -> Option<f64> {
        let grows = |i: usize| self.counts[i + 1] as f64 >= 0.7 * WINDOWS[i + 1] / WINDOWS[i] * self.counts[i] as f64;
        (0..WINDOWS.len() - 2).find(|&i| self.counts[i] >= 5 && grows(i) && grows(i + 1)).map(|i| WINDOWS[i])
    }

    /// Half a period of what goes on and on: from one high point to the next low one, without them
    /// from zero to zero.
    fn half_period(&self, window: f64) -> f64 {
        let way = |kinds: u32| {
            let at: Vec<f64> = self.places.iter().filter(|p| p.x.abs() <= window && p.kinds & kinds != 0).map(|p| p.x).collect();
            let middle = at.len() / 2;
            (at.len() > 1).then(|| at[middle] - at[middle - 1])
        };
        way(HIGH | LOW).or_else(|| way(ZERO)).or_else(|| way(BEND)).unwrap_or(PI)
    }
}

/// The unit for something that goes on and on.
fn unit_of_period(half: f64) -> f64 {
    let quarters = half / FRAC_PI_2;
    if (quarters - quarters.round()).abs() < 1e-6 && quarters > 0.5 && quarters < 6.5 {
        return FRAC_PI_2;
    }
    let off = |unit: &f64| (unit / (0.5 * half)).ln().abs();
    UNITS_X.into_iter().min_by(|a, b| off(a).total_cmp(&off(b))).unwrap_or(1.0)
}

/// The first and the last of many places between -200 and 200 at which one of the functions has a
/// value.
fn values_between(functions: &mut [Evaluator]) -> Option<(f64, f64)> {
    let last = WINDOWS[WINDOWS.len() - 1];
    let at = |i: i32| 2.0 * last * f64::from(i) / f64::from(LOOKS) - last + ASIDE;
    let mut has_value = |x: &f64| functions.iter_mut().any(|f| f.at(*x).is_finite());
    let first = (0..=LOOKS).map(at).find(&mut has_value)?;
    let last = (0..=LOOKS).rev().map(at).find(&mut has_value)?;
    Some((first, last))
}

/// The x axis on which all `places` are, or a few periods.
fn fit_x(seen: &Seen, values: (f64, f64), now: Axis) -> Axis {
    if let Some(window) = seen.endless() {
        let half = seen.half_period(window);
        let quarter = 0.5 * half / now.unit;
        return if (0.6..=1.7).contains(&quarter) { now } else { Axis { unit: unit_of_period(half), ..now } };
    }
    let (low, high) = range(seen.places.iter().map(|p| p.x));
    let (left, right) = now.ends();
    let has_curve = values.0 <= right - 0.25 * (right - left) && values.1 >= left + 0.25 * (right - left);
    // What is on the axis already stays; only one that is far too wide becomes smaller.
    let is_wide = now.unit > 1.0 && high - low < 1.5 * now.unit;
    if low >= left && high <= right && has_curve && !is_wide {
        return now;
    }
    // Where only a piece of the axis has values, a piece of the curve belongs to it.
    let shows_itself = has_curve || !seen.places.is_empty() && high - low >= 1.0 && values.0 < low;
    let widest = WINDOWS[WINDOWS.len() - 1];
    let (low, high) = if shows_itself { (low, high) } else { (low.min(values.0.max(-widest)).min(0.0), high.max(values.0 + 0.6 * values.0.abs()).min(widest)) };
    now.pick(low, high, &UNITS_X)
}

/// The y axis for what the functions show between the ends of `x`.
fn fit_y(seen: &Seen, functions: &mut [Evaluator], x: Axis, now: Axis) -> Axis {
    let (left, right) = x.ends();
    let (low, high) = now.ends();
    let is_endless = seen.endless().is_some();
    let shown: Vec<f64> = seen.places.iter().filter(|p| !is_endless || p.x >= left && p.x <= right).map(|p| p.y).collect();
    let mut heights = shown.clone();
    if shown.len() > 1 {
        heights.extend(functions.iter_mut().map(|f| f.at(0.0)).filter(|v| v.is_finite()));
    }
    let mut all = Vec::with_capacity(HEIGHTS * functions.len());
    for f in functions.iter_mut() {
        let places = (0..HEIGHTS).map(|k| left + (right - left) * (k as f64 + 0.4) / HEIGHTS as f64);
        all.extend(places.map(|x| f.at(x)).filter(|v| v.is_finite()));
    }
    let on_axis = all.iter().filter(|v| **v >= low && **v <= high).count();
    let is_off = (on_axis as f64) < 0.2 * all.len() as f64;
    if is_off && (shown.len() < 2 || shown.iter().all(|y| y.abs() < 1e-9)) {
        // Three fifths of the way shall have curve on it: the values nearest to the axis.
        all.sort_by(|a, b| a.abs().total_cmp(&b.abs()));
        heights.extend_from_slice(&all[..all.len() * 3 / 5]);
    }
    let (mut least, mut most) = range(heights.into_iter());
    let (lowest, highest) = range(all.into_iter());
    // A curve that hardly leaves the axis is no picture of itself either.
    let is_flat = highest - lowest < 0.1 * (high - low) && highest - lowest > 1e-9;
    if is_flat {
        (least, most) = (least.min(lowest), most.max(highest));
    }
    if least >= low && most <= high && !is_flat {
        return now;
    }
    let units: Vec<f64> = POWERS_Y.flat_map(|power| [1.0, 2.0, 5.0].map(|n| if power < 0 { n / 10f64.powi(-power) } else { n * 10f64.powi(power) })).collect();
    now.pick(least, most, &units)
}

/// The axes that show everything worth seeing of the functions, with as many ticks as `x` and `y`
/// have. `None` when none of them has a value between -200 and 200 or can be read.
pub fn fit(terms: &[&str], x: Axis, y: Axis) -> Option<(Axis, Axis)> {
    let terms: Vec<Term> = terms.iter().filter_map(|term| Term::parse(term).ok()).take(MOST_OTHERS).collect();
    let mut functions: Vec<Evaluator> = terms.iter().map(Term::evaluator).collect();
    let values = values_between(&mut functions)?;
    let seen = Seen::new(&terms)?;
    let fitted = fit_x(&seen, values, x);
    Some((fitted, fit_y(&seen, &mut functions, fitted, y)))
}
