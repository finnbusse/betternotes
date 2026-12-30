//! Tests of scratching out: what is a scratch and what is not, and what happens to the page.

use std::collections::BTreeMap;
use std::path::PathBuf;
use std::sync::{Arc, OnceLock};

use super::corpus::*;
use super::everyday;
use super::*;
use crate::geom::{vec2, Affine};
use crate::model::{Element, ShapeKind, StrokeData, STROKE_POLYLINE};
use crate::page::PageView;
use crate::render::{fill_contours, render_selection_over, RENDER_ONLY_INK};
use crate::render_tests::{time_ms, viewport, write_png};
use crate::session::StrokeSession;
use crate::shapes::{self, line_shape, shape_samples, spanned_shape, SHAPE_MASK_ALL, SNAP_SCRATCHES};
use crate::stroke::Contours;
use crate::testutil::{figure_data, handwriting, smooth, stored, stroke_data, temp_dir, Rng};

/// When the scratch begins, epoch ms.
pub const NOW: i64 = 1_750_000_000_000;
/// Millimetres on the glass per pt at which most tests are drawn: a page at about its size.
pub const GLASS: f32 = 0.35;
/// A hand that scratches.
pub const FAST: Hand = Hand { speed: 280.0, rate: 240.0, jitter: 0.02 };

/// A new page. None of them is ever saved, so all of them can have the same path: the corpus
/// needs hundreds of thousands.
pub fn empty_page() -> Arc<Page> {
    static PATH: OnceLock<PathBuf> = OnceLock::new();
    Page::open(PATH.get_or_init(|| temp_dir("scratch").join("p.bnp"))).expect("open")
}

/// Adds a stroke drawn along `path` (mm on the glass) `age` ms before [`NOW`].
pub fn add(page: &Page, brush: Brush, path: &[Vec2], hand: Hand, glass: f32, age: i64, rng: &mut Rng) -> u64 {
    let samples = hand.draw(path, glass, rng);
    page.add_stroke(|id| Stroke::new(StrokeData { created_ms: NOW - age, ..stroke_data(id, brush, 0.5 / glass, samples) })).0
}

/// Writes `strokes` a while before [`NOW`], one after the other, at the pace of writing.
pub fn write_all(page: &Page, strokes: &[Vec<Vec2>], hand: Hand, glass: f32, rng: &mut Rng) -> Vec<u64> {
    let hand = Hand { speed: 60.0, jitter: 0.02, ..hand };
    strokes
        .iter()
        .enumerate()
        .map(|(i, path)| add(page, Brush::Fountain, path, hand, glass, 600 * (1 + strokes.len() - i) as i64, rng))
        .collect()
}

pub fn ids(page: &Page) -> Vec<u64> {
    page.view().elements.iter().map(|e| e.id()).collect()
}

fn bytes(page: &Page) -> Vec<u8> {
    stored(&page.view().elements)
}

/// A scratch over the area `over` (mm).
pub fn scratch_over(over: Rect, rng: &mut Rng) -> Vec<Vec2> {
    let scribble = Scribble { w: over.width() + 3.0, h: over.height(), runs: 9, round: 0.3, ragged: 0.02, arc: 0.0, back: false };
    moved(&scribble.path(rng), over.center())
}

/// A page with a word and a scratch over it: the ids of the word and of the scratch.
fn word_and_scratch(rng: &mut Rng) -> (Arc<Page>, Vec<u64>, u64) {
    let page = empty_page();
    let word = write("nase", vec2(20.0, 40.0), 3.5, rng);
    let below = write_all(&page, &word, FAST, GLASS, rng);
    let scratch = add(&page, Brush::Fountain, &scratch_over(bounds(&word), rng), FAST, GLASS, 0, rng);
    (page, below, scratch)
}

// ---------------------------------------------------------------------------------------------
// What is a scratch
// ---------------------------------------------------------------------------------------------

/// Results for one kind of stroke.
#[derive(Default)]
struct Tally {
    drawn: usize,
    /// How many have the shape of a scratch, so that the ink below decided.
    shape: usize,
    erased: usize,
    /// Strokes erased next to what was scratched out.
    beside: usize,
}

type Table = BTreeMap<(&'static str, &'static str), Tally>;

/// Draws the scene on a page and enters what happened.
fn play(table: &mut Table, group: &'static str, scene: &Scene, hand: Hand, glass: f32, rng: &mut Rng) {
    let page = empty_page();
    let below = write_all(&page, &scene.older, hand, glass, rng);
    let around = write_all(&page, &scene.around, hand, glass, rng);
    let id = add(&page, Brush::Ballpoint, &scene.stroke, hand, glass, 0, rng);
    let has_shape = analyse(&page.view().elements.last().and_then(|e| e.as_stroke()).expect("stroke").samples, glass).is_some();
    let before = ids(&page).len();
    let (count, dirty) = page.scratch_out(id, glass);
    let left = ids(&page);
    assert_eq!(before - left.len(), if count > 0 { count + 1 } else { 0 });
    assert_eq!(count > 0, !dirty.is_empty());
    let gone = |of: &[u64]| of.iter().filter(|id| !left.contains(id)).count();

    let tally = table.entry((group, scene.name)).or_default();
    tally.drawn += 1;
    tally.shape += usize::from(has_shape);
    tally.erased += usize::from(gone(&below) > 0);
    tally.beside += gone(&around);
}

fn pick(values: &[f32], rng: &mut Rng) -> f32 {
    values[(rng.unit() * values.len() as f32) as usize % values.len()]
}

const SCRATCHES: &str = "scratch";
const DRAWINGS: &str = "drawing";
const WRITING: &str = "writing";

/// A hand cannot turn more often than this, times a second.
const MAX_TURNS: f32 = 16.0;

/// Mean length of the runs of a scratch, mm: its way between two reversals.
pub fn mean_run(scratch: &[Vec2]) -> f32 {
    let steps: Vec<Vec2> = even(scratch, 0.2).windows(6).map(|w| w[5] - w[0]).collect();
    let mut heading = steps[0];
    let mut runs = 1;
    for step in &steps {
        if step.dot(heading) < -0.5 * step.length() * heading.length() {
            (heading, runs) = (*step, runs + 1);
        }
    }
    0.2 * steps.len() as f32 / runs as f32
}

/// Plays every scene of the corpus `rounds` times, always at other sizes, speeds and sample
/// rates and with other noise.
fn play_corpus(rounds: usize, seed: u64) -> Table {
    let mut rng = Rng(seed);
    let rng = &mut rng;
    let mut table = Table::new();
    for _ in 0..rounds {
        let glass = rng.range(0.12, 0.9);
        for scene in scratches(rng) {
            let run = mean_run(&scene.stroke);
            let speed = rng.range(100.0, 450.0).min(rng.range(10.0, MAX_TURNS) * run);
            let hand = Hand { speed, rate: pick(&[60.0, 120.0, 240.0], rng), jitter: rng.range(0.0, 0.1) };
            play(&mut table, SCRATCHES, &scene, hand, glass, rng);
        }
        let drawn = drawings(rng);
        for scene in drawn.into_iter().chain(everyday::strokes(rng)) {
            // Fast enough for a scratch whenever a hand can be: the ink has to decide.
            let way: f32 = scene.stroke.windows(2).map(|w| w[0].distance(w[1])).sum();
            let speed = (way / rng.range(0.4, 1e-3 * MAX_DURATION - 0.1)).clamp(90.0, 800.0);
            let hand = Hand { speed, rate: pick(&[60.0, 120.0, 240.0], rng), jitter: pick(&[0.0, 0.03, 0.08, 0.15], rng) };
            play(&mut table, DRAWINGS, &scene, hand, glass, rng);
        }
        let size = pick(&[3.0, 4.5, 6.0, 9.0, 14.0], rng);
        for (name, stroke) in letters_and_signs(size, rng) {
            let speed = pick(&[40.0, 90.0, 150.0, 250.0, 450.0], rng);
            let hand = Hand { speed, rate: pick(&[60.0, 120.0, 240.0], rng), jitter: pick(&[0.0, 0.03, 0.08, 0.15], rng) };
            // On top of older words, the ink a wrong guess would take away.
            let place = bounds(std::slice::from_ref(&stroke));
            let older = write("heiter wissen", vec2(place.l, place.center().y + 1.5), 3.0, rng);
            play(&mut table, WRITING, &Scene { name, older, around: Vec::new(), stroke }, hand, glass, rng);
        }
    }
    table
}

/// Prints the confusion table and checks it: nothing but scratches erases.
fn check(table: &Table) {
    println!("{:<8} {:<50} {:>6} {:>8} {:>7}", "", "", "drawn", "scratch?", "erased");
    for ((group, name), t) in table {
        println!("{group:<8} {name:<50} {:>6} {:>8} {:>7}", t.drawn, t.shape, t.erased);
    }
    let sum =
        |group: &str, count: fn(&Tally) -> usize| table.iter().filter(|((g, _), _)| *g == group).map(|(_, t)| count(t)).sum::<usize>();
    for group in [SCRATCHES, DRAWINGS, WRITING] {
        println!(
            "{group:<8} {:<50} {:>6} {:>8} {:>7}",
            "in total",
            sum(group, |t| t.drawn),
            sum(group, |t| t.shape),
            sum(group, |t| t.erased)
        );
    }
    for ((group, name), t) in table {
        if *group != SCRATCHES {
            assert_eq!(t.erased, 0, "{name} erased the ink below");
        }
        if *group == WRITING {
            assert_eq!(t.shape, 0, "{name} has the shape of a scratch");
        }
        if *group == SCRATCHES {
            // Dense runs over a long word take longer than MAX_DURATION.
            let least = if *name == "word, dense steep runs" { 40 } else { 80 };
            assert!(t.erased * 100 >= t.drawn * least, "{name}: {} of {} scratches found", t.erased, t.drawn);
        }
    }
    // A hand that shoots over the word may take a stroke of the next one along, but hardly ever.
    assert!(sum(SCRATCHES, |t| t.beside) * 100 <= sum(SCRATCHES, |t| t.erased), "strokes beside the scratches");
}

#[test]
fn only_scratches_erase() {
    check(&play_corpus(80, 77));
}

/// The drawings that a random corpus rarely comes across.
#[test]
fn what_looks_most_like_a_scratch_stays() {
    let mut rng = Rng(3);
    // Forty hands: each writes the words a little differently.
    for scene in (70..110).flat_map(|seed| everyday::closest(&mut Rng(seed))) {
        for (speed, rate, glass) in [(90.0, 120.0, 0.35), (120.0, 60.0, 0.2), (160.0, 240.0, 0.7)] {
            for jitter in [0.0, 0.03, 0.08] {
                let mut table = Table::new();
                play(&mut table, DRAWINGS, &scene, Hand { speed, rate, jitter }, glass, &mut rng);
                let tally = &table[&(DRAWINGS, scene.name)];
                assert_eq!(tally.erased, 0, "{} at {speed} mm/s and {glass} mm/pt", scene.name);
            }
        }
    }
}

#[test]
#[ignore = "long: cargo test -p bn-core --release -- --ignored --nocapture confusion_table"]
fn confusion_table() {
    for seed in [0x5EED, 987_654_321] {
        println!("seed {seed:#x}");
        check(&play_corpus(4_000, seed));
    }
}

#[test]
fn handwriting_never_erases() {
    let mut rng = Rng(9);
    for (size, glass) in [(4.0, 0.9), (7.0, 0.35), (12.0, 0.35), (12.0, 0.8), (30.0, 0.5)] {
        let page = empty_page();
        // The second line is written over the first.
        for line in 0..6 {
            for samples in handwriting(vec2(20.0, 60.0 + 40.0 * (line / 2) as f32), size, 40, &mut rng) {
                assert!(analyse(&samples, glass).is_none(), "size {size} pt at {glass} mm/pt");
                let age = 100_000 - 2_000 * page.view().elements.len() as i64;
                let (id, _) = page
                    .add_stroke(|id| Stroke::new(StrokeData { created_ms: NOW - age, ..stroke_data(id, Brush::Fountain, 1.5, samples) }));
                assert_eq!(page.scratch_out(id, glass), (0, Rect::EMPTY));
            }
        }
        assert_eq!(ids(&page).len(), 240);
    }
}

/// Every rule at both sides of its limit, with the ink below always the same word.
#[test]
fn the_limits_of_a_scratch() {
    let mut rng = Rng(21);
    let word = write("nase", Vec2::ZERO, 3.5, &mut rng);
    let ink = bounds(&word);
    let base = Scribble { w: ink.width() + 3.0, h: 4.0, runs: 7, round: 0.3, ragged: 0.0, arc: 0.0, back: false };
    let hand = Hand { jitter: 0.0, ..FAST };
    let mut erased = |scribble: Scribble, hand: Hand, pause: i64, brush: Brush, flags: u8| {
        let page = empty_page();
        let below = write_all(&page, &word, hand, GLASS, &mut rng);
        let samples = hand.draw(&moved(&scribble.path(&mut rng), ink.center()), GLASS, &mut rng);
        let first = page.view().elements.iter().map(|e| e.created_ms()).min().expect("ink");
        let created_ms = first + pause;
        let (id, _) = page.add_stroke(|id| Stroke::new(StrokeData { created_ms, flags, ..stroke_data(id, brush, 1.4, samples) }));
        let (count, _) = page.scratch_out(id, GLASS);
        assert_eq!(ids(&page).len(), below.len() + 1 - if count > 0 { count + 1 } else { 0 });
        count
    };
    const LATER: i64 = 60_000;
    let pen = Brush::Fountain;
    assert_eq!(erased(base, hand, LATER, pen, 0), 4, "the scratch itself");
    // Four turns.
    assert_eq!(erased(Scribble { runs: 5, ..base }, hand, LATER, pen, 0), 4);
    assert_eq!(erased(Scribble { runs: 4, ..base }, hand, LATER, pen, 0), 0);
    // Not slower than 80 mm/s, and 4 s.
    let way = 7.0 * (base.w + 0.5);
    assert_eq!(erased(base, Hand { speed: 74.0, ..hand }, LATER, pen, 0), 0);
    assert_eq!(erased(base, Hand { speed: 88.0, ..hand }, LATER, pen, 0), 4);
    let long = Scribble { runs: 28, h: 5.0, ..base };
    assert_eq!(erased(long, Hand { speed: 4.0 * way / 3.8, ..hand }, LATER, pen, 0), 4);
    assert_eq!(erased(long, Hand { speed: 4.0 * way / 4.2, ..hand }, LATER, pen, 0), 0);
    // Three samples for every run, or nobody knows where the pen turned: a ring shaded at 800 mm/s
    // and 60 samples a second once passed for a scratch.
    let quick = Hand { speed: way / 0.3, ..hand };
    assert_eq!(erased(base, Hand { rate: 80.0, ..quick }, LATER, pen, 0), 4);
    assert_eq!(erased(base, Hand { rate: 60.0, ..quick }, LATER, pen, 0), 0);
    // Back and forth along a ruler: the runs lie on each other and cover nothing.
    assert_eq!(erased(Scribble { h: 0.0, runs: 9, ..base }, hand, LATER, pen, 0), 0);
    // Only the pens one writes with, drawn freehand.
    for brush in [Brush::Ballpoint, Brush::Felt] {
        assert_eq!(erased(base, hand, LATER, brush, 0), 4, "{brush:?}");
    }
    for brush in [Brush::Pencil, Brush::Highlighter, Brush::Shape] {
        assert_eq!(erased(base, hand, LATER, brush, 0), 0, "{brush:?}");
    }
    assert_eq!(erased(base, hand, LATER, pen, STROKE_POLYLINE), 0);
    // 600 ms for every stroke on its own; the word was begun at 0, 600, 1200 and 1800 ms.
    assert_eq!(erased(base, hand, 2_400, pen, 0), 4);
    assert_eq!(erased(base, hand, 2_399, pen, 0), 3);
    assert_eq!(erased(base, hand, 0, pen, 0), 0);
}

#[test]
fn the_zoom_does_not_matter_but_the_size_on_the_glass_does() {
    let mut rng = Rng(4);
    let word = write("nase", Vec2::ZERO, 3.5, &mut rng);
    let scratch = scratch_over(bounds(&word), &mut rng);
    for glass in [0.03, 0.12, 0.35, 1.0, 4.0] {
        let page = empty_page();
        write_all(&page, &word, FAST, glass, &mut rng);
        let id = add(&page, Brush::Fountain, &scratch, FAST, glass, 0, &mut rng);
        // The same strokes seen from farther away are tiny, and slow.
        assert_eq!(page.scratch_out(id, 0.15 * glass).0, 0, "{glass} mm/pt");
        assert_eq!(page.scratch_out(id, glass).0, 4, "{glass} mm/pt");
        assert!(ids(&page).is_empty());
    }
}

// ---------------------------------------------------------------------------------------------
// What goes and what stays
// ---------------------------------------------------------------------------------------------

#[test]
fn long_lines_and_everything_but_pen_strokes_stay() {
    let mut rng = Rng(8);
    let rng = &mut rng;
    let page = empty_page();
    let word = write("wissen", vec2(20.0, 40.0), 3.5, rng);
    let ink = bounds(&word);
    let (l, t, r, b) = (ink.l, ink.t, ink.r, ink.b);
    let mut stays = Vec::new();
    // An axis along the word, a table line across it, a frame around it and one of its corners.
    for line in [
        vec![vec2(l - 60.0, 39.0), vec2(r + 60.0, 39.0)],
        vec![vec2(ink.center().x, t - 40.0), vec2(ink.center().x, b + 40.0)],
        vec![vec2(l - 6.0, t - 6.0), vec2(r + 6.0, t - 6.0), vec2(r + 6.0, b + 6.0), vec2(l - 6.0, b + 6.0), vec2(l - 6.0, t - 6.0)],
        vec![vec2(l - 25.0, t - 25.0), vec2(l + 4.0, 39.0)],
    ] {
        stays.push(add(&page, Brush::Ballpoint, &line, Hand { speed: 90.0, ..FAST }, GLASS, 9_000, rng));
    }
    let marked = [vec2(l, 38.0), vec2(r, 38.0)];
    stays.push(add(&page, Brush::Highlighter, &marked, Hand { speed: 90.0, ..FAST }, GLASS, 8_000, rng));
    let place = Affine::translation(l / GLASS, t / GLASS);
    for kind in [kind::IMAGE, kind::TEXT] {
        stays.push(page.add_box(kind, place, 30.0, 10.0, String::new(), NOW - 50_000).expect("box"));
    }
    write_all(&page, &word, FAST, GLASS, rng);
    // Younger than the scratch: another hand on the same page.
    stays.push(add(&page, Brush::Fountain, &word[1], FAST, GLASS, -10, rng));

    let id = add(&page, Brush::Fountain, &scratch_over(ink, rng), FAST, GLASS, 0, rng);
    let (count, dirty) = page.scratch_out(id, GLASS);
    assert_eq!(count, word.len());
    assert_eq!(ids(&page), stays);
    assert!(dirty.contains(ink.center() * (1.0 / GLASS)) && dirty.width() < (ink.width() + 10.0) / GLASS);
}

#[test]
fn shapes_can_be_scratched_out_and_can_be_shaded() {
    let mut rng = Rng(12);
    let rng = &mut rng;
    let mm = 1.0 / GLASS;
    let shape = |id: u64, shape: crate::model::ShapeMeta| {
        Stroke::new(StrokeData {
            created_ms: NOW - 5_000,
            samples: shape_samples(&shape),
            shape: Some(shape),
            ..stroke_data(id, Brush::Fountain, 1.4, Vec::new())
        })
    };
    let at = vec2(50.0, 50.0);
    let corners = |w: f32, h: f32| (at * mm - vec2(0.5 * w, 0.5 * h) * mm, at * mm + vec2(0.5 * w, 0.5 * h) * mm);
    for (kind, across) in [(ShapeKind::Ellipse, false), (ShapeKind::Rectangle, false), (ShapeKind::Ellipse, true)] {
        let page = empty_page();
        let (a, b) = corners(9.0, 7.0);
        page.add_stroke(|id| shape(id, spanned_shape(kind, a, b)));
        let outline = Rect::from_corners(a * GLASS, b * GLASS);
        // Over the edges on both sides it goes. Up to the edges it is being filled.
        let stroke = if across {
            scratch_over(outline.inflate(1.0), rng)
        } else {
            let points: Vec<Vec2> = page.view().elements[0].as_stroke().expect("shape").samples.iter().map(|s| s.pos() * GLASS).collect();
            shading(&points, 0.0, 0.7, 0.2, rng)
        };
        let id = add(&page, Brush::Fountain, &stroke, FAST, GLASS, 0, rng);
        assert_eq!(page.scratch_out(id, GLASS).0, usize::from(across), "{kind:?}, over the edge: {across}");
    }
    // Nothing but lines might as well be a drawing that is being shaded.
    for outline in [
        line_shape(ShapeKind::Arrow, corners(12.0, 0.0).0, corners(12.0, 0.0).1),
        spanned_shape(ShapeKind::Rectangle, corners(9.0, 7.0).0, corners(9.0, 7.0).1),
    ] {
        let page = empty_page();
        page.add_stroke(|id| shape(id, outline));
        let area = Rect::from_corners(corners(12.0, 7.0).0 * GLASS, corners(12.0, 7.0).1 * GLASS);
        let id = add(&page, Brush::Fountain, &scratch_over(area.inflate(1.0), rng), FAST, GLASS, 0, rng);
        assert_eq!(page.scratch_out(id, GLASS).0, 0);
    }
}

/// A curve somebody has drawn is a shape like the others. The app draws the same line as a part of a graph.
#[test]
fn a_drawn_curve_can_be_scratched_out() {
    let mut rng = Rng(12);
    let mm = 1.0 / GLASS;
    let bean = [vec2(45.0, 48.0), vec2(50.0, 49.5), vec2(55.0, 47.5), vec2(54.0, 52.5), vec2(47.0, 53.0)].map(|p| p * mm);
    let curve = StrokeData { created_ms: NOW - 5_000, ..figure_data(0, &smooth(&bean, true)) };
    let plain = StrokeData { flags: STROKE_POLYLINE, ..curve.clone() };
    for (line, goes) in [(curve, true), (plain, false)] {
        let page = empty_page();
        let area = line.path_bounds();
        page.add_stroke(|id| Stroke::new(StrokeData { id, ..line }));
        let outline = Rect { l: area.l * GLASS, t: area.t * GLASS, r: area.r * GLASS, b: area.b * GLASS };
        let id = add(&page, Brush::Fountain, &scratch_over(outline.inflate(1.0), &mut rng), FAST, GLASS, 0, &mut rng);
        assert_eq!(page.scratch_out(id, GLASS).0, usize::from(goes));
    }
}

/// Whoever rests at the end of a scratch wants the ink gone, not a shape.
#[test]
fn a_scratch_is_one_when_the_pen_rests_at_its_end() {
    let mut rng = Rng(12);
    for rest in [0.0, 500.0, 3_500.0] {
        let (page, word, scratch) = word_and_scratch(&mut rng);
        let drawn = page.view().stroke(scratch).expect("scratch").data().clone();
        page.remove_element(scratch);
        let mut session = StrokeSession::new(page.clone(), Brush::Felt, 0xFF00_0000, 1.4, 1.0, 0, NOW).expect("begin");
        let last = *drawn.samples.last().expect("a sample");
        // A hand that rests trembles.
        let still = (1..=20).map(|i| Sample { x: last.x + 0.1 * (i % 3) as f32, dt_ms: last.dt_ms + rest * i as f32 / 20.0, ..last });
        for s in drawn.samples.iter().copied().chain(still) {
            session.feed(&[s.x, s.y, s.pressure, s.tilt, s.dt_ms], 1).expect("feed");
        }
        let hand = shapes::Hand::new(GLASS, None, 0);
        assert_eq!(session.snap_shape(SHAPE_MASK_ALL, hand, SNAP_SCRATCHES), 0, "{rest} ms");
        let (id, _) = session.end();
        assert_eq!(page.scratch_out(id, GLASS).0, word.len(), "{rest} ms");
        // Over nothing it scratches nothing out.
        assert!(!empty_page().view().is_scratched_by(&Stroke::new(drawn), GLASS));
    }
}

/// A scratch that was not recognised, or was undone, is ink like the word below. So is a line
/// the word was struck through with. The next scratch takes everything.
#[test]
fn an_earlier_try_does_not_get_in_the_way() {
    let mut rng = Rng(31);
    for runs in 1..15 {
        let page = empty_page();
        let word = write("nase", vec2(20.0, 40.0), 3.5, &mut rng);
        let ink = bounds(&word);
        write_all(&page, &word, FAST, GLASS, &mut rng);
        for (runs, age) in [(runs, 3_000), (9, 0)] {
            let h = if runs < 4 { 0.4 } else { 4.0 };
            let scribble = Scribble { w: ink.width() + 3.0, h, runs, round: 0.3, ragged: 0.01, arc: 0.0, back: false };
            add(&page, Brush::Fountain, &moved(&scribble.path(&mut rng), ink.center()), FAST, GLASS, age, &mut rng);
        }
        let last = *ids(&page).last().expect("scratch");
        assert_eq!(page.scratch_out(last, GLASS).0, word.len() + 1, "{runs} runs before");
    }
}

/// Plays one scene per round, with new noise each time, and returns how often it erased what is
/// below, and how many strokes around it.
fn play_scene(rounds: usize, seed: u64, mut scene: impl FnMut(&mut Rng) -> Scene) -> (usize, usize) {
    let mut rng = Rng(seed);
    let mut table = Table::new();
    for _ in 0..rounds {
        let scene = scene(&mut rng);
        let speed = rng.range(150.0, 350.0).min(15.0 * mean_run(&scene.stroke));
        let hand = Hand { speed, rate: 240.0, jitter: rng.range(0.0, 0.05) };
        play(&mut table, "", &scene, hand, rng.range(0.25, 0.5), &mut rng);
    }
    table.values().fold((0, 0), |(erased, beside), tally| (erased + tally.erased, beside + tally.beside))
}

/// A frame with a word or a term in it that is shaded in a hurry: the hand stops at the frame,
/// but not exactly.
#[test]
fn shading_a_frame_leaves_the_label_in_it() {
    for (slop, most) in [(0.5, 0), (1.0, 0), (1.5, 1)] {
        let (erased, _) = play_scene(400, 41, |rng| labelled_frame(rng, slop));
        assert!(erased * 100 <= 400 * most, "ends off by up to {slop} mm: {erased} labels of 400 erased");
    }
}

/// The lines above and below join the ones the pen turns at, even when it does not come near
/// them.
#[test]
fn a_frame_of_four_lines_is_one_outline() {
    let (erased, _) = play_scene(400, 61, |rng| {
        let mut scene = std::iter::repeat_with(|| labelled_frame(rng, 1.0)).find(|scene| scene.around.len() == 4).expect("four lines");
        let area = bounds(&scene.around);
        let (x, y) = (0.5 * area.width() - 0.4, 0.36 * area.height());
        let strip = [vec2(-x, -y), vec2(x, -y), vec2(x, y), vec2(-x, y)].map(|p| area.center() + p);
        scene.stroke = shading(&strip, rng.range(-0.1, 0.1), rng.range(0.7, 1.6), 1.0, rng);
        scene
    });
    assert_eq!(erased, 0);
}

/// The lines of a table, of a graph or of a diagram cross each other. The hand stops at them, or a
/// little before.
#[test]
fn shading_a_field_between_lines_leaves_the_label_in_it() {
    for short in [0.0, 0.5, 1.0, 1.5, 2.0] {
        let mut rng = Rng(5);
        let mut table = Table::new();
        for _ in 0..200 {
            for scene in shaded_fields(&mut rng, short) {
                let speed = rng.range(110.0, 350.0).min(15.0 * mean_run(&scene.stroke));
                let hand = Hand { speed, rate: 240.0, jitter: rng.range(0.0, 0.05) };
                play(&mut table, "", &scene, hand, rng.range(0.25, 0.5), &mut rng);
            }
        }
        for ((_, name), t) in &table {
            println!("{name}, {short} mm before the lines: {} of {} erased, {} have the shape", t.erased, t.drawn, t.shape);
            assert_eq!(t.erased, 0, "{name}, {short} mm before the lines, {} drawn", t.drawn);
        }
    }
}

/// Not everything with lines on both sides is a field.
#[test]
fn lines_and_words_around_do_not_hide_a_scratch() {
    for i in 0..5 {
        let mut name = "";
        let (erased, beside) = play_scene(200, 71, |rng| {
            let scene = scratches_between_others(rng).swap_remove(i);
            name = scene.name;
            scene
        });
        println!("{name}: {erased} of 200 found");
        assert!(erased >= 150 && beside <= 2, "{name}: {erased} of 200 found, {beside} strokes beside");
    }
}

/// Up and down with runs that lean like handwriting. Upright ones 1.2 mm apart are not among them:
/// they are as wide apart as those of a narrow "www".
#[test]
fn runs_may_lean() {
    for (lean, gap) in [(0.0, 0.6), (0.0, 0.9), (10.0, 0.9), (20.0, 0.6), (20.0, 1.2), (30.0, 0.9), (30.0, 1.2), (45.0, 0.6), (45.0, 1.2)] {
        let (erased, _) = play_scene(200, 9, |rng| leaning(rng, lean, gap));
        println!("leaning by {lean} degrees, {gap} mm apart: {erased} of 200 found");
        assert!(erased >= 160, "leaning by {lean} degrees, {gap} mm apart: {erased} of 200 found");
    }
}

/// The turns of a scratch that goes past the word lie on the letters of its neighbours. They are
/// no outline.
#[test]
fn neighbours_do_not_hide_a_scratch() {
    for (gap, past) in [(2.0, 0.6), (2.0, 1.4), (2.0, 2.2), (3.0, 2.2)] {
        let (erased, beside) = play_scene(200, 43, |rng| between_neighbours(rng, gap, past));
        assert!(erased >= 190, "{gap} mm between the words, {past} mm past the ends: {erased} of 200 found");
        assert!(beside <= 20, "{gap} mm between the words, {past} mm past the ends: {beside} strokes beside");
    }
}

/// Up and down over a word: the runs are as far apart as those of "www", but far taller than the
/// letters below. Those of a "www" of the same height as the letters are not.
#[test]
fn up_and_down_over_a_word() {
    for spacing in [0.1, 0.14, 0.18] {
        let (erased, _) = play_scene(200, 47, |rng| up_and_down(rng, spacing, 2.2));
        assert!(erased >= 180, "runs {spacing} of their length apart: {erased} of 200 found");
    }
    for spacing in [0.13, 0.18] {
        assert_eq!(play_scene(200, 53, |rng| up_and_down(rng, spacing, 1.1)).0, 0, "no taller than the letters");
    }
}

/// A scratch along the small letters does not come near the dots above them.
#[test]
fn dots_go_with_their_letters() {
    let mut rng = Rng(59);
    let rng = &mut rng;
    for _ in 0..40 {
        let page = empty_page();
        let size = rng.range(2.4, 4.0);
        let word = write("reise", vec2(20.0, 40.0), size, rng);
        let ink = bounds(&word);
        let small = Rect { l: ink.l, t: 40.0 - 0.95 * size, r: ink.r, b: 40.1 };
        let dot = |x: f32, y: f32| [vec2(x, y), vec2(x + 0.06 * size, y + 0.04 * size)];
        // The end of a sentence above, right over the word. It is older than the word.
        let mut stays = vec![add(&page, Brush::Fountain, &dot(ink.center().x, 40.0 - 1.9 * size), FAST, GLASS, 90_000, rng)];
        for (i, path) in word.iter().enumerate() {
            add(&page, Brush::Fountain, path, Hand { speed: 60.0, ..FAST }, GLASS, 60_000 - 400 * i as i64, rng);
        }
        // An "i" next to it, and a dot over the word that somebody put there much later.
        for path in write("i", vec2(ink.r + 5.0, 40.0), size, rng) {
            stays.push(add(&page, Brush::Fountain, &path, Hand { speed: 60.0, ..FAST }, GLASS, 55_000, rng));
        }
        stays.push(add(&page, Brush::Fountain, &dot(ink.l + 0.4 * size, 40.0 - 1.5 * size), FAST, GLASS, 5_000, rng));

        let id = add(&page, Brush::Fountain, &scratch_over(small, rng), FAST, GLASS, 0, rng);
        let before = bytes(&page);
        let (count, dirty) = page.scratch_out(id, GLASS);
        assert_eq!((count, ids(&page)), (word.len(), stays));
        assert!(dirty.contains(word[3][0] * (1.0 / GLASS)), "the dot is in the dirty area");
        page.undo().expect("one step");
        assert_eq!(bytes(&page), before);
    }
}

// ---------------------------------------------------------------------------------------------
// The page
// ---------------------------------------------------------------------------------------------

#[test]
fn two_undo_steps_lead_back_over_the_scratch_as_ink() {
    let mut rng = Rng(5);
    let (page, word, scratch) = word_and_scratch(&mut rng);
    let mut all = word.clone();
    all.push(scratch);
    let with_scratch = bytes(&page);

    let (count, dirty) = page.scratch_out(scratch, GLASS);
    assert_eq!(count, word.len());
    assert!(ids(&page).is_empty());
    assert_eq!(page.scratch_out(scratch, GLASS), (0, Rect::EMPTY), "it is gone");

    let back = page.undo().expect("first undo");
    assert_eq!(ids(&page), all);
    assert_eq!(bytes(&page), with_scratch);
    assert!(dirty.contains(back.center()));
    page.undo().expect("second undo");
    assert_eq!(ids(&page), word);

    page.redo().expect("redo the scratch");
    assert_eq!(bytes(&page), with_scratch);
    page.redo().expect("redo the erasing");
    assert!(ids(&page).is_empty());
    assert!(!page.can_redo());
}

#[test]
fn what_goes_is_drawn_alone_and_as_it_was() {
    let mut rng = Rng(5);
    let (page, word, scratch) = word_and_scratch(&mut rng);
    let viewport = viewport(page.view().elements.iter().fold(Rect::EMPTY, |all, e| all.union(&e.bounds())), 2.0);
    let picture = |view: &PageView| {
        let mut pixels = vec![0u8; (viewport.width * viewport.height * 4) as usize];
        render_selection_over(view, &viewport, RENDER_ONLY_INK, None, &mut pixels).expect("render").then_some(pixels)
    };
    let mut going = word.clone();
    going.push(scratch);
    page.select_ids(&going);
    let before = picture(&page.view()).expect("the word and the scratch are there");
    page.selection_clear();
    // across the word, but not what the scratch lies on: it belongs to somebody else
    let across = [vec2(0.0, 0.0), vec2(90.0, 50.0)].iter().filter_map(|&p| Sample::at(p)).collect();
    page.add_stroke(|id| Stroke::new(stroke_data(id, Brush::Highlighter, 14.0, across)));

    assert!(page.taken_away(page.revision()).is_none(), "the latest step brought something");
    assert!(page.scratch_out(scratch, GLASS).0 > 0);
    let revision = page.revision();
    let taken = page.taken_away(revision).expect("something has gone");
    assert_eq!(taken.elements.iter().map(|e| e.id()).collect::<Vec<_>>(), going);
    assert!(picture(&taken).expect("a picture") == before);

    page.undo().expect("undo");
    assert!(page.taken_away(revision).is_none(), "it is back");
    assert!(page.taken_away(page.revision()).is_none(), "undo took nothing away");
    page.redo().expect("redo");
    assert!(page.taken_away(revision).is_none(), "that is another moment");
}

#[test]
fn erased_strokes_leave_the_selection() {
    let mut rng = Rng(6);
    let (page, word, scratch) = word_and_scratch(&mut rng);
    let far = add(&page, Brush::Fountain, &[vec2(5.0, 5.0), vec2(9.0, 5.0)], FAST, GLASS, 5_000, &mut rng);
    page.mutate(|state| state.set_selection(vec![word[0], word[2], far]));
    assert_eq!(page.scratch_out(scratch, GLASS).0, word.len());
    assert_eq!(*page.view().selection, vec![far]);
}

/// Whatever is no scratch leaves the page alone: content, history, revision.
#[test]
fn nothing_changes_unless_it_is_a_scratch() {
    let mut rng = Rng(7);
    let (page, word, scratch) = word_and_scratch(&mut rng);
    let boxed = page.add_box(kind::TEXT, Affine::IDENTITY, 10.0, 10.0, String::new(), NOW).expect("box");
    let far = add(
        &page,
        Brush::Fountain,
        &scratch_over(Rect::from_corners(vec2(80.0, 80.0), vec2(95.0, 84.0)), &mut rng),
        FAST,
        GLASS,
        0,
        &mut rng,
    );
    page.undo();
    page.redo();
    let (before, revision, can_redo) = (bytes(&page), page.revision(), page.can_redo());
    for glass in [0.0, -0.35, f32::NAN, f32::INFINITY, f32::NEG_INFINITY, f32::MIN_POSITIVE, f32::MAX, 1e-30] {
        assert_eq!(page.scratch_out(scratch, glass), (0, Rect::EMPTY), "{glass} mm/pt");
    }
    for id in [0, u64::MAX, 12_345, boxed, word[0], far] {
        assert_eq!(page.scratch_out(id, GLASS), (0, Rect::EMPTY), "id {id}");
    }
    assert_eq!((bytes(&page), page.revision(), page.can_redo()), (before, revision, can_redo));
    let empty = empty_page();
    assert_eq!(empty.scratch_out(1, GLASS), (0, Rect::EMPTY));
    assert!(!empty.can_undo());
}

#[test]
fn odd_strokes_do_not_panic() {
    let mut rng = Rng(3);
    let sample = |x: f32, y: f32, t: f32| Sample::quantized(x, y, 0.5, 0.0, t).expect("finite");
    let zigzag = |scale: f32, at: f32| -> Vec<Sample> {
        (0..200).map(|i| sample(at + scale * (i % 2) as f32, at + scale * 0.01 * i as f32, 4.0 * i as f32)).collect()
    };
    let strokes = [
        vec![],
        vec![sample(1.0, 1.0, 0.0)],
        vec![sample(1.0, 1.0, 0.0); 50],
        zigzag(0.0, 5.0),
        zigzag(1e-3, 5.0),
        zigzag(60.0, 1.0),
        zigzag(60.0, 4.0e6),
        zigzag(4.0e6, -4.0e6),
        zigzag(1e30, 0.0),
        // Time that stands still and time that runs backwards.
        (0..200).map(|i| sample(60.0 * (i % 2) as f32, 0.1 * i as f32, 0.0)).collect(),
        (0..200).map(|i| sample(60.0 * (i % 2) as f32, 0.1 * i as f32, 1_000.0 - 4.0 * i as f32)).collect(),
        (0..3_000).map(|i| sample(rng.range(0.0, 90.0), rng.range(0.0, 90.0), 0.8 * i as f32)).collect(),
    ];
    for brush in [Brush::Fountain, Brush::Felt] {
        let page = empty_page();
        for (i, samples) in strokes.iter().chain(&strokes).enumerate() {
            let created_ms = NOW + 5_000 * i as i64;
            let (id, _) = page.add_stroke(|id| Stroke::new(StrokeData { created_ms, ..stroke_data(id, brush, 1.0, samples.clone()) }));
            for glass in [1e-6, 0.35, 1e6] {
                page.scratch_out(id, glass);
            }
        }
    }
    // The first possible point in time.
    let page = empty_page();
    let (id, _) =
        page.add_stroke(|id| Stroke::new(StrokeData { created_ms: i64::MIN, ..stroke_data(id, Brush::Fountain, 1.0, zigzag(60.0, 1.0)) }));
    assert_eq!(page.scratch_out(id, GLASS).0, 0);
}

/// `count` strokes of handwriting on a very long page, 40 in a line.
fn full_page(count: usize, rng: &mut Rng) -> Arc<Page> {
    let page = empty_page();
    let mut elements = page.view().elements.clone();
    for line in 0..count.div_ceil(40) {
        for samples in handwriting(vec2(20.0, 20.0 + 16.0 * line as f32), 6.0, 40, rng) {
            let id = elements.len() as u64 + 1;
            elements.push_back(Arc::new(Element::Stroke(Stroke::new(StrokeData {
                created_ms: NOW - 60_000,
                ..stroke_data(id, Brush::Fountain, 1.0, samples)
            }))));
        }
    }
    page.mutate(|state| {
        (0..elements.len()).for_each(|_| {
            state.alloc_id();
        });
        state.commit(elements);
    });
    page
}

#[test]
fn a_page_with_twenty_thousand_strokes() {
    let mut rng = Rng(14);
    let page = full_page(20_000, &mut rng);
    let before = ids(&page);
    let area = Rect::from_corners(vec2(20.0, 32.0), vec2(50.0, 35.5));
    let id = add(&page, Brush::Fountain, &scratch_over(area, &mut rng), FAST, GLASS, 0, &mut rng);
    let (count, _) = page.scratch_out(id, GLASS);
    let left = ids(&page);
    assert!(count >= 3, "{count} strokes");
    assert_eq!(left.len(), before.len() - count);
    assert!(left.windows(2).all(|w| w[0] < w[1]), "the order stays");
    let reach = 4.0;
    let near = area.inflate(reach + 3.0);
    let view = page.view();
    assert!(before.iter().filter(|id| view.elements.iter().all(|e| e.id() != **id)).count() == count);
    page.undo().expect("undo");
    let view = page.view();
    for element in view.elements.iter().filter(|e| e.id() != id && left.binary_search(&e.id()).is_err()) {
        let b = element.bounds();
        assert!(near.intersects(&Rect { l: b.l * GLASS, t: b.t * GLASS, r: b.r * GLASS, b: b.b * GLASS }), "far from the scratch");
    }
}

/// The way of the app: every stroke through its own session, then the question.
#[test]
fn right_after_the_pen_lifts() {
    let mut rng = Rng(17);
    let page = empty_page();
    let draw = |path: &[Vec2], at_ms: i64, rng: &mut Rng| {
        let mut session = StrokeSession::new(page.clone(), Brush::Felt, 0xFF00_0000, 1.4, 1.0, 0, at_ms).expect("begin");
        for chunk in FAST.draw(path, GLASS, rng).chunks(8) {
            let points: Vec<f32> = chunk.iter().flat_map(|s| [s.x, s.y, s.pressure, s.tilt, s.dt_ms]).collect();
            session.add(&points, chunk.len(), &[], 0).expect("add");
        }
        session.end().0
    };
    let word = write("nase", vec2(20.0, 40.0), 3.5, &mut rng);
    for (i, path) in word.iter().enumerate() {
        let id = draw(path, NOW + 700 * i as i64, &mut rng);
        assert_eq!(page.scratch_out(id, GLASS).0, 0, "a letter");
    }
    let id = draw(&scratch_over(bounds(&word), &mut rng), NOW + 5_000, &mut rng);
    assert_eq!(page.scratch_out(id, GLASS).0, word.len());
    assert!(ids(&page).is_empty());
}

#[test]
fn scratching_from_two_threads_erases_once() {
    let mut rng = Rng(15);
    for _ in 0..20 {
        let (page, word, scratch) = word_and_scratch(&mut rng);
        let counts: Vec<usize> = std::thread::scope(|scope| {
            let threads: Vec<_> = (0..2).map(|_| scope.spawn(|| page.scratch_out(scratch, GLASS).0)).collect();
            threads.into_iter().map(|t| t.join().expect("no panic")).collect()
        });
        assert_eq!(counts.iter().sum::<usize>(), word.len());
        page.undo().expect("one step");
        assert_eq!(ids(&page).len(), word.len() + 1);
    }
}

/// Deciding may take a while, and the page goes on meanwhile.
#[test]
fn a_plan_takes_what_is_still_there() {
    let mut rng = Rng(17);
    let (page, word, scratch) = word_and_scratch(&mut rng);
    let samples: usize =
        page.view().elements.iter().filter_map(|e| e.as_stroke()).filter(|s| s.id != scratch).map(|s| s.samples.len()).sum();
    let (work, area) = page.scratch_near(scratch, GLASS);
    assert_eq!(work, samples);
    let ink = page.view().stroke(scratch).expect("scratch").path_bounds();
    assert_eq!(area.union(&ink.inflate(6.0 / GLASS)), area, "what is printed around it says what it is");
    let plan = page.scratch_plan(scratch, GLASS, None);
    let mut sorted = word.clone();
    sorted.sort_unstable();
    assert_eq!(plan, sorted);
    assert_eq!(ids(&page).len(), word.len() + 1, "a plan changes nothing");

    // Something else is written, and it stays.
    let later = add(&page, Brush::Fountain, &[vec2(20.0, 80.0), vec2(40.0, 90.0)], FAST, GLASS, 0, &mut rng);
    assert_eq!(page.scratch_erase(scratch, &plan).0, word.len());
    assert_eq!(ids(&page), vec![later]);
    assert_eq!(page.scratch_erase(scratch, &plan).0, 0, "once");
    page.undo().expect("the scratch");
    page.undo().expect("the line");

    // Without the scratch there is nothing to do, and without its ink neither.
    page.undo().expect("the ink of the scratch");
    assert_eq!(page.scratch_erase(scratch, &plan).0, 0);
    assert_eq!(ids(&page).len(), word.len());
    page.redo().expect("the ink of the scratch");
    assert_eq!(page.scratch_erase(scratch, &[]).0, 0);
    assert_eq!(page.scratch_erase(scratch, &[word[0], 4711]).0, 1);
}

#[test]
#[ignore = "benchmark: cargo test -p bn-core --release -- --ignored --nocapture bench"]
fn bench_scratch_erase() {
    let mut rng = Rng(16);
    for count in [400, 20_000] {
        let page = full_page(count, &mut rng);
        let letter = add(&page, Brush::Fountain, &letters_and_signs(3.0, &mut rng)[3].1, FAST, GLASS, 0, &mut rng);
        // Two words in the empty margin.
        let words = write("nase heiter", vec2(300.0, 60.0), 3.5, &mut rng);
        write_all(&page, &words, FAST, GLASS, &mut rng);
        let area = bounds(&words);
        let shaded = add(
            &page,
            Brush::Fountain,
            &scratch_over(Rect::from_corners(vec2(300.0, 300.0), vec2(330.0, 310.0)), &mut rng),
            FAST,
            GLASS,
            0,
            &mut rng,
        );
        let scratch = add(&page, Brush::Fountain, &scratch_over(area, &mut rng), FAST, GLASS, 0, &mut rng);
        for (what, id) in [("writing", letter), ("a scratch over nothing", shaded)] {
            println!(
                "scratchErase, {what}, {count} strokes: {:.1} us",
                1e3 * time_ms(200, || assert_eq!(page.scratch_out(id, GLASS).0, 0))
            );
        }
        let mut erased = 0;
        let both = time_ms(50, || {
            erased = page.scratch_out(scratch, GLASS).0;
            assert!(erased > 0 && page.undo().is_some());
        });
        println!("scratchErase of {erased} strokes and undo, {count} strokes: {both:.2} ms");
    }
    // As much as is looked at, one line over the other, and a scribble as long as a hand makes one.
    for count in [100, 500, 1_900] {
        let page = empty_page();
        let mut words = Vec::new();
        while words.len() < count {
            let line = (words.len() / 40) as f32;
            words.extend(write("nase heiter", vec2(20.0 + (17.0 * line) % 90.0, 30.0 + (7.0 * line) % 40.0), 3.5, &mut rng));
        }
        words.truncate(count);
        write_all(&page, &words, FAST, GLASS, &mut rng);
        let area = bounds(&words);
        let scribble = Scribble { w: area.width() + 3.0, h: area.height(), runs: 25, round: 0.3, ragged: 0.02, arc: 0.0, back: false };
        let id = add(
            &page,
            Brush::Fountain,
            &moved(&scribble.path(&mut rng), area.center()),
            Hand { speed: 1_500.0, ..FAST },
            GLASS,
            0,
            &mut rng,
        );
        let plan = page.scratch_plan(id, GLASS, None);
        let near = time_ms(30, || assert!(page.scratch_near(id, GLASS).0 >= plan.len()));
        let decide = time_ms(30, || assert_eq!(page.scratch_plan(id, GLASS, None).len(), plan.len()));
        let both = time_ms(30, || assert!(page.scratch_erase(id, &plan).0 == plan.len() && page.undo().is_some()));
        println!(
            "{} of {count} strokes in one place, {} samples: scratchNear {near:.3} ms, scratchPlan {decide:.2} ms, scratchErase and undo {both:.2} ms",
            plan.len(),
            page.scratch_near(id, GLASS).0
        );
    }
}

/// Writes `test-out/scratch.png`: one of every scene, the stroke red over the older ink. The
/// scratches are at the top.
#[test]
fn scratch_sheet() {
    const CELL: f32 = 46.0;
    const COLUMNS: usize = 8;
    let mut rng = Rng(2);
    let mut scenes = scratches(&mut rng);
    scenes.resize(COLUMNS * scenes.len().div_ceil(COLUMNS), Scene { name: "", older: Vec::new(), around: Vec::new(), stroke: Vec::new() });
    scenes.extend(drawings(&mut rng));
    let hand = Hand { speed: 100.0, rate: 240.0, jitter: 0.0 };
    let mut layers = [Contours::new(), Contours::new()];
    for (i, scene) in scenes.iter().enumerate().filter(|(_, scene)| !scene.stroke.is_empty()) {
        let cell = vec2((i % COLUMNS) as f32 + 0.5, (i / COLUMNS) as f32 + 0.5) * CELL;
        let shift = cell - bounds(std::slice::from_ref(&scene.stroke)).center();
        let older = scene.older.iter().map(|path| (0, path));
        for (layer, path) in older.chain([(1, &scene.stroke)]) {
            let path: Vec<Vec2> = path.iter().map(|p| *p + shift).collect();
            let outline = Stroke::new(stroke_data(1, Brush::Ballpoint, 0.35, hand.draw(&path, 1.0, &mut rng))).outline().clone();
            layers[layer].extend_from(&outline.contours, 0);
        }
    }
    let vp = viewport(Rect { l: 0.0, t: 0.0, r: CELL * COLUMNS as f32, b: CELL * scenes.len().div_ceil(COLUMNS) as f32 }, 4.0);
    let [older, strokes] = layers.map(|contours| {
        let mut pixels = vec![0u8; vp.byte_len()];
        fill_contours(&contours, 0xFF00_0000, &vp, &mut pixels).expect("fill");
        pixels
    });
    let shade = |pixels: &[u8]| f32::from(pixels[3]) / 255.0;
    let rgb: Vec<u8> = older
        .chunks_exact(4)
        .zip(strokes.chunks_exact(4))
        .flat_map(|(o, s)| [0.9, 0.2, 0.2].map(|c| (255.0 * ((1.0 - 0.75 * shade(o)) * (1.0 - 0.7 * shade(s)) + 0.7 * c * shade(s))) as u8))
        .collect();
    write_png("scratch.png", &vp, &rgb);
}
