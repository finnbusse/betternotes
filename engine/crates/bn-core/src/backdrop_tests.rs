//! What lies under the ink: from a picture of the ground to the flipped area, and strokes that
//! lie on one side of its border, on the other, or across it.

use crate::backdrop::{encode, encode_field, encode_part, field, Area, Backdrop, Composite, Place, LEVELS};
use crate::geom::{point_in_polygon, vec2, Affine, Rect, Vec2};
use crate::model::{kind, Brush, STROKE_CUT_START, STROKE_EXACT_COLOR};
use crate::page::Replay;
use crate::render::{
    export_outlines_over, render_selection_over, render_tile, render_tile_over, Layer, Paper, Viewport, RENDER_SKIP_SELECTED,
};
use crate::render_tests::{fixture, time_ms, viewport, Fixture};
use crate::select::{INK_ADAPTS, INK_EXACT};
use crate::session::STROKE_EXACT;
use crate::testutil::{hand, handwriting, line_samples, Rng};

const INK_PAPER: u32 = 0xFF16_181C;
const WHITE: u32 = 0xFFFF_FFFF;
const BLACK: u32 = 0xFF00_0000;
const ON_DARK: u32 = 0xFFF1_EFEA;
const ON_LIGHT: u32 = 0xFF1F_1F1F;

/// The levels at which black and the light default ink change.
const DARK: usize = 1;
const LIGHT: usize = 2;

const CELL: f32 = 2.0;

/// A picture of `w` x `h` cells at (0, 0), painted by `color(x, y)` in pt.
struct Picture {
    colors: Vec<u32>,
    layers: Vec<u32>,
    count: usize,
    w: usize,
    h: usize,
    paper: u32,
}

const OVERSAMPLE: usize = 2;

impl Picture {
    fn new(w: usize, h: usize, paper: u32, color: impl Fn(f32, f32) -> u32) -> Picture {
        let px = CELL / OVERSAMPLE as f32;
        let colors = (0..w * h * OVERSAMPLE * OVERSAMPLE)
            .map(|i| color(((i % (w * OVERSAMPLE)) as f32 + 0.5) * px, ((i / (w * OVERSAMPLE)) as f32 + 0.5) * px))
            .collect();
        Picture { colors, layers: vec![0; w * h * OVERSAMPLE * OVERSAMPLE], count: 1, w, h, paper }
    }

    /// Puts another layer on top of `area` (pt).
    fn layer(mut self, area: Rect) -> Picture {
        let (px, row) = (CELL / OVERSAMPLE as f32, self.w * OVERSAMPLE);
        for (i, layer) in self.layers.iter_mut().enumerate() {
            let p = vec2(((i % row) as f32 + 0.5) * px, ((i / row) as f32 + 0.5) * px);
            if area.contains(p) {
                *layer = self.count as u32;
            }
        }
        self.count += 1;
        self
    }

    fn field(&self) -> [Vec<Area>; LEVELS] {
        field(&Composite {
            colors: &self.colors,
            layers: &self.layers,
            layer_count: self.count,
            width: self.w,
            height: self.h,
            oversample: OVERSAMPLE,
            origin: Vec2::ZERO,
            cell: CELL,
            paper: self.paper,
        })
        .expect("field")
    }
}

fn inside(area: &Area, p: Vec2) -> bool {
    match area {
        Area::None | Area::Unseen => false,
        Area::All => true,
        Area::Outlined(polygons) => polygons.iter().filter(|polygon| point_in_polygon(p, polygon)).count() % 2 == 1,
    }
}

fn rect(l: f32, t: f32, r: f32, b: f32) -> Rect {
    Rect { l, t, r, b }
}

fn corners(r: Rect) -> Vec<Vec2> {
    vec![vec2(r.l, r.t), vec2(r.r, r.t), vec2(r.r, r.b), vec2(r.l, r.b)]
}

/// Print: lines of dark letters of about 11 pt with a ruled line and a heading of 24 pt.
fn printed(x: f32, y: f32) -> bool {
    let heading = (20.0..44.0).contains(&y) && (20.0..160.0).contains(&x) && (x / 3.5) as i32 % 5 < 2;
    let text = y > 60.0 && (y / 15.0).fract() < 0.55 && (15.0..185.0).contains(&x) && (x / 1.7) as i32 % 5 < 2;
    let ruled = (y - 52.0).abs() < 0.8;
    heading || text || ruled
}

#[test]
fn a_printed_sheet_is_one_light_ground() {
    let sheet = rect(20.0, 20.0, 220.0, 280.0);
    let picture = Picture::new(120, 150, INK_PAPER, |x, y| {
        match sheet.contains(vec2(x, y)) {
            true if printed(x - 20.0, y - 20.0) => 0xFF11_1111,
            true => WHITE,
            false => INK_PAPER,
        }
    })
    .layer(sheet);
    for level in picture.field() {
        assert_eq!(level, [Area::None, Area::All]);
    }
    // The same print on white paper is not a dark ground, and light print on a dark page no light one.
    for (paper, ink) in [(WHITE, 0xFF11_1111), (INK_PAPER, 0xFFF0_F0F0)] {
        let page = Picture::new(100, 130, paper, |x, y| if printed(x, y) { ink } else { paper });
        for level in page.field() {
            assert_eq!(level, [Area::None], "{paper:08X}");
        }
    }
}

#[test]
fn white_print_does_not_break_a_coloured_box_up() {
    // The "Merke" boxes of school books: five lines of white print on a colour whose luminance
    // is not far below a threshold, the letters about a sixth of the area of a line.
    let area = rect(20.0, 20.0, 240.0, 140.0);
    let letters = |x: f32, y: f32| {
        let line = (y - 40.0) / 17.0;
        (0.0..5.0).contains(&line) && line.fract() < 0.55 && (30.0..180.0).contains(&x) && ((x + y * 0.4) / 1.6) as i32 % 5 < 2
    };
    for color in [0xFF15_65C0, 0xFF19_76D2, 0xFF2E_7D32, 0xFFD8_4315, 0xFF00_796B, 0xFF5E_35B1] {
        let page = |x: f32, y: f32| match area.contains(vec2(x, y)) {
            true if letters(x, y) => WHITE,
            true => color,
            false => WHITE,
        };
        // printed on a page, and as a picture of its own on dark paper
        let printed = &Picture::new(130, 80, WHITE, page).field()[DARK][0];
        for y in 0..48 {
            for x in 0..96 {
                let p = vec2(24.0 + x as f32 * 2.2, 24.0 + y as f32 * 2.3);
                assert!(inside(printed, p), "{color:08X} at {p:?}");
            }
        }
        let picture = Picture::new(130, 80, INK_PAPER, |x, y| if area.contains(vec2(x, y)) { page(x, y) } else { INK_PAPER });
        assert_eq!(picture.layer(area).field()[DARK], [Area::None, Area::None], "{color:08X}");
    }
}

#[test]
fn a_header_bar_keeps_its_straight_edge_and_its_corners() {
    // A white page with a dark bar on top and a dark box whose corners lie inside the page;
    // edges at odd positions inside a cell.
    let bar = 61.3;
    let block = rect(50.7, 120.0, 171.0, 201.5);
    let picture = Picture::new(110, 160, WHITE, |x, y| {
        if y < bar || block.contains(vec2(x, y)) { 0xFF20_2A44 } else { WHITE }
    });
    for level in picture.field() {
        let area = &level[0];
        for x in [1.0, 60.0, 219.0] {
            assert!(inside(area, vec2(x, bar - 0.6)) && !inside(area, vec2(x, bar + 0.6)), "bar at x = {x}");
        }
        for (dx, dy, expected) in [(1.5, 1.5, true), (-0.8, 20.0, false), (20.0, -0.8, false), (-0.8, -0.8, false), (0.8, 30.0, true), (30.0, 0.8, true)] {
            assert_eq!(inside(area, vec2(block.l + dx, block.t + dy)), expected, "top left corner {dx}, {dy}");
            assert_eq!(inside(area, vec2(block.r - dx, block.b - dy)), expected, "bottom right corner {dx}, {dy}");
        }
    }
}

#[test]
fn noise_does_not_break_a_ground_up_and_small_spots_are_dropped() {
    // A dark photo with bright grain and lights of 6 mm across on white paper.
    let photo = rect(20.0, 20.0, 260.0, 200.0);
    let hash = |x: f32, y: f32| ((((x * 12.9898).sin() + (y * 78.233).cos()) * 43_758.547).fract().abs() * 255.0) as u32;
    let lamp = |x: f32, y: f32| [(60.0, 60.0), (150.0, 90.0), (220.0, 160.0)].iter().any(|&(cx, cy)| vec2(x, y).distance(vec2(cx, cy)) < 8.5);
    let color = |x: f32, y: f32| {
        if !photo.contains(vec2(x, y)) {
            WHITE
        } else if lamp(x, y) {
            0xFFFF_F8E0
        } else {
            let v = hash(x.floor(), y.floor()) * 2 / 5 + 20;
            0xFF00_0000 | v << 16 | v << 8 | v
        }
    };
    let picture = Picture::new(150, 120, WHITE, color).layer(photo);
    assert_eq!(picture.field()[DARK], [Area::None, Area::All]);

    // A square centimetre decides: 26 pt across is dropped, 34 pt is a ground.
    for (size, kept) in [(26.0, false), (34.0, true)] {
        let spot = rect(100.0, 80.0, 100.0 + size, 80.0 + size);
        let picture = Picture::new(120, 110, INK_PAPER, |x, y| if spot.contains(vec2(x, y)) { WHITE } else { INK_PAPER });
        for level in picture.field() {
            assert_eq!(inside(&level[0], spot.center()), kept, "{size} pt");
        }
        // also as a picture of its own
        let picture = picture.layer(spot);
        for level in picture.field() {
            assert_eq!(level, [Area::None, if kept { Area::All } else { Area::None }], "{size} pt");
        }
    }
}

#[test]
fn a_layer_that_is_covered_or_very_thin_has_no_ground() {
    // A white sheet under a dark picture of the same size, and a line of 3 pt.
    let sheet = rect(20.0, 20.0, 100.0, 100.0);
    let line = rect(10.0, 110.0, 110.0, 113.0);
    let picture = Picture::new(60, 60, INK_PAPER, |x, y| if line.contains(vec2(x, y)) { WHITE } else { INK_PAPER }).layer(sheet).layer(sheet).layer(line);
    for level in picture.field() {
        assert_eq!(level, [Area::None, Area::Unseen, Area::None, Area::Unseen]);
    }
}

#[test]
fn middle_ground_is_dark_for_white_ink_and_light_for_black_ink() {
    // Luminance 0.49: between the two levels in the middle.
    let picture = Picture::new(60, 60, WHITE, |_, _| 0xFF7D_7D7D).layer(rect(0.0, 0.0, 60.0, 120.0));
    assert_eq!(picture.field(), [vec![Area::None; 2], vec![Area::None; 2], vec![Area::All; 2], vec![Area::All; 2]]);
    let picture = Picture::new(60, 60, INK_PAPER, |_, _| 0xFF7D_7D7D);
    assert_eq!(picture.field(), [vec![Area::All], vec![Area::All], vec![Area::None], vec![Area::None]]);
}

#[test]
fn the_areas_of_the_levels_lie_inside_each_other() {
    // A slope from black to white with coarse noise, on three papers.
    let mut rng = Rng(5);
    let noise: Vec<f32> = (0..400).map(|_| rng.range(-0.25, 0.25)).collect();
    let grey = |x: f32, y: f32| {
        let v = ((x / 240.0 + noise[(y / 12.0) as usize * 20 + (x / 12.0) as usize]).clamp(0.0, 1.0) * 255.0) as u32;
        0xFF00_0000 | v * 0x01_0101
    };
    for (paper, home) in [(BLACK, 0), (0xFF80_8080, 2), (WHITE, LEVELS)] {
        let levels = Picture::new(120, 120, paper, grey).field();
        let at = |level: usize, p: Vec2| inside(&levels[level][0], p);
        for i in 0..4_000 {
            let p = vec2((i % 80) as f32 * 3.0 + 1.3, (i / 80) as f32 * 4.7 + 1.1);
            // (between two outlines that share an edge rounding may decide)
            let sure = |level: usize| [vec2(0.2, 0.0), vec2(-0.2, 0.0), vec2(0.0, 0.2), vec2(0.0, -0.2)].iter().all(|&d| at(level, p + d));
            for level in home + 1..LEVELS {
                assert!(!sure(level) || at(level - 1, p), "level {level} at {p:?} on {paper:08X}");
            }
            for level in 0..home.saturating_sub(1) {
                assert!(!sure(level) || at(level + 1, p), "level {level} at {p:?} on {paper:08X}");
            }
        }
        // dark at the left, light at the right, and every level has a share of its own
        let share = |level: usize| (0..2_000).filter(|i| at(level, vec2((i % 50) as f32 * 4.7 + 1.0, (i / 50) as f32 * 5.9 + 1.0))).count();
        assert!((1..LEVELS).all(|level| share(level) != share(level - 1)), "{paper:08X}");
    }
}

#[test]
fn bad_pictures_are_refused() {
    let good = Picture::new(4, 4, WHITE, |_, _| WHITE);
    let composite = |colors: usize, layers: usize, count: usize, width: usize, cell: f32| {
        field(&Composite {
            colors: &good.colors[..colors],
            layers: &good.layers[..layers],
            layer_count: count,
            width,
            height: 4,
            oversample: OVERSAMPLE,
            origin: Vec2::ZERO,
            cell,
            paper: WHITE,
        })
    };
    assert!(composite(64, 64, 1, 4, CELL).is_ok());
    for bad in [
        composite(63, 64, 1, 4, CELL),
        composite(64, 63, 1, 4, CELL),
        composite(64, 64, 0, 4, CELL),
        composite(64, 64, 1, 0, CELL),
        composite(64, 64, 1, usize::MAX, CELL),
        composite(64, 64, 1, 4, 0.0),
        composite(64, 64, 1, 4, f32::NAN),
    ] {
        assert!(bad.is_err());
    }
    let mut layered = Picture::new(4, 4, WHITE, |_, _| WHITE);
    layered.layers[3] = 1;
    let refused = field(&Composite {
        colors: &layered.colors,
        layers: &layered.layers,
        layer_count: 1,
        width: 4,
        height: 4,
        oversample: OVERSAMPLE,
        origin: Vec2::ZERO,
        cell: CELL,
        paper: WHITE,
    });
    assert!(refused.is_err());
}

#[test]
fn field_bytes_have_the_documented_layout() {
    let levels = [vec![Area::None, Area::All], vec![Area::Unseen, Area::Outlined(vec![corners(rect(1.0, 2.0, 3.0, 4.0))])], vec![Area::All; 2], vec![Area::None; 2]];
    let bytes = encode_field(&levels);
    let words: Vec<u32> = bytes.chunks_exact(4).map(|w| u32::from_le_bytes(w.try_into().expect("word"))).collect();
    let f = f32::to_bits;
    assert_eq!(words, [0, 1, 3, 2, 1, 4, f(1.0), f(2.0), f(3.0), f(2.0), f(3.0), f(4.0), f(1.0), f(4.0), 1, 1, 0, 0]);
}

// ---------------------------------------------------------------------------------------------
// The finished backdrop
// ---------------------------------------------------------------------------------------------

const EVERYWHERE: Rect = Rect { l: f32::NEG_INFINITY, t: f32::NEG_INFINITY, r: f32::INFINITY, b: f32::INFINITY };

fn bounds(levels: [&[Vec<Vec2>]; LEVELS]) -> Rect {
    Rect::from_points(levels.iter().flat_map(|polygons| polygons.iter().flatten().copied()).filter(|p| p.is_finite()))
}

/// A backdrop of one part, with these areas at the four levels.
fn whole(levels: [&[Vec<Vec2>]; LEVELS]) -> Vec<u8> {
    encode(&[(Vec2::ZERO, bounds(levels), &encode_part(levels))])
}

fn open(bytes: &[u8]) -> Backdrop<'_> {
    Backdrop::parse(bytes, &EVERYWHERE).expect("parse")
}

/// A tilted image with a hole, and a second one far away.
fn sample_polygons() -> Vec<Vec<Vec2>> {
    let turned = |r: Rect, angle: f32| corners(r).into_iter().map(|p| r.center() + (p - r.center()).rotated(angle)).collect::<Vec<_>>();
    vec![turned(rect(40.0, 60.0, 240.0, 200.0), 0.3), turned(rect(110.0, 100.0, 170.0, 150.0), -0.2), corners(rect(400.0, 20.0, 460.0, 500.0))]
}

/// [`sample_polygons`] in two parts, each stored elsewhere and moved to its place.
fn sample_parts() -> Vec<u8> {
    let polygons = sample_polygons();
    let part = |polygons: &[Vec<Vec2>], offset: Vec2| {
        let local: Vec<Vec<Vec2>> = polygons.iter().map(|polygon| polygon.iter().map(|&p| p - offset).collect()).collect();
        (offset, Rect::from_points(polygons.iter().flatten().copied()), encode_part([&local, &[], &[], &local]))
    };
    let parts = [part(&polygons[..2], vec2(1024.0, -512.0)), part(&polygons[2..], vec2(-64.0, 256.0))];
    encode(&parts.each_ref().map(|(offset, bounds, block)| (*offset, *bounds, &block[..])))
}

#[test]
fn places_are_exact_and_never_hide_a_border() {
    let polygons = sample_polygons();
    for bytes in [whole([&polygons, &[], &[], &polygons]), sample_parts()] {
        let backdrop = open(&bytes);
        let mut rng = Rng(11);
        let mut seen = [0usize; 3];
        for _ in 0..20_000 {
            let (x, y) = (rng.range(-60.0, 560.0), rng.range(-60.0, 560.0));
            let area = rect(x, y, x + rng.range(0.0, 60.0), y + rng.range(0.0, 60.0));
            let place = backdrop.place(0, &area);
            seen[place as usize] += 1;
            assert_eq!(backdrop.place(3, &area), place);
            assert_eq!(backdrop.place(1, &area), Place::Paper);
            // Opened for this area alone it says the same.
            assert_eq!(Backdrop::parse(&bytes, &area).expect("parse").place(0, &area), place);
            if place == Place::Both {
                continue;
            }
            for _ in 0..6 {
                let p = vec2(rng.range(area.l, area.r), rng.range(area.t, area.b));
                let flipped = polygons.iter().filter(|polygon| point_in_polygon(p, polygon)).count() % 2 == 1;
                assert_eq!(place == Place::Flipped, flipped, "{p:?} in {area:?}");
            }
        }
        assert!(seen.iter().all(|&n| n > 500), "{seen:?}");
        // Reading them back gives the same outlines.
        let read: Vec<Vec<Vec2>> = backdrop.polygons(0).map(Iterator::collect).collect();
        assert_eq!(read.len(), polygons.len());
        for (p, q) in read.iter().flatten().zip(polygons.iter().flatten()) {
            assert!(p.distance(*q) < 1e-3, "{p:?} {q:?}");
        }
        assert_eq!(backdrop.polygons(1).count(), 0);
    }
    // Only the parts that reach into the area are read.
    let bytes = sample_parts();
    let polygons = |area: Rect| Backdrop::parse(&bytes, &area).expect("parse").polygons(0).count();
    assert_eq!((polygons(rect(100.0, 100.0, 120.0, 120.0)), polygons(rect(430.0, 40.0, 440.0, 50.0)), polygons(rect(300.0, 0.0, 380.0, 500.0))), (2, 1, 0));
}

#[test]
fn damaged_backdrops_are_refused() {
    let polygons = sample_polygons();
    let bytes = whole([&polygons, &polygons, &[], &polygons]);
    assert!(Backdrop::parse(&bytes, &EVERYWHERE).is_ok());
    for len in 0..bytes.len() {
        assert!(Backdrop::parse(&bytes[..len], &EVERYWHERE).is_err(), "cut off at {len}");
    }
    for at in 0..9 + 4 * 12 {
        for bit in [0x01, 0x7F] {
            let mut bad = bytes.clone();
            bad[at * 4 + 2] ^= bit;
            if let Ok(backdrop) = Backdrop::parse(&bad, &EVERYWHERE) {
                // Only positions may differ: reading it must be safe.
                for level in 0..LEVELS {
                    backdrop.place(level, &rect(0.0, 0.0, 500.0, 500.0));
                    assert!(backdrop.polygons(level).map(Iterator::count).sum::<usize>() < 100);
                }
            }
        }
    }
    // Nothing to flip, and polygons that are none.
    let odd = vec![vec![vec2(1.0, 1.0), vec2(2.0, 2.0)], vec![vec2(f32::NAN, 0.0); 4]];
    assert_eq!(open(&whole([&odd, &[], &[], &[]])).place(0, &rect(0.0, 0.0, 9.0, 9.0)), Place::Paper);
    assert_eq!(open(&encode(&[])).place(0, &rect(0.0, 0.0, 9.0, 9.0)), Place::Paper);
}

// ---------------------------------------------------------------------------------------------
// Ink
// ---------------------------------------------------------------------------------------------

#[test]
fn a_colour_changes_at_the_level_where_it_stops_contrasting() {
    let (dark, white) = (Paper::new(INK_PAPER), Paper::new(WHITE));
    let tone = |paper: &Paper, argb: u32| {
        let tone = paper.tone(argb);
        (tone.argb(), tone.changes().collect::<Vec<_>>())
    };
    // black ink: from the lower level on it is itself, white ink: up to the upper level
    assert_eq!(tone(&dark, BLACK), (ON_DARK, vec![(DARK, BLACK)]));
    assert_eq!(tone(&white, BLACK), (BLACK, vec![(DARK, ON_DARK)]));
    assert_eq!(tone(&dark, WHITE), (WHITE, vec![(LIGHT, ON_LIGHT)]));
    assert_eq!(tone(&white, WHITE), (ON_LIGHT, vec![(LIGHT, WHITE)]));
    // alpha is kept, colours are left alone
    assert_eq!(tone(&dark, 0x9E2A_2A2A), (0x9EF1_EFEA, vec![(DARK, 0x9E1F_1F1F), (LIGHT, 0x9E2A_2A2A)]));
    assert_eq!(tone(&dark, 0xFFD0_3030), (0xFFD0_3030, vec![]));
    // On its paper the colour is the one of a page without a backdrop, whatever it is.
    for paper in [INK_PAPER, 0xFF2B_2F36, WHITE, 0xFFFB_F7EC] {
        for grey in 0..=255u32 {
            let stored = 0xFF00_0000 | grey * 0x01_0101;
            let tone = Paper::new(paper).tone(stored);
            assert_eq!(tone.argb(), Paper::new(paper).ink(stored), "{stored:08X} on {paper:08X}");
        }
    }
}

#[test]
fn every_grey_can_be_read_on_every_ground() {
    let light = |argb: u32| crate::render::luminance(argb);
    for paper in [INK_PAPER, WHITE] {
        for ink in (0..=255u32).map(|v| 0xFF00_0000 | v * 0x01_0101) {
            let shown = Paper::new(paper).tone(ink);
            for ground in (0..=255u32).map(|v| 0xFF00_0000 | v * 0x01_0101) {
                let band = crate::backdrop::band(light(ground));
                // from the paper to the band of this ground
                let color = shown.changes().filter(|&(level, _)| if paper == WHITE { band <= level } else { band > level }).last().map_or(shown.argb(), |(_, argb)| argb);
                let contrast = (light(color) - light(ground)).abs();
                // On the darkest and the lightest grounds greys keep their colour, as on paper.
                let outer = band == 0 || band == LEVELS;
                assert!(contrast >= if outer { 0.19 } else { 0.3 }, "ink {ink:08X} on {ground:08X} beside paper {paper:08X}: {color:08X}");
                // Where the exact rule keeps the colour with a clear margin, so do the bands.
                if (light(ink) - light(ground)).abs() >= 0.62 {
                    assert_eq!(color, ink, "on {ground:08X}");
                }
            }
        }
    }
}

/// Everything right of x = 90 is flipped, at every level.
fn right_half() -> Vec<u8> {
    let half = vec![corners(rect(90.0, -500.0, 900.0, 900.0))];
    whole([&half; LEVELS])
}

/// Rows of ink, and a highlighter in the last one.
const ROWS: [(Brush, u32, f32); 7] = [
    (Brush::Fountain, BLACK, 4.0),
    (Brush::Felt, 0x8011_1111, 5.0),
    (Brush::Ballpoint, WHITE, 3.0),
    (Brush::Felt, 0xFFD0_3030, 4.0),
    (Brush::Pencil, 0xFF2A_2A2A, 5.0),
    (Brush::Shape, ON_LIGHT, 2.5),
    (Brush::Highlighter, 0x6622_2222, 10.0),
];

fn row_y(row: usize) -> f32 {
    12.0 + 14.0 * row as f32
}

fn page_area() -> Rect {
    rect(0.0, 0.0, 180.0, row_y(ROWS.len()))
}

/// The rows from `x0` to `x1`.
fn rows(f: &Fixture, x0: f32, x1: f32) -> Vec<u64> {
    ROWS.iter().enumerate().map(|(row, &(brush, argb, width))| f.draw(brush, argb, width, &line_samples(vec2(x0, row_y(row)), vec2(x1, row_y(row)), 1.5)).0).collect()
}

fn tile_over(f: &Fixture, layer: Layer, vp: &Viewport, flags: u32, backdrop: &[u8]) -> Vec<u8> {
    let backdrop = open(backdrop);
    let mut pixels = vec![0xCDu8; vp.byte_len()];
    render_tile_over(&f.page.view(), layer, vp, flags, Some(&backdrop), &mut pixels).expect("render");
    pixels
}

#[test]
fn ink_on_one_side_is_drawn_like_ink_on_that_paper() {
    let f = fixture("backdrop-sides");
    rows(&f, 5.0, 80.0);
    rows(&f, 100.0, 175.0);
    let vp = viewport(page_area(), 2.0);
    let flags = Paper::flags(INK_PAPER);
    let over = tile_over(&f, Layer::Ink, &vp, flags, &right_half());
    let (_, dark) = f.tile(Layer::Ink, &vp, flags);
    let (_, light) = f.tile(Layer::Ink, &vp, Paper::flags(WHITE));
    // Byte for byte: left the page on dark paper, right the page on white paper.
    for (i, pixel) in over.chunks_exact(4).enumerate() {
        let expected = if (i as u32 % vp.width) < 180 { &dark } else { &light };
        assert_eq!(pixel, &expected[i * 4..i * 4 + 4], "at {}, {}", i as u32 % vp.width, i as u32 / vp.width);
    }
    // Highlighters are blended by the app, and without the paper flag colours are as stored.
    assert!(tile_over(&f, Layer::Highlight, &vp, flags, &right_half()) == f.tile(Layer::Highlight, &vp, 0).1);
    assert!(tile_over(&f, Layer::Ink, &vp, 0, &right_half()) == f.tile(Layer::Ink, &vp, 0).1);
    // A backdrop without flipped ground is none.
    assert!(tile_over(&f, Layer::Ink, &vp, flags, &encode(&[])) == dark);
}

#[test]
fn ink_across_a_border_changes_its_colour_and_nothing_else() {
    let f = fixture("backdrop-across");
    rows(&f, 5.0, 175.0);
    // The border runs through the middle of a pixel column.
    for (scale, origin) in [(2.0, 0.25), (1.37, 3.0), (6.0, 60.0)] {
        let mut vp = viewport(page_area(), scale);
        vp.origin.x = origin;
        let flags = Paper::flags(INK_PAPER);
        let over = tile_over(&f, Layer::Ink, &vp, flags, &right_half());
        let (_, dark) = f.tile(Layer::Ink, &vp, flags);
        let (_, light) = f.tile(Layer::Ink, &vp, Paper::flags(WHITE));
        let border = (90.0 - origin) * scale;
        let mut between = 0;
        for (i, pixel) in over.chunks_exact(4).enumerate() {
            let x = (i as u32 % vp.width) as f32;
            let (d, l) = (&dark[i * 4..i * 4 + 4], &light[i * 4..i * 4 + 4]);
            // The coverage is that of the stroke: no seam, no fringe.
            assert_eq!(pixel[3], d[3], "alpha at {x}, {}", i as u32 / vp.width);
            if x + 1.0 <= border {
                assert_eq!(pixel, d, "left at {x}");
            } else if x >= border {
                assert_eq!(pixel, l, "right at {x}");
            } else {
                for c in 0..3 {
                    let (lo, hi) = (d[c].min(l[c]).saturating_sub(1), d[c].max(l[c]).saturating_add(1));
                    assert!((lo..=hi).contains(&pixel[c]));
                }
                between += usize::from(d != l);
            }
        }
        assert!(between > 10 || border.fract() == 0.0, "the border pixel mixes both ({between})");
    }
}

#[test]
fn the_lifted_selection_and_the_replay_show_the_same_colours() {
    let f = fixture("backdrop-selection");
    let ids = rows(&f, 5.0, 175.0);
    let vp = viewport(page_area(), 2.0);
    let flags = Paper::flags(INK_PAPER);
    let bytes = right_half();
    let whole = tile_over(&f, Layer::Ink, &vp, flags, &bytes);
    let ink = ids.len() - 1;
    f.page.select_ids(&ids[..ink]);
    let backdrop = open(&bytes);
    let mut sprite = vec![1u8; vp.byte_len()];
    assert!(render_selection_over(&f.page.view(), &vp, flags, Some(&backdrop), &mut sprite).expect("sprite"));
    assert!(sprite == whole);
    assert!(tile_over(&f, Layer::Ink, &vp, flags | RENDER_SKIP_SELECTED, &bytes).iter().all(|&b| b == 0));
    f.page.selection_clear();

    // Ink the replay has not reached yet is dimmed on both sides.
    f.page.set_replay(Some(Replay { start_ms: 0, end_ms: 2_000, cursor_ms: 500 }));
    let dimmed = tile_over(&f, Layer::Ink, &vp, flags, &bytes);
    let at = |pixels: &[u8], x: usize, row: usize| -> [u8; 4] { pixels[((row_y(row) * 2.0) as usize * vp.width as usize + x * 2) * 4..][..4].try_into().expect("pixel") };
    assert_eq!(at(&whole, 40, 0), [0xF1, 0xEF, 0xEA, 0xFF]);
    assert_eq!(at(&whole, 140, 0), [0, 0, 0, 0xFF]);
    let (left, right) = (at(&dimmed, 40, 0), at(&dimmed, 140, 0));
    assert!((60..68).contains(&left[3]) && left[0] > 50, "{left:?}");
    assert!((60..68).contains(&right[3]) && right[0] == 0, "{right:?}");
}

#[test]
fn exported_outlines_carry_the_shown_colours() {
    let f = fixture("backdrop-outlines");
    f.draw(Brush::Ballpoint, BLACK, 2.0, &line_samples(vec2(10.0, 10.0), vec2(60.0, 10.0), 2.0));
    f.draw(Brush::Ballpoint, BLACK, 2.0, &line_samples(vec2(110.0, 10.0), vec2(160.0, 10.0), 2.0));
    f.draw(Brush::Ballpoint, WHITE, 2.0, &line_samples(vec2(10.0, 20.0), vec2(160.0, 20.0), 2.0));
    f.draw(Brush::Ballpoint, 0xFFD0_3030, 2.0, &line_samples(vec2(10.0, 30.0), vec2(160.0, 30.0), 2.0));
    let bytes = right_half();
    let backdrop = open(&bytes);
    let heads = |flags: u32, backdrop: Option<&Backdrop>| {
        let out = export_outlines_over(&f.page.view(), Layer::Ink, flags, backdrop);
        let word = |i: usize| u32::from_le_bytes(out[i * 4..i * 4 + 4].try_into().expect("word"));
        let mut at = 1;
        let heads: Vec<[u32; LEVELS + 1]> = (0..word(0))
            .map(|_| {
                let head = std::array::from_fn(|i| word(at + i));
                let contours = word(at + LEVELS + 1);
                at += LEVELS + 2;
                for _ in 0..contours {
                    at += 1 + 2 * word(at) as usize;
                }
                head
            })
            .collect();
        assert_eq!(at * 4, out.len());
        heads
    };
    let shown = heads(Paper::flags(INK_PAPER), Some(&backdrop));
    assert_eq!(shown, [[ON_DARK; 5], [BLACK; 5], [WHITE, WHITE, WHITE, ON_LIGHT, ON_LIGHT], [0xFFD0_3030; 5]]);
    assert_eq!(heads(Paper::flags(INK_PAPER), None)[2], [WHITE; 5]);
    assert_eq!(heads(0, Some(&backdrop))[0], [BLACK; 5], "as stored without a paper");
}

// ---------------------------------------------------------------------------------------------
// The exact colour
// ---------------------------------------------------------------------------------------------

fn draw_flagged(f: &Fixture, brush: Brush, argb: u32, y: f32, flags: u32) -> u64 {
    let samples: Vec<f32> = line_samples(vec2(5.0, y), vec2(175.0, y), 1.5).iter().flat_map(|s| [s.x, s.y, s.pressure, s.tilt, s.dt_ms]).collect();
    let stroke = f.engine.stroke_begin(f.handle, brush as i32, argb, 3.0, 1.0, flags, 1_000).expect("begin");
    f.engine.stroke_add(stroke, &samples, samples.len() / 5, &[], 0).expect("add");
    f.engine.stroke_end(stroke).expect("end").0
}

fn flags_of(f: &Fixture) -> Vec<u8> {
    f.page.view().elements.iter().filter_map(|e| e.as_stroke()).map(|s| s.flags).collect()
}

#[test]
fn exact_ink_is_drawn_as_stored_everywhere() {
    let f = fixture("exact-drawn");
    draw_flagged(&f, Brush::Fountain, BLACK, 10.0, STROKE_EXACT);
    draw_flagged(&f, Brush::Ballpoint, WHITE, 20.0, STROKE_EXACT);
    draw_flagged(&f, Brush::Pencil, 0xFF22_2222, 30.0, STROKE_EXACT);
    // straightened like any other stroke
    draw_flagged(&f, Brush::Ballpoint, BLACK, 40.0, STROKE_EXACT | crate::session::STROKE_STRAIGHTEN);
    assert_eq!(flags_of(&f), [STROKE_EXACT_COLOR; 4]);
    let vp = viewport(rect(0.0, 0.0, 180.0, 50.0), 2.0);
    let (_, stored) = f.tile(Layer::Ink, &vp, 0);
    for paper in [INK_PAPER, WHITE] {
        assert!(f.tile(Layer::Ink, &vp, Paper::flags(paper)).1 == stored);
        assert!(tile_over(&f, Layer::Ink, &vp, Paper::flags(paper), &right_half()) == stored);
    }
    // Shapes keep the wish as well.
    let stroke = f.engine.stroke_begin(f.handle, Brush::Ballpoint as i32, BLACK, 2.0, 1.0, STROKE_EXACT, 1_000).expect("begin");
    f.engine.stroke_set_shape(stroke, 4, hand()).expect("shape");
    f.engine.stroke_add(stroke, &[10.0, 60.0, 0.5, 0.0, 0.0, 60.0, 90.0, 0.5, 0.0, 9.0], 2, &[], 0).expect("add");
    f.engine.stroke_end(stroke).expect("end");
    assert_eq!(flags_of(&f).last(), Some(&STROKE_EXACT_COLOR));
}

#[test]
fn the_selection_switches_between_exact_and_adapted_in_one_step() {
    let f = fixture("exact-selection");
    let a = draw_flagged(&f, Brush::Fountain, BLACK, 10.0, 0);
    let b = draw_flagged(&f, Brush::Ballpoint, 0xFFD0_3030, 20.0, 0);
    let c = draw_flagged(&f, Brush::Ballpoint, ON_LIGHT, 30.0, STROKE_EXACT);
    let h = draw_flagged(&f, Brush::Highlighter, 0xFF22_2222, 40.0, 0);
    let dirty = |r: Rect| !r.is_empty();

    assert_eq!(f.page.selection_ink(), 0, "nothing selected");
    let ink = |ids: &[u64]| {
        f.page.select_ids(ids);
        f.page.selection_ink()
    };
    assert_eq!((ink(&[a]), ink(&[c]), ink(&[b]), ink(&[h]), ink(&[b, h])), (INK_ADAPTS, INK_EXACT, 0, 0, 0));
    assert_eq!(ink(&[a, b, c, h]), INK_ADAPTS | INK_EXACT);

    assert!(dirty(f.page.selection_set_exact(true)));
    assert_eq!(flags_of(&f), [STROKE_EXACT_COLOR, STROKE_EXACT_COLOR, STROKE_EXACT_COLOR, 0]);
    assert_eq!(f.page.selection_ink(), INK_EXACT);
    assert!(!dirty(f.page.selection_set_exact(true)), "nothing left to change");
    // Choosing a colour keeps the state, and moving keeps it too.
    f.page.selection_set_color(BLACK);
    f.page.selection_transform(&Affine::translation(3.0, 4.0)).expect("move");
    f.page.selection_scale_width(1.5).expect("width");
    assert_eq!(f.page.selection_ink(), INK_EXACT);
    for _ in 0..3 {
        f.page.undo().expect("undo");
    }
    // One undo takes the switch of all of them back.
    f.page.undo().expect("undo");
    assert_eq!(flags_of(&f), [0, 0, STROKE_EXACT_COLOR, 0]);
    f.page.redo().expect("redo");
    assert_eq!(flags_of(&f)[0], STROKE_EXACT_COLOR);
    f.page.select_ids(&[a, c]);
    f.page.selection_set_exact(false);
    assert_eq!(flags_of(&f), [0, STROKE_EXACT_COLOR, 0, 0]);
}

#[test]
fn exact_ink_stays_exact_when_it_is_cut_copied_and_saved() {
    let f = fixture("exact-kept");
    let id = draw_flagged(&f, Brush::Ballpoint, BLACK, 20.0, STROKE_EXACT);
    // cut in two by the eraser
    let erase = f.engine.erase_begin(f.handle, 1, 4.0, kind::STROKE).expect("begin");
    f.engine.erase_move(erase, &[90.0, 10.0, 90.0, 30.0], 2).expect("move");
    assert!(f.engine.erase_end(erase).expect("end"));
    let flags = flags_of(&f);
    assert_eq!(flags.len(), 2);
    assert!(flags.iter().all(|f| f & STROKE_EXACT_COLOR != 0) && flags[1] & STROKE_CUT_START != 0, "{flags:?}");
    f.page.undo().expect("undo");
    // duplicated, copied to another page
    f.page.select_ids(&[id]);
    f.page.selection_duplicate(5.0, 30.0).expect("duplicate");
    assert_eq!(flags_of(&f), [STROKE_EXACT_COLOR; 2]);
    let other = fixture("exact-kept-other");
    other.page.paste(&f.page.selection_copy(), vec2(50.0, 50.0), 5).expect("paste");
    assert_eq!(flags_of(&other), [STROKE_EXACT_COLOR]);
    // written and read again
    other.page.save().expect("save");
    let read = crate::page::Page::open(other.page.path()).expect("open");
    assert!(read.view().elements.iter().filter_map(|e| e.as_stroke()).all(|s| s.has_exact_color()));
}

// ---------------------------------------------------------------------------------------------
// Benchmark
// ---------------------------------------------------------------------------------------------

#[test]
#[ignore = "benchmark: cargo test -p bn-core -- --ignored --nocapture bench_backdrop"]
fn bench_backdrop() {
    // A page of 595 x 842 pt with 3 000 strokes of black handwriting, half of it on images.
    let f = fixture("bench-backdrop");
    let mut rng = Rng(2024);
    let mut y = 14.0;
    let mut count = 0;
    while count < 3_000 {
        for samples in handwriting(vec2(6.0, y), 5.0, 90, &mut rng) {
            if count < 3_000 && samples.iter().all(|s| s.x < 595.0) {
                f.draw(Brush::Fountain, BLACK, 1.1, &samples);
                count += 1;
            }
        }
        y = if y > 830.0 { 20.0 } else { y + 12.0 };
    }
    let images: Vec<Vec<Vec2>> = (0..6).map(|i| corners(rect(40.0 + 280.0 * (i % 2) as f32, 30.0 + 270.0 * (i / 2) as f32, 240.0 + 280.0 * (i % 2) as f32, 190.0 + 270.0 * (i / 2) as f32))).collect();
    let bytes = whole([&images; LEVELS]);
    let view = f.page.view();
    for s in view.elements.iter().filter_map(|e| e.as_stroke()) {
        s.outline(); // built once per stroke, not part of a tile
    }
    let flags = Paper::flags(INK_PAPER);
    for (name, origin, scale) in [("over an image edge, 2 px/pt", vec2(120.0, 60.0), 2.0), ("inside an image, 6 px/pt", vec2(60.0, 60.0), 6.0), ("whole page, 0.6 px/pt", vec2(0.0, 0.0), 0.6)] {
        let vp = Viewport { origin, scale, width: 512, height: 512 };
        let mut pixels = vec![0u8; vp.byte_len()];
        // Taken in turns, so other work on the machine weighs on all of them alike.
        let mut best = [f64::MAX; 3];
        for _ in 0..12 {
            best[0] = best[0].min(time_ms(10, || {
                render_tile(&view, Layer::Ink, &vp, 0, &mut pixels).expect("render");
            }));
            best[1] = best[1].min(time_ms(10, || {
                render_tile(&view, Layer::Ink, &vp, flags, &mut pixels).expect("render");
            }));
            best[2] = best[2].min(time_ms(10, || {
                let backdrop = open(&bytes);
                render_tile_over(&view, Layer::Ink, &vp, flags, Some(&backdrop), &mut pixels).expect("render");
            }));
        }
        println!("tile {name}: as stored {:.3} ms, on its paper {:.3} ms, with a backdrop {:.3} ms", best[0], best[1], best[2]);
    }
    // The map of an A4 page: print, a header bar and a photo.
    let picture = Picture::new(298, 421, WHITE, |x, y| {
        if y < 70.0 || rect(300.0, 300.0, 550.0, 500.0).contains(vec2(x, y)) || printed(x % 200.0, y) { 0xFF20_2020 } else { WHITE }
    });
    let build = time_ms(10, || {
        std::hint::black_box(picture.field());
    });
    println!("map of a printed A4 page, {} cells: {build:.1} ms", picture.w * picture.h);
}
