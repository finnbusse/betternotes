//! Incremental stroke geometry: the one algorithm behind wet ink and committed outlines.
//!
//! Pipeline per input sample (all stages are causal and O(1) amortised):
//!
//! 1. **Decimation** – samples closer than a fraction of the width to the last accepted one are
//!    not stored (they carry no visible information at 240 Hz).
//! 2. **Position filter** – a distance-adaptive low-pass removes sensor jitter at low speed and
//!    is transparent at high speed (lag below a tenth of the stroke width).
//! 3. **Width model** – [`WidthState`] turns pressure, speed and tilt into a radius.
//! 4. **Centreline** – [`Centerline`] interpolates the filtered points with a quadratic B-spline
//!    and resamples it relative to the outline tolerance.
//! 5. **Outline** – [`Outliner`] converts centreline points into hole-free fill contours.
//!
//! Geometry is split into a *frozen* part that never changes again and a short volatile *tail*
//! that is rebuilt on demand. A centreline point is frozen once it is final and farther from
//! the current end than the end taper; what a stroke looks like when the pen lifts is exactly
//! `frozen + tail`, so nothing jumps on pen-up. Freezing is decided per accepted sample, never
//! per call, which makes the result independent of how samples were batched: replaying the
//! stored samples of a stroke reproduces its outline bit for bit.

use super::brush::{decimation_distance, BrushModel, WidthState};
use super::centerline::{CenterPoint, Centerline, Control};
use super::contours::{Contours, Outline};
use super::outliner::{polyline_contours, CapStyle, Outliner};
use super::pencil::Tone;
use crate::geom::Vec2;
use crate::model::{Brush, Sample, StrokeData};

/// Radii never drop below this (pt), so tapered ends stay visible hairlines.
const MIN_RADIUS: f32 = 0.04;
/// A stroke shorter than its half width is a dot and keeps at least this share of the radius.
const DOT_RADIUS_FACTOR: f32 = 0.6;
/// Pressure rise that lets a stationary sample through the decimation (a blot may grow).
const BLOT_PRESSURE_STEP: f32 = 0.06;

/// Visual parameters of a stroke that influence its geometry.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct StrokeStyle {
    /// Brush model.
    pub brush: Brush,
    /// Nominal width in pt.
    pub width: f32,
    /// Pressure sensitivity `0..=1`.
    pub sensitivity: f32,
    /// `STROKE_CUT_*` flags.
    pub flags: u8,
}

/// Builds the geometry of one freehand stroke sample by sample.
#[derive(Clone, Debug)]
pub struct StrokeBuilder {
    style: StrokeStyle,
    model: BrushModel,
    /// Decimation distance and jitter scale of the position filter, both in pt.
    min_dist: f32,
    jitter: f32,
    /// Accepted samples; together with a trailing unaccepted `last_raw` they are what is stored.
    samples: Vec<Sample>,
    /// The most recent input sample, accepted or not: the stroke always ends exactly there.
    last_raw: Option<Sample>,
    last_raw_accepted: bool,
    /// Highest pressure accepted at the current resting position.
    blot_pressure: f32,
    filtered: Vec2,
    width: WidthState,
    /// Running tone of the stroke (only pencils have one).
    tone: Tone,
    center: Centerline,
    outliner: Outliner,
    /// Number of centreline points already handed to `outliner` (the frozen frontier).
    fed: usize,
    frozen: Contours,
}

impl StrokeBuilder {
    /// Starts a stroke.
    pub fn new(style: StrokeStyle) -> StrokeBuilder {
        let model = BrushModel::new(style.brush, style.width, style.flags);
        StrokeBuilder {
            style,
            model,
            min_dist: decimation_distance(style.width),
            jitter: (0.08 * style.width).clamp(0.03, 0.25),
            samples: Vec::new(),
            last_raw: None,
            last_raw_accepted: false,
            blot_pressure: 0.0,
            filtered: Vec2::ZERO,
            width: WidthState::new(style.brush, style.width, style.sensitivity),
            tone: Tone::new(style.sensitivity, decimation_distance(style.width)),
            center: Centerline::new(),
            outliner: Outliner::new(model.cap),
            fed: 0,
            frozen: Contours::new(),
        }
    }

    /// The style the stroke was started with.
    pub fn style(&self) -> &StrokeStyle {
        &self.style
    }

    /// Feeds one input sample (already on the storage lattice).
    pub fn add(&mut self, sample: Sample) {
        self.last_raw = Some(sample);
        let raw = sample.pos();
        if let Some(last) = self.samples.last() {
            if raw.distance(last.pos()) < self.min_dist {
                let pressure_matters = matches!(self.style.brush, Brush::Fountain | Brush::Ballpoint);
                if !(pressure_matters && sample.pressure > self.blot_pressure + BLOT_PRESSURE_STEP) {
                    self.last_raw_accepted = false;
                    return;
                }
            }
        }
        self.blot_pressure = sample.pressure;
        self.last_raw_accepted = true;
        self.filtered = if self.samples.is_empty() {
            raw
        } else {
            let d = raw.distance(self.filtered);
            self.filtered.lerp(raw, (d / (d + self.jitter)).max(0.3))
        };
        self.samples.push(sample);
        self.tone.add(&sample);
        let radius = self.width.radius(&sample);
        self.center.push_control(self.filtered, radius);
        self.freeze();
    }

    /// Hands every centreline point that can no longer change to the outliner.
    fn freeze(&mut self) {
        let stable = self.center.stable_len();
        if stable < self.model.full_taper_len() {
            return; // the taper strength still depends on the final length
        }
        while let Some(point) = self.center.points.get(self.fed) {
            if stable - point.s < self.model.end.len {
                break;
            }
            let r = self.tapered_radius(point, stable, 1.0);
            self.outliner.push(point.p, r, &mut self.frozen);
            self.fed += 1;
        }
    }

    #[inline]
    fn tapered_radius(&self, point: &CenterPoint, total: f32, strength: f32) -> f32 {
        let taper = self.model.start.factor(point.s, strength) * self.model.end.factor(total - point.s, strength);
        (point.r * taper).max(MIN_RADIUS)
    }

    /// Contours that are final. Only ever grows.
    pub fn frozen(&self) -> &Contours {
        &self.frozen
    }

    /// Centreline points (position, final radius) of the volatile end of the stroke: the points
    /// not yet frozen plus the provisional run to the pen position and the predicted samples.
    fn tail_points(&self, predicted: &[Sample]) -> Vec<(Vec2, f32)> {
        let (Some(last_raw), Some(last_control)) = (self.last_raw, self.center.last_control()) else {
            return Vec::new();
        };

        // Controls beyond the accepted samples: the exact pen position, then the prediction.
        let mut width = self.width.clone();
        let mut provisional: Vec<Control> = Vec::with_capacity(predicted.len() + 1);
        if !self.last_raw_accepted {
            provisional.push((last_raw.pos(), width.radius(&last_raw)));
        } else if last_raw.pos().distance(last_control.0) > 1e-3 {
            provisional.push((last_raw.pos(), last_control.1));
        }
        for sample in predicted {
            provisional.push((sample.pos(), width.radius(sample)));
        }

        let mut extra = Vec::new();
        self.center.tail(&provisional, &mut extra);
        let pending = &self.center.points[self.fed..];
        let total = extra.last().or(pending.last()).map_or(self.center.stable_len(), |p| p.s);
        let strength = self.model.taper_strength(total);
        let dot_radius =
            if total < self.style.width * 0.5 { DOT_RADIUS_FACTOR * self.style.width * 0.5 } else { 0.0 };
        pending
            .iter()
            .chain(extra.iter())
            .map(|point| (point.p, self.tapered_radius(point, total, strength).max(dot_radius)))
            .collect()
    }

    /// Contours of the volatile end of the stroke, optionally extended by predicted samples.
    /// `frozen() + tail(&[])` is the complete stroke as it would be committed right now.
    pub fn tail(&self, predicted: &[Sample]) -> Contours {
        let mut out = Contours::new();
        let mut outliner = self.outliner.clone();
        for (p, r) in self.tail_points(predicted) {
            outliner.push(p, r, &mut out);
        }
        outliner.finish(&mut out);
        out
    }

    /// The complete centreline (position, final radius) of the stroke as drawn so far.
    #[cfg(test)]
    pub(crate) fn centerline(&self) -> Vec<(Vec2, f32)> {
        let total = self.center.stable_len();
        let mut points: Vec<(Vec2, f32)> =
            self.center.points[..self.fed].iter().map(|p| (p.p, self.tapered_radius(p, total, 1.0))).collect();
        points.extend(self.tail_points(&[]));
        points
    }

    /// Opacity the stroke colour is committed with: what the tone of a pencil stroke as drawn
    /// so far amounts to (see [`super::pencil`]), 1 for every other brush.
    pub fn opacity(&self) -> f32 {
        if self.style.brush == Brush::Pencil {
            self.tone.opacity()
        } else {
            1.0
        }
    }

    /// The samples to store for this stroke: everything accepted plus the final pen position.
    pub fn samples(&self) -> Vec<Sample> {
        let mut samples = self.samples.clone();
        if let (false, Some(last)) = (self.last_raw_accepted, self.last_raw) {
            samples.push(last);
        }
        samples
    }

    /// Number of input positions seen that matter for shape recognition (accepted samples).
    pub fn accepted(&self) -> &[Sample] {
        &self.samples
    }

    /// The most recent input sample.
    pub fn last_sample(&self) -> Option<Sample> {
        self.last_raw
    }

    /// The complete outline of the stroke as drawn so far.
    pub fn outline(&self) -> Contours {
        let mut all = self.frozen.clone();
        all.extend_from(&self.tail(&[]), 0);
        all
    }
}

/// Cap style of a polyline stroke: highlighter shapes keep their chisel ends unless the
/// polyline is closed, where the caps would stick out of the corner.
fn polyline_cap(data: &StrokeData) -> CapStyle {
    let closed = match (data.samples.first(), data.samples.last()) {
        (Some(a), Some(b)) => data.samples.len() > 2 && a.pos() == b.pos(),
        _ => false,
    };
    if data.brush == Brush::Highlighter && !closed {
        CapStyle::Chisel
    } else {
        CapStyle::Round
    }
}

/// Fill contours of a committed stroke, computed from its stored samples.
pub fn build_contours(data: &StrokeData) -> Contours {
    if data.is_polyline() {
        let points: Vec<Vec2> = data.samples.iter().map(Sample::pos).collect();
        return polyline_contours(&points, data.half_width().max(MIN_RADIUS), polyline_cap(data));
    }
    let mut builder = StrokeBuilder::new(StrokeStyle {
        brush: data.brush,
        width: data.width,
        sensitivity: data.sensitivity,
        flags: data.flags,
    });
    for sample in &data.samples {
        builder.add(*sample);
    }
    builder.outline()
}

/// Outline of a committed stroke (see [`build_contours`]).
pub fn build_outline(data: &StrokeData) -> Outline {
    Outline::new(build_contours(data))
}
