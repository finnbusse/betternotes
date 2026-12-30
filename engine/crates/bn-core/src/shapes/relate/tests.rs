//! Whether the relations do what a hand has meant: scenes drawn with the noise of a hand, as large as a hand or as
//! the glass, anywhere and turned anyhow.

mod clutter;
mod hands;
mod kit;
mod reach;
mod scenes;
mod squares;

use std::collections::BTreeMap;

use crate::geom::{vec2, Affine};
use crate::shapes::Figure;
use crate::testutil::Rng;
use kit::{apart, normal, MM};

/// What nobody sees, in pt.
const SEEN: f32 = 0.02;

/// Every scene comes out as it was meant, except where a hand is so far off that something else is as likely.
#[test]
fn what_a_hand_means_comes_true() {
    for scene in scenes::scenes() {
        let mut rng = Rng(77);
        let (mut right, times) = (0, 200);
        let mut wrong = BTreeMap::new();
        for _ in 0..times {
            let cast = scene.cast(&mut rng);
            let played = scene.play(&cast, &mut rng);
            right += usize::from(played.is_right());
            played.offs.iter().filter(|(_, off)| *off >= SEEN).for_each(|(name, _)| *wrong.entry(*name).or_insert(0) += 1);
        }
        println!("{:40} {:5.1} %  {wrong:?}", scene.name, 100.0 * right as f32 / times as f32);
        assert!(right * 10 >= times * 9, "{}: {right} of {times}, wrong: {wrong:?}", scene.name);
    }
}

/// The pen is still down when a figure has got its place. As long as it rests, the figure stays there.
#[test]
fn what_has_come_true_stays_while_the_pen_rests() {
    for scene in scenes::scenes() {
        let mut rng = Rng(5);
        let (mut left, mut times) = (0, 0);
        let mut wrong = BTreeMap::new();
        for _ in 0..60 {
            let cast = scene.cast(&mut rng);
            let mut played = scene.play(&cast, &mut rng);
            if !played.is_right() {
                continue;
            }
            times += 1;
            let pen = played.drawn.handles().last().unwrap().at;
            for _ in 0..40 {
                played.got.to(pen + vec2(normal(&mut rng), normal(&mut rng)) * (0.05 * MM / cast.zoom), true);
            }
            let off: Vec<&str> = scene.must.iter().filter(|(_, off)| off(played.got.figure(), &played.page) >= SEEN).map(|(name, _)| *name).collect();
            left += usize::from(!off.is_empty());
            off.into_iter().for_each(|name| *wrong.entry(name).or_insert(0) += 1);
        }
        println!("{:40} {left} of {times} left it {wrong:?}", scene.name);
        assert!(left * 20 <= times, "{}: {left} of {times} went away again: {wrong:?}", scene.name);
    }
}

/// The same figures next to the same page, but clearly beside everything they could have to do with it: each is only
/// what it is by itself.
#[test]
fn what_is_clearly_off_catches_nothing() {
    let mut scenes_placed = 0;
    for scene in scenes::scenes().into_iter().filter(|scene| !scene.page.is_empty() && scene.squares.is_none()) {
        let mut rng = Rng(15);
        let (mut alone, mut times, mut most) = (0, 0, 0.0f32);
        for _ in 0..100 {
            let cast = scene.cast(&mut rng);
            let to = scene.placing(&cast);
            let page: Vec<Figure> = scene.page.iter().map(|figure| figure.transformed(&to)).collect();
            let meant = scene.meant.transformed(&to);
            let mut all = page.clone();
            all.extend(kit::crossings(&page));
            let mut somewhere = || {
                let away = vec2(rng.range(3.0, 60.0) * MM / cast.zoom, 0.0).rotated(rng.range(0.0, 6.28));
                let off = Affine::scale_rotate_about(meant.center(), rng.range(0.7, 1.4), rng.range(0.2, 0.6)).then(&Affine::translation(away.x, away.y));
                kit::drawn(&meant.transformed(&off), &cast, &mut rng)
            };
            let Some(drawn) = (0..2000).map(|_| somewhere()).find(|drawn| all.iter().all(|other| kit::is_clear(drawn, other, 3.0 * MM / cast.zoom, 0.14))) else {
                continue;
            };
            let (hand, rough) = (kit::hand(cast.zoom, None, vec2(0.0, 0.0)), 0.15 * MM / cast.zoom);
            let (here, elsewhere) = (kit::settled(&page, &drawn, hand, rough), kit::settled(&[], &drawn, hand, rough));
            let off = apart(here.figure(), elsewhere.figure()).min(apart(here.figure(), &drawn));
            times += 1;
            alone += usize::from(off < SEEN);
            most = most.max(off * cast.zoom / MM);
        }
        println!("{:40} {alone} of {times} as on an empty page, else {most:.2} mm off at most", scene.name);
        assert!(alone * 10 >= times * 9, "{}: {alone} of {times}", scene.name);
        // Some have so many sides that some of them are always alike.
        scenes_placed += usize::from(times >= 50);
    }
    assert!(scenes_placed >= 12, "only {scenes_placed} scenes have a place that is clearly off");
}
