//! What a pen that shades turns at: the outlines around a scribble.
//!
//! A hand that fills a shape stops where the shape ends, so its turns lie along ink that was
//! there before. So do the turns of a scratch that reaches the words on both sides of the one
//! it removes. What tells them apart is not how close the ink is but what it is: letters end
//! after a few millimetres and each side has its own, an outline goes on around the scribble.

use super::zigzag::{Turn, Zigzag};
use super::LONG_LINE;
use crate::geom::{vec2, Rect, Vec2};
use crate::hit::hits_stroke;
use crate::model::Stroke;

/// The pen turned at a line when on both sides this share of the turns is as close to it as
/// this, in mm.
pub const GUIDED_SHARE: f32 = 0.8;
pub const GUIDED_REACH: f32 = 0.8;
/// A hand that shades in a hurry stops up to so many mm short of the line. That share of the turns
/// is enough then, if there is a field between the lines that is being filled: the scribble has at
/// least this share of its height. A scratch over one line of a text in a box has less.
pub const SHORT_OF: f32 = 3.0;
pub const FILLED_SHARE: f32 = 0.6;
const FIELD_SHARE: f32 = 0.16;
/// Lines of drawings are at least this long, mm. The strokes of tall letters hardly are, and never
/// on both sides of a scratch.
pub const DRAWN_LINE: f32 = 6.0;
/// Letters turn back all the time, a line of a drawing gets on: after a way of [`LONG_LINE`] it is
/// away from where it was by this share of the way.
const GETS_ON: f32 = 0.6;
/// An outline that was drawn in pieces has at least this share of the height of the scribble. A
/// line the word was struck through with has no height at all.
const SAME_HEIGHT: f32 = 0.5;
/// Ends of strokes that are this close, in mm, continue each other.
const JOINED: f32 = 1.5;

/// How far from the scribble strokes can be that [`guides`] has to know, in page units: the ones the
/// pen turned at with the pieces that make an outline of them, and the lines around the field.
pub fn look_around(zigzag: &Zigzag, mm: f32) -> (f32, f32) {
    let blur = zigzag.turns.iter().map(|turn| turn.blur).fold(0.0, f32::max);
    let close = (SHORT_OF * mm + blur).max(zigzag.height);
    (close, close.max((1.0 / FIELD_SHARE - 1.0) * zigzag.height))
}

/// True when a stroke with these bounds can be a line around a field.
pub fn may_be_line(bounds: &Rect, mm: f32) -> bool {
    bounds.width().max(bounds.height()) >= DRAWN_LINE * mm
}

/// True when the pen of the scribble turned at `lines`, on both sides, as it does when a shape
/// is shaded or filled. `mm` is the length of a millimetre on the glass in page units.
pub fn guides(lines: &[&Stroke], zigzag: &Zigzag, mm: f32) -> bool {
    let turns = Turns::new(zigzag);
    let is_at = |stroke: &Stroke, turn: &Turn| hits_stroke(stroke, turn.at, GUIDED_REACH * mm + turn.blur);
    let is_before = |stroke: &Stroke, turn: &Turn, outwards: Vec2| {
        let reach = 0.5 * SHORT_OF * mm;
        is_at(stroke, turn) || hits_stroke(stroke, turn.at + outwards * reach, reach + turn.blur)
    };
    // A line guides the side it is on, an outline both.
    let drawn: Vec<&Stroke> =
        lines.iter().copied().filter(|stroke| may_be_line(&stroke.path_bounds(), mm) && gets_on(stroke, LONG_LINE * mm)).collect();
    let mut guiding = drawn.clone();
    guiding.retain(|stroke| extent_across(&[stroke], zigzag.axis) >= DRAWN_LINE * mm);
    for outline in joined(lines, JOINED * mm) {
        let has_both_sides = turns.share(0.0, |turn, outwards| outline.iter().any(|stroke| is_before(stroke, turn, outwards)));
        if has_both_sides && extent_across(&outline, zigzag.axis) >= SAME_HEIGHT * zigzag.height {
            guiding.extend(&outline);
        }
    }
    turns.share(GUIDED_SHARE, |turn, _| guiding.iter().any(|stroke| is_at(stroke, turn)))
        || turns.share(FILLED_SHARE, |turn, outwards| guiding.iter().any(|stroke| is_before(stroke, turn, outwards)))
            && zigzag.height >= FIELD_SHARE * height_of_field(&drawn, zigzag)
}

/// True when the pen turned at one of `lines` on one side at least. That is enough where the app has
/// drawn a graph: an area below it often has no line where it ends.
pub fn guides_a_side(lines: &[&Stroke], zigzag: &Zigzag, mm: f32) -> bool {
    let turns = Turns::new(zigzag);
    let is_at = |stroke: &Stroke, turn: &Turn| hits_stroke(stroke, turn.at, GUIDED_REACH * mm + turn.blur);
    let long: Vec<&Stroke> = lines.iter().copied().filter(|stroke| extent_across(&[stroke], zigzag.axis) >= DRAWN_LINE * mm).collect();
    (0..2).any(|side| turns.share_on(side, GUIDED_SHARE, |turn, _| long.iter().any(|stroke| is_at(stroke, turn))))
}

/// How much room there is between `lines` where the scribble is, across its runs. Without a
/// line on one of the sides, the field is taken to be as high as the scribble is wide.
fn height_of_field(lines: &[&Stroke], zigzag: &Zigzag) -> f32 {
    let mut scribble = [(f32::INFINITY, f32::NEG_INFINITY); PLACES];
    for run in &zigzag.runs {
        heights(run.points().iter().copied(), zigzag, |i, y| scribble[i] = (scribble[i].0.min(y), scribble[i].1.max(y)));
    }
    let mut room = [[f32::INFINITY; PLACES]; 2];
    for line in lines {
        heights(line.samples.iter().map(|s| s.pos()), zigzag, |i, y| {
            let (low, high) = scribble[i];
            if y < low {
                room[0][i] = room[0][i].min(low - y);
            } else if y > high {
                room[1][i] = room[1][i].min(y - high);
            }
        });
    }
    let sides: f32 = room
        .iter_mut()
        .map(|ways| {
            ways.sort_unstable_by(f32::total_cmp);
            ways[PLACES / 2]
        })
        .sum();
    if sides.is_finite() {
        zigzag.height + sides
    } else {
        zigzag.width
    }
}

/// Number of places along the runs at which the way to the next line is measured.
const PLACES: usize = 16;

/// Calls `found` for every place at which the path has a point, with the height of the point
/// across the runs.
fn heights(path: impl Iterator<Item = Vec2>, zigzag: &Zigzag, mut found: impl FnMut(usize, f32)) {
    let (from, to) = zigzag.core();
    let first_after = |x: f32| (((x - from) / (to - from)).clamp(0.0, 1.0) * PLACES as f32 - 0.5).ceil() as usize;
    let mut last: Option<Vec2> = None;
    for p in path.map(|p| vec2(p.dot(zigzag.axis), p.dot(zigzag.axis.perp()))) {
        let start = last.replace(p).unwrap_or(p);
        for i in first_after(start.x.min(p.x))..first_after(start.x.max(p.x)) {
            let x = from + (to - from) * (i as f32 + 0.5) / PLACES as f32;
            found(i, start.y + (p.y - start.y) * (x - start.x) / (p.x - start.x));
        }
    }
}

/// True when the stroke is far from any of its points after a way of `step`, see [`GETS_ON`].
fn gets_on(stroke: &Stroke, step: f32) -> bool {
    let mut points = stroke.samples.iter().map(|s| s.pos());
    let Some(mut from) = points.next() else { return false };
    let (mut at, mut since, mut way, mut far) = (from, 0.0, 0.0, 0.0);
    for p in points {
        since += at.distance(p);
        at = p;
        if since >= step {
            (way, far) = (way + since, far + from.distance(at));
            (from, since) = (at, 0.0);
        }
    }
    far + from.distance(at) >= GETS_ON * (way + since)
}

/// The turns of a zigzag, each with the direction the pen came from the inside.
pub struct Turns(Vec<(Turn, Vec2)>);

impl Turns {
    pub fn new(zigzag: &Zigzag) -> Turns {
        let first_way = (zigzag.turns[1].at - zigzag.turns[0].at).dot(zigzag.axis);
        let sides = [zigzag.axis * -first_way.signum(), zigzag.axis * first_way.signum()];
        Turns(zigzag.turns.iter().zip(sides.into_iter().cycle()).map(|(turn, outwards)| (*turn, outwards)).collect())
    }

    /// True when on both sides at least `share` of the turns, and at least one, pass `test`.
    pub fn share(&self, share: f32, test: impl Fn(&Turn, Vec2) -> bool) -> bool {
        (0..2).all(|side| self.share_on(side, share, &test))
    }

    /// The same for one side: that of the first turn (0) or the other one (1).
    fn share_on(&self, side: usize, share: f32, test: impl Fn(&Turn, Vec2) -> bool) -> bool {
        let turns = self.0.iter().skip(side).step_by(2);
        let count = turns.clone().filter(|(turn, outwards)| test(turn, *outwards)).count();
        count > 0 && count as f32 >= share * turns.count() as f32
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
