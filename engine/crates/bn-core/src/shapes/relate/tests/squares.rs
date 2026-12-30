//! The squares of the paper, as large as they are shown: on a phone, on a board, on half a tablet, enlarged.

use super::kit::*;
use crate::geom::{vec2, Vec2};
use crate::shapes::{Around, Figure, Motion, Pull};
use crate::testutil::Rng;

/// Where squared paper is shown, and how wide a square is on the glass (mm).
const SHOWN: [(&str, f32); 6] = [
    ("phone, page as wide as the glass", 1.36),
    ("phone at 150 %", 2.09),
    ("board at 100 %, half a tablet", 2.28),
    ("phone at 200 %", 2.81),
    ("as large as paper", 5.0),
    ("enlarged", 10.0),
];

/// A figure of whole squares, its corners or its centre somewhere on the paper, 12 to 60 mm large on the glass.
pub fn of_squares(kind: usize, square: f32, rng: &mut Rng) -> Figure {
    let some = |rng: &mut Rng| (rng.range(12.0, 60.0) / square).round().max(2.0) * 5.0 * MM;
    let at = vec2((rng.unit() * 20.0).round(), (rng.unit() * 20.0).round()) * (5.0 * MM);
    let (w, h) = (some(rng), some(rng));
    let on = |x: f32, y: f32| (at.x + x, at.y + y);
    match kind {
        0 => line(on(0.0, 0.0), on(w, -h)),
        1 => path(&[on(0.0, 0.0), on(w, 0.0), on(w, h), on(0.0, h)], true),
        // Around a crossing or in the middle of a square, so that it reaches from line to line.
        2 => circle(on(0.5 * w, 0.5 * w), 0.5 * w),
        _ => path(&[on(0.0, 0.0), on(w, 0.0), on(((0.3 * w) / (5.0 * MM)).round() * 5.0 * MM, -h)], true),
    }
}

/// How far the corners, or the centre and the radius, are off whole squares (pt), at most.
pub fn off_squares(figure: &Figure) -> f32 {
    let off = |v: f32, step: f32| (v - (v / step).round() * step).abs();
    let step = 5.0 * MM;
    match figure {
        Figure::Path { nodes, .. } => nodes.iter().map(|node| off(node.at.x, step).max(off(node.at.y, step))).fold(0.0, f32::max),
        Figure::Ellipse { center, u, .. } => [center.x - u.length(), center.x + u.length(), center.y - u.length(), center.y + u.length()].map(|v| off(v, step)).into_iter().fold(0.0, f32::max),
    }
}

/// Whoever draws on the squares gets the squares. Where they are smaller than what a hand is off it may be the next
/// one, but never something between two of them.
#[test]
fn squares_catch_however_large_they_are_shown() {
    for (name, square) in SHOWN {
        let zoom = square / 5.0;
        for (kind, (what, least)) in [("line", 90), ("rectangle", 90), ("circle", 90), ("triangle", 70)].into_iter().enumerate() {
            let mut rng = Rng(31 + kind as u64);
            let (mut as_meant, mut on, times, mut moved) = (0, 0, 60, 0.0);
            for _ in 0..times {
                let meant = of_squares(kind, square, &mut rng);
                let cast = Cast { zoom, scale: 1.0, turn: 0.0, shift: Vec2::ZERO, tremble: 0.45, slant: 0.02 };
                let drawn = drawn(&meant, &cast, &mut rng);
                let got = settled(&[], &drawn, hand(zoom, Some(5.0), Vec2::ZERO), 0.15 * MM / zoom);
                as_meant += usize::from(apart(got.figure(), &meant) < 0.02);
                on += usize::from(off_squares(got.figure()) < 0.02);
                moved += apart(got.figure(), &drawn) * zoom / MM;
            }
            println!("{name:34} {square:5.2} mm {what:10} {on} of {times} on squares, {as_meant} as meant, moved {:.2} mm", moved / times as f32);
            assert!(100 * on >= least * times, "{name}: {on} of {times} on squares");
            assert!(square < 2.0 || 100 * as_meant >= (least - 20) * times, "{name}: {as_meant} of {times} where they were meant");
        }
    }
}

/// Figures of somebody who does not look at the squares: their corners go to the squares where these are near, and
/// not farther than a hand is off anyway.
#[test]
fn squares_leave_alone_what_does_not_mean_them() {
    for (name, square) in SHOWN {
        let zoom = square / 5.0;
        let mut rng = Rng(8);
        let (mut times, mut on, mut moved, mut most, mut level) = (0, 0, 0.0f32, 0.0f32, 0);
        for k in 0..120 {
            let to = crate::geom::Affine::scale_rotate_about(vec2(100.0, 100.0), rng.range(0.8, 1.2), rng.range(0.25, 0.5))
                .then(&crate::geom::Affine::translation(rng.range(0.0, 60.0), rng.range(0.0, 60.0)));
            let drawn = of_squares(k % 4, square, &mut rng).transformed(&to);
            let got = settled(&[], &drawn, hand(zoom, Some(5.0), Vec2::ZERO), 0.15 * MM / zoom);
            let blank = settled(&[], &drawn, hand(zoom, None, Vec2::ZERO), 0.15 * MM / zoom);
            let off = apart(got.figure(), blank.figure()) * zoom / MM;
            times += 1;
            on += usize::from(off_squares(got.figure()) < 0.02);
            level += usize::from(off < 0.02);
            moved += off;
            most = most.max(off);
        }
        println!("{name:34} {square:5.2} mm: {on} of {times} on squares, {level} as on blank paper, moved {:.2} mm, at most {most:.2}", moved / times as f32);
        assert!(moved < 1.4 * times as f32, "{name}: moved by {:.2} mm", moved / times as f32);
    }
}

/// A corner that is pulled goes to the squares and is free between them, and so it is on a board at 100 %. Only
/// where a square is hardly larger than what a hand is off there is nothing between.
#[test]
fn squares_reach() {
    for (name, square) in SHOWN {
        let zoom = square / 5.0;
        let from = vec2(103.0, 98.0);
        let around = Around::nothing(hand(zoom, Some(5.0), Vec2::ZERO));
        let (mut caught, mut lines, mut times, mut ticks) = (0usize, 0usize, 0usize, 0);
        for y in 0..12 {
            let mut pull = Pull::new(line((from.x, from.y), (260.0, 183.0)), Motion::Handle(1), around.clone());
            for x in 0..60 {
                let at = vec2(260.0 + x as f32 * 0.137 * 5.0 * MM, 200.0 + y as f32 * 0.09 * 5.0 * MM);
                pull.to(at, true);
                let p = node(pull.figure(), 1);
                let off = |v: f32| (v / (5.0 * MM) - (v / (5.0 * MM)).round()).abs() < 1e-3;
                caught += usize::from(off(p.x) && off(p.y));
                lines += usize::from(off(p.x) != off(p.y));
                times += 1;
            }
            ticks += pull.caught();
        }
        let share = |n: usize| 100 * n / times;
        println!("{name:34} {square:5.2} mm: pulled {} % on a crossing, {} % on a line, {:.1} ticks for ten squares", share(caught), share(lines), ticks as f32 / 12.0 / 0.82);
        assert!(share(caught + lines) >= 35, "{name}: {} % on squares", share(caught + lines));
        assert!(square < 2.0 || share(caught) <= 75, "{name}: {} % on a crossing", share(caught));
    }
}
