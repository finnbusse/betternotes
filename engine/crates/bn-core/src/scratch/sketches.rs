//! Sketches over older ink that are no scratches, from maths, chemistry, tables, maps, music and drawing:
//! shading that is open on one side, a second layer, large letters over small ones, and fields that are
//! only printed on a worksheet. In a few of them the ink looks like that below a scratch, so they have a
//! limit instead of never. Lengths are in mm on the glass.

use std::collections::BTreeMap;
use std::f32::consts::{PI, TAU};

use super::corpus::*;
use super::print::Picture;
use super::tests::{add, empty_page, mean_run, write_all};
use crate::geom::{dist_sq_point_segment, vec2, Rect, Vec2};
use crate::model::Brush;
use crate::testutil::Rng;

type Ink = Vec<Vec<Vec2>>;

/// Older ink with what is printed around it, and the stroke that is drawn there.
struct Sketch {
    name: &'static str,
    older: Ink,
    printed: Ink,
    stroke: Vec<Vec2>,
}

fn line(c: &[(f32, f32)]) -> Vec<Vec2> {
    c.iter().map(|&(x, y)| vec2(x, y)).collect()
}
fn at(text: &str, p: Vec2, size: f32, rng: &mut Rng) -> Ink {
    let w = write(text, Vec2::ZERO, size, rng);
    let by = p - bounds(&w).center();
    w.into_iter().map(|s| s.into_iter().map(|q| q + by).collect()).collect()
}
fn pick<'a>(v: &[&'a str], rng: &mut Rng) -> &'a str {
    v[(rng.unit() * v.len() as f32) as usize % v.len()]
}
fn one(v: &[f32], rng: &mut Rng) -> f32 {
    v[(rng.unit() * v.len() as f32) as usize % v.len()]
}
fn wobbly(w: f32, h: f32, deep: f32, rng: &mut Rng) -> Vec<Vec2> {
    let ph: Vec<f32> = (0..6).map(|_| rng.range(0.0, TAU)).collect();
    (0..=180)
        .map(|i| {
            let a = TAU * i as f32 / 180.0;
            let k = 1.0
                + deep
                    * ((3.0 * a + ph[0]).sin() * 0.5
                        + (5.0 * a + ph[1]).sin() * 0.35
                        + (11.0 * a + ph[2]).sin() * 0.2
                        + (19.0 * a + ph[3]).sin() * 0.1);
            vec2(0.5 * w * k * a.cos(), 0.5 * h * k * a.sin())
        })
        .collect()
}
/// Runs from the line `from` to the line `to` (functions of 0..1), `n` runs, ends off by `slop`.
fn between(from: &dyn Fn(f32) -> Vec2, to: &dyn Fn(f32) -> Vec2, n: usize, slop: f32, slop_to: f32, rng: &mut Rng) -> Vec<Vec2> {
    let c: Vec<Vec2> = (0..=n)
        .map(|i| {
            let t = i as f32 / n as f32;
            let (a, b) = (from(t), to(t));
            let d = (b - a).normalized();
            if i % 2 == 0 {
                a + d * rng.range(-slop, slop)
            } else {
                b + d * rng.range(-slop_to, slop_to)
            }
        })
        .collect();
    rounded(&c, 0.15)
}

/// A table of `columns` and `rows`, each `w` by `h`, that begins at the origin.
fn grid(columns: usize, rows: usize, w: f32, h: f32) -> Ink {
    let (r, b) = (w * columns as f32, h * rows as f32);
    let across = (0..=rows).map(|i| h * i as f32).map(|y| line(&[(0.0, y), (r, y)]));
    across.chain((0..=columns).map(|i| w * i as f32).map(|x| line(&[(x, 0.0), (x, b)]))).collect()
}

fn shifted(strokes: Ink, by: Vec2) -> Ink {
    strokes.into_iter().map(|stroke| stroke.into_iter().map(|p| p + by).collect()).collect()
}

fn middle(poly: &[Vec2]) -> Vec2 {
    Rect::from_points(poly.iter().copied()).center()
}

/// What a pupil draws over older ink without wanting any of it to go.
fn sketches(rng: &mut Rng) -> Vec<Sketch> {
    let mut out: Vec<Sketch> = Vec::new();
    let mut put = |name, older: Ink, stroke: Vec<Vec2>| out.push(Sketch { name, older, printed: Vec::new(), stroke });
    let size = rng.range(2.2, 4.0);

    // ---- maths
    // half plane below a line, nothing where the shading ends, numbers on the axis in it
    let (w, h) = (rng.range(35.0, 70.0), rng.range(20.0, 40.0));
    let m = rng.range(-0.4, 0.4);
    let border = line(&[(-0.5 * w, -m * -0.5 * w), (0.5 * w, -m * 0.5 * w)]);
    let deep = rng.range(7.0, 16.0);
    let n = (0.8 * w / rng.range(0.9, 2.2)) as usize;
    let edge = move |t: f32| vec2(w * 0.8 * (t - 0.5), -m * w * 0.8 * (t - 0.5));
    let name = at(pick(&["2x+3", "x=2", "5x+7"], rng), vec2(rng.range(-0.2, 0.2) * w, 0.5 * deep), size, rng);
    let mut half = vec![border.clone()];
    half.extend(name.clone());
    put("half plane with a term, open below", half.clone(), between(&edge, &|t| edge(t) + vec2(1.0, deep), n, 0.4, 1.0, rng));
    let mut with_axes = vec![border.clone(), line(&[(-0.5 * w, 0.45 * deep), (0.5 * w, 0.45 * deep)]), line(&[(0.0, -h), (0.0, h)])];
    for i in -3i32..=3 {
        let x = i as f32 * 0.12 * w;
        with_axes.push(line(&[(x, 0.45 * deep - 0.8), (x, 0.45 * deep + 0.8)]));
        with_axes.extend(at(["2", "3", "5", "7"][i.unsigned_abs() as usize], vec2(x, 0.45 * deep + 2.4), 1.8, rng));
    }
    put("half plane with axis and numbers, open below", with_axes, between(&edge, &|t| edge(t) + vec2(1.0, deep), n, 0.4, 1.0, rng));
    // interval on a number line
    let mut nl = vec![line(&[(-40.0, 0.0), (40.0, 0.0)])];
    for i in -4i32..=4 {
        nl.push(line(&[(8.0 * i as f32, -1.2), (8.0 * i as f32, 1.2)]));
        nl.extend(at(["0", "2", "3", "5", "7"][i.unsigned_abs() as usize], vec2(8.0 * i as f32, 3.6), 2.2, rng));
    }
    let r = rng.range(2.5, 5.0);
    let n = (24.0 / rng.range(0.7, 1.6)) as usize;
    put(
        "interval on a number line",
        nl.clone(),
        between(&|t| vec2(-8.0 + 24.0 * t, -r), &|t| vec2(-8.0 + 24.0 * t + 0.6, r), n, 0.5, 0.5, rng),
    );
    put(
        "interval below a number line, over the numbers",
        nl,
        between(&|t| vec2(-8.0 + 24.0 * t, 0.0), &|t| vec2(-8.0 + 24.0 * t + 0.6, 2.0 * r), n, 0.4, 0.8, rng),
    );
    // bar of a fraction in pieces with numbers, some of them shaded in one go
    let (pw, ph) = (rng.range(8.0, 14.0), rng.range(8.0, 16.0));
    let mut bar = vec![line(&[(0.0, 0.0), (6.0 * pw, 0.0), (6.0 * pw, ph), (0.0, ph), (0.0, 0.0)])];
    for i in 1..6 {
        bar.push(line(&[(pw * i as f32, 0.0), (pw * i as f32, ph)]));
    }
    for i in 0..6 {
        bar.extend(at(pick(&["2", "3", "5", "7"], rng), vec2(pw * (i as f32 + 0.5), 0.5 * ph), 2.4, rng));
    }
    let field = line(&[(0.0, 0.0), (3.0 * pw, 0.0), (3.0 * pw, ph), (0.0, ph)]);
    let ang = one(&[0.0, 0.5 * PI, 0.78, -0.6], rng);
    put("three pieces of a bar shaded at once", bar, shading(&field, ang, rng.range(0.8, 2.0), rng.range(0.0, 0.7), rng));
    // angle in a triangle with its letter
    let (lx, a2) = (rng.range(12.0, 25.0), rng.range(0.5, 1.1));
    let far = vec2(lx, 0.0).rotated(-a2);
    let tri = vec![line(&[(0.0, 0.0), (2.5 * lx, 0.0)]), vec![Vec2::ZERO, far * 2.5]];
    let mut angle = tri.clone();
    angle.push((0..=20).map(|i| vec2(lx, 0.0).rotated(-a2 * i as f32 / 20.0)).collect());
    angle.extend(at("a", vec2(0.6 * lx, 0.0).rotated(-0.5 * a2), rng.range(1.8, 2.8), rng));
    let sector: Vec<Vec2> = std::iter::once(Vec2::ZERO).chain((0..=20).map(|i| vec2(lx, 0.0).rotated(-a2 * i as f32 / 20.0))).collect();
    let ang = rng.range(-1.5, 1.5);
    put("angle with its letter shaded", angle, shading(&sector, ang, rng.range(0.7, 1.6), rng.range(0.0, 0.6), rng));
    // area under a drawn curve that ends in the open on both sides, with label
    let curve = |x: f32| -0.012 * (x - 15.0).powi(2) - 8.0 + 3.0 * (0.3 * x).sin();
    let mut area =
        vec![(0..=60).map(|i| -5.0 + 0.75 * i as f32).map(|x| vec2(x, curve(x))).collect::<Vec<_>>(), line(&[(-8.0, 0.0), (42.0, 0.0)])];
    area.extend(at("a=5", vec2(15.0, -4.5), size.min(3.0), rng));
    let n = (28.0 / rng.range(0.9, 2.0)) as usize;
    put(
        "area under a curve, up and down",
        area.clone(),
        between(&|t| vec2(2.0 + 28.0 * t, 0.0), &|t| vec2(2.6 + 28.0 * t, curve(2.6 + 28.0 * t)), n, 0.5, 0.7, rng),
    );
    put(
        "area under a curve, stops short",
        area,
        between(&|t| vec2(2.0 + 28.0 * t, -1.5), &|t| vec2(2.6 + 28.0 * t, 0.75 * curve(2.6 + 28.0 * t)), n, 0.8, 0.9, rng),
    );

    // ---- chemistry
    // skeleton with a wedge that is filled, next to letters
    let wl = rng.range(8.0, 16.0);
    let ww = rng.range(1.6, 4.0);
    let wedge = line(&[(0.0, 0.0), (wl, -0.5 * ww), (wl, 0.5 * ww), (0.0, 0.0)]);
    let tilt = rng.range(-1.2, 1.2);
    let rot = |s: &Ink| -> Ink { s.iter().map(|q| q.iter().map(|p| p.rotated(tilt)).collect()).collect() };
    let mut mol = rot(&vec![wedge.clone(), line(&[(0.0, 0.0), (-9.0, 5.0)]), line(&[(0.0, 0.0), (-9.0, -5.0)])]);
    mol.extend(at("oh", vec2(wl + 3.0, 0.0).rotated(tilt), 2.4, rng));
    let fill_l: Vec<Vec2> =
        between(&|_| vec2(0.5, 0.0), &|t| vec2(wl, ww * (t - 0.5)), 9, 0.3, 0.6, rng).iter().map(|p| p.rotated(tilt)).collect();
    put("wedge of a bond filled along", mol.clone(), fill_l);
    let teeth = (wl / rng.range(0.4, 0.9)) as usize;
    let fill_c: Vec<Vec2> = between(&|t| vec2(wl * t, -0.5 * ww * t), &|t| vec2(wl * t, 0.5 * ww * t), teeth, 0.2, 0.2, rng)
        .iter()
        .map(|p| p.rotated(tilt))
        .collect();
    put("wedge of a bond filled across", mol.clone(), fill_c);
    // ring with substituents and inner bonds
    let rr = rng.range(7.0, 14.0);
    let hex: Vec<Vec2> = (0..=6).map(|i| vec2(rr, 0.0).rotated(PI / 3.0 * i as f32 + 0.52)).collect();
    let mut benzene = vec![hex.clone()];
    for i in 0..3 {
        let (p, q) = (hex[2 * i] * 0.8, hex[2 * i + 1] * 0.8);
        benzene.push(vec![p.lerp(q, 0.1), p.lerp(q, 0.9)]);
    }
    benzene.extend(at("oh", vec2(0.0, -rr - 4.0), 2.5, rng));
    let (a, g, s) = (rng.range(-1.5, 1.5), rng.range(0.7, 1.6), rng.range(0.0, 0.7));
    put("ring of a molecule shaded", benzene, shading(&hex, a, g, s, rng));
    // liquid in a glass, open above
    let (gw, gh) = (rng.range(16.0, 34.0), rng.range(18.0, 34.0));
    let mut glass = vec![line(&[(0.0, 0.0), (0.0, gh), (gw, gh), (gw, 0.0)])];
    glass.push((0..=30).map(|i| gw * i as f32 / 30.0).map(|x| vec2(x, 0.4 * gh + 0.4 * (x * 0.9).sin())).collect());
    glass.extend(at(pick(&["nase", "h2o", "nh3"], rng), vec2(0.5 * gw, 0.7 * gh), size.min(3.2), rng));
    let liquid = line(&[(0.0, 0.4 * gh), (gw, 0.4 * gh), (gw, gh), (0.0, gh)]);
    let ang = one(&[0.0, 0.0, 0.1, 0.7], rng);
    put("liquid in a glass", glass, shading(&liquid, ang, rng.range(0.9, 2.2), rng.range(0.2, 1.2), rng));
    // cloud of electrons around a letter, no outline: a soft shade
    let ew = rng.range(9.0, 18.0);
    let cloud = Scribble {
        w: ew,
        h: ew * rng.range(0.6, 1.0),
        runs: 9 + (rng.unit() * 6.0) as usize,
        round: 0.6,
        ragged: 0.06,
        arc: 0.0,
        back: false,
    }
    .path(rng);
    put("shade without outline around a letter", at("n", Vec2::ZERO, size, rng), turned(&cloud, rng.range(-0.8, 0.8)));

    // ---- tables
    let (cw, ch) = (rng.range(14.0, 26.0), rng.range(7.0, 11.0));
    let mut table: Ink = (0..5).map(|i| line(&[(0.0, ch * i as f32), (4.0 * cw, ch * i as f32)])).collect();
    table.extend((1..4).map(|i| line(&[(cw * i as f32, -1.0), (cw * i as f32, 4.0 * ch + 1.0)])));
    for r in 0..4 {
        for c in 0..4 {
            table.extend(at(pick(&["25", "3x", "nase", "7", "rest"], rng), vec2(cw * (c as f32 + 0.5), ch * (r as f32 + 0.5)), 2.3, rng));
        }
    }
    let row = line(&[(0.6, 0.3), (4.0 * cw - 0.6, 0.3), (4.0 * cw - 0.6, ch - 0.3), (0.6, ch - 0.3)]);
    put("first row of a table, no line at its ends, along", table.clone(), shading(&row, 0.0, rng.range(0.9, 2.0), 1.0, rng));
    let n = (4.0 * cw / rng.range(1.2, 2.2)) as usize;
    put(
        "first row of a table, up and down",
        table.clone(),
        between(&|t| vec2(1.0 + (4.0 * cw - 2.0) * t, 0.0), &|t| vec2(1.6 + (4.0 * cw - 2.0) * t, ch), n, 0.6, 0.6, rng),
    );
    let col = line(&[(cw, 0.0), (2.0 * cw, 0.0), (2.0 * cw, 4.0 * ch), (cw, 4.0 * ch)]);
    put("column of a table", table.clone(), shading(&col, one(&[0.0, 0.3, -0.4], rng), rng.range(1.2, 2.4), rng.range(0.2, 1.2), rng));
    let c1 = line(&[(cw, ch), (2.0 * cw, ch), (2.0 * cw, 2.0 * ch), (cw, 2.0 * ch)]);
    put("cell of a table", table, shading(&c1, one(&[0.0, 0.3, -0.4, 0.78], rng), rng.range(0.7, 1.6), rng.range(0.2, 1.2), rng));

    // ---- maps
    let (mw, mh) = (rng.range(18.0, 50.0), rng.range(14.0, 40.0));
    let land = wobbly(mw, mh, rng.range(0.1, 0.35), rng);
    let mut map = vec![land.clone()];
    let c = middle(&land);
    map.extend(at(pick(&["wissen", "nase", "rest", "heiter"], rng), c, rng.range(1.8, 3.0), rng));
    map.push(ring(1.0, 1.0).into_iter().map(|p| p + c + vec2(-3.0, -3.5)).collect());
    map.push((0..40).map(|i| vec2(-0.7 * mw + 0.035 * mw * i as f32, 0.18 * mh + 1.5 * (0.5 * i as f32).sin())).collect());
    let (a, g) = (rng.range(-1.5, 1.5), rng.range(0.9, 2.4));
    for (name, slop) in
        [("country with its name, exact", 0.4), ("country with its name, in a hurry", 1.3), ("country with its name, sloppy", 2.2)]
    {
        put(name, map.clone(), shading(&land, a, g, slop, rng));
    }
    // sea along a coast
    let coast = |t: f32| vec2(50.0 * (t - 0.5), 2.0 * (9.0 * t).sin() + (23.0 * t).sin());
    let mut sea = vec![(0..=100).map(|i| coast(1.4 * (i as f32 / 100.0) - 0.2)).collect::<Vec<_>>()];
    let sd = rng.range(8.0, 15.0);
    sea.extend(at(pick(&["nase", "wissen"], rng), vec2(0.0, 0.55 * sd + 1.0), rng.range(2.0, 3.0), rng));
    let n = (50.0 / rng.range(1.0, 2.2)) as usize;
    put("sea along a coast, open outside", sea.clone(), between(&coast, &|t| coast(t) + vec2(0.8, sd), n, 0.6, 1.2, rng));

    // ---- music
    let gapl = rng.range(1.6, 2.2);
    let staff: Ink = (0..5).map(|i| line(&[(-40.0, gapl * i as f32), (40.0, gapl * i as f32)])).collect();
    let zoom = rng.range(1.0, 3.0);
    let mut score = staff.clone();
    for i in 0..4 {
        let x = 9.0 * i as f32 - 14.0;
        let y = gapl * rng.range(1.0, 3.5);
        score.push(ring(2.2, 1.7).into_iter().map(|p| p + vec2(x, y)).collect());
        score.push(line(&[(x + 1.1, y), (x + 1.1, -6.0)]));
    }
    let big = |s: &Ink| -> Ink { s.iter().map(|q| q.iter().map(|p| *p * zoom).collect()).collect() };
    let beam = Scribble {
        w: 27.0,
        h: rng.range(0.6, 1.8),
        runs: 6 + (rng.unit() * 5.0) as usize,
        round: 0.2,
        ragged: 0.01,
        arc: 0.0,
        back: false,
    }
    .path(rng);
    put("beam over four stems", big(&score), moved(&beam, vec2(-0.5 + 1.1, -6.0)).into_iter().map(|p| p * zoom).collect());
    let x = 9.0 * 1.0 - 14.0;
    let y = 0.5 * (bounds(&score[7..8].to_vec()).t + bounds(&score[7..8].to_vec()).b);
    let head = shading(&ring(2.2, 1.7), rng.range(-0.6, 0.3), rng.range(0.2, 0.4), 0.1, rng);
    put("head of a note filled", big(&score), head.into_iter().map(|p| (p + vec2(x, y)) * zoom).collect());

    // ---- lines below and through words
    let word = at(pick(&["heiter", "wissen", "nase"], rng), Vec2::ZERO, size, rng);
    let ink = bounds(&word);
    let mut low = word.clone();
    for i in 0..3 {
        let x = ink.l + ink.width() * (0.2 + 0.3 * i as f32);
        low.push(rounded(
            &line(&[
                (x, ink.b - size),
                (x, ink.b + 0.9 * size),
                (x - 0.5 * size, ink.b + 1.0 * size),
                (x - 0.6 * size, ink.b + 0.7 * size),
            ]),
            0.2,
        ));
    }
    let th = rng.range(0.4, 1.8);
    let under = Scribble {
        w: ink.width() + 2.0,
        h: th,
        runs: 5 + (rng.unit() * 6.0) as usize,
        round: 0.3,
        ragged: 0.02,
        arc: rng.range(-0.02, 0.02),
        back: false,
    }
    .path(rng);
    put("thick line below a word with long letters", low, moved(&under, vec2(ink.center().x, ink.b + rng.range(0.3, 0.8) * size)));
    // between two lines of writing
    let pitch = rng.range(1.9, 2.6) * size;
    let mut two = word.clone();
    two.extend(at("nase rest", vec2(0.0, pitch), size, rng));
    let under =
        Scribble { w: ink.width() + 2.0, h: th, runs: 5 + (rng.unit() * 6.0) as usize, round: 0.3, ragged: 0.02, arc: 0.0, back: false }
            .path(rng);
    put("thick line between two lines of writing", two, moved(&under, vec2(ink.center().x, ink.b + 0.25 * (pitch - size))));

    // ---- drawings
    // the same patch hatched before, in another direction
    let (hw, hh) = (rng.range(8.0, 30.0), rng.range(8.0, 24.0));
    let patch = frame(hw, hh);
    let first = shading(&patch, rng.range(-0.2, 0.2), rng.range(0.8, 2.0), 1.0, rng);
    for (name, turn) in [
        ("hatched again across", 0.5 * PI),
        ("hatched again at 60 degrees", PI / 3.0),
        ("hatched again at 40 degrees", 0.7),
        ("hatched again at 20 degrees", 0.35),
    ] {
        let second = shading(&patch, turn, rng.range(0.8, 2.0), 1.0, rng);
        put(name, vec![first.clone()], second);
    }
    let larger = frame(1.5 * hw, 1.5 * hh);
    let second = shading(&larger, rng.range(0.9, 1.9), rng.range(0.8, 2.0), 1.0, rng);
    put("hatched again across, larger", vec![first.clone()], second);
    let k = rng.range(0.5, 0.9);
    let smaller: Vec<Vec2> = shading(&frame(k * hw, k * hh), rng.range(0.9, 1.9), rng.range(0.6, 1.5), 1.0, rng)
        .into_iter()
        .map(|p| p + vec2(rng.range(-0.2, 0.2) * hw, rng.range(-0.2, 0.2) * hh))
        .collect();
    put("hatched again across, a part of it", vec![first], smaller);
    // hair: a head and earlier strands
    let hr = rng.range(9.0, 16.0);
    let mut head = vec![ring(2.0 * hr, 2.3 * hr)];
    head.push(line(&[(-0.4 * hr, -0.2 * hr), (-0.35 * hr, -0.15 * hr)]));
    head.push(line(&[(0.4 * hr, -0.2 * hr), (0.45 * hr, -0.15 * hr)]));
    for i in 0..9 {
        let a = -PI + PI * (i as f32 + 0.5) / 9.0;
        let p = vec2(hr * a.cos(), 1.15 * hr * a.sin());
        head.push(vec![p, p + vec2(rng.range(-1.0, 1.0), rng.range(-1.0, 1.0)) + p.normalized() * rng.range(3.0, 6.0)]);
    }
    let strands = between(
        &|t| vec2(hr * (1.6 * t - 0.8), -1.15 * hr * (1.0 - (1.6 * t - 0.8f32).powi(2)).max(0.0).sqrt()),
        &|t| vec2(hr * (1.6 * t - 0.8), -1.15 * hr * (1.0 - (1.6 * t - 0.8f32).powi(2)).max(0.0).sqrt() - 6.0),
        (1.6 * hr / rng.range(0.6, 1.1)) as usize,
        0.8,
        1.2,
        rng,
    );
    put("hair over single strands", head, strands);
    // foliage over a trunk with branches
    let mut tree = vec![line(&[(-1.5, 0.0), (-1.2, -22.0)]), line(&[(1.5, 0.0), (1.2, -22.0)])];
    for i in 0..6 {
        let side = if i % 2 == 0 { 1.0 } else { -1.0 };
        let y = -14.0 - 2.2 * i as f32;
        tree.push(line(&[(side * 1.0, y), (side * rng.range(5.0, 9.0), y - rng.range(3.0, 7.0))]));
    }
    let crown = Scribble {
        w: rng.range(16.0, 24.0),
        h: rng.range(12.0, 18.0),
        runs: 9 + (rng.unit() * 5.0) as usize,
        round: 1.0,
        ragged: 0.08,
        arc: 0.05,
        back: false,
    }
    .path(rng);
    put("leaves over the branches of a tree", tree, turned(&moved(&crown, vec2(0.0, -21.0)), rng.range(-0.5, 0.5)));
    // grass over a ground line with flowers
    let mut ground = vec![line(&[(-40.0, 0.0), (40.0, 0.0)])];
    for i in 0..5 {
        let x = -24.0 + 12.0 * i as f32;
        ground.push(line(&[(x, 0.0), (x + 0.5, -7.0)]));
        ground.push(ring(3.0, 3.0).into_iter().map(|p| p + vec2(x + 0.5, -8.5)).collect());
    }
    let n = (50.0 / rng.range(0.6, 1.1)) as usize;
    put("grass between flowers", ground, between(&|t| vec2(-25.0 + 50.0 * t, 0.3), &|t| vec2(-24.8 + 50.0 * t, -5.0), n, 0.5, 1.2, rng));
    // hollow letters that are filled
    let (sw, lh) = (rng.range(2.5, 5.0), rng.range(10.0, 22.0));
    let hollow = |x: f32| {
        line(&[
            (x, 0.0),
            (x + sw, 0.0),
            (x + sw, 0.4 * lh),
            (x + 2.0 * sw, 0.4 * lh),
            (x + 2.0 * sw, 0.0),
            (x + 3.0 * sw, 0.0),
            (x + 3.0 * sw, lh),
            (x + 2.0 * sw, lh),
            (x + 2.0 * sw, 0.6 * lh),
            (x + sw, 0.6 * lh),
            (x + sw, lh),
            (x, lh),
            (x, 0.0),
        ])
    };
    let title = vec![hollow(-4.0 * sw), hollow(0.0), hollow(4.0 * sw)];
    let stem = line(&[(0.0, 0.0), (sw, 0.0), (sw, lh), (0.0, lh)]);
    put("hollow letter filled along", title.clone(), shading(&stem, 0.5 * PI, rng.range(0.4, 0.9), 0.4, rng));
    put("hollow letter filled across", title, shading(&stem, 0.1, rng.range(0.4, 0.9), 0.4, rng));
    // a heart with a name
    let heart: Vec<Vec2> = (0..=80)
        .map(|i| TAU * i as f32 / 80.0)
        .map(|a| vec2(16.0 * a.sin().powi(3), -(13.0 * a.cos() - 5.0 * (2.0 * a).cos() - 2.0 * (3.0 * a).cos() - (4.0 * a).cos())))
        .map(|p| p * rng.range(0.7, 0.7001))
        .collect();
    let mut love = vec![heart.clone()];
    love.extend(at("nina", vec2(0.0, -2.0), 2.4, rng));
    put("heart with a name", love, shading(&heart, rng.range(-1.0, 1.0), rng.range(0.7, 1.4), rng.range(0.2, 1.0), rng));

    // ---- writing, large and leaning, over older small writing
    let s = one(&[14.0, 20.0, 30.0, 45.0], rng);
    let lean = one(&[-0.9, -0.6, -0.3, 0.0, 0.5, 0.9], rng);
    let zz = |n: usize, pitch: f32, round: f32| -> Vec<Vec2> {
        rounded(
            &(0..=n)
                .map(|i| vec2(i as f32 * pitch - if i % 2 == 1 { -lean } else { 0.0 }, if i % 2 == 0 { 0.0 } else { -1.0 }) * s)
                .collect::<Vec<_>>(),
            round * s,
        )
    };
    let older = |p: &Vec<Vec2>, rng: &mut Rng| -> Ink {
        let b = Rect::from_points(p.iter().copied());
        let mut all = Vec::new();
        for i in 0..4 {
            all.extend(at("heiter wissen nase", vec2(b.center().x, b.t + b.height() * (0.15 + 0.23 * i as f32)), 2.6, rng));
        }
        all
    };
    for (name, p) in [
        ("large w", zz(4, 0.3, 0.05)),
        ("large ww", zz(8, 0.28, 0.05)),
        ("large www", zz(12, 0.26, 0.05)),
        ("large narrow www", zz(12, 0.2, 0.05)),
        ("large vvv", zz(6, 0.35, 0.02)),
        (
            if lean.abs() < 0.2 {
                "large very narrow mmm, upright"
            } else if lean.abs() < 0.55 {
                "large very narrow mmm, lean 17-27 deg"
            } else {
                "large very narrow mmm, lean 31-42 deg"
            },
            zz(11, 0.17, 0.05),
        ),
    ] {
        let o = older(&p, rng);
        put(name, o, p);
    }
    out
}

/// Fields of a worksheet that are shaded over what was written in them. Only that is ink.
fn on_a_worksheet(rng: &mut Rng) -> Vec<Sketch> {
    let mut out: Vec<Sketch> = Vec::new();
    let mut put = |name, printed: Ink, older: Ink, stroke: Vec<Vec2>| out.push(Sketch { name, older, printed, stroke });
    let label = |words: &'static [&'static str], c: Vec2, rng: &mut Rng| at(pick(words, rng), c, rng.range(1.9, 3.0), rng);

    let (w, h) = (rng.range(18.0, 50.0), rng.range(14.0, 40.0));
    let land = wobbly(w, h, rng.range(0.1, 0.35), rng);
    let next = land.iter().map(|p| *p + vec2(0.9 * w, 0.2 * h)).collect();
    let name = label(&["wissen", "nase", "rest", "heiter"], middle(&land), rng);
    let stroke = shading(&land, rng.range(-1.5, 1.5), rng.range(0.9, 2.4), 0.8, rng);
    put("country with its name", vec![land, next], name, stroke);

    let (w, h) = (rng.range(14.0, 26.0), rng.range(7.0, 11.0));
    let cell = line(&[(w, h), (2.0 * w, h), (2.0 * w, 2.0 * h), (w, 2.0 * h)]);
    for (name, slop) in [("cell of a table", 0.6), ("cell of a table, in a hurry", 1.2)] {
        let word = label(&["25", "3x", "nase", "7", "rest"], vec2(1.5 * w, 1.5 * h), rng);
        let stroke = shading(&cell, one(&[0.0, 0.3, -0.4, 0.78], rng), rng.range(0.7, 1.6), slop, rng);
        put(name, grid(4, 4, w, h), word, stroke);
    }

    let r = rng.range(9.0, 20.0);
    let set = ring(2.0 * r, 2.0 * r);
    let other = set.iter().map(|p| *p + vec2(1.3 * r, 0.0)).collect();
    let number = label(&["25", "3x", "a", "7", "35"], Vec2::ZERO, rng);
    let stroke = shading(&set, rng.range(-1.5, 1.5), rng.range(0.8, 2.0), 0.6, rng);
    put("set of a diagram", vec![set, other], number, stroke);

    let (w, h) = (rng.range(8.0, 14.0), rng.range(8.0, 16.0));
    let numbers = (0..3).flat_map(|i| label(&["2", "3", "5", "7"], vec2(w * (i as f32 + 0.5), 0.5 * h), rng)).collect();
    let three = line(&[(0.0, 0.0), (3.0 * w, 0.0), (3.0 * w, h), (0.0, h)]);
    put("pieces of a bar", grid(6, 1, w, h), numbers, shading(&three, one(&[0.0, 0.78, -0.6], rng), rng.range(0.8, 2.0), 0.6, rng));

    let z = rng.range(1.0, 2.2);
    let cross = vec![line(&[(-2.0 * z, -2.0 * z), (2.0 * z, 2.0 * z)]), line(&[(2.0 * z, -2.0 * z), (-2.0 * z, 2.0 * z)])];
    let check_box = frame(4.6 * z, 4.6 * z);
    let stroke = shading(&check_box, rng.range(-0.9, 0.9), rng.range(0.4, 0.9), 0.3, rng);
    put("box with a cross, to take it back", vec![check_box], cross, stroke);
    out
}

/// Words on a worksheet that are scratched out.
fn scratched_on_a_worksheet(rng: &mut Rng) -> Vec<Sketch> {
    let size = rng.range(2.2, 3.6);
    let word = at(pick(&["heiter", "wissen", "nase", "rest", "2x+3=5"], rng), Vec2::ZERO, size, rng);
    let ink = bounds(&word);
    let mut out = Vec::new();
    let mut put = |name, printed: Ink, past: f32, rng: &mut Rng| {
        let (h, runs) = (size * rng.range(0.7, 1.5), 6 + (rng.unit() * 6.0) as usize);
        let scribble = Scribble { w: ink.width() + past, h, runs, round: 0.3, ragged: 0.03, arc: rng.range(-0.03, 0.03), back: false };
        let stroke = moved(&turned(&scribble.path(rng), rng.range(-0.1, 0.1)), vec2(0.0, rng.range(-0.3, 0.3)));
        out.push(Sketch { name, older: word.clone(), printed, stroke });
    };
    for (name, pitch) in [("on printed lines", 9.0), ("on narrow printed lines", 6.5)] {
        let rules = (-3..=3).map(|i| ink.b + 0.3 + pitch * i as f32).map(|y| line(&[(-60.0, y), (70.0, y)])).collect();
        put(name, rules, rng.range(0.3, 3.5), rng);
    }
    for (name, pitch) in [("on squares of 5 mm", 5.0), ("on squares of 4 mm", 4.0)] {
        let by = vec2(rng.range(-32.0, -28.0), rng.range(-24.0, -20.0));
        put(name, shifted(grid(15, 12, pitch, pitch), by), rng.range(0.3, 3.5), rng);
    }
    let beside = 0.5 * ink.width() + rng.range(1.5, 4.0);
    let text = [(-1.0, -9.0), (0.0, -9.0), (1.0, -9.0), (-1.0, 0.0), (1.0, 0.0), (-0.6, 9.0), (0.6, 9.0)].iter().flat_map(|(side, y)| {
        let words = at("heiter nase", Vec2::ZERO, 2.0, rng);
        let by = vec2(side * (beside + 0.5 * bounds(&words).width()), *y);
        shifted(words, by)
    });
    let text = text.collect();
    put("between printed words", text, rng.range(0.3, 2.5), rng);
    let (w, h) = (ink.width() + rng.range(6.0, 20.0), size * rng.range(2.8, 4.5));
    put("in a cell of a table", shifted(grid(3, 3, w, h), vec2(-1.5 * w, -1.5 * h)), rng.range(0.3, 3.0), rng);
    let photo = (0..70).map(|_| (0..8).map(|_| vec2(rng.range(-35.0, 35.0), rng.range(-20.0, 20.0))).collect()).collect();
    put("on a picture", photo, rng.range(0.3, 3.5), rng);
    out
}

/// What the app would show the engine of `printed` (mm on the glass) on the area `of` the page.
struct Sheet {
    pixels: Vec<u32>,
    width: usize,
    origin: Vec2,
    scale: f32,
}

impl Sheet {
    /// Lines `0.25` mm wide in `ink`, 0 to 255, with `resolution` pixels for a mm.
    fn new(printed: &Ink, of: Rect, glass: f32, ink: f32, resolution: f32) -> Sheet {
        let scale = resolution * glass;
        let (width, height) = ((of.width() * scale).ceil() as usize, (of.height() * scale).ceil() as usize);
        let mut dark = vec![0.0f32; width * height];
        for (a, b) in printed.iter().flat_map(|way| way.windows(2)).map(|w| (w[0] * (1.0 / glass), w[1] * (1.0 / glass))) {
            let around = Rect::from_corners((a - vec2(of.l, of.t)) * scale, (b - vec2(of.l, of.t)) * scale).inflate(2.0);
            let within = |from: f32, to: f32, all: usize| (from.max(0.0) as usize).min(all)..(to.max(0.0) as usize).min(all);
            for y in within(around.t, around.b, height) {
                for x in within(around.l, around.r, width) {
                    let p = vec2(of.l, of.t) + vec2(x as f32 + 0.5, y as f32 + 0.5) * (1.0 / scale);
                    let away = dist_sq_point_segment(p, a, b).sqrt() * scale;
                    let half = 0.125 * resolution;
                    let covered = (away + 0.5).min(half) - (away - 0.5).max(-half);
                    dark[y * width + x] = dark[y * width + x].max(covered.clamp(0.0, 1.0));
                }
            }
        }
        let pixels = dark.iter().map(|d| (255.0 - d * (255.0 - ink)) as u32).map(|v| 0xFF00_0000 | v << 16 | v << 8 | v).collect();
        Sheet { pixels, width, origin: vec2(of.l, of.t), scale }
    }

    fn picture(&self) -> Picture<'_> {
        Picture { pixels: &self.pixels, width: self.width, origin: self.origin, scale: self.scale }
    }
}

/// How often each sketch was drawn, and how often it took ink away.
fn play(rounds: usize, seed: u64, sketches: impl Fn(&mut Rng) -> Vec<Sketch>) -> BTreeMap<&'static str, (usize, usize)> {
    let mut rng = Rng(seed);
    let rng = &mut rng;
    let mut table: BTreeMap<&'static str, (usize, usize)> = BTreeMap::new();
    for _ in 0..rounds {
        let glass = rng.range(0.12, 0.9);
        let (ink, resolution) = (one(&[0.0, 60.0, 110.0], rng), one(&[1.8, 2.4, 4.0], rng));
        for sketch in sketches(rng) {
            // A hand makes 90 to 500 mm/s and no more than 14 turns a second.
            let way: f32 = sketch.stroke.windows(2).map(|w| w[0].distance(w[1])).sum();
            let speed = rng.range(90.0, 500.0).min(rng.range(8.0, 14.0) * mean_run(&sketch.stroke)).max(way / 3.9);
            let hand = Hand { speed, rate: one(&[60.0, 120.0, 240.0], rng), jitter: one(&[0.0, 0.03, 0.08], rng) };
            let page = empty_page();
            write_all(&page, &sketch.older, hand, glass, rng);
            let id = add(&page, Brush::Ballpoint, &sketch.stroke, hand, glass, 0, rng);
            let (work, area) = page.scratch_near(id, glass);
            let sheet = (work > 0 && !sketch.printed.is_empty()).then(|| Sheet::new(&sketch.printed, area, glass, ink, resolution));
            let plan = page.scratch_plan(id, glass, sheet.as_ref().map(Sheet::picture).as_ref());
            let tally = table.entry(sketch.name).or_default();
            tally.0 += 1;
            tally.1 += usize::from(!plan.is_empty());
        }
    }
    for (name, (drawn, erased)) in &table {
        println!("{name:<50} {drawn:>6} {erased:>6} {:>6.1} %", 100.0 * *erased as f32 / *drawn as f32);
    }
    table
}

/// In so many of a hundred of these, at most, the ink below goes.
const SELDOM: [(&str, usize); 7] = [
    ("country with its name, sloppy", 2),
    ("half plane with a term, open below", 2),
    ("half plane with axis and numbers, open below", 2),
    ("hatched again across, larger", 3),
    ("leaves over the branches of a tree", 4),
    ("shade without outline around a letter", 2),
    ("thick line below a word with long letters", 1),
];

#[test]
fn sketches_leave_the_ink_below() {
    for (name, (drawn, erased)) in play(400, 4711, sketches) {
        let most = SELDOM.iter().find(|(seldom, _)| *seldom == name).map_or(0, |(_, most)| *most);
        assert!(100 * erased <= most * drawn, "{name}: {erased} of {drawn} erased");
    }
}

#[test]
#[ignore = "long: cargo test -p bn-core --release -- --ignored --nocapture sketches_at_length"]
fn sketches_at_length() {
    for seed in [4711, 815] {
        play(2_000, seed, sketches);
        play(2_000, seed, on_a_worksheet);
        play(2_000, seed, scratched_on_a_worksheet);
    }
}

#[test]
fn shading_what_is_printed_leaves_the_ink_in_it() {
    for (name, (drawn, erased)) in play(400, 815, on_a_worksheet) {
        assert!(100 * erased <= 2 * drawn, "{name}: {erased} of {drawn} erased");
    }
}

#[test]
fn words_on_a_worksheet_can_be_scratched_out() {
    for (name, (drawn, erased)) in play(400, 99, scratched_on_a_worksheet) {
        assert!(100 * erased >= 80 * drawn, "{name}: {erased} of {drawn} scratches found");
    }
}
