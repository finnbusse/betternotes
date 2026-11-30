//! Stroke input sessions: wet ink between `strokeBegin` and `strokeEnd`.

use std::sync::Arc;

use crate::error::{EngineError, Result};
use crate::geom::{Rect, Vec2};
use crate::model::{Brush, Sample, Stroke, StrokeData, WIDTH_RANGE};
use crate::page::Page;
use crate::shapes;
use crate::stroke::{StrokeBuilder, StrokeStyle};

/// `strokeBegin` flag: replace a nearly straight stroke by a straight one on `strokeEnd`.
pub const STROKE_STRAIGHTEN: u32 = 1;

/// Parses `n` samples of five floats each (`x, y, pressure, tilt, dtMs`), snapping them to the
/// storage lattice. Samples with a non-finite position are skipped.
fn parse_samples(data: &[f32], n: usize, what: &str) -> Result<Vec<Sample>> {
    let floats = n.checked_mul(5).filter(|&len| len <= data.len()).ok_or_else(|| {
        EngineError::arg(format!("{what} holds {} floats, {n} samples need {}", data.len(), n.saturating_mul(5)))
    })?;
    Ok(data[..floats].chunks_exact(5).filter_map(|s| Sample::quantized(s[0], s[1], s[2], s[3], s[4])).collect())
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
            flags: 0,
        };
        Ok(StrokeSession { page, argb, flags, created_ms, builder: StrokeBuilder::new(style), reported: 0 })
    }

    /// Feeds `n` samples (and `m` predicted ones) and returns the wet geometry delta
    /// `[reset, frozenCount, tailCount, contour…]` documented at `NativeEngine.strokeAdd`.
    pub fn add(&mut self, points: &[f32], n: usize, predicted: &[f32], m: usize) -> Result<Vec<f32>> {
        let samples = parse_samples(points, n, "points")?;
        let predicted = parse_samples(predicted, m, "predicted")?;
        for sample in samples {
            self.builder.add(sample);
        }
        let frozen = self.builder.frozen();
        let tail = self.builder.tail(&predicted);
        let new_frozen = frozen.len() - self.reported;
        let mut out = Vec::with_capacity(3 + 2 * (tail.vertex_count() + 64) + new_frozen * 100);
        out.extend_from_slice(&[0.0, new_frozen as f32, tail.len() as f32]);
        frozen.write_wire(self.reported, &mut out);
        tail.write_wire(0, &mut out);
        self.reported = frozen.len();
        Ok(out)
    }

    /// Finishes the stroke and adds it to the page. Returns the new element id and the dirty
    /// area, or `(0, empty)` when the stroke has no samples.
    pub fn end(&mut self) -> (u64, Rect) {
        let samples = self.builder.samples();
        if samples.is_empty() {
            return (0, Rect::EMPTY);
        }
        let style = *self.builder.style();
        let data = |id: u64, samples: Vec<Sample>| StrokeData {
            id,
            brush: style.brush,
            argb: self.argb,
            width: style.width,
            sensitivity: style.sensitivity,
            flags: style.flags,
            created_ms: self.created_ms,
            samples,
            shape: None,
        };

        if self.flags & STROKE_STRAIGHTEN != 0 {
            let points: Vec<Vec2> = samples.iter().map(Sample::pos).collect();
            if let Some((a, b)) = shapes::straighten(&points, style.width) {
                let duration = samples.last().map_or(0.0, |s| s.dt_ms);
                let ends: Vec<Sample> = [(a, 0.0), (b, duration)]
                    .iter()
                    .filter_map(|&(p, dt)| Sample::quantized(p.x, p.y, 0.5, 0.0, dt))
                    .collect();
                return self.page.add_stroke(|id| Stroke::new(data(id, ends)));
            }
        }
        // The committed outline is exactly what the wet stroke showed last.
        let outline = crate::stroke::Outline::new(self.builder.outline());
        self.page.add_stroke(|id| Stroke::with_outline(data(id, samples), outline))
    }
}
