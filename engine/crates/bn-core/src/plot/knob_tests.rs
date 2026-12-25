//! Sliders on a page are found, pulled, moved, copied and rubbed out.

use super::knobs::Knob;
use super::letters::Parameter;
use super::link::{is_linked, Link};
use super::memory;
use super::slider::CM;
use super::spec::Key;
use super::tests::{frame, usual, AXES};
use super::*;
use crate::erase::{EraseMode, EraseSession};
use crate::geom::{vec2, Vec2};
use crate::model::{kind, Brush, Sample, StrokeData};
use crate::testutil::{open_page, stored, stroke_data, Rng};

/// A parabola with two letters, and its sliders right of it.
const PARABOLA: &str = "let a 1.5\nlet b -3\ngraph ff1f1f1f 1.4 solid a*x^2+b\nmark ff1f1f1f 1.1 0; a*x^2+b\nname ff1f1f1f f a*x^2+b\n";
const SLIDERS: &str = "slider ff1f1f1f 1.4 a -3 3 1 480 100\nslider ff1f1f1f 1.4 b -3 3 1 480 142.52\n";
const REACH: f64 = 10.0;

fn plot(lines: &str) -> String {
    usual() + AXES + lines
}

fn page_with(name: &str, description: &str) -> Arc<Page> {
    let page = open_page(name);
    page.add_plot(description, 1).expect("plot");
    page
}

fn usual_page(name: &str) -> Arc<Page> {
    page_with(name, &plot(&(PARABOLA.to_owned() + SLIDERS)))
}

fn letter(symbol: char) -> Parameter {
    Parameter::named(symbol).expect("a letter")
}

fn knobs(page: &Page) -> Vec<Knob> {
    page.view().knobs().to_vec()
}

/// The one slider of a letter.
#[track_caller]
fn knob(page: &Page, symbol: char) -> Knob {
    let all: Vec<Knob> = knobs(page).into_iter().filter(|knob| knob.slider.letter == letter(symbol)).collect();
    assert_eq!(all.len(), 1, "sliders of {symbol}");
    all[0].clone()
}

fn centre(knob: &Knob) -> Vec2 {
    let numbers = knob.to_array();
    vec2(numbers[2], numbers[3])
}

/// A place on name and value.
fn name(knob: &Knob) -> Vec2 {
    let numbers = knob.to_array();
    vec2(0.5 * (numbers[6] + numbers[8]), 0.5 * (numbers[7] + numbers[9]))
}

fn ids(page: &Page, knob: &Knob) -> Vec<u64> {
    knob.strokes.iter().map(|(i, _)| page.view().elements[*i].id()).collect()
}

fn ids_of(page: &Page, knob: &Knob, wanted: impl Fn(Key) -> bool) -> Vec<u64> {
    knob.strokes.iter().filter(|(_, key)| wanted(*key)).map(|(i, _)| page.view().elements[*i].id()).collect()
}

/// Everything on the page that is no part of a slider.
fn graph_ids(page: &Page) -> Vec<u64> {
    page.view().elements.iter().filter(|e| !e.as_stroke().is_some_and(|s| is_linked(s.data()))).map(|e| e.id()).collect()
}

fn slider_ids(page: &Page) -> Vec<u64> {
    page.view().elements.iter().filter(|e| e.as_stroke().is_some_and(|s| is_linked(s.data()))).map(|e| e.id()).collect()
}

fn opened(page: &Page, place: Vec2) -> String {
    page.plot_at(Some(place), REACH).expect("a plot").0
}

/// Asserts that every ring opens the plot of which it is: one with this value and this slider.
#[track_caller]
fn assert_rings_open(page: &Page) {
    for knob in knobs(page) {
        let text = opened(page, centre(&knob));
        let (symbol, spec) = (knob.slider.letter.symbol(), Spec::parse(&text).expect("a plot"));
        assert!(text.lines().any(|line| line == format!("let {symbol} {}", knob.value)), "{symbol} = {}\n{text}", knob.value);
        let is_it = |slider: &super::slider::Slider| slider.letter == knob.slider.letter && slider.origin.distance(knob.slider.origin) < 0.02;
        assert!(spec.sliders.iter().any(is_it), "{:?}\n{text}", knob.slider.origin);
    }
}

/// Lets a letter of the plot at a place stand for something else.
fn change(page: &Page, place: Vec2, symbol: char, value: &str) -> (usize, Rect) {
    let text = opened(page, place);
    let start = format!("let {symbol} ");
    assert!(text.lines().any(|line| line.starts_with(&start)), "{text}");
    let changed: String = text.lines().map(|line| if line.starts_with(&start) { format!("{start}{value}\n") } else { format!("{line}\n") }).collect();
    page.lift_plot(Some(place), REACH).expect("lifted");
    page.replace_plot(&changed, 9).expect("replaced")
}

fn pull(page: &Page, symbol: char, value: &str) -> (usize, Rect) {
    change(page, centre(&knob(page, symbol)), symbol, value)
}

fn transform(page: &Page, ids: &[u64], m: [f32; 6]) {
    page.select_ids(ids);
    page.selection_transform(&Affine::from_array(m)).expect("transformed");
    page.selection_clear();
}

fn duplicate(page: &Page, ids: &[u64], dx: f32, dy: f32) {
    page.select_ids(ids);
    page.selection_duplicate(dx, dy).expect("a copy");
    page.selection_clear();
}

fn delete(page: &Page, ids: &[u64]) {
    page.select_ids(ids);
    page.selection_delete();
}

fn erase(page: &Arc<Page>, radius: f32, points: &[Vec2]) {
    let mut eraser = EraseSession::new(page.clone(), EraseMode::Pixel, radius, kind::ALL).expect("an eraser");
    let points: Vec<f32> = points.iter().flat_map(|p| [p.x, p.y]).collect();
    eraser.move_to(&points, points.len() / 2).expect("erased");
    eraser.end();
}

fn data(page: &Page) -> Vec<StrokeData> {
    page.view().elements.iter().filter_map(|e| e.as_stroke()).map(|s| s.data().clone()).collect()
}

/// The elements of a page as they look: without the times of the points, and without ids.
fn looks(page: &Page) -> Vec<StrokeData> {
    let still = |sample: &Sample| {
        let (x, y, pressure, tilt, _) = sample.to_lattice();
        Sample::from_lattice(x, y, pressure, tilt, 0)
    };
    data(page).into_iter().map(|stroke| StrokeData { id: 0, created_ms: 0, samples: stroke.samples.iter().map(still).collect(), ..stroke }).collect()
}

/// Asserts that the page shows nothing but this plot, each line where it is drawn new.
#[track_caller]
fn assert_shows(page: &Page, description: &str) {
    let drawn = strokes(&Spec::parse(description).expect("a plot")).expect("strokes");
    let there = data(page);
    let middle = |stroke: &StrokeData| stroke.path_bounds().center();
    let look = |stroke: &StrokeData| (stroke.argb, (stroke.width * 100.0).round() as i32, stroke.shape.is_some());
    for (from, to, what) in [(&drawn, &there, "is not on the page"), (&there, &drawn, "is on the page")] {
        for stroke in from {
            let is_it = |other: &StrokeData| look(other) == look(stroke) && middle(other).distance(middle(stroke)) < 0.05;
            assert!(to.iter().any(is_it), "{:?} {what}\n{description}", stroke.path_bounds());
        }
    }
    assert_eq!(drawn.len(), there.len(), "{description}");
}

#[test]
fn rings_are_found_with_their_places_and_values() {
    let page = open_page("knob-empty");
    assert!(page.view().plot_knobs().is_empty());
    page.add_plot(&plot("graph ff1f1f1f 1.4 solid x^2\n"), 1).expect("plot");
    assert!(page.view().plot_knobs().is_empty(), "a plot without letters");

    let page = usual_page("knob-found");
    let numbers = page.view().plot_knobs();
    assert_eq!(numbers.len(), 22);
    let close = |got: &[f32], expected: &[f64]| got.iter().zip(expected).all(|(a, b)| (f64::from(*a) - b).abs() < 0.01);
    assert!(close(&numbers[..6], &[97.0, 1.5, 480.0 + 1.5 * CM, 100.0, 5.0, CM]), "{numbers:?}");
    assert!(close(&numbers[11..17], &[98.0, -3.0, 480.0 - 3.0 * CM, 142.52, 5.0, CM]), "{numbers:?}");
    assert_eq!([numbers[10], numbers[21]], [1.0, 1.0]);
    // The box around "a = 1,5" with its lines: x-height to comma, and where the slider begins.
    assert!(close(&numbers[6..8], &[480.0 - 3.0 * CM - 0.55, 100.0 - 10.0 - 8.15 - 0.55]), "{numbers:?}");
    assert!(numbers[8] > numbers[6] + 20.0 && numbers[8] < numbers[6] + 45.0 && numbers[9] > 90.0 && numbers[9] < 93.0, "{numbers:?}");

    // Both the knob and the name open the plot, the line and the space beside it do not.
    let (a, b) = (knob(&page, 'a'), knob(&page, 'b'));
    let text = opened(&page, centre(&a));
    for place in [name(&a), centre(&b), name(&b), centre(&a) + vec2(0.0, 4.95), vec2(7.0 * CM as f32, 8.0 * CM as f32)] {
        assert_eq!(opened(&page, place), text, "{place:?}");
    }
    for place in [centre(&a) + vec2(0.0, 6.0), vec2(480.0, 100.0), vec2(480.0, 112.0)] {
        assert!(page.plot_at(Some(place), REACH).is_none(), "{place:?}");
    }
    for line in ["let a 1.5", "let b -3", "graph ff1f1f1f 1.4 solid a*x^2+b"] {
        assert!(text.lines().any(|other| other == line), "{line} in\n{text}");
    }
    assert!(!text.contains("without") && !text.contains("gap"), "{text}");
    assert!(text.contains("slider ff1f1f1f 1.4 a -3 3 1 480.0") && text.contains("slider ff1f1f1f 1.4 b -3 3 1 480.0"), "{text}");
    assert_shows(&page, &text);
    assert!(read_axes(&page.view()).is_none());
    page.select_all(kind::ALL);
    assert_eq!(read_axes(&page.view()).map(|axes| (axes.functions, axes.unit_x)), Some((1, Some(1.0))), "sliders are no graphs");
}

#[test]
fn a_ring_is_pulled_days_later() {
    let page = usual_page("knob-pulled");
    page.save().expect("saved");
    let page = Page::open(page.path()).expect("open");
    let (before, was) = (stored(&page.view().elements), looks(&page));
    let ticks: Vec<u64> = ids_of(&page, &knob(&page, 'a'), |key| matches!(key, Key::Notch(..) | Key::NotchNumber(..)));

    // Held and let go where it was: nothing has happened.
    let place = centre(&knob(&page, 'a'));
    let text = opened(&page, place);
    page.lift_plot(Some(place), REACH).expect("lifted");
    let lifted = page.view().lifted.clone();
    assert_eq!(lifted.len(), page.view().elements.len(), "all sliders are lifted with the plot");
    page.drop_plot();
    page.lift_plot(Some(place), REACH).expect("lifted");
    assert_eq!(page.replace_plot(&text, 9).expect("replaced").0, 0);
    assert!(!page.can_undo() && stored(&page.view().elements) == before);

    let (count, dirty) = pull(&page, 'a', "-0.5");
    assert_eq!(count, page.view().elements.len());
    assert!(dirty.contains(place) && dirty.contains(vec2(480.0 - 0.5 * CM as f32, 100.0)), "{dirty:?}");
    let a = knob(&page, 'a');
    assert_eq!((a.value, centre(&a).x), (-0.5, 480.0 - 0.5 * CM as f32));
    let text = opened(&page, centre(&a));
    assert_shows(&page, &text);
    assert!(text.contains("let a -0.5\nlet b -3\n"), "{text}");
    // Ticks and numbers keep their ink.
    let now: Vec<u64> = ids_of(&page, &a, |key| matches!(key, Key::Notch(..) | Key::NotchNumber(..)));
    assert_eq!(now, ticks);
    let after = looks(&page);

    // One step back and forth, and the ring can be pulled in between.
    page.undo().expect("undone");
    assert!(!page.can_undo());
    assert_eq!(stored(&page.view().elements), before);
    assert_eq!(knob(&page, 'a').value, 1.5);
    page.redo().expect("redone");
    assert!(looks(&page) == after && after != was);
    assert_eq!(knob(&page, 'a').value, -0.5);

    // Everything but the knob and the value has the ink it had from the beginning.
    let rest = |page: &Page| ids_of(page, &knob(page, 'a'), |key| !matches!(key, Key::Ring(_) | Key::Value(_)));
    let ink = rest(&page);
    for value in ["2", "2.3", "-3", "0"] {
        pull(&page, 'a', value);
        assert_eq!(rest(&page), ink);
        assert_shows(&page, &opened(&page, centre(&knob(&page, 'a'))));
    }
    pull(&page, 'a', "2.3");
    // A crash loses nothing: what was logged and saved opens the same way.
    page.save().expect("saved");
    let page = Page::open(page.path()).expect("open");
    assert_eq!(knob(&page, 'a').value, 2.3);
}

#[test]
fn a_value_is_typed_and_the_line_grows() {
    let page = usual_page("knob-typed");
    let place = name(&knob(&page, 'a'));
    let text = opened(&page, place).replace("let a 1.5", "let a 4.25").replace("a -3 3 1 ", "a -3 5 1 ");
    page.lift_plot(Some(place), REACH).expect("lifted");
    page.replace_plot(&text, 3).expect("replaced");
    let a = knob(&page, 'a');
    assert_eq!((a.value, a.slider.to), (4.25, 5));
    assert_shows(&page, &text);
    // A tick may stand for something else.
    let text = opened(&page, name(&a)).replace("let a 4.25", "let a 47").replace("a -3 5 1 ", "a -3 3 20 ");
    page.lift_plot(Some(centre(&a)), REACH).expect("lifted");
    page.replace_plot(&text, 3).expect("replaced");
    let numbers = knob(&page, 'a').to_array();
    assert!((numbers[5] - CM as f32 / 20.0).abs() < 1e-4 && (numbers[2] - (480.0 + 47.0 / 20.0 * CM as f32)).abs() < 0.01, "{numbers:?}");
    assert_shows(&page, &text);
}

#[test]
fn every_value_that_can_be_typed_has_a_line() {
    // What a tick is for some values, and the ends of the line.
    for (value, unit, from, to, ends) in [
        ("1.25", "1", -3, 3, ["-3", "3"]),
        ("0.3", "1", -3, 3, ["-3", "3"]),
        ("0.02", "0.01", -3, 3, ["-0,03", "0,03"]),
        ("0.001", "0.001", -3, 3, ["-0,003", "0,003"]),
        ("-0.0029", "0.001", -3, 3, ["-0,003", "0,003"]),
        ("7", "1", -3, 7, ["-3", "7"]),
        ("7", "5", -3, 3, ["-15", "15"]),
        ("50", "20", -3, 3, ["-60", "60"]),
        ("1000", "500", -3, 3, ["-1500", "1500"]),
        ("9999", "5000", -3, 3, ["-15000", "15000"]),
        ("-9999", "5000", -3, 3, ["-15000", "15000"]),
        ("9999.9999", "5000", 0, 6, ["0", "30000"]),
        ("-5.9999", "1", -6, 0, ["-6", "0"]),
    ] {
        let page = page_with("knob-range", &plot(&format!("let k {value}\ngraph ff1f1f1f 1.4 solid k*x\nslider ff1f1f1f 1.4 k {from} {to} {unit} 480 100\n")));
        let found = knob(&page, 'k');
        let number: f64 = value.parse().expect("a number");
        assert_eq!(found.value, number, "{value}");
        let place = 480.0 + number / unit.parse::<f64>().expect("a number") * CM;
        assert!((f64::from(centre(&found).x) - place).abs() < 0.01, "{value}: {:?}", centre(&found));
        let text = opened(&page, centre(&found));
        assert!(text.contains(&format!("let k {value}\n")) && text.contains(&format!(" k {from} {to} {unit} 480.0")), "{text}");
        assert_shows(&page, &text);
        let scale = super::axes::Scale::new(found.slider.unit).expect("a scale");
        assert_eq!([from, to].map(|k| scale.label(k, ',').expect("a number")), ends, "{value}");
    }
}

#[test]
fn letters_come_and_go() {
    let page = page_with("knob-letters", &plot("graph ff1f1f1f 1.4 solid x^2\n"));
    let place = vec2(7.0 * CM as f32, 5.0 * CM as f32);
    let text = opened(&page, place).replace("graph ff1f1f1f 1.4 solid x^2", "let a 1\ngraph ff1f1f1f 1.4 solid a*x^2") + "slider ff1f1f1f 1.4 a -3 3 1 480 100\n";
    page.lift_plot(Some(place), REACH).expect("lifted");
    let before = page.view().elements.len();
    assert!(page.replace_plot(&text, 3).expect("replaced").0 > before, "the same curve, but it means something else");
    assert_shows(&page, &text);
    assert_eq!(knob(&page, 'a').value, 1.0);
    // Without the letter its slider goes in the same step.
    let place = centre(&knob(&page, 'a'));
    let text: String = opened(&page, place).lines().filter(|line| !line.starts_with("let") && !line.starts_with("slider")).map(|line| line.replace("a*", "2") + "\n").collect();
    page.lift_plot(Some(place), REACH).expect("lifted");
    page.replace_plot(&text, 3).expect("replaced");
    assert!(knobs(&page).is_empty() && slider_ids(&page).is_empty());
    assert_shows(&page, &text);
    page.undo().expect("undone");
    assert_eq!(knob(&page, 'a').value, 1.0);
}

#[test]
fn moved_alone_or_together_they_belong_together() {
    for (i, which) in ["both", "graph", "slider"].into_iter().enumerate() {
        let page = usual_page(&format!("knob-moved-{i}"));
        let ids = match which {
            "both" => page.view().elements.iter().map(|e| e.id()).collect(),
            "graph" => graph_ids(&page),
            _ => ids(&page, &knob(&page, 'a')),
        };
        let was = centre(&knob(&page, 'a'));
        transform(&page, &ids, [1.0, 0.0, 0.0, 1.0, 50.37, 222.21]);
        let a = knob(&page, 'a');
        let moved = if which == "graph" { vec2(0.0, 0.0) } else { vec2(50.37, 222.21) };
        assert!(centre(&a).distance(was + moved) < 0.01 && a.is_whole, "{which}");
        pull(&page, 'a', "0.5");
        let text = opened(&page, centre(&knob(&page, 'a')));
        assert!(!text.contains("without") && !text.contains("gap") && !text.contains("stretch"), "{which}: {text}");
        assert_shows(&page, &text);
        assert_eq!([knob(&page, 'a').value, knob(&page, 'b').value], [0.5, -3.0]);
    }
}

#[test]
fn a_scaled_slider_or_graph_works() {
    for (i, (which, m)) in [
        ("both", [0.7, 0.0, 0.0, 0.7, 20.0, 30.0]),
        ("both", [1.6, 0.0, 0.0, 1.6, -200.0, 0.0]),
        ("both", [0.8, 0.0, 0.0, 1.3, 0.0, 0.0]),
        ("slider", [0.6, 0.0, 0.0, 0.6, 200.0, 40.0]),
        ("slider", [2.0, 0.0, 0.0, 1.0, -480.0, 0.0]),
        ("graph", [0.5, 0.0, 0.0, 0.5, 0.0, 0.0]),
    ]
    .into_iter()
    .enumerate()
    {
        let page = usual_page(&format!("knob-scaled-{i}"));
        let ids = match which {
            "both" => page.view().elements.iter().map(|e| e.id()).collect(),
            "graph" => graph_ids(&page),
            _ => ids(&page, &knob(&page, 'a')),
        };
        let was = centre(&knob(&page, 'a'));
        transform(&page, &ids, m);
        let there = if which == "graph" { was } else { Affine::from_array(m).apply(was) };
        for value in [1.5, -2.0, 0.7] {
            assert_eq!(knobs(&page).len(), 2, "{which} {m:?} {value}");
            let a = knob(&page, 'a');
            let numbers = a.to_array();
            let per_unit = if which == "graph" { CM as f32 } else { m[0] * CM as f32 };
            assert!((numbers[5] - per_unit).abs() < 0.01, "{which} {m:?}: {numbers:?}");
            let expected = there + vec2((numbers[1] - 1.5) * per_unit, 0.0);
            assert!(centre(&a).distance(expected) < 0.05 && a.is_whole, "{which} {m:?}: {numbers:?} beside {expected:?}");
            let text = opened(&page, centre(&a));
            assert!(!text.contains("without") && !text.contains("gap"), "{which} {m:?}: {text}");
            assert_shows(&page, &text);
            pull(&page, 'a', &value.to_string());
        }
        assert_eq!(knob(&page, 'a').value, 0.7f64);
        assert_shows(&page, &opened(&page, centre(&knob(&page, 'b'))));
    }
}

#[test]
fn turned_or_mirrored_it_is_ordinary_ink() {
    let (sin, cos) = 0.2f32.sin_cos();
    for (i, m) in [[cos, sin, -sin, cos, 100.0, 0.0], [0.0, 1.0, -1.0, 0.0, 500.0, 0.0], [-1.0, 0.0, 0.0, 1.0, 900.0, 0.0], [1.0, 0.0, 0.0, -1.0, 0.0, 300.0], [-1.0, 0.0, 0.0, -1.0, 900.0, 300.0]]
        .into_iter()
        .enumerate()
    {
        let page = usual_page(&format!("knob-turned-{i}"));
        transform(&page, &ids(&page, &knob(&page, 'a')), m);
        let left: Vec<char> = knobs(&page).iter().map(|knob| knob.slider.letter.symbol()).collect();
        assert_eq!(left, ['b'], "{m:?}");
        // The graph and the other slider go on, the ink stays.
        let count = page.view().elements.len();
        pull(&page, 'b', "1.5");
        let text = opened(&page, centre(&knob(&page, 'b')));
        assert!(text.contains("let a 1.5\n") && text.contains("\nwithout a slider\n"), "{text}");
        assert!(page.view().elements.len().abs_diff(count) <= 3, "nothing is lost");
        // The whole plot turned: none of it can be pulled.
        let page = usual_page(&format!("knob-turned-all-{i}"));
        transform(&page, &page.view().elements.iter().map(|e| e.id()).collect::<Vec<_>>(), m);
        assert!(knobs(&page).is_empty(), "{m:?}");
    }
}

#[test]
fn copies_belong_to_their_own_plots() {
    // The graph alone: the copy keeps the value and has no slider.
    let page = usual_page("knob-copy-graph");
    duplicate(&page, &graph_ids(&page), 0.0, 300.0);
    let vertex = vec2(7.0 * CM as f32, 8.0 * CM as f32);
    assert_eq!(knobs(&page).len(), 2);
    let (one, other) = (opened(&page, vertex), opened(&page, vertex + vec2(0.0, 300.0)));
    assert!(!one.contains("without") && other.contains("let a 1.5\nlet b -3\n") && other.contains("without a slider\nwithout b slider\n"), "{other}");
    pull(&page, 'a', "0.5");
    assert_eq!(opened(&page, vertex + vec2(0.0, 300.0)), other, "one never moves the other");
    // Also when the first one has been moved, so that the text says nothing about it.
    let page = usual_page("knob-copy-graph-moved");
    transform(&page, &slider_ids(&page), [1.0, 0.0, 0.0, 1.0, 0.0, 150.0]);
    duplicate(&page, &graph_ids(&page), 0.0, 300.0);
    assert!(!opened(&page, vertex).contains("without") && opened(&page, vertex + vec2(0.0, 300.0)).contains("without a slider\nwithout b slider\n"));

    // The slider alone: the first one works, the copy is ink.
    for moved in [0.0, 60.0] {
        let page = usual_page("knob-copy-slider");
        transform(&page, &slider_ids(&page), [1.0, 0.0, 0.0, 1.0, moved, 0.0]);
        let was = centre(&knob(&page, 'a'));
        duplicate(&page, &ids(&page, &knob(&page, 'a')), 0.0, 200.0);
        assert_eq!(centre(&knob(&page, 'a')), was);
        assert!(page.plot_at(Some(was + vec2(0.0, 200.0)), REACH).is_none());
        let count = page.view().elements.len();
        pull(&page, 'a', "0.5");
        assert_eq!(page.view().elements.len(), count, "the copy stays as it is");
    }

    // Both, twice on one page: each pair by itself, also after they have been moved.
    let page = usual_page("knob-copy-both");
    let all: Vec<u64> = page.view().elements.iter().map(|e| e.id()).collect();
    transform(&page, &ids(&page, &knob(&page, 'a')), [1.0, 0.0, 0.0, 1.0, 13.0, 5.0]);
    duplicate(&page, &all, 0.0, 300.0);
    duplicate(&page, &all, 600.0, 10.0);
    assert_eq!(knobs(&page).len(), 6);
    let rings: Vec<Vec2> = knobs(&page).iter().filter(|knob| knob.slider.letter == letter('a')).map(centre).collect();
    let ways = [vec2(0.0, 0.0), vec2(0.0, 300.0), vec2(600.0, 10.0)];
    for (i, value) in [(1, "0.5"), (0, "-1"), (2, "2.5")] {
        assert!(rings[i].distance(rings[0] + ways[i]) < 0.01);
        change(&page, rings[i], 'a', value);
    }
    for (i, value) in [(0, "let a -1\n"), (1, "let a 0.5\n"), (2, "let a 2.5\n")] {
        let text = opened(&page, vertex + ways[i]);
        assert!(text.contains(value), "{text}");
    }

    // Copies made together belong together also when the graph does not lie below its slider any more: it
    // was cut and put in again, or brought to the front.
    for way in ["cut", "front"] {
        let page = usual_page("knob-copy-above");
        page.select_ids(&graph_ids(&page));
        if way == "cut" {
            let clipboard = page.selection_copy();
            page.selection_delete();
            page.paste(&clipboard, vec2(7.0 * CM as f32, 5.0 * CM as f32 + 300.0), 2).expect("pasted");
        } else {
            page.selection_reorder(true);
            page.selection_transform(&Affine::translation(0.0, 300.0)).expect("moved");
        }
        page.selection_clear();
        let place = opened(&page, centre(&knob(&page, 'a'))).lines().find(|line| line.starts_with("origin")).map(str::to_owned);
        // The slider alone: the first one works.
        let was = centre(&knob(&page, 'a'));
        duplicate(&page, &ids(&page, &knob(&page, 'a')), 30.0, 100.0);
        assert_eq!(centre(&knob(&page, 'a')), was, "{way}");
        page.undo().expect("undone");
        duplicate(&page, &page.view().elements.iter().map(|e| e.id()).collect::<Vec<_>>(), 700.0, 0.0);
        assert_eq!(knobs(&page).len(), 4);
        for (x, is_same) in [(0.0, true), (700.0, false)] {
            let text = opened(&page, was + vec2(x, 0.0));
            assert_eq!(text.lines().find(|line| line.starts_with("origin")).map(str::to_owned) == place, is_same, "{way}, {x}: {text}");
        }
        assert_rings_open(&page);
    }

    // On another page the pair works, the slider alone does not.
    let page_b = open_page("knob-copy-page");
    page_b.copy_elements(&page, &slider_ids(&page)[..40], &Affine::IDENTITY).expect("copied");
    assert!(knobs(&page_b).is_empty());
    let page_b = open_page("knob-copy-page-both");
    page_b.copy_elements(&page, &page.view().elements.iter().map(|e| e.id()).collect::<Vec<_>>(), &Affine::translation(3.0, 4.0)).expect("copied");
    assert_eq!(knobs(&page_b).len(), 6);
}

#[test]
fn a_copy_exactly_on_top_is_another_one() {
    let page = usual_page("knob-on-top");
    let count = page.view().elements.len();
    duplicate(&page, &page.view().elements.iter().map(|e| e.id()).collect::<Vec<_>>(), 0.0, 0.0);
    let all = knobs(&page);
    assert_eq!(all.iter().map(|knob| knob.strokes.len()).sum::<usize>(), slider_ids(&page).len());
    let place = centre(&all[0]);
    page.lift_plot(Some(place), REACH).expect("lifted");
    assert_eq!(page.view().lifted.len(), count);
    page.drop_plot();
    change(&page, place, 'a', "0.5");
    let mut values: Vec<f64> = knobs(&page).iter().filter(|knob| knob.slider.letter == letter('a')).map(|knob| knob.value).collect();
    values.sort_by(f64::total_cmp);
    assert_eq!(values, [0.5, 1.5]);
}

#[test]
fn a_copy_of_the_slider_exactly_on_it_stays() {
    let page = usual_page("knob-slider-on-top");
    duplicate(&page, &ids(&page, &knob(&page, 'a')), 0.0, 0.0);
    let count = page.view().elements.len();
    let looked = slider_ids(&page).len();
    for value in ["0.5", "2.5", "-1.5", "1.5"] {
        pull(&page, 'a', value);
        assert_eq!((page.view().elements.len(), slider_ids(&page).len()), (count + usize::from(value.starts_with('-')), looked + usize::from(value.starts_with('-'))), "{value}");
    }
}

/// A plot as large as the usual one, so much farther to the right and down.
fn plot_beside(way: Vec2, lines: &str) -> String {
    let cm = CM as f32;
    frame(vec2(7.0 * cm, 5.0 * cm) + way, vec2(cm, cm), "1 1", [6.0, 4.0, 6.0, 4.0]) + AXES + lines
}

#[test]
fn a_ring_opens_no_other_plot_of_the_same_size() {
    // Both reach into each other, so there is ink of the one around the axes of the other.
    for way in [vec2(0.0, 215.0), vec2(0.0, 150.0), vec2(-300.0, 0.0), vec2(-90.0, 100.0), vec2(0.0, 0.0), vec2(CM as f32, 0.0)] {
        let page = usual_page("knob-same-size");
        let line = format!("let a 0.5\ngraph ff1f1f1f 1.4 solid a*x-1\nslider ff1f1f1f 1.4 a -3 3 1 {} {}\n", 480.0 + way.x, 600.0 + way.y);
        page.add_plot(&plot_beside(way, &line), 2).expect("plot");
        assert_eq!(knobs(&page).len(), 3, "{way:?}");
        assert_rings_open(&page);

        // The slider alone is copied: the copy belongs to neither of them.
        let slider = ids(&page, knobs(&page).iter().find(|knob| knob.value == 1.5).expect("a slider"));
        duplicate(&page, &slider, 0.0, 700.0);
        assert_eq!(knobs(&page).len(), 3, "{way:?}");
        assert_rings_open(&page);
        page.undo().expect("undone");

        // The upper axis of the first one is cut, and its sliders are ordinary ink. When both lie on each
        // other, there are other axes in the same place.
        if way != vec2(0.0, 0.0) {
            let top = 5.0 * CM as f32 - 3.9 * CM as f32;
            erase(&page, 1.0, &[vec2(7.0 * CM as f32 - 5.0, top), vec2(7.0 * CM as f32 + 5.0, top)]);
            assert_eq!(knobs(&page).iter().map(|knob| knob.value).collect::<Vec<_>>(), [0.5], "{way:?}");
            assert_rings_open(&page);
        }
    }
}

#[test]
fn a_pull_takes_nothing_of_another_plot() {
    // The minus of a number of the one graph lies on the curve of the other.
    let own = "origin 255 619\nticks 28.34 28.34\nunits 0.5 2\narea 164.98 519.98 354.02 680.68\naxes ff1f1f1f 0.9\nlet a -1.5\nlet b 5\n\
        graph ff1f1f1f 1.4 solid a*x^(2)+b\nmark ff1f1f1f 1.1 0; a*x^(2)+b\nname ff1f1f1f f a*x^(2)+b\nslider ff1f1f1f 1.4 b 0 6 5 380 777\n";
    for (x, y) in [(302.0, 499.0), (324.0, 525.0)] {
        let other = format!(
            "origin {x} {y}\nticks 28.34 28.34\nunits 1.5707963267948966 1\narea {} {} {} {}\naxes ff1f1f1f 0.9\nlet a -0.029\nlet b -0.009\nlet c 0.7\n\
             graph ff2563eb 1.4 solid a*sin(b*x)+c\nname ff2563eb f a*sin(b*x)+c\nslider ff1f1f1f 1.4 a -3 3 0.01 565 477\n",
            x - 146.7, y - 99.02, x + 155.7, y + 61.68
        );
        for texts in [[own, &other], [&other, own]] {
            let page = open_page("knob-overlap");
            page.add_plot(texts[0], 1).expect("plot");
            let first = page.view().elements.len();
            page.add_plot(texts[1], 2).expect("plot");
            let all: Vec<u64> = page.view().elements.iter().map(|e| e.id()).collect();
            let others = if texts[0] == own { &all[first..] } else { &all[..first] };
            for value in ["22.5", "10", "5"] {
                pull(&page, 'b', value);
                let now: Vec<u64> = page.view().elements.iter().map(|e| e.id()).collect();
                assert!(others.iter().all(|id| now.contains(id)), "b = {value} at {x} {y}");
                let text = opened(&page, centre(&knob(&page, 'b')));
                assert!(text.contains("graph ff1f1f1f 1.4 solid a*x^(2)+b\n") && !text.contains("without"), "{text}");
            }
        }
    }
}

#[test]
fn a_recoloured_slider_keeps_its_colour() {
    let page = usual_page("knob-colour");
    page.select_ids(&ids(&page, &knob(&page, 'a')));
    page.selection_set_color(0xFFD9_483B);
    page.selection_clear();
    pull(&page, 'a', "0.5");
    let text = opened(&page, centre(&knob(&page, 'a')));
    assert!(text.contains("slider ffd9483b 1.4 a") && text.contains("slider ff1f1f1f 1.4 b"), "{text}");
    assert_shows(&page, &text);
    // One number in another colour keeps it, the ring has that of most of the ink.
    let page = usual_page("knob-colour-one");
    page.select_ids(&ids_of(&page, &knob(&page, 'a'), |key| key == Key::NotchNumber(letter('a'), 3)));
    page.selection_set_color(0xFFD9_483B);
    page.selection_clear();
    pull(&page, 'a', "0.5");
    let colour = |argb: u32| data(&page).iter().filter(|stroke| stroke.argb == argb).count();
    assert!(colour(0xFFD9_483B) == 1 && knob(&page, 'a').slider.ink.argb == 0xFF1F_1F1F);
}

#[test]
fn what_is_rubbed_out_of_a_slider_stays_gone() {
    let a = letter('a');
    let page = usual_page("knob-rubbed");
    let gone = |key: Key| matches!(key, Key::Notch(_, -3 | 0 | 1) | Key::NotchNumber(_, 0) | Key::Value(_));
    delete(&page, &ids_of(&page, &knob(&page, 'a'), gone));
    // Two pieces of the line: in the middle, and beside the knob, which is cut by the first try.
    let on_line = |tick: f64| vec2((480.0 + tick * CM) as f32, 100.0);
    erase(&page, 0.8, &[on_line(-1.8), on_line(-1.2)]);
    erase(&page, 0.8, &[on_line(0.8), on_line(1.4)]);
    let numbers = knob(&page, 'a').to_array();
    assert!(numbers[6..10].iter().all(|v| v.is_nan()) && numbers[10] == 0.0, "the knob has been touched: {numbers:?}");
    page.undo().expect("undone");
    erase(&page, 0.8, &[on_line(0.8), on_line(1.27)]);
    let found = knob(&page, 'a');
    assert!(found.is_whole);
    let missing = [Key::Notch(a, -3), Key::Notch(a, 0), Key::Notch(a, 1), Key::NotchNumber(a, 0), Key::Value(a)];
    assert_eq!(found.without, missing);
    let [first, second] = found.slider.gaps[..] else { panic!("{:?}", found.slider.gaps) };
    assert!(first[0] > -1.9 && first[0] < -1.75 && first[1] > -1.25 && first[1] < -1.1, "{first:?}");
    assert!(second[0] > 0.7 && second[0] < 0.8 && second[1] > 1.27 && second[1] < 1.33, "{second:?}");
    let text = opened(&page, centre(&found));
    for line in ["without a tick -3", "without a tick 0", "without a number 0", "without a name"] {
        assert!(text.contains(line), "{line} in\n{text}");
    }
    let count = |page: &Page| slider_ids(page).len();
    let before = count(&page);
    for value in ["-0.5", "2.5", "0.3"] {
        pull(&page, 'a', value);
        let found = knob(&page, 'a');
        assert_eq!(found.without, missing, "{value}");
        let [first, second] = found.slider.gaps[..] else { panic!("{value}: {:?}", found.slider.gaps) };
        assert!((first[0] + 1.83).abs() < 0.05 && (second[1] - 1.3).abs() < 0.03, "{value}: {first:?} {second:?}");
        assert_shows(&page, &opened(&page, centre(&found)));
    }
    assert_eq!(count(&page), before);
}

#[test]
fn a_ring_alone_is_still_a_slider() {
    let page = usual_page("knob-only-ring");
    delete(&page, &ids_of(&page, &knob(&page, 'a'), |key| !matches!(key, Key::Ring(_))));
    let found = knob(&page, 'a');
    assert!(found.is_whole && found.strokes.len() == 1);
    assert_eq!(found.slider.gaps.len(), 1, "{:?}", found.slider.gaps);
    pull(&page, 'a', "-1.2");
    let found = knob(&page, 'a');
    assert!(found.strokes.len() == 1 && found.value == -1.2 && centre(&found).distance(vec2((480.0 - 1.2 * CM) as f32, 100.0)) < 0.02, "{found:?}");
    // Its line has the length it had.
    assert!((found.slider.from, found.slider.to) == (-3, 3) && found.slider.gaps[0][0] < -2.99 && found.slider.gaps[0][1] > 2.99);
}

#[test]
fn without_its_knob_the_value_can_still_be_typed() {
    for how in ["deleted", "cut"] {
        let page = usual_page(&format!("knob-no-ring-{how}"));
        let was = centre(&knob(&page, 'a'));
        match how {
            "deleted" => delete(&page, &ids_of(&page, &knob(&page, 'a'), |key| matches!(key, Key::Ring(_)))),
            _ => erase(&page, 1.0, &[was - vec2(0.0, 6.0), was - vec2(0.0, 3.5)]),
        }
        let found = knob(&page, 'a');
        assert!(!found.is_whole && found.to_array()[10] == 0.0, "{how}");
        assert!(page.plot_at(Some(was), 1.0).is_none(), "{how}: there is nothing to be pulled");
        let place = name(&found);
        let text = opened(&page, place);
        assert!(text.contains("without a ring\n"), "{how}: {text}");
        // Another value leaves it out, and a piece of it goes.
        change(&page, place, 'a', "0.5");
        let found = knob(&page, 'a');
        assert_eq!((found.value, found.is_whole, &found.without[..]), (0.5, false, &[Key::Ring(letter('a'))][..]));
        assert_shows(&page, &opened(&page, name(&found)));
        page.undo().expect("undone");
        // The letter is pulled in the line of the keyboard: the slider is whole again, also with its old value.
        for value in ["1.5", "0.5"] {
            let text = text.replace("without a ring\n", "").replace("let a 1.5", &format!("let a {value}"));
            page.lift_plot(Some(place), REACH).expect("lifted");
            assert!(page.replace_plot(&text, 9).expect("replaced").0 > 0, "{how}, {value}");
            assert!(knob(&page, 'a').is_whole && knob(&page, 'a').value == value.parse::<f64>().expect("a number"));
            assert_shows(&page, &text);
            page.undo().expect("undone");
        }
    }
}

#[test]
fn without_its_slider_the_letter_keeps_its_value_and_its_place() {
    let page = usual_page("knob-gone");
    let was = centre(&knob(&page, 'a'));
    delete(&page, &ids(&page, &knob(&page, 'a')));
    let text = opened(&page, centre(&knob(&page, 'b')));
    assert!(text.contains("let a 1.5\nlet b -3\n") && text.contains("a -3 3 1 480.0") && text.contains("\nwithout a slider\n"), "{text}");
    assert_shows(&page, &text);
    pull(&page, 'b', "-1");
    let place = centre(&knob(&page, 'b'));
    let text = opened(&page, place);
    assert!(text.contains("let a 1.5\nlet b -1\n") && text.contains("\nwithout a slider\n") && knobs(&page).len() == 1, "{text}");
    // Nothing is different, so nothing happens.
    page.lift_plot(Some(place), REACH).expect("lifted");
    assert_eq!(page.replace_plot(&text, 9).expect("replaced").0, 0);
    // The letter is typed again: the slider is there as it was.
    page.lift_plot(Some(place), REACH).expect("lifted");
    let text = text.replace("without a slider\n", "");
    page.replace_plot(&text, 9).expect("replaced");
    assert!(centre(&knob(&page, 'a')).distance(was) < 0.01 && knob(&page, 'a').value == 1.5);
    assert_shows(&page, &text);
    // A value beside the line that nobody can see may stay.
    delete(&page, &ids(&page, &knob(&page, 'a')));
    change(&page, place, 'a', "7");
    assert!(opened(&page, place).contains("let a 7\n"));
}

#[test]
fn without_its_plot_a_slider_is_ordinary_ink() {
    let vertex = vec2(7.0 * CM as f32, 8.0 * CM as f32);
    let page = usual_page("knob-no-plot");
    delete(&page, &graph_ids(&page));
    assert!(knobs(&page).is_empty() && !slider_ids(&page).is_empty());
    page.undo().expect("undone");
    assert_eq!(knobs(&page).len(), 2);
    // An axis cut.
    erase(&page, 1.0, &[vec2(7.0 * CM as f32 - 60.0, 5.0 * CM as f32 - 4.0), vec2(7.0 * CM as f32 - 60.0, 5.0 * CM as f32 + 4.0)]);
    assert!(knobs(&page).is_empty());
    page.undo().expect("undone");
    // A third of the graph.
    erase(&page, 5.0, &[vertex + vec2(10.0, 0.0), vertex + vec2(20.0, -20.0), vertex + vec2(35.0, -70.0)]);
    pull(&page, 'a', "0.5");
    assert!(opened(&page, centre(&knob(&page, 'a'))).contains("gap "));
}

#[test]
fn torn_parts_are_no_slider() {
    // The ring alone moved by hand, a little or by a whole tick, up or along the line.
    for way in [vec2(3.0, 0.0), vec2(0.0, -9.0), vec2(CM as f32, 0.0), vec2(20.0, 6.0)] {
        let page = usual_page("knob-torn");
        let ring = ids_of(&page, &knob(&page, 'a'), |key| matches!(key, Key::Ring(_)));
        let count = page.view().elements.len();
        transform(&page, &ring, [1.0, 0.0, 0.0, 1.0, way.x, way.y]);
        assert_eq!(knobs(&page).iter().map(|knob| knob.slider.letter.symbol()).collect::<Vec<_>>(), ['b'], "{way:?}");
        assert!(page.plot_at(Some(vec2((480.0 + 1.5 * CM) as f32, 100.0) + way), 1.0).is_none(), "a tap does nothing");
        assert_eq!(page.view().elements.len(), count);
    }
    // Far away it is a ring somewhere, and what is left is a slider without one.
    let page = usual_page("knob-torn-far");
    let ring = ids_of(&page, &knob(&page, 'a'), |key| matches!(key, Key::Ring(_)));
    transform(&page, &ring, [1.0, 0.0, 0.0, 1.0, 0.0, 300.0]);
    assert!(!knob(&page, 'a').is_whole);
    change(&page, name(&knob(&page, 'a')), 'a', "0.5");
    assert!(data(&page).iter().any(|stroke| stroke.id == ring[0]), "it stays where it was put");
}

#[test]
fn a_ring_that_opens_nothing_is_not_said_to_be_there() {
    // Whatever becomes of the graph: a ring that is found opens the plot.
    let parts = |page: &Page, wanted: fn(&StrokeData) -> bool| -> Vec<u64> {
        let is_it = |stroke: &StrokeData| !is_linked(stroke) && wanted(stroke);
        page.view().elements.iter().filter(|e| e.as_stroke().is_some_and(|s| is_it(s.data()))).map(|e| e.id()).collect()
    };
    let curve = |stroke: &StrokeData| stroke.shape.is_none() && stroke.path_bounds().height() > 40.0;
    let small = |stroke: &StrokeData| stroke.shape.is_none() && stroke.path_bounds().height() <= 40.0;
    let shift = |x: f32, y: f32| [1.0, 0.0, 0.0, 1.0, x, y];
    for (what, count) in [("curve beside", 0), ("curve far", 2), ("curve gone", 2), ("numbers gone", 2), ("all gone", 0), ("numbers beside", 2), ("arrows and curve moved", 2)] {
        let page = usual_page("knob-listed");
        let (curves, numbers, arrows) = (parts(&page, curve), parts(&page, small), parts(&page, |stroke| stroke.shape.is_some()));
        match what {
            "curve beside" => transform(&page, &curves, shift(40.0, 0.0)),
            "curve far" => transform(&page, &curves, shift(0.0, 400.0)),
            "curve gone" => delete(&page, &curves),
            "numbers gone" => delete(&page, &numbers),
            "numbers beside" => transform(&page, &numbers, shift(12.0, 0.0)),
            "arrows and curve moved" => transform(&page, &[arrows, curves].concat(), shift(12.0, 0.0)),
            _ => delete(&page, &[numbers, curves].concat()),
        }
        assert_eq!(knobs(&page).len(), count, "{what}");
        assert_rings_open(&page);
    }
}

#[test]
fn room_is_made_beside_a_slider_and_not_in_it() {
    let below = PARABOLA.to_owned() + "slider ff1f1f1f 1.4 a -3 3 1 170 400\nslider ff1f1f1f 1.4 b -3 3 1 170 460\n";
    for is_pulled in [false, true] {
        let page = page_with("knob-room", &plot(&below));
        if is_pulled {
            pull(&page, 'a', "0.5");
        }
        let sliders = ['a', 'b'].map(|symbol| ids(&page, &knob(&page, symbol)));
        let graph = graph_ids(&page);
        let mut seen = Vec::new();
        for (x, y) in (0..130).flat_map(|i| [(90.0, 10.0 + 4.0 * i as f32), (170.0, 10.0 + 4.0 * i as f32), (f32::NAN, 10.0 + 4.0 * i as f32)]) {
            let plan = crate::spread::plan(&page.view(), x, y);
            let moving = [&graph, &sliders[0], &sliders[1]].map(|all| {
                let count = all.iter().filter(|id| plan.below.contains(id)).count();
                assert!(count == 0 || count == all.len(), "{count} of {} strokes at {x} {y}, pulled {is_pulled}", all.len());
                count > 0
            });
            if !seen.contains(&moving) {
                seen.push(moving);
            }
        }
        assert_eq!(seen, [[true, true, true], [false, true, true], [false, false, true], [false; 3]], "pulled {is_pulled}");
    }
}

#[test]
fn a_slider_that_is_none_any_more_is_not_there_twice() {
    // While it is held, its ring is moved: nothing of it is left behind when the plot is put back.
    let page = usual_page("knob-held");
    let place = centre(&knob(&page, 'a'));
    let text = opened(&page, place);
    let ring = ids_of(&page, &knob(&page, 'a'), |key| matches!(key, Key::Ring(_)));
    let count = page.view().elements.len();
    page.lift_plot(Some(place), REACH).expect("lifted");
    transform(&page, &ring, [1.0, 0.0, 0.0, 1.0, 5.0, -9.0]);
    assert!(!page.view().lifted.is_empty());
    page.replace_plot(&text.replace("let a 1.5", "let a 0.5"), 9).expect("replaced");
    assert_eq!(page.view().elements.len(), count);
    assert_shows(&page, &opened(&page, centre(&knob(&page, 'a'))));
}

#[test]
fn a_ring_drawn_by_hand_is_none() {
    let page = usual_page("knob-hand");
    let samples = page.view().elements.iter().filter_map(|e| e.as_stroke()).find(|s| s.samples.len() == 33).map(|s| s.data().samples.clone()).expect("a ring");
    let mut rng = Rng(5);
    for n in 0..200u64 {
        let way = vec2(rng.range(-300.0, 100.0), rng.range(-60.0, 500.0));
        // Even with times that say something, but about no plot that is here.
        let link = Link { sum: 0x1234_5678 + n as u32, letter: letter('a'), piece: super::link::Piece::Ring };
        let moved: Vec<Sample> = samples.iter().filter_map(|s| Sample::at(s.pos() + way)).collect();
        let mut stroke = StrokeData { flags: crate::model::STROKE_POLYLINE, ..stroke_data(0, Brush::Shape, 1.4, moved) };
        if n % 2 == 0 {
            link.write(&mut stroke);
        }
        page.add_stroke(|id| Stroke::new(StrokeData { id, ..stroke }));
    }
    assert_eq!(knobs(&page).len(), 2);
    let count = page.view().elements.len();
    pull(&page, 'a', "0.5");
    assert!(page.view().elements.len().abs_diff(count) <= 3);
}

#[test]
fn a_gap_that_means_only_this_side_goes_on() {
    let with_slider = |name: &str, term: &str, more: &str| {
        page_with(name, &plot(&format!("let a 2\ngraph ff1f1f1f 1.4 solid {term}\n{more}slider ff1f1f1f 1.4 a -3 3 1 480 100\n")))
    };
    let vertex = vec2(7.0 * CM as f32, 5.0 * CM as f32);
    let at = |x: f64, y: f64| vertex + vec2((x * CM) as f32, (-y * CM) as f32);
    let gaps = |page: &Page| -> Vec<[f64; 2]> {
        let text = opened(page, centre(&knob(page, 'a')));
        let gap = |line: &str| line.split(' ').map(|v| v.parse().expect("a number")).collect::<Vec<f64>>().try_into().expect("two numbers");
        text.lines().filter_map(|line| line.strip_prefix("gap ")).map(gap).collect()
    };
    // Everything left of 0 but the axis and its tip.
    let left: Vec<Vec2> = (3..60).flat_map(|i| [vertex + vec2(-60.0, -2.0 * i as f32), vertex + vec2(if i < 45 { -3.5 } else { -8.0 }, -2.0 * i as f32)]).collect();
    let page = with_slider("knob-gap", "a*x^2", "");
    erase(&page, 2.0, &left);
    let found = gaps(&page);
    assert!(found.len() == 1 && found[0][0] <= -5.0 && found[0][1] > -0.4 && found[0][1] < 0.0, "{found:?}");
    pull(&page, 'a', "0.1");
    let curve = |page: &Page| {
        let lines = data(page).into_iter().filter(|stroke| stroke.width == 1.4 && !is_linked(stroke));
        lines.map(|stroke| stroke.path_bounds()).fold(Rect::EMPTY, |all, bounds| all.union(&bounds))
    };
    assert!(curve(&page).l > vertex.x - 12.0 && curve(&page).r > vertex.x + 4.0 * CM as f32, "{:?}", curve(&page));

    // 3 mm of the tip, with a from 1 to 0,5: only these are missing.
    let tip = |page: &Arc<Page>| {
        let text = opened(page, centre(&knob(page, 'a')));
        page.lift_plot(Some(centre(&knob(page, 'a'))), REACH).expect("lifted");
        page.replace_plot(&text.replace("let a 2", "let a 1"), 3).expect("replaced");
        let end = data(page).into_iter().find(|stroke| stroke.width == 1.4 && !is_linked(stroke)).expect("a curve").path_bounds();
        erase(page, 1.0, &[vec2(end.r, end.t), vec2(end.r - 2.0, end.t + 6.5)]);
    };
    let page = with_slider("knob-gap-tip", "a*x^2", "");
    tip(&page);
    let found = gaps(&page);
    assert!(found.len() == 1 && found[0][0] > 1.7 && found[0][1] < 2.1, "{found:?}");
    let was = found[0];
    pull(&page, 'a', "0.5");
    let found = gaps(&page);
    assert!(found.len() == 1 && (found[0][0] - was[0]).abs() < 0.02 && (found[0][1] - was[1]).abs() < 0.02, "{found:?}, not {was:?}");
    assert!(curve(&page).r > at(2.4, 0.0).x, "it goes on behind them");

    // The same from a cross to the end: he meant all of it. It stands at x = 1,84.
    let page = with_slider("knob-gap-cross", "a*x^2", "mark ff1f1f1f 1.1 1,84; a*x^2\n");
    tip(&page);
    let found = gaps(&page);
    assert!(found.len() == 1 && found[0][1] >= 5.0, "{found:?}");
    // And from a low point: here there is one at -1, and the curve leaves the axes at -1,7.
    let page = with_slider("knob-gap-low", "a*(x^4-2x^2)/2+1,5", "");
    let rows: Vec<Vec2> = (0..36).map(|i| 3.8 - 0.1 * f64::from(i)).flat_map(|y| [at(-3.0, y), at(-1.04, y)]).collect();
    erase(&page, 1.0, &rows);
    let found = gaps(&page);
    assert!(found.len() == 1 && found[0][0] <= -5.0 && (found[0][1] + 1.0).abs() < 0.1, "{found:?}");

    // Without letters a gap ends where the curve does.
    let page = page_with("knob-gap-fixed", &plot("graph ff1f1f1f 1.4 solid 2x^2\n"));
    erase(&page, 2.0, &left);
    let text = page.plot_at(Some(vertex + vec2(20.0, -30.0)), 20.0).expect("a plot").0;
    let from: f64 = text.lines().find_map(|line| line.strip_prefix("gap ")).and_then(|gap| gap.split(' ').next()?.parse().ok()).expect("a gap");
    assert!(from > -2.0, "{text}");
}

#[test]
fn a_plot_without_a_curve_stays() {
    // ln(a·x) has no value anywhere when a is 0.
    for (value, dashed) in [("0", "solid"), ("-0", "dashed")] {
        let name = format!("knob-no-curve-{dashed}");
        let lines = format!("graph ff2563eb 1.4 {dashed} ln(a*x)\nderivative ff2563eb 1.4 {dashed} ln(a*x)\nname ff2563eb f ln(a*x)\nmark ff2563eb 1.1 1; ln(a*x)\n");
        let slider = "slider ff1f1f1f 1.4 a -3 3 1 480 100\nkeep h1@0\n";
        assert_eq!(check("a=0|ln(a*x)"), 0);
        let there = plot(&(format!("let a {value}\n") + &lines + slider));
        assert!(preview(&there).expect("a picture").len() > 100);
        let page = page_with(&name, &there);
        assert!(data(&page).iter().all(|stroke| stroke.argb == 0xFF1F_1F1F));
        let axis = vec2(3.0 * CM as f32, 5.0 * CM as f32);
        for place in [centre(&knob(&page, 'a')), axis] {
            let text = opened(&page, place);
            assert!(lines.lines().chain(["let a 0", "keep h1@0"]).all(|line| text.lines().any(|other| other == line)), "{text}");
        }
        pull(&page, 'a', "1");
        let text = opened(&page, centre(&knob(&page, 'a')));
        assert!(data(&page).iter().any(|stroke| stroke.argb == 0xFF25_63EB) && text.contains("\nkeep h1@0\n"), "{text}");
        assert_shows(&page, &text);
        // And back, where the curve goes and everything else stays.
        pull(&page, 'a', "0");
        assert!(data(&page).iter().all(|stroke| stroke.argb == 0xFF1F_1F1F));
        assert_eq!(opened(&page, axis).replace("let a 0", "let a 1"), text);
        page.undo().expect("undone");
        assert_eq!(opened(&page, centre(&knob(&page, 'a'))), text);
    }
}

#[test]
fn words_of_the_app_stay_with_the_plot() {
    let kept = "keep h1@0 t1@0 g-5.4,0@0\n";
    let page = page_with("knob-kept", &plot(&(PARABOLA.to_owned() + SLIDERS + kept)));
    let has_it = |page: &Page, place: Vec2| assert!(opened(page, place).contains(&format!("\n{kept}")));
    has_it(&page, centre(&knob(&page, 'a')));
    duplicate(&page, &page.view().elements.iter().map(|e| e.id()).collect::<Vec<_>>(), 0.0, 300.0);
    transform(&page, &page.view().elements.iter().map(|e| e.id()).collect::<Vec<_>>(), [0.7, 0.0, 0.0, 0.7, 5.0, 5.0]);
    page.save().expect("saved");
    let page = Page::open(page.path()).expect("open");
    let rings: Vec<Vec2> = knobs(&page).iter().map(centre).collect();
    assert_eq!(rings.len(), 4);
    rings.iter().for_each(|ring| has_it(&page, *ring));
    // Other words alone are no change, together with one they are.
    let text = opened(&page, rings[0]);
    let before = stored(&page.view().elements);
    let replace = |text: &str| {
        page.lift_plot(Some(rings[0]), REACH).expect("lifted");
        page.replace_plot(text, 5).expect("replaced").0
    };
    assert_eq!(replace(&text.replace(kept, "keep w1@0\n")), 0);
    assert!(stored(&page.view().elements) == before && !page.can_undo());
    assert!(replace(&text.replace(kept, "keep w1@0\n").replace("let b -3", "let b -2")) > 0);
    assert!(knobs(&page).iter().map(centre).any(|ring| opened(&page, ring).contains("\nkeep w1@0\n")));
}

#[test]
fn a_pull_ends_well_whatever_happens_to_the_page() {
    // What the user does while the finger is still down, and the plot it leaves.
    let page = usual_page("knob-while-pulled");
    let ring = centre(&knob(&page, 'a'));
    pull(&page, 'a', "1");
    let place = centre(&knob(&page, 'a'));
    let text = opened(&page, place).replace("let a 1\n", "let a -2\n");
    let lift = |page: &Page| page.lift_plot(Some(centre(&knob(page, 'a'))), REACH).expect("lifted");

    // He lets go of it: nothing has happened, and what was undone can be done again.
    page.undo().expect("undone");
    let before = stored(&page.view().elements);
    lift(&page);
    assert!(!page.drop_plot().is_empty() && stored(&page.view().elements) == before);
    assert!(page.redo().is_some() && knob(&page, 'a').value == 1.0);

    // Undo while it is open: the plot from before is there, and the pull changes that one.
    lift(&page);
    page.undo().expect("undone");
    let count = page.replace_plot(&text, 9).expect("replaced").0;
    assert_eq!((knobs(&page).len(), knob(&page, 'a').value, page.view().elements.len()), (2, -2.0, count));
    assert_shows(&page, &text);
    page.undo().expect("undone");
    assert!(centre(&knob(&page, 'a')).distance(ring) < 0.01);

    // Everything of it is deleted: it stays deleted, and there is no step to undo.
    lift(&page);
    delete(&page, &page.view().elements.iter().map(|e| e.id()).collect::<Vec<_>>());
    let revision = page.undo_depth_for_tests();
    assert_eq!(page.replace_plot(&text, 9).expect("nothing").0, 0);
    assert!(page.view().elements.is_empty() && page.undo_depth_for_tests() == revision);
    assert!(page.replace_plot(&text, 9).is_err(), "it is closed");
    page.undo().expect("undone");
    assert_eq!(knobs(&page).len(), 2);

    // Its axes are deleted: what is left of it goes, and it is drawn whole.
    lift(&page);
    let axes: Vec<u64> = page.view().elements.iter().filter(|e| e.as_stroke().is_some_and(|s| s.data().shape.is_some())).map(|e| e.id()).collect();
    delete(&page, &axes);
    assert_eq!(page.replace_plot(&text, 9).expect("replaced").0, count);
    assert_eq!((knobs(&page).len(), page.view().elements.len()), (2, count));
    assert_shows(&page, &text);
}

#[test]
fn a_view_with_the_same_strokes_finds_them_once() {
    let page = usual_page("knob-once");
    let first = page.view();
    first.knobs();
    page.select_all(kind::ALL);
    let second = page.view();
    assert!(first.id != second.id && Arc::ptr_eq(&first.knobs, &second.knobs));
    page.lift_plot(Some(centre(&knob(&page, 'a'))), REACH).expect("lifted");
    assert!(Arc::ptr_eq(&first.knobs, &page.view().knobs));
    page.selection_transform(&Affine::translation(10.0, 0.0)).expect("moved");
    assert!(!Arc::ptr_eq(&first.knobs, &page.view().knobs));
}

/// Pulls, moves, copies and rubs at random. Whatever happens, a slider that is found is one, and what is
/// put back looks as described. How often one was pulled, how often its plot was not found, and how many
/// there were at once.
fn play(seed: u64, rounds: usize) -> [usize; 3] {
    let mut rng = Rng(seed);
    let (mut pulled, mut lost, mut most) = (0, 0, 0);
    for round in 0..rounds {
        let page = usual_page("knob-play");
        for _ in 0..12 {
            let view = page.view();
            let all: Vec<u64> = view.elements.iter().map(|e| e.id()).collect();
            let found = knobs(&page);
            most = most.max(found.len());
            let pick = |rng: &mut Rng, n: usize| (rng.unit() * n as f32) as usize % n.max(1);
            match pick(&mut rng, 8) {
                0..=3 if !found.is_empty() => {
                    let chosen = &found[pick(&mut rng, found.len())];
                    let value = f64::from((rng.range(-30.0, 30.0)).round()) / 10.0;
                    let place = if chosen.is_whole { centre(chosen) } else { name(chosen) };
                    if place.x.is_nan() {
                        continue;
                    }
                    let Some((text, _)) = page.plot_at(Some(place), REACH) else {
                        lost += 1;
                        continue;
                    };
                    let own: Vec<u64> = view.elements.iter().map(|e| e.id()).collect();
                    page.lift_plot(Some(place), REACH).expect("lifted");
                    let lifted = page.view().lifted.clone();
                    let start = format!("let {} ", chosen.slider.letter.symbol());
                    if !text.contains(&start) {
                        // Another plot lies on top there.
                        page.drop_plot();
                        continue;
                    }
                    let changed: String = text.lines().map(|line| if line.starts_with(&start) { format!("{start}{value}\n") } else { format!("{line}\n") }).collect();
                    let before = looks(&page);
                    let count = page.replace_plot(&changed, 7).expect("replaced").0;
                    // Nothing of the others has gone or come.
                    let now: Vec<u64> = page.view().elements.iter().map(|e| e.id()).collect();
                    assert!(own.iter().filter(|id| !lifted.contains(id)).all(|id| now.contains(id)), "seed {seed}, round {round}");
                    if count > 0 {
                        assert_eq!(now.len(), own.len() - lifted.len() + count, "seed {seed}, round {round}");
                        page.undo().expect("undone");
                        assert!(looks(&page) == before);
                        page.redo().expect("redone");
                    }
                    let same: Vec<Knob> = knobs(&page).into_iter().filter(|knob| knob.slider.letter == chosen.slider.letter).collect();
                    assert!(same.iter().any(|knob| knob.value == value), "seed {seed}, round {round}: {value} is not there");
                    pulled += 1;
                }
                4 if !found.is_empty() => {
                    let chosen = ids(&page, &found[pick(&mut rng, found.len())]);
                    let s = rng.range(0.6, 1.5);
                    transform(&page, &chosen, [s, 0.0, 0.0, s, rng.range(-90.0, 90.0), rng.range(-90.0, 90.0)]);
                }
                5 => transform(&page, &all, [rng.range(0.8, 1.2), 0.0, 0.0, rng.range(0.8, 1.2), rng.range(-50.0, 50.0), rng.range(-50.0, 50.0)]),
                6 if all.len() < 300 => duplicate(&page, &all, rng.range(-300.0, 300.0), rng.range(-300.0, 300.0)),
                _ => {
                    let p = found.first().map_or(vec2(200.0, 200.0), centre) + vec2(rng.range(-80.0, 60.0), rng.range(-20.0, 15.0));
                    erase(&page, 2.0, &[p, p + vec2(rng.range(-9.0, 9.0), rng.range(-9.0, 9.0))]);
                }
            }
        }
    }
    [pulled, lost, most]
}

#[test]
fn whatever_is_done_to_them_nothing_is_lost() {
    let [pulled, lost, most] = play(4, 12);
    assert!(pulled > 20 && most > 2 && lost == 0, "{pulled} pulled, {lost} not opened, {most} at once");
}

#[test]
#[ignore = "long: cargo test -p bn-core --release -- --ignored many_random_sliders"]
fn many_random_sliders() {
    let from = std::env::var("BN_SEED").ok().and_then(|seed| seed.parse().ok()).unwrap_or(100);
    for seed in from..from + 60 {
        let [pulled, lost, _] = play(seed, 20);
        assert!(pulled > 20 && lost == 0, "seed {seed}: {pulled} pulled, {lost} not opened");
    }
}

#[test]
fn a_text_that_says_nothing_is_no_slider() {
    // Lines with the right link on a page whose plot has another text.
    let page = usual_page("knob-other-text");
    let text = opened(&page, centre(&knob(&page, 'a')));
    let remembered = memory::text_of(&Spec::parse(&text).expect("a plot")).expect("a text");
    assert_eq!(*knob(&page, 'a').text, *remembered);
    let sliders = slider_ids(&page);
    let other = page_with("knob-other-text-b", &plot(&PARABOLA.replace("1.5", "1.6")));
    other.copy_elements(&page, &sliders, &Affine::IDENTITY).expect("copied");
    assert!(knobs(&other).is_empty() && !slider_ids(&other).is_empty());
}

#[test]
#[ignore = "benchmark: cargo test -p bn-core --release -- --ignored --nocapture bench"]
fn bench_sliders() {
    let time = |what: &str, times: usize, f: &mut dyn FnMut(usize)| {
        let begin = std::time::Instant::now();
        (0..times).for_each(&mut *f);
        println!("{what}: {:.3} ms", begin.elapsed().as_secs_f64() * 1e3 / times as f64);
    };
    // Two functions, a derivative, a tangent, crosses, names, two sliders.
    let whole = "let a 0.5\nlet b -2\ngraph ff1f1f1f 1.4 solid a*x^2+b\ngraph ff2563eb 1.4 solid a*sin(b*x)\nderivative ffd9483b 1.4 dashed a*x^2+b\n\
        tangent ff1f1f1f 0.9 solid 1; a*x^2+b\nmark ff1f1f1f 1.1 1; a*x^2+b\nmark ff1f1f1f 1.1 0; a*x^2+b\nmark ff2563eb 1.1 2; a*sin(b*x)\n\
        name ff1f1f1f f a*x^2+b\nname ff2563eb g a*sin(b*x)\nname ffd9483b f' a*x^2+b\n\
        slider ff1f1f1f 1.4 a -3 3 1 480 100\nslider ff1f1f1f 1.4 b -3 3 1 480 142.52\nkeep h1@0 t1@0\n";
    let with = |i: usize| whole.replace("let a 0.5", &format!("let a {}", (i % 600) as f64 / 100.0 - 3.0));
    let all: Vec<String> = (0..600).map(|i| plot(&with(i))).collect();
    let moved: Vec<String> = all.iter().map(|text| text.lines().filter(|line| !line.starts_with("axes")).map(|line| format!("{line}\n")).collect()).collect();
    time("preview of a frame with axes", 600, &mut |i| drop(preview(&all[i]).expect("a picture")));
    time("preview of a frame without axes", 600, &mut |i| drop(preview(&moved[i]).expect("a picture")));
    let three = |i: usize| plot(&with(i)).replace("derivative", "graph ffd9483b 1.4 solid 1/(x-a)\nderivative");
    time("preview of three functions with axes", 600, &mut |i| drop(preview(&three(i)).expect("a picture")));

    let page = page_with("knob-bench", &all[350]);
    let mut rng = crate::testutil::Rng(7);
    let mut stroke = |page: &Page| {
        let (x, y) = (rng.range(0.0, 500.0), rng.range(0.0, 700.0));
        let samples = crate::testutil::line_samples(vec2(x, y), vec2(x + 20.0, y + 3.0), 0.7);
        page.add_stroke(|id| Stroke::new(stroke_data(id, Brush::Ballpoint, 1.5, samples)));
    };
    for _ in 0..5000 {
        stroke(&page);
    }
    time("a stroke and plotKnobs, 5,000 strokes and one plot", 50, &mut |_| {
        stroke(&page);
        assert_eq!(page.view().plot_knobs().len(), 22);
    });
    time("a stroke alone", 50, &mut |_| stroke(&page));
    time("plotKnobs once more", 1000, &mut |_| assert_eq!(page.view().plot_knobs().len(), 22));
    let place = Some(centre(&knob(&page, 'a')));
    time("plotAt at a knob", 50, &mut |_| drop(page.plot_at(place, 0.0).expect("a plot")));
    time("plotLift", 50, &mut |_| assert!(page.lift_plot(place, 0.0).is_some()));
    let text = opened(&page, centre(&knob(&page, 'a')));
    let other = text.replace("let a 0.5", "let a -1.5");
    time("plotReplace", 50, &mut |i| {
        page.lift_plot(Some(centre(&knob(&page, 'a'))), 0.0).expect("lifted");
        assert!(page.replace_plot(if i % 2 == 0 { &other } else { &text }, 1).expect("replaced").0 > 0);
    });

    // As many strokes as that, all of them of plots with sliders: of different ones, and of copies of one.
    for is_same in [false, true] {
        let page = open_page(if is_same { "knob-bench-copies" } else { "knob-bench-many" });
        let mut i = 0;
        while page.view().elements.len() < 5000 {
            let down = (i / 2) as f64 * 230.0;
            let right = (i % 2) as f64 * 700.0;
            let text = plot(&with(if is_same { 350 } else { 330 + i }));
            let lines = text.lines().map(|line| {
                let words: Vec<&str> = line.split(' ').collect();
                let by = |k: usize, d: f64| (words[k].parse::<f64>().expect("a number") + d).to_string();
                match words[0] {
                    "origin" => format!("origin {} {}", by(1, right), by(2, down)),
                    "area" => format!("area {} {} {} {}", by(1, right), by(2, down), by(3, right), by(4, down)),
                    "slider" => format!("{} {} {}", words[..7].join(" "), by(7, right), by(8, down)),
                    _ => line.to_owned(),
                }
            });
            page.add_plot(&lines.collect::<Vec<_>>().join("\n"), 1).expect("plot");
            i += 1;
        }
        let count = page.view().plot_knobs().len() / 11;
        time(&format!("plotKnobs after a change, 5,000 strokes of {i} plots with {count} sliders"), 20, &mut |_| {
            assert_eq!(super::knobs::find(&page.view().elements).len(), count);
        });
    }

    // One plot, and all others are copies of one of its sliders beside and on top of each other.
    let page = usual_page("knob-bench-sliders");
    let slider = ids(&page, &knob(&page, 'a'));
    while page.view().elements.len() < 5000 {
        let i = page.view().elements.len() / 20;
        duplicate(&page, &slider, (i % 10) as f32 * 7.0, (i / 10) as f32 * 30.0);
    }
    time("plotKnobs after a change, 5,000 strokes of copies of one slider", 20, &mut |_| {
        assert_eq!(super::knobs::find(&page.view().elements).len(), 2);
    });
}
