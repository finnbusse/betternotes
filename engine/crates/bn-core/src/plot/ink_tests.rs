//! A plot on the page is opened, changed and put back.

use super::draw::{parts, Part};
use super::memory;
use super::spec::{Key, Kind, Mark, Side};
use super::tests::{frame, sheet, usual, AXES, CM};
use super::*;
use crate::erase::{EraseMode, EraseSession};
use crate::geom::{vec2, Vec2};
use crate::model::{kind, Brush, STROKE_EXACT_COLOR};
use crate::render::{render_tile, update_tile, TileUpdate, Viewport, RENDER_SKIP_LIFTED};
use crate::storage::{decode, encode};
use crate::testutil::{open_page, stored, stroke_data, wavy_stroke, Rng};

const F: &str = "graph ff1f1f1f 1.4 solid x^2-3\n";
const NAMED: &str =
    "graph ff1f1f1f 1.4 solid x^2-3\nderivative ff1b4fd8 1.4 dashed x^2-3\nmark ff1f1f1f 1.1 0; x^2-3\nname ff1f1f1f f x^2-3\nname ff1b4fd8 f' x^2-3\n";
/// Two functions, a tangent, crosses and names.
const MANY: &str = "graph ff1f1f1f 1.4 solid x^2-3\ngraph ff1b4fd8 1.4 solid 0,5x+1\nderivative ff1f1f1f 1.4 dashed x^2-3\ntangent ff1f1f1f 0.9 solid 1; x^2-3\nmark ff1f1f1f 1.1 -1; x^2-3\nmark ff1b4fd8 1.1 -3; 0,5x+1\nname ff1f1f1f f x^2-3\nname ff1b4fd8 g 0,5x+1\nname ff1f1f1f f' x^2-3\n";
/// The origin of [`usual`].
const O: Vec2 = Vec2 { x: 7.0 * CM, y: 5.0 * CM };
const REACH: f64 = 10.0;

fn at(x: f32, y: f32) -> Option<Vec2> {
    Some(vec2(O.x + x * CM, O.y - y * CM))
}

fn plot(lines: &str) -> String {
    usual() + AXES + lines
}

fn page_with(name: &str, description: &str) -> Arc<Page> {
    let page = open_page(name);
    page.add_plot(description, 1).expect("plot");
    page
}

fn opened(page: &Page, place: Option<Vec2>) -> String {
    page.plot_at(place, REACH).expect("a plot").0
}

fn parse(description: &str) -> Spec {
    Spec::parse(description).unwrap_or_else(|e| panic!("{e}: {description}"))
}

fn data(page: &Page) -> Vec<StrokeData> {
    page.view().elements.iter().filter_map(|e| e.as_stroke()).map(|s| s.data().clone()).collect()
}

fn add(page: &Page, stroke: StrokeData) {
    page.add_stroke(|id| Stroke::new(StrokeData { id, ..stroke }));
}

fn erase(page: &Arc<Page>, radius: f32, points: &[f32]) {
    let mut eraser = EraseSession::new(page.clone(), EraseMode::Pixel, radius, kind::ALL).expect("an eraser");
    eraser.move_to(points, points.len() / 2).expect("erased");
    eraser.end();
}

/// Rubs out everything between two corners given in units.
fn wipe(page: &Arc<Page>, from: (f32, f32), to: (f32, f32)) {
    let (a, b) = (at(from.0, from.1).expect("a corner"), at(to.0, to.1).expect("a corner"));
    let (top, bottom) = (a.y.min(b.y), a.y.max(b.y));
    let rows = ((bottom - top) / 2.0).ceil() as usize;
    let points: Vec<f32> = (0..=rows).flat_map(|i| [a.x, top + i as f32 * 2.0, b.x, top + i as f32 * 2.0]).collect();
    erase(page, 2.0, &points);
}

/// The strokes on which what is drawn in the first set lies nowhere farther than `slack` from the lines of the second.
fn farthest(ink: &[StrokeData], from: &[StrokeData]) -> f64 {
    let polylines = |set: &[StrokeData]| set.iter().filter(|s| s.shape.is_none()).cloned().collect::<Vec<_>>();
    let (ink, from) = (polylines(ink), polylines(from));
    let off = |p: Vec2| {
        let to_stroke = |s: &StrokeData| {
            s.samples
                .windows(2)
                .map(|w| {
                    let (a, way) = (w[0].pos(), w[1].pos() - w[0].pos());
                    let t = ((p - a).dot(way) / way.dot(way).max(1e-12)).clamp(0.0, 1.0);
                    f64::from(p.distance(a + way * t))
                })
                .fold(f64::INFINITY, f64::min)
        };
        let bounds = |s: &&StrokeData| Rect::from_points(s.samples.iter().map(|p| p.pos())).inflate(2.0).contains(p);
        from.iter().filter(bounds).map(to_stroke).fold(f64::INFINITY, f64::min)
    };
    ink.iter().flat_map(|s| &s.samples).map(|s| off(s.pos())).fold(0.0, f64::max)
}

fn drawn(description: &str) -> Vec<StrokeData> {
    strokes(&parse(description)).expect("strokes")
}

/// Asserts that a preview of what was opened looks as the ink does.
fn assert_looks_like(ink: &[StrokeData], description: &str, slack: f64, what: &str) {
    let preview = drawn(description);
    let (missing, more) = (farthest(ink, &preview), farthest(&preview, ink));
    assert!(missing <= slack && more <= slack, "{what}: ink beside the preview {missing}, preview beside the ink {more}\n{description}");
}

/// Asserts that both descriptions draw the same strokes. Points may be rounded to the other side.
fn assert_same_drawing(a: &str, b: &str) {
    let (first, second) = (drawn(a), drawn(b));
    let look = |s: &StrokeData| (s.argb, (s.width * 1000.0).round() as i32, s.flags, s.shape.is_some());
    assert_eq!(first.iter().map(look).collect::<Vec<_>>(), second.iter().map(look).collect::<Vec<_>>(), "{a}\n{b}");
    let (missing, more) = (farthest(&first, &second), farthest(&second, &first));
    assert!(missing < 0.01 && more < 0.01, "{missing} {more}\n{a}\n{b}");
}

#[test]
fn what_was_drawn_comes_back() {
    let pi = sheet(O, vec2(CM, CM), "1.5707963267948966 0.5", [5.0, 4.0, 5.0, 4.0]);
    for (i, description) in [
        plot(""),
        plot(F),
        plot(NAMED),
        plot(MANY),
        plot("graph ff1f1f1f 1.4 dashed 1/x\ngraph ff1f1f1f 1.4 solid (x^2-1)/(x-1)\n"),
        plot("graph ff1f1f1f 1.4 solid x^2+50\ngraph 801b4fd8 2 solid x\nexact\n"),
        pi + AXES + "decimal .\ngraph ff1f1f1f 1.4 solid sin(x)\nmark ff1f1f1f 1.1 π/2; sin(x)\n",
    ]
    .iter()
    .enumerate()
    {
        let page = page_with(&format!("ink-back-{i}"), description);
        let spec = parse(description);
        // Everywhere on a curve or, without any, on an axis.
        let place = data(&page).iter().filter(|s| s.shape.is_none() || spec.graphs.is_empty()).map(|s| s.samples[s.samples.len() / 2].pos()).next_back();
        let place = if spec.graphs.is_empty() { at(0.0, 2.3) } else { spec.graphs.last().and_then(|graph| curve_place(&page, graph.ink.argb)).or(place) };
        let (text, axes) = page.plot_at(place, 1.0).unwrap_or_else(|| panic!("no plot: {description}"));
        assert_same_drawing(&text, description);
        let again = parse(&text);
        assert_eq!((again.graphs.len(), again.marks.len(), again.names.len()), (spec.graphs.len(), spec.marks.len(), spec.names.len()), "{text}");
        assert!(again.without.is_empty() && again.graphs.iter().all(|graph| graph.gaps.is_empty()) && !text.contains("stretch"), "{text}");
        assert_eq!((axes.origin, axes.tick, axes.unit_x, axes.unit_y), (O, vec2(CM, CM), Some(spec.frame.unit.x), Some(spec.frame.unit.y)));
        assert_eq!(axes.functions, spec.graphs.iter().filter(|graph| graph.shown.kind == Kind::Graph).count());
    }
}

/// The middle of the longest line of this colour that is no part of the axes.
fn curve_place(page: &Page, argb: u32) -> Option<Vec2> {
    let all = data(page);
    let length = |s: &&StrokeData| (s.samples.windows(2).map(|w| w[0].pos().distance(w[1].pos())).sum::<f32>() * 100.0) as i64;
    let longest = all.iter().filter(|s| s.shape.is_none() && s.argb == argb && s.width > 1.2).max_by_key(length)?;
    Some(longest.samples[longest.samples.len() / 2].pos())
}

#[test]
fn it_is_found_by_its_curves_or_by_its_axes_when_it_has_none() {
    let page = page_with("ink-tap", &plot(F));
    assert!(page.plot_at(at(0.0, -3.0), 1.0).is_some());
    assert!(page.plot_at(at(0.3, -3.0), REACH).is_some());
    assert!(page.plot_at(at(0.0, 2.0), REACH).is_none(), "an axis of a plot with a curve");
    assert!(page.plot_at(at(3.0, -3.0), REACH).is_none(), "beside the curve");
    assert!(page.plot_at(Some(vec2(f32::NAN, 3.0)), REACH).is_none());
    assert!(page.plot_at(at(0.0, -3.0), f64::NAN).is_none());

    let page = page_with("ink-tap-axes", &plot(""));
    assert!(page.plot_at(at(0.0, 2.0), 1.0).is_some());
    assert!(page.plot_at(at(-4.5, 0.2), REACH).is_some());
    assert!(page.plot_at(at(-4.5, 1.0), REACH).is_none());

    // Without a place it is the one that is selected.
    assert!(page.plot_at(None, REACH).is_none());
    page.select_all(kind::ALL);
    assert!(page.plot_at(None, REACH).is_some());
    page.selection_duplicate(500.0, 0.0).expect("a copy");
    assert!(page.plot_at(None, REACH).is_some(), "the copy is selected");
    page.select_all(kind::ALL);
    assert!(page.plot_at(None, REACH).is_none(), "one of two is no answer");
}

#[test]
fn nothing_happens_when_nothing_was_changed() {
    let page = page_with("ink-same", &plot(MANY));
    page.add_plot(&(frame(vec2(200.0, 600.0), vec2(CM, CM), "1 1", [3.0; 4]) + AXES), 1).expect("another");
    page.undo();
    let before = (stored(&page.view().elements), page.view().elements.clone());
    let text = opened(&page, at(0.0, -3.0));
    let area = page.lift_plot(at(0.0, -3.0), REACH).expect("lifted");
    assert!(area.contains(at(0.0, 0.0).expect("a place")) && area.contains(at(5.9, 0.0).expect("a place")));
    // Written differently it is the same function still.
    for text in [&text, &text.replace("x^2-3", "x² − 3").replace("0,5x+1", "0.5·x + 1")] {
        page.lift_plot(at(0.0, -3.0), REACH);
        let (count, dirty) = page.replace_plot(text, 9).expect("closed");
        assert_eq!(count, 0, "{text}");
        assert!(dirty.contains(at(0.0, 0.0).expect("a place")), "it is drawn by the tiles again");
        assert!(page.view().lifted.is_empty() && page.can_redo());
        assert_eq!(stored(&page.view().elements), before.0);
        assert!(page.view().elements.iter().zip(&before.1).all(|(a, b)| Arc::ptr_eq(a, b)));
    }
    assert!(page.replace_plot(&text, 9).is_err(), "nothing is open");
}

#[test]
fn a_lifted_plot_is_only_left_out_by_tiles_that_ask_for_it() {
    let page = page_with("ink-lift", &plot(MANY));
    let own = page.view().elements.len();
    page.add_plot(&(frame(vec2(200.0, 600.0), vec2(CM, CM), "1 1", [3.0; 4]) + AXES + "graph ff1f1f1f 1.4 solid x\n"), 1).expect("another");
    let viewport = Viewport { origin: vec2(CM, 0.0), scale: 256.0 / (13.0 * CM), width: 256, height: 256 };
    let tile = |flags: u32| {
        let mut pixels = vec![0u8; 256 * 256 * 4];
        let is_drawn = render_tile(&page.view(), Layer::Ink, &viewport, flags, &mut pixels).expect("a tile");
        (is_drawn, pixels)
    };
    let before = page.view();
    let whole = tile(0);
    assert!(whole.0 && tile(RENDER_SKIP_LIFTED) == whole);
    page.lift_plot(at(0.0, -3.0), REACH).expect("lifted");
    let view = page.view();
    assert!(view.id > before.id && view.boxes == view.id, "tiles from this state on know of it");
    assert_eq!(view.lifted.len(), own);
    assert!(!tile(RENDER_SKIP_LIFTED).0 && tile(0) == whole);
    // A tile that is only completed loses it, and has it again afterwards.
    let mut pixels = whole.1.clone();
    let mut complete = |old, new| {
        update_tile(Some(old), new, Layer::Ink, &viewport, RENDER_SKIP_LIFTED, None, &mut pixels).map(|update| (update, pixels.clone())).expect("a tile")
    };
    assert_eq!(complete(&before, &view), (TileUpdate::Empty, vec![0; 256 * 256 * 4]));
    assert_eq!(complete(&view, &before), (TileUpdate::Drawn, whole.1.clone()));
    assert_eq!(export_outlines(&view, Layer::Ink), export_outlines(&before, Layer::Ink));
    // Lifting it once more changes nothing, another one takes its place.
    assert_eq!(page.lift_plot(at(0.0, -3.0), REACH), Some(Rect::EMPTY));
    assert_eq!(page.view().id, view.id);
    let dirty = page.lift_plot(Some(vec2(200.0 + CM, 600.0 - CM)), REACH).expect("the other one");
    assert!(dirty.contains(at(0.0, 0.0).expect("a place")) && dirty.contains(vec2(200.0, 600.0)));
    assert!(tile(RENDER_SKIP_LIFTED).0);
    assert!(page.drop_plot().contains(vec2(200.0, 600.0)));
    assert_eq!(page.view().boxes, page.view().id, "and that it is there again");
    assert!(page.view().lifted.is_empty() && page.drop_plot() == Rect::EMPTY);
    assert!(page.lift_plot(at(3.0, -3.0), REACH).is_none());
}

#[test]
fn half_a_curve_stays_rubbed_out_when_something_else_is_added() {
    let page = page_with("ink-half", &plot(F));
    wipe(&page, (0.2, -3.6), (3.2, -0.2));
    wipe(&page, (1.6, 0.2), (3.2, 4.2));
    let before = data(&page);
    let text = opened(&page, at(-1.0, -2.0));
    let gaps: Vec<&str> = text.lines().filter(|line| line.starts_with("gap")).collect();
    assert_eq!(gaps.len(), 2, "{text}");
    assert_looks_like(&before, &text, 0.1, "half");
    page.lift_plot(at(-1.0, -2.0), REACH).expect("lifted");
    let (count, _) = page.replace_plot(&(text.clone() + "tangent ff1f1f1f 0.9 solid -1; x^2-3\n"), 77).expect("replaced");
    let after = data(&page);
    assert_eq!((count, after.len()), (before.len() + 1, before.len() + 1));
    // The tangent, and a number that gives way to it.
    let length = |s: &StrokeData| s.samples[0].pos().distance(s.samples[s.samples.len() - 1].pos());
    let new: Vec<f32> = after.iter().filter(|s| s.created_ms == 77).map(length).collect();
    assert!(new.iter().filter(|length| **length > 100.0).count() == 1 && new.iter().filter(|length| **length < 10.0).count() == new.len() - 1, "{new:?}");
    // What was there is the same ink, only its times are new.
    for (old, same) in before.iter().filter_map(|old| Some((old, after.iter().find(|s| s.id == old.id)?))) {
        let places = |s: &StrokeData| s.samples.iter().map(|p| (p.x, p.y, p.pressure)).collect::<Vec<_>>();
        assert!(places(same) == places(old) && (same.argb, same.width, same.created_ms, &same.shape) == (old.argb, old.width, old.created_ms, &old.shape));
    }
    let again = opened(&page, at(-1.0, -2.0));
    assert!(again.contains("tangent") && again.contains("gap"), "{again}");
    assert!(again.lines().any(|line| line.starts_with(gaps[0].get(..7).expect("a gap"))), "{again}");
    // One step back it is the old one, and that can be opened again.
    page.undo();
    assert_eq!(data(&page), before);
    assert!(!opened(&page, at(-1.0, -2.0)).contains("tangent"));
    page.redo();
    assert_eq!(opened(&page, at(-1.0, -2.0)), again);
}

#[test]
fn with_other_units_it_is_whole_again() {
    let page = page_with("ink-units", &plot(NAMED));
    wipe(&page, (0.2, -3.6), (3.2, -0.5));
    wipe(&page, (-2.2, -0.6), (-1.8, -0.2));
    let text = opened(&page, at(-1.0, -2.0));
    assert!(text.contains("gap") && text.contains("without x -2"), "{text}");
    page.lift_plot(at(-1.0, -2.0), REACH).expect("lifted");
    // The app leaves out what belongs to a curve or number that has become another one.
    let new: String = text.lines().filter(|line| !line.starts_with("gap") && !line.starts_with("without")).map(|line| line.to_owned() + "\n").collect();
    let new = new.replace("units 1 1", "units 2 2");
    page.replace_plot(&new, 5).expect("replaced");
    let again = opened(&page, at(-0.5, -1.0));
    assert!(!again.contains("gap") && !again.contains("without"), "{again}");
    assert_same_drawing(&again, &new);
    assert_eq!(export_outlines(&page.view(), Layer::Ink).len(), preview(&new).expect("a preview").len());
    // Axes and ticks are where they were.
    let shapes = |s: &&StrokeData| s.shape.is_some();
    assert!(data(&page).iter().filter(shapes).all(|s| s.created_ms == 1));
}

#[test]
fn what_is_gone_is_not_in_the_card() {
    let page = page_with("ink-gone", &plot(MANY));
    // The cross at (-1 | -2) with a bit of the curve; the whole of g with its cross and its name.
    wipe(&page, (-1.2, -2.3), (-0.8, -1.8));
    let view = page.view();
    let blue: Vec<u64> = view.elements.iter().filter(|e| e.as_stroke().is_some_and(|s| s.argb == 0xFF1B_4FD8)).map(|e| e.id()).collect();
    page.select_ids(&blue);
    page.selection_delete();
    let text = opened(&page, at(-1.0, -2.0));
    let spec = parse(&text);
    assert_eq!((spec.graphs.len(), spec.marks.len(), spec.names.len()), (3, 0, 2), "{text}");
    assert_eq!(spec.graphs[0].gaps.len(), 1, "{text}");
    assert!(spec.graphs[1].gaps.len() == 1 && spec.graphs[1].shown.kind == Kind::Derivative, "it goes through the same place: {text}");
    page.lift_plot(at(-1.0, -2.0), REACH).expect("lifted");
    assert_eq!(page.replace_plot(&text, 5).expect("closed").0, 0);
    // A name that is rubbed out can be told from one that never was.
    let page = page_with("ink-name", &plot(NAMED));
    let name: Vec<u64> =
        page.view().elements.iter().filter(|e| e.as_stroke().is_some_and(|s| s.argb == 0xFF1B_4FD8 && s.width == 1.1)).map(|e| e.id()).collect();
    page.select_ids(&name);
    page.selection_delete();
    let text = opened(&page, at(-1.0, -2.0));
    assert!(text.contains("name ff1b4fd8 f' ") && text.ends_with("without f'\n"), "{text}");
}

#[test]
fn only_what_is_different_is_exchanged() {
    let page = page_with("ink-parts", &plot(MANY));
    let own = wavy_stroke(0, Brush::Ballpoint, 200.0, 150.0, 1.5);
    add(&page, own);
    let before = data(&page);
    let text = opened(&page, at(0.0, -3.0));
    page.lift_plot(at(0.0, -3.0), REACH).expect("lifted");
    // Another slope for g, another colour for f, and its derivative goes.
    let new: String = text.lines().filter(|line| !line.starts_with("derivative") && !line.contains("f' ")).map(|line| line.to_owned() + "\n").collect();
    let new = new.replace("0,5x+1", "0,4x+1").replace("graph ff1f1f1f", "graph ffd9483b");
    page.replace_plot(&new, 5).expect("replaced");
    assert_eq!(page.view().boxes, page.view().id, "tiles from this state on have the new one");
    let after = data(&page);
    let kept = |s: &StrokeData| before.iter().any(|old| old.id == s.id);
    let new_ones: Vec<&StrokeData> = after.iter().filter(|s| !kept(s)).collect();
    assert!(new_ones.iter().all(|s| s.argb == 0xFF1B_4FD8 || s.width == 0.9), "g, its cross and name, and numbers that give way");
    assert!(after.iter().any(|s| kept(s) && s.argb == 0xFFD9_483B && s.width == 1.4), "f got another colour");
    assert_eq!(after.last().map(|s| s.id), before.last().map(|s| s.id), "his own writing is on top as before");
    // The new line of g has the place of the old one.
    let place = |all: &[StrokeData]| all.iter().position(|s| s.argb == 0xFF1B_4FD8 && s.width == 1.4);
    let after_axes = |all: &[StrokeData]| all.iter().position(|s| s.width == 1.4);
    assert_eq!(place(&after).expect("g") - after_axes(&after).expect("f"), place(&before).expect("g") - after_axes(&before).expect("f"));
    let again = opened(&page, at(0.0, -3.0));
    assert_same_drawing(&again, &new);
    assert!(page.view().selection.is_empty());
}

#[test]
fn it_is_opened_wherever_and_however_it_lies() {
    let page = page_with("ink-moved", &plot(MANY));
    page.select_all(kind::ALL);
    page.selection_transform(&Affine { a: 0.7, b: 0.0, c: 0.0, d: 0.7, tx: 60.0, ty: 33.0 }).expect("smaller");
    page.selection_duplicate(300.0, 400.0).expect("a copy");
    page.selection_transform(&Affine { a: 1.3, b: 0.0, c: 0.0, d: 1.3, tx: 0.0, ty: -100.0 }).expect("the copy is larger");
    page.selection_set_color(0xFF1B_4FD8);
    let place = |x: f32, y: f32, copy: bool| {
        let p = at(x, y).expect("a place");
        let p = vec2(0.7 * p.x + 60.0, 0.7 * p.y + 33.0);
        Some(if copy { vec2(1.3 * (p.x + 300.0), 1.3 * (p.y + 400.0) - 100.0) } else { p })
    };
    let (one, other) = (opened(&page, place(0.0, -3.0, false)), opened(&page, place(0.0, -3.0, true)));
    assert!(one.contains("stretch 0.7") && one.contains("ff1f1f1f") && one.contains("ff1b4fd8"), "{one}");
    assert!(other.contains("stretch 0.9") && !other.contains("ff1f1f1f"), "{other}");
    let all = data(&page);
    let (first, second) = all.split_at(all.len() / 2);
    assert_looks_like(first, &one, 0.05, "smaller");
    assert_looks_like(second, &other, 0.05, "the copy");

    // A change in one of them leaves the other one alone.
    page.selection_clear();
    page.lift_plot(place(0.0, -3.0, true), REACH).expect("lifted");
    page.replace_plot(&(other + "tangent ff1f1f1f 0.819 solid -1; x^2-3\n"), 5).expect("replaced");
    assert_eq!(&data(&page)[..first.len()], first);
    let (one_again, other) = (opened(&page, place(0.0, -3.0, false)), opened(&page, place(0.0, -3.0, true)));
    assert!(one_again == one && other.matches("tangent").count() == 2, "{other}");

    // Written to a file, and copied to another page.
    let bytes = encode(&page.view().elements, 1_000_000);
    let elements = decode(&bytes).expect("a page").elements;
    assert!(elements.iter().zip(&page.view().elements).all(|(a, b)| a.as_stroke().map(|s| s.data()) == b.as_stroke().map(|s| s.data())));
    let page_b = open_page("ink-moved-b");
    let ids: Vec<u64> = elements.iter().map(|e| e.id()).collect();
    page_b.copy_elements(&page, &ids, &Affine::translation(3.0, 4.0)).expect("copied");
    let there = place(0.0, -3.0, true).map(|p| p + vec2(3.0, 4.0));
    assert_eq!(parse(&opened(&page_b, there)).graphs.len(), 5);

    // Longer in one direction only.
    let page = page_with("ink-stretched", &plot(MANY));
    page.select_all(kind::ALL);
    page.selection_transform(&Affine { a: 1.5, b: 0.0, c: 0.0, d: 0.8, tx: 0.0, ty: 0.0 }).expect("stretched");
    let p = at(0.0, -3.0).expect("a place");
    let text = opened(&page, Some(vec2(1.5 * p.x, 0.8 * p.y)));
    assert_looks_like(&data(&page), &text, 0.05, "stretched");
}

#[test]
fn two_at_the_same_place_are_two() {
    let page = page_with("ink-twice", &plot(MANY));
    let count = page.view().elements.len();
    page.select_all(kind::ALL);
    page.selection_duplicate(0.0, 0.0).expect("a copy");
    page.selection_clear();
    let text = opened(&page, at(0.0, -3.0));
    assert_eq!(parse(&text).graphs.len(), 4, "{text}");
    page.lift_plot(at(0.0, -3.0), REACH).expect("lifted");
    let ids: Vec<u64> = page.view().elements.iter().map(|e| e.id()).collect();
    let lifted = page.view().lifted.clone();
    assert!(lifted[..] == ids[..count] || lifted[..] == ids[count..], "one of both, whole");
    // Another plot in the same axes.
    let page = page_with("ink-over", &plot(MANY));
    page.add_plot(&plot("graph ff1f1f1f 1.4 solid 3-x\n"), 1).expect("another");
    assert_eq!(parse(&opened(&page, at(1.0, -2.0))).graphs.len(), 4);
    assert_eq!(parse(&opened(&page, at(-0.5, 3.5))).graphs.len(), 1);
}

#[test]
fn what_is_no_plot_any_more_is_not_opened() {
    let changed = |name: &str, change: &dyn Fn(&Arc<Page>)| {
        let page = page_with(name, &plot(NAMED));
        change(&page);
        page.plot_at(at(-1.0, -2.0), REACH).or_else(|| page.plot_at(at(0.0, 1.5), REACH))
    };
    assert!(changed("ink-no-0", &|_| ()).is_some());
    let select = |page: &Page, wanted: &dyn Fn(&StrokeData) -> bool| {
        let ids: Vec<u64> = page.view().elements.iter().filter(|e| e.as_stroke().is_some_and(|s| wanted(s.data()))).map(|e| e.id()).collect();
        page.select_ids(&ids);
    };
    let is_curve = |s: &StrokeData| s.width == 1.4 && s.argb == 0xFF1F_1F1F;
    assert!(
        changed("ink-no-1", &|page| {
            page.select_all(kind::ALL);
            let (sin, cos) = 0.1f32.sin_cos();
            page.selection_transform(&Affine { a: cos, b: sin, c: -sin, d: cos, tx: 20.0, ty: 0.0 }).expect("turned");
        })
        .is_none(),
        "turned"
    );
    assert!(changed("ink-no-2", &|page| erase(page, 3.0, &[O.x + 1.5 * CM, O.y - 20.0, O.x + 1.5 * CM, O.y + 20.0])).is_none(), "an axis cut");
    assert!(
        changed("ink-no-3", &|page| {
            select(page, &is_curve);
            page.selection_transform(&Affine::translation(4.0, 0.0)).expect("moved");
        })
        .is_none(),
        "its graph lies beside it"
    );
    assert!(
        changed("ink-no-4", &|page| {
            let arrow = |s: &StrokeData| s.shape.as_ref().is_some_and(|shape| shape.kind == crate::model::ShapeKind::Arrow);
            select(page, &arrow);
            page.selection_transform(&Affine::translation(0.0, 3.0)).expect("moved");
        })
        .is_none(),
        "only its axes were moved"
    );
    // A graph that was moved far away is gone.
    let text = changed("ink-no-5", &|page| {
        select(page, &is_curve);
        page.selection_transform(&Affine::translation(0.0, 900.0)).expect("moved");
    });
    assert!(text.is_some_and(|(text, _)| !text.contains("\ngraph") && text.contains("derivative")));
    // Ink without a memory.
    let page = open_page("ink-no-6");
    let mut old = drawn(&plot(NAMED));
    memory::write(old.iter_mut(), &[]);
    old.into_iter().for_each(|s| add(&page, s));
    assert!(page.plot_at(at(-1.0, -2.0), REACH).is_none());
    // An empty page, and handwriting.
    let page = open_page("ink-no-7");
    assert!(page.plot_at(at(0.0, 0.0), REACH).is_none());
    add(&page, wavy_stroke(0, Brush::Ballpoint, 200.0, 150.0, 1.5));
    assert!(page.plot_at(Some(vec2(200.0, 150.0)), 1000.0).is_none());
}

#[test]
fn a_plot_that_is_gone_is_drawn_whole() {
    let page = page_with("ink-lost", &plot(F));
    let text = opened(&page, at(0.0, -3.0));
    page.lift_plot(at(0.0, -3.0), REACH).expect("lifted");
    page.undo();
    assert!(page.view().elements.is_empty());
    let (count, _) = page.replace_plot(&text, 5).expect("drawn");
    assert_eq!((count, page.view().elements.len()), (drawn(&text).len(), count));
    // An arrow went while it was open: the rest of it goes, too.
    page.lift_plot(at(0.0, -3.0), REACH).expect("lifted");
    let arrow = page.view().elements[0].id();
    page.remove_element(arrow);
    let (again, _) = page.replace_plot(&text, 6).expect("drawn");
    assert_eq!((again, page.view().elements.len()), (count, count));
    // Descriptions that will not do.
    page.lift_plot(at(0.0, -3.0), REACH).expect("lifted");
    for bad in [String::new(), usual() + F, text.replace("x^2", "x^2)")] {
        assert!(page.replace_plot(&bad, 7).is_err());
        assert!(!page.view().lifted.is_empty(), "it stays open");
    }
}

#[test]
fn numbers_ticks_and_rings_stay_rubbed_out() {
    let page = page_with("ink-rings", &plot("graph ff1f1f1f 1.4 solid (x^2-1)/(x-1)\ngraph ff1b4fd8 1.4 dashed 0,2x^3-2\n"));
    // The ring at (1 | 2), the number 3 and the tick at -4.
    wipe(&page, (0.9, 1.9), (1.1, 2.1));
    wipe(&page, (2.8, -0.6), (3.2, -0.2));
    let view = page.view();
    let place = at(-4.0, 0.0).expect("a place");
    let tick = view.elements.iter().find(|e| {
        let ends = e.as_stroke().and_then(|s| s.shape.as_ref()).map(|shape| &shape.points);
        ends.is_some_and(|ends| ends[0].lerp(ends[1], 0.5).distance(place) < 0.1 && ends[0].distance(ends[1]) < 9.0)
    });
    page.remove_element(tick.expect("a tick").id());
    let before = data(&page);
    let text = opened(&page, at(-3.0, -2.0));
    let spec = parse(&text);
    assert_eq!(spec.without, [Key::Tick(Side::X, -4), Key::Number(Side::X, 3)], "{text}");
    assert_eq!(spec.graphs[0].gaps.len(), 1, "{text}");
    assert_looks_like(&before, &text, 0.1, "rings");
    let shapes = |all: &[StrokeData]| all.iter().filter(|s| s.shape.is_some()).count();
    assert_eq!(shapes(&drawn(&text)), shapes(&before));
    page.lift_plot(at(-3.0, -2.0), REACH).expect("lifted");
    page.replace_plot(&(text.clone() + "mark ff1b4fd8 1.1 0; 0,2x^3-2\n"), 5).expect("replaced");
    assert_eq!(opened(&page, at(-3.0, -2.0)).replace("mark ff1b4fd8 1.1 0; 0,2x^3-2\n", ""), text);
}

#[test]
fn colours_change_without_the_ink() {
    let page = page_with("ink-colour", &plot(F));
    wipe(&page, (0.5, -3.0), (0.9, -2.0));
    let text = opened(&page, at(-1.0, -2.0));
    page.lift_plot(at(-1.0, -2.0), REACH).expect("lifted");
    let before = data(&page);
    let new = text.replace("ff1f1f1f", "ffffffff") + "exact\n";
    page.replace_plot(&new, 5).expect("replaced");
    let after = data(&page);
    assert_eq!(before.iter().map(|s| s.id).collect::<Vec<_>>(), after.iter().map(|s| s.id).collect::<Vec<_>>());
    assert!(after.iter().all(|s| s.argb == 0xFFFF_FFFF && s.flags & STROKE_EXACT_COLOR != 0));
    assert_eq!(opened(&page, at(-1.0, -2.0)).lines().collect::<std::collections::HashSet<_>>(), new.lines().collect());
}

#[test]
fn random_plots_survive_being_rubbed_and_opened() {
    let mut rng = Rng(0x7265_706c);
    let terms = ["x^2-3", "0,5x+1", "sin(2x)", "1/x", "(x^2-4)/(x-2)", "abs(x)-2", "x^3/9-x", "2", "sqrt(x+2)", "e^x-3", "tan(x)", "-x^2+3"];
    let (mut opened_ones, mut gaps, mut replaced, mut mute) = (0, 0, 0, 0);
    for round in 0..300 {
        let pick = |rng: &mut Rng, n: usize| ((rng.unit() * n as f32) as usize).min(n - 1);
        let units = ["1 1", "0.5 1", "2 5", "1.5707963267948966 1"][pick(&mut rng, 4)];
        let mut description = sheet(O, vec2(CM, CM), units, [5.0, 4.0, 5.0, 4.0]) + AXES;
        for (i, letter) in ["f", "g", "h"].iter().enumerate().take(1 + pick(&mut rng, 3)) {
            let term = terms[pick(&mut rng, terms.len())];
            let argb = ["ff1f1f1f", "ff1b4fd8", "ffd9483b"][i];
            description += &format!("graph {argb} 1.4 {} {term}\nname {argb} {letter} {term}\n", ["solid", "dashed"][pick(&mut rng, 2)]);
            if rng.unit() < 0.4 {
                description += &format!("tangent {argb} 0.9 solid {}; {term}\n", pick(&mut rng, 5) as f32 / 2.0 - 1.1);
            }
            if rng.unit() < 0.5 {
                description += &format!("mark {argb} 1.1 {}; {term}\n", pick(&mut rng, 8) as f32 / 2.0 - 1.9);
            }
        }
        let (scale, shift) = (if rng.unit() < 0.5 { 1.0 } else { rng.range(0.6, 1.7) }, vec2(rng.range(0.0, 90.0), rng.range(0.0, 90.0)));
        let mut wipes = Vec::new();
        for _ in 0..pick(&mut rng, 7) {
            // Usually in one quarter, so that the axes stay.
            let radius = rng.range(1.0, 9.0);
            let (right, up) = (if rng.unit() < 0.5 { 1.0 } else { -1.0 }, if rng.unit() < 0.5 { 1.0 } else { -1.0 });
            let least = if rng.unit() < 0.9 { radius + 1.0 } else { -20.0 };
            let mut place = || [O.x + right * rng.range(least, 5.0 * CM), O.y + up * rng.range(least, 4.0 * CM)];
            wipes.push((radius, [place(), place()].concat()));
        }
        let page = page_with("ink-random", &description);
        let written = parse(&description);
        wipes.iter().for_each(|(radius, path)| erase(&page, *radius, path));
        page.select_all(kind::ALL);
        page.selection_transform(&Affine { a: scale, b: 0.0, c: 0.0, d: scale, tx: shift.x, ty: shift.y }).expect("moved");
        let what = format!("round {round}, scale {scale}: {description}");
        // Axes that were cut are none any more.
        let arrows = data(&page).iter().filter(|s| s.shape.as_ref().is_some_and(|shape| shape.kind == crate::model::ShapeKind::Arrow)).count();
        let found = page.plot_at(None, REACH);
        assert!(found.is_none() || arrows == 2, "{what}");
        let Some((text, _)) = found else {
            // Too much of it is gone to read what it was.
            let ink = data(&page);
            assert!(arrows < 2 || memory::texts(&ink.iter().filter(|s| memory::carries(s)).collect::<Vec<_>>()).is_empty(), "{what}");
            mute += usize::from(arrows == 2);
            continue;
        };
        opened_ones += 1;
        let spec = parse(&text);
        assert!(spec.graphs.len() <= written.graphs.len(), "{what}\n{text}");
        gaps += spec.graphs.iter().map(|graph| graph.gaps.len()).sum::<usize>();

        // The preview shows what is there, and what is there is in the preview, unless its graph is gone.
        page.lift_plot(None, REACH).expect("lifted");
        let view = page.view();
        let ink: Vec<StrokeData> = data(&page).into_iter().filter(|s| view.is_lifted(s.id)).collect();
        let seen = |marks: &[Mark]| marks.iter().filter(|mark| is_seen(&written, mark.x, &mark.shown.term)).count();
        if spec.graphs.len() == written.graphs.len() && seen(&spec.marks) == seen(&written.marks) {
            // Of a number, a name or a ring there may be a part.
            let without_rings = |part: Part| part.strokes.into_iter().rev().skip(part.rings.len());
            let curves: Vec<StrokeData> =
                parts(&spec).expect("parts").into_iter().filter(|part| matches!(part.key, Key::Curve(_))).flat_map(without_rings).collect();
            let (missing, more) = (farthest(&ink, &drawn(&text)), farthest(&curves, &ink));
            assert!(missing <= 0.62 && more <= 0.62, "{missing} {more} {what}\n{text}");
        }
        assert_eq!(page.replace_plot(&text, 5).expect("closed").0, 0, "{what}\n{text}");

        // Something is added: everything else is as it was.
        page.select_all(kind::ALL);
        page.lift_plot(None, REACH).expect("lifted");
        let new = format!("{text}derivative ff008800 1.4 solid {}\n", terms[0]);
        page.replace_plot(&new, 5).expect("replaced");
        page.select_all(kind::ALL);
        let (again, _) = page.plot_at(None, REACH).unwrap_or_else(|| panic!("{what}\n{new}"));
        let again = parse(&again);
        assert_eq!(again.graphs.len(), spec.graphs.len() + 1, "{what}\n{new}");
        for (a, b) in spec.graphs.iter().zip(&again.graphs) {
            assert_eq!((&a.shown, a.ink.argb, a.gaps.len()), (&b.shown, b.ink.argb, b.gaps.len()), "{what}\n{new}");
            assert!(a.gaps.iter().flatten().zip(b.gaps.iter().flatten()).all(|(x, y)| (x - y).abs() < 1e-3 * spec.frame.unit.x), "{what}\n{new}");
        }
        replaced += 1;
    }
    assert!(opened_ones > 200 && gaps > 400 && replaced == opened_ones && 100 * mute < opened_ones, "{opened_ones} {gaps} {replaced} {mute}");
}

/// Whether a cross at `x` of this graph is drawn.
fn is_seen(spec: &Spec, x: f64, term: &str) -> bool {
    let all: Vec<Part> = parts(spec).expect("parts");
    spec.marks.iter().enumerate().any(|(i, mark)| mark.x == x && mark.shown.term == term && all.iter().any(|part| part.key == Key::Mark(i)))
}

#[test]
#[ignore = "benchmark: cargo test -p bn-core --release -- --ignored --nocapture bench"]
fn bench_ink() {
    let page = open_page("ink-bench");
    let mut rng = Rng(7);
    for i in 0..5000 {
        let (x, y) = (rng.range(0.0, 500.0), rng.range(0.0, 700.0));
        let samples = crate::testutil::line_samples(vec2(x, y), vec2(x + 20.0, y + 3.0), 0.7);
        add(&page, stroke_data(i, Brush::Ballpoint, 1.5, samples));
    }
    page.add_plot(&plot(MANY), 1).expect("plot");
    let time = |what: &str, f: &mut dyn FnMut()| {
        let begin = std::time::Instant::now();
        (0..50).for_each(|_| f());
        println!("{what}: {:.3} ms", begin.elapsed().as_secs_f64() * 20.0);
    };
    time("plotAt, 5,000 strokes and one plot", &mut || drop(page.plot_at(at(0.0, -3.0), REACH).expect("a plot")));
    time("plotAt beside it", &mut || assert!(page.plot_at(at(3.0, -3.0), REACH).is_none()));
    time("plotLift and plotDrop", &mut || {
        page.lift_plot(at(0.0, -3.0), REACH).expect("lifted");
        page.drop_plot();
    });
    let text = opened(&page, at(0.0, -3.0));
    let other = text.clone() + "mark ff1f1f1f 1.1 1; x^2-3\n";
    let mut i = 0;
    time("plotLift and plotReplace", &mut || {
        page.lift_plot(at(0.0, -3.0), REACH).expect("lifted");
        i += 1;
        assert!(page.replace_plot(if i % 2 == 0 { &text } else { &other }, 1).expect("replaced").0 > 0);
    });
    // As many strokes as that, all of them of plots.
    let page = open_page("ink-bench-plots");
    let mut count = 0;
    while count < 5000 {
        let origin = vec2(O.x + (count % 7) as f32 * 30.0, O.y + count as f32 * 0.4);
        count += page.add_plot(&(sheet(origin, vec2(CM, CM), "1 1", [5.0, 4.0, 5.0, 4.0]) + AXES + MANY), 1).expect("plot").0;
    }
    time("plotAt, 5,000 strokes of plots on top of each other", &mut || drop(page.plot_at(at(0.0, -3.0), REACH)));
    let page = open_page("ink-bench-apart");
    let mut count = 0;
    let mut i = 0;
    while count < 5000 {
        let origin = vec2(O.x + (i % 4) as f32 * 400.0, O.y + (i / 4) as f32 * 300.0);
        count += page.add_plot(&(sheet(origin, vec2(CM, CM), "1 1", [5.0, 4.0, 5.0, 4.0]) + AXES + MANY), 1).expect("plot").0;
        i += 1;
    }
    time("plotAt, 5,000 strokes of plots beside each other", &mut || drop(page.plot_at(at(0.0, -3.0), REACH).expect("a plot")));
}
