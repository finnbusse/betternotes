//! Strokes that run back and forth: a scratch, or the hatching of a drawing.
//!
//! What sets them apart from writing is not that the pen turns back, it does so in every "m",
//! but how close the runs lie to each other. In writing, neighbouring runs are a quarter of
//! their length apart, in very narrow writing a seventh; in a scratch it is usually less than a
//! tenth.

use crate::geom::{dist_sq_point_segment, path_length, resample, vec2, Rect, Vec2};

/// Points closer than this (mm on the glass) to the one before are left out: sensor noise
/// would otherwise count as way that was made.
const STEP: f32 = 0.4;
/// Movements back along the axis that are shorter than this (mm) do not end a run.
const HOOK: f32 = 1.0;
/// A run is at least this long (mm) ...
const MIN_RUN: f32 = 4.0;
/// ... and at least this share of the length the runs usually have, the median.
const MIN_RUN_SHARE: f32 = 0.35;
/// So many times the pen may turn back for a shorter way than that before it goes on with a run.
const MAX_FALTERS: usize = 2;
/// Fewest runs: four turns.
const MIN_RUNS: usize = 5;
/// The pen turns back by at least 135 degrees, as the cosine between two runs.
const MAX_TURN_COS: f32 = -std::f32::consts::FRAC_1_SQRT_2;

/// Number of straight pieces a run is described by.
const PIECES: usize = 12;
/// What is this close to the end of a run may be where the pen turned, not what it crossed:
/// a share of the run, and at least so many mm.
const END: f32 = 1.0 / 6.0;
const MIN_END: f32 = 1.2;

/// A run from one turn to the next as evenly spaced points, always in the direction of the
/// axis, whichever way the pen went.
#[derive(Clone, Debug)]
pub struct Run {
    points: [Vec2; PIECES + 1],
    bounds: Rect,
    /// How far the ends of the run reach, see [`END`].
    end: f32,
}

/// A point at which the pen turned back.
#[derive(Clone, Copy, Debug)]
pub struct Turn {
    /// The outermost sample.
    pub at: Vec2,
    /// How far from it the pen may have turned, unseen between two samples.
    pub blur: f32,
}

impl Turn {
    fn new(path: &[Vec2], index: usize) -> Turn {
        let at = path[index];
        let neighbours = [index.wrapping_sub(1), index + 1].map(|i| path.get(i).map_or(0.0, |p| p.distance(at)));
        // A pen that is slowed down and sent back evenly turns at most this far behind the
        // outermost of its samples.
        Turn { at, blur: 0.125 * neighbours[0].max(neighbours[1]) }
    }
}

/// A stroke that consists of runs back and forth.
#[derive(Clone, Debug)]
pub struct Zigzag {
    /// The runs in the order they were drawn.
    pub runs: Vec<Run>,
    /// The ends of the runs, one more than there are runs. Every second one is on the same side.
    pub turns: Vec<Turn>,
    /// Common direction of the runs.
    pub axis: Vec2,
    /// Extent along the axis, in page units.
    pub width: f32,
    /// Extent across the axis, in page units.
    pub height: f32,
    /// Length of the way from the first turn to the last, in page units.
    pub length: f32,
    /// How much of the way was made along the axis: 1 for a straight line, 0 for a circle.
    pub alignment: f32,
    /// Mean distance from one turn to the next, in page units.
    pub mean_run: f32,
    /// Mean distance between neighbouring runs, relative to their mean length.
    pub spacing: f32,
    /// How equal the distances of the runs before and after a run are: 1 when they are, 0 when
    /// every second run retraces the one before, as it nearly does in "m" and "u".
    pub evenness: f32,
}

impl Zigzag {
    /// Finds the runs of a stroke. `mm` is the length of a millimetre on the glass in page
    /// units. `None` when there are too few of them, or too short or too uneven ones.
    pub fn find(points: impl Iterator<Item = Vec2>, mm: f32) -> Option<Zigzag> {
        let path = thinned(points, STEP * mm);
        let (axis, alignment) = direction(&path)?;
        let mut turns = turning_points(&path, axis, HOOK * mm);

        let run = |ends: &[usize]| path[ends[1]] - path[ends[0]];
        let length = |ends: &[usize]| run(ends).dot(axis).abs();
        let mut lengths: Vec<f32> = turns.windows(2).map(length).collect();
        lengths.sort_unstable_by(f32::total_cmp);
        let falter = MIN_RUN_SHARE * lengths.get(lengths.len() / 2)?;
        let shortest = falter.max(MIN_RUN * mm);
        // The first and the last run are often cut short. They then belong to the scratch but
        // say nothing about it.
        if turns.len() > MIN_RUNS + 1 && length(&turns[..2]) < shortest {
            turns.remove(0);
        }
        if turns.len() > MIN_RUNS + 1 && length(&turns[turns.len() - 2..]) < shortest {
            turns.pop();
        }
        for _ in 0..MAX_FALTERS {
            let found = turns.windows(2).position(|ends| length(ends) < falter);
            if let Some(i) = found.filter(|i| *i > 0 && i + 2 < turns.len()) {
                turns.drain(i..i + 2);
            }
        }
        if turns.len() <= MIN_RUNS || turns.windows(2).any(|ends| length(ends) < shortest) {
            return None;
        }

        let path_of_runs = &path[turns[0]..=turns[turns.len() - 1]];
        let (width, height) = extent(path_of_runs, axis);
        let turns_back = |(a, b): (Vec2, Vec2)| a.dot(b) <= MAX_TURN_COS * a.length() * b.length();
        if !turns.windows(3).all(|t| turns_back((run(&t[..2]), run(&t[1..])))) {
            return None;
        }

        let runs: Vec<Run> = turns.windows(2).map(|ends| Run::new(&path[ends[0]..=ends[1]], axis, MIN_END * mm)).collect();
        let across = |run: &Run| run.points[PIECES / 2].dot(axis.perp());
        let mut gaps = [0.0, 0.0];
        runs.windows(2).enumerate().for_each(|(i, pair)| gaps[i % 2] += (across(&pair[0]) - across(&pair[1])).abs());
        let mean = |i: usize| gaps[i] / ((runs.len() - i) / 2) as f32;
        let (even, odd) = (mean(0), mean(1));
        let lengths: f32 = turns.windows(2).map(|ends| run(ends).length()).sum();
        let mean_run = lengths / runs.len() as f32;
        let spacing = (gaps[0] + gaps[1]) / (runs.len() - 1) as f32 / mean_run;
        Some(Zigzag {
            length: path_length(path_of_runs),
            turns: turns.iter().map(|i| Turn::new(&path, *i)).collect(),
            runs,
            axis,
            width,
            height,
            alignment,
            mean_run,
            spacing,
            evenness: if even.max(odd) > 0.0 { even.min(odd) / even.max(odd) } else { 1.0 },
        })
    }

    /// Where the runs are away from their ends on average, as an interval along the axis.
    pub fn core(&self) -> (f32, f32) {
        let count = self.runs.len() as f32;
        let from = self.runs.iter().map(|run| run.points[0].dot(self.axis) + run.end).sum::<f32>() / count;
        let to = self.runs.iter().map(|run| run.points[PIECES].dot(self.axis) - run.end).sum::<f32>() / count;
        (from, to)
    }

    /// The direction in which the ends of the runs lie next to each other: across the axis, unless
    /// the runs lean. Where the scribble does not get on, it is across the axis as well.
    pub fn row(&self) -> Vec2 {
        let middle = |runs: &[Run]| runs.iter().fold(Vec2::ZERO, |sum, run| sum + run.points[PIECES / 2]) * (1.0 / runs.len() as f32);
        let half = self.runs.len() / 2;
        let way = middle(&self.runs[self.runs.len() - half..]) - middle(&self.runs[..half]);
        if 2.0 * way.dot(self.axis.perp()).abs() >= 0.5 * self.height {
            way.normalized()
        } else {
            self.axis.perp()
        }
    }

    /// The spacing as in a row of letters that lean as the runs do: the way from one run to the next
    /// along [`Zigzag::row`], relative to how high they are across it.
    pub fn spacing_in_row(&self) -> f32 {
        let upright = self.row().dot(self.axis.perp());
        self.spacing / (upright * upright)
    }

    /// Box around all runs.
    pub fn bounds(&self) -> Rect {
        self.runs.iter().fold(Rect::EMPTY, |all, run| all.union(&run.bounds))
    }

    /// True when `p` lies between two neighbouring runs, or not farther than `reach` from one.
    pub fn contains(&self, p: Vec2, reach: f32) -> bool {
        let is_between = |a: &Run, b: &Run| {
            a.bounds.union(&b.bounds).contains(p)
                && (0..PIECES).any(|k| point_in_quad(p, [a.points[k], a.points[k + 1], b.points[k + 1], b.points[k]]))
        };
        self.runs.iter().any(|run| run.touches(p, reach)) || self.runs.windows(2).any(|pair| is_between(&pair[0], &pair[1]))
    }
}

impl Run {
    fn new(path: &[Vec2], axis: Vec2, min_end: f32) -> Run {
        let mut points = [Vec2::ZERO; PIECES + 1];
        resample(path, &mut points);
        if (points[PIECES] - points[0]).dot(axis) < 0.0 {
            points.reverse();
        }
        let end = (END * points[0].distance(points[PIECES])).max(min_end);
        Run { bounds: Rect::from_points(points), points, end }
    }

    /// The points of the run in the direction of the axis.
    pub fn points(&self) -> &[Vec2] {
        &self.points
    }

    /// True when the run goes across the segment `a`-`b`, away from its own ends and at an
    /// angle of at least `min_sin`, as a sine.
    pub fn crosses(&self, a: Vec2, b: Vec2, min_sin: f32) -> bool {
        let (from, to, way) = (self.points[0], self.points[PIECES], b - a);
        let run = to - from;
        if !self.bounds.intersects(&Rect::from_corners(a, b)) || run.cross(way).abs() < min_sin * run.length() * way.length() {
            return false;
        }
        self.points
            .windows(2)
            .filter_map(|w| crossing(w[0], w[1], a, b))
            .any(|p| p.distance(from) >= self.end && p.distance(to) >= self.end)
    }

    /// True when the segment `a`-`b` goes through the run or not farther than `reach` past it.
    pub fn meets(&self, a: Vec2, b: Vec2, reach: f32) -> bool {
        self.bounds.inflate(reach).intersects(&Rect::from_corners(a, b))
            && (self.points.iter().any(|p| dist_sq_point_segment(*p, a, b) <= reach * reach)
                || self.points.windows(2).any(|w| crossing(w[0], w[1], a, b).is_some()))
    }

    fn touches(&self, p: Vec2, reach: f32) -> bool {
        self.bounds.inflate(reach).contains(p) && self.points.windows(2).any(|w| dist_sq_point_segment(p, w[0], w[1]) <= reach * reach)
    }
}

/// The point in which two segments cross. Segments along one line do not.
fn crossing(a0: Vec2, a1: Vec2, b0: Vec2, b1: Vec2) -> Option<Vec2> {
    let (a, b, gap) = (a1 - a0, b1 - b0, b0 - a0);
    let area = a.cross(b);
    let (t, u) = (gap.cross(b) / area, gap.cross(a) / area);
    (area != 0.0 && (0.0..=1.0).contains(&t) && (0.0..=1.0).contains(&u)).then(|| a0.lerp(a1, t))
}

/// True when `p` lies in the quadrilateral, on either of its sides when it is twisted.
fn point_in_quad(p: Vec2, [a, b, c, d]: [Vec2; 4]) -> bool {
    let in_triangle = |a: Vec2, b: Vec2, c: Vec2| {
        let sides = [(b - a).cross(p - a), (c - b).cross(p - b), (a - c).cross(p - c)];
        sides.iter().all(|s| *s >= 0.0) || sides.iter().all(|s| *s <= 0.0)
    };
    in_triangle(a, b, c) || in_triangle(a, c, d)
}

/// The direction most of the way was made in, no matter whether forwards or backwards, and the
/// share of the way that was made in it. `None` for a path without length.
fn direction(points: &[Vec2]) -> Option<(Vec2, f32)> {
    // Doubling the angle of every segment makes both ways the same.
    let (mut sum, mut total) = (Vec2::ZERO, 0.0);
    for w in points.windows(2) {
        let d = w[1] - w[0];
        let length = d.length();
        if length > 0.0 {
            sum += vec2(d.x * d.x - d.y * d.y, 2.0 * d.x * d.y) * (1.0 / length);
            total += length;
        }
    }
    (total > 0.0 && total.is_finite()).then(|| (vec2(1.0, 0.0).rotated(0.5 * sum.angle()), sum.length() / total))
}

fn thinned(points: impl Iterator<Item = Vec2>, step: f32) -> Vec<Vec2> {
    let mut path: Vec<Vec2> = Vec::with_capacity(points.size_hint().0);
    for p in points {
        if path.last().is_none_or(|last| last.distance(p) >= step) {
            path.push(p);
        }
    }
    path
}

/// Extent of the points along and across `axis`.
fn extent(points: &[Vec2], axis: Vec2) -> (f32, f32) {
    let all = Rect::from_points(points.iter().map(|p| vec2(p.dot(axis), p.dot(axis.perp()))));
    (all.width(), all.height())
}

/// Indices of the points at which the pen turned back along `axis`, together with the two
/// ends of the movement. Movements back shorter than `hook` do not count.
fn turning_points(points: &[Vec2], axis: Vec2, hook: f32) -> Vec<usize> {
    let at = |i: usize| points[i].dot(axis);
    let mut turns = Vec::new();
    // The extremes since the last turn, and whether the pen is on its way up.
    let (mut low, mut high, mut rising) = (0, 0, None);
    for i in 1..points.len() {
        if at(i) < at(low) {
            low = i;
        }
        if at(i) > at(high) {
            high = i;
        }
        match rising {
            None if at(high) - at(low) > hook => {
                turns.push(low.min(high));
                rising = Some(high > low);
            }
            Some(true) if at(high) - at(i) > hook => {
                turns.push(high);
                (low, rising) = (i, Some(false));
            }
            Some(false) if at(i) - at(low) > hook => {
                turns.push(low);
                (high, rising) = (i, Some(true));
            }
            _ => {}
        }
    }
    turns.extend(rising.map(|rising| if rising { high } else { low }));
    turns
}
