//! Plots as a whole: what is drawn, how it is stored, and how it looks.

use super::*;
use crate::render::{fill_contours, render_tile, Viewport};
use crate::render_tests::{viewport, write_png};
use crate::stroke::polyline_contours;
use crate::stroke::CapStyle;
use crate::testutil::temp_dir;

/// Two printed squares of 5 mm.
const CM: f32 = 28.34;

fn open(name: &str) -> Arc<Page> {
    Page::open(&temp_dir(name).join("p.bnp")).expect("open")
}

/// Composites a premultiplied tile onto an RGB picture.
fn blend(rgb: &mut [u8], tile: &[u8]) {
    for (pixel, ink) in rgb.chunks_exact_mut(3).zip(tile.chunks_exact(4)) {
        for c in 0..3 {
            pixel[c] = (u32::from(ink[c]) + u32::from(pixel[c]) * (255 - u32::from(ink[3])) / 255).min(255) as u8;
        }
    }
}

/// The page on squared paper (5 mm, as `PaperPainter` draws it) as a picture.
fn picture(page: &Page, vp: &Viewport, square: f32) -> Vec<u8> {
    let mut rgb = vec![255u8; (vp.width * vp.height * 3) as usize];
    let mut tile = vec![0u8; vp.byte_len()];
    let (w, h) = (vp.width as f32 / vp.scale, vp.height as f32 / vp.scale);
    for k in 0..200 {
        let at = k as f32 * square;
        for line in [[vec2(at, -9.0), vec2(at, vp.origin.y + h + 9.0)], [vec2(-9.0, at), vec2(vp.origin.x + w + 9.0, at)]] {
            fill_contours(&polyline_contours(&line, 0.225, CapStyle::Round), 0x2400_0000, vp, &mut tile).expect("fill");
            blend(&mut rgb, &tile);
        }
    }
    render_tile(&page.view(), Layer::Ink, vp, 0, &mut tile).expect("render");
    blend(&mut rgb, &tile);
    rgb
}

/// Writes pictures of plots to `target/test-out/plot-*.png` to be looked at.
#[test]
fn plots_to_look_at() {
    let page = open("plot-look");
    let area = |l: f32, t: f32, r: f32, b: f32| format!("area {} {} {} {}\n", l * CM, t * CM, r * CM, b * CM);
    let mut sheet = String::new();
    sheet += &format!("origin {} {}\nticks {CM} {CM}\nunits 1 1\n", 7.0 * CM, 5.0 * CM);
    sheet += &area(1.0, 1.0, 13.0, 9.0);
    sheet += "axes ff1f1f1f 0.9\n";
    sheet += "graph ff1f1f1f 1.4 solid 0,5x^2-3x+1\n";
    sheet += "graph ff2563eb 1.4 solid 2sin(x)\n";
    sheet += "graph ffd9483b 1.4 solid 1/(x+3)\n";
    sheet += "tangent ff1f1f1f 1.0 dashed 2; 0,5x^2-3x+1\n";
    page.add_plot(&sheet, 1).expect("plot");
    let vp = viewport(Rect { l: 0.5 * CM, t: 0.5 * CM, r: 13.5 * CM, b: 9.5 * CM }, 3.0);
    write_png("plot-sheet.png", &vp, &picture(&page, &vp, CM / 2.0));
    let vp = viewport(Rect { l: 5.8 * CM, t: 2.8 * CM, r: 10.2 * CM, b: 6.2 * CM }, 9.0);
    write_png("plot-detail.png", &vp, &picture(&page, &vp, CM / 2.0));

    let page = open("plot-look-scales");
    let mut y = 0.0;
    for (ticks, units, decimal, extent) in [
        ((1.0, 1.0), "pi 0.5", ',', 6.0),
        ((0.5, 1.0), "1 10", ',', 6.0),
        ((1.0, 1.0), "0.25 1000", '.', 6.0),
        ((2.0, 2.0), "1 1", ',', 6.0),
        ((1.0, 1.0), "1.5707963 2", ',', 6.0),
        ((1.0, 1.0), "12345 0.0025", ',', 6.0),
    ] {
        let (tx, ty): (f32, f32) = ticks;
        let mut plot = format!("origin {} {}\nticks {} {}\nunits {units}\ndecimal {decimal}\n", 7.0 * CM, (y + 4.0) * CM, tx * CM, ty * CM);
        plot += &area(7.0 - extent, y + 0.5, 7.0 + extent, y + 7.5);
        plot += "axes ff1f1f1f 0.9\ngraph ff2563eb 1.4 solid sin(x)\nderivative ff2563eb 1.4 dashed sin(x)";
        page.add_plot(&plot, 1).expect("plot");
        y += 8.0;
    }
    let vp = viewport(Rect { l: 0.5 * CM, t: 0.0, r: 13.5 * CM, b: 24.0 * CM }, 2.2);
    write_png("plot-scales-1.png", &vp, &picture(&page, &vp, CM / 2.0));
    let vp = viewport(Rect { l: 0.5 * CM, t: 24.0 * CM, r: 13.5 * CM, b: 48.0 * CM }, 2.2);
    write_png("plot-scales-2.png", &vp, &picture(&page, &vp, CM / 2.0));

    // The alphabet, small as on the page and large.
    let page = open("plot-look-digits");
    let mut pen = Pen { origin: polyline::point(0.0, 0.0), strokes: Vec::new() };
    let ink = |width: f32| Ink { argb: 0xFF1F_1F1F, width };
    for (text, x, y, height, width) in [
        ("0123456789", 14.0, 30.0, 7.1, 0.9),
        ("-10 -2,5 0.75 -2π xy", 110.0, 30.0, 7.1, 0.9),
        ("0123456789", 14.0, 80.0, 28.0, 3.0),
        ("-,.πxy", 14.0, 124.0, 28.0, 3.0),
        ("36 1986 2074", 110.0, 124.0, 28.0, 3.0),
    ] {
        for line in digits::write(text, polyline::point(x, y), height) {
            pen.line(ink(width), &line);
        }
    }
    for data in pen.strokes {
        page.add_stroke(|id| Stroke::new(StrokeData { id, ..data }));
    }
    let vp = viewport(Rect { l: 0.0, t: 10.0, r: 320.0, b: 142.0 }, 5.0);
    write_png("plot-digits.png", &vp, &picture(&page, &vp, CM / 2.0));
}
