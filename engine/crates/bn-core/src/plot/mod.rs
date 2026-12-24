//! Coordinate systems and graphs of functions as ink (`NativeEngine.plotCheck`, `plotPreview`,
//! `plotCommit`, `plotReadAxes`).
//!
//! A plot is described by a text, drawn as ordinary strokes and forgotten: what lies on the page
//! afterwards is ink that every version can show, erase, move and export. Axes and ticks are
//! shapes (arrows and lines), numbers and graphs are lines of even width like the pieces of a
//! cut shape. To add a graph later, [`read_axes`] reads origin and scale back from that ink.
//!
//! # The description of a plot
//!
//! One line per item, words separated by spaces, numbers with a decimal point (`Float.toString`
//! in Kotlin). `origin`, `ticks`, `units` and `area` must be there once, the others may be left
//! out; the order only matters for graphs, of which later ones lie on top.
//!
//! ```text
//! origin 170.04 226.72                       page position of the origin
//! ticks 28.34 28.34                          distance of two ticks on the x and the y axis, pt
//! units 1 0.5                                what a tick stands for; `pi` is a number too
//! area 0 113.36 340.08 340.08                left, top, right, bottom: ends of the axes
//! axes ff1f1f1f 0.9                          draw the axes: colour (aarrggbb) and width
//! decimal .                                  decimal sign of the numbers; without it a comma
//! graph ff1f1f1f 1.4 solid 0,5x^2 - 3x + 1   colour, width, solid or dashed, term
//! derivative ff2563eb 1.4 dashed 0,5x^2      the derivative of the term
//! tangent ff2563eb 1.4 dashed 1,5; 0,5x^2    at the place before the semicolon
//! ```
//!
//! - Terms are written as in a maths book, see `parse.rs`. They reach to the end of the line and
//!   must not contain a line break.
//! - The axes run from edge to edge of the area, with the arrow heads at the right and the top.
//!   Ticks are counted from the origin, so with the origin on a line of the printed grid and a
//!   tick distance of whole squares everything lies on that grid.
//! - The unit of drawn axes has at most four decimals or is a multiple of π/12; everything else
//!   is refused, because it could not be read off. Without the line `axes` any unit will do.
//! - Nothing of a graph leaves the area, which is at most 10,000 pt wide and high.
//! - The place of a tangent is a term too (`π/2`). Where the function has no tangent, or the
//!   place is no fixed number, nothing is drawn.
//!
//! # Modules
//!
//! - `token`, `parse`, `expr`: from text to a function, its values and its derivative
//! - `sample`: follows the graph of a function
//! - `polyline`: clipping, thinning out and dashes
//! - `axes`, `digits`: the coordinate system and its numbers
//! - `spec`: the description above
//! - `facts`, `formula`: what is said about a function in numbers, and its derivative as a term
//! - `read`: from ink back to origin and scale

mod axes;
mod digits;
mod expr;
mod facts;
mod formula;
mod parse;
mod polyline;
mod read;
mod sample;
mod spec;
mod token;

use std::sync::Arc;

use crate::error::Result;
use crate::geom::{Affine, DVec2, Rect, Vec2};
use crate::model::{Brush, Element, ElementList, Sample, ShapeKind, ShapeMeta, Stroke, StrokeData, STROKE_POLYLINE};
use crate::page::{Page, PageView};
use crate::render::{export_outlines, Layer};
use crate::shapes::shape_samples;

pub use expr::{Evaluator, Term};
pub use facts::{reach, tangent};
pub use formula::derivative;
pub use parse::{Fault, TermError};
pub use read::{read_axes, Axes};

use polyline::dashes;
use sample::{trace, Window};
use spec::{Frame, Ink, Spec};

/// Most points of one stroke; longer graphs continue in the next one.
const MAX_STROKE_POINTS: usize = 2_000;
/// Dash and gap of a dashed graph in pt, and in widths of its line, whichever is longer.
const DASH: (f64, f64) = (5.0, 3.5);
const DASH_WIDTHS: (f64, f64) = (3.0, 3.0);
/// About as many dashes a graph has at most; on longer ones they are longer too.
const MAX_DASHES: f64 = 2_000.0;

/// Turns lines relative to an origin into strokes.
struct Pen {
    origin: DVec2,
    strokes: Vec<StrokeData>,
}

impl Pen {
    fn on_page(&self, p: &DVec2) -> Vec2 {
        (self.origin + *p).rounded()
    }

    fn stroke(&mut self, ink: Ink, flags: u8, samples: Vec<Sample>, shape: Option<ShapeMeta>) {
        self.strokes.push(StrokeData {
            id: 0,
            brush: Brush::Shape,
            argb: ink.argb,
            width: ink.width,
            sensitivity: 1.0,
            flags,
            created_ms: 0,
            samples,
            shape,
        });
    }

    fn shape(&mut self, ink: Ink, kind: ShapeKind, points: &[DVec2]) {
        let shape = ShapeMeta { kind, points: points.iter().map(|p| self.on_page(p)).collect() };
        self.stroke(ink, 0, shape_samples(&shape), Some(shape));
    }

    fn line(&mut self, ink: Ink, points: &[DVec2]) {
        let mut samples: Vec<Sample> = points.iter().filter_map(|p| Sample::at(self.on_page(p))).collect();
        samples.dedup();
        let mut start = 0;
        while start + 1 < samples.len() {
            let end = (start + MAX_STROKE_POINTS).min(samples.len());
            self.stroke(ink, STROKE_POLYLINE, samples[start..end].to_vec(), None);
            start = end - 1;
        }
    }
}

impl Frame {
    /// The area as the sampler sees it.
    fn window(&self) -> Window {
        Window {
            left: self.left,
            top: self.top,
            right: self.right,
            bottom: self.bottom,
            x_per_pt: self.unit.x / self.tick.x,
            pt_per_y: self.tick.y / self.unit.y,
        }
    }
}

/// The strokes of a plot in drawing order, without ids and creation time.
fn strokes(spec: &Spec) -> Result<Vec<StrokeData>> {
    let mut pen = Pen { origin: spec.frame.origin, strokes: Vec::new() };
    if let Some(ink) = spec.axes {
        let drawing = axes::draw(&spec.frame, spec.decimal)?;
        for arrow in &drawing.arrows {
            pen.shape(ink, ShapeKind::Arrow, arrow);
        }
        for tick in &drawing.ticks {
            pen.shape(ink, ShapeKind::Line, tick);
        }
        for line in &drawing.writing {
            pen.line(ink, line);
        }
    }
    let window = spec.frame.window();
    for graph in &spec.graphs {
        let pieces = trace(&graph.term, &window);
        if graph.dashed {
            let width = f64::from(graph.ink.width);
            let (dash, gap) = (DASH.0.max(DASH_WIDTHS.0 * width), DASH.1.max(DASH_WIDTHS.1 * width));
            let total: f64 = pieces.iter().map(|piece| polyline::length(piece)).sum();
            let longer = (total / (dash + gap) / MAX_DASHES).max(1.0);
            for dash in pieces.iter().flat_map(|piece| dashes(piece, dash * longer, gap * longer)) {
                pen.line(graph.ink, &dash);
            }
        } else {
            for piece in &pieces {
                pen.line(graph.ink, piece);
            }
        }
    }
    Ok(pen.strokes)
}

fn elements(description: &str) -> Result<Vec<Arc<Element>>> {
    let strokes = strokes(&Spec::parse(description)?)?;
    Ok(strokes.into_iter().map(|data| Arc::new(Element::Stroke(Stroke::new(data)))).collect())
}

/// Checks a term as it is typed (`NativeEngine.plotCheck`): 0, or the [`Fault`] in the low 8 bits
/// and the position of the character it is about above them.
pub fn check(term: &str) -> i32 {
    match Term::parse(term) {
        Ok(_) => 0,
        Err(TermError { fault, at }) => fault as i32 | (at.min(i32::MAX as usize >> 8) as i32) << 8,
    }
}

/// The outlines of a plot (`NativeEngine.plotPreview`) in the layout of [`export_outlines`], as
/// [`Page::add_plot`] would add them.
pub fn preview(description: &str) -> Result<Vec<u8>> {
    let elements: ElementList = elements(description)?.into();
    // Seen by nobody but the export, so the numbers no page uses will do.
    let view = PageView { id: 0, boxes: 0, elements, selection: Arc::new(Vec::new()), replay: None };
    Ok(export_outlines(&view, Layer::Ink))
}

impl Page {
    /// Adds a plot on top of the page as one undo step (`NativeEngine.plotCommit`). Its strokes
    /// become the selection. Returns their number and the dirty area; nothing happens when the
    /// plot has no strokes or the page is read-only.
    pub fn add_plot(&self, description: &str, created_ms: i64) -> Result<(usize, Rect)> {
        let elements = elements(description)?;
        Ok(self.mutate(|state| {
            let (ids, dirty) = state.append_copies(&elements, &Affine::IDENTITY, Some(created_ms));
            if ids.is_empty() {
                return (0, dirty);
            }
            (ids.len(), dirty.union(&state.set_selection(ids)))
        }))
    }
}

#[cfg(test)]
mod tests;
