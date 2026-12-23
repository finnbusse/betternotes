//! What belongs to a line without being a letter of it: dots and commas, straight strokes,
//! exponents, highlighters.

use super::blocks::Layout;
use super::index::Shelf;
use super::lines::{Line, SHORT_WORD};
use super::parts::Role;
use crate::geom::Rect;

/// Free height between a fraction bar and what stands above or below it.
const FRACTION_GAP: f32 = 1.3;

impl Layout<'_> {
    /// Dots, accents and commas.
    pub fn attach_marks(&mut self, shelf: &Shelf) {
        for mark in self.with_role(Role::Mark) {
            if self.settled[mark] {
                continue;
            }
            if let Some(line) = self.host(mark, shelf, |_| true) {
                self.join_line(line, mark);
                self.lines[line].bounds.extend(&self.parts[mark].area);
            }
        }
    }

    /// Straight strokes: fraction bars, underlines, minus signs.
    pub fn attach_rules(&mut self, shelf: &Shelf) {
        // The short ones first: what follows an equals sign is close to the end of its line.
        let mut rules = self.with_role(Role::Rule);
        rules.sort_by(|a, b| self.area(*a).width().total_cmp(&self.area(*b).width()));
        for rule in rules {
            if self.settled[rule] {
                continue;
            }
            let area = self.area(rule);
            if let Some((above, below)) = self.fraction(rule, shelf) {
                self.join_line(above, rule);
                self.join_line(below, rule);
                let main = self.line_through(&area, shelf);
                main.into_iter().for_each(|line| self.join_line(line, rule));
                for line in [Some(above), Some(below), main].into_iter().flatten() {
                    self.lines[line].is_tied = true;
                }
                continue;
            }
            let is_short = area.width() <= SHORT_WORD * self.unit;
            let fits = |line: &Line| is_short || self.cover(line, &area) >= 0.4;
            // A long one underlines what is above it, whenever it was drawn.
            let above = |line: &Line| !is_short && line.level(area.center().x) < area.center().y && fits(line);
            if let Some(line) = self.host(rule, shelf, above).or_else(|| self.host(rule, shelf, fits)) {
                self.join_line(line, rule);
                if is_short {
                    self.lines[line].bounds.extend(&area);
                }
            }
        }
    }

    /// The lines of the numerator and the denominator when the straight stroke is a fraction bar.
    fn fraction(&self, bar: usize, shelf: &Shelf) -> Option<(usize, usize)> {
        let area = self.area(bar);
        let above = self.next_to_bar(&area, shelf, true)?;
        let below = self.next_to_bar(&area, shelf, false).filter(|below| *below != above)?;
        // Two strokes on top of each other are an equals sign or underline a heading.
        let place = self.place[bar];
        let around = place.saturating_sub(2)..=(place + 2).min(self.written.len() - 1);
        let is_double = self.written[around].iter().filter(|i| **i != bar && self.parts[**i].role == Role::Rule).any(|i| {
            let other = self.area(*i);
            let shared = area.r.min(other.r) - area.l.max(other.l);
            (other.center().y - area.center().y).abs() <= 0.8 * self.unit && shared >= 0.6 * area.width().max(other.width())
        });
        (!is_double).then_some((above, below))
    }

    /// The line close above or below a straight stroke, when it could be a part of a fraction:
    /// it ends where the stroke ends and stands about in its middle.
    fn next_to_bar(&self, bar: &Rect, shelf: &Shelf, above: bool) -> Option<usize> {
        let (y, reach) = (bar.center().y, FRACTION_GAP * self.unit);
        let zone = (bar.l - 0.2 * self.unit)..=(bar.r + 0.2 * self.unit);
        let side = if above { Rect { t: y - reach, b: y, ..*bar } } else { Rect { t: y, b: y + reach, ..*bar } };
        let mut closest: Option<(f32, usize)> = None;
        for index in shelf.touching(side) {
            for area in self.lines[index].letters.iter().map(|i| self.area(*i)) {
                let center = area.center();
                let gap = if above { y - area.b } else { area.t - y };
                let is_on_side = (center.y < y) == above && gap > -0.3 * self.unit && gap <= reach;
                if is_on_side && zone.contains(&center.x) && closest.is_none_or(|(g, _)| gap < g) {
                    closest = Some((gap, index));
                }
            }
        }
        let (_, index) = closest?;
        let line = &self.lines[index];
        // The part of the line at the bar, and the closest letters to its left and to its right.
        let mut part = Rect::EMPTY;
        let mut beside = [Rect::EMPTY; 2];
        for area in line.letters.iter().map(|i| self.area(*i)) {
            if zone.contains(&area.center().x) {
                part.extend(&area);
            } else if area.center().x < bar.l && (beside[0].is_empty() || area.r > beside[0].r) {
                beside[0] = area;
            } else if area.center().x > bar.r && (beside[1].is_empty() || area.l < beside[1].l) {
                beside[1] = area;
            }
        }
        // An underlined word has others next to it, what is next to a fraction is at the bar.
        let goes_on = beside.iter().filter(|area| !area.is_empty()).any(|area| {
            let is_on_side = if above { area.b <= y + 0.1 * self.unit } else { area.t >= y - 0.1 * self.unit };
            is_on_side && (area.l - bar.r).max(bar.l - area.r) < self.unit
        });
        if goes_on {
            return None;
        }
        // The next line of a text is further away from an underlined line than a denominator.
        if !above && bar.width() > 6.0 * self.unit {
            let mut ends: Vec<f32> = line.letters.iter().map(|i| self.area(*i).b).collect();
            ends.sort_by(f32::total_cmp);
            if ends[ends.len() / 2] - y > 2.2 * self.unit {
                return None;
            }
        }
        let is_centered = (part.center().x - bar.center().x).abs() <= 0.2 * bar.width() + 0.3 * self.unit;
        is_centered.then_some(index)
    }

    /// Exponents, indices and the limits of sums: lines of short words that are smaller than the
    /// letters they are right next to.
    pub fn attach_small_words(&mut self, shelf: &Shelf) {
        for index in 0..self.lines.len() {
            let words = self.words(index);
            if words.iter().any(|word| word.width() > SHORT_WORD * self.unit) {
                continue;
            }
            // Lines with a letter next to the words, and for how many of them.
            let mut votes: Vec<(usize, usize)> = Vec::new();
            for word in &words {
                for other in shelf.touching(word.inflate(0.6 * self.unit)).filter(|other| *other != index) {
                    let vote = self.closeness(word, &self.lines[other]);
                    match votes.iter_mut().find(|(line, _)| *line == other) {
                        Some((_, votes)) => *votes += vote,
                        None => votes.push((other, vote)),
                    }
                }
            }
            let most = votes.into_iter().max_by_key(|(_, votes)| *votes);
            if let Some((other, _)) = most.filter(|(_, votes)| *votes >= words.len()) {
                self.groups.join(self.lines[index].letters[0], self.lines[other].letters[0]);
                self.lines[index].is_tied = true;
            }
        }
    }

    /// 2 when the word is an exponent or an index at a letter of `line` (half of the words are
    /// enough for that), 1 when it could be the limit above or below a sum sign (all must be).
    fn closeness(&self, word: &Rect, line: &Line) -> usize {
        let mut closest = 0;
        for letter in line.letters.iter().map(|i| self.area(*i)) {
            let aside = (word.l - letter.r).max(letter.l - word.r);
            let shared = word.b.min(letter.b) - word.t.max(letter.t);
            if shared >= 0.25 * word.height() {
                if aside <= 0.6 * self.unit && word.height() <= 0.8 * letter.height().max(line.height) {
                    return 2;
                }
            } else if shared >= -0.6 * self.unit
                && word.height() <= 0.65 * letter.height()
                && (word.center().x - letter.center().x).abs() <= 0.6 * self.unit
                // The sign is high and stands in the middle of its line.
                && (letter.center().y - line.level(letter.center().x)).abs() <= 0.15 * letter.height()
            {
                closest = 1;
            }
        }
        closest
    }

    /// A highlighter goes with the line it marks most of, or with the line it underlines.
    pub fn attach_markers(&mut self, shelf: &Shelf) {
        for marker in self.with_role(Role::Marker) {
            if self.settled[marker] {
                continue;
            }
            let ink = self.parts[marker].ink();
            let mut best: Option<(f32, usize)> = None;
            for index in shelf.touching(ink) {
                let line = &self.lines[index];
                let (level, half) = (line.level(ink.center().x), 0.5 * line.height);
                let marked = (ink.b.min(level + half) - ink.t.max(level - half)) / line.height.max(f32::MIN_POSITIVE);
                let width = ink.r.min(line.bounds.r) - ink.l.max(line.bounds.l);
                let score = marked.min(1.0) * width.max(0.1);
                if marked >= 0.3 && best.is_none_or(|(s, _)| score > s) {
                    best = Some((score, index));
                }
            }
            let is_flat = ink.width() >= 3.0 * ink.height();
            let line = best.map(|(_, line)| line).or_else(|| {
                self.host(marker, shelf, |line| is_flat && line.level(ink.center().x) < ink.center().y && self.cover(line, &ink) >= 0.4)
            });
            if let Some(line) = line {
                self.join_line(line, marker);
            }
        }
    }
}
