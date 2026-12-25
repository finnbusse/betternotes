//! Blocks: what must never be separated when a page is pulled apart.
//!
//! The lines of handwriting come from [`ink_lines`](crate::handwriting::ink_lines), which gets
//! only the strokes that are written. Everything else then finds the line or the drawing it
//! belongs to:
//!
//! - **drawings**: tall strokes and straight lines that touch each other, with everything inside
//!   them; a closed shape holds the text it goes around, a bracket the lines next to it. Small ones
//!   are straight strokes that touch and are larger than a letter together
//! - **plots**: the strokes that one `plotCommit` added are one drawing
//! - **marks** (dots, accents, commas): the line they are in, else the one that was being written
//! - **straight strokes**: a fraction bar holds what stands above and below it, an underline
//!   belongs to the line above it, a minus to its own line
//! - **exponents, indices, limits, labels**: small groups go with the letter or the drawing they
//!   are at, or with the word they stand right below, as in "lim"
//! - **order of writing**: what the pen did without going back to the left, such as an exponent
//!   high above its letter, and what was written between two letters of a line
//! - **highlighters**: the line they mark
//! - ink on an image or a text box goes with it
//!
//! All distances are in writing heights ([`parts`](super::parts::parts)), so the size of the
//! writing does not matter.

use std::collections::HashMap;

use super::drawings::Drawing;
use super::index::{Groups, Shelf};
use super::lines::Line;
use super::parts::{Part, Role};
use crate::geom::Rect;
use crate::page::PageView;

/// Half the height of a line that a gap must keep clear of, as a share of its height: small
/// enough that lines written close together still have a gap between them.
const LINE_CORE: f32 = 0.25;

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

/// The page while its parts are being gathered. The steps are in [`super::drawings`],
/// [`super::lines`], [`super::signs`] and [`super::order`]; they refer to parts by index.
pub(super) struct Layout<'a> {
    pub parts: &'a [Part<'a>],
    /// Height of the writing.
    pub unit: f32,
    /// What belongs together so far.
    pub groups: Groups,
    pub lines: Vec<Line>,
    /// The line of each letter.
    pub line_of: Vec<Option<usize>>,
    /// The strokes in the order they were written, and the place of each part in it.
    pub written: Vec<usize>,
    pub place: Vec<usize>,
    /// Parts that found where they belong.
    pub settled: Vec<bool>,
    pub drawings: Vec<Drawing>,
}

/// Gathers the parts of the page into blocks. `x` is where the lines are looked at, for lines
/// that climb or fall; NaN for the middle of the page.
pub(super) fn blocks(view: &PageView, parts: &[Part], unit: f32, x: f32) -> Vec<Block> {
    let mut layout = Layout::new(parts, unit);
    layout.attach_arrow_heads();
    layout.find_lines(view);
    layout.find_drawings(view);
    layout.fill_drawings();
    layout.settle_lines();
    let shelf = Shelf::new(layout.lines.iter().enumerate().map(|(i, line)| (i, line.bounds)));
    layout.attach_marks(&shelf);
    layout.attach_links(&shelf);
    layout.attach_rules(&shelf);
    layout.attach_small_words(&shelf);
    layout.attach_by_order();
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
            groups: Groups::new(parts.len()),
            lines: Vec::new(),
            line_of: vec![None; parts.len()],
            written,
            place,
            settled: vec![false; parts.len()],
            drawings: Vec::new(),
        }
    }

    /// The parts with a role, in z-order.
    pub fn with_role(&self, role: Role) -> Vec<usize> {
        (0..self.parts.len()).filter(|i| self.parts[*i].role == role).collect()
    }

    pub fn area(&self, part: usize) -> Rect {
        self.parts[part].area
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
            let parts = || block.parts.iter().map(|i| &self.parts[*i]);
            let size = |area: &Rect| area.width() * area.height();
            let boxes = parts().filter(|p| p.role == Role::Box && !p.is_paper()).map(|p| p.area);
            let largest = boxes.max_by(|a, b| size(a).total_cmp(&size(b)));
            if let Some(area) = largest.filter(|area| 2.0 * size(area) >= size(&block.ink)) {
                // An image goes where most of it lies, with everything on it.
                (block.solid, block.at, block.is_line) = (None, area.center().y, false);
            } else if let Some((top, bottom)) = block.solid {
                block.at = (top + bottom) * 0.5;
            } else if parts().any(|p| p.is_paper() || p.role == Role::Pole) {
                (block.at, block.is_loose) = (block.ink.t, true);
            } else {
                block.at = block.ink.center().y;
            }
        }
        blocks
    }
}
