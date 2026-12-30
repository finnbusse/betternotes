//! Pages full of figures: what must not happen there, and how long it takes.

use super::kit::{self, *};
use crate::geom::{vec2, Vec2};
use crate::model::{Brush, Stroke};
use crate::shapes::{Around, Figure, Motion, Node, Pull};
use crate::testutil::{spent_ms, wavy_stroke, Rng};

/// A figure somewhere on a page, 15 to 60 mm large.
pub fn some_figure(rng: &mut Rng) -> Figure {
    let at = vec2(rng.range(80.0, 500.0), rng.range(80.0, 720.0));
    let size = rng.range(8.0, 30.0) * MM;
    let turn = if rng.unit() < 0.5 { 0.0 } else { rng.range(0.0, 6.28) };
    let on = |angle: f32, r: f32| at + vec2(size * r, 0.0).rotated(turn + angle);
    let closed = |nodes: Vec<Vec2>| Figure::Path { nodes: nodes.into_iter().map(Node::corner).collect(), closed: true, arrow: false };
    match (rng.unit() * 7.0) as usize {
        0 | 1 => Figure::Path { nodes: vec![Node::corner(on(0.0, 1.0)), Node::corner(on(3.14, 1.0))], closed: false, arrow: rng.unit() < 0.3 },
        2 => closed(vec![on(0.6, 1.0), on(2.54, 1.0), on(3.74, 1.0), on(5.68, 1.0)]),
        3 => closed((0..3).map(|i| on(i as f32 * 2.1 + rng.range(-0.5, 0.5), 1.0)).collect()),
        4 => {
            let round = if rng.unit() < 0.6 { 1.0 } else { rng.range(0.4, 0.8) };
            Figure::Ellipse { center: at, u: on(0.0, 1.0) - at, v: on(1.570_796_4, round) - at }
        }
        5 => Figure::Path { nodes: vec![Node::corner(on(0.0, 1.0)), Node::smooth(on(1.0, 1.0)), Node::corner(on(2.2, 1.0))], closed: false, arrow: false },
        _ => closed((0..5).map(|i| on(i as f32 * 1.2566, rng.range(0.6, 1.0))).collect()),
    }
}

pub fn some_page(figures: usize, rng: &mut Rng) -> Vec<Figure> {
    (0..figures).map(|_| some_figure(rng)).collect()
}

#[test]
fn a_new_figure_among_many_stays_what_and_where_it_is() {
    let mut rng = Rng(5);
    let (mut most, mut sum, mut n) = (0.0f32, 0.0, 0);
    // How far those went that are what they are by themselves.
    let mut led: Vec<f32> = Vec::new();
    for round in 0..6 {
        let page = some_page(200, &mut rng);
        let mut back: Vec<Figure> = page.iter().rev().cloned().collect();
        back.rotate_left(37);
        let (one, other) = (page_with(&page).view(), page_with(&back).view());
        for k in 0..40 {
            let zoom = [1.0, 2.0, 4.0][k % 3];
            let hand = hand(zoom, (round % 2 == 0).then_some(5.0), vec2(0.0, 0.0));
            let figure = some_figure(&mut rng);
            let settle = |view| {
                let mut pull = Pull::new(figure.clone(), Motion::Settle, Around::new(view, figure.area(), None, hand));
                pull.settle(0.15 * MM / zoom);
                pull
            };
            let (here, there) = (settle(&one), settle(&other));
            let off = apart(here.figure(), &figure);
            // What a hand can be off: a place by two millimetres, a form by a tenth of its size.
            let reach = 2.4 * MM / zoom + 0.1 * figure.area().width().hypot(figure.area().height());
            assert!(off <= reach, "{off} pt of {reach}: {figure:?} became {:?}", here.figure());
            assert!(apart(here.figure(), there.figure()) < 1e-3, "another order, another figure: {:?} {:?}", here.figure(), there.figure());
            assert_eq!(here.hints(), there.hints());
            let mut alone = Pull::new(figure.clone(), Motion::Settle, Around::nothing(kit::hand(zoom, None, vec2(0.0, 0.0))));
            alone.settle(0.15 * MM / zoom);
            if apart(alone.figure(), &figure) * zoom / MM < 0.3 {
                led.push(off * zoom / MM);
            }
            most = most.max(off * zoom / MM);
            sum += off * zoom / MM;
            n += 1;
        }
    }
    led.sort_by(f32::total_cmp);
    let far = led[led.len() - 1];
    println!("{} went only for what is around: {:.2} mm, 95 % {:.2}, at most {far:.2}", led.len(), led[led.len() / 2], led[led.len() * 95 / 100]);
    assert!(far < 3.0, "moved by {far:.2} mm for what is around");
    println!("moved by {:.2} mm, at most {most:.2}", sum / n as f32);
}

/// What a walk of a hand across a page has come to, in mm on the glass.
struct Walk {
    away: f32,
    jump: f32,
    caught: u32,
}

/// Leads `pull` slowly along a wavy way of 90 mm and looks where `at` is then.
fn walk(pull: &mut Pull, from: Vec2, at: impl Fn(&Figure) -> Vec2, zoom: f32, rng: &mut Rng) -> Walk {
    const STEP: f32 = 0.3;
    let (mut hand, mut way) = (from, rng.range(0.0, 6.28));
    let mut walk = Walk { away: 0.0, jump: 0.0, caught: 0 };
    let (first, mut last) = (pull.caught(), at(pull.figure()));
    for _ in 0..300 {
        way += rng.range(-0.2, 0.2);
        hand += vec2(STEP * MM / zoom, 0.0).rotated(way);
        pull.to(hand, true);
        let now = at(pull.figure());
        walk.away = walk.away.max(now.distance(hand) * zoom / MM);
        walk.jump = walk.jump.max(now.distance(last) * zoom / MM);
        last = now;
    }
    walk.caught = pull.caught() - first;
    walk
}

/// What is pulled stays in reach of the hand, and never jumps farther than from one side of the reach to a place
/// within it.
#[test]
fn what_is_pulled_stays_with_the_hand() {
    let mut rng = Rng(9);
    let (mut away, mut jump, mut caught) = (0.0f32, 0.0f32, 0);
    for round in 0..48 {
        let zoom = [1.0, 2.0, 4.0][round % 3];
        let page = page_with(&some_page([0, 30, 200][round / 3 % 3], &mut rng)).view();
        let figure = some_figure(&mut rng);
        let around = Around::new(&page, figure.area(), None, hand(zoom, (round % 2 == 0).then_some(5.0), vec2(0.0, 0.0)));
        let handles = figure.handles();
        let walk = if round % 4 == 0 {
            let from = figure.center();
            walk(&mut Pull::new(figure, Motion::Body, around), from, |f| f.center(), zoom, &mut rng)
        } else {
            let i = round % handles.len();
            walk(&mut Pull::new(figure, Motion::Handle(i), around), handles[i].at, |f| f.handles()[i].at, zoom, &mut rng)
        };
        assert!(walk.away < 2.2, "round {round}: {:.2} mm from the hand", walk.away);
        assert!(walk.jump < 3.2, "round {round}: a jump of {:.2} mm", walk.jump);
        // On 90 mm of way there may be much to catch, but nobody wants a tick at every millimetre.
        assert!(walk.caught <= 40, "round {round}: {} ticks", walk.caught);
        (away, jump, caught) = (away.max(walk.away), jump.max(walk.jump), caught.max(walk.caught));
    }
    println!("at most {away:.2} mm away, jumps of {jump:.2} mm, {caught} ticks");
}

/// While the hand rests and trembles by a tenth of a millimetre, something may catch or let go, but not again and
/// again.
#[test]
fn nothing_flickers() {
    let mut rng = Rng(21);
    let (mut once, rests) = (0, 240);
    for round in 0..rests {
        let zoom = [1.0, 2.0, 4.0][round % 3];
        let page = page_with(&some_page(60, &mut rng)).view();
        let figure = some_figure(&mut rng);
        let around = Around::new(&page, figure.area(), None, hand(zoom, (round % 2 == 0).then_some(5.0), vec2(0.0, 0.0)));
        let i = round % figure.handles().len();
        let from = figure.handles()[i].at;
        let mut pull = Pull::new(figure, Motion::Handle(i), around);
        let rest = from + vec2(rng.range(-30.0, 30.0), rng.range(-30.0, 30.0));
        for k in 0..20 {
            pull.to(from.lerp(rest, k as f32 / 19.0), true);
        }
        let mut jumps = 0;
        for _ in 0..60 {
            let before = pull.figure().handles()[i].at;
            pull.to(rest + vec2(normal(&mut rng), normal(&mut rng)) * (0.05 * MM / zoom), true);
            jumps += usize::from(pull.figure().handles()[i].at.distance(before) * zoom / MM > 0.4);
        }
        assert!(jumps <= 2, "round {round}: {jumps} jumps");
        once += usize::from(jumps > 0);
    }
    println!("in {once} of {rests} rests something caught or let go");
    assert!(once * 10 <= rests, "something caught or let go in {once} of {rests} rests");
}

/// How long it takes on a page that is as full as pages get: 3,000 strokes, one in ten a figure. The limits are for
/// one in twenty times, and far above what an idle machine takes: they catch what has become slow by its principle.
#[test]
fn it_is_fast() {
    const STEPS: usize = 20;
    let mut rng = Rng(3);
    let page = page_with(&some_page(300, &mut rng));
    for _ in 0..2700 {
        page.add_stroke(|id| Stroke::new(wavy_stroke(id, Brush::Ballpoint, rng.range(20.0, 500.0), rng.range(20.0, 780.0), 1.2)));
    }
    let view = page.view();
    let each = |times: usize, work: &mut dyn FnMut()| {
        let begin = spent_ms();
        (0..times).for_each(|_| work());
        (spent_ms() - begin) / times as f64
    };
    for zoom in [1.0, 2.0] {
        let hand = hand(zoom, Some(5.0), vec2(0.0, 0.0));
        let (mut look, mut settle, mut to) = (Vec::new(), Vec::new(), Vec::new());
        for (k, figure) in some_page(60, &mut rng).into_iter().enumerate() {
            look.push(each(20, &mut || drop(Around::new(&view, figure.area(), None, hand))));
            let around = Around::new(&view, figure.area(), None, hand);
            let pull = Pull::new(figure.clone(), Motion::Settle, around.clone());
            settle.push(each(10, &mut || pull.clone().settle(1.0)));
            let i = k % figure.handles().len();
            let from = figure.handles()[i].at;
            let pull = Pull::new(figure, Motion::Handle(i), around);
            let mut follow = || {
                let mut pull = pull.clone();
                (0..STEPS).for_each(|step| pull.to(from + vec2(1.4, 1.1) * step as f32, true));
            };
            to.push(each(5, &mut follow) / STEPS as f64);
        }
        for (name, times, limit) in [("Around::new", &mut look, 2.0), ("settle", &mut settle, 4.0), ("to", &mut to, 0.6)] {
            times.sort_by(f64::total_cmp);
            let (median, often) = (times[times.len() / 2], times[times.len() * 95 / 100]);
            println!("zoom {zoom} {name:12} median {median:.3} ms, 95 % {often:.3}, most {:.3}", times[times.len() - 1]);
            assert!(often < 4.0 * limit, "zoom {zoom}: {name} takes {often:.3} ms");
        }
    }
}
