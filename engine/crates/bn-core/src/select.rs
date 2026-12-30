//! Selection: picking elements and editing the picked set.
//!
//! The selection is a set of element ids kept next to the page content. It is not part of the
//! undo history; every edit of the selected elements is one undo step.

use std::sync::Arc;

use crate::error::{EngineError, Result};
use crate::geom::{point_in_polygon, resample, vec2, Affine, Rect, Vec2};
use crate::hit;
use crate::model::{quantum, BoxElement, Brush, Element, ElementList, Sample, Stroke, StrokeData, STROKE_EXACT_COLOR, WIDTH_RANGE};
use crate::page::{Page, PageState, DIRTY_MARGIN};
use crate::render::Paper;
use crate::shapes;

/// [`Page::selection_ink`]: some neutral ink follows its ground.
pub const INK_ADAPTS: u32 = 1;
/// [`Page::selection_ink`]: some neutral ink always keeps its stored colour.
pub const INK_EXACT: u32 = 2;

/// Share of a stroke that must lie inside a lasso or rectangle for the stroke to be selected.
const INSIDE_SHARE: f32 = 0.6;
/// Number of points along a stroke that are tested against the selection area.
const PROBES: usize = 32;

/// Elements copied from a page, ready to be pasted into any page.
#[derive(Debug)]
pub struct Clipboard {
    elements: Vec<Arc<Element>>,
    /// Bounds of the ink (sample boxes and element boxes), used to centre a paste.
    bounds: Rect,
}

impl Default for Clipboard {
    fn default() -> Clipboard {
        Clipboard { elements: Vec::new(), bounds: Rect::EMPTY }
    }
}

impl Clipboard {
    /// Number of elements on the clipboard.
    pub fn len(&self) -> usize {
        self.elements.len()
    }

    /// True when the clipboard holds nothing.
    pub fn is_empty(&self) -> bool {
        self.elements.is_empty()
    }
}

/// `PROBES` points spread evenly along the centreline of a stroke, a single one for a dot.
fn probe_points(stroke: &Stroke) -> Vec<Vec2> {
    let path: Vec<Vec2> = stroke.samples.iter().map(Sample::pos).collect();
    let mut points = vec![Vec2::ZERO; if path.is_empty() { 0 } else { PROBES }];
    if resample(&path, &mut points) <= 0.0 {
        points.truncate(1);
    }
    points
}

/// True when the element counts as enclosed by the area described by `inside`.
fn is_enclosed(element: &Element, inside: &dyn Fn(Vec2) -> bool) -> bool {
    match element {
        Element::Stroke(stroke) => {
            let probes = probe_points(stroke);
            let hits = probes.iter().filter(|p| inside(**p)).count();
            !probes.is_empty() && hits as f32 >= INSIDE_SHARE * probes.len() as f32
        }
        Element::Box(b) => inside(b.matrix.apply(Vec2 { x: b.w * 0.5, y: b.h * 0.5 })),
    }
}

/// Bounds that follow the ink closely: the outline box of a stroke, the box of a box element.
fn tight_bounds(element: &Element) -> Rect {
    match element {
        Element::Stroke(stroke) => stroke.outline().bounds,
        Element::Box(b) => b.bounds(),
    }
}

fn corners(area: &Rect) -> [Vec2; 4] {
    [vec2(area.l, area.t), vec2(area.r, area.t), vec2(area.r, area.b), vec2(area.l, area.b)]
}

/// True when `matrix` maps the element to where there are numbers. [`transformed`] would lose a
/// part of any other: the points of a stroke, or the place of a box.
pub(crate) fn stays_finite(element: &Element, matrix: &Affine) -> bool {
    match element {
        Element::Stroke(stroke) => {
            let b = stroke.bounds();
            // The points of a shape an older version stretched can lie far outside of its bounds.
            let points = stroke.shape.iter().flat_map(|shape| &shape.points);
            (b.is_empty() || corners(&b).iter().all(|p| matrix.apply(*p).is_finite())) && points.into_iter().all(|p| matrix.apply(*p).is_finite())
        }
        Element::Box(b) => b.matrix.then(matrix).is_finite(),
    }
}

/// True when `matrix` leaves the element where a page file can store it. Ink that goes farther
/// out ends up at that limit: a line becomes a dot. What an older version left out there may stay
/// there, as far as there are numbers.
pub(crate) fn stays_in_range(element: &Element, matrix: &Affine) -> bool {
    let Element::Stroke(stroke) = element else { return stays_finite(element, matrix) };
    let fits = |p: Vec2| p.x.abs() <= quantum::POS_RANGE && p.y.abs() <= quantum::POS_RANGE;
    let keeps = |area: Rect| corners(&area).iter().all(|p| fits(matrix.apply(*p)));
    // The bounds are at hand, but they have the width of the line, too.
    let is_kept = stroke.bounds().is_empty() || keeps(stroke.bounds()) || keeps(stroke.path_bounds());
    let mut points = stroke.shape.iter().flat_map(|shape| &shape.points);
    is_kept && points.all(|p| fits(matrix.apply(*p)) || !fits(*p)) && stays_finite(element, matrix)
}

/// Applies `matrix` to an element, giving the result the id `id` and optionally a new time.
pub(crate) fn transformed(element: &Element, matrix: &Affine, id: u64, created_ms: Option<i64>) -> Element {
    match element {
        Element::Stroke(stroke) => {
            let source = stroke.data();
            let shape = source.shape.as_ref().map(|shape| shapes::transform_shape(shape, matrix));
            let samples = match &shape {
                // Shapes are regenerated from their description so they stay crisp when scaled.
                Some(shape) => shapes::shape_samples(shape),
                None => source
                    .samples
                    .iter()
                    .filter_map(|s| {
                        let p = matrix.apply(s.pos());
                        Sample::quantized(p.x, p.y, s.pressure, s.tilt, s.dt_ms)
                    })
                    .collect(),
            };
            Element::Stroke(Stroke::new(StrokeData {
                id,
                width: (source.width * matrix.mean_scale()).clamp(WIDTH_RANGE.0, WIDTH_RANGE.1),
                created_ms: created_ms.unwrap_or(source.created_ms),
                samples,
                shape,
                ..source.clone()
            }))
        }
        Element::Box(b) => Element::Box(BoxElement {
            id,
            matrix: b.matrix.then(matrix),
            created_ms: created_ms.unwrap_or(b.created_ms),
            ..b.clone()
        }),
    }
}

impl PageState {
    /// Selects exactly the elements for which `pick` returns true. Returns their number and
    /// the dirty area.
    fn select_where(&mut self, pick: impl Fn(&Element) -> bool) -> (usize, Rect) {
        let ids: Vec<u64> = self.elements.iter().filter(|e| pick(e)).map(|e| e.id()).collect();
        let count = ids.len();
        (count, self.set_selection(ids))
    }

    /// Replaces every selected element by `edit(element)` (same id) as one undo step. Elements
    /// for which `edit` returns `None` stay as they are. Returns the dirty area.
    fn edit_selected(&mut self, edit: impl Fn(&Element) -> Option<Element>) -> Rect {
        let mut elements = self.elements.clone();
        let mut dirty = Rect::EMPTY;
        for (index, element) in self.elements.iter().enumerate() {
            if !self.is_selected(element.id()) {
                continue;
            }
            if let Some(new) = edit(element) {
                dirty.extend(&element.bounds());
                dirty.extend(&new.bounds());
                elements.set(index, Arc::new(new));
            }
        }
        if dirty.is_empty() {
            return dirty;
        }
        self.commit(elements);
        dirty.inflate(DIRTY_MARGIN)
    }

    /// [`PageState::append_copies`] whose copies become the selection. Returns their number and
    /// the dirty area. Nothing is copied when a copy would lie where there are no numbers.
    fn add_copies(&mut self, source: &[Arc<Element>], matrix: &Affine, created_ms: Option<i64>) -> (usize, Rect) {
        if !source.iter().all(|e| stays_finite(e, matrix)) {
            return (0, Rect::EMPTY);
        }
        let (ids, dirty) = self.append_copies(source, matrix, created_ms);
        let count = ids.len();
        if count == 0 {
            return (0, dirty);
        }
        (count, dirty.union(&self.set_selection(ids)))
    }

    fn selected(&self) -> Vec<Arc<Element>> {
        self.elements.iter().filter(|e| self.is_selected(e.id())).cloned().collect()
    }
}

impl Page {
    // -----------------------------------------------------------------------------------------
    // Picking
    // -----------------------------------------------------------------------------------------

    /// Selects the elements of `kind_mask` enclosed by the closed polygon: strokes with at
    /// least 60 % of their length inside, boxes whose centre is inside.
    pub fn select_lasso(&self, polygon: &[Vec2], kind_mask: u32) -> (usize, Rect) {
        let area = Rect::from_points(polygon.iter().copied());
        self.mutate(|state| {
            state.select_where(|e| {
                polygon.len() >= 3
                    && e.kind_bit() & kind_mask != 0
                    && e.bounds().intersects(&area)
                    && is_enclosed(e, &|p| point_in_polygon(p, polygon))
            })
        })
    }

    /// Selects the elements of `kind_mask` enclosed by the rectangle (same rule as the lasso).
    pub fn select_rect(&self, area: Rect, kind_mask: u32) -> (usize, Rect) {
        self.mutate(|state| {
            state.select_where(|e| e.kind_bit() & kind_mask != 0 && e.bounds().intersects(&area) && is_enclosed(e, &|p| area.contains(p)))
        })
    }

    /// Selects the top-most element of `kind_mask` within `tolerance` of `p`; selects nothing
    /// when there is none.
    pub fn select_at(&self, p: Vec2, tolerance: f32, kind_mask: u32) -> (usize, Rect) {
        self.mutate(|state| {
            let hit = hit::top_most(&state.elements, p, tolerance, kind_mask).map(|e| e.id());
            (usize::from(hit.is_some()), state.set_selection(hit.into_iter().collect()))
        })
    }

    /// Selects the existing elements among `ids`.
    pub fn select_ids(&self, ids: &[u64]) -> (usize, Rect) {
        let mut wanted = ids.to_vec();
        wanted.sort_unstable();
        self.mutate(|state| state.select_where(|e| wanted.binary_search(&e.id()).is_ok()))
    }

    /// Selects every element of `kind_mask`.
    pub fn select_all(&self, kind_mask: u32) -> (usize, Rect) {
        self.mutate(|state| state.select_where(|e| e.kind_bit() & kind_mask != 0))
    }

    /// Clears the selection. Returns the dirty area, empty when nothing was selected.
    pub fn selection_clear(&self) -> Rect {
        self.mutate(|state| state.set_selection(Vec::new()))
    }

    /// Ids of the selected elements in z-order.
    pub fn selection_ids(&self) -> Vec<u64> {
        let view = self.view();
        view.elements.iter().map(|e| e.id()).filter(|id| view.is_selected(*id)).collect()
    }

    /// Tight bounds of the selection and the mask of selected kinds (0 = nothing selected).
    pub fn selection_bounds(&self) -> (u32, Rect) {
        let view = self.view();
        let mut mask = 0;
        let mut bounds = Rect::EMPTY;
        for element in view.elements.iter().filter(|e| view.is_selected(e.id())) {
            mask |= element.kind_bit();
            bounds.extend(&tight_bounds(element));
        }
        (mask, bounds)
    }

    // -----------------------------------------------------------------------------------------
    // Editing
    // -----------------------------------------------------------------------------------------

    /// Applies an affine map to the selected elements. Stroke widths scale with the mean scale.
    /// Nothing changes when the map would lose the selection: it collapses the plane or moves an
    /// element to where there are no numbers.
    pub fn selection_transform(&self, matrix: &Affine) -> Result<Rect> {
        if !matrix.is_finite() {
            return Err(EngineError::arg("non-finite transform"));
        }
        if matrix.invert().is_none() || *matrix == Affine::IDENTITY {
            return Ok(Rect::EMPTY); // a collapsed selection could never be recovered
        }
        Ok(self.mutate(|state| {
            if !state.elements.iter().filter(|e| state.is_selected(e.id())).all(|e| stays_finite(e, matrix)) {
                return Rect::EMPTY;
            }
            state.edit_selected(|e| Some(transformed(e, matrix, e.id(), None)))
        }))
    }

    /// Style of the selected strokes: `(common colour, mean nominal width)`. The colour is `None`
    /// when the selected strokes differ in colour; the result is `None` when no stroke is selected.
    pub fn selection_stroke_style(&self) -> Option<(Option<u32>, f32)> {
        let view = self.view();
        let mut color: Option<Option<u32>> = None;
        let mut sum = 0.0f32;
        let mut n = 0u32;
        for stroke in view.elements.iter().filter(|e| view.is_selected(e.id())).filter_map(|e| e.as_stroke()) {
            // The alpha of a pencil stroke is its tone, not part of its colour.
            let argb = if stroke.has_grain() { stroke.argb | 0xFF00_0000 } else { stroke.argb };
            color = Some(match color {
                None => Some(argb),
                Some(Some(c)) if c == argb => Some(c),
                _ => None,
            });
            sum += stroke.width;
            n += 1;
        }
        color.map(|c| (c, sum / n as f32))
    }

    /// Recolours the selected strokes. Pencil strokes keep their alpha (their tone) and take
    /// only the red, green and blue of `argb`.
    pub fn selection_set_color(&self, argb: u32) -> Rect {
        self.mutate(|state| {
            state.edit_selected(|e| {
                let stroke = e.as_stroke()?;
                let argb = if stroke.has_grain() { (stroke.argb & 0xFF00_0000) | (argb & 0x00FF_FFFF) } else { argb };
                (stroke.argb != argb).then(|| Element::Stroke(Stroke::new(StrokeData { argb, ..stroke.data().clone() })))
            })
        })
    }

    /// Makes the selected ink (highlighters are never shown in another colour) keep its stored
    /// colour on every ground, or follow the ground again.
    pub fn selection_set_exact(&self, exact: bool) -> Rect {
        self.mutate(|state| {
            state.edit_selected(|e| {
                let stroke = e.as_stroke().filter(|s| s.brush != Brush::Highlighter)?;
                let flags = if exact { stroke.flags | STROKE_EXACT_COLOR } else { stroke.flags & !STROKE_EXACT_COLOR };
                (flags != stroke.flags).then(|| Element::Stroke(Stroke::new(StrokeData { flags, ..stroke.data().clone() })))
            })
        })
    }

    /// Which of the selected ink could be shown in another colour than it is stored in
    /// (`NativeEngine.selectionInk`): [`INK_ADAPTS`] when some neutral ink follows its ground,
    /// [`INK_EXACT`] when some keeps its colour. Coloured ink and highlighters do not count.
    pub fn selection_ink(&self) -> u32 {
        let view = self.view();
        view.elements
            .iter()
            .filter(|e| view.is_selected(e.id()))
            .filter_map(|e| e.as_stroke())
            .filter(|s| s.brush != Brush::Highlighter && Paper::is_neutral(s.argb))
            .fold(0, |mask, s| mask | if s.has_exact_color() { INK_EXACT } else { INK_ADAPTS })
    }

    /// Multiplies the width of the selected strokes by `factor`.
    pub fn selection_scale_width(&self, factor: f32) -> Result<Rect> {
        if !(factor.is_finite() && factor > 0.0) {
            return Err(EngineError::arg(format!("width factor {factor} is not positive")));
        }
        Ok(self.mutate(|state| {
            state.edit_selected(|e| {
                let stroke = e.as_stroke()?;
                let width = (stroke.width * factor).clamp(WIDTH_RANGE.0, WIDTH_RANGE.1);
                (width != stroke.width).then(|| Element::Stroke(Stroke::new(StrokeData { width, ..stroke.data().clone() })))
            })
        }))
    }

    /// Deletes the selected elements.
    pub fn selection_delete(&self) -> Rect {
        self.mutate(|state| {
            let mut dirty = Rect::EMPTY;
            let kept: ElementList = state
                .elements
                .iter()
                .filter(|e| {
                    let selected = state.is_selected(e.id());
                    if selected {
                        dirty.extend(&e.bounds());
                    }
                    !selected
                })
                .cloned()
                .collect();
            if dirty.is_empty() {
                return dirty;
            }
            let selection = state.selection.clone();
            state.close_text(|id| selection.binary_search(&id).is_ok());
            state.commit(kept);
            state.set_selection(Vec::new());
            dirty.inflate(DIRTY_MARGIN)
        })
    }

    /// Duplicates the selection offset by `(dx, dy)`; the copies are placed on top and become
    /// the selection. Returns their number and the dirty area.
    pub fn selection_duplicate(&self, dx: f32, dy: f32) -> Result<(usize, Rect)> {
        if !(dx.is_finite() && dy.is_finite()) {
            return Err(EngineError::arg("non-finite offset"));
        }
        Ok(self.mutate(|state| {
            let source = state.selected();
            state.add_copies(&source, &Affine::translation(dx, dy), None)
        }))
    }

    /// Moves the selection to the top or the bottom of the z-order, keeping its inner order.
    pub fn selection_reorder(&self, to_front: bool) -> Rect {
        self.mutate(|state| {
            let (selected, others): (Vec<_>, Vec<_>) = state.elements.iter().cloned().partition(|e| state.is_selected(e.id()));
            let reordered: ElementList =
                if to_front { others.into_iter().chain(selected.iter().cloned()).collect() } else { selected.iter().cloned().chain(others).collect() };
            if reordered.iter().zip(state.elements.iter()).all(|(a, b)| Arc::ptr_eq(a, b)) {
                return Rect::EMPTY;
            }
            state.commit(reordered);
            selected.iter().fold(Rect::EMPTY, |acc, e| acc.union(&e.bounds())).inflate(DIRTY_MARGIN)
        })
    }

    /// Copies the selection (in z-order) for a later [`Page::paste`], text boxes with what is being
    /// typed into them: when the selection is cut, that is on no page any more.
    pub fn selection_copy(&self) -> Clipboard {
        let view = self.view();
        let elements = self.elements_with_open_text(|id| view.is_selected(id));
        let elements: Vec<Arc<Element>> = elements.iter().filter(|e| view.is_selected(e.id())).cloned().collect();
        let bounds = elements.iter().fold(Rect::EMPTY, |acc, e| {
            acc.union(&match e.as_ref() {
                Element::Stroke(stroke) => stroke.path_bounds(),
                Element::Box(b) => b.bounds(),
            })
        });
        Clipboard { elements, bounds }
    }

    /// Pastes the clipboard centred on `center`; the pasted elements get fresh ids, the
    /// creation time `created_ms` and become the selection.
    pub fn paste(&self, clipboard: &Clipboard, center: Vec2, created_ms: i64) -> Result<(usize, Rect)> {
        if !center.is_finite() {
            return Err(EngineError::arg("non-finite paste position"));
        }
        if clipboard.is_empty() {
            return Ok((0, Rect::EMPTY));
        }
        let offset = center - clipboard.bounds.center();
        Ok(self.mutate(|state| state.add_copies(&clipboard.elements, &Affine::translation(offset.x, offset.y), Some(created_ms))))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::{kind, Brush, ShapeKind};
    use crate::render::{render_selection, render_tile, Layer, Viewport, RENDER_ONLY_HIGHLIGHT, RENDER_ONLY_INK, RENDER_SKIP_SELECTED};
    use crate::testutil::{bent, figure_data, line_samples, smooth, stroke_data, temp_dir};

    /// Page with three horizontal pen lines (y = 20, 40, 60), a highlighter line (y = 80) and
    /// an image box at (150..190, 20..50).
    fn page() -> (Arc<Page>, Vec<u64>) {
        let page = Page::open(&temp_dir("select").join("p.bnp")).expect("open");
        let mut ids = Vec::new();
        for (i, brush) in [Brush::Ballpoint, Brush::Fountain, Brush::Felt, Brush::Highlighter].into_iter().enumerate() {
            let y = 20.0 + 20.0 * i as f32;
            let width = if brush == Brush::Highlighter { 8.0 } else { 2.0 };
            ids.push(page.add_stroke(|id| Stroke::new(stroke_data(id, brush, width, line_samples(vec2(10.0, y), vec2(110.0, y), 1.0)))).0);
        }
        ids.push(page.add_box(kind::IMAGE, Affine::translation(150.0, 20.0), 40.0, 30.0, "{}".into(), 77).expect("box"));
        (page, ids)
    }

    #[test]
    fn lasso_needs_most_of_a_stroke_inside() {
        let (page, ids) = page();
        // Encloses all of line 0, 70 % of line 1, half of line 2 and the centre of the box.
        let lasso = [vec2(0.0, 10.0), vec2(200.0, 10.0), vec2(200.0, 30.0), vec2(180.0, 45.0), vec2(80.0, 45.0), vec2(60.0, 70.0), vec2(0.0, 70.0)];
        let (count, dirty) = page.select_lasso(&lasso, kind::ALL);
        assert_eq!(count, 3);
        assert_eq!(page.selection_ids(), vec![ids[0], ids[1], ids[4]]);
        assert!(dirty.contains(vec2(50.0, 20.0)) && dirty.contains(vec2(170.0, 30.0)) && !dirty.contains(vec2(50.0, 80.0)));
        // The same lasso restricted to highlighters selects nothing and clears the selection.
        let (count, dirty) = page.select_lasso(&lasso, kind::HIGHLIGHT);
        assert_eq!(count, 0);
        assert!(!dirty.is_empty() && page.selection_ids().is_empty());
        assert_eq!(page.select_lasso(&lasso[..2], kind::ALL).0, 0, "a degenerate polygon selects nothing");
        assert!(page.selection_clear().is_empty());
    }

    #[test]
    fn rect_tap_ids_all_and_bounds() {
        let (page, ids) = page();
        assert_eq!(page.select_rect(Rect { l: 0.0, t: 30.0, r: 120.0, b: 90.0 }, kind::STROKE).0, 2);
        assert_eq!(page.selection_ids(), ids[1..3]);
        let (mask, bounds) = page.selection_bounds();
        assert_eq!(mask, kind::STROKE);
        assert!(bounds.l > 7.0 && bounds.l < 10.0 && bounds.b > 60.5 && bounds.b < 62.5, "tight bounds {bounds:?}");

        // Tap: top-most within tolerance; a miss selects nothing.
        assert_eq!(page.select_at(vec2(50.0, 83.0), 1.0, kind::ALL).0, 1);
        assert_eq!(page.selection_ids(), vec![ids[3]]);
        assert_eq!(page.selection_bounds().0, kind::HIGHLIGHT);
        assert_eq!(page.select_at(vec2(50.0, 83.0), 1.0, kind::STROKE).0, 0);
        assert!(page.selection_ids().is_empty());
        assert_eq!(page.select_at(vec2(170.0, 30.0), 0.0, kind::ALL).0, 1);
        assert_eq!(page.selection_bounds(), (kind::IMAGE, Rect { l: 150.0, t: 20.0, r: 190.0, b: 50.0 }));

        assert_eq!(page.select_ids(&[ids[4], 999, ids[0], ids[0]]).0, 2);
        assert_eq!(page.selection_ids(), vec![ids[0], ids[4]]);
        assert_eq!(page.select_all(kind::STROKES).0, 4);
        assert_eq!(page.select_all(kind::ALL).0, 5);
        assert_eq!(page.selection_bounds().0, kind::STROKE | kind::HIGHLIGHT | kind::IMAGE);
        assert!(!page.selection_clear().is_empty());
        assert_eq!(page.selection_bounds(), (0, Rect::EMPTY));
        assert!(!page.can_redo() && page.revision() == 5, "selecting is not an edit");
    }

    #[test]
    fn transform_recolour_and_width() {
        let (page, ids) = page();
        page.select_ids(&[ids[0], ids[4]]);
        // Scale by 2 about the origin and shift.
        let m = Affine { a: 2.0, b: 0.0, c: 0.0, d: 2.0, tx: 5.0, ty: -10.0 };
        let dirty = page.selection_transform(&m).expect("transform");
        assert!(dirty.contains(vec2(10.0, 20.0)) && dirty.contains(vec2(225.0, 30.0)), "old and new areas: {dirty:?}");
        let view = page.view();
        let stroke = view.elements[0].as_stroke().expect("stroke");
        assert_eq!(stroke.id, ids[0]);
        assert_eq!((stroke.samples[0].pos(), stroke.width), (vec2(25.0, 30.0), 4.0));
        let b = view.elements[4].as_box().expect("box");
        assert_eq!(b.matrix.apply(vec2(0.0, 0.0)), vec2(305.0, 30.0));
        assert_eq!((b.w, b.h), (40.0, 30.0));
        assert_eq!(page.selection_ids(), vec![ids[0], ids[4]], "the selection survives its own edits");

        assert!(page.selection_transform(&Affine::IDENTITY).expect("identity").is_empty());
        assert!(page.selection_transform(&Affine { a: 0.0, b: 0.0, c: 0.0, d: 0.0, tx: 0.0, ty: 0.0 }).expect("singular").is_empty());
        assert!(page.selection_transform(&Affine { a: f32::NAN, ..Affine::IDENTITY }).is_err());

        assert_eq!(page.selection_stroke_style().map(|(c, _)| c.is_some()), Some(true));
        assert!(!page.selection_set_color(0xFF00_FF00).is_empty());
        assert_eq!(page.selection_stroke_style().and_then(|(c, _)| c), Some(0xFF00_FF00));
        assert!(page.selection_set_color(0xFF00_FF00).is_empty(), "same colour is not a change");
        assert!(!page.selection_scale_width(0.5).expect("scale").is_empty());
        assert!(page.selection_scale_width(0.0).is_err());
        let view = page.view();
        let stroke = view.elements[0].as_stroke().expect("stroke");
        assert_eq!((stroke.argb, stroke.width), (0xFF00_FF00, 2.0));

        // Each edit was one undo step.
        page.undo().expect("width");
        page.undo().expect("colour");
        page.undo().expect("transform");
        let view = page.view();
        assert_eq!(view.elements[0].as_stroke().expect("stroke").samples[0].pos(), vec2(10.0, 20.0));
        assert!(page.selection_ids().is_empty(), "undo clears the selection");
        assert!(page.selection_set_color(0xFF00_0000).is_empty(), "nothing selected, nothing changes");
    }

    /// Whatever is done to a selection, the page can be saved and read again.
    #[test]
    fn a_selection_is_never_moved_to_where_there_are_no_numbers() {
        let page = Page::open(&temp_dir("select-far").join("p.bnp")).expect("open");
        let corners = [vec2(100.0, 200.0), vec2(180.0, 200.0), vec2(180.0, 260.0), vec2(100.0, 260.0)];
        let shape = crate::model::ShapeMeta { kind: ShapeKind::Rectangle, points: corners.to_vec() };
        page.add_stroke(|id| Stroke::new(stroke_data(id, Brush::Fountain, 1.0, line_samples(vec2(10.0, 10.0), vec2(50.0, 10.0), 1.0))));
        page.add_stroke(|id| Stroke::new(StrokeData { shape: Some(shape.clone()), ..stroke_data(id, Brush::Shape, 1.0, shapes::shape_samples(&shape)) }));
        page.add_box(kind::IMAGE, Affine::translation(150.0, 20.0), 40.0, 30.0, "{}".into(), 77).expect("box");
        page.select_all(kind::ALL);
        let wide = Affine { a: 1e25, b: 0.0, c: 0.0, d: 1.0, tx: 0.0, ty: 0.0 };
        for _ in 0..3 {
            page.selection_transform(&wide).expect("finite");
        }
        for _ in 0..3 {
            page.selection_duplicate(3e38, -3e38).expect("finite");
        }
        let clipboard = page.selection_copy();
        for at in [vec2(3e38, 3e38), vec2(-3e38, 0.0)] {
            page.paste(&clipboard, at, 1).expect("finite");
        }
        assert!(page.save().expect("save"));
        let reloaded = crate::storage::load(page.path()).expect("the page can be read again");
        let stored = |elements: &ElementList| crate::storage::encode(elements, 0);
        assert_eq!(stored(&reloaded.elements), stored(&page.view().elements));

        // What does not fit does not change anything.
        let (page, _) = self::page();
        page.select_all(kind::ALL);
        let before = page.revision();
        assert!(page.selection_transform(&Affine { a: 3e38, ..Affine::IDENTITY }).expect("finite").is_empty());
        assert_eq!(page.revision(), before);
    }

    #[test]
    fn delete_duplicate_reorder() {
        let (page, ids) = page();
        page.select_ids(&[ids[1], ids[4]]);
        let (count, dirty) = page.selection_duplicate(3.0, 100.0).expect("duplicate");
        assert_eq!(count, 2);
        assert!(dirty.contains(vec2(50.0, 140.0)));
        let copies = page.selection_ids();
        assert_eq!(copies.len(), 2);
        assert!(copies.iter().all(|id| !ids.contains(id)), "copies have fresh ids and are selected");
        let view = page.view();
        assert_eq!(view.elements.len(), 7);
        let copy = view.elements[5].as_stroke().expect("copies are on top, in order");
        assert_eq!((copy.samples[0].pos(), copy.brush), (vec2(13.0, 140.0), Brush::Fountain));
        assert!(page.selection_duplicate(f32::NAN, 0.0).is_err());

        // Send the copies to the back and bring them to the front again.
        assert!(!page.selection_reorder(false).is_empty());
        let order: Vec<u64> = page.view().elements.iter().map(|e| e.id()).collect();
        assert_eq!(order[..2], copies[..]);
        assert!(page.selection_reorder(false).is_empty(), "already at the back");
        assert!(!page.selection_reorder(true).is_empty());

        let dirty = page.selection_delete();
        assert!(dirty.contains(vec2(50.0, 140.0)) && !dirty.contains(vec2(50.0, 20.0)));
        assert_eq!(page.element_count(kind::ALL), 5);
        assert!(page.selection_ids().is_empty());
        assert!(page.selection_delete().is_empty());
        page.undo().expect("undo delete");
        assert_eq!(page.element_count(kind::ALL), 7);
    }

    #[test]
    fn clipboard_pastes_centred_with_new_ids_and_time() {
        let (page, ids) = page();
        page.select_ids(&[ids[0], ids[3]]);
        let clipboard = page.selection_copy();
        assert_eq!(clipboard.len(), 2);
        // Source bounds: x 10..110, y 20..80, centre (60, 50).
        let other = Page::open(&temp_dir("select-paste").join("q.bnp")).expect("open");
        let (count, dirty) = other.paste(&clipboard, vec2(300.0, 400.0), 4242).expect("paste");
        assert_eq!(count, 2);
        assert!(dirty.contains(vec2(300.0, 370.0)) && dirty.contains(vec2(250.0, 430.0)));
        let view = other.view();
        let first = view.elements[0].as_stroke().expect("stroke");
        assert_eq!((first.samples[0].pos(), first.created_ms, first.brush), (vec2(250.0, 370.0), 4242, Brush::Ballpoint));
        assert_eq!(other.selection_ids(), vec![1, 2]);
        assert_eq!(other.selection_bounds().0, kind::STROKE | kind::HIGHLIGHT);
        other.undo().expect("one step");
        assert_eq!(other.element_count(kind::ALL), 0);
        assert_eq!(other.paste(&Clipboard::default(), vec2(0.0, 0.0), 0).expect("empty"), (0, Rect::EMPTY));
        assert!(other.paste(&clipboard, vec2(f32::NAN, 0.0), 0).is_err());
    }

    #[test]
    fn shapes_stay_crisp_when_scaled() {
        let page = Page::open(&temp_dir("select-shape").join("p.bnp")).expect("open");
        let meta = crate::model::ShapeMeta { kind: ShapeKind::Ellipse, points: vec![vec2(50.0, 50.0), vec2(60.0, 50.0), vec2(50.0, 55.0)] };
        let (id, _) = page.add_stroke(|id| {
            let mut data = stroke_data(id, Brush::Shape, 1.0, shapes::shape_samples(&meta));
            data.shape = Some(meta.clone());
            Stroke::new(data)
        });
        let before = page.view().elements[0].as_stroke().expect("stroke").samples.len();
        page.select_ids(&[id]);
        page.selection_transform(&Affine { a: 20.0, b: 0.0, c: 0.0, d: 20.0, tx: 0.0, ty: 0.0 }).expect("scale");
        let view = page.view();
        let stroke = view.elements[0].as_stroke().expect("stroke");
        assert!(stroke.samples.len() > 2 * before, "a larger ellipse gets more vertices: {} vs {before}", stroke.samples.len());
        assert_eq!(stroke.shape.as_ref().expect("still a shape").points[0], vec2(1000.0, 1000.0));
        assert_eq!(stroke.width, 20.0);
    }

    #[test]
    fn figures_stay_figures_in_a_selection() {
        let page = Page::open(&temp_dir("select-figures").join("p.bnp")).expect("open");
        let nodes = [vec2(20.0, 20.0), vec2(90.0, 35.0), vec2(60.0, 80.0), vec2(120.0, 95.0)];
        let figures = [bent(&nodes, false), bent(&nodes, true), smooth(&nodes, false), smooth(&nodes, true)];
        for figure in &figures {
            page.add_stroke(|id| Stroke::new(figure_data(id, figure)));
        }
        page.select_all(kind::ALL);
        // Turned, stretched in one direction and moved.
        let matrix = Affine { a: 0.0, b: 1.5, c: -0.5, d: 0.0, tx: 200.0, ty: 10.0 };
        page.selection_transform(&matrix).expect("transform");
        page.selection_scale_width(2.0).expect("scale");
        page.selection_duplicate(30.0, 0.0).expect("duplicate");
        let view = page.view();
        assert_eq!(view.elements.len(), 2 * figures.len());
        for (i, element) in view.elements.iter().enumerate() {
            let place = Affine::translation(if i < figures.len() { 0.0 } else { 30.0 }, 0.0);
            assert_eq!(view.figure(element.id()), Some(figures[i % figures.len()].transformed(&matrix.then(&place))), "{i}");
        }
    }

    #[test]
    fn selection_rendering() {
        let (page, ids) = page();
        let vp = Viewport { origin: vec2(0.0, 0.0), scale: 2.0, width: 240, height: 200 };
        let at = |pixels: &[u8], x: usize, y: usize| -> [u8; 4] { pixels[(y * 240 + x) * 4..][..4].try_into().expect("pixel") };
        let mut sprite = vec![0xEEu8; vp.byte_len()];
        assert!(!render_selection(&page.view(), &vp, 0, &mut sprite).expect("render"), "nothing selected");
        assert!(sprite.iter().all(|&b| b == 0));

        page.select_ids(&[ids[0], ids[3]]);
        let view = page.view();
        assert!(render_selection(&view, &vp, 0, &mut sprite).expect("render"));
        assert_eq!(at(&sprite, 100, 40)[3], 255, "selected pen stroke");
        assert_eq!(at(&sprite, 100, 80)[3], 0, "unselected stroke is absent");
        assert_eq!(at(&sprite, 100, 160)[3], 128, "selected highlighter at half opacity");

        // one layer at a time: one above the other they are the whole sprite
        let one = |flags: u32| {
            let mut pixels = vec![0xEEu8; vp.byte_len()];
            assert!(render_selection(&view, &vp, flags, &mut pixels).expect("render"));
            pixels
        };
        let (ink, highlight) = (one(RENDER_ONLY_INK), one(RENDER_ONLY_HIGHLIGHT));
        assert_eq!((at(&ink, 100, 40)[3], at(&ink, 100, 160)[3]), (255, 0));
        assert_eq!((at(&highlight, 100, 40)[3], at(&highlight, 100, 160)[3]), (0, 128));
        assert!(sprite.iter().zip(ink.iter().zip(&highlight)).all(|(&both, (&ink, &highlight))| both == ink + highlight), "they do not meet");

        let mut ink = vec![0u8; vp.byte_len()];
        render_tile(&view, Layer::Ink, &vp, RENDER_SKIP_SELECTED, &mut ink).expect("render");
        assert_eq!((at(&ink, 100, 40)[3], at(&ink, 100, 80)[3]), (0, 255), "selected strokes are skipped");
        render_tile(&view, Layer::Ink, &vp, 0, &mut ink).expect("render");
        assert_eq!(at(&ink, 100, 40)[3], 255);
        let mut highlight = vec![0u8; vp.byte_len()];
        assert!(!render_tile(&view, Layer::Highlight, &vp, RENDER_SKIP_SELECTED, &mut highlight).expect("render"));
        assert!(page.elements_json(kind::ALL).contains("\"sel\":false"));
        page.select_all(kind::IMAGE);
        assert!(page.elements_json(kind::ALL).contains("\"sel\":true"));
    }
}
