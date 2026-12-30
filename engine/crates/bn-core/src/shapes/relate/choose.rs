//! Which relations were meant: all those together that explain best where the hand has been.
//!
//! What a relation is worth is how much more it is to be believed than chance, as a logarithm. For it
//! speaks how often it is meant and how rarely a hand comes so near by itself; against it how far the
//! figure has to be moved, measured in what a hand is off, and how many others are just as near.

use std::f64::consts::TAU;

use super::collect::{Collector, Found, With};
use super::crowd::Crowd;
use super::form::Form;
use super::relation::{Of, Relation, Sort};
use super::solve::{dot, solve, Basis, Freedom, Slopes, Stand, EXACT};
use super::{hint, odds, Hint, Near, Steadiness, ALSO, HOLD, MORE, MOST_MORE, MOST_WORK, TOLD};
use crate::geom::DVec2;

/// Something that holds the figure.
#[derive(Clone, Copy, Debug)]
pub(crate) struct Held {
    /// See [`Relation::name`].
    pub name: u64,
    /// How much more it was to be believed than chance when it caught.
    evidence: f64,
    /// Where it is to be seen.
    pub hint: Option<Hint>,
    /// It was not so in the figure that was shown before, and is worth telling.
    pub is_new: bool,
}

/// What has been chosen.
#[derive(Clone, Debug)]
pub(crate) struct Choice {
    pub numbers: Vec<DVec2>,
    /// What holds it now, strongest first.
    pub held: Vec<Held>,
}

/// What was meant by a figure with these surroundings, in this hand?
pub(crate) struct Question<'a> {
    pub form: &'a Form,
    pub near: &'a Near,
    pub freedom: Freedom<'a>,
    pub steadiness: Steadiness,
    /// Whether anything but the figure itself may hold it.
    pub catches: bool,
    /// What holds the figure already.
    pub held: &'a [Held],
    /// Nothing new may catch.
    pub only_held: bool,
}

/// A relation that may have been meant.
struct Bid {
    found: Found,
    name: u64,
    /// How far off it the figure is.
    off: f64,
    /// The numbers of the figure it was meant for, one bit for each.
    of: u64,
    /// How much more it is to be believed than chance when nothing had to be moved for it.
    evidence: f64,
    /// And how much more because it holds already.
    hold: f64,
}

impl Bid {
    /// What it is worth when the figure has to go `way` for it.
    fn worth(&self, way: f64) -> f64 {
        self.evidence + self.hold - 0.5 * (way / self.found.spread).powi(2)
    }

    /// And when all that can speak for it is true.
    fn at_best(&self) -> f64 {
        let more = match self.found.with {
            With::Itself | With::Squares => MOST_MORE,
            With::Around if self.found.relation.alike().is_some() => MORE,
            With::Paper if self.found.relation.is_square() => MOST_MORE,
            _ => 0.0,
        };
        self.worth(self.off) + more
    }

    /// How much more there is to be said for it when `taken` are meant.
    fn more<'b>(&self, taken: impl Iterator<Item = &'b Bid>) -> f64 {
        let (with, sort, alike) = (self.found.with, self.found.relation.sort(), self.found.relation.alike());
        let is_like = |other: &&Bid| {
            let same = other.found.with == with;
            match with {
                // A corner that is square may be chance, the third one is not.
                With::Itself => same && other.found.relation.sort() == sort,
                // Whoever has put one corner on the squares does so with the next. But who only puts a figure
                // somewhere has done nothing for its other corners.
                With::Squares => same && self.of & other.of != 0,
                // Two lines that are alike in one way are likely to be so in the other.
                With::Around => same && alike.is_some() && other.found.relation.alike() == alike,
                // And what is square in itself is mostly so on the paper.
                With::Paper => other.found.with == With::Itself && self.found.relation.is_square() && other.found.relation.is_square(),
            }
        };
        let (mut like, mut is_laid) = (0.0, false);
        for other in taken {
            if is_like(&other) {
                // The squares are also there for somebody who does not care: what is in doubt itself says less
                // for others.
                like += if with == With::Squares { 1.0 / (1.0 + (-other.worth(other.off)).exp()) } else { 1.0 };
            }
            is_laid |= other.found.with == With::Paper;
        }
        // One direction lays the figure on the paper. What the others have to the paper then, they have to that one.
        if with == With::Paper && is_laid { odds::SQUARE.ln() } else { (like * MORE).min(MOST_MORE) }
    }
}

/// Relations that come to the same speak for each other by no more than this (as a logarithm).
const TOGETHER: f64 = 2.0;

/// Relations that go together, and what the figure is with them.
struct Reading {
    /// The order in which they were looked at.
    order: Vec<usize>,
    /// In the order they were taken.
    taken: Vec<usize>,
    /// What the figure was, and how much was said for it, before each of them.
    before: Vec<(Stand, f64)>,
    refused: Vec<usize>,
    stand: Stand,
    total: f64,
    /// How many relations had to be looked at for it.
    work: usize,
}

/// How many times as likely a hand is where it is when it means any line of a row, compared with one that means
/// only the nearest, which is `off` it. From line to line it is 1, and `wide` times what a hand is off.
fn rows_of(off: f64, wide: f64) -> f64 {
    if wide <= 1.0 {
        // The hand could be anywhere.
        return (0.5 * (off * wide).powi(2)).exp();
    }
    (-3..=3).map(|k| (-0.5 * wide * wide * ((off - f64::from(k)).powi(2) - off * off)).exp()).sum()
}

/// `order` with `first` at the beginning.
fn led_by(mut first: Vec<usize>, order: &[usize]) -> Vec<usize> {
    let n = first.len();
    first.extend(order.iter().filter(|i| !first[..n].contains(i)).copied().collect::<Vec<_>>());
    first
}

impl Question<'_> {
    /// The figure with the numbers `raw`, placed by a hand at `hand`, as it was meant. `shown` is what it was
    /// before. `None` when the figure or the hand says nothing.
    pub fn answer(&self, raw: &[DVec2], hand: DVec2, shown: &[DVec2]) -> Option<Choice> {
        let raw = self.freedom.stand(raw, hand);
        // What a figure is by its nature is no question.
        let fixed: &[Relation] = if self.form.is_ellipse { &[Relation::Axes] } else { &[] };
        let drawn = solve(self.form, &self.freedom, fixed, &raw, &raw)?;
        let bids = self.bids(&drawn)?;
        let mut order: Vec<usize> = (0..bids.len()).collect();
        order.sort_by(|i, k| bids[*k].at_best().total_cmp(&bids[*i].at_best()).then(bids[*i].name.cmp(&bids[*k].name)));
        let read = |order: Vec<usize>, begun: Option<(&Reading, usize)>| self.read(&bids, order, &drawn, fixed, begun);
        let mut best = read(order.clone(), None);
        let mut work = best.work;
        let is_better = |other: &Reading, best: &Reading| other.total > best.total + 1e-6;
        if self.is_drawn() {
            // The form may be meant and not the places, although each of these is surer.
            let own = order.iter().copied().filter(|i| bids[*i].found.with == With::Itself).collect();
            let other = read(led_by(own, &order), None);
            work += other.work;
            if is_better(&other, &best) {
                best = other;
            }
        }
        // What did not fit may be the better beginning, and what was taken may stand in the way of more.
        while work < MOST_WORK {
            let leads = best.refused.iter().take(4).map(|lead| (led_by(vec![*lead], &order), None));
            let without = (0..best.taken.len()).rev().map(|k| (best.order.iter().copied().filter(|i| *i != best.taken[k]).collect(), Some(k)));
            let others: Vec<(Vec<usize>, Option<usize>)> = leads.chain(without).collect();
            let mut found: Option<Reading> = None;
            for (order, begun) in others {
                if work >= MOST_WORK {
                    break;
                }
                let is_lead = begun.is_none();
                let first = order.first().copied();
                let other = read(order, begun.map(|k| (&best, k)));
                work += other.work;
                // A beginning that is no beginning changes nothing.
                if (!is_lead || other.taken.first() == first.as_ref()) && is_better(&other, found.as_ref().unwrap_or(&best)) {
                    found = Some(other);
                }
            }
            let Some(other) = found else { break };
            best = other;
        }
        Some(self.choice(best, &bids, &order, shown))
    }

    /// The figure was drawn just now, and all of it is open.
    fn is_drawn(&self) -> bool {
        matches!(self.freedom, Freedom::All(_))
    }

    /// Everything that may have been meant by `drawn`.
    fn bids(&self, drawn: &Stand) -> Option<Vec<Bid>> {
        let names: Vec<u64> = self.held.iter().map(|held| held.name).collect();
        let mut slopes = Slopes::new(self.form, &self.freedom, drawn)?;
        let collector = Collector::new(self.form, self.near, &drawn.numbers, self.steadiness, slopes.moving(), &names);
        let mut crowd = Crowd::new(drawn.free.len(), self.is_drawn());
        let mut bids: Vec<(usize, Bid)> = Vec::new();
        let mut rows = [Vec::new(), Vec::new()];
        for mut found in collector.collect(self.catches) {
            slopes.of(&found.relation, &mut rows);
            let slope = dot(&rows[0], &rows[0]).max(dot(&rows[1], &rows[1])).sqrt();
            if slope < 1e-3 {
                continue; // Whatever the hand does, it stays as it is.
            }
            if !self.is_drawn() {
                // What goes less far than the hand is not what the hand looks at.
                found.odds *= slope.min(1.0).powi(found.relation.rank() as i32);
            }
            found.spread *= match self.freedom {
                // The hand places itself, and the figure goes with it.
                Freedom::Hand(_) => slope.max(0.5),
                // A place that changes much faster than the figure, as the centre of a short arc does, is not as
                // sure as what was drawn. Two places together change twice as fast as they do.
                Freedom::All(_) if matches!(found.relation.sort(), Sort::Place | Sort::Direction) => (0.5 * slope).max(1.0),
                Freedom::All(_) => 1.0,
            };
            let gap = self.form.gap(&found.relation, &drawn.numbers);
            let off = gap[0].hypot(gap[1]);
            let rank = found.relation.rank();
            let at = crowd.add(&found, off, &rows[..rank], &gap);
            // Whoever means the squares means one of them: where they are smaller than what a hand is off, the
            // nearest is still the best guess.
            let chance: f64 = gap[..rank].iter().map(|gap| {
                let alone = found.span / (TAU.sqrt() * found.spread);
                if found.with == With::Squares { alone.max(1.0) * rows_of(gap / found.span, found.span / found.spread) } else { alone }
            }).product();
            let name = found.relation.name();
            let held = self.held.iter().find(|held| held.name == name);
            if self.only_held && held.is_none() {
                continue;
            }
            let evidence = (found.odds * chance).ln();
            let of = if self.is_drawn() { u64::MAX } else { self.form.numbers_of(&found.relation) };
            let bid = Bid { name, off, of, evidence, hold: if held.is_some() { HOLD } else { 0.0 }, found };
            // Most are too far off, whatever else there is.
            let is_own = self.is_drawn() && bid.found.with == With::Itself && bid.worth(0.5 * bid.off) > 0.0;
            if (held.is_some() || is_own || bid.at_best() + TOGETHER > 0.0) && bids.iter().all(|(_, other)| other.name != name) {
                bids.push((at, bid));
            }
        }
        crowd.gather(0.3 * self.steadiness.spread);
        for (at, bid) in &mut bids {
            bid.evidence += crowd.together(*at).ln().min(TOGETHER) - crowd.around(*at).ln();
            if let Some(held) = self.held.iter().find(|held| held.name == bid.name) {
                // Only by going away a hand can say that it does not mean it any more, not by what else has come
                // near.
                bid.evidence = bid.evidence.max(held.evidence);
            }
        }
        // What the form is too far off may still be near when other things have been put right.
        let is_open = |bid: &Bid| bid.at_best() > 0.0 || self.is_drawn() && bid.found.with == With::Itself;
        Some(bids.into_iter().map(|(_, bid)| bid).filter(is_open).collect())
    }

    /// Takes one relation after the other that fits those taken before and is worth its way. `begun`: the first so
    /// many are those of another reading.
    fn read(&self, bids: &[Bid], order: Vec<usize>, drawn: &Stand, fixed: &[Relation], begun: Option<(&Reading, usize)>) -> Reading {
        let mut reading = Reading { order, taken: Vec::new(), before: Vec::new(), refused: Vec::new(), stand: drawn.clone(), total: 0.0, work: 0 };
        if let Some((other, k)) = begun {
            reading.taken.extend(&other.taken[..k]);
            reading.before.extend_from_slice(&other.before[..k]);
            (reading.stand, reading.total) = other.before[k].clone();
        }
        let mut relations = fixed.to_vec();
        relations.extend(reading.taken.iter().map(|i| bids[*i].found.relation));
        let mut rows = [Vec::new(), Vec::new()];
        let Some((mut slopes, mut basis)) = self.look(&relations, &reading.stand, drawn) else { return reading };
        // What was refused may be worth it when others of its sort have been taken.
        loop {
            let before = reading.taken.len();
            reading.refused.clear();
            for at in 0..reading.order.len() {
                let i = &reading.order[at].clone();
                if reading.taken.contains(i) || basis.rank() >= drawn.free.len() {
                    continue;
                }
                let bid = &bids[*i];
                let relation = &bid.found.relation;
                if !self.is_in_sight(&bid.found, &reading.stand) {
                    continue;
                }
                let gap = self.form.gap(relation, &reading.stand.numbers);
                let more = bid.more(reading.taken.iter().map(|i| &bids[*i]));
                // For its form a figure is not charged again what the others have moved already.
                let off = if self.is_drawn() && bid.found.with == With::Itself { bid.off.min(gap[0].hypot(gap[1])) } else { bid.off };
                if bid.worth(off) + more <= 0.0 {
                    if gap[0].hypot(gap[1]) > self.steadiness.eye {
                        reading.refused.push(*i);
                    }
                    continue;
                }
                let gone: Vec<f64> = reading.stand.free.iter().zip(&drawn.free).map(|(a, b)| a - b).collect();
                slopes.of(relation, &mut rows);
                reading.work += 1;
                let mut with = basis.clone();
                let new = (0..relation.rank()).filter(|k| with.push(&rows[*k], dot(&rows[*k], &gone) - gap[*k])).count();
                if new == 0 {
                    // It is true by what has been taken, or cannot be.
                    if gap[0].hypot(gap[1]) > self.steadiness.eye {
                        reading.refused.push(*i);
                    }
                    continue;
                }
                let share = new as f64 / relation.rank() as f64;
                let sure = bid.evidence + bid.hold;
                let reach = if matches!(bid.found.with, With::Around | With::Squares) { self.steadiness.reach } else { f64::INFINITY };
                let worth = |free: &[f64]| {
                    let step: Vec<f64> = free.iter().zip(&reading.stand.free).map(|(a, b)| a - b).collect();
                    let way = self.freedom.farthest(&step);
                    if way > reach {
                        return 0.0;
                    }
                    (sure + more) * share - sure + bid.worth(way.max(off))
                };
                let free: Vec<f64> = with.way().iter().zip(&drawn.free).map(|(way, from)| from + way).collect();
                if worth(&free) > 0.0 {
                    relations.push(*relation);
                    // About four steps, each with all of them.
                    reading.work += 4 * relations.len();
                    let stand = solve(self.form, &self.freedom, &relations, drawn, &reading.stand);
                    let taken = stand.filter(|stand| self.is_whole(stand, drawn, &relations)).map(|stand| (worth(&stand.free), stand));
                    if let Some((worth, stand)) = taken.filter(|(worth, _)| *worth > 0.0) {
                        if let Some(looked) = self.look(&relations, &stand, drawn) {
                            (slopes, basis) = looked;
                            reading.before.push((std::mem::replace(&mut reading.stand, stand), reading.total));
                            reading.total += worth;
                            reading.taken.push(*i);
                            continue;
                        }
                    }
                    relations.pop();
                }
                reading.refused.push(*i);
            }
            if reading.taken.len() == before {
                break;
            }
        }
        // Also what this reading was begun without.
        let others = bids.iter().enumerate().filter(|(i, bid)| !reading.taken.contains(i) && self.is_in_sight(&bid.found, &reading.stand));
        for (_, bid) in others {
            let [x, y] = self.form.gap(&bid.found.relation, &reading.stand.numbers);
            let gap = x.hypot(y);
            reading.total += if gap < self.steadiness.eye {
                // What comes true by itself speaks for the reading. Less, the more it is off: what lies at the
                // limit of what is seen must not come and go.
                ALSO * (1.0 - gap / self.steadiness.eye)
            } else if self.is_drawn() && bid.found.with == With::Itself {
                // And against it what the figure nearly is in the end, but is not: nobody draws that.
                -bid.worth(gap).max(0.0)
            } else {
                0.0
            };
        }
        reading
    }

    /// A round shows that it touches one of the printed lines only where an axis of it ends.
    fn is_in_sight(&self, found: &Found, stand: &Stand) -> bool {
        match (found.with, found.relation) {
            (With::Squares, Relation::Touches { line: Of::There(line), round: Of::Own(i), .. }) => {
                self.form.round(i, &stand.numbers).has_tip(line.direction().perp(), self.steadiness.eye)
            }
            _ => true,
        }
    }

    /// How gaps change at `stand`, and what `relations` say there.
    fn look(&self, relations: &[Relation], stand: &Stand, drawn: &Stand) -> Option<(Slopes<'_>, Basis)> {
        let mut slopes = Slopes::new(self.form, &self.freedom, stand)?;
        let mut basis = Basis::new(drawn.free.len());
        let gone: Vec<f64> = stand.free.iter().zip(&drawn.free).map(|(a, b)| a - b).collect();
        let mut rows = [Vec::new(), Vec::new()];
        for relation in relations {
            let gap = self.form.gap(relation, &stand.numbers);
            slopes.of(relation, &mut rows);
            for k in 0..relation.rank() {
                basis.push(&rows[k], dot(&rows[k], &gone) - gap[k]);
            }
        }
        Some((slopes, basis))
    }

    /// Whether the figure is still what was drawn: no part of it is gone, and nothing is farther away than a
    /// hand can be off.
    fn is_whole(&self, stand: &Stand, drawn: &Stand, relations: &[Relation]) -> bool {
        let gone: Vec<f64> = stand.free.iter().zip(&drawn.free).map(|(a, b)| a - b).collect();
        if self.freedom.farthest(&gone) > self.steadiness.farthest(self.form.size(&drawn.numbers)) {
            return false;
        }
        let is_kept = |now: DVec2, before: DVec2| {
            let (now, before) = (now.dot(before), before.dot(before));
            before <= self.steadiness.eye.powi(2) || (0.5 * before..=2.0 * before).contains(&now)
        };
        let form = self.form;
        let lines = (0..form.edges.len()).filter(|i| form.edges[*i].is_drawn).map(|i| (form.line(i, &stand.numbers), form.line(i, &drawn.numbers)));
        if !lines.into_iter().all(|(now, before)| is_kept(now.b - now.a, before.b - before.a)) {
            return false;
        }
        if form.is_ellipse {
            let (now, is_circle) = (&stand.numbers, form.round(0, &stand.numbers).is_circle(self.steadiness.eye));
            // Nothing holds the axes of a drawn figure that has none. A hand that pulls at one has it.
            return (1..3).all(|i| is_kept(now[i], drawn.numbers[i])) && !(is_circle && self.is_drawn() && relations.iter().any(Relation::is_of_axes));
        }
        true
    }

    fn choice(&self, reading: Reading, bids: &[Bid], order: &[usize], shown: &[DVec2]) -> Choice {
        let numbers = reading.stand.numbers.clone();
        let is_true = |relation: &Relation, numbers: &[DVec2]| {
            let [x, y] = self.form.gap(relation, numbers);
            x.abs().max(y.abs()) <= 10.0 * EXACT
        };
        // Whether the hand has nothing left to decide.
        let ranks = reading.taken.iter().map(|i| bids[*i].found.relation.rank());
        let is_settled = ranks.sum::<usize>() >= reading.stand.free.len();
        let mut taken = reading.taken.clone();
        taken.sort_by(|i, k| bids[*k].evidence.total_cmp(&bids[*i].evidence).then(bids[*i].name.cmp(&bids[*k].name)));
        let count = taken.len();
        // What only looks true does not hold: it would catch again as soon as it is let go.
        taken.extend(order.iter().filter(|i| !reading.taken.contains(i) && is_true(&bids[**i].found.relation, &numbers) && self.is_in_sight(&bids[**i].found, &reading.stand)));
        let held = taken.iter().enumerate().map(|(at, i)| {
            let Bid { found, name, evidence, .. } = &bids[*i];
            let was_held = self.held.iter().any(|held| held.name == *name);
            // What follows from the rest needs no hint, and what a figure just drawn has with itself is seen.
            let shows = at < count && !(self.is_drawn() && found.with == With::Itself);
            Held {
                name: *name,
                evidence: *evidence,
                hint: if shows { hint::of(self.form, &found.relation, &numbers, self.steadiness.mark) } else { None },
                is_new: shows && !was_held && (is_settled || *evidence > TOLD) && !is_true(&found.relation, shown),
            }
        });
        Choice { held: held.collect(), numbers }
    }
}
