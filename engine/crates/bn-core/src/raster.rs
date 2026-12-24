//! Anti-aliased polygon rasteriser with exact area coverage.
//!
//! Each contour is scan-converted with the classic signed-area accumulation scheme: every edge
//! adds, per cell row it crosses, the area it covers to the cells it touches and its remaining
//! "cover" to the next cell; a prefix sum along the row then yields the exact fraction of every
//! cell inside the contour. Cost is linear in the number of edge/row crossings plus the swept
//! cells, with no sorting, and edges get full 8-bit coverage precision in both directions.
//! Vertices are snapped to 1/256 of a cell and all accumulation is integer arithmetic: the
//! winding of a closed contour cancels exactly in every row, no matter how the area of an
//! edge is split between cells, and the sweep is a plain integer prefix sum.
//!
//! The contours of a stroke have one orientation and are meant for the non-zero rule, i.e. their
//! union is wanted. They overlap in a structured way: chunks of a run share a segment, the disc
//! at a joint touches the runs it connects, a stroke may retrace itself. In all of these one
//! boundary runs along or inside the other contour, where the union of two coverages is their
//! maximum, so the contours added between two fills are combined with `max`. That is not exact
//! where two boundaries cross or two passes lie side by side within one cell; to keep that
//! error negligible, coverage is kept on a grid of 2x2 cells per pixel and averaged when it is
//! filled. Different strokes are composited by filling them one after another.
//!
//! A contour is accumulated in a small buffer the size of its own bounding box, which stays
//! in the innermost cache, and sweeps are limited to the cells the contour actually touched, so
//! the work is proportional to the inked area rather than to the tile size.
//!
//! Pixels are premultiplied RGBA8888; filling is source-over. A fill may be *shaded*: a
//! [`Shade`] scales the coverage of every covered pixel, which is how the paper grain of pencil
//! strokes enters (see [`crate::grain`]). And it may be *tinted* ([`Tint`]): a stroke that
//! crosses from one ground to another ([`crate::backdrop`]) is filled once, with one coverage,
//! and only its colour differs from pixel to pixel, so there is no seam where it changes.
//! Shades and tints are evaluated only where there is coverage.

use std::cell::RefCell;

/// Coverage cells per pixel in each direction.
const SUBCELLS: usize = 2;
/// Largest grid (in cells) whose buffers are kept per thread between renders; bigger ones, as
/// needed for whole-page renders, are released again.
const MAX_PARKED_CELLS: usize = 1 << 22;
/// Coordinates are fixed point with this many fractional bits per cell.
const FRAC_BITS: i32 = 8;
const FRAC: i32 = 1 << FRAC_BITS;
/// Accumulator value of a fully covered cell: height (`FRAC`) times twice the width (`2 * FRAC`).
const ONE_BITS: u32 = 2 * FRAC_BITS as u32 + 1;
const ONE: i32 = 1 << ONE_BITS;

/// A contour vertex in grid coordinates, with its fixed-point position when it lies inside
/// the grid (the common case, which needs no clipping).
#[derive(Clone, Copy)]
struct Vertex {
    x: f32,
    y: f32,
    fx: i32,
    fy: i32,
    inside: bool,
}

/// Converts a non-negative grid coordinate to fixed point.
#[inline]
fn to_fixed(v: f32) -> i32 {
    (v * FRAC as f32) as i32
}

/// Working memory of a rasteriser. All buffers are in their neutral state between contours
/// (`acc`, row extents) and between fills (`cover`, fill extents), which is what allows reuse.
#[derive(Default)]
struct Buffers {
    /// Signed-area accumulator in units of `1 / ONE`, covering the frame of the current
    /// contour (`frame.stride * frame.height` cells).
    acc: Vec<i32>,
    /// Grid coordinates of the vertices of the current contour.
    vertices: Vec<(f32, f32)>,
    /// Union coverage of the contours added since the last fill, `width * height` cells.
    cover: Vec<u8>,
    /// Per frame row: first and last accumulator cell touched by the current contour.
    row_lo: Vec<u32>,
    row_hi: Vec<u32>,
    /// Per row: cell range `[lo, hi)` with coverage since the last fill.
    fill_lo: Vec<u32>,
    fill_hi: Vec<u32>,
}

#[cfg(test)]
thread_local! {
    /// Contours rasterised by this thread: the work of a tile.
    pub static CONTOURS: std::cell::Cell<usize> = const { std::cell::Cell::new(0) };
}

thread_local! {
    /// Per-thread buffers, reused between tiles.
    static SCRATCH: RefCell<Buffers> = RefCell::new(Buffers::default());
}

/// Exact division by 255 with rounding for `v <= 255 * 255`.
#[inline]
fn div255(v: u32) -> u32 {
    let v = v + 128;
    (v + (v >> 8)) >> 8
}

/// `ceil` of a non-negative value as an index (avoids the libm call of `f32::ceil` on targets
/// without a rounding instruction in their baseline).
#[inline]
fn ceil_index(v: f32) -> usize {
    let i = v as usize;
    i + usize::from((i as f32) < v)
}

/// The part of the grid a contour is accumulated in: its bounding box clamped to the grid.
/// Accumulator coordinates are relative to the frame.
#[derive(Clone, Copy, Default)]
struct Frame {
    /// Grid cell of the frame's top-left corner.
    x: usize,
    y: usize,
    width: usize,
    height: usize,
    /// Accumulator cells per row: the frame width plus two guard cells that absorb writes at
    /// the right edge.
    stride: usize,
}

/// A per-pixel factor on the coverage of a fill (a texture in device space).
pub trait Shade {
    /// Prepares pixel row `y` of the tile; called before [`Shade::at`] for pixels of that row.
    fn row(&mut self, y: usize);
    /// Factor in `0..=255` for pixel `x` of the current row.
    fn at(&mut self, x: usize) -> u32;
}

/// The shade of plain fills (never evaluated).
struct Unshaded;

impl Shade for Unshaded {
    fn row(&mut self, _y: usize) {}

    fn at(&mut self, _x: usize) -> u32 {
        255
    }
}

/// The colour of a fill per pixel; the alpha is the same everywhere.
trait Tint {
    /// Prepares pixel row `y` of the tile.
    fn row(&mut self, y: usize);
    /// Premultiplied colour (r, g, b, alpha) of pixel `x` of the current row.
    fn at(&self, x: usize) -> [u32; 4];
}

/// One colour everywhere.
struct Flat([u32; 4]);

impl Tint for Flat {
    #[inline(always)]
    fn row(&mut self, _y: usize) {}

    #[inline(always)]
    fn at(&self, _x: usize) -> [u32; 4] {
        self.0
    }
}

/// A colour and the mask over the tile that says how much of it covers what was there before.
struct Step<'a> {
    color: [u32; 4],
    mask: &'a [u8],
    row: &'a [u8],
}

/// Colours of equal alpha: one after the other covers what its mask says.
struct Changing<'a> {
    from: [u32; 4],
    steps: Vec<Step<'a>>,
    width: usize,
}

impl Tint for Changing<'_> {
    #[inline]
    fn row(&mut self, y: usize) {
        for step in &mut self.steps {
            step.row = &step.mask[y * self.width..(y + 1) * self.width];
        }
    }

    #[inline]
    fn at(&self, x: usize) -> [u32; 4] {
        let mut color = self.from;
        for step in &self.steps {
            match u32::from(step.row[x]) {
                0 => {}
                255 => color = step.color,
                m => color = std::array::from_fn(|i| div255(color[i] * (255 - m) + step.color[i] * m)),
            }
        }
        color
    }
}

/// The premultiplied channels of `0xAARRGGBB`.
#[inline]
fn premultiplied(argb: u32) -> [u32; 4] {
    let alpha = argb >> 24;
    [div255(((argb >> 16) & 0xFF) * alpha), div255(((argb >> 8) & 0xFF) * alpha), div255((argb & 0xFF) * alpha), alpha]
}

/// Coverage rasteriser for one tile. Usage: [`Rasterizer::contour`] for every contour of a
/// shape, then [`Rasterizer::fill`]; repeat for the next shape.
pub struct Rasterizer {
    /// Size of the coverage grid in cells (`SUBCELLS` per pixel in each direction).
    width: usize,
    height: usize,
    buffers: Buffers,
    frame: Frame,
    /// The cells that may get coverage: left, top, right (exclusive), bottom (exclusive).
    clip: [usize; 4],
    /// Cell rows `[lo, hi)` with coverage since the last fill.
    fill_rows: (usize, usize),
    /// True while a contour is being accumulated (the accumulator is not neutral).
    busy: bool,
}

impl Rasterizer {
    /// Creates a rasteriser for a tile of `width` x `height` pixels.
    pub fn new(width: usize, height: usize) -> Rasterizer {
        let (width, height) = (width * SUBCELLS, height * SUBCELLS);
        let mut buffers = SCRATCH.with(|scratch| std::mem::take(&mut *scratch.borrow_mut()));
        if buffers.cover.len() < width * height {
            buffers.cover.resize(width * height, 0);
        }
        if buffers.row_lo.len() < height {
            buffers.row_lo.resize(height, u32::MAX);
            buffers.row_hi.resize(height, 0);
            buffers.fill_lo.resize(height, u32::MAX);
            buffers.fill_hi.resize(height, 0);
        }
        Rasterizer { width, height, buffers, frame: Frame::default(), clip: [0, 0, width, height], fill_rows: (usize::MAX, 0), busy: false }
    }

    /// From now on only the pixels `l..r` of the rows `t..b` are filled, with exactly the values
    /// they would get without a clip.
    pub fn clip(&mut self, l: usize, t: usize, r: usize, b: usize) {
        self.clip = [l * SUBCELLS, t * SUBCELLS, (r * SUBCELLS).min(self.width), (b * SUBCELLS).min(self.height)];
    }

    /// True when nothing has been added since the last [`Rasterizer::fill`].
    pub fn is_empty(&self) -> bool {
        self.fill_rows.0 >= self.fill_rows.1
    }

    /// Adds a closed contour given in device pixels to the pending coverage.
    pub fn contour(&mut self, points: impl Iterator<Item = (f32, f32)>) {
        #[cfg(test)]
        CONTOURS.set(CONTOURS.get() + 1);
        // First pass: grid coordinates and bounds.
        let mut vertices = std::mem::take(&mut self.buffers.vertices);
        vertices.clear();
        let (mut min, mut max) = ((f32::INFINITY, f32::INFINITY), (f32::NEG_INFINITY, f32::NEG_INFINITY));
        let mut finite = true;
        for (x, y) in points {
            let (x, y) = (x * SUBCELLS as f32, y * SUBCELLS as f32);
            finite &= x.is_finite() && y.is_finite();
            min = (min.0.min(x), min.1.min(y));
            max = (max.0.max(x), max.1.max(y));
            vertices.push((x, y));
        }
        // Contours with non-finite coordinates are dropped; so is everything that cannot
        // touch a cell (contours left of the tile have no cover inside it).
        let (w, h) = (self.width as f32, self.height as f32);
        if finite && !vertices.is_empty() && max.0 > 0.0 && min.0 < w && max.1 > 0.0 && min.1 < h {
            let (x, y) = (min.0.max(0.0) as usize, min.1.max(0.0) as usize);
            let width = ceil_index(max.0.min(w)) - x;
            let height = ceil_index(max.1.min(h)) - y;
            self.frame = Frame { x, y, width, height, stride: width + 2 };
            if self.buffers.acc.len() < self.frame.stride * height {
                self.buffers.acc.resize(self.frame.stride * height, 0);
            }
            self.busy = true;
            let mut prev = self.vertex(vertices[vertices.len() - 1]);
            for &p in &vertices {
                let v = self.vertex(p);
                self.edge(&prev, &v);
                prev = v;
            }
            self.sweep(max.0 >= w);
            self.busy = false;
        }
        self.buffers.vertices = vertices;
    }

    /// A vertex in frame coordinates.
    #[inline]
    fn vertex(&self, (x, y): (f32, f32)) -> Vertex {
        let (x, y) = (x - self.frame.x as f32, y - self.frame.y as f32);
        let inside = x >= 0.0 && x <= self.frame.width as f32 && y >= 0.0 && y <= self.frame.height as f32;
        let (fx, fy) = if inside { (to_fixed(x), to_fixed(y)) } else { (0, 0) };
        Vertex { x, y, fx, fy, inside }
    }

    /// Converts the accumulated contour into coverage, merges it into the coverage plane and
    /// resets the accumulator. `open_right` tells that the contour continues beyond the right
    /// tile border, so its coverage does not return to zero inside the frame.
    fn sweep(&mut self, open_right: bool) {
        let (frame, clip) = (self.frame, self.clip);
        let Buffers { acc, cover, row_lo, row_hi, fill_lo, fill_hi, .. } = &mut self.buffers;
        for row in 0..frame.height {
            let (lo, hi) = (row_lo[row] as usize, row_hi[row] as usize);
            if lo > hi {
                continue; // no edge crossed this row inside or left of the frame
            }
            row_lo[row] = u32::MAX;
            row_hi[row] = 0;
            let cells = &mut acc[row * frame.stride..(row + 1) * frame.stride];
            let end = if open_right { frame.width } else { (hi + 1).min(frame.width) };
            let y = frame.y + row;
            // What lies left of the clip only counts for the sum.
            let from = lo.max(clip[0].saturating_sub(frame.x));
            let end = end.min(clip[2].saturating_sub(frame.x));
            if from < end && (clip[1]..clip[3]).contains(&y) {
                let start = y * self.width + frame.x;
                let mut sum = cells[lo..from].iter().fold(0i32, |sum, cell| sum.wrapping_add(*cell));
                for (cell, covered) in cells[from..end].iter().zip(&mut cover[start + from..start + end]) {
                    sum = sum.wrapping_add(*cell);
                    let c = ((sum.unsigned_abs().min(ONE as u32) * 255 + (ONE as u32 >> 1)) >> ONE_BITS) as u8;
                    *covered = (*covered).max(c);
                }
                fill_lo[y] = fill_lo[y].min((frame.x + from) as u32);
                fill_hi[y] = fill_hi[y].max((frame.x + end) as u32);
                self.fill_rows = (self.fill_rows.0.min(y), self.fill_rows.1.max(y + 1));
            }
            cells[lo..=hi].fill(0);
        }
    }

    /// Accumulates one edge.
    #[inline]
    fn edge(&mut self, a: &Vertex, b: &Vertex) {
        if a.inside && b.inside {
            if a.fy < b.fy {
                self.span(a.fx, a.fy, b.fx, b.fy, 1);
            } else if a.fy > b.fy {
                self.span(b.fx, b.fy, a.fx, a.fy, -1);
            }
            return;
        }
        self.clip_rows(a, b);
    }

    /// Accumulates an edge that is not completely inside the frame (the contour leaves the
    /// tile there): clips it to the row range and hands it on to the horizontal clipping.
    fn clip_rows(&mut self, a: &Vertex, b: &Vertex) {
        if a.y == b.y {
            return;
        }
        let (dir, (mut xa, mut ya), (mut xb, mut yb)) = if a.y < b.y { (1, (a.x, a.y), (b.x, b.y)) } else { (-1, (b.x, b.y), (a.x, a.y)) };
        let h = self.frame.height as f32;
        if yb <= 0.0 || ya >= h {
            return;
        }
        let dxdy = (xb - xa) / (yb - ya);
        if ya < 0.0 {
            xa -= ya * dxdy;
            ya = 0.0;
        }
        if yb > h {
            xb -= (yb - h) * dxdy;
            yb = h;
        }
        self.clip_columns(xa, ya, xb, yb, dir);
    }

    /// Accumulates an edge with `ya < yb` inside the row range, clipping it horizontally: parts
    /// left of the tile still count with their full cover at column 0, parts right of it do
    /// not influence any cell. An edge exactly at the right border of the frame does count: the
    /// frame may end with the contour, and the edge closes it.
    fn clip_columns(&mut self, xa: f32, ya: f32, xb: f32, yb: f32, dir: i32) {
        let w = self.frame.width as f32;
        let (lo, hi) = if xa < xb { (xa, xb) } else { (xb, xa) };
        // Every piece below lies inside the frame, so it can be snapped like inner vertices
        // (pieces of one edge share their split point exactly).
        let mut inner = |xa: f32, ya: f32, xb: f32, yb: f32| self.span(to_fixed(xa), to_fixed(ya), to_fixed(xb), to_fixed(yb), dir);
        if hi <= 0.0 {
            inner(0.0, ya, 0.0, yb);
        } else if lo > w {
            // nothing to do
        } else if lo < 0.0 {
            let ym = (ya + (yb - ya) * (-xa / (xb - xa))).clamp(ya, yb);
            if xa < 0.0 {
                inner(0.0, ya, 0.0, ym);
                self.clip_columns(0.0, ym, xb, yb, dir);
            } else {
                self.clip_columns(xa, ya, 0.0, ym, dir);
                self.span(0, to_fixed(ym), 0, to_fixed(yb), dir);
            }
        } else if hi > w {
            let ym = (ya + (yb - ya) * ((w - xa) / (xb - xa))).clamp(ya, yb);
            if xa > w {
                inner(w, ym, xb, yb);
            } else {
                inner(xa, ya, w, ym);
            }
        } else {
            inner(xa, ya, xb, yb);
        }
    }

    /// Accumulates an edge inside the frame, given in fixed point with `ya <= yb`. `dir` is +1
    /// for an edge that ran downwards in the contour and -1 for one that ran upwards.
    #[inline]
    fn span(&mut self, xa: i32, ya: i32, xb: i32, yb: i32, dir: i32) {
        if yb <= ya {
            return;
        }
        let row0 = (ya >> FRAC_BITS) as usize;
        let row1 = (((yb + FRAC - 1) >> FRAC_BITS) as usize).min(self.frame.height);
        if row1 == row0 + 1 {
            // Many edges of a stroke outline are shorter than a cell.
            self.row(row0, xa, xb, (yb - ya) * dir);
            return;
        }
        // Positions at the row boundaries from a 16.16 slope; rounding only moves area between
        // neighbouring cells, the cover of each row is exact.
        let slope = (i64::from(xb - xa) << 16) / i64::from(yb - ya);
        let (x_min, x_max) = (xa.min(xb), xa.max(xb));
        let mut x_top = xa;
        for row in row0..row1 {
            let top = ((row as i32) << FRAC_BITS).max(ya);
            let bottom = (((row + 1) as i32) << FRAC_BITS).min(yb);
            let x_bottom = if bottom == yb { xb } else { (xa + ((i64::from(bottom - ya) * slope) >> 16) as i32).clamp(x_min, x_max) };
            self.row(row, x_top, x_bottom, (bottom - top) * dir);
            x_top = x_bottom;
        }
    }

    /// Accumulates the part of an edge inside one cell row: it enters at `x_top`, leaves at
    /// `x_bottom` and has the signed height `d` (all in fixed point).
    #[inline]
    fn row(&mut self, row: usize, x_top: i32, x_bottom: i32, d: i32) {
        let (x0, x1) = if x_top < x_bottom { (x_top, x_bottom) } else { (x_bottom, x_top) };
        let x0i = (x0 >> FRAC_BITS) as usize;
        let x1i = ((x1 + FRAC - 1) >> FRAC_BITS) as usize;
        // Cells x0i..=last are written below.
        let last = x1i.max(x0i + 1);
        let cells = &mut self.buffers.acc[row * self.frame.stride + x0i..=row * self.frame.stride + last];
        let base = (x0i as i32) << FRAC_BITS;
        // The cells of a row always receive exactly `total` in sum.
        let total = d * (2 * FRAC);
        if x1i <= x0i + 1 {
            // The edge stays within one cell column: the cell keeps the area left of it.
            let next = d * ((x_top - base) + (x_bottom - base));
            cells[0] += total - next;
            cells[1] += next;
        } else {
            // The edge crosses n cells: a triangle in the first and the last one, trapezoids
            // in between. Shares are in units of `d / dx`; one division serves them all.
            let n = x1i - x0i;
            let reciprocal = (1i64 << 24) / i64::from(x1 - x0);
            let share = |numerator: i32| ((i64::from(d) * i64::from(numerator) * reciprocal) >> 24) as i32;
            let head = FRAC - (x0 - base);
            let tail = x1 - (((x1i - 1) as i32) << FRAC_BITS);
            let (first, end) = (share(head * head), share(tail * tail));
            let mut rest = total - first - end;
            cells[0] += first;
            cells[n] += end;
            if n > 2 {
                let second = share(2 * FRAC * (head + FRAC / 2)) - first;
                let step = share(2 * FRAC * FRAC);
                cells[1] += second;
                rest -= second;
                for cell in &mut cells[2..n - 1] {
                    *cell += step;
                    rest -= step;
                }
            }
            cells[n - 1] += rest;
        }
        let (lo, hi) = (&mut self.buffers.row_lo[row], &mut self.buffers.row_hi[row]);
        *lo = (*lo).min(x0i as u32);
        *hi = (*hi).max(last as u32);
    }

    /// Fills the pending coverage with the non-premultiplied colour `argb` (source-over onto
    /// premultiplied RGBA8888 `dst`) and clears it.
    pub fn fill(&mut self, dst: &mut [u8], argb: u32) {
        self.fill_pixels(dst, &mut Flat(premultiplied(argb)), None::<&mut Unshaded>);
    }

    /// Like [`Rasterizer::fill`], with the coverage of every pixel scaled by `shade`.
    pub fn fill_shaded(&mut self, dst: &mut [u8], argb: u32, shade: &mut impl Shade) {
        self.fill_pixels(dst, &mut Flat(premultiplied(argb)), Some(shade));
    }

    /// Fills the pending coverage with a colour that changes over the tile: it starts as `argb`,
    /// and each of `changes` covers it with its colour as far as its mask says (one byte per
    /// pixel of the tile, see [`even_odd_mask`]). Scaled by `shade` if given; every colour is
    /// drawn with the alpha of `argb`.
    pub fn fill_changing<'a>(&mut self, dst: &mut [u8], argb: u32, changes: impl Iterator<Item = (u32, &'a [u8])>, shade: Option<&mut impl Shade>) {
        let steps = changes.map(|(rgb, mask)| Step { color: premultiplied((argb & 0xFF00_0000) | (rgb & 0x00FF_FFFF)), mask, row: &[] }).collect();
        let mut tint = Changing { from: premultiplied(argb), steps, width: self.width / SUBCELLS };
        self.fill_pixels(dst, &mut tint, shade);
    }

    #[inline(always)]
    fn fill_pixels<S: Shade, T: Tint>(&mut self, dst: &mut [u8], tint: &mut T, mut shade: Option<&mut S>) {
        let Buffers { cover, fill_lo, fill_hi, .. } = &mut self.buffers;
        let (width, out_width) = (self.width, self.width / SUBCELLS);
        // Every pixel averages its 2x2 coverage cells.
        for y in self.fill_rows.0 / SUBCELLS..self.fill_rows.1.div_ceil(SUBCELLS).min(self.height / SUBCELLS) {
            let (top, bottom) = (y * SUBCELLS, y * SUBCELLS + 1);
            let lo = fill_lo[top].min(fill_lo[bottom]) as usize / SUBCELLS;
            let hi = (fill_hi[top].max(fill_hi[bottom]) as usize).div_ceil(SUBCELLS);
            if lo >= hi {
                continue;
            }
            fill_lo[top..=bottom].fill(u32::MAX);
            fill_hi[top..=bottom].fill(0);
            let (upper, lower) = cover[top * width..(bottom + 1) * width].split_at_mut(width);
            let cells = upper[lo * SUBCELLS..hi * SUBCELLS].chunks_exact_mut(SUBCELLS).zip(lower[lo * SUBCELLS..hi * SUBCELLS].chunks_exact_mut(SUBCELLS));
            let pixels = dst[(y * out_width + lo) * 4..(y * out_width + hi) * 4].chunks_exact_mut(4);
            if let Some(shade) = shade.as_deref_mut() {
                shade.row(y);
            }
            tint.row(y);
            for (x, ((upper, lower), pixel)) in (lo..).zip(cells.zip(pixels)) {
                let sum = u32::from(upper[0]) + u32::from(upper[1]) + u32::from(lower[0]) + u32::from(lower[1]);
                if sum == 0 {
                    continue;
                }
                upper.fill(0);
                lower.fill(0);
                let mut c = (sum + 2) / 4;
                if let Some(shade) = shade.as_deref_mut() {
                    c = div255(c * shade.at(x));
                    if c == 0 {
                        continue;
                    }
                }
                let source = tint.at(x);
                if c == 255 && source[3] == 255 {
                    pixel.copy_from_slice(&source.map(|v| v as u8));
                } else {
                    let keep = 255 - div255(source[3] * c);
                    for (channel, value) in pixel.iter_mut().zip(source) {
                        *channel = (div255(value * c) + div255(u32::from(*channel) * keep)) as u8;
                    }
                }
            }
        }
        self.fill_rows = (usize::MAX, 0);
    }
}

/// Coverage (0..=255) of the area enclosed by `contours` (even-odd, device pixels) for every
/// pixel of a tile of `width` x `height`. The contours must not cross each other.
pub fn even_odd_mask<C: Iterator<Item = (f32, f32)>>(width: usize, height: usize, contours: impl Iterator<Item = C>) -> Vec<u8> {
    let mut mask = vec![0u8; width * height];
    // Unlike the overlapping contours of strokes these can share one accumulator, which gives
    // exact areas on a grid of whole pixels.
    let mut raster = Rasterizer::new(width.div_ceil(SUBCELLS), height.div_ceil(SUBCELLS));
    raster.frame = Frame { x: 0, y: 0, width: raster.width, height: raster.height, stride: raster.width + 2 };
    let frame = raster.frame;
    if raster.buffers.acc.len() < frame.stride * frame.height {
        raster.buffers.acc.resize(frame.stride * frame.height, 0);
    }
    raster.busy = true;
    let mut points = Vec::new();
    for contour in contours {
        points.clear();
        points.extend(contour);
        if points.iter().any(|p| !(p.0.is_finite() && p.1.is_finite())) {
            continue;
        }
        let Some(&last) = points.last() else {
            continue;
        };
        let mut prev = raster.vertex(last);
        for &p in &points {
            let v = raster.vertex(p);
            raster.edge(&prev, &v);
            prev = v;
        }
    }
    let Buffers { acc, row_lo, row_hi, .. } = &mut raster.buffers;
    for y in 0..frame.height {
        let (lo, hi) = (row_lo[y] as usize, row_hi[y] as usize);
        if lo > hi {
            continue;
        }
        row_lo[y] = u32::MAX;
        row_hi[y] = 0;
        let cells = &mut acc[y * frame.stride..(y + 1) * frame.stride];
        if y < height {
            let mut sum = 0i32;
            for (cell, out) in cells[lo..].iter().zip(&mut mask[y * width..(y + 1) * width][lo.min(width)..]) {
                sum = sum.wrapping_add(*cell);
                // Inside two outlines is outside again.
                let turn = sum.unsigned_abs() % (2 * ONE as u32);
                let covered = turn.min(2 * ONE as u32 - turn);
                *out = ((covered * 255 + (ONE as u32 >> 1)) >> ONE_BITS) as u8;
            }
        }
        cells[lo..=hi].fill(0);
    }
    raster.busy = false;
    mask
}

impl Drop for Rasterizer {
    fn drop(&mut self) {
        // Park the buffers for the next tile on this thread, but only in their neutral state
        // and only if they are of ordinary tile size.
        if self.busy || !self.is_empty() || self.width * self.height > MAX_PARKED_CELLS {
            return;
        }
        let buffers = std::mem::take(&mut self.buffers);
        // `try_with`: the thread-local may already be gone during thread teardown.
        let _ = SCRATCH.try_with(|scratch| {
            if let Ok(mut parked) = scratch.try_borrow_mut() {
                if parked.cover.len() < buffers.cover.len() {
                    *parked = buffers;
                }
            }
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn rect(l: f32, t: f32, r: f32, b: f32) -> Vec<(f32, f32)> {
        vec![(l, t), (r, t), (r, b), (l, b)]
    }

    /// Fills the union of `contours` with one colour.
    fn render(w: usize, h: usize, contours: &[Vec<(f32, f32)>], argb: u32) -> Vec<u8> {
        let mut pixels = vec![0u8; w * h * 4];
        let mut raster = Rasterizer::new(w, h);
        for points in contours {
            raster.contour(points.iter().copied());
        }
        raster.fill(&mut pixels, argb);
        assert!(raster.is_empty());
        pixels
    }

    fn alpha(pixels: &[u8], w: usize, x: usize, y: usize) -> u8 {
        pixels[(y * w + x) * 4 + 3]
    }

    #[test]
    fn fractional_rectangle_has_exact_coverage() {
        let px = render(8, 6, &[rect(1.25, 1.5, 5.75, 4.0)], 0xFF00_0000);
        // Cell coverages are rounded to 8 bits before averaging, hence the +-1.
        let close = |x: usize, y: usize, want: i32| (i32::from(alpha(&px, 8, x, y)) - want).abs() <= 1;
        assert_eq!(alpha(&px, 8, 0, 2), 0);
        assert!(close(1, 2, 191), "75 % of the column");
        assert_eq!(alpha(&px, 8, 3, 2), 255);
        assert!(close(5, 2, 191));
        assert_eq!(alpha(&px, 8, 6, 2), 0);
        assert!(close(3, 1, 128), "half of the row");
        assert!(close(1, 1, 96), "corner: 0.75 * 0.5");
        assert_eq!(alpha(&px, 8, 3, 4), 0);
        // Both orientations fill the same.
        let mut reversed = rect(1.25, 1.5, 5.75, 4.0);
        reversed.reverse();
        assert_eq!(render(8, 6, &[reversed], 0xFF00_0000), px);
        // A sliver much thinner than a cell keeps its exact area.
        let sliver = render(8, 6, &[rect(2.25, 1.0, 2.35, 5.0)], 0xFF00_0000);
        assert_eq!(alpha(&sliver, 8, 2, 2), 26);
    }

    #[test]
    fn disc_area_matches_and_edges_are_smooth() {
        let (cx, cy, r) = (20.3, 19.6, 12.4);
        let circle: Vec<(f32, f32)> =
            (0..720).map(|i| (i as f32 * std::f32::consts::TAU / 720.0).sin_cos()).map(|(s, c)| (cx + r * c, cy + r * s)).collect();
        let px = render(40, 40, &[circle], 0xFF00_0000);
        let area: f32 = px.chunks_exact(4).map(|p| f32::from(p[3]) / 255.0).sum();
        assert!((area - std::f32::consts::PI * r * r).abs() < 0.6, "area {area}");
        // Many distinct coverage levels along the edge (no banding).
        let levels: std::collections::HashSet<u8> = px.chunks_exact(4).map(|p| p[3]).collect();
        assert!(levels.len() > 60, "{} levels", levels.len());
    }

    #[test]
    fn a_mask_has_the_exact_area_and_holes() {
        let ring = [rect(1.0, 1.0, 9.0, 7.5), rect(3.0, 3.0, 6.5, 5.0)];
        // both orientations of the hole
        for hole in [ring[1].clone(), ring[1].iter().rev().copied().collect()] {
            let mask = even_odd_mask(11, 9, [ring[0].clone(), hole].into_iter().map(|c| c.into_iter()));
            let at = |x: usize, y: usize| mask[y * 11 + x];
            assert_eq!((at(0, 4), at(2, 4), at(4, 4), at(8, 4), at(9, 4)), (0, 255, 0, 255, 0));
            assert_eq!((at(5, 7), at(5, 8), at(6, 4)), (128, 0, 128));
        }
        // An area that goes on beyond the tile on every side covers all of it, one beside it nothing.
        let around = even_odd_mask(8, 8, [rect(-50.0, -9.0, 70.0, 30.0).into_iter()].into_iter());
        assert!(around.iter().all(|&m| m == 255));
        let beside = even_odd_mask(8, 8, [rect(9.0, -9.0, 70.0, 30.0).into_iter()].into_iter());
        assert!(beside.iter().all(|&m| m == 0));
        // The buffers go back clean.
        assert_eq!(alpha(&render(8, 6, &[rect(1.0, 1.0, 3.0, 3.0)], 0xFF00_0000), 8, 6, 2), 0);
    }

    #[test]
    fn a_changing_fill_has_the_coverage_of_a_plain_one() {
        let shape = rect(1.3, 1.4, 8.6, 4.7);
        let plain = render(10, 6, &[shape.clone()], 0xFF10_2030);
        let mask = even_odd_mask(10, 6, [rect(5.5, -1.0, 20.0, 9.0).into_iter()].into_iter());
        let mut pixels = vec![0u8; 10 * 6 * 4];
        let mut raster = Rasterizer::new(10, 6);
        raster.contour(shape.iter().copied());
        raster.fill_changing(&mut pixels, 0xFF10_2030, [(0xFFF0_E0D0, &mask[..])].into_iter(), None::<&mut Unshaded>);
        for (i, (a, b)) in pixels.chunks_exact(4).zip(plain.chunks_exact(4)).enumerate() {
            assert_eq!(a[3], b[3], "alpha at {}, {}", i % 10, i / 10);
            if i % 10 < 5 {
                assert_eq!(a, b);
            }
        }
        assert_eq!(&pixels[(3 * 10 + 7) * 4..][..4], &[0xF0, 0xE0, 0xD0, 255]);
        assert_eq!(&pixels[(3 * 10 + 5) * 4..][..4], &[128, 128, 128, 255], "half way at the border");
        // Everything on one side is exactly the plain fill.
        for (m, argb) in [(0u8, 0x8010_2030u32), (255, 0x80F0_E0D0)] {
            let mut pixels = vec![0u8; 10 * 6 * 4];
            raster.contour(shape.iter().copied());
            raster.fill_changing(&mut pixels, 0x8010_2030, [(0xFFF0_E0D0, &[m; 60][..])].into_iter(), None::<&mut Unshaded>);
            assert_eq!(pixels, render(10, 6, &[shape.clone()], argb));
        }
        // A later change covers an earlier one.
        let inner = even_odd_mask(10, 6, [rect(7.0, -1.0, 20.0, 9.0).into_iter()].into_iter());
        let mut pixels = vec![0u8; 10 * 6 * 4];
        raster.contour(shape.iter().copied());
        raster.fill_changing(&mut pixels, 0xFF10_2030, [(0xFFF0_E0D0, &mask[..]), (0xFF00_4000, &inner[..])].into_iter(), None::<&mut Unshaded>);
        let at = |x: usize| <[u8; 4]>::try_from(&pixels[(3 * 10 + x) * 4..][..4]).expect("pixel");
        assert_eq!([at(4), at(6), at(7)], [[0x10, 0x20, 0x30, 255], [0xF0, 0xE0, 0xD0, 255], [0, 0x40, 0, 255]]);
    }

    #[test]
    fn overlapping_contours_form_their_union() {
        // Two overlapping rectangles: union, no darkening, no hole.
        let a = rect(1.0, 1.0, 6.0, 5.0);
        let b = rect(4.0, 2.0, 9.0, 7.0);
        let px = render(10, 8, &[a, b], 0x80FF_0000);
        assert_eq!(&px[(3 * 10 + 5) * 4..][..4], &[128, 0, 0, 128], "overlap is filled once");
        assert_eq!(&px[(3 * 10 + 2) * 4..][..4], &[128, 0, 0, 128]);
        assert_eq!(alpha(&px, 10, 7, 1), 0);

        // Coincident edges (overlapping chunks of a stroke run) are exact.
        let whole = render(12, 6, &[rect(1.0, 1.3, 10.0, 4.6)], 0xFF00_0000);
        let chunks = [rect(1.0, 1.3, 5.0, 4.6), rect(3.0, 1.3, 8.0, 4.6), rect(7.0, 1.3, 10.0, 4.6)];
        assert_eq!(render(12, 6, &chunks, 0xFF00_0000), whole);

        // A boundary running just inside another contour (a stroke retracing itself) does not
        // harden the outer edge.
        let outer = rect(1.3, 1.3, 8.6, 4.6);
        let nested = render(10, 6, &[outer.clone(), rect(1.4, 1.4, 6.0, 4.4)], 0xFF00_0000);
        assert_eq!(nested, render(10, 6, &[outer], 0xFF00_0000));

        // Two passes side by side within one pixel are resolved by the cell grid.
        let side_by_side = render(6, 4, &[rect(1.0, 0.0, 2.5, 4.0), rect(2.5, 0.0, 4.0, 4.0)], 0xFF00_0000);
        assert_eq!(side_by_side, render(6, 4, &[rect(1.0, 0.0, 4.0, 4.0)], 0xFF00_0000));

        // One contour may wind around a region twice.
        let twice: Vec<(f32, f32)> = rect(2.0, 1.0, 7.0, 5.0).into_iter().chain(rect(2.0, 1.0, 7.0, 5.0)).collect();
        assert_eq!(render(10, 6, &[twice], 0xFF00_0000), render(10, 6, &[rect(2.0, 1.0, 7.0, 5.0)], 0xFF00_0000));
    }

    #[test]
    fn geometry_outside_the_tile_is_clipped_exactly() {
        // A big rectangle around the tile covers it completely.
        let px = render(6, 5, &[rect(-50.0, -30.0, 70.0, 60.0)], 0xFF11_2233);
        assert!(px.chunks_exact(4).all(|p| p == [0x11, 0x22, 0x33, 0xFF]));
        // Left of, right of, above and below the tile: nothing.
        for far in [rect(-9.0, 1.0, -2.0, 3.0), rect(8.0, 1.0, 12.0, 3.0), rect(1.0, -9.0, 3.0, -1.0), rect(1.0, 7.0, 3.0, 9.0)] {
            assert!(render(6, 5, &[far], 0xFF00_0000).iter().all(|&b| b == 0));
        }
        // Shapes poking in from the left, crossing the right border and spanning the tile,
        // against a reference rendered on a wide canvas.
        let shapes = [
            vec![(-6.0, 0.5), (4.5, 2.5), (-3.0, 4.5)],
            vec![(2.5, 0.3), (11.0, 2.0), (3.5, 4.8)],
            vec![(-4.0, -3.0), (9.0, 2.5), (-2.0, 9.0)],
            rect(3.5, 1.25, 40.0, 3.5),
            rect(-40.0, 1.25, 2.5, 3.5),
        ];
        for shape in shapes {
            let clipped = render(6, 5, std::slice::from_ref(&shape), 0xFF00_0000);
            let shifted: Vec<(f32, f32)> = shape.iter().map(|p| (p.0 + 50.0, p.1 + 10.0)).collect();
            let wide = render(100, 25, &[shifted], 0xFF00_0000);
            for y in 0..5 {
                for x in 0..6 {
                    let (got, want) = (alpha(&clipped, 6, x, y), alpha(&wide, 100, x + 50, y + 10));
                    assert!((i32::from(got) - i32::from(want)).abs() <= 1, "{shape:?} pixel {x},{y}: {got} vs {want}");
                }
            }
        }
        // Non-finite input is dropped and must not poison later contours or tiles.
        let poisoned = render(6, 5, &[vec![(1.0, 1.0), (f32::NAN, 2.0), (3.0, f32::INFINITY)], rect(1.0, 1.0, 2.0, 2.0)], 0xFF00_0000);
        assert_eq!(poisoned, render(6, 5, &[rect(1.0, 1.0, 2.0, 2.0)], 0xFF00_0000));
        assert!(render(6, 5, &[], 0xFF00_0000).iter().all(|&b| b == 0));
    }

    #[test]
    fn a_shape_that_ends_on_a_cell_border_is_whole_beyond_the_tile() {
        // Upright bars that leave the tile above, below, or on both sides.
        for right in 5..=16 {
            let right = right as f32 / 2.0;
            for (top, bottom) in [(-3.0, 9.0), (-3.0, 5.0), (2.0, 9.0), (2.0, 5.0)] {
                let bar = render(8, 6, &[rect(1.0, top, right, bottom)], 0xFF00_0000);
                for (x, y) in (0..8).flat_map(|x| (0..6).map(move |y| (x, y))) {
                    let across = (right.min(x as f32 + 1.0) - (x as f32).max(1.0)).max(0.0);
                    let want = if (y as f32) >= top && (y as f32) < bottom { across * 255.0 } else { 0.0 };
                    let got = f32::from(alpha(&bar, 8, x, y));
                    assert!((got - want).abs() <= 1.0, "right {right}, {top}..{bottom}: {got} at {x} {y}, not {want}");
                }
            }
        }
    }

    #[test]
    fn source_over_blending_and_buffer_reuse() {
        let mut pixels = vec![0u8; 4 * 4 * 4];
        let mut raster = Rasterizer::new(4, 4);
        raster.contour(rect(0.0, 0.0, 4.0, 4.0).into_iter());
        raster.fill(&mut pixels, 0xFF00_00FF);
        raster.contour(rect(0.0, 0.0, 2.0, 4.0).into_iter());
        raster.fill(&mut pixels, 0x80FF_0000);
        assert_eq!(&pixels[..4], &[128, 0, 127, 255], "half red over opaque blue");
        assert_eq!(&pixels[12..16], &[0, 0, 255, 255]);
        // A rasteriser dropped with pending coverage must not leak it into the next tile.
        raster.contour(rect(0.0, 0.0, 4.0, 4.0).into_iter());
        drop(raster);
        assert!(render(4, 4, &[], 0xFFFF_FFFF).iter().all(|&b| b == 0));
        // Differently sized tiles on the same thread share the parked buffers.
        let small = render(3, 3, &[rect(1.0, 1.0, 2.0, 2.0)], 0xFFFF_FFFF);
        assert_eq!(small.iter().filter(|&&b| b != 0).count(), 4);
        let large = render(64, 64, &[rect(10.0, 10.0, 20.0, 20.0)], 0xFFFF_FFFF);
        assert_eq!(large.iter().filter(|&&b| b != 0).count(), 400);
        let small = render(5, 3, &[rect(1.0, 1.0, 2.0, 2.0)], 0xFFFF_FFFF);
        assert_eq!(small.iter().filter(|&&b| b != 0).count(), 4);
    }
}
