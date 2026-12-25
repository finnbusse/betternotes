//! Letters and their sliders: how they are described, drawn and remembered, and how they look.

use super::draw::{parts, NAME_WIDTH};
use super::letters::Parameter;
use super::link::{is_linked, Link, Piece};
use super::memory;
use super::slider::{CM, RADIUS};
use super::spec::Key;
use super::tests::{picture, sheet, usual, AXES};
use super::*;
use crate::geom::{dvec2, vec2, Vec2};
use crate::model::{Brush, Sample, StrokeData, STROKE_POLYLINE};
use crate::render_tests::{viewport, write_png};
use crate::testutil::{open_page, stroke_data, Rng};

/// A plot with the slider of the film: the line begins 24 pt right of the axes.
pub(super) const CURVE: &str = "let a 1.5\ngraph ff1f1f1f 1.4 solid a*x^2-3\n";
pub(super) const SLIDER: &str = "slider ff1f1f1f 1.4 a -3 3 1 480 100\n";

pub(super) fn plot(lines: &str) -> String {
    usual() + AXES + lines
}

fn letter(symbol: char) -> Parameter {
    Parameter::named(symbol).expect("a letter")
}

fn parse(description: &str) -> Spec {
    Spec::parse(description).unwrap_or_else(|e| panic!("{e}: {description}"))
}

fn part(spec: &Spec, key: Key) -> Vec<Vec<Vec2>> {
    let parts = parts(spec).expect("parts");
    let strokes = parts.iter().filter(|part| part.key == key).flat_map(|part| &part.strokes);
    strokes.map(|stroke| stroke.samples.iter().map(|s| s.pos()).collect()).collect()
}

fn bounds(lines: &[Vec<Vec2>]) -> Rect {
    Rect::from_points(lines.iter().flatten().copied())
}

#[track_caller]
fn assert_close(got: f32, expected: f64, what: &str) {
    assert!((f64::from(got) - expected).abs() < 0.005, "{what}: {got}, not {expected}");
}

#[test]
fn a_slider_has_the_measures_of_the_design() {
    let spec = parse(&plot(&(CURVE.to_owned() + SLIDER)));
    let a = letter('a');
    let ring = part(&spec, Key::Ring(a));
    assert_eq!((ring.len(), ring[0].len(), ring[0][0]), (1, 33, ring[0][32]), "a ring that is closed");
    let middle = dvec2(480.0 + 1.5 * CM, 100.0);
    assert!(ring[0].iter().all(|p| (dvec2(f64::from(p.x), f64::from(p.y)).distance(middle) - RADIUS).abs() < 0.005));

    let rail = part(&spec, Key::Rail(a));
    assert_eq!(rail.len(), 1, "the line goes on below the knob");
    assert_close(rail[0][0].x, 480.0 - 3.0 * CM, "the first tick");
    assert_close(rail[0][rail[0].len() - 1].x, 480.0 + 3.0 * CM, "the last tick");
    for k in -3..=3 {
        let tick = bounds(&part(&spec, Key::Notch(a, k)));
        assert_close(tick.l, 480.0 + k as f64 * CM, "a tick");
        assert_close(tick.t, 97.6, "its upper end");
        assert_close(tick.b, 102.4, "its lower end");
    }
    let number = bounds(&part(&spec, Key::NotchNumber(a, -3)));
    assert_close(number.b, 100.0 + 2.4 + 7.0 + 0.25 * CM, "the baseline of the numbers");
    assert_close(number.t, 100.0 + 2.4 + 7.0, "their upper edge");
    let zero = bounds(&part(&spec, Key::NotchNumber(a, 0)));
    assert_close(0.5 * (zero.l + zero.r), 480.0, "the 0 below its tick");
    let name = bounds(&part(&spec, Key::Value(a)));
    assert_close(name.l, 480.0 - 3.0 * CM, "the name begins at the first tick");
    assert_close(name.t, 100.0 - 10.0 - 1.15 * 0.25 * CM, "its upper edge");

    // All of it with the knob at its last tick and the thinnest axes, with half of the width of each line.
    let whole = parse(&plot(&(CURVE.replace("a 1.5", "a 3") + SLIDER)).replace(" 0.9\n", " 0.7\n"));
    let strokes = parts(&whole).expect("parts").into_iter().filter(|part| part.key.slider().is_some()).flat_map(|part| part.strokes);
    let all = strokes.fold(Rect::EMPTY, |all, stroke| all.union(&stroke.path_bounds().inflate(0.5 * stroke.width)));
    for (got, expected) in [(all.l - 480.0, -92.0), (all.r - 480.0, 90.0), (all.t - 100.0, -18.2), (all.b - 100.0, 16.9)] {
        assert!((got - expected).abs() < 0.6, "{all:?}");
    }

    // Widths: the axes', the names' and the knob's own.
    let widths = |spec: &Spec| {
        let parts = parts(spec).expect("parts");
        let width = |key: Key| parts.iter().find(|part| part.key == key).map_or(0.0, |part| part.strokes[0].width);
        [Key::Rail(a), Key::Notch(a, 0), Key::NotchNumber(a, 0), Key::Value(a), Key::Ring(a)].map(width)
    };
    assert_eq!(widths(&spec), [0.9, 0.9, 0.9, NAME_WIDTH, 5.2]);
    let alone = |width: f64| widths(&parse(&(usual() + "let a 1\n" + &format!("slider ff1f1f1f {width} a -3 3 1 480 100"))));
    assert_eq!([alone(1.4)[0], alone(1.0)[0], alone(3.0)[0]], [0.7, 0.6, 1.0], "half of the width it is given without axes, within limits");
    let small = widths(&parse(&plot(&(CURVE.to_owned() + "slider ff1f1f1f 0.7 a -3 3 1 480 100 0.5 0.5"))));
    assert_eq!(small, [0.45, 0.45, 0.45, 0.55, 2.6], "all of it is stretched");
}

#[test]
fn nothing_but_knob_and_name_changes_with_the_value() {
    let a = letter('a');
    let at = |value: &str| parts(&parse(&plot(&(CURVE.to_owned() + SLIDER).replace("a 1.5", &format!("a {value}"))))).expect("parts");
    let rest = |value: &str| {
        let parts = at(value).into_iter().filter(|part| part.key.slider().is_some() && !matches!(part.key, Key::Ring(_) | Key::Value(_)));
        parts.map(|part| (part.key, part.strokes)).collect::<Vec<_>>()
    };
    assert_eq!(rest("1.5").iter().filter(|(key, _)| matches!(key, Key::Notch(..))).count(), 7);
    for value in ["1", "0", "-3", "3", "0.1234567", "4"] {
        assert!(rest(value) == rest("1.5"), "{value}");
    }
    // The knob is on top of all of it.
    assert_eq!(at("1").last().map(|part| part.key), Some(Key::Ring(a)));
}

#[test]
fn a_knob_is_a_disc() {
    // Drawn very large: dark in the middle, and its edge 5 pt away all around.
    let scale = 40.0;
    let page = open_page("slider-disc");
    page.add_plot(&plot(&(CURVE.to_owned() + "slider ff1f1f1f 1.4 a -3 3 1 480 100\nwithout a tick 2\n")).replace("a 1.5", "a 1.7"), 1).expect("plot");
    let centre = vec2((480.0 + 1.7 * CM) as f32, 100.0);
    let vp = viewport(Rect { l: centre.x - 6.0, t: centre.y - 6.0, r: centre.x + 6.0, b: centre.y + 6.0 }, scale);
    let pixels = picture(&page, &vp, 1000.0);
    let size = (12.0 * scale) as usize;
    let is_dark = |p: Vec2| {
        let at = (p - centre + vec2(6.0, 6.0)) * scale;
        let i = 3 * (at.y as usize * size + at.x as usize);
        pixels[i] < 0x90
    };
    assert_eq!(pixels.len(), 3 * size * size);
    for i in 0..360 {
        let (sin, cos) = (i as f32).to_radians().sin_cos();
        let at = |radius: f32| centre + vec2(radius * cos, radius * sin);
        for step in 0..=99 {
            assert!(is_dark(at(0.05 * step as f32)), "{i} degrees, {} pt", 0.05 * step as f32);
        }
        // The line goes on to both sides.
        assert!(is_dark(at(4.96)) && (!is_dark(at(5.04)) || i % 180 < 8 || i % 180 > 172), "{i} degrees");
    }
}

#[test]
fn values_are_written_as_they_are() {
    let text = |value: &str, unit: &str, decimal: char| {
        let spec = parse(&plot(&format!("let a {value}\ngraph ff1f1f1f 1.4 solid a*x\nslider ff1f1f1f 1.4 a -3 3 {unit} 480 100\n")));
        spec.sliders[0].writing(spec.value(letter('a')), decimal).0
    };
    for (value, unit, expected) in [
        ("1.5", "1", "a = 1,5"),
        ("-2", "1", "a = -2"),
        ("1.25", "1", "a = 1,25"),
        ("0.0001", "0.001", "a = 0,0001"),
        ("-0", "1", "a = 0"),
        // While the ring is pulled there are more decimals: the nearest tenth of a tick.
        ("1.4823776", "1", "a = 1,5"),
        ("-0.0312345", "1", "a = 0"),
        ("-0.0512345", "1", "a = -0,1"),
        ("33.33333", "20", "a = 34"),
        ("0.0123456", "0.01", "a = 0,012"),
        ("1.2000000000000002", "1", "a = 1,2"),
    ] {
        assert_eq!(text(value, unit, ','), expected, "{value} with a tick of {unit}");
    }
    assert_eq!(text("1.5", "1", '.'), "a = 1.5");
}

#[test]
fn letters_and_sliders_are_described_line_by_line() {
    let whole = plot(&(CURVE.to_owned() + SLIDER + "gap -3 -2.4\nwithout a ring\nwithout a name\nwithout a tick -3\nwithout a number -3\n"));
    let spec = parse(&whole);
    assert_eq!(spec.sliders[0].gaps, [[-3.0, -2.4]]);
    let a = letter('a');
    assert_eq!(spec.without, [Key::Ring(a), Key::Value(a), Key::Notch(a, -3), Key::NotchNumber(a, -3)]);
    let drawn = parts(&spec).expect("parts");
    assert!(drawn.iter().all(|part| !spec.without.contains(&part.key)));
    assert_close(bounds(&part(&spec, Key::Rail(a))).l, 480.0 - 2.4 * CM, "the line after its gap");
    let text = spec.text();
    for line in ["let a 1.5", "graph ff1f1f1f 1.4 solid a*x^2-3", "slider ff1f1f1f 1.4 a -3 3 1 480 100", "gap -3 -2.4", "without a tick -3"] {
        assert!(text.lines().any(|other| other == line), "{line} in\n{text}");
    }
    assert_eq!(parse(&text).text(), text);
    // Several letters keep their order, and one without a value gets one.
    let spec = parse(&plot("let b 2\ngraph ff1f1f1f 1.4 solid a*x+b\nname ff1f1f1f f a*x+b\nmark ff1f1f1f 1.1 1; a*x+b\n"));
    assert_eq!(spec.letters, [(letter('b'), 2.0), (a, 1.0)]);
    assert!(spec.text().contains("let b 2\nlet a 1\ngraph "), "{}", spec.text());
    // Terms without the letters forget them, a slider does not.
    assert!(parse(&plot("let a 2\ngraph ff1f1f1f 1.4 solid x\n")).letters.is_empty());
    assert_eq!(parse(&plot(&("let a 2\n".to_owned() + SLIDER))).letters, [(a, 2.0)]);
    // A frame of a preview needs neither axes nor a graph.
    assert!(preview(&(usual() + "let a 2\n" + SLIDER + "without a ring\n")).is_ok());

    let long = format!("keep {}", "x".repeat(161));
    for (lines, why) in [
        (&long[..], "nothing that can be kept"),
        ("let a", "missing"),
        ("let 1 1", "no letter"),
        ("let ab 1", "no letter"),
        ("let x 1", "no letter"),
        ("let e 1", "no letter"),
        ("let a 1 2", "too much"),
        ("let a x", "no number"),
        ("let a NaN", "no number"),
        ("let a 1e7", "too large"),
        ("let a 1\nlet a 1", "value already"),
        ("graph ff1f1f1f 1.4 solid a*x\nlet a 1", "value already"),
        ("graph ff1f1f1f 1.4 solid a=1|a*x", "Unexpected at 1"),
        ("graph ff1f1f1f 1.4 solid a+b+c+d+k+m", "Letters at 10"),
        ("graph ff1f1f1f 1.4 solid a+b+c\ngraph ff1f1f1f 1.4 solid d+k+m", "too many letters"),
        ("tangent ff1f1f1f 1.4 solid a; x^2", "Name at 0"),
        ("mark ff1f1f1f 1.1 a; x^2", "Name at 0"),
        (SLIDER, "without a value"),
        ("let a 1\nslider ff1f1f1f 1.4 a -3 3 1 480 100\nslider ff1f1f1f 1.4 a -3 3 1 480 100", "two sliders"),
        ("let a 1\nslider ff1f1f1f 1.4 a -3 3 1 480", "missing"),
        ("let a 1\nslider ff1f1f1f 1.4 a -3 3 1 480 100 1", "missing"),
        ("let a 1\nslider ff1f1f1f 1.4 a -3 3 1 480 100 1 0", "no such slider"),
        ("let a 1\nslider ff1f1f1f 1.4 a -3 3 1 480 100 1 1 1", "too much"),
        ("let a 1\nslider ff1f1f1f 1.4 a -3.5 3 1 480 100", "no whole number"),
        ("let a 1\nslider ff1f1f1f 1.4 a 1 3 1 480 100", "no such slider"),
        ("let a 1\nslider ff1f1f1f 1.4 a 0 0 1 480 100", "no such slider"),
        ("let a 1\nslider ff1f1f1f 1.4 a -3 101 1 480 100", "no such slider"),
        ("let a 1\nslider ff1f1f1f 1.4 a -3 3 0.0005 480 100", "no such slider"),
        ("let a 1\nslider ff1f1f1f 1.4 a -3 3 pi 480 100", "no such slider"),
        ("let a 1\nslider ff1f1f1f 1.4 a -3 3 -1 480 100", "no such slider"),
        ("let a 1\nslider ff1f1f1f 1.4 a -3 3 1 1e7 100", "no such slider"),
        ("let a 1\nslider ff1f1f1f 1.4 a -9223372036854775808 9223372036854775807 1 480 100", "no such slider"),
        ("without a", "missing"),
        ("without a rail", "nothing that could"),
        ("without a slider 1", "too much"),
        ("keep", "nothing that can be kept"),
        ("keep h1@0 ä", "nothing that can be kept"),
        ("keep h1@0\tt1@0", "nothing that can be kept"),
        ("keep h1@0\nkeep t1@0", "twice"),
        ("without a tick", "missing"),
        ("without a tick 1 2", "too much"),
        ("without a ring 1", "too much"),
        ("let a 1\ngap 1 2", "no graph"),
    ] {
        let error = Spec::parse(&plot(lines)).expect_err(lines).to_string();
        assert!(error.contains(why), "{lines:?} fails with {error:?}, not {why:?}");
    }
}

#[test]
fn a_value_that_cannot_stay_is_refused() {
    let page = open_page("slider-values");
    for (value, fits) in [("1.5", true), ("1.2345", true), ("1.23456", false), ("3", true), ("3.1", false), ("-3", true), ("-3.0001", false)] {
        let description = plot(&(CURVE.to_owned() + SLIDER).replace("a 1.5", &format!("a {value}")));
        assert!(preview(&description).is_ok(), "{value} while the ring is pulled");
        assert_eq!(page.add_plot(&description, 1).is_ok(), fits, "{value}");
    }
}

#[test]
fn the_text_of_a_plot_holds_letters_and_places() {
    let lines = "let a 1.5\nlet b -2\nlet k 3\ngraph ff1f1f1f 1.4 solid a*x^2+b+k\nname ff1f1f1f f a*x^2+b+k\nmark ff1f1f1f 1.1 0; a*x^2+b+k\n";
    let sliders = "slider ff1f1f1f 1.4 a -3 3 1 460.17 -20.5\nslider ff1f1f1f 1.4 b -6 6 0.5 460.17 20 0.7 0.7\n";
    let spec = parse(&plot(&(lines.to_owned() + sliders)));
    let text = memory::text_of(&spec).expect("a text");
    let (x, y) = (460.17 - f64::from(7.0 * 28.34f32), -20.5 - f64::from(5.0 * 28.34f32));
    let expected = format!("la1.5 -3 3 {x:.2} {y:.1}\nlb-2 -6 6 {x:.2} {:.1} 0.5 0.7 0.7\nlk3\n", y + 40.5);
    assert!(text.ends_with(&expected), "{text}\n{expected}");
    let again = memory::spec_of(&text).expect("the same plot");
    assert_eq!(again.letters, spec.letters);
    assert!(again.graphs[0].function.term == spec.graphs[0].function.term && again.names[0].term == spec.names[0].term);
    assert_eq!(again.sliders.iter().map(|s| (s.letter, s.from, s.to, s.unit)).collect::<Vec<_>>(), [(letter('a'), -3, 3, 1.0), (letter('b'), -6, 6, 0.5)]);
    assert_eq!(again.sliders[0].ink.width, 1.4, "as wide as the first graph");
    for broken in ["la", "la1 -3", "la1 -3 3 0", "la1 -3 3 0 0 0", "la1 3 3 0 0", "la1 -3 3 0 0 1 1", "la1 -3 3 0 0 1 0 1", "le1", "laa", "la1\nla2 -3 3 0 0\nla2 -3 3 0 0"] {
        assert!(memory::spec_of(&text.replace(expected.trim_end(), broken)).is_none(), "{broken}");
    }
    // A plot without letters has the text it always had.
    let text = memory::text_of(&parse(&plot("graph ff1f1f1f 1.4 solid x^2-3\n"))).expect("a text");
    assert!(text.ends_with(" ,\ng1f1f1f 1.4 x^2-3\n"), "{text}");
}

#[test]
fn words_of_the_app_are_kept_letter_by_letter() {
    let lines = "let k 1\ngraph ff1f1f1f 1.4 solid x^3-k*x\nkeep h1@0  t1@0 g-5.4,0@0 |;~\nslider ff1f1f1f 1.4 k -3 3 1 480 100\n";
    let spec = parse(&plot(lines));
    assert_eq!(spec.kept, "h1@0  t1@0 g-5.4,0@0 |;~");
    assert!(spec.text().contains("\nkeep h1@0  t1@0 g-5.4,0@0 |;~\n"), "{}", spec.text());
    let text = memory::text_of(&spec).expect("a text");
    assert!(text.contains("x^3-k*x\nkh1@0  t1@0 g-5.4,0@0 |;~\nlk1 -3 3 "), "{text}");
    assert_eq!(memory::spec_of(&text).expect("a plot").kept, spec.kept);
    // They are the last thing that is left out, and all of them at once.
    let long = |marks: usize| {
        let marks: String = (0..marks).map(|i| format!("mark ff1f1f1f 1.1 0.{i:02}23456789; x^3-k*x\n")).collect();
        memory::text_of(&parse(&plot(&(lines.replace("h1@0", &"h1@0 ".repeat(24)) + &marks))))
    };
    let short = long(10).expect("a text");
    assert!(short.contains("\nkh1@0 ") && short.contains("0.0023456789;"), "{short}");
    let rounded = (11..60).find_map(|marks| long(marks).filter(|text| !text.contains("\nkh1@0"))).expect("one without them");
    assert!(rounded.contains(";0.0123;") && rounded.contains("\nlk1 -3 3 ") && rounded.len() <= 504, "{rounded}");
}

#[test]
fn a_long_text_rounds_places_before_crosses_and_never_values() {
    // As much as a page of homework can have: three functions, their derivatives, two tangents, eight crosses.
    let terms = ["a*x^3+b*x^2+c*x+d", "a*(x-c)^2+d", "k*x+c"];
    let mut lines = "let a 0.1\nlet b -1.5\nlet c -2.5\nlet d 1.5\nlet k -0.5\n".to_owned();
    for (i, colour) in ["ff1f1f1f", "ff2563eb", "ffd9483b"].into_iter().enumerate() {
        lines += &format!("graph {colour} 1.4 solid {0}\nderivative {colour} 1.4 solid {0}\nname {colour} {1} {0}\nname {colour} {1}' {0}\n", terms[i], ["f", "g", "h"][i]);
    }
    lines += &format!("tangent ff1f1f1f 0.9 solid 1,5; {}\ntangent ff2563eb 0.9 solid -1; {}\n", terms[0], terms[1]);
    let marks = |term: &str, places: &[&str]| places.iter().map(|x| format!("mark ff1f1f1f 1.1 {x}; {term}\n")).collect::<String>();
    let sliders: String = ["a", "b", "c", "d", "k"].iter().enumerate().map(|(i, a)| format!("slider ff1f1f1f 1.4 {a} -3 3 1 471.84 {}\n", 45.3 + 45.36 * i as f64)).collect();
    let places = ["-1.2360679774997898", "1", "3.23606797749979", "-1.3722813232690143", "4.372281323269014"];
    let text_with = |count: [usize; 3]| {
        let marks: String = terms.iter().zip(count).map(|(term, count)| marks(term, &places[..count])).collect();
        memory::text_of(&parse(&plot(&(lines.clone() + &marks + &sliders))))
    };
    for (count, place, cross) in [
        ([1, 0, 0], "273.46 -96.4\n", "-1.2360679774997898"),
        ([5, 0, 0], "273.46 -96.4\n", "-1.2360679774997898"),
        ([5, 3, 0], "273.46 -96.4\n", "-1.2360679774997898"),
        ([5, 4, 0], "273 -96\n", "-1.2360679774997898"),
        ([5, 5, 0], "273 -96\n", "-1.23607"),
        ([5, 5, 2], "273 -96\n", "-1.23607"),
    ] {
        let text = text_with(count).expect("a text");
        assert!(text.len() <= 504 && text.contains(&format!("la0.1 -3 3 {place}")) && text.contains(&format!(" {cross};")), "{} bytes: {text}", text.len());
        for part in ["lb-1.5 ", "lk-0.5 ", "a*x^3+b*x^2+c*x+d", "a*(x-c)^2+d"] {
            assert!(text.contains(part), "{part} in {text}");
        }
    }
    let marks = |i: usize| (0..40).map(|x| format!("mark ff1f1f1f 1.1 0,{x}1; {}\n", terms[i])).collect::<String>();
    assert_eq!(memory::text_of(&parse(&plot(&(lines.clone() + &marks(0) + &marks(1) + &sliders)))), None, "nothing else is left out");
}

/// The lines of the slider of `a` in a plot, with their keys.
fn slider_strokes() -> (u32, Vec<(Key, StrokeData)>) {
    let spec = parse(&plot(&(CURVE.to_owned() + SLIDER)));
    let mut strokes: Vec<(Key, StrokeData)> =
        parts(&spec).expect("parts").into_iter().flat_map(|part| part.strokes.into_iter().map(move |stroke| (part.key, stroke))).collect();
    memory::remember(&spec, strokes.iter_mut().map(|(key, stroke)| (*key, stroke)));
    strokes.retain(|(key, _)| key.slider().is_some());
    (memory::sum(&memory::text_of(&spec).expect("a text")), strokes)
}

#[test]
fn every_line_of_a_slider_says_to_which_plot_it_belongs() {
    let (sum, strokes) = slider_strokes();
    assert!(strokes.len() > 15);
    for (key, stroke) in &strokes {
        assert!(stroke.shape.is_none() && stroke.is_polyline() && stroke.samples.len() >= 8, "{key:?} has {} points", stroke.samples.len());
        assert!(is_linked(stroke) && !memory::carries(stroke));
        let link = Link::of(stroke).unwrap_or_else(|| panic!("{key:?} says nothing"));
        assert_eq!((link.sum, link.letter, Some(link.piece)), (sum, letter('a'), Piece::of(*key)));
    }
    // Any piece of the line that is 6 pt long says the same.
    let rail = strokes.iter().find(|(key, _)| matches!(key, Key::Rail(_))).map(|(_, stroke)| stroke).expect("a line");
    for start in 0..rail.samples.len() - 5 {
        let piece = StrokeData { samples: rail.samples[start..start + 5].to_vec(), ..rail.clone() };
        assert_eq!(Link::of(&piece).map(|link| link.sum), Some(sum));
    }
}

fn with_time(sample: &Sample, time: u32) -> Sample {
    let (x, y, pressure, tilt, _) = sample.to_lattice();
    Sample::from_lattice(x, y, pressure, tilt, time)
}

#[test]
fn a_ring_is_read_when_most_of_it_has_been_changed() {
    let (sum, strokes) = slider_strokes();
    let ring = &strokes.iter().find(|(key, _)| matches!(key, Key::Ring(_))).expect("a ring").1;
    let mut rng = Rng(3);
    for changed in 0..=5 {
        for _ in 0..200 {
            let mut ring = ring.clone();
            // The ring holds the link eight times. Of so many copies any point says something else.
            let mut copies: Vec<usize> = (0..8).collect();
            for _ in 0..changed {
                copies.remove((rng.unit() * copies.len() as f32) as usize % copies.len());
            }
            for (i, sample) in ring.samples.iter_mut().enumerate().filter(|(i, _)| *i > 0 && i / 4 < 8 && !copies.contains(&(i / 4))) {
                let time = (i % 4 + 1) as u32 * 0x1000 + (rng.unit() * 4095.0) as u32;
                *sample = with_time(sample, time);
            }
            assert_eq!(Link::of(&ring).map(|link| link.sum), Some(sum), "{changed} of 8 copies changed");
        }
    }
}

#[test]
fn other_ink_is_no_slider() {
    let mut rng = Rng(11);
    let mut line = StrokeData { flags: STROKE_POLYLINE, ..stroke_data(1, Brush::Shape, 1.0, vec![Sample::at(vec2(1.0, 1.0)).expect("a point"); 12]) };
    let mut linked = 0;
    for n in 0..200_000 {
        // Times as they may be: from nothing, from a pen, and such that each says something about a quarter.
        for (i, sample) in line.samples.iter_mut().enumerate() {
            let random = (rng.unit() * 16_777_215.0) as u32;
            let time = match n % 3 {
                0 => random,
                1 => i as u32 * (60 + random % 20),
                _ => (i % 4 + 1) as u32 * 0x1000 + random % 0x1000,
            };
            *sample = with_time(sample, time);
        }
        linked += u32::from(is_linked(&line));
        // One in 256 passes the check by chance: only the checksum of a plot that is there makes it a slider.
        if let Some(link) = Link::of(&line) {
            assert_ne!(link.sum, slider_sum(), "{n}");
        }
    }
    assert!(linked > 60_000, "{linked}");
}

fn slider_sum() -> u32 {
    static SUM: std::sync::OnceLock<u32> = std::sync::OnceLock::new();
    *SUM.get_or_init(|| slider_strokes().0)
}

/// Writes pictures of sliders and of all signs to `target/test-out/slider-*.png` to be looked at.
#[test]
fn sliders_to_look_at() {
    let page = open_page("slider-look");
    let origin = vec2(6.0 * CM as f32, 5.0 * CM as f32);
    let axes = sheet(origin, vec2(CM as f32, CM as f32), "1 1", [5.0, 4.0, 5.0, 4.0]) + "axes ff1f1f1f 0.7\n";
    let sliders: String = ["a", "b", "k"].iter().enumerate().map(|(i, a)| format!("slider ff1f1f1f 1.4 {a} -3 3 1 {} {}\n", 15.5 * CM, (2.0 + 1.5 * i as f64) * CM)).collect();
    let curves = "let a 0.5\nlet b -2\nlet k 1.3\ngraph ff1f1f1f 1.4 solid a*x^2+b\ngraph ff1b4fd8 1.4 solid k*x+1\nname ff1f1f1f f a*x^2+b\nname ff1b4fd8 g k*x+1\n";
    page.add_plot(&(axes + curves + &sliders), 1).expect("plot");
    let vp = viewport(Rect { l: 0.0, t: 0.0, r: 19.5 * CM as f32, b: 9.5 * CM as f32 }, 3.0);
    write_png("slider-sheet.png", &vp, &picture(&page, &vp, 0.5 * CM as f32));

    // One slider large, and every sign that is written at one.
    let page = open_page("slider-look-large");
    page.add_plot(&(usual() + "axes ff1f1f1f 0.7\n" + &CURVE.replace("-3", "-300") + &format!("slider ff1f1f1f 1.4 a -3 3 1 {} 535\n", 100.0)), 1).expect("plot");
    let vp = viewport(Rect { l: 0.0, t: 505.0, r: 200.0, b: 560.0 }, 9.0);
    write_png("slider-large.png", &vp, &picture(&page, &vp, 1000.0));
    let page = open_page("slider-look-signs");
    for (row, text) in ["a = 1,5", "b = -2", "c = 0,25", "d = 34", "k = 6789", "m = 1.05", "n = 2", "p = -0,5", "q = 7", "r = 8", "s = 9", "t = 3", "abcdkm", "npqrst", "0123456789"].into_iter().enumerate() {
        let at = dvec2(10.0 + 60.0 * (row % 3) as f64, 14.0 + 16.0 * (row / 3) as f64);
        for line in digits::write(text, at, 8.15) {
            let samples = line.iter().filter_map(|p| Sample::at(p.rounded())).collect();
            page.add_stroke(|id| Stroke::new(StrokeData { argb: 0xFF1F_1F1F, flags: STROKE_POLYLINE, ..stroke_data(id, Brush::Shape, 1.1, samples) }));
        }
    }
    let vp = viewport(Rect { l: 0.0, t: 0.0, r: 190.0, b: 86.0 }, 9.0);
    write_png("slider-signs.png", &vp, &picture(&page, &vp, 1000.0));
}
