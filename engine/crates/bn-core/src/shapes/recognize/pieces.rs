//! The best division of a line into straight pieces and arcs.

use std::f64::consts::PI;
use std::ops::Range;

use super::fit::{Fit, Sums};
use super::hand::HAND;
use crate::geom::DVec2;

/// A line is divided only at every so many points, ...
const STRIDE: [usize; 2] = [2, 3];
/// ... at the larger number when it has more of them than this.
const LONG: usize = 150;
/// The way around an arc is nowhere more off its radius times its angle than this share.
const ROUND_WAY: f64 = 0.2;
/// The largest angle of an arc (radians): what goes around farther is an ellipse.
const LARGEST: f64 = 1.85 * PI;
/// Next to a straight line that costs less than this an arc is not looked at.
const NEARLY: f32 = 0.3;
/// No piece is off as far as this.
const HOPELESS: f64 = 50.0;

/// One piece of a division: the points from number `from` to number `to`. In a closed line `to` may be
/// beyond its last point.
#[derive(Clone, Copy, Debug)]
pub(super) struct Stretch {
    pub from: usize,
    pub to: usize,
    pub fit: Fit,
}

impl Stretch {
    pub fn is_arc(&self) -> bool {
        matches!(self.fit, Fit::Circle { .. })
    }
}

/// What a stretch costs as a straight piece and as an arc: how far it is off, in units of what a hand
/// usually is, squared and added up; and the price of the arc over that of a number.
#[derive(Clone, Copy)]
struct Costs {
    line: f32,
    arc: f32,
    bend: f32,
    /// How many times on the arc a hand is off in another direction.
    parts: f32,
}

/// A stretch that is not there.
const NONE: Costs = Costs { line: f32::INFINITY, arc: f32::INFINITY, bend: 0.0, parts: 1.0 };

/// Sums over directions: their number, the direction, its square, and with its place in the line.
type Turned = [f64; 4];

/// A line, open or closed, with everything that is known of each of its stretches.
pub(super) struct Pieces<'a> {
    points: &'a [DVec2],
    pub step: f64,
    pub closed: bool,
    /// Square of what a hand is off at least, however short the piece.
    pub floor: f64,
    /// What it costs that the pen slips, times the way of the slip and how far it goes.
    slip: f64,
    /// A line is divided only at every so many points.
    stride: usize,
    /// Places at which it can be divided; those of a closed line count for one more turn.
    places: usize,
    /// Over the points before each one, for a closed line twice around.
    sums: Vec<Sums>,
    turned: Vec<Turned>,
    /// By the place where the stretch begins and by its length.
    costs: Vec<Costs>,
}

impl<'a> Pieces<'a> {
    /// All stretches of the open line through `points`.
    pub fn new(points: &'a [DVec2], step: f64, floor: f64, slip: f64) -> Pieces<'a> {
        let stride = STRIDE[usize::from(points.len() > LONG)];
        let mut pieces = Pieces::with(points, step, false, (floor, slip), stride, (points.len() - 1).div_ceil(stride) + 1);
        for from in 0..pieces.places - 1 {
            for len in 1..=pieces.places {
                pieces.costs.push(if from + len < pieces.places { pieces.cost(pieces.at(from), pieces.at(from + len)) } else { NONE });
            }
        }
        pieces
    }

    /// The closed line through some of the points of this open one, from about number `of.start` on.
    pub fn closed(&self, of: Range<usize>) -> Pieces<'a> {
        let first = of.start / self.stride;
        let points = &self.points[first * self.stride..of.end];
        let mut pieces = Pieces::with(points, self.step, true, (self.floor, self.slip), self.stride, points.len().div_ceil(self.stride));
        for from in 0..pieces.places {
            for len in 1..=pieces.places {
                let (a, b) = (pieces.at(from), pieces.at(from + len));
                pieces.costs.push(if b < points.len() { *self.costs(first + from, len) } else { pieces.cost(a, b) });
            }
        }
        pieces
    }

    /// Without the costs.
    fn with(points: &'a [DVec2], step: f64, closed: bool, (floor, slip): (f64, f64), stride: usize, places: usize) -> Pieces<'a> {
        let count = points.len();
        let all = if closed { 2 * count } else { count };
        let (mut sums, mut turned) = (vec![Sums::default()], vec![[0.0; 4]]);
        let mut direction = 0.0f64;
        for i in 0..all {
            let (p, next) = (points[i % count], points[(i + 1) % count]);
            sums.push(sums[i].with(p));
            let [n, sum, squares, placed] = turned[i];
            let way = next - p;
            // Where a closed line begins and ends its direction says nothing.
            turned.push(if i % count + 1 == count || way.dot(way) < 1e-12 {
                turned[i]
            } else {
                let angle = way.y.atan2(way.x);
                direction = angle + ((direction - angle) / (2.0 * PI)).round() * 2.0 * PI;
                [n + 1.0, sum + direction, squares + direction * direction, placed + direction * i as f64]
            });
        }
        Pieces { points, step, closed, floor, slip, stride, places, sums, turned, costs: Vec::with_capacity(places * places) }
    }

    pub fn count(&self) -> usize {
        self.points.len()
    }

    /// The point number `i`; those of a closed line go on around.
    pub fn point(&self, i: usize) -> DVec2 {
        self.points[i % self.points.len()]
    }

    /// The number of the point at a place.
    fn at(&self, place: usize) -> usize {
        if self.closed { place / self.places * self.points.len() + place % self.places * self.stride } else { (place * self.stride).min(self.points.len() - 1) }
    }

    fn costs(&self, from: usize, len: usize) -> &Costs {
        &self.costs[from % self.places * self.places + len - 1]
    }

    /// The points of a stretch without those at its ends, where a hand rounds the corners.
    fn own(&self, from: usize, to: usize) -> Range<usize> {
        let trim = (HAND.trim * (to - from) as f64).min(HAND.trim_most / self.step).round() as usize;
        from + trim..to + 1 - trim
    }

    fn cost(&self, from: usize, to: usize) -> Costs {
        let mut costs = NONE;
        let mut way = (to - from) as f64 * self.step;
        let mut floor = self.floor;
        if self.closed && from < self.count() && to >= self.count() {
            // Where a closed line begins and ends the hand has not met itself.
            way += self.points[self.count() - 1].distance(self.points[0]) - self.step;
            floor += (HAND.seam_side * HAND.seam).powi(2);
        }
        let own = self.own(from, to);
        // The directions within: the sum of their squares about the mean, and what is left of it for an arc,
        // that turns by the same angle at every step.
        let ([n1, s1, q1, p1], [n0, s0, q0, p0]) = (self.turned[own.end - 1], self.turned[own.start]);
        let (n, sum, squares, placed) = (n1 - n0, s1 - s0, q1 - q0, p1 - p0);
        let per = if n > 0.0 { 1.0 / n } else { 0.0 };
        let spread = (squares - sum * sum * per).max(0.0);
        let aimed = |extent: f64, spread: f64| {
            let aim = HAND.aim + HAND.aim_short / extent;
            spread * per / (aim * aim)
        };
        let chord = self.point(from).distance(self.point(to)).max(self.step);
        let aimed_line = HAND.aimed * aimed(chord, spread);
        let is_line = chord >= 0.5 * way && way / chord * aimed_line < HOPELESS;
        let middle = own.start as f64 + 0.5 * (n - 1.0);
        let (lever, moment) = (n * (n * n - 1.0) / 12.0, placed - middle * sum);
        let turn = if n >= 3.0 { moment / lever } else { 0.0 };
        let angle = (turn * way / self.step).abs();
        // How long an arc with this way and this angle is.
        let extent = if angle > PI { 2.0 * way / angle } else { way * (1.0 - angle * angle * (1.0 / 24.0 - angle * angle / 1920.0)) };
        let aimed_arc = HAND.round_aimed * aimed(extent, (spread - turn * moment).max(0.0));
        let parts = (angle / HAND.swing).max(1.0);
        let is_arc = n >= 3.0 && angle <= LARGEST && parts * aimed_arc < HOPELESS;
        if !is_line && !is_arc {
            return costs;
        }
        let inner = self.sums[own.end].minus(&self.sums[own.start]);
        let ends = self.sums[to + 1].minus(&self.sums[from]).minus(&inner);
        let off = |fit: &Fit, extent: f64| {
            let square = (fit.off(&inner) + HAND.trimmed * fit.off(&ends)) / (inner.count() + HAND.trimmed * ends.count());
            let steady = HAND.steady * extent;
            square / (steady * steady + floor)
        };
        if is_line {
            let longer = (way / chord - 1.0).max(0.0) / (HAND.detour + HAND.place / chord);
            costs.line = (way / chord * (HAND.straight * off(&Fit::line(&inner), chord) + aimed_line + longer)) as f32;
        }
        if !is_arc || costs.line <= NEARLY {
            return costs;
        }
        let Some(fit @ Fit::Circle { radius, .. }) = Fit::circle(&inner) else { return costs };
        if (radius * angle - way).abs() <= ROUND_WAY * way {
            costs.arc = (parts * (HAND.round_off * off(&fit, extent) + aimed_arc)) as f32;
            costs.parts = parts as f32;
            // How high it is over its chord.
            let height = 0.5 * (0.25 * angle).tan();
            costs.bend = (HAND.bend + HAND.flat / (1.0 + (height / HAND.flat_at).powi(2))) as f32;
        }
        costs
    }

    /// What the pen slips when it comes down and when it is lifted, for each number of places that are left
    /// out there.
    fn slips(&self) -> [Vec<f64>; 2] {
        [false, true].map(|at_end| {
            let left_out = |by: usize| {
                let at = self.at(if at_end { self.places - 1 - by } else { by });
                let out = if at_end { at..self.points.len() } else { 0..at + 1 };
                let way = (out.len() - 1) as f64 * self.step;
                self.slip * way * out.map(|i| self.points[i].distance(self.points[at])).fold(0.0, f64::max)
            };
            (0..self.places - 1).map(left_out).take_while(|cost| *cost <= 5.0).collect()
        })
    }

    /// How far these pieces are off, together.
    pub fn off(&self, stretches: &[Stretch]) -> f64 {
        stretches.iter().map(|s| { let costs = self.costs_of(s); f64::from(if s.is_arc() { costs.arc } else { costs.line }) }).sum()
    }

    /// How high the drawn line is over the chord of this stretch, as a share of it: positive when it turns like the
    /// angles count. All of the way counts, up to the corners: a curve bends most where it was taken for one. As much
    /// to one side as to the other is nothing.
    pub fn bow(&self, s: &Stretch) -> f64 {
        let (from, to) = (self.point(s.from), self.point(s.to));
        let chord = to - from;
        let count = (s.to - s.from).max(1) as f64;
        // An arc is half as high again as it is on the average.
        1.5 * (s.from..s.to).map(|i| (self.point(i) - from).cross(chord)).sum::<f64>() / (count * chord.dot(chord).max(1e-9))
    }

    /// How many times on the way along these pieces a hand is off in another direction.
    pub fn turns(&self, stretches: &[Stretch]) -> f64 {
        stretches.iter().map(|s| if s.is_arc() { f64::from(self.costs_of(s).parts) } else { 1.0 }).sum()
    }

    /// The prices of its arcs over those of straight pieces.
    pub fn bends(&self, stretches: &[Stretch]) -> f64 {
        stretches.iter().filter(|s| s.is_arc()).map(|s| f64::from(self.costs_of(s).bend)).sum()
    }

    fn costs_of(&self, s: &Stretch) -> &Costs {
        let place = |i: usize| if self.closed { i / self.count() * self.places + i % self.count() / self.stride } else { i.div_ceil(self.stride) };
        self.costs(place(s.from), place(s.to) - place(s.from))
    }

    /// What it costs that an open line slips before and after these pieces.
    pub fn slipped(&self, stretches: &[Stretch]) -> [f64; 2] {
        let slips = self.slips();
        let (from, to) = (stretches[0].from / self.stride, stretches[stretches.len() - 1].to.div_ceil(self.stride));
        [slips[0].get(from).copied().unwrap_or(0.0), slips[1].get(self.places - 1 - to).copied().unwrap_or(0.0)]
    }

    /// The best division when being off counts `weight` times. An arc costs `bends` times
    /// what it is worth, without it there are straight pieces only.
    pub fn best(&self, weight: f64, bends: Option<f64>) -> Vec<Stretch> {
        if !self.closed {
            let [begin, end] = self.slips();
            return self.divide(0, self.places - 1, weight, bends, &begin, &end).1;
        }
        // Where a closed line is divided first nobody knows: one of the places of a good division is right.
        let mut start = 0;
        let mut best = (f64::INFINITY, Vec::new());
        for _ in 0..3 {
            let found = self.divide(start, self.places, weight, bends, &[0.0], &[0.0]);
            if found.0 >= best.0 - 1e-9 {
                break;
            }
            best = found;
            let middle = &best.1[best.1.len() / 2];
            start = middle.from % self.count() / self.stride;
        }
        best.1
    }

    /// The best division of the stretch of `len` places from `start` on. The first and the last places may
    /// be left out at the costs `begin` and `end`.
    fn divide(&self, start: usize, len: usize, weight: f64, bends: Option<f64>, begin: &[f64], end: &[f64]) -> (f64, Vec<Stretch>) {
        // The least cost up to each place, the place before it, and whether an arc leads there.
        let mut least = vec![(f64::INFINITY, 0, false); len + 1];
        for (place, cost) in begin.iter().enumerate().take(len) {
            least[place].0 = *cost;
        }
        for to in 1..=len {
            let mut here = least[to];
            for from in 0..to {
                let before = least[from].0;
                if before + 2.0 >= here.0 {
                    continue;
                }
                let costs = self.costs(start + from, to - from);
                let line = before + 2.0 + weight * f64::from(costs.line);
                if line < here.0 {
                    here = (line, from, false);
                }
                let Some(bends) = bends else { continue };
                let arc = before + 2.0 + bends * (1.0 + f64::from(costs.bend)) + weight * f64::from(costs.arc);
                if arc < here.0 {
                    here = (arc, from, true);
                }
            }
            least[to] = here;
        }
        let whole = |out: usize| least.get(len - out).map_or(f64::INFINITY, |l| l.0) + end[out];
        let out = (0..end.len().min(len)).min_by(|a, b| whole(*a).total_cmp(&whole(*b))).unwrap_or(0);
        let (cost, mut to) = (whole(out), len - out);
        let mut stretches = Vec::new();
        // Up to a place where the line may begin the cost is that of beginning there.
        while to > 0 && !(to < begin.len() && least[to].0 == begin[to]) {
            let (_, from, is_arc) = least[to];
            let (a, b) = (self.at(start + from), self.at(start + to));
            let own = self.own(a, b);
            let inner = self.sums[own.end].minus(&self.sums[own.start]);
            let line = Fit::line(&inner);
            stretches.push(Stretch { from: a, to: b, fit: if is_arc { Fit::circle(&inner).unwrap_or(line) } else { line } });
            to = from;
        }
        stretches.reverse();
        (cost, stretches)
    }
}
