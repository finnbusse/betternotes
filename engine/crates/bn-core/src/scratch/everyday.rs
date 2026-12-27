//! More strokes that have to stay ink, from maths, physics, music and languages: areas between
//! curves, sets, signs that are made bolder, springs, resistors, wavy lines, tremolos and ditto
//! marks. All of them are drawn beside or right over older writing. Lengths are in mm on the glass.

use std::f32::consts::{PI, TAU};

use super::corpus::{bounds, frame, moved, ring, rounded, shading, turned, write, Scene, Scribble, WORDS};
use crate::geom::{vec2, Vec2};
use crate::testutil::Rng;

fn pick<'a>(words: &[&'a str], rng: &mut Rng) -> &'a str {
    words[(rng.unit() * words.len() as f32) as usize % words.len()]
}

fn line(c: &[(f32, f32)]) -> Vec<Vec2> {
    c.iter().map(|&(x, y)| vec2(x, y)).collect()
}

fn shifted(strokes: Vec<Vec<Vec2>>, by: Vec2) -> Vec<Vec<Vec2>> {
    strokes.into_iter().map(|stroke| stroke.into_iter().map(|p| p + by).collect()).collect()
}

/// A word with its middle at `at`.
fn word_at(text: &str, at: Vec2, size: f32, rng: &mut Rng) -> Vec<Vec<Vec2>> {
    let word = write(text, Vec2::ZERO, size, rng);
    let by = at - bounds(&word).center();
    shifted(word, by)
}

/// Goes along `path` and back, `passes` times in all, never quite the same way.
fn again_and_again(path: &[Vec2], passes: usize, off: f32, rng: &mut Rng) -> Vec<Vec2> {
    let mut way = Vec::new();
    for pass in 0..passes {
        let by = vec2(rng.range(-off, off), rng.range(-off, off));
        let mut again: Vec<Vec2> = path.iter().map(|p| *p + by).collect();
        if pass % 2 == 1 {
            again.reverse();
        }
        way.extend(again);
    }
    rounded(&way, 0.15)
}

/// A zigzag along the x axis from `from` to `to`, `turns` times to either side by `reach`.
fn zigzag(from: f32, to: f32, turns: usize, reach: f32) -> Vec<Vec2> {
    (0..=2 * turns).map(|i| vec2(from + (to - from) * i as f32 / (2 * turns) as f32, if i % 2 == 0 { -reach } else { reach })).collect()
}

/// Two axes that cross, with their ticks.
fn axes(w: f32, h: f32) -> Vec<Vec<Vec2>> {
    let mut lines = vec![line(&[(-0.1 * w, 0.0), (w, 0.0)]), line(&[(0.0, 0.1 * h), (0.0, -h)])];
    lines.extend((1..6).map(|i| 0.18 * w * i as f32).map(|x| line(&[(x, -0.8), (x, 0.8)])));
    lines
}

/// What a pupil draws over or beside older ink without wanting any of it to go.
pub fn strokes(rng: &mut Rng) -> Vec<Scene> {
    let mut scenes = Vec::new();
    let mut add = |name, older: Vec<Vec<Vec2>>, stroke: Vec<Vec2>| scenes.push(Scene { name, older, around: Vec::new(), stroke });
    let angle = rng.range(-1.6, 1.6);
    let gap = rng.range(0.6, 2.2);
    let size = rng.range(2.2, 4.0);

    // The area between a parabola and a line, and between two waves.
    let (w, h) = (rng.range(24.0, 60.0), rng.range(14.0, 40.0));
    let low = |t: f32| vec2(0.1 * w + 0.8 * w * t, -h * (0.15 + 0.75 * (2.0 * t - 1.0).powi(2)));
    let high = |t: f32| vec2(0.1 * w + 0.8 * w * t, -0.9 * h);
    let along =
        |f: &dyn Fn(f32) -> Vec2, from: f32, to: f32| -> Vec<Vec2> { (0..=40).map(|i| f(from + (to - from) * i as f32 / 40.0)).collect() };
    let area = [along(&low, 0.0, 1.0), along(&high, 1.0, 0.0)].concat();
    let label = word_at(pick(&["A", "a=5", "3x", "25"], rng), vec2(0.5 * w, -0.6 * h), size, rng);
    let curves = [axes(w, h), vec![along(&low, -0.05, 1.05), along(&high, -0.1, 1.1)]].concat();
    add("area between two curves", curves.clone(), shading(&area, angle, gap, rng.range(0.0, 0.8), rng));
    add("area between two curves with a label", [curves, label].concat(), shading(&area, angle, gap, rng.range(0.0, 0.8), rng));
    let wave = |shift: f32| move |t: f32| vec2(w * t, -h * (0.5 + 0.35 * (PI * t * 2.0 + shift).sin()));
    let (first, second) = (wave(0.0), wave(PI));
    let half = [along(&first, 0.0, 0.5), along(&second, 0.5, 0.0)].concat();
    let waves = [axes(w, h), vec![along(&first, 0.0, 1.0), along(&second, 0.0, 1.0)]].concat();
    add("area between two waves", waves, shading(&half, angle, gap, rng.range(0.0, 0.6), rng));

    // Sets with their names and what is in them. The whole set, and the part that is in no other.
    let r = rng.range(9.0, 24.0);
    let centres = [vec2(-0.6 * r, 0.0), vec2(0.6 * r, 0.0)];
    let circles: Vec<Vec<Vec2>> = centres.iter().map(|c| ring(2.0 * r, 2.0 * r).into_iter().map(|p| p + *c).collect()).collect();
    let mut sets = circles.clone();
    sets.extend(word_at("a", centres[0] + vec2(-0.4 * r, 0.0), size, rng));
    sets.extend(word_at("35", Vec2::ZERO, size, rng));
    sets.extend(word_at("n", centres[1] + vec2(0.4 * r, 0.0), size, rng));
    add("shaded set", sets.clone(), shading(&circles[0], angle, gap, rng.range(0.0, 0.6), rng));
    let outer = (0..=40).map(|i| 0.927 + (TAU - 1.854) * i as f32 / 40.0).map(|a| centres[0] + vec2(r, 0.0).rotated(a));
    let inner = (0..=40).map(|i| 4.069 - 1.854 * i as f32 / 40.0).map(|a| centres[1] + vec2(r, 0.0).rotated(a));
    let moon: Vec<Vec2> = outer.chain(inner).collect();
    add("shaded set without the other", sets, shading(&moon, angle, gap, rng.range(0.0, 0.6), rng));

    // Bars side by side, with a number in each and the names below.
    let (bar, high) = (rng.range(6.0, 14.0), rng.range(10.0, 40.0));
    let mut bars = vec![line(&[(-4.0, 0.0), (4.0 * bar, 0.0)])];
    for (i, share) in [0.7, 1.0, 0.5].into_iter().enumerate() {
        let (l, r, t) = (bar * i as f32, bar * (i + 1) as f32, -share * high);
        bars.push(line(&[(l, 0.0), (l, t), (r, t), (r, 0.0)]));
        bars.extend(word_at(["a", "e", "o"][i], vec2(l + 0.5 * bar, 3.5), 2.4, rng));
        bars.extend(word_at(["7", "8", "5"][i], vec2(l + 0.5 * bar, 0.5 * t), 2.4, rng));
    }
    let field = line(&[(bar, 0.0), (bar, -high), (2.0 * bar, -high), (2.0 * bar, 0.0)]);
    add("shaded bar among others", bars, shading(&field, angle, gap, rng.range(0.0, 0.5), rng));

    // The same line again and again: a minus, a fraction bar, a line between words, one stroke of a
    // letter, a whole letter.
    let passes = 5 + (rng.unit() * 5.0) as usize;
    let off = rng.range(0.05, 0.5);
    let minus = line(&[(0.0, 0.0), (rng.range(3.0, 9.0), rng.range(-0.3, 0.3))]);
    let term =
        [word_at("3x", vec2(-6.0, 0.0), size, rng), word_at("25", vec2(minus[1].x + 5.0, 0.0), size, rng), vec![minus.clone()]].concat();
    add("bolder minus", term, again_and_again(&minus, passes, off, rng));
    let w = rng.range(8.0, 34.0);
    let bar = line(&[(-0.5 * w, 0.0), (0.5 * w, 0.0)]);
    let above = word_at(pick(&["2x+3", "x", "35", "a"], rng), vec2(0.0, -size - rng.range(0.2, 1.5)), size, rng);
    let below = word_at(pick(&["5x", "3", "x+2", "8"], rng), vec2(0.0, size + rng.range(0.2, 1.5)), size, rng);
    add("bolder fraction bar", [above, below, vec![bar.clone()]].concat(), again_and_again(&bar, passes, off, rng));
    let divider = turned(&line(&[(-20.0, 0.0), (20.0, 0.0)]), rng.range(-1.6, 1.6));
    let beside = [word_at("heiter", vec2(0.0, -9.0), size, rng), word_at("rest", vec2(0.0, 9.0), size, rng)].concat();
    add("bolder line between words", [beside, vec![divider.clone()]].concat(), again_and_again(&divider, passes, off, rng));
    let word = write(pick(&WORDS, rng), Vec2::ZERO, rng.range(3.0, 9.0), rng);
    let letter = word[(rng.unit() * word.len() as f32) as usize % word.len()].clone();
    add("letter gone over again", word.clone(), again_and_again(&letter, passes, 0.5 * off, rng));
    let tall = write("h", Vec2::ZERO, rng.range(3.0, 7.0), rng);
    let stem = [tall[0][0], vec2(tall[0][0].x - 0.1, 0.0)];
    add(
        "stem of a letter gone over again",
        [tall, write("eiter", vec2(8.0, 0.0), 4.0, rng)].concat(),
        again_and_again(&stem, passes, off, rng),
    );

    // Dots and heads of arrows that are filled.
    let d = rng.range(1.0, 5.0);
    let dot = ring(d, d);
    let point = [word_at("x", vec2(4.0, -3.0), size, rng), vec![dot.clone(), line(&[(-20.0, 0.0), (20.0, 0.0)])]].concat();
    add("filled dot on a line", point, shading(&dot, angle, rng.range(0.25, 0.6), 0.2, rng));
    let (long, wide) = (rng.range(3.0, 9.0), rng.range(2.0, 6.0));
    let head = turned(&line(&[(0.0, -0.5 * wide), (long, 0.0), (0.0, 0.5 * wide), (0.0, -0.5 * wide)]), 0.0);
    let arrow = vec![line(&[(-25.0, 0.0), (long, 0.0)]), head.clone()];
    add("filled head of an arrow", arrow.clone(), shading(&head, angle, rng.range(0.3, 0.7), 0.3, rng));
    let open = vec![arrow[0].clone(), line(&[(0.0, -0.5 * wide), (long, 0.0), (0.0, 0.5 * wide)])];
    add("filled open head of an arrow", open, shading(&head, 0.5 * PI, rng.range(0.3, 0.7), 0.4, rng));

    // Resistors and springs in a circuit, on an axis, between a wall and a weight.
    let (turns, reach) = (3 + (rng.unit() * 8.0) as usize, rng.range(2.0, 9.0));
    let long = 2.0 * reach * turns as f32 * rng.range(0.2, 1.0);
    let body = zigzag(8.0, 8.0 + long, turns, reach);
    let with_ends = [line(&[(2.0, 0.0), (8.0, 0.0)]), body.clone(), line(&[(8.0 + long, 0.0), (14.0 + long, 0.0)])].concat();
    let name = word_at("r", vec2(8.0 + 0.5 * long, -reach - 3.0), size, rng);
    let lean = [0.0, 0.5 * PI][(rng.unit() * 2.0) as usize];
    let place =
        |strokes: Vec<Vec<Vec2>>| -> Vec<Vec<Vec2>> { strokes.into_iter().map(|s| s.iter().map(|p| p.rotated(lean)).collect()).collect() };
    let mut wire = axes(20.0 + long, 25.0);
    wire.extend(name);
    for i in 1..5 {
        wire.extend(word_at(["2", "3", "5", "7"][i - 1], vec2(0.18 * (20.0 + long) * i as f32, 3.0), 2.0, rng));
    }
    let on_axis = place(vec![rounded(&with_ends, 0.1), rounded(&body, 0.2)]);
    add("resistor on an axis with numbers", place(wire.clone()), on_axis[0].clone());
    add("spring on an axis with numbers", place(wire), on_axis[1].clone());
    let hung = [frame(10.0, 8.0), line(&[(-9.0, -12.0 - long), (9.0, -12.0 - long)])].to_vec();
    let coil: Vec<Vec2> = body.iter().map(|p| vec2(p.y, p.x - 14.0 - long)).collect();
    add("spring with a weight", [hung, word_at("25", Vec2::ZERO, size, rng)].concat(), rounded(&coil, 0.2));

    // Below a word: a wavy line, a flat zigzag, the ground with its hatching.
    let word = write(pick(&WORDS, rng), Vec2::ZERO, size, rng);
    let ink = bounds(&word);
    let (swing, every) = (rng.range(0.3, 1.4), rng.range(1.2, 5.0));
    let y = ink.b + rng.range(-0.6, 1.5);
    let n = (ink.width() * 6.0) as usize;
    let wave: Vec<Vec2> = (0..=n).map(|i| ink.l + i as f32 / 6.0).map(|x| vec2(x, y + swing * (TAU * x / every).sin())).collect();
    add("wavy line below a word", word.clone(), wave);
    let teeth = (ink.width() / every).max(3.0) as usize;
    add("flat zigzag below a word", word.clone(), rounded(&moved(&zigzag(ink.l, ink.r, 2 * teeth, swing), vec2(ink.center().x, y)), 0.1));
    let ground = [word, vec![line(&[(ink.l - 5.0, ink.b + 1.0), (ink.r + 5.0, ink.b + 1.0)])]].concat();
    let (deep, close) = (rng.range(2.0, 5.0), rng.range(0.8, 2.5));
    let hatch: Vec<Vec2> = (0..=((ink.width() + 8.0) / close) as usize)
        .map(|i| {
            vec2(
                ink.l - 4.0 + close * i as f32 - if i % 2 == 1 { 0.6 * deep } else { 0.0 },
                ink.b + 1.2 + if i % 2 == 1 { deep } else { 0.0 },
            )
        })
        .collect();
    add("hatched ground below a word", ground, rounded(&hatch, 0.1));

    // Music: a stem with its head on five lines, and the tremolo across it. Ditto marks below a word.
    let staff: Vec<Vec<Vec2>> = (0..5).map(|i| line(&[(-40.0, 2.0 * i as f32), (40.0, 2.0 * i as f32)])).collect();
    let note = vec![ring(2.6, 1.9).into_iter().map(|p| p + vec2(-1.2, 7.0)).collect(), line(&[(0.0, 7.0), (0.0, -1.0)])];
    let slashes = 3 + 2 * (rng.unit() * 2.0) as usize;
    let (w, h) = (rng.range(2.5, 7.0), rng.range(1.5, 5.0));
    let tremolo = Scribble { w, h, runs: slashes, round: 0.1, ragged: 0.04, arc: 0.0, back: false }.path(rng);
    let tremolo = moved(&turned(&tremolo, rng.range(-0.6, -0.2)), vec2(0.0, 2.5));
    add("tremolo on a stem", note.clone(), tremolo.clone());
    add("tremolo in a staff", [staff, note].concat(), tremolo);
    let word = word_at(pick(&WORDS, rng), vec2(0.0, -2.2 * size), size, rng);
    let high = rng.range(1.5, 5.0);
    let marks = 1 + (rng.unit() * 2.0) as usize;
    let ditto: Vec<Vec2> = (0..=2 * marks + 1)
        .map(|i| vec2(0.35 * high * i as f32 - if i % 2 == 1 { 0.3 * high } else { 0.0 }, if i % 2 == 1 { high } else { 0.0 }))
        .collect();
    let above = [word.clone(), word_at("nase", vec2(0.0, 0.3 * size), size, rng)].concat();
    add("ditto marks below a word", word, moved(&rounded(&ditto, 0.05), Vec2::ZERO));
    add("ditto marks over a word", above, moved(&rounded(&ditto, 0.05), vec2(0.0, 0.3 * size)));
    scenes
}

/// The drawings that come closest to a scratch over a word, always of the same size: a narrow parabola
/// that is shaded up and down around its label, a short resistor on an axis with numbers, the upper part of
/// a field, and the stem of a letter that is gone over again.
pub fn closest(rng: &mut Rng) -> Vec<Scene> {
    let scene = |name, older: Vec<Vec<Vec2>>, stroke: Vec<Vec2>| Scene { name, older, around: Vec::new(), stroke };
    let parabola: Vec<Vec2> = (-22..=22).map(|i| 0.4 * i as f32).map(|x| vec2(x, -0.42 * x * x)).collect();
    let up_and_down: Vec<Vec2> = (0..=14).map(|i| -7.0 + i as f32).map(|x| vec2(x, if x as i32 % 2 == 0 { -26.0 } else { -0.42 * x * x })).collect();
    let mut label = word_at("25", vec2(0.0, -16.0), 4.0, rng);
    label.extend([line(&[(-11.0, -26.0), (11.0, -26.0)]), parabola]);

    let mut wire = axes(28.4, 25.0);
    ["2", "3", "5", "7"].iter().enumerate().for_each(|(i, n)| wire.extend(word_at(n, vec2(5.11 * (i + 1) as f32, 3.0), 2.0, rng)));
    let body = [line(&[(2.0, 0.0), (8.0, 0.0)]), zigzag(8.0, 16.4, 3, 7.0), line(&[(16.4, 0.0), (22.4, 0.0)])].concat();

    let sides = [[(0.0, -9.0), (0.0, 25.0)], [(30.0, -9.0), (30.0, 25.0)], [(-9.0, 0.0), (39.0, 0.0)], [(-9.0, 16.0), (39.0, 16.0)]];
    let mut field: Vec<Vec<Vec2>> = sides.iter().map(|side| line(side)).collect();
    field.extend(word_at("nase", vec2(15.0, 3.4), 2.6, rng));
    let strip = [(0.6, 1.2), (29.4, 3.4), (0.6, 2.4), (29.4, 4.5), (0.6, 3.6), (29.4, 5.8)];

    let letter = write("h", Vec2::ZERO, 6.0, rng);
    let top = letter[0][0];
    let stem = again_and_again(&[top, vec2(top.x - 0.1, 0.0)], 9, 0.5, rng);
    vec![
        scene("narrow parabola with a label", label, up_and_down),
        scene("short resistor on an axis", wire, rounded(&body, 0.1)),
        scene("upper part of a field", field, line(&strip)),
        scene("stem of a letter", letter, stem),
    ]
}
