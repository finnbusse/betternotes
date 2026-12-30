//! Test support: deterministic synthetic handwriting and scratch directories.

use std::path::PathBuf;
use std::sync::atomic::{AtomicU32, Ordering};
use std::sync::{Arc, OnceLock};
use std::time::Instant;

use crate::geom::{vec2, Vec2};
use crate::model::{Brush, ElementList, Sample, StrokeData};
use crate::page::Page;
use crate::shapes::{Figure, Hand, Node, SNAP_CATCHES};
use crate::storage;

/// Small deterministic generator (xorshift64*), good enough for jitter.
pub struct Rng(pub u64);

impl Rng {
    pub fn unit(&mut self) -> f32 {
        self.0 ^= self.0 >> 12;
        self.0 ^= self.0 << 25;
        self.0 ^= self.0 >> 27;
        ((self.0.wrapping_mul(0x2545_F491_4F6C_DD1D) >> 40) as f32) / (1u64 << 24) as f32
    }

    pub fn range(&mut self, lo: f32, hi: f32) -> f32 {
        lo + (hi - lo) * self.unit()
    }
}

/// How long (ms) this thread has been computing. What else the machine is busy with does not count, where that can be
/// told; it is told in steps of a few ms.
pub fn spent_ms() -> f64 {
    static BEGIN: OnceLock<Instant> = OnceLock::new();
    let told = std::fs::read_to_string("/proc/thread-self/schedstat").ok();
    let nanos = told.and_then(|told| told.split(' ').next()?.parse::<f64>().ok());
    nanos.map_or_else(|| BEGIN.get_or_init(Instant::now).elapsed().as_secs_f64() * 1e3, |nanos| nanos / 1e6)
}

/// A fresh scratch directory under `engine/target/test-tmp`.
pub fn temp_dir(name: &str) -> PathBuf {
    static COUNTER: AtomicU32 = AtomicU32::new(0);
    let dir = PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../../target/test-tmp")
        .join(format!("{name}-{}-{}", std::process::id(), COUNTER.fetch_add(1, Ordering::Relaxed)));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).expect("create scratch dir");
    dir
}

/// A hand on a page in its natural size on the glass, without a printed grid, that figures catch.
pub fn hand() -> Hand {
    Hand::new(0.35, None, SNAP_CATCHES)
}

/// An open line with bends at `nodes`.
pub fn bent(nodes: &[Vec2], arrow: bool) -> Figure {
    Figure::Path { nodes: nodes.iter().copied().map(Node::corner).collect(), closed: false, arrow }
}

/// A smooth curve through `nodes`.
pub fn smooth(nodes: &[Vec2], closed: bool) -> Figure {
    Figure::Path { nodes: nodes.iter().copied().map(Node::smooth).collect(), closed, arrow: false }
}

/// A figure as the hand leaves it on a page.
pub fn figure_data(id: u64, figure: &Figure) -> StrokeData {
    figure.store(&stroke_data(id, Brush::Shape, 1.4, Vec::new()))
}

/// A new, empty page in a directory of its own.
pub fn open_page(name: &str) -> Arc<Page> {
    Page::open(&temp_dir(name).join("page.bnp")).expect("open")
}

/// The bytes of a page file with these elements, to compare contents. The next id is left out,
/// it does not go back with an undo.
pub fn stored(elements: &ElementList) -> Vec<u8> {
    storage::encode(elements, 0)
}

/// Directory for artefacts meant to be looked at (`engine/target/test-out`).
pub fn out_dir() -> PathBuf {
    let dir = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../../target/test-out");
    std::fs::create_dir_all(&dir).expect("create output dir");
    dir
}

/// Densely samples the parametric curve `f` over `0..=t_end`.
pub fn curve(f: impl Fn(f32) -> Vec2, t_end: f32) -> Vec<Vec2> {
    let n = 1500;
    (0..=n).map(|i| f(t_end * i as f32 / n as f32)).collect()
}

/// Simulates a hand drawing the dense polyline `path` at roughly `speed` pt/s: 240 Hz samples,
/// slower in tight bends, pressure that ramps in and out and is heavier on down strokes, and a
/// little sensor noise.
pub fn draw(path: &[Vec2], speed: f32, rng: &mut Rng) -> Vec<Sample> {
    let mut samples = Vec::new();
    if path.is_empty() {
        return samples;
    }
    let mut lengths = vec![0.0f32];
    for w in path.windows(2) {
        lengths.push(lengths[lengths.len() - 1] + w[0].distance(w[1]));
    }
    let total = lengths[lengths.len() - 1];
    let duration_guess = (total / speed).max(0.03);
    let (mut s, mut time, mut index) = (0.0f32, 0.0f32, 0usize);
    loop {
        while index + 2 < path.len() && lengths[index + 1] < s {
            index += 1;
        }
        let seg = lengths[(index + 1).min(lengths.len() - 1)] - lengths[index];
        let t = if seg > 0.0 { ((s - lengths[index]) / seg).clamp(0.0, 1.0) } else { 0.0 };
        let next = path[(index + 1).min(path.len() - 1)];
        let pos = path[index].lerp(next, t);
        // Local bend: angle between the directions a little behind and ahead.
        let behind = path[index.saturating_sub(12)];
        let ahead = path[(index + 12).min(path.len() - 1)];
        let (d0, d1) = ((pos - behind).normalized(), (ahead - pos).normalized());
        let bend = d0.cross(d1).abs().atan2(d0.dot(d1));
        let v = speed / (1.0 + 2.2 * bend);
        let ramp_in = (time / 0.035).min(1.0);
        let ramp_out = ((duration_guess * 1.25 - time) / 0.05).clamp(0.12, 1.0);
        let down = d1.y.max(0.0);
        let pressure = ((0.42 + 0.3 * down) * ramp_in.max(0.15) * ramp_out + rng.range(-0.015, 0.015)).clamp(0.02, 1.0);
        let noise = vec2(rng.range(-0.03, 0.03), rng.range(-0.03, 0.03));
        if let Some(sample) = Sample::quantized(pos.x + noise.x, pos.y + noise.y, pressure, 0.3, time * 1000.0) {
            samples.push(sample);
        }
        if s >= total {
            break;
        }
        s = (s + v / 240.0).min(total);
        time += 1.0 / 240.0;
    }
    samples
}

/// Wraps samples into stroke data with default colour and sensitivity.
pub fn stroke_data(id: u64, brush: Brush, width: f32, samples: Vec<Sample>) -> StrokeData {
    StrokeData {
        id,
        brush,
        argb: 0xFF1A_2B4C,
        width,
        sensitivity: 1.0,
        flags: 0,
        created_ms: 1_700_000_000_000 + id as i64 * 400,
        samples,
        shape: None,
    }
}

/// A sine-like stroke about 60 pt wide and 16 pt tall whose box starts near `(x, y)`.
pub fn wavy_stroke(id: u64, brush: Brush, x: f32, y: f32, width: f32) -> StrokeData {
    let mut rng = Rng(0x9E37_79B9_7F4A_7C15 ^ id);
    let path = curve(|t| vec2(x + 60.0 * t, y + 8.0 + 8.0 * (t * 9.0).sin()), 1.0);
    stroke_data(id, brush, width, draw(&path, 180.0, &mut rng))
}

/// Straight stroke from `a` to `b` sampled every `step` pt with constant pressure.
pub fn line_samples(a: Vec2, b: Vec2, step: f32) -> Vec<Sample> {
    let n = (a.distance(b) / step).ceil().max(1.0) as usize;
    (0..=n)
        .filter_map(|i| {
            let p = a.lerp(b, i as f32 / n as f32);
            Sample::quantized(p.x, p.y, 0.5, 0.0, i as f32 * 4.0)
        })
        .collect()
}

/// Glyph-like pen paths of x-height `size` starting at the baseline point `origin`. Returns the
/// path and the advance to the next glyph.
pub fn glyph(kind: u32, origin: Vec2, size: f32) -> (Vec<Vec2>, f32) {
    let tau = std::f32::consts::TAU;
    match kind % 6 {
        // cursive loops: "ell"
        0 => {
            let path = curve(
                |t| {
                    let h = if t < tau { 1.0 } else { 1.9 };
                    vec2(origin.x + size * (0.28 * t - 0.42 * t.sin()), origin.y - size * h * 0.5 * (1.0 - t.cos()))
                },
                3.0 * tau,
            );
            (path, size * 5.6)
        }
        // humps: "mn"
        1 => {
            let path = curve(
                |t| vec2(origin.x + size * 0.36 * t, origin.y - size * (0.5 * (t * 2.0).sin()).abs() * 1.9),
                std::f32::consts::PI * 1.5,
            );
            (path, size * 2.0)
        }
        // closed bowl with a tail: "a"
        2 => {
            let path = curve(
                |t| {
                    if t < tau {
                        vec2(origin.x + size * (0.5 + 0.5 * (t + 0.6).cos()), origin.y - size * (0.5 + 0.5 * (t + 0.6).sin()))
                    } else {
                        let u = (t - tau) / 1.2;
                        vec2(origin.x + size * (0.92 + 0.25 * u * u), origin.y - size * (0.78 - 0.78 * u))
                    }
                },
                tau + 1.2,
            );
            (path, size * 1.5)
        }
        // tall stem with a hook: "l" / "t"
        3 => {
            let path = curve(
                |t| vec2(origin.x + size * (0.15 + 0.5 * (t - 0.75).max(0.0).powi(2) * 4.0), origin.y - size * 1.9 * (1.0 - t).max(0.0)),
                1.0,
            );
            (path, size * 0.9)
        }
        // zigzag: "w"
        4 => {
            let pts = [vec2(0.0, -1.0), vec2(0.3, 0.0), vec2(0.6, -0.8), vec2(0.9, 0.0), vec2(1.2, -1.0)];
            let path = curve(
                |t| {
                    let i = (t.floor() as usize).min(3);
                    let p = pts[i].lerp(pts[i + 1], t - i as f32);
                    vec2(origin.x + size * p.x, origin.y + size * p.y)
                },
                4.0,
            );
            (path, size * 1.6)
        }
        // tight curl: "o" drawn twice with a small radius
        _ => {
            let path = curve(
                |t| vec2(origin.x + size * (0.35 + 0.3 * t.cos() + 0.03 * t), origin.y - size * (0.45 + 0.4 * t.sin())),
                2.2 * tau,
            );
            (path, size * 1.1)
        }
    }
}

/// A line of synthetic handwriting: `count` strokes of x-height `size` starting at `origin`,
/// including the occasional dot and cross bar.
pub fn handwriting(origin: Vec2, size: f32, count: usize, rng: &mut Rng) -> Vec<Vec<Sample>> {
    let mut strokes = Vec::new();
    let mut x = origin.x;
    while strokes.len() < count {
        let kind = (rng.unit() * 6.0) as u32;
        let wobble = vec2(0.0, rng.range(-0.06, 0.06) * size);
        let (path, advance) = glyph(kind, vec2(x, origin.y) + wobble, size * rng.range(0.9, 1.1));
        strokes.push(draw(&path, size * rng.range(22.0, 34.0), rng));
        if kind == 3 && strokes.len() < count {
            // cross bar
            let y = origin.y - size * 1.2;
            strokes.push(draw(&curve(|t| vec2(x - 0.2 * size + t * size * 0.9, y + t * 0.05 * size), 1.0), size * 40.0, rng));
        }
        if kind == 1 && strokes.len() < count {
            // dot: the pen rests for a few samples
            let p = vec2(x + size * 0.8, origin.y - size * 1.6);
            strokes.push((0..4).filter_map(|i| Sample::quantized(p.x, p.y, 0.3 + 0.1 * i as f32, 0.2, i as f32 * 4.2)).collect());
        }
        x += advance + size * rng.range(0.15, 0.6);
    }
    strokes
}
