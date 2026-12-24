//! Plots as a whole: what is drawn, how it is stored, and how it looks.

use std::f32::consts::PI;

use super::*;
use crate::erase::{EraseMode, EraseSession};
use crate::geom::{dvec2, vec2};
use crate::model::kind;
use crate::render::{fill_contours, render_tile, Viewport};
use crate::render_tests::{viewport, write_png};
use crate::storage::{decode, encode, FORMAT_VERSION};
use crate::stroke::{polyline_contours, CapStyle};
use crate::testutil::{open_page, stored, Rng};

/// Two printed squares of 5 mm.
const CM: f32 = 28.34;

const AXES: &str = "axes ff1f1f1f 0.9\n";
const PARABOLA: &str = "graph ff1f1f1f 1.4 solid 0,5x^2 - 3x + 1\n";

/// The first lines of a plot of `extent` ticks to the left, up, right and down of its origin.
fn frame(origin: Vec2, tick: Vec2, units: &str, extent: [f32; 4]) -> String {
    let [l, t, r, b] = extent;
    let area = [origin.x - l * tick.x, origin.y - t * tick.y, origin.x + r * tick.x, origin.y + b * tick.y];
    format!(
        "origin {} {}\nticks {} {}\nunits {units}\narea {} {} {} {}\n",
        origin.x, origin.y, tick.x, tick.y, area[0], area[1], area[2], area[3]
    )
}

/// The coordinate system the app proposes: 12 by 8 cm, one unit per cm.
fn usual() -> String {
    frame(vec2(7.0 * CM, 5.0 * CM), vec2(CM, CM), "1 1", [6.0, 4.0, 6.0, 4.0])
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
        (usual() + "graph ff000000 1 solid ax²+bx+c", "Name at 0"),
        (usual() + "tangent ff000000 1 solid x²", "no place"),
        (usual() + "tangent ff000000 1 solid ; x²", "Empty at 0"),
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
        ("ax²+bx+c", 5),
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
        groups - 1
    };
    assert_eq!(numbers(28.34, "1 1"), 10);
    assert_eq!(numbers(14.17, "1 1"), 20);
    assert_eq!(numbers(14.17, "1000 1"), 9, "every second one, and the last one would touch the x");
    assert_eq!(numbers(5.0, "0.01 1"), 11, "every fifth one");
    assert_eq!(numbers(28.34, "pi 1"), 9, "10π would touch the x");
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
    assert!((first.x - (100.0 - 2.0 * 28.34)).abs() < 0.01 && (last.x - (100.0 + 8.0 * 28.34)).abs() < 0.01, "{first:?} {last:?}");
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
fn a_plot_is_one_undo_step_and_the_selection() {
    let page = open_page("plot-commit");
    page.add_plot(&(usual() + "graph ff000000 1 solid x"), 1).expect("plot");
    let before = page.view();
    let plot = usual() + AXES + PARABOLA;
    let shown = preview(&plot).expect("preview");
    let (n, dirty) = page.add_plot(&plot, 42).expect("plot");
    assert_eq!(page.selection_ids().len(), n);
    assert_eq!(page.selection_bounds().0, kind::STROKE);
    let added = data(&page).split_off(before.elements.len());
    assert_eq!(added.len(), n);
    assert!(added.iter().all(|s| s.created_ms == 42 && page.selection_ids().contains(&s.id)));
    for s in &added {
        assert!(s.samples.iter().all(|p| dirty.contains(p.pos())));
    }
    // The preview is what has been added, bit for bit.
    let alone = PageView { id: 0, boxes: 0, elements: page.view().elements.iter().skip(1).cloned().collect(), selection: Arc::new(Vec::new()), replay: None };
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
                let axes = read_axes(&page.view()).unwrap_or_else(|| panic!("{plot}"));
                let near = |a: Option<f64>, b: f64| a.is_some_and(|a| (a - b).abs() < 1e-6 * b);
                assert!(near(axes.unit_x, x) && near(axes.unit_y, y), "{plot} {axes:?}");
                assert!(axes.origin.distance(origin) < 1e-3 && axes.tick.distance(tick) < 1e-3, "{plot} {axes:?}");
            }
        }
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
    for (area, name) in [([7.96, 5.0, 8.5, 6.0], "0 of 10"), ([7.6, 5.0, 7.96, 6.0], "1 of 10"), ([5.4, 5.0, 5.79, 6.0], "minus of -10")] {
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

#[test]
fn any_description_is_drawn_or_refused() {
    let words = [
        "origin", "ticks", "units", "area", "axes", "graph", "derivative", "tangent", "decimal", "solid", "dashed", "ff000000", "1", "0", "-3", "1e5", "28.34", "1e-9",
        "NaN", "inf", "pi", ";", ",", ".", "x", "1/x", "tan(x)", "x^x", "ä", "\n", "\n", "\u{0}",
    ];
    let mut rng = Rng(77);
    let (mut good, mut bad) = (0, 0);
    for i in 0..4_000 {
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
            plot += "axes ff000000 1\ngraph ff000000 1 dashed 1/x + tan(x)\n";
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
fn picture(page: &Page, vp: &Viewport, square: f32) -> Vec<u8> {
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
    let mut sheet = String::new();
    sheet += &format!("origin {} {}\nticks {CM} {CM}\nunits 1 1\n", 7.0 * CM, 5.0 * CM);
    sheet += &area(1.0, 1.0, 13.0, 9.0);
    sheet += "axes ff1f1f1f 0.9\n";
    sheet += "graph ff1f1f1f 1.4 solid 0,5x^2-3x+1\n";
    sheet += "graph ff2563eb 1.4 solid 2sin(x)\n";
    sheet += "graph ffd9483b 1.4 solid 1/(x+3)\n";
    sheet += "tangent ff1f1f1f 1.0 dashed 2; 0,5x^2-3x+1\n";
    page.add_plot(&sheet, 1).expect("plot");
    let vp = viewport(Rect { l: 0.5 * CM, t: 0.5 * CM, r: 13.5 * CM, b: 9.5 * CM }, 3.0);
    write_png("plot-sheet.png", &vp, &picture(&page, &vp, CM / 2.0));
    let vp = viewport(Rect { l: 5.8 * CM, t: 2.8 * CM, r: 10.2 * CM, b: 6.2 * CM }, 9.0);
    write_png("plot-detail.png", &vp, &picture(&page, &vp, CM / 2.0));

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

    // The alphabet, small as on the page and large.
    let page = open_page("plot-look-digits");
    let mut pen = Pen { origin: dvec2(0.0, 0.0), strokes: Vec::new() };
    let ink = |width: f32| Ink { argb: 0xFF1F_1F1F, width };
    for (text, x, y, height, width) in [
        ("0123456789", 14.0, 30.0, 7.1, 0.9),
        ("-10 -2,5 0.75 -2π xy", 110.0, 30.0, 7.1, 0.9),
        ("0123456789", 14.0, 80.0, 28.0, 3.0),
        ("-,.πxy", 14.0, 124.0, 28.0, 3.0),
        ("36198", 150.0, 124.0, 28.0, 3.0),
    ] {
        for line in digits::write(text, dvec2(x, y), height) {
            pen.line(ink(width), &line);
        }
    }
    for data in pen.strokes {
        page.add_stroke(|id| Stroke::new(StrokeData { id, ..data }));
    }
    let vp = viewport(Rect { l: 0.0, t: 10.0, r: 320.0, b: 142.0 }, 5.0);
    write_png("plot-digits.png", &vp, &picture(&page, &vp, CM / 2.0));
}
