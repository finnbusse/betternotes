//! Opens a plot that lies on the page, and exchanges what has been changed in it
//! (`NativeEngine.plotAt`, `plotLift`, `plotDrop`, `plotReplace`).
//!
//! While a plot is open its strokes stay on the page, where they are saved, searched and undone as
//! ever; a tile can leave them out ([`crate::render::RENDER_SKIP_LIFTED`]), so that a preview takes
//! their place. At the end the drawing it was and the drawing it shall be are compared part by part:
//! what is the same keeps its ink with everything that has been rubbed out of it.

use std::collections::HashMap;
use std::sync::Arc;

use super::draw::{parts, Part};
use super::ink::{find, Found, Wanted};
use super::link::Link;
use super::memory;
use super::read::Axes;
use super::slider::Slider;
use super::spec::{Frame, Function, Graph, Key, Kind, Mark, Name, Shown, Spec};
use crate::error::{EngineError, Result};
use crate::geom::{dvec2, DVec2, Rect, Vec2};
use crate::model::{Element, ElementList, Stroke, StrokeData, STROKE_EXACT_COLOR};
use crate::page::{Page, PageState, PageView, DIRTY_MARGIN};

/// Two drawings are the same when no point is farther from its counterpart than this, in pt, ...
const SAME: f64 = 0.02;
/// ... and no line wider or narrower by more than this share.
const SAME_WIDTH: f32 = 0.01;

impl Page {
    /// The plot with a graph or cross no farther than `reach` from `place` or, when it has none of
    /// them, with such an axis: its description ([`super`]) and its axes. Without a `place` the one
    /// whose two axes are selected. `None` when there is none, when it does not remember what it
    /// shows, or when its ink says something else.
    pub fn plot_at(&self, place: Option<Vec2>, reach: f64) -> Option<(String, Axes)> {
        let Found { spec, .. } = found_at(&self.view(), place, reach)?;
        Some((spec.text(), axes_of(&spec)))
    }

    /// Opens the plot that [`Page::plot_at`] finds: its strokes stay on the page, but a tile can leave
    /// them out. A plot that was open is closed. Returns the area to be drawn again, `None` when there
    /// is no plot or the page is read-only; nothing changes then.
    pub fn lift_plot(&self, place: Option<Vec2>, reach: f64) -> Option<Rect> {
        let view = self.view();
        if self.is_read_only() {
            return None;
        }
        let found = found_at(&view, place, reach)?;
        let ids = found.strokes.iter().map(|(i, _)| view.elements[*i].id()).collect();
        Some(self.mutate(|state| state.set_lifted(ids)))
    }

    /// Closes the open plot without a change. Returns the area to be drawn again.
    pub fn drop_plot(&self) -> Rect {
        self.mutate(|state| state.set_lifted(Vec::new()))
    }

    /// Closes the open plot and makes it what `description` says, as one undo step. Parts that are
    /// drawn as before keep their strokes with all that has been rubbed out of them, others are drawn
    /// anew in the place of the old ones. Nothing is selected afterwards. Returns the number of
    /// strokes the plot has, 0 when nothing is different from [`Page::plot_at`], and the area to be
    /// drawn again.
    ///
    /// When the page has changed in the meantime so that the plot is not to be found any more, all
    /// strokes that were lifted go and the plot is drawn whole. Only one with letters stays away when none
    /// of its strokes is left: it was taken away while a slider was pulled. Fails when no plot is open, or
    /// when the description is faulty or has no axes; the plot stays open then.
    pub fn replace_plot(&self, description: &str, created_ms: i64) -> Result<(usize, Rect)> {
        let new = Spec::parse(description)?;
        if new.axes.is_none() {
            return Err(EngineError::arg("a plot is replaced by one with axes"));
        }
        new.check_values()?;
        // All of this is worked out beside the page, so that a pen on it never waits.
        loop {
            let view = self.view();
            if view.lifted.is_empty() {
                return Err(EngineError::arg("no plot is open"));
            }
            let change = change(&view, &new, created_ms)?;
            let is_same =
                |state: &PageState| state.elements.len() == view.elements.len() && state.elements.iter().zip(&view.elements).all(|(a, b)| Arc::ptr_eq(a, b));
            if let Some(result) = self.mutate(|state| is_same(state).then(|| state.replace_plot(change))) {
                return Ok(result);
            }
        }
    }
}

impl PageState {
    fn replace_plot(&mut self, change: Option<Change>) -> (usize, Rect) {
        let mut dirty = self.set_lifted(Vec::new());
        let Some(Change { elements, count, area }) = change.filter(|_| !self.read_only) else {
            return (0, dirty);
        };
        let elements = elements.into_iter().map(|element| match element {
            Placed::Old(element) => element,
            Placed::New(data) => {
                let id = if data.id == 0 { self.alloc_id() } else { data.id };
                Arc::new(Element::Stroke(Stroke::new(StrokeData { id, ..data })))
            }
        });
        let elements: ElementList = elements.collect();
        self.commit(elements);
        dirty.extend(&area.inflate(DIRTY_MARGIN));
        dirty.extend(&self.set_selection(Vec::new()));
        (count, dirty)
    }
}

fn found_at(view: &PageView, place: Option<Vec2>, reach: f64) -> Option<Found> {
    match place {
        Some(p) => find(view, &Wanted::At(dvec2(f64::from(p.x), f64::from(p.y)), reach)),
        None => find(view, &Wanted::Among(&|id| view.is_selected(id))),
    }
}

fn axes_of(spec: &Spec) -> Axes {
    let frame = &spec.frame;
    let (from, to) = (frame.on_page(dvec2(frame.left, frame.top)).rounded(), frame.on_page(dvec2(frame.right, frame.bottom)).rounded());
    Axes {
        origin: frame.origin.rounded(),
        tick: dvec2(frame.tick.x * frame.stretch.x, frame.tick.y * frame.stretch.y).rounded(),
        unit_x: Some(frame.unit.x),
        unit_y: Some(frame.unit.y),
        area: Rect { l: from.x, t: from.y, r: to.x, b: to.y },
        functions: spec.graphs.iter().filter(|graph| graph.shown.kind == Kind::Graph).count(),
    }
}

/// The page after a change.
struct Change {
    elements: Vec<Placed>,
    /// How many strokes the plot has.
    count: usize,
    /// Everything that is drawn differently.
    area: Rect,
}

enum Placed {
    Old(Arc<Element>),
    /// A stroke of the plot; a new one has the id 0.
    New(StrokeData),
}

/// A place in the order of the elements: at the old element with this number, in its place (0), instead
/// of it (1) or above it (2), and which one it is there.
type Place = (usize, u8, usize);

/// Makes the lifted plot on the page what `new` says. `None` when that is what it is, and when nothing
/// is left of one with letters.
fn change(view: &PageView, new: &Spec, created_ms: i64) -> Result<Option<Change>> {
    let drawn = parts(new)?;
    let mut plot = Exchange { new, drawn, created_ms, strokes: Vec::new(), last: (view.elements.len(), 1) };
    let found = find(view, &Wanted::Among(&|id| view.is_lifted(id)));
    let gone: Vec<usize> = match found {
        Some(found) => {
            if !plot.compare(&found, &view.elements)? {
                return Ok(None);
            }
            // A slider that was lifted and is none any more would be there twice.
            let is_own = |stroke: &Stroke| Link::of(stroke.data()).is_some_and(|link| new.sliders.iter().any(|slider| slider.letter == link.letter));
            let left = view.elements.iter().enumerate().filter(|(_, e)| view.is_lifted(e.id()) && e.as_stroke().is_some_and(is_own)).map(|(i, _)| i);
            left.chain(found.strokes.iter().map(|(i, _)| *i)).collect()
        }
        None => {
            let lifted: Vec<usize> = view.elements.iter().enumerate().filter(|(_, e)| view.is_lifted(e.id())).map(|(i, _)| i).collect();
            if lifted.is_empty() && !new.letters.is_empty() {
                return Ok(None);
            }
            plot.last = (lifted.first().copied().unwrap_or(view.elements.len()), 1);
            let keys: Vec<Key> = plot.drawn.iter().map(|part| part.key).collect();
            keys.into_iter().for_each(|key| plot.draw(key, None));
            lifted
        }
    };
    Ok(Some(plot.finish(&view.elements, &gone)))
}

/// The strokes of a plot while they are exchanged.
struct Exchange<'a> {
    new: &'a Spec,
    /// The parts of `new` without what is rubbed out in it.
    drawn: Vec<Part>,
    created_ms: i64,
    strokes: Vec<(Place, Key, StrokeData)>,
    /// Where the part before ends.
    last: (usize, u8),
}

impl Exchange<'_> {
    /// Draws a part in the place of the old one or, when there was none, above the part before.
    fn draw(&mut self, key: Key, lowest: Option<usize>) {
        if let Some(lowest) = lowest {
            self.last = (lowest, 1);
        }
        let strokes = self.drawn.iter().find(|part| part.key == key).map(|part| part.strokes.clone());
        for data in strokes.unwrap_or_default() {
            let place = (self.last.0, self.last.1, self.strokes.len());
            self.strokes.push((place, key, StrokeData { id: 0, created_ms: self.created_ms, ..data }));
        }
    }

    /// Decides for every part whether it keeps its ink. Returns false when nothing has changed at all.
    fn compare(&mut self, found: &Found, elements: &ElementList) -> Result<bool> {
        let (old, new) = (whole(&found.spec), whole(self.new));
        let (before, after) = (parts(&old)?, parts(&new)?);
        let part_of = |parts: &[Part], key: Key| parts.iter().position(|part| part.key == key);
        let partners = Partners::new(&old, &new);
        let is_same = |key: Key| {
            // Something of a slider that is no longer said to be rubbed out comes back.
            if key.slider().is_some() && found.spec.is_rubbed_out(key) != self.new.is_rubbed_out(key) {
                return None;
            }
            let earlier = partners.of(key)?;
            let (a, b) = (&before[part_of(&before, earlier)?], &after[part_of(&after, key)?]);
            (is_same_part((&old, a), (&new, b))).then_some(earlier)
        };
        let is_nothing_new = before.len() == after.len()
            && after.iter().all(|part| is_same(part.key) == Some(part.key))
            && is_same_meaning(&old, &new)
            && after.iter().all(|part| look(&old, part.key) == look(&new, part.key));
        if is_nothing_new {
            return Ok(false);
        }

        let mut ink: HashMap<Key, Vec<usize>> = HashMap::new();
        for (i, key) in &found.strokes {
            ink.entry(*key).or_default().push(*i);
        }
        for part in &after {
            let of = |key: Key| ink.get(&key).map_or(&[][..], |strokes| &strokes[..]);
            match is_same(part.key).filter(|earlier| !found.moved.contains(earlier)) {
                Some(earlier) => {
                    let (was, is) = (look(&old, earlier), look(&new, part.key));
                    for i in of(earlier) {
                        let data =
                            elements[*i].as_stroke().map(|stroke| stroke.data().clone()).ok_or_else(|| EngineError::arg("a plot consists of strokes"))?;
                        self.strokes.push(((*i, 0, 0), part.key, recoloured(data, was, is)));
                        self.last = (*i, 2);
                    }
                }
                None => self.draw(part.key, partners.of(part.key).and_then(|earlier| of(earlier).first().copied())),
            }
        }
        Ok(true)
    }

    /// Writes into all strokes what the plot shows now, and puts them in their places.
    fn finish(mut self, elements: &ElementList, gone: &[usize]) -> Change {
        self.strokes.sort_by_key(|(place, ..)| *place);
        memory::remember(self.new, self.strokes.iter_mut().map(|(_, key, data)| (*key, data)));
        let mut area = gone.iter().fold(Rect::EMPTY, |area, i| area.union(&elements[*i].bounds()));
        let count = self.strokes.len();
        let mut order: Vec<(Place, Placed)> = Vec::with_capacity(elements.len() + count);
        let is_gone: std::collections::HashSet<usize> = gone.iter().copied().collect();
        order.extend(elements.iter().enumerate().filter(|(i, _)| !is_gone.contains(i)).map(|(i, element)| ((i, 0, 0), Placed::Old(element.clone()))));
        for (place, _, data) in self.strokes {
            let radius = 0.5 * data.width;
            area.extend(&Rect::from_points(data.samples.iter().map(|s| s.pos())).inflate(radius));
            order.push((place, Placed::New(data)));
        }
        order.sort_by_key(|(place, _)| *place);
        Change { elements: order.into_iter().map(|(_, element)| element).collect(), count, area }
    }
}

/// The plot as it would be if nothing had been rubbed out.
fn whole(spec: &Spec) -> Spec {
    let graphs = spec.graphs.iter().map(|graph| Graph { gaps: Vec::new(), ..graph.clone() }).collect();
    let sliders = spec.sliders.iter().map(|slider| Slider { gaps: Vec::new(), ..slider.clone() }).collect();
    Spec { graphs, sliders, without: Vec::new(), ..spec.clone() }
}

/// For each graph and cross of the new plot the one it was.
struct Partners {
    graphs: Vec<Option<usize>>,
    marks: Vec<Option<usize>>,
}

impl Partners {
    fn new(old: &Spec, new: &Spec) -> Partners {
        let graph = |a: &Graph, b: &Graph| {
            [is_same_text(&a.shown, &b.shown), is_same_function((&a.shown, &a.function), (&b.shown, &b.function)), a.shown.kind == b.shown.kind]
        };
        let mark = |a: &Mark, b: &Mark| [is_same_text(&a.shown, &b.shown) && a.x == b.x, is_same_mark(a, b), a.shown.kind == b.shown.kind];
        Partners { graphs: pairs(&old.graphs, &new.graphs, graph), marks: pairs(&old.marks, &new.marks, mark) }
    }

    fn of(&self, key: Key) -> Option<Key> {
        match key {
            Key::Curve(i) => self.graphs[i].map(Key::Curve),
            Key::Mark(i) => self.marks[i].map(Key::Mark),
            other => Some(other),
        }
    }
}

/// Finds for each of `new` its counterpart: first what is written the same with letters, whatever they
/// stand for, then what is the same, then in order what is alike.
fn pairs<T>(old: &[T], new: &[T], compare: impl Fn(&T, &T) -> [bool; 3]) -> Vec<Option<usize>> {
    let mut is_free = vec![true; old.len()];
    let mut found = vec![None; new.len()];
    for likeness in 0..3 {
        for (item, partner) in new.iter().zip(&mut found).filter(|(_, partner)| partner.is_none()) {
            let fits = |i: &usize| is_free[*i] && compare(&old[*i], item)[likeness];
            *partner = (0..old.len()).find(fits);
            if let Some(i) = *partner {
                is_free[i] = false;
            }
        }
    }
    found
}

fn is_close(a: DVec2, b: DVec2) -> bool {
    a.distance(b) <= SAME
}

fn is_same_width(a: f32, b: f32) -> bool {
    (a - b).abs() <= SAME_WIDTH * a.max(b)
}

fn is_same_unit(a: f64, b: f64) -> bool {
    (a - b).abs() <= 1e-9 * a.abs().max(b.abs())
}

/// Whether a plot in one of the frames looks as in the other.
fn is_same_frame(a: &Frame, b: &Frame) -> bool {
    let places = |frame: &Frame| {
        let size = dvec2(frame.right - frame.left, frame.bottom - frame.top);
        let last_tick = dvec2(size.x / frame.tick.x, size.y / frame.tick.y);
        let ends = [dvec2(0.0, 0.0), dvec2(frame.left, frame.top), dvec2(frame.right, frame.bottom)].map(|p| frame.on_page(p));
        (ends, last_tick, dvec2(size.x * frame.stretch.x, size.y * frame.stretch.y))
    };
    let ((ends, ticks, size), (other_ends, other_ticks, other_size)) = (places(a), places(b));
    // A tick that is a little longer moves the last one by as much as this share of the whole size.
    let share = dvec2(size.x * (ticks.x / other_ticks.x - 1.0), size.y * (ticks.y / other_ticks.y - 1.0));
    ends.iter().zip(&other_ends).all(|(p, q)| is_close(*p, *q))
        && is_close(size, other_size)
        && share.length() <= SAME
        && is_same_unit(a.unit.x, b.unit.x)
        && is_same_unit(a.unit.y, b.unit.y)
}

/// Whether both are written the same with letters in them.
fn is_same_text(a: &Shown, b: &Shown) -> bool {
    !a.letters.is_empty() && a.kind == b.kind && a.term == b.term && a.place == b.place
}

/// Whether both mean the same as terms: one with letters means something else with other letters, even
/// when these have the same values now.
fn is_same_term(a: (&str, bool), b: (&str, bool)) -> bool {
    a.0 == b.0 || !a.1 && !b.1
}

/// Whether both sliders look the same but for what has been rubbed out.
fn is_same_slider(a: &Slider, b: &Slider) -> bool {
    let (p, q) = (a.frame(), b.frame());
    let ends = |frame: &Frame| [dvec2(0.0, 0.0), dvec2(frame.left, frame.top), dvec2(frame.right, frame.bottom)].map(|p| frame.on_page(p));
    a.letter == b.letter
        && (a.from, a.to) == (b.from, b.to)
        && is_same_unit(a.unit, b.unit)
        && a.ink.argb == b.ink.argb
        && ends(&p).iter().zip(&ends(&q)).all(|(p, q)| is_close(*p, *q))
}

fn is_same_function(a: (&Shown, &Function), b: (&Shown, &Function)) -> bool {
    a.0.kind == b.0.kind && (a.0 == b.0 || a.1.term == b.1.term)
}

fn is_same_mark(a: &Mark, b: &Mark) -> bool {
    is_same_function((&a.shown, &a.function), (&b.shown, &b.function)) && a.x == b.x
}

fn is_same_name(a: &Name, b: &Name) -> bool {
    a.letter == b.letter && (a.text == b.text || a.term == b.term)
}

/// Whether both parts are the same drawing, whatever their colours are.
fn is_same_part((old, a): (&Spec, &Part), (new, b): (&Spec, &Part)) -> bool {
    if let (Key::Curve(i), Key::Curve(j)) = (a.key, b.key) {
        let (graph, other) = (&old.graphs[i], &new.graphs[j]);
        let is_same_line = graph.dashed == other.dashed && is_same_width(graph.ink.width, other.ink.width);
        if is_same_line && is_same_function((&graph.shown, &graph.function), (&other.shown, &other.function)) && is_same_frame(&old.frame, &new.frame) {
            return true;
        }
    }
    a.strokes.len() == b.strokes.len() && a.strokes.iter().zip(&b.strokes).all(|(a, b)| is_same_stroke(a, b))
}

fn is_same_stroke(a: &StrokeData, b: &StrokeData) -> bool {
    let points = |stroke: &StrokeData| -> Vec<Vec2> {
        match &stroke.shape {
            Some(shape) => shape.points.clone(),
            None => stroke.samples.iter().map(|s| s.pos()).collect(),
        }
    };
    let (p, q) = (points(a), points(b));
    is_same_width(a.width, b.width) && p.len() == q.len() && p.iter().zip(&q).all(|(p, q)| f64::from(p.distance(*q)) <= SAME)
}

/// Whether both plots say the same, apart from what can be seen.
fn is_same_meaning(old: &Spec, new: &Spec) -> bool {
    let pairs = old.graphs.iter().zip(&new.graphs);
    let is_same_shown = |a: &Shown, b: &Shown| is_same_term((&a.term, !a.letters.is_empty()), (&b.term, !b.letters.is_empty()));
    is_same_frame(&old.frame, &new.frame)
        && old.decimal == new.decimal
        && old.graphs.len() == new.graphs.len()
        && pairs.clone().all(|(a, b)| a.dashed == b.dashed && a.ink.argb == b.ink.argb && is_same_function((&a.shown, &a.function), (&b.shown, &b.function)))
        && old.marks.len() == new.marks.len()
        && old.marks.iter().zip(&new.marks).all(|(a, b)| is_same_mark(a, b))
        && old.names.len() == new.names.len()
        && old.names.iter().zip(&new.names).all(|(a, b)| is_same_name(a, b))
        && old.letters.len() == new.letters.len()
        && old.letters.iter().all(|value| new.letters.contains(value))
        && pairs.clone().all(|(a, b)| is_same_shown(&a.shown, &b.shown))
        && old.marks.iter().zip(&new.marks).all(|(a, b)| is_same_shown(&a.shown, &b.shown))
        && old.names.iter().zip(&new.names).all(|(a, b)| is_same_term((&a.text, !a.letters.is_empty()), (&b.text, !b.letters.is_empty())))
        && old.sliders.len() == new.sliders.len()
        && old.sliders.iter().all(|slider| new.sliders.iter().any(|other| is_same_slider(slider, other)))
}

/// The colour of a part, and whether it is the same on every ground.
fn look(spec: &Spec, key: Key) -> (u32, bool) {
    let argb = match key {
        Key::Curve(i) => Some(spec.graphs[i].ink.argb),
        Key::Mark(i) => spec.marks[i].ink.map(|ink| ink.argb),
        Key::Name(letter) => spec.names.iter().find(|name| name.letter == letter).map(|name| name.argb),
        _ if key.slider().is_some() => spec.sliders.iter().find(|slider| Some(slider.letter) == key.slider()).map(|slider| slider.ink.argb),
        _ => spec.axes.map(|ink| ink.argb),
    };
    (argb.unwrap_or_default(), spec.exact)
}

/// The stroke with what has changed between both looks. What the user has given another colour than
/// the rest of its part keeps that as long as the part keeps its own.
fn recoloured(data: StrokeData, was: (u32, bool), is: (u32, bool)) -> StrokeData {
    let argb = if was.0 == is.0 { data.argb } else { is.0 };
    let flags = match (was.1 == is.1, is.1) {
        (true, _) => data.flags,
        (_, true) => data.flags | STROKE_EXACT_COLOR,
        (_, false) => data.flags & !STROKE_EXACT_COLOR,
    };
    StrokeData { argb, flags, ..data }
}
