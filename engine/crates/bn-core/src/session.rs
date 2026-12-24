//! Stroke input sessions: wet ink between `strokeBegin` and `strokeEnd`.
//!
//! A session is either *freehand* (the stroke builder produces frozen and tail contours as
//! samples arrive) or in *shape mode* (the whole stroke is one geometric shape that follows
//! the pen; it is reported as tail geometry because all of it may still change).

use std::sync::Arc;

use crate::error::{EngineError, Result};
use crate::geom::{Rect, Vec2};
use crate::model::{Brush, Sample, ShapeKind, ShapeMeta, Stroke, StrokeData, STROKE_EXACT_COLOR, WIDTH_RANGE};
use crate::page::Page;
use crate::shapes::{self, ShapeDraft};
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
    builder: StrokeBuilder,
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
            builder: StrokeBuilder::new(style),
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
        for sample in parse_samples(points, n, "points")? {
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
        let predicted = parse_samples(predicted, m, "predicted")?;
        self.feed(points, n)?;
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

    /// Tries to recognise the stroke drawn so far as one of the shapes in `allowed_mask`
    /// (bits `1 << SHAPE_*`). On success the session switches to shape mode and the shape code
    /// is returned; otherwise 0.
    pub fn snap_shape(&mut self, allowed_mask: u32) -> i32 {
        if let Some(shape) = self.current_shape() {
            return shape.kind as i32; // already a shape
        }
        let points: Vec<Vec2> = self.builder.samples().iter().map(Sample::pos).collect();
        let (Some(shape), Some(pen)) = (shapes::recognize(&points, allowed_mask), points.last()) else {
            return 0;
        };
        let kind = shape.kind;
        self.mode = Mode::Snapped(ShapeDraft::new(shape, *pen));
        self.reset_pending = true;
        kind as i32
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
        if self.flags & STROKE_STRAIGHTEN != 0 {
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
