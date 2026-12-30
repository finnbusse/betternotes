//! Where a line that goes around something comes back to its beginning.

use std::ops::Range;

use super::fit::Fit;
use super::hand::HAND;
use crate::geom::DVec2;

/// How far (of the size) the line may go on over the place where it closes, at either end.
const OVER: f64 = 0.35;
/// The way (of the size) that tells in which direction it does.
const ALONG: f64 = 0.12;
/// How much more a gap counts where the ends have to meet.
const APART: f64 = 16.0;
/// A closed line has more points than this.
const FEWEST: usize = 16;

/// The points a closed line is made of.
pub(super) struct Closing {
    pub of: Range<usize>,
    /// What it costs to take the ends for one place, and to leave out what lies beyond.
    pub cost: f64,
}

/// What it costs to leave out the points of `line` before number `i`, for each up to [`OVER`].
fn left_out(line: &[DVec2], step: f64, floor: f64) -> Vec<f64> {
    let along = (ALONG / step) as usize;
    let count = ((OVER / step) as usize).min(line.len().saturating_sub(along) / 3);
    let cost = |i: usize| {
        let (at, before, after) = (line[i], &line[..i], line[i + along]);
        let far = before.iter().map(|p| p.distance(at)).fold(0.0, f64::max);
        let slip = HAND.slip * far * i as f64 * step;
        // Drawn on too far it goes straight on, however far that is.
        let rest = Fit::Line { through: at, along: (at - after) * (1.0 / at.distance(after).max(1e-9)) };
        let off = before.iter().map(|p| rest.nearest(*p).distance(*p).powi(2)).sum::<f64>() / i.max(1) as f64;
        slip.min(HAND.over + HAND.over_far * far * far + off / (HAND.steady * HAND.steady * far * far + floor))
    };
    (0..count).map(cost).collect()
}

/// The best places to close `line` at: where it costs least, and where it does if the ends have to meet. A hand
/// that leaves a gap and one whose first and last side go on over each other draw nearly the same.
pub(super) fn closings(line: &[DVec2], step: f64, floor: f64) -> Vec<Closing> {
    let n = line.len();
    let back: Vec<DVec2> = line.iter().rev().copied().collect();
    let begin = left_out(line, step, floor);
    // At the end the pen may also have gone on over what it had drawn already.
    let again = |i: usize| line[..n / 3].iter().map(|p| *p - back[i]).map(|d| d.dot(d)).fold(f64::INFINITY, f64::min);
    let mut sum = 0.0;
    let mut end = left_out(&back, step, floor);
    for (i, cost) in end.iter_mut().enumerate() {
        let mean = sum / i.max(1) as f64;
        sum += again(i);
        *cost = cost.min(mean / (HAND.steady * HAND.steady + floor));
    }
    let best = |apart: f64| {
        let mut best = (f64::INFINITY, 0, 0);
        for (first, begin) in begin.iter().enumerate() {
            for (over, end) in end.iter().enumerate() {
                let gap = line[first] - back[over];
                let cost = begin + end + apart * HAND.gap * gap.dot(gap);
                if cost < best.0 {
                    best = (cost, first, over);
                }
            }
        }
        let (_, first, over) = best;
        let gap = line[first] - back[over];
        Closing { cost: begin[first] + end[over] + HAND.gap * gap.dot(gap), of: first..n - over }
    };
    let mut closings = vec![best(1.0), best(APART)];
    closings.dedup_by(|a, b| a.of == b.of);
    closings.retain(|closing| closing.of.len() > FEWEST);
    closings
}
