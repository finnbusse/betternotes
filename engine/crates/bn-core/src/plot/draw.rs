//! Draws a plot part by part: axes, ticks, numbers, graphs, crosses, names and sliders.
//!
//! Everything is worked out in the lengths it had before the plot was stretched, so that a graph
//! that is added to axes that have been made smaller fits to them, and put on the page at the end.

use std::borrow::Cow;

use super::axes;
use super::places::{Curve, Places};
use super::polyline::{self, dashes, outside, without_gaps};
use super::sample::{trace, Window};
use super::spec::{Frame, Function, Graph, Ink, Key, Mark, Name, Spec, MARK_WIDTH};
use super::special::holes_between;
use crate::error::Result;
use crate::geom::{dvec2, DVec2};
use crate::model::{Brush, Sample, ShapeKind, ShapeMeta, StrokeData, STROKE_EXACT_COLOR, STROKE_POLYLINE};
use crate::shapes::shape_samples;

/// Most points of one stroke; longer graphs continue in the next one.
pub(super) const MAX_STROKE_POINTS: usize = 2_000;
/// Dash and gap of a dashed graph in pt, and in widths of its line, whichever is longer.
const DASH: (f64, f64) = (5.0, 3.5);
const DASH_WIDTHS: (f64, f64) = (3.5, 2.5);
/// About as many dashes a graph has at most; on longer ones they are longer too.
const MAX_DASHES: f64 = 2_000.0;
/// Space between the graphs and the tips of the axes, in pt.
const END_GAP: f64 = 9.0;
/// Width of the line of names of graphs, in pt.
pub(super) const NAME_WIDTH: f32 = 1.1;
/// Radius of the ring at a hole, to the middle of its line, and the width of that, in pt.
const RING: f64 = 1.9;
const RING_WIDTH: f64 = 1.0;
/// Number of straight pieces of a ring.
const RING_PIECES: usize = 32;
/// Rings closer to each other would touch: then there are none.
const RING_SPACE: f64 = 5.0;
/// Most rings of a graph.
const MAX_RINGS: usize = 200;
/// Holes are looked for in steps of this many pt.
const HOLE_STEP: f64 = 0.5;
/// Half of an arm of a cross, in pt: upright it would be 6.2 pt wide and high.
const ARM: f64 = 3.1 * std::f64::consts::SQRT_2;
/// How far beyond the edge of the graphs a cross may stand, in pt: the edge arrives rounded.
const EDGE_SLACK: f64 = 0.01;

/// A part of a plot.
#[derive(Clone, Debug)]
pub(super) struct Part {
    pub key: Key,
    pub strokes: Vec<StrokeData>,
    /// For a graph: its lines on the page, without dashes and with everything that was rubbed out.
    pub lines: Vec<Vec<DVec2>>,
    /// The places of its holes, whose rings are the last strokes.
    pub rings: Vec<f64>,
}

/// Turns lines of a frame into strokes.
pub(super) struct Pen<'a> {
    pub frame: &'a Frame,
    /// Flags all strokes have.
    pub flags: u8,
    pub strokes: Vec<StrokeData>,
}

impl Pen<'_> {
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
        let shape = ShapeMeta { kind, points: points.iter().map(|p| self.frame.on_page(*p).rounded()).collect() };
        self.stroke(ink, 0, shape_samples(&shape), Some(shape));
    }

    pub fn line(&mut self, ink: Ink, points: &[DVec2]) {
        let mut samples: Vec<Sample> = points.iter().filter_map(|p| Sample::at(self.frame.on_page(*p).rounded())).collect();
        samples.dedup();
        let mut start = 0;
        while start + 1 < samples.len() {
            let end = (start + MAX_STROKE_POINTS).min(samples.len());
            self.stroke(ink, STROKE_POLYLINE, samples[start..end].to_vec(), None);
            start = end - 1;
        }
    }

    /// The strokes so far as the part `key`.
    pub fn part(&mut self, key: Key) -> Part {
        Part { key, strokes: std::mem::take(&mut self.strokes), lines: Vec::new(), rings: Vec::new() }
    }
}

impl Frame {
    /// The part of the area with graphs in it, as the sampler sees it. Where an axis begins at the
    /// origin the graphs end there: what is left of it is only the end of the other axis.
    fn window(&self) -> Window {
        let from_left = self.left < 0.0 && axes::begins_at_origin(self.left, self.tick.x);
        let from_below = self.bottom > 0.0 && axes::begins_at_origin(-self.bottom, self.tick.y);
        Window {
            left: if from_left { 0.0 } else { self.left },
            top: self.top + END_GAP,
            right: self.right - END_GAP,
            bottom: if from_below { 0.0 } else { self.bottom },
            x_per_pt: self.unit.x / self.tick.x,
            pt_per_y: self.tick.y / self.unit.y,
        }
    }
}

/// A graph as lines, interrupted at its holes.
#[derive(Default)]
struct Traced {
    lines: Vec<Vec<DVec2>>,
    /// The holes: x of the function, and where they are.
    rings: Vec<(f64, DVec2)>,
}

impl Traced {
    fn new(function: &Function, width: f64, window: &Window) -> Traced {
        let mut lines = trace(&function.term, window);
        let rings = rings(function, window);
        // The round end of the line touches the inside of the ring.
        let radius = RING.max(RING - 0.5 * RING_WIDTH + 0.5 * width);
        for (_, centre) in &rings {
            lines = lines.iter().flat_map(|line| outside(line, *centre, radius)).collect();
        }
        Traced { lines, rings }
    }

    /// The rings as something that keeps writing away.
    fn obstacles(&self) -> impl Iterator<Item = Curve> + '_ {
        self.rings.iter().map(|(_, centre)| Curve { lines: vec![ring(*centre, RING)], width: RING_WIDTH })
    }
}

/// The holes of a graph that can be seen in the window.
fn rings(function: &Function, window: &Window) -> Vec<(f64, DVec2)> {
    let steps = (window.right - window.left) / HOLE_STEP;
    if steps.is_nan() || steps <= 0.0 {
        return Vec::new();
    }
    let holes = holes_between(&function.term, window.left * window.x_per_pt, window.right * window.x_per_pt, steps as usize);
    let mut rings: Vec<(f64, DVec2)> = holes
        .into_iter()
        // Where the function has a value its slope is what both sides lead to, even if the formula
        // of the derivative has none there.
        .filter(|(x, _)| function.of.as_ref().is_none_or(|of| !of.evaluator().at(*x).is_finite()))
        .map(|(x, y)| (x, dvec2(x / window.x_per_pt, -y * window.pt_per_y)))
        .collect();
    let is_alone = |i: usize| {
        let far = |other: Option<&(f64, DVec2)>| other.is_none_or(|other| other.1.distance(rings[i].1) >= RING_SPACE);
        far(rings.get(i + 1)) && far(i.checked_sub(1).and_then(|i| rings.get(i)))
    };
    let alone: Vec<bool> = (0..rings.len()).map(is_alone).collect();
    let mut alone = alone.into_iter();
    rings.retain(|(_, p)| alone.next() == Some(true) && p.y > window.top && p.y < window.bottom);
    if rings.len() > MAX_RINGS {
        rings.clear();
    }
    rings
}

/// A circle that ends where it began.
pub(super) fn ring(centre: DVec2, radius: f64) -> Vec<DVec2> {
    let at = |i: usize| {
        let (sin, cos) = (std::f64::consts::TAU * i as f64 / RING_PIECES as f64).sin_cos();
        dvec2(centre.x + radius * cos, centre.y + radius * sin)
    };
    (0..=RING_PIECES).map(|i| at(i % RING_PIECES)).collect()
}

/// The arms of a cross, `None` when there is no such point of the graph in the window. They are
/// turned into the middle of the larger angle that the graph leaves; where it is level or has a
/// corner they stand at 45°.
fn cross(mark: &Mark, window: &Window) -> Option<[[DVec2; 2]; 2]> {
    let at = dvec2(mark.x / window.x_per_pt, -mark.function.term.evaluator().at(mark.x) * window.pt_per_y);
    let is_inside =
        at.x >= window.left - EDGE_SLACK && at.x <= window.right + EDGE_SLACK && at.y >= window.top - EDGE_SLACK && at.y <= window.bottom + EDGE_SLACK;
    if !is_inside {
        return None;
    }
    let slope = mark.function.term.height_and_slope(mark.x).map_or(0.0, |(_, slope)| slope);
    let angle = (slope * window.pt_per_y * window.x_per_pt).atan().to_degrees().rem_euclid(90.0);
    // A slope of 1 leaves two such angles. Whatever rounding made of it, it is always the same one.
    let turned = if angle < 45.0 - 1e-3 { 0.5 * (angle + 90.0) } else { 0.5 * angle };
    let (sin, cos) = turned.to_radians().sin_cos();
    let arm = |x: f64, y: f64| [dvec2(at.x - x * ARM, at.y + y * ARM), dvec2(at.x + x * ARM, at.y - y * ARM)];
    Some([arm(cos, sin), arm(-sin, cos)])
}

/// The graph that is named: one of `known`, which are drawn as `curves`, or another one. A prime names
/// the derivative of its term.
fn named<'a>(name: &Name, known: &[&Function], curves: &'a [Curve], window: &Window) -> Cow<'a, [Vec<DVec2>]> {
    let function = Function::new(name.letter.kind(), name.term.clone());
    match known.iter().position(|other| other.term == function.term) {
        Some(i) => Cow::Borrowed(&curves[i].lines),
        None => Cow::Owned(Traced::new(&function, 0.0, window).lines),
    }
}

/// The parts of a plot in drawing order.
pub(super) fn parts(spec: &Spec) -> Result<Vec<Part>> {
    let frame = &spec.frame;
    let (window, scale) = (frame.window(), frame.scale());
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
    let width = |ink: &Ink| frame.unstretched(f64::from(ink.width));
    let drawn: Vec<Traced> = spec.graphs.iter().map(|graph| Traced::new(&graph.function, width(&graph.ink), &window)).collect();
    let avoided = |(width, function): &(f64, Function)| seen.map_or_else(Traced::default, |seen| Traced::new(function, frame.unstretched(*width), &seen));
    let avoided: Vec<Traced> = spec.avoided.iter().map(avoided).collect();
    let crosses: Vec<_> = spec.marks.iter().map(|mark| cross(mark, &window)).collect();

    // All that writing gives way to, the graphs first.
    let widths = spec.graphs.iter().map(|graph| width(&graph.ink)).chain(spec.avoided.iter().map(|(width, _)| frame.unstretched(*width)));
    let all = || drawn.iter().chain(&avoided);
    let mut curves: Vec<Curve> = all().zip(widths).map(|(traced, width)| Curve { lines: traced.lines.clone(), width }).collect();
    curves.extend(all().flat_map(Traced::obstacles));
    curves.extend(spec.marks.iter().zip(&crosses).filter_map(|(mark, arms)| {
        let lines = arms.as_ref()?.iter().map(|arm| arm.to_vec()).collect();
        Some(Curve { lines, width: mark.ink.as_ref().map_or(MARK_WIDTH, width) })
    }));

    let mut places = Places::new(&curves);
    // Without a line for them the axes are on the page already. Names keep away from the usual
    // places of their numbers then.
    let drawing = match spec.axes {
        Some(_) => axes::draw(frame, spec.decimal, &mut places)?,
        None if spec.names.is_empty() => axes::Drawing::default(),
        None => axes::draw(frame, spec.decimal, &mut places).unwrap_or_default(),
    };
    let mut pen = Pen { frame, flags: if spec.exact { STROKE_EXACT_COLOR } else { 0 }, strokes: Vec::new() };
    let mut parts = Vec::new();
    if let Some(ink) = spec.axes {
        for (key, arrow) in &drawing.arrows {
            pen.shape(ink, ShapeKind::Arrow, arrow);
            parts.push(pen.part(*key));
        }
        for (key, tick) in &drawing.ticks {
            pen.shape(ink, ShapeKind::Line, tick);
            parts.push(pen.part(*key));
        }
        for (key, lines) in &drawing.writing {
            lines.iter().for_each(|line| pen.line(ink, line));
            parts.push(pen.part(*key));
        }
    }
    for (i, (graph, traced)) in spec.graphs.iter().zip(&drawn).enumerate() {
        parts.push(draw_graph(&mut pen, i, graph, traced, &window));
    }
    for (i, (mark, arms)) in spec.marks.iter().zip(&crosses).enumerate() {
        if let Some((ink, arms)) = mark.ink.zip(arms.as_ref()) {
            arms.iter().for_each(|arm| pen.line(ink, arm));
            parts.push(pen.part(Key::Mark(i)));
        }
    }
    let height = axes::NAME_SCALE * axes::Layout::new(frame.tick).height;
    // Usually a name belongs to one of those that are followed anyway, unless only a part of them is.
    let known: Vec<&Function> =
        spec.graphs.iter().map(|graph| &graph.function).chain(spec.avoided.iter().filter(|_| spec.within.is_none()).map(|(_, function)| function)).collect();
    for name in &spec.names {
        let writing = places.write_name(name.letter.text(), &named(name, &known, &curves, &window), frame, height);
        writing.iter().for_each(|line| pen.line(Ink { argb: name.argb, width: NAME_WIDTH * scale as f32 }, line));
        parts.push(pen.part(Key::Name(name.letter)));
    }
    let thin = spec.axes.as_ref().map(width);
    let sliders = spec.sliders.iter().filter(|slider| !spec.without.contains(&Key::Slider(slider.letter)));
    parts.extend(sliders.flat_map(|slider| slider.parts(spec.value(slider.letter), thin, spec.decimal, pen.flags)));
    parts.retain(|part| !part.strokes.is_empty() && !spec.without.contains(&part.key));
    Ok(parts)
}

fn draw_graph(pen: &mut Pen, index: usize, graph: &Graph, traced: &Traced, window: &Window) -> Part {
    let frame = pen.frame;
    let gaps: Vec<[f64; 2]> = graph.gaps.iter().map(|gap| gap.map(|x| x / window.x_per_pt)).collect();
    let mut draw = |line: &[DVec2]| {
        if gaps.is_empty() {
            pen.line(graph.ink, line);
        } else {
            without_gaps(line, &gaps).iter().for_each(|piece| pen.line(graph.ink, piece));
        }
    };
    if graph.dashed {
        let width = frame.unstretched(f64::from(graph.ink.width));
        let (dash, gap) = (DASH.0.max(DASH_WIDTHS.0 * width), DASH.1.max(DASH_WIDTHS.1 * width));
        let total: f64 = traced.lines.iter().map(|line| polyline::length(line)).sum();
        let longer = (total / (dash + gap) / MAX_DASHES).max(1.0);
        for dash in traced.lines.iter().flat_map(|line| dashes(line, dash * longer, gap * longer)) {
            draw(&dash);
        }
    } else {
        traced.lines.iter().for_each(|line| draw(line));
    }
    let is_there = |x: f64| !graph.gaps.iter().any(|[from, to]| x >= *from && x <= *to);
    let rings: Vec<(f64, DVec2)> = traced.rings.iter().copied().filter(|(x, _)| is_there(*x)).collect();
    let ink = Ink { width: (RING_WIDTH * frame.scale()) as f32, ..graph.ink };
    rings.iter().for_each(|(_, centre)| pen.line(ink, &ring(*centre, RING)));
    let on_page = |line: &Vec<DVec2>| line.iter().map(|p| frame.on_page(*p)).collect();
    let lines = traced.lines.iter().map(on_page).collect();
    Part { lines, rings: rings.into_iter().map(|(x, _)| x).collect(), ..pen.part(Key::Curve(index)) }
}
