//! Shape recognition: is this freehand stroke meant to be a line, arrow, rectangle, ellipse,
//! triangle or polygon?
//!
//! The recogniser is deliberately conservative: a shape is only reported when the stroke fits
//! it clearly and fits nothing else comparably well. Turning somebody's handwriting into a
//! polygon is far worse than leaving a wobbly rectangle alone.
//!
//! Pipeline: resample by arc length, then
//! 1. **line** – the stroke hugs its chord;
//! 2. **closed shapes** – the stroke returns to its start and winds around once. Corners are
//!    found with Douglas–Peucker, an ellipse is fitted through the principal axes, and the two
//!    hypotheses compete on their normalised fit error;
//! 3. **arrow** – an open stroke that is a straight shaft followed by a head drawn back and
//!    forth at its end.

use std::f32::consts::{FRAC_PI_2, TAU};

use super::construct::{arrow_head, line_shape};
use super::figure::Figure;
use crate::geom::{dist_sq_point_segment, path_length, resample, vec2, Vec2};
use crate::model::{ShapeKind, ShapeMeta};

/// Number of points the stroke is resampled to.
const RESAMPLED: usize = 96;
/// Strokes shorter than this (pt) are never shapes.
const MIN_LENGTH: f32 = 14.0;
/// Largest deviation of a line from its chord, relative to the chord length.
const LINE_DEVIATION: f32 = 0.035;
/// Lines within this angle (4°) of horizontal or vertical are made exact.
const LINE_AXIS_SNAP: f32 = 0.07;
/// A stroke is closed when its ends are within this fraction of the bounding diagonal.
const CLOSURE_GAP: f32 = 0.25;
/// An overshoot past the closing point must stay this close (relative to the diagonal) to the
/// loop it retraces.
const OVERSHOOT_REACH: f32 = 0.08;
/// Corner detection tolerance relative to the bounding diagonal.
const CORNER_TOLERANCE: f32 = 0.045;
/// A polygon vertex must turn the outline by at least this angle (20°) to count as a corner,
/// and polygon sides are at least this long relative to the bounding diagonal.
const MIN_CORNER_TURN: f32 = 0.35;
const MIN_SIDE: f32 = 0.15;
/// The middle of a polygon side may deviate from the straight side by this share of the
/// bounding diagonal.
const SIDE_BULGE: f32 = 0.03;
/// Largest normalised RMS error of a polygon fit and of an ellipse fit.
const POLYGON_ERROR: f32 = 0.04;
const ELLIPSE_ERROR: f32 = 0.075;
/// When both fit, the better one must be this much better or the stroke is left alone.
const AMBIGUITY_MARGIN: f32 = 1.3;
/// Rectangles within 6° of the axes are aligned; sides within 10 % make a square.
const RECT_AXIS_SNAP: f32 = 0.105;
const SQUARE_SNAP: f32 = 0.10;
/// Ellipses with radii within 12 % become circles; axes within 8° of the page axes are aligned.
const CIRCLE_SNAP: f32 = 0.12;
const ELLIPSE_AXIS_SNAP: f32 = 0.14;

fn allowed(mask: u32, kind: ShapeKind) -> bool {
    mask & kind.mask_bit() != 0
}

/// `n` points spread evenly along the polyline.
fn resampled(points: &[Vec2], n: usize) -> Vec<Vec2> {
    let mut out = vec![Vec2::ZERO; n];
    resample(points, &mut out);
    out
}

/// Moving average over `2 * reach + 1` neighbours; removes sensor jitter, which would otherwise
/// dominate lengths and turning angles of small shapes. A closed `ring` wraps around, an open
/// path keeps its end points.
fn smooth(points: &[Vec2], reach: usize, ring: bool) -> Vec<Vec2> {
    let n = points.len();
    (0..n)
        .map(|i| {
            let reach = if ring { reach } else { reach.min(i).min(n - 1 - i) };
            let sum = (0..=2 * reach).fold(Vec2::ZERO, |acc, k| acc + points[(i + n + k - reach) % n]);
            sum * (1.0 / (2 * reach + 1) as f32)
        })
        .collect()
}

/// Signed turning angle from direction `a` to direction `b`.
fn turn(a: Vec2, b: Vec2) -> f32 {
    a.cross(b).atan2(a.dot(b))
}

/// Indices of the vertices Douglas–Peucker keeps between `first` and `last` (inclusive).
fn simplify(points: &[Vec2], first: usize, last: usize, tolerance: f32, keep: &mut Vec<usize>) {
    let mut stack = vec![(first, last)];
    keep.push(first);
    keep.push(last);
    while let Some((a, b)) = stack.pop() {
        let (mut worst, mut index) = (tolerance * tolerance, None);
        for i in a + 1..b {
            let d = dist_sq_point_segment(points[i], points[a], points[b]);
            if d > worst {
                worst = d;
                index = Some(i);
            }
        }
        if let Some(i) = index {
            keep.push(i);
            stack.push((a, i));
            stack.push((i, b));
        }
    }
}

/// RMS distance of `points` from the closed polygon through `corners`.
fn polygon_rms(points: &[Vec2], corners: &[Vec2]) -> f32 {
    let sum: f32 = points
        .iter()
        .map(|p| (0..corners.len()).map(|i| dist_sq_point_segment(*p, corners[i], corners[(i + 1) % corners.len()])).fold(f32::INFINITY, f32::min))
        .sum();
    (sum / points.len() as f32).sqrt()
}

/// Rotation that snaps `angle` to the nearest multiple of 90° when it is within `range` of it.
fn axis_snap(angle: f32, range: f32) -> f32 {
    let nearest = (angle / FRAC_PI_2).round() * FRAC_PI_2;
    if (angle - nearest).abs() <= range {
        nearest
    } else {
        angle
    }
}

fn line(points: &[Vec2], length: f32) -> Option<ShapeMeta> {
    let (a, b) = (points[0], points[points.len() - 1]);
    let chord = a.distance(b);
    if chord < 0.9 * length {
        return None;
    }
    let tolerance = (LINE_DEVIATION * chord).max(1.2);
    if points.iter().any(|p| dist_sq_point_segment(*p, a, b) > tolerance * tolerance) {
        return None;
    }
    // Near-axis lines become exactly horizontal or vertical (rotated about their middle).
    let angle = (b - a).angle();
    let snapped = axis_snap(angle, LINE_AXIS_SNAP);
    let half = vec2(1.0, 0.0).rotated(snapped) * (chord * 0.5);
    let mid = a.mid(b);
    Some(line_shape(ShapeKind::Line, mid - half, mid + half))
}

/// A straight shaft with a head drawn at its end: `A -> tip -> barb -> tip -> barb` or, with
/// the pen cutting across, `A -> tip -> barb -> barb`.
fn arrow(points: &[Vec2], diagonal: f32) -> Option<ShapeMeta> {
    let mut keep = Vec::new();
    simplify(points, 0, points.len() - 1, (0.03 * diagonal).max(1.2), &mut keep);
    keep.sort_unstable();
    let v: Vec<Vec2> = keep.iter().map(|&i| points[i]).collect();
    let (start, tip) = (*v.first()?, *v.get(1)?);
    let shaft = start.distance(tip);
    let (barb_a, barb_b) = match v.len() {
        5 if v[3].distance(tip) <= 0.3 * v[2].distance(tip).max(v[4].distance(tip)) => (v[2], v[4]),
        4 => (v[2], v[3]),
        _ => return None,
    };
    let back = (start - tip).normalized();
    let (len_a, len_b) = (barb_a.distance(tip), barb_b.distance(tip));
    let (angle_a, angle_b) = (turn(back, barb_a - tip), turn(back, barb_b - tip));
    let plausible = |angle: f32| (0.2..=1.3).contains(&angle.abs());
    let is_arrow = len_a.min(len_b) >= 3.0
        && len_a.max(len_b) <= 0.45 * shaft
        && len_a.max(len_b) <= 2.2 * len_a.min(len_b)
        && plausible(angle_a)
        && plausible(angle_b)
        && angle_a * angle_b < 0.0;
    // The shaft itself must be straight.
    let shaft_end = keep[1];
    let tolerance = (LINE_DEVIATION * shaft).max(1.2);
    let straight = points[..=shaft_end].iter().all(|p| dist_sq_point_segment(*p, start, tip) <= tolerance * tolerance);
    if !(is_arrow && straight) {
        return None;
    }
    let mut points = vec![start, tip];
    points.extend(arrow_head(start, tip, 0.5 * (len_a + len_b)));
    Some(ShapeMeta { kind: ShapeKind::Arrow, points })
}

/// Fit of an ellipse through the principal axes of the points.
struct EllipseFit {
    center: Vec2,
    /// Unit direction of the major axis and the two radii.
    axis: Vec2,
    radii: (f32, f32),
    /// RMS of the relative radial deviation.
    error: f32,
}

fn fit_ellipse(points: &[Vec2]) -> Option<EllipseFit> {
    let n = points.len() as f32;
    let mean = points.iter().fold(Vec2::ZERO, |acc, p| acc + *p) * (1.0 / n);
    let (mut xx, mut xy, mut yy) = (0.0, 0.0, 0.0);
    for p in points {
        let d = *p - mean;
        xx += d.x * d.x;
        xy += d.x * d.y;
        yy += d.y * d.y;
    }
    let axis = vec2(1.0, 0.0).rotated(0.5 * (2.0 * xy).atan2(xx - yy));
    let normal = axis.perp();
    // Extents along the principal axes give centre and radii.
    let (mut lo, mut hi) = (vec2(f32::INFINITY, f32::INFINITY), vec2(f32::NEG_INFINITY, f32::NEG_INFINITY));
    for p in points {
        let q = vec2((*p - mean).dot(axis), (*p - mean).dot(normal));
        lo = vec2(lo.x.min(q.x), lo.y.min(q.y));
        hi = vec2(hi.x.max(q.x), hi.y.max(q.y));
    }
    let radii = ((hi.x - lo.x) * 0.5, (hi.y - lo.y) * 0.5);
    if radii.0 < 2.0 || radii.1 < 2.0 {
        return None;
    }
    let center = mean + axis * ((lo.x + hi.x) * 0.5) + normal * ((lo.y + hi.y) * 0.5);
    let error = (points
        .iter()
        .map(|p| {
            let q = vec2((*p - center).dot(axis) / radii.0, (*p - center).dot(normal) / radii.1);
            (q.length() - 1.0).powi(2)
        })
        .sum::<f32>()
        / n)
        .sqrt();
    Some(EllipseFit { center, axis, radii, error })
}

fn ellipse_shape(fit: &EllipseFit) -> ShapeMeta {
    let (mut a, mut b) = fit.radii;
    let mut angle = fit.axis.angle();
    if (a - b).abs() <= CIRCLE_SNAP * a.max(b) {
        // A circle has no orientation.
        a = 0.5 * (a + b);
        b = a;
        angle = 0.0;
    } else {
        angle = axis_snap(angle, ELLIPSE_AXIS_SNAP);
    }
    let axis = vec2(1.0, 0.0).rotated(angle);
    ShapeMeta { kind: ShapeKind::Ellipse, points: vec![fit.center, fit.center + axis * a, fit.center + axis.perp() * b] }
}

/// Regularises four corners into a rectangle if they look like one.
fn rectangle(corners: &[Vec2]) -> Option<ShapeMeta> {
    let edge = |i: usize| corners[(i + 1) % 4] - corners[i];
    for i in 0..4 {
        let angle = turn(edge(i), edge((i + 1) % 4)).abs();
        if (angle - FRAC_PI_2).abs() > 0.32 {
            return None; // corners must be within 18° of a right angle
        }
    }
    if edge(0).length() > 1.3 * edge(2).length() || edge(2).length() > 1.3 * edge(0).length() {
        return None;
    }
    if edge(1).length() > 1.3 * edge(3).length() || edge(3).length() > 1.3 * edge(1).length() {
        return None;
    }
    // Mean edge direction modulo 90° (angles quadrupled so all four edges agree).
    let (mut sin, mut cos) = (0.0, 0.0);
    for i in 0..4 {
        let (s, c) = (4.0 * edge(i).angle()).sin_cos();
        sin += s * edge(i).length();
        cos += c * edge(i).length();
    }
    let angle = axis_snap(sin.atan2(cos) / 4.0, RECT_AXIS_SNAP);
    // Pair the measured edges with the two axis directions.
    let axis = vec2(1.0, 0.0).rotated(angle);
    let along_axis = edge(0).normalized().dot(axis).abs() > 0.707;
    let (mut w, mut h) = (0.5 * (edge(0).length() + edge(2).length()), 0.5 * (edge(1).length() + edge(3).length()));
    if !along_axis {
        std::mem::swap(&mut w, &mut h);
    }
    if (w - h).abs() <= SQUARE_SNAP * w.max(h) {
        w = 0.5 * (w + h);
        h = w;
    }
    let center = corners.iter().fold(Vec2::ZERO, |acc, p| acc + *p) * 0.25;
    let (u, v) = (axis * (w * 0.5), axis.perp() * (h * 0.5));
    Some(ShapeMeta { kind: ShapeKind::Rectangle, points: vec![center - u - v, center + u - v, center + u + v, center - u + v] })
}

fn closed_shape(points: &[Vec2], diagonal: f32, mask: u32) -> Option<ShapeMeta> {
    let n = points.len();
    // One loop: the direction turns by a full circle in total, without much back and forth.
    // Measured on a coarse, smoothed version of the loop so that jitter does not count.
    let coarse: Vec<Vec2> = smooth(points, 2, true).into_iter().step_by(4).collect();
    let m = coarse.len();
    let dirs: Vec<Vec2> = (0..m).map(|i| coarse[(i + 1) % m] - coarse[i]).collect();
    let turns: Vec<f32> = (0..m).map(|i| turn(dirs[i], dirs[(i + 1) % m])).collect();
    let total: f32 = turns.iter().sum();
    let wiggle: f32 = turns.iter().map(|t| t.abs()).sum();
    if (total.abs() - TAU).abs() > 0.3 * TAU || wiggle > 1.7 * TAU {
        return None;
    }

    // Polygon hypothesis: corners from Douglas–Peucker on the two halves of the loop, split at
    // the point farthest from the start.
    let far = (0..n).max_by(|a, b| points[*a].distance(points[0]).total_cmp(&points[*b].distance(points[0]))).unwrap_or(n / 2);
    let mut ring = points.to_vec();
    ring.push(points[0]);
    let mut keep = Vec::new();
    let tolerance = (CORNER_TOLERANCE * diagonal).max(1.5);
    simplify(&ring, 0, far, tolerance, &mut keep);
    simplify(&ring, far, n, tolerance, &mut keep);
    keep.sort_unstable();
    keep.dedup();
    keep.pop(); // the closing duplicate of the first vertex
    // Vertices at which the outline barely turns are not corners: the arbitrary start point
    // on an edge, the split point, a bump.
    // The same goes for the weaker of two vertices that sit on one rounded corner.
    while keep.len() > 3 {
        let k = keep.len();
        let at = |i: usize| ring[keep[i % k]];
        let bend = |i: usize| turn(at(i) - at(i + k - 1), at(i + 1) - at(i)).abs();
        let flattest = (0..k).min_by(|a, b| bend(*a).total_cmp(&bend(*b))).filter(|i| bend(*i) < MIN_CORNER_TURN);
        let crowded = (0..k)
            .filter(|i| at(*i).distance(at(i + 1)) < MIN_SIDE * diagonal)
            .map(|i| if bend(i) < bend(i + 1) { i } else { (i + 1) % k })
            .next();
        match flattest.or(crowded) {
            Some(i) => {
                keep.remove(i);
            }
            None => break,
        }
    }
    // Hand-drawn corners are round. The intended corner is where the straight middle parts
    // of the two adjacent sides meet.
    let k = keep.len();
    let sides: Vec<(Vec2, Vec2)> = (0..k)
        .map(|side| {
            let (from, to) = (keep[side], if side + 1 < k { keep[side + 1] } else { keep[0] + n });
            let trim = (to - from) * 3 / 20;
            (points[(from + trim) % n], points[(to - trim) % n])
        })
        .collect();
    let corners: Vec<Vec2> = (0..k)
        .map(|corner| {
            let vertex = ring[keep[corner]];
            let ((a0, a1), (b0, b1)) = (sides[(corner + k - 1) % k], sides[corner]);
            let (u, v) = (a1 - a0, b1 - b0);
            let denom = u.cross(v);
            if denom.abs() < 0.2 * u.length() * v.length() {
                return vertex; // sides too parallel (or too short) to intersect reliably
            }
            let meet = a0 + u * ((b0 - a0).cross(v) / denom);
            if meet.distance(vertex) <= 0.2 * diagonal {
                meet
            } else {
                vertex
            }
        })
        .collect();
    // The sides of a polygon are straight: away from the corners the stroke must not bulge
    // out of its side, which is what the arcs of a round shape do.
    let straight_sides = (0..k).all(|side| {
        let (from, to) = (keep[side], if side + 1 < k { keep[side + 1] } else { keep[0] + n });
        let trim = (to - from) / 5;
        let (a, b) = (corners[side], corners[(side + 1) % k]);
        let limit = SIDE_BULGE * diagonal;
        (from + trim..=to - trim).all(|i| dist_sq_point_segment(points[i % n], a, b) <= limit * limit)
    });
    let scale = 0.5 * diagonal;
    let polygon_error =
        if (3..=6).contains(&k) && straight_sides { polygon_rms(points, &corners) / scale } else { f32::INFINITY };
    let ellipse = fit_ellipse(points);
    let ellipse_error = ellipse.as_ref().map_or(f32::INFINITY, |fit| fit.error);

    let polygon_ok = polygon_error <= POLYGON_ERROR;
    let ellipse_ok = ellipse_error <= ELLIPSE_ERROR;
    // Compare on a common scale: each error relative to its own acceptance threshold.
    let (polygon_score, ellipse_score) = (polygon_error / POLYGON_ERROR, ellipse_error / ELLIPSE_ERROR);
    if polygon_ok && ellipse_ok && polygon_score.max(ellipse_score) < AMBIGUITY_MARGIN * polygon_score.min(ellipse_score) {
        return None;
    }
    let shape = if polygon_ok && (!ellipse_ok || polygon_score < ellipse_score) {
        match corners.len() {
            3 => ShapeMeta { kind: ShapeKind::Triangle, points: corners },
            4 => rectangle(&corners).unwrap_or(ShapeMeta { kind: ShapeKind::Polygon, points: corners }),
            _ => ShapeMeta { kind: ShapeKind::Polygon, points: corners },
        }
    } else if ellipse_ok {
        ellipse_shape(ellipse.as_ref()?)
    } else {
        return None;
    };
    allowed(mask, shape.kind).then_some(shape)
}

/// What a stroke was meant to be.
#[derive(Clone, Debug)]
pub struct Found {
    /// Its clean form.
    pub figure: Figure,
    /// How far (pt) the drawn line was off it on average, as the root of the mean square.
    pub rough: f32,
}

/// What is asked of the recogniser.
#[derive(Clone, Copy, Debug)]
pub struct Asked {
    /// The figures that are wanted, bits `1 << SHAPE_*`.
    pub mask: u32,
    /// Millimetres on the glass per point of the page: writing has a size on the glass.
    pub glass_mm_per_pt: f32,
    /// The shape tool asks: handwriting is not looked out for.
    pub always: bool,
    /// Height (pt) of what was just written near by.
    pub writing: Option<f32>,
}

/// The clean form of the stroke through `points`, `None` when it is none that was asked for.
pub fn recognize(points: &[Vec2], asked: &Asked) -> Option<Found> {
    let figure = Figure::from_shape(&recognized(points, asked.mask)?)?;
    let line = figure.polyline();
    let off = |p: &Vec2| line.windows(2).map(|w| dist_sq_point_segment(*p, w[0], w[1])).fold(f32::INFINITY, f32::min);
    let drawn = resampled(points, RESAMPLED);
    let rough = (drawn.iter().map(off).sum::<f32>() / drawn.len() as f32).sqrt();
    Some(Found { figure, rough: if rough.is_finite() { rough } else { 0.0 } })
}

/// Tries to recognise the stroke through `input` as one of the shapes in `allowed_mask`
/// (bits `1 << SHAPE_*`).
fn recognized(input: &[Vec2], allowed_mask: u32) -> Option<ShapeMeta> {
    let mut points: Vec<Vec2> = Vec::with_capacity(input.len());
    for p in input.iter().filter(|p| p.is_finite()) {
        if points.last().is_none_or(|last| last.distance(*p) > 1e-3) {
            points.push(*p);
        }
    }
    if points.len() < 2 {
        return None;
    }
    let mut points = smooth(&resampled(&points, RESAMPLED), 2, false);
    let length = path_length(&points);
    if length < MIN_LENGTH {
        return None;
    }
    let bounds = crate::geom::Rect::from_points(points.iter().copied());
    let diagonal = vec2(bounds.width(), bounds.height()).length();

    if let Some(shape) = line(&points, length) {
        return allowed(allowed_mask, ShapeKind::Line).then_some(shape);
    }

    // Closed? Either the ends meet, or the stroke overshoots its start: then it is cut where
    // it comes closest to the start again.
    let start = points[0];
    let tail_from = points.len() * 3 / 4;
    let (closest, gap) = (tail_from..points.len())
        .map(|i| (i, points[i].distance(start)))
        .min_by(|a, b| a.1.total_cmp(&b.1))
        .unwrap_or((points.len() - 1, f32::INFINITY));
    if gap <= CLOSURE_GAP * diagonal && diagonal >= 8.0 {
        // What comes after the closing point must retrace the beginning of the loop. A tail
        // that leaves it (the stem of an "a", "d" or "9") means this is handwriting.
        let overshoot = points.split_off(closest + 1);
        let reach = OVERSHOOT_REACH * diagonal;
        let retraces = |p: &Vec2| points.windows(2).any(|w| dist_sq_point_segment(*p, w[0], w[1]) <= reach * reach);
        if !overshoot.iter().all(retraces) {
            return None;
        }
        let loop_points = resampled(&points, RESAMPLED);
        return closed_shape(&loop_points, diagonal, allowed_mask);
    }

    if allowed(allowed_mask, ShapeKind::Arrow) {
        return arrow(&points, diagonal);
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::geom::Rect;
    use crate::shapes::construct::{shape_polyline, spanned_shape};
    use crate::testutil::{curve, glyph, Rng};
    use std::f32::consts::PI;

    const ALL: u32 = 0x7E;

    /// Walks the polyline like a hand would: evenly spaced points with low-frequency wobble,
    /// jitter and slightly rounded corners.
    fn hand_drawn(path: &[Vec2], noise: f32, rng: &mut Rng) -> Vec<Vec2> {
        let dense = resampled(path, 240);
        let size = {
            let b = Rect::from_points(dense.iter().copied());
            vec2(b.width(), b.height()).length()
        };
        let (phase_x, phase_y) = (rng.range(0.0, TAU), rng.range(0.0, TAU));
        let n = dense.len();
        (0..n)
            .map(|i| {
                // Corner rounding: average with the neighbours.
                let smooth = (dense[i.saturating_sub(3)] + dense[i] + dense[(i + 3).min(n - 1)]) * (1.0 / 3.0);
                let t = i as f32 / n as f32;
                let wobble = vec2((t * 9.0 + phase_x).sin(), (t * 7.0 + phase_y).cos()) * (noise * size);
                smooth + wobble + vec2(rng.range(-0.15, 0.15), rng.range(-0.15, 0.15))
            })
            .collect()
    }

    fn closed(points: &[Vec2]) -> Vec<Vec2> {
        let mut path = points.to_vec();
        path.push(points[0]);
        path
    }

    #[test]
    fn lines() {
        let mut rng = Rng(1);
        for (a, b) in [(vec2(10.0, 10.0), vec2(200.0, 60.0)), (vec2(50.0, 300.0), vec2(120.0, 20.0)), (vec2(0.0, 0.0), vec2(30.0, 30.0))] {
            let shape = recognized(&hand_drawn(&[a, b], 0.008, &mut rng), ALL).expect("line");
            assert_eq!(shape.kind, ShapeKind::Line);
            assert!(shape.points[0].distance(a) < 4.0 && shape.points[1].distance(b) < 4.0, "{:?}", shape.points);
        }
        // Nearly horizontal and nearly vertical lines are made exact.
        let flat = recognized(&hand_drawn(&[vec2(10.0, 100.0), vec2(210.0, 106.0)], 0.005, &mut rng), ALL).expect("line");
        assert_eq!(flat.points[0].y, flat.points[1].y);
        assert!((flat.points[1].x - flat.points[0].x - 200.0).abs() < 4.0);
        let upright = recognized(&hand_drawn(&[vec2(80.0, 10.0), vec2(77.0, 150.0)], 0.005, &mut rng), ALL).expect("line");
        assert!((upright.points[0].x - upright.points[1].x).abs() < 1e-3);
        // Not allowed, too short, too curved.
        assert!(recognized(&hand_drawn(&[vec2(10.0, 10.0), vec2(200.0, 60.0)], 0.008, &mut rng), ALL & !2).is_none());
        assert!(recognized(&[vec2(0.0, 0.0), vec2(6.0, 0.0)], ALL).is_none());
        let arc = curve(|t| vec2(100.0, 0.0).rotated(t), 0.9);
        assert!(recognized(&arc, ALL).is_none(), "an arc is not a line");
    }

    #[test]
    fn rectangles_and_squares() {
        let mut rng = Rng(2);
        // Axis-aligned, drawn slightly rotated: snaps to the axes.
        let tilted: Vec<Vec2> = [vec2(20.0, 20.0), vec2(180.0, 20.0), vec2(180.0, 110.0), vec2(20.0, 110.0)]
            .iter()
            .map(|p| (*p - vec2(100.0, 65.0)).rotated(0.05) + vec2(100.0, 65.0))
            .collect();
        let shape = recognized(&hand_drawn(&closed(&tilted), 0.008, &mut rng), ALL).expect("rectangle");
        assert_eq!(shape.kind, ShapeKind::Rectangle);
        let p = &shape.points;
        assert!((p[0].y - p[1].y).abs() < 1e-3 && (p[1].x - p[2].x).abs() < 1e-3, "axis aligned: {p:?}");
        assert!((p[0].distance(p[1]) - 160.0).abs() < 6.0 && (p[1].distance(p[2]) - 90.0).abs() < 6.0);

        // Clearly rotated: keeps its orientation, right angles are exact.
        let rotated: Vec<Vec2> = tilted.iter().map(|p| (*p - vec2(100.0, 65.0)).rotated(0.5) + vec2(100.0, 65.0)).collect();
        let shape = recognized(&hand_drawn(&closed(&rotated), 0.008, &mut rng), ALL).expect("rectangle");
        assert_eq!(shape.kind, ShapeKind::Rectangle);
        let p = &shape.points;
        assert!(((p[1] - p[0]).angle() - 0.55).abs() < 0.06);
        assert!((p[1] - p[0]).dot(p[2] - p[1]).abs() < 1e-2);

        // Nearly square: equal sides. Starting in the middle of an edge must not matter.
        let square = [vec2(30.0, 10.0), vec2(54.0, 10.0), vec2(54.0, 51.0), vec2(10.0, 51.0), vec2(10.0, 10.0), vec2(30.0, 10.0)];
        let shape = recognized(&hand_drawn(&square, 0.006, &mut rng), ALL).expect("square");
        assert_eq!(shape.kind, ShapeKind::Rectangle);
        let p = &shape.points;
        assert!((p[0].distance(p[1]) - p[1].distance(p[2])).abs() < 1e-3, "square: {p:?}");

        // A trapezoid is a polygon, not a rectangle.
        let trapezoid = [vec2(40.0, 0.0), vec2(120.0, 0.0), vec2(160.0, 80.0), vec2(0.0, 80.0)];
        let shape = recognized(&hand_drawn(&closed(&trapezoid), 0.006, &mut rng), ALL).expect("polygon");
        assert_eq!((shape.kind, shape.points.len()), (ShapeKind::Polygon, 4));
    }

    #[test]
    fn ellipses_and_circles() {
        let mut rng = Rng(3);
        let ideal = shape_polyline(&spanned_shape(ShapeKind::Ellipse, vec2(20.0, 30.0), vec2(220.0, 130.0)));
        let shape = recognized(&hand_drawn(&ideal, 0.01, &mut rng), ALL).expect("ellipse");
        assert_eq!(shape.kind, ShapeKind::Ellipse);
        let (c, u, v) = (shape.points[0], shape.points[1] - shape.points[0], shape.points[2] - shape.points[0]);
        assert!(c.distance(vec2(120.0, 80.0)) < 4.0);
        assert!((u.length() - 100.0).abs() < 6.0 && (v.length() - 50.0).abs() < 5.0, "{u:?} {v:?}");
        assert!(u.y.abs() < 1e-3 && v.x.abs() < 1e-3, "axis aligned");

        // A slightly squashed circle with a gap, and one drawn past its start: circles.
        let circle = shape_polyline(&spanned_shape(ShapeKind::Ellipse, vec2(0.0, 0.0), vec2(80.0, 74.0)));
        let with_gap = &circle[..circle.len() * 19 / 20];
        let shape = recognized(&hand_drawn(with_gap, 0.012, &mut rng), ALL).expect("circle");
        assert!((shape.points[1].distance(shape.points[0]) - shape.points[2].distance(shape.points[0])).abs() < 1e-3);
        let mut overshoot = circle.clone();
        overshoot.extend_from_slice(&circle[1..circle.len() / 8]);
        let shape = recognized(&hand_drawn(&overshoot, 0.01, &mut rng), ALL).expect("circle with overshoot");
        assert_eq!(shape.kind, ShapeKind::Ellipse);
        assert!((shape.points[1].distance(shape.points[0]) - 38.5).abs() < 3.0);

        // A rotated ellipse keeps its rotation.
        let rotated: Vec<Vec2> = ideal.iter().map(|p| (*p - vec2(120.0, 80.0)).rotated(0.6) + vec2(120.0, 80.0)).collect();
        let shape = recognized(&hand_drawn(&rotated, 0.008, &mut rng), ALL).expect("rotated ellipse");
        let major = shape.points[1] - shape.points[0];
        assert!((major.angle().rem_euclid(PI) - 0.6).abs() < 0.08, "{}", major.angle());
        assert!(recognized(&hand_drawn(&ideal, 0.01, &mut rng), ALL & !(1 << 4)).is_none(), "ellipses not allowed");
    }

    #[test]
    fn triangles_polygons_and_arrows() {
        let mut rng = Rng(4);
        let triangle = [vec2(60.0, 10.0), vec2(120.0, 100.0), vec2(5.0, 90.0)];
        let shape = recognized(&hand_drawn(&closed(&triangle), 0.006, &mut rng), ALL).expect("triangle");
        assert_eq!(shape.kind, ShapeKind::Triangle);
        for corner in triangle {
            assert!(shape.points.iter().any(|p| p.distance(corner) < 7.0), "corner {corner:?} in {:?}", shape.points);
        }
        let hexagon: Vec<Vec2> = (0..6).map(|i| vec2(100.0, 100.0) + vec2(60.0, 0.0).rotated(i as f32 * TAU / 6.0)).collect();
        let shape = recognized(&hand_drawn(&closed(&hexagon), 0.004, &mut rng), ALL).expect("hexagon");
        assert_eq!((shape.kind, shape.points.len()), (ShapeKind::Polygon, 6));
        let pentagon = spanned_shape(ShapeKind::Polygon, vec2(0.0, 0.0), vec2(90.0, 90.0)).points;
        let shape = recognized(&hand_drawn(&closed(&pentagon), 0.004, &mut rng), ALL).expect("pentagon");
        assert_eq!((shape.kind, shape.points.len()), (ShapeKind::Polygon, 5));

        // Arrow: shaft, then the head drawn back and forth.
        let (start, tip) = (vec2(20.0, 80.0), vec2(180.0, 40.0));
        let [barb_a, barb_b] = arrow_head(start, tip, 22.0);
        let shape = recognized(&hand_drawn(&[start, tip, barb_a, tip, barb_b], 0.004, &mut rng), ALL).expect("arrow");
        assert_eq!(shape.kind, ShapeKind::Arrow);
        assert!(shape.points[0].distance(start) < 4.0 && shape.points[1].distance(tip) < 5.0);
        assert!((shape.points[2].distance(shape.points[1]) - 22.0).abs() < 8.0);
        // ... or with the pen cutting across from barb to barb.
        let shape = recognized(&hand_drawn(&[start, tip, barb_a, barb_b], 0.004, &mut rng), ALL).expect("arrow");
        assert_eq!(shape.kind, ShapeKind::Arrow);
        // A plain corner ("L") or a check mark is not an arrow.
        assert!(recognized(&hand_drawn(&[vec2(0.0, 0.0), vec2(0.0, 80.0), vec2(60.0, 80.0)], 0.004, &mut rng), ALL).is_none());
        assert!(recognized(&hand_drawn(&[vec2(0.0, 40.0), vec2(20.0, 60.0), vec2(70.0, 0.0)], 0.004, &mut rng), ALL).is_none());
    }

    #[test]
    fn handwriting_and_scribbles_are_left_alone() {
        let mut rng = Rng(5);
        // Letters and glyph-like strokes of several sizes.
        for kind in 0..6 {
            for size in [6.0, 12.0, 30.0] {
                let (path, _) = glyph(kind, vec2(50.0, 100.0), size);
                let stroke = hand_drawn(&path, 0.004, &mut rng);
                let result = recognized(&stroke, ALL);
                // The tall stem (kind 3) at small sizes is a legitimate line; everything else is nothing.
                assert!(result.is_none() || (kind == 3 && result.as_ref().map(|s| s.kind) == Some(ShapeKind::Line)), "glyph {kind} size {size}: {result:?}");
            }
        }
        let spiral = curve(|t| vec2(100.0, 100.0) + vec2(5.0 + 4.0 * t, 0.0).rotated(t), 4.0 * PI);
        assert!(recognized(&spiral, ALL).is_none(), "two turns are not a circle");
        let eight = curve(|t| vec2(100.0 + 40.0 * (2.0 * t).sin(), 100.0 + 60.0 * t.sin()), TAU);
        assert!(recognized(&eight, ALL).is_none(), "figure eight");
        let horseshoe = curve(|t| vec2(100.0, 100.0) + vec2(50.0, 0.0).rotated(t), 1.3 * PI);
        assert!(recognized(&horseshoe, ALL).is_none(), "open arc");
        let scribble = curve(|t| vec2(20.0 + 12.0 * t, 100.0 + 30.0 * (t * 3.0).sin()), 12.0);
        assert!(recognized(&scribble, ALL).is_none(), "zigzag scribble");
        let heart = curve(|t| vec2(100.0 + 48.0 * t.sin().powi(3), 100.0 - 39.0 * t.cos() + 15.0 * (2.0 * t).cos() + 6.0 * (3.0 * t).cos()), TAU);
        assert!(recognized(&heart, ALL).is_none(), "a heart is neither an ellipse nor a polygon");
        // A blob between circle and rounded square is ambiguous or fits nothing.
        let squircle = curve(|t| vec2(100.0 + 50.0 * t.cos().signum() * t.cos().abs().powf(0.55), 100.0 + 50.0 * t.sin().signum() * t.sin().abs().powf(0.55)), TAU);
        assert!(recognized(&squircle, ALL).is_none(), "{:?}", recognized(&squircle, ALL));
        assert!(recognized(&[], ALL).is_none());
        assert!(recognized(&[vec2(f32::NAN, 0.0), vec2(1.0, 1.0)], ALL).is_none());
    }
}
