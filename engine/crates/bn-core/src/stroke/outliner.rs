//! Turns a centreline with per-point radius into fill contours.
//!
//! The stroke area is the union of the discs along the centreline. A naive "left offset forward,
//! right offset backward" polygon reproduces it only while the centreline turns gently: as soon
//! as the turn radius drops below the half width, the inner offset curve folds over itself and a
//! non-zero fill shows holes. The outliner therefore classifies every joint:
//!
//! - **smooth** joints (mild turn, mild radius change) continue the current *run*, an offset
//!   polygon that is guaranteed not to fold;
//! - **broken** joints end the run with a butt edge, emit a full disc at the joint and start a
//!   new run.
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
/// Joints turning more than this are always broken (cos 55°).
const MAX_SMOOTH_COS: f32 = 0.5736;
/// A smooth joint may consume at most this fraction of each adjacent segment on its inner side.
const MAX_INNER_FRACTION: f32 = 0.45;
/// Radius change per unit length above which a joint is broken (the perpendicular offset no
/// longer approximates the tangent hull of the two discs).
const MAX_RADIUS_SLOPE: f32 = 0.4;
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

#[derive(Clone, Copy, Debug)]
struct RunStart {
    node: Node,
    dir: Vec2,
}

/// Streaming centreline-to-contour converter. See the module documentation.
#[derive(Clone, Debug)]
pub struct Outliner {
    cap: CapStyle,
    /// The point before `last`; its joint has been resolved.
    prev: Option<Node>,
    /// The latest point; its joint type is unknown until the next point arrives.
    last: Option<Node>,
    /// Direction and length of the segment `prev -> last`.
    dir: Vec2,
    len: f32,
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

/// Appends the cap between `node.p + r*side` and `node.p - r*side` bulging towards `forward`,
/// excluding both end points (they are already part of the run polygon).
fn push_cap(out: &mut Contours, cap: CapStyle, node: Node, side: Vec2, forward: Vec2) {
    match cap {
        CapStyle::Round => push_arc(out, node.p, side * node.r, -PI, false, false),
        CapStyle::Chisel => {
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
            prev: None,
            last: None,
            dir: Vec2::ZERO,
            len: 0.0,
            left: Vec::with_capacity(MAX_RUN + 2),
            right: Vec::with_capacity(MAX_RUN + 2),
            run_start: None,
        }
    }

    /// Emits the current run as a closed contour: left side forward, optional end cap, right
    /// side backward, optional start cap.
    fn emit_run(&mut self, out: &mut Contours, end: Option<(Node, Vec2)>) {
        for &p in &self.left {
            out.push(p);
        }
        if let Some((node, dir)) = end {
            push_cap(out, self.cap, node, dir.perp(), dir);
        }
        for &p in self.right.iter().rev() {
            out.push(p);
        }
        if let Some(start) = self.run_start.take() {
            push_cap(out, self.cap, start.node, -start.dir.perp(), -start.dir);
        }
        out.close();
    }

    fn push_offsets(&mut self, p: Vec2, offset: Vec2) {
        self.left.push(p + offset);
        self.right.push(p - offset);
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
            // Coincident points: a pen resting in place may only grow the blot.
            if r > b.r {
                self.last = Some(Node { p: b.p, r });
            }
            return;
        }
        let dir = delta * (1.0 / len);

        match self.prev {
            None => {
                // `b` is the first point of the stroke.
                if b.r - r > MAX_RADIUS_SLOPE * len {
                    push_disc(out, b.p, b.r);
                }
                self.push_offsets(b.p, dir.perp() * b.r);
                self.run_start = Some(RunStart { node: b, dir });
            }
            Some(a) => {
                let cos = self.dir.dot(dir);
                let smooth = cos > MAX_SMOOTH_COS && {
                    let tan_half = ((1.0 - cos).max(0.0) / (1.0 + cos)).sqrt();
                    b.r * tan_half <= MAX_INNER_FRACTION * self.len.min(len)
                        && (b.r - a.r).abs() <= MAX_RADIUS_SLOPE * self.len
                        && (r - b.r).abs() <= MAX_RADIUS_SLOPE * len
                };
                if smooth {
                    let bisector = (self.dir + dir).normalized();
                    let miter = 1.0 / bisector.dot(dir).max(0.5);
                    self.push_offsets(b.p, bisector.perp() * (b.r * miter));
                    if self.left.len() >= MAX_RUN {
                        self.emit_run(out, None);
                        // The next chunk repeats the last segment so chunks overlap instead of
                        // merely touching (no seam even if a consumer fills them separately).
                        let keep = self.left.len() - 2;
                        self.left.drain(..keep);
                        self.right.drain(..keep);
                    }
                } else {
                    self.push_offsets(b.p, self.dir.perp() * b.r);
                    self.emit_run(out, None);
                    self.left.clear();
                    self.right.clear();
                    push_disc(out, b.p, b.r);
                    self.push_offsets(b.p, dir.perp() * b.r);
                }
            }
        }
        self.prev = Some(b);
        self.last = Some(node);
        self.dir = dir;
        self.len = len;
    }

    /// Ends the stroke: closes the open run with the end cap, or emits a dot for a stroke that
    /// consists of a single point.
    pub fn finish(mut self, out: &mut Contours) {
        match (self.prev, self.last) {
            (Some(a), Some(b)) => {
                if b.r - a.r > MAX_RADIUS_SLOPE * self.len {
                    push_disc(out, b.p, b.r);
                }
                self.push_offsets(b.p, self.dir.perp() * b.r);
                self.emit_run(out, Some((b, self.dir)));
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
    let mut out = Contours::new();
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
    fn sharp_corners_get_discs_and_long_runs_are_chunked() {
        let zigzag = [vec2(0.0, 0.0), vec2(10.0, 0.0), vec2(0.0, 1.0), vec2(10.0, 2.0)];
        let c = polyline_contours(&zigzag, 1.0, CapStyle::Round);
        assert_eq!(c.len(), 5, "three runs and two joint discs");
        all_same_orientation(&c);

        let circle: Vec<Vec2> = (0..=200).map(|i| vec2(50.0, 0.0).rotated(i as f32 * TAU / 200.0)).collect();
        let c = polyline_contours(&circle, 1.0, CapStyle::Round);
        assert!(c.len() >= 200 / MAX_RUN, "chunked into {}", c.len());
        all_same_orientation(&c);
        for i in 0..c.len() {
            assert!(c.contour(i).len() / 2 <= 2 * (MAX_RUN + 2) + 64);
        }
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
