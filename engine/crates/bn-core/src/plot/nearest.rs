//! The point under a finger that moves along a curve (`NativeEngine.plotNearest`): the nearest place
//! of the curve on the screen, without ever changing to another branch.
//!
//! The curve is followed in steps of about two dp, from the last place in both directions, as far as
//! the finger can have gone. A gap, a jump and the edge of the axes end the way; a single missing
//! point does not.

use super::expr::{Evaluator, Term};

/// Length of a step along the curve, and of the longest one that is taken for a line, in dp.
const STEP: f64 = 2.0;
const LONGEST: f64 = 6.0;
/// How far the curve is followed from the last place on, beside the way of the finger, in dp; and the
/// longest way a finger makes between two looks.
const WINDOW: f64 = 24.0;
const LONGEST_WAY: f64 = 1_000.0;
/// Distance of the two places between which a slope is taken first, in dp.
const LITTLE: f64 = 0.05;
/// Distance of the places at which a curve is looked for where none is on the axes, in dp.
const DOT: f64 = 0.5;
/// How often a step is halved at most where the curve ends or is very steep.
const HALVINGS: usize = 48;
/// Halvings of the last piece by the golden section: its 12 dp become less than a thousandth.
const REFINEMENTS: usize = 24;
/// Operations of one look while the finger moves, and when it comes down, at most: a curve that
/// runs up and down faster than that ends where they are used up.
const WORK: usize = 400_000;
const WORK_DOWN: usize = 20_000_000;
/// The same as evaluations, whatever the term.
const LOOKS: (usize, usize) = (400, 100_000);

/// The part of the plane that is on the axes, and how large a unit is on the screen.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct View {
    /// Smallest x.
    pub left: f64,
    /// Largest x.
    pub right: f64,
    /// Smallest y.
    pub low: f64,
    /// Largest y.
    pub high: f64,
    /// dp per unit of x.
    pub scale_x: f64,
    /// dp per unit of y.
    pub scale_y: f64,
}

impl View {
    /// Whether there is anything to see.
    fn is_valid(&self) -> bool {
        let numbers = [self.left, self.right, self.low, self.high, self.scale_x, self.scale_y];
        let is_sound = numbers.iter().all(|v| v.is_finite()) && self.scale_x > 0.0 && self.scale_y > 0.0;
        is_sound && self.left < self.right && self.low < self.high
    }

    fn length(&self, dx: f64, dy: f64) -> f64 {
        (dx * self.scale_x).hypot(dy * self.scale_y)
    }

    fn has(&self, y: f64) -> bool {
        y >= self.low && y <= self.high
    }
}

/// A place of the curve, and how far the finger is from it in dp.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Nearest {
    /// Where the place is.
    pub x: f64,
    /// How high it is.
    pub y: f64,
    /// Its distance from the finger in dp.
    pub distance: f64,
}

/// The best place so far, and the places beside it.
struct Best {
    distance: f64,
    x: f64,
    before: f64,
    behind: f64,
}

/// A curve as it is seen, and what is needed to look at it.
struct Walk<'a, 'b> {
    curve: &'a mut Evaluator<'b>,
    view: &'a View,
    /// Evaluations that are left.
    looks: usize,
}

impl Walk<'_, '_> {
    fn at(&mut self, x: f64) -> f64 {
        self.looks = self.looks.saturating_sub(1);
        self.curve.at(x)
    }

    /// How much the curve rises per unit to the `side` of `x`.
    fn slope(&mut self, x: f64, y: f64, side: f64) -> f64 {
        let little = LITTLE / self.view.scale_x;
        let beside = self.at((x + side * little).clamp(self.view.left, self.view.right));
        if beside.is_finite() {
            side * (beside - y) / little
        } else {
            0.0
        }
    }

    /// The next place about [`STEP`] further, `None` where the curve ends.
    fn next(&mut self, x: f64, y: f64, slope: f64, side: f64) -> Option<(f64, f64)> {
        let view = self.view;
        let mut dx = STEP / view.scale_x.hypot(view.scale_y * slope);
        for _ in 0..HALVINGS {
            let to = (x + side * dx).clamp(view.left, view.right);
            if to == x || self.looks == 0 {
                return None;
            }
            let mut height = self.at(to);
            if !height.is_finite() {
                // A single missing point is a hole: the finger runs over it.
                height = self.at(to + side * dx * 1e-6);
            }
            if height.is_finite() && view.length(to - x, height - y) <= LONGEST && view.has(height) {
                return Some((to, height));
            }
            dx *= 0.5;
            if dx < 1e-13 * x.abs().max(1.0) {
                break;
            }
        }
        None
    }

    /// Follows the curve from `(x, y)` to one side, `way` dp far, and adds the places to `line`.
    fn follow(&mut self, x: f64, y: f64, side: f64, way: f64, line: &mut Vec<(f64, f64)>) {
        let (mut at, mut gone) = ((x, y), 0.0);
        let mut slope = self.slope(x, y, side);
        while gone < way {
            let Some(to) = self.next(at.0, at.1, slope, side) else {
                break;
            };
            gone += self.view.length(to.0 - at.0, to.1 - at.1);
            slope = (to.1 - at.1) / (to.0 - at.0);
            at = to;
            line.push(at);
        }
    }

    /// The connected piece of the curve through `(x, y)`, `way` dp to both sides, into `line`.
    fn piece(&mut self, x: f64, y: f64, way: f64, line: &mut Vec<(f64, f64)>) {
        line.clear();
        self.follow(x, y, -1.0, way, line);
        line.reverse();
        line.push((x, y));
        self.follow(x, y, 1.0, way, line);
    }

    /// Between `a` and `b` the nearest place to `finger`.
    fn refine(&mut self, finger: (f64, f64), mut a: f64, mut b: f64) -> Nearest {
        const GOLDEN: f64 = 0.618_033_988_749_894_9;
        let look = |walk: &mut Self, x: f64| {
            let y = walk.at(x);
            let distance = if y.is_finite() { walk.view.length(x - finger.0, y - finger.1) } else { f64::INFINITY };
            Nearest { x, y, distance }
        };
        let mut left = look(self, b - GOLDEN * (b - a));
        let mut right = look(self, a + GOLDEN * (b - a));
        for _ in 0..REFINEMENTS {
            if left.distance < right.distance {
                b = right.x;
                right = left;
                left = look(self, b - GOLDEN * (b - a));
            } else {
                a = left.x;
                left = right;
                right = look(self, a + GOLDEN * (b - a));
            }
        }
        if left.distance < right.distance {
            left
        } else {
            right
        }
    }

    /// The first place at `x` or behind it with the curve on the axes, `None` when there is none before
    /// the next dot. `before` is how high the curve was one dot earlier: so steep a curve can cross
    /// the axes between two dots.
    fn entry(&mut self, x: f64, before: f64) -> Result<(f64, f64), f64> {
        let view = self.view;
        let y = self.at(x);
        if y.is_finite() && view.has(y) {
            return Ok((x, y));
        }
        let crosses = before < view.low && y > view.high || before > view.high && y < view.low;
        if crosses && y.is_finite() {
            let (mut a, mut b) = (x - DOT / view.scale_x, x);
            for _ in 0..HALVINGS {
                let middle = 0.5 * (a + b);
                let height = self.at(middle);
                if view.has(height) {
                    return Ok((middle, height));
                }
                if (height > view.high) == (before > view.high) {
                    a = middle;
                } else {
                    b = middle;
                }
            }
        }
        Err(y)
    }

    /// The nearest place to `finger` that can be reached from the last one, `x`, on the way the finger
    /// has made since.
    fn near(&mut self, finger: (f64, f64), (x, way): (f64, f64), line: &mut Vec<(f64, f64)>) -> Option<Nearest> {
        let y = Some(self.at(x)).filter(|y| y.is_finite())?;
        let way = if way.is_finite() { way.clamp(0.0, LONGEST_WAY) } else { 0.0 };
        self.piece(x, y, WINDOW + way, line);
        let mut best = None;
        nearest_of(line, self.view, finger, &mut best);
        self.settle(finger, &best?)
    }

    /// The nearest place to `finger` on all pieces of the curve.
    fn anywhere(&mut self, finger: (f64, f64), line: &mut Vec<(f64, f64)>) -> Option<Nearest> {
        let dot = DOT / self.view.scale_x;
        let (mut x, mut before) = (self.view.left, f64::NAN);
        let mut best = None;
        while x < self.view.right && self.looks > 0 {
            match self.entry(x, before) {
                Ok((start, y)) => {
                    self.piece(start, y, f64::INFINITY, line);
                    nearest_of(line, self.view, finger, &mut best);
                    let end = line.last().map_or(x, |p| p.0.max(x));
                    before = self.at(end);
                    x = end + dot;
                }
                Err(y) => {
                    before = y;
                    x += dot;
                }
            }
        }
        self.settle(finger, &best?)
    }

    /// The nearest place around the best one of a line.
    fn settle(&mut self, finger: (f64, f64), best: &Best) -> Option<Nearest> {
        let found = self.refine(finger, best.before, best.behind);
        // At the end of a piece nothing lies between two places.
        if found.distance <= best.distance && self.view.has(found.y) {
            return Some(found);
        }
        let y = self.at(best.x);
        y.is_finite().then_some(Nearest { x: best.x, y, distance: best.distance })
    }
}

/// A finger on a curve. It keeps what it needs, so that nothing is allocated while it moves.
pub struct Finger {
    term: Term,
    /// Room for the evaluation, and for the places that are compared.
    room: Vec<f64>,
    line: Vec<(f64, f64)>,
}

impl Finger {
    /// A finger on the graph of `term`.
    pub fn new(term: Term) -> Finger {
        Finger { room: Vec::with_capacity(term.operations()), line: Vec::with_capacity(1024), term }
    }

    /// The place of the curve that is nearest to `finger` (in units). `last` is the x of the last place
    /// and how far the finger has moved since, in dp; without it the whole curve is looked at. `None`
    /// when the curve is nowhere on the axes, or has no value at the last place.
    pub fn at(&mut self, view: &View, finger: (f64, f64), last: Option<(f64, f64)>) -> Option<Nearest> {
        if !(view.is_valid() && finger.0.is_finite() && finger.1.is_finite()) {
            return None;
        }
        let operations = self.term.operations();
        let looks = if last.is_some() { (WORK / operations).max(LOOKS.0) } else { (WORK_DOWN / operations).clamp(LOOKS.0, LOOKS.1) };
        let mut curve = self.term.evaluator_in(std::mem::take(&mut self.room));
        let line = &mut self.line;
        let mut look = |view: &View, looks: usize| {
            let mut walk = Walk { curve: &mut curve, view, looks };
            match last {
                Some(last) => walk.near(finger, last, line),
                None => walk.anywhere(finger, line),
            }
        };
        let found = if last.is_some() {
            look(view, looks)
        } else {
            // First around the finger: there a curve that is too long to be followed counts.
            let aside = WINDOW / view.scale_x;
            let around = View { left: view.left.max(finger.0 - aside), right: view.right.min(finger.0 + aside), ..*view };
            let beside = if around.is_valid() { look(&around, looks / 2) } else { None };
            let all = look(view, looks / 2);
            [beside, all].into_iter().flatten().min_by(|a, b| a.distance.total_cmp(&b.distance))
        };
        self.room = curve.into_room();
        found
    }
}

/// Compares the places of `line` with the best one so far.
fn nearest_of(line: &[(f64, f64)], view: &View, finger: (f64, f64), best: &mut Option<Best>) {
    for (i, (x, y)) in line.iter().enumerate() {
        let distance = view.length(x - finger.0, y - finger.1);
        if best.as_ref().is_none_or(|best| distance < best.distance) {
            let before = line[i.saturating_sub(1)].0;
            let behind = line[(i + 1).min(line.len() - 1)].0;
            *best = Some(Best { distance, x: *x, before, behind });
        }
    }
}
