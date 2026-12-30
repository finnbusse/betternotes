//! Stroke input sessions: wet ink between `strokeBegin` and `strokeEnd`.
//!
//! A session is either *freehand* (the stroke builder produces frozen and tail contours as
//! samples arrive) or in *shape mode* (the whole stroke is one geometric shape that follows
//! the pen; it is reported as tail geometry because all of it may still change).
//!
//! An [`EdgeGuide`] ties the pen to a straight edge: every sample is moved onto the edge before
//! it reaches the stroke builder, so guided ink is ordinary ink in every other respect. A guide
//! may be set, changed and cleared in mid-stroke; the session keeps the input as the pen
//! delivered it from the first guide on and rebuilds the stroke from it.

use std::sync::Arc;

use crate::error::{EngineError, Result};
use crate::geom::{vec2, DVec2, Rect, Vec2};
use crate::handwriting::written_near;
use crate::model::{Brush, Sample, ShapeKind, ShapeMeta, Stroke, StrokeData, STROKE_EXACT_COLOR, WIDTH_RANGE};
use crate::page::Page;
use crate::shapes::{self, morph::Morph, ShapeDraft};
use crate::stroke::{self, pencil, Outline, StrokeBuilder, StrokeStyle};

/// `strokeBegin` flag: replace a nearly straight stroke by a straight one on `strokeEnd`.
pub const STROKE_STRAIGHTEN: u32 = 1;
/// `strokeBegin` flag: the stroke keeps its colour on every ground ([`STROKE_EXACT_COLOR`]).
pub const STROKE_EXACT: u32 = 2;

/// Shapes smaller than this (pt) are not committed (a tap with the shape tool).
const MIN_SHAPE_SIZE: f32 = 0.5;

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

enum Mode {
    Freehand,
    /// A recognised shape that follows the pen.
    Snapped(ShapeDraft),
    /// A shape of fixed kind spanned from the first to the latest sample.
    Spanned(ShapeKind),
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
            reset_pending: false,
        })
    }

    /// The shape the session currently shows, when it is in shape mode.
    fn current_shape(&self) -> Option<ShapeMeta> {
        match &self.mode {
            Mode::Freehand => None,
            Mode::Snapped(draft) => Some(draft.shape().clone()),
            Mode::Spanned(kind) => {
                let first = self.builder.accepted().first()?.pos();
                let latest = self.builder.last_sample()?.pos();
                Some(shapes::spanned_shape(*kind, first, latest))
            }
        }
    }

    /// The colour the stroke would be committed with right now (`NativeEngine.strokeColor`):
    /// the colour it was started with, for pencils with their tone applied to the alpha.
    pub fn color(&self) -> u32 {
        match self.builder.style().brush {
            Brush::Pencil => pencil::toned(self.argb, self.builder.opacity()),
            _ => self.argb,
        }
    }

    fn stroke_data(&self, id: u64, samples: Vec<Sample>, shape: Option<ShapeMeta>) -> StrokeData {
        let style = self.builder.style();
        // Shapes are uniform-width polylines. A highlighter shape stays on the highlight layer
        // and a pencil shape keeps its tone and grain.
        let keeps_brush = matches!(style.brush, Brush::Highlighter | Brush::Pencil);
        let brush = if shape.is_some() && !keeps_brush { Brush::Shape } else { style.brush };
        StrokeData {
            id,
            brush,
            argb: self.color(),
            width: style.width,
            sensitivity: style.sensitivity,
            flags: style.flags,
            created_ms: self.created_ms,
            samples,
            shape,
        }
    }

    fn shape_data(&self, id: u64, shape: ShapeMeta) -> StrokeData {
        self.stroke_data(id, shapes::shape_samples(&shape), Some(shape))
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
            if let Mode::Snapped(draft) = &mut self.mode {
                draft.follow(sample.pos());
            }
        }
        Ok(())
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
        match self.current_shape() {
            Some(shape) => {
                // Exactly the contours the committed stroke will have.
                let contours = stroke::build_contours(&self.shape_data(0, shape));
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
    /// shape it is and follows the guided pen.
    pub fn set_guide(&mut self, guide: Option<EdgeGuide>) -> Result<()> {
        if let Some(guide) = &guide {
            guide.check()?;
        }
        if guide == self.rail.map(|rail| rail.guide) {
            return Ok(());
        }
        // The samples the builder has dropped so far left no trace in the geometry, so what it
        // kept is as good as the input itself.
        let raw = self.raw.get_or_insert_with(|| self.builder.samples());
        let width = guide.and_then(|g| g.width).map_or(self.style.width, |w| w.clamp(WIDTH_RANGE.0, WIDTH_RANGE.1));
        let mut builder = StrokeBuilder::new(StrokeStyle { width, ..self.style });
        let mut rail = guide.map(Rail::new);
        for sample in raw.iter() {
            builder.add(rail.as_mut().map_or(*sample, |rail| rail.project(sample)));
        }
        self.rail = rail;
        self.builder = builder;
        self.reported = 0;
        self.reset_pending = true;
        Ok(())
    }

    /// Tries to recognise the stroke drawn so far as one of the shapes in `allowed_mask`
    /// (bits `1 << SHAPE_*`). On success the session switches to shape mode and the shape code
    /// is returned; otherwise 0.
    pub fn snap_shape(&mut self, allowed_mask: u32) -> i32 {
        if let Some(shape) = self.current_shape() {
            return shape.kind as i32; // already a shape
        }
        let points: Vec<Vec2> = self.builder.samples().iter().map(Sample::pos).collect();
        let glass_mm_per_pt = 0.35;
        let writing = written_near(&self.page.view(), &Rect::from_points(points.iter().copied()), glass_mm_per_pt);
        let asked = shapes::Asked { mask: allowed_mask, glass_mm_per_pt, always: false, writing };
        let stored = |found: shapes::Found| found.figure.store(&self.stroke_data(0, Vec::new(), None)).shape;
        let (Some(shape), Some(pen)) = (shapes::recognize(&points, &asked).and_then(stored), points.last()) else {
            return 0;
        };
        let kind = shape.kind;
        self.mode = Mode::Snapped(ShapeDraft::new(shape, *pen));
        self.reset_pending = true;
        kind as i32
    }

    /// Geometry of a recognised stroke on its way from the line as it was drawn (`t = 0`) to its
    /// shape (`t = 1`), in the layout of [`StrokeSession::add`] as a reset with everything in
    /// the tail (`NativeEngine.strokeMorph`). Both ends are exactly what `add` reported before
    /// the recognition and reports after it. Empty for a stroke that is no shape, and for one
    /// spanned by the shape tool, which never was anything else.
    pub fn morph(&self, t: f32) -> Vec<f32> {
        let Mode::Snapped(draft) = &self.mode else {
            return Vec::new();
        };
        let on_the_way = t > 0.0 && t < 1.0;
        let morph = on_the_way.then(|| Morph::new(&self.builder.samples(), self.builder.style(), draft.shape())).flatten();
        let contours = match morph {
            Some(morph) => morph.contours(t),
            None if t <= 0.0 => self.builder.outline(),
            None => stroke::build_contours(&self.shape_data(0, draft.shape().clone())),
        };
        contours.to_wire()
    }

    /// The line of the shape the stroke has become, `[x, y]` for each of its points; closed shapes
    /// end where they begin. Empty for a stroke that is no shape (`NativeEngine.strokeShapeLine`).
    pub fn shape_line(&self) -> Vec<f32> {
        self.current_shape().map_or_else(Vec::new, |shape| shapes::shape_polyline(&shape).iter().flat_map(|p| [p.x, p.y]).collect())
    }

    /// Forces shape mode: the stroke becomes the shape `shape` (a `SHAPE_*` code) spanned from
    /// its first to its latest sample.
    pub fn set_shape(&mut self, shape: i32) -> Result<()> {
        let kind = ShapeKind::from_code(i64::from(shape)).ok_or_else(|| EngineError::arg(format!("unknown shape {shape}")))?;
        self.mode = Mode::Spanned(kind);
        self.reset_pending = true;
        Ok(())
    }

    /// Finishes the stroke and adds it to the page. Returns the new element id and the dirty
    /// area, or `(0, empty)` when there is nothing to add.
    pub fn end(&mut self) -> (u64, Rect) {
        let samples = self.builder.samples();
        if samples.is_empty() {
            return (0, Rect::EMPTY);
        }
        if let Some(shape) = self.current_shape() {
            let size = Rect::from_points(shapes::shape_polyline(&shape));
            if size.width().max(size.height()) < MIN_SHAPE_SIZE {
                return (0, Rect::EMPTY);
            }
            return self.page.add_stroke(|id| Stroke::new(self.shape_data(id, shape)));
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
                return self.page.add_stroke(|id| Stroke::new(self.stroke_data(id, ends, None)));
            }
        }
        // The committed outline is exactly what the wet stroke showed last.
        let outline = Outline::new(self.builder.outline());
        self.page.add_stroke(|id| Stroke::with_outline(self.stroke_data(id, samples, None), outline))
    }
}
