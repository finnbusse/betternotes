//! A plot remembers in its ink what it shows.

use std::collections::HashSet;

use super::memory::{self, spec_of, text_of, texts};
use super::spec::Kind;
use super::tests::{frame, random_term, sheet, usual, AXES, CM};
use super::*;
use crate::erase::{EraseMode, EraseSession};
use crate::geom::vec2;
use crate::model::{kind, Sample, ShapeKind, ShapeMeta};
use crate::render::{export_outlines, Layer};
use crate::storage::{decode, encode};
use crate::testutil::{open_page, Rng};

const THREE: &str = "graph ff1f1f1f 1.4 solid 2sin(2x)\ngraph ff1b4fd8 1.4 solid 0,25x^3-2x\nderivative ff1f1f1f 1.4 dashed 2sin(2x)\ntangent ff1f1f1f 0.9 solid 0.8164965809277261; 0,25x^3-2x\nmark ff1f1f1f 1.1 π/4; 2sin(2x)\nmark ff1f1f1f 1.1 0; 2sin(2x)\nmark-derivative ffd9483b 1.1 0; 2sin(2x)\nname ff1f1f1f f 2sin(2x)\nname ff1b4fd8 g 0,25x^3-2x\nname ff1f1f1f f' 2sin(2x)\n";

fn parse(description: &str) -> Spec {
    Spec::parse(description).expect("a plot")
}

/// The texts in the ink of the page.
fn remembered(page: &Page) -> Vec<String> {
    let view = page.view();
    let strokes: Vec<&StrokeData> = view.elements.iter().filter_map(|e| e.as_stroke()).map(|s| s.data()).filter(|s| memory::carries(s)).collect();
    texts(&strokes)
}

fn page_with(name: &str, description: &str) -> Arc<Page> {
    let page = open_page(name);
    page.add_plot(description, 1).expect("plot");
    page
}

#[test]
fn a_text_says_all_there_is_to_draw() {
    let pi = sheet(vec2(300.0, 200.0), vec2(CM, CM), "1.5707963 0.25", [5.0, 4.0, 5.0, 4.0]);
    for (begin, lines) in [
        (usual(), THREE.to_string()),
        (pi, THREE.replace("solid", "dashed") + "decimal .\n"),
        (usual(), String::new()),
        (usual(), "name 801b4fd8 h x\ngraph 40000000 2.25 dashed x\ngraph ff000000 1 solid 7;".replace(';', "") + "\nmark ff00ff00 1.1 1; x+1\n"),
        (frame(vec2(7.3, 9.1), vec2(14.2, 33.33333), "0.0001 12345", [0.4, 11.0, 9.0, 0.0]) + "stretch 0.5 2\n", THREE.to_string()),
    ] {
        let spec = parse(&(begin + AXES + &lines));
        let text = text_of(&spec).expect("a text");
        let again = spec_of(&text).unwrap_or_else(|| panic!("{text}"));
        assert_eq!(text_of(&again).as_ref(), Some(&text));
        let (a, b) = (&spec.frame, &again.frame);
        assert!(
            (a.tick - b.tick).length() < 1e-4
                && (a.left - b.left).abs() < 1e-4
                && (a.bottom - b.bottom).abs() < 1e-4
                && a.unit.distance(b.unit) < 1e-6 * a.unit.length()
        );
        assert_eq!(spec.decimal, again.decimal);
        assert_eq!((spec.graphs.len(), spec.marks.len(), spec.names.len()), (again.graphs.len(), again.marks.len(), again.names.len()));
        for (a, b) in spec.graphs.iter().zip(&again.graphs) {
            assert_eq!((a.ink.argb, a.dashed, &a.shown), (b.ink.argb, b.dashed, &b.shown));
            assert_eq!((&a.function.term, &a.function.of), (&b.function.term, &b.function.of));
        }
        for (a, b) in spec.marks.iter().zip(&again.marks) {
            assert_eq!((a.ink.map(|ink| ink.argb), &a.shown, a.x), (b.ink.map(|ink| ink.argb), &b.shown, b.x));
        }
        for (a, b) in spec.names.iter().zip(&again.names) {
            assert_eq!((a.argb, a.letter, &a.text), (b.argb, b.letter, &b.text));
        }
    }
}

#[test]
fn every_unit_of_the_app_is_drawn_and_remembered() {
    use std::f64::consts::PI;
    let parts = (1..=12).flat_map(|k| (1..=12).map(move |m| (f64::from(k) * PI / f64::from(m), Some((k, m)))));
    let decimals = [0.001, 0.0015, 0.6283, 1.2345, 4_999_999.999_9, 5_000_000.0].map(|unit| (unit, None));
    for (unit, part) in parts.chain(decimals) {
        let spec = parse(&(usual().replace("units 1 1", &format!("units {unit} 1")) + AXES + "graph ff1f1f1f 1.4 solid x/2\n"));
        assert_eq!(spec.frame.unit.x, unit);
        strokes(&spec).unwrap_or_else(|e| panic!("{e}"));
        let text = text_of(&spec).expect("a text");
        let again = spec_of(&text).expect("the same plot");
        assert!((again.frame.unit.x - unit).abs() <= 1e-15 * unit && text_of(&again).as_ref() == Some(&text), "{unit}: {text}");
        // Twelfths are written as ever.
        if let Some((k, m)) = part {
            let word = text.split(' ').nth(3).expect("a unit");
            assert_eq!(word.ends_with('p'), (12 * k) % m == 0, "{k}π/{m}: {word}");
        }
    }
    for other in ["0.00015", "0.123456", "1000000000", "0"] {
        let text = usual().replace("units 1 1", &format!("units {other} 1")) + AXES + "graph ff1f1f1f 1.4 solid x\n";
        assert!(Spec::parse(&text).and_then(|spec| strokes(&spec)).is_err(), "{other}");
    }
    let text = text_of(&parse(&(usual().replace("units 1 1", &format!("units {} 1", PI / 8.0)) + AXES))).expect("a text");
    for broken in ["1p13", "1p0", "0p", "-1p", "13p8", "1p12p", "p8", "1p-8", "1p8.5"] {
        assert!(text.contains(" 1p8 ") && spec_of(&text.replace(" 1p8 ", &format!(" {broken} "))).is_none(), "{broken}");
    }
}

#[test]
fn a_description_can_be_written_down_again() {
    let mut spec =
        parse(&(usual() + AXES + THREE + "gap 1 2".replace("gap 1 2", "").as_str() + "without x 2\nwithout y-tick -1\nwithout f'\nexact\nstretch 0.75 0.75\n"));
    spec.graphs[1].gaps.push([0.1, 1.0 / 3.0]);
    let text = spec.text();
    let again = parse(&text);
    assert_eq!(again.text(), text);
    assert_eq!((again.graphs[1].gaps.as_slice(), &again.without, again.exact), (&[[0.1, 1.0 / 3.0]][..], &spec.without, true));
    assert_eq!(strokes(&again).expect("strokes"), strokes(&spec).expect("strokes"));
}

#[test]
fn a_text_has_a_limit() {
    let long = |n: usize| usual() + AXES + &(0..3).map(|i| format!("graph ff1f1f1f 1.4 solid {}x+{i}\n", "2+".repeat(n))).collect::<String>();
    // Three functions with 100 signs each fit.
    assert!(text_of(&parse(&long(49))).is_some());
    assert!(text_of(&parse(&long(90))).is_none());
    let page = page_with("memory-long", &long(90));
    assert!(remembered(&page).is_empty() && page.view().elements.iter().all(|e| e.as_stroke().is_some_and(|s| s.samples.iter().all(|p| p.dt_ms == 0.0))));

    // Crosses at crooked places are rounded before that happens, but stay where they are.
    let term = "x^3/7-2x+sin(x)/3+sqrt(3)";
    let marks: String = (0..24).map(|i| format!("mark ff1f1f1f 1.1 {}; {term}\n", (f64::from(i) * 0.731).sin() * 3.0)).collect();
    let spec = parse(&(usual() + AXES + &format!("graph ff1f1f1f 1.4 solid {term}\n") + &marks));
    let text = text_of(&spec).expect("a text");
    let again = spec_of(&text).expect("a plot");
    assert!(text.len() > 200 && text_of(&again).as_ref() == Some(&text));
    let per_pt = 1.0 / f64::from(CM);
    assert!(spec.marks.iter().zip(&again.marks).all(|(a, b)| (a.x - b.x).abs() <= 0.01 * per_pt), "{text}");
    // At the end of a curve nothing is rounded beyond it.
    let marks: String = (0..24).map(|_| format!("mark ff1f1f1f 1.1 {}; sqrt(3-x^2)\n", 3f64.sqrt() - 1e-15)).collect();
    let spec = parse(&(usual() + AXES + &marks));
    if let Some(again) = text_of(&spec).and_then(|text| spec_of(&text)) {
        assert!(again.marks.iter().all(|mark| mark.function.term.evaluator().at(mark.x).is_finite()));
    }
}

#[test]
fn only_plots_with_axes_that_can_be_read_are_remembered() {
    let graph = "graph ff1f1f1f 1.4 solid x\n";
    assert!(text_of(&parse(&(usual() + graph))).is_none());
    assert!(remembered(&page_with("memory-no-axes", &(usual() + graph))).is_empty());
    assert_eq!(remembered(&page_with("memory-axes", &(usual() + AXES))).len(), 1);
}

#[test]
fn a_text_of_another_kind_is_refused() {
    let good = text_of(&parse(&(usual() + AXES + THREE))).expect("a text");
    assert!(spec_of(&good).is_some());
    for bad in [
        String::new(),
        good.replacen("1 ", "2 ", 1),
        good.replace("@0", "@9"),
        good.replace("@0", "@"),
        good.replace("\nt", "\nz"),
        good.replace("\nm", "\nm12345"),
        good.replace("n0", "n9"),
        good.replace("n0", "n"),
        good.replacen("28", "0", 1),
        good.replace(" ,\n", " ;\n"),
        good.replace("\ng", "\n\ng"),
        good.replace("sin", "sün"),
        good.replacen("π/4", "x", 1),
        "1 \u{1F600}".into(),
    ] {
        assert!(spec_of(&bad).is_none(), "{bad}");
    }
    // Nothing that is cut off anywhere makes it stumble.
    for (i, _) in good.char_indices() {
        let _ = spec_of(&good[..i]);
        let _ = spec_of(&good[i..]);
    }
}

#[test]
fn the_text_is_in_the_ink_and_nothing_else_changes() {
    for (name, lines) in [("line", "graph ff1f1f1f 1.4 solid 0,5x+1\n"), ("three", THREE), ("none", "")] {
        let description = usual() + AXES + lines;
        let text = text_of(&parse(&description)).expect("a text");
        let page = page_with(&format!("memory-{name}"), &description);
        assert_eq!(remembered(&page), std::slice::from_ref(&text));
        let view = page.view();
        let strokes: Vec<&StrokeData> = view.elements.iter().filter_map(|e| e.as_stroke()).map(|s| s.data()).collect();
        let points: usize = strokes.iter().filter(|s| s.shape.is_none()).map(|s| s.samples.len()).sum();
        assert!(points >= 3 * memory::words(&text).len(), "{name}: {points} points");
        assert!(strokes.iter().filter(|s| s.shape.is_some()).all(|s| s.samples.iter().all(|p| p.dt_ms == 0.0)));
        // What is seen is the preview.
        assert_eq!(export_outlines(&view, Layer::Ink), preview(&description).expect("a preview"));
        // More points on a line do not move it.
        let bare: Vec<StrokeData> = draw::parts(&parse(&description)).expect("parts").into_iter().flat_map(|part| part.strokes).collect();
        for (a, b) in bare.iter().zip(&strokes) {
            assert_eq!((a.samples[0].pos(), a.samples[a.samples.len() - 1].pos()), (b.samples[0].pos(), b.samples[b.samples.len() - 1].pos()));
            let is_on = |p: &Sample| a.samples.windows(2).any(|w| off(p.pos(), w[0].pos(), w[1].pos()) < 0.004);
            assert!(b.samples.iter().all(is_on));
        }
    }
}

/// How far `p` is from the line between `a` and `b`.
fn off(p: crate::geom::Vec2, a: crate::geom::Vec2, b: crate::geom::Vec2) -> f32 {
    let way = b - a;
    let t = ((p - a).dot(way) / way.dot(way).max(1e-12)).clamp(0.0, 1.0);
    p.distance(a + way * t)
}

#[test]
fn it_survives_whatever_is_done_to_the_ink() {
    let description = usual() + AXES + THREE;
    let text = text_of(&parse(&description)).expect("a text");
    let page = page_with("memory-moved", &description);
    page.select_all(kind::ALL);
    page.selection_transform(&Affine { a: 0.7, b: 0.0, c: 0.0, d: 0.7, tx: 60.0, ty: 33.0 }).expect("moved");
    page.selection_transform(&Affine { a: 1.9, b: 0.0, c: 0.0, d: 0.4, tx: -7.1, ty: 0.3 }).expect("stretched");
    page.selection_set_color(0xFF1B_4FD8);
    page.selection_duplicate(12.0, 300.0).expect("a copy");
    assert_eq!(remembered(&page), std::slice::from_ref(&text));
    let ids: Vec<u64> = page.view().elements.iter().map(|e| e.id()).collect();
    let (first, second) = ids.split_at(ids.len() / 2);
    for (name, half) in [("memory-first", first), ("memory-second", second)] {
        let other = open_page(name);
        other.copy_elements(&page, half, &Affine::IDENTITY).expect("copied");
        assert_eq!(remembered(&other), std::slice::from_ref(&text));
        // Written to a file and read again.
        let bytes = encode(&other.view().elements, 1_000_000);
        let content = decode(&bytes).expect("a page");
        assert!(content.elements.iter().zip(&other.view().elements).all(|(a, b)| a.as_stroke().map(|s| s.data()) == b.as_stroke().map(|s| s.data())));
    }
    // Two different ones among each other are told apart.
    let other = usual() + AXES + "graph ff1f1f1f 1.4 solid x^2\n";
    page.add_plot(&other, 1).expect("plot");
    let found: HashSet<String> = remembered(&page).into_iter().collect();
    assert_eq!(found, HashSet::from([text, text_of(&parse(&other)).expect("a text")]));
}

#[test]
fn a_third_may_be_rubbed_out() {
    let mut rng = Rng(0x7275_6262);
    let mut unit = move || rng.unit();
    let (mut tries, mut far) = (0, 0);
    for lines in ["graph ff1f1f1f 1.4 solid x^2-3\n", "graph ff1f1f1f 1.4 solid 0,5x+1\n", THREE] {
        let description = usual() + AXES + lines;
        let text = text_of(&parse(&description)).expect("a text");
        for _ in 0..12 {
            let page = page_with("memory-rubbed", &description);
            let points = || page.view().elements.iter().filter_map(|e| e.as_stroke()).filter(|s| memory::carries(s)).map(|s| s.samples.len()).sum::<usize>();
            let all = points();
            for _ in 0..40 {
                let mut eraser = EraseSession::new(page.clone(), EraseMode::Pixel, 7.0, kind::ALL).expect("an eraser");
                let (x, y) = ((1.0 + 12.0 * unit()) * CM, (1.0 + 8.0 * unit()) * CM);
                eraser.move_to(&[x, y, x + unit() * 120.0 - 60.0, y + unit() * 120.0 - 60.0], 2).expect("erased");
                eraser.end();
                let found = remembered(&page);
                assert!(found.iter().all(|found| *found == text), "{found:?}");
                if 3 * points() >= 2 * all {
                    tries += 1;
                    assert_eq!(found.len(), 1, "{} of {all} points are left", points());
                } else {
                    far += usize::from(!found.is_empty());
                }
            }
        }
    }
    assert!(tries > 150 && far > 50, "{tries} {far}");
}

#[test]
fn nothing_else_is_taken_for_a_text() {
    let mut rng = Rng(0x7469_6d65);
    let mut stroke = |time: &mut dyn FnMut(u32) -> u32| {
        let samples = (0..300).map(|i| Sample::from_lattice(i * 100, 0, 512, 0, time((rng.unit() * (1 << 24) as f32) as u32))).collect();
        StrokeData {
            id: 1,
            brush: crate::model::Brush::Shape,
            argb: 0,
            width: 1.0,
            sensitivity: 1.0,
            flags: crate::model::STROKE_POLYLINE,
            created_ms: 0,
            samples,
            shape: None,
        }
    };
    for _ in 0..3000 {
        let any = stroke(&mut |r| r);
        assert!(texts(&[&any]).is_empty());
        // Nor a few words that all fit in the first places.
        let few = stroke(&mut |r| (r % 6 + 1) << 16 | (r >> 8 & 3));
        assert!(texts(&[&few]).is_empty() || texts(&[&few]) == [String::new()]);
    }
    let shape = ShapeMeta { kind: ShapeKind::Line, points: vec![vec2(0.0, 0.0), vec2(9.0, 9.0)] };
    let with_shape = StrokeData { shape: Some(shape), ..stroke(&mut |r| r) };
    assert!(!memory::carries(&with_shape));
}

#[test]
fn random_plots_are_remembered_as_they_are() {
    let mut rng = Rng(0x6d65_6d6f);
    let mut remembered_ones = 0;
    let pick = |rng: &mut Rng, n: u32| (rng.unit() * n as f32) as u32;
    for _ in 0..400 {
        let units = ["1", "pi", "0.5", "2.6179938779914944", "0.0025", "100"];
        let units = format!("{} {}", units[pick(&mut rng, 6) as usize], units[pick(&mut rng, 6) as usize]);
        let extent = [(); 4].map(|()| pick(&mut rng, 8) as f32);
        let mut description =
            sheet(vec2(500.0 + pick(&mut rng, 1000) as f32 / 7.0, 500.0), vec2(8.0 + pick(&mut rng, 300) as f32 / 9.0, 28.34), &units, extent) + AXES;
        for _ in 0..pick(&mut rng, 4) {
            let (kind, style) = ([Kind::Graph, Kind::Derivative, Kind::Tangent][pick(&mut rng, 3) as usize], ["solid", "dashed"][pick(&mut rng, 2) as usize]);
            let place = if kind == Kind::Tangent { format!("{};", pick(&mut rng, 100) as f64 / 17.0) } else { String::new() };
            description += &format!("{} {:08x} 1.4 {style} {place}{}\n", kind.word(), pick(&mut rng, 1 << 24) << 7, random_term(&mut rng, 2));
        }
        let Ok(spec) = Spec::parse(&description) else { continue };
        let Some(text) = text_of(&spec) else { continue };
        let again = spec_of(&text).unwrap_or_else(|| panic!("{text}"));
        assert_eq!(text_of(&again).as_ref(), Some(&text));
        for (a, b) in spec.graphs.iter().zip(&again.graphs) {
            // As text, because a root of -1 is equal to nothing.
            assert_eq!((&a.shown, format!("{:?}", a.function)), (&b.shown, format!("{:?}", b.function)));
        }
        remembered_ones += 1;
    }
    assert!(remembered_ones > 200, "{remembered_ones}");
}
