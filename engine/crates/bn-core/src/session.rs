//! Stroke input sessions: wet ink between `strokeBegin` and `strokeEnd`.
//!
//! A session is either *freehand* (the stroke builder produces frozen and tail contours as
//! samples arrive) or in *shape mode* (the whole stroke is one [`Figure`] that follows
//! the pen; it is reported as tail geometry because all of it may still change). A stroke that was
//! recognised keeps the line as it is drawn, all of it, and the page gets both, the line and the figure
//! in its place, as two undo steps. While the pen is down nothing is final: when the hand draws on
//! instead of pulling the figure ([`Onward`]), the stroke glides back to its line and is freehand again,
//! and the next rest is about the whole of it.
//!
//! An [`EdgeGuide`] ties the pen to a straight edge: every sample is moved onto the edge before
//! it reaches the stroke builder, so guided ink is ordinary ink in every other respect. A guide
//! may be set, changed and cleared in mid-stroke; the session keeps the input as the pen
//! delivered it from the first guide on and rebuilds the stroke from it.

use std::sync::Arc;

use crate::error::{EngineError, Result};
use crate::geom::{vec2, DVec2, Rect, Vec2};
use crate::handwriting::written_near;
use crate::model::{Brush, Sample, ShapeKind, Stroke, StrokeData, STROKE_EXACT_COLOR, WIDTH_RANGE};
use crate::page::Page;
use crate::shapes::{self, morph::Morph, Around, Asked, Figure, Found, Hand, Motion, Onward, Pace, Pull, SNAP_ALWAYS, SNAP_SCRATCHES};
use crate::stroke::{self, pencil, Contours, Outline, StrokeBuilder, StrokeStyle};

/// `strokeBegin` flag: replace a nearly straight stroke by a straight one on `strokeEnd`.
pub const STROKE_STRAIGHTEN: u32 = 1;
/// `strokeBegin` flag: the stroke keeps its colour on every ground ([`STROKE_EXACT_COLOR`]).
pub const STROKE_EXACT: u32 = 2;

/// A figure spanned smaller than this (pt) is not committed (a tap with the shape tool).
const MIN_SHAPE_SIZE: f32 = 0.5;

/// Time (ms) in which a figure glides back to the line when the hand draws on. A hand that stops then is heard of
/// again after 120 ms, so the line is always reached.
const BACK_MS: f32 = 100.0;

/// Parses `n` samples of five floats each (`x, y, pressure, tilt, dtMs`), snapping them to the
/// storage lattice. Samples with a non-finite position are skipped.
fn parse_samples(data: &[f32], n: usize, what: &str) -> Result<Vec<Sample>> {
    let floats = n.checked_mul(5).filter(|&len| len <= data.len()).ok_or_else(|| {
        EngineError::arg(format!("{what} holds {} floats, {n} samples need {}", data.len(), n.saturating_mul(5)))
    })?;
    Ok(data[..floats].chunks_exact(5).filter_map(|s| Sample::quantized(s[0], s[1], s[2], s[3], s[4])).collect())
}

/// A straight edge the pen is tied to: the ink runs on the segment `a`-`b` and ends at its ends
/// at the latest.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct EdgeGuide {
    /// One end of the centreline of the ink.
    pub a: Vec2,
    /// The other end. When both are the same point the stroke is a dot there.
    pub b: Vec2,
    /// Nominal width of the guided stroke in pt; `None` keeps the width it was started with.
    pub width: Option<f32>,
    /// Makes the stroke a mark that begins here, wherever the pen came down, and runs towards `b`
    /// only: where the pen goes back the ink stays, so both its ends are straight however the pen
    /// is lifted.
    pub start: Option<Vec2>,
}

impl EdgeGuide {
    /// Decodes `[ax, ay, bx, by, width]` (`NativeEngine.strokeSetGuide`); a width of 0 or less
    /// keeps the width of the stroke.
    pub fn from_array([ax, ay, bx, by, width]: [f32; 5]) -> EdgeGuide {
        EdgeGuide { a: vec2(ax, ay), b: vec2(bx, by), width: if width <= 0.0 { None } else { Some(width) }, start: None }
    }

    fn check(&self) -> Result<()> {
        if !(self.a.is_finite() && self.b.is_finite() && self.start.is_none_or(|start| start.is_finite())) {
            return Err(EngineError::arg("non-finite guide"));
        }
        if let Some(width) = self.width.filter(|w| !(w.is_finite() && *w > 0.0)) {
            return Err(EngineError::arg(format!("guide width {width} is not positive")));
        }
        Ok(())
    }

    /// The point of the segment nearest to `p`. In f64 no finite guide overflows, and the only
    /// error left is that of the lattice.
    #[inline]
    fn nearest(&self, p: Vec2) -> DVec2 {
        DVec2::from(p).nearest_on_segment(self.a.into(), self.b.into())
    }
}

/// Moves the samples of a stroke onto its guide, one after the other.
#[derive(Clone, Copy)]
struct Rail {
    guide: EdgeGuide,
    /// How far a mark has come; `None` before its first sample.
    reached: Option<DVec2>,
}

impl Rail {
    fn new(guide: EdgeGuide) -> Rail {
        Rail { guide, reached: None }
    }

    /// The next sample on the segment, back on the storage lattice. Pressure, tilt and time stay.
    #[inline]
    fn project(&mut self, sample: &Sample) -> Sample {
        let mut p = self.guide.nearest(sample.pos());
        if let Some(start) = self.guide.start {
            let onwards = DVec2::from(self.guide.b) - DVec2::from(self.guide.a);
            p = match self.reached {
                None => self.guide.nearest(start),
                Some(reached) if (p - reached).dot(onwards) < 0.0 => reached,
                Some(_) => p,
            };
            self.reached = Some(p);
        }
        let p = p.rounded();
        Sample::quantized(p.x, p.y, sample.pressure, sample.tilt, sample.dt_ms).unwrap_or(*sample)
    }
}

/// A figure in shape mode and the hand that moves it.
struct Shown {
    pull: Pull,
    pace: Pace,
    /// Whether the hand draws on, for a line that has become a figure.
    onward: Option<Onward>,
}

impl Shown {
    fn new(figure: Figure, motion: Motion, around: Around) -> Shown {
        let pace = Pace::new(around.hand().glass_mm_per_pt);
        Shown { pull: Pull::new(figure, motion, around), pace, onward: None }
    }

    fn follow(&mut self, sample: &Sample) {
        let slow = self.pace.is_slow(sample.pos(), sample.dt_ms);
        self.pull.to(sample.pos(), slow);
    }

    /// Follows `sample`, and says whether the hand does not mean this figure but draws on.
    fn is_left(&mut self, sample: &Sample) -> bool {
        self.follow(sample);
        self.onward.as_mut().is_some_and(|onward| onward.draws(sample, self.pull.figure()))
    }
}

enum Mode {
    Freehand,
    /// A recognised figure that follows the pen. The builder keeps the line as it is drawn.
    Snapped(Box<Shown>),
    /// A shape of fixed kind spanned from the first to the latest sample; nothing is shown before the first one.
    Spanned(ShapeKind, Hand, Option<Box<Shown>>),
}

/// A stroke being drawn.
pub struct StrokeSession {
    page: Arc<Page>,
    argb: u32,
    flags: u32,
    created_ms: i64,
    /// Style the stroke was started with; a guide may override the width.
    style: StrokeStyle,
    builder: StrokeBuilder,
    rail: Option<Rail>,
    /// The input before it was moved onto a guide, kept once a guide has been set.
    raw: Option<Vec<Sample>>,
    /// Number of frozen contours already returned by [`StrokeSession::add`].
    reported: usize,
    mode: Mode,
    /// A figure on its way back to the line because the hand has drawn on, and since when (ms of the stroke).
    leaving: Option<(Box<Shown>, f32)>,
    /// The guide has changed since the line became a figure, so the line does not follow it yet.
    is_guide_new: bool,
    /// True until the next `add` has told the caller to drop the frozen contours it holds.
    reset_pending: bool,
}

impl StrokeSession {
    /// Starts a stroke on `page`.
    pub fn new(
        page: Arc<Page>,
        brush: Brush,
        argb: u32,
        width: f32,
        sensitivity: f32,
        flags: u32,
        created_ms: i64,
    ) -> Result<StrokeSession> {
        if !(width.is_finite() && width > 0.0) {
            return Err(EngineError::arg(format!("stroke width {width} is not positive")));
        }
        let style = StrokeStyle {
            brush,
            width: width.clamp(WIDTH_RANGE.0, WIDTH_RANGE.1),
            // Stored with 8 bits; snapping now keeps wet and reloaded geometry identical.
            sensitivity: (if sensitivity.is_finite() { sensitivity.clamp(0.0, 1.0) } else { 1.0 } * 255.0).round() / 255.0,
            flags: if flags & STROKE_EXACT != 0 { STROKE_EXACT_COLOR } else { 0 },
        };
        Ok(StrokeSession {
            page,
            argb,
            flags,
            created_ms,
            style,
            builder: StrokeBuilder::new(style),
            rail: None,
            raw: None,
            reported: 0,
            mode: Mode::Freehand,
            leaving: None,
            is_guide_new: false,
            reset_pending: false,
        })
    }

    /// The figure the session currently shows, when it is in shape mode.
    fn shown(&self) -> Option<&Pull> {
        match &self.mode {
            Mode::Freehand | Mode::Spanned(_, _, None) => None,
            Mode::Snapped(shown) | Mode::Spanned(_, _, Some(shown)) => Some(&shown.pull),
        }
    }

    /// Spans the shape of fixed kind anew from the first to the latest sample.
    fn span(&mut self) {
        let Mode::Spanned(kind, hand, shown) = &mut self.mode else { return };
        let (Some(first), Some(latest)) = (self.builder.accepted().first(), self.builder.last_sample()) else { return };
        let from = first.pos();
        let unit = shapes::spanned_shape(*kind, vec2(0.0, 0.0), vec2(1.0, 1.0));
        *shown = Figure::from_shape(&unit).map(|figure| {
            let around = Around::new(&self.page.view(), Rect::from_points([from]), None, *hand);
            let mut shown = Box::new(Shown::new(figure, Motion::Span { from }, around));
            shown.follow(&latest);
            shown
        });
    }

    /// The colour the stroke would be committed with right now (`NativeEngine.strokeColor`):
    /// the colour it was started with, for pencils with their tone applied to the alpha.
    pub fn color(&self) -> u32 {
        match self.builder.style().brush {
            Brush::Pencil => pencil::toned(self.argb, self.builder.opacity()),
            _ => self.argb,
        }
    }

    fn stroke_data(&self, id: u64, samples: Vec<Sample>) -> StrokeData {
        let style = self.builder.style();
        StrokeData {
            id,
            brush: style.brush,
            argb: self.color(),
            width: style.width,
            sensitivity: style.sensitivity,
            flags: style.flags,
            created_ms: self.created_ms,
            samples,
            shape: None,
        }
    }

    fn figure_data(&self, id: u64, figure: &Figure) -> StrokeData {
        let line = self.stroke_data(id, Vec::new());
        // Figures are evenly wide lines. A highlighter figure stays on the highlight layer
        // and a pencil figure keeps its tone and grain.
        let brush = if matches!(line.brush, Brush::Highlighter | Brush::Pencil) { line.brush } else { Brush::Shape };
        figure.store(&StrokeData { brush, ..line })
    }

    /// Feeds `n` samples. The stroke is complete with them whether or not anybody asks what it
    /// looks like: every decision about its ink is made sample by sample, here.
    pub fn feed(&mut self, points: &[f32], n: usize) -> Result<()> {
        for mut sample in parse_samples(points, n, "points")? {
            // A guide is never set without the input being kept.
            if let Some(raw) = &mut self.raw {
                raw.push(sample);
            }
            if let Some(rail) = &mut self.rail {
                sample = rail.project(&sample);
            }
            self.builder.add(sample);
            match &mut self.mode {
                Mode::Snapped(shown) => {
                    if shown.is_left(&sample) {
                        self.draw_on(sample.dt_ms);
                    }
                }
                Mode::Spanned(_, _, Some(shown)) => shown.follow(&sample),
                Mode::Spanned(_, _, None) => self.span(),
                Mode::Freehand => {
                    if let Some((shown, _)) = &mut self.leaving {
                        shown.pull.go(sample.pos()); // no line ends behind the pen
                    }
                }
            }
        }
        Ok(())
    }

    /// The figure was not what the hand meant: the stroke is the line it has drawn again, all of it.
    fn draw_on(&mut self, time_ms: f32) {
        if let Mode::Snapped(shown) = std::mem::replace(&mut self.mode, Mode::Freehand) {
            self.leaving = Some((shown, time_ms));
        }
        if self.is_guide_new {
            self.rebuild();
        }
        self.reported = 0;
        self.reset_pending = true;
    }

    /// The ink of a figure that glides back to its line, `None` when it has arrived there.
    fn on_the_way_back(&mut self) -> Option<Contours> {
        let (shown, since) = self.leaving.as_ref()?;
        let t = 1.0 - (self.builder.last_sample()?.dt_ms - since) / BACK_MS;
        let way = (t > 0.0).then(|| Morph::new(&self.builder.samples(), self.builder.style(), shown.pull.figure())).flatten();
        if way.is_none() {
            self.leaving = None;
        }
        way.map(|way| way.contours(t.min(1.0)))
    }

    /// Feeds `n` samples and returns the wet geometry delta since the last call, with a tip that
    /// goes on along `m` predicted samples: `[reset, frozenCount, tailCount, contour…]`,
    /// documented at `NativeEngine.strokeAdd`.
    pub fn add(&mut self, points: &[f32], n: usize, predicted: &[f32], m: usize) -> Result<Vec<f32>> {
        let mut predicted = parse_samples(predicted, m, "predicted")?;
        self.feed(points, n)?;
        if let Some(mut rail) = self.rail {
            predicted.iter_mut().for_each(|sample| *sample = rail.project(sample));
        }
        let reset = if std::mem::take(&mut self.reset_pending) { 1.0 } else { 0.0 };
        let mut out = Vec::new();
        // Exactly the contours the committed stroke will have.
        let figure = self.shown().map(|pull| stroke::build_contours(&self.figure_data(0, pull.figure())));
        match figure.or_else(|| self.on_the_way_back()) {
            Some(contours) => {
                out.extend_from_slice(&[reset, 0.0, contours.len() as f32]);
                contours.write_wire(0, &mut out);
            }
            None => {
                let frozen = self.builder.frozen();
                let tail = self.builder.tail(&predicted);
                out.extend_from_slice(&[reset, (frozen.len() - self.reported) as f32, tail.len() as f32]);
                frozen.write_wire(self.reported, &mut out);
                tail.write_wire(0, &mut out);
                self.reported = frozen.len();
            }
        }
        Ok(out)
    }

    /// Ties the stroke to a straight edge, or with `None` gives it back the shape the hand drew
    /// (`NativeEngine.strokeSetGuide`). It acts on the whole stroke: the samples so far are
    /// moved as well, and the next [`StrokeSession::add`] reports the new geometry as a reset.
    /// Setting the guide that is already set changes nothing. A stroke in shape mode stays the
    /// shape it is and follows the guided pen; the line it was recognised from stays as it was drawn
    /// until the hand draws on.
    pub fn set_guide(&mut self, guide: Option<EdgeGuide>) -> Result<()> {
        if let Some(guide) = &guide {
            guide.check()?;
        }
        if guide == self.rail.map(|rail| rail.guide) {
            return Ok(());
        }
        // The samples the builder has dropped so far left no trace in the geometry, so what it
        // kept is as good as the input itself.
        self.raw.get_or_insert_with(|| self.builder.samples());
        self.rail = guide.map(Rail::new);
        if let Mode::Snapped(_) = self.mode {
            self.is_guide_new = true;
            return Ok(());
        }
        self.rebuild();
        self.span();
        Ok(())
    }

    /// Builds the ink anew from the input, moved onto the guide of now.
    fn rebuild(&mut self) {
        let guide = self.rail.map(|rail| rail.guide);
        let width = guide.and_then(|g| g.width).map_or(self.style.width, |w| w.clamp(WIDTH_RANGE.0, WIDTH_RANGE.1));
        let mut builder = StrokeBuilder::new(StrokeStyle { width, ..self.style });
        let mut rail = guide.map(Rail::new);
        for sample in self.raw.iter().flatten() {
            builder.add(rail.as_mut().map_or(*sample, |rail| rail.project(sample)));
        }
        self.rail = rail;
        self.is_guide_new = false;
        self.builder = builder;
        self.reported = 0;
        self.reset_pending = true;
    }

    /// Tries to recognise the whole stroke drawn so far as one of the figures in `allowed_mask` (bits
    /// `1 << SHAPE_*`). On success the session switches to shape mode, until the hand draws on, and the
    /// code of the figure is returned; otherwise 0. `hand`: how the page lies before the user; `options`: `SNAP_*`.
    pub fn snap_shape(&mut self, allowed_mask: u32, hand: Hand, options: u32) -> i32 {
        if let Some(pull) = self.shown() {
            return pull.figure().code(); // already a figure
        }
        let samples = self.builder.samples();
        let points: Vec<Vec2> = samples.iter().map(Sample::pos).collect();
        if options & SNAP_SCRATCHES != 0 {
            let line = Stroke::new(self.stroke_data(0, samples));
            if self.page.view().is_scratched_by(&line, hand.glass_mm_per_pt) {
                return 0;
            }
        }
        let always = options & SNAP_ALWAYS != 0;
        let writing = written_near(&self.page.view(), &Rect::from_points(points.iter().copied()), hand.glass_mm_per_pt);
        let asked = Asked { mask: allowed_mask, glass_mm_per_pt: hand.glass_mm_per_pt, always, writing };
        let (Some(found), Some(pen)) = (shapes::recognize(&points, &asked), points.last()) else {
            return 0;
        };
        self.become_figure(found, *pen, hand)
    }

    /// The stroke is `found` from now on, with the pen at `pen`. Returns the code of the figure.
    pub(crate) fn become_figure(&mut self, found: Found, pen: Vec2, hand: Hand) -> i32 {
        let around = Around::new(&self.page.view(), found.figure.area(), None, hand);
        let mut shown = Box::new(Shown::new(found.figure, Motion::Follow { anchor: pen }, around));
        shown.pull.settle(found.rough);
        shown.onward = Onward::new(&self.builder.samples(), shown.pull.figure(), hand.glass_mm_per_pt);
        let code = shown.pull.figure().code();
        self.leaving = None;
        self.mode = Mode::Snapped(shown);
        self.reset_pending = true;
        code
    }

    /// Geometry of a recognised stroke on its way from the line as it was drawn (`t = 0`) to its
    /// shape (`t = 1`), in the layout of [`StrokeSession::add`] as a reset with everything in
    /// the tail (`NativeEngine.strokeMorph`). Both ends are exactly what `add` reported before
    /// the recognition and reports after it. Empty for a stroke that is no shape, and for one
    /// spanned by the shape tool, which never was anything else.
    pub fn morph(&self, t: f32) -> Vec<f32> {
        let Mode::Snapped(shown) = &self.mode else {
            return Vec::new();
        };
        let figure = shown.pull.figure();
        let on_the_way = t > 0.0 && t < 1.0;
        let morph = on_the_way.then(|| Morph::new(&self.builder.samples(), self.builder.style(), figure)).flatten();
        let contours = match morph {
            Some(morph) => morph.contours(t),
            None if t <= 0.0 => self.builder.outline(),
            None => stroke::build_contours(&self.figure_data(0, figure)),
        };
        contours.to_wire()
    }

    /// The line of the figure the stroke has become, `[x, y]` for each of its points; closed ones
    /// end where they begin. Empty for a stroke that is no figure (`NativeEngine.strokeShapeLine`).
    pub fn shape_line(&self) -> Vec<f32> {
        self.shown().map_or_else(Vec::new, |pull| pull.figure().polyline().iter().flat_map(|p| [p.x, p.y]).collect())
    }

    /// The figure the stroke has become as [`shapes::figure_state`] describes it, empty for a stroke that is
    /// none (`NativeEngine.strokeFigure`).
    pub fn figure_state(&self) -> Vec<f32> {
        self.shown().map_or_else(Vec::new, |pull| shapes::figure_state(pull.figure(), pull.caught(), pull.hints()))
    }

    /// Forces shape mode: the stroke becomes the shape `shape` (a `SHAPE_*` code that has a kind of its own in
    /// page files) spanned from its first to its latest sample.
    pub fn set_shape(&mut self, shape: i32, hand: Hand) -> Result<()> {
        let kind = ShapeKind::from_code(i64::from(shape)).ok_or_else(|| EngineError::arg(format!("unknown shape {shape}")))?;
        self.leaving = None;
        self.mode = Mode::Spanned(kind, hand, None);
        self.span();
        self.reset_pending = true;
        Ok(())
    }

    /// How many undo steps [`StrokeSession::end`] would make right now (`NativeEngine.strokeSteps`).
    pub fn steps(&self) -> usize {
        if self.builder.last_sample().is_none() {
            return 0;
        }
        match &self.mode {
            Mode::Freehand => 1,
            Mode::Snapped(_) => 2,
            Mode::Spanned(_, _, shown) => usize::from(shown.as_ref().is_some_and(|shown| {
                let size = Rect::from_points(shown.pull.figure().polyline());
                size.width().max(size.height()) >= MIN_SHAPE_SIZE
            })),
        }
    }

    /// Finishes the stroke and adds it to the page. Returns the new element id and the dirty
    /// area, or `(0, empty)` when there is nothing to add.
    pub fn end(&mut self) -> (u64, Rect) {
        if self.steps() == 0 {
            return (0, Rect::EMPTY);
        }
        let samples = self.builder.samples();
        // The committed outline is exactly what the wet stroke showed last.
        let line = |id: u64| Stroke::with_outline(self.stroke_data(id, samples.clone()), Outline::new(self.builder.outline()));
        if let Some(pull) = self.shown() {
            let figure = |id: u64| Stroke::new(self.figure_data(id, pull.figure()));
            return match self.mode {
                Mode::Snapped(_) => self.page.add_figure(line, figure),
                _ => self.page.add_stroke(figure),
            };
        }
        // A guided stroke is straight already and must stay exactly on its edge.
        if self.flags & STROKE_STRAIGHTEN != 0 && self.rail.is_none() {
            let points: Vec<Vec2> = samples.iter().map(Sample::pos).collect();
            if let Some((a, b)) = shapes::straighten(&points, self.builder.style().width) {
                let duration = samples.last().map_or(0.0, |s| s.dt_ms);
                let ends: Vec<Sample> = [(a, 0.0), (b, duration)]
                    .iter()
                    .filter_map(|&(p, dt)| Sample::quantized(p.x, p.y, 0.5, 0.0, dt))
                    .collect();
                return self.page.add_stroke(|id| Stroke::new(self.stroke_data(id, ends)));
            }
        }
        self.page.add_stroke(line)
    }
}
