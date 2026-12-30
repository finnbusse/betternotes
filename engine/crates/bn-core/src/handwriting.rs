//! Grouping of pen strokes into lines of handwriting, for recognition ([`handwriting_lines`])
//! and for every feature that has to know what belongs to a line (`ink_lines`).
//!
//! Strokes are visited in writing (time) order. Each stroke joins the line whose vertical
//! band it overlaps best, provided it is horizontally near that line; otherwise it starts a
//! new line. The band of a line follows the centre and height of its body-sized strokes, so
//! ascenders, descenders, dots and commas do not blur neighbouring lines together. Lines are
//! then put into reading order: top to bottom, side-by-side lines left to right.

use crate::geom::Rect;
use crate::model::{kind, Stroke};
use crate::page::PageView;

/// A stroke overlapping a line's band by less than this share of the smaller height does not
/// belong to the line.
const MIN_OVERLAP: f32 = 0.4;
/// Largest horizontal gap between a stroke and its line, in line heights.
const MAX_GAP: f32 = 3.0;
/// Strokes lower than this share of the typical height are marks (dots, commas, dashes).
const MARK_HEIGHT: f32 = 0.4;

/// What was written near by: at most so far away, this many strokes of the last ones of the page, and
/// nothing that is higher (mm on the glass) than letters are.
const NEAR_MM: f32 = 25.0;
const NEAR_STROKES: usize = 6;
const LAST_ELEMENTS: usize = 64;
const HIGHEST_LETTER_MM: f32 = 18.0;

/// A line of handwriting found on a page.
#[derive(Clone, Debug, PartialEq)]
pub(crate) struct InkLine {
    /// Ids of its strokes in writing order.
    pub ids: Vec<u64>,
    /// Bounds of the centrelines of its strokes (the ink reaches half a stroke width further).
    pub bounds: Rect,
    /// Vertical centre of the line, averaged over its body-sized strokes.
    pub center: f32,
    /// Typical height of its strokes, averaged like [`InkLine::center`].
    pub height: f32,
}

impl InkLine {
    /// Top and bottom of the band the strokes of the line are measured against.
    fn band(&self) -> (f32, f32) {
        (self.center - 0.5 * self.height, self.center + 0.5 * self.height)
    }

    /// True when the bands of two lines overlap enough to stand in the same row (columns).
    fn same_row(&self, other: &InkLine) -> bool {
        let ((top, bottom), (other_top, other_bottom)) = (self.band(), other.band());
        bottom.min(other_bottom) - top.max(other_top) > 0.5 * self.height.min(other.height)
    }
}

/// Height (pt) of what was last written near `area`: that of the tallest of its strokes, 0 when there are only
/// drawings, `None` when there is nothing. `glass_mm_per_pt`: millimetres on the glass per point of the page.
pub(crate) fn written_near(view: &PageView, area: &Rect, glass_mm_per_pt: f32) -> Option<f32> {
    let around = area.inflate(NEAR_MM / glass_mm_per_pt);
    let last = view.elements.iter().rev().take(LAST_ELEMENTS).filter_map(|e| e.as_stroke());
    let height = |stroke: &Stroke| {
        let height = if stroke.is_handwriting() { stroke.path_bounds().height() } else { 0.0 };
        if height * glass_mm_per_pt <= HIGHEST_LETTER_MM { height } else { 0.0 }
    };
    last.filter(|s| s.kind_bit() == kind::STROKE && s.bounds().intersects(&around)).take(NEAR_STROKES).map(|s| height(s)).reduce(f32::max)
}

/// Groups the freehand pen strokes of the page that `keep` accepts into lines, in reading order.
pub(crate) fn ink_lines(view: &PageView, keep: impl Fn(&Stroke) -> bool) -> Vec<InkLine> {
    let mut strokes: Vec<(&Stroke, Rect)> = view
        .elements
        .iter()
        .filter_map(|e| e.as_stroke())
        .filter(|s| s.is_handwriting() && keep(s))
        .map(|s| (s, s.path_bounds()))
        .collect();
    strokes.sort_by_key(|(s, _)| (s.created_ms, s.id));

    // Typical body height: the median stroke height, floored so tiny marks cannot define it.
    let mut heights: Vec<f32> = strokes.iter().map(|(_, b)| b.height()).collect();
    heights.sort_by(f32::total_cmp);
    let typical = heights.get(heights.len() / 2).copied().unwrap_or(0.0).max(4.0);

    // The lines with the number of body-sized strokes their band is averaged over.
    let mut lines: Vec<(InkLine, u32)> = Vec::new();
    for &(stroke, bounds) in &strokes {
        let is_mark = bounds.height() < MARK_HEIGHT * typical;
        let center = bounds.center().y;
        let mut best: Option<(usize, f32)> = None;
        for (index, (line, _)) in lines.iter().enumerate() {
            let (top, bottom) = line.band();
            let fits = if is_mark {
                // Marks sit on, above or slightly below the band (i-dots, apostrophes, commas).
                center >= top - line.height && center <= bottom + 0.35 * line.height
            } else {
                let overlap = bounds.b.min(bottom) - bounds.t.max(top);
                overlap >= MIN_OVERLAP * bounds.height().min(line.height)
            };
            let gap = (bounds.l - line.bounds.r).max(line.bounds.l - bounds.r).max(0.0);
            if !fits || gap > MAX_GAP * line.height.max(typical) {
                continue;
            }
            // Prefer the vertically closest band; the most recent line wins ties.
            let distance = (center - line.center).abs() + 0.1 * gap;
            if best.is_none_or(|(_, d)| distance <= d) {
                best = Some((index, distance));
            }
        }
        match best {
            Some((index, _)) => {
                let (line, bodies) = &mut lines[index];
                line.ids.push(stroke.id);
                line.bounds.extend(&bounds);
                if !is_mark {
                    let n = *bodies as f32;
                    line.center = (line.center * n + center) / (n + 1.0);
                    line.height = (line.height * n + bounds.height()) / (n + 1.0);
                    *bodies += 1;
                }
            }
            None => {
                // A line started by a mark gets a provisional body-sized band.
                let height = if is_mark { typical } else { bounds.height() };
                lines.push((InkLine { ids: vec![stroke.id], bounds, center, height }, u32::from(!is_mark)));
            }
        }
    }
    in_reading_order(lines.into_iter().map(|(line, _)| line).collect())
}

/// Sorts lines into rows from top to bottom; lines sharing a row (columns) go left to right.
fn in_reading_order(mut lines: Vec<InkLine>) -> Vec<InkLine> {
    lines.sort_by(|a, b| a.center.total_cmp(&b.center));
    let by_left_edge = |a: &InkLine, b: &InkLine| a.bounds.l.total_cmp(&b.bounds.l);
    let mut row_start = 0;
    for i in 1..lines.len() {
        // The line before this one is still where the sort by height put it: only finished rows
        // have been rearranged.
        if !lines[i - 1].same_row(&lines[i]) {
            lines[row_start..i].sort_by(by_left_edge);
            row_start = i;
        }
    }
    lines[row_start..].sort_by(by_left_edge);
    lines
}

/// Groups the pen strokes of the page (or only the selected ones) into lines and encodes them
/// in the layout documented at `NativeEngine.handwritingLines`.
pub fn handwriting_lines(view: &PageView, selection_only: bool) -> Vec<u8> {
    let lines = ink_lines(view, |s| !selection_only || view.is_selected(s.id));
    let mut by_id: Vec<&Stroke> = view.elements.iter().filter_map(|e| e.as_stroke()).collect();
    by_id.sort_unstable_by_key(|s| s.id);
    let stroke = |id: &u64| by_id.binary_search_by_key(id, |s| s.id).ok().map(|i| by_id[i]);
    let mut out = Vec::new();
    out.extend_from_slice(&(lines.len() as u32).to_le_bytes());
    for line in &lines {
        for value in [line.bounds.l, line.bounds.t, line.bounds.r, line.bounds.b] {
            out.extend_from_slice(&value.to_le_bytes());
        }
        let strokes: Vec<&Stroke> = line.ids.iter().filter_map(stroke).collect();
        out.extend_from_slice(&(strokes.len() as u32).to_le_bytes());
        let start_ms = strokes.first().map_or(0, |s| s.created_ms);
        for stroke in strokes {
            out.extend_from_slice(&stroke.id.to_le_bytes());
            out.extend_from_slice(&(stroke.samples.len() as u32).to_le_bytes());
            let offset = stroke.created_ms.saturating_sub(start_ms).max(0) as f64;
            for sample in &stroke.samples {
                out.extend_from_slice(&sample.x.to_le_bytes());
                out.extend_from_slice(&sample.y.to_le_bytes());
                let t = (offset + f64::from(sample.dt_ms)).round().clamp(0.0, f64::from(u32::MAX)) as u32;
                out.extend_from_slice(&t.to_le_bytes());
            }
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::geom::vec2;
    use crate::model::{Brush, Sample, ShapeKind, ShapeMeta, StrokeData};
    use crate::page::Page;
    use crate::testutil::{bent, figure_data, handwriting, line_samples, open_page, smooth, stroke_data, Rng};

    /// Decoded stroke: id and `(x, y, tMs)` points.
    type DecodedStroke = (u64, Vec<(f32, f32, u32)>);

    struct Decoded {
        bounds: Rect,
        strokes: Vec<DecodedStroke>,
    }

    fn decode(bytes: &[u8]) -> Vec<Decoded> {
        let mut at = 0;
        let mut take = |n: usize| {
            let slice = &bytes[at..at + n];
            at += n;
            slice
        };
        let u32_of = |b: &[u8]| u32::from_le_bytes(b.try_into().expect("4 bytes"));
        let f32_of = |b: &[u8]| f32::from_le_bytes(b.try_into().expect("4 bytes"));
        let mut lines = Vec::new();
        for _ in 0..u32_of(take(4)) {
            let bounds = Rect { l: f32_of(take(4)), t: f32_of(take(4)), r: f32_of(take(4)), b: f32_of(take(4)) };
            let mut strokes = Vec::new();
            for _ in 0..u32_of(take(4)) {
                let id = u64::from_le_bytes(take(8).try_into().expect("8 bytes"));
                let n = u32_of(take(4));
                strokes.push((id, (0..n).map(|_| (f32_of(take(4)), f32_of(take(4)), u32_of(take(4)))).collect()));
            }
            lines.push(Decoded { bounds, strokes });
        }
        assert_eq!(at, bytes.len(), "trailing bytes");
        lines
    }

    fn add(page: &Page, mut make: impl FnMut(u64) -> StrokeData) -> u64 {
        page.add_stroke(|id| Stroke::new(make(id))).0
    }

    #[test]
    fn lines_come_out_in_reading_order_with_strokes_in_writing_order() {
        let page = open_page("hw-lines");
        let mut rng = Rng(8);
        let mut time = 1_000_000;
        let mut expected: Vec<Vec<u64>> = vec![Vec::new(); 3];
        // Written out of order: the middle line first, then the top one, then the bottom one.
        for line in [1usize, 0, 2] {
            for samples in handwriting(vec2(40.0, 100.0 + 30.0 * line as f32), 9.0, 14, &mut rng) {
                time += 700;
                expected[line].push(add(&page, |id| StrokeData { created_ms: time, ..stroke_data(id, Brush::Fountain, 1.2, samples.clone()) }));
            }
        }
        // A dot added to the top line after everything else, a highlighter and a shape.
        time += 5_000;
        let dot = Sample::quantized(60.0, 86.0, 0.5, 0.0, 0.0).expect("finite");
        let late_dot = add(&page, |id| StrokeData { created_ms: time, ..stroke_data(id, Brush::Fountain, 1.2, vec![dot]) });
        expected[0].push(late_dot);
        add(&page, |id| stroke_data(id, Brush::Highlighter, 12.0, line_samples(vec2(40.0, 100.0), vec2(300.0, 100.0), 2.0)));
        add(&page, |id| StrokeData {
            shape: Some(ShapeMeta { kind: ShapeKind::Line, points: vec![vec2(40.0, 135.0), vec2(300.0, 135.0)] }),
            ..stroke_data(id, Brush::Shape, 1.0, line_samples(vec2(40.0, 135.0), vec2(300.0, 135.0), 260.0))
        });
        // Figures of the size of letters, among them.
        let nodes = [vec2(100.0, 95.0), vec2(106.0, 90.0), vec2(112.0, 98.0)];
        for figure in [bent(&nodes, false), smooth(&nodes, true)] {
            add(&page, |id| figure_data(id, &figure));
        }

        let lines = decode(&handwriting_lines(&page.view(), false));
        let ids: Vec<Vec<u64>> = lines.iter().map(|l| l.strokes.iter().map(|s| s.0).collect()).collect();
        assert_eq!(ids, expected);
        for (i, line) in lines.iter().enumerate() {
            let y = 100.0 + 30.0 * i as f32;
            assert!(line.bounds.t > y - 22.0 && line.bounds.b < y + 6.0 && line.bounds.l >= 35.0, "line {i}: {:?}", line.bounds);
            // Times are relative to the first stroke of the line and never decrease per stroke.
            assert_eq!(line.strokes[0].1[0].2, 0);
            assert_eq!(line.strokes[1].1[0].2, 700);
            for (_, points) in &line.strokes {
                assert!(points.windows(2).all(|w| w[0].2 <= w[1].2));
            }
        }
        assert!(lines[0].strokes.last().expect("dot").1[0].2 > 5_000);

        // Selection only.
        page.select_ids(&expected[1][..3]);
        let lines = decode(&handwriting_lines(&page.view(), true));
        assert_eq!(lines.len(), 1);
        assert_eq!(lines[0].strokes.iter().map(|s| s.0).collect::<Vec<_>>(), expected[1][..3]);
        page.selection_clear();
        assert!(decode(&handwriting_lines(&page.view(), true)).is_empty());
        assert_eq!(handwriting_lines(&open_page("hw-empty").view(), false), 0u32.to_le_bytes());
    }

    #[test]
    fn columns_read_left_to_right() {
        let page = open_page("hw-columns");
        let mut rng = Rng(9);
        let mut time = 0;
        // The right column is written before the left one, slightly lower.
        for (x, y) in [(400.0, 103.0), (40.0, 100.0), (40.0, 160.0)] {
            for samples in handwriting(vec2(x, y), 9.0, 8, &mut rng) {
                time += 500;
                add(&page, |id| StrokeData { created_ms: time, ..stroke_data(id, Brush::Ballpoint, 1.0, samples.clone()) });
            }
        }
        let lines = decode(&handwriting_lines(&page.view(), false));
        assert_eq!(lines.len(), 3);
        assert!(lines[0].bounds.l < 60.0 && lines[0].bounds.b < 130.0, "top left first");
        assert!(lines[1].bounds.l > 380.0, "then the right column of the same row");
        assert!(lines[2].bounds.t > 130.0);
    }
}
