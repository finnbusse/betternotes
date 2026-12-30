//! What the set square and the corners of shapes have in common: they catch where the hand
//! probably wants them.
//!
//! At a threshold the noise of a hand would switch a catch on and off. What has caught already
//! therefore lets go later than it catches (`Catch`). The engine remembers nothing between two
//! calls for that: the caller passes the raw position of the hand together with what it shows,
//! and what is shown on a target is being held by it.

use crate::geom::{vec2, Vec2};

/// One millimetre of the page in pt.
pub(crate) const MM: f64 = 72.0 / 25.4;

/// The multiple of `step`, counted from `origin`, that is nearest to `value`.
pub(crate) fn nearest(value: f64, origin: f64, step: f64) -> f64 {
    origin + ((value - origin) / step).round() * step
}

/// How far a hand reaches for the targets of one kind.
#[derive(Clone, Copy, Debug)]
pub(crate) struct Catch {
    /// Largest distance from which a target catches.
    pub reach: f64,
    /// How much further it still holds.
    pub hold: f64,
}

/// A place where something may catch.
#[derive(Clone, Copy, Debug)]
pub(crate) struct Target<T> {
    pub at: T,
    /// Distance from where the hand is.
    pub off: f64,
    /// True when this is where it rests now.
    pub held: bool,
}

impl Catch {
    /// The target that catches: the nearest one within reach. The one that holds already counts
    /// as [`Catch::hold`] nearer than it is, but never as more than half the distance `apart` of
    /// the two targets, or the other one could not be reached any more. `apart` is 0 when both
    /// are the same.
    pub fn pick<T: Copy>(&self, first: Target<T>, second: Option<Target<T>>, apart: f64) -> Option<T> {
        let hold = if apart > 0.0 { self.hold.min(0.5 * apart) } else { self.hold };
        let counted = |target: &Target<T>| if target.held { target.off - hold } else { target.off };
        let best = second.filter(|second| counted(second) < counted(&first)).unwrap_or(first);
        (counted(&best) <= self.reach).then_some(best.at)
    }
}

/// The last line of a grid may lie this far (pt) beyond its edge: both were rounded.
const EDGE: f64 = 0.05;

fn is_within(v: f64, from: f32, to: f32) -> bool {
    v >= f64::from(from) - EDGE && v <= f64::from(to) + EDGE
}

/// The printed grid of a page.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct PaperGrid {
    origin: Vec2,
    step: Vec2,
    /// Its lines are printed from here to there. Infinite where they go on.
    from: Vec2,
    to: Vec2,
}

impl PaperGrid {
    /// Decodes `[x0, y0, dx, dy]`: a point of the grid and the distances between its lines, 0 in
    /// a direction without lines.
    pub fn from_array([x0, y0, dx, dy]: [f32; 4]) -> PaperGrid {
        PaperGrid::from_slice(&[x0, y0, dx, dy])
    }

    /// The same, and where the lines are printed: `[x0, y0, dx, dy, left, top, right, bottom]`. Four numbers are a
    /// grid without an end.
    pub fn from_slice(numbers: &[f32]) -> PaperGrid {
        let at = |i: usize| numbers.get(i).copied().unwrap_or(0.0);
        // An edge that is no number is none.
        let edge = |i: usize, none: f32| numbers.get(i).copied().filter(|v| !v.is_nan()).unwrap_or(none);
        PaperGrid {
            origin: vec2(at(0), at(1)),
            step: vec2(at(2), at(3)),
            from: vec2(edge(4, f32::NEG_INFINITY), edge(5, f32::NEG_INFINITY)),
            to: vec2(edge(6, f32::INFINITY), edge(7, f32::INFINITY)),
        }
    }

    /// Whether the grid is printed at `x`, `y`: its edge is part of it.
    pub(crate) fn has(&self, x: f64, y: f64) -> bool {
        is_within(x, self.from.x, self.to.x) && is_within(y, self.from.y, self.to.y)
    }

    /// A point of the grid and the distances between its lines, as they came.
    pub(crate) fn origin_and_step(&self) -> (Vec2, Vec2) {
        (self.origin, self.step)
    }

    /// The vertical line nearest to `x`.
    pub(crate) fn near_x(&self, x: f64) -> Option<f64> {
        PaperGrid::line(x, self.origin.x, self.step.x).filter(|x| is_within(*x, self.from.x, self.to.x))
    }

    /// The horizontal line nearest to `y`.
    pub(crate) fn near_y(&self, y: f64) -> Option<f64> {
        PaperGrid::line(y, self.origin.y, self.step.y).filter(|y| is_within(*y, self.from.y, self.to.y))
    }

    fn line(value: f64, origin: f32, step: f32) -> Option<f64> {
        (origin.is_finite() && step.is_finite() && step > 0.0).then(|| nearest(value, f64::from(origin), f64::from(step)))
    }
}
