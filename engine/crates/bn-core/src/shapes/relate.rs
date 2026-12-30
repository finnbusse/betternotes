//! Relations between figures: what makes a circle round, a line end on a corner and a side lie on the squares
//! of the paper, without knowing any of these cases.
//!
//! Every figure is made of a few features, points, lines and rounds ([`form`]), and so are the figures around
//! it and the grid of the paper. Between features there are few relations ([`relation`]), each no more than how
//! far one is off it. The hand has drawn something that nearly has some of them; those are made true together,
//! with the smallest change there is ([`solve`]). Nothing in here knows a kind of shape or a constellation: a
//! circle that touches four lines, the altitude of a triangle or a tangent come out because that is what is
//! nearly there.
//!
//! **What a hand means when much is possible** ([`choose`]). For a relation speaks how rarely a hand comes that
//! near by accident, compared with how near it comes when it means it. A point that is on a corner to half a
//! millimetre has little chance to be there by accident; one that is so near to a line of squared paper has
//! much. So nothing needs a rank: the corner of another figure outweighs a point of the grid beside it because
//! corners are rare and grid points are everywhere, and at a high zoom, where the squares are far apart on the
//! glass, the grid gains. A coarse scale outweighs a fine one, so 45° has to be nearer than level, and whole
//! squares outweigh halves. Where many targets are close together each says less, and reaches less far. A rough
//! drawing is off its own form by more, which widens what may be meant, but not what it is worth. And one thing
//! that is true makes others of its sort more likely: three square corners, or three on the grid, are no accident,
//! and what is square in itself mostly stands square on the paper. The squares are there for somebody who does not
//! care about them, too: one of them that is in doubt says less for the next.
//!
//! **The squares, however large they are shown.** Whoever means the squares means one of them, and which one is a
//! smaller question than whether. So what speaks for them is how near the hand is to any of their lines: where they
//! are large on the glass only the nearest counts, and what is between them is free. Where they are not much larger
//! than what a hand is off, as on a phone that shows a page as wide as it is, it always is near one, and the
//! nearest is the best guess: farther than that hand is off nothing goes there.
//!
//! What a figure nearly is in the end, and is not, speaks against a reading: nobody draws a circle that is not quite
//! round. And what others have moved already for their own sake is not charged again.
//!
//! Relations that come to the same are one target ([`crowd`]): a corner that lies on two lines is surer than either
//! of them, but not a rival of itself. What the paper has is everywhere, so it counts as present wherever it is
//! looked for. The axes of an ellipse are meant only as far as it is likely that no circle was meant. And who pulls
//! something looks at what is under the hand: what goes less far than the hand itself is worth less. An oblique
//! ellipse does not show where it reaches farthest, so it touches no printed line there.
//!
//! All numbers of this are below. How far something reaches is none of them, it follows.

mod choose;
mod collect;
mod crowd;
mod form;
mod hint;
mod relation;
mod solve;

pub(super) use choose::{Choice, Held, Question};
pub(super) use form::{numbers, with_numbers, Form, Line, Place, Round, MOST_NUMBERS};
pub use hint::Hint;
pub(super) use solve::{is_finite, Freedom};

use crate::geom::{dvec2, DVec2};
use crate::snapping::PaperGrid;

/// How far (mm on the glass, standard deviation) a hand is off a place it aims at with a stroke, and when it
/// moves something and sees where it is.
const AIM: f64 = 0.6;
const PLACE: f64 = 0.5;
/// How far (a share of its size) a careful drawing is off its own form, and how much more for every share of its
/// size that its line has wobbled. Measured with 330 rectangles drawn with a pen: with a wobble of 0.5, 0.7, 0.9
/// and 1.3 % their corners are 5, 5, 6 and 9° off.
const CARE: f64 = 0.03;
const WOBBLE: f64 = 13.0;
/// However hasty a hand is, it is not off its own form by more than this share.
const HASTE: f64 = 0.1;
/// For what is around it a figure goes no farther than so many times what its line was off itself and a hand is off a
/// place.
const REACH: f64 = 3.0;
/// Other figures have a place where a hand could go every so many mm of the glass.
pub(super) const SIGHT: f64 = 14.0;
/// What nobody sees on the glass (mm).
pub(super) const EYE: f64 = 0.02;
/// Lines of paper that are closer together than this on the glass (mm) nobody can tell apart; a board prints fewer
/// there (6 dp, `PaperGeometry.LOD_SCREEN_SPACING_DP`).
const FINE: f64 = 0.95;
/// How far (mm on the glass) a hint goes on beyond what it is about.
const MARK: f64 = 6.0;
/// Whoever has meant one relation has meant the next one of its sort three times as often (as a logarithm), and
/// at most nine times.
const MORE: f64 = 1.1;
const MOST_MORE: f64 = 2.0 * MORE;
/// What holds is this much surer (as a logarithm) than it was when it caught: it lets go about a third farther
/// away than it catches.
const HOLD: f64 = 2.0;
/// What comes true by itself speaks this much for what has been chosen.
const ALSO: f64 = 0.3;
/// What is four times as likely as accident (as a logarithm) is worth telling when it catches, and so is whatever
/// leaves the hand nothing to decide. A single line of squared paper is neither.
const TOLD: f64 = 1.4;
/// A figure is read in other ways, too, until so many relations have been looked at: a hand waits for the answer. What
/// has many corners gets no more than the first reading or two.
const MOST_WORK: usize = 4000;
/// A drawing with more nodes than this is a curve of its own, and stays as it was drawn.
pub(super) const MOST_DRAWN: usize = 24;

/// How often something is meant, when it is there.
mod odds {
    use super::form::Line;
    use crate::geom::DVec2;

    /// A right angle of the figure itself, or two sides that run alongside.
    pub const SQUARE: f64 = 0.4;
    /// The same length as something else.
    pub const LENGTH: f64 = 0.4;
    /// The same angle at two corners: mostly their sides say it already.
    pub const ANGLE: f64 = 0.15;
    /// Who draws a round in one go mostly means a circle.
    pub const CIRCLE: f64 = 3.0;
    /// A line that goes on as an arc, or ends on a round, without a kink.
    pub const LEAVES: f64 = 0.6;
    /// Something nobody sees, like the axis of an ellipse.
    pub const THOUGHT: f64 = 0.4;
    /// A line that goes past a point which is there already.
    pub const PASSED: f64 = 0.4;
    /// Likeness to something the figure does not hang together with.
    pub const APART: f64 = 0.4;
    /// The squares of the paper: whoever draws on them means them as often as not.
    pub const PRINTED: f64 = 1.0;
    /// Half a square instead of a whole one.
    pub const HALF: f64 = 0.5;
    /// Directions on the paper: a scale in degrees, and how often it is the one that is meant.
    pub const TURNS: [(f64, f64); 4] = [(90.0, 0.5), (45.0, 0.3), (30.0, 0.2), (15.0, 0.1)];

    /// A place on a line: on the line itself, or where it would go on, the less the farther out.
    pub fn along(line: &Line, p: DVec2) -> f64 {
        let t = line.along(p);
        let beyond = (-t).max(t - 1.0);
        if beyond <= 0.0 { 1.0 } else { (0.5 - 0.5 * beyond).max(0.0) }
    }
}

/// How exactly a hand draws, on the page.
#[derive(Clone, Copy, Debug)]
pub(super) struct Steadiness {
    /// How far it is off a place it means (standard deviation, pt).
    spread: f64,
    /// How far it is off a direction or a size, as a share.
    share: f64,
    /// Farther than this (pt) nothing goes for what is not its own.
    reach: f64,
    /// See [`SIGHT`], [`EYE`] and [`MARK`], in pt.
    sight: f64,
    eye: f64,
    mark: f64,
}

impl Steadiness {
    /// Of a figure `size` pt large that was drawn just now, its line `rough` pt off its clean form. `glass` is how
    /// many mm of the glass a pt is.
    pub fn drawing(glass: f64, size: f64, rough: f64) -> Steadiness {
        let share = CARE.hypot(WOBBLE * rough / size.max(1e-6)).min(HASTE);
        // What is small is not drawn as if it were large.
        let spread = (AIM / glass).min(HASTE * size);
        Steadiness { spread, share, reach: REACH * spread.hypot(rough), ..Steadiness::placing(glass) }
    }

    /// Of a hand that moves something.
    pub fn placing(glass: f64) -> Steadiness {
        Steadiness { spread: PLACE / glass, share: 0.0, reach: f64::INFINITY, sight: SIGHT / glass, eye: EYE / glass, mark: MARK / glass }
    }

    /// False when there is no measure for a hand: nothing is drawn yet, or nothing is known of the glass.
    pub fn is_sound(&self) -> bool {
        self.spread > 0.0 && self.spread.is_finite() && self.share.is_finite()
    }

    /// How far it is off a direction or a size (standard deviation, pt), of something `length` long.
    fn of_form(&self, length: f64) -> f64 {
        self.spread.hypot(self.share * length)
    }

    /// Farther than this (pt) nothing of a figure of this size is moved.
    fn farthest(&self, size: f64) -> f64 {
        4.0 * self.spread.hypot(0.5 * self.share * size)
    }
}

/// The printed grid.
#[derive(Clone, Copy, Debug)]
pub(super) struct Grid {
    paper: PaperGrid,
    origin: DVec2,
    /// From line to line, 0 where there are none.
    step: DVec2,
}

impl Grid {
    /// `None` when the paper has no lines. `glass` is how many mm of the glass a pt is: of lines that are too close
    /// together there only every second counts, or every fourth, as a board prints them.
    pub fn of(paper: &PaperGrid, glass: f64) -> Option<Grid> {
        let (origin, step) = paper.origin_and_step();
        let has = |origin: f32, step: f32| origin.is_finite() && step.is_finite() && step > 0.0;
        let (x, y) = (has(origin.x, step.x), has(origin.y, step.y));
        let seen = |step: f32| (FINE / (glass * f64::from(step))).log2().ceil().max(0.0).exp2() * f64::from(step);
        let grid = Grid {
            paper: *paper,
            origin: dvec2(if x { origin.x.into() } else { 0.0 }, if y { origin.y.into() } else { 0.0 }),
            step: dvec2(if x { seen(step.x) } else { 0.0 }, if y { seen(step.y) } else { 0.0 }),
        };
        (x || y).then_some(grid)
    }

    /// The width of its squares, `None` when it has none.
    fn square(&self) -> Option<f64> {
        (self.step.x > 0.0 && (self.step.x - self.step.y).abs() < 1e-3 * self.step.x).then_some(self.step.x)
    }

    fn upright(&self, x: f64) -> Option<f64> {
        (self.step.x > 0.0).then(|| self.origin.x + ((x - self.origin.x) / self.step.x).round() * self.step.x)
    }

    fn level(&self, y: f64) -> Option<f64> {
        (self.step.y > 0.0).then(|| self.origin.y + ((y - self.origin.y) / self.step.y).round() * self.step.y)
    }

    /// Its lines next to `p`, each with the way to the next one, as far as they are printed there.
    fn lines_at(&self, p: DVec2) -> impl Iterator<Item = (Line, f64)> {
        let o = self.origin;
        let upright = self.upright(p.x).filter(|x| self.paper.has(*x, p.y)).map(|x| (Line { a: dvec2(x, o.y), b: dvec2(x, o.y + 1.0) }, self.step.x));
        let level = self.level(p.y).filter(|y| self.paper.has(p.x, *y)).map(|y| (Line { a: dvec2(o.x, y), b: dvec2(o.x + 1.0, y) }, self.step.y));
        upright.into_iter().chain(level)
    }

    /// Where two of its lines cross next to `p`, and the way to the next such place.
    fn point_at(&self, p: DVec2) -> Option<(DVec2, f64)> {
        let at = dvec2(self.upright(p.x)?, self.level(p.y)?);
        self.paper.has(at.x, at.y).then_some((at, self.step.x.min(self.step.y)))
    }

    /// The unit vectors square to its lines.
    fn directions(&self) -> impl Iterator<Item = DVec2> {
        [(self.step.x, dvec2(1.0, 0.0)), (self.step.y, dvec2(0.0, 1.0))].into_iter().filter(|(step, _)| *step > 0.0).map(|(_, n)| n)
    }
}

/// A point that is there already, and how often somebody means it.
#[derive(Clone, Copy, Debug)]
pub(super) struct Spot {
    pub at: DVec2,
    pub odds: f64,
}

/// What there is near a figure.
#[derive(Clone, Debug, Default)]
pub(super) struct Near {
    pub spots: Vec<Spot>,
    /// Lines, and how often somebody means them.
    pub lines: Vec<(Line, f64)>,
    pub rounds: Vec<Round>,
    pub grid: Option<Grid>,
}

#[cfg(test)]
mod tests;
