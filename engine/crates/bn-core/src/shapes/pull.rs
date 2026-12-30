//! A figure that follows a hand: while the pen that has drawn it is still down, spanned by the shape tool, and
//! when it is changed later.

use std::f32::consts::{PI, TAU};

use super::around::Around;
use super::figure::{main_axes, Figure, Motion, Node};
use super::relate::Hint;
use crate::geom::{vec2, Affine, Rect, Vec2};

/// Directions a line catches in while its end follows the pen (15°), and how close it must be (4°).
const LINE_STEP: f32 = TAU / 24.0;
const LINE_RANGE: f32 = 0.07;
/// A figure is not turned before the hand has gone this far around it (4°).
const TURN_DEAD_ZONE: f32 = 0.07;
/// How much smaller and larger a figure becomes at most while it follows the pen.
const SCALE_RANGE: (f32, f32) = (0.05, 50.0);
/// Nearer to the point it turns about than this (pt) the hand has no direction.
const MIN_ARM: f32 = 0.5;

/// A figure being moved by a hand, with memory of what it holds.
#[derive(Clone, Debug)]
pub struct Pull {
    /// The figure as the gesture found it.
    base: Figure,
    motion: Motion,
    around: Around,
    figure: Figure,
    /// The direction the line has caught in, in steps.
    held: Option<i32>,
    caught: u32,
}

impl Pull {
    /// Takes hold of `figure`.
    pub fn new(figure: Figure, motion: Motion, around: Around) -> Pull {
        Pull { base: figure.clone(), motion, around, figure, held: None, caught: 0 }
    }

    /// Right after recognition: gives the whole figure its place among what is around it, whatever the motion is.
    /// `rough`: how far (pt) the drawn line was off its clean form, 0 when unknown.
    pub fn settle(&mut self, _rough: f32) {}

    /// Follows the hand to `hand`. `slow`: it is slow enough for something to catch.
    pub fn to(&mut self, hand: Vec2, _slow: bool) {
        self.go(hand);
        self.catch_direction();
    }

    /// Puts the figure where `hand` says, and nothing catches it.
    pub fn go(&mut self, hand: Vec2) {
        let figure = placed(&self.base, &self.motion, hand).filter(|figure| hand.is_finite() && figure.is_finite());
        if let Some(figure) = figure {
            (self.figure, self.held) = (figure, None);
        }
    }

    /// A single line whose end follows the pen catches at multiples of 15°.
    fn catch_direction(&mut self) {
        let (Motion::Follow { .. } | Motion::Span { .. }, true) = (self.motion, self.around.hand().catches) else { return };
        let Figure::Path { nodes, closed: false, .. } = &mut self.figure else { return };
        let (Motion::Follow { .. }, [start, end]) = (self.motion, nodes.as_mut_slice()) else { return };
        let way = end.at - start.at;
        let step = (way.angle() / LINE_STEP).round();
        if (way.angle() - step * LINE_STEP).abs() <= LINE_RANGE {
            let direction = vec2(1.0, 0.0).rotated(step * LINE_STEP);
            end.at = start.at + direction * way.dot(direction);
            self.caught += u32::from(self.held != Some(step as i32));
            self.held = Some(step as i32);
        }
    }

    /// The figure as it is now.
    pub fn figure(&self) -> &Figure {
        &self.figure
    }

    /// What holds it, strongest first.
    pub fn hints(&self) -> &[Hint] {
        &[]
    }

    /// A number that changes whenever something new has caught.
    pub fn caught(&self) -> u32 {
        self.caught
    }
}

/// `base` as `motion` changes it when the hand is at `hand`. `None` when that says nothing.
fn placed(base: &Figure, motion: &Motion, hand: Vec2) -> Option<Figure> {
    match (*motion, base) {
        (Motion::Settle, _) => None,
        (Motion::Body, _) => {
            let by = hand - base.center();
            Some(base.transformed(&Affine::translation(by.x, by.y)))
        }
        (Motion::Span { from }, _) => Some(spanned(base, from, hand)),
        (Motion::Follow { .. }, Figure::Path { nodes, closed: false, .. }) => {
            let start = nodes.get(nodes.len().checked_sub(2)?)?.at;
            (hand.distance(start) >= 2.0 * MIN_ARM).then(|| with_node(base, nodes.len() - 1, hand))
        }
        (Motion::Follow { anchor }, _) => {
            let center = base.center();
            let (from, to) = (anchor - center, hand - center);
            if from.length() < 4.0 * MIN_ARM || to.length() < MIN_ARM {
                return None;
            }
            let scale = (to.length() / from.length()).clamp(SCALE_RANGE.0, SCALE_RANGE.1);
            let turn = (to.angle() - from.angle() + PI).rem_euclid(TAU) - PI;
            let turn = turn.signum() * (turn.abs() - TURN_DEAD_ZONE).max(0.0);
            Some(base.transformed(&Affine::scale_rotate_about(center, scale, turn)))
        }
        (Motion::Handle(i), Figure::Ellipse { center, u, v }) => {
            let (u, v) = main_axes(*u, *v);
            let arm = if i < 2 { hand - *center } else { *center - hand };
            if arm.length() < MIN_ARM {
                return None;
            }
            // The other axis keeps its length and stays square to this one.
            let beside = |other: Vec2, pulled: Vec2| arm.normalized().perp() * (other.length() * pulled.cross(other).signum());
            let (u, v) = if i % 2 == 0 { (arm, beside(v, u)) } else { (beside(u, v), arm) };
            Some(Figure::Ellipse { center: *center, u, v })
        }
        (Motion::Handle(i), Figure::Path { nodes, arrow, .. }) if base.has_right_angles() => {
            // The corner opposite stays, and so do the directions of all sides.
            let at = |by: usize| nodes[(i + by) % nodes.len()].at;
            let (across, side) = (at(2), at(1) - at(2));
            let one = across + side * ((hand - across).dot(side) / side.length_sq());
            let mut corners = [hand, one, across, hand + across - one].map(Node::corner);
            corners.rotate_right(i % nodes.len());
            Some(Figure::Path { nodes: corners.to_vec(), closed: true, arrow: *arrow })
        }
        (Motion::Handle(i), Figure::Path { nodes, .. }) => (i < nodes.len()).then(|| with_node(base, i, hand)),
    }
}

/// The path `base` with its node `i` at `at`.
fn with_node(base: &Figure, i: usize, at: Vec2) -> Figure {
    let mut figure = base.clone();
    if let Figure::Path { nodes, .. } = &mut figure {
        nodes[i].at = at;
    }
    figure
}

/// `base` stretched between two points: a line begins at `from` and ends at `to`, anything closed fills the box between them.
fn spanned(base: &Figure, from: Vec2, to: Vec2) -> Figure {
    let (own, mut area) = (base.area(), Rect::from_corners(from, to));
    if !base.is_closed() {
        area = Rect { l: from.x, t: from.y, r: to.x, b: to.y };
    }
    let scale = |size: f32, own: f32| if own > 0.0 { size / own } else { 0.0 };
    let (a, d) = (scale(area.r - area.l, own.width()), scale(area.b - area.t, own.height()));
    let map = Affine { a, b: 0.0, c: 0.0, d, tx: area.l - a * own.l, ty: area.t - d * own.t };
    match base {
        Figure::Path { nodes, closed, arrow } => {
            // Exact at the far edges, too.
            let place = |p: Vec2| {
                let mapped = map.apply(p);
                vec2(if p.x == own.r { area.r } else { mapped.x }, if p.y == own.b { area.b } else { mapped.y })
            };
            Figure::Path { nodes: nodes.iter().map(|node| Node { at: place(node.at), ..*node }).collect(), closed: *closed, arrow: *arrow }
        }
        Figure::Ellipse { u, v, .. } => Figure::Ellipse { center: area.center(), u: vec2(a * u.x, d * u.y), v: vec2(a * v.x, d * v.y) },
    }
}

/// Tells whether a hand is slow enough for something to catch.
#[derive(Clone, Debug)]
pub struct Pace {
    glass_mm_per_pt: f32,
    last: Option<(Vec2, f32)>,
    /// Millimetres on the glass per millisecond, smoothed.
    speed: f32,
}

impl Pace {
    /// A hand that goes slower than this (mm/ms) means where it is.
    const SLOW: f32 = 0.03;
    /// Time (ms) after which an earlier speed counts for a third.
    const MEMORY: f32 = 40.0;

    /// A hand on a page of the given size on the glass, at rest.
    pub fn new(glass_mm_per_pt: f32) -> Pace {
        Pace { glass_mm_per_pt, last: None, speed: 0.0 }
    }

    /// The hand is at `at` at the time `time_ms`: whether it is slow now.
    pub fn is_slow(&mut self, at: Vec2, time_ms: f32) -> bool {
        if !(at.is_finite() && time_ms.is_finite()) {
            return false;
        }
        if let Some((last, time)) = self.last.filter(|(_, time)| time_ms > *time) {
            let gone = time_ms - time;
            let speed = last.distance(at) * self.glass_mm_per_pt / gone;
            self.speed += (speed - self.speed) * (1.0 - (-gone / Pace::MEMORY).exp());
        }
        self.last = Some((at, time_ms));
        self.speed < Pace::SLOW
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::{ShapeKind, ShapeMeta};
    use crate::shapes::{line_shape, spanned_shape, Hand, SNAP_CATCHES};
    use std::f32::consts::FRAC_PI_2;

    fn pull(shape: &ShapeMeta, motion: Motion) -> Pull {
        Pull::new(Figure::from_shape(shape).expect("figure"), motion, Around::nothing(Hand::new(0.35, None, SNAP_CATCHES)))
    }

    fn places(pull: &Pull) -> Vec<Vec2> {
        match pull.figure() {
            Figure::Path { nodes, .. } => nodes.iter().map(|node| node.at).collect(),
            Figure::Ellipse { center, u, v } => vec![*center, *center + *u, *center + *v],
        }
    }

    fn close(a: Vec2, b: Vec2) -> bool {
        a.distance(b) < 1e-3
    }

    #[test]
    fn line_follows_the_pen_with_gentle_snapping() {
        let mut line = pull(&line_shape(ShapeKind::Line, vec2(0.0, 0.0), vec2(50.0, 5.0)), Motion::Follow { anchor: vec2(50.0, 5.0) });
        line.to(vec2(100.0, 3.0), true); // 1.7° from horizontal: snaps
        assert!(close(places(&line)[1], vec2(100.0, 0.0)), "{:?}", places(&line));
        assert_eq!(line.caught(), 1);
        line.to(vec2(100.0, 14.0), true); // 8°: between snap directions, follows freely
        assert_eq!(places(&line), [vec2(0.0, 0.0), vec2(100.0, 14.0)]);
        line.to(vec2(71.0, 70.0), true); // close to 45°
        let end = places(&line)[1];
        assert!((end.x - end.y).abs() < 1e-3 && (end.x - 70.5).abs() < 0.1);
        line.to(vec2(0.2, 0.2), true); // too close to the start: ignored
        assert_eq!(places(&line)[1], end);
        line.go(vec2(100.0, 3.0));
        assert_eq!(places(&line)[1], vec2(100.0, 3.0), "nothing catches");
    }

    #[test]
    fn closed_figures_scale_and_turn_about_their_centre() {
        let square = spanned_shape(ShapeKind::Rectangle, vec2(-10.0, -10.0), vec2(10.0, 10.0));
        let mut square = pull(&square, Motion::Follow { anchor: vec2(10.0, 0.0) });
        square.to(vec2(20.0, 0.0), true);
        assert!(close(places(&square)[0], vec2(-20.0, -20.0)), "twice the size");
        square.to(vec2(20.0, 1.0), true); // 2.9°: within the dead zone, no rotation
        assert!((places(&square)[0].y - places(&square)[1].y).abs() < 1e-3);
        square.to(vec2(0.0, 10.0), true); // a quarter turn minus the dead zone
        let top = places(&square)[1] - places(&square)[0];
        assert!((top.angle() - (FRAC_PI_2 - TURN_DEAD_ZONE)).abs() < 1e-3);
        square.to(vec2(f32::NAN, 0.0), true);
        square.to(vec2(0.1, 0.1), true); // at the centre: ignored
        assert!((places(&square)[1] - places(&square)[0]).length() > 19.0);

        let ellipse = spanned_shape(ShapeKind::Ellipse, vec2(0.0, 0.0), vec2(40.0, 20.0));
        let mut ellipse = pull(&ellipse, Motion::Follow { anchor: vec2(40.0, 10.0) });
        ellipse.to(vec2(30.0, 10.0), true);
        assert!(close(places(&ellipse)[0], vec2(20.0, 10.0)) && close(places(&ellipse)[1], vec2(30.0, 10.0)));
    }

    #[test]
    fn a_handle_goes_with_the_hand_and_the_figure_stays_what_it_is() {
        let rectangle = spanned_shape(ShapeKind::Rectangle, vec2(0.0, 0.0), vec2(40.0, 20.0));
        for i in 0..4 {
            let mut pull = pull(&rectangle, Motion::Handle(i));
            pull.to(vec2(55.0, 33.0), false);
            let now = places(&pull);
            assert!(pull.figure().has_right_angles() && close(now[i], vec2(55.0, 33.0)), "{now:?}");
            assert!(close(now[(i + 2) % 4], rectangle.points[(i + 2) % 4]), "{now:?}");
        }
        let ellipse = spanned_shape(ShapeKind::Ellipse, vec2(0.0, 0.0), vec2(40.0, 20.0));
        for (i, to) in [vec2(50.0, 10.0), vec2(20.0, 40.0), vec2(-30.0, 10.0), vec2(20.0, -9.0)].into_iter().enumerate() {
            let mut pull = pull(&ellipse, Motion::Handle(i));
            pull.to(to, false);
            let handles = pull.figure().handles();
            assert!(close(handles[i].at, to) && close(pull.figure().center(), vec2(20.0, 10.0)), "{handles:?}");
            assert!(close(handles[(i + 1) % 4].at, pull.base.handles()[(i + 1) % 4].at), "{handles:?}");
        }
        let triangle = spanned_shape(ShapeKind::Triangle, vec2(0.0, 0.0), vec2(40.0, 20.0));
        let mut one = pull(&triangle, Motion::Handle(1));
        one.to(vec2(7.0, 9.0), true);
        assert_eq!(places(&one), [triangle.points[0], vec2(7.0, 9.0), triangle.points[2]]);
        let mut all = pull(&triangle, Motion::Body);
        all.to(pull(&triangle, Motion::Body).figure().center() + vec2(3.0, 4.0), true);
        assert!(places(&all).iter().zip(&triangle.points).all(|(a, b)| close(*a, *b + vec2(3.0, 4.0))));
        let mut none = pull(&triangle, Motion::Handle(3));
        none.to(vec2(7.0, 9.0), true);
        assert_eq!(places(&none), triangle.points);
    }

    #[test]
    fn a_spanned_figure_lies_between_two_points() {
        for kind in [ShapeKind::Line, ShapeKind::Arrow, ShapeKind::Rectangle, ShapeKind::Ellipse, ShapeKind::Triangle, ShapeKind::Polygon] {
            let unit = spanned_shape(kind, vec2(0.0, 0.0), vec2(1.0, 1.0));
            for (from, to) in [(vec2(10.0, 20.0), vec2(90.0, 50.0)), (vec2(90.3, 50.0), vec2(10.0, 20.7)), (vec2(5.0, 5.0), vec2(5.0, 5.0))] {
                let mut pull = pull(&unit, Motion::Span { from });
                pull.to(to, true);
                let expected = Figure::from_shape(&spanned_shape(kind, from, to)).expect("figure");
                let (a, b) = (pull.figure().handles(), expected.handles());
                assert!(a.iter().zip(&b).all(|(a, b)| close(a.at, b.at)), "{kind:?}: {a:?} {b:?}");
            }
        }
    }

    #[test]
    fn a_hand_is_slow_when_it_rests() {
        let mut pace = Pace::new(0.35);
        assert!(pace.is_slow(vec2(0.0, 0.0), 0.0));
        let fast = (1..30).filter(|i| pace.is_slow(vec2(4.0 * *i as f32, 0.0), 8.0 * *i as f32)).count();
        assert!(fast <= 1, "0.17 mm/ms is fast: {fast}");
        assert!((30..60).any(|i| pace.is_slow(vec2(116.0, 0.0), 8.0 * i as f32)));
        assert!(!pace.is_slow(vec2(116.0, 0.0), f32::NAN));
    }
}
