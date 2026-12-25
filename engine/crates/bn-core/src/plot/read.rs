//! Finds a coordinate system in the selected ink and reads its scale, so that a graph can be
//! added to axes that have been moved, stretched or stored in the meantime.
//!
//! The axes are two arrows that cross, the ticks are lines across them. Their size tells how far
//! the system has been stretched since [`super::axes`] drew it; with that undone, the numbers
//! are compared stroke by stroke with the alphabet of [`super::digits`], and each one must stand
//! exactly at one of the places it can have. A unit counts as read when at least two numbers of
//! its axis agree on it and none contradicts, so half a number (`1` left of `10`) never passes
//! for another one.

use std::collections::HashMap;

use super::axes::{Layout, Scale, NAME_SCALE, TICK};
use super::digits;
use super::letters::Parameter;
use super::link::is_linked;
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
/// Heights of digits that are read, as shares of the smaller tick distance.
const DIGIT_SHARES: [f64; 2] = [0.25, 0.27];
/// Nothing that is written at an axis has more characters side by side.
const MAX_SYMBOLS: usize = 48;
/// The letters that name graphs, in their order.
const NAMES: [&str; 3] = ["f", "g", "h"];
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
    /// How many functions are drawn in them, as far as graphs and their names tell.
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
pub(super) struct Span {
    /// Place across the direction.
    pub at: f64,
    pub from: f64,
    pub to: f64,
}

impl Span {
    pub fn horizontal(from: Vec2, to: Vec2) -> Option<Span> {
        Span::new([from.x, from.y, to.x, to.y])
    }

    pub fn vertical(from: Vec2, to: Vec2) -> Option<Span> {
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

    pub fn contains(&self, at: f64) -> bool {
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
        // Nothing of what is written at a slider is ever written at an axis.
        let is_of_slider = |symbol: char| matches!(symbol, ' ' | '=') || Parameter::named(symbol).is_some();
        let known = digits::alphabet().iter().filter(|glyph| !is_of_slider(glyph.symbol));
        let glyphs: Vec<_> = known.map(|glyph| (glyph, digits::strokes_of(glyph).collect::<Vec<_>>())).collect();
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

/// Characters written side by side, and where the baseline of each one starts.
struct Writing {
    text: String,
    at: Vec<DVec2>,
}

/// Reads what is written among `lines`, which keep the order in which they were written.
fn writings(lines: &[Vec<DVec2>], height: f64) -> Vec<Writing> {
    let alphabet = Alphabet::new();
    let mut writings: Vec<Writing> = Vec::new();
    // Where the next character of the last one would start.
    let mut next: Option<DVec2> = None;
    let mut i = 0;
    while i < lines.len() {
        let Some((glyph, strokes, at)) = alphabet.find(&lines[i..], height) else {
            next = None;
            i += 1;
            continue;
        };
        match writings.last_mut() {
            Some(writing) if next.is_some_and(|next| next.distance(at) <= 2.0 * DIGIT_SLACK * height) => {
                writing.text.push(glyph.symbol);
                writing.at.push(at);
            }
            _ => writings.push(Writing { text: glyph.symbol.to_string(), at: vec![at] }),
        }
        next = Some(dvec2(at.x + digits::advance(glyph) * height, at.y));
        i += strokes;
    }
    writings
}

/// A part of what is written that can be a number of an axis.
struct Number {
    /// Index of the character behind it.
    end: usize,
    text: String,
    /// The ticks it can belong to, counted from the origin.
    ticks: Vec<i64>,
}

/// The numbers something written at an axis can consist of, by the index of their first
/// character. Usually there is one, but two numbers can stand as close as two digits of one.
struct Reading(Vec<Vec<Number>>);

impl Reading {
    /// Reads `symbols`, whose baselines start at `at`, at the x axis (`axis` 0) or the y axis (1).
    fn new(symbols: &[char], at: &[DVec2], layout: &Layout, axis: usize) -> Reading {
        let slack = 2.0 * DIGIT_SLACK * layout.height;
        let number = |start: usize, end: usize| {
            let text: String = symbols[start..end].iter().collect();
            let (places, step) = match axis {
                0 => (layout.at_x(&text, 0), dvec2(layout.tick.x, 0.0)),
                _ => (layout.at_y(&text, 0), dvec2(0.0, -layout.tick.y)),
            };
            let tick = |place: &DVec2| {
                let k = if axis == 0 { (at[start].x - place.x) / step.x } else { (at[start].y - place.y) / step.y }.round();
                (at[start].distance(*place + step * k) <= slack).then_some(k as i64)
            };
            let ticks: Vec<i64> = places.iter().filter_map(tick).collect();
            (!ticks.is_empty()).then_some(Number { end, text, ticks })
        };
        Reading((0..symbols.len()).map(|start| (start + 1..=symbols.len()).filter_map(|end| number(start, end)).collect()).collect())
    }

    /// The ticks of numbers that make up all that is written, when `tick` finds one for each.
    fn ticks(&self, tick: impl Fn(&Number) -> Option<i64>) -> Option<Vec<i64>> {
        // Back to front: the ticks from each character on.
        let mut from: Vec<Option<Vec<i64>>> = vec![None; self.0.len()];
        from.push(Some(Vec::new()));
        for (start, numbers) in self.0.iter().enumerate().rev() {
            from[start] = numbers.iter().find_map(|number| {
                let mut ticks = from[number.end].clone()?;
                ticks.push(tick(number)?);
                Some(ticks)
            });
        }
        from.swap_remove(0)
    }

    fn is_possible(&self) -> bool {
        self.ticks(|number| number.ticks.first().copied()).is_some()
    }
}

/// The numbers of one axis.
#[derive(Default)]
struct Labels {
    readings: Vec<Reading>,
    /// There is a number, or a part of one, that stands at no tick.
    misplaced: bool,
}

impl Labels {
    /// The scale all numbers agree on, `None` when they do not or when there are fewer than two.
    fn scale(&self) -> Option<Scale> {
        if self.misplaced {
            return None;
        }
        let point = self.readings.iter().flat_map(|reading| &reading.0).flatten().any(|number| number.text.contains('.'));
        let decimal = if point { '.' } else { ',' };
        let mut found = None;
        for number in self.readings.first()?.0.iter().flatten() {
            for scale in number.ticks.iter().filter_map(|k| Scale::from_label(&number.text, *k)) {
                if self.agrees(scale, decimal) && found.replace(scale).is_some_and(|other| other != scale) {
                    return None;
                }
            }
        }
        found
    }

    /// Whether everything can be read as numbers of `scale`, at two ticks or more.
    fn agrees(&self, scale: Scale, decimal: char) -> bool {
        let tick = |number: &Number| number.ticks.iter().copied().find(|k| scale.label(*k, decimal).as_ref() == Some(&number.text));
        let ticks: Option<Vec<Vec<i64>>> = self.readings.iter().map(|reading| reading.ticks(tick)).collect();
        ticks.is_some_and(|ticks| {
            let mut ticks = ticks.iter().flatten();
            ticks.next().is_some_and(|first| ticks.any(|k| k != first))
        })
    }
}

/// Assigns the numbers among `lines` to the ticks of both axes, x first.
fn labels(lines: &[Vec<DVec2>], layout: &Layout) -> [Labels; 2] {
    let slack = 2.0 * DIGIT_SLACK * layout.height;
    let mut labels = <[Labels; 2]>::default();
    for Writing { text, at } in writings(lines, layout.height) {
        let symbols: Vec<char> = text.chars().collect();
        // Neither a name nor its short lines, which look like signs, are numbers.
        let is_digit = |c: &char| c.is_ascii_digit() || *c == 'π';
        if !(symbols.iter().any(is_digit) && symbols.iter().all(|c| is_digit(c) || "-,.".contains(*c))) {
            continue;
        }
        // Whatever has that many characters is not from here, and is misplaced where it stands.
        let at_axis = |axis: usize| (symbols.len() <= MAX_SYMBOLS).then(|| Reading::new(&symbols, &at, layout, axis)).filter(Reading::is_possible);
        match (at_axis(0), at_axis(1)) {
            (Some(x), None) => labels[0].readings.push(x),
            (None, Some(y)) => labels[1].readings.push(y),
            // It could belong to either axis, so it says nothing about one of them.
            (Some(_), Some(_)) => {}
            (None, None) => {
                let off_row = |place: &DVec2| (at[0].y - place.y).abs();
                let off_tick = |place: &DVec2| {
                    let off = at[0].y - place.y;
                    (off - (off / layout.tick.y).round() * layout.tick.y).abs()
                };
                labels[0].misplaced |= layout.at_x(&text, 0).iter().any(|place| off_row(place) <= slack);
                labels[1].misplaced |= layout.at_y(&text, 0).iter().any(|place| off_tick(place) <= slack);
            }
        }
    }
    labels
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
    let tick = dvec2(ticks_x.distance / stretch.x, ticks_y.distance / stretch.y);
    // Whether the ink keeps its colour on every ground says nothing about what it is.
    // The sliders of a plot are neither its numbers nor its graphs.
    let polylines = || strokes.iter().filter(|s| s.shape.is_none() && s.flags & !STROKE_EXACT_COLOR == STROKE_POLYLINE && !is_linked(s));
    let lines: Vec<Vec<DVec2>> = polylines()
        .filter(|s| s.samples.len() <= digits::MAX_POINTS)
        .map(|s| s.samples.iter().map(|p| dvec2((f64::from(p.x) - y.at) / stretch.x, (f64::from(p.y) - x.at) / stretch.y)).collect())
        .collect();
    // Of the two heights the digits can have, the one with which more of them are digits.
    let digits_in = |labels: &[Labels; 2]| labels.iter().flat_map(|axis| &axis.readings).map(|reading| reading.0.len()).sum::<usize>();
    let [small, large] = DIGIT_SHARES.map(|share| Layout::with_digits(tick, share)).map(|layout| (layout, labels(&lines, &layout)));
    let (layout, [across_labels, up_labels]) = if digits_in(&large.1) > digits_in(&small.1) { large } else { small };
    let names = writings(&lines, NAME_SCALE * layout.height);
    let named = names.iter().filter_map(|name| NAMES.iter().position(|letter| *letter == name.text)).max().map_or(0, |last| last + 1);
    // A graph is longer than anything that is written.
    let has_graph = polylines().any(|s| {
        let bounds = Rect::from_points(s.samples.iter().map(|p| p.pos()));
        f64::from(bounds.r - bounds.l) >= ticks_x.distance || f64::from(bounds.b - bounds.t) >= ticks_y.distance
    });
    Some(Axes {
        origin: vec2(y.at as f32, x.at as f32),
        tick: vec2(ticks_x.distance as f32, ticks_y.distance as f32),
        unit_x: across_labels.scale().map(Scale::unit),
        unit_y: up_labels.scale().map(Scale::unit),
        area: Rect { l: x.from as f32, t: y.to as f32, r: x.to as f32, b: y.from as f32 },
        functions: named.max(usize::from(has_graph)),
    })
}
