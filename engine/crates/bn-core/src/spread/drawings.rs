//! Drawings: tall strokes and straight lines that touch each other, with everything inside them
//! and the labels next to them.

use std::collections::{HashMap, HashSet};

use super::blocks::Layout;
use super::index::{Groups, Shelf};
use super::lines::SHORT_WORD;
use super::parts::{plots, Role, TALL};
use crate::geom::{closest_on_segment, dist_sq_segment_segment, point_in_polygon, vec2, Rect, Vec2};
use crate::page::PageView;

/// Strokes of a drawing touch when they are this close.
const TOUCH: f32 = 0.5;
/// The lines of a small drawing are drawn soon after each other: at most so many strokes lie between
/// two that touch.
const DRAWN_WITHIN: usize = 16;
/// A small drawing is larger than a letter: at least this long and this wide, in writing heights.
const SMALL_LENGTH: f32 = 2.2;
const SMALL_WIDTH: f32 = 1.2;
/// A line with so many marks across it, at least this long, is a number line however flat it is.
const TICKS: usize = 3;
const NUMBER_LINE: f32 = 5.0;
/// A letter this close to several drawings stands between them, as the names in a tree diagram do.
const BETWEEN: f32 = 0.6;
/// Pages with more tall straight lines than this are hatched: every line counts as drawn.
const MAX_POLES: usize = 400;

/// Something drawn that keeps its parts together.
pub(super) struct Drawing {
    /// One of its parts.
    pub part: usize,
    pub area: Rect,
    /// The closed line it consists of, when it is a single one.
    pub outline: Option<Vec<Vec2>>,
    /// True when what lies inside belongs to it.
    pub holds: bool,
    /// True when text was found inside.
    pub is_frame: bool,
}

impl Drawing {
    /// True for an open line down the page: a brace, a bracket of a matrix, an integral sign.
    fn is_bracket(&self, unit: f32) -> bool {
        !self.holds && self.area.height() <= 15.0 * unit && self.area.width() <= 0.5 * self.area.height()
    }

    fn contains(&self, p: Vec2) -> bool {
        self.area.contains(p) && self.outline.as_ref().is_none_or(|outline| point_in_polygon(p, outline))
    }
}

impl Layout<'_> {
    /// The head of an arrow is drawn right after its shaft, at one of its ends.
    pub fn attach_arrow_heads(&mut self) {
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

    /// Finds the drawings: plots and their sliders, tall figures, and straight lines where they touch
    /// something drawn.
    pub fn find_drawings(&mut self, view: &PageView) {
        let tall = |i: &usize| self.parts[*i].is_tall(self.unit) && !self.parts[*i].is_paper();
        let figures: Vec<usize> = self.with_role(Role::Figure).into_iter().filter(tall).collect();
        let poles: Vec<usize> = self.with_role(Role::Pole).into_iter().filter(tall).collect();
        let mut pieces: Vec<(usize, Rect)> = figures.iter().map(|i| (*i, self.area(*i))).collect();
        if poles.len() > MAX_POLES {
            pieces.extend(poles.iter().map(|i| (*i, self.area(*i))));
        } else {
            self.join_straight_lines(&poles, &figures, &mut pieces);
        }
        self.join_small_lines(&mut pieces);
        // A slider may lie anywhere on the page, so it is a drawing of its own.
        let sliders: Vec<Vec<usize>> = view.knobs().iter().map(|knob| knob.places().collect()).collect();
        let is_slider: HashSet<usize> = sliders.iter().flatten().copied().collect();
        let plots = plots(self.parts).into_iter().map(|plot| plot.filter(|i| !is_slider.contains(i)).collect());
        for whole in plots.chain(sliders) {
            let parts: Vec<usize> = whole.into_iter().filter(|i| self.parts[*i].role != Role::None).collect();
            for i in &parts {
                self.groups.join(parts[0], *i);
                pieces.push((*i, self.area(*i)));
            }
        }
        for (i, _) in &pieces {
            self.settled[*i] = true;
        }
        for line in &mut self.lines {
            line.letters.retain(|i| !self.settled[*i]);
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
            if self.is_separator(*pole, lowest) {
                area.b = lowest;
            }
            pieces.push((*pole, area));
        }
    }

    /// Whether there are letters right to the left and right to the right of `area`, at its height.
    fn has_beside(&self, letters: &Shelf, area: &Rect) -> [bool; 2] {
        let reach = 1.2 * self.unit;
        let is_level = |i: &usize| {
            let letter = self.area(*i);
            let shared = letter.b.min(area.b) - letter.t.max(area.t);
            !area.contains(letter.center()) && 2.0 * shared >= letter.height().min(area.height())
        };
        [(area.l - reach, area.l), (area.r, area.r + reach)].map(|(l, r)| {
            let side = Rect { l, r, ..*area };
            letters.touching(side).filter(is_level).any(|i| side.contains(vec2(self.area(i).center().x, area.center().y)))
        })
    }

    /// Below its head, the line in the middle of a T separates two columns. The axis of a plot does
    /// not, even if it only goes down. `lowest` is where the lowest line touches the pole.
    fn is_separator(&self, pole: usize, lowest: f32) -> bool {
        let area = self.area(pole);
        !self.parts[pole].is_arrow() && lowest <= area.t + (3.0 * self.unit).max(0.15 * area.height())
    }

    /// Straight strokes of any size are a drawing when they touch and are larger than a letter
    /// together: a circuit, a structural formula, the edges of a tree, a number line.
    fn join_small_lines(&mut self, pieces: &mut Vec<(usize, Rect)>) {
        let is_line = |i: &usize| {
            let part = &self.parts[*i];
            matches!(part.role, Role::Letter | Role::Rule | Role::Pole)
                && !self.settled[*i]
                && !part.is_paper()
                && part.straight.is_some_and(|(a, b)| a.distance(b) >= 0.5 * self.unit)
                && !(part.role == Role::Rule && self.is_underline(&part.area))
        };
        let lines: Vec<(usize, usize)> = self.written.iter().copied().enumerate().filter(|(_, i)| is_line(i)).collect();
        // Each two that touch, and how far down each line is touched.
        let mut pairs: Vec<(usize, usize)> = Vec::new();
        let mut lowest = vec![f32::NEG_INFINITY; lines.len()];
        for (b, (at, other)) in lines.iter().enumerate() {
            for a in (0..b).rev().take_while(|a| lines[*a].0 + DRAWN_WITHIN >= *at) {
                let ends = [lines[a].1, *other].map(|i| self.parts[i].straight.unwrap_or_default());
                if let Some(at) = meeting(ends[0], ends[1], 0.3 * self.unit) {
                    pairs.push((a, b));
                    lowest[a] = lowest[a].max(at.y);
                    lowest[b] = lowest[b].max(at.y);
                }
            }
        }
        let mut touching = Groups::new(lines.len());
        let is_open = |a: &usize| self.parts[lines[*a].1].role == Role::Pole && self.is_separator(lines[*a].1, lowest[*a]);
        for (a, b) in pairs.into_iter().filter(|(a, b)| !is_open(a) && !is_open(b)) {
            touching.join(a, b);
        }
        let mut found: HashMap<usize, (Rect, usize)> = HashMap::new();
        for (a, (_, i)) in lines.iter().enumerate() {
            let known = found.entry(touching.root(a)).or_insert((Rect::EMPTY, 0));
            *known = (known.0.union(&self.area(*i)), known.1 + 1);
        }
        let letters = Shelf::new(self.with_role(Role::Letter).into_iter().map(|i| (i, self.area(i))));
        let is_drawing = |(area, count): (Rect, usize)| {
            let (long, wide) = (area.width().max(area.height()), area.width().min(area.height()));
            count > 1
                && long >= SMALL_LENGTH * self.unit
                && (wide >= SMALL_WIDTH * self.unit || (count > TICKS && long >= NUMBER_LINE * self.unit))
                // A sign such as "is not in" has letters on both sides.
                && !(long <= TALL * self.unit && self.has_beside(&letters, &area) == [true, true])
        };
        found.retain(|_, known| is_drawing(*known));
        for (a, (_, i)) in lines.iter().enumerate() {
            let root = touching.root(a);
            if found.contains_key(&root) {
                self.groups.join(lines[root].1, *i);
                pieces.push((*i, self.area(*i)));
            }
        }
    }

    /// True when letters stand close above most of the straight line.
    fn is_underline(&self, rule: &Rect) -> bool {
        let y = rule.center().y;
        self.lines.iter().any(|line| line.bounds.t < y && line.bounds.b > y - 1.3 * self.unit && self.cover(line, rule) >= 0.4)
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
    pub fn fill_drawings(&mut self) {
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
                drawing.is_frame |= inside >= 3;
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

    /// Strokes that link the line above to the line below, as the bonds of a structural formula do:
    /// a row of nothing but upright strokes, each right between two letters and with none beside it.
    pub fn attach_links(&mut self, shelf: &Shelf) {
        let reach = BETWEEN * self.unit;
        let letters = Shelf::new(self.lines.iter().flat_map(|line| &line.letters).map(|i| (*i, self.area(*i))));
        for index in 0..self.lines.len() {
            let mut linked: Vec<usize> = Vec::new();
            let is_link = |i: &usize| {
                let area = self.area(*i);
                if self.has_beside(&letters, &area) != [false, false] {
                    return None;
                }
                let next_to = |from: f32, to: f32| {
                    let end = Rect { l: area.l - 0.3 * self.unit, t: from, r: area.r + 0.3 * self.unit, b: to };
                    shelf.touching(end).filter(|other| *other != index).flat_map(|other| &self.lines[other].letters).copied().find(|i| {
                        let letter = self.area(*i);
                        letter.intersects(&end) && (letter.center().y < area.t || letter.center().y > area.b)
                    })
                };
                self.parts[*i].straight.and(next_to(area.t - reach, area.t).zip(next_to(area.b, area.b + reach)))
            };
            let is_row = self.lines[index].letters.iter().all(|i| is_link(i).map(|(above, below)| linked.extend([above, below])).is_some());
            if is_row {
                for i in linked {
                    self.groups.join(self.lines[index].letters[0], i);
                }
            }
        }
    }

    /// A bracket keeps the lines next to it together, and labels go with the closest drawing.
    pub fn attach_to_drawings(&mut self, shelf: &Shelf) {
        for drawing in self.drawings.iter().filter(|d| d.is_bracket(self.unit)) {
            let area = drawing.area;
            for index in shelf.touching(area.inflate(1.5 * self.unit)) {
                let line = &mut self.lines[index];
                let level = line.level(area.center().x);
                if level > area.t && level < area.b && line.aside(&area) <= 1.5 * self.unit {
                    self.groups.join(drawing.part, line.letters[0]);
                    line.is_tied = true;
                }
            }
        }
        let drawings = Shelf::new(self.drawings.iter().enumerate().filter(|(_, d)| !d.is_frame).map(|(i, d)| (i, d.area)));
        for index in 0..self.lines.len() {
            let words = self.words(index);
            // One or two words, or the numbers along an axis.
            let widest = if words.len() <= 2 { SHORT_WORD } else { 1.8 } * self.unit;
            if self.lines[index].is_tied || words.iter().any(|word| word.width() > widest) {
                continue;
            }
            let bounds = self.lines[index].bounds;
            let distance = |i: &usize| {
                let area = self.drawings[*i].area;
                let aside = (bounds.l - area.r).max(area.l - bounds.r).max(0.0);
                aside.hypot((bounds.t - area.b).max(area.t - bounds.b).max(0.0))
            };
            let is_beside = |i: &usize| {
                let drawing = &self.drawings[*i];
                !drawing.is_bracket(self.unit) || (drawing.area.t..=drawing.area.b).contains(&bounds.center().y)
            };
            let near = drawings.touching(bounds.inflate(1.25 * self.unit)).filter(is_beside);
            let mut near: Vec<usize> = near.collect();
            near.sort_by(|a, b| distance(a).total_cmp(&distance(b)));
            let count = near.iter().filter(|i| distance(i) <= BETWEEN * self.unit).count().max(1);
            for drawing in near.into_iter().take(count) {
                self.groups.join(self.drawings[drawing].part, self.lines[index].letters[0]);
            }
        }
    }

    /// Small shapes: around a word or two lines, or drawn into a line.
    pub fn attach_figures(&mut self, shelf: &Shelf) {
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
