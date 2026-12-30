//! Plots as a whole: what is drawn, how it is stored, and how it looks.

use std::f32::consts::PI;

use super::draw::{Pen, MAX_STROKE_POINTS, NAME_WIDTH};
use super::spec::Ink;
use super::*;
use crate::erase::{EraseMode, EraseSession};
use crate::geom::{dvec2, vec2, DVec2, Vec2};
use crate::model::{kind, Brush, Sample, ShapeKind, ShapeMeta, STROKE_POLYLINE};
use crate::render::{fill_contours, render_tile, Viewport};
use crate::render_tests::{viewport, write_png};
use crate::shapes::shape_samples;
use crate::storage::{decode, encode, FORMAT_VERSION};
use crate::stroke::{polyline_contours, CapStyle};
use crate::testutil::{bent, figure_data, open_page, smooth, stored, Rng};

/// Two printed squares of 5 mm.
pub(super) const CM: f32 = 28.34;

pub(super) const AXES: &str = "axes ff1f1f1f 0.9\n";
const PARABOLA: &str = "graph ff1f1f1f 1.4 solid 0,5x^2 - 3x + 1\n";

/// The first lines of a plot of `extent` ticks to the left, up, right and down of its origin.
pub(super) fn frame(origin: Vec2, tick: Vec2, units: &str, extent: [f32; 4]) -> String {
    let [l, t, r, b] = extent;
    let area = [origin.x - l * tick.x, origin.y - t * tick.y, origin.x + r * tick.x, origin.y + b * tick.y];
    format!(
        "origin {} {}\nticks {} {}\nunits {units}\narea {} {} {} {}\n",
        origin.x, origin.y, tick.x, tick.y, area[0], area[1], area[2], area[3]
    )
}

/// 12 by 8 cm, one unit per cm.
pub(super) fn usual() -> String {
    frame(vec2(7.0 * CM, 5.0 * CM), vec2(CM, CM), "1 1", [6.0, 4.0, 6.0, 4.0])
}

/// Axes with `extent` ticks to the left, up, right and down as the app draws them: 14 pt from the
/// last tick to the tip, 5 pt behind the first one.
pub(super) fn sheet(origin: Vec2, tick: Vec2, units: &str, extent: [f32; 4]) -> String {
    let [l, t, r, b] = extent;
    frame(origin, tick, units, [l + 5.0 / tick.x, t + 14.0 / tick.y, r + 14.0 / tick.x, b + 5.0 / tick.y])
}

/// The coordinate system the app proposes: from -5 to 5 and from -4 to 4, one unit per cm.
fn proposed() -> String {
    sheet(vec2(7.0 * CM, 5.0 * CM), vec2(CM, CM), "1 1", [5.0, 4.0, 5.0, 4.0])
}

fn data(page: &Page) -> Vec<StrokeData> {
    page.view().elements.iter().map(|e| e.as_stroke().expect("only strokes").data().clone()).collect()
}

#[test]
fn a_plot_is_described_line_by_line() {
    let good = usual() + AXES + PARABOLA;
    assert!(preview(&good).is_ok());
    let mut lines: Vec<&str> = good.lines().collect();
    lines.reverse();
    let turned = format!("\r\n  \r\n{}\r\n\n", lines.join("\r\n"));
    assert_eq!(preview(&turned).expect("any order, any line ends"), preview(&good).expect("plot"));
    assert!(preview(&(usual() + "decimal .\ntangent ff000000 1 dashed π/2; sin(x)\nderivative 80000000 1 solid x²")).is_ok());

    let without = |name: &str| usual().lines().filter(|line| !line.starts_with(name)).collect::<Vec<_>>().join("\n");
    let changed = |name: &str, line: &str| without(name) + "\n" + line + "\n" + AXES;
    for (text, why) in [
        (String::new(), "origin"),
        (without("origin"), "origin"),
        (without("ticks"), "ticks"),
        (without("units"), "units"),
        (without("area"), "area"),
        (usual() + "origin 1 1", "twice"),
        (usual() + AXES + AXES, "twice"),
        (usual() + "colour red", "unknown word"),
        (usual() + "graph", "missing"),
        (usual() + "graph red 1 solid x", "no colour"),
        (usual() + "graph ff00 1 solid x", "no colour"),
        (usual() + "graph +f000000 1 solid x", "no colour"),
        (usual() + "graph äöüß 1 solid x", "no colour"),
        (usual() + "graph ff000000 0 solid x", "no width"),
        (usual() + "graph ff000000 -1 solid x", "no width"),
        (usual() + "graph ff000000 NaN solid x", "no number"),
        (usual() + "graph ff000000 1e30 solid x + +", "Incomplete at 5"),
        (usual() + "graph ff000000 1 dotted x", "neither"),
        (usual() + "graph ff000000 1 solid", "Empty at 0"),
        (usual() + "graph ff000000 1 solid ux²+vx+w", "Name at 0"),
        (usual() + "tangent ff000000 1 solid x²", "no place"),
        (usual() + "tangent ff000000 1 solid ; x²", "Empty at 0"),
        (usual() + "avoid x²", "no number"),
        (usual() + "avoid 1", "Empty at 0"),
        (usual() + "avoid-tangent 1 x²", "no place"),
        (usual() + "name ff000000 k x²", "no name"),
        (usual() + "name ff000000 fg x²", "no name"),
        (usual() + "name f x²", "no colour"),
        (usual() + "name ff000000 f", "Empty at 0"),
        (usual() + "decimal ;", "no decimal sign"),
        (usual() + "decimal . .", "too much"),
        (changed("origin", "origin 100"), "missing"),
        (changed("origin", "origin 100 100 100"), "too much"),
        (changed("origin", "origin NaN 100"), "no number"),
        (changed("origin", "origin inf 100"), "no number"),
        (changed("origin", "origin 1e7 100"), "on the page"),
        (changed("origin", "origin 1 1"), "in their area"),
        (changed("ticks", "ticks 0 10"), "too close"),
        (changed("ticks", "ticks 28 -28"), "too close"),
        (changed("ticks", "ticks 0.5 28"), "too close"),
        (changed("units", "units 1 0"), "positive"),
        (changed("units", "units -1 1"), "positive"),
        (changed("units", "units 1 0.33333"), "short number"),
        (changed("units", "units 1e200 1"), "short number"),
        (changed("area", "area 100 100 100 200"), "empty"),
        (changed("area", "area 100 100 50 200"), "empty"),
        (changed("area", "area -1e9 0 1e9 200"), "on the page"),
        (changed("area", "area 0 0 10001 200"), "too large"),
    ] {
        let page = open_page("plot-errors");
        let error = page.add_plot(&text, 1).expect_err(&text).to_string();
        assert!(error.contains(why), "{text:?} fails with {error:?}, not {why:?}");
        assert_eq!(preview(&text).expect_err(&text).to_string(), error);
        assert!(data(&page).is_empty() && !page.can_undo());
    }
}

#[test]
fn faults_of_terms_carry_code_and_place() {
    for (term, expected) in [
        ("0,5x^2 - 3x + 1", 0),
        ("", 1),
        ("2x +", 2 | 4 << 8),
        ("(x+1", 3),
        ("2(x+1", 3 | 1 << 8),
        ("x $ 2", 4 | 2 << 8),
        ("ux²+vx+w", 5),
        ("x+1,2,3", 6 | 5 << 8),
    ] {
        assert_eq!(check(term), expected, "{term:?}");
    }
    assert_eq!(check(&"(".repeat(100)) & 0xFF, 7);
    assert_eq!(check(&format!("x{}", "ˣ".repeat(2_000))) & 0xFF, 7);
    // The place still fits when a whole book has been pasted.
    let long = " ".repeat(1 << 23) + "$";
    assert_eq!((check(&long) & 0xFF, check(&long) >> 8), (4, (1 << 23) - 1));
}

#[test]
fn axes_lie_on_squared_paper() {
    let page = open_page("plot-axes");
    let (n, _) = page.add_plot(&(usual() + AXES), 7).expect("plot");
    let strokes = data(&page);
    assert_eq!(n, strokes.len());
    assert!(strokes.iter().all(|s| (s.argb, s.width, s.created_ms, s.brush) == (0xFF1F_1F1F, 0.9, 7, Brush::Shape)));
    let shapes: Vec<&ShapeMeta> = strokes.iter().filter_map(|s| s.shape.as_ref()).collect();
    let arrows: Vec<_> = shapes.iter().filter(|s| s.kind == ShapeKind::Arrow).collect();
    assert_eq!(arrows.len(), 2);
    let near = |p: Vec2, x: f32, y: f32| p.distance(vec2(x * CM, y * CM)) < 1e-3;
    assert!(near(arrows[0].points[0], 1.0, 5.0) && near(arrows[0].points[1], 13.0, 5.0), "from edge to edge");
    assert!(near(arrows[1].points[0], 7.0, 9.0) && near(arrows[1].points[1], 7.0, 1.0));
    let ticks: Vec<_> = shapes.iter().filter(|s| s.kind == ShapeKind::Line).collect();
    assert_eq!(ticks.len(), 10 + 6, "none at the origin, none under the arrows, none at the ends");
    for tick in ticks {
        let middle = tick.points[0].lerp(tick.points[1], 0.5);
        let on_grid = |v: f32| (v / CM - (v / CM).round()).abs() < 1e-3;
        assert!(on_grid(middle.x) && on_grid(middle.y), "{middle:?}");
    }
    // One stroke per digit, two for 4 and the letters: 1 2 3 5 and -1 -2 -3 -4 -5, up to 3 on y.
    let writing = strokes.iter().filter(|s| s.shape.is_none()).count();
    assert_eq!(writing, (4 + 2) + (4 + 2 + 5) + (3 + 3 + 3) + (2 + 2));
    assert!(strokes.iter().all(|s| s.shape.is_some() || s.flags == STROKE_POLYLINE));
}

#[test]
fn numbers_make_room_for_each_other() {
    // How many numbers there are on the x axis (dots of a decimal point are strokes too).
    let numbers = |tick: f32, units: &str| {
        let page = open_page("plot-numbers");
        page.add_plot(&(frame(vec2(20.0, 300.0), vec2(tick, 28.34), units, [0.0, 2.0, 300.0 / tick, 0.0]) + "decimal .\n" + AXES), 1).expect("plot");
        let strokes = data(&page);
        let below: Vec<Rect> = strokes
            .iter()
            .filter(|s| s.shape.is_none() && s.samples.iter().all(|p| p.y > 302.0))
            .map(|s| Rect::from_points(s.samples.iter().map(|p| p.pos())))
            .collect();
        // Strokes of different numbers never come close.
        let mut groups = 0;
        let mut right = f32::NEG_INFINITY;
        for bounds in below {
            if bounds.l > right + 4.0 {
                groups += 1;
            }
            right = right.max(bounds.r);
        }
        groups
    };
    assert_eq!(numbers(28.34, "1 1"), 10);
    assert_eq!(numbers(14.17, "1 1"), 20);
    assert_eq!(numbers(14.17, "1000 1"), 10, "every second one");
    assert_eq!(numbers(5.0, "0.01 1"), 11, "every fifth one");
    assert_eq!(numbers(28.34, "pi 1"), 10);
    assert_eq!(numbers(28.34, "1.5707963 1"), 5, "π/2 has a tick, but no number");
}

#[test]
fn graphs_lie_where_the_axes_say() {
    let page = open_page("plot-graphs");
    let head = frame(vec2(100.0, 400.0), vec2(28.34, 14.17), "0.5 10", [2.0, 20.0, 8.0, 3.0]);
    page.add_plot(&(head + "graph ff2563eb 1.5 solid 10x² - 25\n"), 1).expect("plot");
    let strokes = data(&page);
    assert_eq!(strokes.len(), 1);
    assert_eq!((strokes[0].argb, strokes[0].width, strokes[0].flags, &strokes[0].shape), (0xFF25_63EB, 1.5, STROKE_POLYLINE, &None));
    for s in &strokes[0].samples {
        let x = f64::from(s.x - 100.0) / 28.34 * 0.5;
        let y = 400.0 - (10.0 * x * x - 25.0) / 10.0 * 14.17;
        // As close as the slope lets a stored coordinate (1/256 pt) be.
        assert!((f64::from(s.y) - y).abs() < 0.05, "{s:?} instead of {y}");
    }
    let (first, last) = (strokes[0].samples[0].pos(), strokes[0].samples[strokes[0].samples.len() - 1].pos());
    let (left, right) = (100.0 - 2.0 * 28.34, 100.0 + 8.0 * 28.34);
    assert!((first.x - left).abs() < 0.01 && (last.x - (right - 9.0)).abs() < 0.01, "{first:?} {last:?}, 9 pt before the arrow");
}

#[test]
fn nothing_leaves_the_area() {
    for origin in [vec2(200.0, 300.0), vec2(0.0, 0.0), vec2(-900_000.0, 900_000.0)] {
        let page = open_page("plot-area");
        let mut plot = frame(origin, vec2(28.34, 28.34), "1 1", [3.0, 2.0, 5.0, 4.0]);
        for term in ["tan(x)", "1/x", "x^x", "e^(20x)", "sin(1/x)", "1000000x", "ln|x|"] {
            plot += &format!("graph ff000000 1 solid {term}\nderivative ff000000 1 dashed {term}\ntangent ff000000 1 dashed 1; {term}\n");
        }
        let (n, dirty) = page.add_plot(&plot, 1).expect("plot");
        assert!(n > 20);
        // Coordinates that far from the page are multiples of 1/16 pt.
        let slack = if origin.x == -900_000.0 { 0.1 } else { 0.01 };
        let area = Rect { l: origin.x - 3.0 * 28.34, t: origin.y - 2.0 * 28.34, r: origin.x + 5.0 * 28.34, b: origin.y + 4.0 * 28.34 };
        for s in data(&page) {
            assert!(s.samples.len() >= 2 && s.samples.len() <= MAX_STROKE_POINTS);
            for p in s.samples {
                assert!(area.inflate(slack).contains(p.pos()), "{p:?} outside {area:?}");
            }
        }
        assert!(area.inflate(2.0).contains(vec2(dirty.l, dirty.t)) && area.inflate(2.0).contains(vec2(dirty.r, dirty.b)));
    }
}

#[test]
fn long_graphs_continue_in_the_next_stroke() {
    let page = open_page("plot-long");
    page.add_plot(&(usual() + "graph ff000000 1 solid sin(200x)"), 1).expect("plot");
    let strokes = data(&page);
    assert!(strokes.len() > 1, "{}", strokes.len());
    for w in strokes.windows(2) {
        assert_eq!(w[0].samples.len(), MAX_STROKE_POINTS);
        assert_eq!(w[0].samples.last(), w[1].samples.first(), "no gap between the strokes");
    }
}

#[test]
fn derivatives_and_tangents_follow_their_function() {
    let height_at = |plot: &str, x: f32| {
        let page = open_page("plot-derived");
        page.add_plot(&(usual() + plot), 1).expect("plot");
        let x = (7.0 + x) * CM;
        let found = data(&page).iter().flat_map(|s| s.samples.windows(2).map(|w| (w[0].pos(), w[1].pos())).collect::<Vec<_>>()).find_map(|(a, b)| {
            (a.x <= x && b.x >= x && b.x > a.x).then(|| (5.0 * CM - (a.y + (b.y - a.y) * (x - a.x) / (b.x - a.x))) / CM)
        });
        found.unwrap_or(f32::NAN)
    };
    assert!((height_at("derivative ff000000 1 solid x²", 1.5) - 3.0).abs() < 0.01);
    assert!((height_at("tangent ff000000 1 solid 1; x²", 2.0) - 3.0).abs() < 0.01);
    assert!((height_at("tangent ff000000 1 solid 0,5; x²", 0.0) + 0.25).abs() < 0.01);
    for nothing in ["tangent ff000000 1 solid 0; |x|", "tangent ff000000 1 solid -1; ln(x)", "tangent ff000000 1 solid x; x²", "graph ff000000 1 solid ln(0)"] {
        let page = open_page("plot-nothing");
        assert_eq!(page.add_plot(&(usual() + nothing), 1).expect("plot"), (0, Rect::EMPTY), "{nothing}");
        assert!(!page.can_undo() && page.selection_ids().is_empty());
    }
}

#[test]
fn dashes_are_strokes_of_their_own() {
    let page = open_page("plot-dashes");
    page.add_plot(&(usual() + "graph ff000000 1 dashed 1"), 1).expect("plot");
    let strokes = data(&page);
    let gap = |a: &StrokeData, b: &StrokeData| b.samples[0].x - a.samples[a.samples.len() - 1].x;
    assert!((30..60).contains(&strokes.len()), "{} dashes on 12 cm", strokes.len());
    assert!(strokes.windows(2).all(|w| (2.5..4.5).contains(&gap(&w[0], &w[1]))));
    assert!((strokes[0].samples[0].x - CM).abs() < 0.01, "begins with a dash");
    // However often a graph goes up and down, the page does not fill up with strokes.
    let page = open_page("plot-dashes-many");
    page.add_plot(&(usual() + "graph ff000000 1 dashed tan(300x)"), 1).expect("plot");
    assert!(data(&page).len() < 5_000, "{}", data(&page).len());
    // With a felt pen the gaps still show.
    let page = open_page("plot-dashes-wide");
    page.add_plot(&(usual() + "graph ff000000 6 dashed 1"), 1).expect("plot");
    assert!(data(&page).windows(2).all(|w| gap(&w[0], &w[1]) > 2.0 * 6.0));
}

#[test]
fn a_plot_is_one_undo_step_and_selects_nothing() {
    let page = open_page("plot-commit");
    page.add_plot(&(usual() + "graph ff000000 1 solid x"), 1).expect("plot");
    page.select_all(kind::ALL);
    let before = page.view();
    let plot = proposed() + AXES + PARABOLA + "graph ff2563eb 1.4 solid x\nname ff1f1f1f f 0,5x^2 - 3x + 1\nname ff2563eb g x\n";
    let shown = preview(&plot).expect("preview");
    let (n, dirty) = page.add_plot(&plot, 42).expect("plot");
    assert!(page.selection_ids().is_empty(), "the next stroke is a stroke");
    assert!(dirty.contains(before.elements[0].bounds().center()), "what was selected is drawn anew");
    let added = data(&page).split_off(before.elements.len());
    assert_eq!(added.len(), n);
    assert!(added.iter().all(|s| s.created_ms == 42));
    for s in &added {
        assert!(s.samples.iter().all(|p| dirty.contains(p.pos())));
    }
    // The preview is what has been added, bit for bit.
    let alone = PageView { id: 0, boxes: 0, elements: page.view().elements.iter().skip(1).cloned().collect(), selection: Arc::default(), lifted: Arc::default(), replay: None, knobs: Arc::default() };
    assert!(export_outlines(&alone, Layer::Ink) == shown);

    let after = page.view();
    page.undo().expect("undo");
    assert!(stored(&page.view().elements) == stored(&before.elements), "one step back");
    page.redo().expect("redo");
    assert!(stored(&page.view().elements) == stored(&after.elements));
}

#[test]
fn a_read_only_page_takes_no_plot() {
    let page = open_page("plot-read-only");
    page.mutate(|state| state.read_only = true);
    assert_eq!(page.add_plot(&(usual() + AXES), 1).expect("no error"), (0, Rect::EMPTY));
    assert!(data(&page).is_empty() && page.selection_ids().is_empty() && !page.can_undo());
}

#[test]
fn plots_are_stored_in_the_form_every_version_reads() {
    assert_eq!(FORMAT_VERSION, 1);
    let page = open_page("plot-storage");
    page.add_plot(&(usual() + AXES + PARABOLA + "graph ff000000 1.3 dashed tan(x)"), 9).expect("plot");
    let bytes = encode(&page.view().elements, 1_000);
    let decoded = decode(&bytes).expect("decode");
    assert!(encode(&decoded.elements, 1_000) == bytes);
    let read: Vec<StrokeData> = decoded.elements.iter().map(|e| e.as_stroke().expect("stroke").data().clone()).collect();
    assert_eq!(read, data(&page));
}

#[test]
fn a_full_page_takes_a_plot() {
    let page = open_page("plot-full");
    page.mutate(|state| {
        let strokes = (0..20_000).map(|i| {
            let (x, y) = ((i % 200) as f32 * 3.0, (i / 200) as f32 * 8.0);
            let samples = [vec2(x, y), vec2(x + 2.0, y + 5.0)].iter().filter_map(|p| Sample::at(*p)).collect();
            let data = StrokeData {
                id: state.alloc_id(),
                brush: Brush::Ballpoint,
                argb: 0xFF00_0000,
                width: 1.0,
                sensitivity: 1.0,
                flags: 0,
                created_ms: 0,
                samples,
                shape: None,
            };
            Arc::new(Element::Stroke(Stroke::new(data)))
        });
        let elements: Vec<Arc<Element>> = strokes.collect();
        state.commit(elements.into());
    });
    let (n, _) = page.add_plot(&(usual() + AXES + PARABOLA), 1).expect("plot");
    assert_eq!(page.view().elements.len(), 20_000 + n);
    page.select_all(kind::ALL);
    let axes = read_axes(&page.view()).expect("found among all the ink");
    assert_eq!((axes.unit_x, axes.unit_y), (Some(1.0), Some(1.0)));
}

/// The strokes of `text` written at `at` on the proposed axes, as they are stored.
fn written(text: &str, at: DVec2, height: f64) -> Vec<Vec<Vec2>> {
    let origin = dvec2(f64::from(7.0 * CM), f64::from(5.0 * CM));
    digits::write(text, at, height).iter().map(|line| line.iter().map(|p| (origin + *p).rounded()).collect()).collect()
}

#[test]
fn numbers_give_way_to_graphs() {
    let layout = axes::Layout::new(dvec2(f64::from(CM), f64::from(CM)));
    // The numbers that are not at the first of their places: axis, tick, place; none for no number.
    for (graphs, moved) in [
        (&["x^2-3"][..], &[('y', -3, Some(3))][..]),
        (&["0,5x+1"], &[('x', -3, Some(1)), ('x', -2, Some(2)), ('y', 1, Some(4))]),
        (&["x"], &[]),
        (&["2"], &[('y', 2, Some(10))]),
        (&["sin(x)"], &[('x', -3, Some(3))]),
        (&["0,1x^3-x"], &[('x', -3, Some(2)), ('x', 3, Some(5))]),
        (&["e^x"], &[('y', 1, Some(2))]),
        (&["2x-4"], &[('x', 2, Some(2))]),
        (&["3cos(2x)"], &[('x', -4, Some(3)), ('x', -2, Some(2)), ('x', 4, Some(4)), ('y', 2, Some(1)), ('y', 3, Some(2))]),
        (&["x^2-3", "0,5x+1"], &[('x', -3, Some(1)), ('x', -2, Some(2)), ('y', -3, Some(3)), ('y', 1, Some(4))]),
    ] {
        let page = open_page("plot-places");
        let lines: String = graphs.iter().map(|term| format!("graph ff1b4fd8 1.4 solid {term}\n")).collect();
        page.add_plot(&(proposed() + "axes ff1f1f1f 0.7\n" + &lines), 1).expect("plot");
        let ink: Vec<Vec<Vec2>> =
            data(&page).iter().filter(|s| s.shape.is_none() && s.argb == 0xFF1F_1F1F).map(|s| s.samples.iter().map(|p| p.pos()).collect()).collect();
        let name = 1.15 * layout.height;
        let tip = f64::from(5.0 * CM + 14.0);
        let mut expected = written("x", dvec2(tip + 3.4, 0.33 * name), name);
        expected.extend(written("y", dvec2(-0.26 * name, -f64::from(4.0 * CM + 14.0) - 3.4 - 0.3 * name), name));
        for (axis, last) in [('x', 5), ('y', 4)] {
            for k in (-last..=last).filter(|k| *k != 0) {
                let place = moved.iter().find(|(a, at, _)| (*a, *at) == (axis, k)).map_or(Some(0), |(_, _, place)| *place);
                let Some(place) = place else {
                    continue;
                };
                let text = k.to_string();
                let places = if axis == 'x' { layout.at_x(&text, k) } else { layout.at_y(&text, k) };
                expected.extend(written(&text, places[place], layout.height));
            }
        }
        // Coordinates went through a page and back.
        let same = |a: &Vec<Vec2>, b: &Vec<Vec2>| a.len() == b.len() && a.iter().zip(b).all(|(p, q)| p.distance(*q) < 0.02);
        for line in &expected {
            assert!(ink.iter().any(|other| same(line, other)), "{graphs:?}: {:?} is missing", line[0]);
        }
        assert_eq!(ink.len(), expected.len(), "{graphs:?}");
    }
}

/// The strokes of a plot as they are before anything is remembered in them.
fn bare(description: &str) -> Vec<StrokeData> {
    let parts = draw::parts(&Spec::parse(description).expect("plot")).expect("parts");
    parts.into_iter().flat_map(|part| part.strokes).collect()
}

#[test]
fn axes_with_avoided_graphs_look_as_if_these_were_drawn() {
    let drawn = "graph ff1b4fd8 1.4 solid x^2-3\nderivative ff1b4fd8 1.4 dashed x^2-3\ntangent ff1b4fd8 2 dashed 1; x^2-3\n";
    let avoided = "avoid 1.4 x^2-3\navoid-derivative 1.4 x^2-3\navoid-tangent 2 1; x^2-3\n";
    let names = "name ff1b4fd8 f x^2-3\nname ff1b4fd8 g x\n";
    let writing = |plot: &str| {
        let strokes = bare(&(proposed() + AXES + plot + names));
        let graph = |s: &StrokeData| s.argb == 0xFF1B_4FD8 && s.width != NAME_WIDTH;
        strokes.into_iter().filter(|s| !graph(s)).collect::<Vec<StrokeData>>()
    };
    let with = writing(drawn);
    assert_eq!(with, writing(avoided));
    assert_ne!(with, writing(""));
    assert_eq!(bare(&(usual() + avoided)), [], "nothing of them is drawn");
}

#[test]
fn numbers_stand_still_while_an_axis_is_pulled() {
    let sheet = |extent: [f32; 4]| sheet(vec2(200.0, 200.0), vec2(28.34, 28.34), "1 1", extent);
    let lines = |frame: &str, rest: &str| bare(&(frame.to_owned() + rest));
    // The graph lies below the axes, until they reach down and it runs through the numbers.
    let term = "avoid 1.4 -0,3\naxes ff000000 0.7\n";
    let (short, long) = (sheet([3.0, 2.0, 5.0, 0.0]), sheet([3.0, 2.0, 5.0, 4.0]));
    let before = lines(&short, term);
    let alone = lines(&long, term);
    let area = short.lines().find(|line| line.starts_with("area")).expect("area").replace("area", "within");
    let pulled = lines(&long, &format!("{term}{area}\n"));
    let numbers = |of: &[StrokeData], among: &[StrokeData]| {
        let is_there = |s: &&StrokeData| among.iter().any(|other| other.samples == s.samples);
        of.iter().filter(|s| s.shape.is_none()).filter(|s| !is_there(s)).count()
    };
    assert_eq!(numbers(&before, &pulled), 0, "all that was written is where it was");
    assert!(numbers(&before, &alone) > 0, "without it the graph moves something");
    // Nothing gives way where there is nothing of both.
    let apart = "within 900 900 950 950\n";
    let free = lines(&long, &format!("{term}{apart}"));
    assert_eq!(numbers(&lines(&long, "axes ff000000 0.7\n"), &free), 0);
}

#[test]
fn ink_can_keep_its_colours() {
    let flags = |plot: &str| {
        let page = open_page("plot-exact");
        page.add_plot(plot, 1).expect("plot");
        let all = data(&page);
        assert!(!all.is_empty());
        all.iter().filter(|s| s.flags & crate::model::STROKE_EXACT_COLOR != 0).count() * 100 / all.len()
    };
    let plot = usual() + AXES + PARABOLA;
    assert_eq!((flags(&plot), flags(&(plot.clone() + "exact\n"))), (0, 100));
    assert!(preview(&(plot.clone() + "exact\nexact\n")).is_err() && preview(&(plot + "exact 1\n")).is_err());
}

#[test]
fn names_stand_beside_the_ends_of_their_graphs() {
    let name = 1.15 * axes::Layout::new(dvec2(f64::from(CM), f64::from(CM))).height;
    let places = |plot: &str, letters: &str| -> Vec<Vec2> {
        let page = open_page("plot-names");
        page.add_plot(&(proposed() + plot), 1).expect("plot");
        let all = data(&page);
        let of = |letter: char| {
            let own = written(&letter.to_string(), dvec2(0.0, 0.0), name);
            // The first stroke of the letter in this colour.
            let index = letters.find(letter).expect("letter");
            let stroke = all.iter().filter(|s| s.width == NAME_WIDTH && s.argb == 0xFF00_0001 + index as u32).find(|s| s.samples.len() == own[0].len());
            let at = stroke.unwrap_or_else(|| panic!("{letter} of {plot}")).samples[0].pos();
            at - own[0][0]
        };
        letters.chars().map(of).collect()
    };
    let near = |got: Vec2, x: f64, y: f64| assert!(got.distance(vec2(x as f32, y as f32)) < 0.03, "{got:?} instead of {x} {y}");
    let cm = f64::from(CM);
    let (right, top) = (5.0 * cm + 5.0, 4.0 * cm + 5.0); // 9 pt before the tips
    // Right of the end of a line that leaves at the right, and of one that leaves at the top.
    let both = places("axes ff1f1f1f 0.7\ngraph ff000001 1.4 solid x^2-3\ngraph ff000002 1.4 solid 0,5x+1\nname ff000001 f x^2-3\nname ff000002 g 0,5x+1\n", "fg");
    near(both[0], (top / cm + 3.0).sqrt() * cm + 4.0, -top + 0.9 * name);
    near(both[1], right + 4.0, -(0.5 * right / cm + 1.0) * cm + 0.9 * name);
    // The same with the axes on the page already.
    let later = places("graph ff000001 1.4 solid x^2-3\ngraph ff000002 1.4 solid 0,5x+1\nname ff000001 f x^2-3\nname ff000002 g 0,5x+1\n", "fg");
    assert_eq!(later, both);
    // Another graph runs through the first place: left of the end.
    let crossed = places("graph ff000009 1.4 solid x+1\ngraph ff000001 1.4 solid x^2-3\nname ff000001 f x^2-3\n", "f");
    near(crossed[0], (top / cm + 3.0).sqrt() * cm - 0.4 * name - 4.0, -top + 0.9 * name);
    // Two graphs with the same end: the second name goes elsewhere.
    let twice = places("graph ff000001 1.4 solid 2\ngraph ff000002 1.4 solid 2\nname ff000001 f 2\nname ff000002 g 2\n", "fg");
    assert!(twice[0].distance(twice[1]) > 5.0, "{twice:?}");
    // Nothing to be seen, nothing to be named.
    let page = open_page("plot-names-none");
    assert_eq!(page.add_plot(&(proposed() + "name ff000001 f x^2+99\n"), 1).expect("plot").0, 0);
}

/// Checks what is read from the selection.
#[track_caller]
fn assert_axes(page: &Page, origin: Vec2, tick: Vec2, units: (Option<f64>, Option<f64>), area: Rect) {
    let axes = read_axes(&page.view()).expect("axes");
    let near = |a: f32, b: f32| (a - b).abs() < 0.01;
    assert!(near(axes.origin.x, origin.x) && near(axes.origin.y, origin.y), "{axes:?}, origin {origin:?}");
    assert!(near(axes.tick.x, tick.x) && near(axes.tick.y, tick.y), "{axes:?}, tick {tick:?}");
    assert!(near(axes.area.l, area.l) && near(axes.area.t, area.t) && near(axes.area.r, area.r) && near(axes.area.b, area.b), "{axes:?}, area {area:?}");
    let same = |a: Option<f64>, b: Option<f64>| a.is_some() == b.is_some() && (a.unwrap_or(0.0) - b.unwrap_or(0.0)).abs() < 1e-9;
    assert!(same(axes.unit_x, units.0) && same(axes.unit_y, units.1), "{axes:?}, units {units:?}");
}

/// The usual coordinate system on a page of its own.
fn usual_axes(name: &str) -> Arc<Page> {
    let page = open_page(name);
    page.add_plot(&(usual() + AXES + PARABOLA), 1).expect("plot");
    page.select_all(kind::ALL);
    page
}

const USUAL_AREA: Rect = Rect { l: CM, t: CM, r: 13.0 * CM, b: 9.0 * CM };

#[test]
fn axes_are_read_back_on_every_scale() {
    let units = [
        ("0.5 1", (0.5, 1.0)),
        ("2 5", (2.0, 5.0)),
        ("10 pi", (10.0, f64::from(PI))),
        ("pi 0.25", (f64::from(PI), 0.25)),
        ("0.01 1000", (0.01, 1000.0)),
        ("0.7 0.35", (0.7, 0.35)),
        ("3 1.25", (3.0, 1.25)),
    ];
    for tick in [vec2(CM, CM), vec2(14.17, CM), vec2(CM, 14.17), vec2(56.68, 56.68), vec2(20.0, 25.0)] {
        for (text, (x, y)) in units {
            for decimal in [',', '.'] {
                let origin = vec2(400.0, 500.0);
                let page = open_page("plot-read");
                let plot = frame(origin, tick, text, [5.0, 6.0, 7.0, 4.5]) + &format!("decimal {decimal}\n") + AXES + "graph ff000000 1 solid sin(x)";
                page.add_plot(&plot, 1).expect("plot");
                page.select_all(kind::ALL);
                let axes = read_axes(&page.view()).unwrap_or_else(|| panic!("{plot}"));
                let near = |a: Option<f64>, b: f64| a.is_some_and(|a| (a - b).abs() < 1e-6 * b);
                assert!(near(axes.unit_x, x) && near(axes.unit_y, y), "{plot} {axes:?}");
                assert!(axes.origin.distance(origin) < 1e-3 && axes.tick.distance(tick) < 1e-3, "{plot} {axes:?}");
            }
        }
    }
}

#[test]
fn axes_are_read_back_in_parts_of_pi() {
    for (k, m) in (1..=12).flat_map(|k| (1..=12).map(move |m| (k, m))) {
        let unit = f64::from(k) * std::f64::consts::PI / f64::from(m);
        let page = open_page("plot-pi");
        page.add_plot(&(sheet(vec2(300.0, 400.0), vec2(12.0, 12.0), &format!("{unit} 1"), [24.0, 5.0, 24.0, 5.0]) + AXES), 1).expect("plot");
        page.select_all(kind::ALL);
        // A number stands at every whole π, and all of them say which part it is.
        let read = read_axes(&page.view()).expect("axes").unit_x.expect("a unit");
        assert!((read - unit).abs() <= 1e-15 * unit, "{k}π/{m}: {read}");
    }
}

#[test]
fn axes_are_read_after_moving_stretching_and_storing() {
    let one = (Some(1.0), Some(1.0));
    let page = usual_axes("plot-moved");
    let origin = vec2(7.0 * CM, 5.0 * CM);
    assert_axes(&page, origin, vec2(CM, CM), one, USUAL_AREA);
    for m in [
        [1.0, 0.0, 0.0, 1.0, 37.123, -11.77],
        [0.4, 0.0, 0.0, 0.4, 10.0, 20.0],
        [3.0, 0.0, 0.0, 3.0, -100.0, 5.5],
        // One edge of the selection pulled, then the other one.
        [1.7, 0.0, 0.0, 1.0, 0.0, 0.0],
        [1.0, 0.0, 0.0, 0.6, 0.0, 90.0],
        // A turn by nothing leaves rounding errors.
        [1.0, 1e-7, -1e-7, 1.0, 0.0, 0.0],
    ] {
        let page = usual_axes("plot-moved");
        let matrix = Affine::from_array(m);
        page.selection_transform(&matrix).expect("transform");
        let (l, r) = (matrix.apply(vec2(USUAL_AREA.l, USUAL_AREA.t)), matrix.apply(vec2(USUAL_AREA.r, USUAL_AREA.b)));
        assert_axes(&page, matrix.apply(origin), vec2(CM * m[0], CM * m[3]), one, Rect { l: l.x, t: l.y, r: r.x, b: r.y });
        // Again, after the page has been closed.
        page.save().expect("save");
        let page = Page::open(page.path()).expect("open");
        assert!(read_axes(&page.view()).is_none(), "nothing is selected");
        page.select_all(kind::ALL);
        assert_axes(&page, matrix.apply(origin), vec2(CM * m[0], CM * m[3]), one, Rect { l: l.x, t: l.y, r: r.x, b: r.y });
    }
    // Ten small steps add their rounding errors up.
    let page = usual_axes("plot-steps");
    for i in 0..10 {
        let s = if i % 2 == 0 { 0.7 } else { 1.3 };
        page.selection_transform(&Affine::from_array([s, 0.0, 0.0, s, 3.3, 1.7])).expect("transform");
    }
    assert_eq!(read_axes(&page.view()).map(|a| (a.unit_x, a.unit_y)), Some(one));
}

/// What the hand draws into a coordinate system is no part of it, however much it looks like that at its beginning.
#[test]
fn figures_in_the_axes_are_no_axes_no_ticks_and_no_graphs() {
    let page = usual_axes("plot-figures");
    let one = (Some(1.0), Some(1.0));
    let assert_same = |what: &str| {
        page.select_all(kind::ALL);
        assert_axes(&page, vec2(7.0 * CM, 5.0 * CM), vec2(CM, CM), one, USUAL_AREA);
        assert_eq!(read_axes(&page.view()).map(|axes| axes.functions), Some(1), "{what}");
    };
    assert_same("alone");
    let at = |x: f32, y: f32| vec2((7.0 + x) * CM, (5.0 - y) * CM);
    let figures = [
        ("an arrow along an axis and up", bent(&[at(-2.0, 0.5), at(3.0, 0.5), at(3.0, 2.0)], true)),
        ("a line along a tick and on", bent(&[at(0.5, -0.1), at(0.5, 0.1), at(1.5, 1.0)], false)),
        ("a curve", smooth(&[at(-3.0, -2.0), at(0.0, 2.5), at(3.0, -1.0)], false)),
        ("a closed curve", smooth(&[at(1.0, 1.0), at(2.0, 2.5), at(3.0, 1.0)], true)),
    ];
    for (what, figure) in figures {
        page.add_stroke(|id| Stroke::new(figure_data(id, &figure)));
        assert_same(what);
    }
    // Without the graph of the app there is none.
    let page = open_page("plot-figures-only");
    page.add_plot(&(usual() + AXES), 1).expect("plot");
    page.add_stroke(|id| Stroke::new(figure_data(id, &smooth(&[at(-3.0, -2.0), at(0.0, 2.5), at(3.0, -1.0)], false))));
    page.select_all(kind::ALL);
    assert_eq!(read_axes(&page.view()).map(|axes| axes.functions), Some(0));
}

#[test]
fn axes_are_read_in_any_colour() {
    let page = usual_axes("plot-colours");
    page.selection_set_color(0xFF25_63EB);
    page.selection_set_exact(true);
    assert!(data(&page).iter().all(|stroke| stroke.has_exact_color()));
    assert_axes(&page, vec2(7.0 * CM, 5.0 * CM), vec2(CM, CM), (Some(1.0), Some(1.0)), USUAL_AREA);
}

#[test]
fn a_graph_added_later_lies_on_the_first_one() {
    let page = usual_axes("plot-later");
    page.selection_transform(&Affine::from_array([1.0, 0.0, 0.0, 1.0, 50.0, 25.0])).expect("move");
    let first = data(&page);
    let axes = read_axes(&page.view()).expect("axes");
    let plot = format!(
        "origin {} {}\nticks {} {}\nunits {} {}\narea {} {} {} {}\n{PARABOLA}",
        axes.origin.x,
        axes.origin.y,
        axes.tick.x,
        axes.tick.y,
        axes.unit_x.expect("x"),
        axes.unit_y.expect("y"),
        axes.area.l,
        axes.area.t,
        axes.area.r,
        axes.area.b
    );
    page.add_plot(&plot, 2).expect("plot");
    let all = data(&page);
    let (old, new) = (&first[first.len() - 1].samples, &all[all.len() - 1].samples);
    for p in new {
        let distance = old.windows(2).map(|w| {
            let at = |s: &Sample| dvec2(f64::from(s.x), f64::from(s.y));
            at(p).distance_to_segment(at(&w[0]), at(&w[1]))
        });
        assert!(distance.fold(f64::INFINITY, f64::min) < 0.05, "{p:?}");
    }
}

/// Selects the strokes of numbers whose bounds lie in `area` (in cm).
fn select_writing(page: &Page, area: [f32; 4]) -> usize {
    let [l, t, r, b] = area.map(|v| v * CM);
    let inside = |s: &StrokeData| s.shape.is_none() && s.samples.len() < 100 && s.samples.iter().all(|p| p.x >= l && p.x <= r && p.y >= t && p.y <= b);
    let ids: Vec<u64> = data(page).iter().filter(|s| inside(s)).map(|s| s.id).collect();
    page.select_ids(&ids).0
}

#[test]
fn changed_numbers_are_not_read() {
    let ten = |name: &str| {
        let page = open_page(name);
        page.add_plot(&(frame(vec2(7.0 * CM, 5.0 * CM), vec2(CM, CM), "10 2.5", [6.0, 4.0, 6.0, 4.0]) + AXES), 1).expect("plot");
        page
    };
    let after = |page: &Page| {
        page.select_all(kind::ALL);
        read_axes(&page.view()).map(|a| (a.unit_x, a.unit_y))
    };
    let (x, y) = (Some(10.0), Some(2.5));
    assert_eq!(after(&ten("plot-whole")), Some((x, y)));
    // One number gone, for example because a graph runs through it: the others still tell.
    let page = ten("plot-one-gone");
    assert_eq!(select_writing(&page, [7.6, 5.0, 8.5, 6.0]), 2, "the 10");
    page.selection_delete();
    assert_eq!(after(&page), Some((x, y)));
    // The 0 of the 10, the 1 of the 10, the minus of -10.
    for (area, name) in [([7.96, 5.0, 8.5, 6.0], "0 of 10"), ([7.6, 5.0, 7.96, 6.0], "1 of 10"), ([5.4, 5.0, 5.82, 6.0], "minus of -10")] {
        let page = ten("plot-digit-gone");
        assert_eq!(select_writing(&page, area), 1, "{name}");
        page.selection_delete();
        assert_eq!(after(&page), Some((None, y)), "{name}");
    }
    // The comma of 2,5 on the other axis, and a digit moved away.
    let page = ten("plot-comma-gone");
    let is_comma = |s: &&StrokeData| {
        let line: Vec<Vec2> = s.samples.iter().map(|p| p.pos()).collect();
        s.shape.is_none() && line.len() == 2 && line[1].x < line[0].x && (1.0..2.0).contains(&(line[1].y - line[0].y))
    };
    let comma = data(&page).iter().find(is_comma).map(|s| s.id).expect("comma");
    page.select_ids(&[comma]);
    page.selection_delete();
    assert_eq!(after(&page), Some((x, None)));
    let page = ten("plot-digit-moved");
    assert_eq!(select_writing(&page, [7.96, 5.0, 8.5, 6.0]), 1);
    page.selection_transform(&Affine::from_array([1.0, 0.0, 0.0, 1.0, 1.5, 0.0])).expect("move");
    assert_eq!(after(&page), Some((None, y)));
    // All numbers of an axis but one, then the last one.
    let page = ten("plot-one-left");
    assert!(select_writing(&page, [1.0, 5.0, 7.5, 6.0]) > 4);
    page.selection_delete();
    assert!(select_writing(&page, [8.5, 5.0, 12.5, 6.0]) > 4);
    page.selection_delete();
    assert_eq!(after(&page), Some((None, y)), "a single number could be the rest of another one");
    // Rubbed out in part with the precise eraser.
    let page = ten("plot-rubbed");
    let mut eraser = EraseSession::new(page.clone(), EraseMode::Pixel, 1.0, kind::STROKE).expect("eraser");
    eraser.move_to(&[8.1 * CM, 5.4 * CM, 8.3 * CM, 5.4 * CM], 2).expect("erase");
    assert!(eraser.end());
    assert_eq!(after(&page), Some((None, y)));
}

#[test]
fn numbers_are_read_at_each_of_their_places() {
    let origin = dvec2(f64::from(7.0 * CM), f64::from(5.0 * CM));
    let mut rng = Rng(99);
    for tick in [28.34f64, 14.17, 7.7, 56.68] {
        for (unit, decimal) in [("1 1", ','), ("0.5 20", ','), ("10 2.5", '.'), ("pi 1", ',')] {
            let extent = (100.0 / tick).floor();
            let place = |tick: f64| vec2(tick as f32, tick as f32);
            let plot = sheet(origin.rounded(), place(tick), unit, [extent as f32; 4]) + &format!("decimal {decimal}\n") + AXES;
            let spec = Spec::parse(&plot).expect("plot");
            let layout = axes::Layout::new(spec.frame.tick);
            let scales = [spec.frame.unit.x, spec.frame.unit.y].map(|unit| axes::Scale::new(unit).expect("scale"));
            for shift in 0..axes::PLACES + 3 {
                let page = open_page("plot-each-place");
                // The arrows and ticks, and some numbers of each axis at the place in question, later any.
                let shapes: Vec<StrokeData> = strokes(&spec).expect("strokes").into_iter().filter(|s| s.shape.is_some()).collect();
                let mut pen = Pen { frame: &spec.frame, flags: 0, strokes: shapes };
                let k = extent as i64;
                for (axis, scale) in scales.into_iter().enumerate() {
                    for k in [-k, -k / 2, k].into_iter().filter(|k| *k != 0) {
                        let Some(text) = scale.label(k, decimal) else {
                            continue;
                        };
                        let i = if shift < axes::PLACES { shift } else { (rng.unit() * axes::PLACES as f32) as usize % axes::PLACES };
                        let at = if axis == 0 { layout.at_x(&text, k)[i] } else { layout.at_y(&text, k)[i] };
                        for line in digits::write(&text, at, layout.height) {
                            pen.line(Ink { argb: 0xFF00_0000, width: 0.7 }, &line);
                        }
                    }
                }
                for data in pen.strokes {
                    page.add_stroke(|id| Stroke::new(StrokeData { id, ..data }));
                }
                page.select_all(kind::ALL);
                // Moved, stretched, recoloured.
                page.selection_transform(&Affine::from_array([1.3, 0.0, 0.0, 0.8, 11.0, -7.0])).expect("transform");
                page.selection_set_color(0xFFD9_483B);
                let axes = read_axes(&page.view()).expect("axes");
                let near = |a: Option<f64>, b: f64| a.is_some_and(|a| (a - b).abs() < 1e-6);
                assert!(near(axes.unit_x, spec.frame.unit.x) && near(axes.unit_y, spec.frame.unit.y), "tick {tick}, units {unit}, place {shift}: {axes:?}");
            }
        }
    }
}

#[test]
fn numbers_side_by_side_are_told_apart() {
    // Two numbers as close as two digits of one: each one is at a place of its own.
    let page = open_page("plot-side-by-side");
    let tick = vec2(12.5, 12.5);
    let spec = Spec::parse(&(sheet(vec2(300.0, 300.0), tick, "1 1", [12.0, 12.0, 12.0, 12.0]) + AXES)).expect("plot");
    let layout = axes::Layout::new(spec.frame.tick);
    let mut pen = Pen { frame: &spec.frame, flags: 0, strokes: strokes(&spec).expect("strokes").into_iter().filter(|s| s.shape.is_some()).collect() };
    let mut write = |text: &str, at: DVec2| digits::write(text, at, layout.height).iter().for_each(|line| pen.line(Ink { argb: 0xFF00_0000, width: 0.7 }, line));
    write("-2", layout.at_y("-2", -2)[0]);
    write("3", layout.at_y("3", 3)[0]);
    write("5", layout.at_x("5", 5)[1]);
    write("10", layout.at_x("10", 10)[2]);
    let at = layout.at_x("11", 11)[3];
    let beside = layout.at_x("10", 10)[2].x + (digits::width("10") + 0.24) * layout.height;
    write("11", dvec2(beside, at.y));
    assert!((beside - at.x).abs() < 0.1 * layout.height, "the place is that close: {beside} {}", at.x);
    for data in pen.strokes {
        page.add_stroke(|id| Stroke::new(StrokeData { id, ..data }));
    }
    page.select_all(kind::ALL);
    assert_eq!(read_axes(&page.view()).map(|a| (a.unit_x, a.unit_y)), Some((Some(1.0), Some(1.0))));
}

/// The numbers at the x axis of a plot as boxes, by which of its strokes stand side by side, and
/// the graphs of a plot. Numbers are black, graphs are not.
fn numbers_and_graphs(page: &Page) -> (Vec<Rect>, Vec<StrokeData>) {
    let (ink, graphs): (Vec<_>, Vec<_>) = data(page).into_iter().filter(|s| s.shape.is_none()).partition(|s| s.argb == 0xFF1F_1F1F);
    let axis = 5.0 * CM;
    let mut boxes: Vec<Rect> = Vec::new();
    for stroke in ink {
        let area = Rect::from_points(stroke.samples.iter().map(|p| p.pos()));
        if (area.t - axis).abs().min((area.b - axis).abs()) > 13.0 {
            continue;
        }
        match boxes.last_mut() {
            Some(last) if area.l < last.r + 3.0 && area.r > last.l && (last.b - area.b).abs() < 5.0 => *last = last.union(&area),
            _ => boxes.push(area),
        }
    }
    (boxes, graphs)
}

/// How many of `boxes` a graph runs through.
fn struck_through(boxes: &[Rect], graphs: &[StrokeData]) -> usize {
    let inside = |area: &Rect, p: Vec2| p.x > area.l && p.x < area.r && p.y > area.t && p.y < area.b;
    let runs = |area: &Rect, graph: &StrokeData| {
        let points: Vec<Vec2> = graph.samples.iter().map(|p| p.pos()).collect();
        points.windows(2).any(|w| (0..=20).any(|i| inside(area, w[0] + (w[1] - w[0]) * (i as f32 / 20.0))))
    };
    boxes.iter().filter(|area| graphs.iter().any(|graph| runs(area, graph))).count()
}

#[test]
fn waves_strike_no_number_through() {
    // In units of π every tick of the x axis is a zero of one of them.
    for (extent, graphs, least) in [
        (3.0, &["graph ff000001 1.4 solid sin(x)"][..], 6),
        (3.0, &["graph ff000001 1.4 solid tan(x)"], 6),
        (5.0, &["graph ff000001 1.4 solid sin(x)", "graph ff000002 1.4 solid cos(x)"], 5),
        (5.0, &["graph ff000001 1.4 solid 2sin(x)", "derivative ff000001 1.4 dashed 2sin(x)"], 5),
    ] {
        let page = open_page("plot-waves");
        let axes = sheet(vec2(7.0 * CM, 5.0 * CM), vec2(CM, CM), "pi 1", [extent, 4.0, extent, 4.0]) + "axes ff1f1f1f 0.7\n";
        page.add_plot(&(axes + &graphs.join("\n")), 1).expect("plot");
        let (numbers, lines) = numbers_and_graphs(&page);
        // One of the boxes is the name of the axis.
        assert!(numbers.len() > least, "{graphs:?}: {numbers:?}");
        assert_eq!(struck_through(&numbers, &lines), 0, "{graphs:?}");
        page.select_all(kind::ALL);
        assert_eq!(read_axes(&page.view()).map(|a| (a.unit_x, a.unit_y)), Some((Some(std::f64::consts::PI), Some(1.0))));
    }
}

#[test]
fn an_axis_always_keeps_a_scale() {
    // This graph runs through every place of every number of the x axis.
    let page = open_page("plot-everywhere");
    page.add_plot(&(sheet(vec2(7.0 * CM, 5.0 * CM), vec2(CM, CM), "10 1", [5.0, 4.0, 5.0, 4.0]) + "axes ff1f1f1f 0.7\n" + "graph ff000001 1.4 solid sin(x)\n"), 1).expect("plot");
    let (numbers, _) = numbers_and_graphs(&page);
    assert_eq!(numbers.len(), 3, "two numbers and the name of the axis: {numbers:?}");
    page.select_all(kind::ALL);
    assert_eq!(read_axes(&page.view()).map(|a| (a.unit_x, a.unit_y)), Some((Some(10.0), Some(1.0))));
}

#[test]
fn names_keep_clear_of_axes_numbers_and_each_other() {
    let name = 1.15 * axes::Layout::new(dvec2(f64::from(CM), f64::from(CM))).height as f32;
    for terms in [
        &["1/x", "1/x^2"][..],
        &["1/x", "x"],
        &["1/x", "e^-x", "x"],
        &["e^-x", "x*e^-x"],
        &["sin(x)", "cos(x)"],
        &["sin(x)", "sin(2x)"],
        &["2sin(3x)", "x"],
        &["x^2", "sqrt(x)"],
        &["ln(x)", "1/x"],
        &["x^3-3x", "3x^2-3"],
        &["e^-x^2", "0"],
        &["sqrt(-x)", "x^2-3"],
    ] {
        for extent in [[5.0, 4.0, 5.0, 4.0], [3.0, 3.0, 3.0, 3.0]] {
            let (origin, tick) = (vec2(7.0 * CM, 5.0 * CM), vec2(CM, CM));
            let mut plot = sheet(origin, tick, "1 1", extent) + "axes ff1f1f1f 0.7\n";
            for (term, letter) in terms.iter().zip(["f", "g", "h"]) {
                plot += &format!("graph ff000009 1.4 solid {term}\nname ff000001 {letter} {term}\n");
            }
            let page = open_page("plot-names-clear");
            page.add_plot(&plot, 1).expect("plot");
            let bounds = |s: &StrokeData| Rect::from_points(s.samples.iter().map(|p| p.pos()));
            let all = data(&page);
            let names: Vec<Rect> = all.iter().filter(|s| s.argb == 0xFF00_0001).map(bounds).collect();
            assert!(!names.is_empty());
            let tip = origin.x + extent[2] * CM + 14.0;
            let axes = [
                Rect { l: origin.x - extent[0] * CM, t: origin.y, r: tip, b: origin.y },
                Rect { l: tip - 6.0, t: origin.y - 2.8, r: tip, b: origin.y + 2.8 },
                Rect { l: origin.x, t: origin.y - extent[1] * CM - 14.0, r: origin.x, b: origin.y + extent[3] * CM },
            ];
            let numbers: Vec<Rect> = all.iter().filter(|s| s.argb == 0xFF1F_1F1F && s.shape.is_none()).map(bounds).collect();
            let touch = |a: &Rect, b: &Rect, gap: f32| a.l < b.r + gap && a.r > b.l - gap && a.t < b.b + gap && a.b > b.t - gap;
            for area in &names {
                assert!(axes.iter().all(|axis| !touch(area, axis, 0.0)), "{terms:?} {extent:?}: {area:?} is on an axis");
                assert!(numbers.iter().all(|number| !touch(area, number, 3.0)), "{terms:?} {extent:?}: {area:?} is beside a number");
            }
            // The strokes of one letter lie together, those of two do not.
            let apart = |a: &Rect, b: &Rect| (a.l - b.l).abs().max((a.t - b.t).abs()) > name;
            let letters = names.iter().enumerate().filter(|(i, a)| names[..*i].iter().all(|b| apart(a, b) || !touch(a, b, 0.0))).count();
            assert!(letters >= terms.len().min(names.len()), "{terms:?} {extent:?}: {names:?}");
            assert_eq!(struck_through(&names, &all.iter().filter(|s| s.argb == 0xFF00_0009).cloned().collect::<Vec<_>>()), 0, "{terms:?} {extent:?}");
        }
    }
}

#[test]
fn axes_with_larger_digits_are_read() {
    // Digits of .27 ticks, a 1 in the middle, the names beside the arrows, ticks closer to the ends.
    let page = open_page("plot-larger-digits");
    let origin = dvec2(f64::from(7.0 * CM), f64::from(5.0 * CM));
    let tick = dvec2(f64::from(CM), f64::from(CM));
    let layout = axes::Layout::with_digits(tick, 0.27);
    assert!(layout.height > axes::Layout::new(tick).height + 0.4);
    let spec = Spec::parse(&(usual() + AXES)).expect("plot");
    let shapes = strokes(&spec).expect("strokes").into_iter().filter(|s| s.shape.is_some());
    let mut pen = Pen { frame: &spec.frame, flags: 0, strokes: shapes.collect() };
    let ink = Ink { argb: 0xFF1F_1F1F, width: 0.9 };
    let mut write = |text: &str, at: DVec2, height: f64| digits::write(text, at, height).iter().for_each(|line| pen.line(ink, line));
    for k in (-5..=5i64).filter(|k| *k != 0) {
        let text = k.to_string();
        let mut at = layout.at_x(&text, k)[0];
        at.x += if k.abs() == 1 { 0.09 * layout.height } else { 0.0 };
        write(&text, at, layout.height);
        if k.abs() < 4 {
            write(&text, layout.at_y(&text, k)[0], layout.height);
        }
    }
    write("x", dvec2(6.0 * tick.x - 4.0, 12.2), 1.15 * layout.height);
    write("y", dvec2(-11.0, -4.0 * tick.y + 6.6), 1.15 * layout.height);
    for data in pen.strokes {
        page.add_stroke(|id| Stroke::new(StrokeData { id, ..data }));
    }
    page.select_all(kind::ALL);
    assert_axes(&page, origin.rounded(), vec2(CM, CM), (Some(1.0), Some(1.0)), USUAL_AREA);
    page.selection_transform(&Affine::from_array([0.7, 0.0, 0.0, 1.4, 5.0, 5.0])).expect("transform");
    assert_eq!(read_axes(&page.view()).map(|a| (a.unit_x, a.unit_y)), Some((Some(1.0), Some(1.0))));
}

#[test]
fn the_functions_in_axes_are_counted() {
    for (graphs, functions) in [
        ("", 0),
        ("graph ff000000 1.4 solid x^2-3\n", 1),
        ("graph ff000000 1.4 solid 1/x\nderivative ff000000 1.4 dashed 1/x\ntangent ff000000 1.4 dashed 1; 1/x\n", 1),
        ("graph ff000000 1.4 solid x^2-3\ngraph ff000000 1.4 solid x\nname ff000000 f x^2-3\nname ff000000 g x\n", 2),
        ("graph ff000000 1.4 solid x\ngraph ff000000 1.4 solid x-9\ngraph ff000000 1.4 solid 2\nname ff000000 f x\nname ff000000 h 2\n", 3),
        ("graph ff000000 1.4 solid x^2-3\nderivative ff000000 1.4 dashed x^2-3\nname ff000000 f x^2-3\nname ff000000 f' x^2-3\n", 1),
        // Only functions count, and this is none.
        ("derivative ff000000 1.4 dashed x^2-3\nname ff000000 g' x^2-3\n", 0),
    ] {
        let page = open_page("plot-count");
        page.add_plot(&(proposed() + AXES + graphs), 1).expect("plot");
        page.select_all(kind::ALL);
        assert_eq!(read_axes(&page.view()).map(|a| (a.unit_x, a.functions)), Some((Some(1.0), functions)), "{graphs}");
        page.selection_transform(&Affine::from_array([1.8, 0.0, 0.0, 1.8, 5.0, 5.0])).expect("transform");
        assert_eq!(read_axes(&page.view()).map(|a| a.functions), Some(functions), "{graphs}");
    }
}

/// Draws `rounds` random coordinate systems, reads them back, stretched and rubbed out in part, and
/// returns how many there were, how many scales could not be read although all numbers are there,
/// and how many were read wrongly after digits had been rubbed out.
fn read_random_axes(seed: u64, rounds: usize) -> [usize; 3] {
    const TERMS: [&str; 14] =
        ["x^2-3", "0,5x+1", "sin(x)", "tan(x)", "1/x", "e^x", "2", "0", "ln(x)", "x^3-2x", "3cos(5x)", "sqrt(9-x^2)", "abs(x)-1", "sin(1/x)"];
    const UNITS: [f64; 14] = [1.0, 0.5, 2.0, 5.0, 10.0, 20.0, 50.0, 100.0, 0.25, 0.1, 0.0125, 1000.0, std::f64::consts::PI, std::f64::consts::FRAC_PI_2];
    let mut rng = Rng(seed);
    let page = open_page("plot-random");
    let mut result = [0; 3];
    for _ in 0..rounds {
        let mut pick = |n: usize| (rng.unit() * n as f32) as usize % n;
        let mut tick = || [28.34f32, 14.17, 28.34, 5.0 + pick(700) as f32 / 10.0][pick(4)];
        let tick = vec2(tick(), tick());
        let unit = [UNITS[pick(14)], UNITS[pick(14)]];
        let extent = [pick(12), 1 + pick(12), 1 + pick(12), pick(12)].map(|n| n as f32);
        let decimal = [',', '.'][pick(2)];
        let origin = vec2(100.0 + pick(5_000) as f32 / 16.0, 100.0 + pick(5_000) as f32 / 16.0);
        let units = unit.map(|u| if u == std::f64::consts::PI { "pi".to_owned() } else { u.to_string() }).join(" ");
        let mut plot = sheet(origin, tick, &units, extent) + &format!("axes ff000000 {}\ndecimal {decimal}\n", [0.6, 0.7, 1.0][pick(3)]);
        for letter in ["f", "g", "h"].into_iter().take(pick(4)) {
            let term = TERMS[pick(14)];
            plot += &format!("graph ff000000 1.4 solid {term}\nname ff000000 {letter} {term}\n");
            match pick(4) {
                0 => plot += &format!("derivative ff000000 1.4 dashed {term}\n"),
                1 => plot += &format!("tangent ff000000 1.4 dashed 1; {term}\n"),
                _ => {}
            }
        }
        page.select_all(kind::ALL);
        page.selection_delete();
        page.add_plot(&plot, 1).unwrap_or_else(|e| panic!("{e}: {plot}"));
        page.select_all(kind::ALL);
        // How many numbers each axis has with room for all of them.
        let layout = axes::Layout::new(dvec2(f64::from(tick.x), f64::from(tick.y)));
        let has_scale = |axis: usize| {
            let (before, after, tick) = [(extent[0], extent[2], tick.x), (extent[3], extent[1], tick.y)][axis];
            let scale = axes::Scale::new(unit[axis]).expect("scale");
            let labels: Vec<(i64, f64)> =
                (-(before as i64)..=after as i64).filter(|k| *k != 0).filter_map(|k| Some((k, digits::width(&scale.label(k, decimal)?)))).collect();
            let shown = |step: i64| labels.iter().filter(move |(k, _)| k % step == 0);
            let fits = |step: &i64| {
                let widest = shown(*step).map(|(_, width)| *width).fold(0.0, f64::max);
                (if axis == 0 { widest + 0.8 } else { 1.4 }) * layout.height <= *step as f64 * f64::from(tick)
            };
            [1, 2, 5, 10, 20].iter().find(|step| fits(step)).is_some_and(|step| shown(*step).count() >= 2)
        };
        let is_true = |read: Option<f64>, axis: usize| read.is_none_or(|read| (read - unit[axis]).abs() < 1e-9 * unit[axis]);
        let mut check = |what: &str| {
            let axes = read_axes(&page.view()).unwrap_or_else(|| panic!("no axes, {what}: {plot}"));
            for (axis, read) in [axes.unit_x, axes.unit_y].into_iter().enumerate() {
                assert!(is_true(read, axis), "{read:?} on axis {axis}, {what}: {plot}");
                if read.is_none() && has_scale(axis) {
                    println!("no scale on axis {axis}, {what}: {plot}");
                    result[1] += 1;
                }
            }
        };
        check("as drawn");
        let mut size = || 0.4 + pick(300) as f32 / 100.0;
        page.selection_transform(&Affine::from_array([size(), 0.0, 0.0, size(), 3.3, 1.7])).expect("transform");
        check("stretched");
        // Some digits are rubbed out: the scale is right or unknown.
        let writing: Vec<u64> = data(&page).iter().filter(|s| s.shape.is_none() && s.samples.len() < 80).map(|s| s.id).collect();
        let gone: Vec<u64> = (0..1 + pick(4)).filter_map(|_| writing.get(pick(writing.len().max(1))).copied()).collect();
        page.select_ids(&gone);
        page.selection_delete();
        page.select_all(kind::ALL);
        let axes = read_axes(&page.view()).expect("axes");
        for (axis, read) in [axes.unit_x, axes.unit_y].into_iter().enumerate() {
            if !is_true(read, axis) {
                println!("{read:?} on axis {axis} without some digits: {plot}");
                result[2] += 1;
            }
        }
        result[0] += 1;
    }
    result
}

#[test]
fn random_axes_are_read_or_asked_about() {
    let [drawn, unread, wrong] = read_random_axes(2_026, 400);
    assert!(unread * 100 <= drawn && wrong * 100 <= drawn, "of {drawn} {unread} were not read, {wrong} read wrongly after digits were rubbed out");
}

#[test]
#[ignore = "some minutes: cargo test -p bn-core --release -- --ignored --nocapture many_random"]
fn many_random_axes_and_descriptions() {
    let start = std::time::Instant::now();
    let (mut sum, mut described) = ([0; 3], [0; 2]);
    for seed in 1.. {
        for (all, new) in described.iter_mut().zip(random_descriptions(seed * 6_007, 20_000)) {
            *all += new;
        }
        for (all, new) in sum.iter_mut().zip(read_random_axes(seed * 7_919, 2_000)) {
            *all += new;
        }
        if start.elapsed().as_secs() > 180 {
            break;
        }
    }
    println!("{described:?} descriptions drawn, refused; {sum:?} axes drawn, not read, read wrongly after digits were rubbed out");
    assert!(sum[1] * 100 <= sum[0] && sum[2] * 100 <= sum[0]);
}

#[test]
fn what_is_no_coordinate_system_is_not_taken_for_one() {
    let page = open_page("plot-none");
    assert!(read_axes(&page.view()).is_none(), "empty page");
    // Without its ticks, without one axis, without its numbers.
    let drop = |keep: &dyn Fn(&StrokeData) -> bool| {
        let page = usual_axes("plot-drop");
        page.select_ids(&data(&page).iter().filter(|s| keep(s)).map(|s| s.id).collect::<Vec<_>>());
        read_axes(&page.view()).map(|a| (a.unit_x, a.unit_y))
    };
    let is = |s: &StrokeData, kind: ShapeKind| s.shape.as_ref().is_some_and(|shape| shape.kind == kind);
    let upright = |s: &StrokeData| s.samples[0].x == s.samples[1].x;
    assert_eq!(drop(&|_| true), Some((Some(1.0), Some(1.0))));
    assert_eq!(drop(&|s| !is(s, ShapeKind::Line)), None);
    assert_eq!(drop(&|s| !(is(s, ShapeKind::Arrow) && upright(s))), None);
    assert_eq!(drop(&|s| s.shape.is_some()), Some((None, None)));
    // Turned, even by a little; upside down.
    for m in [Affine::scale_rotate_about(vec2(100.0, 100.0), 1.0, 0.05), Affine::from_array([-1.0, 0.0, 0.0, -1.0, 400.0, 400.0])] {
        let page = usual_axes("plot-turned");
        page.selection_transform(&m).expect("turn");
        assert!(read_axes(&page.view()).is_none());
    }
    // Two of them: which one is meant?
    let page = usual_axes("plot-two");
    page.selection_duplicate(5.0, 260.0).expect("copy");
    assert!(read_axes(&page.view()).is_some(), "the copy alone");
    page.select_all(kind::ALL);
    assert!(read_axes(&page.view()).is_none());
    // Vectors drawn with the shape tool do not disturb, any number of them is no problem.
    let page = usual_axes("plot-vectors");
    let arrow = |from: Vec2, to: Vec2| {
        let shape = crate::shapes::line_shape(ShapeKind::Arrow, from, to);
        page.add_stroke(|id| {
            let samples = shape_samples(&shape);
            Stroke::new(StrokeData { id, brush: Brush::Shape, argb: 0, width: 1.0, sensitivity: 1.0, flags: 0, created_ms: 0, samples, shape: Some(shape) })
        });
    };
    arrow(vec2(5.0 * CM, 8.0 * CM), vec2(5.0 * CM, 2.0 * CM));
    arrow(vec2(5.0 * CM, 8.0 * CM), vec2(9.0 * CM, 8.0 * CM));
    page.select_all(kind::ALL);
    assert_axes(&page, vec2(7.0 * CM, 5.0 * CM), vec2(CM, CM), (Some(1.0), Some(1.0)), USUAL_AREA);
    for i in 0..3_000 {
        let at = i as f32 * 0.1;
        arrow(vec2(at, 300.0), vec2(at, 0.0));
        arrow(vec2(0.0, at), vec2(300.0, at));
    }
    page.select_all(kind::ALL);
    assert!(read_axes(&page.view()).is_none());
}

/// Draws random descriptions; how many were drawn and how many refused.
fn random_descriptions(seed: u64, rounds: usize) -> [usize; 2] {
    let words = [
        "origin", "ticks", "units", "area", "axes", "graph", "derivative", "tangent", "decimal", "solid", "dashed", "ff000000", "1", "0", "-3", "1e5", "28.34", "1e-9",
        "NaN", "inf", "pi", ";", ",", ".", "x", "1/x", "tan(x)", "x^x", "ä", "\n", "\n", "\u{0}", "avoid", "avoid-derivative", "avoid-tangent", "name", "f", "g", "h", "exact", "within",
    ];
    let mut rng = Rng(seed);
    let (mut good, mut bad) = (0, 0);
    for i in 0..rounds {
        let mut plot = String::new();
        // Every second one has a chance.
        if i % 2 == 0 {
            let mut size = || 10f32.powf(rng.range(-1.0, 3.5));
            let (tick, extent) = (vec2(size(), size()), [size(), size(), size(), size()].map(|v| v * 0.1));
            let units = format!("{} {}", size(), size());
            plot += &frame(vec2(size(), size()), tick, &units, extent);
        }
        let words_added = if i % 4 == 0 { 0.0 } else { rng.range(0.0, 14.0) };
        for _ in 0..words_added as usize {
            plot += words[(rng.unit() * words.len() as f32) as usize % words.len()];
            plot += " ";
        }
        if i % 4 == 0 {
            plot += "axes ff000000 1\ngraph ff000000 1 dashed 1/x + tan(x)\navoid 1 x\nname ff000000 g x\n";
            plot = if i % 8 == 0 { plot.replace("axes ff000000 1\n", "") } else { plot };
        }
        match preview(&plot) {
            Ok(bytes) => {
                good += 1;
                assert!(bytes.len() >= 4);
            }
            Err(_) => bad += 1,
        }
    }
    [good, bad]
}

#[test]
fn any_description_is_drawn_or_refused() {
    let [good, bad] = random_descriptions(77, 4_000);
    assert!(good > 100 && bad > 1_000, "{good} drawn, {bad} refused");
}

#[test]
#[ignore = "benchmark: cargo test -p bn-core --release -- --ignored --nocapture bench"]
fn bench_plot() {
    let three = usual() + AXES + PARABOLA + "graph ff2563eb 1.4 solid 2sin(x)\ngraph ffd9483b 1.4 solid 1/(x+3)\n";
    let page = usual_axes("plot-bench");
    let endless = usual() + "graph ff000000 1.4 solid " + &"sin(1000x)^3+".repeat(140) + "x";
    let steepest = endless.replace("graph", "derivative");
    let time = |name: &str, run: &dyn Fn()| {
        println!("{name}: {:.3} ms", crate::render_tests::time_ms(50, run));
    };
    let show = |plot: &str| drop(preview(plot).expect("plot"));
    time("check of a term", &|| assert_eq!(check("0,5x^2 - 3x + 1"), 0));
    time("preview, axes and three graphs", &|| show(&three));
    let all = usual()
        + AXES
        + "graph ff1f1f1f 1.4 solid (x^3-x^2-4x+4)/(x-1)\nderivative ff1f1f1f 1.4 dashed (x^3-x^2-4x+4)/(x-1)\n"
        + "tangent ff2563eb 0.9 solid 2; (x^3-x^2-4x+4)/(x-1)\nmark ff1f1f1f 1.1 -2; (x^3-x^2-4x+4)/(x-1)\n"
        + "mark ff1f1f1f 1.1 2; (x^3-x^2-4x+4)/(x-1)\nmark-derivative ff1f1f1f 1.1 0,5; (x^3-x^2-4x+4)/(x-1)\n"
        + "name ff1f1f1f f (x^3-x^2-4x+4)/(x-1)\nname ff1f1f1f f' (x^3-x^2-4x+4)/(x-1)\n";
    time("preview, a hole, a derivative, a tangent, three crosses, two names", &|| show(&all));
    time("preview, tan(x)", &|| show(&(usual() + "graph ff000000 1.4 solid tan(x)")));
    time("preview, whole budget (sin(1000x))", &|| show(&(usual() + "graph ff000000 1.4 solid sin(1000x)")));
    time("preview, whole budget, longest term", &|| show(&endless));
    time("the same of its derivative", &|| show(&steepest));
    time("commit to an empty page", &|| assert!(open_page("plot-bench-commit").add_plot(&three, 1).expect("plot").0 > 50));
    time("read the axes", &|| assert!(read_axes(&page.view()).is_some()));
}

/// Composites a premultiplied tile onto an RGB picture.
fn blend(rgb: &mut [u8], tile: &[u8]) {
    for (pixel, ink) in rgb.chunks_exact_mut(3).zip(tile.chunks_exact(4)) {
        for c in 0..3 {
            pixel[c] = (u32::from(ink[c]) + u32::from(pixel[c]) * (255 - u32::from(ink[3])) / 255).min(255) as u8;
        }
    }
}

/// The page on squared paper (5 mm, as `PaperPainter` draws it) as a picture.
pub(super) fn picture(page: &Page, vp: &Viewport, square: f32) -> Vec<u8> {
    let mut rgb = vec![255u8; (vp.width * vp.height * 3) as usize];
    let mut tile = vec![0u8; vp.byte_len()];
    let (w, h) = (vp.width as f32 / vp.scale, vp.height as f32 / vp.scale);
    for k in 0..200 {
        let at = k as f32 * square;
        for line in [[vec2(at, -9.0), vec2(at, vp.origin.y + h + 9.0)], [vec2(-9.0, at), vec2(vp.origin.x + w + 9.0, at)]] {
            fill_contours(&polyline_contours(&line, 0.225, CapStyle::Round), 0x2400_0000, vp, &mut tile).expect("fill");
            blend(&mut rgb, &tile);
        }
    }
    render_tile(&page.view(), Layer::Ink, vp, 0, &mut tile).expect("render");
    blend(&mut rgb, &tile);
    rgb
}

/// Writes pictures of plots to `target/test-out/plot-*.png` to be looked at.
#[test]
fn plots_to_look_at() {
    let page = open_page("plot-look");
    let area = |l: f32, t: f32, r: f32, b: f32| format!("area {} {} {} {}\n", l * CM, t * CM, r * CM, b * CM);
    let graphs = "graph ff1f1f1f 1.4 solid x^2-3\ngraph ff1b4fd8 1.4 solid 0,5x+1\nname ff1f1f1f f x^2-3\nname ff1b4fd8 g 0,5x+1\n";
    page.add_plot(&(proposed() + "axes ff1f1f1f 0.7\n" + graphs + "tangent ff1f1f1f 1.4 dashed 1; x^2-3\n"), 1).expect("plot");
    let vp = viewport(Rect { l: 0.5 * CM, t: 0.0, r: 13.5 * CM, b: 9.5 * CM }, 3.0);
    write_png("plot-sheet.png", &vp, &picture(&page, &vp, CM / 2.0));
    // The measures of the axes, large.
    let page = open_page("plot-look-measures");
    let origin = vec2(66.6667, 88.3333);
    let small = sheet(origin, vec2(CM, CM), "1 1", [1.0, 2.0, 2.0, 1.0]);
    page.add_plot(&(small + "axes ff1f1f1f 0.7\ngraph ff1f1f1f 1.4 solid 0,45(x-0,3)^2+0,35\n"), 1).expect("plot");
    let vp = viewport(Rect { l: 0.0, t: 0.0, r: 1280.0 / 6.0, b: 800.0 / 6.0 }, 12.0);
    let mut grid = vec![255u8; (vp.width * vp.height * 3) as usize];
    let mut tile = vec![0u8; vp.byte_len()];
    for k in -8..=9 {
        let (x, y) = (origin.x + k as f32 * 0.5 * CM, origin.y + k as f32 * 0.5 * CM);
        for line in [[vec2(x, 0.0), vec2(x, 140.0)], [vec2(0.0, y), vec2(220.0, y)]] {
            fill_contours(&polyline_contours(&line, 0.27, CapStyle::Round), 0x2400_0000, &vp, &mut tile).expect("fill");
            blend(&mut grid, &tile);
        }
    }
    render_tile(&page.view(), Layer::Ink, &vp, 0, &mut tile).expect("render");
    blend(&mut grid, &tile);
    write_png("plot-measures.png", &vp, &grid);

    let page = open_page("plot-look-scales");
    let mut y = 0.0;
    for (ticks, units, decimal, extent) in [
        ((1.0, 1.0), "pi 0.5", ',', 6.0),
        ((0.5, 1.0), "1 10", ',', 6.0),
        ((1.0, 1.0), "0.25 1000", '.', 6.0),
        ((2.0, 2.0), "1 1", ',', 6.0),
        ((1.0, 1.0), "1.5707963 2", ',', 6.0),
        ((1.0, 1.0), "12345 0.0025", ',', 6.0),
    ] {
        let (tx, ty): (f32, f32) = ticks;
        let mut plot = format!("origin {} {}\nticks {} {}\nunits {units}\ndecimal {decimal}\n", 7.0 * CM, (y + 4.0) * CM, tx * CM, ty * CM);
        plot += &area(7.0 - extent, y + 0.5, 7.0 + extent, y + 7.5);
        plot += "axes ff1f1f1f 0.9\ngraph ff2563eb 1.4 solid sin(x)\nderivative ff2563eb 1.4 dashed sin(x)";
        page.add_plot(&plot, 1).expect("plot");
        y += 8.0;
    }
    let vp = viewport(Rect { l: 0.5 * CM, t: 0.0, r: 13.5 * CM, b: 24.0 * CM }, 2.2);
    write_png("plot-scales-1.png", &vp, &picture(&page, &vp, CM / 2.0));
    let vp = viewport(Rect { l: 0.5 * CM, t: 24.0 * CM, r: 13.5 * CM, b: 48.0 * CM }, 2.2);
    write_png("plot-scales-2.png", &vp, &picture(&page, &vp, CM / 2.0));

    // Numbers and names where graphs leave little room.
    let page = open_page("plot-look-crowded");
    for (i, (units, extent, graphs)) in [
        ("pi 1", [3.0, 4.0, 3.0, 4.0], &["sin(x)"][..]),
        ("pi 1", [3.0, 4.0, 3.0, 4.0], &["tan(x)"]),
        ("pi 1", [5.0, 4.0, 5.0, 4.0], &["sin(x)", "cos(x)"]),
        ("1 1", [5.0, 4.0, 5.0, 4.0], &["3sin(10x)"]),
        ("1 1", [5.0, 4.0, 5.0, 4.0], &["1/x", "1/x^2"]),
        ("1 1", [3.0, 3.0, 3.0, 3.0], &["sin(x)", "x", "sin(2x)"]),
        ("1 1", [5.0, 4.0, 5.0, 4.0], &["x^2-3", "0,5x+1"]),
        ("1 1", [5.0, 4.0, 5.0, 4.0], &["e^-x", "x*e^-x", "x"]),
    ]
    .into_iter()
    .enumerate()
    {
        let origin = vec2((6.0 + 13.0 * (i % 2) as f32) * CM, (5.0 + 10.0 * (i / 2) as f32) * CM);
        let mut plot = sheet(origin, vec2(CM, CM), units, extent) + "axes ff1f1f1f 0.7\n";
        for ((term, letter), colour) in graphs.iter().zip(["f", "g", "h"]).zip(["ff1f1f1f", "ff1b4fd8", "ffd9483b"]) {
            plot += &format!("graph {colour} 1.4 solid {term}\n");
            if graphs.len() > 1 {
                plot += &format!("name {colour} {letter} {term}\n");
            }
        }
        page.add_plot(&plot, 1).expect("plot");
    }
    let vp = viewport(Rect { l: 0.0, t: 0.0, r: 26.0 * CM, b: 40.0 * CM }, 2.0);
    write_png("plot-crowded.png", &vp, &picture(&page, &vp, CM / 2.0));

    // Rings, crosses, names with a prime, axes from 0, and what has been rubbed out.
    let page = open_page("plot-look-parts");
    let at = |i: usize, j: usize| vec2((6.0 + 13.0 * i as f32) * CM, (5.0 + 10.0 * j as f32) * CM);
    let usual = |i: usize, j: usize| sheet(at(i, j), vec2(CM, CM), "1 1", [5.0, 4.0, 5.0, 4.0]) + "axes ff1f1f1f 0.7\n";
    let cubic = "graph ff1f1f1f 1.4 solid x^3-3x\nderivative ff1b4fd8 1.4 dashed x^3-3x\nname ff1f1f1f f x^3-3x\nname ff1b4fd8 f' x^3-3x\n";
    let crosses = ["-sqrt(3)", "-1", "0", "1", "sqrt(3)", "2"].map(|x| format!("mark ff1f1f1f 1.1 {x}; x^3-3x\n")).concat();
    for plot in [
        usual(0, 0) + cubic + &crosses + "mark-derivative ff1b4fd8 1.1 1; x^3-3x\n",
        usual(1, 0) + "graph ff1f1f1f 1.4 solid (x^2-1)/(x-1)\ngraph ffd9483b 1.4 dashed (0,25x^3-x)/(x-2)-3\ngraph ff1b4fd8 0.9 solid sin(x)/x-2\n",
        sheet(at(0, 1) - vec2(5.0 * CM, -4.0 * CM), vec2(CM, CM), "1 10", [0.0, 8.0, 10.0, 0.0]) + "axes ff1f1f1f 0.7\ngraph ff1f1f1f 1.4 solid 60-0,9(x-5)^2\ngraph ff1b4fd8 1.4 solid 7x+3\nmark ff1b4fd8 1.1 0; 7x+3\n",
        usual(1, 1) + &cubic.replace("dashed x^3-3x\n", "dashed x^3-3x\ngap -0.5 0.75\n").replace("solid x^3-3x\n", "solid x^3-3x\ngap 1.2 2\n") + "without x 2\nwithout y -3\nwithout f\n",
    ] {
        page.add_plot(&plot, 1).expect("plot");
    }
    let vp = viewport(Rect { l: 0.0, t: 0.0, r: 26.0 * CM, b: 20.0 * CM }, 2.0);
    write_png("plot-parts.png", &vp, &picture(&page, &vp, CM / 2.0));
    let vp = viewport(Rect { l: 4.0 * CM, t: 1.0 * CM, r: 10.0 * CM, b: 8.0 * CM }, 7.0);
    write_png("plot-parts-large.png", &vp, &picture(&page, &vp, CM / 2.0));
    let vp = viewport(Rect { l: 17.0 * CM, t: 1.0 * CM, r: 23.0 * CM, b: 8.0 * CM }, 7.0);
    write_png("plot-rings-large.png", &vp, &picture(&page, &vp, CM / 2.0));

    // The alphabet, small as on the page and large.
    let page = open_page("plot-look-digits");
    let frame = Spec::parse(&sheet(vec2(0.0, 0.0), vec2(CM, CM), "1 1", [1.0, 1.0, 1.0, 1.0])).expect("plot").frame;
    let mut pen = Pen { frame: &frame, flags: 0, strokes: Vec::new() };
    let ink = |width: f32| Ink { argb: 0xFF1F_1F1F, width };
    for (text, x, y, height, width) in [
        ("0123456789", 14.0, 30.0, 7.1, 0.9),
        ("-10 -2,5 0.75 -2π xy", 110.0, 30.0, 7.1, 0.9),
        ("0123456789", 14.0, 80.0, 28.0, 3.0),
        ("-,.πxy", 14.0, 124.0, 28.0, 3.0),
        ("fgh", 150.0, 124.0, 28.0, 3.0),
        ("f′g′h′", 14.0, 160.0, 28.0, 3.8),
        ("f′g′h′", 150.0, 160.0, 8.2, 1.1),
        ("361", 230.0, 124.0, 28.0, 3.0),
    ] {
        for line in digits::write(text, dvec2(x, y), height) {
            pen.line(ink(width), &line);
        }
    }
    for data in pen.strokes {
        page.add_stroke(|id| Stroke::new(StrokeData { id, ..data }));
    }
    let vp = viewport(Rect { l: 0.0, t: 10.0, r: 320.0, b: 178.0 }, 5.0);
    write_png("plot-digits.png", &vp, &picture(&page, &vp, CM / 2.0));
}

/// A term as somebody might type it, `depth` parts deep.
pub(super) fn random_term(rng: &mut Rng, depth: usize) -> String {
    let number = |rng: &mut Rng| {
        let v = (f64::from(rng.range(-6.0, 6.0)) * [1.0, 2.0, 10.0][(rng.unit() * 3.0) as usize]).round() / [1.0, 2.0, 10.0][(rng.unit() * 3.0) as usize];
        let text = v.abs().to_string().replace('.', ",");
        if v < 0.0 {
            format!("(-{text})")
        } else {
            text
        }
    };
    if depth == 0 {
        return match (rng.unit() * 5.0) as usize {
            0 => number(rng),
            1 => "π".into(),
            _ => "x".into(),
        };
    }
    let kind = (rng.unit() * 12.0) as usize;
    let a = random_term(rng, depth - 1);
    match kind {
        0..=1 => format!("({a}+{})", random_term(rng, depth - 1)),
        2..=3 => format!("({a}-{})", random_term(rng, depth - 1)),
        4..=5 => format!("({a}*{})", random_term(rng, depth - 1)),
        6 => format!("({a})/({})", random_term(rng, depth - 1)),
        7 => format!("({a})^({})", [2, 3, 4, -1][(rng.unit() * 4.0) as usize]),
        8 => format!("({}*({a}))", number(rng)),
        _ => {
            let names = ["sin", "cos", "tan", "arcsin", "arctan", "sinh", "cosh", "tanh", "exp", "ln", "sqrt", "cbrt", "abs"];
            format!("{}({a})", names[(rng.unit() * names.len() as f32) as usize])
        }
    }
}
