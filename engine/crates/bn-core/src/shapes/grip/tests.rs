//! Tests of figures that are taken hold of on their page.

use super::*;
use crate::geom::vec2;
use crate::model::{kind, Brush, ShapeKind, STROKE_CURVE};
use crate::shapes::{shape_samples, spanned_shape, Node, SHAPE_CURVE};
use crate::testutil::{hand, open_page, stroke_data, wavy_stroke};
use std::f32::consts::TAU;

fn add(page: &Page, figure: &Figure) -> u64 {
    page.add_stroke(|id| Stroke::new(figure.store(&stroke_data(id, Brush::Shape, 1.5, Vec::new())))).0
}

fn wave() -> Figure {
    let at = |i: usize| vec2(100.0 + 30.0 * i as f32, 200.0 + 25.0 * (i as f32 * 1.3).sin());
    Figure::Path { nodes: (0..7).map(|i| Node { at: at(i), smooth: i % 6 != 0 }).collect(), closed: false, arrow: false }
}

fn rectangle() -> Figure {
    Figure::from_shape(&spanned_shape(ShapeKind::Rectangle, vec2(20.0, 20.0), vec2(120.0, 80.0))).expect("rectangle")
}

fn rectangle_at(corner: Vec2) -> Figure {
    Figure::from_shape(&spanned_shape(ShapeKind::Rectangle, corner, corner + vec2(100.0, 60.0))).expect("rectangle")
}

/// Drops the counts of a wire of `strokeAdd` with everything in the tail.
fn ink(wire: &[f32]) -> Vec<f32> {
    assert_eq!(wire[..2], [1.0, 0.0]);
    wire[3..].to_vec()
}

#[test]
fn a_pull_is_one_step_and_changes_nothing_else() {
    let page = open_page("grip");
    add(&page, &wave());
    let id = add(&page, &rectangle());
    add(&page, &wave());
    page.select_ids(&[id]);
    let before = page.view();
    let depth = page.undo_depth_for_tests();

    // Not taken exactly at the corner: nothing jumps.
    let from = vec2(122.0, 78.5);
    let mut grip = Grip::new(page.clone(), id, 2, from, hand()).expect("grip");
    let state = grip.to(from, 0.0);
    assert_eq!(state, page.view().figure_state(id).expect("figure"));
    assert_eq!(state[..4], [3.0, 1.0, 0.0, 4.0]);
    let state = grip.to(from + vec2(30.0, -20.0), 400.0);
    assert_eq!(state[4 + 3 * 2..4 + 3 * 2 + 3], [150.0, 60.0, 0.0], "{state:?}");
    let shown = ink(&grip.outline());
    let dirty = grip.end();

    let view = page.view();
    let (old, new) = (before.stroke(id).expect("old"), view.stroke(id).expect("new"));
    assert_eq!((new.brush, new.argb, new.width, new.created_ms), (old.brush, old.argb, old.width, old.created_ms));
    assert_eq!(new.shape.as_ref().expect("shape").kind, ShapeKind::Rectangle);
    assert_eq!(ink(&new.outline().contours.to_wire()), shown, "what was shown is what is stored");
    assert_eq!(view.elements.iter().map(|e| e.id()).collect::<Vec<_>>(), before.elements.iter().map(|e| e.id()).collect::<Vec<_>>());
    assert!(view.is_selected(id) && dirty.contains(vec2(150.0, 60.0)) && dirty.contains(vec2(120.0, 80.0)));
    assert_eq!((page.undo_depth_for_tests(), view.boxes), (depth + 1, before.boxes));
    page.undo().expect("undo");
    assert_eq!(page.view().stroke(id).expect("old").data(), old.data());
}

#[test]
fn a_figure_that_goes_home_was_never_changed() {
    for figure in [rectangle(), wave()] {
        let page = open_page("grip-home");
        let id = add(&page, &figure);
        // Stretched as only a selection can do it: the curve is no longer the one through its nodes.
        page.select_ids(&[id]);
        page.selection_transform(&crate::geom::Affine { a: 1.7, b: 0.2, c: 0.0, d: 0.8, tx: 3.3, ty: 0.0 }).expect("transform");
        let revision = page.revision();
        for handle in [-1, 0, 2] {
            let from = vec2(77.7, 41.3);
            let mut grip = Grip::new(page.clone(), id, handle, from, hand()).expect("grip");
            grip.to(from + vec2(31.0, 17.0), 8.0);
            grip.to(from, f32::NAN);
            assert!(grip.end().is_empty(), "{handle}");
        }
        assert_eq!(page.revision(), revision, "nothing to save, nothing to undo");
    }
}

#[test]
fn a_moved_curve_keeps_its_ink() {
    let page = open_page("grip-curve");
    let id = add(&page, &wave());
    page.select_ids(&[id]);
    page.selection_transform(&crate::geom::Affine { a: 2.0, b: 0.0, c: 0.0, d: 0.7, tx: 0.0, ty: 0.0 }).expect("transform");
    let before = page.view().stroke(id).expect("curve").samples.clone();
    let mut grip = Grip::new(page.clone(), id, -1, vec2(0.0, 0.0), hand()).expect("grip");
    grip.to(vec2(10.0, 20.0), 9.0);
    grip.end();
    let view = page.view();
    let after = view.stroke(id).expect("curve");
    assert!(after.flags & STROKE_CURVE != 0 && after.samples.len() == before.len());
    assert!(before.iter().zip(&after.samples).all(|(a, b)| (a.pos() + vec2(10.0, 20.0)).distance(b.pos()) < 0.004 && a.tilt == b.tilt));
}

#[test]
fn only_figures_that_are_still_there_can_be_held() {
    let page = open_page("grip-none");
    let ink = page.add_stroke(|id| Stroke::new(wavy_stroke(id, Brush::Fountain, 10.0, 10.0, 2.0))).0;
    let text = page.add_box(kind::TEXT, crate::geom::Affine::IDENTITY, 50.0, 20.0, "{}".into(), 1).expect("box");
    let id = add(&page, &rectangle());
    let hold = |id, handle| Grip::new(page.clone(), id, handle, vec2(20.0, 20.0), hand());
    assert!([ink, text, 999].iter().all(|id| hold(*id, -1).is_none()));
    assert!(hold(id, 4).is_none() && hold(id, 3).is_some());
    assert!([ink, text, 999].iter().all(|id| page.view().figure_state(*id).is_none() && page.view().figure_line(*id).is_none()));

    // Gone, or changed by somebody else, while it is in the hand.
    let mut grip = hold(id, 0).expect("grip");
    grip.to(vec2(0.0, 0.0), 5.0);
    page.selection_transform(&crate::geom::Affine::IDENTITY).expect("nothing selected");
    page.select_ids(&[id]);
    page.selection_transform(&crate::geom::Affine::translation(9.0, 0.0)).expect("moved");
    let revision = page.revision();
    assert!(grip.end().is_empty());
    let mut grip = hold(id, 0).expect("grip");
    grip.to(vec2(0.0, 0.0), 5.0);
    page.undo().expect("undo");
    page.undo().expect("undo");
    assert!(grip.end().is_empty() && page.revision() == revision + 2);
}

#[test]
fn a_figure_is_found_at_its_line() {
    let page = open_page("grip-at");
    let below = add(&page, &rectangle());
    let circle = spanned_shape(ShapeKind::Ellipse, vec2(100.0, 0.0), vec2(200.0, 100.0));
    let above = page.add_stroke(|id| Stroke::new(StrokeData { shape: Some(circle.clone()), ..stroke_data(id, Brush::Shape, 1.5, shape_samples(&circle)) })).0;
    // A hand has written over it all.
    page.add_stroke(|id| Stroke::new(wavy_stroke(id, Brush::Fountain, 20.0, 15.0, 2.0)));
    let view = page.view();
    assert_eq!(view.figure_at(vec2(60.0, 21.0), 1.0), below);
    assert_eq!(view.figure_at(vec2(150.0, 0.0), 1.0), above);
    assert_eq!(view.figure_at(vec2(150.0, 50.0), 5.0), 0, "inside is not on the line");
    assert_eq!(view.figure_at(vec2(60.0, 27.0), 1.0), 0);
    assert_eq!(view.figure_at(vec2(60.0, 27.0), 7.0), below, "a finger reaches farther");
    assert_eq!(view.figure_at(vec2(f32::NAN, 0.0), 7.0), 0);
    let line = view.figure_line(above).expect("line");
    assert!(line.chunks_exact(2).all(|p| (vec2(p[0], p[1]).distance(vec2(150.0, 50.0)) - 50.0).abs() < 0.01));
    assert_eq!(line[..2], line[line.len() - 2..]);
}

#[test]
fn figures_go_through_handles_of_the_engine() {
    let f = crate::render_tests::fixture("grip-engine");
    let id = add(&f.page, &wave());
    let state = f.page.view().figure_state(id).expect("state");
    assert_eq!((state[0], state[1], state[3]), (SHAPE_CURVE as f32, 0.0, 7.0));
    let from = vec2(state[4 + 3], state[5 + 3]);
    assert_eq!(state[6 + 3], 1.0, "a smooth node");
    assert_eq!(f.engine.figure_begin(f.handle, 999, 1, from, hand()).expect("begin"), 0);
    assert!(f.engine.figure_begin(f.handle + 999, id, 1, from, hand()).is_err());
    let pull = f.engine.figure_begin(f.handle, id, 1, from, hand()).expect("begin");
    let to = from + vec2(12.0, 0.0).rotated(TAU / 5.0);
    let moved = f.engine.figure_move(pull, to, 4.0).expect("move");
    assert!(vec2(moved[7], moved[8]).distance(to) < 1e-3);
    assert_eq!(f.engine.figure_move(pull, vec2(f32::NAN, 0.0), 5.0).expect("move"), moved);
    assert!(!f.engine.figure_outline(pull).expect("outline").is_empty());
    assert!(!f.engine.figure_end(pull).expect("end").is_empty());
    assert!(f.engine.figure_move(pull, to, 6.0).is_err() && f.engine.figure_end(pull).is_err(), "the handle is gone");
    let pull = f.engine.figure_begin(f.handle, id, -1, to, hand()).expect("begin");
    f.engine.figure_cancel(pull).expect("cancel");
    assert!(f.engine.figure_cancel(pull).is_err());
}

/// A graph that can be opened is one thing: neither its axes nor its ticks are lines to take hold of. What the hand draws
/// in it is.
#[test]
fn the_axes_of_a_graph_are_no_figures_of_their_own() {
    const DESCRIPTION: &str =
        "origin 200 200\nticks 28 28\nunits 1 1\narea 60 80 340 320\naxes ff1f1f1f 0.9\ngraph ff1f1f1f 1.4 solid x^2-2\n";
    let page = open_page("grip-plot");
    page.add_plot(DESCRIPTION, 1).expect("plot");
    let on_axis = vec2(100.0, 200.0);
    let on_tick = vec2(256.0, 201.0);
    for place in [on_axis, on_tick, vec2(200.0, 110.0), vec2(200.0, 256.0)] {
        assert_eq!(page.view().figure_at(place, 1.0), 0, "{place:?}");
    }
    let id = add(&page, &rectangle_at(vec2(110.0, 150.0)));
    assert_eq!(page.view().figure_at(on_axis + vec2(10.0, 0.0), 1.0), id);
    let own = add(&page, &Figure::from_shape(&spanned_shape(ShapeKind::Line, vec2(230.0, 110.0), vec2(300.0, 120.0))).expect("line"));
    assert_eq!(page.view().figure_at(vec2(265.0, 115.0), 1.0), own);
    // Axes without anything that remembers them are lines and arrows.
    let page = open_page("grip-axes");
    add(&page, &Figure::from_shape(&spanned_shape(ShapeKind::Arrow, vec2(60.0, 200.0), vec2(340.0, 200.0))).expect("arrow"));
    let up = add(&page, &Figure::from_shape(&spanned_shape(ShapeKind::Arrow, vec2(200.0, 320.0), vec2(200.0, 80.0))).expect("arrow"));
    assert_eq!(page.view().figure_at(vec2(200.0, 150.0), 1.0), up);
}
