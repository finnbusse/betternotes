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
//! name ff1f1f1f f 0,5x^2 - 3x + 1            f, g or h at the end of this graph, in this colour
//! avoid 1.4 0,5x^2                           keeps writing away as if this graph were drawn
//! avoid-derivative 1.4 0,5x^2                the same for what `derivative` and
//! avoid-tangent 1.4 1,5; 0,5x^2              `tangent` draw
//! within 0 113.36 340.08 311.73              only the part of these graphs in here keeps writing away
//! exact                                      the ink has these colours on every ground
//! ```
//!
//! - Terms are written as in a maths book, see `parse.rs`. They reach to the end of the line and
//!   must not contain a line break.
//! - The axes run from edge to edge of the area, with the arrow heads at the right and the top.
//!   Ticks are counted from the origin, so with the origin on a line of the printed grid and a
//!   tick distance of whole squares everything lies on that grid.
//! - The unit of drawn axes has at most four decimals or is a multiple of π/12; everything else
//!   is refused, because it could not be read off. Without the line `axes` any unit will do.
//! - The arrow head begins 14 pt behind the last tick and the other end lies 5 pt before the
//!   first one: ticks closer to the ends of the area are not drawn.
//! - Nothing of a graph leaves the area, which is at most 10,000 pt wide and high, and at the
//!   right and at the top it ends 9 pt before the tips of the axes.
//! - Numbers give way to all graphs, drawn or avoided, and are left out where there is no room, as
//!   long as two are left on each axis. Names give way to the axes and to all writing as well.
//!   So the axes can be drawn once with `avoid` for graphs that change from frame to frame: they
//!   look as if the graphs were drawn with them. Names find their place in the same way,
//!   also when the axes are ink already.
//! - While an axis is pulled longer, `within` with the area from before keeps its numbers in
//!   their places: they do not see what the graphs do in the new part.
//! - The place of a tangent is a term too (`π/2`). Where the function has no tangent, or the
//!   place is no fixed number, nothing is drawn.
//!
//! # Modules
//!
//! - `token`, `parse`, `expr`: from text to a function, its values and its derivative
//! - `sample`: follows the graph of a function
//! - `polyline`: clipping, thinning out and dashes
//! - `axes`, `digits`: the coordinate system and its numbers
//! - `places`: where there is room for numbers and names
//! - `spec`: the description above
//! - `facts`, `formula`: what is said about a function in numbers, and its derivative as a term
//! - `read`: from ink back to origin and scale

mod axes;
mod digits;
mod expr;
mod facts;
pub mod fit;
mod formula;
mod near;
pub mod nearest;
mod parse;
mod places;
mod polyline;
mod read;
mod sample;
mod spec;
pub mod special;
mod token;
pub mod words;

use std::sync::Arc;

use crate::error::Result;
use crate::geom::{Affine, DVec2, Rect, Vec2};
use crate::model::{Brush, Element, ElementList, Sample, ShapeKind, ShapeMeta, Stroke, StrokeData, STROKE_EXACT_COLOR, STROKE_POLYLINE};
use crate::page::{Page, PageView};
use crate::render::{export_outlines, Layer};
use crate::shapes::shape_samples;

pub use expr::{Evaluator, Term};
pub use facts::{is_everywhere, reach, tangent};
pub use formula::derivative;
pub use parse::{Fault, TermError};
pub use read::{read_axes, Axes};

use places::{Curve, Places};
use polyline::dashes;
use sample::{trace, Window};
use spec::{Frame, Ink, Spec};

/// Most points of one stroke; longer graphs continue in the next one.
const MAX_STROKE_POINTS: usize = 2_000;
/// Dash and gap of a dashed graph in pt, and in widths of its line, whichever is longer.
const DASH: (f64, f64) = (5.0, 3.5);
const DASH_WIDTHS: (f64, f64) = (3.5, 2.5);
/// About as many dashes a graph has at most; on longer ones they are longer too.
const MAX_DASHES: f64 = 2_000.0;
/// Space between the graphs and the tips of the axes, in pt.
const END_GAP: f64 = 9.0;
/// Width of the line of names of graphs, in pt.
const NAME_WIDTH: f32 = 0.9;

/// Turns lines relative to an origin into strokes.
struct Pen {
    origin: DVec2,
    /// Flags all strokes have.
    flags: u8,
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
            flags: self.flags | flags,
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
    /// The part of the area with graphs in it, as the sampler sees it.
    fn window(&self) -> Window {
        Window {
            left: self.left,
            top: self.top + END_GAP,
            right: self.right - END_GAP,
            bottom: self.bottom,
            x_per_pt: self.unit.x / self.tick.x,
            pt_per_y: self.tick.y / self.unit.y,
        }
    }
}

/// The strokes of a plot in drawing order, without ids and creation time.
fn strokes(spec: &Spec) -> Result<Vec<StrokeData>> {
    let window = spec.frame.window();
    let drawn = spec.graphs.iter().map(|graph| (f64::from(graph.ink.width), &graph.term));
    let mut curves: Vec<Curve> = drawn.map(|(width, term)| Curve { lines: trace(term, &window), width }).collect();
    let seen = spec.within.map_or(Some(window), |[left, top, right, bottom]| {
        let part = Window {
            left: left.max(window.left),
            top: (top + END_GAP).max(window.top),
            right: (right - END_GAP).min(window.right),
            bottom: bottom.min(window.bottom),
            ..window
        };
        (part.left < part.right && part.top < part.bottom).then_some(part)
    });
    curves.extend(spec.avoided.iter().map(|(width, term)| Curve { lines: seen.map_or_else(Vec::new, |seen| trace(term, &seen)), width: *width }));

    let mut pen = Pen { origin: spec.frame.origin, flags: if spec.exact { STROKE_EXACT_COLOR } else { 0 }, strokes: Vec::new() };
    let mut places = Places::new(&curves);
    // Without a line for them the axes are on the page already. Names keep away from the usual
    // places of their numbers then.
    let drawing = match spec.axes {
        Some(_) => axes::draw(&spec.frame, spec.decimal, &mut places)?,
        None if spec.names.is_empty() => axes::Drawing::default(),
        None => axes::draw(&spec.frame, spec.decimal, &mut places).unwrap_or_default(),
    };
    if let Some(ink) = spec.axes {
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
    for (graph, curve) in spec.graphs.iter().zip(&curves) {
        draw_graph(&mut pen, graph.ink, graph.dashed, &curve.lines);
    }
    let height = axes::NAME_SCALE * axes::Layout::new(spec.frame.tick).height;
    for name in &spec.names {
        // Usually it is one of those that are followed anyway, unless only a part of them is.
        let avoided = spec.avoided.iter().filter(|_| spec.within.is_none()).map(|(_, term)| term);
        let known = spec.graphs.iter().map(|graph| &graph.term).chain(avoided).position(|term| *term == name.term);
        let writing = match known {
            Some(i) => places.write_name(name.letter, &curves[i].lines, &spec.frame, height),
            None => places.write_name(name.letter, &trace(&name.term, &window), &spec.frame, height),
        };
        for line in &writing {
            pen.line(Ink { argb: name.argb, width: NAME_WIDTH }, line);
        }
    }
    Ok(pen.strokes)
}

fn draw_graph(pen: &mut Pen, ink: Ink, dashed: bool, pieces: &[Vec<DVec2>]) {
    if !dashed {
        for piece in pieces {
            pen.line(ink, piece);
        }
        return;
    }
    let width = f64::from(ink.width);
    let (dash, gap) = (DASH.0.max(DASH_WIDTHS.0 * width), DASH.1.max(DASH_WIDTHS.1 * width));
    let total: f64 = pieces.iter().map(|piece| polyline::length(piece)).sum();
    let longer = (total / (dash + gap) / MAX_DASHES).max(1.0);
    for dash in pieces.iter().flat_map(|piece| dashes(piece, dash * longer, gap * longer)) {
        pen.line(ink, &dash);
    }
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
    /// Adds a plot on top of the page as one undo step (`NativeEngine.plotCommit`). Nothing is
    /// selected afterwards, so that the next stroke is one. Returns the number of strokes and the
    /// dirty area; nothing happens when the plot has no strokes or the page is read-only.
    pub fn add_plot(&self, description: &str, created_ms: i64) -> Result<(usize, Rect)> {
        let elements = elements(description)?;
        Ok(self.mutate(|state| {
            let (ids, dirty) = state.append_copies(&elements, &Affine::IDENTITY, Some(created_ms));
            if ids.is_empty() {
                return (0, dirty);
            }
            (ids.len(), dirty.union(&state.set_selection(Vec::new())))
        }))
    }
}

#[cfg(test)]
mod explore_tests;
#[cfg(test)]
mod tests;
