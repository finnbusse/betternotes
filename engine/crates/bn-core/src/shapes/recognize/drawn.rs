//! The drawn line, ready to be looked at.

use super::hand::HAND;
use crate::geom::{DVec2, Vec2};
use crate::model::quantum;

/// The pen pulls the line behind it on a string of this length (mm on the glass): so a hand that
/// trembles, or rests, does not make it longer.
const STRING: f64 = 0.3;
/// A line that is shorter than this (mm on the glass) is a dot.
const DOT: f64 = 2.0;
/// A line that goes to and fro more often than this many times its size is a scribble.
const LONGEST: f64 = 24.0;
/// Points on a way as long as the line is large, and how many there are at least and at most.
const POINTS: f64 = 64.0;
const FEWEST: usize = 32;
const MOST: usize = 256;
/// In a large drawing the points are nearer together, for what is small in it, until there are so many.
const AMPLE: usize = 150;

/// A drawn line as evenly spaced points, moved to the origin and scaled to size 1.
pub(super) struct Drawn {
    pub points: Vec<DVec2>,
    /// The way from one point to the next.
    pub step: f64,
    middle: DVec2,
    /// The largest distance of two of its points (pt).
    pub size: f64,
    /// How many times larger it is than what a hand draws lying still, 1 when it is not.
    pub large: f64,
}

impl Drawn {
    /// `None` for a dot and for a scribble.
    pub fn new(points: &[Vec2], glass_mm_per_pt: f64) -> Option<Drawn> {
        let line = pulled(points, STRING / glass_mm_per_pt);
        let length: f64 = line.windows(2).map(|w| w[0].distance(w[1])).sum();
        if length.is_nan() || length * glass_mm_per_pt < DOT {
            return None;
        }
        let coarse = resampled(&line, length, FEWEST);
        let size = coarse.iter().enumerate().flat_map(|(i, p)| coarse[..i].iter().map(|q| p.distance(*q))).fold(0.0, f64::max);
        if length > LONGEST * size {
            return None;
        }
        let large = (size * glass_mm_per_pt / HAND.reach).max(1.0);
        let count = ((POINTS * length / size) as usize).clamp(FEWEST, MOST);
        let count = ((large * count as f64) as usize).min(count.max(AMPLE));
        let even = resampled(&line, length, count);
        let middle = even.iter().fold(DVec2 { x: 0.0, y: 0.0 }, |sum, p| sum + *p) * (1.0 / count as f64);
        let at = |i: usize| even[i] - middle;
        let smoothed = |i: usize| if i == 0 || i + 1 == count { at(i) } else { (at(i - 1) + at(i) * 2.0 + at(i + 1)) * 0.25 };
        let points = (0..count).map(|i| smoothed(i) * (1.0 / size)).collect();
        Some(Drawn { points, step: length / size / (count - 1) as f64, middle, size, large })
    }

    /// Where the point `p` of the scaled line is on the page.
    pub fn on_page(&self, p: DVec2) -> Vec2 {
        (p * self.size + self.middle).rounded()
    }
}

/// The line that is pulled behind the pen on a string. It begins and ends where the pen does. No page
/// holds what is farther out than a sample can be.
fn pulled(points: &[Vec2], string: f64) -> Vec<DVec2> {
    let is_storable = |p: &&Vec2| p.is_finite() && p.x.abs().max(p.y.abs()) <= quantum::POS_LIMIT / quantum::POS;
    let mut points = points.iter().filter(is_storable).map(|p| DVec2::from(*p));
    let Some(first) = points.next() else { return Vec::new() };
    let (mut line, mut last, mut pen) = (vec![first], first, first);
    for p in points {
        pen = p;
        let away = last.distance(pen);
        if away > string {
            last = pen.lerp(last, string / away);
            line.push(last);
        }
    }
    line.push(pen);
    line
}

/// `count` points along `line`, evenly spaced on its `length`.
fn resampled(line: &[DVec2], length: f64, count: usize) -> Vec<DVec2> {
    let step = length / (count - 1) as f64;
    let mut out = Vec::with_capacity(count);
    let mut behind = 0.0;
    for side in line.windows(2) {
        let way = side[0].distance(side[1]);
        while out.len() < count && out.len() as f64 * step <= behind + way && way > 0.0 {
            out.push(side[0].lerp(side[1], (out.len() as f64 * step - behind) / way));
        }
        behind += way;
    }
    out.resize(count, line[line.len() - 1]);
    out
}
