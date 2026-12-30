//! What a drawn line was meant to be: the simplest figure that explains it as exactly as a hand draws.
//!
//! There is no list of shapes. A figure is a path of straight lines and arcs, open or closed, with or
//! without the head of an arrow, or it is an ellipse. Each explains the drawn line at a cost:
//! - the **price** of the figure: how many numbers it takes to say what it is ([`numbers`]). A side that is
//!   as long as another one or square to it needs none of its own.
//! - how far the drawn line is **off** it, in units of what a hand usually is ([`hand`]): in place and in
//!   direction along its pieces, at its corners, and where it begins and ends. How rough this hand is
//!   follows from the line itself: being off more than usual is one more number, not a mistake at every
//!   single point.
//!
//! The cheapest explanation is what was meant. Which paths are looked at is found by dynamic programming
//! over all places the line could be divided at ([`pieces`]), once for each of a few weights of being off:
//! from a path that follows everything to one that says only the most important. Corners are where the
//! pieces cross and not points of the line ([`joined`]).
//!
//! What such a figure is called, and whether sides that are nearly the same are made the same, is not asked
//! here.

mod closing;
mod drawn;
mod fit;
mod hand;
mod joined;
mod numbers;
mod pieces;
mod regular;
mod round;
#[cfg(test)]
mod tests;
mod writing;

use std::ops::Range;

use self::drawn::Drawn;
use self::hand::HAND;
use self::joined::Joined;
use self::pieces::{Pieces, Stretch};
use self::writing::{is_surely_writing, Evidence};
use super::figure::{Figure, Node};
use crate::geom::{dist_sq_point_segment, Rect, Vec2};

/// A path has this many pieces at most. Stairs have two for every step.
const MOST_PIECES: usize = 20;
/// The largest weight of being off a path is looked for with, each next one is half of the one before, and
/// how many there are.
const WEIGHT: f64 = 8.0;
const WEIGHTS: i32 = 7;
/// ... and what arcs cost there: in a curve only the first one costs all it is worth.
const BENDS: [Option<f64>; 3] = [Some(1.0), Some(0.25), None];
/// A line whose ends are farther apart than what this costs is not taken for a closed one.
const OPEN: f64 = 10.0;
/// An end piece may be this far off the rest, in the same way, and still be drawn over it once more.
const AGAIN: f64 = 4.0;

/// What a stroke was meant to be.
#[derive(Clone, Debug)]
pub struct Found {
    /// Its clean form.
    pub figure: Figure,
    /// How far (pt) the drawn line was off it, as the root of the mean square.
    pub rough: f32,
}

/// What is asked of the recogniser.
#[derive(Clone, Copy, Debug)]
pub struct Asked {
    /// The figures that are wanted, bits `1 << SHAPE_*`.
    pub mask: u32,
    /// Millimetres on the glass per point of the page: writing has a size on the glass.
    pub glass_mm_per_pt: f32,
    /// The shape tool asks: handwriting is not looked out for.
    pub always: bool,
    /// Height (pt) of what was written last near by, 0 when there are only drawings. `None` when there is
    /// nothing.
    pub writing: Option<f32>,
}

/// A figure and how well it explains the drawn line.
struct Guess {
    figure: Figure,
    /// The points of the drawn line that are its own, without what was drawn beyond it.
    of: Range<usize>,
    /// How many numbers it takes, and how many it would take if none followed from the others.
    price: f64,
    free: f64,
    /// How many pieces it is made of.
    pieces: usize,
    /// How far the drawn line is off it, in units of what a hand usually is, squared and added up.
    off: f64,
    /// How many times on the way a hand is off in another direction.
    parts: f64,
}

impl Guess {
    /// What it costs in all.
    fn cost(&self) -> f64 {
        // The hand is e^u times (squared) as rough as usual. What it is off counts less then, but it had more
        // places to be at, and to be so rough costs, too. The best u by Newton's method.
        let mut u = 0.0f64;
        for _ in 0..8 {
            let off = self.off * (-u).exp();
            u = (u + (off - self.parts - 2.0 * HAND.rougher * u) / (off + 2.0 * HAND.rougher)).max(0.0);
        }
        self.price + self.off * (-u).exp() + self.parts * u + HAND.rougher * u * u
    }
}

/// The cheapest explanation of a drawn line so far.
struct Search<'a> {
    drawn: &'a Drawn,
    /// Square of what a hand is off at least, whatever the size of the piece it draws.
    floor: f64,
    best: Option<(f64, Guess)>,
}

impl Search<'_> {
    fn take(&mut self, guess: Guess) {
        let cost = guess.cost();
        if self.best.as_ref().is_none_or(|(least, _)| cost < *least) {
            self.best = Some((cost, guess));
        }
    }

    /// The ellipse around which the points `of` go. The others cost `beyond`.
    fn round(&mut self, of: Range<usize>, beyond: f64) {
        let Some(round) = round::ellipse(&self.drawn.points[of.clone()], self.drawn.step, self.floor) else { return };
        let (center, size) = (self.drawn.on_page(round.center), self.drawn.size);
        let more = HAND.round + HAND.closed;
        self.take(Guess {
            figure: Figure::Ellipse { center, u: (round.u * size).rounded(), v: (round.v * size).rounded() },
            of,
            price: numbers::of_ellipse(round.u, round.v) + more,
            free: numbers::FREE_OF_ELLIPSE + more,
            pieces: 1,
            off: round.off + beyond,
            parts: round.parts,
        });
    }

    /// Every path along the points of `pieces`; the first of them is number `first` of the drawn line. The
    /// others cost `beyond`.
    fn paths(&mut self, pieces: &Pieces, first: usize, beyond: f64) {
        let closed = pieces.closed;
        let mut before: Vec<Vec<(usize, bool)>> = Vec::new();
        for (level, bends) in (0..WEIGHTS).flat_map(|level| BENDS.map(|bends| (level, bends))) {
            let stretches = pieces.best(WEIGHT * 0.5f64.powi(level), bends);
            let division: Vec<(usize, bool)> = stretches.iter().map(|s| (s.from, s.is_arc())).collect();
            // A closed line has something within.
            let is_path = !stretches.is_empty() && (!closed || stretches.len() + stretches.iter().filter(|s| s.is_arc()).count() > 2);
            if !is_path || stretches.len() > MOST_PIECES || before.contains(&division) {
                continue;
            }
            before.push(division);
            let whole = Joined::new(pieces, &stretches, closed);
            if closed {
                self.path(pieces, &whole, first, false, beyond);
                continue;
            }
            let [before, after] = pieces.slipped(&stretches);
            self.path(pieces, &whole.part(0..stretches.len()).reaching(None), first, false, beyond + before + after);
            self.without_retraced(pieces, &whole, first, beyond + before + after);
            for last in 0..stretches.len() {
                if let Some((tip, off)) = whole.head(last) {
                    self.path(pieces, &whole.part(0..last + 1).reaching(Some(tip)), first, true, beyond + before + off);
                }
            }
        }
    }

    /// The path `joined` along points from number `first` of the drawn line on.
    fn path(&mut self, pieces: &Pieces, joined: &Joined, first: usize, arrow: bool, beyond: f64) {
        let stretches = joined.stretches();
        let closed = pieces.closed;
        let own = |stretches: &[Stretch]| first + stretches[0].from..first + stretches[stretches.len() - 1].to + 1;
        let corners = joined.joints().len() - usize::from(closed);
        let more = if closed { HAND.closed } else { 0.0 } + if arrow { HAND.head } else { 0.0 };
        let bends = stretches.iter().filter(|s| s.is_arc()).count() as f64 + pieces.bends(stretches) - joined.goes_on();
        self.take(Guess {
            figure: Figure::Path {
                nodes: joined.nodes().into_iter().map(|(at, smooth)| Node { at: self.drawn.on_page(at), smooth }).collect(),
                closed,
                arrow,
            },
            of: if closed { first..first + pieces.count() } else { own(stretches) },
            price: numbers::of_path(joined.joints(), closed) + bends + more,
            free: (2.0 + HAND.piece) * corners as f64 + bends + more,
            pieces: stretches.len(),
            off: pieces.off(stretches) + joined.corners() + beyond,
            parts: pieces.turns(stretches),
        });
    }

    /// Who draws a line forth and back has drawn a line.
    fn without_retraced(&mut self, pieces: &Pieces, whole: &Joined, first: usize, mut beyond: f64) {
        let all = whole.stretches();
        let mut left = 0..all.len();
        while left.len() > 1 {
            // What an end piece costs when it is the rest of the path that was meant there.
            let again = |piece: usize, rest: Range<usize>| {
                let rest_start = rest.start;
                let rest = whole.part(rest);
                let (from, to) = (all[piece].from, all[piece].to);
                let off = (from..=to).map(|i| rest.distance(pieces.point(i)).powi(2)).sum::<f64>() / (to + 1 - from) as f64;
                let long = (to - from) as f64 * pieces.step;
                let aim = HAND.aim + HAND.aim_short / long;
                off / ((HAND.again * long).powi(2) + self.floor) + HAND.aimed * (whole.turned_back(piece.max(rest_start)) / aim).powi(2)
            };
            let (begin, end) = (again(left.start, left.start + 1..left.end), again(left.end - 1, left.start..left.end - 1));
            if begin.min(end) > AGAIN {
                return;
            }
            left = if begin < end { left.start + 1..left.end } else { left.start..left.end - 1 };
            beyond += begin.min(end);
            self.path(pieces, &whole.part(left.clone()).reaching(None), first, false, beyond);
        }
    }
}

/// The root of the mean square of the distances of `points` from the line `line`.
fn rough(points: impl ExactSizeIterator<Item = Vec2>, line: &[Vec2]) -> f32 {
    let count = points.len().max(1) as f32;
    let off = |p: Vec2| line.windows(2).map(|side| dist_sq_point_segment(p, side[0], side[1])).fold(f32::INFINITY, f32::min);
    (points.map(off).sum::<f32>() / count).sqrt()
}

/// The figure the stroke through `points` was meant to be, when it is one of those that are asked for and
/// neither writing nor a scribble.
pub fn recognize(points: &[Vec2], asked: &Asked) -> Option<Found> {
    let glass_mm = f64::from(asked.glass_mm_per_pt);
    let drawn = Drawn::new(points, glass_mm)?;
    let size = drawn.size * glass_mm;
    let near = asked.writing.map(|height| f64::from(height) * glass_mm);
    if !asked.always && is_surely_writing(size, near) {
        return None;
    }
    let floor = HAND.floor * HAND.floor + (HAND.glass / size).powi(2);
    let count = drawn.points.len();
    let closings = closing::closings(&drawn.points, drawn.step, floor);
    let mut search = Search { drawn: &drawn, floor, best: None };
    let open = Pieces::new(&drawn.points, drawn.step, floor);
    search.round(0..count, 0.0);
    search.paths(&open, 0, 0.0);
    for closing in closings.into_iter().filter(|closing| closing.cost < OPEN) {
        search.round(closing.of.clone(), closing.cost);
        let pieces = open.closed(closing.of.clone());
        search.paths(&pieces, closing.of.end - pieces.count(), closing.cost);
    }
    let (_, guess) = search.best?;
    let line = guess.figure.polyline();
    let evidence = Evidence {
        size,
        height: f64::from(Rect::from_points(line.iter().copied()).height()) * glass_mm,
        near,
        pieces: guess.pieces as f64,
        off: guess.off / guess.parts,
        saved: guess.free - guess.price,
        closed: guess.figure.is_closed(),
        round: matches!(guess.figure, Figure::Ellipse { .. }),
        arrow: matches!(guess.figure, Figure::Path { arrow: true, .. }),
    };
    let is_wanted = asked.mask & (1 << guess.figure.code()) != 0;
    if !is_wanted || evidence.off > HAND.unlike || !asked.always && evidence.is_writing() {
        return None;
    }
    let own = drawn.points[guess.of].iter().map(|p| drawn.on_page(*p));
    Some(Found { rough: rough(own, &line), figure: regular::made_regular(guess.figure) })
}
