//! Tests of the way from a drawn line to its shape: exact at both ends, short and even between.

use super::*;
use crate::geom::{dist_sq_point_segment, vec2, Rect};
use crate::model::{Brush, ShapeKind};
use crate::page::Page;
use crate::render::fill_contours;
use crate::render_tests::{parse_wire, viewport, write_png};
use crate::session::StrokeSession;
use crate::shapes::{line_shape, recognize, spanned_shape, Asked, Found, Hand, Node, Role, SHAPE_MASK_ALL};
use crate::stroke::StrokeBuilder;
use crate::testutil::{curve, draw, hand, open_page, Rng};
use std::f32::consts::TAU;
use std::sync::Arc;

const PENS: [(Brush, f32); 5] =
    [(Brush::Fountain, 1.6), (Brush::Ballpoint, 1.2), (Brush::Felt, 2.2), (Brush::Pencil, 1.6), (Brush::Highlighter, 12.0)];

/// A shape as somebody draws it: the path the pen takes with wobble and rounded corners.
struct Drawing {
    name: &'static str,
    kind: ShapeKind,
    path: Vec<Vec2>,
}

/// Points along the polyline through `corners`.
fn along(corners: &[Vec2]) -> Vec<Vec2> {
    corners
        .windows(2)
        .flat_map(|w| (0..60).map(|i| w[0].lerp(w[1], i as f32 / 60.0)).collect::<Vec<_>>())
        .chain(corners.last().copied())
        .collect()
}

fn by_hand(name: &'static str, kind: ShapeKind, path: Vec<Vec2>, rng: &mut Rng) -> Drawing {
    let size = Rect::from_points(path.iter().copied());
    let wobble = 0.006 * vec2(size.width(), size.height()).length();
    let (a, b) = (rng.range(0.0, TAU), rng.range(0.0, TAU));
    let n = path.len();
    let path = (0..n)
        .map(|i| {
            let round = (path[i.saturating_sub(4)] + path[i] + path[(i + 4).min(n - 1)]) * (1.0 / 3.0);
            let t = i as f32 / n as f32;
            round + vec2((t * 9.0 + a).sin(), (t * 7.0 + b).cos()) * wobble
        })
        .collect();
    Drawing { name, kind, path }
}

fn turned(points: &[Vec2], angle: f32) -> Vec<Vec2> {
    let center = Rect::from_points(points.iter().copied()).center();
    points.iter().map(|p| center + (*p - center).rotated(angle)).collect()
}

/// Every kind of shape, started at a corner and in the middle of a side, drawn in both
/// directions, with a gap between the ends and past the start.
fn drawings(rng: &mut Rng) -> Vec<Drawing> {
    let (tl, tr, br, bl) = (vec2(40.0, 40.0), vec2(220.0, 46.0), vec2(216.0, 150.0), vec2(43.0, 146.0));
    let circle =
        |from: f32, sweep: f32| curve(|t| vec2(130.0, 100.0) + vec2(70.0 * (from + sweep * t).cos(), 66.0 * (from + sweep * t).sin()), 1.0);
    let oval = |from: f32, sweep: f32| {
        turned(&curve(|t| vec2(130.0, 100.0) + vec2(95.0 * (from + sweep * t).cos(), 40.0 * (from + sweep * t).sin()), 1.0), 0.5)
    };
    let hexagon: Vec<Vec2> = (0..=6).map(|i| vec2(130.0, 100.0) + vec2(75.0, 0.0).rotated(0.3 - i as f32 * TAU / 6.0)).collect();
    let (from, tip) = (vec2(30.0, 160.0), vec2(210.0, 60.0));
    let back = (from - tip).normalized();
    let (barb_a, barb_b) = (tip + back.rotated(0.5) * 26.0, tip + back.rotated(-0.5) * 26.0);
    use ShapeKind::*;
    let paths = [
        ("rectangle from a corner", Rectangle, along(&[tl, tr, br, bl, tl])),
        ("rectangle the other way", Rectangle, along(&[tl, bl, br, tr, tl])),
        ("rectangle from a side", Rectangle, along(&[tl.lerp(tr, 0.4), tr, br, bl, tl, tl.lerp(tr, 0.37)])),
        ("rectangle with a gap", Rectangle, along(&[tl + vec2(12.0, 0.0), tr, br, bl, tl + vec2(0.0, 14.0)])),
        ("rectangle past its start", Rectangle, along(&[tl, tr, br, bl, tl, tl.lerp(tr, 0.08)])),
        ("tilted rectangle", Rectangle, turned(&along(&[br, bl, tl, tr, br]), 0.4)),
        ("triangle", Triangle, along(&[vec2(120.0, 30.0), vec2(220.0, 160.0), vec2(40.0, 150.0), vec2(120.0, 30.0)])),
        (
            "triangle from a side",
            Triangle,
            along(&[vec2(130.0, 155.0), vec2(40.0, 150.0), vec2(120.0, 30.0), vec2(220.0, 160.0), vec2(136.0, 156.0)]),
        ),
        ("hexagon", Polygon, along(&hexagon)),
        ("circle", Ellipse, circle(-1.4, TAU)),
        ("circle the other way", Ellipse, circle(0.6, -TAU)),
        ("circle with a gap", Ellipse, circle(-1.2, 0.93 * TAU)),
        ("circle past its start", Ellipse, circle(2.0, 1.12 * TAU)),
        ("tilted oval", Ellipse, oval(1.0, TAU)),
        ("line", Line, along(&[vec2(30.0, 60.0), vec2(230.0, 90.0)])),
        ("arrow", Arrow, along(&[from, tip, barb_a, tip, barb_b])),
        ("arrow, other barb first", Arrow, along(&[from, tip, barb_b, tip, barb_a])),
        ("arrow in one go", Arrow, along(&[from, tip, barb_b, barb_a])),
    ];
    paths.into_iter().map(|(name, kind, path)| by_hand(name, kind, path, rng)).collect()
}

/// A stroke that has just been recognised.
struct Held {
    page: Arc<Page>,
    session: StrokeSession,
    /// The wet ink as it was shown last.
    wet: Contours,
    morph: Morph,
}

fn feed(session: &mut StrokeSession, samples: &[Sample]) -> (bool, Contours, Contours) {
    let floats: Vec<f32> = samples.iter().flat_map(|s| [s.x, s.y, s.pressure, s.tilt, s.dt_ms]).collect();
    parse_wire(&session.add(&floats, samples.len(), &[], 0).expect("add"))
}

/// Draws the path and holds the pen until the shape is found.
fn hold(drawing: &Drawing, brush: Brush, width: f32) -> Held {
    let page = open_page("morph");
    let mut session = StrokeSession::new(page.clone(), brush, 0xFF20_3040, width, 1.0, 0, 1_000).expect("begin");
    let style = StrokeStyle { brush, width, sensitivity: 1.0, flags: 0 };
    let mut builder = StrokeBuilder::new(style);
    let (mut wet, mut tail) = (Contours::new(), Contours::new());
    for batch in draw(&drawing.path, 320.0, &mut Rng(6)).chunks(4) {
        let (_, frozen, volatile) = feed(&mut session, batch);
        wet.extend_from(&frozen, 0);
        tail = volatile;
        batch.iter().for_each(|sample| builder.add(*sample));
    }
    wet.extend_from(&tail, 0);
    assert_eq!(session.snap_shape(SHAPE_MASK_ALL, hand(), 0), drawing.kind as i32, "{}", drawing.name);
    let samples = builder.samples();
    let points: Vec<Vec2> = samples.iter().map(Sample::pos).collect();
    let asked = Asked { mask: SHAPE_MASK_ALL, glass_mm_per_pt: hand().glass_mm_per_pt, always: false, writing: None };
    let morph = Morph::new(&samples, &style, &recognize(&points, &asked).expect("figure").figure).expect("morph");
    Held { page, session, wet, morph }
}

fn shown(wire: &[f32]) -> Contours {
    let (reset, frozen, tail) = parse_wire(wire);
    assert!(reset && frozen.is_empty() && !tail.is_empty());
    tail
}

/// Largest distance of a point of `a` from the polyline `b`.
fn away(a: &[Vec2], b: &[Vec2]) -> f32 {
    a.iter().map(|p| b.windows(2).map(|w| dist_sq_point_segment(*p, w[0], w[1])).fold(f32::INFINITY, f32::min)).fold(0.0, f32::max).sqrt()
}

/// Area (pt²) that is inked in exactly one of the two pictures.
fn difference(a: &Contours, b: &Contours) -> f32 {
    const SCALE: f32 = 3.0;
    let vp = viewport(Rect { l: 0.0, t: 0.0, r: 260.0, b: 200.0 }, SCALE);
    let fill = |contours: &Contours| {
        let mut pixels = vec![0u8; vp.byte_len()];
        fill_contours(contours, 0xFF00_0000, &vp, &mut pixels).expect("fill");
        pixels
    };
    let (a, b) = (fill(a), fill(b));
    let sum: u32 = a.chunks_exact(4).zip(b.chunks_exact(4)).map(|(a, b)| u32::from(a[3].abs_diff(b[3]))).sum();
    sum as f32 / 255.0 / (SCALE * SCALE)
}

/// Number of places in which the centreline crosses itself.
fn crossings(path: &[Vec2]) -> usize {
    let side = |a: Vec2, b: Vec2, p: Vec2| (b - a).cross(p - a);
    let crosses = |a: &[Vec2], b: &[Vec2]| {
        side(a[0], a[1], b[0]) * side(a[0], a[1], b[1]) < 0.0 && side(b[0], b[1], a[0]) * side(b[0], b[1], a[1]) < 0.0
    };
    let segments: Vec<&[Vec2]> = path.windows(2).collect();
    (0..segments.len()).map(|i| (i + 2..segments.len()).filter(|j| crosses(segments[i], segments[*j])).count()).sum()
}

fn at(morph: &Morph, t: f32) -> Vec<Vec2> {
    morph.stations.iter().map(|s| s.from.lerp(s.to, t)).collect()
}

#[test]
fn it_starts_as_the_wet_ink_and_ends_as_the_committed_shape() {
    for drawing in drawings(&mut Rng(11)) {
        for (brush, width) in PENS {
            let what = format!("{}, {brush:?}", drawing.name);
            let mut held = hold(&drawing, brush, width);
            for t in [0.0, -3.0, f32::NEG_INFINITY] {
                assert_eq!(shown(&held.session.morph(t)), held.wet, "{what}: t = {t}");
            }
            // Looking at the way changes nothing: the next delta is still the reset.
            held.session.morph(0.5);
            let (reset, frozen, shape) = feed(&mut held.session, &[]);
            assert!(reset && frozen.is_empty(), "{what}");
            for t in [1.0, 7.0, f32::INFINITY, f32::NAN] {
                assert_eq!(shown(&held.session.morph(t)), shape, "{what}: t = {t}");
            }
            let (id, _) = held.session.end();
            assert_ne!(id, 0, "{what}");
            let view = held.page.view();
            assert_eq!(view.elements[0].as_stroke().expect("stroke").outline().contours, shape, "{what}");
        }
    }
}

/// The way is shown in steps; none of them, the first and the last included, may change
/// the picture much more than the others do.
#[test]
fn no_step_jumps() {
    const STEPS: usize = 16;
    for drawing in drawings(&mut Rng(11)) {
        for (brush, width) in [(Brush::Fountain, 1.8), (Brush::Pencil, 1.6)] {
            let held = hold(&drawing, brush, width);
            let frames: Vec<Contours> = (0..=STEPS).map(|i| shown(&held.session.morph(i as f32 / STEPS as f32))).collect();
            let steps: Vec<f32> = frames.windows(2).map(|w| difference(&w[0], &w[1])).collect();
            let mean = steps.iter().sum::<f32>() / STEPS as f32;
            // An invisible change of a line's edge still sums up along the line.
            let edge = 0.012 * difference(&held.wet, &Contours::new());
            for (i, step) in steps.iter().enumerate() {
                assert!(*step <= 2.0 * mean + edge, "{}, {brush:?}: step {i} of {steps:?}", drawing.name);
            }
        }
    }
}

#[test]
fn the_way_is_as_short_as_the_shape_allows() {
    for drawing in drawings(&mut Rng(11)) {
        let morph = hold(&drawing, Brush::Ballpoint, 1.2).morph;
        let (line, shape) = (at(&morph, 0.0), at(&morph, 1.0));
        // No pairing can do better than the largest distance between the two curves ...
        let least = away(&line, &shape).max(away(&shape, &line));
        let largest = line.iter().zip(&shape).map(|(a, b)| a.distance(*b)).fold(0.0, f32::max);
        // ... except that ends drawn past each other go back half of the way, that a head
        // drawn from barb to barb has to be folded into the tip, and that a barb goes to a barb,
        // however much longer the one drawn is.
        let detour = match drawing.name {
            "circle past its start" => 24.0,
            "arrow in one go" => 12.0,
            name if name.starts_with("arrow") => 3.0,
            _ => 0.0,
        };
        assert!(largest <= 1.2 * least + 1.5 + detour, "{}: {largest} pt for {least} pt", drawing.name);
        // Per frame at 120 Hz with the 170 ms ease-out of the app that is a small step.
        let fastest = largest * (1.0 - (1.0 - 1.0 / 20.4f32).powi(3));
        assert!(fastest < 0.021 * 260.0, "{}: {fastest} pt in one frame", drawing.name);
    }
}

#[test]
fn nothing_crosses_or_turns_over_on_the_way() {
    let area = |path: &[Vec2]| path.iter().zip(path.iter().cycle().skip(1)).map(|(a, b)| a.cross(*b)).sum::<f32>() * 0.5;
    for drawing in drawings(&mut Rng(11)) {
        let morph = hold(&drawing, Brush::Fountain, 1.6).morph;
        // The head of an arrow runs back over itself and is looked at separately.
        if drawing.kind != ShapeKind::Arrow {
            let crossed = usize::from(drawing.name.ends_with("past its start"));
            let counts: Vec<usize> = (0..=20).map(|i| crossings(&at(&morph, i as f32 / 20.0))).collect();
            assert!(counts.iter().all(|n| *n <= crossed), "{}: {counts:?}", drawing.name);
        }
        if !matches!(drawing.kind, ShapeKind::Arrow | ShapeKind::Line) {
            let (from, to) = (area(&at(&morph, 0.0)), area(&at(&morph, 1.0)));
            assert!(from * to > 0.0, "{}: turned over", drawing.name);
            for i in 1..20 {
                let here = area(&at(&morph, i as f32 / 20.0)).abs();
                let (low, high) = (from.abs().min(to.abs()), from.abs().max(to.abs()));
                assert!(here > 0.985 * low && here < 1.015 * high, "{}: {here} between {low} and {high}", drawing.name);
            }
        }
    }
}

#[test]
fn the_barbs_of_an_arrow_stay_on_their_side() {
    for drawing in drawings(&mut Rng(11)).iter().filter(|d| d.kind == ShapeKind::Arrow && d.name != "arrow in one go") {
        let morph = hold(drawing, Brush::Fountain, 1.6).morph;
        let shape = at(&morph, 1.0);
        let (start, tip) = (shape[0], *shape.iter().max_by(|a, b| a.distance(shape[0]).total_cmp(&b.distance(shape[0]))).expect("tip"));
        let side = |p: Vec2| (tip - start).normalized().cross(p - start);
        for station in &morph.stations {
            assert!(side(station.from) * side(station.to) > -10.0, "{}: {station:?} changes sides", drawing.name);
        }
    }
}

/// Figures without a kind of their own in page files: with bends, curves and both.
fn figures() -> Vec<(&'static str, Figure)> {
    let path = |nodes: &[(f32, f32, bool)], closed: bool, arrow: bool| Figure::Path {
        nodes: nodes.iter().map(|&(x, y, smooth)| Node { at: vec2(x, y), smooth }).collect(),
        closed,
        arrow,
    };
    let star = (0..10).map(|i| vec2(130.0, 100.0) + vec2(if i % 2 == 0 { 80.0 } else { 34.0 }, 0.0).rotated(0.2 + i as f32 * TAU / 10.0));
    vec![
        ("stairs", path(&[(30.0, 40.0, false), (90.0, 40.0, false), (90.0, 80.0, false), (150.0, 80.0, false), (150.0, 120.0, false), (220.0, 120.0, false)], false, false)),
        ("bent arrow", path(&[(30.0, 160.0, false), (140.0, 160.0, false), (200.0, 60.0, false)], false, true)),
        ("wave", path(&[(30.0, 90.0, false), (70.0, 50.0, true), (120.0, 130.0, true), (170.0, 50.0, true), (220.0, 100.0, false)], false, false)),
        ("arc", path(&[(40.0, 140.0, false), (120.0, 60.0, true), (220.0, 150.0, false)], false, false)),
        ("curved arrow", path(&[(40.0, 140.0, false), (120.0, 60.0, true), (220.0, 150.0, false)], false, true)),
        ("half circle", path(&[(60.0, 120.0, false), (130.0, 50.0, true), (200.0, 120.0, false)], true, false)),
        ("bean", path(&[(60.0, 60.0, true), (130.0, 80.0, true), (200.0, 55.0, true), (190.0, 130.0, true), (80.0, 135.0, true)], true, false)),
        ("star", Figure::Path { nodes: star.map(Node::corner).collect(), closed: true, arrow: false }),
    ]
}

/// The figures drawn by hand, from both ends or from two places and in both directions.
fn drawn_figures(rng: &mut Rng) -> Vec<(String, Vec<Vec2>, Figure)> {
    let mut all = Vec::new();
    for (name, figure) in figures() {
        let is_arrow = matches!(figure, Figure::Path { arrow: true, .. });
        let line = along(&if is_arrow { figure.polyline() } else { figure.line().0 });
        let mut starts = vec![line.clone()];
        if figure.is_closed() {
            let mut later = line[..line.len() - 1].to_vec();
            later.rotate_left(line.len() / 3);
            later.push(later[0]);
            starts.push(later);
        }
        for mut path in starts {
            for way in ["", " the other way"] {
                // Nobody begins an arrow with its head.
                if way.is_empty() || !is_arrow {
                    all.push((format!("{name}{way}"), by_hand(name, ShapeKind::Line, path.clone(), rng).path, figure.clone()));
                }
                path.reverse();
            }
        }
    }
    all
}

#[test]
fn bends_and_curves_glide_to_where_they_belong() {
    for (name, path, figure) in drawn_figures(&mut Rng(21)) {
        let page = open_page("morph-figures");
        let mut session = StrokeSession::new(page.clone(), Brush::Ballpoint, 0xFF20_3040, 1.4, 1.0, 0, 1_000).expect("begin");
        let (_, mut wet, tail) = feed(&mut session, &draw(&path, 320.0, &mut Rng(6)));
        wet.extend_from(&tail, 0);
        let samples: Vec<Sample> = {
            let mut builder = StrokeBuilder::new(StrokeStyle { brush: Brush::Ballpoint, width: 1.4, sensitivity: 1.0, flags: 0 });
            draw(&path, 320.0, &mut Rng(6)).into_iter().for_each(|sample| builder.add(sample));
            builder.samples()
        };
        let found = Found { figure: figure.clone(), rough: 0.5 };
        assert_eq!(session.become_figure(found, *path.last().expect("pen"), Hand::new(0.35, None, 0)), figure.code(), "{name}");

        // Both ends are what is seen before and after.
        assert_eq!(shown(&session.morph(0.0)), wet, "{name}");
        let (_, _, ink) = feed(&mut session, &[]);
        assert_eq!(shown(&session.morph(1.0)), ink, "{name}");

        // Every bend arrives at its node, and nothing goes a longer way than it has to.
        let morph = Morph::new(&samples, &StrokeStyle { brush: Brush::Ballpoint, width: 1.4, sensitivity: 1.0, flags: 0 }, &figure).expect("morph");
        let (line, end) = (at(&morph, 0.0), at(&morph, 1.0));
        assert!(away(&end, &figure.polyline()) < 0.05, "{name}: {} pt beside the figure", away(&end, &figure.polyline()));
        for handle in figure.handles().iter().filter(|handle| handle.role == Role::Corner) {
            let off = end.iter().map(|p| p.distance(handle.at)).fold(f32::INFINITY, f32::min);
            assert!(off < 0.05, "{name}: nothing arrives at {:?}", handle.at);
        }
        let least = away(&line, &end).max(away(&end, &line));
        let largest = line.iter().zip(&end).map(|(a, b)| a.distance(*b)).fold(0.0, f32::max);
        assert!(largest <= 1.3 * least + 2.0, "{name}: {largest} pt for {least} pt");
        // Nothing crosses over. A head runs back over itself.
        if !matches!(figure, Figure::Path { arrow: true, .. }) {
            let counts: Vec<usize> = (0..=20).map(|i| crossings(&at(&morph, i as f32 / 20.0))).collect();
            assert!(counts.iter().all(|n| *n <= counts[0]), "{name}: {counts:?}");
        }
    }
}

#[test]
fn it_leads_to_the_shape_as_the_pen_has_changed_it() {
    for drawing in drawings(&mut Rng(11)) {
        let mut held = hold(&drawing, Brush::Fountain, 1.6);
        let pen = *drawing.path.last().expect("pen");
        for step in 1..=10 {
            let p = pen + vec2(3.0, 2.0) * step as f32;
            let (_, _, shape) = feed(&mut held.session, &[Sample::quantized(p.x, p.y, 0.4, 0.2, 2_000.0).expect("finite")]);
            assert_eq!(shown(&held.session.morph(1.0)), shape, "{}", drawing.name);
            // what is told of its line lies in the middle of what is seen of it
            let line = Rect::from_points(held.session.shape_line().chunks(2).map(|p| vec2(p[0], p[1])));
            let seen = Rect::from_points(shape.iter().flat_map(|contour| contour.chunks(2)).map(|p| vec2(p[0], p[1])));
            assert!(line.center().distance(seen.center()) < 0.5, "{}: {line:?} in {seen:?}", drawing.name);
            let half = shown(&held.session.morph(0.5));
            assert!(half.iter().flatten().all(|v| v.is_finite()));
        }
    }
}

#[test]
fn strokes_that_were_not_recognised_have_no_way_to_a_shape() {
    let page = open_page("morph-none");
    let mut session = StrokeSession::new(page, Brush::Fountain, 0xFF00_0000, 2.0, 1.0, 0, 0).expect("begin");
    assert!(session.morph(0.5).is_empty(), "no sample yet");
    // Rubbed to and fro over the same place: more turns than any figure has.
    let rubbed = curve(|t| vec2(70.0 + 45.0 * (110.0 * t).sin(), 60.0 + 20.0 * (71.0 * t).sin()), 1.0);
    feed(&mut session, &draw(&rubbed, 200.0, &mut Rng(1)));
    assert_eq!(session.snap_shape(SHAPE_MASK_ALL, hand(), 0), 0);
    assert!(session.morph(0.0).is_empty() && session.morph(1.0).is_empty(), "freehand");
    assert!(session.shape_line().is_empty(), "freehand");
    session.set_shape(ShapeKind::Rectangle as i32, hand()).expect("shape");
    assert!(session.morph(0.5).is_empty(), "spanned by the shape tool");
}

#[test]
fn odd_lines_and_shapes_do_not_panic() {
    let sample = |x: f32, y: f32| Sample::quantized(x, y, 0.5, 0.0, 0.0).expect("finite");
    let lines: [Vec<Sample>; 5] = [
        vec![],
        vec![sample(3.0, 4.0)],
        vec![sample(3.0, 4.0); 6],
        vec![sample(0.0, 0.0), sample(1e9, -1e9), sample(5.0, 1e9)],
        (0..5_000).map(|i| sample((i % 100) as f32, (i / 100) as f32)).collect(),
    ];
    let far = 4.0e6;
    let shapes = [
        line_shape(ShapeKind::Line, vec2(0.0, 0.0), vec2(0.0, 0.0)),
        line_shape(ShapeKind::Arrow, vec2(1.0, 1.0), vec2(30.0, 1.0)),
        spanned_shape(ShapeKind::Rectangle, vec2(0.0, 0.0), vec2(0.0, 0.0)),
        spanned_shape(ShapeKind::Ellipse, vec2(-far, -far), vec2(far, far)),
        spanned_shape(ShapeKind::Triangle, vec2(0.0, 0.0), vec2(1e-3, 50.0)),
    ];
    let path = |nodes: &[Vec2], closed, arrow| Figure::Path { nodes: nodes.iter().copied().map(Node::smooth).collect(), closed, arrow };
    let mut figures: Vec<Figure> = shapes.iter().filter_map(Figure::from_shape).collect();
    assert_eq!(figures.len(), shapes.len());
    let places = [vec2(1.0, 1.0), vec2(9.0, 1.0), vec2(9.0, 1.0), vec2(30.0, -80.0), vec2(1.0, 1.0)];
    figures.extend((0..=places.len()).flat_map(|n| [(false, false), (true, false), (false, true)].map(|(closed, arrow)| path(&places[..n], closed, arrow))));
    for samples in &lines {
        for figure in &figures {
            let is_nothing = samples.is_empty() || figure.line().0.is_empty();
            for (brush, width) in PENS {
                let morph = Morph::new(samples, &StrokeStyle { brush, width, sensitivity: 1.0, flags: 0 }, figure);
                assert_eq!(morph.is_none(), is_nothing, "{figure:?}");
                for t in [0.0, 0.3, 0.999] {
                    let contours = morph.as_ref().map_or_else(Contours::new, |m| m.contours(t));
                    assert!(contours.iter().flatten().all(|v| v.is_finite()));
                }
            }
        }
    }
}

#[test]
#[ignore = "benchmark: cargo test -p bn-core --release -- --ignored --nocapture bench"]
fn bench_morph() {
    for drawing in drawings(&mut Rng(11)).iter().filter(|d| ["rectangle from a corner", "circle"].contains(&d.name)) {
        let held = hold(drawing, Brush::Fountain, 1.8);
        let ms = crate::render_tests::time_ms(500, || {
            std::hint::black_box(held.session.morph(0.4));
        });
        println!("strokeMorph of a {}: {:.1} us, {} points", drawing.name, ms * 1e3, held.morph.stations.len());
    }
}

/// Writes a picture with a row for each of the strokes, from the line to the shape in five steps.
fn write_sheet(name: &str, strokes: &[StrokeSession]) {
    const STEPS: usize = 6;
    let (cell_w, cell_h) = (260.0, 190.0);
    let mut sheet = Contours::new();
    for (row, session) in strokes.iter().enumerate() {
        for step in 0..STEPS {
            let shift = vec2(cell_w * step as f32, cell_h * row as f32);
            for contour in shown(&session.morph(step as f32 / (STEPS - 1) as f32)).iter() {
                contour.chunks_exact(2).for_each(|p| sheet.push(vec2(p[0], p[1]) + shift));
                sheet.close();
            }
        }
    }
    let vp = viewport(Rect { l: 0.0, t: 0.0, r: cell_w * STEPS as f32, b: cell_h * strokes.len() as f32 }, 1.0);
    let mut pixels = vec![0u8; vp.byte_len()];
    fill_contours(&sheet, 0xFF10_2040, &vp, &mut pixels).expect("fill");
    let rgb: Vec<u8> =
        pixels.chunks_exact(4).flat_map(|px| [0, 1, 2].map(|i| (u16::from(px[i]) + 255 - u16::from(px[3])).min(255) as u8)).collect();
    write_png(name, &vp, &rgb);
}

/// `test-out/morph.png`: every drawing. `test-out/morph-figures.png`: bends and curves, drawn badly, so that there is
/// something to see.
#[test]
fn morph_sheets() {
    let rows: Vec<StrokeSession> = drawings(&mut Rng(11)).iter().map(|drawing| hold(drawing, Brush::Fountain, 3.0).session).collect();
    write_sheet("morph.png", &rows);
    let rows: Vec<StrokeSession> = drawn_figures(&mut Rng(3))
        .into_iter()
        .map(|(_, mut path, figure)| {
            path.iter_mut().for_each(|p| *p = *p + vec2(6.0 * (p.y * 0.05).sin(), 6.0 * (p.x * 0.04).cos()));
            let mut session = StrokeSession::new(open_page("morph-sheet"), Brush::Fountain, 0xFF20_3040, 3.0, 1.0, 0, 1_000).expect("begin");
            feed(&mut session, &draw(&path, 320.0, &mut Rng(6)));
            session.become_figure(Found { figure, rough: 0.5 }, path[path.len() - 1], Hand::new(0.35, None, 0));
            session
        })
        .collect();
    write_sheet("morph-figures.png", &rows);
}
