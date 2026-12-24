//! Finds free places for what is written into a coordinate system: numbers give way to the graphs
//! and to each other, and the name of a graph stands beside its right end.

use super::digits;
use super::spec::Frame;
use crate::geom::{dvec2, DVec2};

/// Least space between a graph and what is written, in pt, beside half the width of its line.
const GRAPH_GAP: f64 = 0.9;
/// Least space between two things that are written, in pt.
const WRITING_GAP: f64 = 1.5;
/// How far the name of a graph may reach beyond the tips of the axes at the right and at the top,
/// in pt.
const BEYOND: (f64, f64) = (14.0, 6.0);
/// Depth of the letter g below its baseline, in heights of a name.
const DESCENT: f64 = 0.3;

/// The lines of a graph and their width.
pub(super) struct Curve {
    pub lines: Vec<Vec<DVec2>>,
    pub width: f64,
}

/// A box, y down.
#[derive(Clone, Copy, Debug)]
struct Area {
    left: f64,
    top: f64,
    right: f64,
    bottom: f64,
}

impl Area {
    /// The box of `text` with its baseline starting at `at`.
    fn of(text: &str, at: DVec2, height: f64) -> Area {
        Area { left: at.x, top: at.y - height, right: at.x + digits::width(text) * height, bottom: at.y }
    }

    fn grown(self, by: f64) -> Area {
        Area { left: self.left - by, top: self.top - by, right: self.right + by, bottom: self.bottom + by }
    }

    fn touches(&self, other: &Area) -> bool {
        self.left < other.right && self.right > other.left && self.top < other.bottom && self.bottom > other.top
    }

    /// Whether the segment `a`-`b` runs through the box.
    fn is_crossed(&self, a: DVec2, b: DVec2) -> bool {
        // The part of the segment between the left and the right edge, then between top and bottom.
        let (mut from, mut to) = (0.0f64, 1.0f64);
        for (start, step, low, high) in [(a.x, b.x - a.x, self.left, self.right), (a.y, b.y - a.y, self.top, self.bottom)] {
            if step == 0.0 {
                if start <= low || start >= high {
                    return false;
                }
                continue;
            }
            let (enters, leaves) = ((low - start) / step, (high - start) / step);
            from = from.max(enters.min(leaves));
            to = to.min(enters.max(leaves));
        }
        from < to
    }
}

/// The graphs of a plot, and everything that has been written so far.
pub(super) struct Places<'a> {
    curves: &'a [Curve],
    taken: Vec<Area>,
}

impl<'a> Places<'a> {
    pub fn new(curves: &'a [Curve]) -> Places<'a> {
        Places { curves, taken: Vec::new() }
    }

    fn is_free(&self, area: &Area) -> bool {
        let apart = area.grown(WRITING_GAP);
        self.taken.iter().all(|other| !apart.touches(other))
            && self.curves.iter().all(|curve| {
                let grown = area.grown(0.5 * curve.width + GRAPH_GAP);
                curve.lines.iter().flat_map(|line| line.windows(2)).all(|w| !grown.is_crossed(w[0], w[1]))
            })
    }

    /// Writes `text` at the place `at`, free or not.
    pub fn write(&mut self, text: &str, at: DVec2, height: f64) -> Vec<Vec<DVec2>> {
        self.taken.push(Area::of(text, at, height));
        digits::write(text, at, height)
    }

    /// Writes `text` at the first free one of `places`, or not at all.
    pub fn write_at_first(&mut self, text: &str, places: &[DVec2], height: f64) -> Vec<Vec<DVec2>> {
        match places.iter().find(|at| self.is_free(&Area::of(text, **at, height))) {
            Some(at) => self.write(text, *at, height),
            None => Vec::new(),
        }
    }

    /// Writes the name of the graph that consists of `lines` beside its right end, at the first
    /// free one of seven places, or else at the first of all. A graph that shows nothing has none.
    pub fn write_name(&mut self, letter: &str, lines: &[Vec<DVec2>], frame: &Frame, height: f64) -> Vec<Vec<DVec2>> {
        let Some(end) = lines.last().and_then(|line| line.last()) else {
            return Vec::new();
        };
        let width = digits::width(letter) * height;
        let places = [
            (4.0, 0.9 * height),
            (-width - 4.0, 0.9 * height),
            (-width, -4.0),
            (-width, height + 3.0),
            (4.0, 1.6 * height),
            (-width - 6.0, -6.0),
            (-width - 6.0, height + 6.0),
        ]
        .map(|(x, y)| dvec2(end.x + x, end.y + y));
        let fits = |at: &&DVec2| {
            let mut area = Area::of(letter, **at, height);
            area.bottom += DESCENT * height;
            area.right < frame.right + BEYOND.0 && area.top > frame.top - BEYOND.1 && self.is_free(&area)
        };
        let at = *places.iter().find(fits).unwrap_or(&places[0]);
        self.write(letter, at, height)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_box_is_crossed_by_what_runs_through_it() {
        let area = Area { left: 10.0, top: 20.0, right: 30.0, bottom: 40.0 };
        for (a, b, crossed) in [
            ((0.0, 30.0), (50.0, 30.0), true),
            ((20.0, 0.0), (20.0, 90.0), true),
            ((12.0, 22.0), (13.0, 23.0), true),
            ((0.0, 25.0), (25.0, 0.0), false),
            ((0.0, 35.0), (35.0, 0.0), true),
            ((0.0, 30.0), (9.0, 30.0), false),
            ((0.0, 19.0), (50.0, 19.0), false),
            ((0.0, 20.0), (50.0, 20.0), false),
            ((31.0, 0.0), (31.0, 90.0), false),
            ((20.0, 41.0), (90.0, 90.0), false),
        ] {
            let (a, b) = (dvec2(a.0, a.1), dvec2(b.0, b.1));
            assert_eq!((area.is_crossed(a, b), area.is_crossed(b, a)), (crossed, crossed), "{a:?} {b:?}");
        }
    }

    #[test]
    fn writing_takes_the_first_place_that_is_free() {
        // An upright line of 2 pt at x = 20.
        let curves = [Curve { lines: vec![vec![dvec2(20.0, -100.0), dvec2(20.0, 100.0)]], width: 2.0 }];
        let mut places = Places::new(&curves);
        let left = |lines: &[Vec<DVec2>]| lines.iter().flatten().map(|p| p.x).fold(f64::INFINITY, f64::min);
        // A 1 is .3 wide: 3 pt with 1.9 pt to the line.
        let at = |x: f64| dvec2(x, 10.0);
        assert_eq!(left(&places.write_at_first("1", &[at(17.0), at(15.2), at(15.0), at(0.0)], 10.0)), 15.0);
        // 1.5 pt beside that.
        assert_eq!(left(&places.write_at_first("1", &[at(10.6), at(10.4)], 10.0)), 10.4);
        assert!(places.write_at_first("1", &[at(10.4), at(19.0)], 10.0).is_empty(), "no place, no number");
    }
}
