//! `handwriting_lines` is built on `ink_lines`; these tests hold it to the bytes it produced
//! before that, over many generated pages.

use std::sync::Arc;

use crate::geom::{vec2, Rect};
use crate::handwriting::{handwriting_lines, ink_lines, written_near};
use crate::model::{Brush, Sample, ShapeKind, ShapeMeta, Stroke, StrokeData, STROKE_POLYLINE};
use crate::page::{Page, PageView};
use crate::testutil::{handwriting, line_samples, open_page, stroke_data, Rng};

/// The grouping as it was in version 1.2, unchanged: the reference for the byte layout and for
/// every tie the algorithm breaks.
mod version_1_2 {
    use crate::geom::Rect;
    use crate::model::{kind, Sample, Stroke};
    use crate::page::PageView;

    const MIN_OVERLAP: f32 = 0.4;
    const MAX_GAP: f32 = 3.0;
    const MARK_HEIGHT: f32 = 0.4;

    struct Line<'a> {
        strokes: Vec<&'a Stroke>,
        bounds: Rect,
        /// Centre and height of the band, averaged over the body-sized strokes.
        center: f32,
        height: f32,
        bodies: u32,
    }

    impl Line<'_> {
        fn band(&self) -> (f32, f32) {
            (self.center - 0.5 * self.height, self.center + 0.5 * self.height)
        }
    }

    fn ink_bounds(stroke: &Stroke) -> Rect {
        Rect::from_points(stroke.samples.iter().map(Sample::pos))
    }

    pub fn handwriting_lines(view: &PageView, selection_only: bool) -> Vec<u8> {
        let mut strokes: Vec<(&Stroke, Rect)> = view
            .elements
            .iter()
            .filter_map(|e| e.as_stroke())
            .filter(|s| s.kind_bit() == kind::STROKE && !s.is_polyline() && !s.samples.is_empty())
            .filter(|s| !selection_only || view.is_selected(s.id))
            .map(|s| (s, ink_bounds(s)))
            .collect();
        strokes.sort_by_key(|(s, _)| (s.created_ms, s.id));

        // Typical body height: the median stroke height, floored so tiny marks cannot define it.
        let mut heights: Vec<f32> = strokes.iter().map(|(_, b)| b.height()).collect();
        heights.sort_by(f32::total_cmp);
        let typical = heights.get(heights.len() / 2).copied().unwrap_or(0.0).max(4.0);

        let mut lines: Vec<Line> = Vec::new();
        for &(stroke, bounds) in &strokes {
            let is_mark = bounds.height() < MARK_HEIGHT * typical;
            let center = bounds.center().y;
            let mut best: Option<(usize, f32)> = None;
            for (index, line) in lines.iter().enumerate() {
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
                    let line = &mut lines[index];
                    line.strokes.push(stroke);
                    line.bounds.extend(&bounds);
                    if !is_mark {
                        let n = line.bodies as f32;
                        line.center = (line.center * n + center) / (n + 1.0);
                        line.height = (line.height * n + bounds.height()) / (n + 1.0);
                        line.bodies += 1;
                    }
                }
                None => lines.push(Line {
                    strokes: vec![stroke],
                    bounds,
                    center,
                    // A line started by a mark gets a provisional body-sized band.
                    height: if is_mark { typical } else { bounds.height() },
                    bodies: u32::from(!is_mark),
                }),
            }
        }

        // Reading order: rows from top to bottom; lines sharing a row (columns) from left to right.
        lines.sort_by(|a, b| a.center.total_cmp(&b.center));
        let mut ordered: Vec<Line> = Vec::with_capacity(lines.len());
        let mut row_start = 0;
        for line in lines {
            let same_row = ordered[row_start..].last().is_some_and(|prev: &Line| {
                let (overlap, smaller) = (prev.band().1.min(line.band().1) - prev.band().0.max(line.band().0), prev.height.min(line.height));
                overlap > 0.5 * smaller
            });
            if !same_row {
                ordered[row_start..].sort_by(|a, b| a.bounds.l.total_cmp(&b.bounds.l));
                row_start = ordered.len();
            }
            ordered.push(line);
        }
        ordered[row_start..].sort_by(|a, b| a.bounds.l.total_cmp(&b.bounds.l));

        let mut out = Vec::new();
        out.extend_from_slice(&(ordered.len() as u32).to_le_bytes());
        for line in &ordered {
            for value in [line.bounds.l, line.bounds.t, line.bounds.r, line.bounds.b] {
                out.extend_from_slice(&value.to_le_bytes());
            }
            out.extend_from_slice(&(line.strokes.len() as u32).to_le_bytes());
            let start_ms = line.strokes.first().map_or(0, |s| s.created_ms);
            for stroke in &line.strokes {
                out.extend_from_slice(&stroke.id.to_le_bytes());
                out.extend_from_slice(&(stroke.samples.len() as u32).to_le_bytes());
                let offset = (stroke.created_ms - start_ms).max(0) as f64;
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
}

fn add(page: &Page, brush: Brush, created_ms: i64, samples: Vec<Sample>) -> u64 {
    page.add_stroke(|id| Stroke::new(StrokeData { created_ms, ..stroke_data(id, brush, 1.2, samples) })).0
}

fn assert_as_before(view: &PageView, what: &str) {
    for selection_only in [false, true] {
        let (now, before) = (handwriting_lines(view, selection_only), version_1_2::handwriting_lines(view, selection_only));
        assert!(now == before, "{what}, selection only {selection_only}: {} bytes instead of {}", now.len(), before.len());
    }
}

/// A page with some blocks of handwriting (columns, slanted and crowded lines), written in any
/// order, with marks, highlighters, shapes and pieces of shapes in between.
fn random_page(rng: &mut Rng) -> Arc<Page> {
    let page = open_page("hw-random");
    let mut time = 1_000_000;
    for _ in 0..1 + (rng.unit() * 5.0) as usize {
        let (x, y) = (rng.range(20.0, 500.0), rng.range(30.0, 700.0));
        let (size, pitch) = (rng.range(3.0, 16.0), rng.range(8.0, 40.0));
        for line in 0..1 + (rng.unit() * 6.0) as usize {
            for mut samples in handwriting(vec2(x + rng.range(-9.0, 9.0), y + pitch * line as f32), size, 1 + (rng.unit() * 12.0) as usize, rng) {
                // Equal and decreasing times (copies, imports) must not change the outcome either.
                time += [0, 0, 350, 900, -5_000, 60_000][(rng.unit() * 6.0) as usize];
                let brush = [Brush::Fountain, Brush::Ballpoint, Brush::Felt, Brush::Pencil, Brush::Highlighter][(rng.unit() * 5.0) as usize];
                if rng.unit() < 0.1 {
                    samples.truncate(1);
                }
                add(&page, brush, time, samples);
            }
        }
        let (a, b) = (vec2(x, y + rng.range(-20.0, 20.0)), vec2(x + rng.range(10.0, 300.0), y));
        page.add_stroke(|id| match (rng.unit() * 3.0) as u32 {
            0 => Stroke::new(StrokeData {
                shape: Some(ShapeMeta { kind: ShapeKind::Line, points: vec![a, b] }),
                ..stroke_data(id, Brush::Shape, 1.0, line_samples(a, b, 500.0))
            }),
            1 => Stroke::new(StrokeData { flags: STROKE_POLYLINE, ..stroke_data(id, Brush::Pencil, 1.0, line_samples(a, b, 500.0)) }),
            _ => Stroke::new(stroke_data(id, Brush::Ballpoint, 1.0, line_samples(a, b, 2.0))),
        });
    }
    page
}

#[test]
fn output_is_byte_identical_to_version_1_2() {
    let mut rng = Rng(1_234_567);
    let mut lines = 0;
    for round in 0..600 {
        let page = random_page(&mut rng);
        let ids: Vec<u64> = page.view().elements.iter().map(|e| e.id()).filter(|_| rng.unit() < 0.3).collect();
        page.select_ids(&ids);
        assert_as_before(&page.view(), &format!("page {round}"));
        lines += ink_lines(&page.view(), |_| true).len();
    }
    assert!(lines > 3_000, "the pages hold {lines} lines");
}

#[test]
fn ties_are_broken_as_in_version_1_2() {
    let mut rng = Rng(99);
    for round in 0..200 {
        // Strokes on a coarse grid: equal distances, equal left edges and equal times abound.
        let page = open_page("hw-ties");
        for _ in 0..40 {
            let mut step = |n: f32| (rng.unit() * n).floor();
            let from = vec2(8.0 * step(12.0), 8.0 * step(8.0));
            let to = from + vec2(0.0, 8.0 * (1.0 + step(3.0)));
            add(&page, Brush::Ballpoint, step(6.0) as i64, line_samples(from, to, 4.0));
        }
        assert_as_before(&page.view(), &format!("grid {round}"));
    }
}

#[test]
fn odd_pages_are_byte_identical_to_version_1_2() {
    let page = open_page("hw-odd");
    assert_as_before(&page.view(), "empty page");
    let dot = |x: f32, y: f32| vec![Sample::quantized(x, y, 0.5, 0.0, 0.0).expect("finite")];
    add(&page, Brush::Ballpoint, 5, dot(10.0, 10.0));
    assert_as_before(&page.view(), "one point");
    add(&page, Brush::Ballpoint, 5, dot(10.0, 10.0));
    add(&page, Brush::Ballpoint, 4, dot(1e30, -1e30));
    add(&page, Brush::Ballpoint, 4, line_samples(vec2(-4e6, 0.0), vec2(4e6, 4e6), 1e6));
    add(&page, Brush::Ballpoint, 3, Vec::new());
    page.select_all(crate::model::kind::ALL);
    assert_as_before(&page.view(), "far away and without samples");

    // Times at the ends of their range are no reason to panic.
    let page = open_page("hw-times");
    add(&page, Brush::Ballpoint, i64::MIN, line_samples(vec2(0.0, 0.0), vec2(9.0, 9.0), 1.0));
    add(&page, Brush::Ballpoint, i64::MAX, line_samples(vec2(9.0, 0.0), vec2(18.0, 9.0), 1.0));
    assert_eq!(ink_lines(&page.view(), |_| true).len(), 1);
    assert!(!handwriting_lines(&page.view(), false).is_empty());
}

#[test]
fn a_full_page_is_byte_identical_and_quick() {
    let page = open_page("hw-full");
    let mut rng = Rng(3);
    // 20,000 short strokes in 200 lines of 100, committed as one page.
    let strokes: Vec<Stroke> = (0..20_000u64)
        .map(|i| {
            let from = vec2(20.0 + 5.0 * (i % 100) as f32, 30.0 + 14.0 * (i / 100) as f32);
            let to = from + vec2(rng.range(0.0, 4.0), rng.range(2.0, 9.0));
            Stroke::new(StrokeData { created_ms: 100 * i as i64, ..stroke_data(i + 1, Brush::Ballpoint, 1.0, line_samples(from, to, 1.0)) })
        })
        .collect();
    page.mutate(|state| state.commit(strokes.into_iter().map(|s| Arc::new(crate::model::Element::Stroke(s))).collect()));
    let view = page.view();
    assert_eq!(ink_lines(&view, |_| true).len(), 200);
    assert_as_before(&view, "20,000 strokes");
}

#[test]
fn ink_lines_describe_the_lines() {
    let page = open_page("hw-describe");
    let mut rng = Rng(8);
    let mut expected: Vec<Vec<u64>> = vec![Vec::new(); 3];
    for (time, line) in [2usize, 0, 1].into_iter().enumerate() {
        for (i, samples) in handwriting(vec2(40.0, 100.0 + 30.0 * line as f32), 9.0, 12, &mut rng).into_iter().enumerate() {
            expected[line].push(add(&page, Brush::Fountain, 100_000 * time as i64 + 700 * i as i64, samples));
        }
    }
    let marker = add(&page, Brush::Highlighter, 0, line_samples(vec2(40.0, 95.0), vec2(200.0, 95.0), 2.0));
    let view = page.view();
    let lines = ink_lines(&view, |s| {
        assert_ne!(s.id, marker, "only handwriting is asked about");
        true
    });
    assert_eq!(lines.iter().map(|l| l.ids.clone()).collect::<Vec<_>>(), expected, "top to bottom, strokes in writing order");
    for (i, line) in lines.iter().enumerate() {
        let baseline = 100.0 + 30.0 * i as f32;
        let ink = line.ids.iter().fold(Rect::EMPTY, |acc, id| {
            let element = view.elements.iter().find(|e| e.id() == *id).expect("element");
            acc.union(&Rect::from_points(element.as_stroke().expect("stroke").samples.iter().map(Sample::pos)))
        });
        assert_eq!(line.bounds, ink);
        assert!((baseline - 12.0..baseline).contains(&line.center), "line {i}: centre {}", line.center);
        assert!((5.0..20.0).contains(&line.height), "line {i}: height {}", line.height);
    }
    // `keep` leaves strokes out before anything is grouped.
    let only_middle = ink_lines(&view, |s| expected[1].contains(&s.id));
    assert_eq!(only_middle.len(), 1);
    assert_eq!(only_middle[0].ids, expected[1]);
    assert!(ink_lines(&view, |_| false).is_empty());
}

#[test]
fn the_height_of_what_was_written_near_by() {
    let page = open_page("written-near");
    let glass = 25.4 / 72.0;
    let area = Rect::from_points([vec2(100.0, 100.0), vec2(140.0, 130.0)]);
    let near = || written_near(&page.view(), &area, glass);
    assert_eq!(near(), None);
    let add = |a: (f32, f32), b: (f32, f32), flags: u8| {
        page.add_stroke(|id| {
            let mut stroke = stroke_data(id, Brush::Fountain, 1.0, line_samples(vec2(a.0, a.1), vec2(b.0, b.1), 2.0));
            stroke.flags |= flags;
            Stroke::new(stroke)
        });
    };
    add((60.0, 100.0), (64.0, 112.0), 0);
    let height = near().expect("a letter beside it");
    assert!((height - 12.0).abs() < 0.1, "{height}");
    // Far away, and as large as a drawing: neither is a letter.
    add((500.0, 500.0), (500.0, 540.0), 0);
    add((90.0, 40.0), (90.0, 200.0), 0);
    assert_eq!(near(), Some(height));
    // A little lower ones beside it change nothing, and drawings push the letters into the past.
    add((70.0, 104.0), (70.0, 110.0), 0);
    assert_eq!(near(), Some(height));
    for i in 0..6 {
        add((100.0, 140.0 + i as f32), (130.0, 145.0), STROKE_POLYLINE);
    }
    assert_eq!(near(), Some(0.0));
}
