//! Where a relation is to be seen.

use super::form::{Form, Line, Place};
use super::relation::{Of, Relation, Size};
use crate::geom::{DVec2, Vec2};

/// Where something has caught: a point when both are the same, otherwise a line.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Hint {
    /// Where the line begins.
    pub from: Vec2,
    /// Where it ends.
    pub to: Vec2,
}

impl Hint {
    fn point(at: DVec2) -> Hint {
        Hint { from: at.rounded(), to: at.rounded() }
    }

    fn line(a: DVec2, b: DVec2) -> Hint {
        Hint { from: a.rounded(), to: b.rounded() }
    }
}

/// What explains that `relation` holds the figure with these numbers. A line goes on for `mark` beyond what it is
/// about. `None` when the squares of the paper show it, or nothing is to be seen.
pub(crate) fn of(form: &Form, relation: &Relation, numbers: &[DVec2], mark: f64) -> Option<Hint> {
    let beyond = |line: Line| {
        let more = line.direction() * mark;
        Hint::line(line.a - more, line.b + more)
    };
    // A point on a line: the point, and where the line had to go on for it, that as well.
    let on_line = |p: DVec2, line: Line| match line.along(p) {
        t if t < 0.0 => Hint::line(p, line.a),
        t if t > 1.0 => Hint::line(line.b, p),
        _ => Hint::point(p),
    };
    let hint = match relation {
        Relation::Same(p, _) => Hint::point(form.resolve_point(p, numbers)),
        Relation::OnLine(p, line) => {
            let (p, seen) = (form.resolve_point(p, numbers), form.resolve_line(line, numbers));
            // A line of the paper goes everywhere.
            if seen.length() <= 1.0 { Hint::point(p) } else { on_line(p, seen) }
        }
        Relation::OnRound(p, _) => Hint::point(form.resolve_point(p, numbers)),
        Relation::Touches { line, round, .. } => {
            let (line, round) = (form.resolve_line(line, numbers), form.resolve_round(round, numbers));
            let n = line.direction().perp() * -line.beside(round.center).signum();
            Hint::point(round.outermost(n))
        }
        Relation::Meet { one, other, .. } => {
            let (one, other) = (form.resolve_round(one, numbers), form.resolve_round(other, numbers));
            // On the larger one, in the direction of the smaller one.
            let (large, small) = if one.radius() >= other.radius() { (one, other) } else { (other, one) };
            Hint::point(large.nearest(small.center))
        }
        Relation::Turned { line, to: Some(to), .. } => match (line, to) {
            (_, Of::There(to)) => beyond(*to),
            (Of::Own(i), Of::Own(k)) => corner(form, *i, *k, numbers)?,
            _ => return None,
        },
        Relation::Turned { line, to: None, .. } => beyond(form.resolve_line(line, numbers)),
        Relation::Leaves { at, .. } => Hint::point(form.point(*at, numbers)),
        Relation::Alike(_, Size::Length(line)) => {
            let line = form.resolve_line(line, numbers);
            Hint::line(line.a, line.b)
        }
        Relation::Alike(_, Size::Radius(round)) => {
            let round = form.resolve_round(round, numbers);
            Hint::line(round.center, round.center + round.u)
        }
        Relation::Even => Hint::point(form.point(Place::Node(0), numbers)),
        Relation::Alike(..) | Relation::Counted { .. } | Relation::Axes => return None,
    };
    (hint.from.is_finite() && hint.to.is_finite()).then_some(hint)
}

/// The corner at which two sides of the figure are square to each other.
fn corner(form: &Form, i: usize, k: usize, numbers: &[DVec2]) -> Option<Hint> {
    let (one, other) = (form.edges[i], form.edges[k]);
    let place = [one.from, one.to].into_iter().find(|place| [other.from, other.to].contains(place))?;
    Some(Hint::point(form.point(place, numbers)))
}
