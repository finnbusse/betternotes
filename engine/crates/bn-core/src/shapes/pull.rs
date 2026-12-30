//! A figure that follows a hand: while the pen that has drawn it is still down, spanned by the shape tool, and
//! when it is changed later.
//!
//! Every motion is a few numbers of the figure as a function of where the hand is. The figure is always built from
//! where the hand is, never from where it was shown, so nothing drifts and what is held can be left.

use std::f64::consts::{FRAC_1_SQRT_2, PI, TAU};

use super::around::Around;
use super::figure::{Figure, Motion, Node};
use super::relate::{is_finite, numbers, with_numbers, Choice, Form, Freedom, Held, Hint, Place, Question, Steadiness, MOST_DRAWN, MOST_NUMBERS};
use crate::geom::{dvec2, DVec2, Vec2};

/// A figure is not turned before the hand has gone this far around it (4°).
const TURN_DEAD_ZONE: f64 = 0.07;
/// Nearer to the point it turns about than this (pt) the hand has no direction.
const MIN_ARM: f64 = 0.5;
/// How much smaller and larger a figure becomes at most while it follows the pen.
const SCALE_RANGE: (f64, f64) = (0.05, 50.0);
/// The end of a line that has been given its place is back under the pen when the pen has gone this many times as
/// far as the place was away.
const BACK_UNDER_PEN: f64 = 4.0;
/// So many hints are read at a glance.
const HINTS: usize = 3;

/// A figure being moved by a hand, with memory of what it holds.
#[derive(Clone, Debug)]
pub struct Pull {
    /// The figure as the gesture found it, or as it was given its place, and its numbers.
    base: Figure,
    home: Vec<DVec2>,
    form: Form,
    motion: Motion,
    around: Around,
    figure: Figure,
    /// The numbers of `figure`.
    shown: Vec<DVec2>,
    /// All relations that hold it.
    held: Vec<Held>,
    hints: Vec<Hint>,
    caught: u32,
}

impl Pull {
    /// Takes hold of `figure`.
    pub fn new(figure: Figure, motion: Motion, around: Around) -> Pull {
        let (home, form) = (numbers(&figure), Form::of(&figure));
        let mut pull = Pull { base: figure.clone(), shown: home.clone(), home, form, motion, around, figure, held: Vec::new(), hints: Vec::new(), caught: 0 };
        if let Motion::Span { from } = motion {
            pull.motion = Motion::Span { from: pull.first_point(from) };
        }
        pull
    }

    /// Right after recognition: gives the whole figure its place among what is around it, whatever the motion is.
    /// `rough`: how far (pt) the drawn line was off its clean form, 0 when unknown.
    pub fn settle(&mut self, rough: f32) {
        if self.home.len() > MOST_DRAWN {
            return;
        }
        let rough = if rough.is_finite() { f64::from(rough.max(0.0)) } else { 0.0 };
        let steadiness = Steadiness::drawing(self.glass(), self.form.size(&self.home), rough);
        // An axis of an ellipse moves its line on average by this share of what the centre does.
        let weights: Vec<f64> = (0..self.home.len()).map(|i| if self.form.is_ellipse && i > 0 { FRAC_1_SQRT_2 } else { 1.0 }).collect();
        let home = self.home.clone();
        if let Some(choice) = self.ask(Freedom::All(&weights), steadiness, &home, DVec2::default(), false) {
            self.show(choice);
            (self.base, self.home) = (self.figure.clone(), self.shown.clone());
        }
    }

    /// Follows the hand to `hand`. `slow`: it is slow enough for something to catch. What holds the figure already
    /// does so at any speed, as far as it reaches.
    pub fn to(&mut self, hand: Vec2, slow: bool) {
        let at = DVec2::from(hand);
        let (base, home, form, motion) = (self.base.clone(), self.home.clone(), self.form.clone(), self.motion);
        let place = |at: DVec2| placed(&base, &form, &home, &motion, at);
        let Some(raw) = place(at).filter(|numbers| is_finite(numbers)) else { return };
        match self.ask(Freedom::Hand(&place), Steadiness::placing(self.glass()), &raw, at, !slow) {
            Some(choice) => self.show(choice),
            None => self.go(hand),
        }
    }

    /// Puts the figure where `hand` says, and nothing catches it.
    pub fn go(&mut self, hand: Vec2) {
        let numbers = placed(&self.base, &self.form, &self.home, &self.motion, hand.into());
        if let Some(numbers) = numbers.filter(|numbers| is_finite(numbers)) {
            self.show(Choice { numbers, held: Vec::new() });
        }
    }

    fn glass(&self) -> f64 {
        f64::from(self.around.hand().glass_mm_per_pt)
    }

    /// Where the first point of a spanned figure is, when the hand has come down at `from`.
    fn first_point(&self, from: Vec2) -> Vec2 {
        let mut point = Pull::new(Figure::Path { nodes: vec![Node::corner(from)], closed: false, arrow: false }, Motion::Handle(0), self.around.clone());
        point.to(from, true);
        point.shown[0].rounded()
    }

    /// What the figure with the numbers `raw` was meant to be.
    fn ask(&self, freedom: Freedom, steadiness: Steadiness, raw: &[DVec2], hand: DVec2, only_held: bool) -> Option<Choice> {
        if raw.is_empty() || raw.len() > MOST_NUMBERS || !steadiness.is_sound() {
            return None;
        }
        let (lines, points) = self.form.outline(raw, u64::MAX);
        let near = self.around.near(&lines, &points);
        let catches = self.around.hand().catches;
        let question = Question { form: &self.form, near: &near, freedom, steadiness, catches, held: &self.held, only_held };
        question.answer(raw, hand, &self.shown)
    }

    /// Shows what has been chosen, and remembers what holds it.
    fn show(&mut self, choice: Choice) {
        self.figure = with_numbers(&self.base, &choice.numbers);
        self.shown = choice.numbers;
        self.caught += u32::from(choice.held.iter().any(|held| held.is_new));
        self.hints.clear();
        let same = 0.05 / self.around.hand().glass_mm_per_pt;
        for hint in choice.held.iter().filter_map(|held| held.hint) {
            let is_there = |other: &Hint| other.from.distance(hint.from) <= same && other.to.distance(hint.to) <= same;
            if self.hints.len() < HINTS && !self.hints.iter().any(is_there) {
                self.hints.push(hint);
            }
        }
        self.held = choice.held;
    }

    /// The figure as it is now.
    pub fn figure(&self) -> &Figure {
        &self.figure
    }

    /// What holds it, strongest first.
    pub fn hints(&self) -> &[Hint] {
        &self.hints
    }

    /// A number that changes whenever something new has caught.
    pub fn caught(&self) -> u32 {
        self.caught
    }
}

/// The numbers of `base`, which are `home`, as `motion` changes them when the hand is at `hand`. `None` when that
/// says nothing.
fn placed(base: &Figure, form: &Form, home: &[DVec2], motion: &Motion, hand: DVec2) -> Option<Vec<DVec2>> {
    let moved = |i: usize, to: DVec2| {
        let mut numbers = home.to_vec();
        *numbers.get_mut(i)? = to;
        Some(numbers)
    };
    match *motion {
        Motion::Settle => None,
        Motion::Body => {
            let by = hand - DVec2::from(base.center());
            // The axes of an ellipse go nowhere.
            let last = if form.is_ellipse { 1 } else { home.len() };
            Some(home.iter().enumerate().map(|(i, p)| if i < last { *p + by } else { *p }).collect())
        }
        Motion::Follow { anchor } if !form.is_closed => {
            let last = home.len().checked_sub(1).filter(|last| *last > 0)?;
            let (gone, off) = (hand - DVec2::from(anchor), home[last] - DVec2::from(anchor));
            // Without a kink, also where the pen rests: relations are looked for along this.
            let back = gone.dot(gone) / (BACK_UNDER_PEN.powi(2) * off.dot(off)).max(1e-12);
            let to = hand + off * (1.0 - back).max(0.0).powi(2);
            (to.distance(home[last - 1]) >= 2.0 * MIN_ARM).then(|| moved(last, to)).flatten()
        }
        Motion::Follow { anchor } => {
            let center = DVec2::from(base.center());
            let (from, to) = (DVec2::from(anchor) - center, hand - center);
            if from.length() < 4.0 * MIN_ARM || to.length() < MIN_ARM {
                return None;
            }
            let scale = (to.length() / from.length()).clamp(SCALE_RANGE.0, SCALE_RANGE.1);
            let turn = (to.y.atan2(to.x) - from.y.atan2(from.x) + PI).rem_euclid(TAU) - PI;
            let (sin, cos) = (turn.signum() * (turn.abs() - TURN_DEAD_ZONE).max(0.0)).sin_cos();
            let turned = |p: DVec2| (p * cos + p.perp() * sin) * scale;
            let about = |(i, p): (usize, &DVec2)| if form.is_ellipse && i > 0 { turned(*p) } else { center + turned(*p - center) };
            Some(home.iter().enumerate().map(about).collect())
        }
        Motion::Span { from } => Some(spanned(form, home, from.into(), hand)),
        Motion::Handle(i) if form.is_ellipse => {
            let (center, u, v) = (home[0], home[1], home[2]);
            let arm = if i < 2 { hand - center } else { center - hand };
            if i > 3 || arm.length() < MIN_ARM {
                return None;
            }
            // The other axis keeps its length and stays square to this one.
            let beside = |other: DVec2, pulled: DVec2| arm.perp() * (other.length() / arm.length() * pulled.cross(other).signum());
            Some(if i % 2 == 0 { vec![center, arm, beside(v, u)] } else { vec![center, beside(u, v), arm] })
        }
        Motion::Handle(i) if base.has_right_angles() => {
            // The corner opposite stays, and so do the directions of all sides.
            let at = |by: usize| home[(i + by) % home.len()];
            let (across, side) = (at(2), at(1) - at(2));
            let one = across + side * ((hand - across).dot(side) / side.dot(side));
            let mut corners = vec![hand, one, across, hand + across - one];
            corners.rotate_right(i % home.len());
            Some(corners)
        }
        Motion::Handle(i) => moved(i, hand),
    }
}

/// The numbers `base` of a figure stretched between two points. A line begins at `from` and ends at
/// `to`; anything closed stays upright and fills the box between them.
fn spanned(form: &Form, base: &[DVec2], from: DVec2, to: DVec2) -> Vec<DVec2> {
    let places: Vec<DVec2> = if form.is_ellipse { (0..4).map(|i| form.point(Place::Tip(i), base)).collect() } else { base.to_vec() };
    let least = |of: fn(&DVec2) -> f64| places.iter().map(of).fold(f64::INFINITY, f64::min);
    let most = |of: fn(&DVec2) -> f64| places.iter().map(of).fold(f64::NEG_INFINITY, f64::max);
    let (low, high) = (dvec2(least(|p| p.x), least(|p| p.y)), dvec2(most(|p| p.x), most(|p| p.y)));
    let (start, end) = if form.is_closed { (dvec2(from.x.min(to.x), from.y.min(to.y)), dvec2(from.x.max(to.x), from.y.max(to.y))) } else { (from, to) };
    // Exact at both ends.
    let along = |v: f64, (low, high): (f64, f64), (start, end): (f64, f64)| {
        let t = if high > low { (v - low) / (high - low) } else { 0.0 };
        if t >= 1.0 { end } else { start + (end - start) * t }
    };
    let map = |p: DVec2| dvec2(along(p.x, (low.x, high.x), (start.x, end.x)), along(p.y, (low.y, high.y), (start.y, end.y)));
    if form.is_ellipse {
        let center = map(base[0]);
        return vec![center, map(base[0] + base[1]) - center, map(base[0] + base[2]) - center];
    }
    base.iter().copied().map(map).collect()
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
    use crate::geom::vec2;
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
        let top = |square: &Pull| (places(square)[1] - places(square)[0]).angle();
        square.go(vec2(0.0, 10.0)); // a quarter turn minus the dead zone
        assert!((top(&square) - (FRAC_PI_2 - TURN_DEAD_ZONE as f32)).abs() < 1e-3);
        square.to(vec2(0.0, 10.0), true); // that is nearly upright
        assert!((top(&square) - FRAC_PI_2).abs() < 1e-4);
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
