//! Finds free places for what is written into a coordinate system: numbers give way to the graphs
//! and to each other, and the name of a graph stands beside its right end, clear of the axes.

use super::axes::BARB;
use super::digits;
use super::spec::Frame;
use crate::geom::{dvec2, DVec2};

/// Least space between a graph and what is written, in pt, beside half the width of its line.
const GRAPH_GAP: f64 = 0.9;
/// Least space between two numbers, and between a name and anything else that is written, in pt:
/// an `h` right beside a `3` would be read as one with it.
pub(super) const WRITING_GAP: f64 = 1.5;
const NAME_GAP: f64 = 4.0;
/// Least space between a name and the line of an axis, in pt, and half the width of an arrow head.
const AXIS_GAP: f64 = 1.0;
const HALF_HEAD: f64 = 3.0;
/// How far the name of a graph may reach beyond the tips of the axes at the right and at the top,
/// in pt.
const BEYOND: (f64, f64) = (14.0, 6.0);
/// Depth of the letter g below its baseline, in heights of a name.
const DESCENT: f64 = 0.3;
/// So many segments of a graph are passed over together where they are far away. A graph that swings
/// a hundred times has thousands of them, and every number and name looks at all graphs for each of
/// its places.
const STRETCH: usize = 16;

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
    /// The box around `points`.
    fn around(points: &[DVec2]) -> Area {
        let nothing = Area { left: f64::INFINITY, top: f64::INFINITY, right: f64::NEG_INFINITY, bottom: f64::NEG_INFINITY };
        points.iter().fold(nothing, |area, p| Area {
            left: area.left.min(p.x),
            top: area.top.min(p.y),
            right: area.right.max(p.x),
            bottom: area.bottom.max(p.y),
        })
    }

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

    /// Whether the boxes have a point in common, be it one of their edges: a level line has a box
    /// without a height.
    fn reaches(&self, other: &Area) -> bool {
        self.left <= other.right && self.right >= other.left && self.top <= other.bottom && self.bottom >= other.top
    }

    /// Whether the segment `a`-`b` runs through the box.
    fn is_crossed(&self, a: DVec2, b: DVec2) -> bool {
        self.share_of(a, b) > 0.0
    }

    /// The share of the segment `a`-`b` that lies in the box.
    fn share_of(&self, a: DVec2, b: DVec2) -> f64 {
        // The part of the segment between the left and the right edge, then between top and bottom.
        let (mut from, mut to) = (0.0f64, 1.0f64);
        for (start, step, low, high) in [(a.x, b.x - a.x, self.left, self.right), (a.y, b.y - a.y, self.top, self.bottom)] {
            if step == 0.0 {
                if start <= low || start >= high {
                    return 0.0;
                }
                continue;
            }
            let (enters, leaves) = ((low - start) / step, (high - start) / step);
            from = from.max(enters.min(leaves));
            to = to.min(enters.max(leaves));
        }
        (to - from).max(0.0)
    }
}

/// The places of a name that is `width` wide and `height` high beside the `end` of its graph.
pub(super) fn name_places(end: DVec2, width: f64, height: f64) -> [DVec2; 11] {
    [
        (4.0, 0.9 * height),
        (-width - 4.0, 0.9 * height),
        (-width, -4.0),
        (-width, height + 3.0),
        (4.0, 1.6 * height),
        (-width - 6.0, -6.0),
        (-width - 6.0, height + 6.0),
        (4.0, -4.5),
        (4.0, height + 4.5),
        (-width - 11.0, height + 3.0),
        (-width - 11.0, -4.0),
    ]
    .map(|(x, y)| dvec2(end.x + x, end.y + y))
}

/// At most [`STRETCH`] segments of a line, and the box around them.
struct Stretch<'a> {
    points: &'a [DVec2],
    around: Area,
}

/// The graphs of a plot, and everything that has been written so far.
pub(super) struct Places<'a> {
    /// The stretches of each graph, and by how much a box is grown for it: half the width of its
    /// line and the gap.
    curves: Vec<(f64, Vec<Stretch<'a>>)>,
    taken: Vec<Area>,
}

impl<'a> Places<'a> {
    pub fn new(curves: &'a [Curve]) -> Places<'a> {
        let stretches = |line: &'a Vec<DVec2>| {
            let starts = (0..line.len().saturating_sub(1)).step_by(STRETCH);
            starts.map(|i| &line[i..line.len().min(i + STRETCH + 1)]).map(|points| Stretch { points, around: Area::around(points) })
        };
        let curves = curves.iter().map(|curve| (0.5 * curve.width + GRAPH_GAP, curve.lines.iter().flat_map(stretches).collect()));
        Places { curves: curves.collect(), taken: Vec::new() }
    }

    /// Whether nothing that has been written is closer to `area` than `gap`.
    fn is_apart(&self, area: &Area, gap: f64) -> bool {
        let apart = area.grown(gap);
        self.taken.iter().all(|other| !apart.touches(other))
    }

    /// The segments of all graphs that may run through `area`, with `area` as it is for them: grown
    /// by their width and the gap.
    fn segments(&self, area: Area) -> impl Iterator<Item = (Area, DVec2, DVec2)> + '_ {
        self.curves.iter().flat_map(move |(by, stretches)| {
            let grown = area.grown(*by);
            let near = stretches.iter().filter(move |stretch| stretch.around.reaches(&grown));
            near.flat_map(|stretch| stretch.points.windows(2)).map(move |w| (grown, w[0], w[1]))
        })
    }

    /// Whether no graph runs through `area`.
    fn is_clear(&self, area: &Area) -> bool {
        self.segments(*area).all(|(grown, a, b)| !grown.is_crossed(a, b))
    }

    /// The one of `areas` that covers the least of the graphs, and how much that is in pt: the first
    /// of them, and none without one below `least`.
    fn least_covered(&self, areas: impl Iterator<Item = (DVec2, Area)>, least: f64) -> Option<(f64, DVec2)> {
        areas.fold(None, |best, (at, area)| {
            let least = best.map_or(least, |(covered, _)| covered);
            let mut parts = self.segments(area).map(|(grown, a, b)| grown.share_of(a, b) * a.distance(b));
            let covered = parts.try_fold(0.0, |sum, part| (sum < least).then_some(sum + part));
            covered.filter(|covered| *covered < least).map(|covered| (covered, at)).or(best)
        })
    }

    /// Writes `text` at the place `at`, free or not.
    pub fn write(&mut self, text: &str, at: DVec2, height: f64) -> Vec<Vec<DVec2>> {
        self.taken.push(Area::of(text, at, height));
        digits::write(text, at, height)
    }

    /// Writes `text` at the first free one of `places` with `gap` to other writing, or not at all.
    pub fn write_at_first(&mut self, text: &str, places: &[DVec2], gap: f64, height: f64) -> Vec<Vec<DVec2>> {
        let is_free = |at: &&DVec2| {
            let area = Area::of(text, **at, height);
            self.is_apart(&area, gap) && self.is_clear(&area)
        };
        match places.iter().find(is_free) {
            Some(at) => self.write(text, *at, height),
            None => Vec::new(),
        }
    }

    /// The one of `places` clear of other writing at which `text` covers the least of the graphs, and
    /// how much that is. `None` when it is nowhere less than `least`.
    pub fn clearest(&self, text: &str, places: &[DVec2], height: f64, least: f64) -> Option<(f64, DVec2)> {
        let areas = places.iter().map(|at| (*at, Area::of(text, *at, height)));
        self.least_covered(areas.filter(|(_, area)| self.is_apart(area, WRITING_GAP)), least)
    }

    /// Writes the name of the graph that consists of `lines` beside its right end, at the first
    /// free one of eleven places. Without one it covers as little of the graphs as it can, but never
    /// an axis, its arrow head or other writing, as long as there is a place clear of them. A graph
    /// that shows nothing has no name.
    pub fn write_name(&mut self, letter: &str, lines: &[Vec<DVec2>], frame: &Frame, height: f64) -> Vec<Vec<DVec2>> {
        let Some(end) = lines.last().and_then(|line| line.last()) else {
            return Vec::new();
        };
        let places = name_places(*end, digits::width(letter) * height, height);
        let axes = [
            Area { left: frame.left, top: -AXIS_GAP, right: frame.right, bottom: AXIS_GAP },
            Area { left: frame.right - BARB, top: -HALF_HEAD, right: frame.right, bottom: HALF_HEAD },
            Area { left: -AXIS_GAP, top: frame.top, right: AXIS_GAP, bottom: frame.bottom },
            Area { left: -HALF_HEAD, top: frame.top, right: HALF_HEAD, bottom: frame.top + BARB },
        ];
        let area = |at: &DVec2| {
            let area = Area::of(letter, *at, height);
            Area { bottom: area.bottom + DESCENT * height, ..area }
        };
        let fits = |at: &DVec2| {
            let area = area(at);
            let inside = area.right < frame.right + BEYOND.0 && area.top > frame.top - BEYOND.1;
            inside && !axes.iter().any(|axis| axis.touches(&area)) && self.is_apart(&area, NAME_GAP)
        };
        let clear: Vec<DVec2> = places.iter().copied().filter(fits).collect();
        let least = || self.least_covered(clear.iter().map(|at| (*at, area(at))), f64::INFINITY).map(|(_, at)| at);
        let at = clear.iter().copied().find(|at| self.is_clear(&area(at))).or_else(least).unwrap_or(places[0]);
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
    fn segments_that_are_passed_over_would_not_change_anything() {
        // A wave of 1,001 points, its last stretch shorter than the others, and lines of one and no segment.
        let wave: Vec<DVec2> = (0..=1000).map(|i| dvec2(0.3 * f64::from(i), 40.0 * (0.9 * f64::from(i)).sin())).collect();
        let level = vec![dvec2(-20.0, 7.0), dvec2(-5.0, 7.0)];
        let curves = [Curve { lines: vec![wave.clone(), level.clone(), vec![dvec2(0.0, 0.0)]], width: 1.4 }, Curve { lines: vec![wave[..34].to_vec()], width: 0.0 }];
        let places = Places::new(&curves);
        let mut clear = 0;
        for i in 0..6000 {
            let (x, y) = (f64::from(i % 97) * 3.9 - 30.0, f64::from(i % 61) * 2.3 - 70.0);
            let area = Area { left: x, top: y, right: x + 4.0, bottom: y + 6.0 };
            let all = || curves.iter().flat_map(|c| c.lines.iter().flat_map(|l| l.windows(2)).map(|w| (area.grown(0.5 * c.width + GRAPH_GAP), w[0], w[1])));
            assert_eq!(places.is_clear(&area), all().all(|(grown, a, b)| !grown.is_crossed(a, b)), "{area:?}");
            let covered = all().map(|(grown, a, b)| grown.share_of(a, b) * a.distance(b)).sum::<f64>();
            let least = |limit: f64| places.least_covered([(dvec2(x, y), area)].into_iter(), limit);
            assert_eq!(least(f64::INFINITY), Some((covered, dvec2(x, y))), "{area:?}");
            assert_eq!(least(covered), None);
            assert_eq!(least(covered + 1e-9), Some((covered, dvec2(x, y))));
            clear += usize::from(places.is_clear(&area));
        }
        assert!((1000..5000).contains(&clear), "{clear}");
    }

    #[test]
    fn writing_takes_the_first_place_that_is_free() {
        // An upright line of 2 pt at x = 20.
        let curves = [Curve { lines: vec![vec![dvec2(20.0, -100.0), dvec2(20.0, 100.0)]], width: 2.0 }];
        let mut places = Places::new(&curves);
        let left = |lines: &[Vec<DVec2>]| lines.iter().flatten().map(|p| p.x).fold(f64::INFINITY, f64::min);
        // A 1 is .3 wide: 3 pt with 1.9 pt to the line.
        let at = |x: f64| dvec2(x, 10.0);
        assert_eq!(left(&places.write_at_first("1", &[at(17.0), at(15.2), at(15.0), at(0.0)], WRITING_GAP, 10.0)), 15.0);
        // 1.5 pt beside that.
        assert_eq!(left(&places.write_at_first("1", &[at(10.6), at(10.4)], WRITING_GAP, 10.0)), 10.4);
        assert!(places.write_at_first("1", &[at(10.4), at(19.0)], WRITING_GAP, 10.0).is_empty(), "no place, no number");
    }
}
