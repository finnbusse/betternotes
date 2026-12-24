//! What the order of writing says about what belongs together.
//!
//! In a text the pen goes to the right, and from the end of a line back to the left. Up or down
//! right next to the last letter it goes only within a formula: to an exponent, an index, a
//! numerator, and back. The place alone does not tell, because an exponent can stand as far
//! above its letter as the next line of a text.
//!
//! A new line below a short one can begin where a formula would go on. When in doubt it is a new
//! line, unless the strokes reach into each other.

use super::blocks::Layout;
use super::parts::Role;
use crate::geom::Rect;

/// The pen goes on from one of the last so many strokes, because letters have several.
const LAST_STROKES: usize = 3;
/// It goes on at most this far to the right and, from there, up. Lengths are in writing heights.
const NEXT_ASIDE: f32 = 1.2;
const NEXT_UP: f32 = 1.5;
/// An accent, a limit or a numerator is at most this far right above the last strokes.
const RIGHT_ABOVE: f32 = 1.2;
/// The pen comes back to the line, or gets from the numerator to the denominator, after at most
/// so many strokes.
const EXCURSION: usize = 80;
/// What is written between two letters of a line is at most this far above or below them.
const AWAY: f32 = 3.0;
/// A fraction bar is at least this long and at most this high relative to its length, because hands
/// draw it aslant.
const BAR_LENGTH: f32 = 0.8;
const BAR_HEIGHT: f32 = 0.35;
/// The numerator and the denominator are at most this far from the bar.
const BAR_GAP: f32 = 1.6;
/// The last stroke of the numerator can be an exponent high above the bar: at most this far from
/// the bar, and this far from the denominator when the bar was drawn before or after both.
const BAR_WAY: f32 = 2.5;
const PARTS_WAY: f32 = 4.0;
/// The parts can stand out on both sides of the bar by this and by this share of its length.
const PAST_BAR: f32 = 0.8;
const PAST_SHARE: f32 = 0.25;
/// Straight below the last stroke, a new line begins at this distance.
const LINE_GAP: f32 = 1.3;
/// Wider strokes than this are no dots, the bar over a letter for example.
const DOT: f32 = 0.6;
/// Straight strokes up to this height can be brackets and the bars of an absolute value.
const BRACKET: f32 = 6.0;
/// A dot belongs to the stroke before or after it when it is this close.
const DOT_GAP: f32 = 1.5;

impl Layout<'_> {
    /// Joins what was written one after the other and right next to each other, what was written on
    /// the way from one letter of a line to the next, and the two parts of a fraction.
    pub fn attach_by_order(&mut self) {
        let is_ink = |i: &usize| {
            let part = &self.parts[*i];
            match part.role {
                Role::Letter | Role::Rule => true,
                Role::Figure => !part.is_paper(),
                Role::Pole => part.area.height() <= BRACKET * self.unit,
                Role::Mark => part.area.width() >= DOT * self.unit,
                _ => false,
            }
        };
        let written: Vec<usize> = self.written.iter().copied().filter(is_ink).collect();
        for (at, next) in written.iter().enumerate() {
            self.join_fraction(&written, at);
            for last in &written[at.saturating_sub(LAST_STROKES)..at] {
                if self.goes_on(&self.area(*last), &self.area(*next)) {
                    self.groups.join(*last, *next);
                }
            }
        }
        let mut last_of: Vec<Option<usize>> = vec![None; self.lines.len()];
        for (at, part) in written.iter().enumerate() {
            let Some(line) = self.line_of[*part] else { continue };
            if let Some(from) = last_of[line].replace(at).filter(|from| (2..=EXCURSION).contains(&(at - from))) {
                self.join_excursion(&written[from..=at]);
            }
        }
        self.join_dots();
    }

    /// True when a hand gets from the stroke `last` to `next` within a formula or a letter.
    fn goes_on(&self, last: &Rect, next: &Rect) -> bool {
        let aside = (next.l - last.r).max(last.l - next.r);
        let (up, down) = (last.t - next.b, next.t - last.b);
        let is_right_of = next.center().x >= last.r && next.l >= last.center().x + 0.1 * self.unit;
        let is_above = next.center().y < last.t && next.b < last.center().y;
        (is_right_of && aside <= NEXT_ASIDE * self.unit && up <= NEXT_UP * self.unit && down <= 0.0)
            || (aside <= 0.0 && up.max(down) <= 0.0)
            || (is_above && aside <= 0.0 && up <= RIGHT_ABOVE * self.unit)
    }

    /// True when the pen went from `last` down and back to the left, or far down, as to a new line.
    /// The way to a fraction bar and from it is no new line.
    fn is_new_line(&self, last: &Rect, next: &Rect) -> bool {
        let down = next.t - last.b;
        let reach = if self.is_bar(last) || self.is_bar(next) { BAR_WAY } else { -0.2 };
        down >= reach * self.unit && (next.l < last.center().x || down >= LINE_GAP * self.unit)
    }

    fn is_bar(&self, area: &Rect) -> bool {
        area.width() >= BAR_LENGTH * self.unit && area.height() <= BAR_HEIGHT * area.width()
    }

    /// Joins the numerator and the denominator with the bar at `at`: what was written right before
    /// and after it, above and below it, in any order.
    fn join_fraction(&mut self, written: &[usize], at: usize) {
        let bar = self.area(written[at]);
        if !self.is_bar(&bar) || self.parts[written[at]].role == Role::Figure {
            return;
        }
        let y = bar.center().y;
        let past = PAST_BAR * self.unit + PAST_SHARE * bar.width();
        let is_near = |i: usize| (bar.l - past..=bar.r + past).contains(&self.area(i).center().x);
        let is_way = |last: usize, next: usize| {
            let (from, to) = (self.area(last), self.area(next));
            let is_across = from.b <= y + 0.3 * self.unit && to.t >= y - 0.3 * self.unit && to.t - from.b <= PARTS_WAY * self.unit;
            is_across || !self.is_new_line(&from, &to)
        };
        let before = written[..=at].windows(2).rev().take(EXCURSION).take_while(|w| is_near(w[0]) && is_way(w[0], w[1])).count();
        let after = written[at..].windows(2).take(EXCURSION).take_while(|w| is_near(w[1]) && is_way(w[0], w[1])).count();
        let (before, after) = (&written[at - before..at], &written[at + 1..=at + after]);

        // Above and below the bar: what was written after it, else what was written before it.
        let mut parts: [Vec<usize>; 2] = [Vec::new(), Vec::new()];
        for strokes in [after, before] {
            let is_open = parts.each_ref().map(Vec::is_empty);
            for i in strokes {
                let area = self.area(*i);
                let is_through = area.t < y - 0.2 * self.unit && area.b > y + 0.2 * self.unit;
                let side = usize::from(area.center().y > y);
                if is_open[side] && !is_through {
                    parts[side].push(*i);
                }
            }
        }
        if parts.iter().any(Vec::is_empty) {
            return;
        }
        let sides = parts.each_ref().map(|part| part.iter().fold(Rect::EMPTY, |all, i| all.union(&self.area(*i))));
        let is_close = (y - sides[0].b).max(sides[1].t - y) <= BAR_GAP * self.unit;
        let is_centered = |side: &Rect| (side.center().x - bar.center().x).abs() <= 0.25 * bar.width() + 0.4 * self.unit;
        // Below an underlined word the next line can begin just the same, but it goes on to the
        // right, or the underlined one began further to the left.
        let goes_on = |next: Option<&usize>, last: Option<&usize>| {
            next.zip(last).map(|(next, last)| (self.area(*next), self.area(*last))).is_some_and(|(next, last)| {
                let aside = (next.l - last.r).max(last.l - next.r);
                let is_level = |side: &Rect| next.center().y > side.t && next.center().y < side.b;
                aside <= NEXT_ASIDE * self.unit && (next.b <= y || next.t >= y) && sides.iter().any(is_level)
            })
        };
        let is_text = goes_on(written[..at - before.len()].last(), before.first()) || goes_on(written.get(at + after.len() + 1), after.last());
        // Two strokes on top of each other are an equals sign or underline a heading.
        let is_double = before.iter().chain(after).any(|i| {
            let other = self.area(*i);
            self.parts[*i].role == Role::Rule
                && (other.center().y - y).abs() <= 0.8 * self.unit
                && other.r.min(bar.r) - other.l.max(bar.l) >= 0.6 * bar.width().max(other.width())
        });
        if is_close && sides.iter().all(is_centered) && !is_text && !is_double {
            for i in parts.iter().flatten() {
                self.groups.join(written[at], *i);
            }
        }
    }

    /// Joins what was written between the first and the last of `strokes`, two letters of the same
    /// line, when it stands between them.
    fn join_excursion(&mut self, strokes: &[usize]) {
        let (first, between, last) = (strokes[0], &strokes[1..strokes.len() - 1], strokes[strokes.len() - 1]);
        let (from, to) = (self.area(first), self.area(last));
        let all = between.iter().fold(Rect::EMPTY, |all, i| all.union(&self.area(*i)));
        let (slack, away) = (0.5 * self.unit, AWAY * self.unit);
        let is_between = all.l >= from.l - slack && all.r <= to.r + slack;
        if is_between && all.b >= from.t.min(to.t) - away && all.t <= from.b.max(to.b) + away {
            between.iter().for_each(|i| self.groups.join(first, *i));
        }
    }

    /// Dots that are too far from every line, as in raised numbers, go with the stroke before or
    /// after them.
    fn join_dots(&mut self) {
        for at in 0..self.written.len() {
            let dot = self.written[at];
            if self.parts[dot].role != Role::Mark || self.settled[dot] {
                continue;
            }
            let around = self.area(dot).inflate(DOT_GAP * self.unit);
            let is_near = |i: &usize| matches!(self.parts[*i].role, Role::Letter | Role::Rule | Role::Mark) && around.intersects(&self.area(*i));
            let mut beside = [at.checked_sub(1), Some(at + 1)].into_iter().flatten().filter_map(|i| self.written.get(i).copied());
            if let Some(other) = beside.find(is_near) {
                self.groups.join(dot, other);
            }
        }
    }
}
