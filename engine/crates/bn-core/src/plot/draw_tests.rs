//! What a description draws, part by part.

use super::draw::{parts, Part, NAME_WIDTH};
use super::spec::{Key, Letter, Side};
use super::tests::{frame, sheet, usual, AXES, CM};
use super::*;
use crate::geom::{dvec2, vec2, DVec2, Vec2};
use crate::model::{Sample, STROKE_POLYLINE};

fn drawn(description: &str) -> Vec<Part> {
    parts(&Spec::parse(description).expect("a plot")).expect("parts")
}

fn part(description: &str, key: Key) -> Part {
    drawn(description).into_iter().find(|part| part.key == key).unwrap_or_else(|| panic!("{key:?} is missing in {description}"))
}

/// A point of a stroke in units of [`usual`] axes.
fn in_units(p: Vec2) -> DVec2 {
    dvec2(f64::from(p.x / CM - 7.0), f64::from(5.0 - p.y / CM))
}

fn points(stroke: &StrokeData) -> Vec<DVec2> {
    stroke.samples.iter().map(|s| in_units(s.pos())).collect()
}

/// The nearest a line comes to `at`, in pt.
fn distance(stroke: &StrokeData, at: DVec2) -> f64 {
    let to_line = |w: &[DVec2]| {
        let way = w[1] - w[0];
        let t = ((at - w[0]).dot(way) / way.dot(way)).clamp(0.0, 1.0);
        (w[0] + way * t).distance(at) * f64::from(CM)
    };
    points(stroke).windows(2).map(to_line).fold(f64::INFINITY, f64::min)
}

#[test]
fn an_open_ring_stands_where_a_point_is_missing() {
    for (line, at) in [
        ("graph ff1f1f1f 1.4 solid (x^2-1)/(x-1)", dvec2(1.0, 2.0)),
        ("graph ff1f1f1f 3 solid sin(x)/x", dvec2(0.0, 1.0)),
        ("graph ff1f1f1f 1.4 dashed (x^2-1)/(x-1)", dvec2(1.0, 2.0)),
        ("derivative ff1f1f1f 1.4 solid (x^3-x^2)/(x-1)", dvec2(1.0, 2.0)),
        ("graph ff1f1f1f 1.4 solid x^x*0+x", dvec2(0.0, 0.0)),
    ] {
        let part = part(&(usual() + line), Key::Curve(0));
        if at == dvec2(0.0, 0.0) {
            // This one begins there: only one side leads to it.
            assert_eq!(part.rings.len(), 0, "{line}");
            continue;
        }
        assert_eq!(part.rings, [at.x], "{line}");
        let (ring, curve) = part.strokes.split_last().expect("a ring");
        assert_eq!((ring.argb, ring.width, ring.flags), (0xFF1F_1F1F, 1.0, STROKE_POLYLINE), "{line}");
        let around = points(ring);
        assert!(around.first() == around.last() && around.len() > 24);
        assert!(around.iter().all(|p| (p.distance(at) * f64::from(CM) - 1.9).abs() < 0.01), "{line}: {around:?}");
        // The curve is there on both sides and does not reach into the ring.
        let half = 0.5 * f64::from(curve[0].width);
        let nearest = curve.iter().map(|stroke| distance(stroke, at)).fold(f64::INFINITY, f64::min);
        assert!((nearest - half - 1.4).abs() < 0.02 || nearest - half >= 1.4 && line.contains("dashed") || half < 0.5, "{line}: {nearest}");
        let sides =
            [-0.2, 0.2].map(|d| curve.iter().any(|stroke| distance(stroke, dvec2(at.x + d, at.y + d * if line.contains("sin") { 0.0 } else { 1.0 })) < 4.0));
        assert_eq!(sides, [true, true], "{line}");
    }
}

#[test]
fn a_ring_is_only_drawn_where_it_is_right() {
    for line in [
        "graph ff1f1f1f 1.4 solid 1/x",
        "graph ff1f1f1f 1.4 solid x/abs(x)",
        "graph ff1f1f1f 1.4 solid x^2",
        // The slope of x² at 0 is 0, however the function is written.
        "derivative ff1f1f1f 1.4 solid sqrt(x^4)",
        "derivative ff1f1f1f 1.4 solid x*abs(x)",
        // Outside of the axes.
        "graph ff1f1f1f 1.4 solid (x^2-25)/(x-5)",
        // One beside the other: a dotted line, no rings.
        "graph ff1f1f1f 1.4 solid sin(20πx)/sin(20πx)",
    ] {
        let part = part(&(usual() + line), Key::Curve(0));
        assert!(part.rings.is_empty() && part.strokes.iter().all(|s| s.width == 1.4), "{line}: {:?}", part.rings);
    }
}

#[test]
fn numbers_give_way_to_a_ring_of_a_curve_that_is_drawn_later() {
    // A level line just below the numbers of the x axis, with a hole at 2 whose ring reaches up to them.
    let term = "-0,5*(x-2)/(x-2)";
    let with = |lines: String| {
        let parts = drawn(&(usual() + AXES + &lines));
        parts.into_iter().find(|part| part.key == Key::Number(Side::X, 2)).map(|part| part.strokes)
    };
    let drawn = with(format!("graph ff1f1f1f 1.4 solid {term}\n"));
    assert_eq!(with(format!("avoid 1.4 {term}\n")), drawn);
    assert_ne!(with("avoid 1.4 -0,5\n".into()), drawn);
}

#[test]
fn graphs_end_at_the_other_axis_when_it_begins_there() {
    let quadrant = sheet(vec2(7.0 * CM, 5.0 * CM), vec2(CM, CM), "1 1", [0.0, 4.0, 5.0, 0.0]);
    let part = part(&(quadrant + AXES + "graph ff1f1f1f 1.4 solid 3-x"), Key::Curve(0));
    let line = points(&part.strokes[0]);
    let near = |p: DVec2, x: f64, y: f64| p.distance(dvec2(x, y)) < 1e-3;
    assert!(part.strokes.len() == 1 && near(line[0], 0.0, 3.0) && near(line[line.len() - 1], 3.0, 0.0), "{line:?}");
    // With a tick there they go on to the end of the axis.
    let all_round = sheet(vec2(7.0 * CM, 5.0 * CM), vec2(CM, CM), "1 1", [1.0, 4.0, 5.0, 1.0]);
    let line = points(&self::part(&(all_round + AXES + "graph ff1f1f1f 1.4 solid 3-x"), Key::Curve(0)).strokes[0]);
    let tail = 1.0 + 5.0 / f64::from(CM);
    assert!(near(line[0], -1.0, 4.0) || line[0].x < -0.99, "{line:?}");
    assert!((line[line.len() - 1].y + tail).abs() < 1e-3, "{line:?}");
}

#[test]
fn a_cross_stands_clear_of_its_curve() {
    let turned = |term: &str, x: &str| {
        let cross = part(&(usual() + &format!("mark ff2563eb 1.1 {x}; {term}")), Key::Mark(0));
        assert!(cross.strokes.len() == 2 && cross.strokes.iter().all(|s| (s.argb, s.width) == (0xFF25_63EB, 1.1) && s.samples.len() == 2));
        let arms: Vec<Vec<DVec2>> = cross.strokes.iter().map(points).collect();
        let middle = (arms[0][0] + arms[0][1]) * 0.5;
        assert!(middle.distance((arms[1][0] + arms[1][1]) * 0.5) < 1e-3);
        let ways = [&arms[0], &arms[1]].map(|arm| arm[1] - arm[0]);
        assert!(ways.iter().all(|way| (way.length() * f64::from(CM) - 2.0 * 3.1 * 2f64.sqrt()).abs() < 0.02), "{ways:?}");
        assert!(ways[0].dot(ways[1]).abs() < 1e-3);
        (middle, ways[0].y.atan2(ways[0].x).to_degrees().rem_euclid(90.0))
    };
    for (term, x, height, angle) in [
        ("x^2-2", "0", -2.0, 45.0),
        ("abs(x)", "0", 0.0, 45.0),
        // Up to 45° between the curve and the y axis, above it between the x axis and the curve.
        ("0,5x", "1", 0.5, (26.565 + 90.0) / 2.0),
        ("3x", "1", 3.0, 71.565 / 2.0),
        ("-3x", "1", -3.0, (18.435 + 90.0) / 2.0),
        ("sin(x)", "π/2", 1.0, 45.0),
    ] {
        let (at, turn) = turned(term, x);
        assert!((at.y - height).abs() < 1e-3 && (turn - angle).abs() < 0.2, "{term}: {at:?} at {turn}°");
    }
    // On an axis with other units it is what the eye sees that counts.
    let flat = frame(vec2(7.0 * CM, 5.0 * CM), vec2(CM, CM), "1 10", [6.0, 4.0, 6.0, 4.0]);
    let arm = part(&(flat + "mark ff2563eb 1.1 1; 10x"), Key::Mark(0)).strokes.remove(0);
    let way = points(&arm)[1] - points(&arm)[0];
    assert!((way.y.atan2(way.x).to_degrees() - 22.5).abs() < 0.3 || (way.y.atan2(way.x).to_degrees() - 67.5).abs() < 0.3, "{way:?}");
}

#[test]
fn a_cross_needs_a_point() {
    for line in [
        "mark ff2563eb 1.1 0; 1/x",
        "mark ff2563eb 1.1 1; (x^2-1)/(x-1)",
        "mark ff2563eb 1.1 3; x^2",
        "mark ff2563eb 1.1 7; x",
        "mark ff2563eb 1.1 x; x",
        "avoid-mark 1; x",
    ] {
        assert!(drawn(&(usual() + line)).is_empty(), "{line}");
    }
    let slope = part(&(usual() + "mark-derivative ff2563eb 1.1 1; x^2"), Key::Mark(0));
    assert!((points(&slope.strokes[0])[0] + points(&slope.strokes[0])[1]).distance(dvec2(2.0, 4.0)) < 1e-2);
}

#[test]
fn numbers_give_way_to_a_cross_in_ink_and_without() {
    let number = |lines: &str| {
        let parts = drawn(&(usual() + AXES + lines));
        parts.into_iter().find(|part| part.key == Key::Number(Side::X, 2)).map(|part| part.strokes)
    };
    let alone = number("");
    let under = "-0,3";
    assert_ne!(number(&format!("avoid-mark 2; {under}\n")), alone);
    assert_eq!(number(&format!("avoid-mark 2; {under}\n")), number(&format!("mark ff2563eb 1.1 2; {under}\n")));
    assert_eq!(number(&format!("avoid-mark-derivative 2; {under}x\n")), number(&format!("mark-derivative ff2563eb 1.1 2; {under}x\n")));
}

#[test]
fn what_is_rubbed_out_is_not_drawn_and_moves_nothing_else() {
    let plot = usual() + AXES + "graph ff1f1f1f 1.4 solid (x^2-1)/(x-1)\ngraph ff2563eb 1.4 dashed 0,5x\nname ff1f1f1f f (x^2-1)/(x-1)\nname ff2563eb g 0,5x\n";
    let whole = drawn(&plot);
    let gone = [
        ("without x 2", Key::Number(Side::X, 2)),
        ("without y -3", Key::Number(Side::Y, -3)),
        ("without x-tick 4", Key::Tick(Side::X, 4)),
        ("without y-tick -1", Key::Tick(Side::Y, -1)),
        ("without x", Key::AxisName(Side::X)),
        ("without y", Key::AxisName(Side::Y)),
        ("without g", Key::Name(Letter::named("g").expect("a name"))),
    ];
    for (line, key) in gone {
        assert_eq!(key.words().map(|words| format!("without {words}")).as_deref(), Some(line));
        let left = drawn(&(plot.clone() + line));
        let expected: Vec<&Part> = whole.iter().filter(|part| part.key != key).collect();
        assert_eq!(left.len(), whole.len() - 1, "{line}");
        assert!(left.iter().zip(expected).all(|(a, b)| a.key == b.key && a.strokes == b.strokes), "{line}");
    }

    let with_gaps = plot.replace("(x-1)\ngraph", "(x-1)\ngap 1.5 2.5\ngap -1 -0.5\ngraph").replace("0,5x\nname ff1f", "0,5x\ngap -6 0\nname ff1f");
    let left = drawn(&with_gaps);
    assert_eq!(left.len(), whole.len());
    for (a, b) in left.iter().zip(&whole) {
        assert!(matches!(a.key, Key::Curve(_)) || a.strokes == b.strokes, "{:?} has moved", a.key);
        assert_eq!(a.lines, b.lines);
    }
    let curve = |i: usize| left.iter().find(|part| part.key == Key::Curve(i)).expect("a curve");
    let ends: Vec<f64> = curve(0).strokes[..4].iter().flat_map(|s| [points(s)[0].x, points(s)[s.samples.len() - 1].x]).collect();
    for (end, truth) in ends[1..].iter().zip([-1.0, -0.5, 1.0, 1.0, 1.5, 2.5]) {
        assert!((end - truth).abs() < 0.08, "{ends:?}");
    }
    assert!(curve(1).strokes.iter().flat_map(points).all(|p| p.x >= -1e-3));
    // The ring goes when its place does.
    let ringless = part(&plot.replace("(x-1)\ngraph", "(x-1)\ngap 0.9 1.1\ngraph"), Key::Curve(0));
    assert!(ringless.rings.is_empty() && ringless.strokes.iter().all(|s| s.width == 1.4));
}

#[test]
fn a_gap_belongs_to_the_line_before_it() {
    let bad = |lines: &str| Spec::parse(&(usual() + lines)).err().map(|e| e.to_string()).unwrap_or_else(|| panic!("{lines} is no plot"));
    assert!(bad("gap 1 2").contains("no graph"));
    assert!(bad(&format!("graph ff000000 1 solid x\n{AXES}gap 1 2")).contains("no graph"));
    assert!(bad("graph ff000000 1 solid x\ngap 2 1").contains("ends before"));
    assert!(bad("graph ff000000 1 solid x\ngap 1").contains("gap"));
    for line in [
        "without",
        "without z 1",
        "without x a",
        "without x-tick",
        "without x 1 2",
        "without f 1",
        "mark ff000000 1 x^2",
        "mark ff000000 1; x",
        "stretch 0 1",
        "stretch 1",
    ] {
        bad(line);
    }
    // A tangent that does not exist has no gaps either.
    let spec = Spec::parse(&(usual() + "graph ff000000 1 solid x\ntangent ff000000 1 solid 0; abs(x)\ngap 1 2")).expect("a plot");
    assert!(spec.graphs.len() == 1 && spec.graphs[0].gaps.is_empty());
}

#[test]
fn derivatives_have_names_with_a_prime() {
    let lines = "graph ff1f1f1f 1.4 solid x^2-3\nderivative ff2563eb 1.4 dashed x^2-3\n";
    let name = |line: &str, letter: &str| part(&(usual() + lines + line), Key::Name(Letter::named(letter).expect("a name")));
    let (plain, primed) = (name("name ff1f1f1f f x^2-3", "f"), name("name ff2563eb f' x^2-3", "f'"));
    assert_eq!(name("name ff2563eb f′ x^2-3", "f′").strokes, primed.strokes, "both signs will do");
    assert_eq!((plain.strokes.len(), primed.strokes.len()), (2, 3));
    assert!(plain.strokes.iter().chain(&primed.strokes).all(|s| s.width == NAME_WIDTH && s.width == 1.1));
    // It stands at the end of the derivative, which leaves the axes at the top.
    let curve = part(&(usual() + lines), Key::Curve(1));
    let end = curve.lines.last().and_then(|line| line.last()).copied().expect("an end");
    let at = primed.strokes[0].samples[0].pos();
    assert!(end.distance(dvec2(f64::from(at.x), f64::from(at.y))) < 30.0, "{end:?} {at:?}");
    // The same when the axes and curves are ink already.
    let avoided = usual() + "avoid 1.4 x^2-3\navoid-derivative 1.4 x^2-3\nname ff2563eb f' x^2-3";
    assert_eq!(part(&avoided, primed.key).strokes, primed.strokes);
}

#[test]
fn a_stretched_plot_is_the_old_one_made_longer() {
    let lines = "graph ff1f1f1f 1.4 solid (x^2-1)/(x-1)\nderivative ff2563eb 1.4 dashed x^3/8\nmark ff1f1f1f 1.1 1,5; (x^2-1)/(x-1)\nname ff1f1f1f f (x^2-1)/(x-1)\nname ff2563eb g' x^3/8\n";
    let plot = frame(vec2(200.0, 150.0), vec2(28.0, 28.0), "1 1", [6.0, 4.0, 6.0, 4.0]) + AXES + lines;
    let whole = drawn(&plot);
    for (sx, sy) in [(0.7f32, 0.7f32), (1.5, 0.5)] {
        let scale = (sx * sy).sqrt();
        let widths = |text: &str| {
            text.replace(" 1.4 ", &format!(" {} ", 1.4 * scale))
                .replace(" 1.1 ", &format!(" {} ", 1.1 * scale))
                .replace(" 0.9\n", &format!(" {}\n", 0.9 * scale))
        };
        let stretched = drawn(
            &(frame(vec2(200.0, 150.0), vec2(28.0 * sx, 28.0 * sy), "1 1", [6.0, 4.0, 6.0, 4.0])
                + &format!("stretch {sx} {sy}\n")
                + &widths(AXES)
                + &widths(lines)),
        );
        assert_eq!(whole.len(), stretched.len());
        for (a, b) in whole.iter().zip(&stretched) {
            assert_eq!((a.key, a.strokes.len(), a.rings.len()), (b.key, b.strokes.len(), b.rings.len()));
            for (a, b) in a.strokes.iter().zip(&b.strokes) {
                assert!((a.width * scale - b.width).abs() < 1e-4);
                let on_page = |s: &Sample| vec2(200.0 + (s.x - 200.0) * sx, 150.0 + (s.y - 150.0) * sy);
                if a.shape.is_none() {
                    assert_eq!(a.samples.len(), b.samples.len());
                    assert!(a.samples.iter().zip(&b.samples).all(|(a, b)| on_page(a).distance(b.pos()) < 0.01));
                }
            }
        }
    }
}
