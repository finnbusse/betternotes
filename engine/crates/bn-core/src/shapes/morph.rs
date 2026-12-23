//! The way of a recognised stroke from the drawn line to its exact shape
//! (`NativeEngine.strokeMorph`).
//!
//! Every point of the drawn line is paired with a point of the shape and moves there in a
//! straight line, while its radius grows into the uniform half width of the shape. All of the
//! work is in the pairing:
//!
//! - The shape is walked in the direction the hand took, and a closed one from where the hand
//!   started, so nothing turns over or runs around the shape.
//! - Every corner of the shape grows out of the point of the line that is nearest to it
//!   (nearest in total, in order), so corners sharpen in place instead of wandering along a
//!   side. Between two corners points are paired by arc length.
//! - The vertices of both curves are paired, not a fixed number of points between them. The
//!   line is therefore complete at the start and the shape at the end, with no corner cut off.

use super::construct::shape_polyline;
use crate::geom::{closest_on_segment, Vec2};
use crate::model::{Sample, ShapeKind, ShapeMeta};
use crate::stroke::brush::{BrushModel, WidthState};
use crate::stroke::centerline::{CenterPoint, Centerline};
use crate::stroke::outliner::Outliner;
use crate::stroke::{CapStyle, Contours, StrokeStyle};

/// Number of points around an ellipse that are paired like corners.
const ELLIPSE_ANCHORS: usize = 12;

/// A point of the drawn line and its place on the shape.
#[derive(Clone, Copy, Debug)]
struct Station {
    from: Vec2,
    /// Radius of the ink at `from`.
    radius: f32,
    to: Vec2,
}

/// A stroke on its way to its shape.
#[derive(Clone, Debug)]
pub struct Morph {
    stations: Vec<Station>,
    /// Radius of the finished shape.
    radius: f32,
    cap: CapStyle,
}

/// One way to walk along a shape, with the vertices that are paired as corners.
struct Route {
    vertices: Vec<Vec2>,
    /// Indices of the corners between the two ends, ascending.
    corners: Vec<usize>,
}

/// A vertex of a curve at the common parameter `u` of line and shape: whole numbers are the
/// ends and corners, between them `u` runs with the arc length.
#[derive(Clone, Copy)]
struct Knot {
    u: f32,
    p: Vec2,
    r: f32,
}

impl Morph {
    /// Pairs the line drawn through `samples` with `shape`. `None` when one of them is empty.
    pub fn new(samples: &[Sample], style: &StrokeStyle, shape: &ShapeMeta) -> Option<Morph> {
        let line = drawn_line(samples, style);
        let (first, last) = (line.first()?, line.last()?);
        let (route, corners) = routes(shape, first.p.mid(last.p))
            .into_iter()
            .filter(|route| !route.vertices.is_empty())
            .map(|route| {
                let (corners, cost) = match_corners(&line, &route);
                (route, corners, cost)
            })
            .min_by(|a, b| a.2.total_cmp(&b.2))
            .map(|(route, corners, _)| (route, corners))?;
        let from = knots(line.iter().map(|c| (c.p, c.r)).collect(), &corners);
        let to = knots(route.vertices.iter().map(|&p| (p, 0.0)).collect(), &route.corners);
        // An open highlighter line keeps its chisel ends. The ends of a closed shape vanish in
        // the outline, where a chisel would stick out of the corner until the very end.
        let cap = if is_closed(shape) { CapStyle::Round } else { BrushModel::new(style.brush, style.width, style.flags).cap };
        Some(Morph { stations: pair(&from, &to), radius: style.width * 0.5, cap })
    }

    /// The ink at `t` between 0 (the drawn line) and 1 (the shape).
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

fn is_closed(shape: &ShapeMeta) -> bool {
    !matches!(shape.kind, ShapeKind::Line | ShapeKind::Arrow) && shape.points.len() >= 3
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

/// The ways to walk along `shape`. `seam` is where the ends of the drawn line meet; a closed
/// shape is walked from the point nearest to it.
fn routes(shape: &ShapeMeta, seam: Vec2) -> Vec<Route> {
    let mut outline = shape_polyline(shape);
    if !is_closed(shape) {
        let corners: Vec<usize> = (1..outline.len().saturating_sub(1)).collect();
        let mut routes = Vec::with_capacity(2);
        if shape.kind == ShapeKind::Arrow && outline.len() == 5 {
            // The hand may have begun the head with either barb.
            let [start, tip, first, _, second] = [0, 1, 2, 3, 4].map(|i| outline[i]);
            routes.push(Route { vertices: vec![start, tip, second, tip, first], corners: corners.clone() });
        }
        routes.push(Route { vertices: outline, corners });
        return routes;
    }

    outline.pop(); // the closing duplicate of the first vertex
    let n = outline.len();
    let edge = |i: usize| (outline[i], outline[(i + 1) % n]);
    let distance = |i: usize| closest_on_segment(seam, edge(i).0, edge(i).1).0;
    let Some(cut) = (0..n).min_by(|a, b| distance(*a).total_cmp(&distance(*b))) else {
        return Vec::new();
    };
    let (a, b) = edge(cut);
    let start = a.lerp(b, closest_on_segment(seam, a, b).1);
    let mut vertices = Vec::with_capacity(n + 2);
    vertices.push(start);
    vertices.extend((1..=n).map(|i| outline[(cut + i) % n]));
    vertices.push(start);

    let stride = if shape.kind == ShapeKind::Ellipse { n.div_ceil(ELLIPSE_ANCHORS) } else { 1 };
    let corners: Vec<usize> = (1..=n).step_by(stride).collect();
    let backwards = Route {
        vertices: vertices.iter().rev().copied().collect(),
        corners: corners.iter().rev().map(|corner| n + 1 - corner).collect(),
    };
    vec![Route { vertices, corners }, backwards]
}

/// Finds for every corner of the route a point of the line, in order, so that the sum of the
/// squared distances is smallest. Returns the indices of the points and that sum.
fn match_corners(line: &[CenterPoint], route: &Route) -> (Vec<usize>, f32) {
    let n = line.len();
    // `best[i]`: the smallest sum for the corners so far when the last of them is at most at
    // point `i`; `choice` remembers per corner which point that is.
    let mut best = vec![0.0f32; n];
    let mut choice = Vec::with_capacity(n * route.corners.len());
    for &corner in &route.corners {
        let (mut lowest, mut index) = (f32::INFINITY, 0);
        for (i, (sum, point)) in best.iter_mut().zip(line).enumerate() {
            let here = *sum + (point.p - route.vertices[corner]).length_sq();
            if here < lowest {
                (lowest, index) = (here, i);
            }
            *sum = lowest;
            choice.push(index);
        }
    }
    let mut at = n - 1;
    let mut points = vec![0; route.corners.len()];
    for (corner, point) in points.iter_mut().enumerate().rev() {
        at = choice[corner * n + at];
        *point = at;
    }
    (points, best[n - 1])
}

/// Gives the points of a curve their parameters. `corners` are the indices of its corners.
fn knots(points: Vec<(Vec2, f32)>, corners: &[usize]) -> Vec<Knot> {
    let last = points.len() - 1;
    let mut out = Vec::with_capacity(points.len() + corners.len() + 1);
    let mut begin = 0;
    for (stretch, end) in corners.iter().copied().chain([last]).enumerate() {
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
    out.push(Knot { u: corners.len() as f32 + 1.0, p: points[last].0, r: points[last].1 });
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
