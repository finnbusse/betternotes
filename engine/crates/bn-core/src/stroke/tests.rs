//! Tests of the complete stroke geometry pipeline.

use super::*;
use crate::geom::{dist_sq_point_segment, vec2, Rect, Vec2};
use crate::model::{Brush, Sample, Stroke, StrokeData};
use crate::render::{fill_contours, Viewport};
use crate::testutil::{curve, draw, glyph, handwriting, line_samples, stroke_data, Rng};

const FREEHAND: [Brush; 4] = [Brush::Fountain, Brush::Ballpoint, Brush::Felt, Brush::Highlighter];

fn style(brush: Brush, width: f32) -> StrokeStyle {
    StrokeStyle { brush, width, sensitivity: 1.0, flags: 0 }
}

fn build(brush: Brush, width: f32, samples: &[Sample]) -> Contours {
    build_contours(&stroke_data(1, brush, width, samples.to_vec()))
}

fn assert_orientation(contours: &Contours) {
    for i in 0..contours.len() {
        assert!(contours.signed_area(i) < 0.0, "contour {i} of {} is reversed or degenerate", contours.len());
    }
}

/// Alpha channel of the contours rasterised over `area` at `scale` px/pt.
fn coverage(contours: &Contours, area: Rect, scale: f32) -> (Vec<u8>, usize, usize) {
    let (w, h) = ((area.width() * scale).ceil() as usize, (area.height() * scale).ceil() as usize);
    let viewport = Viewport { origin: vec2(area.l, area.t), scale, width: w as u32, height: h as u32 };
    let mut rgba = vec![0u8; w * h * 4];
    fill_contours(contours, 0xFF00_0000, &viewport, &mut rgba).expect("render");
    (rgba.chunks_exact(4).map(|px| px[3]).collect(), w, h)
}

/// Checks that the rasterised contours cover exactly the points within `radius` of `path`
/// (up to `slack` pt): no holes inside, no ink outside.
fn assert_covers_tube(contours: &Contours, path: &[Vec2], radius: f32, slack: f32) {
    let area = Rect::from_points(path.iter().copied()).inflate(radius + 1.0);
    let scale = 6.0;
    let (alpha, w, h) = coverage(contours, area, scale);
    let (mut holes, mut spills) = (0, 0);
    for y in 0..h {
        for x in 0..w {
            let p = vec2(area.l + (x as f32 + 0.5) / scale, area.t + (y as f32 + 0.5) / scale);
            let d = path.windows(2).map(|s| dist_sq_point_segment(p, s[0], s[1])).fold(f32::INFINITY, f32::min).sqrt();
            let a = alpha[y * w + x];
            if d < radius - slack && a != 255 {
                holes += 1;
            }
            if d > radius + slack && a != 0 {
                spills += 1;
            }
        }
    }
    assert_eq!((holes, spills), (0, 0), "holes / spills in a {w}x{h} raster");
}

#[test]
fn incremental_geometry_is_stable_and_equals_committed_geometry() {
    let mut rng = Rng(42);
    for brush in FREEHAND {
        for round in 0..6 {
            let width = [0.6, 1.4, 3.0, 7.0, 1.0, 2.2][round];
            let mut samples = draw(&glyph(round as u32, vec2(40.0, 60.0), 9.0).0, 230.0, &mut rng);
            if round % 2 == 0 {
                // The pen rests at the end: these samples are decimated, the last one is kept.
                let last = *samples.last().expect("samples");
                samples.extend((1..5).map(|i| Sample { x: last.x + i as f32 / 256.0, dt_ms: last.dt_ms + i as f32, ..last }));
            }
            let mut builder = StrokeBuilder::new(style(brush, width));
            let mut previous = Contours::new();
            let mut fed = 0;
            while fed < samples.len() {
                let batch = (1 + (rng.unit() * 8.0) as usize).min(samples.len() - fed);
                for sample in &samples[fed..fed + batch] {
                    builder.add(*sample);
                }
                fed += batch;
                // Predicted samples must only influence the tail.
                let predicted: Vec<Sample> = samples[fed..(fed + 3).min(samples.len())].to_vec();
                let tail = builder.tail(&predicted);
                assert_orientation(&tail);
                let frozen = builder.frozen();
                assert!(frozen.len() >= previous.len());
                for i in 0..previous.len() {
                    assert_eq!(frozen.contour(i), previous.contour(i), "frozen contour {i} changed");
                }
                previous = frozen.clone();
            }
            let wet = builder.outline();
            assert_orientation(&wet);
            let committed = build(brush, width, &builder.samples());
            assert_eq!(wet, committed, "{brush:?} round {round}: wet and committed geometry differ");
            assert!(builder.frozen().len() > 0 || samples.len() < 40, "{brush:?}: long strokes must freeze");
        }
    }
}

#[test]
fn tail_stays_short_on_long_strokes() {
    let path = curve(|t| vec2(20.0 + 400.0 * t, 50.0 + 30.0 * (t * 40.0).sin()), 1.0);
    for brush in FREEHAND {
        let samples = draw(&path, 400.0, &mut Rng(7));
        let mut builder = StrokeBuilder::new(style(brush, 2.0));
        let mut max_tail = 0;
        for sample in &samples {
            builder.add(*sample);
            max_tail = max_tail.max(builder.tail(&[]).vertex_count());
        }
        assert!(max_tail < 260, "{brush:?}: tail grew to {max_tail} vertices");
        assert!(builder.frozen().vertex_count() > 4 * max_tail, "{brush:?}: most of the stroke must be frozen");
    }
}

#[test]
fn tight_curls_have_no_holes() {
    // A spiral whose turn radius shrinks far below the half width, then a sharp zigzag.
    let spiral = curve(|t| vec2(30.0, 30.0) + vec2(6.0 - 0.28 * t, 0.0).rotated(t * 1.6), 20.0);
    let mut path = spiral.clone();
    let end = *path.last().expect("path");
    for (i, corner) in [vec2(14.0, -9.0), vec2(1.0, 6.0), vec2(15.0, 3.0), vec2(2.0, 12.0)].iter().enumerate() {
        let from = *path.last().expect("path");
        let to = end + *corner;
        path.extend((1..=40).map(|k| from.lerp(to, k as f32 / 40.0)));
        assert!(i < 4);
    }
    let samples: Vec<Sample> = path.iter().filter_map(|p| Sample::quantized(p.x, p.y, 0.5, 0.0, 0.0)).collect();
    let dense: Vec<Vec2> = samples.iter().map(Sample::pos).collect();

    // Ballpoint without pressure response has the constant radius width/2.
    let mut builder = StrokeBuilder::new(StrokeStyle { brush: Brush::Ballpoint, width: 6.0, sensitivity: 0.0, flags: 0 });
    for sample in &samples {
        builder.add(*sample);
    }
    let outline = builder.outline();
    assert_orientation(&outline);
    assert_covers_tube(&outline, &dense, 3.0, 0.45);

    // The polyline (shape) pipeline follows its vertices exactly.
    let polyline = polyline_contours(&dense, 3.0, CapStyle::Round);
    assert_orientation(&polyline);
    assert_covers_tube(&polyline, &dense, 3.0, 0.2);

    // Fat highlighter over the same path: chisel caps, still no holes away from the ends.
    let highlighter = build(Brush::Highlighter, 9.0, &samples);
    assert_orientation(&highlighter);
    let (alpha, w, h) = coverage(&highlighter, Rect::from_points(dense.iter().copied()).inflate(5.5), 6.0);
    let area = Rect::from_points(dense.iter().copied()).inflate(5.5);
    for y in 0..h {
        for x in 0..w {
            let p = vec2(area.l + (x as f32 + 0.5) / 6.0, area.t + (y as f32 + 0.5) / 6.0);
            let d = dense.windows(2).map(|s| dist_sq_point_segment(p, s[0], s[1])).fold(f32::INFINITY, f32::min).sqrt();
            let near_end = p.distance(dense[0]) < 6.0 || p.distance(dense[dense.len() - 1]) < 6.0;
            assert!(d > 3.9 || near_end || alpha[y * w + x] == 255, "hole at {p:?}");
        }
    }
}

#[test]
fn a_tap_is_a_dot() {
    for brush in FREEHAND {
        let width = 3.0;
        let tap = [Sample::quantized(50.0, 50.0, 0.4, 0.0, 0.0).expect("finite")];
        let contours = build(brush, width, &tap);
        assert_eq!(contours.len(), 1, "{brush:?}");
        assert_orientation(&contours);
        let area = contours.signed_area(0).abs();
        let min_area = std::f32::consts::PI * (0.6 * width * 0.5f32).powi(2) * 0.95;
        assert!(area >= min_area && area < 4.0 * width * width, "{brush:?}: dot area {area}");
        let bounds = contours.contour_bounds(0);
        assert!((bounds.center() - vec2(50.0, 50.0)).length() < 0.05);

        // A pen that rests and presses harder makes the blot grow (pressure sensitive brushes).
        let press: Vec<Sample> =
            (0..12).filter_map(|i| Sample::quantized(50.0, 50.0, 0.1 + 0.08 * i as f32, 0.0, i as f32 * 4.0)).collect();
        let grown = build(brush, width, &press);
        assert_orientation(&grown);
        let grown_area = Outline::new(grown).bounds;
        if brush == Brush::Fountain {
            assert!(grown_area.width() > bounds.width() * 1.2, "{grown_area:?} vs {bounds:?}");
        }
    }
    assert!(build(Brush::Fountain, 2.0, &[]).is_empty());
}

/// Largest distance of an outline vertex from the x axis among vertices with `x` in the range.
fn half_thickness(contours: &Contours, x_range: (f32, f32)) -> f32 {
    contours
        .iter()
        .flat_map(|c| c.chunks_exact(2))
        .filter(|p| p[0] >= x_range.0 && p[0] <= x_range.1)
        .map(|p| p[1].abs())
        .fold(0.0, f32::max)
}

#[test]
fn brush_characters() {
    let line = line_samples(vec2(0.0, 0.0), vec2(80.0, 0.0), 0.5);
    let width = 4.0;

    let ballpoint = build(Brush::Ballpoint, width, &line);
    assert!((half_thickness(&ballpoint, (30.0, 50.0)) - 2.0).abs() < 0.05);
    assert!((half_thickness(&ballpoint, (0.0, 1.0)) - 2.0).abs() < 0.1, "no taper");
    let bounds = Outline::new(ballpoint).bounds;
    assert!((bounds.l + 2.0).abs() < 0.05 && (bounds.r - 82.0).abs() < 0.05, "round caps: {bounds:?}");

    let fountain = build(Brush::Fountain, width, &line);
    let (start, middle, end) =
        (half_thickness(&fountain, (-9.0, 0.5)), half_thickness(&fountain, (30.0, 50.0)), half_thickness(&fountain, (79.5, 99.0)));
    assert!(start < 0.6 * middle && end < 0.5 * middle, "tapered ends: {start} {middle} {end}");
    assert!(middle > 1.5 && middle < 2.3);

    let felt = build(Brush::Felt, width, &line);
    let (start, middle) = (half_thickness(&felt, (-9.0, 0.3)), half_thickness(&felt, (30.0, 50.0)));
    assert!((middle - 2.0).abs() < 0.05 && start < 0.9 * middle && start > 0.6 * middle, "soft ends: {start} {middle}");

    let highlighter = build(Brush::Highlighter, width, &line);
    let bounds = Outline::new(highlighter.clone()).bounds;
    assert!((bounds.l + 0.6).abs() < 0.05 && (bounds.r - 80.6).abs() < 0.05, "chisel caps: {bounds:?}");
    assert!((half_thickness(&highlighter, (-1.0, 81.0)) - 2.0).abs() < 0.01);

    // Pressure makes the fountain pen expressive, the ballpoint barely reacts.
    let pressed = |pressure: f32| -> Vec<Sample> { line.iter().map(|s| Sample { pressure, ..*s }).collect() };
    let thickness = |brush, p: f32| half_thickness(&build(brush, width, &pressed(p)), (30.0, 50.0));
    assert!(thickness(Brush::Fountain, 1.0) / thickness(Brush::Fountain, 0.05) > 3.0);
    let ratio = thickness(Brush::Ballpoint, 1.0) / thickness(Brush::Ballpoint, 0.0);
    assert!(ratio > 1.2 && ratio < 1.45, "{ratio}");
    assert_eq!(thickness(Brush::Highlighter, 1.0), thickness(Brush::Highlighter, 0.0));

    // Eraser cuts suppress the tapers.
    let cut = build_contours(&StrokeData {
        flags: crate::model::STROKE_CUT_START | crate::model::STROKE_CUT_END,
        ..stroke_data(1, Brush::Fountain, width, line.clone())
    });
    assert!(half_thickness(&cut, (-9.0, 0.5)) > 0.9 * middle);
}

#[test]
fn outlines_stay_within_conservative_bounds_and_vertex_counts_are_sane() {
    let mut rng = Rng(99);
    let strokes = handwriting(vec2(30.0, 100.0), 8.0, 60, &mut rng);
    for brush in FREEHAND {
        let (mut vertices, mut length) = (0usize, 0.0f32);
        for samples in &strokes {
            let stroke = Stroke::new(stroke_data(1, brush, 1.6, samples.clone()));
            let outline = stroke.outline();
            assert_orientation(&outline.contours);
            let (tight, loose) = (outline.bounds, stroke.bounds());
            assert!(
                tight.l >= loose.l && tight.t >= loose.t && tight.r <= loose.r && tight.b <= loose.b,
                "{brush:?}: {tight:?} exceeds {loose:?}"
            );
            vertices += outline.contours.vertex_count();
            length += samples.windows(2).map(|w| w[0].pos().distance(w[1].pos())).sum::<f32>();
        }
        let per_stroke = vertices / strokes.len();
        let per_pt = vertices as f32 / length;
        assert!(per_stroke < 420 && per_pt < 9.0, "{brush:?}: {per_stroke} vertices per stroke, {per_pt:.1} per pt");
    }
}

#[test]
#[ignore = "benchmark: cargo test -p bn-core --release -- --ignored --nocapture bench"]
fn bench_stroke_add() {
    let path = curve(|t| vec2(20.0 + 500.0 * t, 80.0 + 40.0 * (t * 50.0).sin()), 1.0);
    let samples = draw(&path, 500.0, &mut Rng(3));
    for brush in FREEHAND {
        let rounds = 50;
        let start = std::time::Instant::now();
        let mut calls = 0u32;
        for _ in 0..rounds {
            let mut builder = StrokeBuilder::new(style(brush, 1.8));
            for batch in samples.chunks(4) {
                for sample in batch {
                    builder.add(*sample);
                }
                std::hint::black_box(builder.tail(&batch[..1]));
                calls += 1;
            }
        }
        let per_call = start.elapsed().as_secs_f64() * 1e6 / f64::from(calls);
        println!("strokeAdd {brush:?}: {per_call:.2} us per call of 4 samples ({} samples per stroke)", samples.len());
    }
}
