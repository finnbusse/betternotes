//! What a hand does to a figure that is there: pulling, spanning, moving, fast and slow, with the switch on and off.

use super::kit::*;
use crate::geom::{vec2, Vec2};
use crate::shapes::{Around, Figure, Hand, Motion, Node, Pull};
use crate::testutil::Rng;

const ZOOMS: [f32; 3] = [1.0, 2.0, 4.0];

fn pull(figure: Figure, motion: Motion, page: &[Figure], hand: Hand) -> Pull {
    Pull::new(figure.clone(), motion, Around::new(&page_with(page).view(), figure.area(), None, hand))
}

fn rectangle(a: Vec2, b: Vec2) -> Figure {
    path(&[(a.x, a.y), (b.x, a.y), (b.x, b.y), (a.x, b.y)], true)
}

/// The figure in the unit square that the shape tool stretches.
fn unit() -> Figure {
    rectangle(vec2(0.0, 0.0), vec2(1.0, 1.0))
}

#[test]
fn an_ellipse_becomes_a_circle_again_and_leaves_it_again() {
    for zoom in ZOOMS {
        let mm = MM / zoom;
        let mut one = pull(circle((200.0, 200.0), 30.0 * mm), Motion::Handle(0), &[], hand(zoom, None, Vec2::ZERO));
        let at = |mm_far: f32| vec2(200.0 + mm_far * mm, 200.0);
        one.to(at(36.0), true);
        assert!(radius(one.figure()).1 > 5.0 * mm, "zoom {zoom}: an ellipse {:?}", one.figure());
        one.to(at(30.6), true);
        assert!(radius(one.figure()).1 < 0.01 && one.caught() > 0, "zoom {zoom}: a circle {:?}", one.figure());
        one.to(at(26.0), true);
        assert!(radius(one.figure()).1 > 3.0 * mm, "zoom {zoom}: an ellipse {:?}", one.figure());
        assert!(center(one.figure()).distance(vec2(200.0, 200.0)) < 1e-3, "the centre stays");
    }
}

/// The shape tool: what is stretched between two points begins and ends on the squares, and is a square or a circle
/// when it nearly is.
#[test]
fn what_is_spanned_catches_as_well() {
    for zoom in ZOOMS {
        let mm = MM / zoom;
        let step = 5.0 * MM;
        let off = vec2(0.5, -0.4) * mm;
        let on_squares = hand(zoom, Some(5.0), Vec2::ZERO);
        let mut one = pull(unit(), Motion::Span { from: vec2(4.0, 6.0) * step + off }, &[], on_squares);
        one.to(vec2(9.0, 13.0) * step + off, true);
        assert!(node(one.figure(), 0).distance(vec2(4.0, 6.0) * step) < 0.01, "zoom {zoom}: begins at {:?}", node(one.figure(), 0));
        assert!(node(one.figure(), 2).distance(vec2(9.0, 13.0) * step) < 0.01, "zoom {zoom}: ends at {:?}", node(one.figure(), 2));
        let from = vec2(100.0, 100.0);
        for figure in [unit(), Figure::Ellipse { center: vec2(0.5, 0.5), u: vec2(0.5, 0.0), v: vec2(0.0, 0.5) }] {
            let mut one = pull(figure, Motion::Span { from }, &[], hand(zoom, None, Vec2::ZERO));
            one.to(from + vec2(40.0, 40.7) * mm, true);
            let area = one.figure().area();
            assert!((area.width() - area.height()).abs() < 0.01, "zoom {zoom}: as wide as high {:?}", one.figure());
            one.to(from + vec2(40.0, 48.0) * mm, true);
            let area = one.figure().area();
            assert!((area.height() - area.width() - 8.0 * mm).abs() < 0.1, "zoom {zoom}: free {:?}", one.figure());
        }
    }
}

/// A rectangle that is pulled at a corner keeps its right angles and the corner opposite, whatever catches.
#[test]
fn a_rectangle_stays_one() {
    let mut rng = Rng(8);
    let page = [line((90.0, 40.0), (260.0, 170.0)), circle((210.0, 90.0), 37.0)];
    for round in 0..60 {
        let zoom = ZOOMS[round % 3];
        let figure = rectangle(vec2(60.0, 70.0), vec2(140.0, 120.0)).transformed(&crate::geom::Affine::scale_rotate_about(vec2(100.0, 100.0), 1.0, rng.range(0.0, 6.28)));
        let i = round % 4;
        let mut one = pull(figure.clone(), Motion::Handle(i), &page, hand(zoom, Some(5.0), Vec2::ZERO));
        for _ in 0..12 {
            one.to(node(&figure, i) + vec2(rng.range(-20.0, 20.0), rng.range(-20.0, 20.0)), true);
            assert!(one.figure().has_right_angles(), "{:?}", one.figure());
            assert!(node(one.figure(), (i + 2) % 4).distance(node(&figure, (i + 2) % 4)) < 1e-3, "the corner opposite stays");
        }
    }
}

/// A fast hand is not caught, but keeps what it has as far as that reaches.
#[test]
fn a_fast_hand_is_not_caught() {
    for zoom in ZOOMS {
        let mm = MM / zoom;
        let at = vec2(231.0, 187.0);
        let page = [path(&[(at.x, at.y), (at.x + 80.0, at.y - 23.0), (at.x + 47.0, at.y + 61.0)], true)];
        let mut one = pull(line((100.0, 100.0), (180.0, 187.0)), Motion::Handle(1), &page, hand(zoom, Some(5.0), Vec2::ZERO));
        let beside = at + vec2(-0.5, 0.3) * mm;
        one.to(beside, false);
        assert!(node(one.figure(), 1).distance(beside) < 1e-3 && one.caught() == 0 && one.hints().is_empty(), "zoom {zoom}");
        one.to(beside, true);
        assert!(node(one.figure(), 1).distance(at) < 1e-3 && one.caught() == 1 && !one.hints().is_empty(), "zoom {zoom}");
        one.to(at + vec2(0.6, 0.3) * mm, false);
        assert!(node(one.figure(), 1).distance(at) < 1e-3 && one.caught() == 1, "zoom {zoom}: it holds");
        let far = at + vec2(4.0, 3.0) * mm;
        one.to(far, false);
        assert!(node(one.figure(), 1).distance(far) < 1e-3 && one.hints().is_empty(), "zoom {zoom}: it lets go");
    }
}

/// With the switch off a figure stays where the hand has put it, but its own form is clean.
#[test]
fn nothing_but_the_own_form_without_the_switch() {
    let mut rng = Rng(31);
    let page = [line((90.0, 90.0), (260.0, 110.0)), circle((200.0, 200.0), 50.0)];
    for round in 0..30 {
        let zoom = ZOOMS[round % 3];
        let off = Hand { catches: false, ..hand(zoom, Some(5.0), Vec2::ZERO) };
        let turn = crate::geom::Affine::scale_rotate_about(vec2(150.0, 150.0), 1.0 / zoom, 0.05);
        let meant = rectangle(vec2(92.0, 92.0), vec2(200.0, 170.0)).transformed(&turn);
        let cast = Cast { zoom, scale: 1.0, turn: 0.0, shift: Vec2::ZERO, tremble: 0.45, slant: 0.02 };
        let settled = settled(&page, &drawn(&meant, &cast, &mut rng), off, 0.15 * MM / zoom);
        assert!(settled.figure().has_right_angles(), "zoom {zoom}: {:?}", settled.figure());
        let way = (node(settled.figure(), 1) - node(settled.figure(), 0)).angle();
        assert!(way.abs() > 0.01, "zoom {zoom}: it was drawn askew and stays so, {way}");
        let mut one = pull(line((100.0, 100.0), (150.0, 150.0)), Motion::Handle(1), &page, off);
        let at = vec2(260.2, 110.1);
        one.to(at, true);
        assert!(node(one.figure(), 1).distance(at) < 1e-3 && one.caught() == 0);
    }
}

/// A curve with as many nodes as there may be is not the usual case, but nobody waits for it either.
#[test]
fn long_paths_do_not_take_long() {
    let mut rng = Rng(4);
    for nodes in [12, 24, 25, 64, 300] {
        let at = |i: usize| vec2(100.0 + 12.0 * (i % 20) as f32, 100.0 + 25.0 * (i / 20) as f32);
        let path = |smooth: bool, rng: &mut Rng| Figure::Path { nodes: (0..nodes).map(|i| Node { at: at(i) + vec2(rng.range(-5.0, 5.0), rng.range(-9.0, 9.0)), smooth: smooth && i % 2 == 1 }).collect(), closed: false, arrow: false };
        for smooth in [false, true] {
            let figure = path(smooth, &mut rng);
            let mut one = pull(figure.clone(), Motion::Settle, &[], hand(1.0, Some(5.0), Vec2::ZERO));
            let begin = super::clutter::spent();
            one.settle(0.4);
            let settle = super::clutter::spent() - begin;
            let mut other = pull(figure, Motion::Handle(nodes / 2), &[], hand(1.0, Some(5.0), Vec2::ZERO));
            let begin = super::clutter::spent();
            (0..20).for_each(|k| other.to(at(nodes / 2) + vec2(0.3, 0.2) * k as f32, true));
            let to = (super::clutter::spent() - begin) / 20.0;
            println!("{nodes} nodes, smooth {smooth}: settle {settle:.2} ms, to {to:.3} ms");
            assert!(settle < 80.0 && to < 10.0, "{nodes} nodes: settle {settle:.2} ms, to {to:.3} ms");
        }
    }
}

/// The axes of a drawn graph are lines like any other. Its numbers and its curve are nothing.
#[test]
fn the_axes_of_a_graph_are_lines() {
    const CM: f32 = 28.34;
    let origin = vec2(200.0, 160.0);
    let page = page_with(&[]);
    let graph = format!(
        "origin {} {}\nticks {CM} {CM}\nunits 1 1\narea {} {} {} {}\naxes ff1f1f1f 0.9\ngraph ff1f1f1f 1.4 solid 0,5x^2 - 3\n",
        origin.x, origin.y, origin.x - 5.2 * CM, origin.y - 4.5 * CM, origin.x + 5.5 * CM, origin.y + 4.2 * CM
    );
    assert!(page.add_plot(&graph, 1).expect("plot").0 > 20);
    let mut rng = Rng(17);
    let mut right = 0;
    const TIMES: usize = 100;
    for round in 0..TIMES {
        let zoom = [1.0, 2.0][round % 2];
        let cast = Cast { zoom, scale: 1.0, turn: 0.0, shift: Vec2::ZERO, tremble: 0.45, slant: 0.02 };
        // From between two ticks straight across to the upright axis, as one reads off a value.
        let y = origin.y - (1.0 + (round % 3) as f32 + rng.range(0.35, 0.65)) * CM;
        let meant = line((origin.x + rng.range(1.2, 3.4) * CM, y), (origin.x, y));
        let drawn = drawn(&meant, &cast, &mut rng);
        let around = Around::new(&page.view(), drawn.area(), None, hand(zoom, None, Vec2::ZERO));
        let mut pull = Pull::new(drawn, Motion::Settle, around);
        pull.settle(0.1 * MM / zoom);
        let (a, b) = (node(pull.figure(), 0), node(pull.figure(), 1));
        right += usize::from((b.x - origin.x).abs() < 0.01 && (a.y - b.y).abs() < 0.01);
    }
    println!("read off a graph: {right} of {TIMES}");
    assert!(right * 10 >= TIMES * 9, "{right} of {TIMES}");
}
