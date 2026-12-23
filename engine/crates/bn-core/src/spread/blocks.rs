//! Blocks: what must never be separated when a page is pulled apart.
//!
//! The lines of handwriting come from [`ink_lines`], fed only with strokes that are written.
//! Everything else then finds the line or the drawing it belongs to:
//!
//! - **drawings**: tall strokes and straight lines that touch each other, with everything inside
//!   them; a closed shape holds the text it goes around, a bracket the lines next to it
//! - **marks** (dots, accents, commas): the line they are in, else the one that was being written
//! - **straight strokes**: a fraction bar holds what stands above and below it, an underline
//!   belongs to the line above it, a minus to its own line
//! - **exponents, indices, labels**: small groups go with the letter or the drawing they are at
//! - **highlighters**: the line they mark
//! - ink on an image or a text box goes with it
//!
//! All distances are in writing heights ([`parts`](super::parts::parts)), so the size of the
//! writing does not matter.

use std::collections::HashMap;

use super::parts::{Part, Role};
use crate::geom::{closest_on_segment, dist_sq_segment_segment, point_in_polygon, Rect, Vec2};
use crate::handwriting::ink_lines;
use crate::page::PageView;

/// Words are further apart than this.
const WORD_GAP: f32 = 0.8;
/// Exponents, indices and labels are at most this wide.
const SHORT_WORD: f32 = 3.0;
/// Half the height of a line that a gap must keep clear of, as a share of its height: small
/// enough that lines written close together still have a gap between them.
const LINE_CORE: f32 = 0.25;
/// Free height between a fraction bar and what stands above or below it.
const FRACTION_GAP: f32 = 1.3;
/// Strokes of a drawing touch when they are this close.
const TOUCH: f32 = 0.5;
/// Pages with more tall straight lines than this are hatched: every line counts as drawn.
const MAX_POLES: usize = 400;

/// Things that move together.
pub(super) struct Block {
    /// Indices of its parts.
    pub parts: Vec<usize>,
    /// Bounds of its ink.
    pub ink: Rect,
    /// The heights no gap may go through; `None` for what a gap may cross (an image, a
    /// separator), which then goes to the side [`Block::at`] is on.
    pub solid: Option<(f32, f32)>,
    /// The height that decides on which side of a gap the block is.
    pub at: f32,
    /// True for handwriting, false for drawings, images and single strokes.
    pub is_line: bool,
    /// True for lines and frames that may reach across a gap without being in the way.
    pub is_loose: bool,
}

/// Sets of parts that belong together (union-find).
struct Groups(Vec<usize>);

impl Groups {
    fn root(&mut self, mut i: usize) -> usize {
        while self.0[i] != i {
            self.0[i] = self.0[self.0[i]];
            i = self.0[i];
        }
        i
    }

    fn join(&mut self, a: usize, b: usize) {
        let (a, b) = (self.root(a), self.root(b));
        self.0[a.max(b)] = a.min(b);
    }
}

/// Rectangles sorted by height, to look only at those that reach into a range.
struct Shelf(Vec<(Rect, f32, usize)>);

impl Shelf {
    fn new(items: impl Iterator<Item = (usize, Rect)>) -> Shelf {
        let mut sorted: Vec<(Rect, f32, usize)> = items.map(|(i, area)| (area, area.b, i)).collect();
        sorted.sort_by(|a, b| a.0.t.total_cmp(&b.0.t));
        let mut lowest = f32::NEG_INFINITY;
        for item in &mut sorted {
            lowest = lowest.max(item.1);
            item.1 = lowest;
        }
        Shelf(sorted)
    }

    /// The items that touch `area`, by their upper end.
    fn touching(&self, area: Rect) -> impl Iterator<Item = usize> + '_ {
        let from = self.0.partition_point(|item| item.1 < area.t);
        self.0[from..].iter().take_while(move |item| item.0.t <= area.b).filter(move |item| item.0.intersects(&area)).map(|item| item.2)
    }
}

/// A line of handwriting.
struct Line {
    /// Its letters from left to right.
    letters: Vec<usize>,
    /// Bounds of the letters and of the marks found so far.
    bounds: Rect,
    /// Typical height of its letters.
    height: f32,
    /// A point on the middle of the line and the slope of the line.
    middle: Vec2,
    slope: f32,
}

impl Line {
    fn new(mut letters: Vec<usize>, height: f32, parts: &[Part], unit: f32) -> Line {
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
        Line { letters, bounds, height, middle, slope: if slope.abs() <= 0.25 { slope } else { 0.0 } }
    }

    /// Height of the middle of the line at `x`.
    fn level(&self, x: f32) -> f32 {
        self.middle.y + self.slope * (x.clamp(self.bounds.l, self.bounds.r) - self.middle.x)
    }

    /// Distance from `area` to the line in the direction of writing, 0 when it is above or below.
    fn aside(&self, area: &Rect) -> f32 {
        (area.l - self.bounds.r).max(self.bounds.l - area.r).max(0.0)
    }
}

/// Something drawn that keeps its parts together.
struct Drawing {
    /// One of its parts.
    part: usize,
    area: Rect,
    /// The closed line it consists of, when it is a single one.
    outline: Option<Vec<Vec2>>,
    /// True when what lies inside belongs to it.
    holds: bool,
    /// True when text was found inside.
    is_frame: bool,
}

impl Drawing {
    fn contains(&self, p: Vec2) -> bool {
        self.area.contains(p) && self.outline.as_ref().is_none_or(|outline| point_in_polygon(p, outline))
    }
}

struct Layout<'a> {
    parts: &'a [Part<'a>],
    unit: f32,
    groups: Groups,
    lines: Vec<Line>,
    /// The line of each letter.
    line_of: Vec<Option<usize>>,
    /// The strokes in the order they were written, and the place of each part in it.
    written: Vec<usize>,
    place: Vec<usize>,
    /// Parts that found where they belong.
    settled: Vec<bool>,
    drawings: Vec<Drawing>,
}

/// Gathers the parts of the page into blocks. `x` is where the lines are looked at, for lines
/// that climb or fall; NaN for the middle of the page.
pub(super) fn blocks(view: &PageView, parts: &[Part], unit: f32, x: f32) -> Vec<Block> {
    let mut layout = Layout::new(parts, unit);
    layout.attach_arrow_heads();
    layout.find_lines(view);
    layout.find_drawings();
    layout.fill_drawings();
    layout.settle_lines();
    let shelf = Shelf::new(layout.lines.iter().enumerate().map(|(i, line)| (i, line.bounds)));
    layout.attach_marks(&shelf);
    layout.attach_rules(&shelf);
    layout.attach_small_words(&shelf);
    layout.attach_to_drawings(&shelf);
    layout.attach_figures(&shelf);
    layout.attach_markers(&shelf);
    layout.attach_to_boxes();
    layout.into_blocks(x)
}

impl<'a> Layout<'a> {
    fn new(parts: &'a [Part<'a>], unit: f32) -> Layout<'a> {
        let mut written: Vec<usize> =
            (0..parts.len()).filter(|i| parts[*i].role != Role::None && parts[*i].element.as_stroke().is_some()).collect();
        written.sort_by_key(|i| (parts[*i].element.created_ms(), parts[*i].element.id()));
        let mut place = vec![0; parts.len()];
        for (at, i) in written.iter().enumerate() {
            place[*i] = at;
        }
        Layout {
            parts,
            unit,
            groups: Groups((0..parts.len()).collect()),
            lines: Vec::new(),
            line_of: vec![None; parts.len()],
            written,
            place,
            settled: vec![false; parts.len()],
            drawings: Vec::new(),
        }
    }

    fn with_role(&self, role: Role) -> Vec<usize> {
        (0..self.parts.len()).filter(|i| self.parts[*i].role == role).collect()
    }

    fn area(&self, part: usize) -> Rect {
        self.parts[part].area
    }

    /// The head of an arrow is drawn right after its shaft, at one of its ends.
    fn attach_arrow_heads(&mut self) {
        for at in 0..self.written.len() {
            let shaft = self.written[at];
            if !self.parts[shaft].is_tall(self.unit) || self.parts[shaft].outline().is_some() {
                continue;
            }
            let path = self.parts[shaft].path(2);
            let (Some(from), Some(to)) = (path.first(), path.last()) else { continue };
            for next in self.written[at + 1..].iter().copied().take(2) {
                let area = self.area(next).inflate(0.3 * self.unit);
                if area.height() > 3.0 * self.unit || !(area.contains(*from) || area.contains(*to)) {
                    break;
                }
                self.groups.join(shaft, next);
                self.settled[next] = true;
            }
        }
    }

    fn find_lines(&mut self, view: &PageView) {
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

    // -----------------------------------------------------------------------------------------
    // Drawings
    // -----------------------------------------------------------------------------------------

    /// Finds the drawings: tall figures, and straight lines where they touch something drawn.
    fn find_drawings(&mut self) {
        let tall = |i: &usize| self.parts[*i].is_tall(self.unit) && !self.parts[*i].is_paper();
        let figures: Vec<usize> = self.with_role(Role::Figure).into_iter().filter(tall).collect();
        let poles: Vec<usize> = self.with_role(Role::Pole).into_iter().filter(tall).collect();
        let mut pieces: Vec<(usize, Rect)> = figures.iter().map(|i| (*i, self.area(*i))).collect();
        if poles.len() > MAX_POLES {
            pieces.extend(poles.iter().map(|i| (*i, self.area(*i))));
        } else {
            self.join_straight_lines(&poles, &figures, &mut pieces);
        }
        for (i, _) in &pieces {
            self.settled[*i] = true;
        }
        self.drawings = self.merge_pieces(pieces);
    }

    /// Straight lines form a drawing with what they touch: axes, tables, a roof. A line alone
    /// (between two columns, from one note to another) does not.
    fn join_straight_lines(&mut self, poles: &[usize], figures: &[usize], pieces: &mut Vec<(usize, Rect)>) {
        let reach = TOUCH * self.unit;
        // The heights between which each pole is touched.
        let mut touched: Vec<Option<(f32, f32)>> = vec![None; poles.len()];
        let touch = |touched: &mut Option<(f32, f32)>, y: f32| {
            let (top, bottom) = touched.unwrap_or((y, y));
            *touched = Some((top.min(y), bottom.max(y)));
        };
        let ends: Vec<(Vec2, Vec2)> = poles.iter().map(|i| self.parts[*i].straight.unwrap_or_default()).collect();
        for (a, pole) in poles.iter().enumerate() {
            let area = self.area(*pole).inflate(reach);
            for (b, other) in poles.iter().enumerate().skip(a + 1) {
                if !area.intersects(&self.area(*other)) {
                    continue;
                }
                if let Some(at) = meeting(ends[a], ends[b], reach) {
                    self.groups.join(*pole, *other);
                    touch(&mut touched[a], at.y);
                    touch(&mut touched[b], at.y);
                }
            }
            for figure in figures {
                if !area.intersects(&self.area(*figure)) {
                    continue;
                }
                let path = self.parts[*figure].path(32);
                for at in path.windows(2).filter_map(|w| meeting(ends[a], (w[0], w[1]), reach)) {
                    self.groups.join(*pole, *figure);
                    touch(&mut touched[a], at.y);
                }
            }
        }
        for rule in self.with_role(Role::Rule) {
            let area = self.area(rule);
            if area.width() < SHORT_WORD * self.unit {
                continue;
            }
            let Some(line) = self.parts[rule].straight else { continue };
            let met: Vec<(usize, Vec2)> = (0..poles.len())
                .filter(|i| area.inflate(reach).intersects(&self.area(poles[*i])))
                .filter_map(|i| Some((i, meeting(ends[i], line, reach)?)))
                .collect();
            // An underline that begins at the margin line is no table.
            let crosses = met.iter().any(|(_, at)| at.x - area.l > self.unit && area.r - at.x > self.unit);
            if met.is_empty() || (met.len() == 1 && !crosses && self.is_underline(&area)) {
                continue;
            }
            for (i, at) in met {
                self.groups.join(poles[i], rule);
                touch(&mut touched[i], at.y);
            }
            pieces.push((rule, area));
        }
        for (pole, touched) in poles.iter().zip(touched) {
            let Some((_, lowest)) = touched else { continue };
            let mut area = self.area(*pole);
            // Below its head, the line in the middle of a T separates two columns.
            if lowest <= area.t + (3.0 * self.unit).max(0.15 * area.height()) {
                area.b = lowest;
            }
            pieces.push((*pole, area));
        }
    }

    /// True when letters stand close above most of the straight line.
    fn is_underline(&self, rule: &Rect) -> bool {
        let y = rule.center().y;
        self.lines.iter().any(|line| line.bounds.t < y && line.bounds.b > y - 1.3 * self.unit && self.cover(line, rule) >= 0.4)
    }

    /// Share of the straight line that has letters of `line` above or below it.
    fn cover(&self, line: &Line, rule: &Rect) -> f32 {
        let shared: f32 = line.letters.iter().map(|i| self.area(*i)).map(|a| (a.r.min(rule.r) - a.l.max(rule.l)).max(0.0)).sum();
        shared / rule.width().max(f32::MIN_POSITIVE)
    }

    /// Pieces that touch or whose areas overlap are one drawing.
    fn merge_pieces(&mut self, pieces: Vec<(usize, Rect)>) -> Vec<Drawing> {
        let margin = 0.15 * self.unit;
        // Area, one part and number of pieces, by group.
        let mut by_root: HashMap<usize, (Rect, usize, usize)> = HashMap::new();
        for (part, area) in pieces {
            let known = by_root.entry(self.groups.root(part)).or_insert((Rect::EMPTY, part, 0));
            *known = (known.0.union(&area.inflate(margin)), known.1.min(part), known.2 + 1);
        }
        let mut found: Vec<(Rect, usize, usize)> = by_root.into_values().collect();
        loop {
            found.sort_by(|a, b| a.0.t.total_cmp(&b.0.t).then(a.1.cmp(&b.1)));
            let before = found.len();
            let mut merged: Vec<(Rect, usize, usize)> = Vec::with_capacity(before);
            let mut open = 0;
            for (area, part, count) in found {
                while open < merged.len() && merged[open].0.b < area.t {
                    open += 1;
                }
                match merged[open..].iter_mut().find(|m| m.0.intersects(&area)) {
                    Some(drawing) => {
                        self.groups.join(drawing.1, part);
                        drawing.0.extend(&area);
                        drawing.2 += count;
                    }
                    None => merged.push((area, part, count)),
                }
            }
            found = merged;
            // A drawing that grew can reach others.
            if found.len() == before {
                break;
            }
        }
        found
            .into_iter()
            .map(|(area, part, count)| {
                let outline = if count == 1 { self.parts[part].outline() } else { None };
                Drawing { part, area, holds: count > 1 || outline.is_some(), outline, is_frame: false }
            })
            .collect()
    }

    /// Gives the drawings what lies inside them. Of a line that is partly inside, only the
    /// letters above, in or below the drawing go with it, all or none.
    fn fill_drawings(&mut self) {
        let mut drawings = std::mem::take(&mut self.drawings);
        let others = Shelf::new(
            (0..self.parts.len())
                .filter(|i| !self.settled[*i] && !matches!(self.parts[*i].role, Role::Letter | Role::None) && !self.parts[*i].is_paper())
                .map(|i| (i, self.area(i))),
        );
        for drawing in drawings.iter_mut().filter(|d| d.holds) {
            for line in &mut self.lines {
                if !line.bounds.intersects(&drawing.area) {
                    continue;
                }
                let parts = self.parts;
                let is_near = |i: &usize| (drawing.area.l..=drawing.area.r).contains(&parts[*i].area.center().x);
                let near = line.letters.iter().filter(|i| is_near(i)).count();
                let inside = line.letters.iter().filter(|i| drawing.contains(parts[**i].area.center())).count();
                if near == 0 || 2 * inside < near {
                    continue;
                }
                drawing.is_frame |= inside >= 6;
                for i in line.letters.iter().filter(|i| is_near(i)) {
                    self.groups.join(drawing.part, *i);
                    self.settled[*i] = true;
                }
                line.letters.retain(|i| !is_near(i));
            }
            for i in others.touching(drawing.area) {
                if drawing.contains(self.parts[i].area.center()) {
                    self.groups.join(drawing.part, i);
                    self.settled[i] = true;
                }
            }
        }
        self.drawings = drawings;
    }

    // -----------------------------------------------------------------------------------------
    // Lines
    // -----------------------------------------------------------------------------------------

    /// Measures the lines again, without the letters that went to a drawing. A line that climbs
    /// or falls comes in pieces, each a little higher or lower than the one before; pieces that
    /// go on where the other one ends become one line.
    fn settle_lines(&mut self) {
        let mut pieces = std::mem::take(&mut self.lines);
        pieces.retain(|line| !line.letters.is_empty());
        pieces = pieces.into_iter().map(|line| Line::new(line.letters, line.height, self.parts, self.unit)).collect();
        pieces.sort_by(|a, b| a.bounds.l.total_cmp(&b.bounds.l));
        let level = |letters: &[usize]| letters.iter().map(|i| self.area(*i).center().y).sum::<f32>() / letters.len() as f32;
        let mut same = Groups((0..pieces.len()).collect());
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

    /// The line a mark or a straight stroke belongs to: the one it is in, else among those it is
    /// close to the one that was being written, else the closest. `fits` can refuse lines the
    /// stroke is not in.
    fn host(&self, part: usize, shelf: &Shelf, fits: impl Fn(&Line) -> bool) -> Option<usize> {
        let area = self.area(part);
        let p = area.center();
        let written_with = self.written_with(part);
        let (mut inside, mut near, mut written) = (None, None, None);
        let closer = |best: Option<(f32, usize)>, distance: f32| best.is_none_or(|(d, _)| distance < d);
        for index in shelf.touching(area.inflate(3.0 * self.unit)) {
            let line = &self.lines[index];
            let height = line.height.max(self.unit);
            let from_middle = (p.y - line.level(p.x)).abs();
            let outside = from_middle - 0.5 * line.height;
            let is_above = p.y < line.level(p.x);
            if outside <= 0.0 {
                if closer(inside, from_middle) {
                    inside = Some((from_middle, index));
                }
            } else if outside <= if is_above { 1.3 } else { 0.9 } * height && fits(line) {
                if closer(near, outside) {
                    near = Some((outside, index));
                }
                if written_with[0] == Some(index) || (written.is_none() && written_with[1] == Some(index)) {
                    written = Some((outside, index));
                }
            }
        }
        inside.or(written).or(near).map(|(_, index)| index)
    }

    fn join_line(&mut self, line: usize, part: usize) {
        self.groups.join(self.lines[line].letters[0], part);
        self.settled[part] = true;
    }

    fn attach_marks(&mut self, shelf: &Shelf) {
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

    fn attach_rules(&mut self, shelf: &Shelf) {
        // The short ones first: what follows an equals sign is close to the end of its line.
        let mut rules = self.with_role(Role::Rule);
        rules.sort_by(|a, b| self.area(*a).width().total_cmp(&self.area(*b).width()));
        for rule in rules {
            if self.settled[rule] {
                continue;
            }
            let area = self.area(rule);
            if let (Some(above), Some(below)) = (self.next_to_bar(&area, shelf, true), self.next_to_bar(&area, shelf, false)) {
                if above != below {
                    self.join_line(above, rule);
                    self.join_line(below, rule);
                }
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
        // Letters under an underlined heading are further away.
        if (line.level(bar.center().x) - y).abs() > 1.5 * reach {
            return None;
        }
        let mut part = Rect::EMPTY;
        for area in line.letters.iter().map(|i| self.area(*i)) {
            if zone.contains(&area.center().x) {
                part.extend(&area);
            } else if (area.l - bar.r).max(bar.l - area.r) < self.unit {
                return None;
            }
        }
        let is_centered = (part.center().x - bar.center().x).abs() <= 0.2 * bar.width() + 0.3 * self.unit;
        is_centered.then_some(index)
    }

    /// Exponents, indices and the limits of sums: lines of short words that are smaller than the
    /// letters they are right next to.
    fn attach_small_words(&mut self, shelf: &Shelf) {
        for index in 0..self.lines.len() {
            let words = self.words(index);
            if !words.iter().all(|word| word.width() <= SHORT_WORD * self.unit) {
                continue;
            }
            let mut votes: Vec<(usize, usize)> = Vec::new();
            for word in &words {
                for other in shelf.touching(word.inflate(0.6 * self.unit)).filter(|other| *other != index) {
                    let height = self.lines[other].height;
                    let is_next_to = |area: Rect| {
                        let aside = (word.l - area.r).max(area.l - word.r);
                        let shared = word.b.min(area.b) - word.t.max(area.t);
                        word.height() <= 0.8 * area.height().max(height)
                            && aside <= 0.6 * self.unit
                            && (shared >= 0.25 * word.height() || (aside < 0.0 && shared >= -0.35 * self.unit))
                    };
                    if self.lines[other].letters.iter().any(|i| is_next_to(self.area(*i))) {
                        match votes.iter_mut().find(|(line, _)| *line == other) {
                            Some((_, count)) => *count += 1,
                            None => votes.push((other, 1)),
                        }
                    }
                }
            }
            if let Some((other, count)) = votes.into_iter().max_by_key(|(_, count)| *count) {
                if 2 * count >= words.len() {
                    self.groups.join(self.lines[index].letters[0], self.lines[other].letters[0]);
                }
            }
        }
    }

    /// The areas of the words of a line.
    fn words(&self, line: usize) -> Vec<Rect> {
        let mut words: Vec<Rect> = Vec::new();
        for area in self.lines[line].letters.iter().map(|i| self.area(*i)) {
            match words.last_mut() {
                Some(word) if area.l - word.r <= WORD_GAP * self.unit => word.extend(&area),
                _ => words.push(area),
            }
        }
        words
    }

    // -----------------------------------------------------------------------------------------
    // What is left
    // -----------------------------------------------------------------------------------------

    /// Labels at the edge of a drawing go with it, and a bracket keeps its lines together.
    fn attach_to_drawings(&mut self, shelf: &Shelf) {
        for index in 0..self.drawings.len() {
            let Drawing { part, area, holds, is_frame, .. } = self.drawings[index];
            let is_bracket = !holds && area.height() <= 15.0 * self.unit && area.width() <= 0.5 * area.height();
            for line in shelf.touching(area.inflate(1.5 * self.unit)) {
                let is_label = || {
                    self.lines[line].bounds.intersects(&area.inflate(1.25 * self.unit))
                        && self.words(line).iter().all(|word| word.width() <= SHORT_WORD * self.unit)
                };
                let belongs = if is_bracket {
                    let level = self.lines[line].level(area.center().x);
                    level > area.t && level < area.b && self.lines[line].aside(&area) <= 1.5 * self.unit
                } else {
                    !is_frame && is_label()
                };
                if belongs {
                    self.groups.join(part, self.lines[line].letters[0]);
                }
            }
        }
    }

    /// Small shapes: around a word or two lines, or drawn into a line.
    fn attach_figures(&mut self, shelf: &Shelf) {
        for figure in self.with_role(Role::Figure) {
            let area = self.area(figure);
            if self.settled[figure] || self.parts[figure].is_paper() {
                continue;
            }
            let mut around: Vec<usize> = Vec::new();
            for index in shelf.touching(area) {
                let line = &self.lines[index];
                let (level, half) = (line.level(area.center().x), 0.5 * line.height);
                let shared = area.b.min(level + half) - area.t.max(level - half);
                if shared >= 0.6 * line.height && self.cover(line, &area) > 0.0 {
                    around.push(index);
                }
            }
            if around.is_empty() {
                around.extend(self.host(figure, shelf, |_| true));
            }
            for line in around {
                self.join_line(line, figure);
            }
        }
    }

    /// A highlighter goes with the line it marks most of, or with the line it underlines.
    fn attach_markers(&mut self, shelf: &Shelf) {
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

    /// What is written and drawn on an image or a text box goes with it.
    fn attach_to_boxes(&mut self) {
        let boxes: Vec<usize> = self.with_role(Role::Box).into_iter().filter(|i| !self.parts[*i].is_paper()).collect();
        if boxes.is_empty() {
            return;
        }
        let mut items: Vec<(usize, Rect)> = self.lines.iter().map(|line| (line.letters[0], line.bounds)).collect();
        items.extend(self.drawings.iter().map(|d| (d.part, d.area)));
        items.extend(boxes.iter().map(|i| (*i, self.area(*i))));
        items.extend((0..self.parts.len()).filter(|i| !self.settled[*i] && self.is_single(*i)).map(|i| (i, self.area(i))));
        let shelf = Shelf::new(items.iter().enumerate().map(|(at, (_, area))| (at, *area)));
        for below in boxes {
            let area = self.area(below);
            let size = area.width() * area.height();
            for at in shelf.touching(area) {
                let (part, on_top) = items[at];
                let width = on_top.r.min(area.r) - on_top.l.max(area.l);
                let height = on_top.b.min(area.b) - on_top.t.max(area.t);
                // Lines have no thickness, so both sides are compared, not the areas.
                let is_on_it = width >= 0.7 * on_top.width() && height >= 0.7 * on_top.height();
                if part != below && is_on_it && on_top.width() * on_top.height() <= size {
                    self.groups.join(below, part);
                }
            }
        }
    }

    /// True for a stroke that belongs to no line and no drawing yet.
    fn is_single(&self, part: usize) -> bool {
        matches!(self.parts[part].role, Role::Mark | Role::Rule | Role::Pole | Role::Figure | Role::Marker) && !self.parts[part].is_paper()
    }

    // -----------------------------------------------------------------------------------------
    // Result
    // -----------------------------------------------------------------------------------------

    fn into_blocks(mut self, x: f32) -> Vec<Block> {
        let hull = |solid: Option<(f32, f32)>, t: f32, b: f32| Some(solid.map_or((t, b), |(top, bottom)| (top.min(t), bottom.max(b))));
        let mut blocks: Vec<Block> = Vec::new();
        let mut block_of: HashMap<usize, usize> = HashMap::new();
        for (i, part) in self.parts.iter().enumerate().filter(|(_, p)| p.role != Role::None) {
            let root = self.groups.root(i);
            let index = *block_of.entry(root).or_insert_with(|| {
                blocks.push(Block { parts: Vec::new(), ink: Rect::EMPTY, solid: None, at: 0.0, is_line: false, is_loose: false });
                blocks.len() - 1
            });
            let block = &mut blocks[index];
            block.parts.push(i);
            block.ink.extend(&part.ink());
            if part.role == Role::Figure && !part.is_paper() {
                block.solid = hull(block.solid, part.area.t, part.area.b);
            }
        }
        let page = self.lines.iter().fold(Rect::EMPTY, |acc, line| acc.union(&line.bounds));
        let x = if x.is_finite() { x } else { page.center().x };
        for line in &self.lines {
            let block = &mut blocks[block_of[&self.groups.root(line.letters[0])]];
            let (level, half) = (line.level(x), LINE_CORE * line.height);
            block.solid = hull(block.solid, level - half, level + half);
            block.is_line = true;
        }
        for drawing in &self.drawings {
            let block = &mut blocks[block_of[&self.groups.root(drawing.part)]];
            block.solid = hull(block.solid, drawing.area.t, drawing.area.b);
            block.is_line &= !drawing.holds;
        }
        for block in &mut blocks {
            let has = |f: &dyn Fn(usize) -> bool| block.parts.iter().any(|i| f(*i));
            // An image goes where most of it lies, with everything on it.
            let on_box = block.parts.iter().map(|i| &self.parts[*i]).filter(|p| p.role == Role::Box && !p.is_paper()).map(|p| p.area);
            let size = |area: &Rect| area.width() * area.height();
            if let Some(area) = on_box.max_by(|a, b| size(a).total_cmp(&size(b))).filter(|area| 2.0 * size(area) >= size(&block.ink)) {
                (block.solid, block.at, block.is_line) = (None, area.center().y, false);
            } else if let Some((top, bottom)) = block.solid {
                block.at = (top + bottom) * 0.5;
            } else if has(&|i| self.parts[i].is_paper() || self.parts[i].role == Role::Pole) {
                (block.at, block.is_loose) = (block.ink.t, true);
            } else {
                block.at = block.ink.center().y;
            }
        }
        blocks
    }
}

/// The point of the segment `a` where it comes within `reach` of the segment `b`.
fn meeting(a: (Vec2, Vec2), b: (Vec2, Vec2), reach: f32) -> Option<Vec2> {
    if dist_sq_segment_segment(a.0, a.1, b.0, b.1) > reach * reach {
        return None;
    }
    let (along, other) = (a.1 - a.0, b.1 - b.0);
    let cross = along.cross(other);
    let t = (b.0 - a.0).cross(other) / cross;
    if cross != 0.0 && (0.0..=1.0).contains(&t) {
        return Some(a.0 + along * t);
    }
    // They do not cross: the end of `b` that is closer.
    let (from, to) = (closest_on_segment(b.0, a.0, a.1), closest_on_segment(b.1, a.0, a.1));
    Some(a.0 + along * if from.0 <= to.0 { from.1 } else { to.1 })
}
