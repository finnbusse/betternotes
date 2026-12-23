//! Shape construction: from the parametric description to the polyline that is stored and
//! drawn, plus the interactive adjustment of a shape while the pen is still down.

use std::f32::consts::{FRAC_PI_2, TAU};

use crate::geom::{vec2, Affine, Rect, Vec2};
use crate::model::{quantum, Sample, ShapeKind, ShapeMeta};

/// Largest deviation of the ellipse polyline from the true ellipse, in pt.
const ELLIPSE_TOLERANCE: f32 = 0.01;
/// Half opening angle of an arrow head in radians.
const ARROW_HEAD_ANGLE: f32 = 0.5;
/// Directions a line snaps to while it follows the pen (15°), and how close it must be (4°).
const LINE_SNAP_STEP: f32 = TAU / 24.0;
const LINE_SNAP_RANGE: f32 = 0.07;
/// Rotations smaller than this (4°) are ignored while a shape follows the pen.
const ROTATION_DEAD_ZONE: f32 = 0.07;

/// The two barb end points of an arrow head at `tip` for a shaft starting at `from`.
pub fn arrow_head(from: Vec2, tip: Vec2, barb: f32) -> [Vec2; 2] {
    let back = (from - tip).normalized();
    [tip + back.rotated(ARROW_HEAD_ANGLE) * barb, tip + back.rotated(-ARROW_HEAD_ANGLE) * barb]
}

/// Default barb length for a shaft of the given length.
pub fn default_barb(shaft: f32) -> f32 {
    (0.25 * shaft).clamp(4.0, 18.0).min(shaft)
}

/// A line or arrow from `from` to `to`.
pub fn line_shape(kind: ShapeKind, from: Vec2, to: Vec2) -> ShapeMeta {
    let mut points = vec![from, to];
    if kind == ShapeKind::Arrow {
        points.extend(arrow_head(from, to, default_barb(from.distance(to))));
    }
    ShapeMeta { kind, points }
}

/// The vertices of the polyline that draws the shape. Closed shapes end on their first vertex.
pub fn shape_polyline(shape: &ShapeMeta) -> Vec<Vec2> {
    let p = &shape.points;
    match (shape.kind, p.len()) {
        (ShapeKind::Arrow, 4) => vec![p[0], p[1], p[2], p[1], p[3]],
        (ShapeKind::Ellipse, 3) => {
            let (center, u, v) = (p[0], p[1] - p[0], p[2] - p[0]);
            let radius = u.length().max(v.length()).max(ELLIPSE_TOLERANCE);
            let step = 2.0 * (1.0 - (ELLIPSE_TOLERANCE / radius).min(0.5)).acos();
            let n = ((TAU / step).ceil() as usize).clamp(24, 720);
            let mut points: Vec<Vec2> = (0..n)
                .map(|i| {
                    let (sin, cos) = (i as f32 * TAU / n as f32).sin_cos();
                    center + u * cos + v * sin
                })
                .collect();
            points.push(points[0]);
            points
        }
        (ShapeKind::Rectangle | ShapeKind::Triangle | ShapeKind::Polygon, n) if n >= 3 => {
            let mut points = p.clone();
            points.push(p[0]);
            points
        }
        // Lines, and descriptions with an unexpected number of points: connect what is there.
        _ => p.clone(),
    }
}

/// The stored samples of a shape stroke: its polyline on the storage lattice.
pub fn shape_samples(shape: &ShapeMeta) -> Vec<Sample> {
    let mut samples: Vec<Sample> = shape_polyline(shape).into_iter().filter_map(Sample::at).collect();
    // Closed shapes must end exactly where they start, also after snapping to the lattice.
    if samples.len() > 3 && shape.kind != ShapeKind::Line && shape.kind != ShapeKind::Arrow {
        let first = samples[0];
        if let Some(last) = samples.last_mut() {
            *last = first;
        }
    }
    samples
}

/// Maps the key points of a shape through an affine transform. All shape kinds are closed
/// under affine maps (an ellipse stays an ellipse given by conjugate radii). Like the samples,
/// no point ends up farther out than ink can be stored.
pub fn transform_shape(shape: &ShapeMeta, matrix: &Affine) -> ShapeMeta {
    let mapped = |p: &Vec2| {
        let p = matrix.apply(*p);
        vec2(quantum::storable(p.x), quantum::storable(p.y))
    };
    ShapeMeta { kind: shape.kind, points: shape.points.iter().map(mapped).collect() }
}

/// The shape of `kind` spanned from `first` to `latest` (drag-to-create of the shape tool):
/// lines connect the two points, everything else fills their bounding box.
pub fn spanned_shape(kind: ShapeKind, first: Vec2, latest: Vec2) -> ShapeMeta {
    let area = Rect::from_corners(first, latest);
    let center = area.center();
    let (rx, ry) = (area.width() * 0.5, area.height() * 0.5);
    let points = match kind {
        ShapeKind::Line | ShapeKind::Arrow => return line_shape(kind, first, latest),
        ShapeKind::Rectangle => vec![vec2(area.l, area.t), vec2(area.r, area.t), vec2(area.r, area.b), vec2(area.l, area.b)],
        ShapeKind::Ellipse => vec![center, center + vec2(rx, 0.0), center + vec2(0.0, ry)],
        ShapeKind::Triangle => vec![vec2(center.x, area.t), vec2(area.r, area.b), vec2(area.l, area.b)],
        ShapeKind::Polygon => {
            // A pentagon standing on its base, stretched to touch the box on all sides.
            let unit: Vec<Vec2> = (0..5).map(|i| vec2(1.0, 0.0).rotated(i as f32 * TAU / 5.0 - FRAC_PI_2)).collect();
            let bounds = Rect::from_points(unit.iter().copied());
            unit.iter()
                .map(|p| {
                    vec2(
                        area.l + (p.x - bounds.l) / bounds.width() * area.width(),
                        area.t + (p.y - bounds.t) / bounds.height() * area.height(),
                    )
                })
                .collect()
        }
    };
    ShapeMeta { kind, points }
}

/// A recognised shape that keeps following the pen until it is lifted.
#[derive(Clone, Debug)]
pub struct ShapeDraft {
    base: ShapeMeta,
    center: Vec2,
    /// Pen position at the moment of recognition.
    anchor: Vec2,
    current: ShapeMeta,
}

impl ShapeDraft {
    /// Starts following the pen, which is at `pen` right now.
    pub fn new(shape: ShapeMeta, pen: Vec2) -> ShapeDraft {
        let center = match shape.kind {
            ShapeKind::Ellipse => shape.points.first().copied().unwrap_or(pen),
            _ => {
                let corners = &shape.points[..shape.points.len().min(if shape.kind == ShapeKind::Arrow { 2 } else { usize::MAX })];
                corners.iter().fold(Vec2::ZERO, |acc, p| acc + *p) * (1.0 / corners.len().max(1) as f32)
            }
        };
        ShapeDraft { current: shape.clone(), base: shape, center, anchor: pen }
    }

    /// The shape as adjusted so far.
    pub fn shape(&self) -> &ShapeMeta {
        &self.current
    }

    /// Adjusts the shape to the pen position. A line keeps its start and its end follows the
    /// pen, snapping gently to multiples of 15°. Other shapes scale uniformly and rotate about
    /// their centre by the motion of the pen relative to where it was at recognition.
    pub fn follow(&mut self, pen: Vec2) {
        if !pen.is_finite() {
            return;
        }
        match self.base.kind {
            ShapeKind::Line | ShapeKind::Arrow => {
                let start = self.base.points[0];
                let delta = pen - start;
                if delta.length() < 1.0 {
                    return;
                }
                let angle = delta.angle();
                let snapped = (angle / LINE_SNAP_STEP).round() * LINE_SNAP_STEP;
                let end = if (angle - snapped).abs() <= LINE_SNAP_RANGE {
                    let dir = vec2(1.0, 0.0).rotated(snapped);
                    start + dir * delta.dot(dir)
                } else {
                    pen
                };
                self.current = line_shape(self.base.kind, start, end);
            }
            _ => {
                let (from, to) = (self.anchor - self.center, pen - self.center);
                if from.length() < 2.0 || to.length() < 0.5 {
                    return;
                }
                let scale = (to.length() / from.length()).clamp(0.05, 50.0);
                let mut turn = to.angle() - from.angle();
                turn = (turn + std::f32::consts::PI).rem_euclid(TAU) - std::f32::consts::PI;
                let turn = turn.signum() * (turn.abs() - ROTATION_DEAD_ZONE).max(0.0);
                self.current = transform_shape(&self.base, &Affine::scale_rotate_about(self.center, scale, turn));
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn close(a: Vec2, b: Vec2) -> bool {
        a.distance(b) < 1e-3
    }

    #[test]
    fn polylines_of_all_kinds() {
        let line = line_shape(ShapeKind::Line, vec2(0.0, 0.0), vec2(40.0, 0.0));
        assert_eq!(shape_polyline(&line), [vec2(0.0, 0.0), vec2(40.0, 0.0)]);

        let arrow = line_shape(ShapeKind::Arrow, vec2(0.0, 0.0), vec2(40.0, 0.0));
        let path = shape_polyline(&arrow);
        assert_eq!(path.len(), 5);
        assert_eq!((path[1], path[3]), (vec2(40.0, 0.0), vec2(40.0, 0.0)));
        assert!(path[2].x < 40.0 && path[4].x < 40.0 && path[2].y * path[4].y < 0.0, "barbs point back on both sides");
        assert!((path[2].distance(path[1]) - 10.0).abs() < 1e-3);

        let rect = spanned_shape(ShapeKind::Rectangle, vec2(10.0, 30.0), vec2(0.0, 0.0));
        let path = shape_polyline(&rect);
        assert_eq!(path.len(), 5);
        assert_eq!(path[0], path[4]);
        assert_eq!(Rect::from_points(path), Rect { l: 0.0, t: 0.0, r: 10.0, b: 30.0 });

        let ellipse = spanned_shape(ShapeKind::Ellipse, vec2(0.0, 0.0), vec2(200.0, 100.0));
        let path = shape_polyline(&ellipse);
        assert!(path.len() > 150 && path.len() <= 721, "{} vertices", path.len());
        for p in &path {
            let (x, y) = ((p.x - 100.0) / 100.0, (p.y - 50.0) / 50.0);
            assert!((x * x + y * y - 1.0).abs() < 1e-4);
        }
        let samples = shape_samples(&ellipse);
        assert_eq!(samples.first(), samples.last());
        let small = shape_polyline(&spanned_shape(ShapeKind::Ellipse, vec2(0.0, 0.0), vec2(4.0, 4.0)));
        assert!(small.len() < path.len() / 3);

        let triangle = shape_polyline(&spanned_shape(ShapeKind::Triangle, vec2(0.0, 0.0), vec2(20.0, 10.0)));
        assert_eq!(triangle, [vec2(10.0, 0.0), vec2(20.0, 10.0), vec2(0.0, 10.0), vec2(10.0, 0.0)]);
        let pentagon = spanned_shape(ShapeKind::Polygon, vec2(0.0, 0.0), vec2(20.0, 10.0));
        assert_eq!(pentagon.points.len(), 5);
        let bounds = Rect::from_points(pentagon.points.iter().copied());
        assert!(close(vec2(bounds.l, bounds.t), vec2(0.0, 0.0)) && close(vec2(bounds.r, bounds.b), vec2(20.0, 10.0)));
        // Odd descriptions degrade to a plain polyline.
        let odd = ShapeMeta { kind: ShapeKind::Ellipse, points: vec![vec2(1.0, 1.0), vec2(2.0, 2.0)] };
        assert_eq!(shape_polyline(&odd).len(), 2);
    }

    #[test]
    fn transformed_ellipse_stays_exact() {
        let ellipse = spanned_shape(ShapeKind::Ellipse, vec2(0.0, 0.0), vec2(20.0, 10.0));
        let shear = Affine { a: 1.0, b: 0.3, c: 0.5, d: 2.0, tx: 7.0, ty: -3.0 };
        let direct: Vec<Vec2> = shape_polyline(&ellipse).iter().map(|p| shear.apply(*p)).collect();
        let via_meta = shape_polyline(&transform_shape(&ellipse, &shear));
        // Same curve (vertex counts may differ): every transformed vertex lies on the new polyline.
        for p in direct {
            let d = via_meta.windows(2).map(|w| crate::geom::dist_sq_point_segment(p, w[0], w[1])).fold(f32::INFINITY, f32::min);
            assert!(d.sqrt() < 0.02);
        }
    }

    #[test]
    fn line_follows_the_pen_with_gentle_snapping() {
        let mut draft = ShapeDraft::new(line_shape(ShapeKind::Line, vec2(0.0, 0.0), vec2(50.0, 5.0)), vec2(50.0, 5.0));
        draft.follow(vec2(100.0, 3.0)); // 1.7° from horizontal: snaps
        assert!(close(draft.shape().points[1], vec2(100.0, 0.0)), "{:?}", draft.shape().points[1]);
        draft.follow(vec2(100.0, 14.0)); // 8°: between snap directions, follows freely
        assert_eq!(draft.shape().points, [vec2(0.0, 0.0), vec2(100.0, 14.0)]);
        draft.follow(vec2(71.0, 70.0)); // close to 45°
        let end = draft.shape().points[1];
        assert!((end.x - end.y).abs() < 1e-3 && (end.x - 70.5).abs() < 0.1);
        draft.follow(vec2(0.2, 0.2)); // too close to the start: ignored
        assert_eq!(draft.shape().points[1], end);

        let mut arrow = ShapeDraft::new(line_shape(ShapeKind::Arrow, vec2(0.0, 0.0), vec2(50.0, 0.0)), vec2(50.0, 0.0));
        arrow.follow(vec2(0.0, 80.0));
        let points = &arrow.shape().points;
        assert_eq!(points.len(), 4);
        assert!(close(points[1], vec2(0.0, 80.0)) && points[2].y < 80.0 && points[3].y < 80.0, "head follows the tip");
    }

    #[test]
    fn closed_shapes_scale_and_rotate_about_their_centre() {
        let square = spanned_shape(ShapeKind::Rectangle, vec2(-10.0, -10.0), vec2(10.0, 10.0));
        let mut draft = ShapeDraft::new(square.clone(), vec2(10.0, 0.0));
        draft.follow(vec2(20.0, 0.0));
        assert!(close(draft.shape().points[0], vec2(-20.0, -20.0)), "twice the size");
        draft.follow(vec2(20.0, 1.0)); // 2.9°: within the dead zone, no rotation
        assert!((draft.shape().points[0].y - draft.shape().points[1].y).abs() < 1e-3);
        draft.follow(vec2(0.0, 10.0)); // a quarter turn minus the dead zone
        let top = draft.shape().points[1] - draft.shape().points[0];
        assert!((top.angle() - (FRAC_PI_2 - ROTATION_DEAD_ZONE)).abs() < 1e-3);
        draft.follow(vec2(f32::NAN, 0.0));
        draft.follow(vec2(0.1, 0.1)); // at the centre: ignored
        assert!((draft.shape().points[1] - draft.shape().points[0]).length() > 19.0);

        let ellipse = spanned_shape(ShapeKind::Ellipse, vec2(0.0, 0.0), vec2(40.0, 20.0));
        let mut draft = ShapeDraft::new(ellipse, vec2(40.0, 10.0));
        draft.follow(vec2(30.0, 10.0));
        assert!(close(draft.shape().points[0], vec2(20.0, 10.0)) && close(draft.shape().points[1], vec2(30.0, 10.0)));
    }
}
