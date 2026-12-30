//! Scratching ink out: decides whether a finished stroke is a scribble over older ink and
//! removes both (`NativeEngine.scratchPlan` and `scratchErase`).
//!
//! A wrong guess takes ink away that nobody asked to remove, a missed scratch costs a trip to
//! the eraser. In doubt the stroke therefore stays what it is. It has to pass two tests:
//!
//! - It has the shape of a scratch (`analyse`). That rules out writing, without a look at the
//!   page. Only steep runs as far apart as those of "www" are judged by the letters below.
//! - It runs over writing (`ScratchArea::scratched_out`). That rules out drawing: hatching
//!   and shading have the very shape of a scratch, so the ink around it decides alone. Lines,
//!   other hatchings and lines or a contour the pen turned at are signs of a drawing, and so is
//!   writing that takes up little of the scribble: whoever scratches a word out does not go far
//!   beyond it, whoever shades a field with a label in it does.
//!
//! The contour may be printed, on a PDF or an image. Then the app shows what lies under the ink
//! ([`Picture`]).
//!
//! The price: a word that fills a cell of a table or the space between brackets stays when the
//! scratch ends before the lines on both sides. So would the label in a cell that is shaded.
//!
//! The dots of the letters that go lie outside of the scribble. They go too (`marks`).
//!
//! What the app has drawn, a graph with its axes, crosses and sliders, never goes, and is no
//! writing either: only an eraser takes something away from it ([`Made`]).
//!
//! Lengths and speeds are meant on the glass, so the same movement of the hand counts at any
//! zoom.

mod contour;
mod marks;
mod print;
mod zigzag;

#[cfg(test)]
mod corpus;
#[cfg(test)]
mod everyday;
#[cfg(test)]
mod plot_tests;
#[cfg(test)]
mod sketches;
#[cfg(test)]
mod tests;

use crate::geom::{dist_sq_point_segment, path_length, resample, vec2, Rect, Vec2};
use crate::model::{kind, Brush, Element, ElementList, Sample, Stroke};
use crate::page::{Page, PageView, DIRTY_MARGIN};
pub use print::Picture;
use zigzag::Zigzag;

/// Longest duration of a scratch, ms.
const MAX_DURATION: f32 = 4_000.0;
/// Slowest mean speed of a scratch, mm/s. When its runs are short, no hand is that fast: so many
/// runs a second are enough. A hand that hatches with care makes fewer.
const MIN_SPEED: f32 = 80.0;
const MIN_RATE: f32 = 10.0;
/// Fewest samples per run. With less, nobody saw where the pen turned, at a contour or beside
/// it. A hand turns about fifteen times a second, so even 60 samples a second are enough.
const MIN_SAMPLES: usize = 3;
/// A pen that keeps this close to where it is lifted rests there, mm.
const REST: f32 = 0.3;
/// Way of the pen relative to the larger side of the scribble.
const MIN_LENGTH: f32 = 3.5;
/// Least share of the way made along the axis. Loops and curls have less.
const MIN_ALIGNMENT: f32 = 0.75;
/// Largest distance between neighbouring runs relative to their length ([`Zigzag::spacing`]).
const MAX_SPACING: f32 = 0.2;
/// The same for steep runs, the direction of the strokes of "m", "u" and "w", measured along the
/// row their ends are in: runs that lean are closer to each other than the strokes of the letters. Up to
/// [`MAX_SPACING`] they pass if they are as evenly spaced as this ([`Zigzag::evenness`]), which
/// arches are not, ...
const MAX_SPACING_STEEP: f32 = 0.11;
const MIN_EVENNESS: f32 = 0.7;
/// ... so many times as high as the letters below, because nobody writes that large over
/// older writing, and there is no long line below them: waves and springs are drawn over axes.
const TALLER_THAN_LETTERS: f32 = 1.5;

/// Only ink that is older than this when the scratch begins can be scratched out, ms.
const MIN_AGE: i64 = 600;
/// Share of a stroke that has to lie in the scratched area for the stroke to go.
const INSIDE_SHARE: f32 = 0.5;
/// Share of the scratched width that has to have ink below. The ends of the runs do not count:
/// a hand shoots over a narrow letter as far as over a word.
const MIN_COVERAGE: f32 = 0.4;
/// Whoever scratches something out goes over the whole of it and not far beyond. The box around the
/// writing fills this share of the scribble, and of its extent across the runs. A label in a field
/// that is shaded does not, whatever the field ends at.
const MIN_FILL: f32 = 0.2;
const MIN_FILL_ACROSS: f32 = 0.5;
/// The runs that have to cross ink: this share of them, and at least so many.
const CROSSED_SHARE: f32 = 0.25;
const MIN_CROSSED: usize = 3;
/// Ink that is met at less than 30 degrees is followed, not crossed: as the sine.
const MIN_CROSSING_SIN: f32 = 0.5;

/// A piece of a stroke is straight when it bends less than this: mm, or relative to its length.
const STRAIGHT: (f32, f32) = (0.3, 0.05);
/// Letters have no straight piece this long, mm. Lines of drawings and tables do.
const LONG_LINE: f32 = 10.0;
/// Lines from this length on that run along with the scribble say nothing, mm: the word may
/// have been struck through before, or scratched out without success.
const ALONG: f32 = 4.0;
/// Such an earlier try consists of these lines to this share, and turns back at least so many times.
/// A narrow parabola does so once.
const ALONG_SHARE: f32 = 0.9;
const TRY_TURNS: usize = 2;
/// Lines are parallel when their directions differ by less than 20 degrees: as the cosine.
const PARALLEL: f32 = 0.94;
/// Ink is a hatching when it has at least so many lines that go through the scratched area
/// from one side to the other, or that share of the way, and when they are most of the ink.
const HATCHING_LINES: usize = 4;
const HATCHING_REACH: f32 = 0.6;
const HATCHING_SHARE: f32 = 0.7;
/// Ink that the runs cross for this share of its length lies below the scribble. The pen did not
/// turn at it, even where it reaches the ends of the runs, as a word in one stroke does.
const CROSSED_LENGTH: f32 = 0.5;
/// A scribble is strung on a line when it crosses it with this share of its runs, and gets on along
/// it by this share of their length. A word that a line of a table goes through is not as high.
const STRUNG_SHARE: f32 = 0.7;
const STRUNG_HEIGHT: f32 = 0.5;
/// A line that is gone over again to make it bolder: the scribble is no wider than this, in mm, and
/// the line has at least this share of the length of the runs.
const BOLDER_WIDTH: f32 = 2.5;
const BOLDER_LENGTH: f32 = 0.6;
/// A line so narrow below a word may have the ends of long letters in it. It is no scratch when it has
/// not more than this share of the ink that would go.
const ENDS_SHARE: f32 = 0.55;
/// A scribble that crosses so many long lines, which go on at both of its ends, fills the row of a table.
const ROW_LINES: usize = 2;
/// Strokes are the branches of a tree when so many of them begin at the same long line, not farther
/// away than this in mm, and when straight strokes are this share of the ink.
const BRANCHES: usize = 3;
const BRANCH_REACH: f32 = 1.5;
const BRANCH_SHARE: f32 = 0.7;
/// Nobody scratches out more strokes than this at once.
const MAX_NEAR: usize = 2_000;

/// Number of parts the scratched width is divided into to find out how much of it has ink.
const BINS: usize = 32;
/// Distance of the points at which older strokes are looked at, mm, and their largest number.
const PROBE_STEP: f32 = 0.5;
const MAX_PROBES: usize = 320;

impl Page {
    /// How much [`Page::scratch_plan`] has to look at to decide about the stroke `stroke_id`, in samples,
    /// and the part of the page whose print it wants to see. 0 when nothing will go: the stroke has not
    /// the shape of a scratch, or lies over nothing.
    pub fn scratch_near(&self, stroke_id: u64, glass_mm_per_pt: f32) -> (usize, Rect) {
        let view = self.view();
        let Some((stroke, area)) = scribble(view.stroke(stroke_id), glass_mm_per_pt) else { return (0, Rect::EMPTY) };
        let work = area.near(&view.elements, stroke).iter().map(|near| near.samples.len()).sum();
        (work, if work > 0 { print::area(&area.zigzag, area.mm) } else { Rect::EMPTY })
    }

    /// Ids of the strokes that the stroke `stroke_id` scratches out, without itself, ascending.
    /// Empty when it is no scratch, does not exist or was not drawn freehand with a pen.
    /// `glass_mm_per_pt` is the length of a page unit on the glass at the zoom the stroke was
    /// drawn at. `under` shows what is printed there, on a PDF or an image. The decision is made on a
    /// snapshot, so the page is not locked meanwhile.
    pub fn scratch_plan(&self, stroke_id: u64, glass_mm_per_pt: f32, under: Option<&Picture>) -> Vec<u64> {
        let view = self.view();
        let Some((stroke, area)) = scribble(view.stroke(stroke_id), glass_mm_per_pt) else { return Vec::new() };
        let mut ids = area.scratched_out(&view.elements, stroke);
        if !ids.is_empty() && under.is_some_and(|under| print::guides(under, &area.zigzag, area.mm)) {
            ids.clear();
        }
        ids.sort_unstable();
        ids
    }

    /// Removes the strokes `ids`, a plan for `stroke_id`, together with that stroke itself, as one
    /// undo step. Whatever has gone since then is left out.
    ///
    /// Returns the number of strokes removed, the scratch not included, and the dirty area. When
    /// there is none of them any more, or no scratch, nothing changes and the result is 0 and an
    /// empty area.
    pub fn scratch_erase(&self, stroke_id: u64, ids: &[u64]) -> (usize, Rect) {
        const NOTHING: (usize, Rect) = (0, Rect::EMPTY);
        if ids.is_empty() {
            return NOTHING;
        }
        let mut going = ids.to_vec();
        going.push(stroke_id);
        going.sort_unstable();
        self.mutate(|state| {
            if state.read_only || state.index_of(stroke_id).is_none() {
                return NOTHING;
            }
            let goes = |element: &Element| going.binary_search(&element.id()).is_ok() && element.kind_bit() == kind::STROKE;
            let mut elements = state.elements.clone();
            let mut dirty = Rect::EMPTY;
            for index in (0..elements.len()).rev() {
                if goes(&elements[index]) {
                    dirty.extend(&elements.remove(index).bounds());
                }
            }
            let removed = (state.elements.len() - elements.len()).saturating_sub(1);
            if removed == 0 {
                return NOTHING;
            }
            state.commit(elements);
            state.only_ink = true;
            state.prune_selection();
            (removed, dirty.inflate(DIRTY_MARGIN))
        })
    }

    /// Decides about the stroke `stroke_id` and removes what it scratches out.
    #[cfg(test)]
    pub fn scratch_out(&self, stroke_id: u64, glass_mm_per_pt: f32) -> (usize, Rect) {
        self.scratch_erase(stroke_id, &self.scratch_plan(stroke_id, glass_mm_per_pt, None))
    }
}

impl PageView {
    /// Whether `stroke`, which is not on the page yet, scratches out ink there, as far as the ink tells
    /// ([`Page::scratch_plan`]).
    pub(crate) fn is_scratched_by(&self, stroke: &Stroke, glass_mm_per_pt: f32) -> bool {
        scribble(Some(stroke), glass_mm_per_pt).is_some_and(|(stroke, area)| !area.scratched_out(&self.elements, stroke).is_empty())
    }
}

/// A stroke with the shape and the speed of a scratch, and the area it covers.
fn scribble(stroke: Option<&Stroke>, glass_mm_per_pt: f32) -> Option<(&Stroke, ScratchArea)> {
    let stroke = stroke.filter(|stroke| is_pen(stroke))?;
    Some((stroke, analyse(&stroke.samples, glass_mm_per_pt)?))
}

/// Freehand strokes of the pens one writes with. The pencil shades, the highlighter marks.
fn is_pen(stroke: &Stroke) -> bool {
    matches!(stroke.brush, Brush::Fountain | Brush::Ballpoint | Brush::Felt) && !stroke.is_polyline()
}

/// Tells whether a stroke has the shape and the speed of a scratch, whatever lies below, and if
/// so, returns the area it covers. This is all the work that is done for ordinary writing.
fn analyse(samples: &[Sample], glass_mm_per_pt: f32) -> Option<ScratchArea> {
    let mm = 1.0 / glass_mm_per_pt;
    if !(mm.is_finite() && mm > 0.0) {
        return None;
    }
    let duration = stopped(samples, mm)? - samples.first()?.dt_ms;
    if !(duration > 0.0 && duration <= MAX_DURATION) {
        return None;
    }
    let zigzag = Zigzag::find(samples.iter().map(Sample::pos), mm)?;
    let must_be_tall = is_steep(&zigzag) && zigzag.spacing_in_row() > MAX_SPACING_STEEP;
    let is_scratch = samples.len() >= MIN_SAMPLES * zigzag.runs.len()
        && zigzag.length >= MIN_LENGTH * zigzag.width.max(zigzag.height)
        && zigzag.length >= (MIN_SPEED * mm).min(MIN_RATE * zigzag.mean_run) * duration / 1000.0
        && zigzag.alignment >= MIN_ALIGNMENT
        && zigzag.spacing <= MAX_SPACING
        && (!must_be_tall || zigzag.evenness >= MIN_EVENNESS);
    is_scratch.then_some(ScratchArea { zigzag, must_be_tall, mm })
}

/// When the pen came to rest at the end of the stroke, ms: how long it stays there says nothing about how fast it was.
fn stopped(samples: &[Sample], mm: f32) -> Option<f32> {
    let end = samples.last()?.pos();
    let arrived = samples.iter().rposition(|sample| sample.pos().distance(end) > REST * mm).map_or(0, |last| last + 1);
    Some(samples[arrived].dt_ms)
}

/// The runs go up and down, in the direction of the strokes of "m" and "u".
fn is_steep(zigzag: &Zigzag) -> bool {
    zigzag.axis.y.abs() > zigzag.axis.x.abs()
}

/// The area a scribble covers: the strip between its runs.
struct ScratchArea {
    zigzag: Zigzag,
    /// The runs might be those of a word like "www", were they not taller than the letters below.
    must_be_tall: bool,
    /// A millimetre on the glass in page units.
    mm: f32,
}

impl ScratchArea {
    /// The strokes around `scratch`, the stroke this area belongs to, that decide what it is. Empty
    /// when there are more than anybody scratches out at once.
    fn near<'a>(&self, elements: &'a ElementList, scratch: &Stroke) -> Vec<&'a Stroke> {
        let reach = scratch.half_width();
        let (close, far) = contour::look_around(&self.zigzag, self.mm);
        let [close, far] = [close, far].map(|around| self.zigzag.bounds().inflate(reach.max(around)));
        let is_near = |stroke: &Stroke| {
            let bounds = stroke.bounds();
            bounds.intersects(&close) || (bounds.intersects(&far) && contour::may_be_line(&bounds, self.mm))
        };
        let near: Vec<&Stroke> = elements
            .iter()
            .filter_map(|e| e.as_stroke())
            .filter(|s| s.kind_bit() == kind::STROKE && s.id != scratch.id && is_near(s))
            .take(MAX_NEAR + 1)
            .collect();
        if near.len() > MAX_NEAR {
            return Vec::new();
        }
        near
    }

    /// Ids of the strokes that `scratch`, the stroke this area belongs to, scratches out.
    /// Empty when there is no writing below or when the scribble is part of a drawing.
    fn scratched_out(&self, elements: &ElementList, scratch: &Stroke) -> Vec<u64> {
        let reach = scratch.half_width();
        let near = self.near(elements, scratch);
        let newest = scratch.created_ms.saturating_sub(MIN_AGE);
        let made = Made::among(&near, elements);
        let near: Vec<Ink> = near.into_iter().map(|stroke| Ink::new(stroke, self.mm)).collect();
        let below: Vec<&Ink> =
            near.iter().filter(|ink| ink.stroke.created_ms <= newest && !made.has(ink.stroke) && self.holds(&ink.trace, reach)).collect();
        let is_drawing = self.follows_a_contour(&near)
            || (self.must_be_tall && self.meets_long_line(&near))
            || self.is_strung_on_a_line(&near)
            || self.goes_over_a_stem(&near, reach)
            || self.goes_through_ends(&below, reach)
            || self.fills_a_row(&near)
            || self.is_on_branches(&below, &near)
            || self.ends_at_a_graph(&near, &made);
        if is_drawing || !self.covers_writing(&below, reach) {
            return Vec::new();
        }
        let mut ids = marks::dots_of(&below, elements, newest, &made, self.mm);
        ids.extend(below.iter().map(|ink| ink.stroke.id));
        ids
    }

    /// True when enough of the stroke lies in the area, grown by `reach`.
    fn holds(&self, trace: &Trace, reach: f32) -> bool {
        let inside = trace.0.iter().filter(|p| self.zigzag.contains(**p, reach)).count();
        inside > 0 && inside as f32 >= INSIDE_SHARE * trace.0.len() as f32
    }

    /// True when the runs cross writing, and there is writing over enough of their width.
    fn covers_writing(&self, below: &[&Ink], reach: f32) -> bool {
        let mut ink = Vec::new();
        let mut letters = Vec::new();
        for Ink { pieces, trace, .. } in below {
            if self.is_scribbled(trace) {
                continue;
            }
            if !self.is_earlier_try(pieces) {
                letters.extend(pieces.iter().filter(|line| !self.is_long(line)));
            }
            ink.extend(pieces);
        }
        self.remove_line_work(&mut ink);

        let runs = &self.zigzag.runs;
        let crossed = runs.iter().filter(|run| ink.iter().any(|line| run.crosses(line.a, line.b, MIN_CROSSING_SIN))).count();
        if crossed < MIN_CROSSED.max((CROSSED_SHARE * runs.len() as f32).ceil() as usize) {
            return false;
        }
        if self.must_be_tall {
            // Measured across the word, not along runs that lean.
            let up = self.zigzag.row().perp();
            let height = self.zigzag.mean_run * self.zigzag.axis.dot(up).abs();
            if height < TALLER_THAN_LETTERS * marks::height_of_letters(&letters, up) {
                return false;
            }
        }

        if !self.is_filled_by(&ink) {
            return false;
        }

        let (from, to) = self.zigzag.core();
        let mut covered = [false; BINS];
        for line in &ink {
            let steps = (line.length() / (to - from) * 2.0 * BINS as f32).ceil().clamp(1.0, 4.0 * BINS as f32) as usize;
            for p in (0..=steps).map(|i| line.a.lerp(line.b, i as f32 / steps as f32)) {
                let at = (p.dot(self.zigzag.axis) - from) / (to - from) * BINS as f32;
                if at < 0.0 {
                    continue;
                }
                if let Some(bin) = covered.get_mut(at as usize) {
                    *bin = *bin || self.zigzag.contains(p, reach);
                }
            }
        }
        covered.iter().filter(|covered| **covered).count() as f32 >= MIN_COVERAGE * BINS as f32
    }

    /// True when the box around `ink` takes up enough of the scribble, as [`MIN_FILL`] says.
    fn is_filled_by(&self, ink: &[Line]) -> bool {
        let across = self.zigzag.axis.perp();
        let in_frame = |p: Vec2| vec2(p.dot(self.zigzag.axis), p.dot(across));
        let ink = Rect::from_points(ink.iter().flat_map(|line| [in_frame(line.a), in_frame(line.b)]));
        let scribble = Rect::from_points(self.zigzag.runs.iter().flat_map(|run| run.points()).map(|p| in_frame(*p)));
        let both = ink.intersection(&scribble);
        both.height() >= MIN_FILL_ACROSS * scribble.height()
            && both.width() * both.height() >= MIN_FILL * scribble.width() * scribble.height()
    }

    /// Leaves in `ink` only what may be writing: no hatching, no long lines, and nothing at all
    /// when every line is parallel to every other, as in tally marks, an underline or a letter
    /// that is one stroke.
    fn remove_line_work(&self, ink: &mut Vec<Line>) {
        ink.retain(|line| !self.runs_along(line));
        let goes_through = |line: &Line| {
            // Made longer at both ends, it leaves the area on both sides.
            let more = (line.b - line.a) * (0.5 / HATCHING_REACH - 0.5);
            let [start, middle, end] = [line.a - more, line.a.mid(line.b), line.b + more].map(|p| self.zigzag.contains(p, 0.0));
            middle && !start && !end
        };
        let total: f32 = ink.iter().map(Line::length).sum();
        let hatching: Vec<f32> = ink.iter().filter(|line| self.is_long(line) || goes_through(line)).map(Line::length).collect();
        if hatching.len() >= HATCHING_LINES && hatching.iter().sum::<f32>() >= HATCHING_SHARE * total {
            ink.clear();
        }
        ink.retain(|line| !self.is_long(line));
        if ink.first().is_some_and(|first| ink.iter().all(|line| line.is_parallel_to(first))) {
            ink.clear();
        }
    }

    /// True when a long line of a drawing goes through the scribble or past the ends of its runs.
    fn meets_long_line(&self, near: &[Ink]) -> bool {
        let reach = contour::GUIDED_REACH * self.mm;
        near.iter()
            .flat_map(|ink| &ink.pieces)
            .filter(|line| self.is_long(line))
            .any(|line| self.zigzag.runs.iter().any(|run| run.meets(line.a, line.b, reach)))
    }

    /// True when the scribble gets on along a long line that nearly all of its runs cross, like a
    /// spring, a resistor or a wave on an axis.
    fn is_strung_on_a_line(&self, near: &[Ink]) -> bool {
        self.zigzag.height >= STRUNG_HEIGHT * self.zigzag.mean_run
            && near.iter().flat_map(|ink| &ink.pieces).any(|line| self.is_long(line) && self.is_crossed_by_most(line))
    }

    fn is_crossed_by_most(&self, line: &Line) -> bool {
        let crossed = self.zigzag.runs.iter().filter(|run| run.crosses(line.a, line.b, MIN_CROSSING_SIN)).count();
        crossed as f32 >= STRUNG_SHARE * self.zigzag.runs.len() as f32
    }

    /// True when the pen goes up and down along one stroke of a letter to make it bolder. Along the
    /// line of writing it would be a word that was struck through first.
    fn goes_over_a_stem(&self, near: &[Ink], reach: f32) -> bool {
        is_steep(&self.zigzag)
            && self.zigzag.height <= BOLDER_WIDTH * self.mm
            && near.iter().flat_map(|ink| &ink.pieces).any(|line| {
                self.runs_along(line)
                    && line.length() >= BOLDER_LENGTH * self.zigzag.mean_run
                    && [0.25, 0.5, 0.75]
                        .iter()
                        .all(|t| self.zigzag.contains(line.a.lerp(line.b, *t), reach + contour::GUIDED_REACH * self.mm))
            })
    }

    /// True when a line is made bolder that the ends of long letters reach into.
    fn goes_through_ends(&self, below: &[&Ink], reach: f32) -> bool {
        let points = || below.iter().flat_map(|ink| &ink.trace.0);
        let inside = points().filter(|p| self.zigzag.contains(**p, reach)).count();
        !is_steep(&self.zigzag) && self.zigzag.height <= BOLDER_WIDTH * self.mm && inside as f32 <= ENDS_SHARE * points().count() as f32
    }

    /// True when nearly all of the runs cross the same lines of a table.
    fn fills_a_row(&self, near: &[Ink]) -> bool {
        let goes_on = |line: &&Line| self.is_long(line) && ![line.a, line.b].iter().any(|end| self.zigzag.contains(*end, 0.0));
        near.iter().flat_map(|ink| &ink.pieces).filter(goes_on).filter(|line| self.is_crossed_by_most(line)).count() >= ROW_LINES
    }

    /// True when the ink below is mostly straight strokes that begin at the same long line, like the
    /// branches the leaves of a tree are drawn over.
    fn is_on_branches(&self, below: &[&Ink], near: &[Ink]) -> bool {
        let straight: Vec<&Line> = below.iter().filter_map(|ink| if let [line] = &ink.pieces[..] { Some(line) } else { None }).collect();
        let total: f32 = below.iter().flat_map(|ink| &ink.pieces).map(Line::length).sum();
        if straight.len() < BRANCHES || straight.iter().map(|line| line.length()).sum::<f32>() < BRANCH_SHARE * total {
            return false;
        }
        let reach = BRANCH_REACH * self.mm;
        let begins_at = |line: &Line, trunk: &Line| {
            !std::ptr::eq(line, trunk) && [line.a, line.b].iter().any(|end| dist_sq_point_segment(*end, trunk.a, trunk.b) <= reach * reach)
        };
        near.iter()
            .flat_map(|ink| &ink.pieces)
            .filter(|trunk| self.is_long(trunk))
            .any(|trunk| straight.iter().filter(|line| begins_at(line, trunk)).count() >= BRANCHES)
    }

    /// True when the pen turned at ink that was there already, on both sides, as it does when a
    /// shape is shaded or filled.
    fn follows_a_contour(&self, near: &[Ink]) -> bool {
        let lines: Vec<&Stroke> = near.iter().filter(|ink| self.may_guide(ink)).map(|ink| ink.stroke).collect();
        contour::guides(&lines, &self.zigzag, self.mm)
    }

    /// True when the pen turned at a graph of the app, or at one of its axes, on one side.
    fn ends_at_a_graph(&self, near: &[Ink], made: &Made) -> bool {
        let lines: Vec<&Stroke> = near.iter().filter(|ink| made.has(ink.stroke) && self.may_guide(ink)).map(|ink| ink.stroke).collect();
        !lines.is_empty() && contour::guides_a_side(&lines, &self.zigzag, self.mm)
    }

    /// False for ink the pen cannot have turned at: what lies below the scribble, and an earlier
    /// try.
    fn may_guide(&self, ink: &Ink) -> bool {
        let lines = &ink.pieces;
        let total: f32 = lines.iter().map(Line::length).sum();
        let is_crossed = |line: &&Line| self.zigzag.runs.iter().any(|run| run.crosses(line.a, line.b, MIN_CROSSING_SIN));
        let crossed: f32 = lines.iter().filter(is_crossed).map(Line::length).sum();
        !self.is_earlier_try(lines) && !(total > 0.0 && crossed >= CROSSED_LENGTH * total)
    }

    /// True for the pieces of a stroke that goes back and forth in the direction of the scribble,
    /// and so turned at about the same places.
    fn is_earlier_try(&self, pieces: &[Line]) -> bool {
        let along: Vec<Vec2> = pieces.iter().filter(|line| self.runs_along(line)).map(|line| line.b - line.a).collect();
        let turns = along.windows(2).filter(|w| w[0].dot(self.zigzag.axis) * w[1].dot(self.zigzag.axis) < 0.0).count();
        turns >= TRY_TURNS
            && along.iter().map(|way| way.length()).sum::<f32>() >= ALONG_SHARE * pieces.iter().map(Line::length).sum::<f32>()
    }

    /// True for older ink that has the shape of a scratch itself, in whatever direction: a hatching,
    /// or an earlier try. It is no writing.
    fn is_scribbled(&self, trace: &Trace) -> bool {
        Zigzag::find(trace.0.iter().copied(), self.mm).is_some_and(|zigzag| zigzag.spacing <= MAX_SPACING && zigzag.alignment >= MIN_ALIGNMENT)
    }

    /// True for a line that no letter has.
    fn is_long(&self, line: &Line) -> bool {
        line.length() >= LONG_LINE * self.mm
    }

    /// True for a line in the direction of the runs that is too long for a part of a letter.
    fn runs_along(&self, line: &Line) -> bool {
        line.length() >= ALONG * self.mm && (line.b - line.a).cross(self.zigzag.axis).abs() < MIN_CROSSING_SIN * line.length()
    }
}

/// Tells the ink of graphs, axes, crosses and sliders from what a hand has drawn.
///
/// Numbers, graphs and everything of a slider are lines of even width that are no known shape. Of
/// a hand only the eraser leaves such lines, from its shapes: its curves are marked as such. Arrows and ticks of the axes are shapes
/// like those a hand draws, but all of them have the same time to the millisecond, also after a
/// graph was pasted.
struct Made {
    /// The times that more than one stroke in even width has, ascending.
    times: Vec<i64>,
}

impl Made {
    /// Knows about the strokes `near`, which are some of `elements`.
    fn among(near: &[&Stroke], elements: &ElementList) -> Made {
        let mut wanted: Vec<i64> = near.iter().filter(|s| s.brush == Brush::Shape && (s.shape.is_some() || s.is_curve())).map(|s| s.created_ms).collect();
        wanted.sort_unstable();
        wanted.dedup();
        if wanted.is_empty() {
            return Made { times: wanted };
        }
        let mut counts = vec![0usize; wanted.len()];
        for stroke in elements.iter().filter_map(|e| e.as_stroke()).filter(|s| s.brush == Brush::Shape) {
            if let Ok(i) = wanted.binary_search(&stroke.created_ms) {
                counts[i] += 1;
            }
        }
        let mut counts = counts.into_iter();
        wanted.retain(|_| counts.next().is_some_and(|count| count > 1));
        Made { times: wanted }
    }

    fn has(&self, stroke: &Stroke) -> bool {
        let is_figure = stroke.shape.is_some() || stroke.is_curve();
        stroke.brush == Brush::Shape && (!is_figure || self.times.binary_search(&stroke.created_ms).is_ok())
    }
}

/// An older stroke near the scribble, and its way in both of the forms the rules look at.
struct Ink<'a> {
    stroke: &'a Stroke,
    trace: Trace,
    pieces: Vec<Line>,
}

impl<'a> Ink<'a> {
    fn new(stroke: &'a Stroke, mm: f32) -> Ink<'a> {
        let trace = Trace::new(stroke, PROBE_STEP * mm);
        let pieces = trace.straight_pieces(mm);
        Ink { stroke, trace, pieces }
    }
}

/// An older stroke as points at equal distances along its way.
struct Trace(Vec<Vec2>);

impl Trace {
    fn new(stroke: &Stroke, step: f32) -> Trace {
        let path: Vec<Vec2> = stroke.samples.iter().map(Sample::pos).collect();
        let length = path_length(&path);
        if !(length > 0.0 && length.is_finite()) {
            return Trace(path.first().copied().into_iter().collect());
        }
        let mut points = vec![Vec2::ZERO; ((length / step).ceil() as usize).saturating_add(1).clamp(2, MAX_PROBES)];
        resample(&path, &mut points);
        Trace(points)
    }

    /// The straight pieces of the stroke. A curve becomes many short ones.
    fn straight_pieces(&self, mm: f32) -> Vec<Line> {
        let mut lines = Vec::new();
        let mut open = vec![(0, self.0.len().saturating_sub(1))];
        while let Some((from, to)) = open.pop() {
            let (a, b) = (self.0[from], self.0[to]);
            let bend = |i: &usize| dist_sq_point_segment(self.0[*i], a, b);
            let allowed = (STRAIGHT.0 * mm).max(STRAIGHT.1 * a.distance(b));
            match (from + 1..to).max_by(|i, j| bend(i).total_cmp(&bend(j))) {
                Some(i) if bend(&i) > allowed * allowed => open.extend([(from, i), (i, to)]),
                _ if a != b => lines.push(Line { a, b }),
                _ => {}
            }
        }
        lines
    }
}

/// A straight piece of older ink.
#[derive(Clone, Copy, Debug)]
struct Line {
    a: Vec2,
    b: Vec2,
}

impl Line {
    fn length(&self) -> f32 {
        self.a.distance(self.b)
    }

    fn is_parallel_to(&self, other: &Line) -> bool {
        (self.b - self.a).dot(other.b - other.a).abs() >= PARALLEL * self.length() * other.length()
    }
}
