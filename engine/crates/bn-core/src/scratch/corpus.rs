//! Generated strokes for the tests of scratching out: scenes of older ink and the stroke that is
//! drawn over it. All paths are in millimetres on the glass, the way a hand makes them, whatever
//! the zoom of the page.

use std::f32::consts::{PI, TAU};

use crate::geom::{vec2, Rect, Vec2};
use crate::model::Sample;
use crate::testutil::Rng;

/// How the pen is moved along a path.
#[derive(Clone, Copy, Debug)]
pub struct Hand {
    /// Mean speed, mm/s.
    pub speed: f32,
    /// Samples per second.
    pub rate: f32,
    /// Noise of the position, mm.
    pub jitter: f32,
}

impl Hand {
    /// Draws the polyline `path` (mm) and returns the samples in page units at `glass` mm per
    /// pt. The pen comes to a stop at sharp turns and at both ends, and its speed grows with
    /// the square root of the distance from them, as it does under a constant force.
    pub fn draw(&self, path: &[Vec2], glass: f32, rng: &mut Rng) -> Vec<Sample> {
        /// Way after which the pen is at full speed, mm.
        const RUN_UP: f32 = 4.0;
        let path = even(path, 0.1);
        let n = path.len();
        let is_turn = |i: usize| {
            let (behind, ahead) = (path[i.saturating_sub(5)], path[(i + 5).min(n - 1)]);
            i == 0 || i == n - 1 || (path[i] - behind).normalized().dot((ahead - path[i]).normalized()) < 0.5
        };
        let mut away: Vec<f32> = (0..n).map(|i| if is_turn(i) { 0.0 } else { RUN_UP }).collect();
        for i in 1..n {
            away[i] = away[i].min(away[i - 1] + 0.1);
        }
        for i in (1..n).rev() {
            away[i - 1] = away[i - 1].min(away[i] + 0.1);
        }
        let mut clock = vec![0.0f32];
        for i in 1..n {
            clock.push(clock[i - 1] + 1.0 / (0.005 + 0.5 * (away[i - 1] + away[i]) / RUN_UP).sqrt());
        }
        let duration = 0.1 * (n - 1) as f32 / self.speed;
        let scale = duration / clock[n - 1].max(1e-6);
        let count = (duration * self.rate).ceil().max(1.0) as usize;
        let mut at = 0;
        (0..=count)
            .filter_map(|k| {
                let time = (k as f32 / self.rate).min(duration);
                while at + 2 < n && clock[at + 1] * scale < time {
                    at += 1;
                }
                let (t0, t1) = (clock[at] * scale, clock[(at + 1).min(n - 1)] * scale);
                let t = if t1 > t0 { ((time - t0) / (t1 - t0)).clamp(0.0, 1.0) } else { 0.0 };
                let noise = vec2(rng.range(-1.0, 1.0), rng.range(-1.0, 1.0)) * self.jitter;
                let p = (path[at].lerp(path[(at + 1).min(n - 1)], t) + noise) * (1.0 / glass);
                Sample::quantized(p.x, p.y, rng.range(0.4, 0.6), 0.3, time * 1000.0)
            })
            .collect()
    }
}

/// The polyline with a point every `step`.
pub fn even(path: &[Vec2], step: f32) -> Vec<Vec2> {
    let mut out = vec![path[0]];
    let mut left = step;
    for w in path.windows(2) {
        let len = w[0].distance(w[1]);
        let mut at = left;
        while at <= len {
            out.push(w[0].lerp(w[1], at / len));
            at += step;
        }
        left = at - len;
    }
    out
}

fn dense(f: impl Fn(f32) -> Vec2, t_end: f32) -> Vec<Vec2> {
    let n = (200.0 * t_end.max(1.0)) as usize;
    (0..=n).map(|i| f(t_end * i as f32 / n as f32)).collect()
}

/// Rounds the corners of a polyline: the mean over `radius` mm of path to both sides.
pub fn rounded(corners: &[Vec2], radius: f32) -> Vec<Vec2> {
    let path = even(corners, 0.1);
    let reach = (radius / 0.1) as usize;
    let n = path.len();
    (0..n)
        .map(|i| {
            let reach = reach.min(i).min(n - 1 - i);
            (i - reach..=i + reach).fold(Vec2::ZERO, |sum, k| sum + path[k]) * (1.0 / (2 * reach + 1) as f32)
        })
        .collect()
}

pub fn turned(path: &[Vec2], angle: f32) -> Vec<Vec2> {
    let center = Rect::from_points(path.iter().copied()).center();
    path.iter().map(|p| center + (*p - center).rotated(angle)).collect()
}

pub fn moved(path: &[Vec2], center: Vec2) -> Vec<Vec2> {
    let shift = center - Rect::from_points(path.iter().copied()).center();
    path.iter().map(|p| *p + shift).collect()
}

/// A scribble: `runs` runs of length `w` going from the top to the bottom of a height `h`.
#[derive(Clone, Copy, Debug)]
pub struct Scribble {
    pub w: f32,
    pub h: f32,
    pub runs: usize,
    /// Rounding of the turns, mm.
    pub round: f32,
    /// Relative scatter of the ends of the runs.
    pub ragged: f32,
    /// Bend of the runs (arm turning about the elbow): sagitta relative to `w`.
    pub arc: f32,
    /// Goes down and up again.
    pub back: bool,
}

impl Scribble {
    pub fn path(&self, rng: &mut Rng) -> Vec<Vec2> {
        let n = self.runs;
        let corners: Vec<Vec2> = (0..=n)
            .map(|i| {
                let t = i as f32 / n as f32;
                let t = if self.back { 1.0 - (2.0 * t - 1.0).abs() } else { t };
                let side = if i % 2 == 0 { -0.5 } else { 0.5 };
                // The turn cuts the corner; the hand aims at where the pen comes to.
                vec2(
                    (self.w + self.round) * (side + rng.range(-self.ragged, self.ragged)),
                    self.h * (t - 0.5) + rng.range(-0.5, 0.5) * self.ragged * self.w.min(self.h),
                )
            })
            .collect();
        let bend = self.arc * self.w;
        rounded(&corners, self.round).into_iter().map(|p| p + vec2(0.0, bend * (1.0 - (2.0 * p.x / self.w).powi(2)))).collect()
    }
}

/// Strokes that must stay ink whatever lies below them. `s` is the height of the letters or
/// the typical size of the sign in mm.
pub fn letters_and_signs(s: f32, rng: &mut Rng) -> Vec<(&'static str, Vec<Vec2>)> {
    // Humps: down strokes with a sharp foot, joined by arches at the top.
    let humps = |n: usize, pitch: f32, slant: f32| {
        dense(
            |t| {
                let k = t.floor();
                let f = t - k;
                // Up along an arch, then straight down.
                let (x, y) = if f < 0.55 {
                    let a = PI * f / 0.55;
                    (0.5 - 0.5 * a.cos(), (0.5 * a).sin().powf(0.8))
                } else {
                    (1.0, 1.0 - (f - 0.55) / 0.45)
                };
                vec2((k + x) * pitch + slant * y, -y) * s
            },
            n as f32,
        )
    };
    let cups = |n: usize, pitch: f32, slant: f32| humps(n, pitch, slant).into_iter().map(|p| vec2(p.x, -s - p.y)).collect::<Vec<_>>();
    let zigzag = |n: usize, pitch: f32, lean: f32, round: f32| {
        let corners: Vec<Vec2> = (0..=n)
            .map(|i| vec2(i as f32 * pitch + if i % 2 == 1 { lean } else { 0.0 }, if i % 2 == 0 { 0.0 } else { -1.0 }) * s)
            .collect();
        rounded(&corners, round * s)
    };
    let loops = |n: f32, pitch: f32, wide: f32| dense(|t| vec2(pitch * t / TAU - wide * t.sin(), -0.5 * (1.0 - t.cos())) * s, n * TAU);
    let poly = |c: &[(f32, f32)], round: f32| rounded(&c.iter().map(|&(x, y)| vec2(x, y) * s).collect::<Vec<_>>(), round * s);
    let mut signature: Vec<Vec2> = Vec::new();
    let mut x = 0.0;
    for _ in 0..14 {
        signature.push(vec2(x + rng.range(-0.5, 0.9), rng.range(-1.6, 0.4)) * s);
        x += rng.range(0.15, 0.6);
    }
    vec![
        ("m", humps(3, 0.42, 0.25)),
        ("narrow m", humps(3, 0.3, 0.2)),
        ("mm", humps(6, 0.36, 0.25)),
        ("mmm", humps(9, 0.42, 0.3)),
        ("nnn", humps(6, 0.55, 0.2)),
        ("narrow nnn", humps(6, 0.36, 0.1)),
        ("uuu", cups(6, 0.55, 0.2)),
        ("narrow uuu", cups(6, 0.36, 0.1)),
        ("ununu", {
            let mut p = cups(4, 0.5, 0.2);
            let end = p[p.len() - 1];
            let q = humps(4, 0.5, 0.2);
            p.extend(q.into_iter().map(|a| a + end));
            p
        }),
        ("w", zigzag(4, 0.3, 0.05, 0.06)),
        ("ww", zigzag(8, 0.32, 0.05, 0.08)),
        ("www", zigzag(12, 0.35, 0.1, 0.08)),
        ("narrow www", zigzag(12, 0.24, 0.05, 0.05)),
        ("vvv", zigzag(6, 0.4, 0.0, 0.03)),
        ("eee", loops(4.0, 0.7, 0.3)),
        ("lll", loops(4.0, 0.45, 0.2)),
        ("sine wave", dense(|t| vec2(0.45 * t, 0.5 * (2.0 * t).sin()) * s, 6.0 * PI)),
        ("steep sine wave", dense(|t| vec2(0.2 * t, 0.5 * (2.0 * t).sin()) * s, 5.0 * PI)),
        ("flat wavy line", dense(|t| vec2(1.2 * t, 0.12 * (2.0 * t).sin()) * s, 5.0 * PI)),
        ("zigzag underline", zigzag(20, 0.5, 0.0, 0.05).into_iter().map(|p| vec2(p.x, 0.5 * p.y)).collect()),
        ("steep zigzag underline", zigzag(24, 0.3, 0.0, 0.03)),
        ("sawtooth", zigzag(12, 0.4, 0.4, 0.0)),
        ("steep sawtooth", zigzag(12, 0.25, 0.25, 0.0)),
        ("resistor", {
            let mut c = vec![(-2.0, -0.5), (0.0, -0.5)];
            c.extend((0..6).map(|i| (0.2 + 0.36 * i as f32, if i % 2 == 0 { -1.0 } else { 0.0 })));
            c.extend([(2.2, -0.5), (4.2, -0.5)]);
            poly(&c, 0.02)
        }),
        ("upright resistor", {
            let mut c = vec![(0.0, -2.0), (0.0, 0.0)];
            c.extend((0..6).map(|i| (if i % 2 == 0 { 0.5 } else { -0.5 }, 0.2 + 0.36 * i as f32)));
            c.extend([(0.0, 2.2), (0.0, 4.2)]);
            poly(&c, 0.02)
        }),
        ("spring", dense(|t| vec2(0.32 * t / PI - 0.3 * t.sin(), 0.5 * t.cos()) * s, 9.0 * TAU)),
        ("upright spring", {
            let c: Vec<(f32, f32)> = (0..12).map(|i| (if i % 2 == 0 { -0.5 } else { 0.5 }, 0.27 * i as f32)).collect();
            poly(&c, 0.03)
        }),
        ("sigma", poly(&[(0.9, -0.9), (0.9, -1.0), (0.0, -1.0), (0.5, -0.5), (0.0, 0.0), (0.9, 0.0), (0.9, -0.1)], 0.01)),
        ("flat sigma", poly(&[(1.8, -1.0), (0.0, -1.0), (0.9, -0.5), (0.0, 0.0), (1.8, 0.0)], 0.01)),
        ("integral", dense(|t| vec2(0.35 * (PI * t).cos().powi(3), -1.6 * (0.5 - t)) * s, 1.0)),
        ("xi", poly(&[(0.9, -2.0), (0.1, -1.9), (0.8, -1.75), (0.1, -1.5), (0.7, -1.3), (0.0, -0.9), (0.8, -0.3), (0.3, 0.1)], 0.1)),
        ("epsilon", poly(&[(0.7, -0.9), (0.1, -0.8), (0.5, -0.5), (0.0, -0.2), (0.7, 0.0)], 0.1)),
        ("three", poly(&[(0.0, -1.0), (0.7, -0.9), (0.2, -0.5), (0.7, -0.2), (0.0, 0.0)], 0.1)),
        ("z", poly(&[(0.0, -1.0), (0.8, -1.0), (0.0, 0.0), (0.8, 0.0)], 0.02)),
        ("zz", poly(&[(0.0, -1.0), (0.8, -1.0), (0.0, 0.0), (0.9, -0.2), (1.0, -1.0), (1.8, -1.0), (1.0, 0.0), (1.8, 0.0)], 0.02)),
        ("tally in one go", zigzag(9, 0.22, 0.12, 0.02)),
        ("lightning", poly(&[(0.4, -2.0), (0.0, -1.0), (0.5, -1.1), (0.1, 0.0)], 0.0)),
        ("star", poly(&[(0.0, 0.0), (0.5, -1.5), (1.0, 0.0), (-0.2, -0.95), (1.2, -0.95), (0.0, 0.0)], 0.0)),
        ("strike-through, one pass", poly(&[(0.0, 0.0), (6.0, -0.2)], 0.0)),
        ("strike-through, two passes", poly(&[(0.0, 0.0), (6.0, -0.2), (0.2, -0.4)], 0.02)),
        ("strike-through, three passes", poly(&[(0.0, 0.0), (6.0, -0.2), (0.2, -0.4), (5.8, -0.6)], 0.02)),
        ("cross", poly(&[(0.0, 0.0), (4.0, -2.0), (4.0, 0.0), (0.0, -2.0)], 0.05)),
        ("signature", signature),
    ]
}

/// Older ink and the stroke that is drawn over it.
#[derive(Clone, Debug)]
pub struct Scene {
    pub name: &'static str,
    /// What the stroke is drawn over.
    pub older: Vec<Vec<Vec2>>,
    /// The writing around it, which has to stay in any case.
    pub around: Vec<Vec<Vec2>>,
    pub stroke: Vec<Vec2>,
}

impl Scene {
    /// The same with everything as one, of which nothing may go.
    fn into_drawing(self) -> Scene {
        Scene { older: [self.older, self.around].concat(), around: Vec::new(), ..self }
    }
}

/// The strokes of a printed letter with x-height 1 whose baseline starts at the origin, and its
/// advance.
fn letter(c: char) -> (Vec<Vec<Vec2>>, f32) {
    let arc = |cx: f32, cy: f32, rx: f32, ry: f32, from: f32, to: f32| -> Vec<Vec2> {
        (0..=24).map(|i| from + (to - from) * i as f32 / 24.0).map(|a| vec2(cx + rx * a.cos(), cy + ry * a.sin())).collect()
    };
    let line = |c: &[(f32, f32)]| -> Vec<Vec2> { c.iter().map(|&(x, y)| vec2(x, y)).collect() };
    let join = |mut a: Vec<Vec2>, b: Vec<Vec2>| {
        a.extend(b);
        a
    };
    match c {
        'a' => (vec![join(arc(0.45, -0.45, 0.4, 0.45, -0.7, -TAU), line(&[(0.85, -0.9), (0.85, 0.0)]))], 1.15),
        'e' => (vec![join(line(&[(0.1, -0.5), (0.8, -0.55)]), arc(0.45, -0.45, 0.4, 0.45, -0.2, -5.5))], 1.05),
        'h' => (
            vec![join(line(&[(0.1, -1.9), (0.1, 0.0), (0.12, -0.6)]), join(arc(0.4, -0.6, 0.28, 0.35, -PI, 0.0), line(&[(0.7, 0.0)])))],
            1.0,
        ),
        'i' => (vec![line(&[(0.1, -0.95), (0.1, 0.0)]), line(&[(0.1, -1.4), (0.13, -1.38)])], 0.45),
        'n' => (
            vec![join(line(&[(0.1, -0.95), (0.1, 0.0), (0.12, -0.6)]), join(arc(0.4, -0.6, 0.28, 0.35, -PI, 0.0), line(&[(0.7, 0.0)])))],
            1.0,
        ),
        'o' => (vec![arc(0.45, -0.45, 0.4, 0.45, -1.2, -1.2 - TAU)], 1.1),
        's' => (vec![join(arc(0.4, -0.7, 0.28, 0.24, -0.6, -4.4), arc(0.36, -0.22, 0.3, 0.24, -1.3, 2.6))], 0.95),
        't' => (vec![line(&[(0.3, -1.6), (0.3, -0.1), (0.45, 0.0)]), line(&[(0.0, -1.0), (0.65, -1.02)])], 0.85),
        'r' => (vec![join(line(&[(0.1, -0.9), (0.1, 0.0), (0.12, -0.6)]), arc(0.4, -0.55, 0.28, 0.35, -PI, -0.7))], 0.75),
        'w' => (vec![line(&[(0.0, -0.95), (0.25, 0.0), (0.5, -0.8), (0.75, 0.0), (1.0, -0.95)])], 1.25),
        'x' => (vec![line(&[(0.0, -0.95), (0.7, 0.0)]), line(&[(0.7, -0.95), (0.0, 0.0)])], 0.95),
        '2' => (vec![join(arc(0.45, -1.3, 0.4, 0.35, -PI, 0.4), line(&[(0.0, 0.0), (0.9, 0.0)]))], 1.15),
        '3' => (vec![join(arc(0.4, -1.25, 0.35, 0.35, -2.8, 1.3), arc(0.4, -0.45, 0.42, 0.45, -1.4, 2.8))], 1.1),
        '5' => (vec![join(line(&[(0.75, -1.7), (0.15, -1.7), (0.1, -0.95)]), arc(0.4, -0.5, 0.42, 0.5, -2.0, 2.6))], 1.1),
        '7' => (vec![line(&[(0.0, -1.6), (0.85, -1.6), (0.3, 0.0)])], 1.0),
        '8' => (
            vec![(0..=48)
                .map(|i| i as f32 * TAU / 48.0)
                .map(|t| vec2(0.45 + 0.38 * (2.0 * t).sin() * 0.9, -0.85 - 0.8 * t.cos()))
                .collect()],
            1.1,
        ),
        '+' => (vec![line(&[(0.0, -0.6), (0.9, -0.6)]), line(&[(0.45, -1.05), (0.45, -0.15)])], 1.2),
        '=' => (vec![line(&[(0.0, -0.75), (0.9, -0.75)]), line(&[(0.0, -0.4), (0.9, -0.4)])], 1.2),
        _ => (Vec::new(), 0.7),
    }
}

/// Printed handwriting with x-height `size` mm that starts at `origin` on the baseline.
pub fn write(text: &str, origin: Vec2, size: f32, rng: &mut Rng) -> Vec<Vec<Vec2>> {
    let slant = rng.range(-0.1, 0.35);
    let mut x = 0.0;
    let mut strokes = Vec::new();
    for c in text.chars() {
        let (letter, advance) = letter(c);
        let (scale, lift) = (rng.range(0.9, 1.1), rng.range(-0.06, 0.06));
        for stroke in letter {
            strokes.push(rounded(
                &stroke.iter().map(|p| origin + vec2(x + scale * (p.x - slant * p.y), lift + scale * p.y) * size).collect::<Vec<_>>(),
                0.08 * size,
            ));
        }
        x += advance * scale + rng.range(0.0, 0.15);
    }
    strokes
}

pub fn bounds(strokes: &[Vec<Vec2>]) -> Rect {
    Rect::from_points(strokes.iter().flatten().copied())
}

/// Moves strokes so that they end at `right`.
fn moved_to_right(strokes: Vec<Vec<Vec2>>, right: f32) -> Vec<Vec<Vec2>> {
    let shift = vec2(right - bounds(&strokes).r, 0.0);
    strokes.into_iter().map(|stroke| stroke.into_iter().map(|p| p + shift).collect()).collect()
}

pub const WORDS: [&str; 6] = ["heiter", "wissen", "xaether", "2x+3=5", "nase", "rest 25"];

/// Scratches the way they are made: always over ink that is meant to go.
pub fn scratches(rng: &mut Rng) -> Vec<Scene> {
    let mut scenes = Vec::new();
    let size = rng.range(2.2, 4.5);
    let word = WORDS[(rng.unit() * WORDS.len() as f32) as usize];
    let older = write(word, Vec2::ZERO, size, rng);
    let ink = bounds(&older);
    // Aimed at the letters, not at the box with its ascenders.
    let aim = vec2(ink.center().x, -0.5 * size) + vec2(rng.range(-0.5, 0.5), rng.range(-0.4, 0.4));
    let base = Scribble {
        w: ink.width() + 2.0 * size * rng.range(0.1, 0.6),
        h: size * rng.range(0.8, 1.6),
        runs: 5 + (rng.unit() * 6.0) as usize,
        round: rng.range(0.2, 0.8),
        ragged: rng.range(0.01, 0.06),
        arc: rng.range(-0.05, 0.05),
        back: false,
    };
    let over = |name, older: &Vec<Vec<Vec2>>, scribble: Scribble, angle: f32, aim: Vec2, rng: &mut Rng| {
        let (ink, lines) = (bounds(older), if bounds(older).b > 1.5 * size { 2 } else { 1 });
        let mut around = Vec::new();
        for line in -1..=lines {
            let y = 2.8 * size * line as f32;
            if line < 0 || line == lines {
                around.extend(write("nase heiter 2x+3", vec2(ink.l - rng.range(0.0, 12.0), y), size, rng));
            } else {
                around.extend(write("wissen", vec2(ink.r + rng.range(0.8, 1.5) * size, y), size, rng));
                around.extend(moved_to_right(write("rest", vec2(0.0, y), size, rng), ink.l - rng.range(0.8, 1.5) * size));
            }
        }
        Scene { name, older: older.clone(), around, stroke: moved(&turned(&scribble.path(rng), angle), aim) }
    };

    scenes.push(over("word, tight", &older, Scribble { runs: 9 + base.runs / 2, ragged: 0.02, ..base }, rng.range(-0.06, 0.06), aim, rng));
    scenes.push(over("word, loose", &older, Scribble { runs: 5 + base.runs / 4, ragged: 0.07, ..base }, rng.range(-0.12, 0.12), aim, rng));
    scenes.push(over(
        "word, down and up again",
        &older,
        Scribble { runs: 9 + base.runs / 2, back: true, ..base },
        rng.range(-0.06, 0.06),
        aim,
        rng,
    ));
    scenes.push(over("word, round turns", &older, Scribble { round: 0.4 * size, ..base }, rng.range(-0.06, 0.06), aim, rng));
    let tall = Scribble { w: size * rng.range(1.7, 2.4), h: ink.width() + 2.0, ..base };
    let tall = Scribble { runs: (tall.h / (rng.range(0.05, 0.1) * tall.w)) as usize, ..tall };
    scenes.push(over("word, dense steep runs", &older, tall, 0.5 * PI - rng.range(0.0, 0.5), aim, rng));

    // The hand turns back for a moment in the middle, or goes round and round.
    let mut faltering = Scribble { runs: 8 + base.runs / 2, ragged: 0.02, ..base };
    let path = faltering.path(rng);
    let at = (rng.range(0.3, 0.7) * path.len() as f32) as usize;
    let back = at.saturating_sub((rng.range(0.15, 0.3) * 10.0 * faltering.w) as usize);
    let path = [&path[..at], &path[back..at].iter().rev().copied().collect::<Vec<_>>(), &path[back..]].concat();
    scenes.push(Scene { stroke: moved(&path, aim), ..over("word, turning back in between", &older, faltering, 0.0, aim, rng) });
    faltering.runs = 7 + base.runs / 2;
    let (turns, wide) = (0.5 * PI * faltering.runs as f32, rng.range(0.1, 0.2) * base.w);
    let loops = dense(|t| vec2(0.5 * base.w * (2.0 * t).cos(), base.h * t / turns + 0.5 * wide * (2.0 * t).sin()), turns);
    scenes.push(Scene { stroke: moved(&loops, aim), ..over("word, flat loops", &older, faltering, 0.0, aim, rng) });

    let c = ["a", "e", "h", "x", "o", "3", "5", "8", "2", "s"][(rng.unit() * 10.0) as usize];
    let single = write(c, Vec2::ZERO, size, rng);
    let ink = bounds(&single);
    let around = Scribble { w: (ink.width() + rng.range(2.4, 4.5)).max(5.0), h: ink.height() * rng.range(0.7, 1.0), ..base };
    let (runs, aim) = (6 + base.runs / 2, ink.center() + vec2(rng.range(-0.3, 0.3), rng.range(-0.3, 0.3)));
    scenes.push(over("letter, tight", &single, Scribble { runs: runs + 2, ragged: 0.03, ..around }, rng.range(-0.1, 0.1), aim, rng));
    scenes.push(over("letter, loose", &single, Scribble { runs, ragged: 0.07, ..around }, rng.range(-0.2, 0.2), aim, rng));
    let diagonal = Scribble { w: around.w.max(ink.height() + 1.0), runs: runs + 2, ..around };
    scenes.push(over("letter, slanted", &single, diagonal, rng.range(-0.75, -0.3), aim, rng));

    let (gap, past, spacing) = (rng.range(2.0, 3.5), rng.range(0.6, 2.0), rng.range(0.13, 0.18));
    scenes.push(between_neighbours(rng, gap, past));
    scenes.push(up_and_down(rng, spacing, 2.2));
    let (lean, gap) = (rng.range(0.0, 40.0), rng.range(0.5, 1.0));
    scenes.push(leaning(rng, lean, gap));

    let mut lines = older.clone();
    lines.extend(write("nase rest", vec2(0.0, 2.8 * size), size, rng));
    let ink = bounds(&lines);
    let both =
        Scribble { w: ink.width() + rng.range(0.0, 6.0), h: 3.4 * size, runs: 8 + base.runs / 2, round: rng.range(0.5, 1.5), ..base };
    scenes.push(over("two lines", &lines, both, rng.range(-0.06, 0.06), vec2(ink.center().x, 0.9 * size), rng));
    scenes
}

/// A scratch over the word in the middle of three, `gap` mm apart, that goes `past` mm beyond
/// its ends.
pub fn between_neighbours(rng: &mut Rng, gap: f32, past: f32) -> Scene {
    let size = rng.range(2.4, 3.6);
    let older = write(WORDS[(rng.unit() * WORDS.len() as f32) as usize], Vec2::ZERO, size, rng);
    let ink = bounds(&older);
    let mut around = moved_to_right(write("wissen", Vec2::ZERO, size, rng), ink.l - gap);
    let next = write("heiter", Vec2::ZERO, size, rng);
    let shift = vec2(ink.r + gap - bounds(&next).l, 0.0);
    around.extend(next.iter().map(|stroke| stroke.iter().map(|p| *p + shift).collect()));
    let scribble = Scribble {
        w: ink.width() + 2.0 * past,
        h: size * rng.range(0.8, 1.5),
        runs: 7 + (rng.unit() * 4.0) as usize,
        round: 0.3,
        ragged: 0.01,
        arc: rng.range(-0.03, 0.03),
        back: false,
    };
    let stroke = moved(&scribble.path(rng), vec2(ink.center().x, -0.5 * size));
    Scene { name: "word between two others, past its ends", older, around, stroke }
}

/// A scratch up and down over a word. `spacing` is the distance of its runs relative to their
/// length, `height` their length relative to the height of the small letters.
pub fn up_and_down(rng: &mut Rng, spacing: f32, height: f32) -> Scene {
    let size = rng.range(2.6, 4.2).max(4.8 / height);
    let older = write(["nase", "rasen"][(rng.unit() * 2.0) as usize], Vec2::ZERO, size, rng);
    let ink = bounds(&older);
    let w = height * size;
    let runs = ((ink.width() + 1.0) / (spacing * w)).round().max(6.0) as usize;
    let scribble = Scribble { w, h: ink.width() + 1.0, runs, round: 0.2, ragged: 0.02, arc: 0.0, back: false };
    let stroke = moved(&turned(&scribble.path(rng), 0.5 * PI - rng.range(0.0, 0.3)), vec2(ink.center().x, -0.5 * size));
    Scene { name: "word, up and down", older, around: Vec::new(), stroke }
}

/// A frame with a label in it that is shaded. The ends of the runs are up to `slop` mm off, and
/// a bit inside.
pub fn labelled_frame(rng: &mut Rng, slop: f32) -> Scene {
    let (w, h) = (rng.range(24.0, 45.0), rng.range(12.0, 24.0));
    let outline = if rng.unit() < 0.3 { ring(w, h) } else { frame(w, h) };
    let label = write(["2x+3=5", "nase", "heiter", "x=3"][(rng.unit() * 4.0) as usize], Vec2::ZERO, rng.range(2.4, 3.4), rng);
    let shift = Vec2::ZERO - bounds(&label).center();
    let older = label.into_iter().map(|stroke| stroke.into_iter().map(|p| p + shift).collect()).collect();
    let inside: Vec<Vec2> = outline.iter().map(|p| vec2(p.x * (1.0 - 0.8 / w), p.y * (1.0 - 0.8 / h))).collect();
    let gap = rng.range(0.7, 1.8);
    let stroke = shading(&inside, rng.range(-0.4, 0.4), gap, slop, rng);
    let around = if outline.len() == 5 && rng.unit() < 0.5 {
        // Four lines that do not quite meet.
        let mut off = || vec2(rng.range(-0.5, 0.5), rng.range(-0.5, 0.5));
        outline.windows(2).map(|side| vec![side[0] + off(), side[1] + off()]).collect()
    } else {
        vec![outline]
    };
    Scene { name: "shaded frame with a label", older, around, stroke }
}

/// The zigzag that fills the inside of `contour`: runs at `angle`, `gap` mm apart, that end up
/// to `slop` mm before or behind the line.
pub fn shading(contour: &[Vec2], angle: f32, gap: f32, slop: f32, rng: &mut Rng) -> Vec<Vec2> {
    let flat: Vec<Vec2> = contour.iter().map(|p| p.rotated(-angle)).collect();
    let all = Rect::from_points(flat.iter().copied());
    let mut corners = Vec::new();
    let mut y = all.t + 0.6 * gap;
    while y < all.b - 0.3 * gap {
        let mut hits: Vec<f32> = flat
            .iter()
            .zip(flat.iter().cycle().skip(1))
            .filter(|(a, b)| (a.y > y) != (b.y > y))
            .map(|(a, b)| a.x + (b.x - a.x) * (y - a.y) / (b.y - a.y))
            .collect();
        hits.sort_by(f32::total_cmp);
        if hits.len() >= 2 {
            let side = if corners.len() % 2 == 0 { hits[0] } else { hits[hits.len() - 1] };
            corners.push(vec2(side + rng.range(-slop, slop), y));
        }
        y += gap;
    }
    if corners.len() < 2 {
        corners = vec![all.center(), all.center() + vec2(1.0, 0.0)];
    }
    rounded(&corners, 0.2).into_iter().map(|p| p.rotated(angle)).collect()
}

/// Labels in fields between lines that cross, as in tables, diagrams and graphs, and the shading
/// of the field around them. The hand stops `short` mm before the lines, up to 2, more or less.
pub fn shaded_fields(rng: &mut Rng, short: f32) -> Vec<Scene> {
    let mut scenes = Vec::new();
    let line = |c: &[(f32, f32)]| -> Vec<Vec2> { c.iter().map(|&(x, y)| vec2(x, y)).collect() };
    let mut add = |name, around: Vec<Vec<Vec2>>, field: &[Vec2], label: &str, angle: f32, rng: &mut Rng| {
        let gap = rng.range(0.6, 1.6);
        let size = rng.range(2.5, 3.2);
        let older = write(label, Vec2::ZERO, size, rng);
        let shift = middle_of(field) - bounds(&older).center();
        let older = older.into_iter().map(|stroke| stroke.into_iter().map(|p| p + shift).collect()).collect();
        let stroke = shading(field, angle, gap, 0.3, rng);
        scenes.push(Scene { name, older, around, stroke });
    };
    let slanted = rng.range(-0.4, 0.4);

    // The lens in which two circles overlap. Smaller by `short` where it is widest.
    let r = rng.range(13.0, 17.0);
    let circles = [-0.6, 0.6].map(|side| ring(2.0 * r, 2.0 * r).into_iter().map(|p| p + vec2(side * r, 0.0)).collect::<Vec<_>>());
    let half = |side: f32| (0..=60).map(move |i| (i as f32 / 30.0 - 1.0) * 0.927).map(move |a| vec2(side * (r * a.cos() - 0.6 * r), side * r * a.sin()));
    let lens: Vec<Vec2> = half(1.0).chain(half(-1.0)).map(|p| p * (1.0 - short / (0.4 * r))).collect();
    add("shaded overlap of two circles", circles.to_vec(), &lens, "23", slanted, rng);

    let (w, h) = (rng.range(20.0, 28.0), rng.range(8.5, 11.0));
    let mut table: Vec<Vec<Vec2>> = (0..4).map(|i| h * i as f32).map(|y| line(&[(-w, y), (2.0 * w, y)])).collect();
    table.extend((0..4).map(|i| w * (i as f32 - 1.0)).map(|x| line(&[(x, 0.0), (x, 3.0 * h)])));
    let cell = line(&[(short, h + short), (w - short, h + short), (w - short, 2.0 * h - short), (short, 2.0 * h - short)]);
    add("shaded cell of a table", table, &cell, "nase", 0.25 * slanted, rng);

    let to = rng.range(10.0, 13.0);
    let y = |x: f32| -20.0 + 0.03 * x * x;
    let curve: Vec<Vec2> = (-25..=25).map(|x| vec2(x as f32, y(x as f32))).collect();
    let limits = [-to, to].map(|x| vec![vec2(x, 0.0), vec2(x, y(x))]);
    let graph = [vec![line(&[(-32.0, 0.0), (32.0, 0.0)]), curve], limits.to_vec()].concat();
    let e = to - short;
    let area: Vec<Vec2> = [vec2(e, -short), vec2(-e, -short)]
        .into_iter()
        .chain((-10..=10).map(|i| i as f32 / 10.0 * e).map(|x| vec2(x, y(x) + short)))
        .collect();
    add("shaded area under a curve", graph, &area, "x=5", slanted, rng);

    // A bar that stands on the axis, and a sector of a pie. Their lines end at other lines.
    let (w, h) = (rng.range(8.0, 14.0), rng.range(14.0, 24.0));
    let bar = vec![line(&[(-20.0, 0.0), (40.0, 0.0)]), line(&[(0.0, 0.0), (0.0, -h)]), line(&[(0.0, -h), (w, -h)]), line(&[(w, -h), (w, 0.0)])];
    let inside = line(&[(short, -short), (w - short, -short), (w - short, short - h), (short, short - h)]);
    add("shaded bar of a diagram", bar, &inside, "25", slanted, rng);
    let r = rng.range(15.0, 20.0);
    let (from, to) = (rng.range(-0.3, 0.3), rng.range(1.2, 1.7));
    let edge = |a: f32, r: f32| vec2(r, 0.0).rotated(a);
    let pie = vec![ring(2.0 * r, 2.0 * r), vec![Vec2::ZERO, edge(from, r)], vec![Vec2::ZERO, edge(to, r)], vec![Vec2::ZERO, edge(3.5, r)]];
    let tip = edge(0.5 * (from + to), short / (0.5 * (to - from)).sin());
    let off = short / (r - short);
    let sector: Vec<Vec2> = std::iter::once(tip)
        .chain((0..=20).map(|i| from + off + (to - from - 2.0 * off) * i as f32 / 20.0).map(|a| edge(a, r - short)))
        .collect();
    add("shaded sector of a pie", pie, &sector, "25", slanted, rng);

    let field = |w: f32, h: f32, over: f32| {
        [[(0.0, -over), (0.0, h + over)], [(w, -over), (w, h + over)], [(-over, 0.0), (w + over, 0.0)], [(-over, h), (w + over, h)]]
            .map(|side| line(&side))
            .to_vec()
    };
    // Lines that are hardly longer than a tall letter.
    let (w, h) = (rng.range(10.0, 18.0), rng.range(6.4, 9.0));
    let e = short.min(1.5);
    let inside = line(&[(e, e), (w - e, e), (w - e, h - e), (e, h - e)]);
    add("shaded small field", field(w, h, 0.4), &inside, "x", 0.3 * slanted, rng);
    // The part with the label, as when a hand shades a field in more than one go. The part ends
    // with a whole run.
    let (w, h) = (rng.range(24.0, 40.0), rng.range(12.0, 24.0));
    let part = rng.range(0.3, 0.6);
    let top = rng.range(short / h, 1.0 - part - short / h);
    let angle = 0.3 * slanted;
    let along = |x: f32, y: f32| (x, (y * h + (x - 0.5 * w) * angle.tan()).clamp(short, h - short));
    let strip = line(&[along(short, top), along(w - short, top), along(w - short, top + part), along(short, top + part)]);
    add("shaded part of a field", field(w, h, 9.0), &strip, "nase", angle, rng);
    scenes
}

/// Words with lines, tall letters or other words on both sides, and the scratch that is meant for
/// them. Lines are farther away than a hand that shades would stop short of them, or they stand
/// around much more than the word.
pub fn scratches_between_others(rng: &mut Rng) -> Vec<Scene> {
    let size = rng.range(2.4, 3.6);
    let word = |text: &str, x: f32, y: f32, rng: &mut Rng| write(text, vec2(x, y), size, rng);
    let across = |ink: Rect, rng: &mut Rng| {
        let past = [rng.range(0.4, 1.2), rng.range(0.4, 1.2)];
        let w = ink.width() + past[0] + past[1];
        let runs = 6 + (rng.unit() * 6.0) as usize;
        let scribble = Scribble { w, h: size * rng.range(0.8, 1.4), runs, round: 0.3, ragged: 0.02, arc: 0.0, back: false };
        moved(&scribble.path(rng), vec2(ink.center().x + 0.5 * (past[1] - past[0]), -0.5 * size))
    };
    let grid = |x: &[f32], y: &[f32]| -> Vec<Vec<Vec2>> {
        let (l, r, t, b) = (x[0], x[x.len() - 1], y[0], y[y.len() - 1]);
        y.iter().map(|&y| vec![vec2(l, y), vec2(r, y)]).chain(x.iter().map(|&x| vec![vec2(x, t), vec2(x, b)])).collect()
    };
    let mut scenes = Vec::new();

    let older = word(["nase", "2x+3=5", "wissen"][(rng.unit() * 3.0) as usize], 0.0, 0.0, rng);
    let ink = bounds(&older);
    let row = size * rng.range(2.6, 3.2);
    let (left, right) = (ink.l - rng.range(1.5, 4.0), ink.r + rng.range(5.0, 12.0));
    let rows = [-2.0, -1.0, 0.0, 1.0].map(|i| 0.5 * (row - size) + row * i);
    let around = grid(&[left - 25.0, left, right, right + 25.0], &rows);
    scenes.push(Scene { name: "word at the left of a cell", stroke: across(ink, rng), older, around });

    let older = word("nase heiter rest", 0.0, 0.0, rng);
    let ink = bounds(&older);
    let (left, right) = (ink.l - rng.range(1.5, 3.0), ink.r + rng.range(1.5, 3.0));
    let around = [left - 40.0, left, right, right + 40.0].map(|x| vec![vec2(x, -60.0), vec2(x, 60.0)]).to_vec();
    scenes.push(Scene { name: "line in a column", stroke: across(ink, rng), older: older.clone(), around });
    let around = grid(&[left, right], &[-22.0, 14.0]);
    scenes.push(Scene { name: "line in a box around a text", stroke: across(ink, rng), older, around });

    let older = word(["nase", "rasen"][(rng.unit() * 2.0) as usize], 0.0, 0.0, rng);
    let ink = bounds(&older);
    let mut around = moved_to_right(word("rest h", 0.0, 0.0, rng), ink.l - rng.range(1.0, 2.5));
    let next = word("heiter", 0.0, 0.0, rng);
    let shift = vec2(ink.r + rng.range(1.0, 2.5) - bounds(&next).l, 0.0);
    around.extend(next.into_iter().map(|stroke| stroke.into_iter().map(|p| p + shift).collect()));
    scenes.push(Scene { name: "word between tall letters", stroke: across(ink, rng), older, around });

    // Up and down between lines of cursive writing, every word in one stroke.
    let cursive = |text: &str, x: f32, y: f32, rng: &mut Rng| vec![word(text, x, y, rng).concat()];
    let older = cursive("nase", 0.0, 0.0, rng);
    let ink = bounds(&older);
    let mut around = Vec::new();
    for line in [-1.0, 0.0, 1.0] {
        for (text, x) in [("wissen", ink.l - 6.6 * size), ("heiter", ink.r + size), ("sesam", ink.l - 0.5 * size)] {
            if line != 0.0 || text != "sesam" {
                around.extend(cursive(text, x, 2.8 * size * line, rng));
            }
        }
    }
    let w = size * rng.range(1.7, 2.3);
    let h = ink.width() + 1.0;
    let runs = (h / (rng.range(0.1, 0.16) * w)) as usize;
    let steep = Scribble { w, h, runs, round: 0.2, ragged: 0.02, arc: 0.0, back: false };
    let stroke = moved(&turned(&steep.path(rng), 0.5 * PI - rng.range(0.0, 0.3)), vec2(ink.center().x, -0.5 * size));
    scenes.push(Scene { name: "cursive word, up and down", stroke, older, around });
    scenes
}

/// A scratch up and down over a word with runs that lean by `lean` degrees, as handwriting does,
/// and are `gap` mm apart.
pub fn leaning(rng: &mut Rng, lean: f32, gap: f32) -> Scene {
    let older = write(["nase", "rasen", "heiter", "wissen"][(rng.unit() * 4.0) as usize], Vec2::ZERO, rng.range(2.5, 3.2), rng);
    let ink = bounds(&older);
    let (h, slope) = (ink.height() + 3.0, lean.to_radians().tan());
    let corners: Vec<Vec2> = (0..=((ink.width() + 2.0) / gap) as usize)
        .map(|i| (ink.l - 1.0 + gap * i as f32, if i % 2 == 0 { 0.5 } else { -0.5 } * h * rng.range(0.9, 1.1)))
        .map(|(x, y)| vec2(x - slope * y, ink.center().y + y))
        .collect();
    Scene { name: "word, up and down, leaning", older, around: Vec::new(), stroke: rounded(&corners, 0.2) }
}

/// Centre of the area inside a polygon.
fn middle_of(polygon: &[Vec2]) -> Vec2 {
    let (mut sum, mut area) = (Vec2::ZERO, 0.0);
    for (a, b) in polygon.iter().zip(polygon.iter().cycle().skip(1)) {
        sum += (*a + *b) * (a.cross(*b) / 3.0);
        area += a.cross(*b);
    }
    sum * (1.0 / area)
}

/// The points at which a zigzag along `angle` turns.
fn corner_points(path: &[Vec2], angle: f32) -> Vec<Vec2> {
    let along: Vec<f32> = path.iter().map(|p| p.rotated(-angle).x).collect();
    let turns = (0..path.len()).filter(|&i| {
        let (before, after) = (along[i] - along[i.saturating_sub(3)], along[(i + 3).min(path.len() - 1)] - along[i]);
        let is_turn = before * after < 0.0 && (along[i.saturating_sub(1)] <= along[i]) == (after < 0.0);
        i == 0 || i == path.len() - 1 || is_turn
    });
    let mut points: Vec<Vec2> = Vec::new();
    for p in turns.map(|i| path[i]) {
        if points.last().is_none_or(|last| last.distance(p) > 1.0) {
            points.push(p);
        }
    }
    points
}

pub fn ring(w: f32, h: f32) -> Vec<Vec2> {
    (0..=72).map(|i| i as f32 * TAU / 72.0).map(|a| vec2(0.5 * w * a.cos(), 0.5 * h * a.sin())).collect()
}

pub fn frame(w: f32, h: f32) -> Vec<Vec2> {
    [(-0.5, -0.5), (0.5, -0.5), (0.5, 0.5), (-0.5, 0.5), (-0.5, -0.5)].iter().map(|&(x, y)| vec2(x * w, y * h)).collect()
}

/// Drawings in which a zigzag shades, hatches or fills something that is there already.
pub fn drawings(rng: &mut Rng) -> Vec<Scene> {
    let mut scenes = Vec::new();
    let (w, h) = (rng.range(8.0, 40.0), rng.range(6.0, 30.0));
    let angle = [0.0, 0.25 * PI, -0.25 * PI, 0.5 * PI, 0.3, -0.5][(rng.unit() * 6.0) as usize] + rng.range(-0.05, 0.05);
    // Close enough together to have the shape of a scratch, most of the time.
    let gap = (rng.range(0.03, 0.16) * w.min(h)).max(0.4);
    let slop = rng.range(0.0, 0.5);
    let line = |c: &[(f32, f32)]| -> Vec<Vec2> { c.iter().map(|&(x, y)| vec2(x * w, y * h)).collect() };
    let mut add = |name, older: Vec<Vec<Vec2>>, stroke: Vec<Vec2>| scenes.push(Scene { name, older, around: Vec::new(), stroke });

    let rect = frame(w, h);
    add("shaded rectangle", vec![rect.clone()], shading(&rect, angle, gap, slop, rng));
    let sides: Vec<Vec<Vec2>> = rect.windows(2).map(<[Vec2]>::to_vec).collect();
    add("shaded rectangle of four lines", sides.clone(), shading(&rect, angle, gap, slop, rng));
    add("shaded rectangle, over the edge", vec![rect.clone()], shading(&rect, angle, gap, 1.0, rng));
    let circle = ring(w, 0.9 * w);
    add("shaded circle", vec![circle.clone()], shading(&circle, angle, gap, slop, rng));
    let triangle = line(&[(-0.5, 0.5), (0.5, 0.5), (rng.range(-0.4, 0.4), -0.5), (-0.5, 0.5)]);
    add("shaded triangle", vec![triangle.clone()], shading(&triangle, angle, gap, slop, rng));
    add(
        "shaded triangle with its height",
        vec![triangle.clone(), vec![triangle[2], vec2(triangle[2].x, 0.5 * h)]],
        shading(&triangle, angle, gap, slop, rng),
    );
    add("shaded rectangle with a diagonal", vec![rect.clone(), line(&[(-0.5, -0.5), (0.5, 0.5)])], shading(&rect, angle, gap, slop, rng));
    add(
        "shaded rectangle with both diagonals",
        vec![rect.clone(), line(&[(-0.5, -0.5), (0.5, 0.5)]), line(&[(-0.5, 0.5), (0.5, -0.5)])],
        shading(&rect, angle, gap, slop, rng),
    );
    let cross = [line(&[(-0.6, 0.0), (0.6, 0.0)]), line(&[(0.0, -0.6), (0.0, 0.6)])];
    add(
        "shaded rectangle with centre lines",
        vec![rect.clone(), cross[0].clone(), cross[1].clone()],
        shading(&rect, angle, gap, slop, rng),
    );
    add(
        "shaded circle with centre lines",
        vec![circle.clone(), cross[0].clone(), cross[1].clone()],
        shading(&circle, angle, gap, slop, rng),
    );
    let hole = ring(0.35 * w, 0.35 * w);
    add("shaded ring", vec![circle.clone(), hole.clone()], shading(&circle, angle, gap, slop, rng));
    add("shaded ring with its axes", [vec![circle.clone(), hole], cross.to_vec()].concat(), shading(&circle, angle, gap, slop, rng));
    let sign = write(["a", "2", "x", "o"][(rng.unit() * 4.0) as usize], vec2(-1.5, 1.5), 3.0, rng);
    add("shaded rectangle with a letter", [vec![rect.clone()], sign].concat(), shading(&rect, angle, gap, slop, rng));

    // Contours made of many short strokes, and details inside.
    let r = rng.range(5.0, 18.0);
    let corner = |i: usize, r: f32| vec2(r, 0.0).rotated((i as f32 + 0.5) * TAU / 6.0);
    let hexagon: Vec<Vec2> = (0..=6).map(|i| corner(i, r)).collect();
    let mut cube: Vec<Vec<Vec2>> = hexagon.windows(2).map(<[Vec2]>::to_vec).collect();
    add("shaded hexagon of six lines", cube.clone(), shading(&hexagon, angle, gap, slop, rng));
    cube.extend([0, 2, 4].map(|i| vec![Vec2::ZERO, corner(i, r)]));
    add("shaded cube", cube, shading(&hexagon, angle, gap, slop, rng));
    let puff = |i: usize| -> Vec<Vec2> {
        (0..=12)
            .map(|k| corner(i, 0.7 * r) + vec2(0.52 * r, 0.0).rotated((i as f32 + 0.5) * TAU / 6.0 + (k as f32 / 6.0 - 1.0) * 1.25))
            .collect()
    };
    let cloud: Vec<Vec<Vec2>> = (0..6).map(puff).collect();
    let mut outline = cloud.concat();
    outline.push(outline[0]);
    add("shaded cloud of six arcs", cloud, shading(&outline, angle, gap, slop, rng));
    let side = |up: f32| -> Vec<Vec2> {
        (0..=24).map(|k| k as f32 / 24.0).map(|t| vec2(r * (2.0 * t - 1.0) * 1.4, up * 0.7 * r * (PI * t).sin())).collect()
    };
    let mut leaf = side(1.0);
    leaf.extend(side(-1.0).into_iter().rev());
    let mut veins = vec![leaf.clone(), vec![vec2(-1.4 * r, 0.0), vec2(1.4 * r, 0.0)]];
    veins.extend(
        (0..5).flat_map(|i| {
            [1.0, -1.0].map(|up| vec![vec2((0.4 * i as f32 - 1.0) * r, 0.0), vec2((0.4 * i as f32 - 0.7) * r, up * 0.3 * r)])
        }),
    );
    add("shaded leaf with veins", veins.clone(), shading(&leaf, angle, gap, slop, rng));
    let upper = side(-1.0);
    add("shaded half of a leaf with veins", veins, shading(&upper, angle, gap, slop, rng));
    // From the contour to somewhere inside, where the hand turns as it likes.
    let strip = frame(0.45 * w, h);
    let details = [vec![rect.clone(), circle.iter().map(|p| *p * 0.4).collect()], cross.to_vec()].concat();
    add("shading from the edge of a rectangle over details", details, moved(&shading(&strip, 0.0, gap, slop, rng), vec2(-0.275 * w, 0.0)));

    // Cross hatching: the first layer in one stroke, in pieces, line by line.
    let first = shading(&rect, angle, gap, 0.5, rng);
    let across = angle + rng.range(0.8, 1.6);
    add("cross hatching", vec![first.clone()], shading(&rect, across, gap, 0.5, rng));
    add("cross hatching in a contour", vec![rect.clone(), first], shading(&rect, across, gap, 0.5, rng));
    let wide = shading(&rect, angle, w.min(h) / rng.range(5.0, 8.0), 0.5, rng);
    add("cross hatching over a wide one", vec![wide], shading(&rect, across, gap, 0.5, rng));
    let lines = |step: f32, rng: &mut Rng| -> Vec<Vec<Vec2>> {
        let corners = shading(&rect, angle, 0.5 * step, 0.3, rng);
        let ends = corner_points(&corners, angle);
        ends.chunks_exact(2).map(<[Vec2]>::to_vec).collect()
    };
    let single = lines(gap.max(1.0), rng);
    add("cross hatching over single lines", single, shading(&rect, across, gap, 0.5, rng));
    add(
        "second layer in the same direction",
        vec![shading(&rect, angle, gap, 0.5, rng)],
        shading(&rect, angle + rng.range(-0.15, 0.15), gap, 0.5, rng),
    );

    // Signs that are filled in one go.
    let dot = ring(rng.range(4.5, 9.0), rng.range(4.5, 9.0));
    add("filled bullet", vec![dot.clone()], shading(&dot, angle, 0.6, 0.3, rng));
    let check = frame(rng.range(4.5, 7.0), rng.range(4.5, 7.0));
    add("filled check box", vec![check.clone()], shading(&check, angle, 0.6, 0.4, rng));
    let tick = vec![vec2(-1.2, 0.0), vec2(-0.3, 1.0), vec2(1.6, -1.6)];
    add("filled check box with a tick", vec![check.clone(), tick], shading(&check, angle, 0.6, 0.4, rng));

    // Graphs: areas under curves, axes and tables.
    let top: Vec<Vec2> = (0..=40).map(|i| i as f32 / 40.0).map(|t| vec2((t - 0.5) * w, -h * (0.55 + 0.25 * (5.0 * t).sin()))).collect();
    let mut region = top.clone();
    region.extend([vec2(0.5 * w, 0.0), vec2(-0.5 * w, 0.0), top[0]]);
    let axes = vec![vec![vec2(-w, 0.0), vec2(w, 0.0)], vec![vec2(-0.2 * w, 1.5 * h), vec2(-0.2 * w, -1.5 * h)]];
    let mut graph = axes.clone();
    graph.push(top);
    add("area under a curve", graph, shading(&region, angle, gap, slop, rng));
    add("hatching over axes", axes, shading(&rect, angle, gap, 1.0, rng));
    let ruled = |rng: &mut Rng| -> Vec<Vec<Vec2>> {
        (0..6).map(|i| (i as f32 - 2.5) * 0.2 * h + rng.range(-0.1, 0.1)).map(|y| vec![vec2(-w, y), vec2(w, y)]).collect()
    };
    add("hatching over ruled lines", ruled(rng), shading(&rect, 0.5 * PI + rng.range(-0.4, 0.4), gap, 0.6, rng));
    add(
        "hatching beside a word",
        {
            let mut o = vec![rect.clone()];
            o.extend(write("heiter", vec2(0.55 * w, 0.0), 3.0, rng));
            o
        },
        shading(&rect, angle, gap, slop, rng),
    );

    // Waves and springs along an axis, which has ticks and small numbers.
    let (size, step) = (rng.range(1.4, 2.4), rng.range(4.0, 8.0));
    let mut axis = vec![vec![vec2(-5.0, 0.0), vec2(65.0, 0.0)]];
    for i in 0..8 {
        let x = i as f32 * step;
        axis.push(vec![vec2(x, -1.0), vec2(x, 1.0)]);
        axis.extend(write(["2", "3", "5", "7"][i % 4], vec2(x - 0.4 * size, 1.4 + 1.7 * size), size, rng));
    }
    let (amplitude, turns) = (rng.range(3.0, 8.0), rng.range(3.0, 8.0));
    let half = 2.0 * amplitude * rng.range(0.12, 0.3);
    let wave = dense(|t| vec2(half * t / PI, amplitude * t.sin()), turns * TAU);
    add("wave over an axis with numbers", axis.clone(), wave);
    let corners: Vec<Vec2> =
        (0..=(2.0 * turns) as usize).map(|i| vec2(i as f32 * half, if i % 2 == 0 { -amplitude } else { amplitude })).collect();
    add("spring over an axis with numbers", axis, rounded(&corners, 0.2));

    let hurry = rng.range(0.0, 1.0);
    scenes.push(labelled_frame(rng, hurry));
    scenes.extend(shaded_fields(rng, 1.5 * hurry).into_iter().map(Scene::into_drawing));
    let mut add = |name, older: Vec<Vec<Vec2>>, stroke: Vec<Vec2>| scenes.push(Scene { name, older, around: Vec::new(), stroke });

    // Strokes that are drawn over again and again to make them bolder.
    let bar =
        |w: f32, h: f32, runs: usize, rng: &mut Rng| Scribble { w, h, runs, round: 0.1, ragged: 0.02, arc: 0.0, back: false }.path(rng);
    let mut underlined = write("heiter", vec2(-9.0, -1.0), 3.0, rng);
    add("bold underline", underlined.clone(), bar(20.0, 0.6, 6, rng));
    underlined.push(vec![vec2(-10.0, 0.0), vec2(10.0, 0.0)]);
    add("bolder underline", underlined, bar(20.0, 0.8, 7, rng));
    add("bold strike-through", write("heiter", vec2(-9.0, 1.2), 3.0, rng), bar(21.0, 0.5, 6, rng));
    add("bold letter", vec![vec![vec2(0.0, -4.0), vec2(0.0, 4.0)]], turned(&bar(8.0, 0.8, 7, rng), 0.5 * PI + rng.range(-0.05, 0.05)));
    add("bold plus sign", vec![vec![vec2(0.0, -3.0), vec2(0.0, 3.0)], vec![vec2(-3.0, 0.0), vec2(3.0, 0.0)]], bar(6.0, 0.6, 6, rng));
    add("bold equals sign", write("=", Vec2::ZERO, 6.0, rng), moved(&bar(6.0, 0.6, 6, rng), vec2(2.7, -4.5)));
    scenes
}
