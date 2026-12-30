//! End-to-end tests through the handle API, the way the JNI layer drives the engine.

use crate::error::EngineError;
use crate::geom::{vec2, Affine, Rect, Vec2};
use crate::model::{kind, Brush, Sample, ShapeKind};
use crate::render_tests::{fixture, parse_wire};
use crate::session::STROKE_STRAIGHTEN;
use crate::shapes::{shape_polyline, spanned_shape, Hand, SHAPE_MASK_ALL};
use crate::stroke::{build_contours, Contours};
use crate::testutil::{hand, handwriting, stored, Rng};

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
    assert_eq!(f.engine.stroke_snap_shape(stroke, 1 << 1, hand(), 0).expect("snap"), 0);
    assert_eq!(f.engine.stroke_snap_shape(stroke, SHAPE_MASK_ALL, hand(), 0).expect("snap"), ShapeKind::Rectangle as i32);
    assert_eq!(f.engine.stroke_snap_shape(stroke, SHAPE_MASK_ALL, hand(), 0).expect("snap again"), ShapeKind::Rectangle as i32);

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
    assert_eq!(f.engine.stroke_snap_shape(stroke, SHAPE_MASK_ALL, hand(), 0).expect("snap"), 0);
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
    assert!(f.engine.stroke_set_shape(other, 0, hand()).is_err() && f.engine.stroke_set_shape(other, 7, hand()).is_err());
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
fn geometry_once_per_frame_draws_and_commits_the_same_ink() {
    let f = fixture("engine-frames");
    let flatten = |samples: &[Sample]| -> Vec<f32> { samples.iter().flat_map(|s| [s.x, s.y, s.pressure, s.tilt, s.dt_ms]).collect() };
    let ahead = samples(&[vec2(300.0, 5.0), vec2(320.0, 9.0)], 900);
    let mut rng = Rng(77);
    for brush in [Brush::Fountain, Brush::Ballpoint, Brush::Felt, Brush::Pencil, Brush::Highlighter] {
        for (flags, glyph) in handwriting(vec2(20.0, 60.0), 14.0, 4, &mut rng).iter().enumerate() {
            // Every sixth event says its last sample twice (the canvas does so after a snap).
            let twice = |i: usize, e: &[Sample]| if i % 6 == 5 { [e, &e[e.len() - 1..]].concat() } else { e.to_vec() };
            let events: Vec<Vec<f32>> = glyph.chunks(2).enumerate().map(|(i, e)| flatten(&twice(i, e))).collect();
            let begin = || f.engine.stroke_begin(f.handle, brush as i32, 0xFF22_3344, 2.0, 1.0, flags as u32 & 1, 7).expect("begin");

            // Geometry with every event, always with a predicted tip.
            let every = begin();
            let mut ink = Contours::new();
            for event in &events {
                let (_, frozen, _) = parse_wire(&f.engine.stroke_add(every, event, event.len() / 5, &ahead, 2).expect("add"));
                ink.extend_from(&frozen, 0);
            }
            let (_, frozen, tail) = parse_wire(&f.engine.stroke_add(every, &[], 0, &[], 0).expect("add"));
            ink.extend_from(&frozen, 0);
            ink.extend_from(&tail, 0);

            // The same events, geometry once for up to four of them.
            let frames = begin();
            let mut seen = Contours::new();
            for frame in events.chunks(4) {
                for event in frame {
                    f.engine.stroke_feed(frames, event, event.len() / 5).expect("feed");
                }
                let (reset, frozen, _) = parse_wire(&f.engine.stroke_add(frames, &[], 0, &ahead, 2).expect("add"));
                assert!(!reset);
                seen.extend_from(&frozen, 0);
            }
            let (_, frozen, tail) = parse_wire(&f.engine.stroke_add(frames, &[], 0, &[], 0).expect("add"));
            assert!(frozen.is_empty(), "only samples freeze ink, not questions");
            seen.extend_from(&tail, 0);
            assert_eq!(ink, seen, "{brush:?}: the wet ink");
            assert_eq!(f.engine.stroke_color(every).expect("colour"), f.engine.stroke_color(frames).expect("colour"));

            let ids = [every, frames].map(|stroke| f.engine.stroke_end(stroke).expect("end").0);
            let view = f.page.view();
            let [a, b] = ids.map(|id| view.elements.iter().find(|e| e.id() == id).and_then(|e| e.as_stroke()).expect("stroke"));
            assert_eq!(a.data().samples, b.data().samples, "{brush:?}: the samples");
            assert_eq!(a.outline().contours, b.outline().contours, "{brush:?}: the committed ink");
            if flags & 1 == 0 {
                assert_eq!(b.outline().contours, seen, "{brush:?}: wet ink becomes dry as it is");
            }
        }
    }
}

#[test]
fn a_snapped_shape_follows_samples_fed_without_geometry() {
    let f = fixture("engine-feed-snap");
    let path = trace(&[vec2(20.0, 20.0), vec2(160.0, 24.0)]);
    let pulls = [vec2(170.0, 40.0), vec2(150.0, 90.0), vec2(120.0, 130.0), vec2(121.0, 131.0)];
    let commit = |per_event: bool| {
        let stroke = f.engine.stroke_begin(f.handle, Brush::Ballpoint as i32, 0xFF22_3344, 2.0, 1.0, 0, 1).expect("begin");
        f.engine.stroke_feed(stroke, &samples(&path, 0), path.len()).expect("feed");
        assert_eq!(f.engine.stroke_snap_shape(stroke, SHAPE_MASK_ALL, hand(), 0).expect("snap"), ShapeKind::Line as i32);
        for (i, pull) in pulls.iter().enumerate() {
            let event = samples(&[*pull], path.len() + i);
            if per_event {
                f.engine.stroke_add(stroke, &event, 1, &[], 0).expect("add");
            } else {
                f.engine.stroke_feed(stroke, &event, 1).expect("feed");
            }
        }
        let (reset, frozen, tail) = parse_wire(&f.engine.stroke_add(stroke, &[], 0, &[], 0).expect("add"));
        assert_eq!(reset, !per_event, "the first geometry after the snap drops the freehand ink");
        assert!(frozen.is_empty());
        let (id, _) = f.engine.stroke_end(stroke).expect("end");
        let view = f.page.view();
        let committed = view.elements.iter().find(|e| e.id() == id).and_then(|e| e.as_stroke()).expect("stroke").outline().contours.clone();
        assert_eq!(committed, tail);
        committed
    };
    assert_eq!(commit(true), commit(false));

    let stroke = f.engine.stroke_begin(f.handle, 1, 0, 1.0, 1.0, 0, 0).expect("begin");
    assert!(f.engine.stroke_feed(stroke, &[1.0, 2.0, 0.5], 1).is_err(), "short sample array");
    f.engine.stroke_cancel(stroke).expect("cancel");
    assert!(f.engine.stroke_feed(stroke, &[], 0).is_err());
}

#[test]
fn shape_tool_drags_shapes_from_first_to_latest_sample() {
    let f = fixture("engine-drag");
    for (code, kind_expected) in [(1, ShapeKind::Line), (2, ShapeKind::Arrow), (3, ShapeKind::Rectangle), (4, ShapeKind::Ellipse), (5, ShapeKind::Triangle), (6, ShapeKind::Polygon)] {
        let stroke = f.engine.stroke_begin(f.handle, Brush::Shape as i32, 0xFF00_7F00, 3.0, 1.0, 0, 1).expect("begin");
        f.engine.stroke_add(stroke, &samples(&[vec2(10.0, 10.0)], 0), 1, &[], 0).expect("add");
        f.engine.stroke_set_shape(stroke, code, hand()).expect("set shape");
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
    f.engine.stroke_set_shape(stroke, 3, hand()).expect("set shape");
    assert_eq!(f.engine.stroke_end(stroke).expect("end"), (0, Rect::EMPTY));

    // A highlighter shape stays a highlighter.
    let stroke = f.engine.stroke_begin(f.handle, Brush::Highlighter as i32, 0x80FF_FF00, 10.0, 1.0, 0, 1).expect("begin");
    f.engine.stroke_set_shape(stroke, 1, hand()).expect("set shape");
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

/// Numbers nobody should send, among some that make sense.
fn odd(rng: &mut Rng) -> f32 {
    const ODD: [f32; 12] = [f32::NAN, f32::INFINITY, f32::NEG_INFINITY, f32::MAX, f32::MIN, 1e30, -4.3e6, 1e7, 0.0, -0.0, 1e-30, 1e-3];
    match (rng.unit() * 40.0) as usize {
        i if i < ODD.len() => ODD[i],
        _ => rng.range(-50.0, 400.0),
    }
}

/// Strokes, figures and pulls all at once, with senseless numbers, handles that are gone, and somebody else at work on
/// the page: nothing panics, and no element is lost, doubled or damaged.
#[test]
fn whatever_the_hand_does_no_figure_is_lost_or_doubled() {
    for seed in 1..=40 {
        let f = fixture("engine-odd-figures");
        let mut rng = Rng(seed * 7_919);
        let rng = &mut rng;
        let (mut strokes, mut pulls): (Vec<u64>, Vec<u64>) = (Vec::new(), Vec::new());
        let any = |ids: &[u64], rng: &mut Rng| ids.get((rng.unit() * (ids.len() + 1) as f32) as usize).copied().unwrap_or(12_345);
        for step in 0..160 {
            let ids = || f.page.element_ids();
            let before = ids();
            let odd_hand = |rng: &mut Rng| Hand::new(odd(rng), None, (rng.unit() * 8.0) as u32);
            match (rng.unit() * 15.0) as usize {
                0 | 1 => {
                    let brush = (rng.unit() * 6.0) as i32;
                    strokes.extend(f.engine.stroke_begin(f.handle, brush, 0xFF00_0000, 0.1 + 5.0 * rng.unit(), 1.0, 0, step));
                }
                2..=4 => {
                    let n = if rng.unit() < 0.1 { 3_000 } else { 30 };
                    let (from, way) = (vec2(odd(rng), odd(rng)), vec2(rng.range(-9.0, 9.0), rng.range(-9.0, 9.0)));
                    let is_wild = rng.unit() < 0.3;
                    let points: Vec<f32> = (0..n)
                        .flat_map(|i| {
                            let p = if is_wild { vec2(odd(rng), odd(rng)) } else { from + way * i as f32 + way.perp() * (0.2 * i as f32).sin() };
                            [p.x, p.y, odd(rng), odd(rng), odd(rng)]
                        })
                        .collect();
                    let _ = f.engine.stroke_feed(any(&strokes, rng), &points, n);
                }
                5 => drop(f.engine.stroke_snap_shape(any(&strokes, rng), SHAPE_MASK_ALL, odd_hand(rng), (rng.unit() * 8.0) as u32)),
                6 => drop(f.engine.stroke_set_shape(any(&strokes, rng), (rng.unit() * 10.0) as i32 - 1, odd_hand(rng))),
                7 => {
                    let stroke = any(&strokes, rng);
                    let _ = (f.engine.stroke_figure(stroke), f.engine.stroke_morph(stroke, odd(rng)), f.engine.stroke_add(stroke, &[], 0, &[], 0));
                }
                8 | 9 => {
                    let stroke = any(&strokes, rng);
                    let depth = f.page.undo_depth_for_tests();
                    let steps = f.engine.stroke_steps(stroke);
                    let end = f.engine.stroke_end(stroke);
                    assert_eq!(steps.is_ok(), end.is_ok());
                    let id = end.map_or(0, |(id, _)| id);
                    assert_eq!(id != 0, steps.as_ref().is_ok_and(|steps| *steps > 0));
                    assert_eq!(f.page.undo_depth_for_tests(), depth + steps.unwrap_or(0), "as many steps as promised");
                    assert_eq!(ids(), before.iter().copied().chain((id != 0).then_some(id)).collect::<Vec<_>>());
                    strokes.retain(|other| *other != stroke);
                }
                10 | 11 => {
                    let handle = (rng.unit() * 9.0) as i32 - 2;
                    let handle = if rng.unit() < 0.1 { i32::MIN } else { handle };
                    pulls.extend(f.engine.figure_begin(f.handle, any(&before, rng), handle, vec2(odd(rng), odd(rng)), odd_hand(rng)));
                }
                12 => {
                    for _ in 0..5 {
                        let pull = any(&pulls, rng);
                        if let Ok(state) = f.engine.figure_move(pull, vec2(odd(rng), odd(rng)), odd(rng)) {
                            assert_eq!(state.len(), 7 + 3 * state[3] as usize + 4 * state[6 + 3 * state[3] as usize] as usize, "{state:?}");
                            assert!(state.iter().all(|v| v.is_finite()), "{state:?}");
                        }
                        assert!(f.engine.figure_outline(pull).unwrap_or_default().iter().all(|v| v.is_finite()));
                    }
                }
                13 => {
                    let pull = any(&pulls, rng);
                    let _ = f.engine.figure_end(pull);
                    assert_eq!(ids(), before, "a pull adds nothing and takes nothing away");
                    pulls.retain(|other| *other != pull);
                }
                _ => match (rng.unit() * 4.0) as usize {
                    0 => drop(f.page.undo()),
                    1 => drop(f.page.redo()),
                    2 => drop(f.page.remove_element(any(&before, rng))),
                    _ => {
                        f.page.select_all(kind::ALL);
                        let _ = f.page.selection_transform(&Affine { a: odd(rng), b: 0.0, c: 0.0, d: odd(rng), tx: odd(rng), ty: odd(rng) });
                    }
                },
            }
            let view = f.page.view();
            for id in ids() {
                let state = view.figure_state(id);
                assert_eq!((state.is_some(), state.is_some()), (view.figure(id).is_some(), view.figure_line(id).is_some()));
            }
            let mut unique = ids();
            unique.sort_unstable();
            unique.dedup();
            assert_eq!(unique.len(), view.elements.len());
        }
        let _ = f.page.save();
        let reloaded = crate::storage::load(f.page.path()).expect("the page can be read again");
        assert_eq!(stored(&reloaded.elements), stored(&f.page.view().elements), "seed {seed}");
    }
}
