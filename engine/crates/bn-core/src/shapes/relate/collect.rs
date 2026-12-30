//! Everything a hand could have meant where a figure is: the relations it nearly has, with itself, with
//! what is around it, and with the squares of the paper.

use std::f64::consts::{FRAC_PI_2, TAU};

use super::form::{Form, Line, Place, Round};
use super::relation::{nearest_turn, Of, Relation, Size};
use super::{odds, Near, Steadiness};
use crate::geom::DVec2;

/// What the figure has a relation with.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum With {
    Itself,
    Around,
    /// The squares or lines of the paper.
    Squares,
    /// The paper as something that lies straight.
    Paper,
}

/// A relation somebody may have meant.
#[derive(Clone, Copy, Debug)]
pub(crate) struct Found {
    pub relation: Relation,
    pub with: With,
    /// How many times as often it is meant as not, before anybody looks how near it is.
    pub odds: f64,
    /// How far a hand is off it that means it (standard deviation, pt).
    pub spread: f64,
    /// By chance the gap is anywhere in a stretch of this length around 0.
    pub span: f64,
}

pub(crate) struct Collector<'a> {
    form: &'a Form,
    near: &'a Near,
    numbers: &'a [DVec2],
    steadiness: Steadiness,
    /// The numbers that can change, one bit for each.
    moving: u64,
    /// What holds the figure already: it is there as long as it holds, also where nobody would think of it.
    held: &'a [u64],
    /// The lines around that the figure hangs together with.
    joined: Vec<bool>,
    /// How likely it is that the figure has axes: nobody means those of a circle.
    axes: f64,
    found: Vec<Found>,
}

impl<'a> Collector<'a> {
    pub fn new(form: &'a Form, near: &'a Near, numbers: &'a [DVec2], steadiness: Steadiness, moving: u64, held: &'a [u64]) -> Collector<'a> {
        let joined = joined(form, near, numbers, 3.0 * steadiness.spread, steadiness.eye);
        Collector { form, near, numbers, steadiness, moving, held, joined, axes: 1.0, found: Vec::new() }
    }

    /// All of them, or only those the figure has with itself.
    pub fn collect(mut self, catches: bool) -> Vec<Found> {
        let form = self.form;
        self.own();
        if catches {
            let moves = |bits: u64| bits & self.moving != 0;
            let spots: Vec<(Place, f64)> = form.spots.iter().copied().filter(|(place, _)| moves(form.of_place(*place))).collect();
            let edges: Vec<usize> = (0..form.edges.len()).filter(|i| moves(form.of_line(*i))).collect();
            let rounds: Vec<usize> = (0..form.rounds()).filter(|i| moves(form.of_round(*i))).collect();
            spots.into_iter().for_each(|(place, odds)| self.point(place, odds));
            edges.into_iter().for_each(|i| self.line(i));
            rounds.into_iter().for_each(|i| self.round(i));
        }
        self.found
    }

    /// `odds` is 0 for what would only be thought of by somebody who has it already.
    fn put(&mut self, relation: Relation, with: With, odds: f64, spread: f64, span: f64) {
        if self.form.numbers_of(&relation) & self.moving == 0 {
            return;
        }
        let [x, y] = self.form.gap(&relation, self.numbers);
        // Also what is no number at all.
        if !(x * x + y * y <= 0.25 * span * span) {
            return;
        }
        let odds = if relation.is_of_axes() { odds * self.axes } else { odds };
        if odds > 0.0 || self.held.contains(&relation.name()) {
            self.found.push(Found { relation, with, odds, spread, span });
        }
    }

    /// Two things are at the same place.
    fn put_place(&mut self, relation: Relation, odds: f64) {
        self.put(relation, With::Around, odds, self.steadiness.spread, self.steadiness.sight);
    }

    /// The same for the line of a round of this radius: it was drawn in one go, and comes by a place only as
    /// exactly as its form is.
    fn put_round(&mut self, relation: Relation, odds: f64, radius: f64) {
        self.put(relation, With::Around, odds, self.steadiness.of_form(radius), self.steadiness.sight);
    }

    /// Two directions, `scale` radians from one to the next that could have been meant.
    fn put_turned(&mut self, relation: Relation, with: With, odds: f64, arm: f64, scale: f64) {
        self.put(relation, with, odds, self.steadiness.of_form(arm), arm * scale);
    }

    /// Two sizes, and how large they are.
    fn put_alike(&mut self, a: Size, b: Size, with: With, odds: f64, size: f64) {
        self.put(Relation::Alike(a, b), with, odds, self.steadiness.of_form(size), size);
    }

    /// A size is a number of squares, or of halves of them.
    fn put_counted(&mut self, size: Size, now: f64, odds: f64) {
        let Some(square) = self.near.grid.as_ref().and_then(|grid| grid.square()) else { return };
        for (step, odds) in [(square, odds), (0.5 * square, odds * odds::HALF)] {
            let times = (now / step).round();
            if times >= 1.0 && (step == square || times % 2.0 == 1.0) {
                self.put(Relation::Counted { size, times, step }, With::Squares, odds * odds::PRINTED, self.steadiness.of_form(0.0), step);
            }
        }
    }

    /// What the figure has with itself.
    fn own(&mut self) {
        let (form, numbers) = (self.form, self.numbers);
        if form.is_ellipse {
            let radius = form.round(0, numbers).radius();
            let spread = self.steadiness.of_form(radius);
            self.put(Relation::Even, With::Itself, odds::CIRCLE, spread, radius);
            // A hand that pulls at an axis means it. One that has drawn a round has not said that it has any.
            if self.steadiness.share > 0.0 {
                let off = form.gap(&Relation::Even, numbers)[0] / spread;
                self.axes = 1.0 / (1.0 + odds::CIRCLE * radius / (TAU.sqrt() * spread) * (-0.5 * off * off).exp());
            }
            return;
        }
        let lines: Vec<Line> = (0..form.edges.len()).map(|i| form.line(i, numbers)).collect();
        for i in 0..lines.len() {
            for k in 0..i {
                let (e, f) = (form.edges[i], form.edges[k]);
                let arm = lines[i].length().min(lines[k].length());
                let odds = match (e.is_drawn, f.is_drawn) {
                    (true, true) => odds::SQUARE,
                    // The two radii at the ends of an arc: half a circle, or a quarter.
                    (false, false) if e.from == f.from => odds::SQUARE,
                    _ => continue,
                };
                let turn = nearest_turn(lines[i].direction(), lines[k].direction(), 90.0);
                self.put_turned(Relation::Turned { line: Of::Own(i), to: Some(Of::Own(k)), turn, arm }, With::Itself, odds, arm, FRAC_PI_2);
                if e.is_drawn {
                    let size = 0.5 * (lines[i].length() + lines[k].length());
                    self.put_alike(Size::Length(Of::Own(i)), Size::Length(Of::Own(k)), With::Itself, odds::LENGTH, size);
                }
            }
        }
        // The angle at the end of a side, and how short its shorter leg is.
        let angles: Vec<(usize, f64)> = (0..lines.len()).filter_map(|i| Some((i, lines[i].length().min(lines[form.next(i)?].length())))).collect();
        for (n, (i, one)) in angles.iter().enumerate() {
            for (k, other) in &angles[..n] {
                let arm = one.min(*other);
                let size = |edge: usize| Size::Angle { edge, arm };
                self.put(Relation::Alike(size(*i), size(*k)), With::Itself, odds::ANGLE, self.steadiness.of_form(arm), arm);
            }
        }
        // Where a line goes on as an arc.
        for (i, line) in lines.iter().enumerate().filter(|(i, _)| form.edges[*i].is_drawn) {
            for (k, end) in (0..form.rounds()).flat_map(|k| [(k, form.edges[i].from), (k, form.edges[i].to)]) {
                let is_end = form.edges.iter().any(|edge| edge.from == Place::Hub(k) && edge.to == end);
                if is_end {
                    self.leaves(i, line, Of::Own(k), form.round(k, numbers), end, true);
                }
            }
        }
        // The end of an open line where it began.
        if !form.is_closed && form.len > 2 {
            let ends = Relation::Same(Of::Own(Place::Node(form.len - 1)), Of::Own(Place::Node(0)));
            self.put(ends, With::Itself, 1.0, self.steadiness.spread, self.steadiness.sight);
        }
    }

    /// What the point `place` of the figure, meant with `own`, is on.
    fn point(&mut self, place: Place, own: f64) {
        let p = self.form.point(place, self.numbers);
        let (near, point) = (self.near, Of::Own(place));
        for spot in &near.spots {
            self.put_place(Relation::Same(point, Of::There(spot.at)), own * spot.odds);
        }
        for (line, odds) in &near.lines {
            self.put_place(Relation::OnLine(point, Of::There(*line)), own * odds * odds::along(line, p));
        }
        for round in &near.rounds {
            let odds = if round.has(p, 2.0 * self.steadiness.spread) { own } else { 0.0 };
            self.put_place(Relation::OnRound(point, Of::There(*round)), odds);
        }
        let Some(grid) = &near.grid else { return };
        // Nobody counts squares where nothing is drawn.
        let (spread, own) = (self.steadiness.spread, own * own * odds::PRINTED);
        for (line, step) in grid.lines_at(p) {
            self.put(Relation::OnLine(point, Of::There(line)), With::Squares, own, spread, step);
        }
        if let Some((at, step)) = grid.point_at(p) {
            self.put(Relation::Same(point, Of::There(at)), With::Squares, own, spread, step);
        }
    }

    /// What the line `i` of the figure goes through and touches, how it runs and how long it is.
    fn line(&mut self, i: usize) {
        let (form, near) = (self.form, self.near);
        let line = form.line(i, self.numbers);
        let arm = line.length();
        let way = line.direction();
        let is_drawn = form.edges[i].is_drawn;
        let thought = if is_drawn { 1.0 } else { odds::THOUGHT };
        // How it runs on the paper: the coarser the scale, the more often somebody means it.
        for (step, odds) in odds::TURNS {
            let turn = nearest_turn(way, crate::geom::dvec2(1.0, 0.0), step);
            // What is on a coarser scale is meant there.
            if odds::TURNS.iter().all(|(coarser, _)| *coarser <= step || turn % coarser != 0.0) {
                self.put_turned(Relation::Turned { line: Of::Own(i), to: None, turn, arm }, With::Paper, odds * thought, arm, step.to_radians());
            }
        }
        for (k, (other, odds)) in near.lines.iter().enumerate() {
            let apart = if self.joined[k] { 1.0 } else { odds::APART } * odds * thought;
            let turn = nearest_turn(way, other.direction(), 90.0);
            let short = arm.min(other.length());
            self.put_turned(Relation::Turned { line: Of::Own(i), to: Some(Of::There(*other)), turn, arm: short }, With::Around, apart, short, FRAC_PI_2);
            if is_drawn {
                let reach = 3.0 * self.steadiness.spread;
                let meets = |p: DVec2| p.distance(other.a).min(p.distance(other.b)) <= reach;
                let odds = if meets(line.a) || meets(line.b) { odds::LENGTH } else { odds::LENGTH * apart * apart };
                self.put_alike(Size::Length(Of::Own(i)), Size::Length(Of::There(*other)), With::Around, odds, 0.5 * (arm + other.length()));
            }
        }
        if !is_drawn {
            return;
        }
        for spot in &near.spots {
            self.put_place(Relation::OnLine(Of::There(spot.at), Of::Own(i)), spot.odds * odds::PASSED * odds::along(&line, spot.at));
        }
        for round in &near.rounds {
            self.touch_line(Of::Own(i), &line, Of::There(*round), round, [Some(form.edges[i].from), Some(form.edges[i].to)]);
        }
        self.put_counted(Size::Length(Of::Own(i)), arm, odds::THOUGHT);
    }

    /// Whether a line touches a round. `ends`: the ends of the line, when it belongs to the figure.
    fn touch_line(&mut self, line_of: Of<usize, Line>, line: &Line, round_of: Of<usize, Round>, round: &Round, ends: [Option<Place>; 2]) {
        let spread = self.steadiness.spread;
        let mut leaves = false;
        for (end, p) in ends.into_iter().zip([line.a, line.b]) {
            let (Some(at), Of::Own(i)) = (end, line_of) else { continue };
            // Where it ends on the round it has a direction there, not a distance.
            let is_on = round.beside(p).abs() <= 3.0 * spread && round.has(p, 2.0 * spread);
            if is_on {
                leaves |= round.direction_at(p).cross(line.direction()).abs() < 0.5;
                self.leaves(i, line, round_of, *round, at, false);
            }
        }
        let side = if line.beside(round.center) < 0.0 { -1.0 } else { 1.0 };
        let at = round.outermost(line.direction().perp() * -side);
        let odds = if leaves || !round.has(at, 2.0 * spread) { 0.0 } else { odds::along(line, at) };
        let radius = if matches!(round_of, Of::Own(_)) { round.radius() } else { 0.0 };
        self.put_round(Relation::Touches { line: line_of, round: round_of, side }, odds, radius);
    }

    /// The line `i` runs along a round where it ends on it.
    fn leaves(&mut self, i: usize, line: &Line, round_of: Of<usize, Round>, round: Round, at: Place, is_own: bool) {
        let arm = if is_own { line.length().min(round.radius()) } else { line.length() };
        self.put_turned(Relation::Leaves { line: i, round: round_of, at, arm }, if is_own { With::Itself } else { With::Around }, odds::LEAVES, arm, FRAC_PI_2);
    }

    /// What the round `i` of the figure goes through and touches, and what is as large.
    fn round(&mut self, i: usize) {
        let (near, own) = (self.near, Of::Own(i));
        let round = self.form.round(i, self.numbers);
        let (radius, spread) = (round.radius(), self.steadiness.spread);
        if !radius.is_finite() {
            return;
        }
        for spot in &near.spots {
            let odds = if round.has(spot.at, 0.0) { spot.odds } else { 0.0 };
            self.put_round(Relation::OnRound(Of::There(spot.at), own), odds, radius);
        }
        for (line, _) in &near.lines {
            self.touch_line(Of::There(*line), line, own, &round, [None, None]);
        }
        if round.is_circle(0.5 * radius) {
            let eye = self.steadiness.eye;
            for other in near.rounds.iter().filter(|other| other.is_circle(eye)) {
                let (apart, large) = (round.center.distance(other.center), other.radius());
                let way = (other.center - round.center) * (1.0 / apart);
                for (side, at) in [(1, other.center - way * large), (if radius < large { -1 } else { 0 }, other.center + way * if radius < large { -large } else { large })] {
                    let odds = if round.has(at, 2.0 * spread) && other.has(at, 2.0 * spread) { 1.0 } else { 0.0 };
                    self.put_round(Relation::Meet { one: own, other: Of::There(*other), side }, odds, radius);
                }
                self.put_alike(Size::Radius(own), Size::Radius(Of::There(*other)), With::Around, odds::LENGTH, radius);
            }
        }
        if self.form.is_ellipse {
            (0..2).for_each(|k| self.put_counted(Size::Arm(k), self.numbers[1 + k].length(), 1.0));
        } else {
            self.put_counted(Size::Radius(own), radius, 1.0);
        }
        if let Some(grid) = &near.grid {
            for (n, reach) in grid.directions().map(|n| (n, round.support(n))) {
                for (side, at) in [(-1.0, round.center + n * reach), (1.0, round.center - n * reach)] {
                    for (line, step) in grid.lines_at(at).filter(|(line, _)| line.direction().cross(n).abs() > 0.5) {
                        let side = side * line.direction().perp().dot(n).signum();
                        self.put(Relation::Touches { line: Of::There(line), round: own, side }, With::Squares, odds::PRINTED, self.steadiness.of_form(radius), step);
                    }
                }
            }
        }
    }
}

/// Which of the lines around the figure hangs together with: those it meets, those that meet these, and so on.
fn joined(form: &Form, near: &Near, numbers: &[DVec2], reach: f64, eye: f64) -> Vec<bool> {
    let meets = |line: &Line, other: &Line, reach: f64| {
        let is_on = |p: DVec2, line: &Line| p.distance_to_segment(line.a, line.b) <= reach;
        is_on(line.a, other) || is_on(line.b, other) || is_on(other.a, line) || is_on(other.b, line)
    };
    let own = if form.is_ellipse { Vec::new() } else { form.outline(numbers, u64::MAX).0 };
    let mut joined: Vec<bool> = near.lines.iter().map(|(other, _)| own.iter().any(|line| meets(line, other, reach))).collect();
    let mut open: Vec<usize> = (0..joined.len()).filter(|k| joined[*k]).collect();
    while let Some(k) = open.pop() {
        for (i, (other, _)) in near.lines.iter().enumerate() {
            if !joined[i] && meets(&near.lines[k].0, other, eye) {
                joined[i] = true;
                open.push(i);
            }
        }
    }
    joined
}
