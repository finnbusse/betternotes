//! Finds the plot that ink on a page belongs to, and what of it is left.
//!
//! The ink itself says what it shows ([`super::memory`]), two arrows that cross say where it is and
//! how far it has been stretched. With that the plot is drawn once more, unseen, and every line on the
//! page is compared with it: it belongs to the part on which it lies. So nothing is guessed. A curve
//! that has been moved away from its axes is no plot any more, and what nothing is left of has been
//! rubbed out. Its sliders lie anywhere on the page, [`super::knobs`] has found them already.

use std::collections::HashSet;

use super::axes::{self, Scale};
use super::digits;
use super::expr::Term;
use super::draw::{parts, Part, NAME_WIDTH};
use super::knobs::Knob;
use super::link::is_linked;
use super::memory::{self, carries, spec_of, Index};
use super::places::name_places;
use super::read::Span;
use super::slider::Slider;
use super::special;
use super::spec::{Frame, Ink, Key, Kind, Name, Side, Spec};
use crate::geom::{dvec2, DVec2, Rect, Vec2};
use crate::model::{ElementList, ShapeKind, Stroke, StrokeData, STROKE_CUT_END, STROKE_CUT_START, STROKE_EXACT_COLOR};
use crate::page::PageView;

/// A line belongs to a part of the plot when it is nowhere farther away from it than this, in pt, ...
pub(super) const CLOSE: f64 = 0.6;
/// ... at so many places at most, one per so many pt.
const LOOKS: usize = 24;
const LOOK_STEP: f64 = 0.5;
/// How much farther away a part counts whose lines have another width or colour, or on which other ink
/// lies already: two graphs may touch each other or be the same.
const OTHER_WIDTH: f64 = 0.3;
const OTHER_COLOUR: f64 = 0.05;
const TAKEN: f64 = 0.8;
/// How far the axes may be from what is remembered about them, in pt.
const FRAME_SLACK: f64 = 0.3;
/// Axes that differ by less from their old length have not been stretched: their ends are rounded.
pub(super) const ROUNDED: f64 = 0.04;
/// How far around the axes something of the plot may be, in pt: the names of its graphs.
pub(super) const AROUND: f64 = 22.0;
/// More ink than this that remembers the plot but lies beside it is a graph that has been moved, in pt.
pub(super) const STRAY: f64 = 40.0;
/// Pieces of a graph that are shorter are not missed, in pt, ...
const LEAST_GAP: f64 = 0.3;
/// ... and the ends of what is there are as exact as this.
const END_SLACK: f64 = 0.12;
/// How far a gap goes beyond a line that is gone altogether, in pt: its ends are rounded.
const GAP_MORE: f64 = 0.02;
/// A gap at the end of a line goes on beyond it when it is so much of the line, or ends so close to the
/// y axis, a cross or a place worth a name, in pt: then all on that side was to go.
const GAP_SHARE: f64 = 1.0 / 3.0;
const GAP_REACH: f64 = 3.0;
/// Dots of the axis among which such places are looked for, for every pt.
const PLACE_STEPS: f64 = 2.0;
/// Lines with so few points may have lost all their words to an eraser.
const CUT_POINTS: usize = 4;
/// Half of the gap that stands for a ring that has been rubbed out, in pt.
const RING_GAP: f64 = 0.01;
/// Crossing arrows that are looked at, and systems that are drawn, at most.
const MAX_CROSSINGS: usize = 1 << 20;
const MAX_SYSTEMS: usize = 12;

/// Which plot is looked for.
pub(super) enum Wanted<'a> {
    /// The one with a slider whose ring, name or value is at this place, or with a curve no farther
    /// from it than that, or without any curve with an axis.
    At(DVec2, f64),
    /// The one with both of its arrows among these elements.
    Among(&'a dyn Fn(u64) -> bool),
}

/// A plot on the page.
pub(super) struct Found {
    /// What it shows, where it is and in the colours it has now. Graphs and crosses of which nothing is
    /// left are left out; what else has been rubbed out is in the gaps and in `without`.
    pub spec: Spec,
    /// Its strokes from the bottom to the top: their places on the page and the parts of `spec` they
    /// belong to.
    pub strokes: Vec<(usize, Key)>,
    /// Parts that do not lie where `spec` draws them.
    pub moved: HashSet<Key>,
}

/// A line with the way along it.
pub(super) struct Track {
    pub points: Vec<DVec2>,
    /// The length up to each point.
    at: Vec<f64>,
    /// Whether x only grows, as on every graph.
    grows: bool,
}

impl Track {
    pub fn new(points: Vec<DVec2>) -> Track {
        let mut length = 0.0;
        let mut at = vec![0.0];
        at.extend(points.windows(2).map(|w| {
            length += w[0].distance(w[1]);
            length
        }));
        let grows = points.windows(2).all(|w| w[0].x <= w[1].x);
        Track { points, at, grows }
    }

    pub fn length(&self) -> f64 {
        self.at[self.at.len() - 1]
    }

    /// The nearest place no farther than `limit` from `p`: the distance and the way to it.
    pub fn nearest(&self, p: DVec2, limit: f64) -> Option<(f64, f64)> {
        let (first, last) = if self.grows {
            (self.points.partition_point(|q| q.x < p.x - limit), self.points.partition_point(|q| q.x <= p.x + limit))
        } else {
            (0, self.points.len())
        };
        let mut best: Option<(f64, f64)> = None;
        for i in first.saturating_sub(1)..last.min(self.points.len() - 1) {
            let (a, way) = (self.points[i], self.points[i + 1] - self.points[i]);
            let t = ((p - a).dot(way) / way.dot(way)).clamp(0.0, 1.0);
            let t = if t.is_nan() { 0.0 } else { t };
            let distance = p.distance(a + way * t);
            if distance <= limit && best.is_none_or(|(least, _)| distance < least) {
                best = Some((distance, self.at[i] + t * (self.at[i + 1] - self.at[i])));
            }
        }
        best
    }

    /// The place at a way along the line.
    fn point_at(&self, s: f64) -> DVec2 {
        let i = self.at.partition_point(|at| *at < s).clamp(1, self.at.len() - 1);
        let (from, to) = (self.at[i - 1], self.at[i]);
        let t = if to > from { ((s - from) / (to - from)).clamp(0.0, 1.0) } else { 1.0 };
        self.points[i - 1].lerp(self.points[i], t)
    }

    /// x at a way along the line.
    pub fn x_at(&self, s: f64) -> f64 {
        self.point_at(s).x
    }
}

/// Some lines on which ink may lie, and the part they are.
struct Target {
    key: Key,
    lines: Vec<Track>,
    bounds: Rect,
    ink: Ink,
    /// Which ring of a graph it is.
    ring: Option<usize>,
    /// A place where the part could be, but is not drawn.
    elsewhere: bool,
}

impl Target {
    fn new(key: Key, lines: Vec<Vec<DVec2>>, ink: Ink) -> Option<Target> {
        let lines: Vec<Track> = lines.into_iter().filter(|line| line.len() > 1).map(Track::new).collect();
        let bounds = Rect::from_points(lines.iter().flat_map(|line| &line.points).map(|p| p.rounded()));
        (!lines.is_empty()).then_some(Target { key, lines, bounds, ink, ring: None, elsewhere: false })
    }

    /// The nearest place of its lines: the distance, the line, and the way along that.
    fn nearest(&self, p: DVec2, limit: f64) -> Option<(f64, usize, f64)> {
        let near = |(i, line): (usize, &Track)| line.nearest(p, limit).map(|(distance, s)| (distance, i, s));
        self.lines.iter().enumerate().filter_map(near).min_by(|a, b| a.0.total_cmp(&b.0))
    }

    /// How far the ink is from its lines at most, `None` beyond `limit`.
    fn distance(&self, ink: &Line, limit: f64) -> Option<f64> {
        let grown = self.bounds.inflate(limit as f32 + 0.01);
        let is_inside = |p: &DVec2| (grown.l..=grown.r).contains(&(p.x as f32)) && (grown.t..=grown.b).contains(&(p.y as f32));
        if !ink.looks.iter().all(is_inside) {
            return None;
        }
        ink.looks.iter().try_fold(0.0f64, |most, p| Some(most.max(self.nearest(*p, limit)?.0)))
    }

    /// The stretch of its lines on which the ink lies: the line, from and to.
    fn stretch(&self, ink: &Line) -> Option<Stretch> {
        let places: Vec<(usize, f64)> = ink.looks.iter().filter_map(|p| self.nearest(*p, 2.0 * CLOSE)).map(|(_, line, s)| (line, s)).collect();
        let line = places.get(places.len() / 2)?.0;
        let along = places.iter().filter(|(i, _)| *i == line).map(|(_, s)| *s);
        let (from, to) = along.fold((f64::INFINITY, f64::NEG_INFINITY), |(from, to), s| (from.min(s), to.max(s)));
        Some(Stretch { line, from, to })
    }
}

/// A piece of one of the lines of a graph.
#[derive(Clone, Copy, Debug, PartialEq)]
pub(super) struct Stretch {
    pub line: usize,
    pub from: f64,
    pub to: f64,
}

/// A stroke on the page.
struct Line<'a> {
    /// Its place on the page.
    index: usize,
    stroke: &'a StrokeData,
    length: f64,
    /// Places along it at which it is compared.
    looks: Vec<DVec2>,
    /// The texts to which it may belong.
    texts: Vec<usize>,
}

fn wide(p: Vec2) -> DVec2 {
    dvec2(f64::from(p.x), f64::from(p.y))
}

pub(super) fn points(stroke: &StrokeData) -> Vec<DVec2> {
    stroke.samples.iter().map(|s| wide(s.pos())).collect()
}

impl<'a> Line<'a> {
    fn is_in(&self, area: &Rect) -> bool {
        self.looks.iter().all(|p| area.contains(p.rounded()))
    }

    fn new(index: usize, stroke: &'a StrokeData) -> Line<'a> {
        let track = Track::new(points(stroke));
        let length = track.length();
        let count = ((length / LOOK_STEP) as usize + 2).min(LOOKS);
        let mut looks = Vec::with_capacity(count);
        let mut i = 1;
        for n in 0..count {
            let s = length * n as f64 / (count - 1) as f64;
            while i + 1 < track.at.len() && track.at[i] < s {
                i += 1;
            }
            let Some(to) = track.points.get(i) else {
                looks.push(track.points[0]);
                break;
            };
            let (from, step) = (track.points[i - 1], track.at[i] - track.at[i - 1]);
            looks.push(if step > 0.0 { from.lerp(*to, ((s - track.at[i - 1]) / step).clamp(0.0, 1.0)) } else { *to });
        }
        Line { index, stroke, length, looks, texts: Vec::new() }
    }

    /// Whether it may be a part of the plot with this text, whose words it should carry.
    fn is_of(&self, text: usize) -> bool {
        self.texts.contains(&text)
    }

    /// Whether so little is left of it that an eraser may have taken all its words.
    fn is_scrap(&self) -> bool {
        self.stroke.samples.len() <= CUT_POINTS && self.stroke.flags & (STROKE_CUT_START | STROKE_CUT_END) != 0
    }
}

/// Two arrows that cross like axes.
#[derive(Clone, Copy)]
pub(super) struct Crossing {
    /// The places of the arrows on the page.
    pub x: usize,
    pub y: usize,
    origin: DVec2,
    left: f64,
    top: f64,
    right: f64,
    bottom: f64,
}

impl Crossing {
    pub fn area(&self, around: f64) -> Rect {
        Rect { l: (self.left - around) as f32, t: (self.top - around) as f32, r: (self.right + around) as f32, b: (self.bottom + around) as f32 }
    }

    /// Whether the line from `a` to `b` stands across one of the axes, with its middle on it.
    fn has_tick(&self, a: DVec2, b: DVec2) -> bool {
        let (middle, way) = (a.lerp(b, 0.5), b - a);
        let is_across = |off: f64, along: f64| off.abs() <= FRAME_SLACK && along.abs() <= FRAME_SLACK;
        let off = middle - self.origin;
        self.area(0.0).contains(middle.rounded()) && (is_across(off.y, way.x) || is_across(off.x, way.y))
    }

    /// `frame`, which has its origin at 0, in these axes. `None` when they are not its own.
    pub fn frame(&self, frame: &Frame) -> Option<Frame> {
        let stretch = |now: f64, before: f64| if (now - before).abs() <= ROUNDED { 1.0 } else { now / before };
        let stretch = dvec2(stretch(self.right - self.left, frame.right - frame.left), stretch(self.bottom - self.top, frame.bottom - frame.top));
        let placed = Frame { origin: self.origin, stretch, ..*frame };
        let (from, to) = (placed.on_page(dvec2(frame.left, frame.top)), placed.on_page(dvec2(frame.right, frame.bottom)));
        let off = [from.x - self.left, from.y - self.top, to.x - self.right, to.y - self.bottom];
        off.iter().all(|off| off.abs() <= FRAME_SLACK).then_some(placed)
    }

    /// The plot `spec`, which has its origin at 0, in these axes. `None` when they are not its own.
    fn place(&self, spec: &Spec) -> Option<Spec> {
        let placed = self.frame(&spec.frame)?;
        // The widths remembered are those from before it was stretched, as all lengths are.
        let mut spec = Spec { frame: placed, ..spec.clone() };
        for slider in &mut spec.sliders {
            slider.origin = placed.on_page(slider.origin);
            slider.stretch = dvec2(slider.stretch.x * placed.stretch.x, slider.stretch.y * placed.stretch.y);
            slider.ink.width *= placed.scale() as f32;
        }
        let inks = spec.graphs.iter_mut().map(|graph| &mut graph.ink).chain(spec.marks.iter_mut().filter_map(|mark| mark.ink.as_mut()));
        inks.chain(&mut spec.axes).for_each(|ink| ink.width *= placed.scale() as f32);
        Some(spec)
    }
}

/// All arrows on the page that cross like axes. `None` when there are too many.
pub(super) fn crossings(strokes: &[(usize, &StrokeData)]) -> Option<Vec<Crossing>> {
    let arrows = strokes.iter().filter_map(|(i, stroke)| {
        let (from, to) = stroke.shape.as_ref().filter(|shape| shape.kind == ShapeKind::Arrow)?.ends()?;
        Some((*i, from, to))
    });
    let (mut across, mut up) = (Vec::new(), Vec::new());
    for (i, from, to) in arrows {
        across.extend(Span::horizontal(from, to).filter(|span| span.to > span.from).map(|span| (i, span)));
        up.extend(Span::vertical(from, to).filter(|span| span.to < span.from).map(|span| (i, span)));
    }
    if across.len().saturating_mul(up.len()) > MAX_CROSSINGS {
        return None;
    }
    let pairs = across.iter().flat_map(|x| up.iter().map(move |y| (x, y)));
    let crossing = |((x, across), (y, up)): (&(usize, Span), &(usize, Span))| {
        let is_one = across.contains(up.at) && up.contains(across.at);
        is_one.then(|| Crossing { x: *x, y: *y, origin: dvec2(up.at, across.at), left: across.from, right: across.to, top: up.to, bottom: up.from })
    };
    Some(pairs.filter_map(crossing).collect())
}

/// Whether the stroke belongs to a plot that remembers what it shows: a line of it, a part of its sliders, one of the
/// arrows such lines lie between, or a tick on these.
pub(super) fn is_part(view: &PageView, stroke: &Stroke) -> bool {
    if carries(stroke) || is_linked(stroke) {
        return true;
    }
    let Some((from, to)) = stroke.shape.as_ref().and_then(|shape| shape.ends()) else {
        return false;
    };
    let strokes: Vec<(usize, &StrokeData)> = view.elements.iter().enumerate().filter_map(|(i, e)| Some((i, e.as_stroke()?.data()))).collect();
    let is_own = |axes: &Crossing| {
        axes.has_tick(wide(from), wide(to)) || [axes.x, axes.y].iter().any(|i| view.elements[*i].id() == stroke.id)
    };
    let crossings = crossings(&strokes).unwrap_or_default();
    crossings.iter().filter(|axes| is_own(axes)).any(|axes| {
        let area = axes.area(0.0);
        view.elements.iter().filter_map(|e| e.as_stroke()).any(|line| line.bounds().intersects(&area) && carries(line))
    })
}

/// Axes with the plot that is drawn in them, and the ink that lies on it.
struct System {
    axes: Crossing,
    /// The plot without its sliders: they lie anywhere on the page, and [`super::knobs`] finds them.
    spec: Spec,
    /// The sliders where they were when the plot was drawn.
    sliders: Vec<Slider>,
    /// The number of its text.
    text: usize,
    parts: Vec<Part>,
    targets: Vec<Target>,
    /// The line, the target on which it lies, and how far from it.
    lines: Vec<(usize, usize, f64)>,
    /// Length of all ink that lies on it.
    length: f64,
}

impl System {
    fn new(axes: Crossing, mut spec: Spec, text: usize, lines: &[Line]) -> Option<System> {
        let sliders = std::mem::take(&mut spec.sliders);
        let parts = parts(&spec).ok()?;
        let targets = targets(&parts);
        let mut system = System { axes, spec, sliders, text, parts, targets, lines: Vec::new(), length: 0.0 };
        system.assign(lines);
        Some(system)
    }

    fn limit(&self) -> f64 {
        CLOSE * self.spec.frame.scale().min(1.0)
    }

    /// Finds the part to which each line belongs.
    fn assign(&mut self, lines: &[Line]) {
        let area = self.axes.area(AROUND * self.spec.frame.scale().max(1.0));
        let mut taken: Vec<Vec<Stretch>> = self.targets.iter().map(|_| Vec::new()).collect();
        let mut left = Vec::new();
        for (i, line) in lines.iter().enumerate().filter(|(_, line)| line.is_in(&area) && line.is_of(self.text)) {
            match self.best(line, &mut taken) {
                Some((target, distance)) => self.lines.push((i, target, distance)),
                None => left.push(i),
            }
        }
        // Numbers and names that stand at another of their places: what else was there when they were
        // written is not remembered.
        if !left.is_empty() {
            let known = self.targets.len();
            self.targets.extend(other_places(&self.spec, &self.parts));
            for i in left {
                let distances =
                    self.targets[known..].iter().enumerate().filter_map(|(j, target)| Some((i, known + j, target.distance(&lines[i], self.limit())?)));
                self.lines.extend(distances.min_by(|a, b| a.2.total_cmp(&b.2)));
            }
            self.lines.sort_by_key(|(i, ..)| *i);
        }
        self.length = self.lines.iter().map(|(i, ..)| lines[*i].length).sum();
    }

    /// The target on which the line lies, and how far from it.
    fn best(&self, line: &Line, taken: &mut [Vec<Stretch>]) -> Option<(usize, f64)> {
        let score = |(j, target): (usize, &Target)| {
            let distance = target.distance(line, self.limit())?;
            let mut score = distance;
            if (line.stroke.width / target.ink.width - 1.0).abs() > 0.1 {
                score += OTHER_WIDTH;
            }
            if line.stroke.argb != target.ink.argb {
                score += OTHER_COLOUR;
            }
            if target.stretch(line).is_some_and(|here| overlap(&taken[j], here) > 0.5 * (here.to - here.from)) {
                score += TAKEN;
            }
            Some((j, distance, score))
        };
        let (j, distance, _) = self.targets.iter().enumerate().filter_map(score).min_by(|a, b| a.2.total_cmp(&b.2))?;
        taken[j].extend(self.targets[j].stretch(line));
        Some((j, distance))
    }

    /// Whether ink of this part is left.
    fn has(&self, wanted: Key) -> bool {
        self.lines.iter().any(|(_, target, _)| self.targets[*target].key == wanted)
    }

    /// Whether the plot shows this part when nothing has been rubbed out.
    fn is_drawn(&self, wanted: Key) -> bool {
        self.parts.iter().any(|part| part.key == wanted)
    }
}

/// How much of `here` is in `taken`.
fn overlap(taken: &[Stretch], here: Stretch) -> f64 {
    taken.iter().filter(|other| other.line == here.line).map(|other| (other.to.min(here.to) - other.from.max(here.from)).max(0.0)).sum()
}

/// Everything on which ink of the plot can lie.
fn targets(parts: &[Part]) -> Vec<Target> {
    let mut targets = Vec::new();
    for part in parts.iter().filter(|part| part.strokes.iter().all(|stroke| stroke.shape.is_none())) {
        let ink = |stroke: &StrokeData| Ink { argb: stroke.argb, width: stroke.width };
        if !matches!(part.key, Key::Curve(_)) {
            targets.extend(Target::new(part.key, part.strokes.iter().map(points).collect(), ink(&part.strokes[0])));
            continue;
        }
        let (curve, rings) = part.strokes.split_at(part.strokes.len() - part.rings.len());
        targets.extend(curve.first().and_then(|first| Target::new(part.key, part.lines.clone(), ink(first))));
        for (i, ring) in rings.iter().enumerate() {
            targets.extend(Target::new(part.key, vec![points(ring)], ink(ring)).map(|target| Target { ring: Some(i), ..target }));
        }
    }
    targets
}

/// All places where the numbers and the names of graphs may stand.
fn other_places(spec: &Spec, parts: &[Part]) -> Vec<Target> {
    let frame = &spec.frame;
    let height = axes::Layout::new(frame.tick).height;
    let mut targets = Vec::new();
    let mut add = |key: Key, text: &str, at: DVec2, height: f64, ink: Ink| {
        let lines = digits::write(text, at, height).iter().map(|line| line.iter().map(|p| frame.on_page(*p)).collect()).collect();
        targets.extend(Target::new(key, lines, ink).map(|target| Target { elsewhere: true, ..target }));
    };
    let ink = spec.axes.unwrap_or(Ink { argb: 0, width: 1.0 });
    for (side, unit) in [(Side::X, frame.unit.x), (Side::Y, frame.unit.y)] {
        for (k, text, places) in Scale::new(unit).map(|scale| axes::numbers(frame, side, scale, spec.decimal)).into_iter().flatten() {
            places.iter().for_each(|at| add(Key::Number(side, k), &text, *at, height, ink));
        }
    }
    let height = axes::NAME_SCALE * height;
    for name in &spec.names {
        let Some(curve) = graph_of(spec, name).and_then(|i| parts.iter().find(|part| part.key == Key::Curve(i))) else {
            continue;
        };
        if let Some(end) = curve.lines.last().and_then(|line| line.last()) {
            let end = dvec2((end.x - frame.origin.x) / frame.stretch.x, (end.y - frame.origin.y) / frame.stretch.y);
            let ink = Ink { argb: name.argb, width: NAME_WIDTH * frame.scale() as f32 };
            for at in name_places(end, digits::width(name.letter.text()) * height, height) {
                add(Key::Name(name.letter), name.letter.text(), at, height, ink);
            }
        }
    }
    targets
}

/// The graph that has this name.
fn graph_of(spec: &Spec, name: &Name) -> Option<usize> {
    let is_kind = |kind: Kind| kind == name.letter.kind();
    spec.graphs.iter().position(|graph| is_kind(graph.shown.kind) && graph.shown.term == name.text)
}

/// Finds the plot that is `wanted` on a page. `None` when there is none, when it does not remember what
/// it shows, or when its ink says something else.
pub(super) fn find(view: &PageView, wanted: &Wanted) -> Option<Found> {
    let elements = &view.elements;
    let strokes: Vec<(usize, &StrokeData)> = elements.iter().enumerate().filter_map(|(i, e)| Some((i, e.as_stroke()?.data()))).collect();
    if !strokes.iter().any(|(_, stroke)| carries(stroke)) {
        return None;
    }
    let crossings = crossings(&strokes)?;
    let knobs = view.knobs();
    let touched = match wanted {
        Wanted::At(p, _) => knobs.iter().rev().find(|knob| knob.is_at(p.rounded())),
        Wanted::Among(_) => None,
    };
    let is_wanted = |axes: &Crossing| match (touched, wanted) {
        (Some(knob), _) => (axes.x, axes.y) == knob.axes,
        (None, Wanted::At(p, reach)) => axes.area(*reach).contains(p.rounded()),
        (None, Wanted::Among(is_one)) => [axes.x, axes.y].iter().all(|i| is_one(elements[*i].id())),
    };
    let near: Vec<&Crossing> = crossings.iter().filter(|axes| is_wanted(axes)).collect();
    if near.is_empty() {
        return None;
    }

    // The ink around them, what it says, and all axes in it that fit to that.
    let around = near.iter().fold(Rect::EMPTY, |area, axes| area.union(&axes.area(2.0 * AROUND)));
    let (places, carrying): (Vec<usize>, Vec<&StrokeData>) = strokes.iter().filter(|(_, stroke)| carries(stroke)).copied().unzip();
    let index = Index::new(carrying);
    let numbers: Vec<usize> = (0..places.len()).filter(|n| index.stroke(*n).samples.iter().all(|s| around.contains(s.pos()))).collect();
    let mut lines: Vec<Line> = numbers.iter().map(|n| Line::new(places[*n], index.stroke(*n))).collect();
    let texts = index.texts(&numbers);
    let words: Vec<(u32, Vec<u16>)> = texts.iter().map(|text| (memory::sum(text), memory::words(text))).collect();
    for (line, n) in lines.iter_mut().zip(&numbers) {
        line.texts = index.sum(*n).texts_of(line.stroke, line.is_scrap(), &words);
    }
    let remembered: Vec<(usize, Spec)> = texts.iter().enumerate().filter_map(|(i, text)| Some((i, spec_of(text)?))).collect();
    let mut systems: Vec<System> = Vec::new();
    // First those that count, and arrows that were drawn together before those that only cross.
    let mut all: Vec<&Crossing> = crossings.iter().filter(|axes| axes.area(0.0).intersects(&around)).collect();
    all.sort_by_key(|axes| (!is_wanted(axes), axes.x.abs_diff(axes.y)));
    for axes in all {
        // Axes that look the same may belong to plots with different texts.
        let points = |text: usize| {
            lines.iter().filter(|line| line.texts.contains(&text) && line.is_in(&axes.area(AROUND))).map(|line| line.stroke.samples.len()).sum::<usize>()
        };
        let mut fitting: Vec<(usize, usize, Spec)> = remembered.iter().filter_map(|(text, spec)| Some((points(*text), *text, axes.place(spec)?))).collect();
        fitting.sort_by_key(|(points, ..)| std::cmp::Reverse(*points));
        for (_, text, spec) in fitting.into_iter().filter(|(points, ..)| *points > 0) {
            if systems.len() == MAX_SYSTEMS {
                break;
            }
            systems.extend(System::new(*axes, spec, text, &lines).filter(|system| system.length > 0.0));
        }
    }
    let own = |system: &System| -> Vec<&Knob> {
        knobs.iter().filter(|knob| knob.axes == (system.axes.x, system.axes.y) && *knob.text == texts[system.text]).collect()
    };
    each_arrow_once(&mut systems, &lines, &|system| !own(system).is_empty());
    each_line_once(&mut systems, &lines);

    let mut best: Option<(f64, &System)> = None;
    for system in systems.iter().filter(|system| is_wanted(&system.axes)) {
        let distance = match wanted {
            Wanted::At(..) if touched.is_some() => match own(system).iter().any(|knob| touched.is_some_and(|touched| std::ptr::eq(*knob, touched))) {
                true => 0.0,
                false => continue,
            },
            Wanted::At(p, reach) => match system.distance(&lines, elements, *p).filter(|distance| distance <= reach) {
                Some(distance) => distance,
                None => continue,
            },
            // One of several is no answer.
            Wanted::Among(_) if best.is_some() => return None,
            Wanted::Among(_) => 0.0,
        };
        if best.is_none_or(|(least, _)| distance < least) {
            best = Some((distance, system));
        }
    }
    let (_, system) = best?;
    let others: Vec<&System> = systems.iter().filter(|other| !std::ptr::eq(*other, system)).collect();
    system.found(&strokes, &lines, &others, &own(system))
}

/// Every arrow belongs to one plot: to the one to whose sliders it belongs already, or else to the one of
/// which it shows the most. A line on which two texts agree counts for both of them when they are drawn in
/// the same axes.
fn each_arrow_once(systems: &mut Vec<System>, lines: &[Line], has_sliders: &dyn Fn(&System) -> bool) {
    if systems.len() < 2 {
        return;
    }
    let mut shown = vec![0.0; systems.len()];
    for (i, line) in lines.iter().enumerate() {
        let Some(own) = owner(systems, i, line).map(|own| systems[own].axes) else {
            continue;
        };
        for (shown, system) in shown.iter_mut().zip(systems.iter()).filter(|(_, system)| (system.axes.x, system.axes.y) == (own.x, own.y)) {
            if system.lines.binary_search_by_key(&i, |(other, ..)| *other).is_ok() {
                *shown += line.length;
            }
        }
    }
    let mut order: Vec<usize> = (0..systems.len()).collect();
    let is_first: Vec<bool> = systems.iter().map(has_sliders).collect();
    order.sort_by(|a, b| is_first[*b].cmp(&is_first[*a]).then(shown[*b].total_cmp(&shown[*a])));
    let mut used = HashSet::new();
    let mut is_kept = vec![false; systems.len()];
    for i in order {
        let Crossing { x, y, .. } = systems[i].axes;
        if (shown[i] > 0.0 || is_first[i]) && !used.contains(&x) && !used.contains(&y) {
            used.extend([x, y]);
            is_kept[i] = true;
        }
    }
    let mut is_kept = is_kept.into_iter();
    systems.retain(|_| is_kept.next() == Some(true));
}

/// Every line belongs to one plot.
fn each_line_once(systems: &mut [System], lines: &[Line]) {
    if systems.len() < 2 {
        return;
    }
    let owners: Vec<Option<usize>> = lines.iter().enumerate().map(|(i, line)| owner(systems, i, line)).collect();
    for (s, system) in systems.iter_mut().enumerate() {
        system.lines.retain(|(line, ..)| owners[*line] == Some(s));
    }
}

/// The plot on which the line with the number `i` lies best. When it lies on several, it is the one
/// whose axes are right below it: they were drawn with it.
fn owner(systems: &[System], i: usize, line: &Line) -> Option<usize> {
    let on = |(s, system): (usize, &System)| system.lines.binary_search_by_key(&i, |(other, ..)| *other).ok().map(|at| (s, system.lines[at].2));
    let fits: Vec<(usize, f64)> = systems.iter().enumerate().filter_map(on).collect();
    let least = fits.iter().map(|(_, distance)| *distance).fold(f64::INFINITY, f64::min);
    let below = |s: usize| {
        let Crossing { x, y, .. } = systems[s].axes;
        [x.max(y), x.min(y)].map(|arrow| line.index.checked_sub(arrow).unwrap_or(usize::MAX))
    };
    fits.iter().filter(|(_, distance)| *distance <= least + 0.5 * CLOSE).min_by_key(|(s, _)| below(*s)).map(|(s, _)| *s)
}

impl System {
    /// How far `p` is from its graphs and crosses or, without any, from its axes.
    fn distance(&self, lines: &[Line], elements: &ElementList, p: DVec2) -> Option<f64> {
        let to_stroke = |stroke: &StrokeData| Track::new(points(stroke)).nearest(p, f64::INFINITY).map(|(distance, _)| distance);
        let curves = self.lines.iter().filter(|(_, target, _)| matches!(self.targets[*target].key, Key::Curve(_) | Key::Mark(_)));
        let to_curve = curves.filter_map(|(i, ..)| to_stroke(lines[*i].stroke)).min_by(f64::total_cmp);
        let arrow = |i: usize| elements[i].as_stroke().and_then(|stroke| to_stroke(stroke.data()));
        to_curve.or_else(|| [self.axes.x, self.axes.y].into_iter().filter_map(arrow).min_by(f64::total_cmp))
    }

    /// Whether so much of its ink lies beside it that one of its graphs has been moved. A plot with a slider
    /// has been looked at already ([`super::knobs`]).
    fn is_torn(&self, lines: &[Line], others: &[&System]) -> bool {
        if (0..self.spec.graphs.len()).map(Key::Curve).all(|key| self.has(key) || !self.is_drawn(key)) {
            return false;
        }
        let area = self.axes.area(AROUND * self.spec.frame.scale().max(1.0));
        let is_stray = |(i, line): &(usize, &Line)| {
            let is_near = line.is_in(&area);
            let is_known = |system: &System| system.lines.iter().any(|(other, ..)| other == i);
            is_near && line.texts.contains(&self.text) && !is_known(self) && !others.iter().any(|other| is_known(other))
        };
        let stray: f64 = lines.iter().enumerate().filter(is_stray).map(|(_, line)| line.length).sum();
        stray > STRAY * self.spec.frame.scale()
    }

    /// What is left of the plot.
    fn found(&self, strokes: &[(usize, &StrokeData)], lines: &[Line], others: &[&System], knobs: &[&Knob]) -> Option<Found> {
        if knobs.is_empty() && self.is_torn(lines, others) {
            return None;
        }
        let of = |key: Key| self.lines.iter().filter(move |(_, target, _)| self.targets[*target].key == key);
        let mut spec = self.spec.clone();

        // The colours it has now. Lines of several colours have the one that most of them have, and the width
        // of the longest of these.
        let ink = |key: Key, before: Ink| {
            let curve: Vec<&Line> = of(key).filter(|(_, target, _)| self.targets[*target].ring.is_none()).map(|(i, ..)| &lines[*i]).collect();
            let longest = |line: &&Line| curve.iter().filter(|other| other.stroke.argb == line.stroke.argb).map(|other| other.length).sum::<f64>();
            match curve.iter().max_by(|a, b| longest(a).total_cmp(&longest(b)).then(a.length.total_cmp(&b.length))) {
                Some(line) => Ink { argb: line.stroke.argb, width: line.stroke.width },
                // Of a graph there may be a ring only.
                None => Ink { argb: of(key).next().map_or(before.argb, |(i, ..)| lines[*i].stroke.argb), ..before },
            }
        };
        let arrow = strokes.iter().find(|(i, _)| *i == self.axes.x)?.1;
        spec.axes = Some(Ink { argb: arrow.argb, width: arrow.width });
        spec.exact = arrow.flags & STROKE_EXACT_COLOR != 0;
        for (i, graph) in spec.graphs.iter_mut().enumerate() {
            graph.ink = ink(Key::Curve(i), graph.ink);
            graph.gaps = self.gaps(i, lines);
        }
        for (i, mark) in spec.marks.iter_mut().enumerate() {
            mark.ink = mark.ink.map(|before| ink(Key::Mark(i), before));
        }
        for name in &mut spec.names {
            name.argb = ink(Key::Name(name.letter), Ink { argb: name.argb, width: 1.0 }).argb;
        }

        // Of the graphs, crosses and names only those of which there is something. What cannot be seen
        // in these axes was never drawn, so nobody can have rubbed it out.
        let is_there = |key: Key| self.has(key) || !self.is_drawn(key);
        let graphs: Vec<bool> = (0..spec.graphs.len()).map(|i| is_there(Key::Curve(i))).collect();
        let marks: Vec<bool> = (0..spec.marks.len()).map(|i| is_there(Key::Mark(i))).collect();
        let has_graph = |name: &Name| graph_of(&self.spec, name).is_none_or(|i| graphs[i]);
        let mut rest = Spec {
            graphs: kept(&spec.graphs, &graphs),
            marks: kept(&spec.marks, &marks),
            names: spec.names.iter().filter(|name| has_graph(name)).cloned().collect(),
            ..spec
        };
        let renamed = |key: Key| match key {
            Key::Curve(i) => Key::Curve(graphs[..i].iter().filter(|is_there| **is_there).count()),
            Key::Mark(i) => Key::Mark(marks[..i].iter().filter(|is_there| **is_there).count()),
            other => other,
        };
        let is_named = |key: &Key| !matches!(key, Key::Name(letter) if !rest.names.iter().any(|name| name.letter == *letter));
        let mut found: Vec<(usize, Key)> =
            self.lines.iter().map(|(i, target, _)| (lines[*i].index, renamed(self.targets[*target].key))).filter(|(_, key)| is_named(key)).collect();
        found.extend([(self.axes.x, Key::Axis(Side::X)), (self.axes.y, Key::Axis(Side::Y))]);
        found.extend(self.ticks(strokes));

        // Without what is gone the numbers might stand elsewhere, or there might be more of them.
        let is_whole = graphs.iter().chain(&marks).all(|is_there| *is_there);
        let drawn = if is_whole { self.parts.clone() } else { parts(&Spec { without: Vec::new(), ..rest.clone() }).ok()? };
        let there: HashSet<Key> = found.iter().map(|(_, key)| *key).collect();
        rest.without = drawn.iter().map(|part| part.key).filter(|key| key.words().is_some() && !there.contains(key)).collect();
        let mut moved: HashSet<Key> =
            self.lines.iter().map(|(_, target, _)| &self.targets[*target]).filter(|target| target.elsewhere).map(|target| target.key).collect();
        if !is_whole {
            let is_same = |key: &Key| {
                let at = |parts: &[Part]| parts.iter().find(|part| part.key == *key).and_then(|part| Some(part.strokes.first()?.samples.first()?.pos()));
                at(&drawn).zip(at(&self.parts)).is_some_and(|(a, b)| f64::from(a.distance(b)) <= CLOSE)
            };
            moved.extend(there.iter().filter(|key| matches!(key, Key::Number(..) | Key::Name(_)) && !is_same(key)));
        }

        // The sliders in the order of the letters. One of which nothing is left has its old place.
        for slider in &self.sliders {
            match knobs.iter().find(|knob| knob.slider.letter == slider.letter) {
                Some(knob) => {
                    rest.sliders.push(knob.slider.clone());
                    rest.without.extend(&knob.without);
                    found.extend(&knob.strokes);
                }
                None => {
                    let ink = Ink { argb: arrow.argb, ..slider.ink };
                    rest.sliders.push(Slider { ink, ..slider.clone() });
                    rest.without.push(Key::Slider(slider.letter));
                }
            }
        }
        rest.forget_unused();
        found.sort_unstable_by_key(|(i, _)| *i);
        Some(Found { spec: rest, strokes: found, moved })
    }

    /// The ticks that are left.
    fn ticks(&self, strokes: &[(usize, &StrokeData)]) -> Vec<(usize, Key)> {
        let ends = |stroke: &StrokeData| {
            let (from, to) = stroke.shape.as_ref().filter(|shape| shape.kind == ShapeKind::Line)?.ends()?;
            Some([wide(from), wide(to)])
        };
        let area = self.axes.area(AROUND);
        let lines: Vec<(usize, [DVec2; 2])> =
            strokes.iter().filter_map(|(i, stroke)| Some((*i, ends(stroke)?))).filter(|(_, [a, _])| area.contains(a.rounded())).collect();
        let limit = self.limit();
        let ticks = self.parts.iter().filter(|part| matches!(part.key, Key::Tick(..)));
        let found = |part: &Part| {
            let place = ends(&part.strokes[0])?;
            let is_here = |(_, line): &&(usize, [DVec2; 2])| line.iter().zip(&place).all(|(p, q)| p.distance(*q) <= limit);
            // Of two at the same place the one that was drawn with these axes.
            let (i, _) = lines.iter().filter(is_here).min_by_key(|(i, _)| i.abs_diff(self.axes.y))?;
            Some((*i, part.key))
        };
        ticks.filter_map(found).collect()
    }

    /// The stretches of x in which the graph with this number has been rubbed out. With other values of its
    /// letters it may go on where it ended: a gap at the end of a line that says "only this side" does so
    /// too.
    fn gaps(&self, graph: usize, lines: &[Line]) -> Vec<[f64; 2]> {
        let key = Key::Curve(graph);
        let Some(part) = self.parts.iter().find(|part| part.key == key) else {
            return Vec::new();
        };
        let own = |ring: Option<usize>| self.targets.iter().position(|target| target.key == key && target.ring == ring);
        let on = |target: usize| self.lines.iter().filter(move |(_, other, _)| *other == target).map(|(i, ..)| &lines[*i]);
        let ring_is_there = |i: usize| own(Some(i)).is_some_and(|ring| on(ring).next().is_some());
        let rings: Vec<(f64, bool)> = part.rings.iter().enumerate().map(|(i, x)| (*x, ring_is_there(i))).collect();
        let has_letters = !self.spec.graphs[graph].shown.letters.is_empty();
        let mut gaps: Vec<Gap> = Vec::new();
        if let Some(curve) = own(None) {
            let target = &self.targets[curve];
            let mut there: Vec<Stretch> = on(curve).filter_map(|line| target.stretch(line)).collect();
            let drawn = &part.strokes[..part.strokes.len() - part.rings.len()];
            let mut whole: Vec<Stretch> = drawn.iter().filter_map(|stroke| target.stretch(&Line::new(0, stroke))).collect();
            for stretches in [&mut there, &mut whole] {
                stretches.sort_by(|a, b| a.line.cmp(&b.line).then(a.from.total_cmp(&b.from)));
            }
            let mut last: Option<Stretch> = None;
            for missing in whole.iter().flat_map(|piece| without(*piece, &there)) {
                let line = missing.line;
                let is_first = !whole.iter().any(|piece| piece.line == line && piece.from < missing.from - END_SLACK);
                let is_last = !whole.iter().any(|piece| piece.line == line && piece.to > missing.to + END_SLACK);
                let ends = [missing.from, missing.to].map(|s| target.lines[line].point_at(s));
                let [from, to] = ends.map(|p| self.x_of(p.x));
                // Between two dashes that are both gone there is nothing to keep, unless it is a ring.
                let is_after = |s: &Stretch, other: &Stretch| (s.line, s.from) >= (other.line, other.to - END_SLACK);
                let is_next = last.is_some_and(|last| !there.iter().any(|s| is_after(s, &last) && is_after(&missing, s)));
                let end = is_last.then_some(line);
                match gaps.last_mut() {
                    Some(gap) if is_next && !rings.iter().any(|(x, is_there)| *is_there && *x > gap.x[1] && *x < from) => {
                        (gap.x[1], gap.ends[1], gap.of[1]) = (to, ends[1], end);
                    }
                    _ => gaps.push(Gap { x: [from, to], ends, of: [is_first.then_some(line), end] }),
                }
                last = Some(missing);
            }
            if has_letters {
                self.prolong(graph, target, &rings, &mut gaps);
            }
        }
        let mut gaps: Vec<[f64; 2]> = gaps.into_iter().map(|gap| gap.x).collect();
        let lonely = |x: &f64| !gaps.iter().any(|[from, to]| from <= x && x <= to);
        let lonely: Vec<f64> = rings.iter().filter(|(_, is_there)| !is_there).map(|(x, _)| *x).filter(lonely).collect();
        gaps.extend(lonely.into_iter().map(|x| self.ring_gap(x)));
        gaps.sort_by(|a, b| a[0].total_cmp(&b[0]));
        if has_letters {
            gaps.dedup_by(|next, gap| {
                let is_one = next[0] <= gap[1];
                gap[1] = if is_one { gap[1].max(next[1]) } else { gap[1] };
                is_one
            });
        }
        gaps
    }

    /// x on the page as x of the functions.
    fn x_of(&self, x: f64) -> f64 {
        (x - self.spec.frame.origin.x) * self.per_pt()
    }

    /// How much x of the functions is in a pt of the page.
    fn per_pt(&self) -> f64 {
        let frame = &self.spec.frame;
        frame.unit.x / (frame.tick.x * frame.stretch.x)
    }

    /// The gap that stands for a ring.
    fn ring_gap(&self, x: f64) -> [f64; 2] {
        let half = RING_GAP * self.per_pt();
        [x - half, x + half]
    }

    /// Lets the gaps at the ends of the lines of a graph go on to the next line or to the end of the axis,
    /// where they mean that, but not over a ring that is still there.
    fn prolong(&self, graph: usize, target: &Target, rings: &[(f64, bool)], gaps: &mut [Gap]) {
        let frame = &self.spec.frame;
        let axis = [frame.left, frame.right].map(|x| x * frame.unit.x / frame.tick.x);
        let line = |i: usize| target.lines.get(i).and_then(|line| Some([line.points.first()?.x, line.points.last()?.x].map(|x| self.x_of(x))));
        let ring_between = |low: f64, high: f64| rings.iter().filter(move |(at, is_there)| *is_there && *at >= low && *at <= high).map(|(at, _)| *at);
        let special = std::cell::OnceCell::new();
        for gap in gaps {
            let [from, to] = gap.x;
            let goes_on = |side: usize| {
                let own = gap.of[side].and_then(line);
                own.is_some_and(|[start, end]| {
                    let is_much = to.min(end) - from.max(start) >= GAP_SHARE * (end - start);
                    let inner = gap.ends[1 - side];
                    let reach = GAP_REACH * frame.scale();
                    let is_near = |p: &DVec2| p.distance(inner) <= reach;
                    is_much || (inner.x - frame.origin.x).abs() <= reach || special.get_or_init(|| self.special_places(graph)).iter().any(is_near)
                })
            };
            let [starts, ends] = [goes_on(0), goes_on(1)];
            if let Some(i) = gap.of[0].filter(|_| starts) {
                let edge = i.checked_sub(1).and_then(line).map_or(axis[0], |[_, end]| end);
                gap.x[0] = ring_between(edge, from).map(|ring| self.ring_gap(ring)[1]).fold(from.min(edge), f64::max);
            }
            if let Some(i) = gap.of[1].filter(|_| ends) {
                let edge = line(i + 1).map_or(axis[1], |[start, _]| start);
                gap.x[1] = ring_between(to, edge).map(|ring| self.ring_gap(ring)[0]).fold(to.max(edge), f64::min);
            }
        }
    }

    /// The crosses on a graph, and all places of it that are worth a name, on the page.
    fn special_places(&self, graph: usize) -> Vec<DVec2> {
        let frame = &self.spec.frame;
        let on_page = |x: f64, y: f64| frame.on_page(dvec2(x / frame.unit.x * frame.tick.x, -y / frame.unit.y * frame.tick.y));
        let term = &self.spec.graphs[graph].function.term;
        let others: Vec<(usize, Term)> =
            self.spec.graphs.iter().enumerate().filter(|(i, other)| *i != graph && other.function.term != *term).map(|(i, other)| (i, other.function.term.clone())).collect();
        let [from, to] = [frame.left, frame.right].map(|x| x * frame.unit.x / frame.tick.x);
        let steps = (PLACE_STEPS * (frame.right - frame.left)) as usize;
        let found = special::places_of(term, &others, from, to, steps);
        let named = found.iter().flat_map(|found| found.places.iter().map(|place| (place.x, place.y)).chain(found.holes.iter().copied()));
        let crosses = self.spec.marks.iter().filter(|mark| mark.function.term == *term).map(|mark| (mark.x, mark.function.term.evaluator().at(mark.x)));
        named.chain(crosses).map(|(x, y)| on_page(x, y)).collect()
    }
}

/// A stretch of x that has been rubbed out of a graph.
struct Gap {
    x: [f64; 2],
    /// Its ends on the page.
    ends: [DVec2; 2],
    /// The lines whose start and whose end is gone with it.
    of: [Option<usize>; 2],
}

/// What is left of `piece` without `there`, which are in order.
pub(super) fn without(piece: Stretch, there: &[Stretch]) -> Vec<Stretch> {
    let mut left = Vec::new();
    let mut from = piece.from - GAP_MORE;
    let is_on = |other: &&Stretch| other.line == piece.line && other.to + END_SLACK > piece.from && other.from - END_SLACK < piece.to;
    for other in there.iter().filter(is_on) {
        if other.from - END_SLACK > from {
            left.push(Stretch { from, to: other.from, ..piece });
        }
        from = from.max(other.to);
    }
    if from < piece.to - END_SLACK {
        left.push(Stretch { from, to: piece.to + GAP_MORE, ..piece });
    }
    left.retain(|gap| gap.to - gap.from >= LEAST_GAP);
    left
}

fn kept<T: Clone>(items: &[T], keep: &[bool]) -> Vec<T> {
    items.iter().zip(keep).filter(|(_, keep)| **keep).map(|(item, _)| item.clone()).collect()
}
