//! How near something catches, and how far one has to pull to be free of it.

use super::kit::*;
use crate::geom::{vec2, Vec2};
use crate::shapes::{Around, Figure, Motion, Pull};

/// Pulls the end of a line that begins at `from` along `way` to `at` and back again, and says how far (mm on the
/// glass) the hand was when `is_caught` came true, and when it was not true any more.
fn reach(page: &[Figure], from: Vec2, at: Vec2, way: Vec2, zoom: f32, squares: Option<f32>, is_caught: impl Fn(Vec2) -> bool) -> (f32, f32) {
    const STEP: f32 = 0.05;
    let view = page_with(page).view();
    let hand_at = |k: i32| at - way * (k as f32 * STEP * MM / zoom);
    let begin = hand_at(100);
    let figure = line((from.x, from.y), (begin.x, begin.y));
    let around = Around::new(&view, figure.area(), None, hand(zoom, squares, vec2(0.0, 0.0)));
    let mut pull = Pull::new(figure, Motion::Handle(1), around);
    let mut catches = |k: i32| {
        pull.to(hand_at(k), true);
        is_caught(node(pull.figure(), 1))
    };
    let inwards = (0..100).rev().take_while(|k| !catches(*k)).last().unwrap_or(100) - 1;
    let _ = (0..inwards).rev().map(&mut catches).count();
    let outwards = (0..100).take_while(|k| catches(*k)).last().unwrap_or(0);
    (inwards as f32 * STEP, outwards as f32 * STEP)
}

/// Whatever it is and however large it is shown: things catch within what a hand can be off, and hold a little
/// longer than that, but not twice as far.
#[test]
fn everything_catches_near_and_lets_go() {
    let from = vec2(100.0, 100.0);
    for zoom in [1.0, 2.0, 4.0] {
        let say = |name: &str, (inwards, outwards): (f32, f32)| {
            println!("zoom {zoom} {name:30} catches at {inwards:.2} mm, lets go at {outwards:.2} mm");
            assert!((0.5..=2.0).contains(&inwards), "zoom {zoom}: {name} catches at {inwards:.2} mm");
            assert!(outwards >= inwards, "zoom {zoom}: {name} catches at {inwards:.2} mm and lets go at {outwards:.2} mm");
            assert!(outwards <= 2.2, "zoom {zoom}: {name} lets go at {outwards:.2} mm");
        };
        let at = vec2(231.0, 187.0);
        let way = vec2(0.8, 0.6);
        let is_at = move |p: Vec2| p.distance(at) < 0.02;
        let corner = [path(&[(at.x, at.y), (at.x + 80.0, at.y - 23.0), (at.x + 47.0, at.y + 61.0)], true)];
        say("a corner", reach(&corner, from, at, way, zoom, None, is_at));
        let across = [line((at.x - 60.0, at.y + 80.0), (at.x + 75.0, at.y - 100.0))];
        let side = (vec2(75.0, -100.0) - vec2(-60.0, 80.0)).normalized();
        say("a line", reach(&across, from, at, side.perp() * -1.0, zoom, None, move |p| side.cross(p - at).abs() < 0.02));
        let round = [circle((at.x + 40.0, at.y + 30.0), 50.0)];
        say("a circle", reach(&round, from, at, way, zoom, None, move |p| (p.distance(at + vec2(40.0, 30.0)) - 50.0).abs() < 0.02));
        let level = vec2(260.0, 100.0);
        say("level", reach(&[], from, level, vec2(0.0, 1.0), zoom, None, |p| (p.y - 100.0).abs() < 0.02));
        let step = 5.0 * MM;
        let point = vec2(17.0 * step, 11.0 * step);
        say("a point of the squares", reach(&[], from, point, way, zoom, Some(5.0), move |p| p.distance(point) < 0.02));
    }
}
