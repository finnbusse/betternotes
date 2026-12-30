//! A smooth line through few points: a parabola, a wave or the bow of a brace, wherever the path has no corner.
//!
//! It is the curve of [`Figure`] itself that is laid through the drawn line, so what is judged is what will be
//! drawn. Where along the line its nodes lie says nothing about it: each takes one number, how far the line is
//! to the side there.

use super::super::figure::{Figure, Node};
use super::hand::HAND;
use super::joined::{turn, Joined};
use super::pieces::Pieces;
use crate::geom::DVec2;

/// So many straight lines are as good as the curve from one node to the next.
const CHORDS: usize = 10;
/// The direction of a line is that from so many points before to so many after.
const AROUND: usize = 3;
/// A line that turns by less than this at a node goes straight on.
const STRAIGHT: f64 = 0.15;
/// A corner that costs more than this may be none.
const SOFT: f64 = 0.5;
/// Every so many-th point is looked at to see where the nodes belong.
const APART: usize = 3;
/// How often the nodes are moved to where the line fits best, and by how much one is moved to see what it does.
const ROUNDS: usize = 2;
const NUDGE: f64 = 1e-3;

/// A path along a drawn line that is smooth at some of its nodes.
#[derive(Clone, PartialEq)]
pub(super) struct Curve {
    /// Its nodes, whether the line goes through each without a corner, and the number of the drawn point there.
    pub nodes: Vec<DVec2>,
    pub smooth: Vec<bool>,
    at: Vec<usize>,
    /// How far the hand is off at the corners that are left.
    pub sharp: f64,
}

impl Curve {
    /// The curves through the corners of `joined`: with and without those that a hand may have meant as corners,
    /// and with more nodes half way between them, where they bend less.
    pub fn all(pieces: &Pieces, joined: &Joined) -> Vec<Curve> {
        let (stretches, joints, k) = (joined.stretches(), joined.joints(), joined.stretches().len());
        let middle = |i: usize| (stretches[i].from + stretches[i].to) / 2;
        if k == 1 {
            let nodes = vec![joints[0], pieces.point(middle(0)), joints[1]];
            return vec![Curve { nodes, smooth: vec![false, true, false], at: vec![stretches[0].from, middle(0), stretches[0].to], sharp: 0.0 }];
        }
        let near = |i: usize| {
            let away = |p: &usize| pieces.point(*p).distance(joints[i]);
            (middle(i - 1)..=middle(i)).min_by(|a, b| away(a).total_cmp(&away(b))).unwrap_or(stretches[i].from)
        };
        let at: Vec<usize> = (0..=k).map(|i| if i == 0 { stretches[0].from } else if i == k { stretches[k - 1].to } else { near(i) }).collect();
        if at.windows(2).any(|w| w[0] >= w[1]) {
            return Vec::new();
        }
        let corners: Vec<f64> = (0..k).map(|i| joined.corner(i) + joined.blunt(i)).collect();
        let with = |is_smooth: &dyn Fn(usize) -> bool| {
            let smooth: Vec<bool> = (0..=k).map(|i| (1..k).contains(&i) && is_smooth(i)).collect();
            let sharp = (0..k).filter(|i| !smooth[*i]).map(|i| corners[i]).sum();
            let nodes = (0..=k).map(|i| if smooth[i] { pieces.point(at[i]) } else { joints[i] }).collect();
            Curve { nodes, smooth, at: at.clone(), sharp }
        };
        let mut curves = vec![with(&|_| true), with(&|i| corners[i] > SOFT)];
        curves.dedup();
        curves.retain(|curve| curve.smooth.contains(&true));
        let finer: Vec<Curve> = [false, true].iter().flat_map(|all| curves.iter().map(|curve| curve.finer(pieces, *all))).collect();
        curves.extend(finer);
        curves.dedup();
        curves
    }

    /// The same with one more node between an end and the first or the last bend, or `everywhere`.
    fn finer(&self, pieces: &Pieces, everywhere: bool) -> Curve {
        let mut finer = Curve { nodes: vec![self.nodes[0]], smooth: vec![self.smooth[0]], at: vec![self.at[0]], ..self.clone() };
        for k in 1..self.at.len() {
            let half = between(pieces, self.at[k - 1], self.at[k]);
            let is_between = if self.smooth[k - 1] && self.smooth[k] { everywhere } else { self.smooth[k - 1] || self.smooth[k] };
            if is_between && half > self.at[k - 1] {
                finer.nodes.push(pieces.point(half));
                finer.smooth.push(true);
                finer.at.push(half);
            }
            finer.nodes.push(self.nodes[k]);
            finer.smooth.push(self.smooth[k]);
            finer.at.push(self.at[k]);
        }
        finer
    }

    /// Its nodes and whether each is smooth.
    pub fn nodes(&self) -> impl Iterator<Item = (DVec2, bool)> + '_ {
        self.nodes.iter().copied().zip(self.smooth.iter().copied())
    }

    /// The curve as points between each two of its nodes.
    fn line(&self) -> Vec<[DVec2; CHORDS + 1]> {
        let nodes = self.nodes().map(|(at, smooth)| Node { at: at.rounded(), smooth }).collect();
        let pieces = Figure::Path { nodes, closed: false, arrow: false }.pieces();
        pieces.iter().map(|piece| std::array::from_fn(|i| DVec2::from(piece.at(i as f32 / CHORDS as f32)))).collect()
    }

    /// For every `step`-th point of the drawn line how far it is to the side of the curve and in which direction the curve
    /// goes there.
    fn beside(&self, pieces: &Pieces, line: &[[DVec2; CHORDS + 1]], step: usize) -> Vec<(f64, DVec2)> {
        let mut beside = Vec::with_capacity(self.at[self.at.len() - 1] + 1 - self.at[0]);
        for (k, own) in line.iter().enumerate() {
            let mut near = 0;
            for i in (self.at[k]..self.at[k + 1]).step_by(step) {
                let p = pieces.point(i);
                let away = |s: usize| p.distance_to_segment(own[s], own[s + 1]);
                let mut here = away(near);
                while near + 2 < own.len() {
                    let next = away(near + 1);
                    if next > here {
                        break;
                    }
                    (near, here) = (near + 1, next);
                }
                let along = own[near + 1] - own[near];
                beside.push((here.copysign(along.cross(p - own[near])), along));
            }
        }
        beside
    }

    /// Moves the smooth nodes to the side until the curve is as near the drawn line as it gets.
    pub fn fitted(mut self, pieces: &Pieces) -> Curve {
        let free: Vec<usize> = (0..self.nodes.len()).filter(|i| self.smooth[*i]).collect();
        let m = free.len();
        for _ in 0..ROUNDS {
            let off: Vec<f64> = self.beside(pieces, &self.line(), APART).iter().map(|b| b.0).collect();
            let sides: Vec<DVec2> = free.iter().map(|i| {
                let way = self.nodes[*i + 1] - self.nodes[*i - 1];
                way.perp() * (1.0 / way.length().max(1e-9))
            }).collect();
            let moves: Vec<Vec<f64>> = free.iter().zip(&sides).map(|(i, side)| {
                let moved = self.moved(*i, *side * NUDGE);
                moved.beside(pieces, &moved.line(), APART).iter().zip(&off).map(|(b, off)| (b.0 - off) / NUDGE).collect()
            }).collect();
            // Least squares, held a little where they say nothing.
            let dot = |a: &[f64], b: &[f64]| a.iter().zip(b).map(|(a, b)| a * b).sum::<f64>();
            let mut rows: Vec<Vec<f64>> = (0..m).map(|i| {
                let hold = |j: usize| if i == j { 1e-2 * off.len() as f64 / m as f64 } else { 0.0 };
                (0..m).map(|j| dot(&moves[i], &moves[j]) + hold(j)).chain([-dot(&moves[i], &off)]).collect()
            }).collect();
            for (i, by) in solved(&mut rows).into_iter().enumerate() {
                self = self.moved(free[i], sides[i] * by.clamp(-0.1, 0.1));
            }
        }
        self
    }

    fn moved(&self, i: usize, by: DVec2) -> Curve {
        let mut moved = self.clone();
        moved.nodes[i] = moved.nodes[i] + by;
        moved
    }

    /// The nodes that are corners or ends, one after the other.
    pub fn corners(&self) -> Vec<DVec2> {
        self.nodes().filter(|node| !node.1).map(|node| node.0).collect()
    }

    /// Its smooth nodes, how many times it bends to one side and then to the other, and how many times it is smooth
    /// between two corners.
    pub fn bends(&self) -> (usize, usize, usize) {
        let (mut nodes, mut sides, mut lines, mut side) = (0, 0, 0, 0.0);
        for i in (0..self.nodes.len()).filter(|i| self.smooth[*i]) {
            nodes += 1;
            if !self.smooth[i - 1] {
                (lines, side) = (lines + 1, 0.0);
            }
            let bend = turn(self.nodes[i] - self.nodes[i - 1], self.nodes[i + 1] - self.nodes[i]);
            if bend.abs() > STRAIGHT && bend * side <= 0.0 {
                (sides, side) = (sides + 1, bend);
            }
        }
        (nodes, sides, lines)
    }

    /// How far the drawn line is off it, in units of what a hand usually is, squared and added up over its pieces.
    pub fn off(&self, pieces: &Pieces) -> f64 {
        let line = self.line();
        let beside = self.beside(pieces, &line, 1);
        let mut off = 0.0;
        for (k, own) in line.iter().enumerate() {
            let way: f64 = own.windows(2).map(|w| w[0].distance(w[1])).sum();
            let count = self.at[k + 1] - self.at[k];
            // Hands round the corners.
            let trim = (HAND.trim * count as f64).min(HAND.trim_most / pieces.step) as usize;
            let trimmed = |i: usize| if self.smooth[i] { 0 } else { trim };
            let aim = HAND.aim + HAND.aim_short / way.max(1e-9);
            let (mut square, mut aimed, mut n) = (0.0, 0.0, 0.0);
            for i in self.at[k] + trimmed(k)..self.at[k + 1] - trimmed(k + 1) {
                let (away, along) = beside[i - self.at[0]];
                n += 1.0;
                square += away * away;
                if i + 1 < pieces.count() {
                    // Where the line bends much, being off a little along it is being off much in direction.
                    let (last, next) = (beside[(i - self.at[0]).saturating_sub(1)].1, beside[(i + 1 - self.at[0]).min(beside.len() - 1)].1);
                    let bent = HAND.place * turn(last, next) / (2.0 * pieces.step);
                    aimed += turn(along, pieces.point(i + 1) - pieces.point(i)).powi(2) / (aim * aim + bent * bent);
                }
            }
            let steady = HAND.steady * way;
            let own = (HAND.curve_off * square / (steady * steady + pieces.floor) + HAND.curve_aimed * aimed) / f64::max(n, 1.0);
            // It has to go with the hand all the way, not only on the whole.
            off += if own > HAND.astray { f64::INFINITY } else { own };
        }
        off
    }
}

/// The point between two others where the line has turned half as far as it does from one to the other: there the
/// two arcs beside it have the same angle. Half way where it goes straight or turns back.
fn between(pieces: &Pieces, from: usize, to: usize) -> usize {
    let half = (from + to) / 2;
    let ahead = |i: usize| pieces.point((i + AROUND).min(pieces.count() - 1)) - pieces.point(i.saturating_sub(AROUND));
    let (first, whole) = (ahead(from), turn(ahead(from), ahead(to)));
    if whole.abs() < STRAIGHT {
        return half;
    }
    let is_half = |i: &usize| turn(first, ahead(*i)) / whole >= 0.5;
    (half + (from + AROUND..to.saturating_sub(AROUND)).find(is_half).unwrap_or(half)) / 2
}

/// The numbers for which the sums `rows` come true; the last one of each row is what it should be.
fn solved(rows: &mut [Vec<f64>]) -> Vec<f64> {
    let m = rows.len();
    for i in 0..m {
        for below in i + 1..m {
            let by = rows[below][i] / rows[i][i];
            for j in i..=m {
                rows[below][j] -= by * rows[i][j];
            }
        }
    }
    let mut out = vec![0.0; m];
    for i in (0..m).rev() {
        out[i] = (rows[i][m] - (i + 1..m).map(|j| rows[i][j] * out[j]).sum::<f64>()) / rows[i][i];
    }
    out
}
