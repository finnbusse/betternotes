//! Pencil tests across the engine: wet/dry consistency, tone, grain continuity, erasers,
//! selection, shapes, handwriting, export, the visual test sheet and the pencil tile benchmark.

use crate::geom::{vec2, Affine, Rect, Vec2};
use crate::grain;
use crate::handwriting::handwriting_lines;
use crate::model::{kind, Brush, Sample, StrokeData};
use crate::page::{Page, Replay};
use crate::render::{export_outlines, fill_pencil_contours, render_selection, render_tile, Layer, Viewport, RENDER_SKIP_SELECTED};
use crate::render_tests::{fixture, parse_wire, time_ms, viewport, write_png, Fixture};
use crate::stroke::{pencil, Contours};
use crate::testutil::{curve, draw, hand, handwriting, line_samples, temp_dir, Rng};

/// Graphite on white paper.
const GRAPHITE: u32 = 0xFF26_2628;

/// Re-poses simulated handwriting: scales its pressure and sets its tilt.
fn posed(samples: &[Sample], pressure: f32, tilt: f32) -> Vec<Sample> {
    samples.iter().filter_map(|s| Sample::quantized(s.x, s.y, (s.pressure * pressure).clamp(0.0, 1.0), tilt, s.dt_ms)).collect()
}

/// A straight stroke from `a` to `b` with constant pressure and tilt and a little hand wobble
/// (the centreline stays within 0.65 pt of the straight line).
fn ruled(a: Vec2, b: Vec2, pressure: f32, tilt: f32, rng: &mut Rng) -> Vec<Sample> {
    let normal = (b - a).normalized().perp();
    let (bow, phase) = (rng.range(-0.5, 0.5), rng.range(0.0, 6.0));
    let path = curve(|t| a.lerp(b, t) + normal * (bow * (t * 3.1).sin() + 0.12 * (t * 23.0 + phase).sin()), 1.0);
    let hand = draw(&path, 260.0, rng);
    hand.iter().filter_map(|s| Sample::quantized(s.x, s.y, pressure, tilt, s.dt_ms)).collect()
}

fn flatten(samples: &[Sample]) -> Vec<f32> {
    samples.iter().flat_map(|s| [s.x, s.y, s.pressure, s.tilt, s.dt_ms]).collect()
}

/// Draws a stroke through the session API like the app does. Returns the element id, the wet
/// geometry (all frozen contours plus the last tail) and the colour the session reported
/// right before the pen went up.
fn draw_wet(f: &Fixture, brush: Brush, argb: u32, width: f32, samples: &[Sample]) -> (u64, Contours, u32) {
    let stroke = f.engine.stroke_begin(f.handle, brush as i32, argb, width, 1.0, 0, 1_000).expect("begin");
    let mut wet = Contours::new();
    let mut last_tail = Contours::new();
    for batch in samples.chunks(4) {
        let wire = f.engine.stroke_add(stroke, &flatten(batch), batch.len(), &[], 0).expect("add");
        let (reset, frozen, tail) = parse_wire(&wire);
        assert!(!reset);
        wet.extend_from(&frozen, 0);
        last_tail = tail;
    }
    wet.extend_from(&last_tail, 0);
    let colour = f.engine.stroke_color(stroke).expect("colour");
    let (id, dirty) = f.engine.stroke_end(stroke).expect("end");
    assert!(id != 0 && !dirty.is_empty());
    (id, wet, colour)
}

fn strokes(page: &Page) -> Vec<StrokeData> {
    page.view().elements.iter().filter_map(|e| e.as_stroke()).map(|s| s.data().clone()).collect()
}

/// Alpha (`0..=255`) of the tile pixels that show `area` of the page, row-major, and the
/// number of pixels per row.
fn alphas(pixels: &[u8], vp: &Viewport, area: Rect) -> (Vec<u8>, usize) {
    let column = |x: f32| ((x - vp.origin.x) * vp.scale).round() as usize;
    let row = |y: f32| ((y - vp.origin.y) * vp.scale).round() as usize;
    let (x0, x1) = (column(area.l), column(area.r));
    let mut out = Vec::with_capacity((x1 - x0) * (row(area.b) - row(area.t)));
    for y in row(area.t)..row(area.b) {
        let line = &pixels[y * vp.width as usize * 4..];
        out.extend((x0..x1).map(|x| line[x * 4 + 3]));
    }
    (out, x1 - x0)
}

/// Mean opacity (`0..=1`) of the tile pixels that show `area` of the page.
fn mean_alpha(pixels: &[u8], vp: &Viewport, area: Rect) -> f32 {
    let (values, _) = alphas(pixels, vp, area);
    values.iter().map(|&v| f32::from(v)).sum::<f32>() / (255.0 * values.len() as f32)
}

fn alpha_of(argb: u32) -> f32 {
    (argb >> 24) as f32 / 255.0
}

// ---------------------------------------------------------------------------------------------
// Wet and committed strokes
// ---------------------------------------------------------------------------------------------

#[test]
fn wet_pencil_matches_committed_pixels_exactly() {
    let mut rng = Rng(21);
    let area = Rect { l: 0.0, t: 0.0, r: 230.0, b: 60.0 };
    let poses = [(1.0, 0.4), (0.4, 0.4), (2.0, 0.9), (1.0, 1.3), (0.7, 1.5), (1.0, 0.0)];
    let colours = [GRAPHITE, 0xFFC6_2828, 0xC01F_5FBF];
    for (j, samples) in handwriting(vec2(10.0, 40.0), 10.0, poses.len(), &mut rng).iter().enumerate() {
        let (pressure, tilt) = poses[j];
        let (argb, width) = (colours[j % 3], 1.2 + j as f32 * 0.7);
        let f = fixture("pencil-wet");
        let (_, wet, colour) = draw_wet(&f, Brush::Pencil, argb, width, &posed(samples, pressure, tilt));
        // The colour the session reports is the one the stroke is committed with: the
        // colour passed in, its alpha scaled by the tone.
        let committed = &strokes(&f.page)[0];
        assert_eq!((committed.brush, committed.argb, committed.width), (Brush::Pencil, colour, width));
        assert_eq!(colour & 0x00FF_FFFF, argb & 0x00FF_FFFF);
        let tone = alpha_of(colour) / alpha_of(argb);
        assert!(tone > 0.24 && tone < 0.95, "stroke {j}: tone {tone}");

        // Filled through the grain, the wet geometry is the committed stroke pixel for pixel,
        // at 100 %, zoomed out and zoomed in.
        for scale in [3.0, 1.3, 9.0] {
            let vp = viewport(area, scale);
            let mut wet_pixels = vec![0u8; vp.byte_len()];
            assert!(fill_pencil_contours(&wet, colour, &vp, &mut wet_pixels).expect("fill"));
            let (drew, pixels) = f.tile(Layer::Ink, &vp, 0);
            assert!(drew);
            assert!(wet_pixels == pixels, "stroke {j} at {scale} px/pt: wet and committed pixels differ");
            // After a save/reload cycle the stroke is rebuilt from the file.
            if scale == 3.0 {
                assert!(f.page.save().expect("save"));
                let reloaded = Page::open(f.page.path()).expect("reload");
                assert_eq!(strokes(&reloaded), strokes(&f.page));
                let mut again = vec![0u8; vp.byte_len()];
                assert!(render_tile(&reloaded.view(), Layer::Ink, &vp, 0, &mut again).expect("render"));
                assert!(again == pixels, "stroke {j}: reloaded pixels differ");
            }
        }
    }

    // Every other brush reports the colour it was started with; a pencil starts neutral.
    let f = fixture("pencil-wet-colour");
    let pen = f.engine.stroke_begin(f.handle, Brush::Fountain as i32, 0x80AB_CDEF, 2.0, 1.0, 0, 0).expect("begin");
    assert_eq!(f.engine.stroke_color(pen).expect("colour"), 0x80AB_CDEF);
    f.engine.stroke_cancel(pen).expect("cancel");
    let lead = f.engine.stroke_begin(f.handle, Brush::Pencil as i32, GRAPHITE, 2.0, 1.0, 0, 0).expect("begin");
    let neutral = f.engine.stroke_color(lead).expect("colour");
    assert!((alpha_of(neutral) - grain::MEAN).abs() < 0.01 && (pencil::color_gain(neutral) - pencil::NEUTRAL_GAIN).abs() < 0.01);
    f.engine.stroke_cancel(lead).expect("cancel");
    assert!(f.engine.stroke_color(lead).is_err() && f.engine.stroke_color(0).is_err());
}

#[test]
fn pressure_sets_the_tone_and_the_tone_is_the_average_opacity() {
    let f = fixture("pencil-tone");
    let mut rng = Rng(5);
    // Three broad bands: a light touch, no pressure information, a firm stroke.
    let bands = [(0.0f32, 0.35f32), (0.5, grain::MEAN), (1.0, 0.9)];
    for (i, (pressure, _)) in bands.iter().enumerate() {
        let y = 20.0 + 30.0 * i as f32;
        f.draw(Brush::Pencil, GRAPHITE, 14.0, &ruled(vec2(10.0, y), vec2(210.0, y), *pressure, 0.3, &mut rng));
    }
    let data = strokes(&f.page);
    let vp = viewport(Rect { l: 0.0, t: 0.0, r: 220.0, b: 100.0 }, 3.0);
    let (_, pixels) = f.tile(Layer::Ink, &vp, 0);
    let mut solid = Vec::new();
    for (i, (_, opacity)) in bands.iter().enumerate() {
        let alpha = alpha_of(data[i].argb);
        assert!((alpha - opacity).abs() < 0.03, "band {i}: stored tone {alpha}");
        assert_eq!(data[i].argb & 0x00FF_FFFF, GRAPHITE & 0x00FF_FFFF);
        // Inside the band (clear of its tapered ends) the mean opacity is the stored alpha.
        let y = 20.0 + 30.0 * i as f32;
        let inside = Rect { l: 45.0, t: y - 3.0, r: 170.0, b: y + 3.0 };
        let mean = mean_alpha(&pixels, &vp, inside);
        assert!((mean - alpha).abs() < 0.03, "band {i}: rendered {mean}, stored {alpha}");
        let (values, _) = alphas(&pixels, &vp, inside);
        solid.push(values.iter().filter(|&&v| v == 255).count() as f32 / values.len() as f32);
        // No point of the paper stays clean under the lead.
        assert!(values.iter().all(|&v| v > 0));
    }
    // A light stroke only catches the tooth of the paper, a firm one fills the valleys.
    assert!(solid[0] == 0.0 && solid[1] < 0.1 && solid[2] > 0.5, "{solid:?}");
    // The colour is premultiplied by the opacity of the pixel.
    for px in pixels.chunks_exact(4) {
        let a = u32::from(px[3]);
        assert!(u32::from(px[0]).abs_diff(0x26 * a / 255) <= 1 && u32::from(px[2]).abs_diff(0x28 * a / 255) <= 1, "{px:?}");
    }

    // The alpha of the colour passed in scales the tone.
    let half = fixture("pencil-tone-half");
    half.draw(Brush::Pencil, 0x8026_2628, 14.0, &ruled(vec2(10.0, 20.0), vec2(210.0, 20.0), 0.5, 0.3, &mut rng));
    let stored = alpha_of(strokes(&half.page)[0].argb);
    assert!((stored - grain::MEAN * 128.0 / 255.0).abs() < 0.01, "{stored}");
    let (_, pixels) = half.tile(Layer::Ink, &vp, 0);
    assert!((mean_alpha(&pixels, &vp, Rect { l: 45.0, t: 17.0, r: 170.0, b: 23.0 }) - stored).abs() < 0.03);
}

#[test]
fn overlaps_within_a_stroke_do_not_darken_but_strokes_build_up() {
    // A band drawn by going over the same line `passes` times without lifting the pencil.
    let band = |passes: usize| -> Vec<Sample> {
        let xs = (0..passes).flat_map(|pass| (0..=100).map(move |i| if pass % 2 == 0 { 20.0 + i as f32 } else { 120.0 - i as f32 }));
        xs.enumerate().filter_map(|(i, x)| Sample::quantized(x, 30.0, 0.5, 0.2, i as f32 * 4.0)).collect()
    };
    let vp = viewport(Rect { l: 0.0, t: 0.0, r: 140.0, b: 60.0 }, 3.0);
    let inside = Rect { l: 50.0, t: 27.0, r: 90.0, b: 33.0 };
    let render = |name: &str, strokes: &[Vec<Sample>]| {
        let f = fixture(name);
        for samples in strokes {
            f.draw(Brush::Pencil, GRAPHITE, 10.0, samples);
        }
        alphas(&f.tile(Layer::Ink, &vp, 0).1, &vp, inside).0
    };
    let once = render("pencil-once", &[band(1)]);
    let back_and_forth = render("pencil-thrice", &[band(3)]);
    assert!(once == back_and_forth, "one stroke is one layer of lead, however often it crosses itself");

    let twice = render("pencil-twice", &[band(1), band(1)]);
    assert!(once.iter().zip(&twice).all(|(&a, &b)| b >= a));
    let mean = |values: &[u8]| values.iter().map(|&v| f32::from(v)).sum::<f32>() / (255.0 * values.len() as f32);
    assert!(mean(&twice) > mean(&once) + 0.12, "a second stroke darkens: {} -> {}", mean(&once), mean(&twice));
    assert!(mean(&render("pencil-four", &[band(1), band(1), band(1), band(1)])) > mean(&twice) + 0.04);
}

// ---------------------------------------------------------------------------------------------
// Grain continuity
// ---------------------------------------------------------------------------------------------

/// Shading with a flat pencil over the area `0..130` x `0..130` pt.
fn shaded_page(name: &str) -> Fixture {
    let f = fixture(name);
    let mut rng = Rng(9);
    for i in 0..13 {
        let y = 5.0 + 10.0 * i as f32;
        f.draw(Brush::Pencil, GRAPHITE, 5.0, &ruled(vec2(-10.0, y), vec2(140.0, y + 4.0), 0.2 + 0.06 * i as f32, 1.2, &mut rng));
    }
    f
}

#[test]
fn grain_is_continuous_across_tiles_and_stable_across_renders() {
    let f = shaded_page("pencil-tiles");
    // Four neighbouring tiles against the same area rendered in one piece. Tiles of 64 pt are
    // exactly one grain period, tiles of 32 pt half of one.
    let mut references = Vec::new();
    for (scale, tile) in [(2.0f32, 128u32), (3.0, 96), (0.75, 48), (5.5, 176)] {
        let size = tile as f32 / scale;
        let whole = Viewport { origin: vec2(0.0, 0.0), scale, width: 2 * tile, height: 2 * tile };
        let (_, reference) = f.tile(Layer::Ink, &whole, 0);
        let mut textured = 0;
        for (tx, ty) in [(0u32, 0u32), (1, 0), (0, 1), (1, 1)] {
            let vp = Viewport { origin: vec2(tx as f32 * size, ty as f32 * size), scale, width: tile, height: tile };
            let (drew, pixels) = f.tile(Layer::Ink, &vp, 0);
            assert!(drew);
            for y in 0..tile as usize {
                let from = ((ty * tile) as usize + y) * whole.width as usize + (tx * tile) as usize;
                let expected = &reference[from * 4..(from + tile as usize) * 4];
                let got = &pixels[y * tile as usize * 4..(y + 1) * tile as usize * 4];
                // Tile origins shift the outline by a float rounding error at most.
                assert!(got.iter().zip(expected).all(|(a, b)| a.abs_diff(*b) <= 2), "tile {tx},{ty} at {scale} px/pt, row {y}");
                textured += got.chunks_exact(4).filter(|px| px[3] > 0 && px[3] < 255).count();
            }
        }
        assert!(textured > (tile * tile) as usize, "the tiles show grain, not flat fills: {textured}");
        references.push((whole, reference));
    }

    // Drawing and erasing elsewhere, undo and a reload do not move the grain of a stroke.
    let mut rng = Rng(1);
    f.draw(Brush::Pencil, 0xFFC6_2828, 3.0, &ruled(vec2(10.0, 400.0), vec2(120.0, 420.0), 0.7, 0.4, &mut rng));
    let erase = f.engine.erase_begin(f.handle, 1, 4.0, kind::STROKE).expect("erase");
    f.engine.erase_move(erase, &[65.0, 410.0], 1).expect("move");
    assert!(f.engine.erase_end(erase).expect("end"));
    assert!(f.page.save().expect("save"));
    let reloaded = Page::open(f.page.path()).expect("reload");
    for (vp, reference) in &references {
        assert!(&f.tile(Layer::Ink, vp, 0).1 == reference, "{} px/pt", vp.scale);
        let mut again = vec![0u8; vp.byte_len()];
        render_tile(&reloaded.view(), Layer::Ink, vp, 0, &mut again).expect("render");
        assert!(&again == reference, "reloaded, {} px/pt", vp.scale);
    }
}

#[test]
fn zoom_levels_show_the_same_stroke() {
    let f = fixture("pencil-zoom");
    let mut rng = Rng(3);
    f.draw(Brush::Pencil, GRAPHITE, 16.0, &ruled(vec2(10.0, 20.0), vec2(150.0, 20.0), 0.5, 0.3, &mut rng));
    f.draw(Brush::Pencil, GRAPHITE, 16.0, &ruled(vec2(10.0, 50.0), vec2(150.0, 50.0), 1.0, 0.3, &mut rng));
    let data = strokes(&f.page);
    let (neutral, firm) = (Rect { l: 50.0, t: 16.0, r: 114.0, b: 24.0 }, Rect { l: 50.0, t: 46.0, r: 114.0, b: 54.0 });
    let area = Rect { l: 0.0, t: 0.0, r: 160.0, b: 70.0 };
    let render = |scale: f32| {
        let vp = viewport(area, scale);
        (f.tile(Layer::Ink, &vp, 0).1, vp)
    };
    for scale in [0.5f32, 1.0, 1.5, 2.0, 3.0, 4.0, 6.0, 12.0] {
        let (pixels, vp) = render(scale);
        // Up to neutral pressure a stroke is exactly as dark at every zoom level.
        let mean = mean_alpha(&pixels, &vp, neutral);
        assert!((mean - alpha_of(data[0].argb)).abs() < 0.02, "neutral at {scale} px/pt: {mean}");
        // A firm stroke fills the valleys of the grain; zoomed far out, where the grain is
        // finer than a pixel, it closes up a little more.
        let mean = mean_alpha(&pixels, &vp, firm);
        let stored = alpha_of(data[1].argb);
        assert!(mean > stored - 0.02 && mean < stored + 0.11, "firm at {scale} px/pt: {mean} vs {stored}");
        if scale >= 2.0 {
            assert!((mean - stored).abs() < 0.03, "firm at {scale} px/pt: {mean} vs {stored}");
        }
    }

    // The grain is the same texture at every zoom: the 200 % view scaled down by two is the
    // 100 % view (unrelated textures would differ by about 0.25).
    for (fine, coarse) in [(6.0, 3.0), (3.0, 1.5), (12.0, 6.0)] {
        let ((fine_pixels, fine_vp), (coarse_pixels, coarse_vp)) = (render(fine), render(coarse));
        let ((hi, hi_width), (lo, lo_width)) = (alphas(&fine_pixels, &fine_vp, neutral), alphas(&coarse_pixels, &coarse_vp, neutral));
        assert_eq!(hi_width, 2 * lo_width);
        let difference: f32 = lo
            .iter()
            .enumerate()
            .map(|(i, &v)| {
                let at = 2 * (i / lo_width) * hi_width + 2 * (i % lo_width);
                let sum = u32::from(hi[at]) + u32::from(hi[at + 1]) + u32::from(hi[at + hi_width]) + u32::from(hi[at + hi_width + 1]);
                (sum as f32 / 4.0 - f32::from(v)).abs()
            })
            .sum::<f32>()
            / (255.0 * lo.len() as f32);
        assert!(difference < 0.04, "{fine} vs {coarse} px/pt: mean difference {difference}");
    }
}

// ---------------------------------------------------------------------------------------------
// Replay, erasers, selection
// ---------------------------------------------------------------------------------------------

#[test]
fn replay_dims_pencil_and_the_selection_sprite_shows_it() {
    let f = fixture("pencil-replay");
    let mut rng = Rng(31);
    let (lead, _) = f.draw(Brush::Pencil, GRAPHITE, 12.0, &ruled(vec2(10.0, 20.0), vec2(150.0, 20.0), 0.6, 0.3, &mut rng));
    f.draw(Brush::Ballpoint, 0xFF00_0000, 2.0, &line_samples(vec2(10.0, 50.0), vec2(150.0, 50.0), 1.0));
    let vp = viewport(Rect { l: 0.0, t: 0.0, r: 160.0, b: 60.0 }, 3.0);
    let inside = Rect { l: 40.0, t: 17.5, r: 120.0, b: 22.5 };
    let (_, normal) = f.tile(Layer::Ink, &vp, 0);

    // Strokes after the replay cursor are drawn at a quarter of their opacity.
    f.page.set_replay(Some(Replay { start_ms: 0, end_ms: 2_000, cursor_ms: 500 }));
    let (_, dimmed) = f.tile(Layer::Ink, &vp, 0);
    let (full, quarter) = (mean_alpha(&normal, &vp, inside), mean_alpha(&dimmed, &vp, inside));
    assert!((quarter - 0.25 * full).abs() < 0.015, "{full} -> {quarter}");
    f.page.set_replay(None);
    assert!(f.tile(Layer::Ink, &vp, 0).1 == normal);

    // The selection sprite shows the selected pencil stroke exactly as the tile did, and the
    // tile without the selection shows the rest.
    assert_eq!(f.page.select_ids(&[lead]).0, 1);
    let mut sprite = vec![0u8; vp.byte_len()];
    assert!(render_selection(&f.page.view(), &vp, 0, &mut sprite).expect("sprite"));
    let (_, rest) = f.tile(Layer::Ink, &vp, RENDER_SKIP_SELECTED);
    assert!(sprite.iter().zip(&rest).zip(&normal).all(|((&s, &r), &n)| (s == n && r == 0) || (r == n && s == 0)));
    assert!(mean_alpha(&sprite, &vp, inside) == full && mean_alpha(&rest, &vp, inside) == 0.0);
}

#[test]
fn erasers_work_on_pencil_strokes() {
    let f = fixture("pencil-erase");
    let mut rng = Rng(13);
    // A firm line and a band shaded with the pencil lying flat.
    let (line, _) = f.draw(Brush::Pencil, 0xFFC6_2828, 2.0, &ruled(vec2(10.0, 20.0), vec2(110.0, 20.0), 0.9, 0.3, &mut rng));
    let (band, _) = f.draw(Brush::Pencil, GRAPHITE, 4.0, &ruled(vec2(10.0, 60.0), vec2(110.0, 60.0), 0.5, 1.45, &mut rng));
    let before = strokes(&f.page);
    let vp = viewport(Rect { l: 0.0, t: 0.0, r: 120.0, b: 80.0 }, 3.0);
    let (_, pixels_before) = f.tile(Layer::Ink, &vp, 0);

    // Hit tests and erasers reach as far as the lead does: the band is three times as broad as
    // its nominal width, the firm line a little broader than nominal.
    let view = f.page.view();
    let reach: Vec<f32> = view.elements.iter().filter_map(|e| e.as_stroke()).map(|s| s.ink_radius()).collect();
    assert!((reach[0] - pencil::pressure_width(0.9)).abs() < 0.01 && (reach[1] - 6.0).abs() < 0.05, "{reach:?}");
    assert_eq!(f.page.hit(vec2(60.0, 64.8), 0.0, kind::STROKE), band);
    assert_eq!(f.page.hit(vec2(60.0, 67.5), 0.0, kind::STROKE), 0);
    assert_eq!(f.page.hit(vec2(60.0, 60.0), 0.0, kind::HIGHLIGHT), 0, "a pencil stroke is a pen stroke");

    // Pixel eraser: a tap on the line cuts it at the eraser edge.
    let erase = f.engine.erase_begin(f.handle, 1, 5.0, kind::STROKE).expect("erase");
    assert!(!f.engine.erase_move(erase, &[60.0, 20.0], 1).expect("move").is_empty());
    assert!(f.engine.erase_end(erase).expect("end"));
    let after = strokes(&f.page);
    assert_eq!(after.len(), 3);
    let (left, right) = (&after[0], &after[1]);
    for piece in [left, right] {
        assert_eq!((piece.brush, piece.argb, piece.width), (Brush::Pencil, before[0].argb, 2.0), "pieces keep brush, colour and tone");
        assert!(piece.id != line);
    }
    let cut = 5.0 + reach[0];
    let (cut_left, cut_right) = (left.samples.last().expect("samples").x, right.samples.first().expect("samples").x);
    assert!((cut_left - (60.0 - cut)).abs() < 0.12 && (cut_right - (60.0 + cut)).abs() < 0.12, "{cut_left} {cut_right}");
    // Away from the cut the pieces look as the stroke did: same grain, same tone. The band and
    // the piece before the cut are untouched pixel for pixel; the piece after the cut is
    // outlined afresh from the cut on, which may move its edge by a fraction of a pixel.
    let (_, pixels_after) = f.tile(Layer::Ink, &vp, 0);
    let changed = |area: Rect| {
        let (now, then) = (alphas(&pixels_after, &vp, area).0, alphas(&pixels_before, &vp, area).0);
        let worst = now.iter().zip(&then).map(|(a, b)| a.abs_diff(*b)).max().unwrap_or(0);
        (now.iter().zip(&then).filter(|(a, b)| a != b).count() as f32 / now.len() as f32, worst)
    };
    assert_eq!(changed(Rect { l: 0.0, t: 10.0, r: 45.0, b: 30.0 }), (0.0, 0));
    assert_eq!(changed(Rect { l: 0.0, t: 45.0, r: 120.0, b: 75.0 }), (0.0, 0));
    let (share, worst) = changed(Rect { l: 75.0, t: 10.0, r: 120.0, b: 30.0 });
    assert!(share < 0.03 && worst <= 24, "{share} of the pixels changed, by up to {worst}");
    assert_eq!(mean_alpha(&pixels_after, &vp, Rect { l: 56.0, t: 15.0, r: 64.0, b: 25.0 }), 0.0, "the gap is clean");

    // Stroke eraser: highlighters only leaves the pencil alone; pens include it, and touching
    // the outer part of the band (beyond its nominal width) is enough.
    let erase = f.engine.erase_begin(f.handle, 0, 1.0, kind::HIGHLIGHT).expect("erase");
    assert!(f.engine.erase_move(erase, &[60.0, 60.0], 1).expect("move").is_empty());
    assert!(!f.engine.erase_end(erase).expect("end"));
    let erase = f.engine.erase_begin(f.handle, 0, 1.0, kind::STROKE).expect("erase");
    assert!(!f.engine.erase_move(erase, &[60.0, 65.3], 1).expect("move").is_empty());
    assert!(f.engine.erase_end(erase).expect("end"));
    assert_eq!(strokes(&f.page).iter().map(|s| s.id).collect::<Vec<_>>(), [left.id, right.id]);

    // Both gestures are one undo step each.
    assert!(f.page.undo().is_some());
    assert_eq!(strokes(&f.page), after);
    assert!(f.page.undo().is_some());
    assert_eq!(strokes(&f.page), before);
    assert!(f.tile(Layer::Ink, &vp, 0).1 == pixels_before);
}

#[test]
fn selection_operations_work_on_pencil_strokes() {
    let f = fixture("pencil-select");
    let mut rng = Rng(17);
    let (light, _) = f.draw(Brush::Pencil, GRAPHITE, 2.0, &ruled(vec2(10.0, 20.0), vec2(110.0, 20.0), 0.1, 0.3, &mut rng));
    let (firm, _) = f.draw(Brush::Pencil, GRAPHITE, 2.0, &ruled(vec2(10.0, 40.0), vec2(110.0, 40.0), 0.95, 0.3, &mut rng));
    let (pen, _) = f.draw(Brush::Ballpoint, GRAPHITE, 2.0, &line_samples(vec2(10.0, 60.0), vec2(110.0, 60.0), 1.0));
    let page = &f.page;
    assert_eq!((page.element_count(kind::STROKE), page.element_count(kind::HIGHLIGHT)), (3, 0));
    let original = strokes(page);
    let (light_tone, firm_tone) = (original[0].argb & 0xFF00_0000, original[1].argb & 0xFF00_0000);
    assert!(light_tone < firm_tone && firm_tone < 0xFF00_0000);

    // Tap, lasso and select-all treat pencil strokes as pen strokes.
    assert_eq!(page.select_at(vec2(60.0, 20.5), 1.0, kind::STROKE).0, 1);
    assert_eq!(page.selection_ids(), [light]);
    assert_eq!(page.select_at(vec2(60.0, 20.5), 1.0, kind::HIGHLIGHT).0, 0);
    let lasso = [vec2(0.0, 10.0), vec2(120.0, 10.0), vec2(120.0, 50.0), vec2(0.0, 50.0)];
    assert_eq!(page.select_lasso(&lasso, kind::ALL).0, 2);
    assert_eq!(page.selection_ids(), [light, firm]);
    assert_eq!(page.selection_bounds().0, kind::STROKE);
    // The tone is not part of the colour: light and firm graphite and the pen share one.
    assert_eq!(page.selection_stroke_style(), Some((Some(GRAPHITE), 2.0)));
    assert_eq!(page.select_all(kind::STROKE).0, 3);
    assert_eq!(page.selection_stroke_style(), Some((Some(GRAPHITE), 2.0)));

    // Recolouring keeps the tone of pencil strokes, whatever the alpha of the new colour.
    assert!(!page.selection_set_color(0x401F_5FBF).is_empty());
    let recoloured = strokes(page);
    assert_eq!(recoloured.iter().map(|s| s.argb).collect::<Vec<_>>(), [light_tone | 0x1F_5FBF, firm_tone | 0x1F_5FBF, 0x401F_5FBF]);
    assert_eq!(page.selection_stroke_style(), Some((None, 2.0)), "the pen is translucent now, the pencils are not");

    // Width, transform, duplicate.
    assert_eq!(page.select_ids(&[light, firm]).0, 2);
    assert_eq!(page.selection_stroke_style(), Some((Some(0xFF1F_5FBF), 2.0)));
    assert!(!page.selection_scale_width(2.0).expect("width").is_empty());
    assert!(!page.selection_transform(&Affine { a: 2.0, b: 0.0, c: 0.0, d: 2.0, tx: 0.0, ty: 100.0 }).expect("transform").is_empty());
    let moved = strokes(page);
    for (i, tone) in [light_tone, firm_tone].into_iter().enumerate() {
        assert_eq!((moved[i].brush, moved[i].argb, moved[i].width), (Brush::Pencil, tone | 0x1F_5FBF, 8.0));
        assert_eq!(moved[i].samples[0].x, 2.0 * original[i].samples[0].x);
    }
    assert_eq!(page.selection_duplicate(5.0, 5.0).expect("duplicate").0, 2);
    let copies = strokes(page);
    assert_eq!(copies.len(), 5);
    assert_eq!(page.selection_ids(), [copies[3].id, copies[4].id]);
    for (copy, source) in copies[3..].iter().zip(&moved) {
        assert_eq!((copy.brush, copy.argb, copy.width, copy.samples.len()), (Brush::Pencil, source.argb, 8.0, source.samples.len()));
    }

    // Clipboard: onto another page of the same engine.
    assert_eq!(f.engine.selection_copy(f.handle).expect("copy"), 2);
    let other = f.engine.page_open(temp_dir("pencil-paste").join("page.bnp").to_str().expect("utf-8 path")).expect("open");
    assert_eq!(f.engine.clipboard_paste(other, vec2(100.0, 100.0), 5_000).expect("paste").0, 2);
    let pasted = strokes(&f.engine.page(other).expect("page"));
    assert_eq!(pasted.iter().map(|s| (s.brush, s.argb)).collect::<Vec<_>>(), [(Brush::Pencil, light_tone | 0x1F_5FBF), (Brush::Pencil, firm_tone | 0x1F_5FBF)]);

    // Undo and redo walk through every step; delete removes pencil strokes.
    assert!(page.undo().is_some());
    assert_eq!(strokes(page), moved);
    assert!(page.redo().is_some());
    assert_eq!(strokes(page), copies);
    for _ in 0..4 {
        assert!(page.undo().is_some());
    }
    assert_eq!(strokes(page), original);
    assert_eq!(page.select_ids(&[firm, pen]).0, 2);
    assert!(!page.selection_delete().is_empty());
    assert_eq!(strokes(page).iter().map(|s| s.id).collect::<Vec<_>>(), [light]);
}

// ---------------------------------------------------------------------------------------------
// Shapes, handwriting, export
// ---------------------------------------------------------------------------------------------

#[test]
fn pencil_shapes_stay_pencil() {
    let f = fixture("pencil-shape");
    let samples = line_samples(vec2(20.0, 20.0), vec2(120.0, 60.0), 2.0);
    let stroke = f.engine.stroke_begin(f.handle, Brush::Pencil as i32, GRAPHITE, 6.0, 1.0, 0, 1_000).expect("begin");
    let (first, second) = samples.split_at(samples.len() / 2);
    f.engine.stroke_add(stroke, &flatten(first), first.len(), &[], 0).expect("add");
    f.engine.stroke_set_shape(stroke, 1, hand()).expect("line");
    let (reset, frozen, shape) = parse_wire(&f.engine.stroke_add(stroke, &flatten(second), second.len(), &[], 0).expect("add"));
    assert!(reset && frozen.is_empty() && !shape.is_empty());
    let colour = f.engine.stroke_color(stroke).expect("colour");
    let (id, _) = f.engine.stroke_end(stroke).expect("end");
    assert!(id != 0);

    let data = &strokes(&f.page)[0];
    assert_eq!((data.brush, data.argb, data.width), (Brush::Pencil, colour, 6.0));
    assert!(data.shape.is_some() && data.is_polyline() && data.has_grain());
    assert!((alpha_of(colour) - grain::MEAN).abs() < 0.01, "a shape has the neutral tone");
    let view = f.page.view();
    assert_eq!(view.elements[0].as_stroke().map(|s| s.ink_radius()), Some(3.0), "uniform width");

    // Drawn with the grain like a freehand stroke: wet and committed pixels are the same.
    let vp = viewport(Rect { l: 0.0, t: 0.0, r: 140.0, b: 80.0 }, 3.0);
    let mut wet = vec![0u8; vp.byte_len()];
    fill_pencil_contours(&shape, colour, &vp, &mut wet).expect("fill");
    let (_, pixels) = f.tile(Layer::Ink, &vp, 0);
    assert!(wet == pixels);
    let textured = pixels.chunks_exact(4).filter(|px| px[3] > 0 && px[3] < 255).count();
    let solid = pixels.chunks_exact(4).filter(|px| px[3] == 255).count();
    assert!(textured > 5_000 && solid < textured / 10, "{textured} textured, {solid} solid pixels");

    // The pieces a pixel eraser leaves are pencil strokes as well.
    let erase = f.engine.erase_begin(f.handle, 1, 4.0, kind::STROKE).expect("erase");
    f.engine.erase_move(erase, &[70.0, 40.0], 1).expect("move");
    assert!(f.engine.erase_end(erase).expect("end"));
    let pieces = strokes(&f.page);
    assert_eq!(pieces.len(), 2);
    assert!(pieces.iter().all(|p| p.brush == Brush::Pencil && p.argb == colour && p.is_polyline() && p.shape.is_none()));
}

#[test]
fn handwriting_and_export_include_pencil_strokes() {
    let f = fixture("pencil-handwriting");
    let mut rng = Rng(23);
    let mut ids: Vec<u64> = handwriting(vec2(20.0, 50.0), 9.0, 8, &mut rng).iter().map(|samples| f.draw(Brush::Pencil, GRAPHITE, 1.4, samples).0).collect();
    let view = f.page.view();
    let u32_at = |bytes: &[u8], at: &mut usize| {
        let v = u32::from_le_bytes(bytes[*at..*at + 4].try_into().expect("4 bytes"));
        *at += 4;
        v
    };

    // Handwriting recognition gets pencil strokes like those of every other pen.
    let bytes = handwriting_lines(&view, false);
    let mut at = 0;
    let mut recognised = Vec::new();
    for _ in 0..u32_at(&bytes, &mut at) {
        at += 16;
        for _ in 0..u32_at(&bytes, &mut at) {
            recognised.push(u64::from_le_bytes(bytes[at..at + 8].try_into().expect("8 bytes")));
            at += 8;
            at += 12 * u32_at(&bytes, &mut at) as usize;
        }
    }
    assert_eq!(at, bytes.len());
    recognised.sort_unstable();
    ids.sort_unstable();
    assert_eq!(recognised, ids);

    // Vector export: the outline with the stored colour, whose alpha is the average opacity.
    let bytes = export_outlines(&view, Layer::Ink);
    let mut at = 0;
    assert_eq!(u32_at(&bytes, &mut at) as usize, ids.len());
    for stroke in view.elements.iter().filter_map(|e| e.as_stroke()) {
        let argb = u32_at(&bytes, &mut at);
        assert_eq!(argb, stroke.argb);
        assert!(argb & 0x00FF_FFFF == GRAPHITE & 0x00FF_FFFF && argb >> 24 > 0x40 && argb >> 24 < 0xF0, "{argb:08X}");
        for _ in 0..u32_at(&bytes, &mut at) {
            at += 8 * u32_at(&bytes, &mut at) as usize;
        }
    }
    assert_eq!(at, bytes.len());
    assert_eq!(export_outlines(&view, Layer::Highlight), 0u32.to_le_bytes());
}

// ---------------------------------------------------------------------------------------------
// Test sheet
// ---------------------------------------------------------------------------------------------

/// Colours of the sheet: `[graphite, pen ink, coloured pencils…]`.
struct Palette {
    paper: [u8; 3],
    graphite: u32,
    ink: u32,
    colours: [u32; 4],
}

const LIGHT: Palette =
    Palette { paper: [250, 250, 248], graphite: GRAPHITE, ink: 0xFF14_1E3C, colours: [0xFFC6_2828, 0xFF1F_5FBF, 0xFF2E_7D32, 0xFFE0_7B12] };
const DARK: Palette =
    Palette { paper: [28, 28, 32], graphite: 0xFFE9_E9EC, ink: 0xFFDD_E3F0, colours: [0xFFFF_8A80, 0xFF82_B1FF, 0xFFA5_D6A7, 0xFFFF_CC80] };

/// Fills the page with pencil writing, ladders of pressure and tilt, hatching and colours next
/// to the other pens. Content spans about 430 x 300 pt.
fn build_pencil_sheet(f: &Fixture, palette: &Palette) {
    let mut rng = Rng(4711);
    // The other pens for comparison, then the pencil in three widths.
    let mut y = 30.0;
    for (brush, colour, width) in [(Brush::Ballpoint, palette.ink, 1.0), (Brush::Fountain, palette.ink, 1.3)] {
        for samples in handwriting(vec2(16.0, y), 9.0, 9, &mut rng) {
            f.draw(brush, colour, width, &samples);
        }
        y += 26.0;
    }
    for width in [1.0, 1.6, 2.6] {
        for samples in handwriting(vec2(16.0, y), 9.0, 9, &mut rng) {
            f.draw(Brush::Pencil, palette.graphite, width, &samples);
        }
        y += 26.0;
    }
    // Light, normal and firm writing.
    for pressure in [0.35, 1.0, 2.2] {
        for samples in handwriting(vec2(16.0, y), 9.0, 9, &mut rng) {
            f.draw(Brush::Pencil, palette.graphite, 1.6, &posed(&samples, pressure, 0.5));
        }
        y += 26.0;
    }
    // Coloured pencils.
    for colours in palette.colours.chunks(2) {
        let mut x = 16.0;
        for &colour in colours {
            for samples in handwriting(vec2(x, y), 9.0, 4, &mut rng) {
                f.draw(Brush::Pencil, colour, 1.8, &samples);
            }
            x += 95.0;
        }
        y += 26.0;
    }

    // Right column: pressure ladder.
    let x0 = 225.0;
    let mut y = 20.0;
    for i in 0..6 {
        let pressure = 0.04 + 0.19 * i as f32;
        f.draw(Brush::Pencil, palette.graphite, 2.4, &ruled(vec2(x0, y), vec2(x0 + 90.0, y), pressure, 0.4, &mut rng));
        y += 7.0;
    }
    // Tilt ladder: from upright to lying flat.
    y += 6.0;
    for tilt in [0.3, 0.9, 1.05, 1.2, 1.4] {
        f.draw(Brush::Pencil, palette.graphite, 2.4, &ruled(vec2(x0, y), vec2(x0 + 90.0, y), 0.5, tilt, &mut rng));
        y += 9.0;
    }
    // Hatching with a flat pencil: one direction, crossed, and with rising pressure.
    let hatch = |f: &Fixture, origin: Vec2, colour: u32, crossed: bool, rng: &mut Rng| {
        for i in 0..14 {
            let o = origin + vec2(i as f32 * 4.2, 0.0);
            let pressure = 0.25 + 0.03 * i as f32;
            f.draw(Brush::Pencil, colour, 2.2, &ruled(o + vec2(0.0, 34.0), o + vec2(16.0, 0.0), pressure, 1.25, rng));
        }
        if crossed {
            for i in 0..14 {
                let o = origin + vec2(i as f32 * 4.2, 0.0);
                f.draw(Brush::Pencil, colour, 2.2, &ruled(o + vec2(0.0, 2.0), o + vec2(17.0, 33.0), 0.4, 1.25, rng));
            }
        }
    };
    y += 4.0;
    hatch(f, vec2(x0, y), palette.graphite, false, &mut rng);
    hatch(f, vec2(x0 + 100.0, y), palette.graphite, true, &mut rng);
    // Zigzag shading in a single stroke, light and firm, and a filled patch built from layers.
    y += 46.0;
    for (i, pressure) in [0.2f32, 0.55, 0.95].into_iter().enumerate() {
        let origin = vec2(x0 + 66.0 * i as f32, y);
        let zigzag = curve(|t| origin + vec2(2.0 + 2.4 * t, 12.0 + 11.0 * (t * 3.6).sin()), 22.0);
        let hand = draw(&zigzag, 320.0, &mut rng);
        f.draw(Brush::Pencil, palette.graphite, 2.0, &posed(&hand, 0.0, 1.1).iter().filter_map(|s| Sample::quantized(s.x, s.y, pressure, 1.1, s.dt_ms)).collect::<Vec<_>>());
    }
    y += 34.0;
    for (i, &colour) in palette.colours.iter().enumerate() {
        hatch(f, vec2(x0 + 50.0 * i as f32 * 0.98, y), colour, i % 2 == 1, &mut rng);
    }
    // Layers building up: one, two, three and four passes over the same patch.
    y += 46.0;
    for passes in 1..=4 {
        let origin = vec2(x0 + 48.0 * (passes - 1) as f32, y);
        for pass in 0..passes {
            for i in 0..9 {
                let dy = 3.2 * i as f32 + 0.8 * pass as f32;
                f.draw(Brush::Pencil, palette.graphite, 2.4, &ruled(origin + vec2(0.0, dy), origin + vec2(40.0, dy + 1.0), 0.45, 1.3, &mut rng));
            }
        }
    }
}

/// The ink layer over paper of the given colour, as RGB.
fn on_paper(page: &Page, vp: &Viewport, paper: [u8; 3]) -> Vec<u8> {
    let mut ink = vec![0u8; vp.byte_len()];
    render_tile(&page.view(), Layer::Ink, vp, 0, &mut ink).expect("ink");
    let mut rgb = Vec::with_capacity(vp.byte_len() / 4 * 3);
    for px in ink.chunks_exact(4) {
        for c in 0..3 {
            rgb.push((u32::from(px[c]) + u32::from(paper[c]) * (255 - u32::from(px[3])) / 255).min(255) as u8);
        }
    }
    rgb
}

#[test]
fn render_pencil_sheet() {
    let light = fixture("pencil-sheet-light");
    build_pencil_sheet(&light, &LIGHT);
    let dark = fixture("pencil-sheet-dark");
    build_pencil_sheet(&dark, &DARK);
    let bounds = light.page.content_bounds().expect("content");
    assert!(bounds.width() > 350.0 && bounds.height() > 220.0, "{bounds:?}");

    let left = Rect { l: 8.0, t: 8.0, r: 218.0, b: 300.0 };
    let right = Rect { l: 218.0, t: 8.0, r: 440.0, b: 300.0 };
    let detail = Rect { l: 222.0, t: 60.0, r: 300.0, b: 150.0 };
    let writing = Rect { l: 12.0, t: 86.0, r: 92.0, b: 140.0 };
    // 3 px/pt is 100 % on a tablet; 1.5 and 12 px/pt are 50 % and 400 %.
    let crops = [
        ("pencil-writing-100.png", &light, &LIGHT, left, 3.0),
        ("pencil-shading-100.png", &light, &LIGHT, right, 3.0),
        ("pencil-sheet-50.png", &light, &LIGHT, Rect { l: 8.0, t: 8.0, r: 440.0, b: 300.0 }, 1.5),
        ("pencil-shading-400.png", &light, &LIGHT, detail, 12.0),
        ("pencil-writing-400.png", &light, &LIGHT, writing, 12.0),
        ("pencil-dark-writing-100.png", &dark, &DARK, left, 3.0),
        ("pencil-dark-shading-100.png", &dark, &DARK, right, 3.0),
    ];
    for (name, f, palette, area, scale) in crops {
        let vp = viewport(area, scale);
        let rgb = on_paper(&f.page, &vp, palette.paper);
        let paper = i32::from(palette.paper[0]);
        let inked = rgb.chunks_exact(3).filter(|px| (i32::from(px[0]) - paper).abs() > 40).count();
        assert!(inked > 2000, "{name}: only {inked} inked pixels");
        write_png(name, &vp, &rgb);
    }
    assert_eq!(light.page.element_count(kind::STROKE), dark.page.element_count(kind::STROKE));
}

// ---------------------------------------------------------------------------------------------
// Benchmark
// ---------------------------------------------------------------------------------------------

#[test]
#[ignore = "benchmark: cargo test -p bn-core -- --ignored --nocapture bench_pencil"]
fn bench_pencil_tiles() {
    // The handwriting of `bench_tile_and_load` (a 512 px tile at 2 px/pt full of ~300 strokes),
    // once with the fountain pen and once with the pencil.
    let mut pixels = vec![0u8; 512 * 512 * 4];
    let vp = Viewport { origin: vec2(0.0, 0.0), scale: 2.0, width: 512, height: 512 };
    let zoomed = Viewport { origin: vec2(60.0, 60.0), scale: 6.0, width: 512, height: 512 };
    for brush in [Brush::Fountain, Brush::Pencil] {
        let f = fixture("bench-pencil");
        let mut rng = Rng(77);
        let mut count = 0;
        let mut y = 14.0;
        while y < 256.0 {
            for samples in handwriting(vec2(4.0, y), 6.0, 20, &mut rng) {
                if samples.iter().all(|s| s.x < 256.0) {
                    f.draw(brush, 0xFF10_2040, 1.2, &samples);
                    count += 1;
                }
            }
            y += 15.5;
        }
        let view = f.page.view();
        let tile = time_ms(200, || {
            render_tile(&view, Layer::Ink, &vp, 0, &mut pixels).expect("render");
        });
        let covered = pixels.chunks_exact(4).filter(|px| px[3] > 0).count() as f32 / (512.0 * 512.0);
        let close = time_ms(200, || {
            render_tile(&view, Layer::Ink, &zoomed, 0, &mut pixels).expect("render");
        });
        println!("{brush:?} writing, {count} strokes ({:.0} % of the tile inked): tile 512x512 @2x {tile:.2} ms, @6x {close:.2} ms", covered * 100.0);
    }

    // Worst case for the grain: the whole tile shaded with 300 broad overlapping strokes, each
    // about 9 pt broad and as long as the tile. The same strokes drawn with a translucent
    // ballpoint of that width show what the fill costs without the grain.
    for (brush, argb, width, tilt) in [(Brush::Ballpoint, 0x9E26_2628, 8.5, 0.0), (Brush::Pencil, GRAPHITE, 3.0, 1.25)] {
        let f = fixture("bench-pencil-shading");
        let mut rng = Rng(78);
        let mut count = 0;
        for layer in 0..3 {
            for i in 0..100 {
                let y = 2.56 * i as f32 + 0.9 * layer as f32;
                let (a, b) = (vec2(-4.0, y), vec2(260.0, y + 3.0 * layer as f32));
                f.draw(brush, argb, width, &ruled(a, b, 0.3 + 0.2 * layer as f32, tilt, &mut rng));
                count += 1;
            }
        }
        let view = f.page.view();
        let tile = time_ms(100, || {
            render_tile(&view, Layer::Ink, &vp, 0, &mut pixels).expect("render");
        });
        let covered = pixels.chunks_exact(4).filter(|px| px[3] > 0).count() as f32 / (512.0 * 512.0);
        let close = time_ms(100, || {
            render_tile(&view, Layer::Ink, &zoomed, 0, &mut pixels).expect("render");
        });
        println!("{brush:?} shading, {count} strokes ({:.0} % of the tile inked): tile 512x512 @2x {tile:.2} ms, @6x {close:.2} ms", covered * 100.0);
    }
    let grain = time_ms(20, || {
        std::hint::black_box(grain::tile(256).expect("tile"));
    });
    println!("grain tile 256x256: {grain:.3} ms");
}
