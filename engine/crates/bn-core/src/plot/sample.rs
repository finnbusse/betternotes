//! Follows the graph of a function through the area of its axes.
//!
//! The graph is looked at in pt, relative to the origin of the axes. Heights far outside the
//! area do not matter, so they are cut off a little beyond it. What remains is a bounded
//! function in which a pole is a jump from one side to the other, which leaves three questions:
//!
//! 1. **Where does it bend?** An even grid is refined, level by level, wherever the middle of an
//!    interval lies off the straight line between its ends. Refining the whole graph by one
//!    level before starting the next spreads the effort evenly should it have to be cut short.
//! 2. **Where is it defined?** The same refinement closes in on the end of every gap.
//! 3. **Is a steep piece a line or a jump?** Halving the interval again and again, a continuous
//!    function gets as flat as one likes, a jump keeps its height.
//!
//! Every graph has a fixed budget of evaluations. Only functions that oscillate faster than ink
//! can show use it up; they end as the dark band they are.

use super::expr::{Evaluator, Term};
use super::polyline::{clip, length, simplify, thin_columns};
use crate::geom::{dvec2, DVec2};

/// Distance of the first grid, in pt.
const GRID: f64 = 0.5;
/// Largest number of intervals of the first grid.
const MAX_INTERVALS: f64 = 4000.0;
/// Largest distance of the graph from the straight line between two samples before the sample
/// between them is added; afterwards it is about a quarter of this.
const FLATNESS: f64 = 0.02;
/// How far the points left out in the end may lie off the line.
const TOLERANCE: f64 = 0.01;
/// How far beyond the area heights are told apart.
const MARGIN: f64 = 1.0;
/// Steepest change between close samples that needs no second look.
const JUMP: f64 = 0.3;
/// Distances at which bends and gaps are no longer followed (2^-20 and 2^-34 pt).
const FINEST_BEND: f64 = 1.0 / (1u64 << 20) as f64;
const FINEST_GAP: f64 = 1.0 / (1u64 << 34) as f64;
/// Below this distance a graph that is only steep has become noticeably flatter: its rise is
/// less than `CONSTANT` of what it was, while that of a jump stays.
const NARROW: f64 = 1.0 / (1u64 << 24) as f64;
const CONSTANT: f64 = 0.97;
/// Half the width of a gap that is too small to be seen (`sin(x)/x` at 0).
const PINHOLE: f64 = 1.0 / 256.0;
/// Evaluations of one graph, and the part of them that is kept for tips and steep pieces.
pub(super) const BUDGET: usize = 30_000;
const RESERVE: usize = 6_000;
/// Evaluations that look for a graph between two samples outside the area.
const DIP_BUDGET: usize = 3_000;
/// Most points of a graph, and the first width of the columns it is thinned out in.
const MAX_POINTS: usize = 6_000;
const COLUMN: f64 = 1.0 / 32.0;
/// Most pieces of a graph.
const MAX_PIECES: usize = 1_000;
/// Pieces shorter than this are single points of a function without a neighbourhood.
const MIN_LENGTH: f64 = 0.05;

/// The part of the plane that is drawn, in pt relative to the origin of the axes, y down.
#[derive(Clone, Copy, Debug)]
pub(super) struct Window {
    pub left: f64,
    pub top: f64,
    pub right: f64,
    pub bottom: f64,
    /// Units of x per pt to the right, and pt per unit of y.
    pub x_per_pt: f64,
    pub pt_per_y: f64,
}

/// A sample of the graph.
#[derive(Clone, Copy, Debug)]
struct Knot {
    x: f64,
    /// Height, down; infinite at a pole, NaN where the function is not defined.
    y: f64,
    /// The interval that starts here still has to be looked at.
    open: bool,
}

impl Knot {
    fn defined(&self) -> bool {
        !self.y.is_nan()
    }
}

/// All samples from left to right.
fn merged(mut knots: Vec<Knot>, found: Vec<Knot>) -> Vec<Knot> {
    if !found.is_empty() {
        knots.extend(found);
        knots.sort_by(|a, b| a.x.total_cmp(&b.x));
        knots.dedup_by(|a, b| a.x == b.x);
    }
    knots
}

struct Sampler<'a> {
    function: Evaluator<'a>,
    window: Window,
    /// Values of x are multiples of this. It is far below anything visible, but makes the
    /// function meet round numbers exactly instead of missing them by a rounding error, where
    /// `(x²-4)/(x-2)` would be anything between 0 and 8.
    lattice: f64,
    evaluations: usize,
}

impl Sampler<'_> {
    fn exhausted(&self, reserve: usize) -> bool {
        self.evaluations + reserve >= BUDGET
    }

    fn height(&mut self, x: f64) -> f64 {
        self.evaluations += 1;
        let snapped = (x * self.window.x_per_pt / self.lattice).round() * self.lattice;
        -self.function.at(snapped) * self.window.pt_per_y
    }

    /// The sample at `x`. A single missing point inside the graph is filled in.
    fn knot(&mut self, x: f64) -> Knot {
        let mut y = self.height(x);
        if y.is_nan() {
            let before = self.height(x - PINHOLE);
            if before.is_finite() {
                let behind = self.height(x + PINHOLE);
                if (before - behind).abs() <= JUMP {
                    y = 0.5 * (before + behind);
                }
            }
        }
        Knot { x, y, open: true }
    }

    /// Height with everything far outside the area cut off.
    fn bounded(&self, y: f64) -> f64 {
        y.clamp(self.window.top - MARGIN, self.window.bottom + MARGIN)
    }

    fn bounded_point(&self, k: &Knot) -> DVec2 {
        dvec2(k.x, self.bounded(k.y))
    }

    /// -1 above the area, 1 below, 0 inside or undefined.
    fn side(&self, y: f64) -> i32 {
        i32::from(y > self.window.bottom) - i32::from(y < self.window.top)
    }

    /// Samples at even distances from the origin, and at both ends of the area.
    fn grid(&mut self) -> Vec<Knot> {
        let (left, right) = (self.window.left, self.window.right);
        let mut step = GRID;
        while (right - left) / step > MAX_INTERVALS {
            step *= 2.0;
        }
        let mut knots = vec![self.knot(left)];
        let mut i = (left / step).floor() + 1.0;
        while i * step < right {
            if i * step > left {
                knots.push(self.knot(i * step));
            }
            i += 1.0;
        }
        knots.push(self.knot(right));
        knots
    }

    /// Looks between samples outside the area for a graph that reaches into it, like a narrow
    /// parabola between two lines of the grid, and adds one sample inside where there is one.
    fn find_dips(&mut self, knots: Vec<Knot>) -> Vec<Knot> {
        let limit = self.evaluations + DIP_BUDGET;
        let mut found: Vec<Knot> = Vec::new();
        for w in knots.windows(3) {
            let side = self.side(w[1].y);
            if side == 0 || w.iter().any(|k| self.side(k.y) != side || !k.y.is_finite()) || self.evaluations >= limit {
                continue;
            }
            let border = if side < 0 { self.window.top } else { self.window.bottom };
            let [a, b, c] = [&w[0], &w[1], &w[2]].map(|k| (k.y - border).abs());
            // Between equally spaced samples no corner is deeper than the slopes beside it.
            if b <= a && b < c && b <= a.max(c) - b {
                let deepest = self.extremum(w[0].x, w[2].x, -f64::from(side), FINEST_BEND, |s, k| s.side(k.y) != side);
                found.extend(deepest.filter(|k| self.side(k.y) != side));
            }
        }
        merged(knots, found)
    }

    /// Adds the tips of needles: extremes between samples that are close to each other, but
    /// not in height.
    fn find_tips(&mut self, knots: Vec<Knot>) -> Vec<Knot> {
        let mut found: Vec<Knot> = Vec::new();
        for w in knots.windows(3) {
            let [a, b, c] = [&w[0], &w[1], &w[2]].map(|k| self.bounded(k.y));
            let (before, behind) = (b - a, b - c);
            let extreme = before * behind >= 0.0 && before != behind;
            if extreme && before.abs().max(behind.abs()) > 2.0 * FLATNESS && self.side(w[1].y) == 0 && !self.exhausted(RESERVE) {
                let sign = (before + behind).signum();
                let tip = self.extremum(w[0].x, w[2].x, sign, FINEST_GAP, |_, _| false);
                let Some(mut tip) = tip.filter(|k| sign * (k.y - w[1].y) > 0.5 * FLATNESS) else {
                    continue;
                };
                // The tip of `ln|x|` is infinitely far away.
                if [-1.0, 1.0].iter().all(|side| self.divergence(tip.x, *side) == Some(sign)) {
                    tip.y = sign * f64::INFINITY;
                }
                found.push(tip);
            }
        }
        merged(knots, found)
    }

    /// Golden section search in `from..to` for the lowest point (`sign` 1) or the highest one
    /// (`sign` -1), up to `finest` or until a sample is `enough`.
    fn extremum(&mut self, mut from: f64, mut to: f64, sign: f64, finest: f64, enough: impl Fn(&Self, &Knot) -> bool) -> Option<Knot> {
        const GOLDEN: f64 = 0.618_033_988_749_894_9;
        let mut left = self.knot(to - GOLDEN * (to - from));
        let mut right = self.knot(from + GOLDEN * (to - from));
        // Very far from the origin there may be no number between the two.
        while to - from > finest && !self.exhausted(4) {
            if let Some(k) = [left, right].into_iter().find(|k| k.defined() && enough(self, k)) {
                return Some(k);
            }
            if sign * left.y >= sign * right.y {
                to = right.x;
                right = left;
                left = self.knot(to - GOLDEN * (to - from));
            } else {
                from = left.x;
                left = right;
                right = self.knot(from + GOLDEN * (to - from));
            }
        }
        Some(left).filter(Knot::defined)
    }

    /// Adds samples until the graph is straight between any two of them.
    fn refine(&mut self, mut knots: Vec<Knot>) -> Vec<Knot> {
        let mut finer = Vec::with_capacity(2 * knots.len());
        if let Some(last) = knots.last_mut() {
            last.open = false; // no interval starts here
        }
        while knots.iter().any(|k| k.open) && !self.exhausted(RESERVE) {
            for i in 0..knots.len() {
                let mut a = knots[i];
                let split = match knots.get(i + 1) {
                    Some(b) if a.open => self.split(&mut a, b),
                    _ => None,
                };
                finer.push(a);
                finer.extend(split);
            }
            std::mem::swap(&mut knots, &mut finer);
            finer.clear();
        }
        knots
    }

    /// The sample between `a` and `b`, if there is still a reason to take it.
    fn split(&mut self, a: &mut Knot, b: &Knot) -> Option<Knot> {
        let at_edge = a.defined() != b.defined();
        let finest = if at_edge { FINEST_GAP } else { FINEST_BEND };
        a.open = false;
        if b.x - a.x <= finest {
            return None;
        }
        if self.exhausted(RESERVE) {
            return None;
        }
        let mut middle = self.knot(0.5 * (a.x + b.x));
        if a.defined() && middle.defined() && b.defined() {
            let bend = self.bounded_point(&middle).distance_to_segment(self.bounded_point(a), self.bounded_point(b));
            a.open = bend > FLATNESS;
            middle.open = a.open;
        } else {
            a.open = a.defined() || middle.defined();
            middle.open = middle.defined() || b.defined();
        }
        Some(middle)
    }

    /// Where the function jumps between the samples `a` and `b`: the last sample before and the
    /// first one behind. `None` when the graph only is steep there.
    fn jump(&mut self, a: Knot, b: Knot) -> Option<(Knot, Knot)> {
        let rise = |s: &Self, a: &Knot, b: &Knot| (s.bounded(b.y) - s.bounded(a.y)).abs();
        if rise(self, &a, &b) <= JUMP {
            return None;
        }
        // The refinement leaves steep pieces narrow, unless the budget ran out, but not as
        // narrow as next to a gap. Otherwise only a graph that comes back on the other side is
        // taken for a pole.
        let is_pole = self.side(a.y) * self.side(b.y) < 0;
        if b.x - a.x > 4.0 * FLATNESS || b.x - a.x < NARROW {
            return is_pole.then_some((a, b));
        }
        let (mut from, mut to) = (a, b);
        let mut rise_when_narrow = f64::INFINITY;
        while to.x - from.x > FINEST_GAP {
            if self.exhausted(0) {
                return is_pole.then_some((from, to));
            }
            let x = 0.5 * (from.x + to.x);
            let middle = Knot { x, y: self.height(x), open: false };
            if !middle.defined() {
                return Some((from, to));
            }
            if rise(self, &from, &middle) >= rise(self, &middle, &to) {
                to = middle;
            } else {
                from = middle;
            }
            if rise(self, &from, &to) <= JUMP {
                return None;
            }
            if to.x - from.x >= NARROW {
                rise_when_narrow = rise(self, &from, &to);
            }
        }
        // Very steep, like the beginning of a tenth root, but getting flatter.
        if rise(self, &from, &to) < CONSTANT * rise_when_narrow {
            return None;
        }
        // At the zero of a logarithm the jump is the rest of the way to infinity.
        let reaches = |s: &mut Self, pole: Knot, side: f64| pole.y.is_infinite() && s.divergence(pole.x, side) == Some(pole.y.signum());
        if reaches(self, from, 1.0) || reaches(self, to, -1.0) {
            return None;
        }
        Some((from, to))
    }

    /// The direction (1 down, -1 up) in which the graph leaves for infinity as it approaches
    /// `x` from the given side (1 right, -1 left), if it does so as slowly as a logarithm: by
    /// the same amount with every halving of the distance. Faster ones leave the area anyway.
    fn divergence(&mut self, x: f64, side: f64) -> Option<f64> {
        // Distances of 2^-6 to 2^-26 pt; so many that no oscillation passes by chance.
        const STEPS: [u32; 5] = [6, 11, 16, 21, 26];
        if self.exhausted(STEPS.len()) {
            return None;
        }
        let heights = STEPS.map(|bits| self.height(x + side / f64::from(1u32 << bits)));
        let mut rises = heights.windows(2).map(|w| w[1] - w[0]);
        let first = rises.next().filter(|rise| rise.abs() > FLATNESS)?;
        rises.try_fold(first, |before, rise| (CONSTANT..2.0).contains(&(rise / before)).then_some(rise)).map(f64::signum)
    }

    /// The connected pieces of the graph, still reaching a little beyond the area.
    fn connect(&mut self, knots: &[Knot]) -> Vec<Vec<DVec2>> {
        let mut pieces = Vec::new();
        let mut piece: Vec<DVec2> = Vec::new();
        let mut before: Option<Knot> = None;
        for &k in knots {
            match before.filter(|b| b.defined()) {
                Some(b) if k.defined() => {
                    if let Some((last, first)) = self.jump(b, k) {
                        piece.push(self.bounded_point(&last));
                        pieces.push(std::mem::replace(&mut piece, vec![self.bounded_point(&first)]));
                    }
                }
                Some(b) => {
                    if let Some(direction) = self.divergence(b.x, -1.0) {
                        piece.push(dvec2(b.x, self.bounded(direction * f64::INFINITY)));
                    }
                    pieces.push(std::mem::take(&mut piece));
                }
                None => {
                    if let (true, Some(_), Some(direction)) = (k.defined(), before, self.divergence(k.x, 1.0)) {
                        piece.push(dvec2(k.x, self.bounded(direction * f64::INFINITY)));
                    }
                }
            }
            if k.defined() {
                piece.push(self.bounded_point(&k));
            }
            before = Some(k);
        }
        pieces.push(piece);
        pieces
    }
}

/// The lines that draw the graph of `term` inside the window, exact to 0.05 pt.
pub(super) fn trace(term: &Term, window: &Window) -> Vec<Vec<DVec2>> {
    trace_counting(term, window).0
}

/// [`trace`], together with the number of evaluations it took.
fn trace_counting(term: &Term, window: &Window) -> (Vec<Vec<DVec2>>, usize) {
    let reach = window.left.abs().max(window.right.abs()) * window.x_per_pt;
    if !(window.right > window.left && window.bottom > window.top && reach.is_normal() && window.pt_per_y.is_finite()) {
        return (Vec::new(), 0);
    }
    let lattice = 2f64.powi(reach.log2().ceil() as i32 - 42);
    let mut sampler = Sampler { function: term.evaluator(), window: *window, lattice, evaluations: 0 };
    let grid = sampler.grid();
    let grid = sampler.find_dips(grid);
    let knots = sampler.refine(grid);
    let knots = sampler.find_tips(knots);
    let mut pieces = Vec::new();
    for piece in sampler.connect(&knots) {
        clip(&piece, window.top, window.bottom, &mut pieces);
    }
    pieces.retain(|piece| length(piece) >= MIN_LENGTH);
    pieces.truncate(MAX_PIECES);
    (thinned_out(&pieces, window.right - window.left), sampler.evaluations)
}

/// The pieces without the points they do not need, and with no more than about [`MAX_POINTS`].
fn thinned_out(pieces: &[Vec<DVec2>], width: f64) -> Vec<Vec<DVec2>> {
    let count = |lines: &[Vec<DVec2>]| lines.iter().map(Vec::len).sum::<usize>();
    let mut lines: Vec<Vec<DVec2>> = pieces.iter().map(|piece| simplify(piece, TOLERANCE)).collect();
    // Columns as wide as the window leave four points of each piece.
    let mut column = COLUMN;
    while count(&lines) > MAX_POINTS && column < width {
        lines = pieces.iter().map(|piece| simplify(&thin_columns(piece, column), TOLERANCE)).collect();
        column *= 2.0;
    }
    lines
}

#[cfg(test)]
mod tests {
    use super::*;

    /// 12 x 8 cm with the origin in the middle, one unit per centimetre in both directions.
    const CM: f64 = 28.34;
    const SHEET: Window = Window { left: -6.0 * CM, top: -4.0 * CM, right: 6.0 * CM, bottom: 4.0 * CM, x_per_pt: 1.0 / CM, pt_per_y: CM };

    /// The sheet with `x` and `y` units per centimetre.
    fn sheet(x: f64, y: f64) -> Window {
        Window { x_per_pt: x / CM, pt_per_y: CM / y, ..SHEET }
    }

    fn lines(term: &str, window: &Window) -> Vec<Vec<DVec2>> {
        let term = Term::parse(term).unwrap_or_else(|e| panic!("{term}: {e:?}"));
        let (lines, evaluations) = trace_counting(&term, window);
        assert!(evaluations <= BUDGET, "{evaluations} evaluations");
        for p in lines.iter().flatten() {
            assert!(p.x >= window.left && p.x <= window.right && p.y >= window.top - 1e-9 && p.y <= window.bottom + 1e-9, "{p:?}");
        }
        lines
    }

    const EXACT: f64 = 0.05;

    /// Everything of the graph that a sampling 100 times as dense finds must be drawn.
    #[track_caller]
    fn assert_complete(text: &str, window: &Window, lines: &[Vec<DVec2>]) {
        let term = Term::parse(text).expect(text);
        let mut f = term.evaluator();
        let n = 60_000;
        let mut worst: f64 = 0.0;
        for i in 0..n {
            // Between the round numbers, where rounding errors can be anything.
            let x = window.left + (window.right - window.left) * (f64::from(i) + 0.371) / f64::from(n);
            let p = dvec2(x, -f.at(x * window.x_per_pt) * window.pt_per_y);
            if !(p.y >= window.top && p.y <= window.bottom) {
                continue;
            }
            let near = |from: DVec2, to: DVec2| from.x <= x + EXACT && to.x >= x - EXACT;
            let segments = lines.iter().filter(|l| near(l[0], l[l.len() - 1])).flat_map(|l| l.windows(2)).filter(|w| near(w[0], w[1]));
            let distance = segments.map(|w| p.distance_to_segment(w[0], w[1])).fold(f64::INFINITY, f64::min);
            assert!(distance <= EXACT, "{text}: {p:?} (x = {}) is {distance} pt from the drawn graph", x * window.x_per_pt);
            worst = worst.max(distance);
        }
        println!("{text}: {} points, at most {worst:.4} pt off", lines.iter().map(Vec::len).sum::<usize>());
    }

    /// Everything that is drawn must be part of the graph, which is sampled at `2 * n` places
    /// around every point.
    #[track_caller]
    fn assert_true(text: &str, window: &Window, lines: &[Vec<DVec2>], n: i32) {
        let term = Term::parse(text).expect(text);
        let mut f = term.evaluator();
        let mut height = |x: f64| -f.at(x * window.x_per_pt) * window.pt_per_y;
        // The heights within reach of x, including the ends of gaps.
        let mut heights = |x: f64| -> (f64, f64) {
            let mut range = (f64::INFINITY, f64::NEG_INFINITY);
            let mut before = f64::NAN;
            for k in -n..=n {
                let y = height(x + EXACT * f64::from(k) / f64::from(n));
                if k > -n && y.is_nan() != before.is_nan() {
                    let ends = [k - 1, k].map(|k| x + EXACT * f64::from(k) / f64::from(n));
                    let (mut defined, mut gap) = if y.is_nan() { (ends[0], ends[1]) } else { (ends[1], ends[0]) };
                    for _ in 0..50 {
                        let middle = 0.5 * (defined + gap);
                        *(if height(middle).is_nan() { &mut gap } else { &mut defined }) = middle;
                    }
                    let end = height(defined);
                    range = (range.0.min(end), range.1.max(end));
                }
                range = (range.0.min(y), range.1.max(y));
                before = y;
            }
            range
        };
        for w in lines.iter().flat_map(|l| l.windows(2)) {
            let steps = (w[0].distance(w[1]) / 0.25).ceil();
            for i in 0..=steps as usize {
                let t = i as f64 / steps;
                let p = dvec2(w[0].x + (w[1].x - w[0].x) * t, w[0].y + (w[1].y - w[0].y) * t);
                let (low, high) = heights(p.x);
                assert!(p.y >= low - EXACT && p.y <= high + EXACT, "{text}: {p:?} is drawn, the graph is at {low}..{high}");
            }
        }
    }

    /// Checks the drawn lines against the function in both directions, and how many there are.
    #[track_caller]
    fn assert_exact(text: &str, window: &Window, pieces: usize) -> Vec<Vec<DVec2>> {
        let lines = lines(text, window);
        assert_complete(text, window, &lines);
        assert_true(text, window, &lines, 30);
        assert_eq!(lines.len(), pieces, "{text}: pieces");
        lines
    }

    #[test]
    fn graphs_of_a_maths_book_are_exact() {
        for (term, pieces) in [
            ("2x^2-3x+1", 1),
            ("0,5(x-2)(x+3)", 1),
            ("0,1x^3-x", 1),
            ("3,5x", 1),
            ("-1,5", 1),
            ("sin(x)", 1),
            ("3sin(2x)+2cos(5x)", 5),
            ("e^x", 1),
            ("e^(-x²)", 1),
            ("4e^(-x²)", 1),
            ("wurzel(x)", 1),
            ("√(9-x²)", 1),
            ("-√(9-x²)", 1),
            ("ln(x)", 1),
            ("ln(x+2,5)", 1),
            ("ln|x|", 2),
            ("∛x", 1),
            ("|x|", 1),
            ("|x-1,2345|-1", 1),
            ("||x|-2|", 1),
            ("|sin(3x)|", 1),
            ("tanh(5x)", 1),
            ("arctan(x)", 1),
            ("arccos(x)", 1),
            ("x^x", 1),
        ] {
            assert_exact(term, &SHEET, pieces);
        }
    }

    #[test]
    fn graphs_break_at_poles_and_gaps() {
        let hyperbola = assert_exact("1/(x-2)", &SHEET, 2);
        // The branches leave the area exactly at its border.
        assert!((hyperbola[0].last().expect("point").y - SHEET.bottom).abs() < 1e-6);
        assert!((hyperbola[1][0].y - SHEET.top).abs() < 1e-6);
        assert!((hyperbola[1][0].x / CM - 2.25).abs() < 1e-3);
        for (term, pieces) in [
            ("1/x", 2),
            ("1/x²", 2),
            ("-1/|x-1|", 2),
            ("1/(x²-1)", 3),
            ("x/(x²-4)", 3),
            ("0,001/(x-1,003)", 2),
            ("tan(x)", 5),
            ("1/sin(x)", 4),
            ("x/|x|", 2),
            ("(x²-1)/|x-1|", 2),
            ("arctan(1/x)", 2),
            ("1/(1+2^(1/x))", 2),
            ("√(x²-4)", 2),
            ("√(sin(3x))", 6),
            ("ln(sin(x))", 2),
            ("x^(-0,5)", 1),
        ] {
            assert_exact(term, &SHEET, pieces);
        }
    }

    #[test]
    fn a_missing_point_leaves_no_gap() {
        for term in ["sin(x)/x", "(x²-4)/(x-2)", "(x²-0,09)/(x-0,3)", "(1-cos(x))/x²", "(e^x-1)/x", "x ln|x|", "(x³-x)/x"] {
            assert_exact(term, &SHEET, 1);
        }
    }

    #[test]
    fn steep_and_narrow_graphs_are_found() {
        for (term, pieces) in [
            ("20x", 1),
            ("1000000000x", 1),
            ("e^(20x)", 1),
            ("e^(200(x-1,01))-3", 1),
            ("1000(x-0,7)²", 1),
            ("1000000(x-0,7123)²-2", 1),
            ("5-1000000(x-0,7123)²", 2),
            ("|100000(x-0,7123)|", 1),
            ("arctan(100000(x-1,1))", 1),
            ("1,001^(1000x)", 1),
            ("3e^(-1000(x-0,8)²)", 1),
        ] {
            let lines = lines(term, &SHEET);
            assert_complete(term, &SHEET, &lines);
            assert_true(term, &SHEET, &lines, 5_000);
            assert_eq!(lines.len(), pieces, "{term}");
        }
        for term in ["|1000(x-0,7123)|", "100√|x-0,7123|"] {
            let lines = lines(term, &SHEET);
            assert_complete(term, &SHEET, &lines);
            assert!(lines[0].iter().any(|p| p.y.abs() < 0.05), "{term} goes down to the axis");
        }
    }

    #[test]
    fn corners_are_sharp_and_curves_need_few_points() {
        let vee = lines("|x|", &SHEET);
        assert_eq!(vee[0], [dvec2(-4.0 * CM, SHEET.top), dvec2(0.0, 0.0), dvec2(4.0 * CM, SHEET.top)]);
        let shifted = lines("|x-1,2345|-1", &SHEET);
        let corner = dvec2(1.2345 * CM, CM);
        assert!(shifted[0].iter().any(|p| p.distance(corner) < 0.03));
        assert!(shifted[0].len() <= 5, "{}", shifted[0].len());
        assert_eq!(lines("0,5x+1", &SHEET)[0].len(), 2);
        for term in ["x²", "sin(x)", "e^x"] {
            let line = &lines(term, &SHEET)[0];
            assert!(line.len() > 20 && line.len() < 200, "{term}: {} points", line.len());
            let turn = |w: &[DVec2]| {
                let angle = |a: DVec2, b: DVec2| (b.y - a.y).atan2(b.x - a.x);
                (angle(w[1], w[2]) - angle(w[0], w[1])).abs().to_degrees()
            };
            let sharpest = line.windows(3).map(turn).fold(0.0, f64::max);
            assert!(sharpest < 12.0, "{term} turns by {sharpest} degrees at one point");
        }
    }

    #[test]
    fn other_scales_are_as_exact() {
        assert_exact("x²", &sheet(10.0, 100.0), 1);
        assert_exact("sin(x)", &sheet(std::f64::consts::PI, 1.0), 1);
        assert_exact("tan(x)", &sheet(std::f64::consts::FRAC_PI_2, 1.0), 7);
        assert_exact("1/x", &sheet(0.001, 1000.0), 2);
        // Logarithms reach the border although no sample is that close to the pole.
        for (term, pieces, border) in [("ln(x-2)", 1, SHEET.bottom), ("ln(x)", 1, SHEET.bottom), ("-ln|x-1|", 2, SHEET.top), ("lg(3-x)", 1, SHEET.bottom)] {
            let lines = lines(term, &sheet(1.0, 10.0));
            assert_complete(term, &sheet(1.0, 10.0), &lines);
            assert_eq!(lines.len(), pieces, "{term}");
            for line in &lines {
                assert!(line.iter().any(|p| p.y == border), "{term} ends in the air: {:?} {:?}", line[0], line[line.len() - 1]);
            }
        }
        // These leave 0 faster than any straight line, but they do not jump there.
        for (term, pieces) in [("x^0,1", 1), ("1/ln(x)", 2)] {
            let lines = lines(term, &SHEET);
            assert_complete(term, &SHEET, &lines);
            assert_eq!((lines.len(), lines[0][0]), (pieces, dvec2(0.0, 0.0)));
        }
        // The first quadrant, and a board several metres wide.
        assert_exact("1/x", &Window { left: 0.0, bottom: 0.0, ..SHEET }, 1);
        assert_exact("100sin(x/20)", &Window { left: -9_000.0, right: 9_000.0, top: -4_000.0, bottom: 4_000.0, ..SHEET }, 1);
    }

    /// Faster than ink can show: a dark band between the right heights, within the budget.
    #[test]
    fn wild_functions_end() {
        for term in ["sin(1/x)", "sin(1000x)", "sin(1000000x)", "tan(1000x)", "sin(e^(x²))", "x^x sin(x^x)", "√(sin(1000x))", "1/sin(1/x)", "ln(sin(300x))"] {
            let lines = lines(term, &SHEET);
            let points: usize = lines.iter().map(Vec::len).sum();
            println!("{term}: {} pieces, {points} points", lines.len());
            assert!(points <= MAX_POINTS.max(4 * lines.len()) && lines.len() <= MAX_PIECES, "{term}: {points} points");
            assert!(points > 100, "{term} is drawn");
        }
        let wave = lines("2sin(1/x)", &SHEET);
        let (low, high) = wave.iter().flatten().fold((0.0f64, 0.0f64), |(low, high), p| (low.min(p.y), high.max(p.y)));
        assert!((low + 2.0 * CM).abs() < 0.05 && (high - 2.0 * CM).abs() < 0.05, "{low} {high}");
    }

    #[test]
    fn any_window_ends() {
        let terms = ["x", "tan(x)", "sin(1/x)", "|x|", "ln|x|", "1/x", "x^x", "√x", "10^300x"];
        for reach in [1e-300, 1e-12, 1.0, 1e12, 1e300] {
            for left in [-1e6, -5e3, 0.0, 999_900.0, 1e6 - 1.0] {
                for width in [1e-9, 1.0, 100.0, 1e4] {
                    let window = Window { left, right: left + width, top: -200.0, bottom: 100.0, x_per_pt: reach / width, pt_per_y: 10.0 / reach };
                    terms.iter().for_each(|term| drop(lines(term, &window)));
                }
            }
        }
    }

    #[test]
    fn nothing_is_drawn_where_nothing_is() {
        for term in ["ln(-1-x²)", "√(-x²)", "1/0", "0/0", "100", "x^x^x/0", "ln(0)", "ln(-|x|)"] {
            assert!(lines(term, &SHEET).is_empty(), "{term}");
        }
        let term = Term::parse("x").expect("term");
        for broken in [f64::NAN, f64::INFINITY, 0.0] {
            for window in [
                Window { left: broken, right: 0.0, ..SHEET },
                Window { top: broken, bottom: 0.0, ..SHEET },
                Window { x_per_pt: broken, ..SHEET },
                Window { pt_per_y: broken, bottom: SHEET.top, ..SHEET },
            ] {
                assert!(trace(&term, &window).is_empty(), "{window:?}");
            }
        }
    }
}
