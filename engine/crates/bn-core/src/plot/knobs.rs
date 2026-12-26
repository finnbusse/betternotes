//! Finds the sliders on a page and the plots to which they belong.
//!
//! Every line of a slider says which letter of which plot it shows ([`super::link`]), and the text of
//! that plot how the whole slider looks. So it is drawn once more, unseen, and laid over the ring that is
//! on the page, or over another line that is wide and high enough to tell its place and size. What then
//! lies on the drawing is the slider, wherever it has been moved and however long it has been made. A
//! slider whose parts have been torn from each other, and one without its plot, is ordinary ink.

use std::cell::OnceCell;
use std::cmp::Reverse;
use std::collections::{HashMap, HashSet};
use std::sync::Arc;

use super::draw::{parts, NAME_WIDTH};
use super::ink::{crossings, points, without, Crossing, Stretch, Track, AROUND, CLOSE, ROUNDED, STRAY};
use super::letters::Parameter;
use super::link::{is_linked, Link, Piece};
use super::memory::{agrees, carries, spec_of, words, Index};
use super::slider::{Slider, CM, KNOB_WIDTH, RADIUS};
use super::spec::{is_stretch, Frame, Graph, Ink, Key, Spec};
use crate::geom::{dvec2, DVec2, Rect, Vec2};
use crate::model::{ElementList, StrokeData};

/// Most plots whose sliders are looked for, those on top first, and pairs of crossing arrows for them.
const MAX_PLOTS: usize = 64;
const MAX_CROSSINGS: usize = 1 << 14;
/// Most copies of the slider of one letter of a plot, and most lines that are compared with a drawing
/// on a whole page.
const MAX_COPIES: usize = 32;
const MAX_LOOKS: usize = 100_000;
/// A line tells place and size of the slider when it is at least so wide and high, in pt, ...
const LEAST_SIZE: f32 = 1.5;
/// ... and nowhere farther from the drawing than this, in pt and in its lengths.
const FIT: (f64, f64) = (0.02, 0.08);
/// Two lines cover each other when both together are longer by more than this than the one that was
/// drawn, as a share and in pt.
const LONGER: (f64, f64) = (0.1, 0.5);
/// Of a part that has been moved away from the others there is more than this, in pt, or more than this
/// share of the ring.
const TORN: f64 = 20.0;
const TORN_RING: f64 = 0.25;
/// How far around its drawing such a part is looked for, in pt.
const BESIDE: f32 = 2.0;
/// Where the slider lies as remembered, up to this, it is there to the last digit, in pt.
const EXACT: f64 = 0.02;
/// Axes show a text when so much ink that carries it lies where the text draws something, in pt.
const LEAST_SHOWN: f64 = 10.0;
/// Places along a stroke at which it is compared with a graph, ...
const GRAPH_LOOKS: usize = 5;
/// ... and by how much of it the thickness may be another one when it is as thick as that.
const OTHER_THICKNESS: f32 = 0.1;
/// Copies made together lie alike up to this, in pt.
const ALIKE: f64 = 0.05;
/// Four times as much as a coordinate is usually off after it has been rounded, in pt.
const DOUBT: f64 = 4.0 * 0.0012;

/// A slider on the page that belongs to a plot there.
#[derive(Clone, Debug)]
pub(crate) struct Knob {
    /// Where it is, in the colour it has now, and what has been rubbed out of its line.
    pub(super) slider: Slider,
    pub(super) value: f64,
    /// The text of its plot, and the places of the arrows of that on the page.
    pub(super) text: Arc<str>,
    pub(super) axes: (usize, usize),
    /// Its strokes from the bottom to the top: their places on the page and what they are.
    pub(super) strokes: Vec<(usize, Key)>,
    /// What else has been rubbed out. A ring of which only a part is left counts too.
    pub(super) without: Vec<Key>,
    /// Whether nothing is missing of its ring.
    pub(super) is_whole: bool,
    /// Where name and value are, when there is something of them.
    name: Option<Rect>,
}

impl Knob {
    fn centre(&self) -> DVec2 {
        self.slider.frame().on_page(self.slider.ring(self.value))
    }

    /// The radius of the knob to its edge.
    fn radius(&self) -> f64 {
        (RADIUS + 0.5 * KNOB_WIDTH) * self.slider.frame().scale()
    }

    /// Whether `p` lies on the ring, when that is whole, or on name and value.
    pub(super) fn is_at(&self, p: Vec2) -> bool {
        let is_on_ring = self.is_whole && self.centre().distance(dvec2(f64::from(p.x), f64::from(p.y))) <= self.radius();
        is_on_ring || self.name.is_some_and(|name| name.contains(p))
    }

    /// The places of its strokes on the page.
    pub(crate) fn places(&self) -> impl Iterator<Item = usize> + '_ {
        self.strokes.iter().map(|(i, _)| *i)
    }

    /// The places of the arrows of its plot.
    pub(crate) fn plot_places(&self) -> [usize; 2] {
        [self.axes.0, self.axes.1]
    }

    /// The numbers for `NativeEngine.plotKnobs`: letter, value, middle and radius of the ring, pt per unit of
    /// the value, the corners of name and value, and whether the ring can be pulled.
    pub(super) fn to_array(&self) -> [f32; 11] {
        let centre = self.centre().rounded();
        let [l, t, r, b] = self.name.map_or([f32::NAN; 4], |name| name.to_array());
        let per_unit = CM * self.slider.stretch.x / self.slider.unit;
        let letter = f32::from(self.slider.letter.symbol() as u16);
        [letter, self.value as f32, centre.x, centre.y, self.radius() as f32, per_unit as f32, l, t, r, b, f32::from(u8::from(self.is_whole))]
    }
}

/// A stroke on the page that says it is of a slider.
struct Trace<'a> {
    /// Its place on the page.
    index: usize,
    stroke: &'a StrokeData,
    points: Vec<DVec2>,
    bounds: Rect,
}

impl<'a> Trace<'a> {
    fn new(index: usize, stroke: &'a StrokeData) -> Trace<'a> {
        Trace { index, stroke, points: points(stroke), bounds: stroke.path_bounds() }
    }

    /// How long it is in a drawing that lies in this place.
    fn length(&self, place: &Place) -> f64 {
        self.points.windows(2).map(|w| place.back(w[0]).distance(place.back(w[1]))).sum()
    }
}

/// How a drawing lies on the page.
#[derive(Clone, Copy, Debug)]
struct Place {
    /// How much longer it is there.
    stretch: DVec2,
    /// A point of it, and where that is.
    drawn: DVec2,
    there: DVec2,
    /// By how much `stretch` can be off, because points on the page are rounded.
    doubt: DVec2,
}

impl Place {
    /// The place in which each of `drawn` lies closest to its counterpart on the page. `None` when the
    /// points do not tell, or when one side is mirrored.
    fn fit(pairs: &[(DVec2, DVec2)]) -> Option<Place> {
        let mean = |of: fn(&(DVec2, DVec2)) -> DVec2| pairs.iter().map(of).fold(dvec2(0.0, 0.0), |sum, p| sum + p) * (1.0 / pairs.len().max(1) as f64);
        let (drawn, there) = (mean(|pair| pair.0), mean(|pair| pair.1));
        let (mut size, mut both) = (dvec2(0.0, 0.0), dvec2(0.0, 0.0));
        for (p, q) in pairs {
            let (p, q) = (*p - drawn, *q - there);
            size = size + dvec2(p.x * p.x, p.y * p.y);
            both = both + dvec2(p.x * q.x, p.y * q.y);
        }
        let stretch = dvec2(both.x / size.x, both.y / size.y);
        let doubt = dvec2(DOUBT / size.x.sqrt(), DOUBT / size.y.sqrt());
        is_stretch(stretch).then_some(Place { stretch, drawn, there, doubt })
    }

    fn of(frame: &Frame) -> Place {
        let zero = dvec2(0.0, 0.0);
        Place { stretch: frame.stretch, drawn: zero, there: frame.origin, doubt: zero }
    }

    fn on_page(&self, p: DVec2) -> DVec2 {
        let way = p - self.drawn;
        dvec2(self.there.x + self.stretch.x * way.x, self.there.y + self.stretch.y * way.y)
    }

    fn back(&self, p: DVec2) -> DVec2 {
        let way = p - self.there;
        dvec2(self.drawn.x + way.x / self.stretch.x, self.drawn.y + way.y / self.stretch.y)
    }

    /// How much longer lengths are that have no direction.
    fn scale(&self) -> f64 {
        (self.stretch.x * self.stretch.y).sqrt()
    }

    /// An area of the drawing on the page.
    fn covers(&self, area: &Rect) -> Rect {
        let corner = |x: f32, y: f32| self.on_page(dvec2(f64::from(x), f64::from(y))).rounded();
        Rect::from_points([corner(area.l, area.t), corner(area.r, area.b)])
    }

    /// An area of the page in the drawing.
    fn area(&self, area: &Rect) -> Rect {
        let corner = |x: f32, y: f32| self.back(dvec2(f64::from(x), f64::from(y))).rounded();
        Rect::from_points([corner(area.l, area.t), corner(area.r, area.b)])
    }
}

/// A line of a drawing.
struct Drawn {
    key: Key,
    piece: Piece,
    line: Track,
    bounds: Rect,
}

/// A slider as it was drawn, with the origin of its plot at 0.
struct Drawing {
    slider: Slider,
    value: f64,
    keys: Vec<Key>,
    lines: Vec<Drawn>,
    bounds: Rect,
    /// Name and value with the thickness of their lines.
    name: Rect,
}

impl Drawing {
    fn new(spec: &Spec, slider: &Slider) -> Drawing {
        let value = spec.value(slider.letter);
        let parts = slider.parts(value, None, spec.decimal, 0);
        let line = |key: Key, stroke: &StrokeData| Some(Drawn { key, piece: Piece::of(key)?, line: Track::new(points(stroke)), bounds: stroke.path_bounds() });
        let lines: Vec<Drawn> = parts.iter().flat_map(|part| part.strokes.iter().filter_map(|stroke| line(part.key, stroke))).collect();
        let bounds = |piece: Option<Piece>| {
            lines.iter().filter(|line| piece.is_none_or(|piece| line.piece == piece)).fold(Rect::EMPTY, |area, line| area.union(&line.bounds))
        };
        let name = bounds(Some(Piece::Value)).inflate(0.5 * NAME_WIDTH * slider.frame().scale() as f32);
        let keys = parts.iter().filter(|part| !part.strokes.is_empty()).map(|part| part.key).collect();
        Drawing { bounds: bounds(None), name, slider: slider.clone(), value, keys, lines }
    }

    /// The places in which the line may be one of the drawing.
    fn places<'a>(&'a self, trace: &'a Trace, piece: Piece) -> impl Iterator<Item = Place> + 'a {
        let is_like = move |line: &&Drawn| {
            let is_wide = line.bounds.r - line.bounds.l >= LEAST_SIZE && line.bounds.b - line.bounds.t >= LEAST_SIZE;
            line.piece == piece && is_wide && line.line.points.len() == trace.points.len()
        };
        self.lines.iter().filter(is_like).filter_map(|line| {
            let pairs: Vec<(DVec2, DVec2)> = line.line.points.iter().copied().zip(trace.points.iter().copied()).collect();
            let place = Place::fit(&pairs)?;
            let limit = FIT.0 + FIT.1 * place.scale();
            pairs.iter().all(|(p, q)| place.on_page(*p).distance(*q) <= limit).then_some(place)
        })
    }

    /// The line of the drawing in this place on which the trace lies, and where on it. `piece` when
    /// the trace says what it is.
    fn line_at(&self, place: &Place, trace: &Trace, piece: Option<Piece>, is_free: impl Fn(usize) -> bool) -> Option<Stretch> {
        let scale = place.scale();
        let limit = CLOSE * scale.min(1.0) / scale;
        let area = place.area(&trace.bounds);
        let on = |(i, line): (usize, &Drawn)| {
            let grown = line.bounds.inflate(limit as f32 + 0.01);
            let is_near = grown.contains(Vec2 { x: area.l, y: area.t }) && grown.contains(Vec2 { x: area.r, y: area.b });
            if !is_near || piece.is_some_and(|piece| piece != line.piece) || !is_free(i) {
                return None;
            }
            // Usually it is all of the line.
            if line.line.points.len() == trace.points.len() {
                let distance = |(p, q): (&DVec2, &DVec2)| p.distance(place.back(*q));
                let farthest = line.line.points.iter().zip(&trace.points).map(distance).fold(0.0, f64::max);
                if farthest <= limit {
                    return Some((farthest, Stretch { line: i, from: 0.0, to: line.line.length() }));
                }
            }
            let (mut farthest, mut from, mut to) = (0.0f64, f64::INFINITY, f64::NEG_INFINITY);
            for p in &trace.points {
                let (distance, s) = line.line.nearest(place.back(*p), limit)?;
                (farthest, from, to) = (farthest.max(distance), from.min(s), to.max(s));
            }
            Some((farthest, Stretch { line: i, from, to }))
        };
        self.lines.iter().enumerate().filter_map(on).min_by(|a, b| a.0.total_cmp(&b.0)).map(|(_, stretch)| stretch)
    }

    /// The length of all its lines of this kind, or of all of them.
    fn length(&self, piece: Option<Piece>) -> f64 {
        self.lines.iter().filter(|line| piece.is_none_or(|piece| line.piece == piece)).map(|line| line.line.length()).sum()
    }
}

/// A line on the page that lies on a drawing.
struct Lying {
    /// Its number.
    trace: usize,
    /// The number of the line of the drawing, and where on that.
    on: Stretch,
    /// Its length in the drawing.
    length: f64,
}

/// All lines on the page that lie on a drawing.
struct Copy {
    place: Place,
    lines: Vec<Lying>,
}

impl Copy {
    fn length(&self) -> f64 {
        self.lines.iter().map(|line| line.length).sum()
    }
}

/// All lines on the page that are of the slider of one letter of a plot.
struct Group<'a> {
    traces: Vec<(Trace<'a>, Piece)>,
    drawing: Drawing,
}

impl Group<'_> {
    /// What of the lines that are still free lies on the drawing in this place.
    fn copy(&self, place: Place, is_used: &[bool], looks: &mut usize) -> Copy {
        let mut left: Vec<f64> = self.drawing.lines.iter().map(|line| line.line.length() * (1.0 + LONGER.0) + LONGER.1).collect();
        let mut copy = Copy { place, lines: Vec::new() };
        let area = place.covers(&self.drawing.bounds.inflate(BESIDE));
        for (i, (trace, piece)) in self.traces.iter().enumerate().filter(|(i, _)| !is_used[*i]) {
            if *looks == 0 || !trace.bounds.intersects(&area) {
                continue;
            }
            *looks -= 1;
            let length = trace.length(&place);
            if let Some(on) = self.drawing.line_at(&place, trace, Some(*piece), |line| left[line] >= length) {
                left[on.line] -= length;
                copy.lines.push(Lying { trace: i, on, length });
            }
        }
        copy
    }

    /// The place that suits all lines of a copy best from which nothing has been cut.
    fn place(&self, copy: &Copy) -> Option<Place> {
        let mut pairs = Vec::new();
        for line in &copy.lines {
            let (drawn, there) = (&self.drawing.lines[line.on.line].line.points, &self.trace(line).points);
            if drawn.len() == there.len() {
                pairs.extend(drawn.iter().copied().zip(there.iter().copied()));
            }
        }
        Place::fit(&pairs)
    }

    /// All sliders among the lines, whole or not: first those with a ring.
    fn copies(&self, plots: &[Plot], looks: &mut usize) -> Vec<Copy> {
        let mut is_used = vec![false; self.traces.len()];
        let mut copies: Vec<Copy> = Vec::new();
        let mut order: Vec<usize> = (0..self.traces.len()).collect();
        order.sort_by_key(|i| self.traces[*i].1 != Piece::Ring);
        for i in order {
            if is_used[i] || copies.len() == MAX_COPIES {
                continue;
            }
            let (trace, piece) = &self.traces[i];
            let all = self.drawing.places(trace, *piece).map(|place| self.copy(place, &is_used, looks));
            if let Some(mut copy) = all.max_by(|a, b| a.length().total_cmp(&b.length())).filter(|copy| !copy.lines.is_empty()) {
                copy.lines.iter().for_each(|line| is_used[line.trace] = true);
                copy.place = self.place(&copy).unwrap_or(copy.place);
                copies.push(copy);
            }
        }
        // A level line does not tell how high the slider is. It may be where it was drawn.
        for plot in plots.iter().take(MAX_COPIES) {
            let copy = self.copy(Place::of(&plot.frame), &is_used, looks);
            if !copy.lines.is_empty() {
                copy.lines.iter().for_each(|line| is_used[line.trace] = true);
                copies.push(copy);
            }
        }
        let is_torn: Vec<bool> = copies.iter().map(|copy| self.is_torn(copy, &copies)).collect();
        let mut is_torn = is_torn.into_iter();
        copies.retain(|_| is_torn.next() == Some(false));
        copies
    }

    /// The length of the lines of a copy that are of this kind.
    fn length(&self, copy: &Copy, piece: Piece) -> f64 {
        copy.lines.iter().filter(|line| self.traces[line.trace].1 == piece).map(|line| line.length).sum()
    }

    fn trace(&self, line: &Lying) -> &Trace<'_> {
        &self.traces[line.trace].0
    }

    fn is_most(&self, copy: &Copy) -> bool {
        copy.length() >= 0.5 * self.drawing.length(None)
    }

    /// Whether something that is missing in a copy lies beside its place, and not in another one that is
    /// a slider without it. Then the ring does not stand where the value says, or other parts are not
    /// where they belong.
    fn is_torn(&self, copy: &Copy, copies: &[Copy]) -> bool {
        let is_slider = |other: &&Copy| self.is_most(other) && self.length(other, Piece::Ring) > 0.0;
        let mut is_known = vec![false; self.traces.len()];
        let known = copies.iter().filter(|other| std::ptr::eq(*other, copy) || is_slider(other));
        known.flat_map(|copy| &copy.lines).for_each(|line| is_known[line.trace] = true);
        let area = copy.place.covers(&self.drawing.bounds.inflate(BESIDE));
        let mut beside: HashMap<Piece, f64> = HashMap::new();
        for ((trace, piece), _) in self.traces.iter().zip(&is_known).filter(|(_, is_known)| !**is_known) {
            if trace.bounds.intersects(&area) {
                *beside.entry(*piece).or_default() += trace.length(&copy.place);
            }
        }
        for (piece, length) in &mut beside {
            *length = length.min(self.drawing.length(Some(*piece)) - self.length(copy, *piece));
        }
        let ring = beside.get(&Piece::Ring).copied().unwrap_or_default();
        ring > TORN_RING * self.drawing.length(Some(Piece::Ring)) || beside.values().sum::<f64>() > TORN
    }

    /// The slider with what has been rubbed out of it, for this plot.
    fn knob(&self, copy: &Copy, plot: &Plot, text: &Text) -> Knob {
        let drawing = &self.drawing;
        let drawn = &drawing.slider;
        let size = dvec2(f64::from(drawing.bounds.r - drawing.bounds.l), f64::from(drawing.bounds.b - drawing.bounds.t));
        // Lengths that differ by what has been rounded are the same.
        let settled = |now: f64, plot: f64, slack: f64| [plot, 1.0].into_iter().find(|usual| (now - usual).abs() <= slack).unwrap_or(now);
        let frame = &plot.frame;
        let (now, doubt) = (copy.place.stretch, copy.place.doubt);
        let slack = dvec2(doubt.x.max(ROUNDED / size.x), doubt.y.max(ROUNDED / size.y));
        let stretch = dvec2(settled(now.x, frame.stretch.x, slack.x), settled(now.y, frame.stretch.y, slack.y));
        let at = Place { stretch, ..copy.place }.on_page(drawn.origin);
        let remembered = Place::of(frame).on_page(drawn.origin);
        let origin = if (at.x - remembered.x).abs().max((at.y - remembered.y).abs()) <= EXACT { remembered } else { at };

        let there = |key: Key| copy.lines.iter().filter(move |line| drawing.lines[line.on.line].key == key);
        let colour = |line: &Lying| self.trace(line).stroke.argb;
        let share = |argb: u32| copy.lines.iter().filter(|line| colour(line) == argb).map(|line| line.length).sum::<f64>();
        let argb = copy.lines.iter().map(colour).max_by(|a, b| share(*a).total_cmp(&share(*b))).unwrap_or(drawn.ink.argb);
        let ring = Key::Ring(drawn.letter);
        let is_whole = there(ring).any(|line| self.trace(line).points.len() == drawing.lines[line.on.line].line.points.len());

        let slider = Slider {
            ink: Ink { argb, width: drawn.ink.width * (stretch.x * stretch.y).sqrt() as f32 },
            origin,
            stretch: dvec2(drawn.stretch.x * stretch.x, drawn.stretch.y * stretch.y),
            gaps: self.gaps(copy),
            ..drawn.clone()
        };
        Knob {
            name: there(Key::Value(drawn.letter)).next().map(|_| copy.place.covers(&drawing.name)),
            slider,
            value: drawing.value,
            text: text.text.clone(),
            axes: plot.axes,
            strokes: copy.lines.iter().map(|line| (self.trace(line).index, drawing.lines[line.on.line].key)).collect(),
            without: Vec::new(),
            is_whole,
        }
    }

    /// What has been rubbed out of the line, in ticks.
    fn gaps(&self, copy: &Copy) -> Vec<[f64; 2]> {
        let drawing = &self.drawing;
        let slider = &drawing.slider;
        let tick = |x: f64| (x - slider.origin.x) / (CM * slider.stretch.x);
        let Some((i, line)) = drawing.lines.iter().enumerate().find(|(_, line)| line.piece == Piece::Rail) else {
            return Vec::new();
        };
        let mut there: Vec<Stretch> = copy.lines.iter().map(|line| line.on).filter(|stretch| stretch.line == i).collect();
        there.sort_by(|a, b| a.from.total_cmp(&b.from));
        let gaps = without(Stretch { line: i, from: 0.0, to: line.line.length() }, &there);
        gaps.into_iter().map(|gap| [tick(line.line.x_at(gap.from)), tick(line.line.x_at(gap.to))]).collect()
    }
}

/// Axes on the page in which a text shows a plot.
struct Plot {
    axes: (usize, usize),
    frame: Frame,
    /// The higher id of the two arrows, and when they were drawn.
    id: u64,
    created_ms: i64,
}

/// A stroke on the page that carries a text.
struct Written<'a> {
    /// Its place on the page.
    index: usize,
    stroke: &'a StrokeData,
    bounds: Rect,
}

impl Written<'_> {
    fn length(&self) -> f64 {
        self.stroke.samples.windows(2).map(|w| f64::from(w[0].pos().distance(w[1].pos()))).sum()
    }
}

/// A text on the page.
struct Text<'a> {
    text: Arc<str>,
    sum: u32,
    spec: Spec,
    /// The strokes that carry it.
    ink: Vec<Written<'a>>,
    /// All its lines with the origin of the axes at 0, drawn when somebody asks for them.
    lines: OnceCell<Vec<(Key, Track)>>,
}

/// Axes in which a text may show a plot, and what of its ink lies there where it belongs.
struct Fit<'a> {
    axes: &'a Crossing,
    frame: Frame,
    area: Rect,
    /// Length of the ink that lies on the plot, and of that which is around but lies on nothing.
    shown: f64,
    stray: f64,
    /// The graphs without ink.
    is_missing: Vec<bool>,
    /// Whether they are the axes of a plot with this text.
    is_own: bool,
}

impl Fit<'_> {
    fn has_around(&self, bounds: &Rect) -> bool {
        self.area.contains(Vec2 { x: bounds.l, y: bounds.t }) && self.area.contains(Vec2 { x: bounds.r, y: bounds.b })
    }

    /// How far above the axes a stroke comes in the order of the page. Below them it is not theirs, unless
    /// there are no others.
    fn way_to(&self, index: usize) -> [usize; 2] {
        let Crossing { x, y, .. } = *self.axes;
        [x.max(y), x.min(y)].map(|arrow| index.checked_sub(arrow).unwrap_or(usize::MAX))
    }

    /// Whether the ink shows the plot: enough lies where it belongs, and no graph has been moved away.
    fn is_plot(&self) -> bool {
        let scale = self.frame.scale();
        self.shown >= LEAST_SHOWN * scale && (self.stray <= STRAY * scale || !self.is_missing.contains(&true))
    }
}

impl<'a> Text<'a> {
    /// The text with this checksum. `places` are those of the strokes of the index on the page.
    fn new(sum: u32, index: &Index<'a>, places: &[usize]) -> Option<Text<'a>> {
        let text = index.text(sum)?;
        let spec = spec_of(&text)?;
        let words = words(&text);
        let written = |n: usize| Written { index: places[n], stroke: index.stroke(n), bounds: index.stroke(n).path_bounds() };
        let ink = index.numbers(sum).filter(|n| agrees(index.stroke(*n), &words)).map(written).collect();
        Some(Text { text: text.into(), sum, spec, ink, lines: OnceCell::new() })
    }

    /// All axes that are as large as those of the text, with the ink that lies on its graphs there and
    /// is as thick as they are.
    fn fits<'b>(&self, crossings: &'b [Crossing]) -> Vec<Fit<'b>> {
        let fit = |axes: &'b Crossing| {
            let frame = axes.frame(&self.spec.frame)?;
            Some(Fit { axes, frame, area: axes.area(AROUND), shown: 0.0, stray: 0.0, is_missing: Vec::new(), is_own: false })
        };
        let mut fits: Vec<Fit> = crossings.iter().filter_map(fit).collect();
        self.weigh(&mut fits, &vec![true; self.spec.graphs.len()], |frame, stroke| {
            let is_like = |graph: &Graph| (stroke.width / (graph.ink.width * frame.scale() as f32) - 1.0).abs() < OTHER_THICKNESS;
            self.graphs_at(frame, stroke, is_like)
        });
        fits
    }

    /// Finds out what of the ink lies where the text draws something, in all of these axes.
    fn compare(&self, fits: &mut [Fit]) {
        let is_drawn = |i: usize| self.lines().iter().any(|(key, _)| *key == Key::Curve(i));
        let is_missing: Vec<bool> = (0..self.spec.graphs.len()).map(is_drawn).collect();
        self.weigh(fits, &is_missing, |frame, stroke| self.graphs_at(frame, stroke, |_| true).or_else(|| self.part_at(frame, stroke)));
    }

    /// Gives each stroke to the axes in which it lies on something. When there are several, it is the ones
    /// right below it: they were drawn with it. `lies_on` says on what: some graphs, or none of them.
    fn weigh(&self, fits: &mut [Fit], is_missing: &[bool], lies_on: impl Fn(&Frame, &StrokeData) -> Option<Vec<usize>>) {
        for fit in fits.iter_mut() {
            (fit.shown, fit.stray, fit.is_missing) = (0.0, 0.0, is_missing.to_vec());
        }
        for written in &self.ink {
            let around = fits.iter().enumerate().filter(|(_, fit)| fit.has_around(&written.bounds));
            let on = around.filter_map(|(i, fit)| Some((fit.way_to(written.index), i, lies_on(&fit.frame, written.stroke)?)));
            match on.min() {
                Some((_, i, graphs)) => {
                    fits[i].shown += written.length();
                    graphs.into_iter().for_each(|graph| fits[i].is_missing[graph] = false);
                }
                None => fits.iter_mut().filter(|fit| fit.has_around(&written.bounds)).for_each(|fit| fit.stray += written.length()),
            }
        }
    }

    /// The graphs among those that `may` be it on which the stroke lies in this frame, by a few of its points.
    fn graphs_at(&self, frame: &Frame, stroke: &StrokeData, may: impl Fn(&Graph) -> bool) -> Option<Vec<usize>> {
        let place = Place::of(frame);
        let near = CLOSE * place.scale().min(1.0) / place.scale();
        let last = stroke.samples.len() - 1;
        let is_on = |graph: &Graph| {
            let mut term = graph.function.term.evaluator();
            (0..GRAPH_LOOKS.min(last + 1)).all(|i| {
                let p = stroke.samples[i * last / (GRAPH_LOOKS - 1).min(last).max(1)].pos();
                let p = place.back(dvec2(f64::from(p.x), f64::from(p.y)));
                let heights = [p.x - near, p.x, p.x + near].map(|x| -term.at(x / frame.tick.x * frame.unit.x) / frame.unit.y * frame.tick.y);
                let (top, bottom) = heights.iter().fold((f64::INFINITY, f64::NEG_INFINITY), |(top, bottom), y| (top.min(*y), bottom.max(*y)));
                (top - near..=bottom + near).contains(&p.y)
            })
        };
        let graphs: Vec<usize> = self.spec.graphs.iter().enumerate().filter(|(_, graph)| may(graph) && is_on(graph)).map(|(i, _)| i).collect();
        (!graphs.is_empty()).then_some(graphs)
    }

    fn lines(&self) -> &[(Key, Track)] {
        self.lines.get_or_init(|| {
            let bare = Spec { sliders: Vec::new(), ..self.spec.clone() };
            let drawn = parts(&bare).unwrap_or_default();
            let lines = drawn.into_iter().flat_map(|part| {
                let strokes: Vec<Vec<DVec2>> = part.strokes.iter().filter(|stroke| stroke.shape.is_none()).map(points).collect();
                part.lines.into_iter().chain(strokes).filter(|line| line.len() > 1).map(move |line| (part.key, Track::new(line)))
            });
            lines.collect()
        })
    }

    /// The part of the drawing on which all of the stroke lies in this frame, when it is a graph.
    fn part_at(&self, frame: &Frame, stroke: &StrokeData) -> Option<Vec<usize>> {
        let place = Place::of(frame);
        let near = CLOSE * place.scale().min(1.0) / place.scale();
        let points: Vec<DVec2> = points(stroke).into_iter().map(|p| place.back(p)).collect();
        let (key, _) = self.lines().iter().find(|(_, line)| points.iter().all(|p| line.nearest(*p, near).is_some()))?;
        Some(if let Key::Curve(i) = key { vec![*i] } else { Vec::new() })
    }
}

/// The plots on the page that show the texts. Every arrow belongs to one of them, to the one of which the
/// most ink lies in its axes. Where all graphs have ink nothing has to be drawn to know that.
fn plots(crossings: &[Crossing], texts: &[Text], elements: &ElementList, has_rival: impl Fn(&Fit) -> bool) -> Vec<Vec<Plot>> {
    let mut plots: Vec<Vec<Plot>> = texts.iter().map(|_| Vec::new()).collect();
    let mut used: HashSet<usize> = HashSet::new();
    let mut fits: Vec<Vec<Fit>> = texts.iter().map(|text| text.fits(crossings)).collect();
    for is_drawn in [false, true] {
        if is_drawn {
            for (text, fits) in texts.iter().zip(&mut fits) {
                let is_open = |fit: &Fit| !fit.is_own && text.ink.iter().any(|written| fit.has_around(&written.bounds));
                if fits.iter().any(is_open) {
                    text.compare(fits);
                }
            }
        }
        let is_plot = |fit: &Fit| !fit.is_own && fit.is_plot() && (is_drawn || !fit.is_missing.contains(&true));
        let mut found: Vec<(f64, usize, usize)> = Vec::new();
        for (t, fits) in fits.iter().enumerate() {
            found.extend(fits.iter().enumerate().filter(|(_, fit)| is_plot(fit)).map(|(i, fit)| (fit.shown, t, i)));
        }
        found.sort_by(|a, b| b.0.total_cmp(&a.0));
        for (_, t, i) in found {
            let Crossing { x, y, .. } = *fits[t][i].axes;
            if !used.contains(&x) && !used.contains(&y) {
                used.extend([x, y]);
                if !has_rival(&fits[t][i]) {
                    fits[t][i].is_own = true;
                    plots[t].push(Plot { axes: (x, y), frame: fits[t][i].frame, id: elements[x].id().max(elements[y].id()), created_ms: elements[y].created_ms() });
                }
            }
        }
        for fits in &mut fits {
            fits.retain(|fit| fit.is_own || !used.contains(&fit.axes.x) && !used.contains(&fit.axes.y));
        }
    }
    plots
}

/// Which copy of a slider belongs to which plot: first the one that lies as remembered, then the one that
/// is more than a rest, then the one that lies to it as others lie to theirs, because they were copied
/// together. Then what was drawn or put on the page with the axes goes by the order in which that was
/// done, and of all others the first one is the slider.
fn pairs(group: &Group, plots: &[Plot], copies: &[Copy], elements: &ElementList) -> Vec<(usize, usize)> {
    let origin = group.drawing.slider.origin;
    // Without decimals the place in the text is a rounded one.
    let rounded = if origin.x.fract() == 0.0 && origin.y.fract() == 0.0 { 0.5 } else { 0.0 };
    let way = |plot: &Plot, copy: &Copy| copy.place.on_page(origin) - Place::of(&plot.frame).on_page(origin);
    let cell = |way: DVec2| (way.x / ALIKE).round() as i64;
    let mut ways: HashMap<(i64, i64), usize> = HashMap::new();
    for way in plots.iter().flat_map(|plot| copies.iter().map(move |copy| way(plot, copy))) {
        *ways.entry((cell(way), cell(dvec2(way.y, 0.0)))).or_default() += 1;
    }
    let mut all: Vec<_> = Vec::new();
    for (p, plot) in plots.iter().enumerate() {
        for (c, copy) in copies.iter().enumerate() {
            let way = way(plot, copy);
            let is_exact = way.x.abs() <= CLOSE + rounded * plot.frame.stretch.x && way.y.abs() <= CLOSE + rounded * plot.frame.stretch.y;
            let (x, y) = (cell(way), cell(dvec2(way.y, 0.0)));
            let alike: usize = (x - 1..=x + 1).flat_map(|x| (y - 1..=y + 1).map(move |y| (x, y))).filter_map(|cell| ways.get(&cell)).sum();
            let strokes = || copy.lines.iter().map(|line| &elements[group.trace(line).index]);
            let first = strokes().map(|stroke| stroke.id()).min().unwrap_or(0);
            let is_with = strokes().any(|stroke| stroke.created_ms() == plot.created_ms);
            let order = (if is_with { 0 } else { first }, first < plot.id, first.abs_diff(plot.id));
            all.push(((!is_exact, !group.is_most(copy), Reverse(alike), !is_with, order), p, c));
        }
    }
    all.sort_unstable();
    let mut pairs: Vec<(usize, usize)> = Vec::new();
    for (_, p, c) in all {
        if !pairs.iter().any(|(plot, copy)| *plot == p || *copy == c) {
            pairs.push((p, c));
        }
    }
    pairs
}

/// All sliders among the elements of a page whose plots are there too, from the bottom to the top.
pub(super) fn find(elements: &ElementList) -> Vec<Knob> {
    let strokes: Vec<(usize, &StrokeData)> = elements.iter().enumerate().filter_map(|(i, e)| Some((i, e.as_stroke()?.data()))).collect();
    let mut linked: HashMap<(u32, Parameter), Vec<(Trace, Piece)>> = HashMap::new();
    let (mut sums, mut scraps) = (Vec::new(), Vec::new());
    for (i, stroke) in strokes.iter().filter(|(_, stroke)| is_linked(stroke)) {
        match Link::of(stroke) {
            Some(link) => {
                linked.entry((link.sum, link.letter)).or_default().push((Trace::new(*i, stroke), link.piece));
                sums.push(link.sum);
            }
            None => scraps.push(Trace::new(*i, stroke)),
        }
    }
    if sums.is_empty() {
        return Vec::new();
    }
    let Some(crossings) = crossings(&strokes).filter(|crossings| !crossings.is_empty() && crossings.len() <= MAX_CROSSINGS) else {
        return Vec::new();
    };

    let (places, carrying): (Vec<usize>, Vec<&StrokeData>) = strokes.iter().filter(|(_, stroke)| carries(stroke)).copied().unzip();
    let index = Index::new(carrying);
    let mut seen = HashSet::new();
    let sums = sums.into_iter().rev().filter(|sum| seen.insert(*sum) && index.numbers(*sum).next().is_some()).take(MAX_PLOTS);
    let texts: Vec<Text> = sums.filter_map(|sum| Text::new(sum, &index, &places)).collect();
    // Axes may belong to a plot without sliders: the ink right above them says to which one.
    let has_rival = |fit: &Fit| {
        let above = places.partition_point(|place| *place < fit.axes.x.max(fit.axes.y));
        let sum = (above < places.len()).then(|| index.sum(above).whole()).flatten().filter(|sum| !texts.iter().any(|text| text.sum == *sum));
        sum.and_then(|sum| Text::new(sum, &index, &places)).is_some_and(|other| {
            let mut fits = other.fits(std::slice::from_ref(fit.axes));
            other.compare(&mut fits);
            fits.iter().any(|rival| rival.is_plot() && rival.shown > fit.shown)
        })
    };
    let mut groups: Vec<Group> = Vec::new();
    let mut found: Vec<(Knob, usize, Place)> = Vec::new();
    let mut looks = MAX_LOOKS;
    for (text, plots) in texts.iter().zip(plots(&crossings, &texts, elements, has_rival)) {
        for slider in text.spec.sliders.iter().filter(|_| !plots.is_empty()) {
            let Some(traces) = linked.remove(&(text.sum, slider.letter)) else {
                continue;
            };
            let group = Group { traces, drawing: Drawing::new(&text.spec, slider) };
            let copies = group.copies(&plots, &mut looks);
            let pairs = pairs(&group, &plots, &copies, elements);
            found.extend(pairs.into_iter().map(|(plot, copy)| (group.knob(&copies[copy], &plots[plot], text), groups.len(), copies[copy].place)));
            groups.push(group);
        }
    }
    // Pieces too short to say anything belong to the slider on which they lie. A line that speaks of another
    // text never does.
    for scrap in &scraps {
        for (knob, group, place) in &mut found {
            let drawing = &groups[*group].drawing;
            if let Some(on) = drawing.line_at(place, scrap, None, |_| true) {
                knob.strokes.push((scrap.index, drawing.lines[on.line].key));
                break;
            }
        }
    }
    for (knob, group, _) in &mut found {
        let is_cut = |key: &Key| matches!(key, Key::Ring(_)) && !knob.is_whole;
        let is_gone = |key: &Key| key.words().is_some() && (is_cut(key) || !knob.strokes.iter().any(|(_, there)| there == key));
        knob.without = groups[*group].drawing.keys.iter().copied().filter(is_gone).collect();
        knob.strokes.sort_unstable_by_key(|(i, _)| *i);
    }
    let mut knobs: Vec<Knob> = found.into_iter().map(|(knob, ..)| knob).collect();
    knobs.sort_by_key(|knob| knob.strokes.last().map(|(i, _)| *i));
    knobs
}
