//! Centreline generation: control points to a smooth, adaptively sampled polyline.
//!
//! Control points (filtered input positions with a radius) are interpreted as a uniform
//! quadratic B-spline: the curve runs from midpoint to midpoint and each control point pulls it
//! towards itself. This is C1-continuous, never overshoots, rounds fast strokes that would
//! otherwise look polygonal, and is causal with a delay of a single control point: the piece
//! belonging to control `i` is final as soon as control `i + 1` is known.
//!
//! The curve pieces are flattened and then thinned by a streaming simplifier that keeps a point
//! only when dropping it would move the centreline or its radius profile by more than the
//! outline tolerance. Slow handwriting at 240 Hz produces far more samples than the geometry
//! needs; the simplifier keeps vertex counts proportional to the shape instead.

use super::outliner::TOLERANCE;
use crate::geom::Vec2;

/// A centreline point: position, radius (before tapers) and arc length from the stroke start.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct CenterPoint {
    /// Position.
    pub p: Vec2,
    /// Radius before tapers.
    pub r: f32,
    /// Arc length along the simplified centreline.
    pub s: f32,
}

/// A position with a radius.
pub type Control = (Vec2, f32);

/// Unsigned angle between two directions (0 when either is the zero vector).
#[inline]
fn angle_between(a: Vec2, b: Vec2) -> f32 {
    a.cross(b).abs().atan2(a.dot(b))
}

/// Streaming polyline simplifier. Keeps the last emitted point and one candidate; the candidate
/// is emitted when the next point shows that skipping it would cost more than the tolerance.
#[derive(Clone, Debug, Default)]
struct Simplifier {
    last: Option<CenterPoint>,
    cand: Option<Control>,
    /// Direction of the most recent input segment.
    dir: Vec2,
    /// Turning and path length accumulated since the last emitted point.
    turn: f32,
    span: f32,
}

impl Simplifier {
    fn emit(&mut self, (p, r): Control, out: &mut Vec<CenterPoint>) {
        let s = self.last.map_or(0.0, |last| last.s + last.p.distance(p));
        let point = CenterPoint { p, r, s };
        self.last = Some(point);
        out.push(point);
    }

    fn push(&mut self, p: Vec2, r: f32, out: &mut Vec<CenterPoint>) {
        let Some(last) = self.last else {
            self.emit((p, r), out);
            return;
        };
        let from = self.cand.map_or(last.p, |c| c.0);
        let seg = p - from;
        let seg_len = seg.length();
        if seg_len < 1e-4 {
            // Stationary input: remember a growing radius, nothing else changes.
            match &mut self.cand {
                Some(cand) => cand.1 = cand.1.max(r),
                None if r > last.r => self.cand = Some((last.p, r)),
                None => {}
            }
            return;
        }
        let dir = seg * (1.0 / seg_len);
        match self.cand {
            Some(cand) => {
                let turn = self.turn + angle_between(self.dir, dir);
                let span = self.span + seg_len;
                let radius = last.r.max(cand.1).max(r);
                // Sagitta of the skipped arc plus the facet error of the offset curve.
                let deviation = 0.25 * span * turn + 0.125 * radius * turn * turn;
                let radius_step = (cand.1 - last.r).abs().max((r - last.r).abs());
                if deviation > TOLERANCE || span > (8.0 * radius).max(4.0) || radius_step > 0.06 * last.r + 0.004 {
                    self.emit(cand, out);
                    self.turn = 0.0;
                    self.span = seg_len;
                } else {
                    self.turn = turn;
                    self.span = span;
                }
            }
            None => {
                self.turn = 0.0;
                self.span = seg_len;
            }
        }
        self.cand = Some((p, r));
        self.dir = dir;
    }

    fn flush(&mut self, out: &mut Vec<CenterPoint>) {
        if let Some(cand) = self.cand.take() {
            self.emit(cand, out);
        }
    }
}

/// Flattens the quadratic Bézier `p0, c, p1` (positions and radii) into the simplifier,
/// excluding `p0`.
fn flatten_quad(p0: Control, c: Control, p1: Control, simp: &mut Simplifier, out: &mut Vec<CenterPoint>) {
    let chord = p1.0 - p0.0;
    let chord_len = chord.length();
    // Distance of the control point from the chord; the curve deviates by half of it.
    let height = if chord_len > 1e-6 { (c.0 - p0.0).cross(chord).abs() / chord_len } else { c.0.distance(p0.0) };
    let radius = p0.1.max(c.1).max(p1.1);
    let max_turn = (8.0 * TOLERANCE / radius.max(1e-3)).sqrt().clamp(0.12, 0.5);
    let by_deviation = (height / (0.5 * TOLERANCE)).sqrt();
    let by_turn = angle_between(c.0 - p0.0, p1.0 - c.0) / max_turn;
    let n = by_deviation.max(by_turn).ceil().clamp(1.0, 32.0) as usize;
    for i in 1..=n {
        let t = i as f32 / n as f32;
        let (w0, w1, w2) = ((1.0 - t) * (1.0 - t), 2.0 * t * (1.0 - t), t * t);
        simp.push(p0.0 * w0 + c.0 * w1 + p1.0 * w2, p0.1 * w0 + c.1 * w1 + p1.1 * w2, out);
    }
}

fn midpoint(a: Control, b: Control) -> Control {
    (a.0.mid(b.0), (a.1 + b.1) * 0.5)
}

/// Incremental centreline of one stroke.
#[derive(Clone, Debug, Default)]
pub struct Centerline {
    /// Number of controls consumed.
    count: usize,
    /// The latest control; its curve piece is not final yet.
    ctrl: Control,
    /// End of the final part of the curve.
    cursor: Control,
    simp: Simplifier,
    /// Final, simplified points. Only ever appended to.
    pub points: Vec<CenterPoint>,
}

impl Centerline {
    /// Creates an empty centreline.
    pub fn new() -> Centerline {
        Centerline::default()
    }

    /// The latest control point, if any.
    pub fn last_control(&self) -> Option<Control> {
        (self.count > 0).then_some(self.ctrl)
    }

    /// Arc length of the final part.
    pub fn stable_len(&self) -> f32 {
        self.points.last().map_or(0.0, |p| p.s)
    }

    /// Appends a control point; the curve piece of the previous control becomes final.
    pub fn push_control(&mut self, p: Vec2, r: f32) {
        let control = (p, r);
        if self.count == 0 {
            self.cursor = control;
            self.simp.push(p, r, &mut self.points);
        } else {
            let mid = midpoint(self.ctrl, control);
            flatten_quad(self.cursor, self.ctrl, mid, &mut self.simp, &mut self.points);
            self.cursor = mid;
        }
        self.ctrl = control;
        self.count += 1;
    }

    /// Appends to `out` the points that complete the stroke if it ended now: the pending piece
    /// of the latest control, the pieces of the `provisional` controls, and a straight run into
    /// the very last control. Does not modify the centreline.
    pub fn tail(&self, provisional: &[Control], out: &mut Vec<CenterPoint>) {
        if self.count == 0 {
            return;
        }
        let mut simp = self.simp.clone();
        let mut cursor = self.cursor;
        let mut ctrl = self.ctrl;
        for &next in provisional {
            let mid = midpoint(ctrl, next);
            flatten_quad(cursor, ctrl, mid, &mut simp, out);
            cursor = mid;
            ctrl = next;
        }
        flatten_quad(cursor, ctrl, ctrl, &mut simp, out);
        simp.flush(out);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::geom::vec2;

    fn full(controls: &[Control]) -> Vec<CenterPoint> {
        let mut line = Centerline::new();
        for &(p, r) in controls {
            line.push_control(p, r);
        }
        let mut points = line.points.clone();
        line.tail(&[], &mut points);
        points
    }

    #[test]
    fn straight_dense_input_collapses_to_few_points() {
        let controls: Vec<Control> = (0..500).map(|i| (vec2(i as f32 * 0.1, 3.0), 1.0)).collect();
        let points = full(&controls);
        assert!(points.len() <= 12, "{} points", points.len());
        assert_eq!(points.first().map(|p| p.p), Some(vec2(0.0, 3.0)));
        let last = points.last().expect("points");
        assert!((last.p.x - 49.9).abs() < 1e-3 && (last.s - 49.9).abs() < 1e-2);
    }

    #[test]
    fn circle_stays_within_tolerance() {
        let radius = 10.0;
        let controls: Vec<Control> =
            (0..=400).map(|i| (vec2(radius, 0.0).rotated(i as f32 * 0.0157), 0.6)).collect();
        let points = full(&controls);
        assert!(points.len() > 40 && points.len() < 200, "{} points", points.len());
        for pair in points.windows(2) {
            let mid = pair[0].p.mid(pair[1].p);
            assert!((mid.length() - radius).abs() < 2.0 * TOLERANCE, "chord sagitta {}", radius - mid.length());
        }
    }

    #[test]
    fn sparse_fast_input_is_rounded() {
        // A right-angle corner sampled with just three points becomes a smooth arc.
        let points = full(&[(vec2(0.0, 0.0), 1.0), (vec2(20.0, 0.0), 1.0), (vec2(20.0, 20.0), 1.0)]);
        assert!(points.len() >= 8, "{} points", points.len());
        assert!(points.iter().all(|p| p.p.distance(vec2(20.0, 0.0)) > 3.0), "corner must be cut");
        assert_eq!(points.last().map(|p| p.p), Some(vec2(20.0, 20.0)));
    }

    #[test]
    fn tail_does_not_disturb_the_stable_part() {
        let mut line = Centerline::new();
        for i in 0..50 {
            line.push_control(vec2(i as f32, (i as f32 * 0.3).sin() * 5.0), 1.0);
        }
        let before = line.points.clone();
        let mut tail = Vec::new();
        line.tail(&[(vec2(60.0, 0.0), 1.0), (vec2(70.0, 5.0), 0.5)], &mut tail);
        assert_eq!(line.points, before);
        assert_eq!(tail.last().map(|p| p.p), Some(vec2(70.0, 5.0)));
        assert!(tail.first().expect("tail").s > before.last().expect("stable").s);
        // Stationary samples with growing radius survive as a zero-length step.
        let blot = full(&[(vec2(1.0, 1.0), 0.2), (vec2(1.0, 1.0), 0.9)]);
        assert_eq!(blot.len(), 2);
        assert_eq!((blot[1].p, blot[1].r, blot[1].s), (vec2(1.0, 1.0), 0.9, 0.0));
    }
}
