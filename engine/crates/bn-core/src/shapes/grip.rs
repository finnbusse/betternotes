//! Figures on a page: what the app is told about them, and changing one that lies there with the hand.

use std::sync::Arc;

use super::around::{Around, Hand};
use super::figure::{Figure, Motion};
use super::pull::{Pace, Pull};
use super::relate::Hint;
use crate::geom::{dist_sq_point_segment, Rect, Vec2};
use crate::model::{Element, Sample, Stroke, StrokeData};
use crate::page::{Page, PageView, DIRTY_MARGIN};
use crate::stroke;

/// The number of the "handle" that moves the whole figure (`NativeEngine.figureBegin`).
pub const BODY: i32 = -1;

/// What the app is told about a figure, in the layout documented at `NativeEngine.figureState`.
pub fn figure_state(figure: &Figure, caught: u32, hints: &[Hint]) -> Vec<f32> {
    let handles = figure.handles();
    let center = figure.center();
    // Counts are small enough for a float to hold exactly.
    let caught = (caught % (1 << 24)) as f32;
    let mut state = vec![figure.code() as f32, f32::from(u8::from(figure.is_closed())), caught, handles.len() as f32];
    state.extend(handles.iter().flat_map(|handle| [handle.at.x, handle.at.y, handle.role as i32 as f32]));
    state.extend([center.x, center.y, hints.len() as f32]);
    state.extend(hints.iter().flat_map(|hint| [hint.from.x, hint.from.y, hint.to.x, hint.to.y]));
    state
}

impl PageView {
    /// The figure the element `id` is, `None` when it is something else.
    pub fn figure(&self, id: u64) -> Option<Figure> {
        Figure::of(self.stroke(id)?)
    }

    /// What the element `id` is as geometry (`NativeEngine.figureState`).
    pub fn figure_state(&self, id: u64) -> Option<Vec<f32>> {
        Some(figure_state(&self.figure(id)?, 0, &[]))
    }

    /// The line of the figure `id` as it is drawn, `x, y` for each point (`NativeEngine.figureLine`).
    pub fn figure_line(&self, id: u64) -> Option<Vec<f32>> {
        let stroke = self.stroke(id)?;
        Figure::of(stroke)?;
        Some(stroke.samples.iter().flat_map(|sample| [sample.x, sample.y]).collect())
    }

    /// The topmost figure whose line is within `reach` pt of `at`, 0 when there is none
    /// (`NativeEngine.figureAt`). The axes of a graph that can be opened are parts of it and no figures of their own.
    pub fn figure_at(&self, at: Vec2, reach: f32) -> u64 {
        if !(at.is_finite() && reach >= 0.0) {
            return 0;
        }
        let is_at = |stroke: &&Stroke| {
            let reach = reach + 0.5 * stroke.width;
            let is_near = |a: &Sample, b: &Sample| dist_sq_point_segment(at, a.pos(), b.pos()) <= reach * reach;
            let samples = &stroke.samples;
            stroke.bounds().inflate(reach).contains(at)
                && (samples.windows(2).any(|w| is_near(&w[0], &w[1])) || samples.first().is_some_and(|only| is_near(only, only)))
                && Figure::of(stroke).is_some()
                && !self.is_of_plot(stroke)
        };
        self.elements.iter().rev().filter_map(|element| element.as_stroke()).find(is_at).map_or(0, |stroke| stroke.id)
    }
}

/// A figure of a page in the hand. The page does not change before [`Grip::end`].
pub struct Grip {
    page: Arc<Page>,
    id: u64,
    /// The stroke that was taken hold of, to notice when somebody else has changed it.
    taken: Arc<Element>,
    pull: Pull,
    pace: Pace,
    /// From the hand to the place it moves: nothing jumps when it is not exactly at the handle.
    offset: Vec2,
}

impl Grip {
    /// Takes hold of the element `id` at `handle`, one of [`Figure::handles`] or [`BODY`], with the hand at `at`.
    /// `None` when there is nothing to hold.
    pub fn new(page: Arc<Page>, id: u64, handle: i32, at: Vec2, hand: Hand) -> Option<Grip> {
        if page.is_read_only() || !at.is_finite() {
            return None;
        }
        let view = page.view();
        let taken = view.elements.iter().rev().find(|element| element.id() == id)?.clone();
        let figure = Figure::of(taken.as_stroke()?)?;
        let (motion, place) = match usize::try_from(handle) {
            Ok(handle) => (Motion::Handle(handle), figure.handles().get(handle)?.at),
            Err(_) if handle == BODY => (Motion::Body, figure.center()),
            Err(_) => return None,
        };
        let around = Around::new(&view, figure.area(), Some(id), hand);
        Some(Grip { page, id, taken, pull: Pull::new(figure, motion, around), pace: Pace::new(hand.glass_mm_per_pt), offset: place - at })
    }

    /// The hand is at `at` at the time `time_ms`; without a time the figure goes exactly there and nothing
    /// catches it. Returns what the figure is then ([`figure_state`]).
    pub fn to(&mut self, at: Vec2, time_ms: f32) -> Vec<f32> {
        if at.is_finite() {
            let place = at + self.offset;
            if time_ms.is_finite() {
                let slow = self.pace.is_slow(at, time_ms);
                self.pull.to(place, slow);
            } else {
                self.pull.go(place);
            }
        }
        figure_state(self.pull.figure(), self.pull.caught(), self.pull.hints())
    }

    fn data(&self) -> Option<StrokeData> {
        Some(self.pull.figure().store(self.taken.as_stroke()?))
    }

    /// The ink of the figure as it is now, exactly what [`Grip::end`] would commit, in the layout of
    /// [`crate::session::StrokeSession::add`] as a reset with everything in the tail.
    pub fn outline(&self) -> Vec<f32> {
        self.data().map_or_else(Vec::new, |data| stroke::build_contours(&data).to_wire())
    }

    /// Lets go and stores the figure as one undo step. Returns the dirty area, empty when nothing is different or the
    /// element is not the one any more that was taken hold of.
    pub fn end(&mut self) -> Rect {
        let (Some(old), Some(new)) = (self.taken.as_stroke(), self.data()) else {
            return Rect::EMPTY;
        };
        if new == *old.data() {
            return Rect::EMPTY;
        }
        self.page.mutate(|state| {
            let place = state.index_of(self.id).filter(|i| Arc::ptr_eq(&state.elements[*i], &self.taken));
            let Some(index) = place.filter(|_| !state.read_only) else {
                return Rect::EMPTY;
            };
            let new = Stroke::new(new);
            let dirty = old.bounds().union(&new.bounds()).inflate(DIRTY_MARGIN);
            let mut elements = state.elements.clone();
            elements.set(index, Arc::new(Element::Stroke(new)));
            state.commit(elements);
            state.only_ink = true;
            dirty
        })
    }
}

#[cfg(test)]
mod tests;
