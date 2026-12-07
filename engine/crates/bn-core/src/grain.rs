//! Paper grain: the texture of pencil strokes.
//!
//! A pencil deposits its lead on the tooth of the paper and skips the valleys in between. The
//! engine models the paper as a fixed *grain* field over the page, the share of lead a point
//! of the paper takes from a pencil drawn with neutral pressure. A stroke has a *gain*: every
//! pixel of it is its coverage times the stroke colour times `min(1, gain * grain)`. A light
//! stroke (gain below 1) is a faint, sandy trace on the high points of the paper; a firm one
//! (gain above 1) fills the valleys, so it is darker *and* more solid. The field is a function
//! of the **page** position only, so the same point of the page always shows the same grain,
//! whichever tile it is rendered into, and strokes can be re-rendered, erased next to and
//! shaded over without the texture moving.
//!
//! Strokes do not store their gain but what it amounts to: the alpha of a pencil stroke's
//! colour is its average opacity over the grain ([`coverage`]), which is also what a flat
//! vector fill needs to be as dark as the textured stroke. The renderer turns the alpha back
//! into the gain ([`gain_for_alpha`]).
//!
//! The field is periodic with [`PERIOD`] in both directions and defined by a small texture
//! pyramid: level 0 has [`BASE`] texels per period, every further level halves that with a
//! box filter. Level 0 is a sum of smooth noise octaves (cells of 1 to 16 texels), which
//! gives the fine sandy tooth of drawing paper. A viewport samples the pyramid trilinearly:
//! bilinear within a level, blended between the two levels whose texels come closest to one
//! device pixel. Zooming out therefore averages the grain instead of aliasing it, and its
//! mean ([`MEAN`]) is the same at every zoom.
//!
//! Everything is integer arithmetic on a table built once per process, so the grain is
//! bit-identical on every platform, cheap enough to evaluate per covered pixel, and can be
//! handed to the app as a tile ([`tile`]) for drawing wet pencil strokes that match the
//! committed ones.

use std::sync::OnceLock;

use crate::error::{EngineError, Result};
use crate::geom::Vec2;
use crate::raster::Shade;

/// Period of the grain in page units (`NativeEngine.PENCIL_GRAIN_PERIOD`).
pub const PERIOD: f32 = 64.0;
/// Mean of the grain: the average opacity of a stroke drawn with gain 1.
pub const MEAN: f32 = 0.62;
/// Gain 1 in the fixed-point unit of [`gain_for_alpha`] and [`Sampler::set_gain`].
pub const GAIN_ONE: u32 = 256;
/// Largest tile edge [`tile`] hands out.
pub const MAX_TILE: usize = 2048;

/// Texels per period at level 0 (a texel is a quarter of a pt).
const BASE: usize = 256;
/// Number of pyramid levels: 256, 128, … 8 texels per period.
const LEVELS: usize = 6;
/// Noise octaves of level 0; octave `k` has cells of `2^k` texels.
const OCTAVES: usize = 5;
/// Amplitude of each octave. The paper tooth is finer than a pt, so the two finest octaves
/// dominate; the coarse ones add the slight unevenness that survives zooming out.
const OCTAVE_WEIGHTS: [i64; OCTAVES] = [14, 9, 5, 3, 2];
/// Grain of the average paper before clipping, in 1/255.
const LEVEL: i64 = 162;
/// Standard deviation of the grain before clipping, in 1/255.
const SPREAD: f64 = 56.0;
/// Deepest valley: no point of the paper stays completely clean under a pencil.
const FLOOR: i64 = 36;

/// Fractional bits of texture coordinates.
const COORD_BITS: u32 = 32;
/// Largest tile (in pixels) whose grain a [`Sampler`] remembers.
const MAX_CACHED_PIXELS: usize = 2048 * 2048;

/// The texture pyramid, built on first use.
struct Pyramid {
    /// `levels[l]` holds `(BASE >> l)^2` grain values in 1/255, row-major.
    levels: [Vec<u8>; LEVELS],
    /// Number of level-0 texels per grain value.
    histogram: [u32; 256],
    /// The gain (in 1/[`GAIN_ONE`]) of a stroke for each average opacity in 1/255.
    gains: [u16; 256],
}

static PYRAMID: OnceLock<Pyramid> = OnceLock::new();

/// Integer hash with good avalanche behaviour (lowbias32).
#[inline]
fn hash(mut v: u32) -> u32 {
    v ^= v >> 16;
    v = v.wrapping_mul(0x7FEB_352D);
    v ^= v >> 15;
    v = v.wrapping_mul(0x846C_A68B);
    v ^ (v >> 16)
}

/// Doubles the resolution of the periodic `n` x `n` plane with the smooth kernel `[1 3 3 1] / 4`
/// per axis (repeated application converges to quadratic B-spline interpolation).
fn upsample(src: &[u16], n: usize) -> Vec<u16> {
    let m = 2 * n;
    let mut out = vec![0u16; m * m];
    // Output cell `i` lies in source cell `i / 2`, nearer to its left or right neighbour.
    let neighbour = |i: usize| if i % 2 == 0 { (i / 2 + n - 1) % n } else { (i / 2 + 1) % n };
    for y in 0..m {
        let (near_row, far_row) = (y / 2 * n, neighbour(y) * n);
        for x in 0..m {
            let (near, far) = (x / 2, neighbour(x));
            let sum = 9 * u32::from(src[near_row + near])
                + 3 * u32::from(src[near_row + far])
                + 3 * u32::from(src[far_row + near])
                + u32::from(src[far_row + far]);
            out[y * m + x] = ((sum + 8) >> 4) as u16;
        }
    }
    out
}

/// Smooths the periodic `n` x `n` plane with the binomial kernel `[1 2 1] / 4` per axis.
fn soften(src: &[u16], n: usize) -> Vec<u16> {
    let at = |x: usize, y: usize| u32::from(src[(y % n) * n + x % n]);
    let mut out = vec![0u16; n * n];
    for y in 0..n {
        for x in 0..n {
            // Offsets of `n - 1` reach the left and the upper neighbour across the period.
            let row = |y: usize| at(x + n - 1, y) + 2 * at(x, y) + at(x + 1, y);
            out[y * n + x] = ((row(y + n - 1) + 2 * row(y) + row(y + 1) + 8) >> 4) as u16;
        }
    }
    out
}

/// Noise octave `k` at level-0 resolution: white noise on a lattice of `BASE >> k` cells per
/// period, smoothly interpolated. Values are 8.8 fixed point. The finest octave is softened so
/// that level 0 holds nothing a bilinear lookup would show as a grid when zoomed in.
fn octave(k: usize) -> Vec<u16> {
    let mut n = BASE >> k;
    let seed = 0x9E37_79B9u32.wrapping_mul(k as u32 + 1);
    let mut plane: Vec<u16> = (0..n * n).map(|i| ((hash(i as u32 ^ seed) >> 24) << 8) as u16).collect();
    for _ in 0..k {
        plane = upsample(&plane, n);
        n *= 2;
    }
    if k == 0 {
        plane = soften(&plane, n);
    }
    plane
}

impl Pyramid {
    fn build() -> Pyramid {
        // Weighted sum of the octaves around their mean.
        let mut sum = vec![0i64; BASE * BASE];
        for (k, weight) in OCTAVE_WEIGHTS.iter().enumerate() {
            for (acc, value) in sum.iter_mut().zip(octave(k)) {
                *acc += weight * (i64::from(value) - 0x7F80);
            }
        }
        // Normalise to the wanted spread. Square root and division are exactly rounded, so the
        // gain is the same on every platform.
        let variance = sum.iter().map(|v| (v * v) as f64).sum::<f64>() / sum.len() as f64;
        let gain = (SPREAD / variance.sqrt().max(1.0) * (1u64 << 32) as f64) as i64;
        let base: Vec<u8> = sum.iter().map(|v| (LEVEL + ((v * gain) >> 32)).clamp(FLOOR, 255) as u8).collect();

        let mut levels: [Vec<u8>; LEVELS] = Default::default();
        levels[0] = base;
        for level in 1..LEVELS {
            let n = BASE >> level;
            let finer = &levels[level - 1];
            let texel = |x: usize, y: usize| u32::from(finer[y * 2 * n + x]);
            levels[level] = (0..n * n)
                .map(|i| {
                    let (x, y) = (2 * (i % n), 2 * (i / n));
                    ((texel(x, y) + texel(x + 1, y) + texel(x, y + 1) + texel(x + 1, y + 1) + 2) / 4) as u8
                })
                .collect();
        }
        let mut histogram = [0u32; 256];
        for &value in &levels[0] {
            histogram[usize::from(value)] += 1;
        }
        let mut pyramid = Pyramid { levels, histogram, gains: [0; 256] };
        // Invert `covered`: the smallest gain that reaches each average opacity.
        let texels = (BASE * BASE) as u64;
        for alpha in 0..256u64 {
            let (mut lo, mut hi) = (0u32, u32::from(u16::MAX));
            while lo < hi {
                let mid = (lo + hi) / 2;
                if pyramid.covered(mid) >= alpha * texels {
                    hi = mid;
                } else {
                    lo = mid + 1;
                }
            }
            pyramid.gains[alpha as usize] = lo as u16;
        }
        pyramid
    }

    fn get() -> &'static Pyramid {
        PYRAMID.get_or_init(Pyramid::build)
    }

    /// Sum over all level-0 texels of the opacity (in 1/255) under `gain` (in 1/[`GAIN_ONE`]).
    fn covered(&self, gain: u32) -> u64 {
        self.histogram.iter().enumerate().map(|(value, &count)| u64::from(amplified(value as u32, gain)) * u64::from(count)).sum()
    }
}

/// Opacity in 1/255 of a point with grain `value` under `gain` (in 1/[`GAIN_ONE`]).
#[inline]
fn amplified(value: u32, gain: u32) -> u32 {
    ((value * gain) >> 8).min(255)
}

/// Average opacity (`0..=1`) of a pencil stroke drawn with `gain`: the mean of
/// `min(1, gain * grain)` over the paper.
pub fn coverage(gain: f32) -> f32 {
    let gain = (gain.clamp(0.0, 255.0) * GAIN_ONE as f32).round() as u32;
    Pyramid::get().covered(gain) as f32 / (255 * BASE * BASE) as f32
}

/// The gain, in 1/[`GAIN_ONE`], with which a pencil stroke whose colour has the alpha `alpha`
/// (in 1/255, its average opacity) is drawn. Inverse of [`coverage`].
pub fn gain_for_alpha(alpha: u32) -> u32 {
    u32::from(Pyramid::get().gains[alpha.min(255) as usize])
}

/// Texture coordinates along one axis of a viewport: `start + pixel * step`, in texels with
/// [`COORD_BITS`] fractional bits. Texel `i` has its centre at coordinate `i`.
#[derive(Clone, Copy)]
struct Axis {
    start: i64,
    step: i64,
}

impl Axis {
    #[inline]
    fn at(&self, pixel: usize) -> i64 {
        self.start.wrapping_add((pixel as i64).wrapping_mul(self.step))
    }
}

/// Interpolation state of one pyramid level for the current pixel row.
#[derive(Clone, Copy, Default)]
struct Row {
    /// Offsets of the two texel rows around the pixel centre.
    upper: usize,
    lower: usize,
    /// Weight of the lower row in 1/256.
    weight: u32,
}

/// One pyramid level positioned for a viewport.
#[derive(Clone, Copy)]
struct LevelView {
    texels: &'static [u8],
    /// log2 of the texels per period.
    bits: u32,
    x: Axis,
    y: Axis,
    row: Row,
}

impl LevelView {
    fn new(level: usize, origin: Vec2, scale: f32) -> LevelView {
        let n = BASE >> level;
        // Texel size in pt and pixel step in texels. Everything below is exactly rounded
        // double arithmetic, so equal page positions map to equal coordinates in every tile.
        let texel = f64::from(PERIOD) / n as f64;
        let step = 1.0 / (f64::from(scale) * texel);
        let unit = (1u64 << COORD_BITS) as f64;
        let axis = |origin: f32| {
            // Coordinate of the centre of pixel 0, wrapped into the period.
            let start = (f64::from(origin) / texel + 0.5 * step - 0.5).rem_euclid(n as f64);
            Axis { start: (start * unit) as i64, step: (step * unit).min(unit * 65536.0) as i64 }
        };
        LevelView { texels: &Pyramid::get().levels[level], bits: n.trailing_zeros(), x: axis(origin.x), y: axis(origin.y), row: Row::default() }
    }

    #[inline]
    fn set_row(&mut self, y: usize) {
        let v = self.y.at(y);
        let mask = (1usize << self.bits) - 1;
        let upper = (v >> COORD_BITS) as usize & mask;
        self.row = Row { upper: upper << self.bits, lower: ((upper + 1) & mask) << self.bits, weight: ((v >> (COORD_BITS - 8)) & 0xFF) as u32 };
    }

    /// Bilinear sample of pixel `x` of the current row, in 1/65280 (8.8 fixed point).
    #[inline]
    fn at(&self, x: usize) -> u32 {
        let u = self.x.at(x);
        let mask = (1usize << self.bits) - 1;
        let left = (u >> COORD_BITS) as usize & mask;
        let right = (left + 1) & mask;
        let weight = ((u >> (COORD_BITS - 8)) & 0xFF) as u32;
        let texel = |offset: usize| u32::from(self.texels[offset]);
        let upper = texel(self.row.upper + left) * (256 - weight) + texel(self.row.upper + right) * weight;
        let lower = texel(self.row.lower + left) * (256 - weight) + texel(self.row.lower + right) * weight;
        (upper * (256 - self.row.weight) + lower * self.row.weight) >> 8
    }
}

/// The grain as seen through a viewport: per device pixel, the opacity in 1/255 of a pencil
/// stroke of the current gain.
///
/// Usage: [`Shade::row`] once per pixel row, then [`Shade::at`] for the pixels of that row.
#[derive(Clone)]
pub struct Sampler {
    fine: LevelView,
    coarse: LevelView,
    /// Weight of the coarse level in 1/256 (0 = the fine level alone).
    blend: u32,
    /// Gain of the stroke being filled, in 1/[`GAIN_ONE`].
    gain: u32,
    /// Grain of the tile pixels evaluated so far, `width` per row (0 = not yet; the grain itself
    /// is never 0). Strokes that overlap, as in shading, look the grain of a pixel up once.
    cache: Vec<u8>,
    width: usize,
    /// Offset of the current row in `cache`.
    row: usize,
}

impl Sampler {
    /// The grain for a viewport whose top-left pixel corner is the page point `origin` and
    /// which shows `scale` device pixels per pt.
    pub fn new(origin: Vec2, scale: f32) -> Sampler {
        // Level-0 texels per device pixel; the fine level is the coarsest one whose texels
        // are not larger than a pixel (level 0 when zoomed in beyond its resolution).
        let mut ratio = BASE as f64 / (f64::from(PERIOD) * f64::from(scale));
        let mut level = 0;
        while ratio >= 2.0 && level + 1 < LEVELS {
            ratio *= 0.5;
            level += 1;
        }
        let blend = if level + 1 < LEVELS { ((ratio - 1.0).clamp(0.0, 1.0) * 256.0) as u32 } else { 0 };
        let fine = LevelView::new(level, origin, scale);
        let coarse = if blend > 0 { LevelView::new(level + 1, origin, scale) } else { fine };
        Sampler { fine, coarse, blend: blend.min(256), gain: GAIN_ONE, cache: Vec::new(), width: 0, row: 0 }
    }

    /// Like [`Sampler::new`] for a tile of `width` x `height` pixels that several strokes are
    /// filled into: the grain of a pixel is evaluated once and remembered for the next stroke.
    pub fn for_tile(origin: Vec2, scale: f32, width: usize, height: usize) -> Sampler {
        let mut sampler = Sampler::new(origin, scale);
        if let Some(pixels) = width.checked_mul(height).filter(|&n| n <= MAX_CACHED_PIXELS) {
            sampler.cache = vec![0; pixels];
            sampler.width = width;
        }
        sampler
    }

    /// Grain in 1/255 of pixel `x` of the current row.
    #[inline]
    fn grain(&self, x: usize) -> u32 {
        if self.blend == 0 {
            (self.fine.at(x) + 128) >> 8
        } else {
            (self.fine.at(x) * (256 - self.blend) + self.coarse.at(x) * self.blend + (1 << 15)) >> 16
        }
    }

    /// Sets the gain (in 1/[`GAIN_ONE`]) of the stroke filled next; a new sampler has gain 1.
    pub fn set_gain(&mut self, gain: u32) {
        self.gain = gain.min(u32::from(u16::MAX));
    }
}

impl Shade for Sampler {
    #[inline]
    fn row(&mut self, y: usize) {
        self.fine.set_row(y);
        if self.blend > 0 {
            self.coarse.set_row(y);
        }
        self.row = y * self.width;
    }

    #[inline]
    fn at(&mut self, x: usize) -> u32 {
        // Pixels outside the remembered tile (or without one) are evaluated every time.
        let slot = if x < self.width { self.cache.get_mut(self.row + x) } else { None };
        let grain = match slot {
            Some(&mut known) if known != 0 => u32::from(known),
            _ => {
                let grain = self.grain(x);
                if x < self.width {
                    if let Some(slot) = self.cache.get_mut(self.row + x) {
                        *slot = grain as u8;
                    }
                }
                grain
            }
        };
        amplified(grain, self.gain)
    }
}

/// A seamlessly tileable grain tile of `size` x `size` texels covering one [`PERIOD`]
/// (`NativeEngine.pencilGrain`): row-major grain values in 1/255. Texel `(i, j)` is exactly
/// what a viewport at `size / PERIOD` pixels per pt shows in the pixel whose centre is the page
/// point `((i + 0.5), (j + 0.5)) * PERIOD / size`.
pub fn tile(size: usize) -> Result<Vec<u8>> {
    if size == 0 || size > MAX_TILE {
        return Err(EngineError::arg(format!("grain tile size {size} out of range 1..={MAX_TILE}")));
    }
    let mut sampler = Sampler::new(Vec2::ZERO, size as f32 / PERIOD);
    let mut out = Vec::with_capacity(size * size);
    for y in 0..size {
        sampler.row(y);
        out.extend((0..size).map(|x| sampler.at(x) as u8));
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::geom::vec2;

    fn mean(values: &[u8]) -> f32 {
        values.iter().map(|&v| f32::from(v)).sum::<f32>() / (255.0 * values.len() as f32)
    }

    /// Grain at the centre of device pixel `(x, y)` of a viewport.
    fn sample(origin: Vec2, scale: f32, x: usize, y: usize) -> u32 {
        let mut sampler = Sampler::new(origin, scale);
        sampler.row(y);
        sampler.at(x)
    }

    #[test]
    fn grain_has_the_documented_mean_at_every_level() {
        let pyramid = Pyramid::get();
        for (level, texels) in pyramid.levels.iter().enumerate() {
            assert_eq!(texels.len(), (BASE >> level) * (BASE >> level));
            assert!((mean(texels) - MEAN).abs() < 0.006, "level {level}: {}", mean(texels));
        }
        // Sandy tooth: a broad spread of values, few points that take the lead completely at
        // neutral gain, few deep valleys, none completely clean; fine levels keep their contrast.
        let base = &pyramid.levels[0];
        let share = |f: &dyn Fn(u8) -> bool| base.iter().filter(|&&v| f(v)).count() as f32 / base.len() as f32;
        let (full, deep, middle) = (share(&|v| v == 255), share(&|v| v < 64), share(&|v| (96..224).contains(&v)));
        assert!(full > 0.01 && full < 0.1, "saturated share {full}");
        assert!(deep > 0.005 && deep < 0.08, "deep share {deep}");
        assert!(middle > 0.6, "middle share {middle}");
        assert!(base.iter().all(|&v| i64::from(v) >= FLOOR));
        let deviation = |texels: &[u8]| {
            let m = mean(texels) * 255.0;
            (texels.iter().map(|&v| (f32::from(v) - m).powi(2)).sum::<f32>() / texels.len() as f32).sqrt() / 255.0
        };
        let contrast: Vec<f32> = pyramid.levels.iter().map(|l| deviation(l)).collect();
        assert!(contrast[0] > 0.12 && contrast[1] > 0.09 && contrast[2] > 0.06, "{contrast:?}");
        assert!(contrast.windows(2).all(|w| w[1] < w[0]), "zooming out smooths the grain: {contrast:?}");
    }

    #[test]
    fn grain_is_a_function_of_the_page_point() {
        // The same page points seen through differently placed viewports of one scale.
        for scale in [1.0f32, 2.0, 2.75, 4.0, 7.3, 16.0] {
            let a = vec2(13.0, 40.0);
            let pixel = 1.0 / scale;
            for (dx, dy) in [(0usize, 0usize), (37, 5), (300, 211), (511, 511)] {
                let reference = sample(a, scale, dx + 3, dy + 9);
                // A viewport that starts `dx, dy` pixels further right and down.
                let b = vec2(a.x + dx as f32 * pixel, a.y + dy as f32 * pixel);
                let got = sample(b, scale, 3, 9);
                // Origins are f32, so the two pixel centres may differ by a rounding error.
                assert!(reference.abs_diff(got) <= 1, "scale {scale}, offset {dx},{dy}: {reference} vs {got}");
                // Whole periods away the grain repeats exactly.
                let far = vec2(a.x + 3.0 * PERIOD, a.y - 7.0 * PERIOD);
                assert!(sample(far, scale, dx + 3, dy + 9).abs_diff(reference) <= 1);
            }
        }
    }

    #[test]
    fn zoom_levels_show_the_same_grain() {
        // A page region rendered at 4 px/pt and averaged down 2x2 is what 2 px/pt shows, and so
        // on: zooming changes the resolution of the grain, never its pattern.
        let origin = vec2(100.0, 250.0);
        let render = |scale: f32, size: usize| -> Vec<f32> {
            let mut sampler = Sampler::new(origin, scale);
            let mut out = Vec::with_capacity(size * size);
            for y in 0..size {
                sampler.row(y);
                out.extend((0..size).map(|x| sampler.at(x) as f32));
            }
            out
        };
        let correlation = |a: &[f32], b: &[f32]| {
            let (ma, mb) = (a.iter().sum::<f32>() / a.len() as f32, b.iter().sum::<f32>() / b.len() as f32);
            let cov: f32 = a.iter().zip(b).map(|(x, y)| (x - ma) * (y - mb)).sum();
            let (va, vb): (f32, f32) = (a.iter().map(|x| (x - ma).powi(2)).sum(), b.iter().map(|y| (y - mb).powi(2)).sum());
            cov / (va * vb).sqrt()
        };
        for (fine_scale, coarse_scale) in [(4.0f32, 2.0f32), (8.0, 4.0), (2.0, 1.0), (3.0, 1.5), (16.0, 8.0)] {
            let n = 96;
            let fine = render(fine_scale, 2 * n);
            let coarse = render(coarse_scale, n);
            let reduced: Vec<f32> = (0..n * n)
                .map(|i| {
                    let (x, y) = (2 * (i % n), 2 * (i / n));
                    (fine[y * 2 * n + x] + fine[y * 2 * n + x + 1] + fine[(y + 1) * 2 * n + x] + fine[(y + 1) * 2 * n + x + 1]) / 4.0
                })
                .collect();
            let c = correlation(&reduced, &coarse);
            assert!(c > 0.9, "{fine_scale} vs {coarse_scale} px/pt: correlation {c}");
            let (mf, mc) = (fine.iter().sum::<f32>() / fine.len() as f32, coarse.iter().sum::<f32>() / coarse.len() as f32);
            assert!((mf - mc).abs() < 4.0, "mean {mf} vs {mc}");
        }
        // Far zoomed out the grain is its mean; far zoomed in it is smooth, not blocky.
        let tiny = render(0.02, 16);
        assert!(tiny.iter().all(|v| (v / 255.0 - MEAN).abs() < 0.1));
        let huge = render(200.0, 64);
        assert!(huge.chunks_exact(64).all(|row| row.windows(2).all(|w| (w[0] - w[1]).abs() <= 8.0)));
    }

    #[test]
    fn tiles_are_seamless_and_match_the_renderer() {
        // At its native resolutions the tile is the pyramid level itself.
        assert_eq!(tile(BASE).expect("tile"), Pyramid::get().levels[0]);
        assert_eq!(tile(BASE / 4).expect("tile"), Pyramid::get().levels[2]);
        for size in [1usize, 37, 64, 200, 256, 300, 512] {
            let t = tile(size).expect("tile");
            assert_eq!(t.len(), size * size);
            assert!(t.iter().all(|&v| i64::from(v) >= FLOOR));
            if size >= 64 {
                assert!((mean(&t) - MEAN).abs() < 0.01, "size {size}: mean {}", mean(&t));
            }
            // A texel is what the renderer shows at `size / PERIOD` px per pt, also in viewports
            // that start anywhere on the pixel grid (wrapping around the period).
            let scale = size as f32 / PERIOD;
            for (x, y) in [(0usize, 0usize), (size - 1, size / 2), (size / 3, size - 1)] {
                let origin = vec2(5.0 * PERIOD, -2.0 * PERIOD);
                assert_eq!(sample(origin, scale, x, y), u32::from(t[y * size + x]), "size {size} texel {x},{y}");
            }
        }
        // Seamless: the step from the last column (row) to the first is like the steps between
        // any two neighbouring columns (rows) inside the tile. (Unrelated neighbours would
        // differ by about 60, twice the largest step inside.)
        for size in [256usize, 200] {
            let t = tile(size).expect("tile");
            let step = |a: usize, b: usize| (i32::from(t[a]) - i32::from(t[b])).abs() as f32;
            let columns: Vec<f32> =
                (0..size).map(|x| (0..size).map(|y| step(y * size + x, y * size + (x + 1) % size)).sum::<f32>() / size as f32).collect();
            let rows: Vec<f32> =
                (0..size).map(|y| (0..size).map(|x| step(y * size + x, ((y + 1) % size) * size + x)).sum::<f32>() / size as f32).collect();
            for steps in [columns, rows] {
                let (inner, wrap) = (&steps[..size - 1], steps[size - 1]);
                let (lo, hi) = inner.iter().fold((f32::MAX, f32::MIN), |(lo, hi), &s| (lo.min(s), hi.max(s)));
                assert!(wrap >= 0.9 * lo && wrap <= 1.1 * hi, "size {size}: step across the border {wrap}, inside {lo}..{hi}");
            }
        }
        assert!(tile(0).is_err() && tile(MAX_TILE + 1).is_err());
    }

    #[test]
    fn degenerate_viewports_do_not_panic() {
        for (origin, scale) in [
            (vec2(1e9, -1e9), 1e-6f32),
            (vec2(-1e9, 1e9), 1e6),
            (vec2(f32::NAN, 0.0), 1.0),
            (vec2(0.0, 0.0), f32::NAN),
            (vec2(0.0, 0.0), 0.0),
            (vec2(0.0, 0.0), f32::INFINITY),
        ] {
            let mut sampler = Sampler::new(origin, scale);
            for y in [0usize, 1, 16_383] {
                sampler.row(y);
                assert!(sampler.at(0) <= 255 && sampler.at(16_383) <= 255);
            }
        }
    }
}
