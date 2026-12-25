//! The places of a curve that a finger finds: high and low points, points of inflection, zeros,
//! crossings with other curves; and the holes and restless stretches in which it finds none
//! (`NativeEngine.plotPlaces`).
//!
//! Whatever is named here is true. A zero lies where the sign changes, with both signs beyond
//! doubt ([`super::near`]) and a finite value all over the little piece in between, so that poles,
//! jumps and holes are none; high, low and inflection points are found in the same way from the
//! derivatives. What a dot of the screen hides may be missed.
//!
//! The work has a fixed limit. Where it ends the rest of the axis counts as restless.

use std::cell::Cell;
use std::f64::consts::PI;

use super::expr::Term;
use super::near::Near;

/// What a place is. Several may be true of one; the first that is gives it its letter.
pub const HIGH: u32 = 1;
/// See [`HIGH`]; also at a corner.
pub const LOW: u32 = 2;
/// A point of inflection.
pub const BEND: u32 = 4;
/// A point of inflection where the curve is level; [`BEND`] is set as well.
pub const SADDLE: u32 = 8;
/// A crossing with one of the other curves.
pub const CROSSING: u32 = 16;
/// See [`HIGH`].
pub const ZERO: u32 = 32;
/// The point at x = 0.
pub const Y_AXIS: u32 = 64;
/// Which of the others it crosses: this for the first, twice this for the second, and so on.
pub const WITH: u32 = 256;
/// So many others are looked at, more are left out.
pub const MOST_OTHERS: usize = 16;

/// Least and most dots the axis may have.
const STEPS: (usize, usize) = (256, 4096);
/// The grid starts so many steps outside, so that a zero at a round number lies between two of its
/// places and not on one.
const OFF_GRID: f64 = 1.381_966;
/// Operations that may be spent on the grid of one curve, and on all of it.
const GRID_WORK: usize = 10_000_000;
const WORK: usize = 40_000_000;
/// Where rounding hides the sign on more than this part of a step the curve is flat, and the middle
/// of the stretch is no place.
const FLAT: f64 = 0.5;
/// The height of a place is known better than this part of what the curve reaches one step beside it.
const BLUR: f64 = 0.01;
/// So many steps beside a saddle point the curve is at least so many times as steep as it may be there.
const LEVEL: (f64, f64) = (0.1, 10.0);
/// Around 0 rounding is as coarse as this part of a step away from it, and holes that near to each
/// other are one.
const SAME: f64 = 1e-6;
/// So many places in a row, each nearer than so many steps to the next, are a texture and no
/// places; two of these with less than so many steps between them are one.
const TEXTURE: usize = 5;
const TEXTURE_STEPS: f64 = 2.0;
const TEXTURE_GAP: f64 = 24.0;
/// Most decimals with which an exact number is looked for.
const EXACT_DECIMALS: i32 = 4;
/// A number counts as exact when it is the only one with so many decimals far and wide: what is
/// known about the place is narrower than this part of its last decimal.
const SURE: f64 = 0.01;
/// The same for the multiples of π/12, of which there are most so many.
const SURE_PI: f64 = 1e-6;
const MOST_TWELFTHS: f64 = 1e4;

/// A place of a curve.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Place {
    /// Where it is.
    pub x: f64,
    /// How high the curve is there.
    pub y: f64,
    /// How `x` is written without rounding, `None` when it cannot be.
    pub exact_x: Option<Exact>,
    /// The same for `y`.
    pub exact_y: Option<Exact>,
    /// [`HIGH`], [`LOW`] and the others.
    pub kinds: u32,
}

/// How a number is written that is not rounded.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Exact {
    /// With so many decimals.
    Decimals(i32),
    /// As so many twelfths of π.
    Pi(i32),
}

/// All that is worth knowing about a curve between two places, from left to right.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Places {
    /// The places a finger finds.
    pub places: Vec<Place>,
    /// Single points without a value to which both sides lead: x and the height.
    pub holes: Vec<(f64, f64)>,
    /// From, to: here they are too close together for a finger.
    pub dense: Vec<(f64, f64)>,
}

/// The part of the axis that is looked at, and one dot of it.
#[derive(Clone, Copy, Debug)]
struct Ruler {
    from: f64,
    to: f64,
    step: f64,
}

impl Ruler {
    /// `None` for an axis that has no length, and for one so far from 0 that its dots are no numbers.
    fn new(from: f64, to: f64, steps: usize) -> Option<Ruler> {
        let step = (to - from) / steps as f64;
        let is_fine = step.is_finite() && step > 1e6 * f64::EPSILON * from.abs().max(to.abs()) && step > 1e-200;
        is_fine.then_some(Ruler { from, to, step })
    }

    /// The smallest distance at `x` in which something can still be told apart.
    fn finest(&self, x: f64) -> f64 {
        2.0 * f64::EPSILON * x.abs().max(SAME * self.step)
    }

    fn grid(&self) -> Vec<f64> {
        let steps = ((self.to - self.from) / self.step).round() as usize;
        (0..=steps + 2).map(|i| self.from + (i as f64 - OFF_GRID) * self.step).collect()
    }

    fn has(&self, x: f64) -> bool {
        let slack = 1e-9 * self.step;
        x >= self.from - slack && x <= self.to + slack
    }
}

/// A function or, with `slope`, its derivative.
#[derive(Clone, Copy)]
struct Side<'a> {
    of: &'a Term,
    slope: Option<&'a Term>,
}

impl Side<'_> {
    fn near(&self, x: f64, dx: f64, room: &mut Vec<Near>) -> Near {
        let Some(slope) = self.slope else {
            return self.of.near(x, dx, room);
        };
        let near = slope.near(x, dx, room);
        // At a corner there is no slope, but the curve goes on.
        if near.is_gone() && !self.of.near(x, dx, room).is_gone() {
            Near::UNKNOWN
        } else {
            near
        }
    }

    fn operations(&self) -> usize {
        self.of.operations() + self.slope.map_or(0, Term::operations)
    }
}

/// What is looked at: a [`Side`], or how far one is above another.
struct Line<'a> {
    side: Side<'a>,
    minus: Option<Side<'a>>,
    room: Vec<Near>,
    /// Operations that are left for all lines together.
    work: &'a Cell<usize>,
}

impl<'a> Line<'a> {
    fn new(side: Side<'a>, minus: Option<Side<'a>>, work: &'a Cell<usize>) -> Line<'a> {
        Line { side, minus, room: Vec::new(), work }
    }

    /// The value for every x that is no farther than `dx` from `x`.
    fn near(&mut self, x: f64, dx: f64) -> Near {
        let operations = self.side.operations() + self.minus.map_or(0, |side| side.operations());
        self.work.set(self.work.get().saturating_sub(operations));
        let near = self.side.near(x, dx, &mut self.room);
        match self.minus {
            Some(side) => near.minus(side.near(x, dx, &mut self.room)),
            None => near,
        }
    }

    fn at(&mut self, x: f64) -> Near {
        self.near(x, 0.0)
    }

    /// Whether there is a finite value all the way from `a` to `b`.
    fn runs(&mut self, a: f64, b: f64, ruler: &Ruler) -> bool {
        self.near(0.5 * (a + b), 0.5 * (b - a) + ruler.finest(a.abs().max(b.abs()))).is_known()
    }

    /// Whether the curve goes through the axis at `x` and nowhere else around: from near to far it is on
    /// one side before and on the other, or nowhere, behind it.
    fn crosses(&mut self, x: f64, ruler: &Ruler) -> bool {
        let mut side = |way: f64| {
            let mut looks = (0..8).map(|k| {
                let near = self.at(x + 0.1 * way * ruler.step * 0.25f64.powi(k));
                (near.is_gone(), near.sign())
            });
            let first = looks.next()?;
            (first != (false, 0) && looks.all(|look| look == first)).then_some(first)
        };
        let sides = [side(-1.0), side(1.0)];
        sides[0] != sides[1] && sides.iter().all(Option::is_some)
    }

    fn is_exhausted(&self) -> bool {
        self.work.get() == 0
    }

    /// Closes in on the change of sign between `a` and `b`: the last place with the one sign and the
    /// first with the other. `None` when there is a gap between them.
    fn narrow(&mut self, ruler: &Ruler, mut a: f64, mut b: f64) -> Option<(f64, f64)> {
        let before = self.at(a).sign();
        let mut hidden = None;
        while let Some(middle) = between(ruler, a, b) {
            let near = self.at(middle);
            if near.is_gone() {
                return None;
            }
            match near.sign() {
                0 => {
                    hidden = Some(middle);
                    break;
                }
                sign if sign == before => a = middle,
                _ => b = middle,
            }
        }
        // Rounding hides the sign around here. Where does that begin, and where does it end?
        if let Some(middle) = hidden {
            let (mut left, mut right) = (middle, middle);
            while let Some(x) = between(ruler, a, left) {
                if self.at(x).sign() == before {
                    a = x;
                } else {
                    left = x;
                }
            }
            while let Some(x) = between(ruler, right, b) {
                if self.at(x).sign() == -before {
                    b = x;
                } else {
                    right = x;
                }
            }
        }
        Some((a, b))
    }

    /// Where the sign changes between the places `xs`, which are in order.
    fn changes(&mut self, ruler: &Ruler, xs: &[f64]) -> Vec<Change> {
        let mut found = Vec::new();
        let mut last: Option<(f64, i32)> = None;
        for &x in xs {
            if self.is_exhausted() {
                break;
            }
            let near = self.at(x);
            if near.is_gone() {
                last = None;
                continue;
            }
            let sign = near.sign();
            if sign == 0 {
                continue;
            }
            if let Some((before, _)) = last.filter(|(_, was)| *was != sign) {
                let change = self.narrow(ruler, before, x).filter(|(a, b)| b - a <= FLAT * ruler.step);
                found.extend(change.map(|(a, b)| Change { a, b, sign }));
            }
            last = Some((x, sign));
        }
        found
    }
}

/// The middle of `a` and `b`, as long as there is something left between them.
fn between(ruler: &Ruler, a: f64, b: f64) -> Option<f64> {
    let middle = 0.5 * (a + b);
    (b - a > ruler.finest(a.abs().max(b.abs())) && middle > a && middle < b).then_some(middle)
}

/// A change of sign, to `sign`, somewhere between `a` and `b`.
#[derive(Clone, Copy)]
struct Change {
    a: f64,
    b: f64,
    sign: i32,
}

impl Change {
    fn middle(&self) -> f64 {
        0.5 * (self.a + self.b)
    }
}

/// Something found somewhere between `a` and `b`.
#[derive(Clone, Copy)]
struct Found {
    a: f64,
    b: f64,
    kinds: u32,
}

/// The number with the fewest decimals between `a` and `b`, give or take the last digit of a
/// double, or the multiple of π/12 there.
fn round_number(a: f64, b: f64) -> Option<(f64, Exact)> {
    let slack = 4.0 * f64::EPSILON * a.abs().max(b.abs());
    let (middle, width) = (0.5 * (a + b), b - a);
    let fits = |value: f64| value >= a - slack && value <= b + slack;
    for decimals in 0..=EXACT_DECIMALS {
        let ten = 10f64.powi(decimals);
        let value = (middle * ten).round() / ten;
        if fits(value) && width <= SURE / ten {
            return Some((value + 0.0, Exact::Decimals(decimals)));
        }
    }
    let n = (middle / (PI / 12.0)).round();
    let value = n * (PI / 12.0);
    let is_sure = n != 0.0 && n.abs() < MOST_TWELFTHS && width <= SURE_PI;
    (is_sure && fits(value)).then_some((value, Exact::Pi(n as i32)))
}

/// A curve with its slope and, unless only its zeros matter, the slope of that.
struct Lines<'a> {
    height: Line<'a>,
    slope: Line<'a>,
    bend: Option<Line<'a>>,
}

impl Lines<'_> {
    /// Everything on the curve; what lies on the axis is `zero`.
    fn look(&mut self, ruler: &Ruler, grid: &[f64], zero: u32) -> Vec<Found> {
        let mut found = Vec::new();
        // The curve is steepest where it changes its bend, and rises or falls all the way between
        // two of its tips. With these on the grid nothing close together is missed.
        let mut xs = grid.to_vec();
        self.bends(ruler, &mut xs, &mut found);
        self.tips(ruler, &mut xs, zero, &mut found);
        for change in self.height.changes(ruler, &xs) {
            if self.height.runs(change.a, change.b, ruler) {
                found.push(Found { a: change.a, b: change.b, kinds: zero });
            }
        }
        self.ends(ruler, grid, zero, &mut found);
        found
    }

    fn bends(&mut self, ruler: &Ruler, xs: &mut Vec<f64>, found: &mut Vec<Found>) {
        let Some(bend) = &mut self.bend else {
            return;
        };
        let changes = bend.changes(ruler, xs);
        // Both sides of it, because in between there may be a hole.
        xs.extend(changes.iter().flat_map(|change| [change.a, change.b]));
        xs.sort_by(f64::total_cmp);
        for change in changes {
            let (a, b) = (change.a, change.b);
            if self.height.runs(a, b, ruler) && self.is_smooth(ruler, a, b) {
                found.push(Found { a, b, kinds: if self.is_level(ruler, change) { BEND | SADDLE } else { BEND } });
            }
        }
    }

    /// Whether the slope is 0 where the curve bends to the other side. When rounding hides it, or when
    /// the curve turns too fast to tell, it is not said.
    fn is_level(&mut self, ruler: &Ruler, change: Change) -> bool {
        let (a, b) = (change.a, change.b);
        let slope = self.slope.at(change.middle());
        // One of the two may be so near to the place that nothing bends there.
        let turns = self.bend.as_mut().map_or(0.0, |bend| bend.at(a).most().max(bend.at(b).most()));
        // Beside it the curve is far steeper; where it stands upright it is the other way round.
        let beside = [a - LEVEL.0 * ruler.step, b + LEVEL.0 * ruler.step].map(|x| self.slope.at(x));
        let is_flattest = slope.is_known() && beside.iter().all(|near| near.is_known() && near.v.abs() >= LEVEL.1 * slope.most());
        is_flattest && slope.v.abs() <= slope.e + turns * (b - a)
    }

    /// Whether the curve has the same direction before and behind the piece from `a` to `b`: at a
    /// corner it does not bend the other way, it breaks off.
    fn is_smooth(&mut self, ruler: &Ruler, a: f64, b: f64) -> bool {
        if self.slope.runs(a, b, ruler) {
            return true;
        }
        let aside = 1e-6 * ruler.step.max(b - a);
        let (before, behind) = (self.slope.at(a - aside), self.slope.at(b + aside));
        let slack = before.e + behind.e + 1e-4 * before.v.abs().max(behind.v.abs()) + 1e-4 * aside.sqrt();
        before.is_known() && behind.is_known() && (before.v - behind.v).abs() <= slack
    }

    fn tips(&mut self, ruler: &Ruler, xs: &mut Vec<f64>, zero: u32, found: &mut Vec<Found>) {
        let mut tips = Vec::new();
        for change in self.slope.changes(ruler, xs) {
            let (a, b) = (change.a, change.b);
            if !self.height.runs(a, b, ruler) {
                continue;
            }
            tips.push(change.middle());
            // It only touches the axis when it is 0 there as far as anybody can tell.
            let height = self.height.at(change.middle());
            let steepest = self.slope.at(a).most().max(self.slope.at(b).most());
            let touches = height.is_known() && height.v.abs() <= height.e + steepest * (b - a);
            let tip = if change.sign > 0 { LOW } else { HIGH };
            found.push(Found { a, b, kinds: if touches { tip | zero } else { tip } });
        }
        xs.extend(tips);
        xs.sort_by(f64::total_cmp);
    }

    /// The end of the curve, as of a root, when it lies on the axis itself.
    fn ends(&mut self, ruler: &Ruler, grid: &[f64], zero: u32, found: &mut Vec<Found>) {
        let mut before: Option<(f64, bool)> = None;
        for &x in grid {
            if self.height.is_exhausted() {
                return;
            }
            let gone = self.height.at(x).is_gone();
            if let Some((last, _)) = before.filter(|(_, was)| *was != gone) {
                let (inside, outside) = if gone { (last, x) } else { (x, last) };
                found.extend(self.end(ruler, inside, outside, zero));
            }
            before = Some((x, gone));
        }
    }

    fn end(&mut self, ruler: &Ruler, mut inside: f64, mut outside: f64, zero: u32) -> Option<Found> {
        let inwards = (inside - outside).signum();
        loop {
            let middle = 0.5 * (inside + outside);
            if middle == inside || middle == outside {
                break;
            }
            if self.height.at(middle).is_gone() {
                outside = middle;
            } else {
                inside = middle;
            }
        }
        let (a, b) = (inside.min(outside), inside.max(outside));
        let slack = 1e-12 * ruler.step;
        let round = round_number(a - slack, b + slack).map(|(value, _)| value);
        let end = round.filter(|x| !self.height.at(*x).is_gone()).unwrap_or(inside);
        let height = self.height.at(end);
        // Where it is 0 all the way along there is no place.
        let leaves = self.height.at(end + 0.5 * inwards * ruler.step).sign() != 0;
        let is_zero = height.is_known() && height.may_be_zero() && height.e < 1e-5;
        (leaves && is_zero).then_some(Found { a: a.min(end), b: b.max(end), kinds: zero })
    }
}

/// The places of `term` between `from` and `to`, and its crossings with the `others`. `steps` is how
/// many dots the axis has on the screen, 256 to 4096. `None` when the term cannot be read or there is
/// no such axis; one of the others that cannot be read is left out.
pub fn places(term: &str, others: &[&str], from: f64, to: f64, steps: usize) -> Option<Places> {
    let term = Term::parse(term).ok()?;
    let others: Vec<(usize, Term)> = others.iter().take(MOST_OTHERS).enumerate().filter_map(|(i, other)| Some((i, Term::parse(other).ok()?))).collect();
    places_of(&term, &others, from, to, steps)
}

/// [`places`] of terms that have been read; the others with their numbers.
pub(super) fn places_of(term: &Term, others: &[(usize, Term)], from: f64, to: f64, steps: usize) -> Option<Places> {
    let slope = term.derivative();
    let bend = slope.derivative();
    let operations = 2 * term.operations() + slope.operations() + bend.operations();
    let steps = steps.clamp(STEPS.0, STEPS.1).min((GRID_WORK / operations).max(STEPS.0));
    let ruler = Ruler::new(from, to, steps)?;
    let grid = ruler.grid();
    let work = Cell::new(WORK);

    let of = |slope| Side { of: term, slope };
    let mut lines = Lines {
        height: Line::new(of(None), None, &work),
        slope: Line::new(of(Some(&slope)), None, &work),
        bend: Some(Line::new(of(Some(&bend)), None, &work)),
    };
    let mut found = lines.look(&ruler, &grid, ZERO);
    for (i, other) in others {
        let other_slope = other.derivative();
        let mut lines = Lines {
            height: Line::new(of(None), Some(Side { of: other, slope: None }), &work),
            slope: Line::new(of(Some(&slope)), Some(Side { of: other, slope: Some(&other_slope) }), &work),
            bend: None,
        };
        let crossings = lines.look(&ruler, &grid, CROSSING).into_iter().filter(|f| f.kinds & CROSSING != 0);
        found.extend(crossings.map(|f| Found { kinds: CROSSING | WITH << i, ..f }));
    }
    let Lines { mut height, slope: mut steepness, .. } = lines;
    if from <= 0.0 && to >= 0.0 && height.at(0.0).is_known() {
        found.push(Found { a: 0.0, b: 0.0, kinds: Y_AXIS });
    }
    let places = settle(found, &ruler, &mut height, &mut steepness);
    if work.get() == 0 {
        // Nobody knows what was missed.
        return Some(Places { dense: vec![(from, to)], ..Places::default() });
    }
    let (places, dense) = without_textures(&places, ruler.step);
    let mut holes = holes(term, &ruler, &grid);
    holes.retain(|(x, _)| !dense.iter().any(|(a, b)| x >= a && x <= b));
    Some(Places { places, holes, dense })
}

/// Makes one place of all that was found in the same one, and works out its numbers.
fn settle(mut found: Vec<Found>, ruler: &Ruler, height: &mut Line, slope: &mut Line) -> Vec<Place> {
    found.sort_by(|p, q| (p.a + p.b).total_cmp(&(q.a + q.b)));
    let mut places = Vec::new();
    let mut end = f64::NEG_INFINITY;
    for group in found.chunk_by(|p, q| {
        end = end.max(p.b);
        // Each of them is certainly between its ends, so where these do not meet they are two.
        let is_same = q.a - end <= 4.0 * ruler.finest(q.a);
        if !is_same {
            end = f64::NEG_INFINITY;
        }
        is_same
    }) {
        // The narrowest of them says where it is.
        let Some(best) = group.iter().min_by(|p, q| (p.b - p.a).total_cmp(&(q.b - q.a))) else {
            continue;
        };
        let mut kinds = group.iter().fold(0, |kinds, f| kinds | f.kinds);
        let round = round_number(best.a, best.b).filter(|(x, _)| height.at(*x).is_known());
        let x = round.map_or(0.5 * (best.a + best.b), |(x, _)| x);
        let near = height.at(x);
        if !(ruler.has(x) && near.is_known()) {
            continue;
        }
        // At the place itself the formula of the slope may have no value, as that of |x|.
        let ends = group.iter().fold((x, x), |(a, b), f| (f.a.min(a), f.b.max(b)));
        let known = |x: f64| Some(slope.at(x)).filter(|near| near.is_known()).map(Near::most);
        let steepness = [x, ends.0, ends.1].into_iter().filter_map(known).reduce(f64::max).unwrap_or(1.0);
        let width = best.b - best.a + ruler.finest(x);
        // Where the curve is somewhere else from one number to the next nobody knows how high a place
        // is. It can still be certain that it goes through the axis there, and only there.
        let around =
            [x - ruler.step, x + ruler.step].map(|x| height.at(x)).iter().filter(|near| near.is_known()).fold(near.most(), |most, near| near.most().max(most));
        if near.e + width * steepness > BLUR * around {
            kinds &= if group.iter().any(|f| f.kinds == ZERO) && height.crosses(x, ruler) { ZERO | Y_AXIS } else { Y_AXIS };
        }
        if kinds & (HIGH | LOW) == HIGH | LOW {
            // Both are in here, and nobody can tell which of them is where.
            kinds &= !(HIGH | LOW);
        }
        let off = near.e + if round.is_some() { 0.0 } else { width * steepness };
        let (y, exact_y) = if kinds & ZERO != 0 {
            (0.0, Some(Exact::Decimals(0)))
        } else {
            // A tip at a crooked place may still have a round height.
            match round_number(near.v - off, near.v + off) {
                Some((y, exact @ Exact::Decimals(_))) => (y, Some(exact)),
                _ => (near.v, None),
            }
        };
        places.push(Place { x, y, exact_x: round.map(|(_, exact)| exact), exact_y, kinds });
    }
    places
}

/// Takes out the stretches in which many places follow each other within a few dots, and those of which
/// nothing can be said.
fn without_textures(places: &[Place], step: f64) -> (Vec<Place>, Vec<(f64, f64)>) {
    let mut kept = Vec::new();
    let mut dense: Vec<(f64, f64)> = Vec::new();
    for group in places.chunk_by(|p, q| q.x - p.x < TEXTURE_STEPS * step) {
        if group.len() < TEXTURE {
            kept.extend_from_slice(group);
            continue;
        }
        let (from, to) = (group[0].x, group[group.len() - 1].x);
        match dense.last_mut() {
            Some(last) if from - last.1 < TEXTURE_GAP * step => last.1 = to,
            _ => dense.push((from, to)),
        }
    }
    // What stands between two that became one is in it.
    kept.retain(|p| p.kinds != 0 && !dense.iter().any(|(a, b)| p.x >= *a && p.x <= *b));
    (kept, dense)
}

/// The single points between `from` and `to` where `term` has no value although both sides lead to
/// the same height, with that height.
pub(super) fn holes_between(term: &Term, from: f64, to: f64, steps: usize) -> Vec<(f64, f64)> {
    match Ruler::new(from, to, steps.clamp(STEPS.0, STEPS.1)) {
        Some(ruler) => holes(term, &ruler, &ruler.grid()),
        None => Vec::new(),
    }
}

fn holes(term: &Term, ruler: &Ruler, grid: &[f64]) -> Vec<(f64, f64)> {
    let work = Cell::new(WORK / 4);
    let mut height = Line::new(Side { of: term, slope: None }, None, &work);
    let mut holes: Vec<(f64, f64)> = Vec::new();
    for part in term.risky() {
        let slope = part.derivative();
        let mut lines = Lines {
            height: Line::new(Side { of: &part, slope: None }, None, &work),
            slope: Line::new(Side { of: &part, slope: Some(&slope) }, None, &work),
            bend: None,
        };
        for found in lines.look(ruler, grid, ZERO).into_iter().filter(|f| f.kinds & ZERO != 0) {
            let x = round_number(found.a, found.b).map_or(0.5 * (found.a + found.b), |(x, _)| x);
            let is_new = holes.iter().all(|hole| (hole.0 - x).abs() > SAME * ruler.step);
            if x > ruler.from && x < ruler.to && is_new && !height.runs(found.a.min(x), found.b.max(x), ruler) {
                holes.extend(both_lead_to(&mut height, ruler, x).map(|y| (x, y)));
            }
        }
        if work.get() == 0 {
            // Half of the holes would be worse than none.
            return Vec::new();
        }
    }
    holes.sort_by(|p, q| p.0.total_cmp(&q.0));
    holes
}

/// The height to which the curve leads from both sides of `x`. `None` when it does not, or so slowly
/// or restlessly that it cannot be said.
fn both_lead_to(height: &mut Line, ruler: &Ruler, x: f64) -> Option<f64> {
    // Where rounding takes over early there is more to be seen from farther away.
    [1.0 / 16.0, 1.0, 16.0].into_iter().find_map(|steps| lead_to(height, steps * ruler.step, x))
}

/// The same from `first` on.
fn lead_to(height: &mut Line, first: f64, x: f64) -> Option<f64> {
    /// Each look is at this part of the distance of the one before.
    const CLOSER: f64 = 0.25;
    const TIMES: i32 = 12;
    /// Each time the way that is left has to be shorter than this part of the one before; a root
    /// makes it half as long.
    const SHORTER: f64 = 0.6;
    let mut last: Option<[f64; 2]> = None;
    let mut ways: Vec<[f64; 2]> = Vec::new();
    for k in 0..TIMES {
        let aside = first * CLOSER.powi(k);
        let sides = [height.at(x - aside), height.at(x + aside)];
        // Very close by, rounding takes over; what was seen until then has to do.
        if !sides.iter().all(|side| side.is_known() && side.e <= 1e-7 * (1.0 + side.v.abs())) {
            break;
        }
        let now = sides.map(|side| side.v);
        if let Some(last) = last {
            ways.push([now[0] - last[0], now[1] - last[1]]);
        }
        last = Some(now);
    }
    let [left, right] = last?;
    let noise = 1e-7 * (1.0 + left.abs().max(right.abs()));
    let settles = |side: usize| ways.windows(2).all(|w| w[1][side].abs() <= SHORTER * w[0][side].abs() + noise);
    let rest = ways.last()?.iter().map(|way| way.abs()).fold(0.0, f64::max);
    let is_one = (left - right).abs() <= 4.0 * rest + noise;
    (ways.len() >= 3 && settles(0) && settles(1) && is_one).then(|| {
        let y = 0.5 * (left + right);
        round_number(y - noise, y + noise).map_or(y, |(y, _)| y)
    })
}
