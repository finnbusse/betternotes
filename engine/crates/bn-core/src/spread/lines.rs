//! The lines of handwriting on a page.

use std::collections::HashMap;

use super::blocks::Layout;
use super::index::{Groups, Shelf};
use super::parts::{Part, Role};
use crate::geom::{Rect, Vec2};
use crate::handwriting::ink_lines;
use crate::page::PageView;

/// Words are further apart than this.
const WORD_GAP: f32 = 0.8;
/// Exponents, indices and labels are at most this wide.
pub(super) const SHORT_WORD: f32 = 3.0;

/// A line of handwriting.
pub(super) struct Line {
    /// Its letters from left to right.
    pub letters: Vec<usize>,
    /// Bounds of the letters and of the marks found so far.
    pub bounds: Rect,
    /// Typical height of its letters.
    pub height: f32,
    /// A point on the middle of the line and the slope of the line.
    middle: Vec2,
    slope: f32,
    /// True when it is a part of something larger: a fraction, an exponent, a system of equations.
    pub is_tied: bool,
}

impl Line {
    pub fn new(mut letters: Vec<usize>, height: f32, parts: &[Part], unit: f32) -> Line {
        letters.sort_by(|a, b| parts[*a].area.l.total_cmp(&parts[*b].area.l));
        let centers: Vec<Vec2> = letters.iter().map(|i| parts[*i].area.center()).collect();
        let bounds = letters.iter().fold(Rect::EMPTY, |acc, i| acc.union(&parts[*i].area));
        let middle = centers.iter().fold(Vec2::ZERO, |acc, c| acc + *c) * (1.0 / centers.len().max(1) as f32);
        let (mut xy, mut xx) = (0.0, 0.0);
        for center in &centers {
            let from_middle = *center - middle;
            xy += from_middle.x * from_middle.y;
            xx += from_middle.x * from_middle.x;
        }
        // A few letters say nothing about the slope, and handwriting does not climb steeply.
        let slope = if centers.len() >= 5 && bounds.width() >= 10.0 * unit && xx > 0.0 { xy / xx } else { 0.0 };
        Line { letters, bounds, height, middle, slope: if slope.abs() <= 0.25 { slope } else { 0.0 }, is_tied: false }
    }

    /// Height of the middle of the line at `x`.
    pub fn level(&self, x: f32) -> f32 {
        self.middle.y + self.slope * (x.clamp(self.bounds.l, self.bounds.r) - self.middle.x)
    }

    /// Distance from `area` to the line in the direction of writing, 0 when it is above or below.
    pub fn aside(&self, area: &Rect) -> f32 {
        (area.l - self.bounds.r).max(self.bounds.l - area.r).max(0.0)
    }
}

impl Layout<'_> {
    /// Finds the lines of the letters that are not a part of an arrow.
    pub fn find_lines(&mut self, view: &PageView) {
        let letters: HashMap<u64, usize> =
            self.with_role(Role::Letter).into_iter().filter(|i| !self.settled[*i]).map(|i| (self.parts[i].element.id(), i)).collect();
        self.lines = ink_lines(view, |s| letters.contains_key(&s.id))
            .into_iter()
            .map(|line| {
                let strokes = line.ids.iter().filter_map(|id| letters.get(id).copied()).collect();
                Line::new(strokes, line.height, self.parts, self.unit)
            })
            .collect();
    }

    /// Measures the lines again, without the letters that went to a drawing. A line that climbs
    /// or falls comes in pieces, each a little higher or lower than the one before; pieces that
    /// go on where the other one ends become one line.
    pub fn settle_lines(&mut self) {
        let mut pieces = std::mem::take(&mut self.lines);
        pieces.retain(|line| !line.letters.is_empty());
        pieces = pieces.into_iter().map(|line| Line::new(line.letters, line.height, self.parts, self.unit)).collect();
        pieces.sort_by(|a, b| a.bounds.l.total_cmp(&b.bounds.l));
        let level = |letters: &[usize]| letters.iter().map(|i| self.area(*i).center().y).sum::<f32>() / letters.len() as f32;
        let mut same = Groups::new(pieces.len());
        for (at, left) in pieces.iter().enumerate() {
            let last = level(&left.letters[left.letters.len().saturating_sub(4)..]);
            let from = pieces.partition_point(|line| line.bounds.l <= left.bounds.r - self.unit);
            for (offset, right) in pieces[from..].iter().take_while(|line| line.bounds.l <= left.bounds.r + 3.0 * self.unit).enumerate() {
                if at != from + offset && (level(&right.letters[..right.letters.len().min(4)]) - last).abs() <= 0.8 * self.unit {
                    same.join(at, from + offset);
                }
            }
        }
        let mut merged: Vec<(Vec<usize>, f32)> = vec![(Vec::new(), 0.0); pieces.len()];
        for (at, piece) in pieces.into_iter().enumerate() {
            let line = &mut merged[same.root(at)];
            line.1 += piece.height * piece.letters.len() as f32;
            line.0.extend(piece.letters);
        }
        for (letters, height) in merged.into_iter().filter(|(letters, _)| !letters.is_empty()) {
            for i in &letters {
                self.groups.join(letters[0], *i);
                self.line_of[*i] = Some(self.lines.len());
            }
            let height = height / letters.len() as f32;
            self.lines.push(Line::new(letters, height, self.parts, self.unit));
        }
    }

    /// The lines that were being written when the stroke was made: before it and after it.
    fn written_with(&self, part: usize) -> [Option<usize>; 2] {
        let at = self.place[part];
        let line_at = |i: &usize| self.line_of[*i];
        [self.written[..at].iter().rev().take(8).find_map(line_at), self.written[at + 1..].iter().take(8).find_map(line_at)]
    }

    /// The line whose letters are at the height of `area`, next to it or around it.
    pub fn line_through(&self, area: &Rect, shelf: &Shelf) -> Option<usize> {
        let p = area.center();
        let from_middle = |index: &usize| (p.y - self.lines[*index].level(p.x)).abs();
        // Room for another sign between the last letter and this one, as in "x - =".
        let around = Rect { l: area.l - 5.0 * self.unit, r: area.r + 5.0 * self.unit, ..*area };
        shelf
            .touching(around)
            .filter(|index| from_middle(index) <= 0.5 * self.lines[*index].height)
            .min_by(|a, b| from_middle(a).total_cmp(&from_middle(b)))
    }

    /// The line a mark or a straight stroke belongs to: the one it is in, else among those it is
    /// close to the one that was being written, else the closest. `fits` can refuse lines the
    /// stroke is not in.
    pub fn host(&self, part: usize, shelf: &Shelf, fits: impl Fn(&Line) -> bool) -> Option<usize> {
        let area = self.area(part);
        if let Some(line) = self.line_through(&area, shelf) {
            return Some(line);
        }
        let p = area.center();
        let is_near = |index: &usize| {
            let line = &self.lines[*index];
            let from_middle = p.y - line.level(p.x);
            // Dots stand further above their line than commas hang below it.
            let reach = if from_middle < 0.0 { 1.3 } else { 0.9 } * line.height.max(self.unit);
            from_middle.abs() - 0.5 * line.height <= reach && fits(line)
        };
        let near: Vec<usize> = shelf.touching(area.inflate(3.0 * self.unit)).filter(is_near).collect();
        let written = self.written_with(part).into_iter().flatten().find(|line| near.contains(line));
        let distance = |index: &usize| (p.y - self.lines[*index].level(p.x)).abs() - 0.5 * self.lines[*index].height;
        written.or_else(|| near.into_iter().min_by(|a, b| distance(a).total_cmp(&distance(b))))
    }

    /// Makes a part belong to a line.
    pub fn join_line(&mut self, line: usize, part: usize) {
        self.groups.join(self.lines[line].letters[0], part);
        self.settled[part] = true;
    }

    /// Share of the straight line that has letters of `line` above or below it.
    pub fn cover(&self, line: &Line, rule: &Rect) -> f32 {
        let shared: f32 = line.letters.iter().map(|i| self.area(*i)).map(|a| (a.r.min(rule.r) - a.l.max(rule.l)).max(0.0)).sum();
        shared / rule.width().max(f32::MIN_POSITIVE)
    }

    /// The areas of the words of a line.
    pub fn words(&self, line: usize) -> Vec<Rect> {
        let mut words: Vec<Rect> = Vec::new();
        for area in self.lines[line].letters.iter().map(|i| self.area(*i)) {
            match words.last_mut() {
                Some(word) if area.l - word.r <= WORD_GAP * self.unit => word.extend(&area),
                _ => words.push(area),
            }
        }
        words
    }
}
