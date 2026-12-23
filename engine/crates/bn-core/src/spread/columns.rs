//! Columns: what stands beside the press, apart from it, and therefore stays where it is.
//!
//! A gutter is a strip without ink that is wider than the space between two words and goes past
//! several lines. It separates two columns when both sides are written on next to it: wide enough
//! to be a column (numbers in front of the items of a list are not), without large holes (a few
//! words in the margin are not either) and at the height of the press. Then only the side that
//! was pressed moves, down to the first thing that spans both.

use super::parts::{Part, Role};
use crate::geom::Rect;
use crate::model::kind;

/// Width and least height of a gutter in writing heights: spaces between words line up over two
/// or three lines, a wide gap or a long one does not come about by chance.
const GUTTERS: [(f32, f32); 3] = [(1.6, 15.0), (3.0, 8.0), (5.0, SIDE_BY_SIDE)];
/// Narrowest column in pt (2.5 cm) and in writing heights.
const COLUMN_WIDTH: (f32, f32) = (72.0, 6.0);
/// Shortest stretch in writing heights in which two columns stand side by side, about four lines.
const SIDE_BY_SIDE: f32 = 5.0;
/// A hole of this many writing heights ends a column.
const HOLE: f32 = 5.0;
/// The space between two lines of a paragraph is at most this many writing heights.
const LINE_SPACE: f32 = 2.5;
/// Share of a column that is written on.
const FILLED: f32 = 0.6;
/// The page is searched for gutters in at most this many steps from left to right.
const MAX_CELLS: usize = 2048;

/// The column that was pressed.
pub(super) struct Column {
    /// Its left and right end, NaN where nothing stands beside it.
    pub sides: [f32; 2],
    /// For each part, true when it belongs to a column beside the press.
    pub beside: Vec<bool>,
}

/// A run of content on one side of a gutter, without holes.
#[derive(Clone, Copy)]
struct Run {
    area: Rect,
    /// How much of its height is written on.
    filled: f32,
    /// True when something is written or drawn in it, not only images and text boxes.
    has_ink: bool,
}

impl Run {
    fn is_column(&self, unit: f32) -> bool {
        self.area.width() >= COLUMN_WIDTH.0.max(COLUMN_WIDTH.1 * unit) && self.filled >= FILLED * self.area.height()
    }
}

/// True for lines that run down the page between columns or along the margin.
fn is_upright(part: &Part) -> bool {
    part.role == Role::Pole && part.area.width() <= 0.1 * part.area.height()
}

/// Finds the columns beside the point `(x, y)`; a NaN `x` asks for the whole width of the page.
pub(super) fn find(parts: &[Part], unit: f32, x: f32, y: f32) -> Column {
    let mut column = Column { sides: [f32::NAN; 2], beside: vec![false; parts.len()] };
    if !(x.is_finite() && y.is_finite()) {
        return column;
    }
    // What can stand in the way of a gutter, from top to bottom.
    let mut order: Vec<usize> = (0..parts.len())
        .filter(|i| !matches!(parts[*i].role, Role::None | Role::Marker) && !is_upright(&parts[*i]) && !parts[*i].is_paper())
        .collect();
    order.sort_by(|a, b| parts[*a].area.t.total_cmp(&parts[*b].area.t));
    let gutters = gutters(parts, &order, unit, y);
    for (side, right) in [false, true].into_iter().enumerate() {
        // The nearest gutter on this side of the press.
        let mut candidates: Vec<&Rect> = gutters.iter().filter(|g| (g.center().x >= x) == right).collect();
        candidates.sort_by(|a, b| (a.center().x - x).abs().total_cmp(&(b.center().x - x).abs()));
        for gutter in candidates {
            let pressed = run_at(parts, &order, gutter, !right, unit, y, 3.0 * unit);
            let other = run_at(parts, &order, gutter, right, unit, y, 0.0);
            let (Some(pressed), Some(other)) = (pressed, other) else { continue };
            let shared = pressed.area.b.min(other.area.b) - pressed.area.t.max(other.area.t);
            if shared < SIDE_BY_SIDE * unit || !pressed.is_column(unit) || !other.is_column(unit) {
                continue;
            }
            // An image alone beside the text is no column: it goes where most of it lies.
            if other.has_ink {
                for (i, part) in parts.iter().enumerate().filter(|(_, p)| p.role != Role::None && !is_upright(p) && !p.is_paper()) {
                    let center = part.area.center().y;
                    column.beside[i] |= is_beside(part, gutter, right) && center >= other.area.t && center <= other.area.b;
                }
                column.sides[side] =
                    if right { (pressed.area.r + other.area.l) * 0.5 } else { (pressed.area.l + other.area.r) * 0.5 };
            }
            break;
        }
    }
    column
}

/// True when the part stands on the given side of the gutter, within its height.
fn is_beside(part: &Part, gutter: &Rect, right: bool) -> bool {
    let center = part.area.center().y;
    center >= gutter.t && center <= gutter.b && if right { part.area.l >= gutter.l } else { part.area.r <= gutter.r }
}

/// The strips without ink that pass the height `y`, each as high as it is free.
fn gutters(parts: &[Part], order: &[usize], unit: f32, y: f32) -> Vec<Rect> {
    let page = order.iter().fold(Rect::EMPTY, |acc, i| acc.union(&parts[*i].area));
    if page.is_empty() {
        return Vec::new();
    }
    let cell = (0.25 * unit).max(page.width() / (MAX_CELLS - 1) as f32);
    let cell_of = |x: f32| (((x - page.l) / cell) as usize).min(MAX_CELLS - 1);
    // How far up and down from `y` the page is free in each cell.
    let mut free = vec![(f32::NEG_INFINITY, f32::INFINITY); cell_of(page.r) + 1];
    for i in order {
        let area = parts[*i].ink();
        for (top, bottom) in &mut free[cell_of(area.l.max(page.l))..=cell_of(area.r.min(page.r))] {
            if area.t < y {
                *top = top.max(area.b.min(y));
            }
            if area.b > y {
                *bottom = bottom.min(area.t.max(y));
            }
        }
    }
    let edge = COLUMN_WIDTH.0;
    let mut found: Vec<Rect> = Vec::new();
    for (width, height) in GUTTERS {
        let width = ((width * unit / cell).ceil() as usize).max(1);
        let first = found.len();
        for (start, window) in free.windows(width).enumerate() {
            let (top, bottom) = window.iter().fold((f32::NEG_INFINITY, f32::INFINITY), |(t, b), f| (t.max(f.0), b.min(f.1)));
            let strip = Rect { l: page.l + start as f32 * cell, t: top, r: page.l + (start + width) as f32 * cell, b: bottom };
            if bottom - top < height * unit || strip.l < page.l + edge || strip.r > page.r - edge {
                continue;
            }
            match found[first..].last_mut() {
                // The same strip, one cell further.
                Some(last) if last.t == top && last.b == bottom && strip.l <= last.r => last.r = strip.r,
                _ => found.push(strip),
            }
        }
    }
    // Of the strips in the same gap the largest is the gutter: a narrow one can go on through
    // a space between two words above or below the columns.
    let size = |strip: &Rect| strip.width() * (strip.b.min(page.b) - strip.t.max(page.t));
    found.sort_by(|a, b| size(b).total_cmp(&size(a)));
    let mut gutters: Vec<Rect> = Vec::new();
    for strip in found {
        if gutters.iter().all(|g| strip.l >= g.r || strip.r <= g.l) {
            gutters.push(strip);
        }
    }
    gutters
}

/// The content on one side of `gutter` around the height `y`, or at most `slack` away from it.
fn run_at(parts: &[Part], order: &[usize], gutter: &Rect, right: bool, unit: f32, y: f32, slack: f32) -> Option<Run> {
    let mut run: Option<Run> = None;
    let passes = |run: &Run| run.area.t <= y + slack && run.area.b >= y - slack;
    for part in order.iter().map(|i| &parts[*i]).filter(|p| is_beside(p, gutter, right)) {
        let has_ink = part.element.kind_bit() & kind::STROKES != 0;
        match &mut run {
            Some(current) if part.area.t <= current.area.b + HOLE * unit => {
                // Lines of a paragraph fill the space between them.
                let below = part.area.b - current.area.b.max(part.area.t);
                let space = (part.area.t - current.area.b).max(0.0);
                current.filled += below.max(0.0) + if space <= LINE_SPACE * unit { space } else { 0.0 };
                current.area.extend(&part.area);
                current.has_ink |= has_ink;
            }
            Some(current) if passes(current) => break,
            _ => run = Some(Run { area: part.area, filled: part.area.height(), has_ink }),
        }
    }
    run.filter(passes)
}
