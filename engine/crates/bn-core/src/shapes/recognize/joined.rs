//! The path along the pieces of a division. Its corners are where the pieces cross: a hand rounds them, so
//! none of its points need to be there.

use std::f64::consts::PI;
use std::ops::Range;

use super::fit::Fit;
use super::hand::HAND;
use super::pieces::{Pieces, Stretch};
use crate::geom::{dvec2, DVec2};

/// The largest angle of an arc between two nodes of a curve (radians).
const SWEEP: f64 = 1.4;
/// Pieces that cross farther from the place of the division than this share of the shorter one, or than
/// this, do not cross there.
const NEAR: (f64, f64) = (0.6, 0.25);
/// So much farther than its last piece a line may reach at most, as a share of its size.
const SLIPPED: f64 = 0.1;
/// The barbs of an arrow leave its tip at these angles from the shaft (radians), ...
const BARB: (f64, f64) = (0.12, 1.4);
/// ... the shorter one is at least this share of the longer one, and that one at most so long next to the
/// shaft.
const EVEN: f64 = 0.35;
const LONGEST: f64 = 0.75;
/// The pen goes along each barb forth and back at most, which is not much farther than this many barbs.
const WAY: f64 = 4.5;

/// The angle from direction `a` to direction `b`.
pub(super) fn turn(a: DVec2, b: DVec2) -> f64 {
    a.cross(b).atan2(a.dot(b))
}

/// The part of its circle an arc goes over, from the angle `from` on.
struct Arc {
    center: DVec2,
    radius: f64,
    from: f64,
    sweep: f64,
}

/// A division with the places at which its pieces meet.
pub(super) struct Joined<'a> {
    pieces: &'a Pieces<'a>,
    stretches: &'a [Stretch],
    closed: bool,
    /// Where each piece begins and, one more, where the last one ends.
    joints: Vec<DVec2>,
}

impl<'a> Joined<'a> {
    pub fn new(pieces: &'a Pieces<'a>, stretches: &'a [Stretch], closed: bool) -> Joined<'a> {
        let k = stretches.len();
        let length = |s: &Stretch| (s.to - s.from) as f64 * pieces.step;
        let joint = |i: usize| {
            let here = &stretches[i];
            let mut p = pieces.point(here.from);
            if i == 0 && !closed {
                return here.fit.nearest(p);
            }
            if closed && here.from % pieces.count() == 0 {
                p = p.lerp(pieces.point(pieces.count() - 1), 0.5);
            }
            let before = &stretches[(i + k - 1) % k];
            let near = (NEAR.0 * length(before).min(length(here))).min(NEAR.1);
            let at = before.fit.meet(&here.fit, p).filter(|at| at.distance(p) <= near);
            at.unwrap_or_else(|| (before.fit.nearest(p) + here.fit.nearest(p)) * 0.5)
        };
        let mut joints: Vec<DVec2> = (0..k).map(joint).collect();
        let last = &stretches[k - 1];
        joints.push(if closed { joints[0] } else { last.fit.nearest(pieces.point(last.to)) });
        Joined { pieces, stretches, closed, joints }
    }

    /// The pieces from number `range.start` to before `range.end` alone, as an open path.
    pub fn part(&self, range: Range<usize>) -> Joined<'a> {
        let joints = self.joints[range.start..=range.end].to_vec();
        Joined { pieces: self.pieces, stretches: &self.stretches[range], closed: false, joints }
    }

    /// This open path as long as the line is: where the pen slipped, or went back over what it had drawn, it may
    /// have been farther out than where its first and its last piece end. The last one ends at the `tip` of an
    /// arrow.
    pub fn reaching(mut self, tip: Option<DVec2>) -> Joined<'a> {
        let (first, last) = (self.stretches[0], self.stretches[self.stretches.len() - 1]);
        let ends = [(0, 1, first.fit), (self.joints.len() - 1, self.joints.len() - 2, last.fit)];
        let near = 2.0 * self.pieces.floor.sqrt();
        for (end, before, fit) in ends.into_iter().take(if tip.is_some() { 1 } else { 2 }) {
            let Fit::Line { .. } = fit else { continue };
            let (at, out) = (self.joints[end], self.joints[end] - self.joints[before]);
            let out = out * (1.0 / out.length().max(1e-9));
            let outside = (0..first.from).chain(last.to + 1..self.pieces.count()).map(|i| self.pieces.point(i) - at);
            let beyond = outside.filter(|way| way.cross(out).abs() < near).map(|way| way.dot(out)).filter(|way| *way < SLIPPED);
            self.joints[end] = at + out * beyond.fold(0.0, f64::max);
        }
        if let (Some(tip), Some(end)) = (tip, self.joints.last_mut()) {
            *end = tip;
        }
        self
    }

    pub fn stretches(&self) -> &'a [Stretch] {
        self.stretches
    }

    /// Where its pieces meet; the first one is there again at the end when it is closed.
    pub fn joints(&self) -> &[DVec2] {
        &self.joints
    }

    fn arc(&self, i: usize) -> Option<Arc> {
        let stretch = &self.stretches[i];
        let Fit::Circle { center, radius } = stretch.fit else { return None };
        // Around it with the pen: the two ends alone do not say which way.
        let between = (1..6).map(|k| self.pieces.point(stretch.from + (stretch.to - stretch.from) * k / 6));
        let mut arm = self.joints[i] - center;
        let (from, mut sweep) = (arm.y.atan2(arm.x), 0.0);
        for p in between.chain([self.joints[i + 1]]) {
            sweep += turn(arm, p - center);
            arm = p - center;
        }
        Some(Arc { center, radius, from, sweep })
    }

    /// Where piece `i` leads at its beginning and at its end.
    fn directions(&self, i: usize) -> [DVec2; 2] {
        match self.arc(i) {
            None => [self.joints[i + 1] - self.joints[i]; 2],
            Some(Arc { from, sweep, .. }) => [from, from + sweep].map(|angle| dvec2(-angle.sin(), angle.cos()) * sweep.signum()),
        }
    }

    /// By which angle piece `i` does not go straight back over the one before it.
    pub fn turned_back(&self, i: usize) -> f64 {
        turn(self.directions(i - 1)[1] * -1.0, self.directions(i)[0]).abs()
    }

    /// The piece before the joint `i`, when there is one.
    fn before(&self, i: usize) -> Option<usize> {
        if i > 0 { Some(i - 1) } else { self.closed.then(|| self.stretches.len() - 1) }
    }

    /// Two arcs go into each other at the beginning of piece `i` without a corner.
    fn is_smooth(&self, i: usize) -> bool {
        let i = if self.closed { i % self.stretches.len() } else { i };
        if i == self.stretches.len() {
            return false;
        }
        self.before(i).is_some_and(|before| {
            self.stretches[before].is_arc() && self.stretches[i].is_arc() && turn(self.directions(before)[1], self.directions(i)[0]).abs() < HAND.smooth
        })
    }

    /// Its nodes, and whether the line goes through each without a corner.
    pub fn nodes(&self) -> Vec<(DVec2, bool)> {
        let mut nodes = Vec::new();
        for i in 0..self.stretches.len() {
            nodes.push((self.joints[i], self.is_smooth(i)));
            let Some(Arc { center, radius, from, sweep }) = self.arc(i) else { continue };
            // Between two corners one node says all about an arc.
            let is_alone = !self.is_smooth(i) && !self.is_smooth(i + 1);
            let parts = if is_alone { 2 } else { ((sweep.abs() / SWEEP).ceil() as usize).max(2) };
            let at = |part: usize| (from + sweep * part as f64 / parts as f64).sin_cos();
            nodes.extend((1..parts).map(at).map(|(sin, cos)| (center + dvec2(cos, sin) * radius, true)));
        }
        if !self.closed {
            nodes.push((self.joints[self.stretches.len()], false));
        }
        nodes
    }

    /// What its corners cost.
    pub fn corners(&self) -> f64 {
        (0..self.stretches.len()).map(|i| self.corner(i)).sum()
    }

    /// What the corner at the beginning of piece `i` costs: a hand draws it rounder than it is, but not much, and
    /// hardly ever means one that hardly turns.
    pub fn corner(&self, i: usize) -> f64 {
        let (count, reach) = (self.pieces.count(), self.reach());
        let Some(before) = self.before(i) else { return 0.0 };
        // Two arcs that go into each other are one unless the second one visibly leads elsewhere.
        let apart = self.apart(i);
        if self.is_smooth(i) {
            return HAND.shallow * unmeant(apart);
        }
        let joint = self.stretches[i].from;
        let turned = turn(self.directions(before)[1], self.directions(i)[0]).abs().min(0.95 * PI);
        // The tip is this far away from a corner that is rounded with the usual radius.
        let shorter = self.joints[i].distance(self.joints[i + 1]).min(self.joints[before].distance(self.joints[before + 1]));
        let usual = (HAND.fillet + HAND.fillet_side * shorter) * (1.0 / (0.5 * turned).cos() - 1.0).min(HAND.cap);
        // Where a closed line begins and ends the hand has not found the corner.
        let is_seam = self.closed && (joint % count < reach || joint % count + reach >= count);
        let gap = if is_seam { self.pieces.point(0).distance(self.pieces.point(count - 1)).max(HAND.seam) } else { 0.0 };
        HAND.shallow * unmeant(turned.hypot(apart)) + HAND.rounded * self.away(i).powi(2) / (usual * usual + gap * gap + self.pieces.floor)
    }

    /// How many points before and after a corner the hand goes around it.
    fn reach(&self) -> usize {
        (0.1 / self.pieces.step) as usize
    }

    /// How far the drawn line stays away from the corner at the beginning of piece `i`.
    fn away(&self, i: usize) -> f64 {
        let (tip, joint, count, reach) = (self.joints[i], self.stretches[i].from, self.pieces.count(), self.reach());
        let around = if self.closed { joint + count - reach..joint + count + reach } else { joint.saturating_sub(reach)..(joint + reach).min(count - 1) };
        around.map(|i| tip.distance_to_segment(self.pieces.point(i), self.pieces.point(i + 1))).fold(f64::INFINITY, f64::min)
    }

    /// What speaks against the straight sides and the corners of an open path when a smooth line goes the same way:
    /// sides that are bowed, and what [`Joined::blunt`] says.
    pub fn unmade(&self) -> f64 {
        let side = |i: usize| 0.5 * self.bow(i).powi(2) / (HAND.bow * HAND.bow + self.pieces.floor / self.long(i).powi(2));
        (0..self.stretches.len()).map(|i| side(i) + self.blunt(i)).sum()
    }

    /// What speaks against the corner at the beginning of piece `i`: that the hand stays away from its tip, and that
    /// the line turns the same way before it and after it, too. Less than nothing when the hand visibly made it.
    pub fn blunt(&self, i: usize) -> f64 {
        if i == 0 || self.is_smooth(i) {
            return 0.0;
        }
        let turned = turn(self.directions(i - 1)[1], self.directions(i)[0]);
        let usual = HAND.tip * self.long(i).min(self.long(i - 1)) * (0.5 * turned.abs().min(0.95 * PI)).tan().sqrt();
        let same_way = (turned.signum() * self.bow(i - 1)).min(turned.signum() * self.bow(i)).max(0.0);
        self.away(i).powi(2) / (usual * usual + self.pieces.floor) + 0.5 * (same_way / HAND.same_way).powi(2) - HAND.crisp
    }

    /// How high the drawn line is over piece `i`, when that is straight.
    fn bow(&self, i: usize) -> f64 {
        if self.stretches[i].is_arc() { 0.0 } else { self.pieces.bow(&self.stretches[i]) }
    }

    fn long(&self, i: usize) -> f64 {
        self.joints[i].distance(self.joints[i + 1]).max(self.pieces.step)
    }

    /// How far `p` is from its line.
    pub fn distance(&self, p: DVec2) -> f64 {
        let to_piece = |i: usize| {
            let (a, b) = (self.joints[i], self.joints[i + 1]);
            let Some(Arc { center, radius, from, sweep }) = self.arc(i) else { return p.distance_to_segment(a, b) };
            let (arm, (sin, cos)) = (p - center, (from + 0.5 * sweep).sin_cos());
            let is_beside = turn(dvec2(cos, sin), arm).abs() <= 0.5 * sweep.abs();
            if is_beside { (arm.length() - radius).abs() } else { p.distance(a).min(p.distance(b)) }
        };
        (0..self.stretches.len()).map(to_piece).fold(f64::INFINITY, f64::min)
    }

    /// The head of an arrow at the end of piece `last`: where its tip is, and how far what was drawn after it is
    /// off both barbs, in units of what a hand usually is, squared and added up. They go back from the tip on
    /// either side of the shaft; in which order, and how often the pen comes back to the tip, does not matter.
    pub fn head(&self, last: usize) -> Option<(DVec2, f64)> {
        let end = self.head_at(last, self.stretches[last].to, self.joints[last + 1]);
        // A short barb hardly leaves the shaft, and the line may not be divided at the tip: then that is where it
        // gets as far as it ever does.
        let Fit::Line { .. } = self.stretches[last].fit else { return end };
        let forward = self.directions(last)[1];
        let far = |i: usize| self.pieces.point(i).dot(forward) / forward.length().max(1e-9);
        let ahead = self.stretches[last].from..self.pieces.count();
        let farthest = ahead.clone().map(far).fold(f64::NEG_INFINITY, f64::max);
        let near = { ahead }.find(|i| far(*i) >= farthest - 2.0 * self.pieces.floor.sqrt())?;
        let first = (near + 1..self.pieces.count()).find(|i| far(*i) <= far(*i - 1)).map_or(near, |i| i - 1);
        let on_shaft = |p: DVec2| self.stretches[last].fit.nearest(p);
        // Up to there it is the shaft.
        let rest = (self.stretches[last].to..first).map(|i| self.pieces.point(i)).map(|p| p.distance(on_shaft(p)));
        let off = rest.fold(0.0, f64::max).powi(2) / self.pieces.floor;
        let other = self.head_at(last, first, on_shaft(self.pieces.point(first))).map(|(tip, head)| (tip, head + off));
        end.into_iter().chain(other).min_by(|a, b| a.1.total_cmp(&b.1))
    }

    /// The same with the tip at `at`, reached at the point number `from`.
    fn head_at(&self, last: usize, from: usize, at: DVec2) -> Option<(DVec2, f64)> {
        let (back, shaft) = (self.directions(last)[1] * -1.0, self.joints[last].distance(at));
        let after = from..self.pieces.count();
        let way = after.len() as f64 * self.pieces.step;
        if way > WAY * LONGEST * shaft {
            return None;
        }
        // Each barb goes to the point farthest from the tip on its side.
        let mut barbs = [(0.0, at); 2];
        for p in after.clone().map(|i| self.pieces.point(i)) {
            let angle = turn(back, p - at);
            let barb = &mut barbs[usize::from(angle > 0.0)];
            let long = p.distance(at);
            if (BARB.0..=BARB.1).contains(&angle.abs()) && long > barb.0 {
                *barb = (long, p);
            }
        }
        let (longest, shortest) = (barbs[0].0.max(barbs[1].0), barbs[0].0.min(barbs[1].0));
        if longest > LONGEST * shaft || shortest < EVEN * longest || way > WAY * longest {
            return None;
        }
        // It lies beside the shaft and not across it: in a star the last lines cross the first ones.
        let crosses = |a: DVec2, b: DVec2, c: DVec2, d: DVec2| {
            (b - a).cross(c - a) * (b - a).cross(d - a) < 0.0 && (d - c).cross(a - c) * (d - c).cross(b - c) < 0.0
        };
        if self.joints[..=last].windows(2).any(|s| barbs.iter().any(|(_, barb)| crosses(at, *barb, s[0], s[1]))) {
            return None;
        }
        // From one to the other the pen also goes the short way.
        let sides = [(at, barbs[0].1), (at, barbs[1].1), (barbs[0].1, barbs[1].1)];
        let away = |p: DVec2| sides.iter().map(|(a, b)| p.distance_to_segment(*a, *b)).fold(f64::INFINITY, f64::min);
        let count = after.len() as f64;
        let square = after.map(|i| away(self.pieces.point(i)).powi(2)).sum::<f64>() / count;
        Some((at, 2.0 * square / ((HAND.barb * longest).powi(2) + self.pieces.floor)))
    }

    /// What it saves that its arcs go on into each other: that a line is a curve is to be said once, and where
    /// the next arc leads follows from the one before.
    pub fn goes_on(&self) -> f64 {
        let bend = |i: usize| self.pieces.bends(&self.stretches[i..=i]);
        let saved = |i: usize| self.before(i).map_or(0.0, |before| HAND.goes_on * (1.0 - unmeant(self.apart(i))) * bend(before).min(bend(i)));
        (0..self.stretches.len()).filter(|i| self.is_smooth(*i)).map(saved).sum()
    }

    /// The angle by which the pieces before and after the beginning of piece `i` part from each other because one
    /// is bent in another way than the other.
    fn apart(&self, i: usize) -> f64 {
        let Some(before) = self.before(i) else { return 0.0 };
        let bend = |i: usize| self.arc(i).map_or(0.0, |arc| arc.sweep.signum() / arc.radius);
        let way = |i: usize| (self.stretches[i].to - self.stretches[i].from) as f64 * self.pieces.step;
        0.5 * (bend(before) - bend(i)).abs() * way(before).min(way(i))
    }
}

/// How little it looks meant that a line turns by this angle: 1 when it does not, 0 when it clearly does.
fn unmeant(angle: f64) -> f64 {
    1.0 / (1.0 + (angle / HAND.shallow_at).powi(4))
}
