//! What lies around a figure on its page, as the features that relations are about.
//!
//! Only figures count, not what is written or drawn freely. The axes of a graph are lines, its curves and numbers
//! are nothing. Where two of the lines near the figure cross there is a point, too.

use std::cmp::Ordering;

use super::figure::Figure;
use super::relate::{numbers, Form, Grid, Line, Near, Spot, MOST_NUMBERS};
use crate::geom::{DVec2, Rect};
use crate::page::PageView;
use crate::snapping::{PaperGrid, MM};

/// `options` of [`Hand::new`]: a figure is wanted, whatever it looks like (`NativeEngine.SNAP_ALWAYS`).
pub const SNAP_ALWAYS: u32 = 1;
/// Figures catch what is around them and the paper (`NativeEngine.SNAP_CATCHES`).
pub const SNAP_CATCHES: u32 = 2;
/// Scribbling takes ink away: a scribble that would do so becomes no figure (`NativeEngine.SNAP_SCRATCHES`).
pub const SNAP_SCRATCHES: u32 = 4;

/// What is farther away than this (mm on the glass) is not looked at while drawing here.
const FIELD: f64 = 90.0;
/// So many figures of a page are remembered, the nearest ones.
const MOST_FIGURES: usize = 600;
/// So many points, lines and rounds count at once, the nearest ones.
const MOST: (usize, usize, usize) = (32, 24, 8);
/// How often somebody means the place where two lines cross.
const CROSSING: f64 = 0.8;
/// Points that are meant less often than this are no targets: nobody sees them.
const SEEN: f64 = 0.3;

/// How the hand works.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Hand {
    /// How many mm of the glass a pt of the page is.
    pub glass_mm_per_pt: f32,
    /// The printed grid of the page.
    pub grid: Option<PaperGrid>,
    /// Whether figures catch anything but their own form.
    pub catches: bool,
}

impl Hand {
    /// `options`: [`SNAP_CATCHES`]. A glass that is no number is as large as paper.
    pub fn new(glass_mm_per_pt: f32, grid: Option<PaperGrid>, options: u32) -> Hand {
        let is_sound = glass_mm_per_pt.is_finite() && glass_mm_per_pt > 0.0;
        let glass_mm_per_pt = if is_sound { glass_mm_per_pt.clamp(1e-3, 1e3) } else { (1.0 / MM) as f32 };
        Hand { glass_mm_per_pt, grid, catches: options & SNAP_CATCHES != 0 }
    }

    /// So many mm on the glass, in pt.
    fn on_page(&self, mm: f64) -> f64 {
        mm / f64::from(self.glass_mm_per_pt)
    }
}

/// What lies around the figure on the page, and how the hand works. Built once per gesture.
#[derive(Clone, Debug)]
pub struct Around {
    hand: Hand,
    all: Near,
}

impl Around {
    /// What is on the page but the element `but`, for something that is in `near` now.
    pub fn new(page: &PageView, near: Rect, but: Option<u64>, hand: Hand) -> Around {
        let mut around = Around::nothing(hand);
        if !hand.catches {
            return around;
        }
        let strokes = page.elements.iter().filter(|element| Some(element.id()) != but).filter_map(|element| element.as_stroke());
        let mut figures: Vec<(f32, Figure)> = strokes.filter_map(|stroke| Some((apart(&stroke.bounds(), &near), Figure::of(stroke)?))).collect();
        if figures.len() > MOST_FIGURES {
            let place = |figure: &Figure| { let at = figure.center(); (at.x, at.y) };
            figures.sort_by(|a, b| {
                let (p, q) = (place(&a.1), place(&b.1));
                a.0.total_cmp(&b.0).then(p.0.total_cmp(&q.0)).then(p.1.total_cmp(&q.1))
            });
            figures.truncate(MOST_FIGURES);
        }
        for (_, figure) in &figures {
            around.add(figure);
        }
        around
    }

    /// Nothing but the paper, and not even that when nothing catches.
    pub fn nothing(hand: Hand) -> Around {
        let grid = hand.grid.as_ref().filter(|_| hand.catches).and_then(|grid| Grid::of(grid, f64::from(hand.glass_mm_per_pt)));
        Around { hand, all: Near { grid, ..Near::default() } }
    }

    /// How the hand works.
    pub fn hand(&self) -> &Hand {
        &self.hand
    }

    fn add(&mut self, figure: &Figure) {
        let (form, numbers) = (Form::of(figure), numbers(figure));
        if numbers.len() > MOST_NUMBERS || numbers.iter().any(|p| !p.x.is_finite() || !p.y.is_finite()) {
            return;
        }
        let spots = form.spots.iter().filter(|(_, odds)| *odds >= SEEN).map(|(place, odds)| Spot { at: form.point(*place, &numbers), odds: *odds });
        self.all.spots.extend(spots.filter(|spot| spot.at.x.is_finite() && spot.at.y.is_finite()));
        for i in (0..form.edges.len()).filter(|i| form.edges[*i].is_drawn) {
            let line = form.line(i, &numbers);
            // The same in whichever direction it was drawn.
            let line = if order(&line.a, &line.b) == Ordering::Greater { Line { a: line.b, b: line.a } } else { line };
            if line.length() > 1e-3 {
                self.all.lines.push((line, 1.0));
            }
        }
        let rounds = (0..form.rounds()).map(|i| form.round(i, &numbers));
        self.all.rounds.extend(rounds.filter(|round| round.radius().is_finite() && round.radius() > 1e-3));
    }

    /// What is near something with these lines and points. The same, in the same order, whatever the order of the
    /// elements on the page is.
    pub(super) fn near(&self, lines: &[Line], points: &[DVec2]) -> Near {
        // Squares of distances: there may be thousands of features, and the hand waits.
        let far = |p: DVec2| {
            let to_lines = lines.iter().map(|line| off(p, line));
            to_lines.chain(points.iter().map(|q| (p - *q).dot(p - *q))).fold(f64::INFINITY, f64::min)
        };
        let mut ends = points.to_vec();
        for p in lines.iter().flat_map(|line| [line.a, line.b]) {
            if !ends.contains(&p) {
                ends.push(p);
            }
        }
        let (sight, field) = (self.hand.on_page(0.5 * super::relate::SIGHT).powi(2), self.hand.on_page(FIELD).powi(2));
        let eye = self.hand.on_page(super::relate::EYE);
        let mut near = Near { grid: self.all.grid, ..Near::default() };
        near.lines = nearest(&self.all.lines, MOST.1, |(line, _)| {
            let beside = ends.iter().map(|p| off(*p, line)).fold(f64::INFINITY, f64::min);
            Some(beside.min(far(line.a)).min(far(line.b))).filter(|off| *off <= field)
        }, |a, b| order(&a.0.a, &b.0.a).then(order(&a.0.b, &b.0.b)));
        near.rounds = nearest(&self.all.rounds, MOST.2, |round| {
            let to_lines = lines.iter().map(|line| (off(round.center, line).sqrt() - round.radius()).abs());
            let off = to_lines.chain(ends.iter().map(|p| round.beside(*p).abs())).fold(f64::INFINITY, f64::min);
            Some(off * off).filter(|off| *off <= field)
        }, |a, b| order(&a.center, &b.center).then(a.radius().total_cmp(&b.radius())));
        let mut spots = nearest(&self.all.spots, usize::MAX, |spot| Some(far(spot.at)).filter(|off| *off <= sight), |a, b| b.odds.total_cmp(&a.odds).then(order(&a.at, &b.at)));
        for (i, (one, _)) in near.lines.iter().enumerate() {
            for (other, _) in &near.lines[..i] {
                let Some(at) = one.crossing(other) else { continue };
                if off(at, one) <= eye * eye && off(at, other) <= eye * eye && far(at) <= sight {
                    spots.push(Spot { at, odds: CROSSING });
                }
            }
        }
        // Once each, the one that is meant most often.
        spots.sort_by(|a, b| b.odds.total_cmp(&a.odds).then(order(&a.at, &b.at)));
        let mut once: Vec<Spot> = Vec::with_capacity(spots.len());
        for spot in spots {
            if once.iter().all(|other| other.at.distance(spot.at) > eye) {
                once.push(spot);
            }
        }
        near.spots = nearest(&once, MOST.0, |spot| Some(far(spot.at)), |a, b| order(&a.at, &b.at));
        near
    }
}

/// The square of the distance of `p` from a stretch of a line.
fn off(p: DVec2, line: &Line) -> f64 {
    let way = line.b - line.a;
    let t = ((p - line.a).dot(way) / way.dot(way)).clamp(0.0, 1.0);
    let off = p - line.a - way * t;
    off.dot(off)
}

/// The distance of two boxes.
fn apart(a: &Rect, b: &Rect) -> f32 {
    let (x, y) = ((a.l - b.r).max(b.l - a.r).max(0.0), (a.t - b.b).max(b.t - a.b).max(0.0));
    x.hypot(y)
}

fn order(a: &DVec2, b: &DVec2) -> Ordering {
    a.x.total_cmp(&b.x).then(a.y.total_cmp(&b.y))
}

/// Those of `all` that are nearest, in the order of their distance. What `off` has no distance for is too far away.
fn nearest<T: Copy>(all: &[T], most: usize, off: impl Fn(&T) -> Option<f64>, then: impl Fn(&T, &T) -> Ordering) -> Vec<T> {
    let mut near: Vec<(f64, T)> = all.iter().filter_map(|one| Some((off(one)?, *one))).collect();
    near.sort_by(|a, b| a.0.total_cmp(&b.0).then_with(|| then(&a.1, &b.1)));
    near.truncate(most);
    near.into_iter().map(|(_, one)| one).collect()
}
