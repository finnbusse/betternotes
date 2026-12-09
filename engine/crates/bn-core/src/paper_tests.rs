//! Ink on its paper: neutral ink that would not contrast with the paper a tile is shown on is
//! drawn in the contrasting neutral, and nothing stored changes.

use crate::geom::{vec2, Rect};
use crate::model::Brush;
use crate::page::Replay;
use crate::render::{export_outlines, render_selection, Layer, Paper, RENDER_PAPER, RENDER_SKIP_SELECTED};
use crate::render_tests::{fixture, viewport, Fixture};
use crate::testutil::line_samples;

/// `PaperColors.INK`, `PaperColors.SLATE`, `PaperColors.WHITE`, `PaperColors.IVORY`.
const INK_PAPER: u32 = 0xFF16_181C;
const SLATE_PAPER: u32 = 0xFF2B_2F36;
const WHITE_PAPER: u32 = 0xFFFF_FFFF;
const IVORY_PAPER: u32 = 0xFFFB_F7EC;

const ON_DARK: u32 = 0xFFF1_EFEA;
const ON_LIGHT: u32 = 0xFF1F_1F1F;

/// Strokes of every kind of ink, one per row: `(brush, colour, width)`.
const ROWS: [(Brush, u32, f32); 11] = [
    (Brush::Ballpoint, 0xFF1F_1F1F, 3.0),   // the default ink
    (Brush::Fountain, 0xFF00_0000, 4.0),    // black
    (Brush::Felt, 0x8011_1111, 4.0),        // translucent near-black
    (Brush::Ballpoint, 0xFFF1_EFEA, 3.0),   // the default ink of dark paper
    (Brush::Felt, 0xFFFF_FFFF, 4.0),        // white
    (Brush::Ballpoint, 0xFF80_8080, 3.0),   // a grey that contrasts with white and with ink paper
    (Brush::Felt, 0xFFD0_3030, 4.0),        // red
    (Brush::Fountain, 0xFF14_1E3C, 4.0),    // dark blue ink
    (Brush::Pencil, 0xFF2A_2A2A, 5.0),      // graphite
    (Brush::Pencil, 0xFF1E_50B4, 5.0),      // a coloured pencil
    (Brush::Shape, 0xFF1F_1F1F, 2.5),       // a shape in the default ink
];

fn row_y(row: usize) -> f32 {
    12.0 + 14.0 * row as f32
}

fn area() -> Rect {
    Rect { l: 0.0, t: 0.0, r: 180.0, b: row_y(ROWS.len()) + 18.0 }
}

/// A page with every row drawn in `colour(stored colour)` and a grey highlighter below.
fn page(name: &str, colour: impl Fn(u32) -> u32) -> (Fixture, Vec<u64>) {
    let f = fixture(name);
    let mut ids = Vec::new();
    for (row, &(brush, argb, width)) in ROWS.iter().enumerate() {
        let y = row_y(row);
        ids.push(f.draw(brush, colour(argb), width, &line_samples(vec2(12.0, y), vec2(168.0, y), 1.5)).0);
    }
    let y = row_y(ROWS.len());
    ids.push(f.draw(Brush::Highlighter, 0x6622_2222, 10.0, &line_samples(vec2(12.0, y), vec2(168.0, y), 1.5)).0);
    (f, ids)
}

fn stored_colours(f: &Fixture) -> Vec<u32> {
    f.page.view().elements.iter().filter_map(|e| e.as_stroke()).map(|s| s.argb).collect()
}

#[test]
fn rule_is_the_rule_of_the_app() {
    let (ink, slate) = (Paper::new(INK_PAPER), Paper::new(SLATE_PAPER));
    let (white, ivory) = (Paper::new(WHITE_PAPER), Paper::new(IVORY_PAPER));

    // Neutral ink too close to the paper becomes the contrasting neutral, alpha kept.
    for dark in [ink, slate] {
        assert_eq!(dark.ink(0xFF1F_1F1F), ON_DARK);
        assert_eq!(dark.ink(0xFF00_0000), ON_DARK);
        assert_eq!(dark.ink(0x9E2A_2A2A), 0x9EF1_EFEA, "the tone of a pencil stroke is kept");
        assert_eq!(dark.ink(0x0000_0000), 0x00F1_EFEA);
        // Ink that contrasts stays exactly as stored.
        assert_eq!(dark.ink(ON_DARK), ON_DARK);
        assert_eq!(dark.ink(0xFFFF_FFFF), 0xFFFF_FFFF);
    }
    for light in [white, ivory] {
        assert_eq!(light.ink(0xFFFF_FFFF), ON_LIGHT);
        assert_eq!(light.ink(ON_DARK), ON_LIGHT);
        assert_eq!(light.ink(0x80F1_EFEA), 0x801F_1F1F);
        assert_eq!(light.ink(ON_LIGHT), ON_LIGHT);
        assert_eq!(light.ink(0xFF00_0000), 0xFF00_0000);
    }

    // Greys are judged by their distance to the paper at hand.
    assert_eq!(ink.ink(0xFF80_8080), 0xFF80_8080, "0.50 against 0.09");
    assert_eq!(slate.ink(0xFF80_8080), ON_DARK, "0.50 against 0.18");
    assert_eq!(white.ink(0xFF80_8080), 0xFF80_8080, "0.50 against 1.0");
    assert_eq!(white.ink(0xFFA0_A0A0), ON_LIGHT, "0.63 against 1.0");

    // Coloured ink is never touched; a channel spread of 36 is the last neutral.
    for colour in [0xFFD0_3030, 0xFF14_1E3C, 0xFF1E_50B4, 0xFF00_3C00, 0x80FF_E100, 0xFF00_0025] {
        for paper in [ink, slate, white, ivory] {
            assert_eq!(paper.ink(colour), colour, "{colour:08X}");
        }
    }
    assert_eq!(ink.ink(0xFF00_0024), ON_DARK);
    assert_eq!(ink.ink(0xFF24_0000), ON_DARK);

    // Applying the rule twice changes nothing (a wet stroke already has the shown colour).
    for paper in [ink, slate, white, ivory] {
        for grey in 0..=255u32 {
            let stored = 0xFF00_0000 | grey * 0x01_0101;
            let once = paper.ink(stored);
            assert_eq!(paper.ink(once), once, "{stored:08X}");
            assert!(once == stored || once == ON_DARK || once == ON_LIGHT);
        }
    }

    // The paper travels in the render flags next to the other bits.
    assert_eq!(Paper::flags(INK_PAPER), RENDER_PAPER | 0x16_181C << 8);
    assert_eq!(Paper::from_flags(Paper::flags(INK_PAPER) | RENDER_SKIP_SELECTED), Some(ink));
    assert_eq!(Paper::from_flags(Paper::flags(WHITE_PAPER)), Some(white));
    assert_eq!(Paper::from_flags(0), None);
    assert_eq!(Paper::from_flags(RENDER_SKIP_SELECTED | 0xFFFF_FF00), None, "no paper without its bit");
}

#[test]
fn tiles_show_neutral_ink_readable_on_their_paper() {
    let (stored, _) = page("paper-stored", |argb| argb);
    let vp = viewport(area(), 3.0);
    let colours = stored_colours(&stored);
    let (_, as_stored) = stored.tile(Layer::Ink, &vp, 0);

    for paper_colour in [INK_PAPER, SLATE_PAPER, WHITE_PAPER, IVORY_PAPER] {
        let paper = Paper::new(paper_colour);
        // What the rule shows is, byte for byte, a page whose ink was drawn in those colours:
        // pens, translucent ink, pencil grain and tone, shapes.
        let (expected, _) = page("paper-expected", |argb| paper.ink(argb));
        let (drew, shown) = stored.tile(Layer::Ink, &vp, Paper::flags(paper_colour));
        assert!(drew);
        assert!(shown == expected.tile(Layer::Ink, &vp, 0).1, "paper {paper_colour:08X}");
        assert!(shown != as_stored, "paper {paper_colour:08X}: some neutral ink must change");
        // Only colours change, never the coverage.
        assert!(shown.chunks_exact(4).zip(as_stored.chunks_exact(4)).all(|(a, b)| a[3] == b[3]));

        // Highlighters are blended with the paper by the app and stay as they are.
        assert!(stored.tile(Layer::Highlight, &vp, Paper::flags(paper_colour)).1 == stored.tile(Layer::Highlight, &vp, 0).1);
    }

    // Rendering is pure: the page holds the colours it was given, and without the paper flag
    // the tile is what it always was.
    assert_eq!(stored_colours(&stored), colours);
    assert!(stored.tile(Layer::Ink, &vp, 0).1 == as_stored);
    assert!(stored.tile(Layer::Ink, &vp, RENDER_SKIP_SELECTED).1 == as_stored, "nothing selected");
}

#[test]
fn single_pixels_have_the_expected_colours() {
    let (f, _) = page("paper-pixels", |argb| argb);
    let vp = viewport(area(), 2.0);
    let at = |pixels: &[u8], row: usize| -> [u8; 4] {
        let (x, y) = (90 * 2, (row_y(row) * 2.0) as usize);
        pixels[(y * vp.width as usize + x) * 4..][..4].try_into().expect("pixel")
    };
    let (_, stored) = f.tile(Layer::Ink, &vp, 0);
    let (_, dark) = f.tile(Layer::Ink, &vp, Paper::flags(INK_PAPER));
    let (_, light) = f.tile(Layer::Ink, &vp, Paper::flags(WHITE_PAPER));

    // default ink, black, white, red: stored / on dark paper / on light paper
    assert_eq!((at(&stored, 0), at(&dark, 0), at(&light, 0)), ([0x1F, 0x1F, 0x1F, 0xFF], [0xF1, 0xEF, 0xEA, 0xFF], [0x1F, 0x1F, 0x1F, 0xFF]));
    assert_eq!((at(&stored, 1), at(&dark, 1), at(&light, 1)), ([0, 0, 0, 0xFF], [0xF1, 0xEF, 0xEA, 0xFF], [0, 0, 0, 0xFF]));
    assert_eq!((at(&stored, 4), at(&dark, 4), at(&light, 4)), ([0xFF, 0xFF, 0xFF, 0xFF], [0xFF, 0xFF, 0xFF, 0xFF], [0x1F, 0x1F, 0x1F, 0xFF]));
    assert_eq!((at(&stored, 6), at(&dark, 6), at(&light, 6)), ([0xD0, 0x30, 0x30, 0xFF], [0xD0, 0x30, 0x30, 0xFF], [0xD0, 0x30, 0x30, 0xFF]));
    // The shape in the default ink.
    assert_eq!((at(&stored, 10), at(&dark, 10)), ([0x1F, 0x1F, 0x1F, 0xFF], [0xF1, 0xEF, 0xEA, 0xFF]));
    // Translucent near-black ink keeps its alpha (premultiplied pixels).
    let (was, now) = (at(&stored, 2), at(&dark, 2));
    assert_eq!((was[3], now[3]), (0x80, 0x80));
    assert!(was[0] < 0x10 && now[0] > 0x70 && now[1] > 0x70 && now[2] > 0x70, "{was:?} -> {now:?}");

    // Graphite: same lead on the paper (alpha), light instead of dark where it would vanish.
    let band = |pixels: &[u8], row: usize| -> (u32, u32) {
        let (mut colour, mut alpha) = (0u32, 0u32);
        for y in ((row_y(row) - 1.5) * 2.0) as usize..((row_y(row) + 1.5) * 2.0) as usize {
            for x in 60..300 {
                let p = &pixels[(y * vp.width as usize + x) * 4..][..4];
                colour += u32::from(p[0]) + u32::from(p[1]) + u32::from(p[2]);
                alpha += u32::from(p[3]);
            }
        }
        (colour, alpha)
    };
    let ((stored_rgb, stored_alpha), (dark_rgb, dark_alpha)) = (band(&stored, 8), band(&dark, 8));
    assert_eq!(stored_alpha, dark_alpha);
    // premultiplied channel sums: 3 x 0x2A/255 of the alpha before, 3 x 0xEF/255 after
    assert!(stored_alpha > 0 && stored_rgb < stored_alpha && dark_rgb > stored_alpha * 2, "{stored_rgb} {dark_rgb} of {stored_alpha}");
    assert_eq!(band(&stored, 9), band(&dark, 9), "a coloured pencil is not neutral");
    assert_eq!(band(&stored, 9), band(&light, 9));
}

#[test]
fn selection_sprite_and_replay_follow_the_paper() {
    let (f, ids) = page("paper-selection", |argb| argb);
    let dark = Paper::new(INK_PAPER);
    let (expected, expected_ids) = page("paper-selection-expected", |argb| dark.ink(argb));
    let vp = viewport(area(), 2.0);
    let flags = Paper::flags(INK_PAPER);

    // The lifted selection looks like the ink in the tiles of that paper; the highlighter in
    // it is the stored one at half opacity as before.
    let picked = [0, 2, 6, 8, 10, ROWS.len()];
    assert_eq!(f.page.select_ids(&picked.map(|i| ids[i])).0, picked.len());
    assert_eq!(expected.page.select_ids(&picked.map(|i| expected_ids[i])).0, picked.len());
    let sprite = |f: &Fixture, flags: u32| -> Vec<u8> {
        let mut pixels = vec![0x55u8; vp.byte_len()];
        assert!(render_selection(&f.page.view(), &vp, flags, &mut pixels).expect("sprite"));
        pixels
    };
    assert!(sprite(&f, flags) == sprite(&expected, 0));
    assert!(sprite(&f, 0) != sprite(&f, flags));
    // Tiles without the selection and the sprite add up to the whole page on that paper.
    let (_, rest) = f.tile(Layer::Ink, &vp, RENDER_SKIP_SELECTED | flags);
    assert!(rest == expected.tile(Layer::Ink, &vp, RENDER_SKIP_SELECTED).1);
    f.page.selection_clear();
    expected.page.selection_clear();

    // Ink dimmed by the replay is dimmed in the colour it is shown in.
    for page in [&f, &expected] {
        page.page.set_replay(Some(Replay { start_ms: 0, end_ms: 2_000, cursor_ms: 500 }));
    }
    assert!(f.tile(Layer::Ink, &vp, flags).1 == expected.tile(Layer::Ink, &vp, 0).1);

    // Vector outlines carry the stored colours.
    let bytes = export_outlines(&f.page.view(), Layer::Ink);
    assert_eq!(u32::from_le_bytes(bytes[4..8].try_into().expect("argb")), ROWS[0].1);
    // (the alpha of a pencil stroke is its tone, set by the engine)
    let rgb = |argb: u32| argb & 0x00FF_FFFF;
    assert_eq!(stored_colours(&f)[..ROWS.len()].iter().map(|&c| rgb(c)).collect::<Vec<_>>(), ROWS.map(|(_, argb, _)| rgb(argb)));
}
