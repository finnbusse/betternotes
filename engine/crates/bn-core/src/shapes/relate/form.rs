//! A figure as numbers, and its features as functions of them.

use std::f64::consts::TAU;

use crate::geom::{dvec2, DVec2};
use crate::shapes::figure::{Figure, Node};

/// More numbers than this are a curve drawn all over a page: it is left as it is.
pub(crate) const MOST_NUMBERS: usize = 64;

/// A stretch of a straight line. Relations are about all of the line.
#[derive(Clone, Copy, Debug, PartialEq)]
pub(crate) struct Line {
    pub a: DVec2,
    pub b: DVec2,
}

impl Line {
    pub fn length(&self) -> f64 {
        self.a.distance(self.b)
    }

    /// The unit vector along it. Not finite when it has no length.
    pub fn direction(&self) -> DVec2 {
        (self.b - self.a) * (1.0 / self.length())
    }

    pub fn middle(&self) -> DVec2 {
        self.a.lerp(self.b, 0.5)
    }

    /// How far `p` is beside it, with a sign for the side.
    pub fn beside(&self, p: DVec2) -> f64 {
        self.direction().cross(p - self.a)
    }

    /// Where the foot of `p` is on it: 0 at `a`, 1 at `b`.
    pub fn along(&self, p: DVec2) -> f64 {
        let way = self.b - self.a;
        way.dot(p - self.a) / way.dot(way)
    }

    pub fn foot(&self, p: DVec2) -> DVec2 {
        self.a.lerp(self.b, self.along(p))
    }

    /// Where it crosses `other`, both without end. `None` when they run nearly alongside.
    pub fn crossing(&self, other: &Line) -> Option<DVec2> {
        let (u, v) = (self.direction(), other.direction());
        let across = u.cross(v);
        (across.abs() > 0.1).then(|| self.a + u * ((other.a - self.a).cross(v) / across))
    }
}

/// A circle, an ellipse, or a part of one: `center + u·cos t + v·sin t`.
#[derive(Clone, Copy, Debug, PartialEq)]
pub(crate) struct Round {
    pub center: DVec2,
    pub u: DVec2,
    pub v: DVec2,
    /// How far it goes from `u` on towards `v`, `None` all around.
    pub sweep: Option<f64>,
}

impl Round {
    pub fn circle(center: DVec2, radius: f64) -> Round {
        Round { center, u: dvec2(radius, 0.0), v: dvec2(0.0, radius), sweep: None }
    }

    /// Of an ellipse the mean one.
    pub fn radius(&self) -> f64 {
        self.u.cross(self.v).abs().sqrt()
    }

    /// Whether anybody who sees no more than `eye` takes it for a circle.
    pub fn is_circle(&self, eye: f64) -> bool {
        let (u, v) = (self.u.length(), self.v.length());
        (u - v).abs() <= eye && self.u.dot(self.v).abs() <= eye * u.max(v)
    }

    pub fn at(&self, t: f64) -> DVec2 {
        let (sin, cos) = t.sin_cos();
        self.center + self.u * cos + self.v * sin
    }

    /// `p` measured in its axes: of length 1 on the line.
    fn measured(&self, p: DVec2) -> DVec2 {
        let (from, area) = (p - self.center, self.u.cross(self.v));
        dvec2(from.cross(self.v) / area, self.u.cross(from) / area)
    }

    /// How far `p` is outside of it, looked at from its centre.
    pub fn beside(&self, p: DVec2) -> f64 {
        let from = (p - self.center).length();
        from - from / self.measured(p).length()
    }

    /// The point of its line in the direction of `p`.
    pub fn nearest(&self, p: DVec2) -> DVec2 {
        self.center + (p - self.center) * (1.0 / self.measured(p).length())
    }

    /// How far it reaches in the direction of the unit vector `n`.
    pub fn support(&self, n: DVec2) -> f64 {
        self.u.dot(n).hypot(self.v.dot(n))
    }

    /// Its point farthest in the direction of the unit vector `n`.
    pub fn outermost(&self, n: DVec2) -> DVec2 {
        self.center + (self.u * self.u.dot(n) + self.v * self.v.dot(n)) * (1.0 / self.support(n))
    }

    /// The unit vector along its line where `p` is.
    pub fn direction_at(&self, p: DVec2) -> DVec2 {
        let q = self.measured(p);
        let way = self.v * q.x - self.u * q.y;
        way * (1.0 / way.length())
    }

    /// Whether its line goes past `p`, or ends no farther than `more` from there.
    pub fn has(&self, p: DVec2, more: f64) -> bool {
        let Some(sweep) = self.sweep else { return true };
        let q = self.measured(p);
        let t = (q.y.atan2(q.x) - 0.5 * sweep).rem_euclid(TAU);
        let beyond = t.min(TAU - t) - 0.5 * sweep;
        beyond <= 0.0 || beyond * self.radius() <= more
    }
}

/// A point of a figure.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum Place {
    /// A node, or the centre of an ellipse.
    Node(usize),
    /// The middle between two nodes.
    Middle(usize, usize),
    /// The middle of all nodes.
    Center,
    /// The centre of a round.
    Hub(usize),
    /// The end of an axis of an ellipse.
    Tip(usize),
}

/// A line between two points of a figure.
#[derive(Clone, Copy, Debug)]
pub(crate) struct Edge {
    pub from: Place,
    pub to: Place,
    /// A side. Otherwise nobody sees it: the axis of an ellipse, a radius at the end of an arc.
    pub is_drawn: bool,
}

/// A round of a figure.
#[derive(Clone, Copy, Debug)]
enum Bow {
    /// All of an ellipse.
    Whole,
    /// The arc through three nodes.
    Arc([usize; 3]),
}

/// Which features a figure has, whatever its numbers are: the nodes of a path; the centre and two half
/// axes, square to each other, of an ellipse.
#[derive(Clone, Debug)]
pub(crate) struct Form {
    pub is_ellipse: bool,
    pub is_closed: bool,
    /// How many numbers it has, each of them a point or a vector.
    pub len: usize,
    /// Its points, and how often somebody means that one.
    pub spots: Vec<(Place, f64)>,
    pub edges: Vec<Edge>,
    bows: Vec<Bow>,
}

/// The numbers of a figure.
pub(crate) fn numbers(figure: &Figure) -> Vec<DVec2> {
    match figure {
        Figure::Path { nodes, .. } => nodes.iter().map(|node| node.at.into()).collect(),
        Figure::Ellipse { center, u, v } => {
            let (u, v) = crate::shapes::figure::main_axes(*u, *v);
            vec![(*center).into(), u.into(), v.into()]
        }
    }
}

/// `figure` with other numbers.
pub(crate) fn with_numbers(figure: &Figure, numbers: &[DVec2]) -> Figure {
    match figure {
        Figure::Path { nodes, closed, arrow } => {
            let nodes = nodes.iter().zip(numbers).map(|(node, at)| Node { at: at.rounded(), ..*node }).collect();
            Figure::Path { nodes, closed: *closed, arrow: *arrow }
        }
        Figure::Ellipse { .. } => Figure::Ellipse { center: numbers[0].rounded(), u: numbers[1].rounded(), v: numbers[2].rounded() },
    }
}

/// How often somebody means a point of a figure when something is near it.
mod meant {
    /// An end, a corner, the centre of a circle.
    pub const PLAIN: f64 = 1.0;
    /// The middle of a side, or of all corners: nothing is drawn there.
    pub const THOUGHT: f64 = 0.4;
    /// The end of an axis, a node on the way of a curve: the line goes there, but does not stop.
    pub const PASSED: f64 = 0.25;
}

impl Form {
    pub fn of(figure: &Figure) -> Form {
        let Figure::Path { nodes, closed, .. } = figure else {
            let spots = [(Place::Node(0), meant::PLAIN)].into_iter().chain((0..4).map(|i| (Place::Tip(i), meant::PASSED))).collect();
            let edges = (0..2).map(|i| Edge { from: Place::Node(0), to: Place::Tip(i), is_drawn: false }).collect();
            return Form { is_ellipse: true, is_closed: true, len: 3, spots, edges, bows: vec![Bow::Whole] };
        };
        let n = nodes.len();
        let is_corner = |i: usize| !nodes[i].smooth || (!closed && (i == 0 || i + 1 == n));
        let mut spots: Vec<(Place, f64)> = (0..n).map(|i| (Place::Node(i), if is_corner(i) { meant::PLAIN } else { meant::PASSED })).collect();
        let (mut edges, mut bows) = (Vec::new(), Vec::new());
        let ways = if *closed { n } else { n.saturating_sub(1) };
        for i in (0..ways).filter(|i| is_corner(*i)) {
            let [j, k] = [(i + 1) % n, (i + 2) % n];
            if is_corner(j) {
                edges.push(Edge { from: Place::Node(i), to: Place::Node(j), is_drawn: true });
                spots.push((Place::Middle(i, j), meant::THOUGHT));
            } else if (*closed || i + 1 < ways) && k != i && is_corner(k) {
                let hub = Place::Hub(bows.len());
                spots.push((hub, meant::THOUGHT));
                edges.extend([i, k].map(|end| Edge { from: hub, to: Place::Node(end), is_drawn: false }));
                bows.push(Bow::Arc([i, j, k]));
            }
        }
        if *closed && n > 2 && bows.is_empty() && edges.len() == n {
            spots.push((Place::Center, meant::THOUGHT));
        }
        Form { is_ellipse: false, is_closed: *closed, len: n, spots, edges, bows }
    }

    pub fn rounds(&self) -> usize {
        self.bows.len()
    }

    pub fn point(&self, place: Place, numbers: &[DVec2]) -> DVec2 {
        match place {
            Place::Node(i) => numbers[i],
            Place::Middle(i, k) => numbers[i].lerp(numbers[k], 0.5),
            Place::Center => numbers.iter().fold(DVec2::default(), |sum, p| sum + *p) * (1.0 / numbers.len() as f64),
            Place::Hub(i) => self.round(i, numbers).center,
            Place::Tip(i) => numbers[0] + numbers[1 + i % 2] * if i < 2 { 1.0 } else { -1.0 },
        }
    }

    pub fn line(&self, i: usize, numbers: &[DVec2]) -> Line {
        Line { a: self.point(self.edges[i].from, numbers), b: self.point(self.edges[i].to, numbers) }
    }

    /// Not finite when it is an arc that has become straight.
    pub fn round(&self, i: usize, numbers: &[DVec2]) -> Round {
        let Bow::Arc([i, j, k]) = self.bows[i] else {
            return Round { center: numbers[0], u: numbers[1], v: numbers[2], sweep: None };
        };
        let (a, b, c) = (numbers[i], numbers[j], numbers[k]);
        let (p, q) = (b - a, c - b);
        // Where the lines square to its two halves meet.
        let center = a.lerp(b, 0.5) + p.perp() * ((c - a).dot(q) / (2.0 * p.cross(q)));
        let u = a - center;
        let v = if p.cross(q) < 0.0 { u.perp() * -1.0 } else { u.perp() };
        let to = c - center;
        Round { center, u, v, sweep: Some(v.dot(to).atan2(u.dot(to)).rem_euclid(TAU)) }
    }

    /// The angle between the two sides at the end of side `i`, when another one goes on from there.
    pub fn angle(&self, i: usize, numbers: &[DVec2]) -> Option<f64> {
        let k = self.next(i)?;
        let (before, after) = (self.line(i, numbers), self.line(k, numbers));
        let (back, on) = (before.a - before.b, after.b - after.a);
        Some(back.cross(on).atan2(back.dot(on)))
    }

    /// The side that begins where side `i` ends.
    pub fn next(&self, i: usize) -> Option<usize> {
        self.edges.iter().position(|edge| edge.is_drawn && self.edges[i].is_drawn && edge.from == self.edges[i].to)
    }

    /// Which numbers a point depends on, one bit for each.
    pub fn of_place(&self, place: Place) -> u64 {
        match place {
            Place::Node(i) => 1 << i,
            Place::Middle(i, k) => 1 << i | 1 << k,
            Place::Center => u64::MAX >> (64 - self.len),
            Place::Hub(i) => self.of_round(i),
            Place::Tip(i) => 1 | 1 << (1 + i % 2),
        }
    }

    pub fn of_line(&self, i: usize) -> u64 {
        self.of_place(self.edges[i].from) | self.of_place(self.edges[i].to)
    }

    pub fn of_round(&self, i: usize) -> u64 {
        match self.bows[i] {
            Bow::Whole => 0b111,
            Bow::Arc(nodes) => nodes.iter().fold(0, |bits, i| bits | 1 << i),
        }
    }

    /// The lines of the figure that change with one of the numbers of `moves`, its rounds as chords, and
    /// its points: enough to say what is near it.
    pub fn outline(&self, numbers: &[DVec2], moves: u64) -> (Vec<Line>, Vec<DVec2>) {
        const CHORDS: usize = 12;
        let edges = (0..self.edges.len()).filter(|i| self.edges[*i].is_drawn && self.of_line(*i) & moves != 0);
        let mut lines: Vec<Line> = edges.map(|i| self.line(i, numbers)).collect();
        for i in (0..self.bows.len()).filter(|i| self.of_round(*i) & moves != 0) {
            let round = self.round(i, numbers);
            let step = round.sweep.unwrap_or(TAU) / CHORDS as f64;
            lines.extend((0..CHORDS).map(|k| Line { a: round.at(step * k as f64), b: round.at(step * (k + 1) as f64) }));
        }
        lines.retain(|line| line.length().is_finite() && line.length() > 0.0);
        let spots = self.spots.iter().filter(|(place, _)| self.of_place(*place) & moves != 0);
        let points = spots.map(|(place, _)| self.point(*place, numbers)).filter(|p| p.x.is_finite() && p.y.is_finite()).collect();
        (lines, points)
    }

    /// How large the figure is: the diagonal of the box around it.
    pub fn size(&self, numbers: &[DVec2]) -> f64 {
        if self.is_ellipse {
            return 2.0 * numbers[1].length().hypot(numbers[2].length());
        }
        let (mut low, mut high) = (dvec2(f64::INFINITY, f64::INFINITY), dvec2(f64::NEG_INFINITY, f64::NEG_INFINITY));
        for p in numbers {
            (low, high) = (dvec2(low.x.min(p.x), low.y.min(p.y)), dvec2(high.x.max(p.x), high.y.max(p.y)));
        }
        if numbers.is_empty() { 0.0 } else { (high - low).length() }
    }
}
