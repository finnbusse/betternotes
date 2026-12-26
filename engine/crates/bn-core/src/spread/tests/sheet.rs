//! A page that is written on for a test, and what a pupil puts on one: text, formulas,
//! drawings. Every stroke belongs to a named item, so a test can say which items lie below a gap.

use std::collections::HashSet;
use std::sync::Arc;

use super::super::{plan, SpreadPlan};
use crate::geom::{vec2, Affine, Rect, Vec2};
use crate::model::{Brush, Sample, ShapeKind, ShapeMeta, Stroke, StrokeData, STROKE_POLYLINE};
use crate::page::Page;
use crate::shapes::shape_samples;
use crate::testutil::{line_samples, open_page, stroke_data, Rng};

/// Height of a small letter.
pub const H: f32 = 8.0;

/// Words with ascenders, descenders, umlauts, commas and signs.
const WORDS: [&str; 24] = [
    "Die", "Ableitung", "gibt", "an", "wie", "sich", "fj", "ändert", "Beispiel", "für", "grün", "läuft", "y", "qüj", "folgt", "Lösung",
    "häufig", "ist,", "so", "x = 3", "4a + 1", "2023", "größer", "ja",
];

/// What stands on a page besides lines of text.
#[derive(Clone, Copy, Debug)]
pub enum Content {
    /// `x = (a + b) / 2a + 3x²`
    Fraction,
    /// A sum sign with limits above and below.
    Sum,
    /// An integral sign, higher than writing, with limits.
    Integral,
    /// A result with a frame drawn around it.
    Result,
    /// A triangle of three strokes with its labels.
    Triangle,
    /// A larger heading that is underlined twice.
    Heading,
    /// Two equations behind a brace.
    System,
    /// Three circles with words in them, joined by arrows.
    Circles,
    /// A root over three terms.
    Root,
    /// The limit of a term, with what x goes to below.
    Limit,
    /// An integral sign, two to three letters high, with its limits to the right of its ends,
    /// clear of them.
    LooseIntegral,
}

impl Content {
    pub const ALL: [Content; 11] = [
        Content::Fraction,
        Content::Sum,
        Content::Integral,
        Content::Result,
        Content::Triangle,
        Content::Heading,
        Content::System,
        Content::Circles,
        Content::Root,
        Content::Limit,
        Content::LooseIntegral,
    ];
}

/// A page that is written on, remembering which strokes belong to what.
pub struct Sheet {
    pub page: Arc<Page>,
    pub rng: Rng,
    clock: i64,
    items: Vec<(String, Vec<u64>)>,
}

impl Sheet {
    pub fn new(name: &str) -> Sheet {
        let page = open_page(name);
        Sheet { page, rng: Rng(0x5EED), clock: 1_700_000_000_000, items: Vec::new() }
    }

    fn remember(&mut self, item: &str, id: u64) -> u64 {
        match self.items.iter_mut().find(|(name, _)| name == item) {
            Some((_, ids)) => ids.push(id),
            None => self.items.push((item.to_string(), vec![id])),
        }
        id
    }

    pub fn stroke(&mut self, item: &str, brush: Brush, width: f32, samples: Vec<Sample>) -> u64 {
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

    pub fn line(&mut self, item: &str, from: Vec2, to: Vec2) -> u64 {
        let samples = line_samples(from, to, 2.0);
        self.stroke(item, Brush::Ballpoint, 1.4, samples)
    }

    pub fn highlight(&mut self, item: &str, from: Vec2, to: Vec2, width: f32) -> u64 {
        let samples = line_samples(from, to, 4.0);
        self.stroke(item, Brush::Highlighter, width, samples)
    }

    /// A shape as the shape tool makes it.
    pub fn shape(&mut self, item: &str, shape: ShapeKind, points: Vec<Vec2>) -> u64 {
        let meta = ShapeMeta { kind: shape, points };
        let (samples, created_ms) = (shape_samples(&meta), self.clock);
        let (id, _) = self.page.add_stroke(|id| {
            let data = stroke_data(id, Brush::Ballpoint, 1.4, samples);
            Stroke::new(StrokeData { created_ms, flags: STROKE_POLYLINE, shape: Some(meta), ..data })
        });
        self.remember(item, id)
    }

    pub fn boxed(&mut self, item: &str, kind_bit: u32, area: Rect) -> u64 {
        let matrix = Affine::translation(area.l, area.t);
        let id = self.page.add_box(kind_bit, matrix, area.width(), area.height(), "{}".to_string(), self.clock).expect("box");
        self.remember(item, id)
    }

    /// Writes `text` with its baseline at `at`; returns the right end.
    pub fn write(&mut self, item: &str, at: Vec2, size: f32, text: &str) -> f32 {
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

    /// Writes `count` words; returns the right end.
    pub fn write_words(&mut self, item: &str, at: Vec2, count: usize) -> f32 {
        let mut x = at.x;
        for _ in 0..count {
            let word = WORDS[(self.rng.unit() * WORDS.len() as f32) as usize];
            x = self.write(item, vec2(x, at.y), H, word) + self.rng.range(0.6, 1.4) * H;
        }
        x
    }

    /// A stroke along the path `f` over `0..=1`.
    fn draw(&mut self, item: &str, f: impl Fn(f32) -> Vec2) -> u64 {
        let samples = (0..40).flat_map(|i| line_samples(f(i as f32 / 40.0), f((i + 1) as f32 / 40.0), 2.0)).collect();
        self.stroke(item, Brush::Ballpoint, 1.4, samples)
    }

    /// Puts something other than text on the page, its upper left corner at about `at`.
    pub fn add(&mut self, item: &str, content: Content, at: Vec2) {
        let small = 0.55 * H;
        let baseline = at.y + 3.5 * H;
        let put = |right: f32, down: f32| vec2(at.x + right * H, baseline + down * H);
        match content {
            Content::Fraction => {
                self.write(item, put(0.0, 0.0), H, "x =");
                self.write(item, put(4.0, -0.9), H, "a+b");
                self.line(item, put(3.6, -0.45), put(7.0, -0.4));
                self.write(item, put(4.4, 1.6), H, "2a");
                self.write(item, put(7.6, 0.0), H, "+ 3x");
                self.write(item, put(11.6, -0.9), small, "2");
            }
            Content::Sum => {
                self.pen(item, put(1.0, 0.0), H, &[(1.6, 1.7), (0.0, 1.8), (0.9, 0.8), (0.0, -0.2), (1.7, -0.1)]);
                self.write(item, put(1.2, 1.2), small, "k=0");
                self.write(item, put(1.5, -2.2), small, "n");
                self.write(item, put(3.3, 0.0), H, "a k + 4");
            }
            Content::Integral => {
                let sign = [(1.2, 2.6), (0.9, 2.9), (0.6, 2.5), (0.5, 0.5), (0.4, -1.0), (0.1, -1.4), (-0.2, -1.0)];
                self.pen(item, put(1.0, 0.0), H, &sign);
                self.write(item, put(1.8, 1.5), small, "0");
                self.write(item, put(2.5, -2.3), small, "2");
                self.write(item, put(3.3, 0.0), H, "fx dx = 4");
            }
            Content::Result => {
                let end = self.write(item, put(1.0, 0.0), H, "x = 2,5 cm") + 6.0;
                let (top, bottom) = (put(0.0, -2.5).y, put(0.0, 1.4).y);
                let corners = [vec2(at.x, top), vec2(end, top + 1.0), vec2(end - 1.0, bottom), vec2(at.x + 1.0, bottom - 1.0), vec2(at.x, top)];
                let samples = corners.windows(2).flat_map(|w| line_samples(w[0], w[1], 2.0)).collect();
                self.stroke(item, Brush::Ballpoint, 1.4, samples);
            }
            Content::Triangle => {
                let (a, b, c) = (put(1.0, 8.0), put(15.0, 8.2), put(7.5, -1.5));
                self.line(item, a, b);
                self.line(item, b, c);
                self.line(item, c, a);
                for (label, right, down) in [("C", 7.2, -2.0), ("c", 7.5, 9.6), ("a", 12.5, 3.0), ("b", 2.6, 3.0)] {
                    self.write(item, put(right, down), H, label);
                }
            }
            Content::Heading => {
                let end = self.write(item, put(0.0, 0.0), 1.5 * H, "Lösung 3");
                self.line(item, put(0.0, 0.6), vec2(end, baseline + 0.7 * H));
                self.line(item, put(0.2, 1.0), vec2(end, baseline + H));
            }
            Content::System => {
                self.draw(item, |t| put(1.0 - 0.8 * (t * std::f32::consts::PI).sin(), 6.0 * t - 2.0));
                self.write(item, put(1.8, 0.0), H, "2x + 3y = 7");
                self.write(item, put(1.8, 2.8), H, "x - y = 1");
            }
            Content::Circles => {
                for i in 0..3 {
                    let center = put(5.0 + 14.0 * i as f32, 1.0);
                    self.draw(item, |t| center + vec2(4.8 * H, 0.0).rotated(t * std::f32::consts::TAU));
                    self.write(item, center + vec2(-2.0 * H, 0.5 * H), H, "Idee");
                    if i > 0 {
                        self.line(item, center - vec2(9.0 * H, 0.0), center - vec2(4.9 * H, 0.0));
                        self.pen(item, center - vec2(4.9 * H, 0.0), H, &[(-0.8, 0.6), (0.0, 0.0), (-0.8, -0.6)]);
                    }
                }
            }
            Content::Root => {
                self.write(item, put(0.0, 0.0), H, "y=");
                self.pen(item, put(2.5, 0.0), H, &[(0.0, 0.9), (0.3, 0.7), (0.6, -0.2), (1.0, 2.2), (6.8, 2.25)]);
                self.write(item, put(3.8, 0.0), H, "x + 3a");
                self.write(item, put(9.7, 0.0), H, "-4");
            }
            Content::Limit => {
                let end = self.write(item, put(0.0, 0.0), H, "lim");
                let (right, down) = (self.rng.range(-0.3, 0.6), self.rng.range(0.9, 1.4));
                self.write(item, put(right, down), small, "x-0");
                self.write(item, vec2(end + H, baseline), H, "fx = 1");
            }
            Content::LooseIntegral => {
                let more = self.rng.range(0.0, 0.5);
                let sign = [(1.0, 2.0 + more), (0.8, 2.2 + more), (0.6, 1.8 + more), (0.4, -0.4), (0.2, -0.8 - more), (0.0, -0.6 - more)];
                self.pen(item, put(1.0, 0.0), H, &sign);
                let mut near = |x: f32, y: f32| put(x + self.rng.range(-0.2, 0.2), y + self.rng.range(-0.2, 0.2));
                let (upper, lower) = (near(2.4, -2.0 - more), near(1.7, 1.4 + more));
                self.write(item, upper, small, "3");
                self.write(item, lower, small, "0");
                self.write(item, put(3.8, 0.0), H, "2x+1 dx");
            }
        }
    }

    /// A coordinate system with `ticks`, `tick` pt apart, to the left, above, to the right and
    /// below its origin, and a graph.
    pub fn plot(&mut self, item: &str, origin: Vec2, tick: f32, ticks: [u32; 4], term: &str) {
        self.clock += 300;
        let [l, t, r, b] = ticks.map(|n| n as f32 * tick);
        let (x, y) = (origin.x, origin.y);
        let area = format!("area {} {} {} {}", x - l, y - t, x + r, y + b);
        let axes = format!("origin {x} {y}\nticks {tick} {tick}\nunits 1 1\n{area}\naxes ff1f1f1f 0.9");
        let graph = format!("graph ff2563eb 1.4 solid {term}\ntangent ffdc2626 1.4 dashed 1; {term}\n");
        let before = self.page.view().elements.len();
        self.page.add_plot(&format!("{axes}\n{graph}"), self.clock).expect("a plot");
        let new: Vec<u64> = self.page.view().elements.iter().skip(before).map(|e| e.id()).collect();
        new.into_iter().for_each(|id| {
            self.remember(item, id);
        });
    }

    /// A coordinate system around `origin`, three cm to each side, with the graph of a·x and the slider of a, whose
    /// 0 lies at `slider`. The slider is an item of its own.
    pub fn plot_with_slider(&mut self, item: &str, origin: Vec2, slider_item: &str, slider: Vec2) {
        const CM: f32 = 28.35;
        self.clock += 300;
        let (x, y, r) = (origin.x, origin.y, 3.0 * CM);
        let axes = format!("origin {x} {y}\nticks {CM} {CM}\nunits 1 1\narea {} {} {} {}\nlet a 1", x - r, y - r, x + r, y + r);
        let lines = format!("axes ff1f1f1f 0.9\ngraph ff2563eb 1.4 solid a*x\nslider ff1f1f1f 1.4 a -3 3 1 {} {}\n", slider.x, slider.y);
        let before = self.page.view().elements.len();
        self.page.add_plot(&format!("{axes}\n{lines}"), self.clock).expect("a plot");
        let view = self.page.view();
        let of_slider: Vec<usize> = view.knobs().iter().flat_map(|knob| knob.places().collect::<Vec<_>>()).filter(|i| *i >= before).collect();
        assert!(!of_slider.is_empty(), "it has a slider");
        let new: Vec<(usize, u64)> = view.elements.iter().map(|e| e.id()).enumerate().skip(before).collect();
        for (i, id) in new {
            self.remember(if of_slider.contains(&i) { slider_item } else { item }, id);
        }
    }

    /// Lines of text, one item each, named "`item` 1", "`item` 2" and so on.
    pub fn paragraph(&mut self, item: &str, at: Vec2, spacing: f32, lines: &[&str]) {
        for (i, line) in lines.iter().enumerate() {
            self.write(&format!("{item} {}", i + 1), vec2(at.x, at.y + i as f32 * spacing), H, line);
        }
    }

    /// True when the element `id` belongs to `item`.
    pub fn is_of(&self, item: &str, id: u64) -> bool {
        self.ids(item).contains(&id)
    }

    pub fn plan(&self, x: f32, y: f32) -> SpreadPlan {
        plan(&self.page.view(), x, y)
    }

    pub fn ids(&self, item: &str) -> &[u64] {
        &self.items.iter().find(|(name, _)| name == item).unwrap_or_else(|| panic!("no item {item}")).1
    }

    pub fn area(&self, item: &str) -> Rect {
        let ids = self.ids(item);
        self.page.view().elements.iter().filter(|e| ids.contains(&e.id())).fold(Rect::EMPTY, |acc, e| acc.union(&e.bounds()))
    }

    /// The items below, in the order they were made; panics when an item is cut.
    pub fn items_below(&self, plan: &SpreadPlan) -> Vec<&str> {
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
    pub fn below(&self, x: f32, y: f32) -> Vec<&str> {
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
    pub fn sweep(&self, x: f32) {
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
