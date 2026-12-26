//! Making room between two lines of a page: what lies below a gap (`NativeEngine.spreadPlan`)
//! and moving it in one step (`NativeEngine.spreadApply`).
//!
//! A page is pulled apart between lines, never through something that was written or drawn as
//! one. [`plan`] finds the gap next to a point in four steps:
//!
//! 1. `parts`: every element gets a role: letter, mark, straight line, drawing, highlighter, box.
//! 2. `columns`: what stands in another column stays and is left out from here on.
//! 3. `blocks`: the rest is gathered into blocks that move together: a line with its dots,
//!    exponents and highlighter, a formula with its fractions, a drawing with its labels, a
//!    frame with the text in it. What the place leaves open, the order of writing tells.
//! 4. The heights the blocks take up leave free strips. The one closest to the point is the gap,
//!    and every block goes to the side its middle is on.
//!
//! Boxes and separators are never in the way: an image moves when most of it lies below the
//! gap, a line down the page or a frame around it when it begins there.
//!
//! Room can be made between a graph and one of its sliders. On two pages the slider would be ordinary
//! ink, so there they are never: see [`stay_together`].
//!
//! The analysis reads a snapshot and changes nothing. It takes time in proportion to the ink on
//! the page and is meant to be asked once per gesture, not per frame.

mod blocks;
mod columns;
mod drawings;
mod index;
mod lines;
mod order;
mod parts;
mod signs;
#[cfg(test)]
mod tests;

use std::collections::HashMap;
use std::sync::Arc;

use self::blocks::Block;
use self::parts::Role;
use crate::error::{EngineError, Result};
use crate::geom::{Affine, Rect};
use crate::model::{quantum, ElementList};
use crate::page::{Page, PageView, DIRTY_MARGIN};
use crate::select::{stays_in_range, transformed};

/// Free height between two blocks that is a gap, in writing heights.
const MIN_GAP: f32 = 0.3;
/// Distance the gap keeps from the ink next to it where there is room, in writing heights.
const CLEARANCE: f32 = 0.25;

/// Where a page can be pulled apart and what lies below, see `NativeEngine.spreadPlan`. Heights
/// are NaN where there is nothing.
#[derive(Clone, Debug)]
pub struct SpreadPlan {
    /// Height of the gap; NaN on an empty page.
    pub split: f32,
    /// Lower end of what stays above: `below_top - above_bottom` is how far the content below
    /// can move up before it touches ink.
    pub above_bottom: f32,
    /// Upper end of the content below.
    pub below_top: f32,
    /// Number of lines of handwriting below that can go to another page by themselves.
    pub lines: usize,
    /// Left and right end of the column that is pulled apart, NaN where it reaches to the edge
    /// of the page.
    pub sides: [f32; 2],
    /// Ids of the elements below, in z-order.
    pub below: Vec<u64>,
    /// For each of them the lower end of the line or object it belongs to.
    pub line_ends: Vec<f32>,
    /// Lower end of what is below and cannot go to another page, because a part of it stays here.
    pub kept_bottom: f32,
}

impl SpreadPlan {
    /// The plan for a page where there is nothing to pull apart.
    fn nothing() -> SpreadPlan {
        let sides = [f32::NAN; 2];
        SpreadPlan {
            split: f32::NAN,
            above_bottom: f32::NAN,
            below_top: f32::NAN,
            lines: 0,
            sides,
            below: Vec::new(),
            line_ends: Vec::new(),
            kept_bottom: f32::NAN,
        }
    }
}

/// Finds the gap next to the point `(x, y)` and what lies below it. With a NaN `x` the page is
/// pulled apart over its whole width even when it has columns.
pub fn plan(view: &PageView, x: f32, y: f32) -> SpreadPlan {
    let mut plan = SpreadPlan::nothing();
    let (mut parts, unit) = parts::parts(view);
    if y.is_nan() || parts.iter().all(|p| p.role == Role::None) {
        return plan;
    }
    let column = columns::find(&parts, unit, x, y);
    plan.sides = column.sides;
    // What stays beside the gap, as an obstacle for content that moves up.
    let mut staying: Vec<Rect> = Vec::new();
    for (part, _) in parts.iter_mut().zip(&column.beside).filter(|(_, beside)| **beside) {
        staying.push(part.ink());
        part.role = Role::None;
    }
    let blocks = blocks::blocks(view, &parts, unit, x);
    let y = y.clamp(f32::MIN, f32::MAX);
    let (from, to) = closest_gap(&blocks, unit, y);
    let y = y.clamp(from, to);
    let is_below = |block: &Block| block.at >= y;

    let (mut lowest, mut highest) = (f32::NEG_INFINITY, f32::INFINITY);
    for block in blocks.iter().filter(|b| !b.is_loose) {
        // An image that reaches across the gap says nothing about where to show it.
        if is_below(block) {
            plan.below_top = plan.below_top.min(block.ink.t);
            if block.ink.t >= from {
                highest = highest.min(block.ink.t);
            }
        } else {
            staying.push(block.ink);
            if block.ink.b <= to {
                lowest = lowest.max(block.ink.b);
            }
        }
    }
    plan.split = if lowest <= highest {
        let clearance = (CLEARANCE * unit).min((highest - lowest) * 0.5);
        // In a tight gap both bounds are its middle, but rounding can swap them: no `clamp`.
        y.max(lowest + clearance).min(highest - clearance)
    } else {
        // Written so close that the lines reach into each other: between their middles.
        ((lowest + highest) * 0.5).clamp(from, to)
    };

    let below: Vec<&Block> = blocks.iter().filter(|b| is_below(b)).collect();
    if let Some(room) = room_above(&staying, &below) {
        plan.above_bottom = plan.below_top - room;
    }
    let (lines, mut ends) = line_ends(&below);
    let taken_in;
    (taken_in, plan.kept_bottom) = stay_together(view, &below, &mut ends);
    plan.lines = lines - taken_in;
    let mut found: Vec<(usize, f32)> = below.iter().zip(&ends).flat_map(|(block, end)| block.parts.iter().map(|i| (*i, *end))).collect();
    found.sort_unstable_by_key(|(part, _)| *part);
    plan.below = found.iter().map(|(part, _)| parts[*part].element.id()).collect();
    plan.line_ends = found.into_iter().map(|(_, end)| end).collect();
    plan
}

/// The free strip between two blocks that is closest to `y`, open at the top and at the bottom
/// of the page. A point in the last block finds the strip above it: there is nothing to move
/// below the last block, unless an image lies there.
fn closest_gap(blocks: &[Block], unit: f32, y: f32) -> (f32, f32) {
    let mut taken: Vec<(f32, f32)> = blocks.iter().filter_map(|b| b.solid).collect();
    taken.sort_by(|a, b| a.0.total_cmp(&b.0));
    let last_end = blocks.iter().filter(|b| b.solid.is_some()).fold(f32::NEG_INFINITY, |acc, b| acc.max(b.ink.b));
    let has_more = |from: f32| blocks.iter().any(|b| b.solid.is_none() && !b.is_loose && b.at >= from);
    let mut best = (f32::NEG_INFINITY, taken.first().map_or(f32::INFINITY, |t| t.0));
    let mut end = f32::NEG_INFINITY;
    for (index, (_, bottom)) in taken.iter().enumerate() {
        end = end.max(*bottom);
        let next = taken.get(index + 1).map_or(f32::INFINITY, |t| t.0);
        let is_gap = if next.is_finite() { next - end >= MIN_GAP * unit } else { y > last_end || has_more(end) };
        let distance = |(from, to): (f32, f32)| (from - y).max(y - to).max(0.0);
        if is_gap && distance((end, next)) < distance(best) {
            best = (end, next);
        }
    }
    best
}

/// How far the blocks `below` can move up until one of them touches something that stays; `None`
/// when nothing is in their way.
fn room_above(staying: &[Rect], below: &[&Block]) -> Option<f32> {
    const CELLS: usize = 256;
    let page = below.iter().fold(Rect::EMPTY, |acc, b| acc.union(&b.ink));
    let cell = (page.width() / CELLS as f32).max(f32::MIN_POSITIVE);
    let cells = |area: &Rect| {
        let at = |x: f32| (((x - page.l) / cell) as usize).min(CELLS - 1);
        at(area.l.max(page.l))..=at(area.r.min(page.r))
    };
    let mut floor = [f32::NEG_INFINITY; CELLS];
    for area in staying.iter().filter(|a| a.l <= page.r && a.r >= page.l) {
        floor[cells(area)].iter_mut().for_each(|y| *y = y.max(area.b));
    }
    let above = |block: &&Block| floor[cells(&block.ink)].iter().copied().fold(f32::NEG_INFINITY, f32::max);
    let room = below.iter().filter(|b| !b.is_loose).map(|b| b.ink.t - above(b)).fold(f32::INFINITY, f32::min);
    room.is_finite().then_some(room)
}

/// The number of written lines among the blocks and the lower end of each block. Pieces of
/// writing side by side are one line and end together.
fn line_ends(blocks: &[&Block]) -> (usize, Vec<f32>) {
    let mut ends: Vec<f32> = blocks.iter().map(|b| b.ink.b).collect();
    let mut written: Vec<(usize, (f32, f32))> =
        blocks.iter().enumerate().filter(|(_, b)| b.is_line).filter_map(|(i, b)| Some((i, b.solid?))).collect();
    written.sort_by(|a, b| a.1 .0.total_cmp(&b.1 .0));
    let mut lines = 0;
    let mut rest = written.as_slice();
    while let Some((_, (_, mut end))) = rest.first().copied() {
        let mut count = 0;
        while let Some((_, (_, bottom))) = rest.get(count).filter(|(_, (top, _))| *top <= end) {
            end = end.max(*bottom);
            count += 1;
        }
        let (row, following) = rest.split_at(count);
        let lowest = row.iter().fold(f32::NEG_INFINITY, |acc, (i, _)| acc.max(ends[*i]));
        row.iter().for_each(|(i, _)| ends[*i] = lowest);
        rest = following;
        lines += 1;
    }
    (lines, ends)
}

/// A graph and its sliders go to another page together, and what ends between them goes along: all of it
/// gets one end in `ends`. Returns how many lines of handwriting that takes in, and the lower end of what
/// cannot go at all, because the graph or a slider of it is not among the blocks `below`; NaN for nothing.
fn stay_together(view: &PageView, below: &[&Block], ends: &mut [f32]) -> (usize, f32) {
    let knobs = view.knobs();
    if knobs.is_empty() {
        return (0, f32::NAN);
    }
    let block_of: HashMap<usize, usize> = below.iter().enumerate().flat_map(|(at, block)| block.parts.iter().map(move |i| (*i, at))).collect();
    // Of each slider with its graph the blocks below, and whether that is all of it.
    let whole: Vec<(Vec<usize>, bool)> = knobs
        .iter()
        .map(|knob| {
            let parts: Vec<usize> = knob.places().chain(knob.plot_places()).collect();
            let found: Vec<usize> = parts.iter().filter_map(|i| block_of.get(i).copied()).collect();
            let is_all = found.len() == parts.len();
            (found, is_all)
        })
        .collect();
    let mut ranges: Vec<(f32, f32)> = whole
        .iter()
        .filter(|(found, _)| !found.is_empty())
        .map(|(found, _)| found.iter().fold((f32::INFINITY, f32::NEG_INFINITY), |(from, to), at| (from.min(ends[*at]), to.max(ends[*at]))))
        .filter(|(from, to)| from < to)
        .collect();
    ranges.sort_by(|a, b| a.0.total_cmp(&b.0));
    ranges.dedup_by(|next, range| {
        let is_same = next.0 <= range.1;
        if is_same {
            range.1 = range.1.max(next.1);
        }
        is_same
    });
    let mut lines: Vec<f32> = Vec::new();
    for (end, block) in ends.iter_mut().zip(below) {
        if let Some((_, to)) = ranges.iter().find(|(from, to)| (*from..=*to).contains(end)) {
            if block.is_line && !lines.contains(end) {
                lines.push(*end);
            }
            *end = *to;
        }
    }
    let kept = whole.iter().filter(|(_, is_all)| !is_all).flat_map(|(found, _)| found).map(|at| ends[*at]);
    (lines.len(), kept.fold(f32::NAN, f32::max))
}

impl Page {
    /// Moves the elements `moved` down by `dy` (up when negative) and removes the elements
    /// `removed`, as one undo step (`NativeEngine.spreadApply`). Everything keeps its id, its
    /// place in the z-order and its creation time. Unknown ids are skipped, and an id in both
    /// lists is removed. Returns the dirty area, `None` when nothing changed. A text box that is
    /// removed while somebody types in it takes that text along: undo brings it back with it.
    ///
    /// `dy` is rounded to the grid that ink is stored on, so moving back by the same distance
    /// restores handwriting exactly, up to 65,536 pt from the origin. Shapes are drawn anew from
    /// their corners, which are not on the grid, and may differ by a step of it, far less than
    /// can be seen; only undo restores them exactly.
    ///
    /// Fails, changing nothing, when `dy` is not finite or would move ink further than a page
    /// file can store.
    pub fn spread(&self, moved: &[u64], dy: f32, removed: &[u64]) -> Result<Option<Rect>> {
        if !dy.is_finite() {
            return Err(EngineError::arg("non-finite distance"));
        }
        let dy = (dy * quantum::POS).round() / quantum::POS;
        let sorted = |ids: &[u64]| {
            let mut ids = ids.to_vec();
            ids.sort_unstable();
            ids
        };
        let (moved, removed) = (if dy == 0.0 { Vec::new() } else { sorted(moved) }, sorted(removed));
        let down = Affine::translation(0.0, dy);
        self.mutate(|state| {
            if state.read_only {
                return Ok(None);
            }
            let mut dirty: Option<Rect> = None;
            let mut touch = |area: Rect| dirty = Some(dirty.unwrap_or(Rect::EMPTY).union(&area));
            let mut elements = ElementList::new();
            for element in &state.elements {
                let id = element.id();
                if removed.binary_search(&id).is_ok() {
                    touch(element.bounds());
                } else if moved.binary_search(&id).is_ok() {
                    if !stays_in_range(element, &down) {
                        return Err(EngineError::arg("the distance moves an element out of range"));
                    }
                    let new = transformed(element, &down, id, None);
                    touch(element.bounds());
                    touch(new.bounds());
                    elements.push_back(Arc::new(new));
                } else {
                    elements.push_back(element.clone());
                }
            }
            if dirty.is_some() {
                state.close_text(|id| removed.binary_search(&id).is_ok());
                state.commit(elements);
                state.prune_selection();
            }
            Ok(dirty.map(|area| area.inflate(DIRTY_MARGIN)))
        })
    }
}
