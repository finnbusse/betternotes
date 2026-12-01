//! Anti-aliased polygon rasteriser with exact area coverage.
//!
//! Each contour is scan-converted with the classic signed-area accumulation scheme: every edge
//! adds, per cell row it crosses, the area it covers to the cells it touches and its remaining
//! "cover" to the next cell; a prefix sum along the row then yields the exact fraction of every
//! cell inside the contour. Cost is linear in the number of edge/row crossings plus the swept
//! cells, with no sorting, and edges get full 8-bit coverage precision in both directions.
//! The accumulator is 16.16 fixed point: every edge contributes exactly the same total to a row
//! no matter how it is split between cells, and the sweep is a plain integer prefix sum.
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
//! Sweeps are limited to the cells a contour actually touched, so the work is proportional to
//! the inked area rather than to the tile size.
//!
//! Pixels are premultiplied RGBA8888; filling is source-over.

use std::cell::RefCell;

/// Coverage cells per pixel in each direction.
const SUBCELLS: usize = 2;
/// Largest grid (in cells) whose buffers are kept per thread between renders; bigger ones, as
/// needed for whole-page renders, are released again.
const MAX_PARKED_CELLS: usize = 1 << 22;
/// Accumulator value of a fully covered cell.
const ONE: i32 = 1 << 16;

/// Converts an area fraction to accumulator units.
#[inline]
fn fixed(v: f32) -> i32 {
    (v * ONE as f32) as i32
}

/// Working memory of a rasteriser. All buffers are in their neutral state between contours
/// (`acc`, row extents) and between fills (`cover`, fill extents), which is what allows reuse.
#[derive(Default)]
struct Buffers {
    /// Signed-area accumulator in units of `1 / ONE`, `stride * height` cells.
    acc: Vec<i32>,
    /// Union coverage of the contours added since the last fill, `width * height` cells.
    cover: Vec<u8>,
    /// Per row: first and last accumulator cell touched by the current contour.
    row_lo: Vec<u32>,
    row_hi: Vec<u32>,
    /// Per row: cell range `[lo, hi)` with coverage since the last fill.
    fill_lo: Vec<u32>,
    fill_hi: Vec<u32>,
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

/// Coverage rasteriser for one tile. Usage: [`Rasterizer::contour`] for every contour of a
/// shape, then [`Rasterizer::fill`]; repeat for the next shape.
pub struct Rasterizer {
    /// Size of the coverage grid in cells (`SUBCELLS` per pixel in each direction).
    width: usize,
    height: usize,
    /// Accumulator cells per row: the grid width plus two guard cells that absorb writes at
    /// the right edge.
    stride: usize,
    buffers: Buffers,
    /// Cell rows `[lo, hi)` with coverage since the last fill.
    fill_rows: (usize, usize),
    /// True while a contour is being accumulated (the accumulator is not neutral).
    busy: bool,
}

impl Rasterizer {
    /// Creates a rasteriser for a tile of `width` x `height` pixels.
    pub fn new(width: usize, height: usize) -> Rasterizer {
        let (width, height) = (width * SUBCELLS, height * SUBCELLS);
        let stride = width + 2;
        let mut buffers = SCRATCH.with(|scratch| std::mem::take(&mut *scratch.borrow_mut()));
        if buffers.acc.len() < stride * height {
            buffers.acc.resize(stride * height, 0);
        }
        if buffers.cover.len() < width * height {
            buffers.cover.resize(width * height, 0);
        }
        if buffers.row_lo.len() < height {
            buffers.row_lo.resize(height, u32::MAX);
            buffers.row_hi.resize(height, 0);
            buffers.fill_lo.resize(height, u32::MAX);
            buffers.fill_hi.resize(height, 0);
        }
        Rasterizer { width, height, stride, buffers, fill_rows: (usize::MAX, 0), busy: false }
    }

    /// True when nothing has been added since the last [`Rasterizer::fill`].
    pub fn is_empty(&self) -> bool {
        self.fill_rows.0 >= self.fill_rows.1
    }

    /// Adds a closed contour given in device pixels to the pending coverage.
    pub fn contour(&mut self, points: impl Iterator<Item = (f32, f32)>) {
        let to_grid = |p: (f32, f32)| (p.0 * SUBCELLS as f32, p.1 * SUBCELLS as f32);
        let mut points = points.map(to_grid);
        let Some(first) = points.next() else {
            return;
        };
        self.busy = true;
        let (mut min, mut max) = (first, first);
        let mut prev = first;
        for p in points {
            min = (min.0.min(p.0), min.1.min(p.1));
            max = (max.0.max(p.0), max.1.max(p.1));
            self.edge(prev, p);
            prev = p;
        }
        self.edge(prev, first);

        let (w, h) = (self.width as f32, self.height as f32);
        if !(min.0.is_finite() && min.1.is_finite() && max.0.is_finite() && max.1.is_finite()) {
            // Edges with non-finite coordinates were skipped, so the winding is not closed.
            // Drop the contour instead of smearing it across the tile.
            self.buffers.acc[..self.stride * self.height].fill(0);
            self.buffers.row_lo[..self.height].fill(u32::MAX);
            self.buffers.row_hi[..self.height].fill(0);
        } else if max.1 > 0.0 && min.1 < h && min.0 < w {
            let rows = (min.1.max(0.0) as usize, ceil_index(max.1.min(h)).min(self.height));
            self.sweep(rows, max.0 >= w);
        }
        self.busy = false;
    }

    /// Converts the accumulated contour into coverage, merges it into the coverage plane and
    /// resets the accumulator. `open_right` tells that the contour continues beyond the right
    /// tile border, so its coverage does not return to zero inside the tile.
    fn sweep(&mut self, rows: (usize, usize), open_right: bool) {
        let Buffers { acc, cover, row_lo, row_hi, fill_lo, fill_hi } = &mut self.buffers;
        for y in rows.0..rows.1 {
            let (lo, hi) = (row_lo[y] as usize, row_hi[y] as usize);
            if lo > hi {
                continue; // no edge crossed this row inside or left of the tile
            }
            row_lo[y] = u32::MAX;
            row_hi[y] = 0;
            let cells = &mut acc[y * self.stride..(y + 1) * self.stride];
            let end = if open_right { self.width } else { (hi + 1).min(self.width) };
            if lo < end {
                let covered = &mut cover[y * self.width + lo..y * self.width + end];
                let mut sum = 0i32;
                for (cell, covered) in cells[lo..end].iter().zip(covered) {
                    sum = sum.wrapping_add(*cell);
                    let c = ((sum.unsigned_abs().min(ONE as u32) * 255 + (ONE as u32 >> 1)) >> 16) as u8;
                    *covered = (*covered).max(c);
                }
                fill_lo[y] = fill_lo[y].min(lo as u32);
                fill_hi[y] = fill_hi[y].max(end as u32);
                self.fill_rows = (self.fill_rows.0.min(y), self.fill_rows.1.max(y + 1));
            }
            cells[lo..=hi].fill(0);
        }
    }

    /// Accumulates one edge.
    #[inline]
    fn edge(&mut self, a: (f32, f32), b: (f32, f32)) {
        if a.1 == b.1 {
            return;
        }
        let (dir, (mut xa, mut ya), (mut xb, mut yb)) = if a.1 < b.1 { (1.0, a, b) } else { (-1.0, b, a) };
        let (w, h) = (self.width as f32, self.height as f32);
        // The common case: the edge lies inside the tile. NaN fails these comparisons.
        if ya >= 0.0 && yb <= h && xa >= 0.0 && xa <= w && xb >= 0.0 && xb <= w {
            self.span(xa, ya, xb, yb, dir);
            return;
        }
        if !(xa.is_finite() && ya.is_finite() && xb.is_finite() && yb.is_finite()) || yb <= 0.0 || ya >= h {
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
        self.clipped(xa, ya, xb, yb, dir);
    }

    /// Accumulates an edge with `ya < yb` inside the row range, clipping it horizontally: parts
    /// left of the tile still count with their full cover at column 0, parts right of it do
    /// not influence any cell.
    fn clipped(&mut self, xa: f32, ya: f32, xb: f32, yb: f32, dir: f32) {
        let w = self.width as f32;
        let (lo, hi) = if xa < xb { (xa, xb) } else { (xb, xa) };
        if hi <= 0.0 {
            self.span(0.0, ya, 0.0, yb, dir);
        } else if lo >= w {
            // nothing to do
        } else if lo < 0.0 {
            let ym = (ya + (yb - ya) * (-xa / (xb - xa))).clamp(ya, yb);
            if xa < 0.0 {
                self.span(0.0, ya, 0.0, ym, dir);
                self.clipped(0.0, ym, xb, yb, dir);
            } else {
                self.clipped(xa, ya, 0.0, ym, dir);
                self.span(0.0, ym, 0.0, yb, dir);
            }
        } else if hi > w {
            let ym = (ya + (yb - ya) * ((w - xa) / (xb - xa))).clamp(ya, yb);
            if xa > w {
                self.span(w, ym, xb, yb, dir);
            } else {
                self.span(xa, ya, w, ym, dir);
            }
        } else {
            self.span(xa, ya, xb, yb, dir);
        }
    }

    /// Accumulates an edge that lies completely inside the grid.
    #[inline]
    fn span(&mut self, xa: f32, ya: f32, xb: f32, yb: f32, dir: f32) {
        if yb <= ya {
            return;
        }
        let row0 = ya as usize;
        let row1 = ceil_index(yb).min(self.height);
        if row1 == row0 + 1 {
            // Many edges of a stroke outline are shorter than a cell.
            self.row(row0, xa, xb, (yb - ya) * dir);
            return;
        }
        let w = self.width as f32;
        let dxdy = (xb - xa) / (yb - ya);
        for row in row0..row1 {
            let top = (row as f32).max(ya);
            let bottom = ((row + 1) as f32).min(yb);
            // Evaluated per row (not incrementally) so long edges do not drift.
            let x_top = (xa + (top - ya) * dxdy).clamp(0.0, w);
            let x_bottom = (xa + (bottom - ya) * dxdy).clamp(0.0, w);
            self.row(row, x_top, x_bottom, (bottom - top) * dir);
        }
    }

    /// Accumulates the part of an edge inside one cell row: it enters at `x_top`, leaves at
    /// `x_bottom` and has the signed height `d`.
    #[inline]
    fn row(&mut self, row: usize, x_top: f32, x_bottom: f32, d: f32) {
        let (x0, x1) = if x_top < x_bottom { (x_top, x_bottom) } else { (x_bottom, x_top) };
        let x0i = x0 as usize;
        let x0_floor = x0i as f32;
        let x1i = ceil_index(x1);
        // Cells x0i..=last are written below.
        let last = x1i.max(x0i + 1);
        let cells = &mut self.buffers.acc[row * self.stride + x0i..=row * self.stride + last];
        // The cells of a row always receive exactly `total` in sum, so the winding of a closed
        // contour cancels no matter how the individual shares are rounded.
        let total = fixed(d);
        if x1i <= x0i + 1 {
            // The edge stays within one cell column.
            let mid = 0.5 * (x_top + x_bottom) - x0_floor;
            let next = fixed(d * mid);
            cells[0] += total - next;
            cells[1] += next;
        } else {
            let s = 1.0 / (x1 - x0);
            let x0f = x0 - x0_floor;
            let a0 = 0.5 * s * (1.0 - x0f) * (1.0 - x0f);
            let x1f = x1 - x1i as f32 + 1.0;
            let am = 0.5 * s * x1f * x1f;
            let n = x1i - x0i;
            let (first, end) = (fixed(d * a0), fixed(d * am));
            let mut rest = total - first - end;
            cells[0] += first;
            cells[n] += end;
            if n > 2 {
                let second = fixed(d * (s * (1.5 - x0f) - a0));
                let step = fixed(d * s);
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
        let alpha = argb >> 24;
        let source = [
            div255(((argb >> 16) & 0xFF) * alpha),
            div255(((argb >> 8) & 0xFF) * alpha),
            div255((argb & 0xFF) * alpha),
            alpha,
        ];
        let opaque = [source[0] as u8, source[1] as u8, source[2] as u8, 0xFF];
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
            for ((upper, lower), pixel) in cells.zip(pixels) {
                let sum = u32::from(upper[0]) + u32::from(upper[1]) + u32::from(lower[0]) + u32::from(lower[1]);
                if sum == 0 {
                    continue;
                }
                upper.fill(0);
                lower.fill(0);
                let c = (sum + 2) / 4;
                if c == 255 && alpha == 255 {
                    pixel.copy_from_slice(&opaque);
                } else {
                    let keep = 255 - div255(alpha * c);
                    for (channel, value) in pixel.iter_mut().zip(source) {
                        *channel = (div255(value * c) + div255(u32::from(*channel) * keep)) as u8;
                    }
                }
            }
        }
        self.fill_rows = (usize::MAX, 0);
    }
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
                if parked.acc.len() < buffers.acc.len() {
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
