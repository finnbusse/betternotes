//! Geometry of the set square on the page: which edge catches the pen
//! (`NativeEngine.setSquareCatch`) and where the set square itself catches while it is moved
//! (`NativeEngine.setSquareSnap`).
//!
//! The set square is a right-angled triangle with two equal legs, true to the page: its long
//! edge measures 16 cm and has the zero mark in its middle, the tip lies 8 cm above it. A
//! [`Pose`] places it.
//!
//! # Exact lines
//!
//! A line drawn along an edge has to run at exactly the angle the set square shows. Everything
//! is therefore computed in `f64` from unit vectors that are exact at quarter turns
//! ([`direction`]): both ends of a horizontal edge have the same `y`, to the last bit. What is
//! left is the storage lattice of the samples, 1/256 pt.
//!
//! # Catching without flicker
//!
//! At a threshold the noise of a finger would switch a catch on and off. What has caught
//! already therefore lets go later than it catches ([`Catch`]). Nothing is remembered between
//! two calls for that: the caller passes the pose it shows, and a pose that lies on a target is
//! being held by it. The same rules serve the corners of shapes ([`crate::shapes::edit`]).

use std::f64::consts::FRAC_1_SQRT_2;

use crate::geom::{vec2, Vec2};
use crate::model::{kind, Sample, ShapeKind, Stroke, WIDTH_RANGE};
use crate::page::PageView;
use crate::session::EdgeGuide;

/// Length of the long edge, 16 cm in pt (`NativeEngine.SET_SQUARE_LENGTH`).
pub const LENGTH: f32 = 453.543_3;

/// [`snap`] has caught a multiple of 15 degrees (`NativeEngine.SET_SQUARE_SNAP_ANGLE`).
pub const SNAP_ANGLE: u32 = 1;
/// An edge is parallel or perpendicular to the last line (`NativeEngine.SET_SQUARE_SNAP_LINE`).
pub const SNAP_LINE: u32 = 2;
/// An edge lies on a printed line (`NativeEngine.SET_SQUARE_SNAP_GRID`).
pub const SNAP_GRID: u32 = 4;

/// One millimetre of the page in pt.
pub(crate) const MM: f64 = 72.0 / 25.4;

/// How far outside and inside an edge the pen is caught, in mm on the screen.
const PEN_OUTSIDE_MM: f64 = 3.0;
const PEN_INSIDE_MM: f64 = 1.5;
/// Angles that catch (degrees). The legs stand at 45 degrees to the long edge, so in steps of 15
/// degrees all three edges reach the angles a set square is used for.
const ANGLE_STEP: f64 = 15.0;
/// Steps in which one of the edges is parallel or perpendicular to a line (degrees).
const LINE_STEP: f64 = 45.0;
/// Reach of the angles, in degrees.
const ANGLE_CATCH: Catch = Catch { reach: 1.5, hold: 0.7 };
/// Reach of the printed lines, in pt.
const GRID_CATCH: Catch = Catch { reach: 1.2 * MM, hold: 0.6 * MM };
/// The set square lies on a target when it is this close to it: degrees for angles, pt for
/// printed lines. Far less than anybody sees, more than `f32` loses.
const ON_TARGET: f64 = 0.01;

/// Shortest stroke that counts as a line, in pt (1 cm). Shorter ones are dashes and signs.
const MIN_LINE: f32 = 28.35;
/// Shortest line or arrow *shape* with a usable direction, in pt.
const MIN_LINE_SHAPE: f32 = 2.0;
/// Largest distance of the samples of a line from it, in pt. Lines drawn along the set square
/// are exact up to the storage lattice; nobody draws one centimetre that straight by hand. So a
/// fraction bar or an underline does not take the place of the last constructed line.
const LINE_WOBBLE: f32 = 0.05;
/// A line this close to a whole degree was drawn at it: the lattice costs a line of 1 cm up to
/// 0.011 degrees. Without this, parallels of parallels would drift away.
const WHOLE_DEGREE: f64 = 0.05;

// -------------------------------------------------------------------------------------------------
// Catching
// -------------------------------------------------------------------------------------------------

/// A point or vector in double precision.
#[derive(Clone, Copy, Debug, PartialEq)]
pub(crate) struct Exact {
    pub x: f64,
    pub y: f64,
}

impl Exact {
    pub fn of(p: Vec2) -> Exact {
        Exact { x: f64::from(p.x), y: f64::from(p.y) }
    }

    /// The point `t` further in the direction `dir`.
    pub fn along(self, dir: Exact, t: f64) -> Exact {
        Exact { x: self.x + dir.x * t, y: self.y + dir.y * t }
    }

    /// The vector from `origin` to this point.
    pub fn from(self, origin: Exact) -> Exact {
        Exact { x: self.x - origin.x, y: self.y - origin.y }
    }

    pub fn dot(self, o: Exact) -> f64 {
        self.x * o.x + self.y * o.y
    }

    /// The vector rotated by a quarter turn clockwise (`y` points down).
    pub fn perp(self) -> Exact {
        Exact { x: -self.y, y: self.x }
    }

    pub fn length(self) -> f64 {
        self.x.hypot(self.y)
    }

    pub fn distance(self, o: Exact) -> f64 {
        self.from(o).length()
    }

    pub fn rounded(self) -> Vec2 {
        vec2(self.x as f32, self.y as f32)
    }
}

/// The unit vector at `degrees` clockwise from the x axis, exact at multiples of 90.
pub(crate) fn direction(degrees: f64) -> Exact {
    let quarters = (degrees / 90.0).round();
    let (sin, cos) = (degrees - 90.0 * quarters).to_radians().sin_cos();
    match quarters.rem_euclid(4.0) as u8 {
        0 => Exact { x: cos, y: sin },
        1 => Exact { x: -sin, y: cos },
        2 => Exact { x: -cos, y: -sin },
        _ => Exact { x: sin, y: -cos },
    }
}

/// The multiple of `step`, counted from `origin`, that is nearest to `value`.
pub(crate) fn nearest(value: f64, origin: f64, step: f64) -> f64 {
    origin + ((value - origin) / step).round() * step
}

/// How far something reaches for its targets.
#[derive(Clone, Copy, Debug)]
pub(crate) struct Catch {
    /// Largest distance from which a target catches.
    pub reach: f64,
    /// How much further it still holds.
    pub hold: f64,
}

/// A place where something may catch.
#[derive(Clone, Copy, Debug)]
pub(crate) struct Target<T> {
    pub at: T,
    /// Distance from where the hand is.
    pub off: f64,
    /// True when this is where it rests now.
    pub held: bool,
}

impl Catch {
    /// The target that catches: the nearest one within reach. The one that holds already counts
    /// as [`Catch::hold`] nearer than it is, but never as more than half the distance `apart` of
    /// the two targets, or the other one could not be reached any more. `apart` is 0 when both
    /// are the same.
    pub fn pick<T: Copy>(&self, first: Target<T>, second: Option<Target<T>>, apart: f64) -> Option<T> {
        let hold = if apart > 0.0 { self.hold.min(0.5 * apart) } else { self.hold };
        let counted = |target: &Target<T>| if target.held { target.off - hold } else { target.off };
        let best = second.filter(|second| counted(second) < counted(&first)).unwrap_or(first);
        (counted(&best) <= self.reach).then_some(best.at)
    }
}

/// The printed grid of a page.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct PaperGrid {
    origin: Vec2,
    step: Vec2,
}

impl PaperGrid {
    /// Decodes `[x0, y0, dx, dy]`: a point of the grid and the distances between its lines, 0 in
    /// a direction without lines.
    pub fn from_array([x0, y0, dx, dy]: [f32; 4]) -> PaperGrid {
        PaperGrid { origin: vec2(x0, y0), step: vec2(dx, dy) }
    }

    /// The vertical line nearest to `x`.
    pub(crate) fn near_x(&self, x: f64) -> Option<f64> {
        PaperGrid::line(x, self.origin.x, self.step.x)
    }

    /// The horizontal line nearest to `y`.
    pub(crate) fn near_y(&self, y: f64) -> Option<f64> {
        PaperGrid::line(y, self.origin.y, self.step.y)
    }

    fn line(value: f64, origin: f32, step: f32) -> Option<f64> {
        (origin.is_finite() && step.is_finite() && step > 0.0).then(|| nearest(value, f64::from(origin), f64::from(step)))
    }
}

// -------------------------------------------------------------------------------------------------
// The set square
// -------------------------------------------------------------------------------------------------

/// Where the set square lies.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Pose {
    /// The zero mark, the middle of the long edge.
    pub zero: Vec2,
    /// Clockwise rotation. At 0 the long edge is horizontal with the tip above it.
    pub degrees: f32,
}

/// An edge of the set square (`NativeEngine.SET_SQUARE_*_EDGE`). Left and right are meant as
/// seen at 0 degrees.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(u8)]
pub enum Edge {
    /// The edge with the centimetres.
    Long = 1,
    /// From the left end of the long edge to the tip.
    Left = 2,
    /// From the tip to the right end of the long edge.
    Right = 3,
}

impl Edge {
    const ALL: [Edge; 3] = [Edge::Long, Edge::Left, Edge::Right];
}

/// The line of an edge on the page.
struct EdgeLine {
    middle: Exact,
    dir: Exact,
    /// Unit vector pointing out of the set square.
    outward: Exact,
    /// Half the length of the edge.
    half: f64,
}

impl Pose {
    /// Decodes `[x, y, degrees]`.
    pub fn from_array([x, y, degrees]: [f32; 3]) -> Pose {
        Pose { zero: vec2(x, y), degrees }
    }

    /// `[x, y, degrees]`.
    pub fn to_array(&self) -> [f32; 3] {
        [self.zero.x, self.zero.y, self.degrees]
    }

    fn is_finite(&self) -> bool {
        self.zero.is_finite() && self.degrees.is_finite()
    }

    fn edge(&self, edge: Edge) -> EdgeLine {
        let half = 0.5 * f64::from(LENGTH);
        // The perpendicular from the zero mark meets a leg in its middle.
        let leg = half * FRAC_1_SQRT_2;
        let (turn, side, distance, half) = match edge {
            Edge::Long => (0.0, 1.0, 0.0, half),
            Edge::Left => (-45.0, -1.0, leg, leg),
            Edge::Right => (45.0, -1.0, leg, leg),
        };
        let dir = direction(f64::from(self.degrees) + turn);
        let outward = Exact { x: side * dir.perp().x, y: side * dir.perp().y };
        EdgeLine { middle: Exact::of(self.zero).along(outward, distance), dir, outward, half }
    }
}

/// The edge that catches a stroke starting at `p`, together with the guide that keeps the ink
/// beside it: the edge from corner to corner, moved outwards by half of `stroke_width`.
///
/// An edge catches up to 3 mm outside of it (measured to its nearest point, so around the
/// corners as well) and up to 1.5 mm inside, on a screen that shows a pt of the page
/// `glass_mm_per_pt` mm large. Nothing is caught when a value is not finite or the scale is not
/// positive.
pub fn catch(pose: &Pose, p: Vec2, glass_mm_per_pt: f32, stroke_width: f32) -> Option<(Edge, EdgeGuide)> {
    let scale = f64::from(glass_mm_per_pt);
    if !(pose.is_finite() && p.is_finite() && stroke_width.is_finite() && scale.is_finite() && scale > 0.0) {
        return None;
    }
    // The edge that faces the pen: the one it is furthest out of, or closest to from the inside.
    let (edge, line, rel, out) = Edge::ALL
        .map(|edge| {
            let line = pose.edge(edge);
            let rel = Exact::of(p).from(line.middle);
            let out = rel.dot(line.outward);
            (edge, line, rel, out)
        })
        .into_iter()
        .max_by(|a, b| a.3.total_cmp(&b.3))?;
    let past_the_corner = (rel.dot(line.dir).abs() - line.half).max(0.0);
    let reach = if out >= 0.0 { PEN_OUTSIDE_MM } else { PEN_INSIDE_MM };
    if out.hypot(past_the_corner) * scale > reach {
        return None;
    }
    // The width the stroke will really have, see `StrokeSession::new`.
    let width = f64::from(stroke_width.clamp(WIDTH_RANGE.0, WIDTH_RANGE.1));
    let middle = line.middle.along(line.outward, 0.5 * width);
    let guide = EdgeGuide { a: middle.along(line.dir, -line.half).rounded(), b: middle.along(line.dir, line.half).rounded(), width: None };
    (guide.a.is_finite() && guide.b.is_finite()).then_some((edge, guide))
}

/// Where the set square catches when the fingers put it to `pose`, and what has caught it (bits
/// `SNAP_*`).
///
/// Its angle catches at multiples of 15 degrees and where an edge is parallel or perpendicular
/// to the last straight line on the page, both within 1.5 degrees; `pivot` stays where it is
/// when the angle is corrected. With `settle` (the fingers have left) any other angle becomes a
/// whole degree. Then an edge that is horizontal or vertical catches a printed line of `grid`
/// within 1.2 mm of the page.
///
/// `shown` is the result of the previous call: what holds the set square there lets go a little
/// later than it catches. The angle returned lies in `[0, 360)`. A pose or pivot that is not
/// finite comes back as it is.
pub fn snap(page: &PageView, pose: &Pose, pivot: Vec2, grid: Option<&PaperGrid>, settle: bool, shown: Option<&Pose>) -> (Pose, u32) {
    if !(pose.is_finite() && pivot.is_finite()) {
        return (*pose, 0);
    }
    let raw = f64::from(pose.degrees).rem_euclid(360.0);
    let (degrees, mut caught) = match snap_angle(raw, last_line(page), shown.map(|s| f64::from(s.degrees))) {
        Some(target) => target,
        None if settle => (raw.round(), 0),
        None => (raw, 0),
    };
    let mut zero = Exact::of(pose.zero);
    if degrees != raw {
        let pivot = Exact::of(pivot);
        let (arm, turn) = (zero.from(pivot), direction(degrees - raw));
        zero = pivot.along(turn, arm.x).along(turn.perp(), arm.y);
    }
    // Rounding to `f32` may reach the full turn once more.
    let degrees = degrees.rem_euclid(360.0) as f32;
    let degrees = if degrees >= 360.0 { 0.0 } else { degrees };
    if let Some(grid) = grid {
        for edge in Edge::ALL {
            // The edge as seen from the zero mark, and where it is shown now.
            let line = Pose { zero: Vec2::ZERO, degrees }.edge(edge);
            let resting = shown.filter(|s| s.degrees == degrees).map(|s| s.edge(edge).middle);
            // Only the direction of an edge along the axes has a component that is exactly 0.
            if line.dir.y == 0.0 {
                if let Some(y) = snap_to_line(zero.y + line.middle.y, |y| grid.near_y(y), resting.map(|r| r.y)) {
                    zero.y = y - line.middle.y;
                    caught |= SNAP_GRID;
                }
            } else if line.dir.x == 0.0 {
                if let Some(x) = snap_to_line(zero.x + line.middle.x, |x| grid.near_x(x), resting.map(|r| r.x)) {
                    zero.x = x - line.middle.x;
                    caught |= SNAP_GRID;
                }
            }
        }
    }
    let snapped = Pose { zero: zero.rounded(), degrees };
    if snapped.is_finite() {
        (snapped, caught)
    } else {
        (*pose, 0)
    }
}

/// The angle that catches `raw` (degrees, near `raw`) with its `SNAP_*` bits.
fn snap_angle(raw: f64, line: Option<f64>, shown: Option<f64>) -> Option<(f64, u32)> {
    // Difference on the circle, so that 359 degrees are next to 0.
    let resting = shown.map(|shown| raw + (shown - raw + 180.0).rem_euclid(360.0) - 180.0);
    let target = |at: f64| Target { at, off: (raw - at).abs(), held: resting.is_some_and(|r| (r - at).abs() <= ON_TARGET) };
    let step = nearest(raw, 0.0, ANGLE_STEP);
    let line = line.map(|line| nearest(raw, line, LINE_STEP));
    let at = ANGLE_CATCH.pick(target(step), line.map(target), line.map_or(0.0, |line| (line - step).abs()))?;
    // Both when the line runs at one of the angles.
    let angle = if at == step { SNAP_ANGLE } else { 0 };
    Some((at, if line == Some(at) { angle | SNAP_LINE } else { angle }))
}

/// The printed line that catches an edge at `position`. `near` finds the line next to a
/// position, `resting` is where the edge is shown now.
fn snap_to_line(position: f64, near: impl Fn(f64) -> Option<f64>, resting: Option<f64>) -> Option<f64> {
    let line = near(position)?;
    // On dense paper the line that holds the edge need not be the nearest one any more.
    let held = resting.and_then(|r| near(r).filter(|line| (line - r).abs() <= ON_TARGET));
    let target = |at: f64| Target { at, off: (position - at).abs(), held: Some(at) == held };
    GRID_CATCH.pick(target(line), held.map(target), held.map_or(0.0, |held| (held - line).abs()))
}

/// Direction in degrees of the straight line of the pen that was drawn last.
fn last_line(page: &PageView) -> Option<f64> {
    let mut last: Option<(i64, f64)> = None;
    // From the top, where the newest elements are unless somebody has reordered them.
    for stroke in page.elements.iter().rev().filter_map(|e| e.as_stroke()) {
        if last.is_none_or(|(time, _)| stroke.created_ms > time) {
            if let Some(degrees) = line_direction(stroke) {
                last = Some((stroke.created_ms, degrees));
            }
        }
    }
    last.map(|(_, degrees)| degrees)
}

/// Direction in degrees of a stroke that is a straight line: a line or arrow shape, or a stroke
/// drawn along an edge. Highlighter marks text and is no line.
fn line_direction(stroke: &Stroke) -> Option<f64> {
    if stroke.kind_bit() != kind::STROKE {
        return None;
    }
    let (a, b) = match &stroke.shape {
        Some(shape) => match (shape.kind, shape.points.as_slice()) {
            (ShapeKind::Line | ShapeKind::Arrow, [a, b, ..]) if a.distance(*b) >= MIN_LINE_SHAPE => (*a, *b),
            _ => return None,
        },
        None => straight_ends(stroke)?,
    };
    let along = Exact::of(b).from(Exact::of(a));
    let degrees = along.y.atan2(along.x).to_degrees();
    let whole = degrees.round();
    Some(if (degrees - whole).abs() <= WHOLE_DEGREE { whole } else { degrees })
}

/// The first sample and the one farthest from it when all samples lie on the line through both.
/// The pen may have gone back and forth.
fn straight_ends(stroke: &Stroke) -> Option<(Vec2, Vec2)> {
    let area = stroke.bounds();
    if area.width().max(area.height()) < MIN_LINE * FRAC_1_SQRT_2 as f32 {
        return None; // too short, without a look at the samples
    }
    // Nearly all handwriting is told from a line by three samples: seen from the first one, the
    // others are at most a wobble off the line, on opposite sides of it at worst.
    let samples = &stroke.samples;
    let first = samples.first()?.pos();
    let (middle, last) = (samples[samples.len() / 2].pos() - first, samples[samples.len() - 1].pos() - first);
    if middle.cross(last).abs() > 2.0 * LINE_WOBBLE * middle.length().max(last.length()) {
        return None;
    }
    let farthest = samples.iter().map(Sample::pos).max_by(|a, b| a.distance(first).total_cmp(&b.distance(first)))?;
    if first.distance(farthest) < MIN_LINE {
        return None;
    }
    let dir = (farthest - first).normalized();
    samples.iter().all(|s| (s.pos() - first).cross(dir).abs() <= LINE_WOBBLE).then_some((first, farthest))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::{quantum, Brush, ShapeMeta, StrokeData};
    use crate::page::Page;
    use crate::session::StrokeSession;
    use crate::shapes::{line_shape, shape_samples};
    use crate::testutil::{handwriting, line_samples, stroke_data, temp_dir, Rng};
    use std::sync::Arc;

    /// A page shown at 100 %: one mm of the page is one mm on the screen.
    const TRUE_SIZE: f32 = 25.4 / 72.0;
    const HALF: f32 = 0.5 * LENGTH;

    fn pose(x: f32, y: f32, degrees: f32) -> Pose {
        Pose { zero: vec2(x, y), degrees }
    }

    fn page(name: &str) -> Arc<Page> {
        Page::open(&temp_dir(name).join("p.bnp")).expect("open")
    }

    /// The point `along` mm along and `out` mm outside of an edge, seen from its middle.
    fn beside(pose: &Pose, edge: Edge, along: f64, out: f64) -> Vec2 {
        let line = pose.edge(edge);
        line.middle.along(line.dir, along * MM).along(line.outward, out * MM).rounded()
    }

    fn caught(pose: &Pose, p: Vec2) -> Option<Edge> {
        catch(pose, p, TRUE_SIZE, 1.0).map(|(edge, _)| edge)
    }

    /// Snaps without a grid or something to turn about, as a call without history.
    fn turned(page: &Page, degrees: f32, settle: bool) -> (f32, u32) {
        let (snapped, bits) = snap(&page.view(), &pose(300.0, 300.0, degrees), vec2(300.0, 300.0), None, settle, None);
        (snapped.degrees, bits)
    }

    fn add_line(page: &Page, kind: ShapeKind, from: Vec2, to: Vec2, created_ms: i64) -> u64 {
        let shape = line_shape(kind, from, to);
        let build = |id| {
            Stroke::new(StrokeData { created_ms, shape: Some(shape.clone()), ..stroke_data(id, Brush::Shape, 1.0, shape_samples(&shape)) })
        };
        page.add_stroke(build).0
    }

    fn add_stroke(page: &Page, brush: Brush, samples: Vec<Sample>, created_ms: i64) -> u64 {
        page.add_stroke(|id| Stroke::new(StrokeData { created_ms, ..stroke_data(id, brush, 1.0, samples) })).0
    }

    fn ray(degrees: f64, length: f64) -> (Vec2, Vec2) {
        let start = Exact { x: 100.0, y: 200.0 };
        (start.rounded(), start.along(direction(degrees), length).rounded())
    }

    #[test]
    fn directions_are_exact_at_quarter_turns() {
        for (degrees, x, y) in
            [(0.0, 1.0, 0.0), (90.0, 0.0, 1.0), (180.0, -1.0, 0.0), (270.0, 0.0, -1.0), (360.0, 1.0, 0.0), (-90.0, 0.0, -1.0)]
        {
            assert_eq!(direction(degrees), Exact { x, y }, "{degrees}");
        }
        for degrees in -800..800 {
            let (dir, angle) = (direction(f64::from(degrees)), f64::from(degrees).to_radians());
            assert!((dir.x - angle.cos()).abs() < 1e-12 && (dir.y - angle.sin()).abs() < 1e-12, "{degrees}");
        }
    }

    #[test]
    fn the_edges_form_a_set_square() {
        // At 0 degrees: long edge horizontal, tip 8 cm above the zero mark.
        let flat = pose(300.0, 400.0, 0.0);
        let ends = |edge| {
            let line = flat.edge(edge);
            (line.middle.along(line.dir, -line.half).rounded(), line.middle.along(line.dir, line.half).rounded())
        };
        let (left, right, tip) = (vec2(300.0 - HALF, 400.0), vec2(300.0 + HALF, 400.0), vec2(300.0, 400.0 - HALF));
        assert_eq!(ends(Edge::Long), (left, right));
        for (edge, from, to) in [(Edge::Left, left, tip), (Edge::Right, tip, right)] {
            let (a, b) = ends(edge);
            assert!(a.distance(from) < 1e-4 && b.distance(to) < 1e-4, "{edge:?}: {a:?} to {b:?}");
        }
        assert!((f64::from(LENGTH) - 160.0 * MM).abs() < 1e-4, "16 cm");
    }

    #[test]
    fn every_edge_catches_the_pen_beside_it() {
        for degrees in [0.0, 37.0, 45.0, 135.5, 200.0, 359.0] {
            let pose = pose(310.0, 420.0, degrees);
            for edge in Edge::ALL {
                for along in [-30.0, 0.0, 41.0] {
                    for (out, hit) in [(2.95, true), (0.0, true), (-1.45, true), (3.05, false), (-1.55, false), (6.0, false)] {
                        let expected = hit.then_some(edge);
                        assert_eq!(caught(&pose, beside(&pose, edge, along, out)), expected, "{degrees}: {edge:?} at {along}, {out}");
                    }
                }
            }
            // In the middle of the set square and far away the pen writes.
            assert_eq!(caught(&pose, beside(&pose, Edge::Long, 0.0, -30.0)), None);
            assert_eq!(caught(&pose, beside(&pose, Edge::Long, 0.0, 200.0)), None);
        }
    }

    #[test]
    fn around_a_corner_the_edge_that_faces_the_pen_catches() {
        let pose = pose(300.0, 400.0, 0.0);
        let corner = vec2(300.0 - HALF, 400.0);
        let mm = MM as f32;
        assert_eq!(caught(&pose, corner + vec2(0.0, 2.0 * mm)), Some(Edge::Long), "below the corner");
        assert_eq!(caught(&pose, corner + vec2(-2.0 * mm, 0.0)), Some(Edge::Left), "beside the corner");
        assert_eq!(caught(&pose, corner + vec2(-2.0 * mm, 2.5 * mm)), None, "3.2 mm from the corner");
        let tip = vec2(300.0, 400.0 - HALF);
        assert_eq!(caught(&pose, tip + vec2(-0.5, -2.0 * mm)), Some(Edge::Left));
        assert_eq!(caught(&pose, tip + vec2(0.5, -2.0 * mm)), Some(Edge::Right));
        assert_eq!(caught(&pose, tip + vec2(0.0, -3.1 * mm)), None);
    }

    #[test]
    fn the_reach_is_measured_on_the_screen() {
        let pose = pose(300.0, 400.0, 20.0);
        let p = beside(&pose, Edge::Long, 10.0, 5.0);
        assert!(catch(&pose, p, TRUE_SIZE, 1.0).is_none());
        assert!(catch(&pose, p, 0.5 * TRUE_SIZE, 1.0).is_some(), "2.5 mm on the screen when zoomed out");
        let p = beside(&pose, Edge::Long, 10.0, 1.0);
        assert!(catch(&pose, p, 4.0 * TRUE_SIZE, 1.0).is_none(), "4 mm on the screen when zoomed in");
    }

    #[test]
    fn numbers_without_meaning_catch_nothing() {
        let good = pose(300.0, 400.0, 0.0);
        let p = vec2(300.0, 401.0);
        assert!(catch(&good, p, TRUE_SIZE, 1.0).is_some());
        for bad in [f32::NAN, f32::INFINITY, f32::NEG_INFINITY] {
            for broken in [pose(bad, 400.0, 0.0), pose(300.0, bad, 0.0), pose(300.0, 400.0, bad)] {
                assert!(catch(&broken, p, TRUE_SIZE, 1.0).is_none());
                let (kept, bits) = snap(&page("setsquare-nan").view(), &broken, p, None, true, None);
                assert_eq!((kept.to_array().map(f32::to_bits), bits), (broken.to_array().map(f32::to_bits), 0));
            }
            assert!(catch(&good, vec2(bad, 401.0), TRUE_SIZE, 1.0).is_none());
            assert!(catch(&good, p, bad, 1.0).is_none());
            assert!(catch(&good, p, TRUE_SIZE, bad).is_none());
            assert_eq!(snap(&page("setsquare-nan").view(), &good, vec2(0.0, bad), None, true, None), (good, 0));
        }
        assert!(catch(&good, p, 0.0, 1.0).is_none() && catch(&good, p, -1.0, 1.0).is_none());
        // Out of the range of numbers: no guide the stroke session would refuse.
        let edge_of_numbers = pose(f32::MAX, 0.0, 0.0);
        assert!(catch(&edge_of_numbers, vec2(f32::MAX, 0.0), TRUE_SIZE, 1.0).is_none_or(|(_, g)| g.a.is_finite() && g.b.is_finite()));
        let (kept, _) = snap(&page("setsquare-max").view(), &edge_of_numbers, vec2(f32::MIN, f32::MAX), None, true, None);
        assert!(kept.is_finite());
    }

    #[test]
    fn the_guide_lies_half_a_stroke_width_outside() {
        for degrees in [0.0, 12.0, 45.0, 90.0, 211.0] {
            let pose = pose(300.0, 400.0, degrees);
            for edge in Edge::ALL {
                for width in [0.4, 1.8, 14.0] {
                    let (_, guide) = catch(&pose, beside(&pose, edge, 0.0, 0.5), TRUE_SIZE, width).expect("caught");
                    assert_eq!(guide.width, None, "the stroke keeps its width");
                    let line = pose.edge(edge);
                    for (end, corner) in [(guide.a, -line.half), (guide.b, line.half)] {
                        let rel = Exact::of(end).from(line.middle);
                        assert!((rel.dot(line.outward) - 0.5 * f64::from(width)).abs() < 1e-4, "{degrees}, {edge:?}, {width}");
                        assert!((rel.dot(line.dir) - corner).abs() < 1e-4, "from corner to corner");
                    }
                }
                // Widths the engine does not draw: the offset is that of the stroke it does draw.
                let offset = |width: f32| {
                    let (_, guide) = catch(&pose, beside(&pose, edge, 0.0, 0.5), TRUE_SIZE, width).expect("caught");
                    Exact::of(guide.a).from(pose.edge(edge).middle).dot(pose.edge(edge).outward)
                };
                assert!((offset(-3.0) - 0.025).abs() < 1e-4 && (offset(9_000.0) - 200.0).abs() < 1e-4);
            }
        }
    }

    #[test]
    fn edges_along_the_axes_are_exact() {
        let mut rng = Rng(3);
        for i in 0..2_000 {
            // Positions on the storage lattice and halfway between are where a last bit would show.
            let at = |v: f32| (v * 512.0).round() / 512.0;
            let pose = pose(at(rng.range(0.0, 900.0)), at(rng.range(0.0, 900.0)), 45.0 * (i % 8) as f32);
            for edge in Edge::ALL {
                let (_, guide) = catch(&pose, beside(&pose, edge, 3.0, 0.2), TRUE_SIZE, at(rng.range(0.3, 3.0))).expect("caught");
                match (i % 2 == 0, edge) {
                    (true, Edge::Long) | (false, Edge::Left | Edge::Right) => {
                        assert!(guide.a.x == guide.b.x || guide.a.y == guide.b.y, "{pose:?}, {edge:?}: {guide:?}");
                    }
                    _ => assert!(guide.a.x != guide.b.x && guide.a.y != guide.b.y),
                }
            }
        }
    }

    #[test]
    fn a_line_along_an_edge_is_straight_and_ends_at_the_corners() {
        let mut rng = Rng(8);
        for (degrees, edge, width) in [(37.0, Edge::Long, 1.4), (45.0, Edge::Left, 2.0), (90.0, Edge::Long, 0.7), (213.0, Edge::Right, 1.4)]
        {
            let page = page("setsquare-line");
            let pose = pose(280.0, 390.5, degrees);
            let (found, guide) = catch(&pose, beside(&pose, edge, -20.0, 2.0), TRUE_SIZE, width).expect("caught");
            assert_eq!(found, edge);
            let line = pose.edge(edge);
            let mut session = StrokeSession::new(page.clone(), Brush::Ballpoint, 0xFF00_0000, width, 1.0, 0, 7).expect("begin");
            session.set_guide(Some(guide)).expect("guide");
            // From one corner past the other, the hand up to 5 mm off the edge.
            let input: Vec<f32> = (0..10_000)
                .flat_map(|i| {
                    let along = line.half / MM * (f64::from(i) / 9_999.0 * 2.2 - 1.1);
                    let p = beside(&pose, edge, along, f64::from(rng.range(-5.0, 5.0)));
                    [p.x, p.y, 0.5, 0.0, i as f32 * 0.2]
                })
                .collect();
            for batch in input.chunks(35) {
                session.add(batch, batch.len() / 5, &[], 0).expect("add");
            }
            let (id, _) = session.end();
            let view = page.view();
            let stroke = view.elements[0].as_stroke().filter(|s| s.id == id).expect("stroke");
            let ideal = line.middle.along(line.outward, 0.5 * f64::from(width));
            let lattice = 1.0 / f64::from(quantum::POS);
            for sample in &stroke.samples {
                let off = Exact::of(sample.pos()).from(ideal).dot(line.outward);
                assert!(off.abs() <= lattice, "{degrees}, {edge:?}: {off} pt off the edge");
            }
            let (first, last) = (stroke.samples[0].pos(), stroke.samples[stroke.samples.len() - 1].pos());
            assert!(first.distance(guide.a) as f64 <= lattice && last.distance(guide.b) as f64 <= lattice, "corner to corner");
            if degrees == 90.0 || edge == Edge::Left {
                assert!(
                    stroke.samples.iter().all(|s| s.x == first.x) || stroke.samples.iter().all(|s| s.y == first.y),
                    "exactly along the axis"
                );
            }
            // The set square now knows the line at exactly the angle it was drawn at.
            assert_eq!(line_direction(stroke).map(|d| (d - f64::from(degrees)).rem_euclid(45.0)), Some(0.0), "{degrees}, {edge:?}");
        }
    }

    #[test]
    fn angles_catch_in_steps_of_15_degrees() {
        let page = page("setsquare-steps");
        for target in (0..360).step_by(15) {
            let target = target as f32;
            for off in [-1.45, -0.3, 0.0, 0.8, 1.45] {
                assert_eq!(turned(&page, target + off, false), (target, SNAP_ANGLE), "{target} + {off}");
            }
            for off in [-1.6, 1.6, 7.0] {
                let raw = (target + off).rem_euclid(360.0);
                assert_eq!(turned(&page, target + off, false), (raw, 0), "{target} + {off}");
            }
        }
    }

    #[test]
    fn the_full_turn_has_no_seam() {
        let page = page("setsquare-seam");
        assert_eq!(turned(&page, 359.0, false), (0.0, SNAP_ANGLE));
        assert_eq!(turned(&page, 719.5, false), (0.0, SNAP_ANGLE));
        assert_eq!(turned(&page, -0.4, true), (0.0, SNAP_ANGLE));
        assert_eq!(turned(&page, -1e-9, false), (0.0, SNAP_ANGLE));
        assert_eq!(turned(&page, 358.2, false), (358.2, 0));
        assert_eq!(turned(&page, -37.4, true), (323.0, 0));
        // Held at 0, whichever side the finger is on.
        for raw in [357.9, 2.1, 362.1, -2.1] {
            let (held, bits) = snap(&page.view(), &pose(0.0, 0.0, raw), Vec2::ZERO, None, false, Some(&pose(0.0, 0.0, 0.0)));
            assert_eq!((held.degrees, bits), (0.0, SNAP_ANGLE), "{raw}");
        }
    }

    #[test]
    fn letting_go_settles_on_a_whole_degree() {
        let page = page("setsquare-settle");
        assert_eq!(turned(&page, 37.4, false), (37.4, 0));
        assert_eq!(turned(&page, 37.4, true), (37.0, 0));
        assert_eq!(turned(&page, 37.6, true), (38.0, 0));
        assert_eq!(turned(&page, 46.0, true), (45.0, SNAP_ANGLE), "what catches wins");
        assert_eq!(turned(&page, 358.4, true), (358.0, 0));
    }

    #[test]
    fn the_pivot_stays_when_the_angle_is_corrected() {
        let page = page("setsquare-pivot");
        let raw = pose(300.0, 300.0, 31.0);
        let pivot = vec2(420.0, 260.0);
        // The pivot on the set square: distance along the long edge and above it.
        let mark = |pose: &Pose| {
            let line = pose.edge(Edge::Long);
            let rel = Exact::of(pivot).from(line.middle);
            (rel.dot(line.dir), rel.dot(line.outward))
        };
        for settle in [false, true] {
            let (snapped, bits) = snap(&page.view(), &raw, pivot, None, settle, None);
            assert_eq!((snapped.degrees, bits), (30.0, SNAP_ANGLE));
            let (before, after) = (mark(&raw), mark(&snapped));
            assert!((before.0 - after.0).abs() < 1e-3 && (before.1 - after.1).abs() < 1e-3, "{before:?} to {after:?}");
        }
        // Nothing to correct: not a bit changes.
        let free = pose(311.125, 77.7, 37.3);
        assert_eq!(snap(&page.view(), &free, pivot, None, false, None), (free, 0));
    }

    #[test]
    fn edges_catch_parallel_and_perpendicular_to_the_last_line() {
        let page = page("setsquare-parallel");
        let (a, b) = ray(-52.6, 150.0);
        add_line(&page, ShapeKind::Line, a, b, 10);
        // Parallel (127.4), perpendicular (37.4) and with a leg in either position (82.4, 172.4).
        for target in [37.4, 82.4, 127.4, 172.4, 217.4, 307.4] {
            for off in [-1.2, 0.0, 1.2] {
                let (degrees, bits) = turned(&page, target + off, true);
                assert!((degrees - target).abs() < 1e-3 && bits == SNAP_LINE, "{target} + {off}: {degrees}, {bits}");
            }
            assert_eq!(turned(&page, target + 1.7, false).1 & SNAP_LINE, 0);
        }
        // An arrow is a line as well; the newer one counts.
        let (a, b) = ray(20.0, 90.0);
        let arrow = add_line(&page, ShapeKind::Arrow, a, b, 20);
        assert_eq!(turned(&page, 19.0, false), (20.0, SNAP_LINE));
        assert_eq!(turned(&page, 38.0, false), (38.0, 0));
        // At one of the angles anyway: both.
        let (a, b) = ray(60.0, 90.0);
        add_line(&page, ShapeKind::Line, a, b, 30);
        assert_eq!(turned(&page, 61.0, false), (60.0, SNAP_ANGLE | SNAP_LINE));
        // Undo brings the older line back, whatever the order of the elements is.
        page.undo().expect("step");
        page.select_ids(&[arrow]);
        page.selection_reorder(false);
        assert_eq!(turned(&page, 19.0, false), (20.0, SNAP_LINE));
        page.remove_element(arrow);
        assert_eq!(turned(&page, 38.0, false).1, SNAP_LINE);
    }

    #[test]
    fn only_lines_count_as_lines() {
        let page = page("setsquare-lines");
        let (a, b) = ray(20.0, 60.0);
        add_stroke(&page, Brush::Fountain, line_samples(a, b, 2.0), 10);
        assert_eq!(turned(&page, 21.0, false), (20.0, SNAP_LINE), "a stroke drawn along the set square");
        // Newer, but no lines: text, a wobbly underline, a dash, a highlighted row, a rectangle, a
        // dot, a cut piece with a corner and an image.
        let mut rng = Rng(4);
        let mut time = 20;
        for samples in handwriting(vec2(50.0, 400.0), 14.0, 40, &mut rng) {
            time += 1;
            add_stroke(&page, Brush::Fountain, samples, time);
        }
        let (a, b) = ray(5.0, 100.0);
        let wobble = |i: usize| vec2(0.0, 0.3 * (i as f32 * 0.4).sin());
        let underline: Vec<Sample> = (0..=50).filter_map(|i| Sample::at(a.lerp(b, i as f32 / 50.0) + wobble(i))).collect();
        add_stroke(&page, Brush::Ballpoint, underline, 100);
        add_stroke(&page, Brush::Ballpoint, line_samples(a, a.lerp(b, 0.2), 2.0), 101);
        add_stroke(&page, Brush::Highlighter, line_samples(a, b, 2.0), 102);
        let corners = [vec2(0.0, 0.0), vec2(90.0, 8.0), vec2(82.0, 98.0), vec2(-8.0, 90.0)];
        let rectangle = ShapeMeta { kind: ShapeKind::Rectangle, points: corners.to_vec() };
        page.add_stroke(|id| {
            Stroke::new(StrokeData {
                created_ms: 103,
                shape: Some(rectangle.clone()),
                ..stroke_data(id, Brush::Shape, 1.0, shape_samples(&rectangle))
            })
        });
        add_stroke(&page, Brush::Shape, corners[..3].iter().filter_map(|p| Sample::at(*p)).collect(), 104);
        add_stroke(&page, Brush::Felt, vec![Sample::at(a).expect("finite")], 105);
        add_line(&page, ShapeKind::Line, a, a, 106);
        page.add_box(kind::IMAGE, crate::geom::Affine::IDENTITY, 50.0, 5.0, "{}".into(), 107).expect("box");
        assert_eq!(turned(&page, 21.0, false), (20.0, SNAP_LINE));
        // Back and forth along an edge is still a line.
        let (a, b) = ray(41.0, 80.0);
        let mut there_and_back = line_samples(a.lerp(b, 0.4), b, 2.0);
        there_and_back.extend(line_samples(b, a, 2.0));
        add_stroke(&page, Brush::Pencil, there_and_back, 200);
        assert_eq!(turned(&page, 40.0, false), (41.0, SNAP_LINE));
    }

    #[test]
    fn parallels_of_parallels_do_not_drift() {
        let page = page("setsquare-drift");
        let mut degrees = 37.0;
        for i in 0..200 {
            let pose = pose(300.0 + 0.37 * i as f32, 300.0, degrees);
            let (_, guide) = catch(&pose, beside(&pose, Edge::Long, 0.0, 0.0), TRUE_SIZE, 1.3).expect("caught");
            let short = guide.a.lerp(guide.b, 0.07);
            add_stroke(&page, Brush::Ballpoint, line_samples(guide.a, short, 1.0), i);
            degrees = turned(&page, degrees + if i % 2 == 0 { 0.9 } else { -0.9 }, true).0;
            assert_eq!(degrees, 37.0, "line {i}");
        }
    }

    /// 5 mm squares whose lines do not start at the edge of the paper.
    fn squares() -> PaperGrid {
        PaperGrid::from_array([7.0, 3.0, 14.17, 14.17])
    }

    #[test]
    fn edges_along_the_axes_catch_printed_lines() {
        let page = page("setsquare-grid");
        let (grid, mm) = (squares(), MM as f32);
        let line_y = 3.0 + 14.17 * 20.0;
        let line_x = 7.0 + 14.17 * 21.0;
        let at = |x: f32, y: f32, degrees: f32| snap(&page.view(), &pose(x, y, degrees), vec2(x, y), Some(&grid), false, None);
        // The long edge lies on a horizontal line; along it the set square stays where it is.
        for off in [-1.15 * mm, 0.5, 1.15 * mm] {
            let (snapped, bits) = at(301.0, line_y + off, 0.4);
            assert_eq!(bits, SNAP_ANGLE | SNAP_GRID);
            assert!((snapped.zero.y - line_y).abs() < 1e-3 && snapped.zero.x == 301.0, "{off}: {snapped:?}");
        }
        assert_eq!(at(301.0, line_y + 1.25 * mm, 0.0), (pose(301.0, line_y + 1.25 * mm, 0.0), SNAP_ANGLE));
        // Upright it catches a vertical line.
        for degrees in [90.0, 270.0] {
            let (snapped, bits) = at(line_x - 1.0, 222.0, degrees);
            assert_eq!(bits, SNAP_ANGLE | SNAP_GRID);
            assert!((snapped.zero.x - line_x).abs() < 1e-3 && snapped.zero.y == 222.0);
        }
        // At 45 degrees the legs lie along the axes, and both catch.
        let mut found = 0;
        for i in 0..200 {
            let raw = pose(300.0 + 0.37 * i as f32, 300.0 + 0.53 * i as f32, 45.0);
            let (snapped, bits) = snap(&page.view(), &raw, raw.zero, Some(&grid), false, None);
            let (left, right) = (snapped.edge(Edge::Left).middle, snapped.edge(Edge::Right).middle);
            let on = |v: f64, line: Option<f64>| (v - line.expect("grid")).abs() < 1e-3;
            if on(left.y, grid.near_y(left.y)) && on(right.x, grid.near_x(right.x)) {
                found += 1;
                assert_eq!(bits, SNAP_ANGLE | SNAP_GRID);
            }
            assert!(f64::from(snapped.zero.distance(raw.zero)) <= 1.2 * MM * 2f64.sqrt() + 1e-3);
        }
        // Each direction catches on 2 * 1.2 of 5 mm.
        assert!((30..=62).contains(&found), "{found} of 200");
        // Any other angle runs across the lines.
        assert_eq!(at(301.0, line_y + 0.5, 30.0).1, SNAP_ANGLE);
        assert_eq!(at(301.0, line_y + 0.5, 3.0).1, 0);
    }

    #[test]
    fn ruled_paper_has_lines_in_one_direction() {
        let page = page("setsquare-ruled");
        let ruled = PaperGrid::from_array([0.0, 76.5, 0.0, 25.5]);
        let snapped = |p: Pose, grid: &PaperGrid| snap(&page.view(), &p, p.zero, Some(grid), false, None);
        assert_eq!(snapped(pose(200.0, 126.0, 0.0), &ruled), (pose(200.0, 127.5, 0.0), SNAP_ANGLE | SNAP_GRID));
        assert_eq!(snapped(pose(200.0, 126.0, 90.0), &ruled), (pose(200.0, 126.0, 90.0), SNAP_ANGLE), "no vertical lines");
        // Grids without meaning are no grids.
        for bad in [[0.0; 4], [0.0, 0.0, -5.0, -5.0], [f32::NAN, f32::NAN, 5.0, 5.0], [0.0, 0.0, f32::NAN, f32::INFINITY]] {
            let raw = pose(200.0, 126.0, 0.0);
            assert_eq!(snapped(raw, &PaperGrid::from_array(bad)), (raw, SNAP_ANGLE), "{bad:?}");
        }
    }

    /// Follows a finger and counts how often the catch changes.
    fn changes(page: &Page, grid: Option<&PaperGrid>, path: impl Iterator<Item = Pose>) -> usize {
        let mut shown: Option<(Pose, u32)> = None;
        let mut count = 0;
        for raw in path {
            let next = snap(&page.view(), &raw, raw.zero, grid, false, shown.as_ref().map(|(pose, _)| pose));
            // Something else has caught, or another printed line.
            if shown.is_some_and(|(pose, bits)| bits != next.1 || (bits & SNAP_GRID != 0 && pose.zero.distance(next.0.zero) > 1.0)) {
                count += 1;
            }
            shown = Some(next);
        }
        count
    }

    #[test]
    fn a_trembling_finger_does_not_flicker_at_a_threshold() {
        let page = page("setsquare-tremble");
        let (a, b) = ray(38.2, 150.0);
        add_line(&page, ShapeKind::Line, a, b, 10);
        let mut rng = Rng(12);
        // Slowly over every threshold there is, trembling by 0.3 degrees.
        let mut slow = |from: f32, to: f32| {
            let path: Vec<Pose> =
                (0..6_000).map(|i| pose(300.0, 300.0, from + (to - from) * i as f32 / 6_000.0 + rng.range(-0.3, 0.3))).collect();
            path.into_iter()
        };
        // Caught and let go: 45 + 38.2 + 60, each once.
        assert_eq!(changes(&page, None, slow(33.0, 65.0)), 6);
        assert_eq!(changes(&page, None, slow(65.0, 33.0)), 6);

        // Over printed lines, trembling by 0.2 mm: from one line over four others to the sixth.
        let mut slow = |distance: f32| {
            let path: Vec<Pose> =
                (0..6_000).map(|i| pose(300.0, 300.0 + distance * i as f32 / 6_000.0 + rng.range(-0.55, 0.55), 0.0)).collect();
            path.into_iter()
        };
        assert_eq!(changes(&page, Some(&squares()), slow(5.0 * 14.17)), 10);
        // On millimetre paper something always catches, and it moves on line by line.
        let millimetres = PaperGrid::from_array([0.0, 0.0, 2.835, 2.835]);
        let count = changes(&page, Some(&millimetres), slow(20.0 * 2.835));
        assert!((19..=21).contains(&count), "{count} changes on 20 lines");
    }

    #[test]
    fn what_has_caught_lets_go_later() {
        let page = page("setsquare-hold");
        let after = |raw: f32, shown: f32| {
            snap(&page.view(), &pose(0.0, 0.0, raw), Vec2::ZERO, None, false, Some(&pose(0.0, 0.0, shown))).0.degrees
        };
        assert_eq!(after(32.0, 32.4), 32.0, "too far to catch");
        assert_eq!(after(32.0, 30.0), 30.0, "but it still holds");
        assert_eq!(after(32.3, 30.0), 32.3);
        assert_eq!(after(32.0, 45.0), 32.0, "another angle does not hold here");
        assert_eq!(after(32.0, f32::NAN), 32.0, "nothing was shown");
        // Between two targets close to each other the nearer one wins in the end.
        let (a, b) = ray(30.6, 150.0);
        add_line(&page, ShapeKind::Line, a, b, 10);
        assert_eq!(after(30.4, 30.0), 30.0);
        assert!((after(30.5, 30.0) - 30.6).abs() < 1e-3, "past the middle by a quarter of the distance");
        let line = after(30.5, 30.0);
        assert_eq!(after(30.2, line), line);
        assert_eq!(after(30.1, line), 30.0);
    }

    #[test]
    fn a_large_board_is_no_problem() {
        let page = page("setsquare-board");
        let pose = pose(-250_000.0, 310_000.0, 45.0);
        for edge in Edge::ALL {
            let (found, guide) = catch(&pose, beside(&pose, edge, 5.0, 1.0), TRUE_SIZE, 2.0).expect("caught");
            assert_eq!(found, edge);
            assert!((guide.a.distance(guide.b) - 2.0 * pose.edge(edge).half as f32).abs() < 0.1);
        }
        let (snapped, bits) = snap(&page.view(), &pose, pose.zero, Some(&squares()), true, None);
        assert_eq!((snapped.degrees, bits & SNAP_ANGLE), (45.0, SNAP_ANGLE));
        assert!(snapped.zero.distance(pose.zero) < 5.0);
    }

    #[test]
    #[ignore = "benchmark: cargo test -p bn-core --release -- --ignored --nocapture bench"]
    fn bench_set_square() {
        let page = page("setsquare-bench");
        let mut rng = Rng(21);
        let (a, b) = ray(20.0, 200.0);
        add_line(&page, ShapeKind::Line, a, b, 1);
        let mut count = 0;
        while count < 20_000 {
            for samples in handwriting(vec2(40.0, 14.0 + (count / 60 % 60) as f32 * 14.0), 6.0, 60, &mut rng) {
                add_stroke(&page, Brush::Fountain, samples, 2 + count);
                count += 1;
            }
        }
        let view = page.view();
        let time = |what: &str, mut call: Box<dyn FnMut(f32) -> u32>| {
            let start = std::time::Instant::now();
            for i in 0..2_000 {
                std::hint::black_box(call(i as f32 * 0.1));
            }
            println!("{what}: {:.2} us", start.elapsed().as_secs_f64() * 1e6 / 2_000.0);
        };
        let grid = squares();
        time(
            "setSquareCatch",
            Box::new(|i| catch(&pose(300.0, 300.0, i), vec2(300.0, 302.0), TRUE_SIZE, 1.4).map_or(0, |(edge, _)| edge as u32)),
        );
        let empty = page_view_of(&view, 0);
        time("setSquareSnap, empty page", Box::new(|i| snap(&empty, &pose(300.0, 300.0, i), Vec2::ZERO, Some(&grid), false, None).1));
        time(
            "setSquareSnap, 20,000 strokes above the last line",
            Box::new(|i| snap(&view, &pose(300.0, 300.0, i), Vec2::ZERO, Some(&grid), false, None).1),
        );
    }

    /// The view with only its first `count` elements.
    fn page_view_of(view: &PageView, count: usize) -> PageView {
        PageView { elements: view.elements.iter().take(count).cloned().collect(), selection: view.selection.clone(), replay: None }
    }
}
