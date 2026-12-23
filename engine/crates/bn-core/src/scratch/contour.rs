//! What a pen that shades turns at: the outlines around a scribble.
//!
//! A hand that fills a shape stops where the shape ends, so its turns lie along ink that was
//! there before. So do the turns of a scratch that reaches the words on both sides of the one
//! it removes. What tells them apart is not how close the ink is but what it is: letters end
//! after a few millimetres and each side has its own, an outline goes on around the scribble.

use super::zigzag::{Turn, Zigzag};
use super::LONG_LINE;
use crate::geom::Vec2;
use crate::hit::hits_stroke;
use crate::model::Stroke;

/// The pen turned at a line when on both sides this share of the turns is as close to it as
/// this, in mm.
const GUIDED_SHARE: f32 = 0.8;
pub const GUIDED_REACH: f32 = 0.8;
/// The longer the run, the worse the aim. A hand that fills an outline stops up to this share of
/// a run short of it, and not more than so many mm, for that share of the turns.
const SHORT_OF: f32 = 0.08;
const MAX_SHORT_OF: f32 = 2.5;
const FILLED_SHARE: f32 = 0.6;
/// An outline that is filled is about as high as the scribble: neither has less than this share
/// of the height of the other. A box around a paragraph is much higher than a scratch over one of
/// its words, a line the word was struck through with has no height at all.
const SAME_HEIGHT: f32 = 0.5;
/// Ends of strokes that are this close, in mm, continue each other.
const JOINED: f32 = 1.5;

/// How far from the scribble the lines can be that [`guides`] has to know, in page units: the
/// ones the pen turned at, and those that make an outline of them, up to its largest height.
pub fn look_around(zigzag: &Zigzag, mm: f32) -> f32 {
    let blur = zigzag.turns.iter().map(|turn| turn.blur).fold(0.0, f32::max);
    (GUIDED_REACH * mm + blur).max((1.0 / SAME_HEIGHT - 1.0) * zigzag.height)
}

/// True when the pen of the scribble turned at `lines`, on both sides, as it does when a shape
/// is shaded or filled. `mm` is the length of a millimetre on the glass in page units.
pub fn guides(lines: &[&Stroke], zigzag: &Zigzag, mm: f32) -> bool {
    let turns = Turns::new(zigzag);
    let is_near = |stroke: &Stroke, turn: &Turn, reach: f32| hits_stroke(stroke, turn.at, reach * mm + turn.blur);
    // A long line guides the side it is on, an outline both.
    let mut guiding: Vec<&Stroke> =
        lines.iter().copied().filter(|stroke| extent_across(&[stroke], zigzag.axis) >= LONG_LINE * mm).collect();
    for outline in joined(lines, JOINED * mm) {
        let height = extent_across(&outline, zigzag.axis);
        let has_both_sides = turns.share(0.0, |turn, _| outline.iter().any(|stroke| is_near(stroke, turn, GUIDED_REACH)));
        if height < SAME_HEIGHT * zigzag.height || !has_both_sides {
            continue;
        }
        // Up to where the pen was meant to go, or a little beyond.
        let short_of = (SHORT_OF * zigzag.width / mm).clamp(GUIDED_REACH, MAX_SHORT_OF);
        let is_filled = zigzag.height >= SAME_HEIGHT * height
            && turns.share(FILLED_SHARE, |turn, outwards| {
                let ahead = Turn { at: turn.at + outwards * (0.5 * short_of * mm), ..*turn };
                outline.iter().any(|stroke| is_near(stroke, turn, GUIDED_REACH) || is_near(stroke, &ahead, 0.5 * short_of))
            });
        if is_filled {
            return true;
        }
        guiding.extend(&outline);
    }
    turns.share(GUIDED_SHARE, |turn, _| guiding.iter().any(|stroke| is_near(stroke, turn, GUIDED_REACH)))
}

/// The turns of a zigzag, each with the direction the pen came from the inside.
struct Turns(Vec<(Turn, Vec2)>);

impl Turns {
    fn new(zigzag: &Zigzag) -> Turns {
        let first_way = (zigzag.turns[1].at - zigzag.turns[0].at).dot(zigzag.axis);
        let sides = [zigzag.axis * -first_way.signum(), zigzag.axis * first_way.signum()];
        Turns(zigzag.turns.iter().zip(sides.into_iter().cycle()).map(|(turn, outwards)| (*turn, outwards)).collect())
    }

    /// True when on both sides at least `share` of the turns, and at least one, pass `test`.
    fn share(&self, share: f32, test: impl Fn(&Turn, Vec2) -> bool) -> bool {
        let passed: Vec<bool> = self.0.iter().map(|(turn, outwards)| test(turn, *outwards)).collect();
        (0..2).all(|side| {
            let turns = passed.iter().skip(side).step_by(2);
            let count = turns.clone().filter(|passed| **passed).count();
            count > 0 && count as f32 >= share * turns.count() as f32
        })
    }
}

/// How far the strokes reach across `axis` together.
fn extent_across(strokes: &[&Stroke], axis: Vec2) -> f32 {
    let across = axis.perp();
    let (low, high) = strokes
        .iter()
        .flat_map(|stroke| stroke.samples.iter())
        .map(|sample| sample.pos().dot(across))
        .fold((f32::INFINITY, f32::NEG_INFINITY), |(low, high), v| (low.min(v), high.max(v)));
    high - low
}

/// The strokes in groups that continue each other end to end, such as the four lines of a box.
fn joined<'a>(strokes: &[&'a Stroke], reach: f32) -> Vec<Vec<&'a Stroke>> {
    let ends = |stroke: &Stroke| [stroke.samples.first(), stroke.samples.last()].map(|end| end.map_or(Vec2::ZERO, |end| end.pos()));
    let mut left: Vec<&Stroke> = strokes.to_vec();
    let mut groups = Vec::new();
    while let Some(first) = left.pop() {
        let mut group = vec![first];
        let mut next = 0;
        while next < group.len() {
            let from = ends(group[next]);
            left.retain(|stroke| {
                let is_joined = ends(stroke).iter().any(|end| from.iter().any(|from| from.distance(*end) <= reach));
                if is_joined {
                    group.push(stroke);
                }
                !is_joined
            });
            next += 1;
        }
        groups.push(group);
    }
    groups
}
