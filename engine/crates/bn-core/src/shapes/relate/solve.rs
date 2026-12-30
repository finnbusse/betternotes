//! Makes a set of relations true and changes as little as possible for it: Newton's steps, each to the
//! point nearest to where the figure was, where all equations hold as far as they are straight.

use super::form::Form;
use super::relation::Relation;
use crate::geom::{dvec2, DVec2};

/// Equations that are nearer to each other than this (sine of the angle) say the same. If they do not agree
/// then, no figure fulfils both.
const SAME: f64 = 0.02;
/// Exact is what is no farther off than this, in pt: finer than a page keeps it.
pub(crate) const EXACT: f64 = 1e-6;
const STEPS: usize = 12;
/// And when a step goes no farther than this (pt) there is no nearer place.
const STILL: f64 = 1e-3;
/// How far something is moved to see what changes, in pt.
const NUDGE: f64 = 1e-3;

/// What may be changed: a few numbers, and what the figure is with them.
pub(crate) enum Freedom<'a> {
    /// All numbers of the figure. The line goes this much as far as each of them.
    All(&'a [f64]),
    /// Where the hand is.
    Hand(&'a dyn Fn(DVec2) -> Option<Vec<DVec2>>),
}

/// A figure and what is free of it.
#[derive(Clone, Debug)]
pub(crate) struct Stand {
    pub free: Vec<f64>,
    pub numbers: Vec<DVec2>,
}

impl Freedom<'_> {
    /// The figure with the numbers `raw`, drawn or placed by a hand at `hand`.
    pub fn stand(&self, raw: &[DVec2], hand: DVec2) -> Stand {
        let free = match self {
            Freedom::All(weights) => raw.iter().zip(*weights).flat_map(|(p, weight)| [p.x * weight, p.y * weight]).collect(),
            Freedom::Hand(_) => vec![hand.x, hand.y],
        };
        Stand { free, numbers: raw.to_vec() }
    }

    fn numbers(&self, free: &[f64]) -> Option<Vec<DVec2>> {
        let numbers = match self {
            Freedom::All(weights) => free.chunks_exact(2).zip(*weights).map(|(p, weight)| dvec2(p[0], p[1]) * (1.0 / weight)).collect(),
            Freedom::Hand(place) => place(dvec2(free[0], free[1]))?,
        };
        is_finite(&numbers).then_some(numbers)
    }

    /// How far one of its numbers is moved at most by `step`.
    pub fn farthest(&self, step: &[f64]) -> f64 {
        step.chunks_exact(2).map(|p| p[0].hypot(p[1])).fold(0.0, f64::max)
    }
}

pub(crate) fn is_finite(numbers: &[DVec2]) -> bool {
    numbers.iter().all(|p| p.x.is_finite() && p.y.is_finite())
}

/// How the gaps of relations change with what is free, at one figure.
pub(crate) struct Slopes<'a> {
    form: &'a Form,
    freedom: &'a Freedom<'a>,
    numbers: Vec<DVec2>,
    /// The figure with the hand a little beside where it is: right, left, below and above.
    beside: Option<[Vec<DVec2>; 4]>,
}

impl<'a> Slopes<'a> {
    pub fn new(form: &'a Form, freedom: &'a Freedom, stand: &Stand) -> Option<Slopes<'a>> {
        let beside = match freedom {
            Freedom::All(_) => None,
            Freedom::Hand(place) => {
                let hand = dvec2(stand.free[0], stand.free[1]);
                let at = |x: f64, y: f64| place(hand + dvec2(x, y));
                Some([at(NUDGE, 0.0)?, at(-NUDGE, 0.0)?, at(0.0, NUDGE)?, at(0.0, -NUDGE)?])
            }
        };
        Some(Slopes { form, freedom, numbers: stand.numbers.clone(), beside })
    }

    /// Which numbers the hand moves, one bit for each.
    pub fn moving(&self) -> u64 {
        match &self.beside {
            None => u64::MAX,
            Some(beside) => {
                let is_moved = |i: usize| beside.iter().any(|numbers| numbers[i].distance(self.numbers[i]) > 1e-9);
                (0..self.numbers.len()).filter(|i| is_moved(*i)).fold(0, |bits, i| bits | 1 << i)
            }
        }
    }

    /// Fills `rows` with the slopes of both equations.
    pub fn of(&mut self, relation: &Relation, rows: &mut [Vec<f64>; 2]) {
        rows.iter_mut().for_each(Vec::clear);
        let mut push = |more: [f64; 2], less: [f64; 2], per: f64| {
            rows[0].push((more[0] - less[0]) / per);
            rows[1].push((more[1] - less[1]) / per);
        };
        if let Some([right, left, below, above]) = &self.beside {
            for (more, less) in [(right, left), (below, above)] {
                push(self.form.gap(relation, more), self.form.gap(relation, less), 2.0 * NUDGE);
            }
            return;
        }
        let Freedom::All(weights) = self.freedom else { return };
        let bits = self.form.numbers_of(relation);
        for (i, weight) in weights.iter().enumerate() {
            if bits & 1 << i == 0 {
                push([0.0; 2], [0.0; 2], 1.0);
                push([0.0; 2], [0.0; 2], 1.0);
                continue;
            }
            let rest = self.numbers[i];
            for step in [dvec2(NUDGE, 0.0), dvec2(0.0, NUDGE)] {
                self.numbers[i] = rest + step;
                let more = self.form.gap(relation, &self.numbers);
                self.numbers[i] = rest - step;
                push(more, self.form.gap(relation, &self.numbers), 2.0 * NUDGE * weight);
            }
            self.numbers[i] = rest;
        }
    }
}

pub(crate) fn dot(a: &[f64], b: &[f64]) -> f64 {
    a.iter().zip(b).map(|(a, b)| a * b).sum()
}

/// The directions in which the equations taken so far leave no choice: unit vectors square to each other,
/// and how far one has to go along each of them.
#[derive(Clone, Debug, Default)]
pub(crate) struct Basis {
    n: usize,
    ways: Vec<f64>,
    far: Vec<f64>,
}

impl Basis {
    pub fn new(n: usize) -> Basis {
        Basis { n, ways: Vec::new(), far: Vec::new() }
    }

    pub fn rank(&self) -> usize {
        self.far.len()
    }

    fn ways(&self) -> impl Iterator<Item = (&[f64], f64)> {
        self.ways.chunks_exact(self.n.max(1)).zip(self.far.iter().copied())
    }

    /// Takes the equation that `row` times the way is `goal`. False when the others say already what it
    /// says, whether they agree or not.
    pub fn push(&mut self, row: &[f64], goal: f64) -> bool {
        let length = dot(row, row).sqrt();
        if length <= 1e-9 {
            return false;
        }
        let (mut rest, mut goal) = (row.to_vec(), goal);
        // Twice, or what is left is not square to the others when it is little.
        for _ in 0..2 {
            for (way, far) in self.ways.chunks_exact(self.n.max(1)).zip(&self.far) {
                let share = dot(&rest, way);
                rest.iter_mut().zip(way).for_each(|(v, w)| *v -= share * w);
                goal -= share * far;
            }
        }
        let left = dot(&rest, &rest).sqrt();
        if left <= SAME * length {
            return false;
        }
        self.ways.extend(rest.iter().map(|v| v / left));
        self.far.push(goal / left);
        true
    }

    /// The shortest way on which all equations hold.
    pub fn way(&self) -> Vec<f64> {
        let mut way = vec![0.0; self.n];
        for (along, far) in self.ways() {
            way.iter_mut().zip(along).for_each(|(v, w)| *v += far * w);
        }
        way
    }
}

/// The figure nearest to `drawn` for which all of `relations` are true, looked for from `start` on, and
/// the basis of its equations there. `None` when there is none.
pub(crate) fn solve(form: &Form, freedom: &Freedom, relations: &[Relation], drawn: &Stand, start: &Stand) -> Option<Stand> {
    let n = drawn.free.len();
    let mut stand = start.clone();
    let mut rows = [Vec::new(), Vec::new()];
    let mut is_still = false;
    for _ in 0..STEPS {
        if is_still && relations.iter().all(|relation| is_exact(form.gap(relation, &stand.numbers))) {
            return Some(stand);
        }
        let mut slopes = Slopes::new(form, freedom, &stand)?;
        let mut basis = Basis::new(n);
        let gone: Vec<f64> = stand.free.iter().zip(&drawn.free).map(|(a, b)| a - b).collect();
        for relation in relations {
            let gap = form.gap(relation, &stand.numbers);
            slopes.of(relation, &mut rows);
            for (row, gap) in rows.iter().zip(gap).take(relation.rank()) {
                if basis.rank() < n {
                    basis.push(row, dot(row, &gone) - gap);
                }
            }
        }
        let free: Vec<f64> = basis.way().iter().zip(&drawn.free).map(|(way, from)| from + way).collect();
        is_still = free.iter().zip(&stand.free).all(|(a, b)| (a - b).abs() <= STILL);
        stand = Stand { numbers: freedom.numbers(&free)?, free };
    }
    relations.iter().all(|relation| is_exact(form.gap(relation, &stand.numbers))).then_some(stand)
}

fn is_exact(gap: [f64; 2]) -> bool {
    gap[0].abs().max(gap[1].abs()) <= EXACT
}
