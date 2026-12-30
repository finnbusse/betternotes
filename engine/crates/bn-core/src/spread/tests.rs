//! Making room, on pages written the way a hand writes: letters with ascenders, descenders and
//! dots, formulas, drawings, highlighters, columns.

mod sheet;

use std::collections::HashSet;
use std::sync::Arc;
use std::time::Instant;

use self::sheet::{Content, Sheet, H};
use super::{parts, plan, SpreadPlan};
use crate::geom::{vec2, Rect, Vec2};
use crate::model::{kind, Brush, Sample, ShapeKind, Stroke};
use crate::page::Page;
use crate::testutil::{bent, figure_data, handwriting, line_samples, open_page, smooth, spent_ms, stored, stroke_data, Rng};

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

/// Whiteboards have their origin in the middle of the writing. There the two bounds of the gap,
/// meant to be the same height, once differed by a rounding step.
#[test]
fn the_gap_is_found_around_the_origin() {
    let mut sheet = Sheet::new("spread-origin");
    for round in 0..400 {
        let mut page = Sheet::new("spread-origin");
        std::mem::swap(&mut page.rng, &mut sheet.rng);
        let (size, first) = (page.rng.range(8.0, 12.0), page.rng.range(-12.0, 12.0));
        let spacing = page.rng.range(1.2, 2.2) * size;
        page.write("above", vec2(-30.0, first), size, "aus einen");
        page.write("below", vec2(-30.0, first + spacing), size, "wo nun");
        for share in [0.3, 0.5, 0.7] {
            let y = first + spacing - size * share;
            let plan = page.plan(0.0, y);
            assert!(plan.split.is_finite(), "page {round}: {plan:?}");
            if plan.below_top >= plan.above_bottom && plan.lines == 1 {
                assert!(plan.split >= plan.above_bottom - 1e-3 && plan.split <= plan.below_top + 1e-3, "page {round}: {plan:?}");
            }
        }
        std::mem::swap(&mut page.rng, &mut sheet.rng);
    }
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

/// The heights of the page at which a press cuts the item in two.
fn cuts(sheet: &Sheet, item: &str) -> Vec<f32> {
    let ids: HashSet<u64> = sheet.ids(item).iter().copied().collect();
    let area = sheet.area(item);
    let is_cut = |y: &f32| {
        let count = sheet.plan(area.center().x, *y).below.iter().filter(|id| ids.contains(id)).count();
        count > 0 && count < ids.len()
    };
    ((area.t - 40.0) as i32..(area.b + 40.0) as i32).map(|y| y as f32).filter(is_cut).collect()
}

/// Exponents of a quick hand hang clear of their letter, up to more than a letter above it.
#[test]
fn high_exponents_stay_with_their_letter() {
    let mut torn = Vec::new();
    for up in [0.7f32, 0.8, 0.9, 1.0, 1.1, 1.2, 1.6, 2.0] {
        for (base, exponent) in [("y = 3e", "2x"), ("y = x", "2"), ("m = a", "n+1"), ("s = v", "2"), ("x", "2")] {
            for rest in ["", "+ 3x", "- 1"] {
                let mut sheet = Sheet::new("spread-exponent");
                sheet.write("above", vec2(60.0, 80.0), H, "Rechne nun aus wie man es");
                let end = sheet.write("formula", vec2(60.0, 125.0), H, base);
                let end = sheet.write("formula", vec2(end - 1.0, 125.0 - up * H), 0.6 * H, exponent);
                sheet.write("formula", vec2(end + 2.0, 125.0), H, rest);
                sheet.write("after", vec2(60.0, 160.0), H, "also passt es genau");
                let places = cuts(&sheet, "formula");
                if let (Some(from), Some(to)) = (places.first(), places.last()) {
                    torn.push(format!("{base}^{exponent} {rest}, {up} letter heights up: from {from} to {to}"));
                }
            }
        }
    }
    assert!(torn.is_empty(), "{torn:#?}");
}

/// Fractions of a quick hand: the bar is aslant, shorter than what stands above and below it, and
/// clear of both. The parts are written in any order.
#[test]
fn loose_fractions_stay_whole() {
    let mut torn = Vec::new();
    for (top, bottom, bar) in [("7", "34", 0.9), ("10", "42", 1.0), ("a+b", "c", 0.8), ("3", "x+12", 0.7)] {
        for (gap, slope) in [(0.5, 0.0), (0.9, 0.0), (1.1, 0.0), (0.7, 0.12), (0.7, -0.12)] {
            for order in ["top bar bottom", "bar top bottom", "top bottom bar"] {
                for exponent in ["", "2"] {
                    let mut sheet = Sheet::new("spread-loose-fraction");
                    sheet.write("above", vec2(60.0, 80.0), H, "Rechne nun aus wie man es");
                    let long = 0.8 * H * top.len().max(bottom.len()) as f32;
                    let (x, y) = (110.0 + 0.5 * long, 130.0);
                    for part in order.split(' ') {
                        match part {
                            "top" => {
                                let base = y - (gap + 0.1) * H;
                                let end = sheet.write("fraction", vec2(x - 0.4 * H * top.len() as f32, base), H, top);
                                sheet.write("fraction", vec2(end - 1.0, base - 0.7 * H), 0.6 * H, exponent);
                            }
                            "bar" => {
                                let half = vec2(0.5 * bar * long, 0.5 * bar * long * slope);
                                sheet.line("fraction", vec2(x, y) - half, vec2(x, y) + half);
                            }
                            _ => {
                                sheet.write("fraction", vec2(x - 0.4 * H * bottom.len() as f32, y + (gap + 1.0) * H), H, bottom);
                            }
                        }
                    }
                    sheet.write("after", vec2(60.0, 185.0), H, "also passt es genau");
                    let places = cuts(&sheet, "fraction");
                    if let (Some(from), Some(to)) = (places.first(), places.last()) {
                        torn.push(format!("{top}^{exponent}/{bottom}, {order}, gap {gap}, slope {slope}: from {from} to {to}"));
                    }
                }
            }
        }
    }
    assert!(torn.is_empty(), "{} torn: {torn:#?}", torn.len());
}

/// A short heading with a line below it looks like a numerator with its bar.
#[test]
fn the_line_below_an_underlined_word_is_a_line_of_its_own() {
    let mut wrong = Vec::new();
    for (heading, text) in [("Aufgabe", "Rechne aus"), ("a)", "Rechne nun aus wie man es"), ("Satz", "Es gilt"), ("Nr 3", "x = 4 und y = 2")] {
        for spacing in [2.4, 3.0] {
            for double in [false, true] {
                let mut sheet = Sheet::new("spread-heading");
                let end = sheet.write("heading", vec2(60.0, 100.0), H, heading);
                sheet.line("heading", vec2(59.0, 100.0 + 0.4 * H), vec2(end, 100.0 + 0.42 * H));
                if double {
                    sheet.line("heading", vec2(59.0, 100.0 + 0.6 * H), vec2(end, 100.0 + 0.62 * H));
                }
                let base = 100.0 + spacing * H;
                sheet.write("text", vec2(60.0, base), H, text);
                sheet.write("next", vec2(60.0, base + 2.4 * H), H, "und noch eine Zeile");
                let below = sheet.below(70.0, base - 1.1 * H);
                if below != ["text", "next"] {
                    wrong.push(format!("{heading}, {text}, {spacing}, {double}: {below:?}"));
                }
            }
        }
    }
    assert!(wrong.is_empty(), "{wrong:#?}");
}

/// Limits below `lim` and clear of the ends of an integral sign, between two lines of text.
/// A page of physics notes, each line named by the number of the printed line it stands on. The
/// tests of the app write the same page.
fn physics_notes() -> (Sheet, Vec<String>) {
    let page = include_str!(concat!(env!("CARGO_MANIFEST_DIR"), "/../../../app/src/test/resources/room/wurf.txt"));
    let mut sheet = Sheet::new("spread-notes");
    let mut lines: Vec<String> = Vec::new();
    // The lines marked `next` belong to the page behind it.
    for (line, points) in page.lines().filter_map(|text| text.split_once(' ')).filter(|(line, _)| *line != "next") {
        let values: Vec<f32> = points.split([' ', ',']).map(|v| v.parse().expect("a number")).collect();
        let samples = values.chunks_exact(2).enumerate().filter_map(|(i, p)| Sample::quantized(p[0], p[1], 0.5, 0.0, i as f32 * 8.0));
        sheet.stroke(line, Brush::Ballpoint, if line == "1" { 1.65 } else { 1.35 }, samples.collect());
        if lines.last().is_none_or(|last| last != line) {
            lines.push(line.to_owned());
        }
    }
    (sheet, lines)
}

#[test]
fn an_index_goes_with_its_formula_at_every_height() {
    let (sheet, lines) = physics_notes();
    // The y of `v_y` hangs below the line and stands alone there.
    let plan = sheet.plan(300.0, 562.0);
    assert_eq!(plan.lines, 8, "lines from the gap on");
    for y in 50..=850 {
        let plan = sheet.plan(300.0, y as f32);
        for line in &lines {
            let ids = sheet.ids(line);
            let places: Vec<usize> = ids.iter().filter_map(|id| plan.below.iter().position(|other| other == id)).collect();
            assert!(places.is_empty() || places.len() == ids.len(), "line {line} is torn by a press at {y}");
            // All strokes of a line end where the line ends, so that they go to a new page together.
            let ends: HashSet<u32> = places.iter().map(|i| plan.line_ends[*i].to_bits()).collect();
            assert!(ends.len() <= 1, "line {line} has {} ends after a press at {y}", ends.len());
        }
    }
}

#[test]
fn limits_stay_with_their_sign() {
    for content in [Content::Limit, Content::LooseIntegral] {
        for seed in 1..=60u64 {
            let mut sheet = Sheet::new("spread-limits");
            sheet.rng = Rng(seed * 6_700_417);
            sheet.write("before", vec2(60.0, 80.0), H, "Wir berechnen nun den Wert");
            sheet.add("formula", content, vec2(60.0, 100.0));
            let end = sheet.area("formula").b;
            sheet.write("after", vec2(60.0, end + 3.0 * H), H, "und damit ist es fertig");
            sheet.sweep(110.0);
            assert_eq!(sheet.below(110.0, 90.0), ["formula", "after"], "{content:?} {seed}");
            assert_eq!(sheet.below(110.0, end + H), ["after"], "{content:?} {seed}");
        }
    }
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

/// Coordinate systems of any form between two paragraphs: only the fourth quadrant, whose axes
/// meet at the top like the lines of a T, axes longer than half a page, and axes as short as a
/// word.
#[test]
fn plots_are_not_cut() {
    const CM: f32 = 28.35;
    let forms = [
        (CM, [3, 3, 5, 3]),
        (CM, [0, 4, 6, 0]),
        (CM, [0, 0, 6, 4]),
        (CM, [4, 0, 4, 5]),
        (CM, [4, 0, 0, 4]),
        (CM, [4, 4, 0, 0]),
        (CM, [0, 2, 6, 3]),
        (CM, [3, 8, 3, 7]),
        (1.5 * CM, [4, 5, 5, 0]),
        (0.5 * CM, [0, 5, 2, 0]),
        (0.5 * CM, [0, 4, 2, 5]),
    ];
    let terms = ["0,5x^2-1", "-x^2/3", "e^x"];
    for ((tick, ticks), term) in forms.into_iter().zip(terms.into_iter().cycle()) {
        let mut sheet = Sheet::new("spread-plot");
        sheet.write("above 1", vec2(60.0, 60.0), H, "Gegeben ist die Funktion f mit");
        sheet.write("above 2", vec2(60.0, 84.0), H, "dem Graphen hier unten");
        let origin = vec2(60.0 + tick * ticks[0] as f32, 125.0 + tick * ticks[1] as f32);
        sheet.plot("plot", origin, tick, ticks, term);
        let end = sheet.area("plot").b;
        sheet.write("below 1", vec2(60.0, end + 35.0), H, "Der Graph hat ein Minimum");
        sheet.write("below 2", vec2(60.0, end + 59.0), H, "bei Null und ist");
        for x in [f32::NAN, 69.0, 80.0, origin.x, 160.0] {
            sheet.sweep(x);
        }
        assert_eq!(sheet.below(80.0, 100.0), ["plot", "below 1", "below 2"], "{ticks:?} {term}");
        assert_eq!(sheet.below(80.0, end + 12.0), ["below 1", "below 2"], "{ticks:?} {term}");
    }
}

/// A slider away from its graph is ordinary ink. So both go to another page together, and what ends between
/// them goes along; where the gap lies between them, what is below may not leave the page.
#[test]
fn a_graph_and_its_slider_go_to_another_page_together() {
    let mut sheet = Sheet::new("spread-plot-slider");
    sheet.write("above", vec2(60.0, 60.0), H, "Gegeben ist die Funktion f mit");
    sheet.plot_with_slider("graph", vec2(160.0, 200.0), "slider", vec2(160.0, 370.0));
    sheet.write("between", vec2(60.0, 322.0), H, "Der Graph ist eine Gerade");
    sheet.write("below 1", vec2(60.0, 420.0), H, "Sie geht durch den Ursprung");
    sheet.write("below 2", vec2(60.0, 444.0), H, "und steigt mit a");
    sheet.sweep(f32::NAN);
    sheet.sweep(80.0);
    let end = |plan: &SpreadPlan, sheet: &Sheet, item: &str| {
        let ends: Vec<f32> = plan.below.iter().zip(&plan.line_ends).filter(|(id, _)| sheet.is_of(item, **id)).map(|(_, end)| *end).collect();
        assert!(!ends.is_empty() && ends.iter().all(|end| *end == ends[0]), "{item} has one end: {ends:?}");
        ends[0]
    };

    assert_eq!(sheet.below(f32::NAN, 85.0), ["graph", "slider", "between", "below 1", "below 2"]);
    let plan = sheet.plan(f32::NAN, 85.0);
    let together = end(&plan, &sheet, "slider");
    assert_eq!((end(&plan, &sheet, "graph"), end(&plan, &sheet, "between")), (together, together));
    assert!(together < end(&plan, &sheet, "below 1") && end(&plan, &sheet, "below 1") < end(&plan, &sheet, "below 2"));
    assert_eq!(plan.lines, 2, "the line between them does not go by itself");
    assert!(plan.kept_bottom.is_nan(), "all of the graph can go");

    assert_eq!(sheet.below(f32::NAN, 303.0), ["slider", "between", "below 1", "below 2"], "room can be made between them");
    let plan = sheet.plan(f32::NAN, 303.0);
    assert_eq!(plan.kept_bottom, end(&plan, &sheet, "slider"), "the graph is not among what would go");
    assert!(end(&plan, &sheet, "between") < plan.kept_bottom && plan.kept_bottom < end(&plan, &sheet, "below 1"));
    assert_eq!(plan.lines, 3);

    assert_eq!(sheet.below(f32::NAN, 400.0), ["below 1", "below 2"]);
    assert!(sheet.plan(f32::NAN, 400.0).kept_bottom.is_nan());
}

/// A plot next to a paragraph stays as a whole when the paragraph is pulled apart.
#[test]
fn a_plot_beside_the_text_is_not_cut() {
    let mut sheet = Sheet::new("spread-plot-beside");
    sheet.paragraph("line", vec2(40.0, 100.0), 24.0, &TEXT);
    sheet.plot("plot", vec2(380.0, 190.0), 28.35, [3, 4, 4, 2], "0,5x^2-1");
    for x in [80.0, 380.0, 470.0, f32::NAN] {
        sheet.sweep(x);
    }
    assert_eq!(sheet.below(80.0, base(3) - 12.0), ["line 3", "line 4", "line 5", "line 6"]);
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

    // An image below the last line can be moved away from it, wherever the line is pressed.
    let mut sheet = Sheet::new("spread-image-below");
    sheet.write("line", vec2(60.0, 100.0), H, "Skizze:");
    sheet.boxed("image", kind::IMAGE, Rect { l: 60.0, t: 120.0, r: 300.0, b: 250.0 });
    sheet.highlight("image", vec2(100.0, 200.0), vec2(150.0, 210.0), 10.0);
    assert_eq!(sheet.below(100.0, 99.0), ["image"]);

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

/// Words and what they mean, far apart in two columns.
const VOCABULARY: [(&str, &str); 9] = [
    ("house", "Haus"),
    ("to achieve", "erreichen"),
    ("environment", "Umwelt"),
    ("although", "obwohl"),
    ("knowledge", "Wissen"),
    ("to suggest", "vorschlagen"),
    ("century", "Jahrhundert"),
    ("frequent", "häufig"),
    ("to avoid", "vermeiden"),
];

/// Presses above every row but the first one, at each of the places, and expects all of the rows
/// below to move.
fn assert_rows_stay_whole(sheet: &Sheet, rows: usize, spacing: f32, places: &[f32]) {
    for row in 1..rows {
        let y = 100.0 + spacing * row as f32 - 0.45 * H - 0.5 * spacing;
        let expected: Vec<String> = (row..rows).map(|row| format!("row {row}")).collect();
        for x in places {
            let plan = sheet.plan(*x, y);
            assert_eq!(sheet.items_below(&plan), expected, "at {x}, above row {row}, {spacing} pt apart");
            assert!(plan.sides.iter().all(|side| side.is_nan()), "{:?}", plan.sides);
        }
    }
}

/// A list is written row by row: its two sides belong together, however far apart they are.
#[test]
fn rows_written_one_after_the_other_stay_whole() {
    for (spacing, start) in [(20.0, 210.0), (24.0, 260.0), (30.0, 330.0)] {
        let mut sheet = Sheet::new("spread-vocabulary");
        let baseline = |row: usize| 100.0 + spacing * row as f32;
        for (row, (word, meaning)) in VOCABULARY.iter().enumerate() {
            let item = format!("row {row}");
            sheet.write(&item, vec2(60.0, baseline(row)), H, word);
            // One meaning was not known at first.
            if row != 3 {
                sheet.write(&item, vec2(start, baseline(row)), H, meaning);
            }
        }
        sheet.write("row 3", vec2(start, baseline(3)), H, VOCABULARY[3].1);
        assert_rows_stay_whole(&sheet, VOCABULARY.len(), spacing, &[80.0, start + 20.0]);
    }
}

/// The same with cells of three lines each.
#[test]
fn rows_with_several_lines_in_a_cell_stay_whole() {
    let mut sheet = Sheet::new("spread-cells");
    for cell in 0..4 {
        for (x, text) in [(60.0, ["erstens geht", "das schneller", "und besser"]), (320.0, ["zweitens ist", "es genauer", "aber dafür"])] {
            for (line, text) in text.iter().enumerate() {
                let row = 3 * cell + line;
                sheet.write(&format!("row {row}"), vec2(x, 100.0 + 24.0 * row as f32), H, text);
            }
        }
    }
    assert_rows_stay_whole(&sheet, 12, 24.0, &[80.0, 340.0]);
}

/// The words of a list as two lists that were written one after the other, with a word that was
/// added later on the side that was finished first.
#[test]
fn lists_written_one_after_the_other_are_columns() {
    let mut sheet = Sheet::new("spread-lists");
    let baseline = |row: usize| 100.0 + 24.0 * row as f32;
    for (row, (word, _)) in VOCABULARY.iter().enumerate() {
        sheet.write(&format!("left {row}"), vec2(60.0, baseline(row)), H, word);
    }
    for (row, (_, meaning)) in VOCABULARY.iter().enumerate() {
        sheet.write(&format!("right {row}"), vec2(260.0, baseline(row)), H, meaning);
    }
    let end = sheet.area("left 2").r;
    sheet.write("left 2", vec2(end + H, baseline(2)), H, "ja");
    for row in 1..VOCABULARY.len() {
        for (side, x) in [("left", 80.0), ("right", 280.0)] {
            let expected: Vec<String> = (row..VOCABULARY.len()).map(|row| format!("{side} {row}")).collect();
            assert_eq!(sheet.below(x, baseline(row) - 0.45 * H - 12.0), expected);
        }
    }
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

/// Drawings no higher than two or three lines of writing, with their labels.
#[test]
fn small_drawings_stay_whole() {
    type Lines = Vec<[f32; 4]>;
    type Labels<'a> = Vec<(&'a str, f32, f32, f32)>;
    let ring = |x: f32, y: f32, r: f32, n: usize| -> Lines {
        let corner = |i: usize| vec2(x, y) + vec2(0.0, r).rotated(2.0 * std::f32::consts::PI * i as f32 / n as f32);
        (0..n).map(|i| (corner(i), corner(i + 1))).map(|(a, b)| [a.x, a.y, b.x, b.y]).collect()
    };
    let circuit: Lines = vec![
        [70.0, 110.0, 120.0, 110.0],
        [120.0, 106.0, 150.0, 106.0],
        [150.0, 106.0, 150.0, 114.0],
        [150.0, 114.0, 120.0, 114.0],
        [120.0, 114.0, 120.0, 106.0],
        [150.0, 110.0, 220.0, 110.0],
        [220.0, 110.0, 220.0, 132.0],
        [70.0, 110.0, 70.0, 132.0],
        [70.0, 132.0, 138.0, 132.0],
        [138.0, 124.0, 138.0, 140.0],
        [142.0, 128.0, 142.0, 136.0],
        [142.0, 132.0, 220.0, 132.0],
    ];
    // Two atoms of carbon and six of hydrogen, with a bond between each two of them.
    let ethane: Lines = vec![
        [112.0, 126.0, 124.0, 126.0],
        [84.0, 126.0, 96.0, 126.0],
        [140.0, 126.0, 152.0, 126.0],
        [104.0, 107.0, 104.0, 117.0],
        [104.0, 134.0, 104.0, 144.0],
        [132.0, 107.0, 132.0, 117.0],
        [132.0, 134.0, 132.0, 144.0],
    ];
    let mut benzene = ring(110.0, 126.0, 16.0, 6);
    benzene.extend([[100.0, 122.0, 100.0, 131.0], [112.0, 138.0, 121.0, 133.0], [112.0, 114.0, 121.0, 119.0], [124.0, 118.0, 134.0, 112.0]]);
    // A box on the ground with three forces.
    let mut forces: Lines = vec![[80.0, 138.0, 170.0, 138.0], [110.0, 122.0, 134.0, 122.0], [134.0, 122.0, 134.0, 138.0], [110.0, 138.0, 110.0, 122.0]];
    forces.extend([[122.0, 122.0, 122.0, 104.0], [122.0, 104.0, 119.0, 108.0], [122.0, 104.0, 125.0, 108.0]]);
    forces.extend([[134.0, 130.0, 156.0, 130.0], [156.0, 130.0, 151.0, 127.0], [156.0, 130.0, 151.0, 133.0]]);
    let tree: Lines = vec![
        [70.0, 126.0, 110.0, 110.0],
        [70.0, 126.0, 110.0, 142.0],
        [122.0, 107.0, 156.0, 100.0],
        [122.0, 108.0, 156.0, 118.0],
        [122.0, 144.0, 156.0, 136.0],
        [122.0, 145.0, 156.0, 154.0],
    ];
    let mut axis: Lines = vec![[70.0, 126.0, 250.0, 126.0], [250.0, 126.0, 245.0, 122.0], [250.0, 126.0, 245.0, 130.0]];
    axis.extend((0..8).map(|i| 80.0 + 20.0 * i as f32).map(|x| [x, 122.0, x, 130.0]));

    let drawings: [(&str, Lines, Labels); 6] = [
        ("circuit", circuit, vec![("R", 130.0, 102.0, H), ("U", 146.0, 146.0, H)]),
        (
            "ethane",
            ethane,
            vec![
                ("C", 101.0, 130.0, H),
                ("C", 129.0, 130.0, H),
                ("H", 75.0, 130.0, H),
                ("H", 154.0, 130.0, H),
                ("H", 101.0, 104.0, H),
                ("H", 101.0, 158.0, H),
                ("H", 129.0, 104.0, H),
                ("H", 129.0, 158.0, H),
            ],
        ),
        ("benzene", benzene, vec![("OH", 136.0, 112.0, H)]),
        ("forces", forces, vec![("F", 126.0, 112.0, H), ("F", 158.0, 128.0, 0.8 * H)]),
        ("tree", tree, vec![("A", 112.0, 112.0, H), ("B", 112.0, 150.0, H), ("A", 158.0, 102.0, H), ("B", 158.0, 122.0, H), ("A", 158.0, 139.0, H), ("B", 158.0, 158.0, H)]),
        (
            "axis",
            axis,
            vec![("0", 78.0, 140.0, 0.6 * H), ("1", 98.0, 140.0, 0.6 * H), ("2", 118.0, 140.0, 0.6 * H), ("3", 138.0, 140.0, 0.6 * H), ("4", 158.0, 140.0, 0.6 * H)],
        ),
    ];
    let mut torn = Vec::new();
    for (name, lines, labels) in &drawings {
        for labels_first in [false, true] {
            let mut sheet = Sheet::new("spread-small-drawing");
            sheet.write("above", vec2(60.0, 74.0), H, "Zeichne nun alles auf");
            let write = |sheet: &mut Sheet| {
                for (text, x, y, size) in labels {
                    sheet.write(name, vec2(*x, *y), *size, text);
                }
            };
            if labels_first {
                write(&mut sheet);
            }
            for [ax, ay, bx, by] in lines {
                sheet.line(name, vec2(*ax, *ay), vec2(*bx, *by));
            }
            if !labels_first {
                write(&mut sheet);
            }
            sheet.write("below", vec2(60.0, sheet.area(name).b + 24.0), H, "und rechne es aus");
            let places = cuts(&sheet, name);
            if let (Some(from), Some(to)) = (places.first(), places.last()) {
                torn.push(format!("{name}, labels first {labels_first}: from {from} to {to}"));
            }
            assert_eq!(sheet.below(100.0, sheet.area(name).b + 6.0), ["below"], "{name}");
            assert_eq!(sheet.below(100.0, sheet.area(name).t - 6.0), [*name, "below"], "{name}");
        }
    }
    assert!(torn.is_empty(), "{torn:#?}");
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
    let bytes = || stored(&sheet.page.view().elements);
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

/// Everything that belongs together stays together wherever the page is pressed, and what does
/// not can be pulled apart, in any order.
#[test]
fn formulas_drawings_and_text_stay_whole_and_can_be_pulled_apart() {
    for seed in 1..=60u64 {
        let mut sheet = Sheet::new("spread-content");
        sheet.rng = Rng(seed * 104_729);
        let mut y = 30.0;
        let mut names: Vec<String> = Vec::new();
        for i in 0..9 {
            let content = Content::ALL[(sheet.rng.unit() * Content::ALL.len() as f32) as usize];
            let is_text = sheet.rng.unit() < 0.4;
            let name = if is_text { format!("{i} text") } else { format!("{i} {content:?}") };
            if is_text {
                let words = 2 + (sheet.rng.unit() * 6.0) as usize;
                sheet.write_words(&name, vec2(60.0, y + 3.0 * H), words);
            } else {
                sheet.add(&name, content, vec2(60.0, y + 1.5 * H));
            }
            // Items follow each other as closely as lines of text.
            y = sheet.area(&name).b;
            names.push(name);
        }
        for i in 1..names.len() {
            let gap = (sheet.area(&names[i - 1]).b + sheet.area(&names[i]).t) * 0.5;
            assert_eq!(sheet.below(100.0, gap), names[i..], "page {seed}, above {}", names[i]);
        }
        sheet.sweep(100.0);
    }
}

#[test]
fn lines_of_any_length_distance_and_slope_are_told_apart() {
    for seed in 1..=80u64 {
        let mut sheet = Sheet::new("spread-random-lines");
        sheet.rng = Rng(seed * 7919);
        let (spacing, slope) = (sheet.rng.range(2.4, 4.0) * H, sheet.rng.range(-0.03, 0.03));
        let baseline = |line: usize, x: f32| 100.0 + spacing * line as f32 + slope * x;
        for line in 0..10 {
            let words = 1 + (sheet.rng.unit() * 9.0) as usize;
            let mut x = 40.0 + sheet.rng.range(0.0, 20.0);
            for _ in 0..words {
                x = sheet.write_words(&format!("line {line}"), vec2(x, baseline(line, x)), 1);
            }
        }
        for line in 1..10 {
            let below = sheet.below(60.0, baseline(line, 60.0) - 0.45 * H - 0.5 * spacing);
            assert_eq!(below.len(), 10 - line, "page {seed}, above line {line}: {below:?}");
        }
    }
}

#[test]
fn columns_of_any_shape_are_moved_one_by_one() {
    let mut wrong = Vec::new();
    for seed in 1..=60u64 {
        let mut sheet = Sheet::new("spread-random-columns");
        sheet.rng = Rng(seed * 15_485_863);
        let spacing = sheet.rng.range(2.4, 3.6) * H;
        let shift = sheet.rng.range(-0.5, 0.5) * spacing;
        let mut edge: f32 = 0.0;
        for line in 0..8 {
            let words = 3 + (sheet.rng.unit() * 3.0) as usize;
            edge = edge.max(sheet.write_words(&format!("left {line}"), vec2(40.0, 100.0 + spacing * line as f32), words));
        }
        let start = edge + sheet.rng.range(2.0, 7.0) * H;
        for line in 0..8 {
            let words = 3 + (sheet.rng.unit() * 3.0) as usize;
            sheet.write_words(&format!("right {line}"), vec2(start, 100.0 + shift + spacing * line as f32), words);
        }
        for line in 1..8 {
            let y = 100.0 + spacing * line as f32 - 0.45 * H - 0.5 * spacing;
            for (side, x, y) in [("left", 80.0, y), ("right", start + 40.0, y + shift)] {
                let below = sheet.below(x, y);
                if below.len() != 8 - line || below.iter().any(|item| !item.starts_with(side)) {
                    wrong.push(format!("page {seed}, {side} column above line {line}: {below:?}"));
                }
            }
        }
    }
    assert!(wrong.is_empty(), "{wrong:#?}");
}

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
    let page = open_page(name);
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
    let start = spent_ms();
    let found = plan(&page.view(), 200.0, 2000.0);
    assert!(found.lines > 90 && found.below.len() > 9_000, "{} lines, {} strokes", found.lines, found.below.len());
    assert!(page.spread(&found.below, 20.0, &[]).expect("applies").is_some());
    let time = spent_ms() - start;
    assert!(time < 5e3, "{time} ms");
}

/// Pages full of one kind of stroke: whatever it is taken for, the work stays bounded.
#[test]
fn scribbles_are_planned_in_time() {
    let letter = [vec2(3.0, 5.0), vec2(6.0, 0.0)];
    let kinds: [(&str, &[Vec2]); 5] = [
        ("letters", &letter),
        ("flat", &[vec2(30.0, 0.0)]),
        ("upright", &[vec2(0.0, 40.0)]),
        ("diagonal", &[vec2(40.0, 40.0)]),
        ("closed", &[vec2(4.0, 10.0), vec2(0.0, 20.0), vec2(1.0, 1.0)]),
    ];
    for (name, path) in kinds {
        let page = open_page("spread-scribbles");
        let mut rng = Rng(77);
        for i in 0..10_000 {
            let at = vec2(rng.range(0.0, 595.0), rng.range(0.0, 842.0));
            // Letters in between, so that the writing keeps its height.
            let path = if i % 2 == 0 { &letter } else { path };
            let points: Vec<Vec2> = std::iter::once(at).chain(path.iter().map(|p| at + *p)).collect();
            let samples = points.windows(2).flat_map(|w| line_samples(w[0], w[1], 3.0)).collect();
            page.add_stroke(|id| Stroke::new(stroke_data(id, Brush::Ballpoint, 1.2, samples)));
        }
        let start = spent_ms();
        plan(&page.view(), 200.0, 400.0);
        let time = spent_ms() - start;
        assert!(time < 3e3, "{name}: {time} ms");
    }
}

/// A line with bends and a curve are drawings, not the straight line their first piece is.
#[test]
fn figures_with_bends_and_curves_are_drawings() {
    let (from, corner, to) = (vec2(60.0, 200.0), vec2(300.0, 200.0), vec2(300.0, 330.0));
    for (figure, is_line) in [
        (bent(&[from, corner], false), true),
        (bent(&[from, corner], true), true),
        (bent(&[from, corner, to], false), false),
        (bent(&[from, corner, to], true), false),
        (smooth(&[from, corner, to], false), false),
        (smooth(&[from, corner, to], true), false),
    ] {
        let page = open_page("spread-figures");
        page.add_stroke(|id| Stroke::new(figure_data(id, &figure)));
        let view = page.view();
        let (parts, _) = parts::parts(&view);
        assert_eq!(parts[0].straight.is_some(), is_line, "{figure:?}");
        assert_eq!(parts[0].role == parts::Role::Figure, !is_line, "{figure:?}");
        assert_eq!(parts[0].outline().is_some(), figure.is_closed(), "{figure:?}");
    }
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
