//! Erasers: whole-stroke removal and precise ("pixel") erasing that cuts strokes.
//!
//! Both work on the centreline of a stroke (the polyline through its samples). The eraser
//! sweeps a capsule between two consecutive eraser positions:
//!
//! - the **stroke eraser** removes every stroke whose inked area the capsule touches;
//! - the **pixel eraser** removes the parts of the centreline inside the capsule (grown by a
//!   share of the stroke width, so the round caps of the remaining pieces end at the eraser
//!   edge) and turns what is left into independent strokes with interpolated end samples.

use std::sync::Arc;

use crate::error::{EngineError, Result};
use crate::geom::{dist_sq_point_segment, dist_sq_segment_segment, Rect, Vec2};
use crate::model::{kind, Element, ElementList, Stroke, StrokeData, STROKE_CURVE, STROKE_CUT_END, STROKE_CUT_START, STROKE_POLYLINE};
use crate::page::{Page, DIRTY_MARGIN};

/// What an erase gesture does to the strokes it touches.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum EraseMode {
    /// Remove whole strokes (`ERASE_STROKE`).
    Stroke,
    /// Cut strokes at the eraser edge (`ERASE_PIXEL`).
    Pixel,
}

impl EraseMode {
    /// Decodes an `ERASE_*` constant.
    pub fn from_code(code: i64) -> Result<EraseMode> {
        match code {
            0 => Ok(EraseMode::Stroke),
            1 => Ok(EraseMode::Pixel),
            _ => Err(EngineError::arg(format!("unknown erase mode {code}"))),
        }
    }
}

/// The swept eraser between two consecutive positions.
#[derive(Clone, Copy, Debug)]
struct Capsule {
    a: Vec2,
    b: Vec2,
    radius: f32,
}

impl Capsule {
    fn bounds(&self) -> Rect {
        Rect::from_corners(self.a, self.b).inflate(self.radius)
    }

    /// True when the capsule touches the inked area of the stroke.
    fn touches(&self, stroke: &Stroke) -> bool {
        let reach = self.radius + stroke.ink_radius();
        let reach_sq = reach * reach;
        match stroke.samples.as_slice() {
            [] => false,
            [only] => dist_sq_point_segment(only.pos(), self.a, self.b) <= reach_sq,
            samples => samples.windows(2).any(|w| dist_sq_segment_segment(w[0].pos(), w[1].pos(), self.a, self.b) <= reach_sq),
        }
    }
}

/// Parameter in `[0, 1]` of the point on `p0`-`p1` that is closest to the segment `a`-`b`.
fn closest_param(p0: Vec2, p1: Vec2, a: Vec2, b: Vec2) -> f32 {
    let (d1, d2, r) = (p1 - p0, b - a, p0 - a);
    let (len1, len2, f) = (d1.length_sq(), d2.length_sq(), d2.dot(r));
    if len1 <= f32::EPSILON {
        return 0.0;
    }
    let c = d1.dot(r);
    if len2 <= f32::EPSILON {
        return (-c / len1).clamp(0.0, 1.0);
    }
    let mixed = d1.dot(d2);
    let denom = len1 * len2 - mixed * mixed;
    let mut s = if denom > f32::EPSILON { ((mixed * f - c * len2) / denom).clamp(0.0, 1.0) } else { 0.0 };
    let t = (mixed * s + f) / len2;
    if t < 0.0 {
        s = (-c / len1).clamp(0.0, 1.0);
    } else if t > 1.0 {
        s = ((mixed - c) / len1).clamp(0.0, 1.0);
    }
    s
}

/// The part `[t0, t1]` of the segment `p0`-`p1` that lies within `dist` of the capsule axis.
/// A capsule is convex, so the part is a single interval.
fn erased_interval(p0: Vec2, p1: Vec2, capsule: &Capsule, dist: f32) -> Option<(f32, f32)> {
    let dist_sq = dist * dist;
    let inside = |t: f32| dist_sq_point_segment(p0.lerp(p1, t), capsule.a, capsule.b) < dist_sq;
    let deepest = closest_param(p0, p1, capsule.a, capsule.b);
    if !inside(deepest) {
        return None;
    }
    // Bisect from the deepest point towards each end for the boundary crossing.
    let boundary = |mut outside: f32| {
        let mut within = deepest;
        for _ in 0..20 {
            let mid = 0.5 * (within + outside);
            if inside(mid) {
                within = mid;
            } else {
                outside = mid;
            }
        }
        outside
    };
    let t0 = if inside(0.0) { 0.0 } else { boundary(0.0) };
    let t1 = if inside(1.0) { 1.0 } else { boundary(1.0) };
    Some((t0, t1))
}

/// Cuts the stroke at the capsule. Returns `None` when the stroke is not affected, otherwise
/// the remaining pieces (ids are assigned by the caller; `id` is 0).
fn cut_stroke(stroke: &Stroke, capsule: &Capsule) -> Option<Vec<StrokeData>> {
    let half = stroke.ink_radius();
    let dist = capsule.radius + half.min(0.5 * capsule.radius);
    let samples = &stroke.samples;
    if samples.len() < 2 {
        let hit = samples.first().is_some_and(|s| dist_sq_point_segment(s.pos(), capsule.a, capsule.b) < dist * dist);
        return hit.then(Vec::new);
    }

    // Erased intervals in the global parameter "sample index + t", merged where they touch.
    let mut erased: Vec<(f32, f32)> = Vec::new();
    for (i, pair) in samples.windows(2).enumerate() {
        if let Some((t0, t1)) = erased_interval(pair[0].pos(), pair[1].pos(), capsule, dist) {
            let (u0, u1) = (i as f32 + t0, i as f32 + t1);
            match erased.last_mut() {
                Some(last) if u0 <= last.1 + 1e-4 => last.1 = last.1.max(u1),
                _ => erased.push((u0, u1)),
            }
        }
    }
    if erased.is_empty() {
        return None;
    }

    let end = (samples.len() - 1) as f32;
    let min_length = (0.5 * stroke.width).max(0.3);
    let sample_at = |u: f32| {
        let i = (u.floor() as usize).min(samples.len() - 2);
        samples[i].lerp(&samples[i + 1], u - i as f32)
    };
    let mut pieces = Vec::new();
    let mut start = 0.0f32;
    let mut emit = |from: f32, to: f32| {
        if to - from <= 1e-4 {
            return;
        }
        let mut kept = vec![sample_at(from)];
        kept.extend(samples.iter().enumerate().filter(|(i, _)| (*i as f32) > from && (*i as f32) < to).map(|(_, s)| *s));
        kept.push(sample_at(to));
        let length: f32 = kept.windows(2).map(|w| w[0].pos().distance(w[1].pos())).sum();
        if length < min_length {
            return; // a leftover crumb
        }
        // Ends created by the eraser are blunt; the original ends keep their character. A
        // polyline (shape) stays a polyline but is no longer a shape, nor a curve with nodes.
        let mut flags = stroke.flags & !(STROKE_CUT_START | STROKE_CUT_END | STROKE_CURVE);
        flags |= if from > 0.0 { STROKE_CUT_START } else { stroke.flags & STROKE_CUT_START };
        flags |= if to < end { STROKE_CUT_END } else { stroke.flags & STROKE_CUT_END };
        if stroke.is_polyline() {
            flags |= STROKE_POLYLINE;
        }
        pieces.push(StrokeData { id: 0, flags, samples: kept, shape: None, ..stroke.data().clone() });
    };
    for &(u0, u1) in &erased {
        emit(start, u0);
        start = u1;
    }
    emit(start, end);
    Some(pieces)
}

/// The strokes of `kind_mask` the capsule erases or cuts: their places in `elements`, from the
/// bottom up, and what is left of each (the pieces have no id yet). Runs for every event of the
/// eraser over everything on the page, so what is not hit is only looked at.
fn reached(elements: &ElementList, capsule: &Capsule, mode: EraseMode, kind_mask: u32) -> Vec<(usize, Vec<StrokeData>)> {
    let area = capsule.bounds();
    let erase = |element: &Element| {
        let stroke = element.as_stroke().filter(|s| s.kind_bit() & kind_mask != 0 && s.bounds().intersects(&area))?;
        match mode {
            EraseMode::Stroke => capsule.touches(stroke).then(Vec::new),
            EraseMode::Pixel => cut_stroke(stroke, capsule),
        }
    };
    elements.iter().enumerate().filter_map(|(index, element)| Some((index, erase(element)?))).collect()
}

/// An erase gesture between `eraseBegin` and `eraseEnd`. The whole gesture is one undo step.
pub struct EraseSession {
    page: Arc<Page>,
    mode: EraseMode,
    radius: f32,
    kind_mask: u32,
    last: Option<Vec2>,
    /// History epoch of the undo step this gesture created; a different epoch means someone
    /// else touched the history in between and the next change needs a step of its own.
    epoch: Option<u64>,
    erased_any: bool,
}

impl EraseSession {
    /// Starts an erase gesture on `page`.
    pub fn new(page: Arc<Page>, mode: EraseMode, radius: f32, kind_mask: u32) -> Result<EraseSession> {
        if !(radius.is_finite() && radius > 0.0) {
            return Err(EngineError::arg(format!("eraser radius {radius} is not positive")));
        }
        Ok(EraseSession { page, mode, radius, kind_mask: kind_mask & kind::STROKES, last: None, epoch: None, erased_any: false })
    }

    /// Moves the eraser through `n` points (`x, y` pairs). Returns the dirty area, empty when
    /// nothing was erased.
    pub fn move_to(&mut self, points: &[f32], n: usize) -> Result<Rect> {
        let floats = n.checked_mul(2).filter(|&len| len <= points.len()).ok_or_else(|| {
            EngineError::arg(format!("points holds {} floats, {n} positions need {}", points.len(), n.saturating_mul(2)))
        })?;
        let mut capsules = Vec::with_capacity(n);
        for p in points[..floats].chunks_exact(2).map(|p| Vec2 { x: p[0], y: p[1] }).filter(|p| p.is_finite()) {
            capsules.push(Capsule { a: self.last.unwrap_or(p), b: p, radius: self.radius });
            self.last = Some(p);
        }
        if capsules.is_empty() {
            return Ok(Rect::EMPTY);
        }

        let (mode, kind_mask, own_epoch) = (self.mode, self.kind_mask, self.epoch);
        let (dirty, epoch) = self.page.mutate(|state| {
            let mut elements = state.elements.clone();
            let mut dirty = Rect::EMPTY;
            for capsule in &capsules {
                // How far the strokes behind have moved: a stroke went, its pieces came.
                let mut shift = 0isize;
                for (index, pieces) in reached(&elements, capsule, mode, kind_mask) {
                    let place = index.saturating_add_signed(shift);
                    dirty.extend(&elements.remove(place).bounds());
                    shift += pieces.len() as isize - 1;
                    for (at, mut piece) in (place..).zip(pieces) {
                        piece.id = state.alloc_id();
                        elements.insert(at, Arc::new(Element::Stroke(Stroke::new(piece))));
                    }
                }
            }
            if dirty.is_empty() {
                return (dirty, own_epoch);
            }
            if own_epoch == Some(state.epoch()) {
                state.amend(elements);
            } else {
                state.commit(elements);
            }
            state.only_ink = true;
            state.prune_selection();
            (dirty.inflate(DIRTY_MARGIN), Some(state.epoch()))
        });
        self.epoch = epoch;
        self.erased_any |= !dirty.is_empty();
        Ok(dirty)
    }

    /// Ends the gesture; returns whether it erased anything.
    pub fn end(&mut self) -> bool {
        self.erased_any
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::geom::vec2;
    use crate::model::{Brush, Sample, ShapeKind, ShapeMeta};
    use crate::testutil::{line_samples, stroke_data, temp_dir, wavy_stroke, Rng};

    fn page_with_lines() -> (Arc<Page>, Vec<u64>) {
        let page = Page::open(&temp_dir("erase").join("p.bnp")).expect("open");
        let mut ids = Vec::new();
        // Three horizontal pen lines and one highlighter line, 20 pt apart.
        for (i, brush) in [Brush::Ballpoint, Brush::Fountain, Brush::Felt, Brush::Highlighter].into_iter().enumerate() {
            let y = 20.0 + 20.0 * i as f32;
            let width = if brush == Brush::Highlighter { 8.0 } else { 2.0 };
            ids.push(page.add_stroke(|id| Stroke::new(stroke_data(id, brush, width, line_samples(vec2(10.0, y), vec2(110.0, y), 1.0)))).0);
        }
        (page, ids)
    }

    fn strokes(page: &Page) -> Vec<StrokeData> {
        page.view().elements.iter().filter_map(|e| e.as_stroke()).map(|s| s.data().clone()).collect()
    }

    #[test]
    fn stroke_eraser_removes_touched_strokes_in_one_undo_step() {
        let (page, ids) = page_with_lines();
        // Far away: nothing happens, no undo step.
        let mut idle = EraseSession::new(page.clone(), EraseMode::Stroke, 3.0, kind::STROKE).expect("session");
        assert!(idle.move_to(&[200.0, 200.0, 210.0, 200.0], 2).expect("move").is_empty());
        assert!(!idle.end());
        let revision = page.revision();
        let mut session = EraseSession::new(page.clone(), EraseMode::Stroke, 3.0, kind::STROKE).expect("session");
        // Sweep down across the first two lines in two calls. The stroke width counts: the
        // capsule ends 4 pt above the first centreline, which is radius 3 + half width 1.
        let dirty = session.move_to(&[50.0, 14.0, 50.0, 16.0], 2).expect("move");
        assert!(!dirty.is_empty() && dirty.contains(vec2(10.0, 20.0)) && !dirty.contains(vec2(50.0, 40.0)));
        assert!(!session.move_to(&[50.0, 45.0], 1).expect("move").is_empty());
        assert!(session.end());
        let left: Vec<u64> = strokes(&page).iter().map(|s| s.id).collect();
        assert_eq!(left, ids[2..]);
        assert!(page.revision() > revision);

        // One undo restores both strokes.
        page.undo().expect("undo");
        assert_eq!(strokes(&page).len(), 4);
        assert!(page.undo().is_some(), "the next undo is the stroke before the gesture");
        assert_eq!(strokes(&page).len(), 3);
    }

    #[test]
    fn kind_mask_protects_other_strokes() {
        let (page, ids) = page_with_lines();
        let mut session = EraseSession::new(page.clone(), EraseMode::Stroke, 4.0, kind::HIGHLIGHT).expect("session");
        session.move_to(&[60.0, 10.0, 60.0, 90.0], 2).expect("move");
        let left: Vec<u64> = strokes(&page).iter().map(|s| s.id).collect();
        assert_eq!(left, ids[..3], "only the highlighter is erased");
        let mut nothing = EraseSession::new(page.clone(), EraseMode::Stroke, 4.0, kind::IMAGE).expect("session");
        assert!(nothing.move_to(&[60.0, 10.0, 60.0, 90.0], 2).expect("move").is_empty());
        assert!(!nothing.end());
        assert!(EraseSession::new(page.clone(), EraseMode::Pixel, 0.0, kind::ALL).is_err());
        assert!(session.move_to(&[1.0, 2.0], 2).is_err(), "short array");
        assert!(EraseMode::from_code(2).is_err());
    }

    #[test]
    fn pixel_eraser_cuts_at_the_eraser_edge() {
        let (page, ids) = page_with_lines();
        let mut session = EraseSession::new(page.clone(), EraseMode::Pixel, 5.0, kind::STROKES).expect("session");
        // A tap on the ballpoint line (width 2) at x = 60.
        let dirty = session.move_to(&[60.0, 20.0], 1).expect("move");
        assert!(!dirty.is_empty());
        let all = strokes(&page);
        assert_eq!(all.len(), 5, "one stroke became two");
        let (left, right) = (&all[0], &all[1]);
        assert!(left.id > ids[3] && right.id > left.id, "fragments get fresh ids and keep the z position");
        assert_eq!((left.brush, left.argb, left.width, left.created_ms), (Brush::Ballpoint, all[2].argb, 2.0, left.created_ms));
        // Cut distance: radius 5 + half width 1.
        let (cut_left, cut_right) = (left.samples.last().expect("samples"), right.samples.first().expect("samples"));
        assert!((cut_left.x - 54.0).abs() < 0.02 && (cut_right.x - 66.0).abs() < 0.02, "{} {}", cut_left.x, cut_right.x);
        assert_eq!(left.samples.first().map(|s| s.x), Some(10.0));
        assert_eq!(right.samples.last().map(|s| s.x), Some(110.0));
        assert_eq!((left.flags, right.flags), (STROKE_CUT_END, STROKE_CUT_START));
        // Time is interpolated along the stroke (4 ms per pt in the fixture).
        assert!((cut_left.dt_ms - 176.0).abs() < 0.5, "{}", cut_left.dt_ms);

        // Dragging along the line erases everything up to a crumb at the end, which is dropped.
        session.move_to(&[100.0, 20.0, 104.5, 20.0], 2).expect("move");
        let all = strokes(&page);
        assert_eq!(all.len(), 4, "the right fragment is gone entirely");
        assert!(all[0].samples.last().expect("samples").x < 54.1);
        assert!(session.end());
        page.undo().expect("undo");
        assert_eq!(strokes(&page).len(), 4);
        assert_eq!(strokes(&page)[0].id, ids[0], "one undo step restores the original stroke");
    }

    #[test]
    fn pixel_eraser_handles_dots_shapes_and_repeated_cuts() {
        let page = Page::open(&temp_dir("erase-shapes").join("p.bnp")).expect("open");
        let dot = Sample::quantized(20.0, 20.0, 0.5, 0.0, 0.0).expect("finite");
        page.add_stroke(|id| Stroke::new(stroke_data(id, Brush::Ballpoint, 2.0, vec![dot])));
        let corners = [vec2(40.0, 40.0), vec2(140.0, 40.0), vec2(140.0, 100.0), vec2(40.0, 100.0), vec2(40.0, 40.0)];
        page.add_stroke(|id| {
            let mut data = stroke_data(id, Brush::Shape, 2.0, corners.iter().filter_map(|c| Sample::at(*c)).collect());
            data.shape = Some(ShapeMeta { kind: ShapeKind::Rectangle, points: corners[..4].to_vec() });
            Stroke::new(data)
        });

        let mut session = EraseSession::new(page.clone(), EraseMode::Pixel, 4.0, kind::STROKES).expect("session");
        session.move_to(&[21.0, 21.0], 1).expect("move");
        assert_eq!(strokes(&page).len(), 1, "the dot is erased as a whole");

        // Cut the top edge of the rectangle. The polyline starts at a corner, so the cut
        // leaves a short piece before it and a long piece running around the other corners.
        session.move_to(&[90.0, 40.0], 1).expect("move");
        let pieces = strokes(&page);
        assert_eq!(pieces.len(), 2);
        for piece in &pieces {
            assert!(piece.shape.is_none() && piece.is_polyline(), "shape flag lost, polyline kept");
            assert_eq!(piece.brush, Brush::Shape);
        }
        assert_eq!(pieces[0].samples.len(), 2, "corner to cut");
        assert_eq!(pieces[1].samples.len(), 5, "cut, three corners, back to the start corner");

        // Erasing across both pieces again keeps working on the fragments.
        session.move_to(&[40.0, 70.0], 1).expect("move");
        assert_eq!(strokes(&page).len(), 3);
        while page.undo().is_some() {}
        assert_eq!(page.element_count(kind::ALL), 0);
    }

    #[test]
    fn undo_in_the_middle_of_a_gesture_starts_a_new_step() {
        let (page, _) = page_with_lines();
        let mut session = EraseSession::new(page.clone(), EraseMode::Stroke, 3.0, kind::STROKES).expect("session");
        session.move_to(&[50.0, 20.0], 1).expect("move");
        page.undo().expect("undo the first erase");
        assert_eq!(strokes(&page).len(), 4);
        // The eraser sweeps on from its last position, across the restored line and the next.
        session.move_to(&[50.0, 40.0], 1).expect("move");
        assert_eq!(strokes(&page).len(), 2);
        page.undo().expect("the second erase has its own step");
        assert_eq!(strokes(&page).len(), 4);
        assert!(page.can_undo(), "the strokes themselves are still undoable");
    }

    /// What erasing means, one element after the other: the reference for [`reached`].
    fn erased_one_by_one(elements: &mut ElementList, capsule: &Capsule, mode: EraseMode, kind_mask: u32, next_id: &mut u64) {
        let area = capsule.bounds();
        let mut index = 0;
        while index < elements.len() {
            let element = elements[index].clone();
            let stroke = element.as_stroke().filter(|s| s.kind_bit() & kind_mask != 0 && s.bounds().intersects(&area));
            let pieces = stroke.and_then(|stroke| match mode {
                EraseMode::Stroke => capsule.touches(stroke).then(Vec::new),
                EraseMode::Pixel => cut_stroke(stroke, capsule),
            });
            let Some(pieces) = pieces else {
                index += 1;
                continue;
            };
            elements.remove(index);
            for mut piece in pieces {
                piece.id = *next_id;
                *next_id += 1;
                elements.insert(index, Arc::new(Element::Stroke(Stroke::new(piece))));
                index += 1;
            }
        }
    }

    #[test]
    fn dense_ink_is_erased_like_one_stroke_after_the_other() {
        let mut rng = Rng(77);
        for (round, mode) in [EraseMode::Stroke, EraseMode::Pixel].into_iter().cycle().take(12).enumerate() {
            let page = Page::open(&temp_dir("erase-dense").join("p.bnp")).expect("open");
            let brushes = [Brush::Ballpoint, Brush::Pencil, Brush::Highlighter, Brush::Fountain];
            for i in 0..140u32 {
                let (x, y) = (rng.range(0.0, 160.0), rng.range(0.0, 120.0));
                page.add_stroke(|id| Stroke::new(wavy_stroke(id, brushes[i as usize % 4], x, y, 1.5)));
                if i % 20 == 0 {
                    page.add_box(kind::TEXT, crate::geom::Affine::IDENTITY, 100.0, 100.0, i.to_string(), 0).expect("box");
                }
            }
            let kind_mask = if round % 3 == 0 { kind::STROKE } else { kind::STROKES };
            let mut expected = page.view().elements.clone();
            let mut next_id = expected.iter().map(|e| e.id()).max().unwrap_or(0) + 1;
            let mut session = EraseSession::new(page.clone(), mode, 4.0, kind_mask).expect("session");
            let mut last: Option<Vec2> = None;
            let mut p = vec2(rng.range(0.0, 200.0), rng.range(0.0, 130.0));
            for _ in 0..10 {
                let points: Vec<f32> = (0..3)
                    .flat_map(|_| {
                        p += vec2(rng.range(-14.0, 14.0), rng.range(-14.0, 14.0));
                        [p.x, p.y]
                    })
                    .collect();
                for q in points.chunks_exact(2).map(|q| vec2(q[0], q[1])) {
                    let capsule = Capsule { a: last.unwrap_or(q), b: q, radius: 4.0 };
                    erased_one_by_one(&mut expected, &capsule, mode, kind_mask, &mut next_id);
                    last = Some(q);
                }
                session.move_to(&points, 3).expect("move");
                let elements = page.view().elements.clone();
                assert_eq!(elements.len(), expected.len());
                for (got, want) in elements.iter().zip(expected.iter()) {
                    assert_eq!(got.id(), want.id());
                    assert_eq!(got.as_stroke().map(|s| s.data()), want.as_stroke().map(|s| s.data()));
                }
            }
            assert!(session.end(), "round {round} erased something");
        }
    }

    #[test]
    fn an_eraser_that_hits_nothing_leaves_the_page_as_it_is() {
        let (page, _) = page_with_lines();
        let before = page.view();
        let mut session = EraseSession::new(page.clone(), EraseMode::Pixel, 3.0, kind::STROKES).expect("session");
        for i in 0..50 {
            assert!(session.move_to(&[200.0, 200.0 + i as f32], 1).expect("move").is_empty());
        }
        assert!(Arc::ptr_eq(&before, &page.view()), "readers keep the view they have");
    }

    #[test]
    fn interval_of_a_segment_inside_a_capsule() {
        let capsule = Capsule { a: vec2(0.0, 0.0), b: vec2(10.0, 0.0), radius: 2.0 };
        let (t0, t1) = erased_interval(vec2(5.0, -10.0), vec2(5.0, 10.0), &capsule, 2.0).expect("crosses");
        assert!((t0 - 0.4).abs() < 1e-3 && (t1 - 0.6).abs() < 1e-3);
        let (t0, t1) = erased_interval(vec2(-10.0, 0.0), vec2(20.0, 0.0), &capsule, 2.0).expect("along");
        assert!((t0 - 8.0 / 30.0).abs() < 1e-3 && (t1 - 22.0 / 30.0).abs() < 1e-3);
        assert_eq!(erased_interval(vec2(1.0, 0.5), vec2(2.0, -0.5), &capsule, 2.0), Some((0.0, 1.0)));
        assert!(erased_interval(vec2(-10.0, 3.0), vec2(20.0, 3.0), &capsule, 2.0).is_none());
        assert!(erased_interval(vec2(5.0, 5.0), vec2(5.0, 5.0), &capsule, 2.0).is_none());
    }
}
