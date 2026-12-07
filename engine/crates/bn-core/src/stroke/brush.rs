//! Brush models: how pressure, speed, tilt and position along the stroke become a radius.
//!
//! The dynamic part ([`WidthState`]) is causal: the radius of a sample depends only on the
//! samples before it, so it never changes once computed. Tapers ([`Taper`]) depend on the
//! distance to the stroke ends and are applied by the stroke builder, which keeps the affected
//! part of the stroke in its volatile tail.

use super::outliner::CapStyle;
use super::pencil;
use crate::geom::{smoothstep, Vec2};
use crate::model::{Brush, Sample, STROKE_CUT_END, STROKE_CUT_START};

/// Radius reduction towards one end of a stroke.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Taper {
    /// Length of the tapered zone in pt (0 = no taper).
    pub len: f32,
    /// Radius factor at the very end.
    pub floor: f32,
}

impl Taper {
    const NONE: Taper = Taper { len: 0.0, floor: 1.0 };

    /// Radius factor at `dist` from the end. `strength` in `0..=1` fades the taper out for
    /// strokes that are too short to carry it (a dot must not shrink to its taper floor).
    #[inline]
    pub fn factor(&self, dist: f32, strength: f32) -> f32 {
        if dist >= self.len {
            return 1.0;
        }
        let u = (dist / self.len).max(0.0);
        let eased = u * (2.0 - u);
        1.0 - strength * (1.0 - self.floor) * (1.0 - eased)
    }
}

/// Static parameters of a brush at a given width.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct BrushModel {
    /// Cap style at open ends.
    pub cap: CapStyle,
    /// Taper at the start of the stroke.
    pub start: Taper,
    /// Taper at the end of the stroke.
    pub end: Taper,
}

impl BrushModel {
    /// Parameters for `brush` at nominal `width`; `flags` are the `STROKE_CUT_*` bits.
    pub fn new(brush: Brush, width: f32, flags: u8) -> BrushModel {
        let (cap, mut start, mut end) = match brush {
            Brush::Fountain => (
                CapStyle::Round,
                Taper { len: 1.6 * width + 0.4, floor: 0.42 },
                Taper { len: 2.2 * width + 0.6, floor: 0.3 },
            ),
            Brush::Felt => (
                CapStyle::Round,
                Taper { len: 0.7 * width + 0.2, floor: 0.72 },
                Taper { len: 0.7 * width + 0.2, floor: 0.72 },
            ),
            // A pencil lands and lifts softly: slight tapers, never down to a hairline. They are
            // long enough to stay gentle on the broad band of a flat pencil.
            Brush::Pencil => (
                CapStyle::Round,
                Taper { len: 1.5 * width + 0.3, floor: 0.62 },
                Taper { len: 2.0 * width + 0.4, floor: 0.52 },
            ),
            Brush::Highlighter => (CapStyle::Chisel, Taper::NONE, Taper::NONE),
            Brush::Ballpoint | Brush::Shape => (CapStyle::Round, Taper::NONE, Taper::NONE),
        };
        if flags & STROKE_CUT_START != 0 {
            start = Taper::NONE;
        }
        if flags & STROKE_CUT_END != 0 {
            end = Taper::NONE;
        }
        BrushModel { cap, start, end }
    }

    /// Stroke length from which the tapers apply at full strength.
    pub fn full_taper_len(&self) -> f32 {
        self.start.len + self.end.len
    }

    /// Taper strength for a stroke of total length `total`.
    pub fn taper_strength(&self, total: f32) -> f32 {
        let full = self.full_taper_len();
        if full <= 0.0 {
            1.0
        } else {
            smoothstep(0.25 * full, full, total)
        }
    }
}

/// Samples closer than this to the last stored one are dropped by the stroke builder; a sample
/// that is nevertheless stored within this distance is a pen resting in place.
pub fn decimation_distance(width: f32) -> f32 {
    (0.15 * width).clamp(0.05, 0.6)
}

/// Speed (pt/s) at which the fountain pen has its nominal width.
const NEUTRAL_SPEED: f32 = 100.0;
/// Speeds are clamped to this before smoothing so a single outlier cannot dominate.
const MAX_SPEED: f32 = 6000.0;

/// Fountain pen response to (sensitivity-adjusted) pressure: 0.35x at 0, 1x at 0.5, 1.6x at 1.
#[inline]
fn fountain_pressure(p: f32) -> f32 {
    0.35 + 1.35 * p - 0.1 * p * p
}

/// Fountain pen response to speed: slightly broader when slow, clearly thinner when fast.
/// Evaluated on a logarithmic speed axis because handwriting speeds are spread that way.
#[inline]
fn fountain_speed(speed: f32) -> f32 {
    1.08 - 0.46 * smoothstep(40f32.ln(), 1600f32.ln(), speed.max(1.0).ln())
}

/// Causal per-sample radius model of one stroke.
#[derive(Clone, Debug)]
pub struct WidthState {
    brush: Brush,
    half_width: f32,
    sensitivity: f32,
    /// Smoothing distances (pt) of pressure/tilt and of speed.
    pressure_lambda: f32,
    speed_lambda: f32,
    rest_dist: f32,
    pressure: f32,
    tilt: f32,
    speed: f32,
    last: Option<(Vec2, f32)>,
}

impl WidthState {
    /// Creates the model for a stroke of the given brush, nominal width and pressure sensitivity.
    pub fn new(brush: Brush, width: f32, sensitivity: f32) -> WidthState {
        WidthState {
            brush,
            half_width: width * 0.5,
            sensitivity: sensitivity.clamp(0.0, 1.0),
            pressure_lambda: 0.6 * width + 0.3,
            speed_lambda: 2.0 * width + 1.5,
            rest_dist: decimation_distance(width),
            pressure: 0.5,
            tilt: 0.0,
            speed: NEUTRAL_SPEED,
            last: None,
        }
    }

    /// Consumes the next sample and returns its radius (before tapers).
    pub fn radius(&mut self, sample: &Sample) -> f32 {
        let pressure = 0.5 + (sample.pressure - 0.5) * self.sensitivity;
        let pos = sample.pos();
        match self.last {
            None => {
                self.pressure = pressure;
                self.tilt = sample.tilt;
            }
            Some((last_pos, last_time)) => {
                // Smoothing is distance based so the look does not depend on the sample rate.
                // A resting pen has no distance to smooth over: its pressure is followed
                // directly so a blot can grow.
                let ds = pos.distance(last_pos);
                let blend = if ds < self.rest_dist { 0.5 } else { 1.0 - (-ds / self.pressure_lambda).exp() };
                self.pressure += blend * (pressure - self.pressure);
                self.tilt += blend * (sample.tilt - self.tilt);
                let dt = sample.dt_ms - last_time;
                if dt > 0.01 {
                    let speed = (ds / dt * 1000.0).min(MAX_SPEED);
                    self.speed += (1.0 - (-ds / self.speed_lambda).exp()) * (speed - self.speed);
                }
            }
        }
        self.last = Some((pos, sample.dt_ms));
        self.half_width * self.factor()
    }

    fn factor(&self) -> f32 {
        match self.brush {
            Brush::Fountain => fountain_pressure(self.pressure) * fountain_speed(self.speed),
            Brush::Ballpoint => 0.85 + 0.3 * self.pressure,
            Brush::Felt => 1.0 + 0.18 * smoothstep(0.25, 1.1, self.tilt),
            Brush::Pencil => pencil::width_factor(self.pressure, self.tilt),
            Brush::Highlighter | Brush::Shape => 1.0,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample(x: f32, pressure: f32, tilt: f32, dt: f32) -> Sample {
        Sample { x, y: 0.0, pressure, tilt, dt_ms: dt }
    }

    /// Radius after a long run at constant pressure/tilt and `speed` pt/s.
    fn settled(brush: Brush, sensitivity: f32, pressure: f32, tilt: f32, speed: f32) -> f32 {
        let mut state = WidthState::new(brush, 2.0, sensitivity);
        let mut r = 0.0;
        for i in 0..400 {
            let x = i as f32 * 0.5;
            r = state.radius(&sample(x, pressure, tilt, x / speed * 1000.0));
        }
        r
    }

    #[test]
    fn ballpoint_is_nearly_constant() {
        let lo = settled(Brush::Ballpoint, 1.0, 0.0, 0.0, 100.0);
        let mid = settled(Brush::Ballpoint, 1.0, 0.5, 0.0, 100.0);
        let hi = settled(Brush::Ballpoint, 1.0, 1.0, 0.0, 100.0);
        assert!((lo - 0.85).abs() < 1e-3 && (mid - 1.0).abs() < 1e-3 && (hi - 1.15).abs() < 1e-3);
    }

    #[test]
    fn fountain_responds_to_pressure_and_speed() {
        let lo = settled(Brush::Fountain, 1.0, 0.0, 0.0, 100.0);
        let mid = settled(Brush::Fountain, 1.0, 0.5, 0.0, 100.0);
        let hi = settled(Brush::Fountain, 1.0, 1.0, 0.0, 100.0);
        assert!((lo / mid - 0.35).abs() < 0.02 && (hi / mid - 1.6).abs() < 0.02, "{lo} {mid} {hi}");
        assert!((mid - 1.0).abs() < 0.03);
        let slow = settled(Brush::Fountain, 1.0, 0.5, 0.0, 30.0);
        let fast = settled(Brush::Fountain, 1.0, 0.5, 0.0, 2000.0);
        assert!(slow > mid && fast < 0.7 * mid, "{slow} {mid} {fast}");
        // Sensitivity 0 ignores pressure entirely.
        let flat = settled(Brush::Fountain, 0.0, 1.0, 0.0, 100.0);
        assert!((flat - mid).abs() < 1e-3);
    }

    #[test]
    fn radii_stay_within_the_bounds_factor() {
        for brush in [Brush::Fountain, Brush::Ballpoint, Brush::Felt, Brush::Highlighter, Brush::Shape, Brush::Pencil] {
            let max = settled(brush, 1.0, 1.0, std::f32::consts::FRAC_PI_2, 1.0);
            // Corners of smooth joints reach at most MAX_MITER radii from the centreline.
            let reach = max * crate::stroke::outliner::MAX_MITER;
            assert!(reach <= brush.max_radius_factor(), "{brush:?}: {reach}");
        }
        assert!(settled(Brush::Felt, 1.0, 0.5, 1.2, 100.0) > settled(Brush::Felt, 1.0, 0.5, 0.0, 100.0));
        assert_eq!(settled(Brush::Highlighter, 1.0, 1.0, 1.0, 900.0), 1.0);
    }

    #[test]
    fn pencil_follows_pressure_mildly_and_tilt_strongly() {
        let radius = |pressure: f32, tilt: f32| settled(Brush::Pencil, 1.0, pressure, tilt, 100.0);
        let (lo, mid, hi) = (radius(0.0, 0.3), radius(0.5, 0.3), radius(1.0, 0.3));
        assert!((lo - 0.7).abs() < 1e-2 && (mid - 1.0).abs() < 1e-2 && (hi - 1.15).abs() < 1e-2, "{lo} {mid} {hi}");
        // Writing postures keep the line; a flat pencil shades three times as broad.
        assert!((radius(0.5, 0.7) - mid).abs() < 1e-3);
        let (leaning, flat) = (radius(0.5, 1.05), radius(0.5, 1.4));
        assert!(leaning > 1.6 * mid && leaning < 2.6 * mid && (flat - 3.0 * mid).abs() < 2e-2, "{leaning} {flat}");
        // Speed does not matter, sensitivity 0 ignores the pressure but not the tilt.
        assert!((settled(Brush::Pencil, 1.0, 0.5, 0.3, 2000.0) - mid).abs() < 1e-3);
        assert!((settled(Brush::Pencil, 0.0, 1.0, 0.3, 100.0) - mid).abs() < 1e-2);
        assert!((settled(Brush::Pencil, 0.0, 1.0, 1.4, 100.0) - flat).abs() < 3e-2);
        // Slight tapers at both ends.
        let model = BrushModel::new(Brush::Pencil, 2.0, 0);
        assert!(model.start.len > 0.0 && model.end.len > 0.0 && model.start.floor >= 0.5 && model.end.floor >= 0.5);
        assert_eq!(model.cap, CapStyle::Round);
        assert_eq!(BrushModel::new(Brush::Pencil, 2.0, STROKE_CUT_START | STROKE_CUT_END).full_taper_len(), 0.0);
    }

    #[test]
    fn taper_factor_is_monotonic_and_fades_with_strength() {
        let taper = Taper { len: 4.0, floor: 0.3 };
        assert!((taper.factor(0.0, 1.0) - 0.3).abs() < 1e-6);
        assert_eq!(taper.factor(4.0, 1.0), 1.0);
        assert_eq!(taper.factor(0.0, 0.0), 1.0);
        let mut prev = 0.0;
        for i in 0..=40 {
            let f = taper.factor(i as f32 * 0.1, 1.0);
            assert!(f >= prev);
            prev = f;
        }
        let model = BrushModel::new(Brush::Fountain, 1.0, STROKE_CUT_START);
        assert_eq!(model.start, Taper::NONE);
        assert!(model.end.len > 0.0);
        assert_eq!(BrushModel::new(Brush::Ballpoint, 1.0, 0).taper_strength(0.0), 1.0);
        assert_eq!(BrushModel::new(Brush::Fountain, 1.0, 0).taper_strength(0.0), 0.0);
    }
}
