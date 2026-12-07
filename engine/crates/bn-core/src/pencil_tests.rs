//! Pencil tests across the engine: wet/dry consistency, grain continuity, tone, storage,
//! erasers, selection, export, the visual test sheet and the pencil tile benchmark.

use crate::geom::{vec2, Rect, Vec2};
use crate::grain;
use crate::model::{kind, Brush, Sample};
use crate::page::Page;
use crate::render::{render_tile, Layer, Viewport};
use crate::render_tests::{fixture, viewport, write_png, Fixture};
use crate::testutil::{curve, draw, handwriting, Rng};

/// Graphite on white paper.
const GRAPHITE: u32 = 0xFF26_2628;

/// Re-poses simulated handwriting: scales its pressure and sets its tilt.
fn posed(samples: &[Sample], pressure: f32, tilt: f32) -> Vec<Sample> {
    samples.iter().filter_map(|s| Sample::quantized(s.x, s.y, (s.pressure * pressure).clamp(0.0, 1.0), tilt, s.dt_ms)).collect()
}

/// A straight stroke from `a` to `b` with constant pressure and tilt and a little hand wobble.
fn ruled(a: Vec2, b: Vec2, pressure: f32, tilt: f32, rng: &mut Rng) -> Vec<Sample> {
    let normal = (b - a).normalized().perp();
    let (bow, phase) = (rng.range(-0.5, 0.5), rng.range(0.0, 6.0));
    let path = curve(|t| a.lerp(b, t) + normal * (bow * (t * 3.1).sin() + 0.12 * (t * 23.0 + phase).sin()), 1.0);
    let hand = draw(&path, 260.0, rng);
    hand.iter().filter_map(|s| Sample::quantized(s.x, s.y, pressure, tilt, s.dt_ms)).collect()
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
    assert!(grain::MEAN > 0.5);
}
