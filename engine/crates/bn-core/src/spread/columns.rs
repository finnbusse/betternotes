//! Columns: what stands beside the press, apart from it, and therefore stays where it is.
//!
//! A gutter is a strip without ink that is wider than the space between two words and goes past
//! several lines. It separates two columns when both sides are written on next to it: wide enough
//! to be a column (numbers in front of the items of a list are not), without large holes (a few
//! words in the margin are not either) and at the height of the press. Then only the side that
//! was pressed moves, down to the first thing that spans both.
//!
//! The two sides of a list, words and what they mean, look the same but belong together. The
//! order they were written in tells them apart: a list grows row by row on both sides at once,
//! of two columns one was written first. The rows of a list move as a whole.

use super::parts::{plots, Part, Role};
use crate::geom::Rect;
use crate::model::kind;

/// Width and least height of a gutter in writing heights: spaces between words line up over two
/// or three lines, a wide gap or a long one does not come about by chance.
const GUTTERS: [(f32, f32); 3] = [(2.0, 12.0), (3.0, 8.0), (5.0, SIDE_BY_SIDE)];
/// Gutters of one page are about equally long: at least this share of the longest one.
const SAME_LENGTH: f32 = 0.75;
/// Narrowest column in pt (2.5 cm) and in writing heights.
const COLUMN_WIDTH: (f32, f32) = (72.0, 6.0);
/// Shortest stretch in writing heights in which two columns stand side by side, about four lines.
const SIDE_BY_SIDE: f32 = 5.0;
/// How far from a column in writing heights a press still belongs to it.
const NEAR: f32 = 3.0;
/// A hole of this many writing heights ends a column.
const HOLE: f32 = 5.0;
/// The space between two lines of a paragraph is at most this many writing heights.
const LINE_SPACE: f32 = 2.5;
/// Share of a column that is written on.
const FILLED: f32 = 0.6;
/// Share of the content of one side that was there before what lies further down on the other
/// side, from which on the two sides are a list. Two columns have none or all of it.
const ROW_BY_ROW: f32 = 0.5;
/// The writing order is looked at in at most this many steps from top to bottom.
const MAX_SLICES: usize = 128;
/// The page is searched for gutters in at most this many steps from left to right.
const MAX_CELLS: usize = 1024;
/// At most this many strips are looked at more closely, the longest first.
const MAX_STRIPS: usize = 32;

/// The column that was pressed.
pub(super) struct Column {
    /// Its left and right end, NaN where nothing stands beside it.
    pub sides: [f32; 2],
    /// For each part, true when it belongs to a column beside the press.
    pub beside: Vec<bool>,
}

/// Finds the columns beside the point `(x, y)`; a NaN `x` asks for the whole width of the page.
pub(super) fn find(parts: &[Part], unit: f32, x: f32, y: f32) -> Column {
    let mut column = Column { sides: [f32::NAN; 2], beside: vec![false; parts.len()] };
    if !(x.is_finite() && y.is_finite()) {
        return column;
    }
    let areas = areas(parts);
    let field = Field::new(parts, &areas, unit, x, y);
    let gutters = field.gutters();
    for (side, right) in [false, true].into_iter().enumerate() {
        let from_press = |g: &Gutter| (g.strip.center().x - x).abs();
        let on_side = gutters.iter().filter(|g| (g.strip.center().x >= x) == right);
        let closest = on_side.min_by(|a, b| from_press(a).total_cmp(&from_press(b)));
        // An image alone beside the text is no column: it goes where most of it lies.
        let Some(Gutter { strip, pressed, other }) = closest.filter(|g| g.other.has_ink) else { continue };
        for i in (0..parts.len()).filter(|i| stands_in_column(&parts[*i])) {
            let center = areas[i].center().y;
            column.beside[i] |= is_beside(&areas[i], strip, right) && center >= other.area.t && center <= other.area.b;
        }
        let edges = if right { (pressed.area.r, other.area.l) } else { (pressed.area.l, other.area.r) };
        column.sides[side] = (edges.0 + edges.1) * 0.5;
    }
    column
}

/// The area each part takes up in its column: its own, that of the whole plot for each stroke of
/// a plot.
fn areas(parts: &[Part]) -> Vec<Rect> {
    let mut areas: Vec<Rect> = parts.iter().map(|part| part.area).collect();
    for plot in plots(parts) {
        let whole = areas[plot.clone()].iter().fold(Rect::EMPTY, |acc, area| acc.union(area));
        areas[plot].fill(whole);
    }
    areas
}

/// False for what goes across columns or between them: highlighters over a gutter, the paper,
/// lines down the page.
fn stands_in_column(part: &Part) -> bool {
    let is_upright = part.role == Role::Pole && !part.is_arrow() && part.area.width() <= 0.1 * part.area.height();
    part.role != Role::None && !is_upright && !part.is_paper()
}

/// True when `area` stands on the given side of the gutter, within its height.
fn is_beside(area: &Rect, gutter: &Rect, right: bool) -> bool {
    let center = area.center().y;
    center >= gutter.t && center <= gutter.b && if right { area.l >= gutter.l } else { area.r <= gutter.r }
}

/// A strip without ink between two columns.
struct Gutter {
    strip: Rect,
    /// The column on the side of the press and the one on the other side.
    pressed: Run,
    other: Run,
}

/// A run of content on one side of a gutter, without holes.
struct Run {
    area: Rect,
    /// How much of its height is written on.
    filled: f32,
    /// True when something is written or drawn in it, not only images and text boxes.
    has_ink: bool,
}

/// Something that can stand in the way of a gutter.
struct Ink {
    area: Rect,
    /// Creation time and id of a stroke, which sort by writing order; `None` for images and text
    /// boxes.
    written: Option<(i64, u64)>,
}

impl Ink {
    fn new(part: &Part, area: &Rect) -> Ink {
        let is_stroke = part.element.kind_bit() & kind::STROKES != 0;
        Ink { area: area.inflate(part.reach), written: is_stroke.then(|| (part.element.created_ms(), part.element.id())) }
    }
}

/// The ink that can stand in the way of a gutter, seen from the press.
struct Field {
    /// The ink from top to bottom.
    ink: Vec<Ink>,
    /// Bounds of all of it.
    page: Rect,
    unit: f32,
    x: f32,
    y: f32,
}

impl Field {
    fn new(parts: &[Part], areas: &[Rect], unit: f32, x: f32, y: f32) -> Field {
        let stands = parts.iter().zip(areas).filter(|(part, _)| stands_in_column(part) && part.role != Role::Marker);
        let mut ink: Vec<Ink> = stands.map(|(part, area)| Ink::new(part, area)).collect();
        ink.sort_by(|a, b| a.area.t.total_cmp(&b.area.t));
        let page = ink.iter().fold(Rect::EMPTY, |acc, ink| acc.union(&ink.area));
        Field { ink, page, unit, x, y }
    }

    /// The gutters at the height of the press.
    fn gutters(&self) -> Vec<Gutter> {
        let apart = COLUMN_WIDTH.0.max(COLUMN_WIDTH.1 * self.unit);
        let mut gutters: Vec<Gutter> = Vec::new();
        for strip in self.free_strips().into_iter().take(MAX_STRIPS) {
            // Strips closer together than a column are in the same gap; the longest of them is
            // what the lines on both sides keep clear of. Short ones are holes in a column.
            let is_apart = |g: &Gutter| strip.l >= g.strip.r + apart || strip.r <= g.strip.l - apart;
            let is_long = |g: &Gutter| strip.height() >= SAME_LENGTH * g.strip.height();
            if gutters.iter().all(|g| is_apart(g) && is_long(g)) {
                gutters.extend(self.gutter(self.without_rows(strip)));
            }
        }
        gutters
    }

    /// The strips without ink that pass the press, each as high as it is free, the longest first.
    fn free_strips(&self) -> Vec<Rect> {
        let (page, unit) = (self.page, self.unit);
        if page.is_empty() {
            return Vec::new();
        }
        let cell = (0.125 * unit).max(page.width() / (MAX_CELLS - 1) as f32);
        let cell_of = |x: f32| (((x - page.l) / cell) as usize).min(MAX_CELLS - 1);
        // How far up and down from the press the page is free in each cell.
        let mut free = vec![(page.t, page.b); cell_of(page.r) + 1];
        for Ink { area, .. } in &self.ink {
            for (top, bottom) in &mut free[cell_of(area.l)..=cell_of(area.r)] {
                if area.t < self.y {
                    *top = top.max(area.b.min(self.y));
                }
                if area.b > self.y {
                    *bottom = bottom.min(area.t.max(self.y));
                }
            }
        }
        let mut found: Vec<Rect> = Vec::new();
        for (width, height) in GUTTERS {
            let width = ((width * unit / cell).ceil() as usize).max(1);
            let first = found.len();
            for (start, window) in free.windows(width).enumerate() {
                let (t, b) = window.iter().fold((page.t, page.b), |(t, b), f| (t.max(f.0), b.min(f.1)));
                let strip = Rect { l: page.l + start as f32 * cell, t, r: page.l + (start + width) as f32 * cell, b };
                if b - t < height * unit || strip.l < page.l + COLUMN_WIDTH.0 || strip.r > page.r - COLUMN_WIDTH.0 {
                    continue;
                }
                match found[first..].last_mut() {
                    // The same strip, one cell further.
                    Some(last) if last.t == t && last.b == b && strip.l <= last.r => last.r = strip.r,
                    _ => found.push(strip),
                }
            }
        }
        found.sort_by(|a, b| b.height().total_cmp(&a.height()).then(b.width().total_cmp(&a.width())));
        found
    }

    /// Shortens a strip that ends at a letter to the whole row this letter is in, with its tall
    /// letters and dots: a line below both columns belongs to neither.
    fn without_rows(&self, strip: Rect) -> Rect {
        let mut shorter = strip;
        for end in self.ink.iter().map(|ink| &ink.area).filter(|a| a.l <= strip.r && a.r >= strip.l) {
            let is_above = end.b <= self.y;
            let is_further = if is_above { end.b < strip.t } else { end.t > strip.b };
            if is_further {
                continue;
            }
            let in_row = |a: &Rect| a.b.min(end.b) - a.t.max(end.t) >= 0.5 * a.height().min(end.height());
            for area in self.ink.iter().map(|ink| &ink.area).filter(|a| in_row(a)) {
                if is_above {
                    shorter.t = shorter.t.max(area.b.min(self.y));
                } else {
                    shorter.b = shorter.b.min(area.t.max(self.y));
                }
            }
        }
        shorter
    }

    /// The strip as a gutter, when there are columns on both sides of it at the press.
    fn gutter(&self, strip: Rect) -> Option<Gutter> {
        let is_left = strip.center().x < self.x;
        let pressed = self.column_at(&strip, is_left, NEAR * self.unit)?;
        let other = self.column_at(&strip, !is_left, 0.0)?;
        let shared = (pressed.area.t.max(other.area.t), pressed.area.b.min(other.area.b));
        let is_gutter = shared.1 - shared.0 >= SIDE_BY_SIDE * self.unit && !self.is_list(&strip, shared);
        is_gutter.then_some(Gutter { strip, pressed, other })
    }

    /// True when the two sides of the gutter were written row by row between the heights `from`
    /// and `to`: on either side most of it was there before what lies further down on the other.
    fn is_list(&self, gutter: &Rect, (from, to): (f32, f32)) -> bool {
        // What was written first in each slice, left and right. Later corrections do not count.
        let slices = ((to - from) / self.unit).ceil().clamp(1.0, MAX_SLICES as f32) as usize;
        let mut first = [vec![None; slices], vec![None; slices]];
        for Ink { area, written } in &self.ink {
            let y = area.center().y;
            let (Some(written), true) = (written, y >= from && y <= to) else { continue };
            let Some(side) = [false, true].into_iter().position(|right| is_beside(area, gutter, right)) else { continue };
            let slice = &mut first[side][(((y - from) / (to - from) * slices as f32) as usize).min(slices - 1)];
            *slice = Some(slice.map_or(*written, |earlier: (i64, u64)| earlier.min(*written)));
        }
        let [left, right] = &first;
        was_there_before(left, right).min(was_there_before(right, left)) >= ROW_BY_ROW
    }

    /// The column on one side of the gutter that is at most `slack` above or below the press.
    fn column_at(&self, gutter: &Rect, right: bool, slack: f32) -> Option<Run> {
        let mut run: Option<Run> = None;
        let passes = |run: &Run| run.area.t <= self.y + slack && run.area.b >= self.y - slack;
        let below = self.ink.partition_point(|ink| ink.area.t <= gutter.b);
        for Ink { area, written } in self.ink[..below].iter().filter(|ink| is_beside(&ink.area, gutter, right)) {
            let is_stroke = written.is_some();
            match &mut run {
                Some(current) if area.t <= current.area.b + HOLE * self.unit => {
                    // Lines of a paragraph fill the space between them.
                    let space = (area.t - current.area.b).max(0.0);
                    current.filled += (area.b - current.area.b.max(area.t)).max(0.0);
                    current.filled += if space <= LINE_SPACE * self.unit { space } else { 0.0 };
                    current.area.extend(area);
                    current.has_ink |= is_stroke;
                }
                Some(current) if passes(current) => break,
                _ => run = Some(Run { area: *area, filled: area.height(), has_ink: is_stroke }),
            }
        }
        let width = COLUMN_WIDTH.0.max(COLUMN_WIDTH.1 * self.unit);
        run.filter(|run| passes(run) && run.area.width() >= width && run.filled >= FILLED * run.area.height())
    }
}

/// Of all pairs of a slice of `side` and one of `other` further down, the share that was written
/// in this order. Neighbouring slices can belong to the same row and are not compared.
fn was_there_before(side: &[Option<(i64, u64)>], other: &[Option<(i64, u64)>]) -> f32 {
    let (mut before, mut pairs) = (0, 0);
    for (i, above) in side.iter().enumerate() {
        let Some(above) = above else { continue };
        for below in other.iter().skip(i + 2).flatten() {
            pairs += 1;
            before += usize::from(above < below);
        }
    }
    before as f32 / pairs.max(1) as f32
}
