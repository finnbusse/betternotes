//! Rendering tests, the visual test sheet and the tile benchmark.

use std::sync::Arc;

use crate::backdrop::{self, Backdrop};
use crate::engine::Engine;
use crate::erase::{EraseMode, EraseSession};
use crate::geom::{vec2, Affine, Rect, Vec2};
use crate::model::{kind, Brush, Sample};
use crate::page::{Page, Replay};
use crate::raster;
use crate::render::{
    export_outlines, fill_contours, render_tile, render_tile_over, update_tile, Layer, Paper, TileUpdate, Viewport, RENDER_SKIP_SELECTED,
};
use crate::stroke::Contours;
use crate::testutil::{curve, draw, handwriting, line_samples, out_dir, temp_dir, Rng};

pub(crate) struct Fixture {
    pub engine: Engine,
    pub handle: u64,
    pub page: Arc<Page>,
}

pub(crate) fn fixture(name: &str) -> Fixture {
    let engine = Engine::new();
    let path = temp_dir(name).join("page.bnp");
    let handle = engine.page_open(path.to_str().expect("utf-8 path")).expect("open");
    let page = engine.page(handle).expect("page");
    Fixture { engine, handle, page }
}

fn flatten(samples: &[Sample]) -> Vec<f32> {
    samples.iter().flat_map(|s| [s.x, s.y, s.pressure, s.tilt, s.dt_ms]).collect()
}

/// Parses the `strokeAdd` wire format into `(reset, frozen, tail)`.
pub(crate) fn parse_wire(wire: &[f32]) -> (bool, Contours, Contours) {
    let (frozen_count, tail_count) = (wire[1] as usize, wire[2] as usize);
    let mut at = 3;
    let mut read = |count: usize| {
        let mut contours = Contours::new();
        for _ in 0..count {
            let n = wire[at] as usize;
            for p in wire[at + 1..at + 1 + 2 * n].chunks_exact(2) {
                contours.push(vec2(p[0], p[1]));
            }
            contours.close();
            at += 1 + 2 * n;
        }
        contours
    };
    let frozen = read(frozen_count);
    let tail = read(tail_count);
    assert_eq!(at, wire.len(), "wire format has trailing data");
    (wire[0] != 0.0, frozen, tail)
}

impl Fixture {
    /// Draws a stroke through the session API in batches of four samples. Returns the element
    /// id and the wet geometry (all frozen contours plus the last tail).
    pub fn draw(&self, brush: Brush, argb: u32, width: f32, samples: &[Sample]) -> (u64, Contours) {
        let stroke = self.engine.stroke_begin(self.handle, brush as i32, argb, width, 1.0, 0, 1_000).expect("begin");
        let mut wet = Contours::new();
        let mut last_tail = Contours::new();
        for batch in samples.chunks(4) {
            let wire = self.engine.stroke_add(stroke, &flatten(batch), batch.len(), &[], 0).expect("add");
            let (reset, frozen, tail) = parse_wire(&wire);
            assert!(!reset);
            wet.extend_from(&frozen, 0);
            last_tail = tail;
        }
        wet.extend_from(&last_tail, 0);
        let (id, dirty) = self.engine.stroke_end(stroke).expect("end");
        assert!(id != 0 && !dirty.is_empty());
        (id, wet)
    }

    pub fn tile(&self, layer: Layer, viewport: &Viewport, flags: u32) -> (bool, Vec<u8>) {
        // Pre-filled with garbage: the renderer must overwrite every byte.
        let mut pixels = vec![0xABu8; viewport.byte_len()];
        let drew = render_tile(&self.page.view(), layer, viewport, flags, &mut pixels).expect("render");
        (drew, pixels)
    }
}

pub(crate) fn viewport(area: Rect, scale: f32) -> Viewport {
    Viewport {
        origin: vec2(area.l, area.t),
        scale,
        width: (area.width() * scale).ceil() as u32,
        height: (area.height() * scale).ceil() as u32,
    }
}

fn pixel(pixels: &[u8], viewport: &Viewport, page_point: Vec2) -> [u8; 4] {
    let x = ((page_point.x - viewport.origin.x) * viewport.scale) as usize;
    let y = ((page_point.y - viewport.origin.y) * viewport.scale) as usize;
    let at = (y * viewport.width as usize + x) * 4;
    [pixels[at], pixels[at + 1], pixels[at + 2], pixels[at + 3]]
}

#[test]
fn wet_geometry_matches_committed_pixels_exactly() {
    let f = fixture("render-wet");
    let mut rng = Rng(11);
    let area = Rect { l: 0.0, t: 0.0, r: 220.0, b: 60.0 };
    for (i, brush) in [Brush::Fountain, Brush::Ballpoint, Brush::Felt, Brush::Highlighter].into_iter().enumerate() {
        let strokes = handwriting(vec2(10.0, 40.0), 10.0, 5, &mut rng);
        for (j, samples) in strokes.iter().enumerate() {
            let argb = 0xFF20_3040 + (i as u32) * 0x10_0000;
            let (id, wet) = f.draw(brush, argb, 1.2 + j as f32 * 0.7, samples);
            let vp = viewport(area, 3.0);
            let mut wet_pixels = vec![0u8; vp.byte_len()];
            fill_contours(&wet, argb, &vp, &mut wet_pixels).expect("fill");
            // Render only the new stroke: remove everything drawn before it via undo history
            // is not needed because each stroke is compared on a page of its own.
            let single = fixture("render-wet-single");
            let (_, _) = single.draw(brush, argb, 1.2 + j as f32 * 0.7, samples);
            let layer = if brush == Brush::Highlighter { Layer::Highlight } else { Layer::Ink };
            let (drew, committed) = single.tile(layer, &vp, 0);
            assert!(drew);
            assert!(wet_pixels == committed, "{brush:?} stroke {j} (id {id}): wet and committed pixels differ");

            // After a save/reload cycle the outline is rebuilt from the stored samples and
            // must still be pixel identical.
            assert!(single.page.save().expect("save"));
            let reloaded = Page::open(single.page.path()).expect("reload");
            let mut again = vec![0u8; vp.byte_len()];
            assert!(render_tile(&reloaded.view(), layer, &vp, 0, &mut again).expect("render"));
            assert!(again == committed, "{brush:?} stroke {j}: reloaded pixels differ");
        }
    }
}

#[test]
fn empty_tiles_are_cleared_and_reported() {
    let f = fixture("render-empty");
    let vp = viewport(Rect { l: 0.0, t: 0.0, r: 64.0, b: 64.0 }, 1.0);
    let (drew, pixels) = f.tile(Layer::Ink, &vp, 0);
    assert!(!drew && pixels.iter().all(|&b| b == 0), "an empty page clears the tile");

    f.draw(Brush::Ballpoint, 0xFF00_0000, 2.0, &line_samples(vec2(10.0, 10.0), vec2(50.0, 10.0), 1.0));
    f.draw(Brush::Highlighter, 0x80FF_E000, 10.0, &line_samples(vec2(10.0, 40.0), vec2(50.0, 40.0), 1.0));

    let (drew, pixels) = f.tile(Layer::Ink, &vp, 0);
    assert!(drew);
    assert_eq!(pixel(&pixels, &vp, vec2(30.0, 10.0)), [0, 0, 0, 255]);
    assert_eq!(pixel(&pixels, &vp, vec2(30.0, 40.0)), [0, 0, 0, 0], "highlighter is not on the ink layer");

    // Tiles next to the content: bounding boxes overlap for the diagonal neighbour only.
    for origin in [vec2(200.0, 0.0), vec2(0.0, 200.0), vec2(-100.0, -100.0)] {
        let far = Viewport { origin, ..vp };
        let (drew, pixels) = f.tile(Layer::Ink, &far, 0);
        assert!(!drew && pixels.iter().all(|&b| b == 0));
    }
    // A tile inside the stroke's bounding box that the ink does not touch is empty as well.
    f.draw(Brush::Ballpoint, 0xFF00_0000, 1.0, &line_samples(vec2(300.0, 300.0), vec2(400.0, 400.0), 1.0));
    let corner = Viewport { origin: vec2(370.0, 300.0), scale: 1.0, width: 20, height: 20 };
    assert!(!f.tile(Layer::Ink, &corner, 0).0, "culled by the per-contour bounds");

    // Invalid requests are errors, not crashes.
    let view = f.page.view();
    let mut small = vec![0u8; 16];
    assert!(render_tile(&view, Layer::Ink, &vp, 0, &mut small).is_err());
    let mut buffer = vec![0u8; vp.byte_len()];
    assert!(render_tile(&view, Layer::Ink, &Viewport { scale: f32::NAN, ..vp }, 0, &mut buffer).is_err());
    assert!(render_tile(&view, Layer::Ink, &Viewport { width: 0, ..vp }, 0, &mut buffer).is_err());
    assert!(Layer::from_code(2).is_err());
}

#[test]
fn highlight_layer_is_opaque_and_does_not_darken() {
    let f = fixture("render-highlight");
    let yellow = 0x66FF_E100;
    f.draw(Brush::Highlighter, yellow, 12.0, &line_samples(vec2(10.0, 30.0), vec2(90.0, 30.0), 1.0));
    f.draw(Brush::Highlighter, yellow, 12.0, &line_samples(vec2(50.0, 10.0), vec2(50.0, 50.0), 1.0));
    let vp = viewport(Rect { l: 0.0, t: 0.0, r: 100.0, b: 60.0 }, 2.0);
    let (drew, pixels) = f.tile(Layer::Highlight, &vp, 0);
    assert!(drew);
    let single = pixel(&pixels, &vp, vec2(20.0, 30.0));
    let crossing = pixel(&pixels, &vp, vec2(50.0, 30.0));
    assert_eq!(single, [0xFF, 0xE1, 0x00, 0xFF], "opaque regardless of the stroke alpha");
    assert_eq!(crossing, single, "overlap does not darken");
    assert_eq!(pixel(&pixels, &vp, vec2(20.0, 50.0)), [0, 0, 0, 0]);
    assert!(!f.tile(Layer::Ink, &vp, 0).0);
    assert_eq!(f.page.element_count(kind::HIGHLIGHT), 2);
    assert_eq!(f.page.element_count(kind::STROKE), 0);
}

#[test]
fn translucent_ink_blends_and_replay_dims() {
    let f = fixture("render-blend");
    let red = 0x80FF_0000;
    f.draw(Brush::Ballpoint, red, 8.0, &line_samples(vec2(10.0, 20.0), vec2(90.0, 20.0), 1.0));
    f.draw(Brush::Ballpoint, red, 8.0, &line_samples(vec2(50.0, 5.0), vec2(50.0, 35.0), 1.0));
    f.draw(Brush::Ballpoint, 0xFF00_00FF, 8.0, &line_samples(vec2(10.0, 50.0), vec2(90.0, 50.0), 1.0));
    let vp = viewport(Rect { l: 0.0, t: 0.0, r: 100.0, b: 60.0 }, 2.0);
    let (_, pixels) = f.tile(Layer::Ink, &vp, 0);
    let single = pixel(&pixels, &vp, vec2(20.0, 20.0));
    let crossing = pixel(&pixels, &vp, vec2(50.0, 20.0));
    assert_eq!(single, [128, 0, 0, 128], "premultiplied half-transparent red");
    assert!(crossing[3] > 185 && crossing[3] < 197, "two translucent strokes accumulate: {crossing:?}");
    assert_eq!(pixel(&pixels, &vp, vec2(20.0, 50.0)), [0, 0, 255, 255]);

    // All strokes were created at t=1000; dim them with a replay window around that time.
    let dirty = f.page.set_replay(Some(Replay { start_ms: 0, end_ms: 2_000, cursor_ms: 500 }));
    assert!(!dirty.is_empty());
    let (_, dimmed) = f.tile(Layer::Ink, &vp, 0);
    assert_eq!(pixel(&dimmed, &vp, vec2(20.0, 50.0)), [0, 0, 64, 64], "25 % opacity");
    f.page.set_replay(Some(Replay { start_ms: 0, end_ms: 2_000, cursor_ms: 1_000 }));
    let (_, played) = f.tile(Layer::Ink, &vp, 0);
    assert!(played == pixels, "elements at or before the cursor render normally");
}

#[test]
fn skip_selected_flag_without_selection_changes_nothing() {
    let f = fixture("render-skip");
    f.draw(Brush::Felt, 0xFF12_3456, 3.0, &line_samples(vec2(10.0, 10.0), vec2(50.0, 30.0), 1.0));
    let vp = viewport(Rect { l: 0.0, t: 0.0, r: 64.0, b: 64.0 }, 2.0);
    assert!(f.tile(Layer::Ink, &vp, 0).1 == f.tile(Layer::Ink, &vp, RENDER_SKIP_SELECTED).1);
}

/// A tile as the app keeps it: its pixels and the view they were rendered from.
struct Kept<'a> {
    viewport: Viewport,
    layer: Layer,
    flags: u32,
    backdrop: Option<&'a Backdrop<'a>>,
    view: u64,
    pixels: Vec<u8>,
}

impl Kept<'_> {
    /// Brings the tile up to date and compares it with a new one.
    fn update(&mut self, page: &Page, what: &str) -> TileUpdate {
        let now = page.view();
        let base = page.view_with(self.view);
        let old = self.pixels.clone();
        let done = update_tile(base.as_deref(), &now, self.layer, &self.viewport, self.flags, self.backdrop, &mut self.pixels).expect("update");
        let mut fresh = vec![0xABu8; self.viewport.byte_len()];
        let drew = render_tile_over(&now, self.layer, &self.viewport, self.flags, self.backdrop, &mut fresh).expect("render");
        assert!(self.pixels == fresh, "{what}: {:?} {:?} flags {:x} differs from a new tile", self.layer, self.viewport, self.flags);
        match done {
            TileUpdate::Same => assert!(self.pixels == old, "{what}"),
            TileUpdate::Drawn => assert!(drew, "{what}"),
            TileUpdate::Empty => assert!(!drew, "{what}"),
        }
        self.view = now.id;
        done
    }
}

/// Everything that can happen to the ink of a page, at random.
fn change_page(f: &Fixture, rng: &mut Rng, area: &Rect) -> &'static str {
    let page = &f.page;
    let mut at = || vec2(rng.range(area.l - 20.0, area.r), rng.range(area.t - 20.0, area.b));
    let (p, q) = (at(), at());
    let (pick, amount) = (rng.range(0.0, 20.0) as u32, rng.unit());
    let brushes = [Brush::Fountain, Brush::Ballpoint, Brush::Felt, Brush::Highlighter, Brush::Pencil, Brush::Shape];
    let brush = brushes[(rng.range(0.0, 6.0) as usize).min(5)];
    let colors = [0xFF20_3040, 0xFF00_0000, 0xFFFF_FFFF, 0x80C0_2020, 0xFF2A_2A2A, 0x6011_1111];
    let argb = colors[(rng.range(0.0, 6.0) as usize).min(5)];
    match pick {
        0..=7 => {
            for samples in handwriting(p, 6.0 + 10.0 * amount, 1 + (amount * 3.0) as usize, rng) {
                f.draw(brush, argb, 0.6 + 6.0 * amount * amount, &samples);
            }
            "handwriting"
        }
        8 => {
            f.draw(brush, argb, 1.0 + 12.0 * amount, &line_samples(p, q, 1.5));
            "a line"
        }
        9 => {
            f.draw(brush, argb, 3.0, &[Sample::at(p).expect("finite")]);
            "a dot"
        }
        10 | 11 => {
            let mode = if pick == 10 { EraseMode::Stroke } else { EraseMode::Pixel };
            let mut session = EraseSession::new(page.clone(), mode, 1.0 + 6.0 * amount, kind::STROKES).expect("session");
            session.move_to(&[p.x, p.y, q.x, q.y], 2).expect("move");
            "erasing"
        }
        12 | 13 => {
            for _ in 0..1 + (amount * 6.0) as usize {
                page.undo();
            }
            "undo"
        }
        14 => {
            for _ in 0..1 + (amount * 4.0) as usize {
                page.redo();
            }
            "redo"
        }
        15 => {
            page.select_rect(Rect::from_corners(p, q), kind::ALL);
            "a selection"
        }
        16 => {
            page.select_rect(Rect::from_corners(p, q), kind::STROKES);
            page.selection_transform(&Affine::scale_rotate_about(p, 0.7 + 0.6 * amount, amount)).expect("finite");
            "a moved selection"
        }
        17 => {
            page.select_rect(Rect::from_corners(p, q), kind::STROKES);
            page.selection_reorder(amount < 0.5);
            page.selection_clear();
            "another order"
        }
        18 => {
            page.select_rect(Rect::from_corners(p, q), kind::STROKES);
            let copy = page.selection_copy();
            if amount < 0.4 {
                page.selection_delete();
            } else if amount < 0.7 {
                page.selection_set_color(argb);
            }
            page.paste(&copy, q, 5).expect("finite");
            "cut and paste"
        }
        _ => {
            page.selection_clear();
            page.add_box(kind::TEXT, Affine::translation(p.x, p.y), 50.0, 30.0, "text".into(), 0).expect("box");
            "a text box"
        }
    }
}

#[test]
fn an_updated_tile_is_a_new_tile_bit_by_bit() {
    let polygon = [vec2(90.0, 20.0), vec2(300.0, 60.0), vec2(180.0, 180.0), vec2(60.0, 120.0)].to_vec();
    let bounds = Rect::from_points(polygon.iter().copied());
    let levels = std::slice::from_ref(&polygon);
    let bytes = backdrop::encode(&[(vec2(0.0, 0.0), bounds, &backdrop::encode_part([levels; backdrop::LEVELS])[..])]);
    let everywhere = Rect { l: f32::NEG_INFINITY, t: f32::NEG_INFINITY, r: f32::INFINITY, b: f32::INFINITY };
    let field = Backdrop::parse(&bytes, &everywhere).expect("backdrop");
    let mut counts = [0usize; 3];
    for seed in 0..10u64 {
        // A whiteboard has no end: numbers are coarser out there.
        let corner = if seed % 3 == 2 { vec2(30_000.0, -20_000.0) } else { vec2(0.0, 0.0) };
        let area = Rect::from_corners(corner, corner + vec2(240.0, 200.0));
        let f = fixture("update-tile");
        let mut rng = Rng(0xA5A5_0101 + seed * 7919);
        let mut tiles = Vec::new();
        for (layer, flags, backdrop) in [
            (Layer::Ink, 0, None),
            (Layer::Highlight, Paper::flags(0x0016_181C), None),
            (Layer::Ink, Paper::flags(0x0016_181C), Some(&field)),
            (Layer::Ink, Paper::flags(0x00FF_FFFF) | RENDER_SKIP_SELECTED, None),
            (Layer::Highlight, RENDER_SKIP_SELECTED, None),
        ] {
            let scale = 0.4 * 2f32.powf(rng.range(0.0, 4.0));
            let origin = corner + vec2(rng.range(-30.0, 120.0), rng.range(-30.0, 100.0));
            let viewport = Viewport { origin, scale, width: 128 + rng.range(0.0, 80.0) as u32, height: 160 };
            tiles.push(Kept { viewport, layer, flags, backdrop, view: 0, pixels: vec![0xABu8; viewport.byte_len()] });
        }
        for _ in 0..60 {
            let what = change_page(&f, &mut rng, &area);
            for tile in &mut tiles {
                // Not every tile is rendered after every change.
                if rng.unit() < 0.7 {
                    counts[tile.update(&f.page, what) as usize] += 1;
                }
            }
        }
        // While a recording is replayed nothing is kept.
        f.page.set_replay(Some(Replay { start_ms: 0, end_ms: 2_000, cursor_ms: 500 }));
        for tile in &mut tiles {
            tile.update(&f.page, "the replay");
        }
        f.page.set_replay(None);
        for tile in &mut tiles {
            tile.update(&f.page, "the end of the replay");
        }
    }
    assert!(counts.iter().all(|&count| count > 50), "every case happens: {counts:?}");
}

#[test]
fn a_new_stroke_on_a_full_tile_draws_only_what_it_touches() {
    let f = fixture("update-count");
    let mut rng = Rng(3);
    for line in 0..9 {
        for samples in handwriting(vec2(5.0, 15.0 + 18.0 * line as f32), 8.0, 16, &mut rng) {
            f.draw(Brush::Fountain, 0xFF20_3040, 1.2, &samples);
        }
    }
    let viewport = Viewport { origin: vec2(0.0, 0.0), scale: 3.0, width: 512, height: 512 };
    let mut pixels = vec![0u8; viewport.byte_len()];
    let contours = |work: &mut dyn FnMut()| {
        let before = raster::CONTOURS.get();
        work();
        raster::CONTOURS.get() - before
    };
    let whole = contours(&mut || drop(render_tile(&f.page.view(), Layer::Ink, &viewport, 0, &mut pixels)));
    let base = f.page.view();
    let samples = handwriting(vec2(60.0, 95.0), 8.0, 1, &mut rng).remove(0);
    f.draw(Brush::Fountain, 0xFF20_3040, 1.2, &samples);
    let update = contours(&mut || {
        let done = update_tile(Some(&base), &f.page.view(), Layer::Ink, &viewport, 0, None, &mut pixels).expect("update");
        assert_eq!(done, TileUpdate::Drawn);
    });
    println!("contours: whole tile {whole}, after one more letter {update}");
    assert!(whole > 500 && update * 12 < whole, "{update} of {whole} contours");

    // A letter on the other layer, or outside of the tile, costs nothing at all.
    let base = f.page.view();
    f.draw(Brush::Highlighter, 0xFFFF_E000, 9.0, &samples);
    f.draw(Brush::Fountain, 0xFF20_3040, 1.2, &line_samples(vec2(400.0, 400.0), vec2(420.0, 400.0), 1.0));
    let update = contours(&mut || {
        let done = update_tile(Some(&base), &f.page.view(), Layer::Ink, &viewport, 0, None, &mut pixels).expect("update");
        assert_eq!(done, TileUpdate::Same);
    });
    assert_eq!(update, 0);
}

#[test]
fn exported_outlines_follow_the_documented_layout() {
    let f = fixture("render-export");
    f.draw(Brush::Fountain, 0xFF11_2233, 2.0, &line_samples(vec2(10.0, 10.0), vec2(120.0, 30.0), 1.0));
    f.draw(Brush::Highlighter, 0x80FF_FF00, 10.0, &line_samples(vec2(10.0, 40.0), vec2(50.0, 40.0), 1.0));
    f.draw(Brush::Ballpoint, 0xFF44_5566, 1.0, &[Sample::quantized(5.0, 5.0, 0.5, 0.0, 0.0).expect("finite")]);
    let view = f.page.view();
    for (layer, colours) in [(Layer::Ink, vec![0xFF11_2233u32, 0xFF44_5566]), (Layer::Highlight, vec![0x80FF_FF00])] {
        let bytes = export_outlines(&view, layer);
        let mut at = 0;
        let u32_at = |at: &mut usize| {
            let v = u32::from_le_bytes(bytes[*at..*at + 4].try_into().expect("4 bytes"));
            *at += 4;
            v
        };
        assert_eq!(u32_at(&mut at) as usize, colours.len());
        for colour in colours {
            assert_eq!(u32_at(&mut at), colour);
            let contour_count = u32_at(&mut at);
            assert!(contour_count >= 1);
            for _ in 0..contour_count {
                let n = u32_at(&mut at) as usize;
                assert!(n >= 3);
                for value in bytes[at..at + n * 8].chunks_exact(4) {
                    assert!(f32::from_le_bytes(value.try_into().expect("4 bytes")).is_finite());
                }
                at += n * 8;
            }
        }
        assert_eq!(at, bytes.len());
    }
}

// ---------------------------------------------------------------------------------------------
// Test sheet
// ---------------------------------------------------------------------------------------------

/// Composites the two layers over white paper the way the app does (highlight multiplied,
/// ink on top) and returns RGB pixels.
fn composite(page: &Page, vp: &Viewport) -> Vec<u8> {
    let view = page.view();
    let mut highlight = vec![0u8; vp.byte_len()];
    let mut ink = vec![0u8; vp.byte_len()];
    render_tile(&view, Layer::Highlight, vp, 0, &mut highlight).expect("highlight");
    render_tile(&view, Layer::Ink, vp, 0, &mut ink).expect("ink");
    let mut rgb = Vec::with_capacity(vp.byte_len() / 4 * 3);
    for (h, i) in highlight.chunks_exact(4).zip(ink.chunks_exact(4)) {
        for c in 0..3 {
            let paper = 250u32;
            // multiply: paper * (1 - a + premultiplied colour)
            let lit = paper * (255 - u32::from(h[3]) + u32::from(h[c])) / 255;
            let out = u32::from(i[c]) + lit * (255 - u32::from(i[3])) / 255;
            rgb.push(out.min(255) as u8);
        }
    }
    rgb
}

pub(crate) fn write_png(name: &str, vp: &Viewport, rgb: &[u8]) {
    let path = out_dir().join(name);
    let file = std::io::BufWriter::new(std::fs::File::create(&path).expect("create png"));
    let mut encoder = png::Encoder::new(file, vp.width, vp.height);
    encoder.set_color(png::ColorType::Rgb);
    encoder.set_depth(png::BitDepth::Eight);
    encoder.write_header().and_then(|mut w| w.write_image_data(rgb)).expect("write png");
    println!("wrote {}", path.display());
}

/// Fills a page with the test sheet content and returns the areas worth a close look.
fn build_sheet(f: &Fixture) -> Vec<(&'static str, Rect)> {
    let mut rng = Rng(2024);
    let ink = 0xFF14_1E3C;
    let brushes = [Brush::Fountain, Brush::Ballpoint, Brush::Felt];
    let widths = [0.7, 1.3, 2.2, 3.6];
    let mut y = 34.0;
    for brush in brushes {
        for width in widths {
            for samples in handwriting(vec2(24.0, y), 9.0, 15, &mut rng) {
                f.draw(brush, ink, width, &samples);
            }
            y += 30.0;
        }
        y += 8.0;
    }
    let text_bottom = y;

    // Highlighter over handwriting, crossing itself.
    for samples in handwriting(vec2(24.0, y + 6.0), 9.0, 14, &mut rng) {
        f.draw(Brush::Ballpoint, ink, 1.1, &samples);
    }
    let marker = |a: Vec2, b: Vec2, argb: u32, width: f32| {
        let path = curve(|t| a.lerp(b, t) + vec2(0.0, (t * 9.0).sin() * 1.2), 1.0);
        f.draw(Brush::Highlighter, argb, width, &draw(&path, 260.0, &mut Rng(5)));
    };
    marker(vec2(24.0, y - 2.0), vec2(250.0, y), 0xFFFF_E24A, 14.0);
    marker(vec2(200.0, y + 2.0), vec2(330.0, y - 4.0), 0xFF7C_E6A0, 14.0);
    marker(vec2(300.0, y - 14.0), vec2(318.0, y + 16.0), 0xFFFF_E24A, 9.0);
    y += 44.0;

    // Tight curls, dots and fast sparse strokes for every brush.
    let detail_top = y - 16.0;
    for (column, brush) in [Brush::Fountain, Brush::Ballpoint, Brush::Felt, Brush::Highlighter].into_iter().enumerate() {
        let x = 30.0 + column as f32 * 135.0;
        let width = if brush == Brush::Highlighter { 7.0 } else { 3.0 };
        let colour = if brush == Brush::Highlighter { 0xFFFF_9EC4 } else { ink };
        // spiral into a tight curl
        let spiral = curve(|t| vec2(x + 14.0, y + 12.0) + vec2(11.0 - 0.52 * t, 0.0).rotated(t * 1.3), 20.0);
        f.draw(brush, colour, width, &draw(&spiral, 110.0, &mut rng));
        // scribble with sharp reversals
        let zig = curve(|t| vec2(x + 36.0 + 3.0 * t, y + 12.0 + 11.0 * (t * 4.2).sin().signum() * ((t * 4.2).sin().abs().powf(0.6))), 9.0);
        f.draw(brush, colour, width * 0.6, &draw(&zig, 200.0, &mut rng));
        // dots of growing pressure
        for k in 0..4 {
            let p = vec2(x + 74.0 + k as f32 * 9.0, y + 4.0);
            let tap: Vec<Sample> =
                (0..3).filter_map(|i| Sample::quantized(p.x, p.y, 0.2 + 0.25 * k as f32, 0.0, i as f32 * 4.0)).collect();
            f.draw(brush, colour, width, &tap);
        }
        // fast flick sampled sparsely (60 Hz finger-like input): must be round, not polygonal
        let flick = curve(|t| vec2(x + 72.0, y + 22.0) + vec2(16.0 * t, 0.0) + vec2(9.0, 0.0).rotated(-t * 5.5) - vec2(9.0, 0.0), 1.0);
        let sparse: Vec<Sample> = flick
            .iter()
            .step_by(125)
            .enumerate()
            .filter_map(|(i, p)| Sample::quantized(p.x, p.y, 0.5, 0.0, i as f32 * 16.0))
            .collect();
        f.draw(brush, colour, width * 0.5, &sparse);
    }
    y += 40.0;

    vec![
        ("sheet-fountain.png", Rect { l: 16.0, t: 10.0, r: 300.0, b: 138.0 }),
        ("sheet-ballpoint-felt.png", Rect { l: 16.0, t: 136.0, r: 300.0, b: text_bottom - 4.0 }),
        ("sheet-details.png", Rect { l: 16.0, t: text_bottom - 22.0, r: 566.0, b: y }),
        ("sheet-zoom.png", Rect { l: 20.0, t: detail_top, r: 160.0, b: detail_top + 44.0 }),
    ]
}

#[test]
fn render_test_sheet() {
    let f = fixture("sheet");
    let crops = build_sheet(&f);
    let bounds = f.page.content_bounds().expect("content");
    assert!(bounds.width() > 300.0 && bounds.height() > 300.0);
    for (name, area) in crops {
        let scale = if name == "sheet-zoom.png" { 14.0 } else if name == "sheet-details.png" { 3.0 } else { 5.0 };
        let vp = viewport(area, scale);
        let rgb = composite(&f.page, &vp);
        let inked = rgb.chunks_exact(3).filter(|px| px[0] < 128).count();
        assert!(inked > 500, "{name}: only {inked} dark pixels");
        write_png(name, &vp, &rgb);
    }
}

// ---------------------------------------------------------------------------------------------
// Benchmark
// ---------------------------------------------------------------------------------------------

pub(crate) fn time_ms(rounds: u32, mut f: impl FnMut()) -> f64 {
    f();
    let start = std::time::Instant::now();
    for _ in 0..rounds {
        f();
    }
    start.elapsed().as_secs_f64() * 1e3 / f64::from(rounds)
}

#[test]
#[ignore = "benchmark: cargo test -p bn-core --release -- --ignored --nocapture bench"]
fn bench_tile_and_load() {
    let f = fixture("bench");
    let mut rng = Rng(77);
    // A 512 px tile at 2 px/pt shows 256 x 256 pt; fill it with ~300 strokes of handwriting.
    let mut count = 0;
    let mut y = 14.0;
    while y < 256.0 {
        for samples in handwriting(vec2(4.0, y), 6.0, 20, &mut rng) {
            if samples.iter().all(|s| s.x < 256.0) {
                f.draw(Brush::Fountain, 0xFF10_2040, 1.2, &samples);
                count += 1;
            }
        }
        y += 15.5;
    }
    let vp = Viewport { origin: vec2(0.0, 0.0), scale: 2.0, width: 512, height: 512 };
    let view = f.page.view();
    let vertices: usize = view.elements.iter().filter_map(|e| e.as_stroke()).map(|s| s.outline().contours.vertex_count()).sum();
    let mut pixels = vec![0u8; vp.byte_len()];
    let tile = time_ms(200, || {
        render_tile(&view, Layer::Ink, &vp, 0, &mut pixels).expect("render");
    });
    println!("tile 512x512 @2x, {count} strokes, {vertices} outline vertices: {tile:.2} ms");
    let hi = Viewport { origin: vec2(60.0, 60.0), scale: 6.0, width: 512, height: 512 };
    let zoomed = time_ms(200, || {
        render_tile(&view, Layer::Ink, &hi, 0, &mut pixels).expect("render");
    });
    println!("tile 512x512 @6x (zoomed in): {zoomed:.2} ms");
    let empty = Viewport { origin: vec2(5000.0, 5000.0), ..vp };
    let culled = time_ms(200, || {
        render_tile(&view, Layer::Ink, &empty, 0, &mut pixels).expect("render");
    });
    println!("empty tile (culled): {culled:.3} ms");

    // A page with 5 000 strokes: save, load (no outlines), first full render.
    let big = fixture("bench-big");
    let mut strokes = Vec::new();
    let mut y = 20.0;
    while strokes.len() < 5000 {
        strokes.extend(handwriting(vec2(10.0, y), 6.0, 60, &mut rng));
        y += 15.0;
    }
    strokes.truncate(5000);
    for samples in &strokes {
        big.draw(Brush::Fountain, 0xFF10_2040, 1.2, samples);
    }
    let samples: usize = strokes.iter().map(Vec::len).sum();
    let start = std::time::Instant::now();
    assert!(big.page.save().expect("save"));
    let save = start.elapsed().as_secs_f64() * 1e3;
    let size = std::fs::metadata(big.page.path()).expect("stat").len();
    let load = time_ms(20, || {
        std::hint::black_box(Page::open(big.page.path()).expect("load"));
    });
    println!("5000 strokes ({samples} samples): file {size} bytes, save {save:.1} ms, load {load:.2} ms");
    let reloaded = Page::open(big.page.path()).expect("load");
    let start = std::time::Instant::now();
    let built: usize = reloaded.view().elements.iter().filter_map(|e| e.as_stroke()).map(|s| s.outline().contours.len()).sum();
    println!("building all 5000 outlines ({built} contours): {:.1} ms", start.elapsed().as_secs_f64() * 1e3);
}

// ---------------------------------------------------------------------------------------------
// Cross-check against a reference rasteriser
// ---------------------------------------------------------------------------------------------

#[test]
fn rasteriser_agrees_with_tiny_skia_on_stroke_outlines() {
    let mut rng = Rng(5150);
    let area = Rect { l: 0.0, t: 0.0, r: 150.0, b: 44.0 };
    let cases = [(Brush::Fountain, 1.4, 3.0), (Brush::Ballpoint, 3.0, 2.0), (Brush::Highlighter, 8.0, 1.5), (Brush::Felt, 0.8, 5.0)];
    for (brush, width, scale) in cases {
        // A whole line of handwriting on a page, self-overlaps and tight curls included.
        let f = fixture("raster-reference");
        let mut contours = Contours::new();
        for samples in handwriting(vec2(6.0, 30.0), 9.0, 10, &mut rng) {
            contours.extend_from(&f.draw(brush, 0xFF00_0000, width, &samples).1, 0);
        }
        let vp = viewport(area, scale);
        let layer = if brush == Brush::Highlighter { Layer::Highlight } else { Layer::Ink };
        let mine = f.tile(layer, &vp, 0).1;

        // Reference: the true union, supersampled 4x in each direction on top of tiny-skia's
        // own anti-aliasing (256 samples per pixel).
        let oversample = 4usize;
        let mut builder = tiny_skia::PathBuilder::new();
        for contour in contours.iter() {
            for (i, p) in contour.chunks_exact(2).enumerate() {
                let (x, y) = ((p[0] - area.l) * scale * oversample as f32, (p[1] - area.t) * scale * oversample as f32);
                if i == 0 {
                    builder.move_to(x, y);
                } else {
                    builder.line_to(x, y);
                }
            }
            builder.close();
        }
        let path = builder.finish().expect("path");
        let (w, h) = (vp.width as usize, vp.height as usize);
        let mut big = tiny_skia::Pixmap::new((w * oversample) as u32, (h * oversample) as u32).expect("pixmap");
        let mut paint = tiny_skia::Paint::default();
        paint.set_color_rgba8(0, 0, 0, 255);
        paint.anti_alias = true;
        big.fill_path(&path, &paint, tiny_skia::FillRule::Winding, tiny_skia::Transform::identity(), None);
        let reference = |x: usize, y: usize| -> i32 {
            let mut sum = 0u32;
            for sy in 0..oversample {
                let row = (y * oversample + sy) * w * oversample;
                for sx in 0..oversample {
                    sum += u32::from(big.data()[(row + x * oversample + sx) * 4 + 3]);
                }
            }
            ((sum + 8) / 16) as i32
        };

        let (mut total, mut worst, mut inked, mut outliers) = (0u64, 0i32, 0u64, 0u32);
        for y in 0..h {
            for x in 0..w {
                let (got, want) = (i32::from(mine[(y * w + x) * 4 + 3]), reference(x, y));
                let diff = (got - want).abs();
                total += diff as u64;
                worst = worst.max(diff);
                inked += u64::from(want > 0);
                outliers += u32::from(diff > 12);
                // No ink outside the union; inside, only pixels with crossing boundaries
                // may fall short of full coverage.
                assert!(want != 255 || got >= 185, "{brush:?}: hole where the reference is solid ({got})");
                assert!(want != 0 || got <= 5, "{brush:?}: ink where the reference is empty ({got})");
            }
        }
        let mean = total as f64 / inked as f64;
        println!("{brush:?}: mean {mean:.2} over {inked} px, worst {worst}, {outliers} outliers");
        // Edge pixels agree to within a few levels; the few outliers are pixels in which two
        // unrelated boundaries cross (see `raster`).
        assert!(inked > 800 && mean < 1.0 && worst <= 70 && u64::from(outliers) * 200 < inked, "{brush:?}: mean {mean:.2}, worst {worst}, {outliers} outliers of {inked}");
    }
}
