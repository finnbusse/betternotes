//! Making room, on pages written the way a hand writes: letters with ascenders, descenders and
//! dots, formulas, drawings, highlighters, columns.

use std::collections::HashSet;
use std::sync::Arc;
use std::time::Instant;

use super::{plan, SpreadPlan};
use crate::geom::{vec2, Affine, Rect, Vec2};
use crate::model::{kind, Brush, Sample, ShapeKind, ShapeMeta, Stroke, StrokeData, STROKE_POLYLINE};
use crate::page::Page;
use crate::shapes::shape_samples;
use crate::storage;
use crate::testutil::{handwriting, line_samples, stroke_data, temp_dir, Rng};

/// Height of a small letter.
const H: f32 = 8.0;

/// A page that is written on, remembering which strokes belong to what.
struct Sheet {
    page: Arc<Page>,
    rng: Rng,
    clock: i64,
    items: Vec<(String, Vec<u64>)>,
}

impl Sheet {
    fn new(name: &str) -> Sheet {
        let page = Page::open(&temp_dir(name).join("page")).expect("page");
        Sheet { page, rng: Rng(0x5EED), clock: 1_700_000_000_000, items: Vec::new() }
    }

    fn remember(&mut self, item: &str, id: u64) -> u64 {
        match self.items.iter_mut().find(|(name, _)| name == item) {
            Some((_, ids)) => ids.push(id),
            None => self.items.push((item.to_string(), vec![id])),
        }
        id
    }

    fn stroke(&mut self, item: &str, brush: Brush, width: f32, samples: Vec<Sample>) -> u64 {
        self.clock += 300;
        let created_ms = self.clock;
        let (id, _) = self.page.add_stroke(|id| Stroke::new(StrokeData { created_ms, ..stroke_data(id, brush, width, samples) }));
        self.remember(item, id)
    }

    /// A pen stroke through the points, `(right, up)` of `at` in letter heights.
    fn pen(&mut self, item: &str, at: Vec2, size: f32, points: &[(f32, f32)]) -> u64 {
        let mut samples: Vec<Sample> = Vec::new();
        let place = |p: (f32, f32)| vec2(at.x + p.0 * size, at.y - p.1 * size);
        for pair in points.windows(2) {
            samples.extend(line_samples(place(pair[0]), place(pair[1]), 1.5));
        }
        self.stroke(item, Brush::Ballpoint, 1.4, samples)
    }

    fn line(&mut self, item: &str, from: Vec2, to: Vec2) -> u64 {
        let samples = line_samples(from, to, 2.0);
        self.stroke(item, Brush::Ballpoint, 1.4, samples)
    }

    fn highlight(&mut self, item: &str, from: Vec2, to: Vec2, width: f32) -> u64 {
        let samples = line_samples(from, to, 4.0);
        self.stroke(item, Brush::Highlighter, width, samples)
    }

    /// A shape as the shape tool makes it.
    fn shape(&mut self, item: &str, shape: ShapeKind, points: Vec<Vec2>) -> u64 {
        let meta = ShapeMeta { kind: shape, points };
        let (samples, created_ms) = (shape_samples(&meta), self.clock);
        let (id, _) = self.page.add_stroke(|id| {
            let data = stroke_data(id, Brush::Ballpoint, 1.4, samples);
            Stroke::new(StrokeData { created_ms, flags: STROKE_POLYLINE, shape: Some(meta), ..data })
        });
        self.remember(item, id)
    }

    fn boxed(&mut self, item: &str, kind_bit: u32, area: Rect) -> u64 {
        let matrix = Affine::translation(area.l, area.t);
        let id = self.page.add_box(kind_bit, matrix, area.width(), area.height(), "{}".to_string(), self.clock).expect("box");
        self.remember(item, id)
    }

    /// Writes `text` with its baseline at `at`; returns the right end.
    fn write(&mut self, item: &str, at: Vec2, size: f32, text: &str) -> f32 {
        let mut x = at.x;
        for letter in text.chars() {
            let wobble = self.rng.range(-0.08, 0.08) * size;
            let at = vec2(x, at.y + wobble);
            let mut width = 0.7;
            let dot = |x: f32, y: f32| [(x, y), (x + 0.04, y - 0.04)];
            match letter {
                ' ' => {}
                'b' | 'd' | 'f' | 'h' | 'k' | 'l' | 't' | 'A'..='Z' | '0'..='9' => {
                    let top = if letter.is_ascii_lowercase() { 1.9 } else { 1.6 };
                    self.pen(item, at, size, &[(0.0, top), (0.05, 0.1), (0.3, 0.0), (0.6, 0.5), (0.3, 0.9), (0.1, 0.5)]);
                }
                'g' | 'j' | 'p' | 'q' | 'y' => {
                    self.pen(item, at, size, &[(0.0, 1.0), (0.3, 0.1), (0.6, 1.0), (0.5, -0.6), (0.1, -0.7), (0.0, -0.3)]);
                }
                'ß' => {
                    self.pen(item, at, size, &[(0.0, -0.6), (0.1, 1.7), (0.5, 1.6), (0.2, 0.9), (0.6, 0.4), (0.2, 0.0)]);
                }
                '.' => {
                    self.pen(item, at, size, &dot(0.1, 0.05));
                }
                ',' => {
                    self.pen(item, at, size, &[(0.2, 0.05), (0.05, -0.3)]);
                }
                '-' => {
                    self.pen(item, at, size, &[(0.0, 0.5), (0.7, 0.55)]);
                }
                '=' => {
                    self.pen(item, at, size, &[(0.0, 0.65), (0.7, 0.68)]);
                    self.pen(item, at, size, &[(0.0, 0.35), (0.7, 0.33)]);
                }
                '+' => {
                    self.pen(item, at, size, &[(0.0, 0.5), (0.8, 0.5)]);
                    self.pen(item, at, size, &[(0.4, 0.95), (0.4, 0.05)]);
                }
                _ => {
                    self.pen(item, at, size, &[(0.0, 0.9), (0.1, 0.1), (0.35, 0.0), (0.6, 0.9), (0.65, 0.05)]);
                }
            }
            match letter {
                'i' | 'j' => {
                    self.pen(item, at, size, &dot(0.2, 1.6));
                }
                'ä' | 'ö' | 'ü' => {
                    self.pen(item, at, size, &dot(0.1, 1.5));
                    self.pen(item, at, size, &dot(0.5, 1.5));
                }
                _ => {}
            }
            if letter == ' ' {
                width = 1.0;
            }
            x += (width + 0.2) * size;
        }
        x
    }

    /// Lines of text, one item each, named "`item` 1", "`item` 2" and so on.
    fn paragraph(&mut self, item: &str, at: Vec2, spacing: f32, lines: &[&str]) {
        for (i, line) in lines.iter().enumerate() {
            self.write(&format!("{item} {}", i + 1), vec2(at.x, at.y + i as f32 * spacing), H, line);
        }
    }

    fn plan(&self, x: f32, y: f32) -> SpreadPlan {
        plan(&self.page.view(), x, y)
    }

    fn ids(&self, item: &str) -> &[u64] {
        &self.items.iter().find(|(name, _)| name == item).unwrap_or_else(|| panic!("no item {item}")).1
    }

    fn area(&self, item: &str) -> Rect {
        let ids = self.ids(item);
        self.page.view().elements.iter().filter(|e| ids.contains(&e.id())).fold(Rect::EMPTY, |acc, e| acc.union(&e.bounds()))
    }

    /// The items below, in the order they were made; panics when an item is cut.
    fn items_below(&self, plan: &SpreadPlan) -> Vec<&str> {
        let below: HashSet<u64> = plan.below.iter().copied().collect();
        let mut found = Vec::new();
        for (item, ids) in &self.items {
            let count = ids.iter().filter(|id| below.contains(id)).count();
            assert!(count == 0 || count == ids.len(), "{item} is cut: {count} of {} strokes are below {}", ids.len(), plan.split);
            if count > 0 {
                found.push(item.as_str());
            }
        }
        found
    }

    /// Checks what must hold for every plan and returns the items below the point.
    #[track_caller]
    fn below(&self, x: f32, y: f32) -> Vec<&str> {
        let plan = self.plan(x, y);
        let view = self.page.view();
        let order: Vec<u64> = view.elements.iter().map(|e| e.id()).filter(|id| plan.below.contains(id)).collect();
        assert_eq!(plan.below, order, "in z-order");
        assert_eq!(plan.line_ends.len(), plan.below.len());
        if !plan.below.is_empty() {
            assert!(plan.split.is_finite());
            for (id, end) in plan.below.iter().zip(&plan.line_ends) {
                let element = view.elements.iter().find(|e| e.id() == *id).expect("exists");
                assert!(element.bounds().b <= end + 4.0, "an element reaches below the end of its line");
            }
        }
        self.items_below(&plan)
    }

    /// Asks at every height for `x` and checks that items are never cut and only ever leave the
    /// part below as the point moves down.
    #[track_caller]
    fn sweep(&self, x: f32) {
        let mut last: Option<HashSet<u64>> = None;
        for step in 0..450 {
            let y = step as f32 * 2.0;
            self.below(x, y);
            let below: HashSet<u64> = self.plan(x, y).below.into_iter().collect();
            if x.is_nan() {
                assert!(last.is_none_or(|last| below.is_subset(&last)), "something came back at {y}");
                last = Some(below);
            }
        }
    }
}

const TEXT: [&str; 6] = [
    "Die Ableitung gibt an, wie",
    "sich fj an jeder Stelle ändert.",
    "Beispiel für grün: läuft y",
    "gegen qüj, folgt daraus",
    "bei jeder Lösung häufig ein",
    "Grenzwert.",
];

/// Heights of the baselines of a paragraph starting at y = 100 with 24 pt per line.
fn base(line: usize) -> f32 {
    100.0 + 24.0 * (line as f32 - 1.0)
}

#[test]
fn lines_keep_their_dots_accents_commas_and_descenders() {
    let mut sheet = Sheet::new("spread-lines");
    sheet.paragraph("line", vec2(60.0, 100.0), 24.0, &TEXT);
    let all = ["line 1", "line 2", "line 3", "line 4", "line 5", "line 6"];
    // A point between two lines, at any height of the free space between the letters.
    for line in 2..=6 {
        for offset in [-14.0, -12.0, -10.0] {
            assert_eq!(sheet.below(200.0, base(line) + offset), all[line - 1..], "above line {line} ({offset})");
        }
    }
    // Before the first line everything moves, after the last one nothing.
    assert_eq!(sheet.below(200.0, 10.0), all);
    assert_eq!(sheet.below(200.0, base(6) + 30.0), [""; 0]);
    assert_eq!(sheet.below(200.0, f32::INFINITY), [""; 0]);
    assert_eq!(sheet.below(200.0, f32::NEG_INFINITY), all);
    sheet.sweep(200.0);
    sheet.sweep(f32::NAN);
}

#[test]
fn a_press_on_a_line_goes_to_the_closer_gap() {
    let mut sheet = Sheet::new("spread-press");
    sheet.paragraph("line", vec2(60.0, 100.0), 40.0, &TEXT[..3]);
    let y = 140.0;
    assert_eq!(sheet.below(90.0, y - H), ["line 2", "line 3"], "upper half of the second line");
    assert_eq!(sheet.below(90.0, y + 1.0), ["line 3"], "lower half of the second line");
    // The last line has nothing below it to move, so pressing on it moves the line itself.
    assert_eq!(sheet.below(90.0, 180.0), ["line 3"]);
    let plan = sheet.plan(90.0, 160.0);
    assert_eq!(plan.lines, 1);
    assert!(plan.split > sheet.area("line 2").b && plan.split < sheet.area("line 3").t, "{plan:?}");
    assert!((plan.above_bottom - sheet.area("line 2").b).abs() < 0.5 && (plan.below_top - sheet.area("line 3").t).abs() < 0.5, "{plan:?}");
    assert!(plan.sides.iter().all(|s| s.is_nan()));
}

#[test]
fn tight_lines_can_be_pulled_apart_too() {
    let mut sheet = Sheet::new("spread-tight");
    // Descenders reach into the letters below.
    sheet.paragraph("line", vec2(60.0, 100.0), 15.0, &TEXT);
    for line in 2..=6 {
        let y = 100.0 + 15.0 * (line as f32 - 1.0) - 9.0;
        assert_eq!(sheet.below(150.0, y).first(), Some(&format!("line {line}").as_str()), "above line {line}");
    }
    let plan = sheet.plan(150.0, 100.0 + 15.0 - 9.0);
    assert_eq!(plan.lines, 5);
    assert!(plan.below_top < plan.above_bottom, "no room to move up: {plan:?}");
}

#[test]
fn formulas_stay_whole() {
    let mut sheet = Sheet::new("spread-formula");
    sheet.write("before", vec2(60.0, 100.0), H, "Lösung mit pq Formel:");
    // x = (numerator over denominator) + 3, with exponents and an index.
    let x = sheet.write("formula", vec2(60.0, 150.0), H, "x =");
    sheet.write("formula", vec2(x + 6.0, 140.0), H, "a+b");
    sheet.write("formula", vec2(x + 6.0 + 3.0 * 0.9 * H, 132.0), 0.55 * H, "2");
    sheet.line("formula", vec2(x + 2.0, 146.0), vec2(x + 40.0, 146.5));
    sheet.write("formula", vec2(x + 6.0, 162.0), H, "2a-c");
    sheet.write("formula", vec2(x + 46.0, 150.0), H, "+3");
    sheet.write("after", vec2(60.0, 200.0), H, "also ist x groß.");
    for y in [116.0, 125.0, 130.0] {
        assert_eq!(sheet.below(80.0, y), ["formula", "after"], "{y}");
    }
    for y in [146.0, 155.0, 165.0, 175.0] {
        let below = sheet.below(80.0, y);
        assert!(below == ["after"] || below == ["formula", "after"], "{y}: {below:?}");
    }
    assert_eq!(sheet.below(80.0, 176.0), ["after"]);
    let plan = sheet.plan(80.0, 118.0);
    assert_eq!(plan.lines, 2, "a formula is one line");
    sheet.sweep(80.0);
    sheet.sweep(f32::NAN);
}

#[test]
fn a_fraction_with_wide_parts_and_a_double_fraction_stay_whole() {
    let mut sheet = Sheet::new("spread-fractions");
    sheet.write("text", vec2(60.0, 80.0), H, "Bruch:");
    sheet.write("wide", vec2(64.0, 120.0), H, "ab+cd+ef");
    sheet.line("wide", vec2(60.0, 125.0), vec2(128.0, 125.5));
    sheet.write("wide", vec2(64.0, 140.0), H, "gh-abc+d");
    sheet.write("double", vec2(70.0, 190.0), H, "a");
    sheet.line("double", vec2(64.0, 194.0), vec2(84.0, 194.0));
    sheet.write("double", vec2(70.0, 208.0), H, "b");
    sheet.line("double", vec2(56.0, 213.0), vec2(96.0, 213.0));
    sheet.write("double", vec2(70.0, 228.0), H, "c");
    sheet.sweep(80.0);
    assert_eq!(sheet.below(80.0, 160.0), ["double"]);
    assert_eq!(sheet.below(80.0, 100.0), ["wide", "double"]);
}

#[test]
fn underlines_belong_to_the_line_above() {
    let mut sheet = Sheet::new("spread-underline");
    sheet.paragraph("line", vec2(60.0, 100.0), 24.0, &TEXT[..4]);
    let (area, y) = (sheet.area("line 2"), base(2) + 5.0);
    // Underlined right away, underlined at the end twice, and two words struck out.
    sheet.line("line 2", vec2(area.l, y), vec2(area.r, y + 1.0));
    sheet.line("line 3", vec2(60.0, base(3) + 4.0), vec2(160.0, base(3) + 4.0));
    sheet.line("line 3", vec2(60.0, base(3) + 7.0), vec2(160.0, base(3) + 6.0));
    sheet.line("line 4", vec2(60.0, base(4) - 4.0), vec2(120.0, base(4) - 5.0));
    assert_eq!(sheet.below(100.0, base(3) - 12.0), ["line 3", "line 4"]);
    assert_eq!(sheet.below(100.0, base(4) - 12.0), ["line 4"]);
    sheet.sweep(100.0);
}

#[test]
fn highlighters_go_with_their_line() {
    let mut sheet = Sheet::new("spread-highlighter");
    sheet.paragraph("line", vec2(60.0, 100.0), 24.0, &TEXT);
    // Through the middle, a little low, a little high, and as an underline.
    for (line, offset) in [(2, -4.0), (3, -1.0), (4, -8.0), (5, 4.0)] {
        let y = base(line) + offset;
        sheet.highlight(&format!("line {line}"), vec2(70.0, y), vec2(180.0, y), 12.0);
    }
    for line in 2..=6 {
        assert_eq!(sheet.below(100.0, base(line) - 12.0).len(), 7 - line, "above line {line}");
    }
    sheet.sweep(100.0);
    // A page with nothing but highlighter: every stroke is on its own.
    let mut sheet = Sheet::new("spread-highlighter-only");
    sheet.highlight("a", vec2(70.0, 100.0), vec2(180.0, 100.0), 12.0);
    sheet.highlight("b", vec2(70.0, 140.0), vec2(180.0, 140.0), 12.0);
    assert_eq!(sheet.below(100.0, 120.0), ["b"]);
    assert_eq!(sheet.below(100.0, 50.0), ["a", "b"]);
}

#[test]
fn drawings_and_frames_are_not_cut() {
    let mut sheet = Sheet::new("spread-drawings");
    sheet.paragraph("line", vec2(60.0, 100.0), 24.0, &TEXT[..2]);
    // A frame drawn by hand around three lines.
    let corners = [vec2(50.0, 150.0), vec2(300.0, 152.0), vec2(301.0, 232.0), vec2(49.0, 230.0), vec2(51.0, 153.0)];
    let samples = corners.windows(2).flat_map(|w| line_samples(w[0], w[1], 2.0)).collect();
    sheet.stroke("frame", Brush::Ballpoint, 1.4, samples);
    for (i, text) in TEXT[2..5].iter().enumerate() {
        sheet.write("frame", vec2(60.0, 172.0 + 24.0 * i as f32), H, text);
    }
    // A coordinate system with a curve and labels.
    sheet.line("graph", vec2(80.0, 400.0), vec2(80.0, 270.0));
    sheet.line("graph", vec2(60.0, 380.0), vec2(280.0, 380.0));
    let curve: Vec<Vec2> = (0..60).map(|i| vec2(80.0 + i as f32 * 3.0, 370.0 - 0.02 * (i as f32).powi(2))).collect();
    let samples = curve.windows(2).flat_map(|w| line_samples(w[0], w[1], 2.0)).collect();
    sheet.stroke("graph", Brush::Ballpoint, 1.4, samples);
    sheet.write("graph", vec2(68.0, 276.0), H, "y");
    sheet.write("graph", vec2(284.0, 390.0), H, "x");
    sheet.write("after", vec2(60.0, 440.0), H, "Man sieht, dass");
    sheet.sweep(100.0);
    sheet.sweep(f32::NAN);
    assert_eq!(sheet.below(100.0, 141.0), ["frame", "graph", "after"]);
    assert_eq!(sheet.below(100.0, 250.0), ["graph", "after"]);
    assert_eq!(sheet.below(100.0, 420.0), ["after"]);
    // In the frame the closer end of it is taken.
    assert_eq!(sheet.below(100.0, 165.0), ["frame", "graph", "after"]);
    assert_eq!(sheet.below(100.0, 225.0), ["graph", "after"]);
}

#[test]
fn shapes_of_the_shape_tool_hold_what_is_in_them() {
    let mut sheet = Sheet::new("spread-shapes");
    sheet.write("before", vec2(60.0, 100.0), H, "Wichtig:");
    for (i, text) in TEXT[..3].iter().enumerate() {
        sheet.write("box", vec2(60.0, 150.0 + 24.0 * i as f32), H, text);
    }
    sheet.shape("box", ShapeKind::Rectangle, vec![vec2(50.0, 125.0), vec2(330.0, 125.0), vec2(330.0, 215.0), vec2(50.0, 215.0)]);
    sheet.write("after", vec2(60.0, 250.0), H, "gilt immer");
    sheet.sweep(100.0);
    assert_eq!(sheet.below(100.0, 115.0), ["box", "after"]);
    assert_eq!(sheet.below(100.0, 230.0), ["after"]);
}

#[test]
fn tables_stay_whole_and_the_middle_line_of_a_t_does_not_hold_the_rows() {
    let mut sheet = Sheet::new("spread-tables");
    for column in 0..4 {
        let x = 60.0 + 70.0 * column as f32;
        sheet.line("table", vec2(x, 100.0), vec2(x, 196.0));
    }
    for row in 0..5 {
        let y = 100.0 + 24.0 * row as f32;
        sheet.line("table", vec2(60.0, y), vec2(270.0, y));
    }
    for row in 0..4 {
        for column in 0..3 {
            sheet.write("table", vec2(68.0 + 70.0 * column as f32, 118.0 + 24.0 * row as f32), H, "a 12");
        }
    }
    sheet.write("after", vec2(60.0, 230.0), H, "Tabelle oben");
    sheet.sweep(100.0);
    assert_eq!(sheet.below(100.0, 210.0), ["after"]);

    // Two lists under a T can grow line by line.
    let mut sheet = Sheet::new("spread-t-table");
    sheet.write("head", vec2(60.0, 100.0), H, "Vorteile");
    sheet.write("head", vec2(200.0, 100.0), H, "Nachteile");
    sheet.line("t", vec2(50.0, 108.0), vec2(330.0, 108.0));
    sheet.line("t", vec2(185.0, 90.0), vec2(185.0, 300.0));
    sheet.paragraph("left", vec2(60.0, 130.0), 24.0, &["schnell da", "einfach zu", "bauen", "und billig", "im Unterhalt"]);
    sheet.paragraph("right", vec2(200.0, 130.0), 24.0, &["laut und", "braucht viel", "Platz im", "Keller", "des Hauses"]);
    let plan = sheet.plan(f32::NAN, 130.0 + 24.0 - 12.0);
    let below = sheet.items_below(&plan);
    assert_eq!(below, ["left 2", "left 3", "left 4", "left 5", "right 2", "right 3", "right 4", "right 5"]);
    assert_eq!(plan.lines, 4, "both lists side by side are four lines");
    // Pressed in one list, only that list moves.
    assert_eq!(sheet.below(100.0, 142.0), ["left 2", "left 3", "left 4", "left 5"]);
    assert_eq!(sheet.below(250.0, 142.0), ["right 2", "right 3", "right 4", "right 5"]);
}

#[test]
fn images_and_text_boxes_go_where_most_of_them_lies() {
    let mut sheet = Sheet::new("spread-boxes");
    sheet.paragraph("line", vec2(60.0, 100.0), 24.0, &TEXT);
    let box_at = |t: f32, h: f32| Rect { l: 400.0, t, r: 520.0, b: t + h };
    sheet.boxed("image", kind::IMAGE, box_at(110.0, 60.0));
    sheet.boxed("text", kind::TEXT, Rect { l: 60.0, t: 260.0, r: 300.0, b: 300.0 });
    sheet.write("text", vec2(70.0, 285.0), H, "Notiz");
    // The middle of the image is at 140: between line 2 and line 3.
    assert_eq!(sheet.below(100.0, base(3) - 12.0), ["line 3", "line 4", "line 5", "line 6", "image", "text"]);
    assert_eq!(sheet.below(100.0, base(4) - 12.0), ["line 4", "line 5", "line 6", "text"]);
    assert_eq!(sheet.below(100.0, 250.0), ["text"]);
    sheet.sweep(100.0);

    // A photographed page under everything stays, whatever is written on it.
    let mut sheet = Sheet::new("spread-paper");
    sheet.boxed("scan", kind::IMAGE, Rect { l: 0.0, t: 0.0, r: 595.0, b: 842.0 });
    sheet.paragraph("line", vec2(60.0, 100.0), 24.0, &TEXT);
    assert_eq!(sheet.below(100.0, base(3) - 12.0), ["line 3", "line 4", "line 5", "line 6"]);
}

#[test]
fn only_the_pressed_column_moves() {
    let mut sheet = Sheet::new("spread-columns");
    sheet.write("title", vec2(60.0, 60.0), H, "Vergleich der beiden Verfahren im Unterricht");
    sheet.paragraph("left", vec2(60.0, 100.0), 24.0, &["erstens geht", "das schneller", "und besser", "als man denkt", "jeden Tag"]);
    sheet.paragraph("right", vec2(320.0, 108.0), 24.0, &["zweitens ist", "es genauer", "aber dafür", "auch teurer", "geworden"]);
    sheet.write("end", vec2(60.0, 260.0), H, "Zusammen ergibt das ein klares Bild der Lage");
    let left = ["left 2", "left 3", "left 4", "left 5", "end"];
    assert_eq!(sheet.below(100.0, base(2) - 12.0), left);
    assert_eq!(sheet.below(350.0, base(2) - 4.0), ["right 2", "right 3", "right 4", "right 5", "end"]);
    let plan = sheet.plan(100.0, base(2) - 12.0);
    assert!(plan.sides[0].is_nan());
    assert!(plan.sides[1] > sheet.area("left 1").r && plan.sides[1] < sheet.area("right 1").l, "{:?}", plan.sides);
    let plan = sheet.plan(350.0, base(2) - 4.0);
    assert!(plan.sides[1].is_nan() && plan.sides[0] > 200.0);
    // Without a pressed place both move.
    let plan = sheet.plan(f32::NAN, base(3) - 10.0);
    assert_eq!(sheet.items_below(&plan), ["left 3", "left 4", "left 5", "right 3", "right 4", "right 5", "end"]);
    // Above the columns everything moves.
    assert_eq!(sheet.below(100.0, 76.0).len(), 11);
    sheet.sweep(100.0);
    sheet.sweep(350.0);
    sheet.sweep(f32::NAN);
}

#[test]
fn numbers_margins_and_gaps_in_a_line_are_not_columns() {
    // Numbered items, their numbers far to the left.
    let mut sheet = Sheet::new("spread-labels");
    for (i, text) in TEXT.iter().enumerate() {
        let item = format!("line {}", i + 1);
        sheet.write(&item, vec2(60.0, base(i + 1)), H, &(i + 1).to_string());
        sheet.write(&item, vec2(100.0, base(i + 1)), H, text);
    }
    for x in [65.0, 150.0] {
        assert_eq!(sheet.below(x, base(3) - 12.0), ["line 3", "line 4", "line 5", "line 6"], "at {x}");
    }
    // Two words next to a paragraph.
    let mut sheet = Sheet::new("spread-margin");
    sheet.paragraph("line", vec2(60.0, 100.0), 24.0, &TEXT);
    sheet.write("line 4", vec2(450.0, base(4)), H, "siehe Buch");
    assert_eq!(sheet.below(100.0, base(3) - 12.0), ["line 3", "line 4", "line 5", "line 6"]);
    assert_eq!(sheet.below(460.0, base(4) - 12.0), ["line 4", "line 5", "line 6"]);
}

#[test]
fn slanted_lines_are_split_along_their_slope() {
    let mut sheet = Sheet::new("spread-slanted");
    // Climbs 30 pt over the width of the page, more than the distance of the lines.
    for line in 0..5 {
        let mut x = 50.0 + 5.0 * line as f32;
        for word in ["Diese", "Zeile", "steigt", "immer", "weiter", "an, je", "länger", "sie ist", "und", "mehr"] {
            let at = vec2(x, 150.0 + 26.0 * line as f32 - 0.0625 * (x - 50.0));
            x = sheet.write(&format!("line {}", line + 1), at, H, word) + 0.8 * H;
        }
    }
    for x in [60.0, 250.0, 450.0] {
        for line in 1..5 {
            let y = 150.0 + 26.0 * line as f32 - 0.0625 * (x - 50.0) - 13.0;
            assert_eq!(sheet.below(x, y).len(), 5 - line, "above line {} at {x}", line + 1);
        }
    }
}

#[test]
fn separators_and_margin_lines_are_not_in_the_way() {
    let mut sheet = Sheet::new("spread-separators");
    sheet.line("margin", vec2(50.0, 10.0), vec2(50.0, 800.0));
    sheet.paragraph("line", vec2(60.0, 100.0), 24.0, &TEXT);
    assert_eq!(sheet.below(100.0, base(3) - 12.0), ["line 3", "line 4", "line 5", "line 6"]);
    // A dividing line across the page has its own place between two lines.
    let mut sheet = Sheet::new("spread-divider");
    sheet.paragraph("line", vec2(60.0, 100.0), 24.0, &TEXT[..2]);
    sheet.line("divider", vec2(40.0, 160.0), vec2(550.0, 160.0));
    sheet.write("next", vec2(60.0, 200.0), H, "Neues Thema");
    assert_eq!(sheet.below(100.0, 175.0), ["next"]);
    assert_eq!(sheet.below(100.0, 145.0), ["divider", "next"]);
}

#[test]
fn nothing_strange_breaks_the_plan() {
    let sheet = Sheet::new("spread-empty");
    for (x, y) in [(0.0, 0.0), (f32::NAN, 10.0), (10.0, f32::NAN), (f32::INFINITY, f32::NEG_INFINITY)] {
        let plan = sheet.plan(x, y);
        assert!(plan.split.is_nan() && plan.above_bottom.is_nan() && plan.below_top.is_nan() && plan.below.is_empty());
        assert_eq!(plan.lines, 0);
    }
    // One point, huge coordinates, an empty stroke, a box without a place.
    let mut sheet = Sheet::new("spread-strange");
    sheet.stroke("point", Brush::Ballpoint, 1.0, Sample::at(vec2(100.0, 100.0)).into_iter().collect());
    assert_eq!(sheet.below(100.0, 50.0), ["point"]);
    assert_eq!(sheet.below(100.0, 150.0), [""; 0]);
    sheet.stroke("empty", Brush::Ballpoint, 1.0, Vec::new());
    sheet.stroke("far", Brush::Ballpoint, 1.0, line_samples(vec2(-4.0e6, 4.0e6), vec2(4.0e6, 4.1e6), 1.0e5));
    sheet.stroke("tall", Brush::Ballpoint, 1.0, line_samples(vec2(0.0, -4.0e6), vec2(30.0, 4.0e6), 1.0e5));
    sheet.boxed("huge", kind::IMAGE, Rect { l: -1.0e30, t: -1.0e30, r: 1.0e30, b: 1.0e30 });
    for x in [f32::NAN, 0.0, -1.0e30, 1.0e30, f32::INFINITY] {
        for y in [f32::NEG_INFINITY, -1.0e30, -4.0e6, 0.0, 99.0, 4.0e6, 1.0e30, f32::INFINITY, f32::NAN] {
            let plan = sheet.plan(x, y);
            sheet.items_below(&plan);
            assert!(plan.line_ends.iter().all(|e| e.is_finite()));
        }
    }
    let plan = sheet.plan(100.0, 50.0);
    assert!(!sheet.items_below(&plan).contains(&"empty"));
}

#[test]
fn spreading_is_one_step_and_restores_every_byte() {
    let mut sheet = Sheet::new("spread-apply");
    sheet.paragraph("line", vec2(60.0, 100.0), 24.0, &TEXT);
    sheet.boxed("image", kind::IMAGE, Rect { l: 400.0, t: 180.0, r: 500.0, b: 250.0 });
    sheet.page.select_ids(sheet.ids("line 5"));
    let bytes = || {
        let view = sheet.page.view();
        storage::encode(&view.elements, 1_000_000)
    };
    let before = bytes();
    let order: Vec<(u64, i64)> = sheet.page.view().elements.iter().map(|e| (e.id(), e.created_ms())).collect();
    let plan = sheet.plan(100.0, base(3) - 12.0);
    let (line_2, line_3) = (sheet.area("line 2"), sheet.area("line 3"));
    let dirty = sheet.page.spread(&plan.below, 33.3, &[]).expect("applies").expect("changed");
    assert!(dirty.t <= plan.below_top && dirty.b >= base(6) + 33.0);
    assert_eq!(sheet.page.view().elements.iter().map(|e| (e.id(), e.created_ms())).collect::<Vec<_>>(), order);
    assert_eq!(sheet.area("line 2"), line_2);
    assert!((sheet.area("line 3").t - line_3.t - 33.3).abs() < 0.01);
    assert_eq!(sheet.page.selection_ids(), sheet.ids("line 5"), "what is selected stays selected");
    let after = bytes();
    // One step back and forth.
    assert!(sheet.page.undo().is_some());
    assert_eq!(bytes(), before);
    assert!(sheet.page.redo().is_some());
    assert_eq!(bytes(), after);
    // The way back by hand restores every position as well.
    assert!(sheet.page.spread(&plan.below, -33.3, &[]).expect("applies").is_some());
    assert_eq!(bytes(), before);
}

#[test]
fn spreading_removes_what_moved_to_another_page() {
    let mut sheet = Sheet::new("spread-remove");
    sheet.paragraph("line", vec2(60.0, 100.0), 24.0, &TEXT);
    let plan = sheet.plan(100.0, base(4) - 12.0);
    let last = sheet.ids("line 6").to_vec();
    sheet.page.select_ids(&last);
    let count = sheet.page.element_count(kind::ALL);
    // The last line is in both lists: removed, not moved.
    sheet.page.spread(&plan.below, 50.0, &last).expect("applies").expect("changed");
    assert_eq!(sheet.page.element_count(kind::ALL), count - last.len());
    assert!(sheet.page.selection_ids().is_empty());
    assert!(sheet.page.undo().is_some());
    assert_eq!(sheet.page.element_count(kind::ALL), count);

    // Nothing to do is no step.
    let revision = sheet.page.revision();
    for (moved, dy, removed) in [(&[][..], 10.0, &[][..]), (&plan.below[..], 0.0, &[]), (&[u64::MAX], 5.0, &[u64::MAX - 1]), (&plan.below, 1.0e-4, &[])] {
        assert!(sheet.page.spread(moved, dy, removed).expect("applies").is_none());
    }
    // What cannot be stored is refused as a whole.
    for dy in [f32::NAN, f32::INFINITY, f32::NEG_INFINITY, f32::MAX, 5.0e6, -5.0e6] {
        assert!(sheet.page.spread(&plan.below, dy, &last).is_err(), "{dy}");
    }
    assert_eq!(sheet.page.revision(), revision);
}

/// Whatever is on the page, the parts of an item are never separated from the line they are in,
/// and the room above is free.
#[test]
fn content_can_move_up_by_the_reported_room() {
    let mut sheet = Sheet::new("spread-room");
    sheet.paragraph("line", vec2(60.0, 100.0), 40.0, &TEXT);
    sheet.boxed("image", kind::IMAGE, Rect { l: 400.0, t: 100.0, r: 500.0, b: 230.0 });
    for y in [120.0, 160.0, 200.0, 240.0, 280.0] {
        let plan = sheet.plan(f32::NAN, y);
        let room = plan.below_top - plan.above_bottom;
        assert!(room > 0.0, "{plan:?}");
        let view = sheet.page.view();
        let below: HashSet<u64> = plan.below.iter().copied().collect();
        let (moved, staying): (Vec<_>, Vec<_>) = view.elements.iter().partition(|e| below.contains(&e.id()));
        for a in &moved {
            for b in &staying {
                let up = a.bounds();
                let up = Rect { t: up.t - room + 0.8, b: up.b - room, ..up };
                let is_under = a.bounds().center().y > b.bounds().center().y;
                assert!(!is_under || !up.intersects(&b.bounds()), "moved into something at {y}: {up:?} {:?}", b.bounds());
            }
        }
    }
    let plan = sheet.plan(f32::NAN, 0.0);
    assert!(plan.above_bottom.is_nan() && plan.below_top.is_finite(), "nothing above: {plan:?}");
}

/// A page of `lines` lines with `per_line` strokes of synthetic handwriting each.
fn full_page(name: &str, lines: usize, per_line: usize) -> Arc<Page> {
    let page = Page::open(&temp_dir(name).join("page")).expect("page");
    let mut rng = Rng(77);
    for line in 0..lines {
        for samples in handwriting(vec2(30.0, 40.0 + 22.0 * line as f32), 5.0, per_line, &mut rng) {
            page.add_stroke(|id| Stroke::new(stroke_data(id, Brush::Ballpoint, 1.2, samples)));
        }
    }
    page
}

#[test]
fn twenty_thousand_strokes_are_planned_and_moved() {
    let page = full_page("spread-20000", 200, 100);
    let start = Instant::now();
    let found = plan(&page.view(), 200.0, 2000.0);
    assert!(found.lines > 90 && found.below.len() > 9_000, "{} lines, {} strokes", found.lines, found.below.len());
    assert!(page.spread(&found.below, 20.0, &[]).expect("applies").is_some());
    assert!(start.elapsed().as_secs() < 5, "{:?}", start.elapsed());
}

#[test]
#[ignore = "benchmark: cargo test -p bn-core --release -- --ignored --nocapture bench"]
fn bench_spread() {
    for (lines, per_line) in [(35, 86), (200, 100)] {
        let page = full_page("spread-bench", lines, per_line);
        let view = page.view();
        let middle = 40.0 + 11.0 * lines as f32;
        let time = |f: &dyn Fn()| {
            let mut times: Vec<f64> = (0..15)
                .map(|_| {
                    let start = Instant::now();
                    f();
                    start.elapsed().as_secs_f64() * 1000.0
                })
                .collect();
            times.sort_by(f64::total_cmp);
            times[times.len() / 2]
        };
        let planning = time(&|| {
            std::hint::black_box(plan(&view, 200.0, middle));
        });
        let below = plan(&view, 200.0, middle).below;
        let applying = time(&|| {
            page.spread(&below, 1.0, &[]).expect("applies");
        });
        println!("{} strokes: plan {planning:.2} ms, move {} strokes {applying:.2} ms", view.elements.len(), below.len());
    }
}
