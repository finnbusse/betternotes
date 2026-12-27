//! Scratching in and beside the graphs of the app: areas are shaded there, words are written on the
//! axes and scratched out again. Whatever the pen does, nothing of a graph, its axes, its crosses or
//! its sliders ever goes.

use super::corpus::*;
use super::tests::*;
use super::*;
use crate::geom::vec2;
use crate::model::{Element, StrokeData};
use crate::testutil::Rng;

/// Axes from -5 to 5 and -4 to 4 with one unit per centimetre and everything a graph can have.
const CM: f32 = 28.346_457;
const ORIGIN: Vec2 = Vec2 { x: 7.0 * CM, y: 5.0 * CM };

fn description(lines: &str) -> String {
    let (o, t) = (ORIGIN, CM);
    let area = [o.x - 5.0 * t - 5.0, o.y - 4.0 * t - 14.0, o.x + 5.0 * t + 14.0, o.y + 4.0 * t + 5.0];
    let [l, top, r, b] = area;
    format!("origin {} {}\nticks {t} {t}\nunits 1 1\narea {l} {top} {r} {b}\naxes ff1f1f1f 0.9\n{lines}", o.x, o.y)
}

const EVERYTHING: &str = "let a 0.5\ngraph ff1f1f1f 1.4 solid a*x^2-3\ngraph ff2563eb 1.4 solid x/2+1\ngraph ff1f1f1f 1.4 dashed sin(x)\n\
     slider ff1f1f1f 1.4 a -3 3 1 480 100\n";

/// Adds a plot an hour before [`NOW`] and returns the ids of its strokes.
fn plot(page: &Page, lines: &str) -> Vec<u64> {
    let before = ids(page).len();
    let (count, _) = page.add_plot(&description(lines), NOW - 3_600_000).expect("a plot");
    assert!(count > 20);
    ids(page).split_off(before)
}

/// A place of the plot in mm on the glass.
fn at(x: f32, y: f32) -> Vec2 {
    (ORIGIN + vec2(x, -y) * CM) * GLASS
}

fn stays(page: &Page, plot: &[u64], what: &str) {
    let left = ids(page);
    let gone = plot.iter().filter(|id| !left.contains(id)).count();
    assert_eq!(gone, 0, "{what}: {gone} strokes of the plot are gone");
}

/// Shading below a graph, above it, between two of them, a rectangle on the axis, with a word in it
/// or without.
#[test]
fn shading_at_a_graph_leaves_everything() {
    let mut rng = Rng(83);
    let rng = &mut rng;
    let parabola = |x: f32| 0.5 * x * x - 3.0;
    let line = |x: f32| 0.5 * x + 1.0;
    let zero = |_: f32| 0.0;
    let region = |low: &dyn Fn(f32) -> f32, high: &dyn Fn(f32) -> f32, from: f32, to: f32| -> Vec<Vec2> {
        let steps = |i: i32| from + (to - from) * i as f32 / 30.0;
        (0..=30).map(steps).map(|x| at(x, low(x))).chain((0..=30).rev().map(steps).map(|x| at(x, high(x)))).collect()
    };
    let areas = [
        ("below the axis", region(&parabola, &zero, -2.449, 2.449)),
        ("between the graphs", region(&parabola, &line, -2.372, 3.372)),
        ("below a line", region(&zero, &line, 0.0, 3.0)),
        ("below a part of a curve", region(&zero, &parabola, 2.5, 3.7)),
        ("a rectangle at the axes", region(&zero, &|_| 2.0, 0.0, 3.0)),
        ("a rectangle over the axis", region(&|_| -1.0, &|_| 1.0, 1.0, 4.0)),
        ("a strip over the numbers", region(&|_| -0.7, &|_| 0.0, -4.0, 4.0)),
    ];
    let mut shapes = 0;
    for round in 0..240 {
        let (what, area) = &areas[round % areas.len()];
        let page = empty_page();
        let mut all = plot(&page, EVERYTHING);
        if round % 3 == 0 {
            let word = write(["a", "2x", "a=5"][round / 3 % 3], Vec2::ZERO, rng.range(2.2, 3.6), rng);
            let by = area.iter().fold(Vec2::ZERO, |sum, p| sum + *p) * (1.0 / area.len() as f32) - bounds(&word).center();
            let word: Vec<Vec<Vec2>> = word.into_iter().map(|s| s.into_iter().map(|p| p + by).collect()).collect();
            all.extend(write_all(&page, &word, FAST, GLASS, rng));
        }
        let stroke = shading(area, rng.range(-1.6, 1.6), rng.range(0.6, 2.4), rng.range(0.0, 1.0), rng);
        let run = mean_run(&stroke);
        let hand = Hand { speed: rng.range(120.0, 450.0).min(15.0 * run), rate: 240.0, jitter: rng.range(0.0, 0.06) };
        let id = add(&page, Brush::Fountain, &stroke, hand, GLASS, 0, rng);
        shapes += usize::from(analyse(&page.view().stroke(id).expect("stroke").samples, GLASS).is_some());
        let (count, _) = page.scratch_out(id, GLASS);
        stays(&page, &all, what);
        assert_eq!(count, 0, "{what}");
    }
    assert!(shapes > 60, "only {shapes} strokes had the shape of a scratch");
}

fn around(middle: Vec2, w: f32, h: f32) -> Rect {
    Rect::from_corners(middle - vec2(0.5 * w, 0.5 * h), middle + vec2(0.5 * w, 0.5 * h))
}

/// A scratch right over the ink of a plot: numbers, ticks, names, crosses, the slider.
#[test]
fn a_scratch_takes_nothing_of_a_plot() {
    let mut rng = Rng(89);
    let rng = &mut rng;
    let lines = EVERYTHING.to_owned() + "mark ff1f1f1f 1.1 0; a*x^2-3\nname ff1f1f1f f a*x^2-3\n";
    let page = empty_page();
    let all = plot(&page, &lines);
    let places: Vec<Rect> = page.view().elements.iter().map(|e| e.bounds()).collect();
    for place in places {
        let mm = Rect { l: place.l * GLASS, t: place.t * GLASS, r: place.r * GLASS, b: place.b * GLASS };
        let area = around(mm.center(), mm.width().clamp(6.0, 40.0), mm.height().clamp(3.0, 12.0));
        for stroke in [scratch_over(area, rng), turned(&scratch_over(area, rng), 1.5)] {
            let id = add(&page, Brush::Fountain, &stroke, FAST, GLASS, 0, rng);
            assert_eq!(page.scratch_out(id, GLASS).0, 0);
            page.undo().expect("the scratch");
        }
    }
    stays(&page, &all, "a scratch over every stroke");
}

/// A note at the axis goes, the number and the tick it was written over stay. The same in a plot that
/// was pasted, and in one of which an eraser left only the axes with their ticks.
#[test]
fn a_word_on_the_axes_goes_without_them() {
    let mut rng = Rng(97);
    let rng = &mut rng;
    for kind in ["drawn", "pasted", "only its axes"] {
        let mut found = 0;
        for _ in 0..40 {
            let page = empty_page();
            plot(&page, EVERYTHING);
            match kind {
                "pasted" => {
                    page.select_ids(&ids(&page));
                    let clipboard = page.selection_copy();
                    page.mutate(|state| state.commit(Default::default()));
                    page.paste(&clipboard, ORIGIN, NOW - 60_000).expect("paste");
                }
                "only its axes" => page.mutate(|state| {
                    let axes = state.elements.iter().filter(|e| e.as_stroke().is_some_and(|s| s.shape.is_some())).cloned().collect();
                    state.commit(axes);
                }),
                _ => {}
            }
            let all = ids(&page);
            let size = rng.range(2.4, 3.4);
            let word = write("nase", at(2.7, -0.45) + vec2(0.0, rng.range(-1.5, 0.5)), size, rng);
            let below = write_all(&page, &word, FAST, GLASS, rng);
            let ink = bounds(&word);
            let small = Rect { l: ink.l, t: ink.b - 1.1 * size, r: ink.r, b: ink.b };
            let id = add(&page, Brush::Fountain, &scratch_over(small, rng), FAST, GLASS, 0, rng);
            let (count, _) = page.scratch_out(id, GLASS);
            stays(&page, &all, kind);
            assert!(count == 0 || count == below.len(), "{count} of {} strokes", below.len());
            found += usize::from(count > 0);
        }
        println!("{kind}: {found} of 40");
        assert!(found >= 30, "{kind}: {found} of 40 words scratched out");
    }
}

/// Lines a pupil has drawn with the shape tool or held into shape can still go, but not when they came
/// with others at once: then they are a drawing that was pasted.
#[test]
fn ticks_are_known_by_the_ink_that_came_with_them() {
    let mut rng = Rng(101);
    let rng = &mut rng;
    for (together, goes) in [(false, 5), (true, 4)] {
        let page = empty_page();
        let word = write("nase", vec2(60.0, 60.0), 3.0, rng);
        write_all(&page, &word, FAST, GLASS, rng);
        let ink = bounds(&word);
        let line = |y: f32| {
            crate::shapes::line_shape(crate::model::ShapeKind::Line, vec2(ink.l, y) * (1.0 / GLASS), vec2(ink.l + 4.0, y) * (1.0 / GLASS))
        };
        for (y, age) in [(ink.center().y, 9_000), (ink.b + 60.0, if together { 9_000 } else { 8_000 })] {
            let shape = line(y);
            page.mutate(|state| {
                let id = state.alloc_id();
                let samples = crate::shapes::shape_samples(&shape);
                let data = StrokeData {
                    created_ms: NOW - age,
                    shape: Some(shape),
                    ..crate::testutil::stroke_data(id, Brush::Shape, 1.0, samples)
                };
                let mut elements = state.elements.clone();
                elements.push_back(std::sync::Arc::new(Element::Stroke(Stroke::new(data))));
                state.commit(elements);
            });
        }
        let id = add(&page, Brush::Fountain, &scratch_over(ink, rng), FAST, GLASS, 0, rng);
        assert_eq!(page.scratch_out(id, GLASS).0, goes, "together: {together}");
    }
}
