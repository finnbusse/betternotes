//! The pencil: graphite or coloured lead whose mark depends on how the pencil is held.
//!
//! - **Width** follows pressure mildly and tilt strongly: held upright the pencil draws a
//!   line, laid flat it shades with the side of its lead ([`width_factor`]).
//! - **Tone**: a pencil never covers the paper completely. How much lead it leaves is one
//!   value per stroke, the *gain* on the paper grain of [`crate::grain`], derived from the
//!   pressure (and the tilt) along the whole stroke ([`Tone`]): a light touch only catches
//!   the high points of the paper, a firm stroke fills its valleys. The tone is fixed when
//!   the stroke is committed and stored as the alpha of the stroke colour (the average
//!   opacity it amounts to), so the pieces left by an eraser, copies and transformed strokes
//!   keep it. Within a stroke overlaps do not darken; separate strokes build up like real
//!   shading.
//!
//! The curves use the sensitivity-adjusted pressure (0.5 without pressure information) and the
//! tilt from the surface normal in radians (0 = upright).

use crate::geom::{smoothstep, Vec2};
use crate::grain;
use crate::model::Sample;

/// Width factor at no and at full pressure (1 at the neutral pressure 0.5).
pub const PRESSURE_WIDTH: (f32, f32) = (0.7, 1.15);
/// Width factor of a pencil lying flat.
pub const FLAT_WIDTH: f32 = 3.0;
/// Grain gain of a stroke drawn with neutral pressure and an upright pencil
/// (`NativeEngine.PENCIL_WET_ALPHA`): the grain as it is.
pub const NEUTRAL_GAIN: f32 = 1.0;
/// Grain gain at no and at full pressure: a light touch leaves about 35 %, a firm stroke
/// about 90 % average opacity.
pub const GAIN_RANGE: (f32, f32) = (0.55, 1.8);

/// Tilt up to which the pencil counts as upright; ordinary writing postures stay below it.
const TILT_UPRIGHT: f32 = 0.75;
/// Tilt from which the pencil counts as lying flat.
const TILT_FLAT: f32 = 1.3;
/// Share of its gain a stroke loses when it is drawn with a flat pencil: the side of the
/// lead spreads the same pressure over a broad band.
const FLAT_FADE: f32 = 0.3;

/// Pressure adjusted by the sensitivity of the stroke (neutral at sensitivity 0).
#[inline]
fn adjusted(pressure: f32, sensitivity: f32) -> f32 {
    0.5 + (pressure - 0.5) * sensitivity
}

/// Width response to pressure: 0.7x at 0, 1x at 0.5, 1.15x at 1.
#[inline]
pub fn pressure_width(pressure: f32) -> f32 {
    0.7 + 0.75 * pressure - 0.3 * pressure * pressure
}

/// How flat the pencil lies: 0 for upright and writing postures, 1 for shading with the side
/// of the lead.
#[inline]
pub fn flatness(tilt: f32) -> f32 {
    smoothstep(TILT_UPRIGHT, TILT_FLAT, tilt)
}

/// Radius factor for the (smoothed, sensitivity-adjusted) pressure and tilt of a point.
#[inline]
pub fn width_factor(pressure: f32, tilt: f32) -> f32 {
    pressure_width(pressure) * (1.0 + (FLAT_WIDTH - 1.0) * flatness(tilt))
}

/// Grain gain of a stroke drawn with the mean pressure `pressure` and mean flatness
/// `flatness`: 0.55 at no pressure, 1 at 0.5, 1.8 at full pressure with an upright pencil.
#[inline]
pub fn gain(pressure: f32, flatness: f32) -> f32 {
    let firm = 0.55 + 0.55 * pressure + 0.7 * pressure * pressure;
    firm * (1.0 - FLAT_FADE * flatness.clamp(0.0, 1.0))
}

/// Applies `opacity` to the alpha channel of a non-premultiplied ARGB colour.
pub fn toned(argb: u32, opacity: f32) -> u32 {
    let alpha = ((argb >> 24) as f32 * opacity.clamp(0.0, 1.0)).round() as u32;
    (argb & 0x00FF_FFFF) | (alpha.min(255) << 24)
}

/// Grain gain a pencil stroke with the colour `argb` is drawn with (`NativeEngine.pencilGain`):
/// the inverse of the average opacity stored in its alpha, exactly as the renderer applies it.
pub fn color_gain(argb: u32) -> f32 {
    grain::gain_for_alpha(argb >> 24) as f32 / grain::GAIN_ONE as f32
}

/// Mean radius factor over the samples of a committed stroke: how far its ink reaches from
/// the centreline compared to the nominal half width (used for hit testing and erasing).
pub fn mean_width_factor(samples: &[Sample], sensitivity: f32) -> f32 {
    if samples.is_empty() {
        return 1.0;
    }
    let sum: f32 = samples.iter().map(|s| width_factor(adjusted(s.pressure, sensitivity), s.tilt)).sum();
    sum / samples.len() as f32
}

/// Running tone of a stroke in progress: the mean pressure and flatness along its path.
///
/// Samples are weighted by the distance the pencil travelled to reach them, so the tone does
/// not depend on the sample rate and the hesitant first samples of a stroke hardly count once
/// the pencil moves. The value settles within the first few points of a stroke; the wet stroke
/// is drawn with it (`NativeEngine.strokeColor`), which is why nothing changes on pen-up.
#[derive(Clone, Debug)]
pub struct Tone {
    sensitivity: f32,
    /// Weight of a sample reached without travelling (the first one, a resting pencil).
    rest_weight: f32,
    weight: f32,
    pressure: f32,
    flatness: f32,
    last: Option<Vec2>,
}

impl Tone {
    /// Starts the tone of a stroke with the given pressure sensitivity; `rest_weight` is the
    /// distance (pt) a sample counts for at least.
    pub fn new(sensitivity: f32, rest_weight: f32) -> Tone {
        Tone { sensitivity: sensitivity.clamp(0.0, 1.0), rest_weight: rest_weight.max(1e-3), weight: 0.0, pressure: 0.0, flatness: 0.0, last: None }
    }

    /// Consumes the next accepted sample of the stroke.
    pub fn add(&mut self, sample: &Sample) {
        let pos = sample.pos();
        let weight = self.last.map_or(0.0, |last| pos.distance(last)) + self.rest_weight;
        self.last = Some(pos);
        self.weight += weight;
        self.pressure += weight * adjusted(sample.pressure, self.sensitivity);
        self.flatness += weight * flatness(sample.tilt);
    }

    /// Grain gain of the stroke as drawn so far.
    pub fn gain(&self) -> f32 {
        if self.weight <= 0.0 {
            return NEUTRAL_GAIN;
        }
        gain(self.pressure / self.weight, self.flatness / self.weight)
    }

    /// Average opacity of the stroke as drawn so far: what its gain amounts to on the grain.
    pub fn opacity(&self) -> f32 {
        grain::coverage(self.gain())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample(x: f32, pressure: f32, tilt: f32) -> Sample {
        Sample::quantized(x, 0.0, pressure, tilt, x * 4.0).expect("finite")
    }

    fn tone_of(samples: &[Sample], sensitivity: f32) -> f32 {
        let mut tone = Tone::new(sensitivity, 0.2);
        samples.iter().for_each(|s| tone.add(s));
        tone.gain()
    }

    #[test]
    fn width_follows_pressure_mildly_and_tilt_strongly() {
        assert!((pressure_width(0.0) - PRESSURE_WIDTH.0).abs() < 1e-6);
        assert!((pressure_width(0.5) - 1.0).abs() < 1e-6);
        assert!((pressure_width(1.0) - PRESSURE_WIDTH.1).abs() < 1e-6);
        // Upright and ordinary writing postures (up to about 43 degrees) do not broaden.
        for tilt in [0.0, 0.3, 0.6, 0.75] {
            assert_eq!(width_factor(0.5, tilt), 1.0, "tilt {tilt}");
        }
        assert!((width_factor(0.5, 1.4) - FLAT_WIDTH).abs() < 1e-6);
        assert!((width_factor(1.0, std::f32::consts::FRAC_PI_2) - PRESSURE_WIDTH.1 * FLAT_WIDTH).abs() < 1e-5);
        // Monotonic in both inputs.
        let mut prev = 0.0;
        for i in 0..=100 {
            let f = width_factor(0.2, i as f32 * 0.0157);
            assert!(f >= prev);
            prev = f;
        }
        let mut prev = 0.0;
        for i in 0..=100 {
            let f = width_factor(i as f32 * 0.01, 1.0);
            assert!(f > prev);
            prev = f;
        }
    }

    #[test]
    fn tone_follows_pressure_and_fades_when_flat() {
        assert!((gain(0.0, 0.0) - GAIN_RANGE.0).abs() < 1e-6);
        assert!((gain(0.5, 0.0) - NEUTRAL_GAIN).abs() < 1e-6);
        assert!((gain(1.0, 0.0) - GAIN_RANGE.1).abs() < 1e-6);
        assert!((gain(1.0, 1.0) - GAIN_RANGE.1 * (1.0 - FLAT_FADE)).abs() < 1e-6);
        let mut prev = 0.0;
        for i in 0..=100 {
            let g = gain(i as f32 * 0.01, 0.3);
            assert!(g > prev);
            prev = g;
        }
        // What reaches the paper: about 35 % for a light touch, 60 % without pressure
        // information, 90 % for a firm stroke.
        let opacity = |pressure: f32| grain::coverage(gain(pressure, 0.0));
        let (light, neutral, firm) = (opacity(0.0), opacity(0.5), opacity(1.0));
        assert!((light - 0.35).abs() < 0.02 && (neutral - grain::MEAN).abs() < 0.01 && (firm - 0.9).abs() < 0.03, "{light} {neutral} {firm}");
        assert_eq!(toned(0xFF12_3456, 0.5), 0x8012_3456);
        assert_eq!(toned(0x8012_3456, 0.5), 0x4012_3456);
        assert_eq!(toned(0xFF12_3456, 7.0), 0xFF12_3456);
    }

    #[test]
    fn tone_is_the_distance_weighted_mean_along_the_stroke() {
        // Without pressure information the tone is neutral, whatever the sensitivity.
        let neutral: Vec<Sample> = (0..50).map(|i| sample(i as f32, 0.5, 0.2)).collect();
        for sensitivity in [0.0, 0.5, 1.0] {
            assert!((tone_of(&neutral, sensitivity) - NEUTRAL_GAIN).abs() < 2e-3);
        }
        assert_eq!(Tone::new(1.0, 0.2).gain(), NEUTRAL_GAIN);
        assert!((Tone::new(1.0, 0.2).opacity() - grain::MEAN).abs() < 0.01);

        let light: Vec<Sample> = (0..50).map(|i| sample(i as f32, 0.08, 0.2)).collect();
        let firm: Vec<Sample> = (0..50).map(|i| sample(i as f32, 0.95, 0.2)).collect();
        let (l, f) = (tone_of(&light, 1.0), tone_of(&firm, 1.0));
        assert!(l < 0.62 && f > 1.65, "{l} {f}");
        // Sensitivity 0 ignores the pressure, half sensitivity halves its effect.
        assert!((tone_of(&firm, 0.0) - NEUTRAL_GAIN).abs() < 2e-3);
        assert!(tone_of(&firm, 0.5) > 1.2 && tone_of(&firm, 0.5) < 1.5);

        // A light landing followed by a long firm run is firm; the same samples packed into the
        // landing spot (a hesitating pencil) barely count.
        let mut stroke = vec![sample(0.0, 0.05, 0.2), sample(0.2, 0.1, 0.2), sample(0.4, 0.2, 0.2)];
        stroke.extend((1..80).map(|i| sample(i as f32, 0.9, 0.2)));
        assert!(tone_of(&stroke, 1.0) > 1.55);

        // The tone does not depend on the sample rate.
        let dense: Vec<Sample> = (0..200).map(|i| sample(i as f32 * 0.25, 0.2 + 0.003 * i as f32, 0.2)).collect();
        let sparse: Vec<Sample> = dense.iter().step_by(4).copied().collect();
        assert!((tone_of(&dense, 1.0) - tone_of(&sparse, 1.0)).abs() < 0.03);

        // Shading with a flat pencil is lighter than writing with the same pressure.
        let flat: Vec<Sample> = (0..50).map(|i| sample(i as f32, 0.5, 1.4)).collect();
        assert!((tone_of(&flat, 1.0) - NEUTRAL_GAIN * (1.0 - FLAT_FADE)).abs() < 2e-3);
        assert!((mean_width_factor(&flat, 1.0) - FLAT_WIDTH).abs() < 1e-3);
        assert!((mean_width_factor(&neutral, 1.0) - 1.0).abs() < 1e-3);
        assert_eq!(mean_width_factor(&[], 1.0), 1.0);
    }
}
