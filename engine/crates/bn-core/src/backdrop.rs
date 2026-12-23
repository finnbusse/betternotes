//! What lies under the ink: images, notes and printed pages, reduced to light and dark.
//!
//! Neutral ink is shown readable on its paper ([`crate::render::Paper::ink`]). A page is not
//! always one paper, though: a white worksheet lies on a dark page, a dark photo on a white one.
//! This module turns a small picture of everything under the ink into the *flipped area*: the
//! places where the ground is of the other kind than the paper of the page. It is a pure
//! function of that picture, so wet ink, tiles, thumbnails and exports agree on every place.
//!
//! **Four levels.** Black ink vanishes below a luminance of about 0.43, white ink above about
//! 0.54; in between both can be read and stay as they are. Grey ink vanishes on both sides of
//! these: it keeps its colour only on the darkest (below 0.2) or the lightest (above 0.8)
//! ground. So there are four areas, one per level, which lie inside each other, and
//! [`crate::render::Paper::tone`] picks the ones that matter for a colour.
//!
//! **From the picture to the area** ([`field`]). The app draws paper, PDF page, images and box
//! fills into a bitmap of about 2 pt per cell and says for every pixel which of them is on top
//! (its *layer*). Within each layer a majority vote over a disc of 4 mm removes print, thin
//! lines and noise but leaves straight edges where they are; square corners, which such a vote
//! rounds off, are put back, and the border is moved to where the picture has it inside a cell.
//! What is left of an island smaller than 1 cm² goes with its surroundings. Because the vote
//! never looks across the border of a layer, that border is not part of the result: the app
//! intersects the area with the exact outline of the image or note, which keeps image edges
//! sharp at every zoom.
//!
//! **The finished backdrop** ([`encode_part`], [`encode`], [`Backdrop`]) is a flat byte block. It
//! consists of parts that do not touch, one for each group of images and notes: the outlines of
//! the areas in the coordinates of the part, plus a coarse grid that answers "is this rectangle
//! all paper, all flipped, or crossed by a border?" at a glance ([`Backdrop::place`]).
//! Nearly every stroke lies on one side and is drawn as if there were no backdrop. A part that
//! moves with its images stays the same block at another place, and a tile reads only the parts
//! that reach into it. The app owns the bytes, so they have no lifetime to manage and any number
//! of threads can read them.

use std::collections::HashMap;

use crate::error::{EngineError, Result};
use crate::geom::{vec2, Rect, Vec2};
use crate::render::luminance;

/// Number of decision levels.
pub const LEVELS: usize = 4;
/// Luminance that separates darker from lighter ground, per level. The second is where
/// `PaperColors.isDark` draws the line (110 of 255), the third where the default ink of dark
/// paper stops contrasting; the outer two are where greys start to.
pub const THRESHOLDS: [f32; LEVELS] = [0.2, 110.0 / 255.0, 0.54, 0.8];

/// Radius of the vote in pt (4 mm).
const VOTE_RADIUS: f32 = 11.34;
/// Smallest area in pt² that counts as a ground of its own (1 cm²).
const MIN_ISLAND: f32 = 803.5;
/// Luminance range over which a cell goes from one side of a threshold to the other. Cells
/// that an edge runs through land in between and place the edge inside the cell.
const RAMP: f32 = 0.4;
/// Luminance difference between neighbouring cells that makes an edge to follow.
const EDGE_CONTRAST: f32 = 0.2;
/// Layer of a pixel nothing is known about (beyond the page).
pub const NO_LAYER: u32 = u32::MAX;
/// Largest number of cells in a composite.
const MAX_CELLS: usize = 1 << 22;
/// Largest number of layers in a composite.
const MAX_LAYERS: usize = 4096;
/// Deviation allowed when outlines are simplified, in cells.
const SIMPLIFY: f32 = 0.05;

/// True when ground of `luminance` is on the dark side of `level`.
#[inline]
pub fn is_below(luminance: f32, level: usize) -> bool {
    luminance < THRESHOLDS[level]
}

/// The band between two levels ground of `luminance` lies in, 0 (darkest) to [`LEVELS`].
#[inline]
pub fn band(luminance: f32) -> usize {
    THRESHOLDS.iter().filter(|&&threshold| luminance >= threshold).count()
}

/// A picture of what lies under the ink of a page area.
pub struct Composite<'a> {
    /// Opaque colours (`0xAARRGGBB`), row by row, `oversample` pixels per cell and direction.
    pub colors: &'a [u32],
    /// For every pixel the layer on top: 0 is the paper or PDF page, `i` the i-th box above it,
    /// [`NO_LAYER`] beyond the page.
    pub layers: &'a [u32],
    /// Number of layers, the paper included.
    pub layer_count: usize,
    /// Width in cells.
    pub width: usize,
    /// Height in cells.
    pub height: usize,
    /// Pixels per cell in each direction.
    pub oversample: usize,
    /// Page position of the top-left corner.
    pub origin: Vec2,
    /// Edge length of a cell in pt.
    pub cell: f32,
    /// The paper of the page (white for a PDF page), `0xRRGGBB`.
    pub paper: u32,
}

/// The part of one layer whose ground is of the other kind than the paper.
#[derive(Clone, Debug, PartialEq)]
pub enum Area {
    /// The layer is not on top anywhere, or too thin to be a ground of its own.
    Unseen,
    /// Nothing of it.
    None,
    /// All of it.
    All,
    /// What these closed polygons enclose (even-odd, page coordinates). They reach a little
    /// beyond the layer; the caller cuts them with its outline.
    Outlined(Vec<Vec<Vec2>>),
}

/// The composite reduced to cells.
struct Grid {
    w: usize,
    h: usize,
    /// The layer of each cell; [`NO_LAYER`] where layers meet, so that no cell mixes two grounds.
    layers: Vec<u32>,
    /// Mean luminance of each cell.
    light: Vec<f32>,
    /// Page position of the top-left corner.
    origin: Vec2,
    /// Edge length of a cell in pt.
    cell: f32,
}

/// The flipped area of every layer of `composite`, per level.
pub fn field(composite: &Composite) -> Result<[Vec<Area>; LEVELS]> {
    let Composite { width: w, height: h, oversample: n, .. } = *composite;
    let cells = w.checked_mul(h).filter(|&cells| cells > 0 && cells <= MAX_CELLS).ok_or_else(|| EngineError::arg("backdrop size out of range"))?;
    let pixels = if (1..=8).contains(&n) { cells * n * n } else { usize::MAX };
    if composite.colors.len() < pixels || composite.layers.len() < pixels {
        return Err(EngineError::arg("backdrop picture is too small"));
    }
    let count = composite.layer_count;
    if count == 0 || count > MAX_LAYERS || composite.layers[..pixels].iter().any(|&l| l != NO_LAYER && l as usize >= count) {
        return Err(EngineError::arg("backdrop layer out of range"));
    }
    if !(composite.cell.is_finite() && composite.cell > 0.0 && composite.origin.is_finite()) {
        return Err(EngineError::arg("non-finite backdrop geometry"));
    }
    let grid = reduce(composite);
    let paper = luminance(composite.paper);
    let boxes = layer_boxes(&grid, count);
    let mut values: [Vec<f32>; LEVELS] = std::array::from_fn(|level| level_values(&grid, level, is_below(paper, level), &boxes));
    // What is flipped at a level is so at every level between it and the paper. The picture says
    // it that way; the filters could leave a cell where it does not hold.
    let home = band(paper);
    for level in (home + 1..LEVELS).chain((0..home.saturating_sub(1)).rev()) {
        let nearer = if level > home { level - 1 } else { level + 1 };
        let [value, limit] = values.get_disjoint_mut([level, nearer]).expect("two levels");
        for (v, limit) in value.iter_mut().zip(limit.iter()) {
            *v = v.min(*limit);
        }
    }
    Ok(values.map(|value| {
        let area = |(layer, b): (usize, &Option<CellBox>)| b.as_ref().map_or(Area::Unseen, |b| outline(&grid, &value, layer as u32, b));
        boxes.iter().enumerate().map(area).collect()
    }))
}

fn reduce(c: &Composite) -> Grid {
    let n = c.oversample;
    let (row, rows) = (c.width * n, c.height * n);
    let scale = 1.0 / (n * n) as f32;
    let mut light = Vec::with_capacity(c.width * c.height);
    let mut layers = Vec::with_capacity(c.width * c.height);
    for cy in 0..c.height {
        for cx in 0..c.width {
            let (x, y) = (cx * n, cy * n);
            let sum: f32 = (y..y + n).flat_map(|py| &c.colors[py * row + x..][..n]).map(|&argb| luminance(argb)).sum();
            light.push(sum * scale);
            // The pixels around the cell count too: those on an edge are blended.
            let layer = c.layers[y * row + x];
            let (x0, x1) = (x.saturating_sub(1), (x + n + 1).min(row));
            let pure = (y.saturating_sub(1)..(y + n + 1).min(rows)).all(|py| c.layers[py * row + x0..py * row + x1].iter().all(|&l| l == layer));
            layers.push(if pure { layer } else { NO_LAYER });
        }
    }
    Grid { w: c.width, h: c.height, layers, light, origin: c.origin, cell: c.cell }
}

/// Cell range `[x0, x1) x [y0, y1)`.
#[derive(Clone, Copy)]
struct CellBox {
    x0: usize,
    y0: usize,
    x1: usize,
    y1: usize,
}

/// The cells each layer is on top of, as a bounding box; `None` when it is covered completely.
fn layer_boxes(grid: &Grid, count: usize) -> Vec<Option<CellBox>> {
    let mut boxes: Vec<Option<CellBox>> = vec![None; count];
    for (i, &layer) in grid.layers.iter().enumerate().filter(|(_, &layer)| layer != NO_LAYER) {
        let (x, y) = (i % grid.w, i / grid.w);
        let b = boxes[layer as usize].get_or_insert(CellBox { x0: x, y0: y, x1: x + 1, y1: y + 1 });
        *b = CellBox { x0: b.x0.min(x), y0: b.y0.min(y), x1: b.x1.max(x + 1), y1: b.y1.max(y + 1) };
    }
    boxes
}

/// How much each cell belongs to the flipped area of `level`, 0..=1.
fn level_values(c: &Grid, level: usize, dark_paper: bool, boxes: &[Option<CellBox>]) -> Vec<f32> {
    let flipped = |above: f32| if dark_paper { above } else { 1.0 - above };
    let side: Vec<f32> = c.light.iter().map(|&l| flipped(((l - THRESHOLDS[level]) / RAMP + 0.5).clamp(0.0, 1.0))).collect();
    let mut value = side.clone();
    for (layer, b) in boxes.iter().enumerate() {
        if let Some(b) = b {
            vote(c, &side, layer as u32, b, &mut value);
        }
    }
    drop_islands(c, &mut value);
    follow_edges(c, level, flipped, &mut value);
    value
}

/// Replaces the cells of `layer` by the majority of the layer's cells within the vote radius.
fn vote(c: &Grid, side: &[f32], layer: u32, b: &CellBox, value: &mut [f32]) {
    let w = c.w;
    let (bw, bh) = (b.x1 - b.x0, b.y1 - b.y0);
    let at = |x: usize, y: usize| (b.y0 + y) * w + b.x0 + x;
    let own = |x: usize, y: usize| c.layers[at(x, y)] == layer;
    let mut mixed = [false; 2];
    for y in 0..bh {
        for x in 0..bw {
            if own(x, y) {
                mixed[usize::from(side[at(x, y)] >= 0.5)] = true;
            }
        }
    }
    if mixed != [true, true] {
        return; // one ground: nothing to decide
    }
    // Row-wise prefix sums of the votes and the voters. Every cell has one whole vote: were it
    // to vote with its share, print of high contrast would outvote a ground near the threshold.
    let stride = bw + 1;
    let mut votes = vec![0u32; stride * bh];
    let mut voters = vec![0u32; stride * bh];
    for y in 0..bh {
        for x in 0..bw {
            let (i, is_own) = (y * stride + x, own(x, y));
            votes[i + 1] = votes[i] + u32::from(is_own && side[at(x, y)] >= 0.5);
            voters[i + 1] = voters[i] + u32::from(is_own);
        }
    }
    let radius = (VOTE_RADIUS / c.cell).max(1.0);
    let reach = radius as usize;
    let half_widths: Vec<usize> = (0..=reach).map(|dy| (radius * radius - (dy * dy) as f32).max(0.0).sqrt() as usize).collect();
    for y in 0..bh {
        for x in 0..bw {
            if !own(x, y) {
                continue;
            }
            let (mut sum, mut n) = (0u32, 0u32);
            for row in y.saturating_sub(reach)..=(y + reach).min(bh - 1) {
                let half = half_widths[row.abs_diff(y)];
                let (lo, hi) = (row * stride + x.saturating_sub(half), row * stride + (x + half + 1).min(bw));
                sum += votes[hi] - votes[lo];
                n += voters[hi] - voters[lo];
            }
            value[at(x, y)] = sum as f32 / n as f32;
        }
    }
    restore_corners(c, side, layer, b, reach, value);
}

/// A vote rounds the corners of a ground off. Cells that clearly belong to the other side, in
/// one piece with it and near it, take it back; print and noise never qualify, because their
/// neighbours disagree.
fn restore_corners(c: &Grid, side: &[f32], layer: u32, b: &CellBox, reach: usize, value: &mut [f32]) {
    let own = |i: usize| around(c, i).filter(|&n| c.layers[n] == layer);
    let clear = |i: usize| own(i).all(|n| (side[n] >= 0.5) == (side[i] >= 0.5));
    // Cells the vote decided against what is there, although all around them agree.
    let mut open: Vec<usize> = Vec::new();
    let mut lost: HashMap<usize, bool> = HashMap::new();
    for y in b.y0..b.y1 {
        for x in b.x0..b.x1 {
            let i = y * c.w + x;
            if c.layers[i] == layer && (side[i] >= 0.5) != (value[i] >= 0.5) && clear(i) {
                lost.insert(i, false);
                if own(i).any(|n| (value[n] >= 0.5) == (side[i] >= 0.5)) {
                    open.push(i);
                }
            }
        }
    }
    let mut back: Vec<usize> = Vec::new();
    for _ in 0..reach {
        let mut next = Vec::new();
        for i in open.drain(..) {
            if std::mem::replace(lost.get_mut(&i).expect("cell was found lost"), true) {
                continue;
            }
            back.push(i);
            next.extend(own(i).filter(|n| lost.get(n) == Some(&false)));
        }
        open = next;
    }
    // Around them the picture itself is the better witness than the vote.
    for &i in &back {
        for n in own(i) {
            value[n] = side[n];
        }
    }
}

/// Gives grounds smaller than [`MIN_ISLAND`] to their surroundings.
fn drop_islands(c: &Grid, value: &mut [f32]) {
    let min_cells = MIN_ISLAND / (c.cell * c.cell);
    // Flipped spots first, then unflipped ones: a fine pattern of both ends up as paper.
    for flipped in [true, false] {
        let mut seen = vec![false; value.len()];
        let mut island = Vec::new();
        for start in 0..value.len() {
            if seen[start] || (value[start] >= 0.5) != flipped {
                continue;
            }
            seen[start] = true;
            island.clear();
            island.push(start);
            let mut next = 0;
            while next < island.len() {
                let i = island[next];
                next += 1;
                let (x, y) = (i % c.w, i / c.w);
                let sides = [
                    (x > 0).then(|| i - 1),
                    (x + 1 < c.w).then(|| i + 1),
                    (y > 0).then(|| i - c.w),
                    (y + 1 < c.h).then(|| i + c.w),
                ];
                for n in sides.into_iter().flatten() {
                    if !seen[n] && (value[n] >= 0.5) == flipped {
                        seen[n] = true;
                        island.push(n);
                    }
                }
            }
            if (island.len() as f32) < min_cells && island.len() < value.len() {
                for &i in &island {
                    value[i] = if flipped { 0.0 } else { 1.0 };
                }
            }
        }
    }
}

/// The cells around `i` (itself included).
fn around(c: &Grid, i: usize) -> impl Iterator<Item = usize> {
    let (x, y, w) = (i % c.w, i / c.w, c.w);
    let (x0, x1) = (x.saturating_sub(1), (x + 1).min(w - 1));
    (y.saturating_sub(1)..=(y + 1).min(c.h - 1)).flat_map(move |ny| (x0..=x1).map(move |nx| ny * w + nx))
}

/// Moves the border inside the cells it runs through to where the picture has its edge: such a
/// cell belongs to the flipped area by the share of it that has the colour of that side.
fn follow_edges(c: &Grid, level: usize, flipped: impl Fn(f32) -> f32, value: &mut [f32]) {
    let decided: Vec<bool> = value.iter().map(|&v| v >= 0.5).collect();
    for i in 0..value.len() {
        let layer = c.layers[i];
        if layer == NO_LAYER || around(c, i).all(|n| decided[n] == decided[i] || c.layers[n] != layer) {
            continue;
        }
        let (lo, hi) = around(c, i).filter(|&n| c.layers[n] == layer).fold((f32::INFINITY, f32::NEG_INFINITY), |(lo, hi), n| (lo.min(c.light[n]), hi.max(c.light[n])));
        if is_below(lo, level) && !is_below(hi, level) && hi - lo >= EDGE_CONTRAST {
            value[i] = flipped((c.light[i] - lo) / (hi - lo));
        }
    }
}

/// The part of `layer` with a value of at least one half.
fn outline(c: &Grid, value: &[f32], layer: u32, b: &CellBox) -> Area {
    let own = |x: usize, y: usize| c.layers[y * c.w + x] == layer;
    let mut found = [false; 2];
    for y in b.y0..b.y1 {
        for x in (b.x0..b.x1).filter(|&x| own(x, y)) {
            found[usize::from(value[y * c.w + x] >= 0.5)] = true;
        }
    }
    match found {
        [_, false] => return Area::None,
        [false, true] => return Area::All,
        _ => {}
    }
    // A grid of the layer's cells with a margin, continued beyond the layer so that a border
    // inside it runs on straight until it is cut by the outline of the layer.
    const MARGIN: usize = 4;
    let (gw, gh) = (b.x1 - b.x0 + 2 * MARGIN, b.y1 - b.y0 + 2 * MARGIN);
    let mut grid = vec![f32::NAN; gw * gh];
    for y in b.y0..b.y1 {
        for x in (b.x0..b.x1).filter(|&x| own(x, y)) {
            grid[(y - b.y0 + MARGIN) * gw + x - b.x0 + MARGIN] = value[y * c.w + x];
        }
    }
    for _ in 1..MARGIN {
        let known = grid.clone();
        for (i, v) in grid.iter_mut().enumerate().filter(|(_, v)| v.is_nan()) {
            let (x, y) = (i % gw, i / gw);
            let (mut sum, mut n) = (0.0f32, 0u32);
            for ny in y.saturating_sub(1)..=(y + 1).min(gh - 1) {
                for nx in x.saturating_sub(1)..=(x + 1).min(gw - 1) {
                    let k = known[ny * gw + nx];
                    if !k.is_nan() {
                        sum += k;
                        n += 1;
                    }
                }
            }
            if n > 0 {
                *v = sum / n as f32;
            }
        }
    }
    for v in &mut grid {
        if v.is_nan() {
            *v = 0.0;
        }
    }
    for x in 0..gw {
        grid[x] = 0.0;
        grid[(gh - 1) * gw + x] = 0.0;
    }
    for y in 0..gh {
        grid[y * gw] = 0.0;
        grid[y * gw + gw - 1] = 0.0;
    }
    // Cell centre (0, 0) of the grid on the page.
    let first = vec2(
        c.origin.x + (b.x0 as f32 - MARGIN as f32 + 0.5) * c.cell,
        c.origin.y + (b.y0 as f32 - MARGIN as f32 + 0.5) * c.cell,
    );
    let polygons: Vec<Vec<Vec2>> = isolines(&grid, gw, gh)
        .into_iter()
        .map(|line| simplify(&line, SIMPLIFY))
        .filter(|line| line.len() >= 3)
        .map(|line| line.into_iter().map(|p| first + p * c.cell).collect())
        .collect();
    if polygons.is_empty() {
        Area::None
    } else {
        Area::Outlined(polygons)
    }
}

/// Closed lines along which the bilinear picture of `grid` is one half (marching squares, in
/// grid coordinates). The border of the grid must be below one half.
fn isolines(grid: &[f32], w: usize, h: usize) -> Vec<Vec<Vec2>> {
    // A grid edge is named by its first node and its direction (0 = right, 1 = down).
    let point = |edge: usize| {
        let (node, down) = (edge / 2, edge % 2 == 1);
        let (x, y) = ((node % w) as f32, (node / w) as f32);
        let (a, b) = (grid[node], grid[node + if down { w } else { 1 }]);
        let t = ((0.5 - a) / (b - a)).clamp(0.0, 1.0);
        if down { vec2(x, y + t) } else { vec2(x + t, y) }
    };
    // Every crossed grid edge is entered by one segment and left by one other.
    let mut next: HashMap<usize, usize> = HashMap::new();
    for y in 0..h - 1 {
        for x in 0..w - 1 {
            let node = y * w + x;
            let corners = [grid[node], grid[node + 1], grid[node + w + 1], grid[node + w]];
            let code = corners.iter().enumerate().fold(0u8, |code, (i, &v)| code | u8::from(v >= 0.5) << i);
            let (top, right, bottom, left) = (node * 2, (node + 1) * 2 + 1, (node + w) * 2, node * 2 + 1);
            let mut segment = |from: usize, to: usize| {
                next.insert(from, to);
            };
            // The inside is always on the same hand of the segment.
            match code {
                0 | 15 => {}
                1 => segment(left, top),
                2 => segment(top, right),
                3 => segment(left, right),
                4 => segment(right, bottom),
                6 => segment(top, bottom),
                7 => segment(left, bottom),
                8 => segment(bottom, left),
                9 => segment(bottom, top),
                11 => segment(bottom, right),
                12 => segment(right, left),
                13 => segment(right, top),
                14 => segment(top, left),
                _ => {
                    // Two opposite corners inside: the middle says whether they are connected.
                    let joined = corners.iter().sum::<f32>() >= 2.0;
                    match (code, joined) {
                        (5, true) => {
                            segment(right, top);
                            segment(left, bottom);
                        }
                        (5, false) => {
                            segment(left, top);
                            segment(right, bottom);
                        }
                        (_, true) => {
                            segment(top, left);
                            segment(bottom, right);
                        }
                        (_, false) => {
                            segment(top, right);
                            segment(bottom, left);
                        }
                    }
                }
            }
        }
    }
    // In a fixed order, so equal pictures give equal bytes.
    let mut starts: Vec<usize> = next.keys().copied().collect();
    starts.sort_unstable();
    let mut lines = Vec::new();
    for start in starts {
        let mut line = Vec::new();
        let mut edge = start;
        while let Some(to) = next.remove(&edge) {
            line.push(point(edge));
            edge = to;
        }
        if !line.is_empty() {
            lines.push(line);
        }
    }
    lines
}

/// Removes points of a closed polygon that lie within `tolerance` of the line without them.
fn simplify(line: &[Vec2], tolerance: f32) -> Vec<Vec2> {
    if line.len() < 4 {
        return line.to_vec();
    }
    // Split at two far apart points, which stay.
    let far = |from: Vec2| (0..line.len()).max_by(|&a, &b| from.distance(line[a]).total_cmp(&from.distance(line[b]))).unwrap_or(0);
    let a = far(line[0]);
    let b = far(line[a]);
    let (a, b) = (a.min(b), a.max(b));
    let mut keep = vec![false; line.len()];
    keep[a] = true;
    keep[b] = true;
    let n = line.len();
    let mut spans = vec![(a, b), (b, a + n)];
    while let Some((from, to)) = spans.pop() {
        let (p, q) = (line[from % n], line[to % n]);
        let mut worst = (tolerance * tolerance, 0);
        for i in from + 1..to {
            let d = crate::geom::dist_sq_point_segment(line[i % n], p, q);
            if d > worst.0 {
                worst = (d, i);
            }
        }
        if worst.1 > 0 {
            keep[worst.1 % n] = true;
            spans.push((from, worst.1));
            spans.push((worst.1, to));
        }
    }
    line.iter().zip(keep).filter(|(_, keep)| *keep).map(|(p, _)| *p).collect()
}

/// The areas of [`field`] as bytes, in the layout documented at `NativeEngine.backdropField`.
pub fn encode_field(levels: &[Vec<Area>; LEVELS]) -> Vec<u8> {
    let mut out = Vec::new();
    for area in levels.iter().flatten() {
        let (code, polygons): (u32, &[Vec<Vec2>]) = match area {
            Area::None => (0, &[]),
            Area::All => (1, &[]),
            Area::Outlined(polygons) => (2, polygons),
            Area::Unseen => (3, &[]),
        };
        put_u32(&mut out, code);
        if code != 2 {
            continue;
        }
        put_u32(&mut out, polygons.len() as u32);
        for polygon in polygons {
            put_u32(&mut out, polygon.len() as u32);
            for p in polygon {
                put_f32(&mut out, p.x);
                put_f32(&mut out, p.y);
            }
        }
    }
    out
}

fn put_u32(out: &mut Vec<u8>, v: u32) {
    out.extend_from_slice(&v.to_le_bytes());
}

fn put_f32(out: &mut Vec<u8>, v: f32) {
    out.extend_from_slice(&v.to_le_bytes());
}

// ---------------------------------------------------------------------------------------------
// The finished backdrop
// ---------------------------------------------------------------------------------------------

/// First word of an encoded backdrop.
const MAGIC: u32 = 0x3244_4B42; // "BKD2"
/// Words of the header of a part: its place, the bounds of what is flipped in it, its size.
const PART_HEADER: usize = 7;
/// Words of the header of one level of a part.
const LEVEL_HEADER: usize = 12;
/// Grid cells along the longer side of an area, at most.
const GRID_MAX: f32 = 96.0;
/// Smallest grid cell in pt.
const GRID_CELL: f32 = 6.0;

/// Where a rectangle lies.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Place {
    /// Completely on ground like the paper of the page.
    Paper = 0,
    /// Completely on ground of the other kind.
    Flipped = 1,
    /// A border may run through it.
    Both = 2,
}

/// Encodes one part of a backdrop: the flipped area of each level, given as closed polygons
/// (even-odd, in coordinates of the part).
///
/// Little-endian. Per level a header of words: polygon count, point count, grid columns, grid
/// rows, grid origin x and y, grid cell, bounds l, t, r, b, 0; then per level: the point count
/// of every polygon (u32), the points, and two bitmaps of the grid, row by row in whole words:
/// the cells a border touches and the cells inside the area.
pub fn encode_part(levels: [&[Vec<Vec2>]; LEVELS]) -> Vec<u8> {
    let mut head = Vec::new();
    let mut body = Vec::new();
    for polygons in levels {
        let polygons: Vec<&Vec<Vec2>> = polygons.iter().filter(|p| p.len() >= 3 && p.iter().all(|q| q.is_finite())).collect();
        let bounds = Rect::from_points(polygons.iter().flat_map(|p| p.iter().copied()));
        let (cell, columns, rows) = if polygons.is_empty() {
            (1.0, 0, 0)
        } else {
            let cell = (bounds.width().max(bounds.height()) / GRID_MAX).max(GRID_CELL);
            // A free cell all around, so whatever lies beyond the grid is paper.
            (cell, (bounds.width() / cell) as usize + 3, (bounds.height() / cell) as usize + 3)
        };
        let origin = if polygons.is_empty() { Vec2::ZERO } else { vec2(bounds.l - cell, bounds.t - cell) };
        put_u32(&mut head, polygons.len() as u32);
        put_u32(&mut head, polygons.iter().map(|p| p.len() as u32).sum());
        put_u32(&mut head, columns as u32);
        put_u32(&mut head, rows as u32);
        for v in [origin.x, origin.y, cell, bounds.l, bounds.t, bounds.r, bounds.b, 0.0] {
            put_f32(&mut head, v);
        }
        for polygon in &polygons {
            put_u32(&mut body, polygon.len() as u32);
        }
        for p in polygons.iter().flat_map(|p| p.iter()) {
            put_f32(&mut body, p.x);
            put_f32(&mut body, p.y);
        }
        let (border, inside) = rasterise(&polygons, origin, cell, columns, rows);
        for cells in [border, inside] {
            for row in cells.chunks(columns.max(1)) {
                for bits in row.chunks(32) {
                    put_u32(&mut body, bits.iter().enumerate().fold(0, |word, (i, &bit)| word | u32::from(bit) << i));
                }
            }
        }
    }
    head.extend_from_slice(&body);
    head
}

/// Puts parts that do not touch each other together: each is a block of [`encode_part`], moved
/// by an offset, with the bounds of its flipped areas on the page.
///
/// Little-endian words: `magic`, part count, then per part: offset x and y, bounds l, t, r, b,
/// size in bytes; then the blocks.
pub fn encode(parts: &[(Vec2, Rect, &[u8])]) -> Vec<u8> {
    let mut out = Vec::new();
    put_u32(&mut out, MAGIC);
    put_u32(&mut out, parts.len() as u32);
    for (offset, bounds, block) in parts {
        for v in [offset.x, offset.y, bounds.l, bounds.t, bounds.r, bounds.b] {
            put_f32(&mut out, v);
        }
        put_u32(&mut out, block.len() as u32);
    }
    for (_, _, block) in parts {
        out.extend_from_slice(block);
    }
    out
}

/// Marks the grid cells a border touches, and those whose centre lies inside.
fn rasterise(polygons: &[&Vec<Vec2>], origin: Vec2, cell: f32, columns: usize, rows: usize) -> (Vec<bool>, Vec<bool>) {
    let (mut border, mut inside) = (vec![false; columns * rows], vec![false; columns * rows]);
    if columns == 0 || rows == 0 {
        return (border, inside);
    }
    let index = |v: f32, n: usize| (v.max(0.0) as usize).min(n - 1);
    // Rounding must never hide a border from the cell next to it.
    const SLACK: f32 = 1.0 / 64.0;
    for polygon in polygons {
        for (i, &p) in polygon.iter().enumerate() {
            let q = polygon[(i + 1) % polygon.len()];
            let (a, b) = ((p - origin) * (1.0 / cell), (q - origin) * (1.0 / cell));
            let (a, b) = if a.y <= b.y { (a, b) } else { (b, a) };
            let slope = if b.y > a.y { (b.x - a.x) / (b.y - a.y) } else { 0.0 };
            for row in index(a.y - SLACK, rows)..=index(b.y + SLACK, rows) {
                let (top, bottom) = ((row as f32).clamp(a.y, b.y), (row as f32 + 1.0).clamp(a.y, b.y));
                let (mut x0, mut x1) = (a.x + (top - a.y) * slope, a.x + (bottom - a.y) * slope);
                if b.y - a.y < SLACK {
                    (x0, x1) = (a.x, b.x);
                }
                let (lo, hi) = (index(x0.min(x1) - SLACK, columns), index(x0.max(x1) + SLACK, columns));
                border[row * columns + lo..=row * columns + hi].fill(true);
                let centre = row as f32 + 0.5;
                if a.y <= centre && centre < b.y {
                    // Everything right of the crossing changes sides.
                    let x = a.x + (centre - a.y) * slope;
                    let first = (x + 0.5).max(0.0) as usize;
                    for cell in inside[row * columns + first.min(columns)..(row + 1) * columns].iter_mut() {
                        *cell = !*cell;
                    }
                }
            }
        }
    }
    (border, inside)
}

/// An encoded backdrop, read in place: the parts of it that reach into the area it was opened for.
#[derive(Clone)]
pub struct Backdrop<'a> {
    parts: Vec<Part<'a>>,
}

#[derive(Clone, Copy)]
struct Part<'a> {
    offset: Vec2,
    levels: [LevelView<'a>; LEVELS],
}

#[derive(Clone, Copy)]
struct LevelView<'a> {
    polygons: usize,
    columns: usize,
    rows: usize,
    origin: Vec2,
    cell: f32,
    bounds: Rect,
    counts: &'a [u8],
    points: &'a [u8],
    border: &'a [u8],
    inside: &'a [u8],
}

#[inline]
fn word(bytes: &[u8], index: usize) -> u32 {
    let at = index * 4;
    u32::from_le_bytes([bytes[at], bytes[at + 1], bytes[at + 2], bytes[at + 3]])
}

#[inline]
fn float(bytes: &[u8], index: usize) -> f32 {
    f32::from_bits(word(bytes, index))
}

/// Splits the first `len` bytes off `rest`.
fn take<'a>(rest: &mut &'a [u8], len: Option<usize>) -> Result<&'a [u8]> {
    let len = len.filter(|&len| len <= rest.len()).ok_or_else(|| EngineError::arg("not a backdrop"))?;
    let (part, tail) = rest.split_at(len);
    *rest = tail;
    Ok(part)
}

impl<'a> Backdrop<'a> {
    /// Opens the bytes of [`encode`] for the page area `area`. Costs nothing but a look at the
    /// headers of the parts that reach into it.
    pub fn parse(bytes: &'a [u8], area: &Rect) -> Result<Backdrop<'a>> {
        let mut rest = bytes;
        let head = take(&mut rest, Some(8))?;
        if word(head, 0) != MAGIC {
            return Err(EngineError::arg("not a backdrop"));
        }
        let count = word(head, 1) as usize;
        let table = take(&mut rest, count.checked_mul(4 * PART_HEADER))?;
        let mut parts = Vec::new();
        for entry in table.chunks_exact(4 * PART_HEADER) {
            let block = take(&mut rest, Some(word(entry, 6) as usize))?;
            let bounds = Rect { l: float(entry, 2), t: float(entry, 3), r: float(entry, 4), b: float(entry, 5) };
            if bounds.intersects(area) {
                parts.push(Part { offset: vec2(float(entry, 0), float(entry, 1)), levels: read_part(block)? });
            }
        }
        Ok(Backdrop { parts })
    }

    /// Where the page area `rect` lies at `level`. It must be inside the area this was opened for.
    pub fn place(&self, level: usize, rect: &Rect) -> Place {
        let mut place = Place::Paper;
        for part in &self.parts {
            // (parts do not touch: what is flipped completely is so in one of them)
            match part.levels[level].place(&moved(rect, vec2(-part.offset.x, -part.offset.y))) {
                Place::Paper => {}
                Place::Flipped => place = Place::Flipped,
                Place::Both => return Place::Both,
            }
        }
        place
    }

    /// The outlines of the flipped area of `level`.
    pub fn polygons(&self, level: usize) -> impl Iterator<Item = impl Iterator<Item = Vec2> + 'a> + '_ {
        self.parts.iter().flat_map(move |part| {
            let (view, offset) = (part.levels[level], part.offset);
            let mut start = 0usize;
            (0..view.polygons).map(move |i| {
                let n = word(view.counts, i) as usize;
                let from = start;
                start += n;
                (from..from + n).map(move |k| offset + vec2(float(view.points, k * 2), float(view.points, k * 2 + 1)))
            })
        })
    }
}

fn moved(rect: &Rect, by: Vec2) -> Rect {
    Rect { l: rect.l + by.x, t: rect.t + by.y, r: rect.r + by.x, b: rect.b + by.y }
}

fn read_part(block: &[u8]) -> Result<[LevelView<'_>; LEVELS]> {
    let mut rest = block;
    let head = take(&mut rest, Some(4 * LEVELS * LEVEL_HEADER))?;
    let mut read = |level: usize| {
        let header = &head[4 * level * LEVEL_HEADER..];
        let (polygons, points) = (word(header, 0) as usize, word(header, 1) as usize);
        let (columns, rows) = (word(header, 2) as usize, word(header, 3) as usize);
        let grid = columns.div_ceil(32).checked_mul(rows).and_then(|words| words.checked_mul(4));
        let view = LevelView {
            polygons: if grid == Some(0) { 0 } else { polygons },
            columns,
            rows,
            origin: vec2(float(header, 4), float(header, 5)),
            cell: float(header, 6),
            bounds: Rect { l: float(header, 7), t: float(header, 8), r: float(header, 9), b: float(header, 10) },
            counts: take(&mut rest, polygons.checked_mul(4))?,
            points: take(&mut rest, points.checked_mul(8))?,
            border: take(&mut rest, grid)?,
            inside: take(&mut rest, grid)?,
        };
        if (0..polygons).map(|i| u64::from(word(view.counts, i))).sum::<u64>() != points as u64 {
            return Err(EngineError::arg("not a backdrop"));
        }
        Ok(view)
    };
    Ok([read(0)?, read(1)?, read(2)?, read(3)?])
}

impl LevelView<'_> {
    fn place(&self, rect: &Rect) -> Place {
        if self.polygons == 0 || !rect.intersects(&self.bounds) {
            return Place::Paper;
        }
        let column = |x: f32| (((x - self.origin.x) / self.cell).max(0.0) as usize).min(self.columns - 1);
        let row = |y: f32| (((y - self.origin.y) / self.cell).max(0.0) as usize).min(self.rows - 1);
        let (x0, x1) = (column(rect.l), column(rect.r));
        let (y0, y1) = (row(rect.t), row(rect.b));
        let words = self.columns.div_ceil(32);
        let crossed = |y: usize| {
            (x0 / 32..=x1 / 32).any(|i| {
                let from = if i == x0 / 32 { u32::MAX << (x0 % 32) } else { u32::MAX };
                let to = if i == x1 / 32 { u32::MAX >> (31 - x1 % 32) } else { u32::MAX };
                word(self.border, y * words + i) & from & to != 0
            })
        };
        if (y0..=y1).any(crossed) {
            return Place::Both;
        }
        // Without a border in it the rectangle is on one side; its first cell tells which.
        if word(self.inside, y0 * words + x0 / 32) >> (x0 % 32) & 1 == 1 {
            Place::Flipped
        } else {
            Place::Paper
        }
    }
}
