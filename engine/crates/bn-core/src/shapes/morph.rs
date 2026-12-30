//! The way of a recognised stroke from the drawn line to its exact figure
//! (`NativeEngine.strokeMorph`).
//!
//! Every point of the drawn line is paired with a point of the figure and moves there in a
//! straight line, while its radius grows into the uniform half width of the figure. All of the
//! work is in the pairing:
//!
//! - The figure is walked in the direction the hand took, and a closed one from where the hand
//!   started, so nothing turns over or runs around the figure.
//! - Every anchor of the figure, a node or a place where its line has turned by a twelfth of a
//!   circle since the one before, grows out of the point of the line that is nearest to it
//!   (nearest in total, in order), so corners sharpen in place instead of wandering along a
//!   side. Between two anchors points are paired by arc length.
//! - The vertices of both curves are paired, not a fixed number of points between them. The
//!   line is therefore complete at the start and the figure at the end, with no corner cut off.

use std::f32::consts::TAU;

use super::figure::Figure;
use crate::geom::{closest_on_segment, Vec2};
use crate::model::Sample;
use crate::stroke::brush::{BrushModel, WidthState};
use crate::stroke::centerline::{CenterPoint, Centerline};
use crate::stroke::outliner::Outliner;
use crate::stroke::{CapStyle, Contours, StrokeStyle};

/// A curve has an anchor wherever it has turned by this much since the last one.
const TURN: f32 = TAU / 12.0;

/// A point of the drawn line and its place on the figure.
#[derive(Clone, Copy, Debug)]
struct Station {
    from: Vec2,
    /// Radius of the ink at `from`.
    radius: f32,
    to: Vec2,
}

/// A stroke on its way to its figure.
#[derive(Clone, Debug)]
pub struct Morph {
    stations: Vec<Station>,
    /// Radius of the finished figure.
    radius: f32,
    cap: CapStyle,
}

/// One way to walk along a figure.
struct Route {
    vertices: Vec<Vec2>,
    /// Indices of the anchors between the two ends, ascending.
    anchors: Vec<usize>,
}

impl Route {
    fn backwards(&self) -> Route {
        let last = self.vertices.len() - 1;
        Route {
            vertices: self.vertices.iter().rev().copied().collect(),
            anchors: self.anchors.iter().rev().map(|anchor| last - anchor).collect(),
        }
    }
}

/// A vertex of a curve at the common parameter `u` of line and figure: whole numbers are the
/// ends and anchors, between them `u` runs with the arc length.
#[derive(Clone, Copy)]
struct Knot {
    u: f32,
    p: Vec2,
    r: f32,
}

impl Morph {
    /// Pairs the line drawn through `samples` with `figure`. `None` when one of them is empty.
    pub fn new(samples: &[Sample], style: &StrokeStyle, figure: &Figure) -> Option<Morph> {
        let line = drawn_line(samples, style);
        let (first, last) = (line.first()?.p, line.last()?.p);
        let far = |route: &Route| (first - route.vertices[0]).length_sq() + (last - route.vertices[route.vertices.len() - 1]).length_sq();
        let (route, places) = routes(figure, first.mid(last))
            .into_iter()
            .map(|route| {
                let (places, cost) = match_anchors(&line, &route);
                let cost = cost + far(&route);
                (route, places, cost)
            })
            .min_by(|a, b| a.2.total_cmp(&b.2))
            .map(|(route, places, _)| (route, places))?;
        let from = knots(line.iter().map(|c| (c.p, c.r)).collect(), &places);
        let to = knots(route.vertices.iter().map(|&p| (p, 0.0)).collect(), &route.anchors);
        // An open highlighter line keeps its chisel ends. The ends of a closed figure vanish in
        // the outline, where a chisel would stick out of the corner until the very end.
        let cap = if figure.is_closed() { CapStyle::Round } else { BrushModel::new(style.brush, style.width, style.flags).cap };
        Some(Morph { stations: pair(&from, &to), radius: style.width * 0.5, cap })
    }

    /// The ink at `t` between 0 (the drawn line) and 1 (the figure).
    pub fn contours(&self, t: f32) -> Contours {
        let mut out = Contours::new();
        let mut outliner = Outliner::new(self.cap);
        for station in &self.stations {
            outliner.push(station.from.lerp(station.to, t), station.radius + (self.radius - station.radius) * t, &mut out);
        }
        outliner.finish(&mut out);
        out
    }
}

/// The centreline of the line as it was drawn, with the radii of its ink. It is what
/// [`crate::stroke::StrokeBuilder`] draws except for the jitter filter in front of its spline,
/// which moves ink by less than a tenth of the stroke width.
fn drawn_line(samples: &[Sample], style: &StrokeStyle) -> Vec<CenterPoint> {
    let mut width = WidthState::new(style.brush, style.width, style.sensitivity);
    let mut center = Centerline::new();
    for sample in samples {
        center.push_control(sample.pos(), width.radius(sample));
    }
    let mut end = Vec::new();
    center.tail(&[], &mut end);
    let mut points = center.points;
    points.append(&mut end);

    let model = BrushModel::new(style.brush, style.width, style.flags);
    let total = points.last().map_or(0.0, |p| p.s);
    let strength = model.taper_strength(total);
    for point in &mut points {
        point.r *= model.start.factor(point.s, strength) * model.end.factor(total - point.s, strength);
    }
    points
}

/// The numbers of the points of `line` that are anchors, between its ends: those in `nodes`, and wherever the line has
/// turned by [`TURN`] since the anchor before.
fn anchors(line: &[Vec2], nodes: &[usize]) -> Vec<usize> {
    let mut found = Vec::new();
    let mut nodes = nodes.iter().copied().peekable();
    let mut turned = 0.0;
    for i in 1..line.len().saturating_sub(1) {
        while nodes.next_if(|node| *node < i).is_some() {}
        let (come, go) = (line[i] - line[i - 1], line[i + 1] - line[i]);
        turned += come.cross(go).atan2(come.dot(go));
        // The last bit of a sum of many turns must not decide.
        if nodes.peek() == Some(&i) || turned.abs() > 0.999 * TURN {
            found.push(i);
            turned = 0.0;
        }
    }
    found
}

/// The ways to walk along `figure`. `seam` is where the ends of the drawn line meet; a closed
/// figure is walked from the point nearest to it.
fn routes(figure: &Figure, seam: Vec2) -> Vec<Route> {
    let (mut line, mut nodes) = figure.line();
    if line.is_empty() {
        return Vec::new();
    }
    if !figure.is_closed() || line.len() < 3 {
        let shaft = line.len();
        let vertices = figure.polyline();
        nodes.extend(shaft..vertices.len());
        let anchors = anchors(&vertices, &nodes);
        let route = Route { vertices, anchors };
        let mut other = Route { vertices: route.vertices.clone(), anchors: route.anchors.clone() };
        if route.vertices.len() > shaft {
            // The hand may have begun the head with either barb.
            other.vertices.swap(shaft, shaft + 2);
        } else {
            other = other.backwards();
        }
        return vec![route, other];
    }

    line.pop(); // the closing duplicate of the first vertex
    let n = line.len();
    let edge = |i: usize| (line[i], line[(i + 1) % n]);
    let distance = |i: usize| closest_on_segment(seam, edge(i).0, edge(i).1).0;
    let Some(cut) = (0..n).min_by(|a, b| distance(*a).total_cmp(&distance(*b))) else {
        return Vec::new();
    };
    let (a, b) = edge(cut);
    let start = a.lerp(b, closest_on_segment(seam, a, b).1);
    let mut vertices = Vec::with_capacity(n + 2);
    vertices.push(start);
    vertices.extend((1..=n).map(|i| line[(cut + i) % n]));
    vertices.push(start);
    // The vertex `i` of the figure is the `(i - cut - 1) mod n + 1`-th of the way.
    nodes.iter_mut().for_each(|node| *node = (*node + n - cut - 1) % n + 1);
    nodes.sort_unstable();
    let anchors = anchors(&vertices, &nodes);
    let route = Route { vertices, anchors };
    let backwards = route.backwards();
    vec![route, backwards]
}

/// Finds for every anchor of the route a point of the line, in order, so that the sum of the
/// squared distances is smallest. Returns the indices of the points and that sum.
fn match_anchors(line: &[CenterPoint], route: &Route) -> (Vec<usize>, f32) {
    let n = line.len();
    // `best[i]`: the smallest sum for the anchors so far when the last of them is at most at
    // point `i`; `choice` remembers per anchor which point that is.
    let mut best = vec![0.0f32; n];
    let mut choice = Vec::with_capacity(n * route.anchors.len());
    for &anchor in &route.anchors {
        let (mut lowest, mut index) = (f32::INFINITY, 0);
        for (i, (sum, point)) in best.iter_mut().zip(line).enumerate() {
            let here = *sum + (point.p - route.vertices[anchor]).length_sq();
            if here < lowest {
                (lowest, index) = (here, i);
            }
            *sum = lowest;
            choice.push(index);
        }
    }
    let mut at = n - 1;
    let mut points = vec![0; route.anchors.len()];
    for (anchor, point) in points.iter_mut().enumerate().rev() {
        at = choice[anchor * n + at];
        *point = at;
    }
    (points, best[n - 1])
}

/// Gives the points of a curve their parameters. `anchors` are the indices of its anchors.
fn knots(points: Vec<(Vec2, f32)>, anchors: &[usize]) -> Vec<Knot> {
    let last = points.len() - 1;
    let mut out = Vec::with_capacity(points.len() + anchors.len() + 1);
    let mut begin = 0;
    for (stretch, end) in anchors.iter().copied().chain([last]).enumerate() {
        let u = stretch as f32;
        let length: f32 = points[begin..=end].windows(2).map(|w| w[0].0.distance(w[1].0)).sum();
        let mut passed = 0.0;
        // The end belongs to the next stretch. One without length still marks its beginning, so
        // the curve rests there while the other one goes on.
        for i in begin..end.max(begin + 1) {
            out.push(Knot { u: u + if length > 0.0 { (passed / length).min(1.0) } else { 0.0 }, p: points[i].0, r: points[i].1 });
            passed += points[i].0.distance(points[(i + 1).min(last)].0);
        }
        begin = end;
    }
    out.push(Knot { u: anchors.len() as f32 + 1.0, p: points[last].0, r: points[last].1 });
    out
}

/// Pairs the vertices of both curves with the point of the other one at the same parameter.
fn pair(from: &[Knot], to: &[Knot]) -> Vec<Station> {
    let mut parameters: Vec<f32> = from.iter().chain(to).map(|knot| knot.u).collect();
    parameters.sort_by(f32::total_cmp);
    parameters.dedup();
    /// The curve at `u`; `at` is the knot before it and only ever moves on.
    fn point(curve: &[Knot], at: &mut usize, u: f32) -> (Vec2, f32) {
        while *at + 2 < curve.len() && curve[*at + 1].u <= u {
            *at += 1;
        }
        let (a, b) = (curve[*at], curve[(*at + 1).min(curve.len() - 1)]);
        let t = if b.u > a.u { ((u - a.u) / (b.u - a.u)).clamp(0.0, 1.0) } else { 1.0 };
        (a.p.lerp(b.p, t), a.r + (b.r - a.r) * t)
    }
    let (mut i, mut j) = (0, 0);
    parameters
        .into_iter()
        .map(|u| {
            let (from, radius) = point(from, &mut i, u);
            Station { from, radius, to: point(to, &mut j, u).0 }
        })
        .collect()
}

#[cfg(test)]
mod tests;
