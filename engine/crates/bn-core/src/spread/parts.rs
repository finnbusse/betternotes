//! What each element of a page is to its layout: a letter, a dot, an underline, a drawing.

use std::ops::Range;

use crate::geom::{dist_sq_point_segment, Rect, Vec2};
use crate::model::{kind, Element, Sample, ShapeKind, Stroke};
use crate::page::PageView;

/// Writing height assumed on a page without handwriting, in pt.
const DEFAULT_UNIT: f32 = 10.0;
/// Strokes lower than this many units are marks: dots, accents, commas.
const MARK_HEIGHT: f32 = 0.4;
/// Strokes higher than this many units are drawn, not written.
pub(super) const TALL: f32 = 3.5;
/// Something this tall (pt, about 14 cm) is what is written on, not something between the lines:
/// a photographed worksheet, a frame around the page, a margin line.
const PAPER_HEIGHT: f32 = 400.0;
/// Ink cannot lie further out than about four million pt; a box beyond this is left alone.
const FAR_AWAY: f32 = 1e7;

/// What an element means for the layout of a page.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(super) enum Role {
    /// Handwriting of ordinary height, a letter or a whole word.
    Letter,
    /// A dot, an accent, a comma.
    Mark,
    /// A flat straight line: underline, fraction bar, minus, row of a table.
    Rule,
    /// A straight line taller than writing: axis, separator, long arrow.
    Pole,
    /// Everything else that is drawn: closed shapes of any size and tall bent strokes.
    Figure,
    /// A highlighter stroke.
    Marker,
    /// An image or a text box.
    Box,
    /// Takes no part: nothing to see, or it stays with another column.
    None,
}

/// An element of the page as the layout sees it.
pub(super) struct Part<'a> {
    /// The element.
    pub element: &'a Element,
    /// What it is.
    pub role: Role,
    /// Bounds of the centreline of a stroke, bounds of a box.
    pub area: Rect,
    /// How far the ink reaches beyond [`Part::area`].
    pub reach: f32,
    /// The ends of a stroke that is a straight line.
    pub straight: Option<(Vec2, Vec2)>,
}

impl Part<'_> {
    /// Bounds of the visible ink.
    pub fn ink(&self) -> Rect {
        self.area.inflate(self.reach)
    }

    /// True for a drawing that is higher than a line of writing.
    pub fn is_tall(&self, unit: f32) -> bool {
        self.area.height() > TALL * unit
    }

    /// True for an arrow of the shape tool, as the axes of a plot are: it is never a separator.
    pub fn is_arrow(&self) -> bool {
        self.element.as_stroke().and_then(|s| s.shape.as_ref()).is_some_and(|shape| shape.kind == ShapeKind::Arrow)
    }

    /// True for something so tall that the page is written on it or beside it: it never keeps
    /// lines together, and it stays where it is when it begins above the gap.
    pub fn is_paper(&self) -> bool {
        self.area.height() >= PAPER_HEIGHT
            && match self.role {
                Role::Pole => !self.is_arrow(),
                Role::Box => self.element.kind_bit() == kind::IMAGE,
                Role::Figure => self.element.as_stroke().is_some_and(|s| is_closed(s, &self.area) && fills_its_box(s, &self.area)),
                _ => false,
            }
    }

    /// The closed line a figure draws, thinned out to at most 64 points.
    pub fn outline(&self) -> Option<Vec<Vec2>> {
        let stroke = self.element.as_stroke().filter(|s| self.role == Role::Figure && is_closed(s, &self.area))?;
        Some(thinned(&stroke.samples, 64))
    }

    /// The path of the stroke, thinned out to at most `points` points.
    pub fn path(&self, points: usize) -> Vec<Vec2> {
        self.element.as_stroke().map_or_else(Vec::new, |s| thinned(&s.samples, points))
    }
}

/// Every `n`th sample and the last one, at most `points` in all.
fn thinned(samples: &[Sample], points: usize) -> Vec<Vec2> {
    let step = samples.len().div_ceil(points.saturating_sub(1).max(1)).max(1);
    let mut path: Vec<Vec2> = samples.iter().step_by(step).map(Sample::pos).collect();
    path.extend(samples.last().map(Sample::pos));
    path
}

/// True when the stroke ends about where it began.
fn is_closed(stroke: &Stroke, area: &Rect) -> bool {
    match (&stroke.shape, stroke.samples.first(), stroke.samples.last()) {
        (Some(shape), ..) => !matches!(shape.kind, ShapeKind::Line | ShapeKind::Arrow),
        (None, Some(first), Some(last)) => first.pos().distance(last.pos()) <= 0.2 * (area.width() + area.height()),
        _ => false,
    }
}

/// True for a closed stroke in the form of a frame: most of it runs along the edges of its box.
fn fills_its_box(stroke: &Stroke, area: &Rect) -> bool {
    let near = 0.06 * (area.width() + area.height());
    let along = |p: Vec2| (p.x - area.l).min(area.r - p.x).min(p.y - area.t).min(area.b - p.y) <= near;
    let path = thinned(&stroke.samples, 64);
    path.iter().filter(|p| along(**p)).count() * 10 >= path.len() * 9
}

/// The ends of the stroke when it is a straight line, as far as a hand draws one.
fn straight(stroke: &Stroke, unit: f32) -> Option<(Vec2, Vec2)> {
    if let Some(shape) = &stroke.shape {
        return match (shape.kind, shape.points.as_slice()) {
            (ShapeKind::Line | ShapeKind::Arrow, [a, b, ..]) => Some((*a, *b)),
            _ => None,
        };
    }
    let (a, b) = (stroke.samples.first()?.pos(), stroke.samples.last()?.pos());
    let bend = (0.05 * a.distance(b)).clamp(0.2 * unit, unit);
    stroke.samples.iter().all(|s| dist_sq_point_segment(s.pos(), a, b) <= bend * bend).then_some((a, b))
}

fn role_of(stroke: &Stroke, area: &Rect, straight: bool, unit: f32) -> Role {
    if stroke.kind_bit() == kind::HIGHLIGHT {
        return Role::Marker;
    }
    let (width, height) = (area.width(), area.height());
    if straight && width >= 0.6 * unit && height <= (0.35 * unit).max(0.15 * width) {
        Role::Rule
    } else if height > TALL * unit {
        if straight {
            Role::Pole
        } else {
            Role::Figure
        }
    } else if stroke.is_polyline() {
        Role::Figure
    } else if height < MARK_HEIGHT * unit {
        Role::Mark
    } else {
        Role::Letter
    }
}

/// Bounds of what an element shows, without the thickness of its line.
fn area_of(element: &Element) -> Rect {
    match element {
        Element::Stroke(stroke) => stroke.path_bounds(),
        Element::Box(b) => b.bounds(),
    }
}

/// Typical height of a written stroke, the unit all distances of the layout are measured in:
/// the median height of the pen strokes that are more than marks.
fn writing_height(elements: &[(&Element, Rect)]) -> f32 {
    let mut heights: Vec<f32> = elements
        .iter()
        .filter(|(e, _)| e.as_stroke().is_some_and(|s| s.is_handwriting()))
        .map(|(_, area)| area.height())
        .filter(|height| *height >= 3.0)
        .collect();
    if heights.is_empty() {
        return DEFAULT_UNIT;
    }
    let middle = heights.len() / 2;
    let (_, median, _) = heights.select_nth_unstable_by(middle, f32::total_cmp);
    median.max(4.0)
}

/// The parts of the page in z-order, one per element, and the height of its writing.
pub(super) fn parts(view: &PageView) -> (Vec<Part<'_>>, f32) {
    let elements: Vec<(&Element, Rect)> = view.elements.iter().map(|e| (e.as_ref(), area_of(e))).collect();
    let unit = writing_height(&elements);
    let parts = elements
        .into_iter()
        .map(|(element, area)| {
            let visible = !area.is_empty() && area.to_array().iter().all(|v| v.abs() <= FAR_AWAY);
            match element {
                Element::Stroke(stroke) if visible => {
                    let straight = straight(stroke, unit);
                    let role = role_of(stroke, &area, straight.is_some(), unit);
                    Part { element, role, area, reach: stroke.ink_radius(), straight }
                }
                _ => Part { element, role: if visible { Role::Box } else { Role::None }, area, reach: 0.0, straight: None },
            }
        })
        .collect();
    (parts, unit)
}

/// The plots among the parts, as ranges of them. `plotCommit` adds all strokes of a plot at once,
/// so they follow each other and have the same creation time, and two arrows are its axes.
pub(super) fn plots(parts: &[Part]) -> Vec<Range<usize>> {
    let drawn = |part: &Part| part.element.as_stroke().filter(|s| s.is_polyline()).map(|s| s.created_ms);
    let mut found = Vec::new();
    let mut from = 0;
    for run in parts.chunk_by(|a, b| drawn(a).is_some() && drawn(a) == drawn(b)) {
        let mut arrows = run.iter().filter(|part| part.is_arrow());
        if let (Some(x_axis), Some(y_axis)) = (arrows.next(), arrows.next()) {
            if x_axis.ink().intersects(&y_axis.ink()) {
                found.push(from..from + run.len());
            }
        }
        from += run.len();
    }
    found
}
