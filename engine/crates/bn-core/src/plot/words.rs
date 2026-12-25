//! The two numbers that are said about a point of a curve (`NativeEngine.plotPlaces`,
//! `plotRunning`): never a 0 that is none, never an x without a value, and nothing rounded that
//! does not say so.

use super::expr::Term;
use super::special::{Exact, Place, Places};

/// More decimals than these are never shown, and an exact number is never cut below these.
const MOST: i32 = 4;
const EXACT: i32 = 3;
/// Half of the last digit that can be shown.
const LAST_DIGIT: f64 = 0.5e-4;
/// How far the point that is seen may be from the numbers that are said, in dp, ...
const NEAR_DP: f64 = 1.0;
/// ... unless it is so far away that nobody sees it.
const FAR_DP: f64 = 2_000.0;

/// A number as it is written.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Written {
    /// Rounded to what is shown.
    pub value: f64,
    /// How many decimals are shown.
    pub decimals: i32,
    /// When not 0 it is written as so many twelfths of π instead.
    pub twelfths: i32,
    /// It is rounded and has to say so: "≈" stands in front.
    pub about: bool,
}

impl Written {
    fn exact(value: f64, decimals: i32) -> Written {
        Written { value, decimals, twelfths: 0, about: false }
    }

    /// `v` with `decimals`, and with more if it would read as 0 although it is not.
    fn rounded(v: f64, decimals: i32, about: bool) -> Written {
        let reads_as_zero = |k: i32| v != 0.0 && rounded(v, k) == 0.0;
        let decimals = (decimals..MOST).find(|k| !reads_as_zero(*k)).unwrap_or(decimals.max(MOST));
        Written { value: rounded(v, decimals), decimals, twelfths: 0, about: about || reads_as_zero(decimals) }
    }

    /// The four numbers of `NativeEngine.plotRunning`.
    pub fn to_array(self) -> [f64; 4] {
        [self.value, f64::from(self.decimals), f64::from(self.twelfths), f64::from(u8::from(self.about))]
    }
}

fn rounded(v: f64, decimals: i32) -> f64 {
    let ten = 10f64.powi(decimals);
    let parts = (v * ten).round();
    // A number so large has no decimals.
    if parts.is_finite() {
        parts / ten + 0.0
    } else {
        v
    }
}

/// The numbers of a place that has been caught. `dx` and `dy` are the decimals of rounded ones, `pi`
/// says that x may be written with π.
pub fn at_place(place: &Place, dx: i32, dy: i32, pi: bool) -> [Written; 2] {
    let one = |v: f64, exact: Option<Exact>, decimals: i32, pi: bool| match exact {
        Some(Exact::Decimals(n)) if n <= decimals.max(EXACT) => Written::exact(v, n),
        Some(Exact::Decimals(_)) if rounded(v, decimals) == 0.0 => Written::rounded(v, decimals, false),
        Some(Exact::Pi(twelfths)) if pi => Written { twelfths, ..Written::exact(v, 0) },
        _ => Written::rounded(v, decimals, true),
    };
    [one(place.x, place.exact_x, dx, pi), one(place.y, place.exact_y, dy, false)]
}

/// The numbers of the point at `x` between two places. y belongs to the x that is shown, so both
/// together are right: x gets more decimals until the function has a value there and the point is
/// where it is seen; `dp_per_y` is how tall one unit of y is on the screen. `None` when four decimals
/// are not enough: the last pair stays.
pub fn running(term: &Term, x: f64, dx: i32, dy: i32, dp_per_y: f64) -> Option<[Written; 2]> {
    if !x.is_finite() {
        return None;
    }
    let mut room = Vec::with_capacity(term.operations());
    let there = term.near(x, 0.0, &mut room);
    (dx.clamp(0, MOST)..=MOST).find_map(|decimals| {
        let shown = rounded(x, decimals);
        let y = term.near(shown, 0.0, &mut room);
        if !y.is_known() {
            return None;
        }
        let is_seen = y.v.abs() * dp_per_y < FAR_DP;
        let is_beside = there.is_known() && (y.v - there.v).abs() * dp_per_y > NEAR_DP;
        if decimals < MOST && is_seen && is_beside {
            return None;
        }
        // 0 is said only where it is 0 as far as anybody can tell, and that has to be far.
        if y.may_be_zero() && y.e > LAST_DIGIT {
            return None;
        }
        let y = if y.may_be_zero() { 0.0 } else { y.v };
        Some([Written::exact(shown, decimals), Written::rounded(y, dy.clamp(0, MOST), false)])
    })
}

/// The layout of `NativeEngine.plotPlaces`: the numbers of places, holes and dense stretches, then
/// each of them.
pub fn to_array(found: &Places, dx: i32, dy: i32, pi: bool) -> Vec<f64> {
    let (dx, dy) = (dx.clamp(0, MOST), dy.clamp(0, MOST));
    let mut out = vec![found.places.len() as f64, found.holes.len() as f64, found.dense.len() as f64];
    for place in &found.places {
        out.extend([place.x, place.y, f64::from(place.kinds)]);
        out.extend(at_place(place, dx, dy, pi).into_iter().flat_map(Written::to_array));
    }
    out.extend(found.holes.iter().chain(&found.dense).flat_map(|(a, b)| [*a, *b]));
    out
}
