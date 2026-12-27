//! Changing a finished shape at its corners (`NativeEngine.shapePoints`, `shapeSnap`,
//! `shapeOutline`, `shapeSetPoints`).
//!
//! Lines, arrows, triangles and polygons are stored with their corners, whichever version drew
//! them, so a corner can be moved and the shape built again. `with_corners` is the only place
//! that does it: the outline shown while a corner is dragged and the stroke that is stored come
//! from the same data. Rectangles and ellipses are not edited here, moving one of their points
//! alone would make something else of them.
//!
//! A dragged corner catches where the shape becomes regular (an angle of the line, a right
//! angle at the corner or at one next to it, equal sides) and at the printed grid, by the same
//! rules as the set square ([`crate::snapping`]).

use std::sync::Arc;

use super::construct::{arrow_head, default_barb, line_shape, shape_samples};
use crate::error::{EngineError, Result};
use crate::geom::{dvec2, vec2, DVec2, Rect, Vec2};
use crate::model::{quantum, Brush, Element, Sample, ShapeKind, ShapeMeta, Stroke, StrokeData};
use crate::page::{Page, DIRTY_MARGIN};
use crate::snapping::{nearest, Catch, PaperGrid, Target, MM};
use crate::stroke;

/// The line runs at a multiple of 15 degrees (`NativeEngine.CORNER_ANGLE`).
pub const CORNER_ANGLE: u32 = 1;
/// Right angle at the corner (`NativeEngine.CORNER_RIGHT_ANGLE`).
pub const CORNER_RIGHT_ANGLE: u32 = 2;
/// Both sides at the corner have the same length (`NativeEngine.CORNER_EQUAL_SIDES`).
pub const CORNER_EQUAL_SIDES: u32 = 4;
/// The corner lies on the printed grid (`NativeEngine.CORNER_GRID`).
pub const CORNER_GRID: u32 = 8;
/// Right angle at the corner before (`NativeEngine.CORNER_RIGHT_BEFORE`).
pub const CORNER_RIGHT_BEFORE: u32 = 16;
/// Right angle at the corner after (`NativeEngine.CORNER_RIGHT_AFTER`).
pub const CORNER_RIGHT_AFTER: u32 = 32;

/// Angles to the page at which a line catches (degrees).
const ANGLE_STEP: f64 = 15.0;
/// Reach of the angles, in degrees.
const ANGLE_REACH: f64 = 3.0;
/// How many degrees further they hold: as far as a hand trembling by 0.5 mm turns the sides at
/// the corner, within these limits. Two steps of a line stay apart.
const ANGLE_HOLD: (f64, f64) = (1.0, 3.0);
const TREMBLE: f64 = 0.5 * MM;
/// Reach of the printed grid, in pt.
const GRID_CATCH: Catch = Catch { reach: 1.5 * MM, hold: 0.6 * MM };
/// When the shape and the grid both catch, the nearer one wins; what holds the corner counts as
/// this much nearer (pt).
const NEARER: Catch = Catch { reach: f64::INFINITY, hold: 0.6 * MM };
/// The corner lies on a target when it is this close to it, in pt.
const ON_TARGET: f64 = 0.01;
/// Sides shorter than this (pt) have no direction worth catching.
const MIN_SIDE: f64 = 2.0;

/// The corners of a shape that can be moved, `None` when it is not edited by its corners.
fn corners(shape: &ShapeMeta) -> Option<&[Vec2]> {
    let points = shape.points.as_slice();
    match (shape.kind, points.len()) {
        (ShapeKind::Line, 2) | (ShapeKind::Triangle, 3) | (ShapeKind::Polygon, 3..) => Some(points),
        (ShapeKind::Arrow, 4) => Some(&points[..2]),
        _ => None,
    }
}

/// The arrow `points` (start, tip and two barbs) with other ends. Its head keeps its size
/// relative to the usual one, so nothing jumps when a large or scaled arrow is touched.
fn moved_arrow(points: &[Vec2], from: Vec2, tip: Vec2) -> ShapeMeta {
    let mut arrow = line_shape(ShapeKind::Arrow, from, tip);
    let drawn = 0.5 * (points[1].distance(points[2]) + points[1].distance(points[3]));
    let size = drawn / default_barb(points[0].distance(points[1]));
    // Not for the usual head, and not when the arrow was too small to tell.
    if size.is_finite() && drawn >= 0.25 && (size - 1.0).abs() > 1e-3 {
        let shaft = from.distance(tip);
        let head = arrow_head(from, tip, (default_barb(shaft) * size).min(shaft));
        arrow.points.truncate(2);
        arrow.points.extend(head);
    }
    arrow
}

/// The stroke with its corners at `coords` (`x, y` pairs). `None` when the stroke has no corners
/// to move, their number is another one or a coordinate is not finite. Corners that do not
/// leave their place on the storage lattice give back the stroke as it is.
fn with_corners(stroke: &StrokeData, coords: &[f32]) -> Option<StrokeData> {
    let shape = stroke.shape.as_ref()?;
    let old = corners(shape)?;
    if coords.len() != 2 * old.len() || !coords.iter().all(|v| v.is_finite()) {
        return None;
    }
    let new: Vec<Vec2> = coords.chunks_exact(2).map(|p| vec2(quantum::storable(p[0]), quantum::storable(p[1]))).collect();
    if old.iter().zip(&new).all(|(a, b)| Sample::at(*a) == Sample::at(*b)) {
        return Some(stroke.clone());
    }
    let shape = match shape.kind {
        ShapeKind::Arrow => moved_arrow(&shape.points, new[0], new[1]),
        kind => ShapeMeta { kind, points: new },
    };
    Some(StrokeData { samples: shape_samples(&shape), shape: Some(shape), ..stroke.clone() })
}

/// A place where the shape becomes regular, as seen from a corner next to it.
struct Place {
    at: DVec2,
    /// Degrees the corner is off it.
    off: f64,
    /// Degrees by which `off` changes at most when the corner moves by 1 pt.
    sway: f64,
}

impl Place {
    fn catches(&self, held: bool) -> bool {
        let hold = (TREMBLE * self.sway).clamp(ANGLE_HOLD.0, ANGLE_HOLD.1);
        Catch { reach: ANGLE_REACH, hold }.pick(Target { at: (), off: self.off, held }, None, 0.0).is_some()
    }
}

/// The direction next to that of `line` at which a line catches, and how many degrees it is off.
fn next_direction(line: DVec2) -> (DVec2, f64) {
    let degrees = line.degrees();
    let target = nearest(degrees, 0.0, ANGLE_STEP);
    (DVec2::from_degrees(target), (degrees - target).abs())
}

/// The surroundings of a dragged corner.
enum Sides {
    /// The end of a line or an arrow, with the other end.
    End(DVec2),
    /// A corner of a closed shape: the two corners before it, the nearer one first, and the two
    /// after it. In a triangle the farther one is that on the other side.
    Between([DVec2; 2], [DVec2; 2]),
}

/// The place next to `p` where the corner at `next` has a right angle between the sides to `p` and
/// to `beyond`: straight across from there. `None` when a side is too short to tell.
fn upright(p: DVec2, next: DVec2, beyond: DVec2) -> Option<Place> {
    let (base, side) = (beyond - next, p - next);
    let (up, length) = (base.perp(), base.length());
    if [length, side.length()].into_iter().any(|length| length < MIN_SIDE) {
        return None;
    }
    let (height, aside) = (side.dot(up) / length, side.dot(base) / length);
    // At a level or an upright side it is exact to the last bit.
    let at = next + up * (side.dot(up) / up.dot(up));
    (height.abs() >= MIN_SIDE).then(|| Place {
        at,
        off: aside.abs().atan2(height.abs()).to_degrees(),
        sway: (1.0 / side.length()).to_degrees(),
    })
}

/// Where the ways straight across from the two sides next to a corner meet. `None` when they
/// run alongside each other, as they always do in a triangle, or nearly so: they meet far away.
fn both_upright([a, before]: [DVec2; 2], [b, after]: [DVec2; 2]) -> Option<DVec2> {
    let (up_a, up_b) = ((before - a).perp(), (after - b).perp());
    let across = up_a.cross(up_b);
    let is_apart = across.abs() > 0.5 * up_a.length() * up_b.length();
    is_apart.then(|| a + up_a * ((b - a).cross(up_b) / across))
}

impl Sides {
    /// What can catch the corner. The order matters to [`Sides::catch`].
    fn wishes(&self) -> &'static [u32] {
        match self {
            Sides::End(_) => &[CORNER_ANGLE],
            Sides::Between(..) => &[CORNER_EQUAL_SIDES, CORNER_RIGHT_ANGLE, CORNER_RIGHT_BEFORE, CORNER_RIGHT_AFTER],
        }
    }

    /// The place next to `p` where `wish` comes true, `None` when a side is too short to tell.
    fn place(&self, wish: u32, p: DVec2) -> Option<Place> {
        match *self {
            Sides::End(start) => {
                let line = p - start;
                let length = line.length();
                if length < MIN_SIDE {
                    return None;
                }
                let (dir, off) = next_direction(line);
                Some(Place { at: start + dir * line.dot(dir), off, sway: (1.0 / length).to_degrees() })
            }
            Sides::Between([a, before], _) if wish == CORNER_RIGHT_BEFORE => upright(p, a, before),
            Sides::Between(_, [b, after]) if wish == CORNER_RIGHT_AFTER => upright(p, b, after),
            Sides::Between([a, _], [b, _]) => {
                let (base, to_a, to_b) = (b - a, a - p, b - p);
                let middle = a + base * 0.5;
                let from_middle = p - middle;
                let distance = from_middle.length();
                if [base.length(), to_a.length(), to_b.length(), distance].into_iter().any(|length| length < MIN_SIDE) {
                    return None;
                }
                if wish == CORNER_EQUAL_SIDES {
                    // Both sides are equal on the perpendicular through the middle of the base.
                    let up = base.perp();
                    let (beside, height) = (from_middle.dot(base) / base.length(), from_middle.dot(up) / base.length());
                    let at = middle + up * (height / base.length());
                    Some(Place { at, off: beside.abs().atan2(height.abs()).to_degrees(), sway: (1.0 / distance).to_degrees() })
                } else {
                    // The angle is right on the circle that has the base as its diameter.
                    let angle = to_a.dot(to_b.perp()).abs().atan2(to_a.dot(to_b)).to_degrees();
                    let sway = (1.0 / to_a.length() + 1.0 / to_b.length()).to_degrees();
                    Some(Place { at: middle + from_middle * (0.5 * base.length() / distance), off: (angle - 90.0).abs(), sway })
                }
            }
        }
    }

    /// The `CORNER_*` bits that are true for a corner at `p` as it is.
    fn fulfilled(&self, p: DVec2) -> u32 {
        let is_there = |wish: u32| self.place(wish, p).is_some_and(|place| place.at.distance(p) <= ON_TARGET);
        self.wishes().iter().filter(|wish| is_there(**wish)).fold(0, |bits, wish| bits | wish)
    }

    /// The `CORNER_*` bits that hold a corner shown at `shown` while the pen is at `p`.
    fn holding(&self, shown: DVec2, p: DVec2) -> u32 {
        match *self {
            // Held at another angle than the one next to the pen: that one has to catch first.
            Sides::End(start) if next_direction(shown - start).0 != next_direction(p - start).0 => 0,
            _ => self.fulfilled(shown),
        }
    }

    /// Whether `wish` catches a corner at `p`. `held` is what holds it now.
    fn catches(&self, wish: u32, p: DVec2, held: u32) -> bool {
        self.place(wish, p).is_some_and(|place| place.catches(held & wish != 0))
    }

    /// Where the angle or the sides at the corner itself catch it at `p`, and which of them.
    fn catch_here(&self, p: DVec2, held: u32) -> Option<(DVec2, u32)> {
        let (mut at, mut caught) = (p, 0);
        for wish in [CORNER_ANGLE, CORNER_EQUAL_SIDES, CORNER_RIGHT_ANGLE] {
            if !self.wishes().contains(&wish) || !self.catches(wish, p, held) {
                continue;
            }
            // On the perpendicular already, the way to the circle does not leave it.
            if let Some(place) = self.place(wish, at) {
                at = place.at;
                caught |= wish;
            }
        }
        (caught != 0).then_some((at, caught))
    }

    /// Where the corners next to it catch a corner at `p`: both of them, or the nearer one.
    fn catch_beside(&self, p: DVec2, held: u32) -> Option<(DVec2, u32)> {
        let Sides::Between(before, after) = *self else { return None };
        let one = |wish: u32| {
            let place = self.place(wish, p).filter(|place| place.catches(held & wish != 0))?;
            Some(Target { at: (place.at, wish), off: place.at.distance(p), held: held & wish != 0 })
        };
        match (one(CORNER_RIGHT_BEFORE), one(CORNER_RIGHT_AFTER)) {
            (Some(a), Some(b)) => match both_upright(before, after) {
                Some(at) => Some((at, CORNER_RIGHT_BEFORE | CORNER_RIGHT_AFTER)),
                None => NEARER.pick(a, Some(b), a.at.0.distance(b.at.0)),
            },
            (a, b) => a.or(b).map(|target| target.at),
        }
    }

    /// Where the shape catches a corner at `p` and by what. `held` is what holds it now.
    fn catch(&self, p: DVec2, held: u32) -> Option<(DVec2, u32)> {
        match (self.catch_here(p, held), self.catch_beside(p, held)) {
            (Some(here), Some(beside)) => {
                // One place where both come true, as at the last corner of a rectangle, is better than either.
                for (one, other) in [(beside, here), (here, beside)] {
                    if self.fulfilled(one.0) & other.1 == other.1 {
                        return Some((one.0, one.1 | other.1));
                    }
                }
                let target = |at: (DVec2, u32)| Target { at, off: at.0.distance(p), held: held & at.1 == at.1 };
                NEARER.pick(target(here), Some(target(beside)), here.0.distance(beside.0))
            }
            (here, beside) => here.or(beside),
        }
    }
}

/// The printed point that catches a corner at `p` shown at `shown`; on paper with lines in one
/// direction only the nearest point of such a line.
fn printed_point(grid: &PaperGrid, p: DVec2, shown: Option<DVec2>) -> Option<DVec2> {
    // The point of the grid next to `near`. In a direction without lines the corner is free.
    let point = |near: DVec2, free: DVec2| {
        let (x, y) = (grid.near_x(near.x), grid.near_y(near.y));
        (x.is_some() || y.is_some()).then(|| dvec2(x.unwrap_or(free.x), y.unwrap_or(free.y)))
    };
    let next = point(p, p)?;
    let held = shown.filter(|shown| point(*shown, *shown).is_some_and(|q| q.distance(*shown) <= ON_TARGET)).and_then(|q| point(q, p));
    let target = |at: DVec2| Target { at, off: at.distance(p), held: held == Some(at) };
    GRID_CATCH.pick(target(next), held.map(target), held.map_or(0.0, |held| held.distance(next)))
}

/// Where a corner at `p` catches, and what has caught it (`CORNER_*`).
fn snap_corner(sides: &Sides, p: DVec2, grid: Option<&PaperGrid>, shown: Option<DVec2>) -> (DVec2, u32) {
    let held = shown.map_or(0, |shown| sides.holding(shown, p));
    let shape = sides.catch(p, held);
    // Where a line of the paper crosses the way on which the shape gets what it wants, both have it.
    if let (Some((at, caught)), Some(grid)) = (shape, grid) {
        if let Some(both) = printed_point(grid, at, shown).filter(|both| sides.fulfilled(*both) & caught == caught) {
            return (both, CORNER_GRID | sides.fulfilled(both));
        }
    }
    let printed = grid.and_then(|grid| printed_point(grid, p, shown)).map(|at| (at, CORNER_GRID | sides.fulfilled(at)));
    match (shape, printed) {
        (Some(shape), Some(printed)) if printed.1 & shape.1 != shape.1 => {
            let shape_target = Target { at: shape, off: shape.0.distance(p), held: held & shape.1 == shape.1 };
            let is_shown = shown.is_some_and(|shown| shown.distance(printed.0) <= ON_TARGET);
            let printed_target = Target { at: printed, off: printed.0.distance(p), held: is_shown };
            NEARER.pick(shape_target, Some(printed_target), shape.0.distance(printed.0)).unwrap_or(shape)
        }
        // A printed point where the shape gets what it wants as well is the best there is.
        (_, Some(printed)) => printed,
        (Some(shape), None) => shape,
        (None, None) => (p, 0),
    }
}

impl Page {
    /// The corners of the shape `id`: the two ends of a line or an arrow (its head is at the
    /// second one), the corners of a triangle or polygon. `None` for everything else.
    pub fn shape_points(&self, id: u64) -> Option<Vec<Vec2>> {
        let view = self.view();
        corners(view.stroke(id)?.shape.as_ref()?).map(<[Vec2]>::to_vec)
    }

    /// What the stroke `id` is drawn with: its brush and its stored colour, the alpha of which is
    /// the tone of a pencil. `None` for a box and an unknown id.
    pub fn stroke_ink(&self, id: u64) -> Option<(Brush, u32)> {
        self.view().stroke(id).map(|stroke| (stroke.brush, stroke.argb))
    }

    /// Where the corner `index` of the shape `id` catches while it is dragged, and what has
    /// caught it (`CORNER_*`). `coords` are the corners as `x, y` pairs with the dragged one
    /// where the pen is, `shown` is the result of the previous call: what holds the corner there
    /// lets go a little later than it catches.
    ///
    /// The corner stays where it is when `id` has no corners to move or `coords` does not fit
    /// it. Fails when `coords` has no point `index`.
    pub fn shape_snap(&self, id: u64, coords: &[f32], index: usize, grid: Option<&PaperGrid>, shown: Option<Vec2>) -> Result<(Vec2, u32)> {
        let point = |i: usize| coords.chunks_exact(2).nth(i).map(|p| vec2(p[0], p[1]));
        let pen = point(index).ok_or_else(|| EngineError::arg(format!("{} floats have no corner {index}", coords.len())))?;
        let view = self.view();
        let count = view.stroke(id).and_then(|s| corners(s.shape.as_ref()?)).map_or(0, <[Vec2]>::len);
        if coords.len() != 2 * count || !coords.iter().all(|v| v.is_finite()) {
            return Ok((pen, 0));
        }
        let away = |by: usize| point((index + by) % count).map(DVec2::from);
        let (Some(after), Some(before)) = (away(1), away(count - 1)) else {
            return Ok((pen, 0));
        };
        let sides = match (away(2), away(2 * count - 2)) {
            (Some(beyond), Some(ahead)) if count > 2 => Sides::Between([before, ahead], [after, beyond]),
            _ => Sides::End(after),
        };
        match snap_corner(&sides, pen.into(), grid, shown.map(DVec2::from)) {
            (_, 0) => Ok((pen, 0)),
            (at, caught) => Ok((at.rounded(), caught)),
        }
    }

    /// The geometry the shape `id` has with its corners at `coords`, exactly as
    /// [`Page::shape_set_points`] commits it, in the layout of `NativeEngine.strokeAdd` with a
    /// reset and everything in the tail. Empty when `id` has no corners to move or `coords` does
    /// not fit them.
    pub fn shape_outline(&self, id: u64, coords: &[f32]) -> Vec<f32> {
        let view = self.view();
        let moved = view.stroke(id).and_then(|stroke| with_corners(stroke, coords));
        moved.map_or_else(Vec::new, |data| stroke::build_contours(&data).to_wire())
    }

    /// Moves the corners of the shape `id` to `coords` (`x, y` pairs) as one undo step. Id, place
    /// in the z-order, selection, brush, colour, width and creation time stay. Returns the dirty
    /// area, empty when nothing changed: `id` has no corners to move, `coords` does not fit
    /// them, or they are there already.
    pub fn shape_set_points(&self, id: u64, coords: &[f32]) -> Rect {
        self.mutate(|state| {
            let Some(index) = state.index_of(id) else {
                return Rect::EMPTY;
            };
            let Some(old) = state.elements[index].as_stroke() else {
                return Rect::EMPTY;
            };
            let Some(new) = with_corners(old, coords).filter(|new| new != old.data()).map(Stroke::new) else {
                return Rect::EMPTY;
            };
            let dirty = old.bounds().union(&new.bounds()).inflate(DIRTY_MARGIN);
            let mut elements = state.elements.clone();
            elements.set(index, Arc::new(Element::Stroke(new)));
            state.commit(elements);
            // A stroke in the place of a stroke.
            state.only_ink = true;
            dirty
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::geom::Affine;
    use crate::model::{kind, Brush};
    use crate::render::{render_tile, Layer, Viewport};
    use crate::render_tests::parse_wire;
    use crate::shapes::{shape_polyline, spanned_shape};
    use crate::storage::Health;
    use crate::testutil::{line_samples, open_page, stored, stroke_data, temp_dir, wavy_stroke, Rng};

    fn add(page: &Page, brush: Brush, width: f32, shape: ShapeMeta) -> u64 {
        page.add_stroke(|id| Stroke::new(StrokeData { shape: Some(shape.clone()), ..stroke_data(id, brush, width, shape_samples(&shape)) }))
            .0
    }

    fn flat(points: &[Vec2]) -> Vec<f32> {
        points.iter().flat_map(|p| [p.x, p.y]).collect()
    }

    fn data(page: &Page, id: u64) -> StrokeData {
        page.view().stroke(id).expect("stroke").data().clone()
    }

    fn line(a: Vec2, b: Vec2) -> ShapeMeta {
        line_shape(ShapeKind::Line, a, b)
    }

    fn closed(kind: ShapeKind, points: &[Vec2]) -> ShapeMeta {
        ShapeMeta { kind, points: points.to_vec() }
    }

    /// One of each shape with corners to move.
    fn editable() -> Vec<ShapeMeta> {
        let (a, b) = (vec2(20.0, 30.0), vec2(120.0, 70.0));
        vec![
            line(a, b),
            line_shape(ShapeKind::Arrow, a, b),
            closed(ShapeKind::Triangle, &[a, b, vec2(40.0, 140.0)]),
            // Mirrored: the corners run the other way round.
            closed(ShapeKind::Triangle, &[b, a, vec2(40.0, 140.0)]),
            spanned_shape(ShapeKind::Polygon, a, vec2(120.0, 130.0)),
            closed(ShapeKind::Polygon, &[a, vec2(90.0, 20.0), b, vec2(60.0, 150.0)]),
        ]
    }

    #[test]
    fn corners_of_shapes_and_nothing_else() {
        let page = open_page("edit-points");
        for shape in editable() {
            let id = add(&page, Brush::Shape, 1.5, shape.clone());
            let count = if shape.kind == ShapeKind::Arrow { 2 } else { shape.points.len() };
            assert_eq!(page.shape_points(id).as_deref(), Some(&shape.points[..count]), "{:?}", shape.kind);
        }
        let (a, b) = (vec2(10.0, 10.0), vec2(90.0, 60.0));
        let odd = [
            spanned_shape(ShapeKind::Rectangle, a, b),
            spanned_shape(ShapeKind::Ellipse, a, b),
            // Descriptions no version writes, but a page file may hold.
            closed(ShapeKind::Line, &[a, b, a]),
            closed(ShapeKind::Arrow, &[a, b]),
            closed(ShapeKind::Triangle, &[a, b]),
            closed(ShapeKind::Polygon, &[]),
        ];
        let mut others: Vec<u64> = odd.iter().map(|shape| add(&page, Brush::Shape, 1.5, shape.clone())).collect();
        others.push(page.add_stroke(|id| Stroke::new(wavy_stroke(id, Brush::Fountain, 5.0, 5.0, 1.5))).0);
        others.push(page.add_stroke(|id| Stroke::new(stroke_data(id, Brush::Shape, 1.5, line_samples(a, b, 200.0)))).0);
        others.push(page.add_box(kind::TEXT, Affine::IDENTITY, 50.0, 20.0, "{}".into(), 1).expect("box"));
        others.extend([0, 9_999]);
        let before = stored(&page.view().elements);
        for id in others {
            assert_eq!(page.shape_points(id), None, "element {id}");
            for coords in [vec![], vec![1.0, 2.0, 3.0, 4.0], vec![1.0; 6], vec![1.0; 8]] {
                assert!(page.shape_outline(id, &coords).is_empty());
                assert!(page.shape_set_points(id, &coords).is_empty());
            }
            assert_eq!(page.shape_snap(id, &[1.0, 2.0, 3.0, 4.0], 1, None, None).expect("a point"), (vec2(3.0, 4.0), 0));
        }
        assert_eq!(stored(&page.view().elements), before);
    }

    #[test]
    fn every_corner_moves_as_one_undo_step() {
        for (i, shape) in editable().into_iter().enumerate() {
            for brush in [Brush::Shape, Brush::Pencil, Brush::Highlighter] {
                let page = open_page("edit-move");
                page.add_stroke(|id| Stroke::new(wavy_stroke(id, Brush::Fountain, 5.0, 5.0, 1.5)));
                let id = page
                    .add_stroke(|id| {
                        let look = StrokeData {
                            argb: 0x9E12_3456,
                            sensitivity: 0.2,
                            created_ms: 4_242,
                            ..stroke_data(id, brush, 2.5, Vec::new())
                        };
                        Stroke::new(StrokeData { samples: shape_samples(&shape), shape: Some(shape.clone()), ..look })
                    })
                    .0;
                page.add_stroke(|id| Stroke::new(wavy_stroke(id, Brush::Felt, 5.0, 60.0, 1.5)));
                page.select_ids(&[id]);
                assert_eq!(page.stroke_ink(id), Some((brush, 0x9E12_3456)));
                let count = page.shape_points(id).expect("corners").len();
                for index in 0..count {
                    let before = page.view();
                    let mut points = page.shape_points(id).expect("corners");
                    points[index] += vec2(13.37, -21.5);
                    let dirty = page.shape_set_points(id, &flat(&points));

                    let after = page.view();
                    let (old, new) = (before.elements[1].as_stroke().expect("stroke"), after.elements[1].as_stroke().expect("stroke"));
                    assert_eq!(page.shape_points(id).expect("corners"), points, "shape {i}, corner {index}");
                    let kept = StrokeData { samples: new.samples.clone(), shape: new.shape.clone(), ..old.data().clone() };
                    assert_eq!(*new.data(), kept, "everything else stays");
                    assert!(page.view().is_selected(id));
                    for area in [old.bounds(), new.bounds()] {
                        assert_eq!(dirty.union(&area), dirty, "both places are dirty");
                    }
                    // The stored samples are the drawn shape, as after any other way to make one.
                    assert_eq!(new.samples, shape_samples(new.shape.as_ref().expect("shape")));

                    // Undo and redo, to the byte; and what is saved is what is shown.
                    assert!(page.undo().is_some());
                    assert_eq!(stored(&page.view().elements), stored(&before.elements));
                    assert!(page.redo().is_some());
                    assert_eq!(stored(&page.view().elements), stored(&after.elements));
                    page.select_ids(&[id]);
                }
                assert!(page.save().expect("save"));
                let reloaded = Page::open(page.path()).expect("reload");
                assert_eq!((reloaded.health(), data(&reloaded, id)), (Health::Ok, data(&page, id)));
            }
        }
    }

    #[test]
    fn what_is_shown_is_what_is_committed() {
        let mut rng = Rng(31);
        for brush in [Brush::Shape, Brush::Pencil, Brush::Highlighter] {
            for shape in editable() {
                let page = open_page("edit-wet");
                let id = add(&page, brush, if brush == Brush::Highlighter { 12.0 } else { 1.7 }, shape);
                let mut points = page.shape_points(id).expect("corners");
                for step in 0..12 {
                    if step > 0 {
                        let index = step % points.len();
                        points[index] = vec2(rng.range(-50.0, 300.0), rng.range(-50.0, 300.0));
                    }
                    let (reset, frozen, wet) = parse_wire(&page.shape_outline(id, &flat(&points)));
                    assert!(reset && frozen.is_empty() && !wet.is_empty());
                    assert_eq!(page.shape_set_points(id, &flat(&points)).is_empty(), step == 0, "the first step moves nothing");
                    let view = page.view();
                    assert_eq!(view.stroke(id).expect("stroke").outline().contours, wet);
                }
            }
        }
    }

    #[test]
    fn nothing_different_is_no_step() {
        let page = open_page("edit-same");
        for shape in editable() {
            let id = add(&page, Brush::Shape, 1.5, shape);
            let before = page.view();
            let coords = flat(&page.shape_points(id).expect("corners"));
            assert!(page.shape_set_points(id, &coords).is_empty());
            // Less than the storage lattice can tell.
            let nudged: Vec<f32> = coords.iter().map(|v| v + 1e-4).collect();
            assert!(page.shape_set_points(id, &nudged).is_empty());
            for bad in [f32::NAN, f32::INFINITY, f32::NEG_INFINITY] {
                for i in 0..coords.len() {
                    let mut broken = coords.clone();
                    broken[i] = bad;
                    assert!(page.shape_outline(id, &broken).is_empty());
                    assert!(page.shape_set_points(id, &broken).is_empty());
                    let pen = page.shape_snap(id, &broken, i / 2, None, None).expect("a point").0;
                    assert_eq!([pen.x, pen.y].map(f32::to_bits), [broken[i / 2 * 2], broken[i / 2 * 2 + 1]].map(f32::to_bits));
                }
            }
            // One float or one corner too many or too few.
            for coords in [&coords[1..], &coords[2..], &[coords.as_slice(), &[1.0]].concat(), &[coords.as_slice(), &[1.0, 2.0]].concat()] {
                assert!(page.shape_outline(id, coords).is_empty());
                assert!(page.shape_set_points(id, coords).is_empty());
            }
            assert!(page.shape_snap(id, &coords, coords.len() / 2, None, None).is_err(), "no such corner");
            assert!(page.shape_snap(id, &[], 0, None, None).is_err());
            assert!(page.shape_snap(id, &coords, usize::MAX, None, None).is_err());
            let after = page.view();
            assert!(Arc::ptr_eq(&before.elements[before.elements.len() - 1], &after.elements[after.elements.len() - 1]));
        }
        // Only the shapes themselves can be undone.
        for _ in editable() {
            assert!(page.undo().is_some());
        }
        assert!(!page.can_undo());
    }

    #[test]
    fn a_page_that_cannot_be_read_stays_untouched() {
        let path = temp_dir("edit-readonly").join("p.bnp");
        std::fs::write(&path, b"not a page").expect("write");
        let page = Page::open(&path).expect("open");
        assert!(page.is_read_only());
        assert_eq!(page.shape_points(1), None);
        assert!(page.shape_outline(1, &[0.0; 4]).is_empty() && page.shape_set_points(1, &[0.0; 4]).is_empty());
    }

    #[test]
    fn the_arrow_head_is_right_after_moving_either_end() {
        let page = open_page("edit-arrow");
        let id = add(&page, Brush::Shape, 1.5, line_shape(ShapeKind::Arrow, vec2(20.0, 20.0), vec2(60.0, 20.0)));
        for ends in [
            [vec2(20.0, 20.0), vec2(20.0, 220.0)],
            [vec2(150.0, 220.0), vec2(20.0, 220.0)],
            [vec2(22.0, 220.0), vec2(20.0, 220.0)],
            [vec2(-70.0, 100.0), vec2(20.0, 220.0)],
        ] {
            assert!(!page.shape_set_points(id, &flat(&ends)).is_empty());
            let shape = data(&page, id).shape.expect("shape");
            assert_eq!(shape, line_shape(ShapeKind::Arrow, ends[0], ends[1]), "the head any new arrow has");
            let path = shape_polyline(&shape);
            let back = (ends[0] - ends[1]).normalized();
            let (left, right) = (path[2] - path[1], path[4] - path[1]);
            assert!((left.length() - right.length()).abs() < 1e-3 && left.dot(back) > 0.0 && left.cross(back) * right.cross(back) < 0.0);
        }
    }

    #[test]
    fn a_larger_arrow_head_stays_larger() {
        // Drawn by hand with a large head, or scaled as a whole.
        let (from, tip) = (vec2(20.0, 20.0), vec2(220.0, 20.0));
        let page = open_page("edit-arrow-size");
        let mut points = vec![from, tip];
        points.extend(arrow_head(from, tip, 36.0));
        let id = add(&page, Brush::Shape, 1.5, closed(ShapeKind::Arrow, &points));
        let head = |page: &Page| {
            let points = data(page, id).shape.expect("shape").points;
            (points[1].distance(points[2]), points[1].distance(points[3]))
        };
        for (x, size) in [(221.0, 36.0), (400.0, 36.0), (60.0, 20.0), (22.0, 2.0), (220.0, 18.0)] {
            page.shape_set_points(id, &flat(&[from, vec2(x, 20.0)]));
            let (a, b) = head(&page);
            assert!((a - size).abs() < 0.01 && (b - size).abs() < 0.01, "tip at {x}: {a}, {b}");
        }
    }

    /// Pixels with ink in the 200 x 200 pt around `center`.
    fn inked(page: &Page, center: Vec2) -> usize {
        let vp = Viewport { origin: center - vec2(100.0, 100.0), scale: 2.0, width: 400, height: 400 };
        let mut pixels = vec![0u8; vp.byte_len()];
        render_tile(&page.view(), Layer::Ink, &vp, 0, &mut pixels).expect("render");
        pixels.chunks_exact(4).filter(|p| p[3] > 0).count()
    }

    #[test]
    fn degenerate_shapes_stay_visible_and_can_be_pulled_apart() {
        let at = vec2(150.0, 150.0);
        for shape in editable() {
            for brush in [Brush::Shape, Brush::Pencil] {
                let page = open_page("edit-degenerate");
                let id = add(&page, brush, 2.0, shape.clone());
                let count = page.shape_points(id).expect("corners").len();
                let whole = |points: Vec<Vec2>, least: usize| {
                    assert!(!page.shape_set_points(id, &flat(&points)).is_empty(), "{points:?}");
                    let stroke_area = page.view().stroke(id).expect("stroke").outline().bounds;
                    assert!(!stroke_area.is_empty() && stroke_area.width() >= 1.9);
                    assert!(inked(&page, at) >= least, "{:?} {points:?}: {} pixels", shape.kind, inked(&page, at));
                    assert_eq!(page.shape_points(id).expect("still a shape"), points);
                    assert_eq!(page.hit(points[0], 1.0, kind::ALL), id, "can be picked again");
                    page.save().expect("save");
                    let reloaded = Page::open(page.path()).expect("reload");
                    assert_eq!((reloaded.health(), data(&reloaded, id)), (Health::Ok, data(&page, id)));
                };
                // All corners in one point, all on one line, on one line in another order, tiny.
                whole(vec![at; count], 9);
                whole((0..count).map(|i| at + vec2(20.0, 10.0) * i as f32).collect(), 60);
                whole((0..count).map(|i| at + vec2(0.0, 30.0) * ((i * 2) % 3) as f32).collect(), 60);
                whole((0..count).map(|i| at + vec2(0.05, 0.0).rotated(i as f32 * 1.3)).collect(), 9);
                whole((0..count).map(|i| at + vec2(40.0, 0.0).rotated(i as f32 * 1.3)).collect(), 200);
            }
        }
    }

    #[test]
    fn corners_far_out_stay_within_the_page_file() {
        for shape in editable() {
            let page = open_page("edit-far");
            let id = add(&page, Brush::Shape, 2.0, shape);
            let count = page.shape_points(id).expect("corners").len();
            for far in [3e38f32, -3e38, 4_194_304.5, 1e6] {
                let mut coords = vec![-far; 2 * count];
                coords[0] = far;
                coords[2] = 50.0;
                assert!(!page.shape_outline(id, &coords).is_empty());
                assert!(!page.shape_set_points(id, &coords).is_empty());
                let shape = data(&page, id).shape.expect("shape");
                assert!(shape.points.iter().all(|p| p.is_finite() && p.x.abs() < 4_194_400.0), "{shape:?}");
                assert!(page.save().expect("save"));
                let reloaded = Page::open(page.path()).expect("reload");
                assert_eq!((reloaded.health(), data(&reloaded, id)), (Health::Ok, data(&page, id)));
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Catching
    // ---------------------------------------------------------------------------------------------

    /// A page with one shape, and what one of its corners catches.
    struct Drag {
        page: Arc<Page>,
        id: u64,
        points: Vec<Vec2>,
        index: usize,
        grid: Option<PaperGrid>,
        shown: Option<Vec2>,
    }

    impl Drag {
        fn new(shape: ShapeMeta, index: usize, grid: Option<[f32; 4]>) -> Drag {
            let page = open_page("edit-snap");
            let id = add(&page, Brush::Shape, 1.0, shape);
            let points = page.shape_points(id).expect("corners");
            Drag { page, id, points, index, grid: grid.map(PaperGrid::from_array), shown: None }
        }

        /// Catches without a history.
        fn at(&self, pen: Vec2) -> (Vec2, u32) {
            let mut points = self.points.clone();
            points[self.index] = pen;
            self.page.shape_snap(self.id, &flat(&points), self.index, self.grid.as_ref(), self.shown).expect("snap")
        }

        /// Follows the pen and counts how often what has caught changes.
        fn changes(&mut self, path: impl Iterator<Item = Vec2>) -> usize {
            let mut count = 0;
            let mut last = None;
            for pen in path {
                let (at, caught) = self.at(pen);
                count += usize::from(last.is_some_and(|last| last != caught));
                (self.shown, last) = (Some(at), Some(caught));
            }
            count
        }
    }

    /// The angle at `corner` between the directions to `a` and `b`, in degrees.
    fn angle(corner: Vec2, a: Vec2, b: Vec2) -> f32 {
        let (u, v) = (a - corner, b - corner);
        u.cross(v).abs().atan2(u.dot(v)).to_degrees()
    }

    #[test]
    fn lines_catch_in_steps_of_15_degrees() {
        let start = vec2(200.0, 210.5);
        for kind in [ShapeKind::Line, ShapeKind::Arrow] {
            for index in [0, 1] {
                let mut ends = [start; 2];
                ends[index] = vec2(300.0, 300.0);
                let drag = Drag::new(line_shape(kind, ends[0], ends[1]), index, None);
                for step in 0..24 {
                    let target = step as f32 * 15.0;
                    for off in [-2.9f32, 0.0, 1.3, 2.9] {
                        let pen = start + vec2(120.0, 0.0).rotated((target + off).to_radians());
                        let (at, caught) = drag.at(pen);
                        let way = at - start;
                        assert_eq!(caught, CORNER_ANGLE, "{target} + {off}");
                        assert!(
                            (way.angle().to_degrees() - target)
                                .rem_euclid(360.0)
                                .min((target - way.angle().to_degrees()).rem_euclid(360.0))
                                < 1e-3
                        );
                        assert!((way.length() - 120.0 * off.to_radians().cos()).abs() < 1e-3, "straight across from the pen");
                        if step % 12 == 0 {
                            assert_eq!(at.y, start.y, "exactly horizontal");
                        } else if step % 6 == 0 {
                            assert_eq!(at.x, start.x, "exactly vertical");
                        }
                    }
                    for off in [-3.1f32, 3.1, 7.0] {
                        let pen = start + vec2(120.0, 0.0).rotated((target + off).to_radians());
                        assert_eq!(drag.at(pen), (pen, 0));
                    }
                }
                // Next to the other end there is no direction.
                for pen in [start, start + vec2(1.5, 0.0)] {
                    assert_eq!(drag.at(pen), (pen, 0));
                }
            }
        }
    }

    #[test]
    fn a_corner_catches_a_right_angle_and_equal_sides() {
        let (a, b) = (vec2(100.0, 200.0), vec2(220.0, 240.0));
        let (middle, base) = (a.mid(b), b - a);
        let up = -base.normalized().perp();
        let radius = 0.5 * base.length();
        let triangle = closed(ShapeKind::Triangle, &[a, b, middle + up * 90.0]);
        let polygon = closed(ShapeKind::Polygon, &[vec2(120.0, 330.0), a, middle + up * 90.0, b, vec2(200.0, 330.0)]);
        for (shape, index) in [(triangle, 2), (polygon, 2)] {
            let drag = Drag::new(shape, index, None);
            // On either side of the base.
            for side in [1.0, -1.0] {
                // Beside the circle over the base: a right angle, away from the middle.
                let pen = middle + (up * side + base.normalized() * 0.6).normalized() * (radius + 1.5);
                let (at, caught) = drag.at(pen);
                assert_eq!(caught, CORNER_RIGHT_ANGLE);
                assert!((angle(at, a, b) - 90.0).abs() < 1e-3 && at.distance(pen) < 1.6);

                // Beside the perpendicular of the base: equal sides, far from the circle.
                let pen = middle + up * (side * 150.0) + base.normalized() * 5.0;
                let (at, caught) = drag.at(pen);
                assert_eq!(caught, CORNER_EQUAL_SIDES);
                assert!((at.distance(a) - at.distance(b)).abs() < 1e-3 && at.distance(pen) < 5.1);

                // Beside both: half a square.
                let pen = middle + up * (side * (radius + 1.0)) + base.normalized() * -2.0;
                let (at, caught) = drag.at(pen);
                assert_eq!(caught, CORNER_RIGHT_ANGLE | CORNER_EQUAL_SIDES);
                assert!((angle(at, a, b) - 90.0).abs() < 1e-3 && (at.distance(a) - at.distance(b)).abs() < 1e-3);

                let pen = middle + up * (side * 150.0) + base.normalized() * 9.0;
                assert_eq!(drag.at(pen), (pen, 0), "3.4 degrees off");
            }
            // Flat or next to another corner: nothing.
            for pen in [middle, a, b, a + vec2(0.5, 0.5), middle + up * 1.0] {
                assert_eq!(drag.at(pen), (pen, 0));
            }
        }
        // Neighbours in one point have no base.
        let drag = Drag::new(closed(ShapeKind::Triangle, &[a, a, b]), 2, None);
        assert_eq!(drag.at(b), (b, 0));
    }

    #[test]
    fn a_corner_keeps_the_right_angles_next_to_it() {
        // The right angle is at the foot, and the tip is pulled up and down.
        let (foot, far) = (vec2(200.0, 740.0), vec2(320.0, 740.0));
        for (points, index, bit) in [
            ([foot, far, vec2(200.0, 660.0)], 2, CORNER_RIGHT_AFTER),
            ([far, foot, vec2(200.0, 660.0)], 2, CORNER_RIGHT_BEFORE),
            ([vec2(200.0, 660.0), foot, far], 0, CORNER_RIGHT_AFTER),
        ] {
            let drag = Drag::new(closed(ShapeKind::Triangle, &points), index, None);
            for y in [500.0, 640.0, 820.0, 1000.0] {
                let (at, caught) = drag.at(vec2(203.0, y));
                assert_eq!((at, caught), (vec2(200.0, y), bit), "upright to the last bit");
            }
            let pen = vec2(214.0, 520.0);
            assert_eq!(drag.at(pen), (pen, 0), "3.6 degrees off");
            // Over the other corner of the base it is the angle there.
            let (at, caught) = drag.at(vec2(318.0, 600.0));
            assert_eq!((at, caught), (vec2(320.0, 600.0), CORNER_RIGHT_BEFORE + CORNER_RIGHT_AFTER - bit));
            // Next to the foot there is no direction.
            assert_eq!(drag.at(vec2(200.5, 739.0)).1 & bit, 0);
        }

        // Slanted ones as well.
        let (a, b) = (vec2(100.0, 200.0), vec2(220.0, 240.0));
        let up = -(b - a).normalized().perp();
        let drag = Drag::new(closed(ShapeKind::Triangle, &[a, b, vec2(90.0, 90.0)]), 2, None);
        let (at, caught) = drag.at(a + up * 150.0 + (b - a).normalized() * 4.0);
        assert_eq!(caught, CORNER_RIGHT_AFTER);
        assert!((angle(a, at, b) - 90.0).abs() < 1e-3);

        // The last corner of a rectangle has three right angles, and lies where both sides meet.
        let corners = [vec2(100.0, 100.0), vec2(300.0, 100.0), vec2(310.0, 215.0), vec2(100.0, 220.0)];
        let drag = Drag::new(closed(ShapeKind::Polygon, &corners), 2, None);
        let all = CORNER_RIGHT_BEFORE | CORNER_RIGHT_AFTER | CORNER_RIGHT_ANGLE;
        assert_eq!(drag.at(vec2(303.0, 217.0)), (vec2(300.0, 220.0), all));
        assert_eq!(drag.at(vec2(303.0, 260.0)), (vec2(300.0, 260.0), CORNER_RIGHT_BEFORE), "only one of them");
        // Nearly alongside each other they would meet far away: it is one of them.
        let corners = [vec2(100.0, 100.0), vec2(200.0, 100.0), vec2(203.0, 300.0), vec2(204.0, 500.0), vec2(100.0, 505.0)];
        let drag = Drag::new(closed(ShapeKind::Polygon, &corners), 2, None);
        let (at, caught) = drag.at(vec2(201.0, 300.0));
        assert!(caught.count_ones() == 1 && at.distance(vec2(201.0, 300.0)) < 6.0, "{at:?} {caught}");
    }

    /// Whatever has caught a corner is so, and it is never carried far from the pen.
    #[test]
    fn what_has_caught_is_so_wherever_the_pen_is() {
        let mut rng = Rng(77);
        for round in 0..400 {
            let count = 3 + round % 3;
            let points: Vec<Vec2> = (0..count).map(|_| vec2(rng.range(0.0, 300.0), rng.range(0.0, 300.0))).collect();
            let index = round % count;
            let grid = [None, Some([0.0, 0.0, 14.17, 14.17]), Some([0.0, 3.0, 0.0, 25.5])][round % 3];
            let drag = Drag::new(closed(ShapeKind::Polygon, &points), index, grid);
            let next = |by: usize| points[(index + by) % count];
            for _ in 0..50 {
                let pen = vec2(rng.range(-50.0, 350.0), rng.range(-50.0, 350.0));
                let (at, caught) = drag.at(pen);
                let (after, before) = (next(1), next(count - 1));
                let longest = pen.distance(after).max(pen.distance(before));
                assert!(at.distance(pen) < 0.25 * longest + 13.0, "{} pt away, {caught}", at.distance(pen));
                let is_right = |angle: f32| (angle - 90.0).abs() < 0.3;
                assert!(caught & CORNER_RIGHT_ANGLE == 0 || is_right(angle(at, after, before)), "here: {}", angle(at, after, before));
                assert!(caught & CORNER_RIGHT_AFTER == 0 || is_right(angle(after, at, next(2))), "after: {}", angle(after, at, next(2)));
                assert!(caught & CORNER_RIGHT_BEFORE == 0 || is_right(angle(before, at, next(count - 2))), "before: {}", angle(before, at, next(count - 2)));
                assert!(caught & CORNER_EQUAL_SIDES == 0 || (at.distance(after) - at.distance(before)).abs() < 0.03);
            }
        }
    }

    #[test]
    fn corners_catch_the_printed_grid() {
        let grid = [7.0, 3.0, 14.17, 14.17];
        let mm = MM as f32;
        let node = |i: f32, j: f32| vec2(7.0 + 14.17 * i, 3.0 + 14.17 * j);
        // A triangle that wants nothing itself there.
        let triangle = closed(ShapeKind::Triangle, &[vec2(20.0, 20.0), vec2(250.0, 40.0), vec2(290.0, 150.0)]);
        let drag = Drag::new(triangle, 2, Some(grid));
        let (at, caught) = drag.at(node(20.0, 10.0) + vec2(1.0, -1.0) * mm);
        assert_eq!(caught, CORNER_GRID);
        assert!(at.distance(node(20.0, 10.0)) < 1e-3);
        let pen = node(20.0, 10.0) + vec2(1.1, -1.1) * mm;
        assert_eq!(drag.at(pen), (pen, 0), "1.56 mm away");

        // Ruled paper holds the height only.
        let mut ruled = Drag::new(closed(ShapeKind::Triangle, &[vec2(20.0, 20.0), vec2(250.0, 40.0), vec2(290.0, 150.0)]), 2, None);
        ruled.grid = Some(PaperGrid::from_array([0.0, 3.0, 0.0, 25.5]));
        assert_eq!(ruled.at(vec2(271.3, 157.0)), (vec2(271.3, 156.0), CORNER_GRID));
        // No grid at all.
        for bad in [[0.0; 4], [f32::NAN, f32::NAN, 14.0, 14.0], [0.0, 0.0, -14.0, f32::INFINITY]] {
            ruled.grid = Some(PaperGrid::from_array(bad));
            assert_eq!(ruled.at(vec2(271.3, 157.0)), (vec2(271.3, 157.0), 0), "{bad:?}");
        }
    }

    #[test]
    fn the_grid_and_the_shape_agree_where_they_can() {
        let grid = [0.0, 0.0, 14.0, 14.0];
        // From grid point to grid point, horizontally and at 45 degrees.
        let drag = Drag::new(line(vec2(140.0, 140.0), vec2(200.0, 230.0)), 1, Some(grid));
        assert_eq!(drag.at(vec2(253.5, 141.0)), (vec2(252.0, 140.0), CORNER_ANGLE | CORNER_GRID));
        assert_eq!(drag.at(vec2(225.0, 223.0)), (vec2(224.0, 224.0), CORNER_ANGLE | CORNER_GRID));
        // Between two grid points only the direction catches.
        assert_eq!(drag.at(vec2(259.0, 141.0)), (vec2(259.0, 140.0), CORNER_ANGLE));
        // From a point beside the grid it is one or the other: the nearer one.
        let drag = Drag::new(line(vec2(140.0, 143.0), vec2(200.0, 230.0)), 1, Some(grid));
        assert_eq!(drag.at(vec2(252.0, 142.5)), (vec2(252.0, 143.0), CORNER_ANGLE));
        assert_eq!(drag.at(vec2(252.0, 140.5)), (vec2(252.0, 140.0), CORNER_GRID));
        // On ruled paper an upright line ends on a printed one, and so does the side of a triangle.
        let ruled = [0.0, 3.0, 0.0, 25.5];
        let drag = Drag::new(line(vec2(143.0, 105.0), vec2(200.0, 230.0)), 1, Some(ruled));
        assert_eq!(drag.at(vec2(145.0, 258.5)), (vec2(143.0, 258.0), CORNER_ANGLE | CORNER_GRID));
        assert_eq!(drag.at(vec2(143.5, 256.0)), (vec2(143.0, 258.0), CORNER_ANGLE | CORNER_GRID));
        let upright = closed(ShapeKind::Triangle, &[vec2(143.0, 105.0), vec2(300.0, 105.0), vec2(150.0, 230.0)]);
        let drag = Drag::new(upright, 2, Some(ruled));
        assert_eq!(drag.at(vec2(145.0, 256.0)), (vec2(143.0, 258.0), CORNER_RIGHT_AFTER | CORNER_GRID));
        // A right angle on the grid is one, whoever has caught it.
        let square = closed(ShapeKind::Triangle, &[vec2(28.0, 28.0), vec2(140.0, 140.0), vec2(100.0, 40.0)]);
        let drag = Drag::new(square, 2, Some(grid));
        let all = CORNER_GRID | CORNER_RIGHT_ANGLE | CORNER_EQUAL_SIDES;
        assert_eq!(drag.at(vec2(141.0, 27.0)), (vec2(140.0, 28.0), all));
    }

    #[test]
    fn a_trembling_pen_does_not_flicker_at_a_threshold() {
        let mut rng = Rng(9);
        let mut slow = |path: &dyn Fn(f32) -> Vec2, tremble: f32| -> Vec<Vec2> {
            (0..6_000).map(|i| path(i as f32 / 5_999.0) + vec2(rng.range(-tremble, tremble), rng.range(-tremble, tremble))).collect()
        };
        // A line turning from 35 to 85 degrees: 45, 60 and 75, each caught once and let go once.
        let start = vec2(100.0, 100.0);
        let mut drag = Drag::new(line(start, vec2(200.0, 200.0)), 1, None);
        let path = slow(&|t| start + vec2(150.0, 0.0).rotated((35.0 + 50.0 * t).to_radians()), 0.5);
        assert_eq!(drag.changes(path.into_iter()), 6);

        // The tip of a triangle moving across: equal sides, then the right angle twice.
        let (a, b) = (vec2(100.0, 200.0), vec2(220.0, 200.0));
        let mut drag = Drag::new(closed(ShapeKind::Triangle, &[a, b, vec2(150.0, 100.0)]), 2, None);
        let path = slow(&|t| vec2(120.0 + 80.0 * t, 80.0), 0.5);
        assert_eq!(drag.changes(path.into_iter()), 2);
        let mut drag = Drag::new(closed(ShapeKind::Triangle, &[a, b, vec2(150.0, 100.0)]), 2, None);
        let path = slow(&|t| vec2(125.0, 100.0 + 90.0 * t), 0.5);
        assert_eq!(drag.changes(path.into_iter()), 2);

        // The tip of a right triangle goes past the way straight up from its foot, on ruled paper as well.
        for grid in [None, Some([0.0, 3.0, 0.0, 25.5])] {
            let mut drag = Drag::new(closed(ShapeKind::Triangle, &[a, b, vec2(100.0, 100.0)]), 2, grid);
            let path = slow(&|t| vec2(80.0 + 40.0 * t, 40.0), 0.5);
            assert_eq!(drag.changes(path.into_iter()), 2, "{grid:?}");
        }

        // Along a row of six grid points, 5 mm apart, away from every angle.
        let mut drag = Drag::new(line(vec2(-900.0, -1_900.0), vec2(0.0, 0.0)), 1, Some([0.0, 0.0, 14.17, 14.17]));
        let path = slow(&|t| vec2(7.0 + 14.17 * 6.0 * t, 1.0), 0.5);
        assert_eq!(drag.changes(path.into_iter()), 12);

        // Where the direction of the line and a grid point compete, the change happens once.
        let mut drag = Drag::new(line(vec2(0.0, 143.0), vec2(200.0, 230.0)), 1, Some([0.0, 0.0, 14.0, 14.0]));
        let path = slow(&|t| vec2(252.0, 142.6 - 2.2 * t), 0.2);
        assert_eq!(drag.changes(path.into_iter()), 1);
    }

    #[test]
    fn only_the_same_angle_holds() {
        let start = vec2(10.0, 10.0);
        let mut drag = Drag::new(line(start, vec2(90.0, 40.0)), 1, None);
        let at_angle = |degrees: f32| start + vec2(90.0, 0.0).rotated(degrees.to_radians());
        for (shown, pen, caught) in
            [(0.0, 3.6, true), (0.0, -3.6, true), (30.0, 3.6, false), (180.0, -176.4, true), (180.0, 176.4, true), (0.0, 176.4, false)]
        {
            drag.shown = Some(at_angle(shown));
            assert_eq!(drag.at(at_angle(pen)).1 == CORNER_ANGLE, caught, "shown at {shown}, pen at {pen}");
        }
        // Neither does it stand in the way of a grid point that is nearer than the next angle.
        drag.grid = Some(PaperGrid::from_array([0.0, 0.0, 14.0, 14.0]));
        drag.shown = Some(vec2(90.0, 10.0));
        assert_eq!(drag.at(vec2(85.0, 55.0)), (vec2(84.0, 56.0), CORNER_GRID));
    }

    #[test]
    fn a_caught_corner_is_committed_exactly() {
        let start = vec2(200.3, 210.7);
        let drag = Drag::new(line(start, vec2(300.0, 300.0)), 1, None);
        let (at, _) = drag.at(vec2(330.0, 213.0));
        drag.page.shape_set_points(drag.id, &flat(&[start, at]));
        let samples = data(&drag.page, drag.id).samples;
        assert_eq!(samples[0].y, samples[1].y, "horizontal to the last bit of the page file");
        // The next drag starts from what was stored.
        assert_eq!(drag.page.shape_points(drag.id), Some(vec![start, at]));
    }

    #[test]
    #[ignore = "benchmark: cargo test -p bn-core --release -- --ignored --nocapture bench"]
    fn bench_shape_corners() {
        let page = open_page("edit-bench");
        let ids: Vec<u64> = editable().into_iter().map(|shape| add(&page, Brush::Shape, 1.5, shape)).collect();
        let grid = PaperGrid::from_array([0.0, 0.0, 14.17, 14.17]);
        for above in [0, 20_000] {
            for i in 0..above {
                page.add_stroke(|id| {
                    Stroke::new(stroke_data(id, Brush::Fountain, 1.0, vec![Sample::at(vec2(i as f32, 0.0)).expect("finite")]))
                });
            }
            for (id, what) in [(ids[1], "arrow"), (ids[4], "pentagon")] {
                let mut points = page.shape_points(id).expect("corners");
                let mut time = |what: &str, call: &dyn Fn(&[f32]) -> usize| {
                    let start = std::time::Instant::now();
                    for i in 0..2_000 {
                        points[1] = vec2(120.0 + (i % 100) as f32, 70.0 + (i / 20) as f32);
                        std::hint::black_box(call(&flat(&points)));
                    }
                    println!("{what}, {above} strokes above: {:.2} us", start.elapsed().as_secs_f64() * 1e6 / 2_000.0);
                };
                time(&format!("shapeSnap {what}"), &|c| page.shape_snap(id, c, 1, Some(&grid), None).expect("snap").1 as usize);
                time(&format!("shapeOutline {what}"), &|c| page.shape_outline(id, c).len());
            }
        }
    }
}
