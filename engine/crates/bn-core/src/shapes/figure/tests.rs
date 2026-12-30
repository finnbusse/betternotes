//! Tests of figures: what a stroke says about itself, and that every version can live with it.

use super::*;
use crate::erase::{EraseMode, EraseSession};
use crate::geom::{dist_sq_point_segment, Rect};
use crate::model::{kind, Brush, Stroke, STROKE_EXACT_COLOR};
use crate::render_tests::write_png;
use crate::shapes::{line_shape, spanned_shape};
use crate::storage;
use crate::testutil::{open_page, stroke_data, wavy_stroke, Rng};
use std::f32::consts::TAU;

/// A path; every third number says whether the node is smooth.
fn path(nodes: &[(f32, f32, bool)], closed: bool, arrow: bool) -> Figure {
    Figure::Path { nodes: nodes.iter().map(|&(x, y, smooth)| Node { at: vec2(x, y), smooth }).collect(), closed, arrow }
}

const C: bool = false;
const S: bool = true;

/// Figures of all kinds with their code and the kind of shape they are stored as.
fn figures() -> Vec<(&'static str, Figure, i32, Option<ShapeKind>)> {
    use ShapeKind::*;
    vec![
        ("line", path(&[(10.0, 10.0, C), (90.0, 40.0, C)], false, false), 1, Some(Line)),
        ("arrow", path(&[(10.0, 10.0, C), (90.0, 40.0, C)], false, true), 2, Some(Arrow)),
        ("bent line", path(&[(10.0, 10.0, C), (90.0, 40.0, C), (30.0, 70.0, C), (35.5, 71.0, C)], false, false), 7, Some(Line)),
        ("bent arrow", path(&[(10.0, 10.0, C), (90.0, 40.0, C), (30.0, 70.0, C)], false, true), 2, Some(Arrow)),
        ("a line back to its start", path(&[(10.0, 10.0, C), (90.0, 40.0, C), (30.0, 70.0, C), (10.0, 10.0, C)], false, false), 7, Some(Line)),
        ("triangle", path(&[(10.0, 10.0, C), (90.0, 40.0, C), (30.0, 70.0, C)], true, false), 5, Some(Triangle)),
        ("rectangle", path(&[(10.0, 20.0, C), (40.0, 60.0, C), (0.0, 90.0, C), (-30.0, 50.0, C)], true, false), 3, Some(Rectangle)),
        ("trapezoid", path(&[(10.0, 10.0, C), (90.0, 10.0, C), (70.0, 50.0, C), (30.0, 50.0, C)], true, false), 6, Some(Polygon)),
        ("a corner inwards", path(&[(10.0, 10.0, C), (50.0, 30.0, C), (90.0, 10.0, C), (50.0, 80.0, C)], true, false), 6, Some(Polygon)),
        ("ellipse", Figure::Ellipse { center: vec2(50.0, 40.0), u: vec2(30.0, 10.0), v: vec2(-5.0, 15.0) }, 4, Some(Ellipse)),
        ("arc", path(&[(10.0, 10.0, C), (50.0, 30.0, S), (90.0, 10.0, C)], false, false), 8, None),
        ("arc with a head", path(&[(10.0, 10.0, C), (50.0, 30.0, S), (90.0, 10.0, C)], false, true), 8, None),
        ("line and arc", path(&[(10.0, 10.0, C), (50.0, 10.0, C), (70.0, 30.0, S), (50.0, 50.0, C), (10.0, 50.0, C)], false, false), 8, None),
        ("half disc", path(&[(20.0, 50.0, C), (50.0, 20.0, S), (80.0, 50.0, C)], true, false), 8, None),
        ("wave", path(&[(10.0, 50.0, C), (30.0, 30.0, S), (50.0, 60.0, S), (70.0, 30.0, S), (99.0, 50.0, C)], false, false), 8, None),
        ("wave with a head", path(&[(10.0, 50.0, C), (30.0, 30.0, S), (50.0, 60.0, S), (99.0, 50.0, C)], false, true), 8, None),
        ("cloud", path(&[(20.0, 50.0, S), (40.0, 20.0, S), (80.0, 30.0, S), (90.0, 60.0, S), (50.0, 75.0, S)], true, false), 8, None),
        ("drop", path(&[(50.0, 10.0, C), (70.0, 50.0, S), (50.0, 70.0, S), (30.0, 50.0, S)], true, false), 8, None),
        ("drop from another node", path(&[(70.0, 50.0, S), (50.0, 70.0, S), (30.0, 50.0, S), (50.0, 10.0, C)], true, false), 8, None),
        ("one smooth node in a ring", path(&[(50.0, 10.0, C), (50.0, 70.0, S)], true, false), 8, None),
        ("two smooth nodes in a ring", path(&[(50.0, 10.0, S), (50.0, 70.0, S)], true, false), 8, None),
        ("a smooth node on the line", path(&[(10.0, 10.0, C), (50.0, 10.0, S), (90.0, 10.0, C)], false, false), 8, None),
        ("a smooth node past the end", path(&[(10.0, 10.0, C), (99.0, 10.0, S), (90.0, 10.0, C)], false, false), 8, None),
    ]
}

fn like(brush: Brush) -> StrokeData {
    StrokeData { flags: STROKE_EXACT_COLOR, ..stroke_data(7, brush, 1.7, Vec::new()) }
}

fn places(figure: &Figure) -> Vec<Vec2> {
    match figure {
        Figure::Path { nodes, .. } => nodes.iter().map(|node| node.at).collect(),
        Figure::Ellipse { center, u, v } => vec![*center, *center + *u, *center + *v],
    }
}

/// Fails unless both are the same figure as far as the storage lattice can tell.
fn assert_same(a: &Figure, b: &Figure, what: &str) {
    let off = places(a).iter().zip(places(b)).map(|(p, q)| p.distance(q)).fold(0.0, f32::max);
    assert!(off < 0.004 && a.code() == b.code() && places(a).len() == places(b).len(), "{what}: {a:?} and {b:?}");
    let roles = |figure: &Figure| figure.handles().iter().map(|handle| handle.role).collect::<Vec<_>>();
    assert!(roles(a) == roles(b) && a.is_closed() == b.is_closed(), "{what}: {a:?} and {b:?}");
}

/// Largest distance of a point of `a` from the polyline `b`.
fn away(a: &[Vec2], b: &[Vec2]) -> f32 {
    a.iter().map(|p| b.windows(2).map(|w| dist_sq_point_segment(*p, w[0], w[1])).fold(f32::INFINITY, f32::min)).fold(0.0, f32::max).sqrt()
}

fn line_of(stroke: &StrokeData) -> Vec<Vec2> {
    stroke.samples.iter().map(Sample::pos).collect()
}

#[test]
fn every_figure_comes_back_from_the_page_file() {
    for (name, figure, code, kind) in figures() {
        for brush in [Brush::Shape, Brush::Pencil, Brush::Highlighter] {
            let stroke = figure.store(&like(brush));
            assert_eq!(figure.code(), code, "{name}");
            assert_eq!(stroke.shape.as_ref().map(|shape| shape.kind), kind, "{name}");
            let curve = if kind.is_none() { STROKE_POLYLINE | STROKE_CURVE } else { 0 };
            assert_eq!(stroke.flags, STROKE_EXACT_COLOR | curve, "{name}");
            assert!(stroke.samples.iter().all(|s| s.dt_ms == 0.0 && s.pressure == Sample::at(s.pos()).expect("finite").pressure), "{name}");
            assert_eq!((stroke.id, stroke.brush, stroke.argb, stroke.width), (7, brush, like(brush).argb, 1.7));
            assert!(stroke.is_polyline());

            let mut elements = crate::model::ElementList::new();
            elements.push_back(std::sync::Arc::new(crate::model::Element::Stroke(Stroke::new(stroke.clone()))));
            let page = storage::decode(&storage::encode(&elements, 8)).expect("decode");
            let back = page.elements[0].as_stroke().expect("stroke");
            assert_eq!(*back.data(), stroke, "{name}");
            assert_same(&Figure::of(back).expect(name), &figure, name);

            // Its line is what is drawn of it.
            let line = figure.polyline();
            assert!(away(&line, &line_of(&stroke)) < 0.004 && away(&line_of(&stroke), &line) < 0.004, "{name}");
            assert_eq!(line.first() == line.last(), figure.is_closed() || name == "a line back to its start", "{name}");
        }
    }
}

#[test]
fn a_figure_that_did_not_change_is_stored_as_it_was() {
    let skewed = Affine { a: 1.3, b: 0.2, c: -0.4, d: 0.7, tx: 3.0, ty: 9.0 };
    for (name, figure, ..) in figures() {
        let mut stroke = figure.store(&like(Brush::Shape));
        for _ in 0..2 {
            assert_eq!(Figure::of(&stroke).expect(name).store(&stroke), stroke, "{name}");
            // Also moved it is the same, down to the points of its line and the barbs of its head.
            let there = Figure::of(&stroke).expect(name).transformed(&Affine::translation(12.25, -7.5)).store(&stroke);
            assert_eq!(there.samples.len(), stroke.samples.len(), "{name}");
            for (a, b) in line_of(&stroke).iter().zip(line_of(&there)) {
                assert!((*a + vec2(12.25, -7.5)).distance(b) < 0.004, "{name}");
            }
            // And after it was stretched, as the selection does that.
            let element = crate::model::Element::Stroke(Stroke::new(stroke));
            stroke = crate::select::transformed(&element, &skewed, 7, None).as_stroke().expect("stroke").data().clone();
        }
    }
}

#[test]
fn moving_turning_and_scaling_keep_the_figure() {
    let mut rng = Rng(5);
    for (name, figure, ..) in figures() {
        let element = crate::model::Element::Stroke(Stroke::new(figure.store(&like(Brush::Shape))));
        for _ in 0..8 {
            let map = Affine::scale_rotate_about(vec2(50.0, 40.0), rng.range(0.6, 3.0), rng.range(-3.0, 3.0)).then(&Affine::translation(rng.range(-50.0, 50.0), 20.0));
            let there = crate::select::transformed(&element, &map, 7, None);
            let there = there.as_stroke().expect("stroke");
            let read = Figure::of(there).expect(name);
            // Scaled up, the rounding of the first place is scaled as well.
            let (a, b) = (places(&read), places(&figure.transformed(&map)));
            assert!(a.iter().zip(&b).all(|(a, b)| a.distance(*b) < 0.012), "{name}: {a:?} {b:?}");
            assert_eq!(read.code(), figure.code(), "{name}");
            // The head of an arrow grows with it.
            let mut line = line_of(there);
            line.truncate(line.len() - if matches!(figure, Figure::Path { arrow: true, .. }) { 3 } else { 0 });
            assert!(away(&line, &read.line().0) < 0.03, "{name}: {}", away(&line, &read.line().0));
        }
    }
}

#[test]
fn ink_of_a_hand_pieces_and_graphs_are_no_figures() {
    assert_eq!(Figure::of(&wavy_stroke(1, Brush::Fountain, 10.0, 10.0, 2.0)), None);
    let graph = "origin 170 420\nticks 20 20\nunits 1 1\narea 110 360 230 480\naxes ff1f1f1f 0.9\ngraph ff2563eb 1.4 solid x^2 - 1";
    let page = open_page("figure-graph");
    page.add_plot(graph, 5).expect("plot");
    let view = page.view();
    let drawn: Vec<&Stroke> = view.elements.iter().filter_map(|e| e.as_stroke()).filter(|s| s.shape.is_none()).collect();
    assert!(!drawn.is_empty() && drawn.iter().all(|stroke| Figure::of(stroke).is_none()), "its curve and its numbers");

    for (name, figure, .., kind) in figures().into_iter().filter(|(.., kind)| kind.is_none()) {
        assert_eq!(kind, None);
        let whole = figure.store(&like(Brush::Shape));
        // An older version cuts it and leaves the bit in the pieces.
        for (flag, part) in [(STROKE_CUT_END, 0..whole.samples.len() - 3), (STROKE_CUT_START, 2..whole.samples.len())] {
            let piece = StrokeData { flags: whole.flags | flag, samples: whole.samples[part.clone()].to_vec(), ..whole.clone() };
            assert_eq!(Figure::of(&piece), None, "{name}");
            // Even if it had not said so.
            let silent = StrokeData { flags: whole.flags, ..piece };
            assert!(Figure::of(&silent).is_none() || part.start == 0, "{name}: {part:?}");
        }
        // Marks that are none.
        for tilt in [0.3, 1.5] {
            let samples = whole.samples.iter().map(|s| Sample::quantized(s.x, s.y, 0.5, tilt, 0.0).expect("finite")).collect();
            assert_eq!(Figure::of(&StrokeData { samples, ..whole.clone() }), None, "{name}");
        }
        assert_eq!(Figure::of(&StrokeData { samples: Vec::new(), ..whole.clone() }), None);
        assert_eq!(Figure::of(&StrokeData { flags: whole.flags & !STROKE_CURVE, ..whole.clone() }), None);
    }
}

#[test]
fn the_eraser_leaves_ink_and_no_figure() {
    for (name, figure, ..) in figures() {
        let page = open_page("figure-cut");
        page.add_stroke(|id| Stroke::new(StrokeData { id, ..figure.store(&like(Brush::Shape)) }));
        let line = figure.polyline();
        let at = line[line.len() / 3].lerp(line[line.len() / 3 + 1], 0.5);
        let mut eraser = EraseSession::new(page.clone(), EraseMode::Pixel, 1.5, kind::ALL).expect("session");
        assert!(!eraser.move_to(&[at.x, at.y], 1).expect("erase").is_empty(), "{name}");
        let view = page.view();
        let pieces: Vec<&Stroke> = view.elements.iter().filter_map(|e| e.as_stroke()).collect();
        assert!(!pieces.is_empty(), "{name}");
        for piece in pieces {
            assert!(piece.flags & STROKE_CURVE == 0 && piece.flags & STROKE_POLYLINE != 0 && piece.shape.is_none(), "{name}");
            assert_eq!(Figure::of(piece), None, "{name}");
        }
    }
}

#[test]
fn one_smooth_node_makes_an_arc_of_a_circle() {
    let mut rng = Rng(9);
    for _ in 0..200 {
        let (center, radius) = (vec2(rng.range(0.0, 500.0), rng.range(0.0, 700.0)), rng.range(3.0, 250.0));
        let (from, sweep) = (rng.range(0.0, TAU), rng.range(0.3, 6.0) * if rng.unit() < 0.5 { 1.0 } else { -1.0 });
        let on = |t: f32| center + vec2(radius, 0.0).rotated(from + sweep * t);
        let middle = rng.range(0.15, 0.85);
        let figure = Figure::Path { nodes: vec![Node::corner(on(0.0)), Node::smooth(on(middle)), Node::corner(on(1.0))], closed: false, arrow: false };
        let line = figure.polyline();
        assert!(line.iter().all(|p| (p.distance(center) - radius).abs() < 0.002 * radius.max(1.0)), "{figure:?}");
        // The way through the smooth node, not the other one, and close enough to look round.
        let far = (0..=50).map(|i| away(&[on(i as f32 / 50.0)], &line)).fold(0.0, f32::max);
        assert!(far < 0.012 + 0.0005 * radius, "{far} pt off for a radius of {radius}");
        let turned: f64 = figure.pieces().iter().map(|piece| if let Piece::Arc { sweep, .. } = piece { *sweep } else { 0.0 }).sum();
        assert!((turned as f32 - sweep).abs() < 0.02, "{turned} for {sweep}");
    }
}

/// Paths with smooth nodes anywhere on a page.
fn wild(rng: &mut Rng) -> (Vec<Node>, bool) {
    let n = 4 + (rng.unit() * 7.0) as usize;
    let nodes = (0..n).map(|_| Node { at: vec2(rng.range(0.0, 400.0), rng.range(0.0, 400.0)), smooth: rng.unit() < 0.8 }).collect();
    (nodes, rng.unit() < 0.5)
}

#[test]
fn curves_go_through_their_nodes_and_never_turn_back() {
    let mut rng = Rng(21);
    let mut curved = 0;
    for _ in 0..400 {
        let (nodes, closed) = wild(&mut rng);
        let figure = Figure::Path { nodes: nodes.clone(), closed, arrow: false };
        let (line, places) = figure.line();
        assert!(line.len() <= 720 && places.len() == nodes.len(), "{} points", line.len());
        assert!(nodes.iter().zip(&places).all(|(node, i)| line[*i] == node.at));
        for piece in figure.pieces().iter().filter(|piece| matches!(piece, Piece::Cubic(_))) {
            curved += 1;
            let (from, to) = piece.ends();
            let (along, length) = ((to - from).normalized(), from.distance(to));
            let mut last = 0.0;
            for i in 1..=60 {
                let p = piece.at(i as f32 / 60.0) - from;
                assert!(p.dot(along) >= last - 1e-3, "{piece:?} goes back");
                assert!(p.cross(along).abs() <= 0.5 * length + 1e-3, "{piece:?} swings out");
                last = p.dot(along);
            }
        }
        // No corner at a smooth node.
        let pieces = figure.pieces();
        for i in 0..pieces.len() {
            let next = (i + 1) % nodes.len();
            if let (Piece::Cubic([.., a, b]), Some(Piece::Cubic([c, d, ..])), true) = (pieces[i], pieces.get(next), nodes[next].smooth) {
                let (before, after) = ((b - a).normalized(), (*d - *c).normalized());
                assert!((closed || next != 0) && before.dot(after) > 0.9999, "{before:?} {after:?}");
            }
        }
    }
    assert!(curved > 1000);
}

#[test]
fn moving_a_node_changes_the_line_next_to_it_alone() {
    let mut rng = Rng(33);
    let mut changed = 0;
    for _ in 0..100 {
        let nodes: Vec<Node> = (0..12).map(|_| Node::smooth(vec2(rng.range(0.0, 400.0), rng.range(0.0, 400.0)))).collect();
        let pulled = 5;
        let mut other = nodes.clone();
        other[pulled].at += vec2(rng.range(-60.0, 60.0), 13.0);
        let [a, b] = [nodes, other].map(|nodes| Figure::Path { nodes, closed: true, arrow: false }.pieces());
        for (i, (a, b)) in a.iter().zip(&b).enumerate() {
            assert!(a == b || (pulled - 2..=pulled + 1).contains(&i), "piece {i}");
            changed += usize::from(a != b);
        }
    }
    // Where the line turns back sharply, the direction at a node depends on one side alone.
    assert!(changed > 350, "{changed}");
}

#[test]
fn nodes_on_a_circle_give_the_circle() {
    for n in 4..=12 {
        for closed in [true, false] {
            let nodes = (0..n).map(|i| Node::smooth(vec2(200.0, 300.0) + vec2(150.0, 0.0).rotated(0.4 + i as f32 * TAU / n as f32))).collect();
            let line = Figure::Path { nodes, closed, arrow: false }.polyline();
            let off = line.iter().map(|p| (p.distance(vec2(200.0, 300.0)) - 150.0).abs()).fold(0.0, f32::max);
            assert!(off < 0.0003 * 150.0, "{n} nodes: {off} pt off");
        }
    }
}

#[test]
fn a_curve_that_was_stretched_keeps_what_is_not_touched() {
    let wave = path(&[(10.0, 50.0, C), (30.0, 30.0, S), (50.0, 60.0, S), (70.0, 30.0, S), (90.0, 60.0, S), (110.0, 30.0, S), (130.0, 60.0, S), (150.0, 50.0, C)], false, false);
    let element = crate::model::Element::Stroke(Stroke::new(wave.store(&like(Brush::Shape))));
    let wide = Affine { a: 3.0, b: 0.0, c: 0.0, d: 1.0, tx: 0.0, ty: 0.0 };
    let stretched = crate::select::transformed(&element, &wide, 7, None).as_stroke().expect("stroke").data().clone();
    let Some(Figure::Path { mut nodes, closed, arrow }) = Figure::of(&stretched) else { panic!("no path") };
    let untouched = Figure::Path { nodes: nodes.clone(), closed, arrow };
    assert!(away(&line_of(&stretched), &untouched.polyline()) > 0.2, "it is another line than the one through its nodes");
    nodes[1].at += vec2(0.0, -8.0);
    let changed = Figure::Path { nodes, closed, arrow }.store(&stretched);
    let after = |stroke: &StrokeData| {
        let marks = Marks::of(stroke).expect("marks");
        stroke.samples[marks.nodes[3].0..].to_vec()
    };
    assert_eq!(after(&changed), after(&stretched));
    assert_eq!(Figure::of(&changed).expect("figure").handles()[1].at, untouched.handles()[1].at + vec2(0.0, -8.0));
}

#[test]
fn the_head_of_an_arrow_keeps_its_size() {
    let arrow = line_shape(ShapeKind::Arrow, vec2(0.0, 0.0), vec2(100.0, 0.0));
    let stroke = StrokeData { samples: shape_samples(&arrow), shape: Some(arrow), ..like(Brush::Shape) };
    // Drawn by 1.0, seen as a figure: the same points.
    let figure = Figure::of(&stroke).expect("arrow");
    assert_eq!(figure.store(&like(Brush::Shape)), stroke);
    let element = crate::model::Element::Stroke(Stroke::new(stroke));
    let large = crate::select::transformed(&element, &Affine::scale_rotate_about(Vec2::ZERO, 3.0, 0.0), 7, None);
    let large = large.as_stroke().expect("stroke").data();
    let barb = |stroke: &StrokeData| {
        let points = &stroke.shape.as_ref().expect("shape").points;
        points[1].distance(points[2])
    };
    assert!((barb(large) - 54.0).abs() < 1e-3);
    let shorter = path(&[(0.0, 0.0, C), (0.0, 280.0, C)], false, true).store(large);
    assert!((barb(&shorter) - 54.0).abs() < 1e-3, "{}", barb(&shorter));
    // On an arc it stays as well.
    let bent = path(&[(0.0, 0.0, C), (60.0, 90.0, S), (0.0, 280.0, C)], false, true).store(large);
    let again = path(&[(0.0, 0.0, C), (70.0, 90.0, S), (0.0, 280.0, C)], false, true).store(&bent);
    for stroke in [bent, again] {
        let line = line_of(&stroke);
        let [a, tip, b] = [line[line.len() - 3], line[line.len() - 2], line[line.len() - 1]];
        assert!((a.distance(tip) - 54.0).abs() < 0.6 && (b.distance(tip) - 54.0).abs() < 0.6, "{}", a.distance(tip));
    }
}

#[test]
fn handles_are_at_nodes_and_axes() {
    let handles = path(&[(0.0, 0.0, S), (30.0, 10.0, S), (60.0, 0.0, C)], false, false).handles();
    assert_eq!(handles.iter().map(|handle| handle.role).collect::<Vec<_>>(), [Role::Corner, Role::Smooth, Role::Corner]);
    // The half axes that are stored need not be the longest and the shortest one.
    let round = spanned_shape(ShapeKind::Ellipse, vec2(0.0, 0.0), vec2(80.0, 80.0));
    let squeezed = Figure::from_shape(&round).expect("circle").transformed(&Affine { a: 1.0, b: 0.0, c: 0.6, d: 1.0, tx: 0.0, ty: 0.0 });
    let handles = squeezed.handles();
    let arms: Vec<Vec2> = handles.iter().map(|handle| handle.at - squeezed.center()).collect();
    assert!(arms.len() == 4 && arms[0].dot(arms[1]).abs() < 0.01 && (arms[0] + arms[2]).length() < 1e-3, "{arms:?}");
    let reach = squeezed.polyline().iter().map(|p| p.distance(squeezed.center())).fold(0.0, f32::max);
    assert!((arms[0].length() - reach).abs() < 0.01 && handles.iter().all(|handle| away(&[handle.at], &squeezed.polyline()) < 0.02));
}

#[test]
fn odd_figures_do_not_panic() {
    let mut rng = Rng(77);
    let far = 4.0e6;
    for _ in 0..500 {
        let n = (rng.unit() * 6.0) as usize;
        let pick = [vec2(0.0, 0.0), vec2(0.0, 0.0), vec2(1e-4, 0.0), vec2(10.0, 0.0), vec2(20.0, 0.0), vec2(far, -far), vec2(5.0, 5.0)];
        let nodes: Vec<Node> = (0..n).map(|_| Node { at: pick[(rng.unit() * 7.0) as usize], smooth: rng.unit() < 0.6 }).collect();
        for (closed, arrow) in [(false, false), (true, false), (false, true)] {
            let figure = Figure::Path { nodes: nodes.clone(), closed, arrow };
            assert!(figure.polyline().iter().all(|p| p.is_finite()), "{figure:?}");
            let stroke = figure.store(&like(Brush::Shape));
            assert!(stroke.samples.len() < 1500 && stroke.samples.iter().all(|s| s.pos().is_finite()), "{figure:?}");
            if let Some(read) = Figure::of(&stroke) {
                assert_eq!(read.store(&stroke), stroke, "{figure:?}");
            }
            (figure.code(), figure.center(), figure.handles());
        }
    }
}

/// Writes `test-out/figures.png`: every figure as it is drawn, with its nodes.
#[test]
fn figure_sheet() {
    let all = figures();
    let (cell, columns) = (120.0, 6);
    let mut ink = crate::stroke::Contours::new();
    let mut dots = crate::stroke::Contours::new();
    let put = |contours: &crate::stroke::Contours, by: Vec2, out: &mut crate::stroke::Contours| {
        for contour in contours.iter() {
            contour.chunks_exact(2).for_each(|p| out.push(vec2(p[0], p[1]) + by));
            out.close();
        }
    };
    for (i, (_, figure, ..)) in all.iter().enumerate() {
        let by = vec2(cell * (i % columns) as f32 + 25.0, cell * (i / columns) as f32 + 15.0);
        put(&crate::stroke::build_contours(&figure.store(&like(Brush::Shape))), by, &mut ink);
        for handle in figure.handles() {
            let dot = StrokeData { width: 4.0, ..stroke_data(1, Brush::Shape, 4.0, vec![Sample::at(handle.at).expect("finite")]) };
            put(&crate::stroke::build_contours(&dot), by, &mut dots);
        }
    }
    let vp = crate::render_tests::viewport(Rect { l: 0.0, t: 0.0, r: cell * columns as f32, b: cell * all.len().div_ceil(columns) as f32 }, 2.0);
    let mut rgb = vec![255u8; vp.byte_len() / 4 * 3];
    for (contours, color) in [(&ink, 0xFF10_2040), (&dots, 0xFFD0_5020)] {
        let mut pixels = vec![0u8; vp.byte_len()];
        crate::render::fill_contours(contours, color, &vp, &mut pixels).expect("fill");
        for (below, px) in rgb.chunks_exact_mut(3).zip(pixels.chunks_exact(4)) {
            (0..3).for_each(|i| below[i] = (u32::from(px[i]) + u32::from(below[i]) * (255 - u32::from(px[3])) / 255).min(255) as u8);
        }
    }
    write_png("figures.png", &vp, &rgb);
}
