//! Coordinate systems and graphs of functions as ink (`NativeEngine.plotCheck` to `plotReplace`).
//!
//! A plot is described by a text and drawn as ordinary strokes: what lies on the page afterwards
//! is ink that every version can show, erase, move and export. Axes and ticks are shapes (arrows
//! and lines), numbers and graphs are lines of even width like the pieces of a cut shape. The page
//! knows nothing else, but the times of the points, which nobody reads for such lines, repeat what
//! the plot shows: [`Page::plot_at`] makes a description of the ink again, and
//! [`Page::replace_plot`] exchanges what is different in another one. For axes that remember
//! nothing [`read_axes`] reads origin and scale back from the ink.
//!
//! Letters in a term stand for numbers. A letter may have a slider, a piece of number line with a knob at
//! its value, which is ink like everything else and lies wherever the user wants it on the page. Its
//! lines say in the times of their points to which plot they belong; [`PageView::plot_knobs`] finds the
//! sliders of a page, and a new value goes the way of any other change, through [`Page::replace_plot`].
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
//! gap 1.5 2.25                               from, to: rubbed out of the graph in the line before
//! mark ff1f1f1f 1.1 1,5; 0,5x^2              a cross on the graph at the place before the semicolon
//! mark-derivative ff2563eb 1.1 1,5; 0,5x^2   the same on its derivative
//! name ff1f1f1f f 0,5x^2 - 3x + 1            f, g or h at the end of this graph, in this colour
//! name ff2563eb f' 0,5x^2 - 3x + 1           f', g' or h' at the end of its derivative
//! without x 3                                the number at this tick has been rubbed out
//! avoid 1.4 0,5x^2                           keeps writing away as if this graph were drawn
//! avoid-derivative 1.4 0,5x^2                the same for what `derivative` and
//! avoid-tangent 1.4 1,5; 0,5x^2              `tangent` draw
//! avoid-mark 1,5; 0,5x^2                     the same for a cross, and `avoid-mark-derivative`
//! within 0 113.36 340.08 311.73              only the part of these graphs in here keeps writing away
//! exact                                      the ink has these colours on every ground
//! stretch 0.7 0.7                            how much longer the plot has been made in x and y
//! let a 1.5                                  what a letter in the terms stands for; without it 1
//! slider ff1f1f1f 1.4 a -3 3 1 420 100       its slider: colour, width, letter, first and last tick, what
//!                                            a tick stands for, page position of its 0
//! slider ff1f1f1f 1.4 a -3 3 1 420 100 0.7 0.7   how much longer the slider has been made in x and y
//! gap -1.5 0.25                              behind a slider: from, to in ticks, rubbed out of its line
//! without a slider                           all of this slider has been rubbed out, but not its place
//! without a ring                             its knob; `name` is name and value, `tick 2` a tick and
//!                                            `number -3` the number below one
//! keep h1@0 t1@0                             up to 160 signs of the app, which come back as they are
//! ```
//!
//! - Terms are written as in a maths book, see `parse.rs`. They reach to the end of the line and
//!   must not contain a line break.
//! - The axes run from edge to edge of the area, with the arrow heads at the right and the top.
//!   Ticks are counted from the origin, so with the origin on a line of the printed grid and a
//!   tick distance of whole squares everything lies on that grid.
//! - The unit of drawn axes has at most four decimals or is a multiple of π/12, or at most twelve times
//!   π/5, π/7, π/8, π/9, π/10 or π/11; everything else is refused, because it could not be read off.
//!   Without the line `axes` any unit will do.
//! - The arrow head begins 14 pt behind the last tick and the other end lies 5 pt before the
//!   first one: ticks closer to the ends of the area are not drawn.
//! - Nothing of a graph leaves the area, which is at most 10,000 pt wide and high, and at the
//!   right and at the top it ends 9 pt before the tips of the axes. Without a tick to the left of the
//!   origin, or below it, graphs end at the other axis: the 5 pt behind it belong to the axis alone.
//! - Where both sides of a graph lead to a point without a value there is an open ring.
//! - A cross is 6.2 pt wide and stands clear of the curve and of the direction of the x axis or the y
//!   axis, whichever is farther. Without a value at its place there is none.
//! - What has been rubbed out still counts for the places of all writing. `without` also takes a tick
//!   (`x-tick 3`), the name of an axis (`y`) and the name of a graph (`g'`).
//! - All lengths, `ticks`, `area` and the widths of lines, are those on the page. With `stretch` the
//!   plot is laid out as it was before and then stretched from its origin, so that what is added to a
//!   plot that has been made smaller looks as if it had always been there.
//! - Numbers give way to all graphs, drawn or avoided, and are left out where there is no room, as
//!   long as two are left on each axis. Names give way to the axes and to all writing as well.
//!   So the axes can be drawn once with `avoid` for graphs that change from frame to frame: they
//!   look as if the graphs were drawn with them. Names find their place in the same way,
//!   also when the axes are ink already.
//! - While an axis is pulled longer, `within` with the area from before keeps its numbers in
//!   their places: they do not see what the graphs do in the new part.
//! - The place of a tangent is a term too (`π/2`). Where the function has no tangent, or the
//!   place is no fixed number, nothing is drawn. Letters are no numbers there.
//! - At most five letters are in a plot. A line `let` stands before the first term with its letter, and
//!   before its slider; a value in front of a term (`a=1.5|a*x^2`) is not allowed here. A value that stays
//!   on the page has at most four decimals, and with a slider it lies on its line: [`Page::add_plot`] and
//!   [`Page::replace_plot`] refuse others, a preview draws them and writes the nearest tenth of a tick.
//! - A tick of a slider is 1 cm long. It stands for 0.001 or more with at most three decimals, the first
//!   one is 0 or below and at least -100, the last one 0 or above and at most 100, and the numbers stand at
//!   both and at the 0. The width counts only without the line `axes`: then the thin lines are half as
//!   wide.
//! - A graph without a value anywhere is no ink. With axes the plot remembers it all the same, so another
//!   value of a letter can bring it back.
//!
//! # Modules
//!
//! - `token`, `parse`, `expr`: from text to a function, its values and its derivative
//! - `letters`: letters that stand for numbers, and their values in front of a term
//! - `sample`: follows the graph of a function
//! - `polyline`: clipping, thinning out and dashes
//! - `axes`, `digits`: the coordinate system and its numbers
//! - `slider`: a letter on its number line
//! - `draw`: all parts of a plot as strokes
//! - `places`: where there is room for numbers and names
//! - `spec`: the description above
//! - `facts`, `formula`: what is said about a function in numbers, and its derivative as a term
//! - `near`: values with the most they can be off
//! - `special`, `words`: the places of a curve worth a name, and how their numbers are written
//! - `nearest`, `fit`: the place of a curve next to a finger, axes that suit some functions
//! - `memory`, `link`: the text in the times of the points, and which one a slider belongs to
//! - `knobs`: finds the sliders of a page
//! - `ink`, `replace`: from ink back to the description, and the change of a plot
//! - `read`: from ink back to origin and scale, without a memory

mod axes;
mod digits;
mod draw;
mod expr;
mod facts;
pub mod fit;
mod formula;
mod ink;
mod knobs;
mod letters;
mod link;
mod memory;
mod near;
pub mod nearest;
mod parse;
mod places;
mod polyline;
mod read;
mod replace;
mod sample;
mod slider;
mod spec;
pub mod special;
mod token;
pub mod words;

use std::sync::{Arc, OnceLock};

use crate::error::Result;
use crate::geom::{Affine, Rect};
use crate::model::{Element, ElementList, Stroke, StrokeData};
use crate::page::{Page, PageView};
use crate::render::{export_outlines, Layer};

pub use expr::{Evaluator, Term};
pub use facts::{is_everywhere, reach, tangent};
pub use formula::derivative;
pub use parse::{Fault, TermError};
pub use read::{read_axes, Axes};

use spec::{Key, Spec};

/// The strokes of a plot in drawing order, without ids and creation time.
fn strokes(spec: &Spec) -> Result<Vec<StrokeData>> {
    let parts = draw::parts(spec)?.into_iter();
    let mut strokes: Vec<(Key, StrokeData)> = parts.flat_map(|part| part.strokes.into_iter().map(move |stroke| (part.key, stroke))).collect();
    memory::remember(spec, strokes.iter_mut().map(|(key, stroke)| (*key, stroke)));
    Ok(strokes.into_iter().map(|(_, stroke)| stroke).collect())
}

fn elements(spec: &Spec) -> Result<Vec<Arc<Element>>> {
    Ok(strokes(spec)?.into_iter().map(|data| Arc::new(Element::Stroke(Stroke::new(data)))).collect())
}

/// Checks a term as it is typed (`NativeEngine.plotCheck`): 0, or the [`Fault`] in the low 8 bits
/// and the position of the character it is about above them.
pub fn check(term: &str) -> i32 {
    match Term::parse(term) {
        Ok(_) => 0,
        Err(TermError { fault, at }) => fault as i32 | (at.min(i32::MAX as usize >> 8) as i32) << 8,
    }
}

/// The letters of a term that stand for numbers, in the order of their first appearance
/// (`NativeEngine.plotLetters`). Empty for a term that cannot be read.
pub fn letters(term: &str) -> String {
    let (values, term) = letters::Values::split(term);
    Term::read(&values, term, false).map(|(_, letters)| letters.into_iter().map(letters::Parameter::symbol).collect()).unwrap_or_default()
}

/// The outlines of a plot (`NativeEngine.plotPreview`) in the layout of [`export_outlines`], as
/// [`Page::add_plot`] would add them.
pub fn preview(description: &str) -> Result<Vec<u8>> {
    let elements: ElementList = elements(&Spec::parse(description)?)?.into();
    // Seen by nobody but the export, so the numbers no page uses will do.
    let view = PageView { id: 0, boxes: 0, elements, selection: Arc::default(), lifted: Arc::default(), replay: None, knobs: Arc::default() };
    Ok(export_outlines(&view, Layer::Ink))
}

/// The sliders on a page, once somebody has asked for them.
pub(crate) type Knobs = Arc<OnceLock<Vec<knobs::Knob>>>;

impl PageView {
    /// The sliders whose plots are on the page too, from the bottom to the top.
    pub(crate) fn knobs(&self) -> &[knobs::Knob] {
        self.knobs.get_or_init(|| knobs::find(&self.elements))
    }

    /// Whether the stroke belongs to a plot that remembers what it shows, so that it is no line of its own.
    pub(crate) fn is_of_plot(&self, stroke: &Stroke) -> bool {
        ink::is_part(self, stroke)
    }

    /// The same as numbers (`NativeEngine.plotKnobs`), eleven for each.
    pub fn plot_knobs(&self) -> Vec<f32> {
        self.knobs().iter().flat_map(knobs::Knob::to_array).collect()
    }
}

impl Page {
    /// Adds a plot on top of the page as one undo step (`NativeEngine.plotCommit`). Nothing is
    /// selected afterwards, so that the next stroke is one. Returns the number of strokes and the
    /// dirty area; nothing happens when the plot has no strokes or the page is read-only.
    pub fn add_plot(&self, description: &str, created_ms: i64) -> Result<(usize, Rect)> {
        let spec = Spec::parse(description)?;
        spec.check_values()?;
        let elements = elements(&spec)?;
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
mod draw_tests;
#[cfg(test)]
mod explore_tests;
#[cfg(test)]
mod ink_tests;
#[cfg(test)]
mod knob_tests;
#[cfg(test)]
mod memory_tests;
#[cfg(test)]
mod slider_tests;
#[cfg(test)]
mod tests;
