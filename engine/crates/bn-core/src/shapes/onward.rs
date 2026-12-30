//! Tells a hand that draws on from one that pulls the figure its line has just become.
//!
//! A rest in the middle of a drawing looks like the one at its end, so nothing is final while the pen is down. What
//! comes after it is drawn, not pulled, when two things are true at once: the hand goes on as briskly as it has drawn
//! this line, and the figure that follows it does not explain where it goes. Placing something is slow, near, or to
//! and fro; and a line that only becomes longer, or an arc that goes on round its circle, is the figure still.

use super::figure::Figure;
use crate::geom::{DVec2, Rect, Vec2};
use crate::model::Sample;

/// A hand that goes at this share of the pace of its line is drawing.
const BRISK: f32 = 0.6;
/// Pace is measured over steps of so many milliseconds: a tablet delivers its samples in bundles.
const STEP_MS: f32 = 20.0;
/// Within this distance on the glass (mm) a hand corrects where something is.
const NEAR_MM: f32 = 3.0;
/// The same as a share of the size of the drawing.
const NEAR: f32 = 0.15;
/// A hand that is so many times as fast as one that aims does not aim, and it need not go beyond [`NEAR`] to be believed.
const SURE: f32 = 3.0;
/// The end of an outline that has met its beginning leaves nothing to go on with: it takes this much more to
/// believe in it.
const COMPLETE: f32 = 2.5;
/// So many places of the way are compared with the figure.
const PLACES: usize = 16;

/// The mean pace (mm/ms) at which a hand puts something in its place `way` mm away, to 2 mm: Fitts's law.
fn aimed(way: f32) -> f32 {
    way / (150.0 * (1.0 + (1.0 + way / 2.0).log2()))
}

/// The steps of a hand: how far and how fast it goes.
#[derive(Clone, Copy, Debug)]
struct Steps {
    since: f32,
    way: f32,
    last: Vec2,
}

impl Steps {
    fn new(sample: &Sample) -> Steps {
        Steps { since: sample.dt_ms, way: 0.0, last: sample.pos() }
    }

    /// The hand is at `sample`. Returns a finished step: its length and its pace (pt/ms).
    fn to(&mut self, sample: &Sample) -> Option<(f32, f32)> {
        self.way += self.last.distance(sample.pos());
        self.last = sample.pos();
        let gone = sample.dt_ms - self.since;
        if gone < STEP_MS {
            return None;
        }
        let step = (self.way, self.way / gone);
        *self = Steps::new(sample);
        Some(step)
    }
}

/// What a hand does after a rest that has made a figure of its line.
#[derive(Clone, Debug)]
pub struct Onward {
    /// The pace (pt/ms) at which half of the line was drawn, or faster. 0 when the samples do not tell.
    pace: f32,
    /// How far (pt) the hand has to leave the figure behind, and how far when it is faster than one that aims.
    far: f32,
    near: f32,
    glass_mm_per_pt: f32,
    steps: Steps,
    /// Where the hand was since it was last slow, and whether it has been brisk since.
    run: Vec<Vec2>,
    is_brisk: bool,
    /// When the run began (ms).
    since: f32,
}

impl Onward {
    /// `line`: what has been drawn up to the rest. `None` when there is nothing.
    pub fn new(line: &[Sample], figure: &Figure, glass_mm_per_pt: f32) -> Option<Onward> {
        let (first, last) = (line.first()?, line.last()?);
        let area = Rect::from_points(line.iter().map(Sample::pos));
        let size = area.width().hypot(area.height());
        let is_complete = figure.is_closed() && first.pos().distance(last.pos()) <= NEAR * size;
        let more = if is_complete { COMPLETE } else { 1.0 };
        let near = NEAR_MM / glass_mm_per_pt * more;
        let far = near.max(NEAR * size * more);

        let mut steps = Steps::new(first);
        let mut paces: Vec<(f32, f32)> = line.iter().filter_map(|sample| steps.to(sample)).collect();
        paces.sort_by(|a, b| a.1.total_cmp(&b.1));
        let half = 0.5 * paces.iter().map(|(way, _)| way).sum::<f32>();
        let mut way = 0.0;
        let middle = paces.iter().find(|(step, _)| {
            way += step;
            way >= half
        });
        let pace = middle.map_or(0.0, |(_, pace)| *pace);
        Some(Onward { pace, far, near, glass_mm_per_pt, steps: Steps::new(last), run: vec![last.pos()], is_brisk: false, since: last.dt_ms })
    }

    /// The hand is at `sample`, and `figure` has followed it: whether it draws on.
    pub fn draws(&mut self, sample: &Sample, figure: &Figure) -> bool {
        self.run.push(sample.pos());
        if let Some((_, pace)) = self.steps.to(sample) {
            self.is_brisk = pace > 0.0 && pace >= BRISK * self.pace;
            if !self.is_brisk {
                self.run = vec![sample.pos()];
                self.since = sample.dt_ms;
            }
        }
        let way = self.run[0].distance(sample.pos());
        let is_sure = way >= SURE * aimed(way * self.glass_mm_per_pt) / self.glass_mm_per_pt * (sample.dt_ms - self.since);
        let far = if is_sure { self.near } else { self.far };
        if !self.is_brisk || self.pace <= 0.0 || way < far {
            return false;
        }
        let line: Vec<DVec2> = figure.polyline().into_iter().map(DVec2::from).collect();
        let off = |p: Vec2| line.windows(2).map(|w| DVec2::from(p).distance_to_segment(w[0], w[1])).fold(f64::INFINITY, f64::min);
        let places = self.run.iter().step_by(self.run.len().div_ceil(PLACES));
        places.map(|p| off(*p)).fold(0.0, f64::max) >= f64::from(far)
    }
}
