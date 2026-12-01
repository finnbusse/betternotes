//! End-to-end tests through the handle API, the way the JNI layer drives the engine.

use crate::error::EngineError;
use crate::geom::{vec2, Rect, Vec2};
use crate::model::{kind, Brush, ShapeKind};
use crate::render_tests::{fixture, parse_wire};
use crate::session::STROKE_STRAIGHTEN;
use crate::shapes::{shape_polyline, spanned_shape};
use crate::stroke::{build_contours, Contours};
use crate::testutil::{handwriting, Rng};

const SHAPE_MASK_ALL: u32 = 0x7E;

/// Flattens points into `strokeAdd` samples, 4 ms apart, with neutral pressure.
fn samples(points: &[Vec2], first_index: usize) -> Vec<f32> {
    points.iter().enumerate().flat_map(|(i, p)| [p.x, p.y, 0.5, 0.0, (first_index + i) as f32 * 4.0]).collect()
}

/// Points along the polyline `corners`, about 1.5 pt apart.
fn trace(corners: &[Vec2]) -> Vec<Vec2> {
    let mut points = vec![corners[0]];
    for pair in corners.windows(2) {
        let steps = (pair[0].distance(pair[1]) / 1.5).ceil().max(1.0) as usize;
        points.extend((1..=steps).map(|i| pair[0].lerp(pair[1], i as f32 / steps as f32)));
    }
    points
}

fn bounds_of(contours: &Contours) -> Rect {
    (0..contours.len()).fold(Rect::EMPTY, |acc, i| acc.union(&contours.contour_bounds(i)))
}

#[test]
fn hold_to_shape_snaps_and_follows_the_pen() {
    let f = fixture("engine-snap");
    let stroke = f.engine.stroke_begin(f.handle, Brush::Ballpoint as i32, 0xFF22_3344, 2.0, 1.0, 0, 5_000).expect("begin");
    let path = trace(&[vec2(20.0, 20.0), vec2(120.0, 22.0), vec2(121.0, 80.0), vec2(19.0, 79.0), vec2(20.0, 21.0)]);
    let wire = f.engine.stroke_add(stroke, &samples(&path, 0), path.len(), &[], 0).expect("add");
    let (reset, frozen, _) = parse_wire(&wire);
    assert!(!reset && !frozen.is_empty(), "freehand ink freezes while drawing");

    // Only lines allowed: the rectangle is not a line. Then with everything allowed.
    assert_eq!(f.engine.stroke_snap_shape(stroke, 1 << 1).expect("snap"), 0);
    assert_eq!(f.engine.stroke_snap_shape(stroke, SHAPE_MASK_ALL).expect("snap"), ShapeKind::Rectangle as i32);
    assert_eq!(f.engine.stroke_snap_shape(stroke, SHAPE_MASK_ALL).expect("snap again"), ShapeKind::Rectangle as i32);

    // The next add resets the wet ink to the clean shape; it is all tail from now on.
    let hold = [vec2(20.0, 21.0)];
    let wire = f.engine.stroke_add(stroke, &samples(&hold, path.len()), 1, &[], 0).expect("add");
    let (reset, frozen, tail) = parse_wire(&wire);
    assert!(reset && frozen.is_empty() && !tail.is_empty());
    let snapped = bounds_of(&tail);
    assert!((snapped.l - 18.5).abs() < 3.0 && (snapped.r - 122.0).abs() < 3.0 && (snapped.t - 19.0).abs() < 3.0, "{snapped:?}");

    // Moving the pen away from the centre scales the shape; no further reset.
    let pull = [vec2(-30.0, -8.0)];
    let wire = f.engine.stroke_add(stroke, &samples(&pull, path.len() + 1), 1, &[], 0).expect("add");
    let (reset, frozen, grown) = parse_wire(&wire);
    assert!(!reset && frozen.is_empty());
    assert!(bounds_of(&grown).width() > 1.5 * snapped.width(), "{:?}", bounds_of(&grown));

    let (id, dirty) = f.engine.stroke_end(stroke).expect("end");
    let view = f.page.view();
    let committed = view.elements[0].as_stroke().expect("stroke");
    assert_eq!((committed.id, committed.brush, committed.argb, committed.created_ms), (id, Brush::Shape, 0xFF22_3344, 5_000));
    assert_eq!(committed.shape.as_ref().map(|s| (s.kind, s.points.len())), Some((ShapeKind::Rectangle, 4)));
    assert_eq!(committed.outline().contours, grown, "the committed shape is the last wet geometry");
    assert!(dirty.contains(committed.bounds().center()));
    assert!(matches!(f.engine.stroke_end(stroke), Err(EngineError::InvalidHandle { kind: "stroke", .. })));
}

#[test]
fn handwriting_does_not_snap_and_keeps_its_ink() {
    let f = fixture("engine-nosnap");
    let glyphs = handwriting(vec2(20.0, 60.0), 12.0, 3, &mut Rng(31));
    let stroke = f.engine.stroke_begin(f.handle, Brush::Fountain as i32, 0xFF00_0000, 1.5, 1.0, 0, 0).expect("begin");
    let flat: Vec<f32> = glyphs[0].iter().flat_map(|s| [s.x, s.y, s.pressure, s.tilt, s.dt_ms]).collect();
    f.engine.stroke_add(stroke, &flat, glyphs[0].len(), &[], 0).expect("add");
    assert_eq!(f.engine.stroke_snap_shape(stroke, SHAPE_MASK_ALL).expect("snap"), 0);
    let wire = f.engine.stroke_add(stroke, &flat[flat.len() - 5..], 1, &flat[..10], 2).expect("add with prediction");
    assert!(!parse_wire(&wire).0, "no reset without a shape");
    let (id, _) = f.engine.stroke_end(stroke).expect("end");
    let view = f.page.view();
    let committed = view.elements[0].as_stroke().expect("stroke");
    assert_eq!((committed.id, committed.brush), (id, Brush::Fountain));
    assert!(committed.shape.is_none());

    // Argument validation.
    let other = f.engine.stroke_begin(f.handle, 1, 0, 1.0, 1.0, 0, 0).expect("begin");
    assert!(f.engine.stroke_add(other, &[1.0, 2.0, 0.5], 1, &[], 0).is_err(), "short sample array");
    assert!(f.engine.stroke_add(other, &[], 0, &[1.0], 1).is_err(), "short prediction array");
    assert!(f.engine.stroke_set_shape(other, 0).is_err() && f.engine.stroke_set_shape(other, 7).is_err());
    assert_eq!(f.engine.stroke_end(other).expect("empty stroke"), (0, Rect::EMPTY));
    assert!(f.engine.stroke_begin(f.handle, 9, 0, 1.0, 1.0, 0, 0).is_err(), "unknown brush");
    assert!(f.engine.stroke_begin(f.handle, 1, 0, -1.0, 1.0, 0, 0).is_err(), "bad width");
    assert!(f.engine.stroke_begin(f.handle + 999, 1, 0, 1.0, 1.0, 0, 0).is_err(), "bad page");
    let cancelled = f.engine.stroke_begin(f.handle, 1, 0, 1.0, 1.0, 0, 0).expect("begin");
    f.engine.stroke_cancel(cancelled).expect("cancel");
    assert!(f.engine.stroke_add(cancelled, &[], 0, &[], 0).is_err());
    assert_eq!(f.page.element_count(kind::ALL), 1);
}

#[test]
fn shape_tool_drags_shapes_from_first_to_latest_sample() {
    let f = fixture("engine-drag");
    for (code, kind_expected) in [(1, ShapeKind::Line), (2, ShapeKind::Arrow), (3, ShapeKind::Rectangle), (4, ShapeKind::Ellipse), (5, ShapeKind::Triangle), (6, ShapeKind::Polygon)] {
        let stroke = f.engine.stroke_begin(f.handle, Brush::Shape as i32, 0xFF00_7F00, 3.0, 1.0, 0, 1).expect("begin");
        f.engine.stroke_add(stroke, &samples(&[vec2(10.0, 10.0)], 0), 1, &[], 0).expect("add");
        f.engine.stroke_set_shape(stroke, code).expect("set shape");
        let wire = f.engine.stroke_add(stroke, &samples(&[vec2(60.0, 30.0), vec2(110.0, 60.0)], 1), 2, &[], 0).expect("add");
        let (reset, frozen, tail) = parse_wire(&wire);
        assert!(reset && frozen.is_empty());
        let expected = spanned_shape(kind_expected, vec2(10.0, 10.0), vec2(110.0, 60.0));
        let ink = Rect::from_points(shape_polyline(&expected)).inflate(1.5);
        let wet = bounds_of(&tail);
        assert!((wet.l - ink.l).abs() < 0.3 && (wet.r - ink.r).abs() < 0.3 && (wet.b - ink.b).abs() < 0.3, "{kind_expected:?}: {wet:?} vs {ink:?}");

        let (id, _) = f.engine.stroke_end(stroke).expect("end");
        let view = f.page.view();
        let committed = view.elements.iter().find(|e| e.id() == id).and_then(|e| e.as_stroke()).expect("stroke");
        assert_eq!(committed.shape.as_ref().map(|s| s.kind), Some(kind_expected));
        assert_eq!(build_contours(committed.data()), tail);
    }
    assert_eq!(f.page.element_count(kind::STROKE), 6);

    // A tap with the shape tool adds nothing.
    let stroke = f.engine.stroke_begin(f.handle, Brush::Shape as i32, 0xFF00_0000, 3.0, 1.0, 0, 1).expect("begin");
    f.engine.stroke_add(stroke, &samples(&[vec2(10.0, 10.0)], 0), 1, &[], 0).expect("add");
    f.engine.stroke_set_shape(stroke, 3).expect("set shape");
    assert_eq!(f.engine.stroke_end(stroke).expect("end"), (0, Rect::EMPTY));

    // A highlighter shape stays a highlighter.
    let stroke = f.engine.stroke_begin(f.handle, Brush::Highlighter as i32, 0x80FF_FF00, 10.0, 1.0, 0, 1).expect("begin");
    f.engine.stroke_set_shape(stroke, 1).expect("set shape");
    f.engine.stroke_add(stroke, &samples(&[vec2(10.0, 100.0), vec2(200.0, 100.0)], 0), 2, &[], 0).expect("add");
    f.engine.stroke_end(stroke).expect("end");
    assert_eq!(f.page.element_count(kind::HIGHLIGHT), 1);
}

#[test]
fn straighten_flag_straightens_highlighter_strokes() {
    let f = fixture("engine-straighten");
    let wobbly: Vec<Vec2> = (0..=100).map(|i| vec2(20.0 + 2.0 * i as f32, 50.0 + 2.5 * (i as f32 * 0.3).sin() + 0.03 * i as f32)).collect();
    for (flags, straight) in [(STROKE_STRAIGHTEN, true), (0, false)] {
        let stroke = f.engine.stroke_begin(f.handle, Brush::Highlighter as i32, 0x80FF_E000, 12.0, 1.0, flags, 0).expect("begin");
        f.engine.stroke_add(stroke, &samples(&wobbly, 0), wobbly.len(), &[], 0).expect("add");
        let (id, dirty) = f.engine.stroke_end(stroke).expect("end");
        let view = f.page.view();
        let committed = view.elements.iter().find(|e| e.id() == id).and_then(|e| e.as_stroke()).expect("stroke");
        assert_eq!(committed.samples.len() == 2, straight);
        if straight {
            assert_eq!(committed.samples[0].y, committed.samples[1].y, "snapped to exactly horizontal");
            assert_eq!((committed.samples[0].x, committed.samples[1].x), (20.0, 220.0));
            assert!(dirty.contains(vec2(120.0, committed.samples[0].y)));
            assert!(committed.shape.is_none() && committed.brush == Brush::Highlighter);
        }
    }
    // A curved highlighter stroke is left alone even with the flag.
    let arc: Vec<Vec2> = (0..=60).map(|i| vec2(100.0, 300.0) + vec2(80.0, 0.0).rotated(i as f32 * 0.04)).collect();
    let stroke = f.engine.stroke_begin(f.handle, Brush::Highlighter as i32, 0x80FF_E000, 12.0, 1.0, STROKE_STRAIGHTEN, 0).expect("begin");
    f.engine.stroke_add(stroke, &samples(&arc, 0), arc.len(), &[], 0).expect("add");
    let (id, _) = f.engine.stroke_end(stroke).expect("end");
    let view = f.page.view();
    assert!(view.elements.iter().find(|e| e.id() == id).and_then(|e| e.as_stroke()).expect("stroke").samples.len() > 10);
}

#[test]
fn erase_sessions_and_clipboard_through_handles() {
    let f = fixture("engine-erase");
    let line = trace(&[vec2(10.0, 50.0), vec2(200.0, 50.0)]);
    let stroke = f.engine.stroke_begin(f.handle, Brush::Ballpoint as i32, 0xFF00_0000, 2.0, 1.0, 0, 0).expect("begin");
    f.engine.stroke_add(stroke, &samples(&line, 0), line.len(), &[], 0).expect("add");
    let (id, _) = f.engine.stroke_end(stroke).expect("end");

    // Copy, paste into a second page of the same engine.
    assert_eq!(f.engine.clipboard_count(), 0);
    assert_eq!(f.engine.selection_copy(f.handle).expect("copy"), 0, "nothing selected");
    f.page.select_ids(&[id]);
    assert_eq!(f.engine.selection_copy(f.handle).expect("copy"), 1);
    f.page.selection_clear();
    assert_eq!(f.engine.selection_copy(f.handle).expect("copy"), 0);
    assert_eq!(f.engine.clipboard_count(), 1, "an empty selection does not clear the clipboard");
    let second = f.engine.page_open(f.page.path().with_file_name("second.bnp").to_str().expect("utf-8")).expect("open");
    let (pasted, dirty) = f.engine.clipboard_paste(second, vec2(500.0, 500.0), 99).expect("paste");
    assert_eq!(pasted, 1);
    assert!(dirty.contains(vec2(500.0, 500.0)));
    assert_eq!(f.engine.page(second).expect("page").selection_ids().len(), 1);
    assert!(f.engine.clipboard_paste(second + 100, vec2(0.0, 0.0), 0).is_err());

    // Pixel-erase the middle of the original line.
    let erase = f.engine.erase_begin(f.handle, 1, 5.0, kind::STROKES).expect("begin");
    assert!(f.engine.erase_move(erase, &[400.0, 400.0], 1).expect("move").is_empty());
    assert!(f.engine.erase_move(erase, &[400.0], 1).is_err());
    let erase_again = f.engine.erase_begin(f.handle, 1, 5.0, kind::STROKES).expect("begin");
    assert!(!f.engine.erase_move(erase_again, &[100.0, 50.0], 1).expect("move").is_empty());
    assert!(f.engine.erase_end(erase_again).expect("end"));
    assert!(!f.engine.erase_end(erase).expect("end"));
    assert!(f.engine.erase_end(erase).is_err(), "the handle is gone");
    assert_eq!(f.page.element_count(kind::STROKE), 2);
    assert!(f.engine.erase_begin(f.handle, 5, 5.0, kind::STROKES).is_err());
    assert!(f.engine.erase_begin(f.handle, 0, f32::NAN, kind::STROKES).is_err());

    // Sessions keep their page alive after it was closed.
    let late = f.engine.stroke_begin(second, Brush::Felt as i32, 0xFF00_0000, 2.0, 1.0, 0, 0).expect("begin");
    f.engine.page_close(second).expect("close");
    f.engine.stroke_add(late, &samples(&line, 0), line.len(), &[], 0).expect("add after close");
    assert_ne!(f.engine.stroke_end(late).expect("end").0, 0);
}
