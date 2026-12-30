//! Tests of guided strokes: whatever happens to the guide while the pen is down, the stroke
//! that is committed is the one that was shown last.

use std::sync::Arc;

use crate::geom::{closest_on_segment, vec2, Rect, Vec2};
use crate::model::{quantum, Brush, Element, Sample, ShapeKind, Stroke, WIDTH_RANGE};
use crate::page::Page;
use crate::render_tests::{fixture, parse_wire};
use crate::session::{EdgeGuide, StrokeSession, STROKE_EXACT, STROKE_STRAIGHTEN};
use crate::shapes::{Figure, SHAPE_MASK_ALL, SNAP_CATCHES};
use crate::snapping::MM;
use crate::storage;
use crate::stroke::{build_contours, Contours};
use crate::testutil::{draw, hand, handwriting, line_samples, open_page, stored, stroke_data, Rng};

const FREEHAND: [Brush; 5] = [Brush::Fountain, Brush::Ballpoint, Brush::Felt, Brush::Highlighter, Brush::Pencil];
/// How far the storage lattice may move a point off its edge.
const LATTICE: f32 = 1.0 / quantum::POS;

fn guide(a: Vec2, b: Vec2) -> EdgeGuide {
    EdgeGuide { a, b, width: None, start: None }
}

fn flatten(samples: &[Sample]) -> Vec<f32> {
    samples.iter().flat_map(|s| [s.x, s.y, s.pressure, s.tilt, s.dt_ms]).collect()
}

/// A session together with the wet ink the app would show for it.
struct Pen {
    page: Arc<Page>,
    session: StrokeSession,
    frozen: Contours,
    tail: Contours,
    /// True when the latest delta was a reset.
    reset: bool,
}

impl Pen {
    fn down(name: &str, brush: Brush, width: f32, flags: u32) -> Pen {
        let page = open_page(name);
        let session = StrokeSession::new(page.clone(), brush, 0xFF20_3040, width, 1.0, flags, 1_000).expect("begin");
        Pen { page, session, frozen: Contours::new(), tail: Contours::new(), reset: false }
    }

    fn add(&mut self, samples: &[Sample], predicted: &[Sample]) {
        let wire = self.session.add(&flatten(samples), samples.len(), &flatten(predicted), predicted.len()).expect("add");
        let (reset, frozen, tail) = parse_wire(&wire);
        self.reset = reset;
        if reset {
            self.frozen = Contours::new();
        }
        self.frozen.extend_from(&frozen, 0);
        self.tail = tail;
    }

    /// Fetches the wet ink without new input.
    fn refresh(&mut self) {
        self.add(&[], &[]);
    }

    fn guide(&mut self, guide: Option<EdgeGuide>) {
        self.session.set_guide(guide).expect("guide");
    }

    fn wet(&self) -> Contours {
        let mut wet = self.frozen.clone();
        wet.extend_from(&self.tail, 0);
        wet
    }

    /// Lifts the pen, checks that wet, committed and reloaded ink are the same, and returns the
    /// stroke.
    fn up(mut self, what: &str) -> Arc<Element> {
        self.refresh();
        let (id, dirty) = self.session.end();
        assert!(id != 0 && !dirty.is_empty(), "{what}: nothing was added");
        let element = self.page.view().elements[0].clone();
        let stroke = element.as_stroke().expect("stroke");
        assert_eq!(stroke.outline().contours, self.wet(), "{what}: committed ink differs from wet ink");
        assert_eq!(build_contours(stroke.data()), self.wet(), "{what}: ink built from the stored samples differs from wet ink");
        assert!(self.page.save().expect("save"));
        let reloaded = storage::load(self.page.path()).expect("load");
        assert_eq!(reloaded.elements[0].as_stroke().expect("stroke").data(), stroke.data(), "{what}: the page file changed the stroke");
        element
    }
}

fn samples_of(element: &Element) -> &[Sample] {
    &element.as_stroke().expect("stroke").samples
}

fn distance_to(guide: &EdgeGuide, p: Vec2) -> f32 {
    closest_on_segment(p, guide.a, guide.b).0.sqrt()
}

#[test]
fn guided_ink_runs_on_the_edge_and_ends_at_its_corners() {
    let mut rng = Rng(5);
    // 16 cm at 37 degrees, the pen wandering up to 6 pt beside it and past both ends.
    let edge = guide(vec2(60.0, 80.0), vec2(60.0, 80.0) + vec2(453.6, 0.0).rotated(37f32.to_radians()));
    let along = edge.b - edge.a;
    let input: Vec<Sample> = (0..10_000)
        .filter_map(|i| {
            let t = i as f32 / 9_999.0 * 1.2 - 0.1;
            let p = edge.a + along * t + along.normalized().perp() * rng.range(-6.0, 6.0);
            Sample::quantized(p.x, p.y, rng.range(0.2, 0.9), 0.3, i as f32 * 0.5)
        })
        .collect();
    for brush in FREEHAND {
        let width = if brush == Brush::Highlighter { 12.0 } else { 1.4 };
        let mut pen = Pen::down("guide-edge", brush, width, 0);
        pen.guide(Some(edge));
        for batch in input.chunks(7) {
            pen.add(batch, &[]);
            assert_eq!(pen.reset, batch[0] == input[0], "only the first delta is a reset");
        }
        let element = pen.up(&format!("{brush:?}"));
        let samples = samples_of(&element);
        for sample in samples {
            assert!(distance_to(&edge, sample.pos()) <= LATTICE, "{brush:?}: {:?} is off the edge", sample.pos());
        }
        let (first, last) = (samples[0].pos(), samples[samples.len() - 1].pos());
        assert!(first.distance(edge.a) <= LATTICE && last.distance(edge.b) <= LATTICE, "{brush:?}: {first:?} … {last:?}");
        // Pressure stays: the ink is not flattened to one value.
        assert!(samples.iter().any(|s| s.pressure < 0.3) && samples.iter().any(|s| s.pressure > 0.8));
        // The ink itself stays within the reach of the brush on both sides of the edge.
        let outline = element.as_stroke().expect("stroke").outline().clone();
        let reach = 0.5 * width * brush.max_radius_factor() + 0.1;
        for vertex in outline.contours.iter().flat_map(|c| c.chunks_exact(2)) {
            assert!(distance_to(&edge, vec2(vertex[0], vertex[1])) <= reach, "{brush:?}: ink at {vertex:?}");
        }
    }
}

#[test]
fn predicted_samples_follow_the_guide_and_are_never_stored() {
    let edge = guide(vec2(20.0, 50.0), vec2(120.0, 50.0));
    let input = line_samples(vec2(20.0, 53.0), vec2(80.0, 47.0), 1.0);
    let ahead = line_samples(vec2(82.0, 30.0), vec2(200.0, 10.0), 20.0);
    let mut pen = Pen::down("guide-predicted", Brush::Ballpoint, 2.0, 0);
    pen.guide(Some(edge));
    pen.add(&input, &ahead);
    let bounds = |c: &Contours| (0..c.len()).fold(Rect::EMPTY, |acc, i| acc.union(&c.contour_bounds(i)));
    let shown = bounds(&pen.wet());
    assert!((shown.r - 121.0).abs() < 0.1, "the prediction ends at the corner: {shown:?}");
    assert!(shown.t > 48.8 && shown.b < 51.2, "and stays on the edge: {shown:?}");
    pen.refresh();
    assert!((bounds(&pen.wet()).r - 81.0).abs() < 0.1, "without prediction the ink ends at the pen");
    let element = pen.up("predicted");
    assert!(samples_of(&element).iter().all(|s| s.x <= 80.0));
}

#[test]
fn a_guided_stroke_begins_where_the_guide_says() {
    // A highlighter that came down in the first letter of a word, 4 pt behind its beginning.
    let line = EdgeGuide { width: Some(11.0), start: Some(vec2(50.0, 0.0)), ..guide(vec2(50.0, 80.0), vec2(300.0, 80.0)) };
    let input = line_samples(vec2(54.0, 83.0), vec2(160.0, 78.0), 1.5);
    let mut pen = Pen::down("guide-start", Brush::Highlighter, 14.0, 0);
    pen.add(&input[..6], &[]);
    pen.guide(Some(line));
    pen.add(&input[6..], &[]);
    let late = pen.up("start");
    let samples = samples_of(&late);
    assert_eq!((samples[0].pos(), samples[0].dt_ms), (vec2(50.0, 80.0), input[0].dt_ms));
    assert!(samples[1..].iter().all(|s| s.x > 54.0 && s.y == 80.0), "only the first one is moved along the line");

    // The same when the guide is there before the pen is, and whatever the pen begins with.
    let mut pen = Pen::down("guide-start", Brush::Highlighter, 14.0, 0);
    pen.guide(Some(line));
    pen.session.feed(&[f32::NAN; 5], 1).expect("feed");
    pen.add(&input, &[]);
    assert_eq!(pen.up("early").as_stroke().expect("stroke").data(), late.as_stroke().expect("stroke").data());

    // It ends at the ends of the guide like everything else.
    let mut pen = Pen::down("guide-start", Brush::Highlighter, 14.0, 0);
    pen.add(&input, &[]);
    pen.guide(Some(EdgeGuide { start: Some(vec2(-900.0, 5.0)), ..line }));
    assert_eq!(samples_of(&pen.up("clamped"))[0].pos(), vec2(50.0, 80.0));
}

#[test]
fn a_mark_never_goes_back() {
    let line = EdgeGuide { width: Some(11.0), start: Some(vec2(50.0, 80.0)), ..guide(vec2(50.0, 80.0), vec2(300.0, 80.0)) };
    let there = line_samples(vec2(54.0, 83.0), vec2(160.0, 78.0), 1.5);
    let mut input = there.clone();
    input.extend(line_samples(vec2(159.0, 78.0), vec2(20.0, 90.0), 1.5));
    input.extend(line_samples(vec2(21.0, 90.0), vec2(150.0, 82.0), 1.5));
    let mark = |line: EdgeGuide, input: &[Sample]| {
        let mut pen = Pen::down("guide-back", Brush::Highlighter, 14.0, 0);
        pen.guide(Some(line));
        pen.add(input, &[]);
        pen.up("mark")
    };
    let (forth, back) = (mark(line, &there), mark(line, &input));
    assert!(samples_of(&back).windows(2).all(|two| two[0].x <= two[1].x), "from the left to the right only");
    assert_eq!(samples_of(&back).last().map(Sample::pos), Some(vec2(160.0, 80.0)));
    let outline = |mark: &Element| mark.as_stroke().expect("stroke").outline().contours.clone();
    assert_eq!(outline(&back), outline(&forth), "the same ends as without the way back");

    // Neither does the tip that is drawn ahead of the pen; what it reaches is forgotten again.
    let mut pen = Pen::down("guide-back", Brush::Highlighter, 14.0, 0);
    pen.guide(Some(line));
    pen.add(&there, &line_samples(vec2(161.0, 78.0), vec2(190.0, 78.0), 1.5));
    pen.add(&[], &line_samples(vec2(159.0, 78.0), vec2(100.0, 78.0), 1.5));
    assert_eq!(samples_of(&pen.up("ahead")).last().map(Sample::pos), Some(vec2(160.0, 80.0)));

    // From the right to the left: the other end of the segment is where it goes.
    let left = mark(EdgeGuide { a: line.b, b: line.a, start: Some(vec2(170.0, 80.0)), ..line }, &input);
    assert!(samples_of(&left).windows(2).all(|two| two[0].x >= two[1].x));
    assert_eq!(samples_of(&left).last().map(Sample::pos), Some(vec2(50.0, 80.0)));
}

/// A guide somewhere on the part of the page the test strokes are drawn on.
fn random_guide(rng: &mut Rng) -> EdgeGuide {
    let mut point = || vec2(rng.range(0.0, 260.0), rng.range(0.0, 120.0));
    let (a, b, start) = (point(), point(), point());
    EdgeGuide { a, b, width: (rng.unit() < 0.4).then(|| rng.range(0.5, 14.0)), start: (rng.unit() < 0.4).then_some(start) }
}

#[test]
fn wet_ink_is_committed_ink_in_every_order_of_setting_changing_and_clearing() {
    let mut rng = Rng(2024);
    let mut released = 0;
    for round in 0..400 {
        let brush = FREEHAND[round % FREEHAND.len()];
        let width = rng.range(0.6, 9.0);
        let input = handwriting(vec2(30.0, 60.0), 14.0, 1, &mut rng).remove(0);
        let flags = if rng.unit() < 0.5 { STROKE_EXACT } else { 0 };
        let mut pen = Pen::down("guide-orders", brush, width, flags);
        let (mut current, mut changed, mut touched) = (None, false, false);
        let mut fed = 0;
        while fed < input.len() {
            let next = match (rng.unit() * 10.0) as u32 {
                0 | 1 => Some(random_guide(&mut rng)),
                2 => None,
                _ => current,
            };
            changed |= next != current;
            touched |= next.is_some();
            current = next;
            pen.guide(current);
            if rng.unit() < 0.2 {
                continue; // the guide may change several times before the app asks for ink
            }
            let batch = ((rng.unit() * 9.0) as usize).min(input.len() - fed);
            let ahead = fed + batch;
            if rng.unit() < 0.3 {
                // Taken in without asking what it looks like.
                pen.session.feed(&flatten(&input[fed..ahead]), batch).expect("feed");
                fed = ahead;
                continue;
            }
            pen.add(&input[fed..ahead], &input[ahead..(ahead + 3).min(input.len())]);
            assert_eq!(pen.reset, changed, "round {round}: a changed guide, and nothing else, resets the wet ink");
            changed = false;
            fed = ahead;
        }
        let what = format!("round {round}, {brush:?}, {current:?}");
        let element = pen.up(&what);
        let stroke = element.as_stroke().expect("stroke");
        assert_eq!(stroke.has_exact_color(), flags == STROKE_EXACT, "{what}");
        if let Some(edge) = current {
            assert!(stroke.samples.iter().all(|s| distance_to(&edge, s.pos()) <= LATTICE), "{what}: ink off the edge");
            assert_eq!(stroke.width, edge.width.unwrap_or(width), "{what}");
        } else if touched {
            // Released: exactly the stroke the hand would have drawn without any guide.
            let mut free = Pen::down("guide-free", brush, width, flags);
            free.add(&input, &[]);
            assert_eq!(free.up(&what).as_stroke().expect("stroke").data(), stroke.data(), "{what}");
            released += 1;
        }
    }
    assert!(released > 20, "only {released} strokes were released");
}

#[test]
fn the_result_depends_on_the_last_guide_only() {
    let mut rng = Rng(77);
    let input = draw(&[vec2(20.0, 40.0), vec2(90.0, 52.0), vec2(200.0, 45.0)], 260.0, &mut rng);
    let last = EdgeGuide { width: Some(3.0), ..guide(vec2(10.0, 44.0), vec2(180.0, 50.0)) };
    let commit = |guides: &[(usize, Option<EdgeGuide>)]| {
        let mut pen = Pen::down("guide-last", Brush::Fountain, 1.2, 0);
        for (i, sample) in input.iter().enumerate() {
            for (_, guide) in guides.iter().filter(|(at, _)| *at == i) {
                pen.guide(*guide);
            }
            pen.add(&[*sample], &[]);
        }
        let element = pen.up("last guide");
        element.as_stroke().expect("stroke").data().clone()
    };
    let expected = commit(&[(0, Some(last))]);
    let other = random_guide(&mut rng);
    assert_eq!(commit(&[(0, Some(other)), (9, None), (20, Some(last))]), expected);
    assert_eq!(commit(&[(0, Some(last)), (5, Some(other)), (6, Some(last))]), expected);
    assert_eq!(commit(&[(0, None), (0, Some(other)), (30, Some(last)), (31, Some(last))]), expected);
}

#[test]
fn a_released_stroke_and_an_untouched_one_are_stored_byte_for_byte_alike() {
    let mut rng = Rng(4);
    for brush in FREEHAND {
        for input in handwriting(vec2(20.0, 60.0), 11.0, 8, &mut rng) {
            let commit = |guided: bool| {
                let mut pen = Pen::down("guide-bytes", brush, 1.7, 0);
                for (i, batch) in input.chunks(3).enumerate() {
                    if guided && i == 1 {
                        pen.guide(Some(EdgeGuide { width: Some(20.0), ..guide(vec2(0.0, 0.0), vec2(300.0, 90.0)) }));
                    }
                    if guided && i == 3 {
                        pen.guide(None);
                    }
                    pen.add(batch, &[]);
                }
                pen.guide(None);
                stored(&std::iter::once(pen.up("released")).collect())
            };
            assert_eq!(commit(true), commit(false), "{brush:?}");
        }
    }
}

#[test]
fn straightening_and_shapes_respect_the_guide() {
    // A highlighter edge at 3 degrees: straightening would turn it to exactly horizontal.
    let edge = guide(vec2(20.0, 60.0), vec2(20.0, 60.0) + vec2(200.0, 0.0).rotated(3f32.to_radians()));
    let input = line_samples(vec2(18.0, 58.0), vec2(230.0, 66.0), 2.0);
    let mut pen = Pen::down("guide-straighten", Brush::Highlighter, 12.0, STROKE_STRAIGHTEN);
    pen.guide(Some(edge));
    pen.add(&input, &[]);
    let element = pen.up("highlighter");
    let samples = samples_of(&element);
    assert!(samples.len() > 2 && samples[samples.len() - 1].pos().distance(edge.b) <= LATTICE);

    // Shape mode keeps its shape; the guided pen spans it.
    let mut pen = Pen::down("guide-shape", Brush::Shape, 2.0, 0);
    pen.session.set_shape(ShapeKind::Line as i32, hand()).expect("shape");
    pen.guide(Some(EdgeGuide { width: Some(5.0), ..edge }));
    pen.add(&input, &[]);
    assert!(pen.reset);
    let element = pen.up("shape");
    let stroke = element.as_stroke().expect("stroke");
    let shape = stroke.shape.as_ref().expect("shape");
    assert_eq!((shape.kind, stroke.width), (ShapeKind::Line, 5.0));
    assert!(shape.points.iter().all(|p| distance_to(&edge, *p) <= LATTICE));

    // Hold-to-shape on a guided stroke finds the edge itself.
    let mut pen = Pen::down("guide-snap", Brush::Ballpoint, 2.0, 0);
    pen.guide(Some(edge));
    pen.add(&input, &[]);
    assert_eq!(pen.session.snap_shape(SHAPE_MASK_ALL, hand(), 0), ShapeKind::Line as i32);
    pen.guide(None);
    pen.add(&input[input.len() - 1..], &[]);
    pen.up("snapped");
}

#[test]
fn odd_guides_neither_panic_nor_lose_the_stroke() {
    let input = line_samples(vec2(10.0, 10.0), vec2(90.0, 30.0), 1.0);
    let p = vec2(40.0, 40.0);
    let mut pen = Pen::down("guide-odd", Brush::Fountain, 2.0, 0);
    pen.add(&input[..20], &[]);
    let before = pen.wet();
    for bad in [
        guide(vec2(f32::NAN, 0.0), p),
        guide(p, vec2(0.0, f32::INFINITY)),
        EdgeGuide { width: Some(f32::NAN), ..guide(p, vec2(0.0, 0.0)) },
        EdgeGuide { width: Some(f32::INFINITY), ..guide(p, vec2(0.0, 0.0)) },
        EdgeGuide { width: Some(-1.0), ..guide(p, vec2(0.0, 0.0)) },
        EdgeGuide::from_array([0.0, 0.0, 1.0, 1.0, f32::NAN]),
        EdgeGuide { start: Some(vec2(f32::NAN, 0.0)), ..guide(p, vec2(0.0, 0.0)) },
    ] {
        assert!(pen.session.set_guide(Some(bad)).is_err(), "{bad:?}");
    }
    pen.refresh();
    assert!(!pen.reset && pen.wet() == before, "a refused guide leaves the stroke alone");
    assert_eq!(EdgeGuide::from_array([1.0, 2.0, 3.0, 4.0, 0.0]).width, None);
    assert_eq!(EdgeGuide::from_array([1.0, 2.0, 3.0, 4.0, -7.0]).width, None);
    assert_eq!(EdgeGuide::from_array([1.0, 2.0, 3.0, 4.0, 7.0]), EdgeGuide { width: Some(7.0), ..guide(vec2(1.0, 2.0), vec2(3.0, 4.0)) });

    // Huge edges and widths, samples that are not numbers, an edge without length.
    let far = f32::MAX;
    pen.guide(Some(EdgeGuide { width: Some(far), ..guide(vec2(-far, -far), vec2(far, far)) }));
    pen.add(&input[20..40], &input[40..42]);
    let odd = [f32::NAN, 1.0, 0.5, 0.0, 0.0, 1.0, f32::INFINITY, 0.5, 0.0, 0.0, 5e30, -5e30, f32::NAN, f32::NAN, f32::NAN];
    let wire = pen.session.add(&odd, 3, &odd, 3).expect("add");
    assert!(wire.iter().all(|v| v.is_finite()));
    pen.guide(Some(guide(p, p)));
    pen.add(&input[40..], &[]);
    let dot = pen.wet();
    assert_eq!(dot.len(), 1);
    assert!(dot.contour_bounds(0).center().distance(p) < 0.05);
    let element = pen.up("dot");
    assert!(samples_of(&element).iter().all(|s| s.pos() == p));

    let mut wide = Pen::down("guide-wide", Brush::Felt, 2.0, 0);
    wide.guide(Some(EdgeGuide { width: Some(far), ..guide(p, vec2(90.0, 40.0)) }));
    wide.add(&input[..1], &[]);
    assert_eq!(wide.up("one point").as_stroke().expect("stroke").width, WIDTH_RANGE.1);

    // A guide without a single sample adds nothing.
    let mut empty = Pen::down("guide-empty", Brush::Felt, 2.0, 0);
    empty.guide(Some(guide(p, vec2(0.0, 0.0))));
    empty.refresh();
    assert_eq!(empty.session.end(), (0, Rect::EMPTY));
}

#[test]
fn guides_work_through_handles() {
    let f = fixture("guide-handles");
    let stroke = f.engine.stroke_begin(f.handle, Brush::Ballpoint as i32, 0xFF00_0000, 2.0, 1.0, 0, 0).expect("begin");
    let edge = guide(vec2(10.0, 20.0), vec2(110.0, 20.0));
    f.engine.stroke_set_guide(stroke, Some(edge)).expect("set");
    assert!(f.engine.stroke_set_guide(stroke, Some(guide(vec2(f32::NAN, 0.0), edge.b))).is_err());
    let input = line_samples(vec2(10.0, 24.0), vec2(90.0, 17.0), 1.0);
    f.engine.stroke_add(stroke, &flatten(&input), input.len(), &[], 0).expect("add");
    let (id, dirty) = f.engine.stroke_end(stroke).expect("end");
    assert!(id != 0 && dirty.t > 15.0 && dirty.b < 25.0);
    assert!(f.engine.stroke_set_guide(stroke, None).is_err(), "the handle is gone");
    // One undo step, like any other stroke.
    assert!(f.page.undo().is_some() && !f.page.can_undo());
}

#[test]
#[ignore = "benchmark: cargo test -p bn-core --release -- --ignored --nocapture bench"]
fn bench_guided_stroke() {
    let input = line_samples(vec2(20.0, 80.0), vec2(520.0, 90.0), 0.35);
    let edge = guide(vec2(0.0, 80.0), vec2(500.0, 88.0));
    let flat = flatten(&input);
    let page = open_page("guide-bench");
    let mut calls = 0u32;
    for (name, guide) in [("free", None), ("guided", Some(edge))] {
        let start = std::time::Instant::now();
        calls = 0;
        for _ in 0..200 {
            let mut session = StrokeSession::new(page.clone(), Brush::Fountain, 0xFF00_0000, 1.8, 1.0, 0, 0).expect("begin");
            session.set_guide(guide).expect("guide");
            for batch in flat.chunks(20) {
                std::hint::black_box(session.add(batch, batch.len() / 5, &batch[..5], 1).expect("add"));
                calls += 1;
            }
        }
        println!("strokeAdd {name}: {:.2} us per call of 4 samples", start.elapsed().as_secs_f64() * 1e6 / f64::from(calls));
    }
    let mut session = StrokeSession::new(page, Brush::Fountain, 0xFF00_0000, 1.8, 1.0, 0, 0).expect("begin");
    session.add(&flat, input.len(), &[], 0).expect("add");
    let start = std::time::Instant::now();
    for i in 0..200 {
        session.set_guide((i % 2 == 0).then_some(edge)).expect("guide");
    }
    println!("strokeSetGuide on {} samples: {:.1} us", input.len(), start.elapsed().as_secs_f64() * 1e6 / 200.0);
    assert!(calls > 0);
}

/// Draws a rectangle by hand, holds the pen until it is one, and pulls that. With the ink of the same pen that did not hold.
fn held(name: &'static str, brush: Brush, flags: u32) -> (Pen, Contours) {
    let corners = [vec2(20.0, 20.0), vec2(120.0, 22.0), vec2(121.0, 80.0), vec2(19.0, 79.0), vec2(20.0, 21.0)];
    let path: Vec<Vec2> = corners.windows(2).flat_map(|w| (0..40).map(|i| w[0].lerp(w[1], i as f32 / 40.0)).collect::<Vec<_>>()).collect();
    let mut pen = Pen::down(name, brush, 1.7, flags);
    let mut free = Pen::down("held-free", brush, 1.7, flags);
    let drawn = draw(&path, 300.0, &mut Rng(4));
    free.add(&drawn, &[]);
    pen.add(&drawn, &[]);
    assert_eq!(pen.session.steps(), 1);
    assert_eq!(pen.session.snap_shape(SHAPE_MASK_ALL, hand(), 0), ShapeKind::Rectangle as i32);
    // The pen pulls the figure a little.
    let from = drawn.last().expect("samples").dt_ms + 450.0;
    let pull: Vec<Sample> = line_samples(vec2(22.0, 21.0), vec2(5.0, 5.0), 1.0).into_iter().map(|s| Sample { dt_ms: from + s.dt_ms, ..s }).collect();
    for pen in [&mut free, &mut pen] {
        pen.add(&pull, &[]);
    }
    (pen, free.wet())
}

#[test]
fn undo_gives_back_the_line_as_it_was_drawn_and_then_nothing() {
    for brush in FREEHAND.into_iter().chain([Brush::Highlighter]) {
        let (mut pen, ink) = held("held-steps", brush, STROKE_STRAIGHTEN | STROKE_EXACT);
        let color = pen.session.color();
        assert_eq!(pen.session.steps(), 2, "{brush:?}");
        let page = pen.page.clone();
        let (id, dirty) = pen.session.end();
        let element = || page.view().elements.iter().find(|e| e.id() == id).cloned();

        let done = element().expect("figure");
        let figure = done.as_stroke().expect("stroke");
        assert_eq!(figure.shape.as_ref().map(|shape| shape.kind), Some(ShapeKind::Rectangle), "{brush:?}");
        assert!(figure.bounds().l < 10.0 && dirty.contains(figure.bounds().center()));
        assert_eq!(page.undo_depth_for_tests(), 2);

        page.undo().expect("undo");
        let first = element().expect("line");
        let line = first.as_stroke().expect("stroke");
        assert_eq!((line.brush, line.argb, line.has_exact_color(), line.shape.is_none()), (brush, color, true, true), "{brush:?}");
        assert_eq!((line.width, line.created_ms), (figure.width, figure.created_ms));
        assert_eq!(line.outline().contours, ink, "{brush:?}: the ink that was wet");
        assert_eq!(crate::stroke::build_contours(line.data()), ink, "{brush:?}: and that a page file gives back");
        assert_eq!(Figure::of(line), None);
        page.undo().expect("undo");
        assert!(element().is_none() && !page.can_undo());

        page.redo().expect("redo");
        assert!(Arc::ptr_eq(&element().expect("line"), &first));
        page.redo().expect("redo");
        assert!(Arc::ptr_eq(&element().expect("figure"), &done));
    }
}

/// The time a hand takes to put something `way` pt away in its place, and where it is on the way: it aims at 2 mm
/// (Fitts), and goes without a jerk.
fn aimed(from: Vec2, to: Vec2, since: f32) -> Vec<Sample> {
    let duration = 150.0 + 150.0 * (1.0 + from.distance(to) / (2.0 * MM as f32)).log2();
    let steps = (duration / 8.0) as usize;
    let at = |i: usize| {
        let t = i as f32 / steps as f32;
        let p = from.lerp(to, t * t * t * (10.0 - 15.0 * t + 6.0 * t * t));
        Sample::quantized(p.x, p.y, 0.5, 0.0, since + t * duration)
    };
    (1..=steps).filter_map(at).collect()
}

/// `path` drawn by a hand that rests for half a second after `share` of it: what comes until then, and after it.
fn rested(path: &[Vec2], speed: f32, share: f32, seed: u64) -> (Vec<Sample>, Vec<Sample>) {
    let drawn = draw(path, speed, &mut Rng(seed));
    let ways: Vec<f32> = std::iter::once(0.0).chain(drawn.windows(2).map(|w| w[0].pos().distance(w[1].pos()))).scan(0.0, |way, step| { *way += step; Some(*way) }).collect();
    let rest = share * ways[ways.len() - 1];
    let mut time = 0.0;
    let mut out: [Vec<Sample>; 2] = Default::default();
    for (i, sample) in drawn.iter().enumerate() {
        // It gets slower towards the rest, and faster from there.
        let near = (1.0 - (ways[i] - rest).abs() / 12.0).max(0.0);
        time += if i > 0 { (sample.dt_ms - drawn[i - 1].dt_ms) * (1.0 + 3.0 * near) } else { 0.0 };
        let after = usize::from(ways[i] > rest);
        if after == 1 && out[1].is_empty() {
            time += 450.0;
        }
        out[after].push(Sample { dt_ms: time, ..*sample });
    }
    let [before, after] = out;
    (before, after)
}

/// Corners with straight lines between them, as a path.
fn along(corners: &[Vec2]) -> Vec<Vec2> {
    corners.windows(2).flat_map(|w| (0..=40).map(|i| w[0].lerp(w[1], i as f32 / 40.0))).collect()
}

/// The figure a rest makes of the line that has been drawn so far.
fn become_line(pen: &mut Pen) -> bool {
    pen.session.snap_shape(SHAPE_MASK_ALL, hand(), SNAP_CATCHES) != 0
}

#[test]
fn what_is_drawn_after_a_rest_is_there() {
    let (a, b, c, d) = (vec2(100.0, 100.0), vec2(230.0, 103.0), vec2(228.0, 190.0), vec2(98.0, 188.0));
    let drawings = [along(&[a, b, c, d, a]), along(&[a, b, d, a]), along(&[a, c, b, d]), along(&[a, b, c])];
    let (mut figures, mut again) = (0, 0);
    for (k, path) in drawings.iter().enumerate() {
        for (share, speed) in [(0.25, 150.0), (0.25, 400.0), (0.5, 250.0), (0.6, 400.0)] {
            let what = format!("drawing {k}, rest after {share}, {speed} pt/s");
            let (before, after) = rested(path, speed, share, 7 + k as u64);
            let (mut pen, mut free) = (Pen::down("rest", Brush::Fountain, 1.7, 0), Pen::down("rest-free", Brush::Fountain, 1.7, 0));
            free.add(&before, &[]);
            pen.add(&before, &[]);
            if !become_line(&mut pen) {
                continue;
            }
            figures += 1;
            for sample in &after {
                pen.add(std::slice::from_ref(sample), &[]);
                free.add(std::slice::from_ref(sample), &[]);
            }
            // Nobody has to do anything for it, and it is the ink of a pen that has not rested.
            assert_eq!((pen.session.steps(), pen.session.figure_state().len()), (1, 0), "{what}");
            assert_eq!(pen.wet(), free.wet(), "{what}");
            // The next rest is about the whole.
            let whole = free.session.snap_shape(SHAPE_MASK_ALL, hand(), SNAP_CATCHES);
            assert_eq!(pen.session.snap_shape(SHAPE_MASK_ALL, hand(), SNAP_CATCHES), whole, "{what}");
            assert_eq!(pen.session.figure_state(), free.session.figure_state(), "{what}");
            again += usize::from(whole != 0);
        }
    }
    assert!(figures >= 8 && again >= 4, "{figures} rests on the way made a figure, {again} the one at the end");
}

#[test]
fn a_figure_that_is_put_in_its_place_stays_one() {
    let (a, b) = (vec2(100.0, 100.0), vec2(230.0, 103.0));
    let square = [vec2(100.0, 100.0), vec2(190.0, 102.0), vec2(189.0, 191.0), vec2(99.0, 189.0), vec2(101.0, 101.0)];
    let around = |i: i32| vec2(200.0, 200.0) + vec2(50.0, 0.0).rotated(i as f32 * 0.1);
    let mut count = 0;
    for path in [along(&[a, b]), along(&square), (0..=63).map(around).collect()] {
        for speed in [250.0, 400.0] {
            let drawn = draw(&path, speed, &mut Rng(3));
            let end = drawn[drawn.len() - 1];
            for i in 0..8 {
                for far in [4.0, 12.0, 28.0] {
                    let mut pen = Pen::down("place", Brush::Ballpoint, 1.7, 0);
                    pen.add(&drawn, &[]);
                    assert!(become_line(&mut pen));
                    // There, a little back, and there again.
                    let to = end.pos() + vec2(far, 0.0).rotated(i as f32 * std::f32::consts::FRAC_PI_4);
                    let mut way = aimed(end.pos(), to, end.dt_ms + 450.0);
                    for (from, to) in [(to, to.lerp(end.pos(), 0.4)), (to.lerp(end.pos(), 0.4), to)] {
                        way.extend(aimed(from, to, way[way.len() - 1].dt_ms));
                    }
                    pen.add(&way, &[]);
                    assert_eq!(pen.session.steps(), 2, "{speed} pt/s, {far} pt in direction {i}");
                    count += 1;
                }
            }
        }
    }
    assert_eq!(count, 144);
}

#[test]
fn what_the_figure_explains_is_no_new_line() {
    // Twice as long, at the pace of the line.
    let (before, after) = rested(&along(&[vec2(50.0, 100.0), vec2(300.0, 104.0)]), 400.0, 0.5, 5);
    let mut pen = Pen::down("longer", Brush::Ballpoint, 1.7, 0);
    pen.add(&before, &[]);
    assert!(become_line(&mut pen));
    pen.add(&after, &[]);
    let state = pen.session.figure_state();
    assert_eq!((pen.session.steps(), state[0]), (2, ShapeKind::Line as i32 as f32));
    assert!(vec2(state[7], state[8]).distance(vec2(300.0, 104.0)) < 6.0, "{state:?}");
}

#[test]
fn the_way_back_to_the_line_has_no_jump() {
    let (a, b, c) = (vec2(100.0, 100.0), vec2(230.0, 103.0), vec2(228.0, 230.0));
    let (before, after) = rested(&along(&[a, b, c]), 300.0, 0.505, 9);
    let mut pen = Pen::down("back", Brush::Ballpoint, 1.7, 0);
    pen.add(&before, &[]);
    assert!(become_line(&mut pen));
    // The edges of the ink, and how far the one is off the other.
    let edges = |ink: &Contours| -> Vec<(Vec2, Vec2)> {
        let points = |c: &[f32]| -> Vec<Vec2> { c.chunks_exact(2).map(|p| vec2(p[0], p[1])).collect() };
        ink.iter().map(points).flat_map(|c| (0..c.len()).map(|i| (c[i], c[(i + 1) % c.len()])).collect::<Vec<_>>()).collect()
    };
    let to = |p: Vec2, ink: &[(Vec2, Vec2)]| ink.iter().map(|(a, b)| closest_on_segment(p, *a, *b).0.sqrt()).fold(f32::INFINITY, f32::min);
    let off = |a: &[(Vec2, Vec2)], b: &[(Vec2, Vec2)]| a.iter().map(|(p, _)| to(*p, b)).fold(0.0, f32::max);
    let (mut last, mut worst, mut on_the_way) = (Vec::new(), 0.0f32, 0);
    for sample in &after {
        let was_figure = pen.session.steps() == 2;
        pen.add(std::slice::from_ref(sample), &[]);
        let ink = edges(&pen.wet());
        if !last.is_empty() && pen.session.steps() == 1 {
            worst = worst.max(off(&ink, &last).max(off(&last, &ink)));
            on_the_way += usize::from(pen.frozen.is_empty());
            assert!(!was_figure || pen.reset, "what was seen of the figure goes");
        }
        // The ink ends at the pen.
        assert!(pen.session.steps() == 2 || to(sample.pos(), &ink) < 4.0, "{:?}", sample.pos());
        last = ink;
    }
    assert!(on_the_way >= 5, "{on_the_way} pictures");
    assert!(worst < 12.0, "a jump of {worst} pt");
}

#[test]
fn a_guide_that_comes_while_it_is_a_figure_holds_what_is_drawn_on() {
    let (a, b, c) = (vec2(100.0, 100.0), vec2(230.0, 103.0), vec2(228.0, 230.0));
    let (before, after) = rested(&along(&[a, b, c]), 300.0, 0.505, 9);
    let edge = guide(vec2(90.0, 90.0), vec2(240.0, 240.0));
    let (mut pen, mut free) = (Pen::down("on-guide", Brush::Felt, 1.7, 0), Pen::down("on-guide-free", Brush::Felt, 1.7, 0));
    pen.add(&before, &[]);
    free.add(&before, &[]);
    assert!(become_line(&mut pen));
    for pen in [&mut pen, &mut free] {
        pen.guide(Some(edge));
        pen.add(&after, &[]);
    }
    pen.refresh();
    assert_eq!((pen.session.steps(), pen.wet()), (1, free.wet()));
    pen.up("guided on");
}

#[test]
fn a_line_that_became_a_figure_has_not_gone() {
    // More than the page keeps earlier states for ([`Page::save_erased`]).
    let (mut pen, _) = held("held-erased", Brush::Fountain, 0);
    let page = pen.page.clone();
    page.add_stroke(|id| Stroke::new(stroke_data(id, Brush::Ballpoint, 1.0, line_samples(vec2(0.0, 0.0), vec2(9.0, 0.0), 1.0))));
    page.save().expect("save");
    pen.session.end();
    page.log_changes(true).expect("log");
    assert!(!page.save_erased_beyond(0, u64::MAX).expect("nothing to keep"));
}

#[test]
fn steps_are_those_that_come() {
    let mut pen = Pen::down("steps", Brush::Shape, 2.0, 0);
    assert_eq!(pen.session.steps(), 0, "no sample");
    pen.session.set_shape(ShapeKind::Rectangle as i32, hand()).expect("shape");
    assert_eq!((pen.session.steps(), pen.session.figure_state().len()), (0, 0));
    pen.add(&line_samples(vec2(10.0, 10.0), vec2(10.1, 10.0), 1.0), &[]);
    assert_eq!(pen.session.steps(), 0, "a tap with the shape tool");
    pen.add(&line_samples(vec2(10.0, 10.0), vec2(60.0, 40.0), 1.0), &[]);
    assert_eq!(pen.session.steps(), 1);
    // The edge of the set square takes its beginning along.
    pen.guide(Some(guide(vec2(0.0, 20.0), vec2(100.0, 70.0))));
    let state = pen.session.figure_state();
    assert_eq!(state[..4], [ShapeKind::Rectangle as i32 as f32, 1.0, 0.0, 4.0]);
    let first = vec2(state[4], state[5]);
    assert!(first.distance(vec2(4.0, 22.0)) < 0.01, "{first:?}");
    let page = pen.page.clone();
    pen.session.end();
    assert_eq!(page.undo_depth_for_tests(), 1);
}
