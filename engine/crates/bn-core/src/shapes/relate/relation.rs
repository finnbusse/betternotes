//! The few relations there are between features, each as how far (pt) a figure is off it.

use std::f64::consts::PI;

use super::form::{Form, Line, Place, Round};
use crate::geom::{dvec2, DVec2};

/// A feature of the figure itself, by its number, or one that is there already.
#[derive(Clone, Copy, Debug, PartialEq)]
pub(crate) enum Of<P, T> {
    Own(P),
    There(T),
}

pub(crate) type Point = Of<Place, DVec2>;
pub(crate) type Straight = Of<usize, Line>;
pub(crate) type Bent = Of<usize, Round>;

/// Something that can be as large as something else.
#[derive(Clone, Copy, Debug, PartialEq)]
pub(crate) enum Size {
    Length(Straight),
    Radius(Bent),
    /// A half axis of an ellipse.
    Arm(usize),
    /// The angle at the end of an edge of the figure, times the length `arm`.
    Angle { edge: usize, arm: f64 },
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub(crate) enum Relation {
    Same(Point, Point),
    OnLine(Point, Straight),
    OnRound(Point, Bent),
    /// `side`: on which side of the line the centre is, 1 or -1.
    Touches { line: Straight, round: Bent, side: f64 },
    /// Two circles touch, `side` 1 from outside, -1 when `one` is inside of `other`, 0 the other way round.
    Meet { one: Bent, other: Bent, side: i8 },
    /// The line runs at `turn` degrees to the other one, or to the paper. `arm` makes a length of an angle.
    Turned { line: Straight, to: Option<Straight>, turn: f64, arm: f64 },
    /// A line goes on where a round ends, or touches it with its end.
    Leaves { line: usize, round: Bent, at: Place, arm: f64 },
    Alike(Size, Size),
    /// A size is so many times `step`.
    Counted { size: Size, times: f64, step: f64 },
    /// The two axes of an ellipse are square to each other: what they are drawn as.
    Axes,
    /// They are of the same length: a circle.
    Even,
}

/// What a relation is about. Who has meant one of a sort is likely to have meant the next.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum Sort {
    Place,
    Direction,
    Size,
    Angle,
}

impl Relation {
    /// How many equations it is.
    pub fn rank(&self) -> usize {
        if matches!(self, Relation::Same(..)) { 2 } else { 1 }
    }

    pub fn sort(&self) -> Sort {
        match self {
            Relation::Turned { .. } | Relation::Leaves { .. } | Relation::Axes => Sort::Direction,
            Relation::Alike(Size::Angle { .. }, _) => Sort::Angle,
            Relation::Alike(..) | Relation::Counted { .. } | Relation::Even => Sort::Size,
            _ => Sort::Place,
        }
    }

    /// The two lines it says to be alike in their direction or in their length.
    pub fn alike(&self) -> Option<(Straight, Straight)> {
        match *self {
            Relation::Turned { line, to: Some(to), .. } => Some((line, to)),
            Relation::Alike(Size::Length(line), Size::Length(to)) => Some((line, to)),
            _ => None,
        }
    }

    /// Whether it is about two lines, or a line and the paper, that are level or square to each other.
    pub fn is_square(&self) -> bool {
        matches!(self, Relation::Turned { turn, .. } if turn % 90.0 == 0.0)
    }

    /// Whether it says something about where the axes of an ellipse are. A circle has none.
    pub fn is_of_axes(&self) -> bool {
        let is_tip = |point: &Point| matches!(point, Of::Own(Place::Tip(_)));
        match self {
            Relation::Same(p, q) => is_tip(p) || is_tip(q),
            Relation::OnLine(p, line) => is_tip(p) || matches!(line, Of::Own(_)),
            Relation::OnRound(p, _) => is_tip(p),
            Relation::Turned { .. } => true,
            _ => false,
        }
    }

    /// A number for it that stays the same as long as the features do, whatever their order is.
    pub fn name(&self) -> u64 {
        let mut name = Name(0xcbf2_9ce4_8422_2325);
        match self {
            Relation::Same(p, q) => name.with(1).point(p).point(q),
            Relation::OnLine(p, l) => name.with(2).point(p).line(l),
            Relation::OnRound(p, r) => name.with(3).point(p).round(r),
            Relation::Touches { line, round, side } => name.with(4).line(line).round(round).length(*side),
            Relation::Meet { one, other, side } => name.with(5).round(one).round(other).with(*side as u64),
            Relation::Turned { line, to, turn, .. } => {
                name.with(6).line(line).length(turn.rem_euclid(180.0));
                match to {
                    Some(to) => name.line(to),
                    None => name.with(7),
                }
            }
            Relation::Leaves { line, round, at, .. } => name.with(8).with(*line as u64).round(round).point(&Of::Own(*at)),
            Relation::Alike(a, b) => name.with(9).size(a).size(b),
            Relation::Counted { size, times, .. } => name.with(10).size(size).length(*times),
            Relation::Axes => name.with(11),
            Relation::Even => name.with(12),
        };
        name.0
    }
}

struct Name(u64);

impl Name {
    fn with(&mut self, value: u64) -> &mut Name {
        self.0 = (self.0 ^ value).wrapping_mul(0x0100_0000_01b3).rotate_left(23);
        self
    }

    /// To a thousandth, so that it is the same whatever way it was calculated.
    fn length(&mut self, value: f64) -> &mut Name {
        self.with((value * 1e3).round() as i64 as u64)
    }

    fn at(&mut self, p: DVec2) -> &mut Name {
        self.length(p.x).length(p.y)
    }

    fn point(&mut self, point: &Point) -> &mut Name {
        match *point {
            Of::There(p) => self.with(20).at(p),
            Of::Own(Place::Node(i)) => self.with(21).with(i as u64),
            Of::Own(Place::Middle(i, k)) => self.with(22).with(i as u64).with(k as u64),
            Of::Own(Place::Center) => self.with(23),
            Of::Own(Place::Hub(i)) => self.with(24).with(i as u64),
            Of::Own(Place::Tip(i)) => self.with(25).with(i as u64),
        }
    }

    fn line(&mut self, line: &Straight) -> &mut Name {
        match *line {
            Of::There(line) => self.with(26).at(line.a).at(line.b),
            Of::Own(i) => self.with(27).with(i as u64),
        }
    }

    fn round(&mut self, round: &Bent) -> &mut Name {
        match *round {
            Of::There(round) => self.with(28).at(round.center).at(round.u).at(round.v),
            Of::Own(i) => self.with(29).with(i as u64),
        }
    }

    fn size(&mut self, size: &Size) -> &mut Name {
        match size {
            Size::Length(line) => self.with(30).line(line),
            Size::Radius(round) => self.with(31).round(round),
            Size::Arm(i) => self.with(32).with(*i as u64),
            Size::Angle { edge, .. } => self.with(33).with(*edge as u64),
        }
    }
}

impl Form {
    pub fn resolve_point(&self, point: &Point, numbers: &[DVec2]) -> DVec2 {
        match *point {
            Of::Own(place) => self.point(place, numbers),
            Of::There(p) => p,
        }
    }

    pub fn resolve_line(&self, line: &Straight, numbers: &[DVec2]) -> Line {
        match *line {
            Of::Own(i) => self.line(i, numbers),
            Of::There(line) => line,
        }
    }

    pub fn resolve_round(&self, round: &Bent, numbers: &[DVec2]) -> Round {
        match *round {
            Of::Own(i) => self.round(i, numbers),
            Of::There(round) => round,
        }
    }

    fn size_of(&self, size: &Size, numbers: &[DVec2]) -> f64 {
        match size {
            Size::Length(line) => self.resolve_line(line, numbers).length(),
            Size::Radius(round) => self.resolve_round(round, numbers).radius(),
            Size::Arm(i) => numbers[1 + i].length(),
            Size::Angle { edge, arm } => arm * self.angle(*edge, numbers).map_or(0.0, f64::abs),
        }
    }

    /// How far (pt) the figure with these numbers is off `relation`, in each of its equations.
    pub fn gap(&self, relation: &Relation, numbers: &[DVec2]) -> [f64; 2] {
        let one = match relation {
            Relation::Same(p, q) => {
                let gap = self.resolve_point(p, numbers) - self.resolve_point(q, numbers);
                return [gap.x, gap.y];
            }
            Relation::OnLine(p, line) => self.resolve_line(line, numbers).beside(self.resolve_point(p, numbers)),
            Relation::OnRound(p, round) => self.resolve_round(round, numbers).beside(self.resolve_point(p, numbers)),
            Relation::Touches { line, round, side } => {
                let (line, round) = (self.resolve_line(line, numbers), self.resolve_round(round, numbers));
                side * line.beside(round.center) - round.support(line.direction().perp())
            }
            Relation::Meet { one, other, side } => {
                let (one, other) = (self.resolve_round(one, numbers), self.resolve_round(other, numbers));
                let (r, s) = (one.radius(), other.radius());
                one.center.distance(other.center) - match side {
                    1 => r + s,
                    -1 => s - r,
                    _ => r - s,
                }
            }
            Relation::Turned { line, to, turn, arm } => {
                let way = self.resolve_line(line, numbers).direction();
                let to = to.as_ref().map_or(dvec2(1.0, 0.0), |to| self.resolve_line(to, numbers).direction());
                // Exact where the direction is: a level line stays level to the last bit.
                let aim = DVec2::from_degrees(*turn);
                arm * (to * aim.x + to.perp() * aim.y).cross(way)
            }
            Relation::Leaves { line, round, at, arm } => {
                let way = self.line(*line, numbers).direction();
                arm * self.resolve_round(round, numbers).direction_at(self.point(*at, numbers)).cross(way)
            }
            Relation::Alike(a, b) => self.size_of(a, numbers) - self.size_of(b, numbers),
            Relation::Counted { size, times, step } => self.size_of(size, numbers) - times * step,
            Relation::Axes => numbers[1].dot(numbers[2]) / numbers[1].length().max(numbers[2].length()),
            Relation::Even => numbers[1].length() - numbers[2].length(),
        };
        [one, 0.0]
    }

    /// Which numbers of the figure `relation` depends on, one bit for each.
    pub fn numbers_of(&self, relation: &Relation) -> u64 {
        let point = |point: &Point| if let Of::Own(place) = point { self.of_place(*place) } else { 0 };
        let line = |line: &Straight| if let Of::Own(i) = line { self.of_line(*i) } else { 0 };
        let round = |round: &Bent| if let Of::Own(i) = round { self.of_round(*i) } else { 0 };
        let size = |size: &Size| match size {
            Size::Length(of) => line(of),
            Size::Radius(of) => round(of),
            Size::Arm(i) => 1 << (1 + i),
            Size::Angle { edge, .. } => self.of_line(*edge) | self.next(*edge).map_or(0, |next| self.of_line(next)),
        };
        match relation {
            Relation::Same(p, q) => point(p) | point(q),
            Relation::OnLine(p, l) => point(p) | line(l),
            Relation::OnRound(p, r) => point(p) | round(r),
            Relation::Touches { line: l, round: r, .. } => line(l) | round(r),
            Relation::Meet { one, other, .. } => round(one) | round(other),
            Relation::Turned { line: l, to, .. } => line(l) | to.as_ref().map_or(0, line),
            Relation::Leaves { line, round: r, at, .. } => self.of_line(*line) | round(r) | self.of_place(*at),
            Relation::Alike(a, b) => size(a) | size(b),
            Relation::Counted { size: of, .. } => size(of),
            Relation::Axes | Relation::Even => 0b110,
        }
    }
}

/// The turn (degrees) nearest to that from `to` to `way` among the multiples of `step`.
pub(crate) fn nearest_turn(way: DVec2, to: DVec2, step: f64) -> f64 {
    let turn = to.cross(way).atan2(to.dot(way)) * 180.0 / PI;
    (turn / step).round() * step
}
