//! Turns a centreline with per-point radius into fill contours.
//!
//! The stroke area is the union of the discs along the centreline, i.e. for every segment the
//! hull of its two end discs. A naive "left offset forward, right offset backward" polygon
//! reproduces it only while the centreline turns gently: as soon as the turn radius drops below
//! the half width, the inner offset curve folds over itself and a non-zero fill shows holes.
//! The outliner therefore works with the exact pieces of the hull and decides per joint how to
//! connect them:
//!
//! - Every segment contributes the two common tangents of its end discs.
//! - A **smooth** joint connects the tangents of neighbouring segments at their intersection
//!   and continues the current *run* polygon. A joint is smooth only if that is geometrically
//!   safe: mild turn, and both sides of the run keep advancing along their segments (which is
//!   precisely the condition under which the polygon cannot fold).
//! - A **broken** joint ends the run at the tangent points, emits a full disc at the joint and
//!   starts a new run. Run plus discs is exactly the hull again.
//!
//! Runs are additionally cut into chunks of bounded size that overlap by one segment, so the
//! finished part of a growing stroke can be handed out as final ("frozen") contours while the
//! pen is still down. All contours share one orientation; overlaps are harmless under the
//! non-zero rule.
//!
//! The outliner is a small state machine with one point of look-ahead. It is cheap to clone,
//! which is how the volatile tail of a wet stroke is produced: clone, feed the provisional
//! points, [`Outliner::finish`].

use std::f32::consts::{FRAC_PI_2, PI, TAU};

use super::contours::Contours;
use crate::geom::{vec2, Vec2};

/// Geometric tolerance of generated outlines in pt (0.015 pt is 1/8 px at 8 px per pt).
pub const TOLERANCE: f32 = 0.015;

/// Centreline points closer than this are treated as coincident.
const MIN_SEGMENT: f32 = 1e-4;
/// Largest number of centreline points in one run chunk.
const MAX_RUN: usize = 24;
/// Joints turning more than this get a round join (cos 30°).
const MAX_SMOOTH_COS: f32 = 0.866;
/// Largest distance of a smooth joint's corner from the centre, in radii.
pub const MAX_MITER: f32 = 1.2;
/// Each side of a run must advance by at least this fraction of a segment's length.
const MIN_PROGRESS: f32 = 0.05;
/// Largest radius slope for which tangent points are computed; beyond it one disc (nearly)
/// contains the other and a full disc is emitted instead.
const MAX_TANGENT_SLOPE: f32 = 0.9;
/// Chisel caps: corner radius and protrusion as a fraction of the stroke radius.
const CHISEL_CORNER: f32 = 0.3;

/// How stroke ends are closed.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum CapStyle {
    /// Semicircle.
    Round,
    /// Flat end with slightly rounded corners (highlighter).
    Chisel,
}

#[derive(Clone, Copy, Debug)]
struct Node {
    p: Vec2,
    r: f32,
}

/// A centreline segment with the parameters of the common tangents of its end discs.
#[derive(Clone, Copy, Debug)]
struct Segment {
    a: Node,
    b: Node,
    dir: Vec2,
    len: f32,
    /// Radius change per unit length: the sine of the angle between the tangents and the
    /// centreline. `cos` is the matching cosine. Zero for steep segments, which fall back to
    /// perpendicular offsets plus a full disc at their larger end.
    sin: f32,
    cos: f32,
    /// True when the radius slope exceeds `MAX_TANGENT_SLOPE`.
    steep: bool,
    /// True when the radius grows from `a` to `b`.
    grows: bool,
}

impl Segment {
    fn new(a: Node, b: Node, dir: Vec2, len: f32) -> Segment {
        let slope = (b.r - a.r) / len;
        let steep = slope.abs() > MAX_TANGENT_SLOPE;
        let sin = if steep { 0.0 } else { slope };
        Segment { a, b, dir, len, sin, cos: (1.0 - sin * sin).sqrt(), steep, grows: slope > 0.0 }
    }

    /// Point where the tangent on `side` (+1 left, -1 right) touches the disc of `node`.
    #[inline]
    fn tangent(&self, node: Node, side: f32) -> Vec2 {
        node.p + self.dir * (-self.sin * node.r) + self.dir.perp() * (side * self.cos * node.r)
    }
}

#[derive(Clone, Copy, Debug)]
struct RunStart {
    node: Node,
    dir: Vec2,
    sin: f32,
}

/// Streaming centreline-to-contour converter. See the module documentation.
#[derive(Clone, Debug)]
pub struct Outliner {
    cap: CapStyle,
    /// The latest point; its joint type is unknown until the next point arrives.
    last: Option<Node>,
    /// The segment ending at `last`.
    segment: Option<Segment>,
    left: Vec<Vec2>,
    right: Vec<Vec2>,
    /// Set while the current run begins at the stroke start and still needs its start cap.
    run_start: Option<RunStart>,
}

/// Number of segments used for an arc of `sweep` radians and radius `r`.
fn arc_segments(r: f32, sweep: f32) -> usize {
    let r = r.max(1e-3);
    let step = 2.0 * (1.0 - (TOLERANCE / r).min(0.5)).acos();
    let full = (TAU / step).ceil().clamp(8.0, 96.0);
    ((full * sweep.abs() / TAU).ceil() as usize).max(1)
}

/// Appends the arc around `center` that starts at `center + from` and sweeps by `sweep` radians
/// (negative sweeps follow the orientation of the run polygons).
fn push_arc(out: &mut Contours, center: Vec2, from: Vec2, sweep: f32, include_first: bool, include_last: bool) {
    let n = arc_segments(from.length(), sweep);
    let (sin, cos) = (sweep / n as f32).sin_cos();
    let mut v = from;
    if include_first {
        out.push(center + v);
    }
    for i in 1..=n {
        v = vec2(v.x * cos - v.y * sin, v.x * sin + v.y * cos);
        if i < n || include_last {
            out.push(center + v);
        }
    }
}

/// Appends a full disc as its own contour.
fn push_disc(out: &mut Contours, center: Vec2, r: f32) {
    push_arc(out, center, vec2(0.0, r), -TAU, true, false);
    out.close();
}

/// Appends an axis-aligned rounded square as its own contour (a highlighter dot).
fn push_rounded_square(out: &mut Contours, center: Vec2, r: f32) {
    let c = r * CHISEL_CORNER;
    let mut u = vec2(0.0, 1.0);
    for _ in 0..4 {
        let next = vec2(u.y, -u.x); // u rotated by -90°
        push_arc(out, center + (u + next) * (r - c), u * c, -FRAC_PI_2, true, true);
        u = next;
    }
    out.close();
}

/// Appends the cap of a stroke end, excluding its first and last vertex (they are already part
/// of the run polygon). `forward` points out of the stroke and `sin` is the tangent slope
/// towards the end; a round cap spans from tangent point to tangent point.
fn push_cap(out: &mut Contours, cap: CapStyle, node: Node, forward: Vec2, sin: f32) {
    match cap {
        CapStyle::Round => {
            let cos = (1.0 - sin * sin).sqrt();
            let from = forward * (-sin * node.r) + forward.perp() * (cos * node.r);
            push_arc(out, node.p, from, -(PI + 2.0 * sin.asin()), false, false);
        }
        CapStyle::Chisel => {
            let side = forward.perp();
            let c = node.r * CHISEL_CORNER;
            push_arc(out, node.p + side * (node.r - c), side * c, -FRAC_PI_2, false, true);
            push_arc(out, node.p - side * (node.r - c), forward * c, -FRAC_PI_2, true, false);
        }
    }
}

impl Outliner {
    /// Creates an outliner producing the given cap style at both stroke ends.
    pub fn new(cap: CapStyle) -> Outliner {
        Outliner {
            cap,
            last: None,
            segment: None,
            left: Vec::with_capacity(MAX_RUN + 2),
            right: Vec::with_capacity(MAX_RUN + 2),
            run_start: None,
        }
    }

    /// Emits the current run as a closed contour: left side forward, optional end cap, right
    /// side backward, optional start cap.
    fn emit_run(&mut self, out: &mut Contours, end: Option<&Segment>) {
        for &p in &self.left {
            out.push(p);
        }
        if let Some(segment) = end {
            push_cap(out, self.cap, segment.b, segment.dir, segment.sin);
        }
        for &p in self.right.iter().rev() {
            out.push(p);
        }
        if let Some(start) = self.run_start.take() {
            push_cap(out, self.cap, start.node, -start.dir, -start.sin);
        }
        out.close();
    }

    /// Pushes the tangent points of `segment` at `node` (one of its ends) to both sides.
    fn push_tangents(&mut self, segment: &Segment, node: Node) {
        self.left.push(segment.tangent(node, 1.0));
        self.right.push(segment.tangent(node, -1.0));
    }

    /// Corner points (left, right) of a smooth joint between `prev` and `next`, or `None` when
    /// the joint must be broken.
    fn smooth_joint(&self, prev: &Segment, next: &Segment) -> Option<(Vec2, Vec2)> {
        if prev.dir.dot(next.dir) <= MAX_SMOOTH_COS || prev.steep || next.steep {
            return None;
        }
        let joint = next.a;
        let corner = |side: f32, run: &[Vec2]| -> Option<Vec2> {
            // Intersection of the tangent of `prev` with the tangent of `next`.
            let (p0, p1) = (prev.tangent(prev.a, side), prev.tangent(prev.b, side));
            let (q0, q1) = (next.tangent(next.a, side), next.tangent(next.b, side));
            let (u, v) = (p1 - p0, q1 - q0);
            let denom = u.cross(v);
            let x = if denom.abs() <= 1e-6 * prev.len * next.len {
                p1.mid(q0) // parallel tangents: both points lie on the common line
            } else {
                p1 + u * ((q0 - p1).cross(v) / denom)
            };
            let advances = (x - *run.last()?).dot(prev.dir) >= MIN_PROGRESS * prev.len
                && (q1 - x).dot(next.dir) >= MIN_PROGRESS * next.len;
            (advances && x.distance(joint.p) <= MAX_MITER * joint.r).then_some(x)
        };
        Some((corner(1.0, &self.left)?, corner(-1.0, &self.right)?))
    }

    /// Feeds the next centreline point. Finished contours are appended to `out`.
    pub fn push(&mut self, p: Vec2, r: f32, out: &mut Contours) {
        let node = Node { p, r };
        let Some(b) = self.last else {
            self.last = Some(node);
            return;
        };
        let delta = p - b.p;
        let len = delta.length();
        if len < MIN_SEGMENT {
            // Coincident points: a pen resting in place may only grow the blot. The run so far
            // ends here; the grown disc becomes the start of what follows (or the final dot).
            if r > b.r {
                if let Some(prev) = self.segment.take() {
                    self.push_tangents(&prev, b);
                    self.emit_run(out, None);
                    self.left.clear();
                    self.right.clear();
                }
                self.last = Some(Node { p: b.p, r });
            }
            return;
        }
        let next = Segment::new(b, node, delta * (1.0 / len), len);

        match self.segment {
            None => {
                // `b` is the first point of the stroke.
                if next.steep && !next.grows {
                    push_disc(out, b.p, b.r);
                }
                self.push_tangents(&next, b);
                self.run_start = Some(RunStart { node: b, dir: next.dir, sin: next.sin });
            }
            Some(prev) => match self.smooth_joint(&prev, &next) {
                Some((left, right)) => {
                    self.left.push(left);
                    self.right.push(right);
                    if self.left.len() >= MAX_RUN {
                        self.emit_run(out, None);
                        // The next chunk repeats the last segment so chunks overlap instead of
                        // merely touching (no seam even if a consumer fills them separately).
                        let keep = self.left.len() - 2;
                        self.left.drain(..keep);
                        self.right.drain(..keep);
                    }
                }
                None => {
                    self.push_tangents(&prev, b);
                    self.emit_run(out, None);
                    self.left.clear();
                    self.right.clear();
                    push_disc(out, b.p, b.r);
                    self.push_tangents(&next, b);
                }
            },
        }
        self.last = Some(node);
        self.segment = Some(next);
    }

    /// Ends the stroke: closes the open run with the end cap, or emits a dot for a stroke that
    /// consists of a single point.
    pub fn finish(mut self, out: &mut Contours) {
        match (self.segment, self.last) {
            (Some(segment), Some(b)) => {
                if segment.steep && segment.grows {
                    push_disc(out, b.p, b.r);
                }
                self.push_tangents(&segment, b);
                self.emit_run(out, Some(&segment));
            }
            (None, Some(b)) => match self.cap {
                CapStyle::Round => push_disc(out, b.p, b.r),
                CapStyle::Chisel => push_rounded_square(out, b.p, b.r),
            },
            _ => {}
        }
    }
}

/// Outline of a uniform-width polyline (shapes): round joins, `cap` at open ends.
pub fn polyline_contours(points: &[Vec2], radius: f32, cap: CapStyle) -> Contours {
    // What a line without corners takes, as most of the many dashes of a graph are.
    let mut out = Contours::with_room(2 * (points.len() + arc_segments(radius, PI)));
    let mut outliner = Outliner::new(cap);
    for &p in points {
        outliner.push(p, radius, &mut out);
    }
    outliner.finish(&mut out);
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn all_same_orientation(c: &Contours) {
        for i in 0..c.len() {
            assert!(c.signed_area(i) < 0.0, "contour {i} has area {}", c.signed_area(i));
        }
    }

    #[test]
    fn dot_is_a_disc() {
        let c = polyline_contours(&[vec2(5.0, 5.0)], 2.0, CapStyle::Round);
        assert_eq!(c.len(), 1);
        let area = c.signed_area(0).abs();
        assert!((area - PI * 4.0).abs() < 0.15, "area {area}");
        all_same_orientation(&c);
        let square = polyline_contours(&[vec2(5.0, 5.0)], 2.0, CapStyle::Chisel);
        assert!(square.signed_area(0).abs() > PI * 4.0 && square.signed_area(0).abs() < 16.0);
        all_same_orientation(&square);
    }

    #[test]
    fn straight_line_is_a_capsule() {
        let c = polyline_contours(&[vec2(0.0, 0.0), vec2(10.0, 0.0)], 1.0, CapStyle::Round);
        assert_eq!(c.len(), 1);
        let area = c.signed_area(0).abs();
        assert!((area - (20.0 + PI)).abs() < 0.1, "area {area}");
        all_same_orientation(&c);
        let chisel = polyline_contours(&[vec2(0.0, 0.0), vec2(10.0, 0.0)], 1.0, CapStyle::Chisel);
        let bounds = chisel.contour_bounds(0);
        assert!((bounds.l + 0.3).abs() < 1e-4 && (bounds.r - 10.3).abs() < 1e-4, "{bounds:?}");
        assert!((bounds.t + 1.0).abs() < 1e-4 && (bounds.b - 1.0).abs() < 1e-4);
        all_same_orientation(&chisel);
    }

    #[test]
    fn cone_follows_the_disc_tangents() {
        // Radius 1 -> 3 over a length of 10: the hull of the two discs.
        let mut out = Contours::new();
        let mut o = Outliner::new(CapStyle::Round);
        o.push(vec2(0.0, 0.0), 1.0, &mut out);
        o.push(vec2(10.0, 0.0), 3.0, &mut out);
        o.finish(&mut out);
        assert_eq!(out.len(), 1);
        all_same_orientation(&out);
        let bounds = out.contour_bounds(0);
        assert!((bounds.l + 1.0).abs() < 0.02 && (bounds.r - 13.0).abs() < 0.02, "{bounds:?}");
        assert!((bounds.b - 3.0).abs() < 0.02 && (bounds.t + 3.0).abs() < 0.02, "{bounds:?}");
        // Hull area: trapezoid between the tangent points plus the two cap sectors.
        let (sin, cos) = (0.2f32, 0.2f32.asin().cos());
        let trapezoid = (1.0 + 3.0) * cos * (10.0 * cos * cos);
        let sectors = 0.5 * (PI - 2.0 * sin.asin()) * 1.0 + 0.5 * (PI + 2.0 * sin.asin()) * 9.0;
        let triangles = sin * cos * (9.0 - 1.0);
        let expected = trapezoid + sectors + triangles;
        assert!((out.signed_area(0).abs() - expected).abs() < 0.2, "{} vs {expected}", out.signed_area(0).abs());

        // A disc swallowing its neighbour is emitted as a full disc.
        let mut out = Contours::new();
        let mut o = Outliner::new(CapStyle::Round);
        o.push(vec2(0.0, 0.0), 0.2, &mut out);
        o.push(vec2(0.5, 0.0), 4.0, &mut out);
        o.finish(&mut out);
        assert_eq!(out.len(), 2);
        all_same_orientation(&out);
    }

    #[test]
    fn sharp_corners_get_discs_and_long_runs_are_chunked() {
        let zigzag = [vec2(0.0, 0.0), vec2(10.0, 0.0), vec2(0.0, 1.0), vec2(10.0, 2.0)];
        let c = polyline_contours(&zigzag, 1.0, CapStyle::Round);
        assert_eq!(c.len(), 5, "three runs and two joint discs");
        all_same_orientation(&c);

        let circle: Vec<Vec2> = (0..=200).map(|i| vec2(50.0, 0.0).rotated(i as f32 * TAU / 200.0)).collect();
        let c = polyline_contours(&circle, 1.0, CapStyle::Round);
        assert!(c.len() >= 200 / MAX_RUN && c.len() <= 200 / (MAX_RUN - 2) + 1, "chunked into {}", c.len());
        all_same_orientation(&c);
        for i in 0..c.len() {
            assert!(c.contour(i).len() / 2 <= 2 * (MAX_RUN + 2) + 64);
        }

        // A turn tighter than the stroke radius cannot be a smooth run: every joint is broken.
        let curl: Vec<Vec2> = (0..=12).map(|i| vec2(0.5, 0.0).rotated(i as f32 * 0.4)).collect();
        let c = polyline_contours(&curl, 2.0, CapStyle::Round);
        assert_eq!(c.len(), 12 + 11, "12 single-segment runs and 11 joint discs");
        all_same_orientation(&c);
    }

    #[test]
    fn growing_blot_keeps_largest_radius() {
        let mut out = Contours::new();
        let mut o = Outliner::new(CapStyle::Round);
        o.push(vec2(1.0, 1.0), 0.5, &mut out);
        o.push(vec2(1.0, 1.0), 2.0, &mut out);
        o.push(vec2(1.0, 1.0), 1.0, &mut out);
        o.finish(&mut out);
        assert_eq!(out.len(), 1);
        assert!((out.signed_area(0).abs() - PI * 4.0).abs() < 0.2);
    }
}
