use std::f32::consts::{FRAC_PI_2, PI, TAU};

use super::super::figure::{Figure, Node, SHAPE_MASK_ALL};
use super::{recognize, Asked, Found};
use crate::geom::{path_length, vec2, Affine, Rect, Vec2};
use crate::testutil::{curve, glyph, Rng};

/// Points on a glass on which a page is as large as on paper.
const MM: f32 = 72.0 / 25.4;
/// The bits of figures.
const LINE: u32 = 1 << 1;
const ELLIPSE: u32 = 1 << 4;

fn asked() -> Asked {
    Asked { mask: SHAPE_MASK_ALL, glass_mm_per_pt: 1.0 / MM, always: false, writing: None }
}

/// What a hand makes of the line through `path`: evenly spaced points about 1 pt apart, corners a little rounded, a slow
/// swaying by `noise` of the size, and trembling.
fn drawn(path: &[Vec2], noise: f32, rng: &mut Rng) -> Vec<Vec2> {
    let length = path_length(path);
    let count = (length / 1.2).clamp(40.0, 600.0) as usize;
    let dense: Vec<Vec2> = (0..count).map(|i| at(path, length * i as f32 / (count - 1) as f32)).collect();
    let area = Rect::from_points(path.iter().copied());
    let size = vec2(area.width(), area.height()).length();
    let (x, y) = (rng.range(0.0, TAU), rng.range(0.0, TAU));
    let round = (0.015 * count as f32) as usize;
    let sway = |t: f32| vec2((t * 9.0 + x).sin(), (t * 7.0 + y).cos()) * (noise * size);
    let corner = |i: usize| (dense[i.saturating_sub(round)] + dense[i] + dense[(i + round).min(count - 1)]) * (1.0 / 3.0);
    (0..count).map(|i| corner(i) + sway(i as f32 / count as f32) + vec2(rng.range(-0.15, 0.15), rng.range(-0.15, 0.15))).collect()
}

/// The point of `path` after the way `along`.
fn at(path: &[Vec2], mut along: f32) -> Vec2 {
    for side in path.windows(2) {
        let way = side[0].distance(side[1]);
        if along <= way {
            return side[0].lerp(side[1], along / way.max(1e-6));
        }
        along -= way;
    }
    path[path.len() - 1]
}

fn closed(corners: &[Vec2]) -> Vec<Vec2> {
    corners.iter().chain(&corners[..1]).copied().collect()
}

fn polygon(corners: usize) -> Vec<Vec2> {
    (0..corners).map(|i| vec2(0.0, -70.0).rotated(TAU * i as f32 / corners as f32)).collect()
}

fn arc(radius: f32, from: f32, to: f32) -> Vec<Vec2> {
    (0..=60).map(|i| vec2(radius, 0.0).rotated(from + (to - from) * i as f32 / 60.0)).collect()
}

fn found(points: &[Vec2]) -> Found {
    recognize(points, &asked()).expect("a figure")
}

fn nodes(figure: &Figure) -> &[Node] {
    let Figure::Path { nodes, .. } = figure else { panic!("no path: {figure:?}") };
    nodes
}

fn corners(figure: &Figure) -> Vec<Vec2> {
    nodes(figure).iter().filter(|node| !node.smooth).map(|node| node.at).collect()
}

/// What a figure is, in short: `closed4`, `open2~1`, `arrow2`, `round`.
fn kind(figure: &Figure) -> String {
    let Figure::Path { nodes, closed, arrow } = figure else { return "round".into() };
    let smooth = nodes.iter().filter(|node| node.smooth).count();
    let bent = if smooth > 0 { format!("~{smooth}") } else { String::new() };
    format!("{}{}{bent}", if *arrow { "arrow" } else if *closed { "closed" } else { "open" }, nodes.len() - smooth)
}

/// Every one of `expected` is near one of `corners`.
fn assert_near(corners: &[Vec2], expected: &[Vec2], within: f32) {
    for p in expected {
        assert!(corners.iter().any(|c| c.distance(*p) < within), "no corner at {p:?}: {corners:?}");
    }
}

#[test]
fn figures_of_every_kind_wherever_and_however_large_they_are() {
    let bow = arc(80.0, 3.6, 5.8);
    let (left, right) = (bow[0], bow[60]);
    let half: Vec<Vec2> = arc(70.0, PI, TAU);
    let wave: Vec<Vec2> = arc(40.0, PI, TAU).into_iter().chain(arc(40.0, PI, 0.0).into_iter().map(|p| p + vec2(80.0, 0.0))).collect();
    let stairs: Vec<Vec2> = (0..8).map(|i| vec2(30.0 * ((i + 1) / 2) as f32, -30.0 * (i / 2) as f32)).collect();
    let cases: Vec<(&str, Vec<Vec2>)> = vec![
        ("open2", vec![vec2(0.0, 0.0), vec2(150.0, 40.0)]),
        ("open3", vec![vec2(0.0, 0.0), vec2(0.0, 110.0), vec2(80.0, 110.0)]),
        ("open3", vec![vec2(0.0, 50.0), vec2(40.0, 90.0), vec2(120.0, 0.0)]),
        ("open4", vec![vec2(0.0, 0.0), vec2(0.0, 90.0), vec2(110.0, 90.0), vec2(110.0, 0.0)]),
        ("open5", vec![vec2(0.0, 0.0), vec2(40.0, 90.0), vec2(80.0, 0.0), vec2(120.0, 90.0), vec2(160.0, 0.0)]),
        ("open8", stairs),
        ("open2~1", bow),
        ("closed3", closed(&[vec2(60.0, 10.0), vec2(130.0, 110.0), vec2(5.0, 95.0)])),
        ("closed4", closed(&[vec2(0.0, 0.0), vec2(140.0, 0.0), vec2(140.0, 80.0), vec2(0.0, 80.0)])),
        ("closed4", closed(&[vec2(40.0, 0.0), vec2(120.0, 0.0), vec2(165.0, 80.0), vec2(0.0, 80.0)])),
        ("closed4", closed(&[vec2(0.0, -80.0), vec2(50.0, 0.0), vec2(0.0, 80.0), vec2(-50.0, 0.0)])),
        ("closed5", closed(&polygon(5))),
        ("closed6", closed(&polygon(6))),
        ("closed6", closed(&[vec2(0.0, 0.0), vec2(60.0, 0.0), vec2(60.0, 70.0), vec2(130.0, 70.0), vec2(130.0, 130.0), vec2(0.0, 130.0)])),
        ("closed2~1", closed(&half)),
        ("closed3~1", [vec2(0.0, 0.0)].into_iter().chain(arc(100.0, -1.3, 0.2)).chain([vec2(0.0, 0.0)]).collect()),
        ("round", arc(60.0, 0.4, 0.4 + TAU)),
        ("round", arc(60.0, 0.4, 0.4 + TAU).into_iter().map(|p| vec2(1.6 * p.x, p.y)).collect()),
    ];
    assert!(left.distance(right) > 100.0);
    let mut rng = Rng(1);
    // Turned so that they lie flat, stairs could be a word.
    let asked = Asked { always: true, ..asked() };
    for (expected, path) in &cases {
        for (scale, angle) in [(1.0, 0.0), (0.8, 0.9), (2.5, 2.2), (1.4, -1.1)] {
            let place = Affine::scale_rotate_about(vec2(20.0, 30.0), scale, angle);
            let path: Vec<Vec2> = path.iter().map(|p| place.apply(*p)).collect();
            let line = drawn(&path, 0.004, &mut rng);
            let figure = recognize(&line, &asked).unwrap_or_else(|| panic!("{expected}, scale {scale} angle {angle}: nothing")).figure;
            assert_eq!(kind(&figure), *expected, "scale {scale} angle {angle}: {figure:?}");
            let back: Vec<Vec2> = line.iter().rev().copied().collect();
            assert_eq!(recognize(&back, &asked).map(|found| kind(&found.figure)).as_deref(), Some(*expected), "backwards, scale {scale} angle {angle}");
            if !expected.contains('~') && *expected != "round" {
                let own = if figure.is_closed() { &path[1..] } else { &path[..] };
                assert_near(&corners(&figure), own, 6.0 * scale);
            }
        }
    }
    // A curve without a corner goes on through a smooth node where it bends the other way.
    let figure = found(&drawn(&wave, 0.004, &mut rng)).figure;
    assert!(corners(&figure).len() == 2 && nodes(&figure).len() > 3, "{figure:?}");
}

#[test]
fn a_curve_stays_a_curve_and_a_bend_a_bend() {
    // What is drawn in lessons: x from -1 to 1, y from -1 to 1, and how wide and high (pt).
    let curves: [(&str, fn(f32) -> f32, f32, f32); 11] = [
        ("parabola", |x| 2.0 * x * x - 1.0, 120.0, 100.0),
        ("steep parabola", |x| 2.0 * x * x - 1.0, 90.0, 110.0),
        ("steeper parabola", |x| 1.0 - 2.0 * x * x, 80.0, 112.0),
        ("flat parabola", |x| 1.0 - 2.0 * x * x, 170.0, 60.0),
        ("cubic", |x| (1.25 * x).powi(3) * 1.6 - 1.25 * x * 1.7, 110.0, 110.0),
        ("bell", |x| 1.0 - 2.0 * (-7.0 * x * x).exp(), 190.0, 90.0),
        ("one period of a sine", |x| (PI * x).sin(), 170.0, 80.0),
        ("two periods", |x| (TAU * x).sin(), 220.0, 60.0),
        ("three periods", |x| (3.0 * PI * x).sin(), 240.0, 50.0),
        ("growth", |x| 2.0 * (2.2 * (x - 1.0)).exp() - 1.0, 120.0, 120.0),
        ("one over x", |x| 1.0 - 0.5 / (0.5 * x + 0.75), 120.0, 120.0),
    ];
    let mut rng = Rng(12);
    for (name, y, wide, high) in curves {
        for (scale, angle) in [(1.0, 0.0), (0.7, 0.4), (1.8, 0.0), (1.2, 3.0)] {
            let place = Affine::scale_rotate_about(vec2(20.0, 30.0), scale, angle);
            let path = curve(|t| place.apply(vec2(0.5 * wide * (2.0 * t - 1.0), 0.5 * high * y(2.0 * t - 1.0))), 1.0);
            let line = drawn(&path, 0.004, &mut rng);
            let Found { figure, rough } = recognize(&line, &Asked { always: true, ..asked() }).unwrap_or_else(|| panic!("{name}: nothing"));
            assert!(corners(&figure).len() == 2 && nodes(&figure).len() > 2 && !figure.is_closed(), "{name}, scale {scale} angle {angle}: {figure:?}");
            assert!(rough < 0.02 * scale * wide.max(high), "{name}, scale {scale} angle {angle}: {rough} pt off");
            assert!(scale < 1.0 || recognize(&line, &asked()).is_some(), "{name}, scale {scale} angle {angle}: not only with the shape tool");
        }
    }
    // As wide and as high with corners, that a hand draws a little round.
    let bent: [&[Vec2]; 4] = [
        &[vec2(-45.0, 55.0), vec2(0.0, -55.0), vec2(45.0, 55.0)],
        &[vec2(-55.0, 55.0), vec2(-25.0, -55.0), vec2(25.0, 55.0), vec2(55.0, -55.0)],
        &[vec2(-85.0, 40.0), vec2(-40.0, -40.0), vec2(5.0, 40.0), vec2(50.0, -40.0), vec2(95.0, 40.0)],
        &[vec2(-85.0, 0.0), vec2(0.0, 25.0), vec2(85.0, 0.0)],
    ];
    for path in bent {
        for scale in [0.8, 1.0, 1.8] {
            let path: Vec<Vec2> = path.iter().map(|p| *p * scale).collect();
            let figure = found(&drawn(&path, 0.004, &mut rng)).figure;
            assert_eq!(corners(&figure).len(), path.len(), "scale {scale}: {figure:?}");
            assert_near(&corners(&figure), &path, 6.0 * scale);
        }
    }
    // A corner is not where the line turns much, it is where two straight sides meet. A hand bows them a little.
    for bow in [-0.03, 0.0, 0.03] {
        let side = |t: f32| (2.0 * t - 1.0, (2.0 * t - 1.0).abs());
        let path = curve(|t| vec2(45.0 * side(t).0, 110.0 * side(t).1 - 55.0 + bow * 480.0 * side(t).1 * (1.0 - side(t).1)), 1.0);
        let figure = found(&drawn(&path, 0.004, &mut rng)).figure;
        assert!(corners(&figure).len() == 3 && nodes(&figure).len() == 3, "sides bowed by {bow}: {figure:?}");
    }
}

#[test]
fn a_long_arrow_keeps_its_head() {
    let mut rng = Rng(13);
    for shaft in [30.0, 60.0, 90.0, 130.0] {
        for angle in [0.0, 0.7, 2.0] {
            let (from, tip) = (vec2(0.0, 0.0), vec2(shaft * MM, 0.0).rotated(angle));
            let barb = |side: f32| tip + vec2(-6.0 * MM, 0.0).rotated(angle + side * 0.5);
            let line = drawn(&[from, tip, barb(1.0), tip, barb(-1.0)], 0.002, &mut rng);
            let figure = found(&line).figure;
            assert!(matches!(figure, Figure::Path { arrow: true, .. }) && corners(&figure).len() == 2, "{shaft} mm: {figure:?}");
        }
    }
}

#[test]
fn corners_are_where_the_sides_cross() {
    // The hand cuts all corners: none of its points comes near them.
    let square = [vec2(0.0, 0.0), vec2(120.0, 0.0), vec2(120.0, 90.0), vec2(0.0, 90.0)];
    let mut line = Vec::new();
    for i in 0..4 {
        let (before, corner, after) = (square[(i + 3) % 4], square[i], square[(i + 1) % 4]);
        let (from, to) = (corner + (before - corner).normalized() * 9.0, corner + (after - corner).normalized() * 9.0);
        line.extend((0..=8).map(|k| k as f32 / 8.0).map(|t| from.lerp(corner, t).lerp(corner.lerp(to, t), t)));
        let next = square[(i + 1) % 4] - (after - corner).normalized() * 9.0;
        line.extend((1..40).map(|k| to.lerp(next, k as f32 / 40.0)));
    }
    assert!(line.iter().all(|p| square.iter().all(|corner| corner.distance(*p) > 3.0)));
    let found = found(&line);
    assert_eq!(kind(&found.figure), "closed4");
    assert_near(&corners(&found.figure), &square, 1.5);
}

#[test]
fn a_closed_line_need_not_meet_itself() {
    let mut rng = Rng(3);
    let square = [vec2(0.0, 0.0), vec2(100.0, 0.0), vec2(100.0, 90.0), vec2(0.0, 90.0)];
    let circle = arc(50.0, -FRAC_PI_2, 1.5 * PI);
    let with = |end: &[Vec2]| square.iter().chain(end).copied().collect::<Vec<Vec2>>();
    let mut cases = vec![
        ("closed4", with(&[vec2(2.0, 12.0)])),
        ("closed4", with(&[vec2(-1.0, -14.0)])),
        ("closed4", with(&[vec2(0.0, 0.0), vec2(18.0, 1.0)])),
        // It begins in the middle of a side.
        ("closed4", [vec2(45.0, 1.0)].iter().chain(&square[1..]).copied().chain([vec2(0.0, 0.0), vec2(50.0, -1.0)]).collect()),
        ("round", circle[..57].to_vec()),
        ("round", circle.iter().chain(&circle[1..8]).copied().collect()),
        // Past its beginning the line leads on outwards.
        ("round", circle.iter().copied().chain([circle[60] + vec2(14.0, -7.0)]).collect()),
        ("closed3", vec![vec2(-6.0, -12.0), vec2(50.0, 90.0), vec2(-60.0, 80.0), vec2(8.0, -14.0)]),
    ];
    // Most of a square is one, half of it is not.
    cases.push(("open4", vec![square[0], square[1], square[2], square[3]]));
    for (expected, path) in cases {
        for _ in 0..4 {
            let figure = found(&drawn(&path, 0.004, &mut rng)).figure;
            assert_eq!(kind(&figure), expected, "{path:?}: {figure:?}");
        }
    }
}

#[test]
fn where_the_pen_comes_down_and_is_lifted_it_slips() {
    let mut rng = Rng(4);
    let line = drawn(&[vec2(0.0, 0.0), vec2(160.0, 30.0)], 0.003, &mut rng);
    let hook = |from: Vec2, by: Vec2| (0..8).map(move |i| from + by * (i as f32 / 8.0));
    let begin: Vec<Vec2> = hook(vec2(-1.0, -6.0), vec2(0.0, 6.0)).chain(line.iter().copied()).collect();
    let both: Vec<Vec2> = begin.iter().copied().chain(hook(vec2(160.0, 30.0), vec2(-3.0, 6.0))).collect();
    for points in [&line, &begin, &both] {
        let figure = found(points).figure;
        assert_eq!(kind(&figure), "open2", "{figure:?}");
        assert_near(&corners(&figure), &[vec2(0.0, 0.0), vec2(160.0, 30.0)], 5.0);
    }
}

#[test]
fn arrows_in_one_go() {
    let (start, tip) = (vec2(20.0, 90.0), vec2(180.0, 40.0));
    let back = (start - tip).normalized();
    let (a, b) = (tip + back.rotated(0.55) * 32.0, tip + back.rotated(-0.55) * 30.0);
    let bent = vec2(60.0, 10.0);
    let heads: [Vec<Vec2>; 4] = [vec![a, tip, b], vec![a, b], vec![a, tip, b, tip], vec![b, tip + back * -5.0, a]];
    let mut rng = Rng(5);
    for (i, head) in heads.iter().enumerate() {
        for shaft in [vec![start, tip], vec![start, bent, vec2(100.0, 90.0), tip]] {
            let path: Vec<Vec2> = shaft.iter().chain(head).copied().collect();
            let back = (shaft[shaft.len() - 2] - tip).normalized();
            // The head follows the direction in which the shaft arrives.
            let turned = back.angle() - (start - tip).angle();
            let path: Vec<Vec2> = path.iter().enumerate().map(|(k, p)| if k < shaft.len() { *p } else { tip + (*p - tip).rotated(turned) }).collect();
            let figure = found(&drawn(&path, 0.003, &mut rng)).figure;
            assert_eq!(kind(&figure), format!("arrow{}", shaft.len()), "head {i}: {figure:?}");
            assert_near(&corners(&figure), &shaft, 6.0);
            assert!(nodes(&figure)[shaft.len() - 1].at.distance(tip) < 6.0, "the head is at the end: {figure:?}");
        }
    }
}

#[test]
fn forth_and_back_is_one_line() {
    let mut rng = Rng(6);
    let (a, b) = (vec2(10.0, 20.0), vec2(150.0, 60.0));
    for path in [vec![a, b, a.lerp(b, 0.3)], vec![a, b, a], vec![a.lerp(b, 0.6), a, b]] {
        let figure = found(&drawn(&path, 0.003, &mut rng)).figure;
        assert_eq!(kind(&figure), "open2", "{path:?}: {figure:?}");
        assert_near(&corners(&figure), &[a, b], 6.0);
    }
}

#[test]
fn a_rest_on_the_way_changes_nothing() {
    let mut rng = Rng(7);
    let corners_of = |points: &[Vec2]| corners(&found(points).figure);
    let line = drawn(&[vec2(0.0, 0.0), vec2(0.0, 100.0), vec2(90.0, 100.0)], 0.003, &mut rng);
    for rest in [20, line.len() / 3, line.len() / 2, line.len() - 1] {
        let mut points = line[..=rest].to_vec();
        points.extend((0..90).map(|_| line[rest] + vec2(rng.range(-0.5, 0.5), rng.range(-0.5, 0.5))));
        points.extend_from_slice(&line[rest + 1..]);
        let resting = corners_of(&points);
        assert_eq!(resting.len(), 3, "rest at {rest}");
        assert_near(&resting, &corners_of(&line), 2.0);
    }
}

#[test]
fn rough_is_how_far_the_line_was_off() {
    let mut rng = Rng(8);
    let path = [vec2(0.0, 0.0), vec2(170.0, 0.0)];
    assert!(found(&drawn(&path, 0.0, &mut rng)).rough < 0.2);
    let swaying = found(&drawn(&path, 0.012, &mut rng));
    // A sine of this height is off by its root of a half, less what the line takes up of it.
    assert!((0.5..1.6).contains(&swaying.rough), "{}", swaying.rough);
}

#[test]
fn only_what_is_asked_for() {
    let mut rng = Rng(9);
    let line = drawn(&[vec2(0.0, 0.0), vec2(170.0, 40.0)], 0.003, &mut rng);
    let circle = drawn(&arc(60.0, 0.0, TAU), 0.003, &mut rng);
    let with = |mask: u32| Asked { mask, ..asked() };
    assert!(recognize(&line, &with(LINE)).is_some() && recognize(&line, &with(SHAPE_MASK_ALL & !LINE)).is_none());
    assert!(recognize(&circle, &with(ELLIPSE)).is_some() && recognize(&circle, &with(SHAPE_MASK_ALL & !ELLIPSE)).is_none());
}

#[test]
fn writing_stays_writing() {
    let mut rng = Rng(10);
    let with = |writing: Option<f32>| Asked { writing: writing.map(|mm| mm * MM), ..asked() };
    // Letters, and what could be one, next to writing of the same height, in lines on a page and alone.
    for kind in 0..6 {
        for mm in [2.0, 3.0, 4.5] {
            let (path, _) = glyph(kind, vec2(50.0, 100.0), mm * MM);
            let line = drawn(&path, 0.004, &mut rng);
            for writing in [None, Some(1.9 * mm)] {
                let found = recognize(&line, &with(writing));
                assert!(found.is_none(), "glyph {kind}, {mm} mm, near {writing:?}: {found:?}");
            }
        }
    }
    let scaled = |path: &[Vec2], mm: f32| -> Vec<Vec2> {
        let area = Rect::from_points(path.iter().copied());
        path.iter().map(|p| *p * (mm * MM / area.width().max(area.height()))).collect()
    };
    let ring = drawn(&scaled(&arc(50.0, 0.0, TAU), 5.0), 0.004, &mut rng);
    assert!(recognize(&ring, &with(Some(4.0))).is_none(), "an o");
    assert!(recognize(&ring, &with(None)).is_none(), "an o before there is anything else");
    assert!(recognize(&ring, &Asked { always: true, ..with(Some(4.0)) }).is_some(), "the shape tool only draws shapes");
    // As large as a figure in an exercise book, everything is one, near writing, too.
    let square = closed(&[vec2(0.0, 0.0), vec2(1.0, 0.0), vec2(1.0, 1.0), vec2(0.0, 1.0)]);
    for (path, mm) in [(arc(50.0, 0.0, TAU), 14.0), (square, 14.0), (vec![vec2(0.0, 0.0), vec2(1.0, 0.1)], 25.0)] {
        let line = drawn(&scaled(&path, mm), 0.004, &mut rng);
        for writing in [None, Some(0.0), Some(4.0)] {
            assert!(recognize(&line, &with(writing)).is_some(), "{mm} mm, near {writing:?}");
        }
    }
    // Beside something that was drawn by hand and stayed ink (a line, a box) a figure is one as on an empty page.
    let square = closed(&[vec2(0.0, 0.0), vec2(1.0, 0.0), vec2(1.0, 1.0), vec2(0.0, 1.0)]);
    for path in [arc(50.0, 0.0, TAU), square, vec![vec2(0.0, 0.0), vec2(1.0, 0.1)]] {
        let line = drawn(&scaled(&path, 24.0), 0.004, &mut rng);
        for drawing in [9.0, 15.0, 17.5] {
            assert!(recognize(&line, &with(Some(drawing))).is_some(), "beside a drawing {drawing} mm high");
        }
    }
    // The size on the glass counts, however large it is on the page.
    let line = drawn(&arc(20.0 * MM, 0.0, TAU), 0.004, &mut rng);
    let far_away = Asked { glass_mm_per_pt: 0.12 / MM, ..asked() };
    assert!(recognize(&line, &asked()).is_some() && recognize(&line, &far_away).is_none());
}

#[test]
fn what_is_no_figure_stays_as_it_is() {
    assert!(recognize(&[], &asked()).is_none());
    assert!(recognize(&[vec2(1.0, 1.0)], &asked()).is_none());
    assert!(recognize(&[vec2(f32::NAN, 0.0), vec2(1.0, 1.0)], &asked()).is_none());
    assert!(recognize(&[vec2(5.0, 5.0); 40], &asked()).is_none());
    // A dot, however long the pen rests.
    let mut rng = Rng(11);
    let dot: Vec<Vec2> = (0..200).map(|_| vec2(100.0 + rng.range(-0.6, 0.6), 100.0 + rng.range(-0.6, 0.6))).collect();
    assert!(recognize(&dot, &Asked { always: true, ..asked() }).is_none());
    // Scribbles: filled in with the pen, and round and round.
    let hatched: Vec<Vec2> = (0..40).map(|i| vec2(3.0 * i as f32, if i % 2 == 0 { 0.0 } else { 70.0 })).collect();
    assert!(recognize(&drawn(&hatched, 0.004, &mut rng), &asked()).is_none());
    // Hatching is no figure of its first runs or of its outline: close and wide, straight and in a circle.
    for (runs, wide) in [(21, 40.0), (21, 80.0), (31, 60.0)] {
        for round in [false, true] {
            let run = |i: usize| {
                let across = 2.0 * i as f32 / (runs - 1) as f32 - 1.0;
                let half = if round { (1.05 - across * across).sqrt() } else { 1.0 };
                vec2(wide * across, half * if i % 2 == 0 { 35.0 } else { -35.0 })
            };
            let line = drawn(&(0..runs).map(run).collect::<Vec<_>>(), 0.004, &mut rng);
            let found = recognize(&line, &asked());
            assert!(found.is_none(), "{runs} runs, {wide} wide, round {round}: {found:?}");
        }
    }
    let scribble = curve(|t| vec2(100.0 + 60.0 * (2.3 * t).sin() + 20.0 * (7.1 * t).cos(), 100.0 + 50.0 * (3.1 * t).cos() + 25.0 * (5.3 * t).sin()), 6.0 * PI);
    assert!(recognize(&scribble, &asked()).is_none());
    // Nor does anything break, however wild or senseless it is.
    let odd = [f32::NAN, f32::INFINITY, f32::MAX, f32::MIN, 1e30, 1e7, 1e-30, 0.0];
    for seed in 0..300 {
        let mut rng = Rng(seed * 7_919 + 1);
        let mut any = || if rng.unit() < 0.1 { odd[(rng.unit() * 7.9) as usize] } else { rng.range(-50.0, 400.0) };
        let points: Vec<Vec2> = (0..[3, 60, 3_000][seed as usize % 3]).map(|_| vec2(any(), any())).collect();
        let glass_mm_per_pt = [1e-3, 0.35, 1e3][seed as usize / 3 % 3];
        for always in [false, true] {
            if let Some(found) = recognize(&points, &Asked { glass_mm_per_pt, always, ..asked() }) {
                assert!(found.figure.polyline().iter().all(|p| p.is_finite()) && found.rough.is_finite());
            }
        }
    }
}
