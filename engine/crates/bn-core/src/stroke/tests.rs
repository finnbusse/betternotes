//! Tests of the complete stroke geometry pipeline.

use super::*;
use crate::geom::{vec2, Rect, Vec2};
use crate::model::{Brush, Sample, Stroke, StrokeData};
use crate::render::{fill_contours, Viewport};
use crate::testutil::{curve, draw, glyph, handwriting, line_samples, stroke_data, Rng};

/// Slack of raster comparisons in pt: the half diagonal of a pixel at 6 px/pt plus the
/// geometric tolerance of joins.
const SLACK: f32 = 0.2;
const FREEHAND: [Brush; 5] = [Brush::Fountain, Brush::Ballpoint, Brush::Felt, Brush::Highlighter, Brush::Pencil];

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

/// Checks that the rasterised contours cover exactly the union of the discs along the
/// centreline `points` (position, radius; radii interpolated along segments), up to `slack`
/// pt: no holes inside, no ink outside. Holes are only looked for along `must_cover`, a
/// sub-range of `points`.
fn assert_covers_tube(what: &str, contours: &Contours, points: &[(Vec2, f32)], must_cover: std::ops::Range<usize>, slack: f32) {
    let max_radius = points.iter().map(|p| p.1).fold(0.0, f32::max);
    let area = Rect::from_points(points.iter().map(|p| p.0)).inflate(max_radius + 1.0);
    let scale = 6.0;
    let (alpha, w, h) = coverage(contours, area, scale);
    // Signed distance to the tube: negative inside.
    let depth = |p: Vec2, points: &[(Vec2, f32)]| -> f32 {
        let mut best = points.first().map_or(f32::INFINITY, |&(c, r)| p.distance(c) - r);
        for pair in points.windows(2) {
            for k in 0..=8 {
                let t = k as f32 / 8.0;
                let c = pair[0].0.lerp(pair[1].0, t);
                best = best.min(p.distance(c) - (pair[0].1 + (pair[1].1 - pair[0].1) * t));
            }
        }
        best
    };
    let (mut holes, mut spills) = (Vec::new(), Vec::new());
    for y in 0..h {
        for x in 0..w {
            let p = vec2(area.l + (x as f32 + 0.5) / scale, area.t + (y as f32 + 0.5) / scale);
            let a = alpha[y * w + x];
            if a == 255 {
                continue;
            }
            let hole_depth = depth(p, &points[must_cover.clone()]);
            if hole_depth < -slack {
                holes.push((p, hole_depth));
            }
            if a != 0 && depth(p, points) > slack {
                spills.push((p, depth(p, points)));
            }
        }
    }
    assert!(holes.is_empty() && spills.is_empty(), "{what}: holes {holes:?}, spills {spills:?}");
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
            assert!(!builder.frozen().is_empty() || samples.len() < 40, "{brush:?}: long strokes must freeze");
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
    let mut path = curve(|t| vec2(30.0, 30.0) + vec2(6.0 - 0.28 * t, 0.0).rotated(t * 1.6), 20.0);
    let end = *path.last().expect("path");
    for corner in [vec2(14.0, -9.0), vec2(1.0, 6.0), vec2(15.0, 3.0), vec2(2.0, 12.0)] {
        let from = *path.last().expect("path");
        path.extend((1..=40).map(|k| from.lerp(end + corner, k as f32 / 40.0)));
    }
    let samples = draw(&path, 150.0, &mut Rng(21));

    // Every brush, including the pressure and speed dependent ones: the fill must be exactly
    // the union of the discs along the centreline.
    for (brush, width) in [(Brush::Ballpoint, 6.0), (Brush::Fountain, 5.0), (Brush::Felt, 6.0), (Brush::Fountain, 1.5)] {
        let mut builder = StrokeBuilder::new(style(brush, width));
        for sample in &samples {
            builder.add(*sample);
        }
        let outline = builder.outline();
        assert_orientation(&outline);
        let centerline = builder.centerline();
        assert_covers_tube(&format!("{brush:?} {width}"), &outline, &centerline, 0..centerline.len(), SLACK);
    }

    // The polyline (shape) pipeline follows its vertices exactly.
    let dense: Vec<(Vec2, f32)> = path.iter().step_by(3).map(|&p| (p, 3.0)).collect();
    let vertices: Vec<Vec2> = dense.iter().map(|p| p.0).collect();
    let polyline = polyline_contours(&vertices, 3.0, CapStyle::Round);
    assert_orientation(&polyline);
    assert_covers_tube("polyline", &polyline, &dense, 0..dense.len(), SLACK);

    // Fat highlighter: chisel caps are smaller than the end discs, so holes are only looked
    // for away from the two ends.
    let mut builder = StrokeBuilder::new(style(Brush::Highlighter, 9.0));
    for sample in &samples {
        builder.add(*sample);
    }
    let centerline = builder.centerline();
    let mut travelled = vec![0.0f32];
    for pair in centerline.windows(2) {
        travelled.push(travelled[travelled.len() - 1] + pair[0].0.distance(pair[1].0));
    }
    let total = travelled[travelled.len() - 1];
    let first = travelled.iter().position(|&s| s > 10.0).expect("long stroke");
    let last = travelled.iter().rposition(|&s| s < total - 10.0).expect("long stroke");
    assert_orientation(&builder.outline());
    assert_covers_tube("highlighter", &builder.outline(), &centerline, first..last + 1, SLACK);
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

/// Half of the inked height of the column at `x`, measured on a raster (for strokes along
/// the x axis).
fn half_thickness(contours: &Contours, x: f32) -> f32 {
    let scale = 40.0;
    let (alpha, w, h) = coverage(contours, Rect { l: x - 0.01, t: -8.0, r: x + 0.01, b: 8.0 }, scale);
    assert_eq!(w, 1);
    (0..h).map(|y| f32::from(alpha[y])).sum::<f32>() / 255.0 / scale * 0.5
}

#[test]
fn brush_characters() {
    let line = line_samples(vec2(0.0, 0.0), vec2(80.0, 0.0), 0.5);
    let width = 4.0;

    let ballpoint = build(Brush::Ballpoint, width, &line);
    assert!((half_thickness(&ballpoint, 40.0) - 2.0).abs() < 0.03);
    assert!((half_thickness(&ballpoint, 0.0) - 2.0).abs() < 0.03, "no taper");
    let bounds = Outline::new(ballpoint).bounds;
    assert!((bounds.l + 2.0).abs() < 0.05 && (bounds.r - 82.0).abs() < 0.05, "round caps: {bounds:?}");

    let fountain = build(Brush::Fountain, width, &line);
    let (start, middle, end) = (half_thickness(&fountain, 0.2), half_thickness(&fountain, 40.0), half_thickness(&fountain, 79.8));
    assert!(start < 0.6 * middle && end < 0.5 * middle, "tapered ends: {start} {middle} {end}");
    assert!(start > 0.3 * middle && end > 0.2 * middle, "but no needles: {start} {middle} {end}");
    assert!(middle > 1.5 && middle < 2.3);

    let felt = build(Brush::Felt, width, &line);
    let (start, middle_felt) = (half_thickness(&felt, 0.1), half_thickness(&felt, 40.0));
    assert!((middle_felt - 2.0).abs() < 0.03, "{middle_felt}");
    assert!(start < 0.9 * middle_felt && start > 0.6 * middle_felt, "soft ends: {start} {middle_felt}");

    let highlighter = build(Brush::Highlighter, width, &line);
    let bounds = Outline::new(highlighter.clone()).bounds;
    assert!((bounds.l + 0.6).abs() < 0.05 && (bounds.r - 80.6).abs() < 0.05, "chisel caps: {bounds:?}");
    assert!((half_thickness(&highlighter, 40.0) - 2.0).abs() < 0.03);
    assert!(half_thickness(&highlighter, 80.4) > 1.7, "flat end");
    assert!(half_thickness(&Outline::new(build(Brush::Ballpoint, width, &line)).contours, 81.4) < 1.7, "round end");

    // Pressure makes the fountain pen expressive, the ballpoint barely reacts.
    let pressed = |pressure: f32| -> Vec<Sample> { line.iter().map(|s| Sample { pressure, ..*s }).collect() };
    let thickness = |brush, p: f32| half_thickness(&build(brush, width, &pressed(p)), 40.0);
    let (heavy, light) = (thickness(Brush::Fountain, 1.0), thickness(Brush::Fountain, 0.05));
    assert!(heavy / light > 3.0, "{heavy} vs {light}");
    let ratio = thickness(Brush::Ballpoint, 1.0) / thickness(Brush::Ballpoint, 0.0);
    assert!(ratio > 1.2 && ratio < 1.45, "{ratio}");
    assert_eq!(thickness(Brush::Highlighter, 1.0), thickness(Brush::Highlighter, 0.0));

    // The pencil lands and lifts softly, reacts mildly to pressure and strongly to tilt.
    let pencil = build(Brush::Pencil, width, &line);
    let (start, middle_pencil, end) = (half_thickness(&pencil, 0.2), half_thickness(&pencil, 40.0), half_thickness(&pencil, 79.8));
    assert!((middle_pencil - 2.0).abs() < 0.03, "{middle_pencil}");
    assert!(start > 0.55 * middle_pencil && start < 0.85 * middle_pencil, "soft start: {start} {middle_pencil}");
    assert!(end > 0.45 * middle_pencil && end < 0.8 * middle_pencil, "soft end: {end} {middle_pencil}");
    let ratio = thickness(Brush::Pencil, 1.0) / thickness(Brush::Pencil, 0.0);
    assert!(ratio > 1.55 && ratio < 1.75, "{ratio}");
    // The broadest point of the centreline: a flat pencil draws three times as broad, writing
    // postures do not broaden the line.
    let broadest = |tilt: f32| {
        let mut builder = StrokeBuilder::new(style(Brush::Pencil, width));
        line.iter().for_each(|s| builder.add(Sample { tilt, ..*s }));
        builder.centerline().iter().map(|point| point.1).fold(0.0, f32::max)
    };
    assert!((broadest(1.4) - 6.0).abs() < 0.02 && (broadest(0.6) - 2.0).abs() < 0.02, "{} {}", broadest(1.4), broadest(0.6));
    assert!(broadest(1.0) > 2.8 && broadest(1.0) < 5.0, "{}", broadest(1.0));

    // Eraser cuts suppress the tapers.
    let cut = build_contours(&StrokeData {
        flags: crate::model::STROKE_CUT_START | crate::model::STROKE_CUT_END,
        ..stroke_data(1, Brush::Fountain, width, line.clone())
    });
    assert!(half_thickness(&cut, 0.2) > 0.9 * middle && half_thickness(&cut, 79.8) > 0.9 * middle);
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
        println!("{brush:?}: {per_stroke} vertices per stroke, {per_pt:.1} per pt of stroke length");
        assert!(per_stroke < 300 && per_pt < 9.0, "{brush:?}: {per_stroke} vertices per stroke, {per_pt:.1} per pt");
    }
    // A firmly pressed pencil lying flat draws more than three times as broad; the bounds
    // allow for that.
    for samples in &strokes {
        let flat: Vec<Sample> = samples.iter().map(|s| Sample { pressure: 1.0, tilt: 1.5, ..*s }).collect();
        let stroke = Stroke::new(stroke_data(1, Brush::Pencil, 1.6, flat));
        let (tight, loose) = (stroke.outline().bounds, stroke.bounds());
        assert!(tight.l >= loose.l && tight.t >= loose.t && tight.r <= loose.r && tight.b <= loose.b, "flat pencil: {tight:?} exceeds {loose:?}");
        assert!(tight.width() > loose.width() - 2.0 * 4.2 * 0.8 - 0.1, "and are not wasteful: {tight:?} in {loose:?}");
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
