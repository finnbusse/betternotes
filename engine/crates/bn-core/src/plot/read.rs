//! Finds a coordinate system in the selected ink and reads its scale, so that a graph can be
//! added to axes that have been moved, stretched or stored in the meantime.
//!
//! The axes are two arrows that cross, the ticks are lines across them. Their size tells how far
//! the system has been stretched since [`super::axes`] drew it; with that undone, the numbers
//! are compared stroke by stroke with the alphabet of [`super::digits`], and each one must stand
//! exactly where it belongs. A unit counts as read when at least two numbers of its axis agree
//! on it and none contradicts, so half a number (`1` left of `10`) never passes for another one.

use std::collections::HashMap;

use super::axes::{Layout, Scale, TICK};
use super::digits;
use crate::geom::{dvec2, vec2, DVec2, Rect, Vec2};
use crate::model::{Element, ShapeKind, StrokeData, STROKE_EXACT_COLOR, STROKE_POLYLINE};
use crate::page::PageView;

/// How far a line may be from horizontal or vertical, per pt of its length and in pt.
const SKEW: (f64, f64) = (1e-3, 0.02);
/// How much the ticks of one axis may differ in length and centring, as a share of the length.
const TICK_SLACK: f64 = 0.05;
/// How far a tick may be from its place, as a share of the tick distance.
const PLACE_SLACK: f64 = 0.02;
/// How far a point of a digit may be from its place, in digit heights.
const DIGIT_SLACK: f64 = 0.05;
/// More pairs of crossing arrows are no coordinate system.
const MAX_CROSSINGS: usize = 256;

/// A coordinate system on the page.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Axes {
    /// Where the axes cross, in page points.
    pub origin: Vec2,
    /// Distance of two ticks on the x and the y axis in pt.
    pub tick: Vec2,
    /// What a tick stands for on the x axis, `None` when the numbers do not say.
    pub unit_x: Option<f64>,
    /// What a tick stands for on the y axis, `None` when the numbers do not say.
    pub unit_y: Option<f64>,
    /// Extent of the axes.
    pub area: Rect,
    /// How many functions are drawn in them.
    pub functions: usize,
}

impl Axes {
    /// The layout of `NativeEngine.plotReadAxes`: origin, tick distances, units (NaN when
    /// unknown), area and number of functions.
    pub fn to_array(&self) -> [f32; 11] {
        let [unit_x, unit_y] = [self.unit_x, self.unit_y].map(|unit| unit.map_or(f32::NAN, |unit| unit as f32));
        let [l, t, r, b] = self.area.to_array();
        [self.origin.x, self.origin.y, self.tick.x, self.tick.y, unit_x, unit_y, l, t, r, b, self.functions as f32]
    }
}

/// A line along one of the two directions.
#[derive(Clone, Copy)]
struct Span {
    /// Place across the direction.
    at: f64,
    from: f64,
    to: f64,
}

impl Span {
    fn horizontal(from: Vec2, to: Vec2) -> Option<Span> {
        Span::new([from.x, from.y, to.x, to.y])
    }

    fn vertical(from: Vec2, to: Vec2) -> Option<Span> {
        Span::new([from.y, from.x, to.y, to.x])
    }

    fn new(ends: [f32; 4]) -> Option<Span> {
        let [from, at_from, to, at_to] = ends.map(f64::from);
        let straight = (at_from - at_to).abs() <= SKEW.0 * (to - from).abs() + SKEW.1;
        (straight && from != to).then_some(Span { at: 0.5 * (at_from + at_to), from, to })
    }

    fn length(&self) -> f64 {
        (self.to - self.from).abs()
    }

    fn contains(&self, at: f64) -> bool {
        let (low, high) = (self.from.min(self.to), self.from.max(self.to));
        at >= low - SKEW.1 && at <= high + SKEW.1
    }
}

/// The ticks of one axis.
#[derive(Clone, Copy)]
struct Ticks {
    distance: f64,
    /// Length of a tick compared to a new one: how far the system was stretched across.
    stretch: f64,
}

/// Finds the ticks among the `lines` across an axis at the height `axis.at` with the origin at
/// `origin`. `None` without ticks, or when they are not evenly spaced from the origin on.
fn ticks(axis: &Span, origin: f64, lines: &[Span]) -> Option<Ticks> {
    let centred = |l: &&Span| (0.5 * (l.from + l.to) - axis.at).abs() <= TICK_SLACK * l.length() && axis.contains(l.at);
    let mut crossing: Vec<Span> = lines.iter().filter(centred).copied().collect();
    crossing.sort_by(|a, b| a.length().total_cmp(&b.length()));
    let length = crossing.get(crossing.len() / 2)?.length();
    let mut places: Vec<f64> =
        crossing.iter().filter(|l| (l.length() - length).abs() <= TICK_SLACK * length).map(|l| l.at - origin).filter(|at| at.abs() > SKEW.1).collect();

    // The smallest distance on either side, the origin included.
    places.sort_by(f64::total_cmp);
    let first = places.partition_point(|at| *at < 0.0);
    places.insert(first, 0.0);
    let rough = places.windows(2).map(|w| w[1] - w[0]).filter(|gap| *gap > SKEW.1).fold(f64::INFINITY, f64::min);
    if !rough.is_finite() {
        return None;
    }
    // Every tick further out tells the distance more precisely.
    places.sort_by(|a, b| a.abs().total_cmp(&b.abs()));
    let mut distance = rough;
    for at in places.iter().filter(|at| **at != 0.0) {
        let k = (at / distance).round();
        if k == 0.0 || (at - k * distance).abs() > PLACE_SLACK * rough {
            return None;
        }
        distance = at / k;
    }
    Some(Ticks { distance, stretch: length / (2.0 * TICK) })
}

/// The strokes of the alphabet by their number of points.
struct Alphabet {
    glyphs: Vec<(&'static digits::Glyph, Vec<Vec<DVec2>>)>,
    /// Glyphs whose first stroke has this many points.
    by_first: HashMap<usize, Vec<usize>>,
}

impl Alphabet {
    fn new() -> Alphabet {
        let glyphs: Vec<_> = digits::alphabet().iter().map(|glyph| (glyph, digits::strokes_of(glyph).collect::<Vec<_>>())).collect();
        let mut by_first: HashMap<usize, Vec<usize>> = HashMap::new();
        for (i, (_, strokes)) in glyphs.iter().enumerate() {
            by_first.entry(strokes[0].len()).or_default().push(i);
        }
        Alphabet { glyphs, by_first }
    }

    /// The glyph the `lines` begin with, and where its baseline starts.
    fn find(&self, lines: &[Vec<DVec2>], height: f64) -> Option<(&'static digits::Glyph, usize, DVec2)> {
        let candidates = self.by_first.get(&lines.first()?.len())?;
        candidates.iter().map(|i| &self.glyphs[*i]).find_map(|(glyph, strokes)| {
            let (p, first) = (lines[0][0], strokes[0][0]);
            let start = dvec2(p.x - first.x * height, p.y + first.y * height);
            let fits = |line: &Vec<DVec2>, stroke: &Vec<DVec2>| {
                line.len() == stroke.len()
                    && line.iter().zip(stroke).all(|(p, q)| {
                        p.distance(dvec2(start.x + q.x * height, start.y - q.y * height)) <= DIGIT_SLACK * height
                    })
            };
            let all = lines.len() >= strokes.len() && lines.iter().zip(strokes).all(|(line, stroke)| fits(line, stroke));
            all.then_some((*glyph, strokes.len(), start))
        })
    }
}

/// A number written on the page and the start of its baseline.
struct Number {
    text: String,
    at: DVec2,
}

/// Reads the numbers among `lines`, which keep the order in which they were written.
fn numbers(lines: &[Vec<DVec2>], height: f64) -> Vec<Number> {
    let alphabet = Alphabet::new();
    let mut numbers: Vec<Number> = Vec::new();
    // Where the next character of the last number would start.
    let mut next: Option<DVec2> = None;
    let mut i = 0;
    while i < lines.len() {
        let Some((glyph, strokes, at)) = alphabet.find(&lines[i..], height) else {
            next = None;
            i += 1;
            continue;
        };
        match numbers.last_mut() {
            Some(number) if next.is_some_and(|next| next.distance(at) <= 2.0 * DIGIT_SLACK * height) => number.text.push(glyph.symbol),
            _ => numbers.push(Number { text: glyph.symbol.to_string(), at }),
        }
        next = Some(dvec2(at.x + digits::advance(glyph) * height, at.y));
        i += strokes;
    }
    numbers
}

/// The numbers of one axis.
#[derive(Default)]
struct Labels {
    /// Each number with the tick it stands at, counted from the origin.
    numbers: Vec<(String, i64)>,
    /// There is a number, or a part of one, that stands at no tick.
    misplaced: bool,
}

impl Labels {
    /// The unit all numbers agree on, `None` when they do not or when there are fewer than two.
    fn unit(&self) -> Option<f64> {
        let (text, k) = self.numbers.first()?;
        let scale = Scale::from_label(text, *k)?;
        let decimal = if self.numbers.iter().any(|(text, _)| text.contains('.')) { '.' } else { ',' };
        let agree = self.numbers.iter().all(|(text, k)| scale.label(*k, decimal).as_ref() == Some(text));
        (!self.misplaced && agree && self.numbers.iter().any(|(_, other)| other != k)).then(|| scale.unit())
    }
}

/// Finds the coordinate system in the selection of a page. `None` when there is none, or more
/// than one.
pub fn read_axes(view: &PageView) -> Option<Axes> {
    let selected = view.elements.iter().filter(|e| view.is_selected(e.id()));
    let strokes: Vec<&StrokeData> = selected.filter_map(|e| if let Element::Stroke(s) = &**e { Some(s.data()) } else { None }).collect();
    let shapes = |kind: ShapeKind| {
        let shapes = strokes.iter().filter_map(|s| s.shape.as_ref()).filter(move |shape| shape.kind == kind);
        shapes.filter_map(|shape| Some((*shape.points.first()?, *shape.points.get(1)?)))
    };
    let arrows: Vec<(Vec2, Vec2)> = shapes(ShapeKind::Arrow).collect();
    let across: Vec<Span> = arrows.iter().filter_map(|(a, b)| Span::horizontal(*a, *b)).filter(|s| s.to > s.from).collect();
    let up: Vec<Span> = arrows.iter().filter_map(|(a, b)| Span::vertical(*a, *b)).filter(|s| s.to < s.from).collect();
    if across.len().saturating_mul(up.len()) > MAX_CROSSINGS {
        return None;
    }
    let horizontal: Vec<Span> = shapes(ShapeKind::Line).filter_map(|(a, b)| Span::horizontal(a, b)).collect();
    let vertical: Vec<Span> = shapes(ShapeKind::Line).filter_map(|(a, b)| Span::vertical(a, b)).collect();

    let mut found = None;
    for (x, y) in across.iter().flat_map(|x| up.iter().map(move |y| (x, y))) {
        if !(x.contains(y.at) && y.contains(x.at)) {
            continue;
        }
        if let (Some(ticks_x), Some(ticks_y)) = (ticks(x, y.at, &vertical), ticks(y, x.at, &horizontal)) {
            if found.replace((x, y, ticks_x, ticks_y)).is_some() {
                return None;
            }
        }
    }
    let (x, y, ticks_x, ticks_y) = found?;

    // The writing as it was before the system was stretched, relative to the origin. A tick of
    // one axis lies in the direction of the other.
    let stretch = dvec2(ticks_y.stretch, ticks_x.stretch);
    let layout = Layout::new(dvec2(ticks_x.distance / stretch.x, ticks_y.distance / stretch.y));
    // Whether the ink keeps its colour on every ground says nothing about what it is.
    let writing = strokes.iter().filter(|s| s.shape.is_none() && s.flags & !STROKE_EXACT_COLOR == STROKE_POLYLINE);
    let lines: Vec<Vec<DVec2>> = writing
        .filter(|s| s.samples.len() <= digits::MAX_POINTS)
        .map(|s| s.samples.iter().map(|p| dvec2((f64::from(p.x) - y.at) / stretch.x, (f64::from(p.y) - x.at) / stretch.y)).collect())
        .collect();
    let slack = 2.0 * DIGIT_SLACK * layout.height;
    let nearest = |distance: f64, stretch: f64, ticks: &Ticks| (distance * stretch / ticks.distance).round() as i64;
    let (mut below, mut beside) = (Labels::default(), Labels::default());
    for Number { text, at } in numbers(&lines, layout.height) {
        // A number in the row of an axis must stand at one of its ticks.
        let k_x = nearest(at.x - layout.below(&text, 0).x, stretch.x, &ticks_x);
        let k_y = nearest(layout.beside(&text, 0).y - at.y, stretch.y, &ticks_y);
        let (place_x, place_y) = (layout.below(&text, k_x), layout.beside(&text, k_y));
        if at.distance(place_x) <= slack {
            below.numbers.push((text, k_x));
        } else if at.distance(place_y) <= slack {
            beside.numbers.push((text, k_y));
        } else {
            below.misplaced |= (at.y - place_x.y).abs() <= slack;
            beside.misplaced |= (at.y - place_y.y).abs() <= slack;
        }
    }
    // Longer than anything that is written or a dash.
    let is_graph = |s: &&StrokeData| {
        let bounds = Rect::from_points(s.samples.iter().map(|p| p.pos()));
        f64::from(bounds.r - bounds.l) >= ticks_x.distance || f64::from(bounds.b - bounds.t) >= ticks_y.distance
    };
    let polylines = strokes.iter().copied().filter(|s| s.shape.is_none() && s.flags & !STROKE_EXACT_COLOR == STROKE_POLYLINE);
    let functions = usize::from(polylines.filter(is_graph).count() > 0);
    Some(Axes {
        origin: vec2(y.at as f32, x.at as f32),
        tick: vec2(ticks_x.distance as f32, ticks_y.distance as f32),
        unit_x: below.unit(),
        unit_y: beside.unit(),
        area: Rect { l: x.from as f32, t: y.to as f32, r: x.to as f32, b: y.from as f32 },
        functions,
    })
}
