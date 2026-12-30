//! Tests of every function that changes a page in one step without being an ordinary stroke:
//! copies, scratching out, making room, corners of shapes, plots, guided strokes. Whatever it
//! does, it is one step of undo and one revision, a tile that is completed is the tile that is
//! drawn anew, boxes are only announced when they can have changed, and a crash at any moment
//! leaves the page as it was before or as it is after. A function that changes a page belongs
//! into [`CHANGES`].

use std::collections::BTreeSet;
use std::path::Path;
use std::sync::Arc;

use crate::erase::{EraseMode, EraseSession};
use crate::geom::{vec2, Affine, Rect, Vec2};
use crate::journal::settle_drafts;
use crate::model::{kind, Brush, Sample, ShapeKind, Stroke, StrokeData};
use crate::page::Page;
use crate::render::{render_tile, update_tile, Layer, Paper, Viewport, RENDER_SKIP_LIFTED, RENDER_SKIP_SELECTED};
use crate::session::{EdgeGuide, StrokeSession};
use crate::shapes::{shape_samples, spanned_shape, Grip};
use crate::sim_disk::SimDisk;
use crate::spread;
use crate::storage::{encode, Health};
use crate::testutil::{hand, line_samples, stored, stroke_data, Rng};

/// Millimetres on the glass per pt of a page in its true size.
const TRUE_SIZE: f32 = 25.4 / 72.0;
/// Epoch ms at which the oldest ink was written.
const THEN: i64 = 1_750_000_000_000;

const PLOT: &str = "origin 170 420\nticks 20 20\nunits 1 1\narea 110 360 230 480\naxes ff1f1f1f 0.9\ngraph ff2563eb 1.4 solid x^2 - 1";

/// A plot that is on the page from the beginning, and what becomes of it.
const DRAWN: &str = "origin 400 620\nticks 20 20\nunits 1 1\narea 340 560 460 680\naxes ff1f1f1f 0.9\ngraph ff2563eb 1.4 solid x^2 - 1";

/// One with two sliders beside it, and what becomes of it when one of them is pulled.
const SLIDING: &str = "origin 400 180\nticks 20 20\nunits 1 1\narea 340 120 460 240\naxes ff1f1f1f 0.9\nlet a 0.5\nlet b -1\ngraph ff2563eb 1.4 solid a*x^2+b\nderivative ff2563eb 1.4 dashed a*x^2+b\nname ff2563eb f a*x^2+b\nmark ff2563eb 1.1 0; a*x^2+b\nslider ff1f1f1f 1.4 a -3 3 1 400 300\nslider ff1f1f1f 1.4 b -3 3 1 400 345";

fn index(rng: &mut Rng, n: usize) -> usize {
    ((rng.unit() * n as f32) as usize).min(n - 1)
}

fn open(disk: &SimDisk, name: &str) -> Arc<Page> {
    Page::open_on(disk.shared(), Path::new(&format!("/docs/d/pages/{name}.bnp"))).expect("a page always opens")
}

/// What the page would look like when it is opened again now.
fn picture(page: &Page) -> Vec<u8> {
    let content = settle_drafts(page.content_for_tests());
    encode(&content.elements, content.next_id)
}

fn elements(page: &Page) -> Vec<u8> {
    stored(&page.view().elements)
}

/// The page as the user sees it: with the text that is being typed.
fn seen(page: &Page) -> Vec<u8> {
    stored(&settle_drafts(page.content_for_tests()).elements)
}

fn all_ids(page: &Page) -> Vec<u64> {
    page.view().elements.iter().map(|e| e.id()).collect()
}

fn add(page: &Page, brush: Brush, created_ms: i64, samples: Vec<Sample>) -> u64 {
    page.add_stroke(|id| Stroke::new(StrokeData { created_ms, ..stroke_data(id, brush, 1.4, samples) })).0
}

/// The samples of a quick pen along the corners `path`.
fn along(path: &[Vec2]) -> Vec<Sample> {
    let mut samples: Vec<Sample> = path.windows(2).flat_map(|w| line_samples(w[0], w[1], 2.0)).collect();
    for (i, sample) in samples.iter_mut().enumerate() {
        sample.dt_ms = 4.0 * i as f32;
    }
    samples
}

/// Five round letters that stand on the line `y`.
fn word(page: &Page, x: f32, y: f32, created_ms: i64) -> Vec<u64> {
    let letter = |i: usize| {
        let circle = |k: usize| vec2(0.0, 5.0).rotated(k as f32 * std::f32::consts::TAU / 12.0) + vec2(x + 6.0 + 14.0 * i as f32, y - 5.0);
        along(&(0..=12).map(circle).collect::<Vec<Vec2>>())
    };
    (0..5).map(|i| add(page, Brush::Ballpoint, created_ms + 300 * i as i64, letter(i))).collect()
}

/// A scratch over the word at the same place.
fn scratch(page: &Page, x: f32, y: f32, created_ms: i64) -> u64 {
    let runs: Vec<Vec2> = (0..9).map(|i| vec2(if i % 2 == 0 { x - 6.0 } else { x + 78.0 }, y - 9.5 + i as f32)).collect();
    add(page, Brush::Ballpoint, created_ms, along(&runs))
}

fn triangle(page: &Page, at: Vec2, created_ms: i64) -> u64 {
    let meta = spanned_shape(ShapeKind::Triangle, at, at + vec2(50.0, 40.0));
    let samples = shape_samples(&meta);
    page.add_stroke(|id| Stroke::new(StrokeData { shape: Some(meta), created_ms, ..stroke_data(id, Brush::Shape, 1.2, samples) })).0
}

/// A page with everything the functions work on, and another one next to it.
struct Sheet {
    page: Arc<Page>,
    other: Arc<Page>,
    lines: [Vec<u64>; 2],
    scratch: u64,
    triangle: u64,
    /// A text box in which somebody is typing.
    text: u64,
    image: u64,
}

impl Sheet {
    fn new(disk: &SimDisk) -> Sheet {
        let (page, other) = (open(disk, "p"), open(disk, "other"));
        let first = word(&page, 40.0, 60.0, THEN);
        let marker = line_samples(vec2(38.0, 104.0), vec2(120.0, 104.0), 2.0);
        add(&page, Brush::Highlighter, THEN + 4_000, marker);
        let text = page.add_box(kind::TEXT, Affine::translation(150.0, 90.0), 80.0, 20.0, "{\"text\":\"as it was\"}".into(), THEN).expect("text");
        let image = page.add_box(kind::IMAGE, Affine::translation(40.0, 190.0), 60.0, 40.0, "{\"asset\":\"a.png\"}".into(), THEN).expect("image");
        let second = word(&page, 40.0, 110.0, THEN + 5_000);
        let triangle = triangle(&page, vec2(150.0, 130.0), THEN + 9_000);
        let scratch = scratch(&page, 40.0, 60.0, THEN + 60_000);
        page.add_plot(DRAWN, THEN + 65_000).expect("plot");
        page.add_plot(SLIDING, THEN + 66_000).expect("plot");
        page.set_draft(text, Some("{\"text\":\"being typed\"}".into()), 31.0);
        word(&other, 60.0, 200.0, THEN + 70_000);
        other.add_box(kind::TEXT, Affine::translation(60.0, 220.0), 80.0, 20.0, "{\"text\":\"there\"}".into(), THEN).expect("text");
        Sheet { page, other, lines: [first, second], scratch, triangle, text, image }
    }

    /// The ids of everything below the first line.
    fn below(&self) -> Vec<u64> {
        [&self.lines[1][..], &[self.triangle, self.text, self.image]].concat()
    }

    fn pen(&self, samples: &[Sample]) -> StrokeSession {
        let mut session = StrokeSession::new(self.page.clone(), Brush::Fountain, 0xFF10_2030, 1.6, 1.0, 0, THEN + 90_000).expect("begin");
        let flat: Vec<f32> = samples.iter().flat_map(|s| [s.x, s.y, s.pressure, s.tilt, s.dt_ms]).collect();
        session.feed(&flat, samples.len()).expect("feed");
        session
    }
}

/// A function that changes a page.
struct Change {
    name: &'static str,
    /// It never touches a box, so the app need not read them again.
    ink_alone: bool,
    /// How many undo steps it is.
    steps: usize,
    /// Does it and returns the dirty area.
    run: fn(&Sheet) -> Rect,
}

const CHANGES: [Change; 14] = [
    Change {
        name: "copies from another page",
        ink_alone: false,
        steps: 1,
        run: |s| s.page.copy_elements(&s.other, &all_ids(&s.other), &Affine::translation(3.0, 120.0)).expect("copy").1,
    },
    Change {
        name: "copies on the same page",
        ink_alone: false,
        steps: 1,
        run: |s| s.page.copy_elements(&s.page, &s.below(), &Affine::scale_rotate_about(vec2(40.0, 60.0), 0.5, 0.0)).expect("copy").1,
    },
    Change { name: "a scratch", ink_alone: true, steps: 1, run: |s| s.page.scratch_out(s.scratch, TRUE_SIZE).1 },
    Change {
        name: "room between two lines",
        ink_alone: false,
        steps: 1,
        run: |s| s.page.spread(&s.below(), 33.3, &[]).expect("spread").unwrap_or(Rect::EMPTY),
    },
    Change {
        name: "a line that goes and the rest that moves up",
        ink_alone: false,
        steps: 1,
        run: |s| s.page.spread(&[s.triangle, s.image], -40.0, &[&s.lines[1][..], &[s.text]].concat()).expect("spread").unwrap_or(Rect::EMPTY),
    },
    Change { name: "ink that goes", ink_alone: false, steps: 1, run: |s| s.page.spread(&[], 0.0, &s.lines[0]).expect("spread").unwrap_or(Rect::EMPTY) },
    Change {
        name: "the corners of a shape",
        ink_alone: true,
        steps: 1,
        run: |s| s.page.shape_set_points(s.triangle, &[160.0, 200.0, 230.0, 150.0, 170.5, 120.25]),
    },
    Change {
        name: "a figure that is pulled",
        ink_alone: true,
        steps: 1,
        run: |s| {
            let Some(mut grip) = Grip::new(s.page.clone(), s.triangle, 1, vec2(200.0, 170.0), hand()) else { return Rect::EMPTY };
            grip.to(vec2(238.0, 163.0), f32::NAN);
            grip.end()
        },
    },
    Change { name: "a plot", ink_alone: false, steps: 1, run: |s| s.page.add_plot(PLOT, THEN + 80_000).expect("plot").1 },
    Change {
        name: "a plot that is changed",
        ink_alone: false,
        steps: 1,
        run: |s| {
            let low = vec2(400.0, 640.0);
            let Some(lifted) = s.page.lift_plot(Some(low), 8.0) else { return Rect::EMPTY };
            let (text, _) = s.page.plot_at(Some(low), 8.0).expect("it is open");
            let term = if text.contains("0,5") { "x^2 - 1" } else { "0,5x^2 - 1" };
            let graph = format!("graph ff2563eb 1.4 solid {term}");
            let changed: Vec<&str> = text.lines().map(|line| if line.starts_with("graph") { &graph[..] } else { line }).collect();
            let (_, dirty) = s.page.replace_plot(&changed.join("\n"), THEN + 85_000).expect("changed");
            assert_eq!(dirty.union(&lifted), dirty);
            dirty
        },
    },
    Change { name: "a plot with sliders", ink_alone: false, steps: 1, run: |s| s.page.add_plot(&SLIDING.replace("180", "500").replace("120 460 240", "440 460 560").replace("400 3", "600 6"), THEN + 80_000).expect("plot").1 },
    Change {
        name: "a slider that is pulled",
        ink_alone: false,
        steps: 1,
        run: |s| {
            let Some([letter, value, x, y, ..]) = s.page.view().plot_knobs().first_chunk::<11>().copied() else { return Rect::EMPTY };
            let place = Some(vec2(x, y));
            let Some(lifted) = s.page.lift_plot(place, 8.0) else { return Rect::EMPTY };
            let (text, _) = s.page.plot_at(place, 8.0).expect("it is open");
            let line = |value: f32| format!("let {} {value}\n", letter as u8 as char);
            let next = if value == 0.5 { -1.2 } else { 0.5 };
            let (_, dirty) = s.page.replace_plot(&text.replace(&line(value), &line(next)), THEN + 85_000).expect("changed");
            assert_eq!(dirty.union(&lifted), dirty);
            dirty
        },
    },
    Change {
        name: "a stroke along an edge",
        ink_alone: true,
        steps: 1,
        run: |s| {
            let mut session = s.pen(&line_samples(vec2(30.0, 150.0), vec2(200.0, 158.0), 3.0));
            session.set_guide(Some(EdgeGuide { a: vec2(20.0, 150.0), b: vec2(190.0, 150.0), width: Some(2.0), start: None })).expect("guide");
            session.end().1
        },
    },
    Change {
        name: "a stroke that became a shape",
        ink_alone: true,
        steps: 2,
        run: |s| {
            let corners = [vec2(60.0, 250.0), vec2(160.0, 252.0), vec2(161.0, 310.0), vec2(59.0, 309.0), vec2(60.0, 251.0)];
            let mut session = s.pen(&along(&corners));
            assert_eq!(session.snap_shape(u32::MAX, hand(), 0), ShapeKind::Rectangle as i32);
            assert!(!session.morph(0.5).is_empty());
            session.end().1
        },
    },
];

// ---------------------------------------------------------------------------------------------
// One step, and what is announced
// ---------------------------------------------------------------------------------------------

/// The page after every one of the latest `steps`, oldest first.
fn stages(page: &Page, steps: usize) -> Vec<Vec<u8>> {
    let mut stages: Vec<Vec<u8>> = (0..steps).map(|_| (elements(page), page.undo()).0).collect();
    (0..steps).for_each(|_| assert!(page.redo().is_some()));
    stages.reverse();
    stages
}

/// The tile and whether anything is drawn on it.
fn tile(page: &Page, layer: Layer, viewport: &Viewport, flags: u32) -> Vec<u8> {
    let mut pixels = vec![0xABu8; viewport.byte_len()];
    render_tile(&page.view(), layer, viewport, flags, &mut pixels).expect("render");
    pixels
}

/// The kinds of tiles the app keeps, on two zoom levels.
fn tiles() -> Vec<(Layer, u32, Viewport)> {
    let viewports = [
        Viewport { origin: vec2(0.0, 0.0), scale: 1.0, width: 300, height: 500 },
        Viewport { origin: vec2(101.3, 40.7), scale: 2.3, width: 256, height: 256 },
        Viewport { origin: vec2(330.0, 550.0), scale: 1.5, width: 200, height: 200 },
    ];
    let kinds = [
        (Layer::Ink, 0),
        (Layer::Highlight, 0),
        (Layer::Ink, Paper::flags(0x0016_181C) | RENDER_SKIP_SELECTED),
        (Layer::Ink, RENDER_SKIP_LIFTED),
    ];
    viewports.iter().flat_map(|vp| kinds.map(|(layer, flags)| (layer, flags, *vp))).collect()
}

#[test]
fn every_change_is_as_many_steps_as_it_says_with_its_dirty_area() {
    for Change { name, ink_alone, steps, run } in &CHANGES {
        let sheet = Sheet::new(&SimDisk::default());
        let page = &sheet.page;
        let (before, had, old) = (elements(page), seen(page), page.view());
        let (revision, depth) = (page.revision(), page.undo_depth_for_tests());
        let shown: Vec<Vec<u8>> = tiles().iter().map(|(layer, flags, vp)| tile(page, *layer, vp, *flags)).collect();

        let dirty = run(&sheet);
        let (after, new) = (elements(page), page.view());
        assert!(before != after && !dirty.is_empty(), "{name}: nothing happened");
        assert_eq!((page.revision(), page.undo_depth_for_tests()), (revision + *steps as u64, depth + steps), "{name}: a revision for each step");
        assert_eq!(new.boxes == old.boxes, *ink_alone, "{name}: the boxes");
        if *ink_alone {
            let boxes = |view: &crate::page::PageView| view.elements.iter().filter_map(|e| e.as_box().cloned()).collect::<Vec<_>>();
            assert_eq!(boxes(&old), boxes(&new), "{name} touches a box");
        }

        for ((layer, flags, viewport), mut pixels) in tiles().into_iter().zip(shown) {
            let fresh = tile(page, layer, &viewport, flags);
            for (i, (a, b)) in pixels.chunks_exact(4).zip(fresh.chunks_exact(4)).enumerate() {
                let (x, y) = (i % viewport.width as usize, i / viewport.width as usize);
                let at = viewport.origin + vec2(x as f32 + 0.5, y as f32 + 0.5) * (1.0 / viewport.scale);
                assert!(a == b || dirty.contains(at), "{name}: {at:?} on {layer:?} looks different and is not in {dirty:?}");
            }
            update_tile(Some(&old), &new, layer, &viewport, flags, None, &mut pixels).expect("update");
            assert!(pixels == fresh, "{name}: the completed tile of {layer:?} is another one than the new tile");
        }

        (0..*steps).for_each(|_| assert!(page.undo().is_some()));
        assert!(seen(page) == had, "{name}: undone, the user has what he had");
        // The text of a box that went is no longer being typed.
        assert!(elements(page) == before || page.content_for_tests().drafts.is_empty(), "{name}: undone");
        (0..*steps).for_each(|_| assert!(page.redo().is_some()));
        assert!(elements(page) == after, "{name}: done again");
    }
}

#[test]
fn a_gesture_of_the_eraser_does_not_swallow_another_change() {
    for Change { name, steps, run, .. } in &CHANGES {
        let sheet = Sheet::new(&SimDisk::default());
        let page = &sheet.page;
        for y in [330.0, 340.0] {
            add(page, Brush::Ballpoint, THEN, line_samples(vec2(20.0, y), vec2(90.0, y), 2.0));
        }
        // What becomes of open text is another matter, see below.
        page.set_draft(sheet.text, None, 0.0);
        let mut states = vec![elements(page)];
        let mut eraser = EraseSession::new(page.clone(), EraseMode::Stroke, 2.0, kind::ALL).expect("session");
        assert!(!eraser.move_to(&[50.0, 330.0], 1).expect("erase").is_empty());
        states.push(elements(page));
        run(&sheet);
        states.extend(stages(page, *steps));
        assert!(!eraser.move_to(&[50.0, 340.0], 1).expect("erase").is_empty());
        for state in states.iter().rev() {
            assert!(page.undo().is_some());
            assert!(elements(page) == *state, "{name}");
        }
    }
}

// ---------------------------------------------------------------------------------------------
// The end of the process and power cuts at every step
// ---------------------------------------------------------------------------------------------

/// Everything a page ever was, and what was promised when.
struct Story {
    /// `(steps on the disk so far, the page)`, oldest first.
    states: Vec<(usize, Vec<u8>)>,
    /// `(steps, state, whether a power cut may come)`: from this step on the state survives.
    promised: Vec<(usize, usize, bool)>,
}

impl Story {
    /// The page as it is, already safe.
    fn new(disk: &SimDisk, page: &Page) -> Story {
        Story { states: vec![(disk.steps(), picture(page))], promised: vec![(disk.steps(), 0, true)] }
    }

    /// Something happened, and then the page is written in one of the ways the app does it.
    fn go_on(&mut self, disk: &SimDisk, page: &Page, way: usize) {
        self.states.push((disk.steps(), picture(page)));
        if way == 0 {
            // The process may end before anything is written.
            return;
        }
        page.log_changes(way == 2).expect("log");
        // A page on which only text is being typed has nothing to save: that is in the log.
        let written = way == 3 && page.save().expect("save");
        self.promised.push((disk.steps(), self.states.len() - 1, way == 2 || written));
    }

    /// Ends the process and the power at every step.
    fn check(&self, disk: &SimDisk, rng: &mut Rng, what: &str) {
        for steps in self.promised[0].0..=disk.steps() {
            for cut in [false, true, true, true] {
                let left = if cut { disk.after_power_cut(steps, rng) } else { disk.after_kill(steps) };
                let what = format!("{what}, {} at step {steps} of {}", if cut { "power cut" } else { "killed" }, disk.steps());
                let page = open(&left, "p");
                assert_eq!(page.health(), Health::Ok, "{what}");
                let found = picture(&page);
                let state = self.states.iter().rposition(|(at, state)| *at <= steps && *state == found);
                let state = state.unwrap_or_else(|| panic!("{what}: the page is something it never was"));
                let oldest = self.promised.iter().filter(|(at, _, safe)| *at <= steps && (*safe || !cut)).map(|(_, state, _)| *state).max();
                assert!(Some(state) >= oldest, "{what}: state {oldest:?} was promised, {state} found");
            }
        }
    }
}

#[test]
fn a_crash_leaves_the_page_before_or_after_a_change() {
    let mut rng = Rng(0x00DD_BA11);
    for Change { name, steps, run, .. } in &CHANGES {
        for way in 0..4 {
            for saved in [false, true] {
                let disk = SimDisk::default();
                let sheet = Sheet::new(&disk);
                sheet.page.log_changes(true).expect("log");
                if saved {
                    sheet.page.save().expect("save");
                }
                let mut story = Story::new(&disk, &sheet.page);
                run(&sheet);
                story.go_on(&disk, &sheet.page, way);
                // Undo and redo are changes like any other, and so is what follows them.
                for _ in 0..*steps {
                    sheet.page.undo().expect("undo");
                    story.go_on(&disk, &sheet.page, way);
                }
                for _ in 0..*steps {
                    sheet.page.redo().expect("redo");
                    story.go_on(&disk, &sheet.page, way);
                }
                add(&sheet.page, Brush::Ballpoint, THEN, line_samples(vec2(5.0, 5.0), vec2(60.0, 9.0), 4.0));
                story.go_on(&disk, &sheet.page, 2);
                story.check(&disk, &mut rng, &format!("{name}, way {way}, saved: {saved}"));
            }
        }
    }
}

/// All of them on one page in any order, among ordinary changes.
#[test]
fn any_order_of_changes_survives_a_crash() {
    let mut happened = [0usize; CHANGES.len()];
    for seed in 0..25u64 {
        let mut rng = Rng(0x5EED_0001 + seed * 7919);
        let disk = SimDisk::default();
        let sheet = Sheet::new(&disk);
        let page = &sheet.page;
        page.log_changes(true).expect("log");
        let mut story = Story::new(&disk, page);
        for turn in 0..30 {
            match index(&mut rng, 20) {
                0..=10 => {
                    let pick = index(&mut rng, CHANGES.len());
                    let revision = page.revision();
                    (CHANGES[pick].run)(&sheet);
                    happened[pick] += usize::from(page.revision() != revision);
                }
                11 | 12 => {
                    let at = vec2(rng.range(0.0, 200.0), rng.range(0.0, 300.0));
                    let plan = spread::plan(&page.view(), at.x, at.y);
                    let removed = plan.below.len() / 4;
                    page.spread(&plan.below[removed..], rng.range(-30.0, 60.0), &plan.below[..removed]).expect("spread");
                }
                13 | 14 => drop(page.undo()),
                15 => drop(page.redo()),
                16 => page.set_draft(sheet.text, Some(format!("{{\"text\":\"turn {turn}\"}}")), 25.0),
                17 => drop(page.set_box_payload(sheet.text, format!("{{\"text\":\"left at {turn}\"}}"))),
                18 => {
                    page.select_rect(Rect { l: 0.0, t: 0.0, r: rng.range(50.0, 250.0), b: rng.range(50.0, 300.0) }, kind::ALL);
                    page.selection_transform(&Affine::translation(7.0, 3.0)).expect("move");
                }
                _ => {
                    scratch(page, 40.0, 60.0, THEN + 100_000);
                }
            }
            story.go_on(&disk, page, index(&mut rng, 4));
        }
        story.check(&disk, &mut rng, &format!("seed {seed}"));
    }
    assert!(happened.iter().all(|count| *count >= 5), "every change happens: {happened:?}");
}

// ---------------------------------------------------------------------------------------------
// Boxes in which somebody is typing
// ---------------------------------------------------------------------------------------------

/// What the text boxes of the page say.
fn texts(page: &Page) -> Vec<String> {
    page.view().elements.iter().filter_map(|e| Some(e.as_box()?.payload.clone())).collect()
}

/// A page with a text box that says "old" and in which `typed` is being typed.
fn typing(disk: &SimDisk, typed: &str) -> (Arc<Page>, u64) {
    let page = open(disk, "p");
    let id = page.add_box(kind::TEXT, Affine::translation(10.0, 10.0), 80.0, 14.0, "old".into(), THEN).expect("box");
    page.save().expect("save");
    page.set_draft(id, Some(typed.into()), 31.0);
    page.log_changes(true).expect("log");
    (page, id)
}

/// Saves the pages, lets go of them and says what is there when they are opened again.
fn texts_after_reopening(disk: &SimDisk, pages: &[(&str, &Page)]) -> Vec<String> {
    for (_, page) in pages {
        page.save().expect("save");
        page.close_log();
    }
    pages.iter().flat_map(|(name, _)| texts(&open(disk, name))).collect()
}

#[test]
fn open_text_goes_along_when_its_box_moves_to_another_page() {
    // An emptied box is not gone before it is left: it moves with what it had.
    for (typed, there) in [("old and an hour of typing", "old and an hour of typing"), ("", "old")] {
        let disk = SimDisk::default();
        let ((from, id), to) = (typing(&disk, typed), open(&disk, "other"));
        [&from, &to].iter().for_each(|page| page.move_begin());
        let (copies, _) = to.copy_elements(&from, &[id], &Affine::IDENTITY).expect("copy");
        assert_eq!(copies.len(), 1);
        assert_eq!(texts(&from), ["old"], "copying alone leaves the box as it is, and the text open");
        from.spread(&[], 0.0, &[id]).expect("spread");
        [&from, &to].iter().for_each(|page| page.move_end());
        for page in [&to, &from] {
            page.move_done();
            page.log_changes(true).expect("log");
        }
        assert_eq!(texts_after_reopening(&disk, &[("p", &from), ("other", &to)]), [there]);
        // Back again: the page that gets the box back gets the text with it.
        assert!([&from, &to].iter().all(|page| page.undo().is_some()));
        assert_eq!((texts(&from), texts(&to)), (vec![there.to_string()], vec![]));
        assert_eq!(texts_after_reopening(&disk, &[("p", &from), ("other", &to)]), [there]);
    }
}

#[test]
fn open_text_is_cut_and_pasted_with_its_box() {
    let disk = SimDisk::default();
    let ((from, id), to) = (typing(&disk, "typed"), open(&disk, "other"));
    from.select_ids(&[id]);
    let clipboard = from.selection_copy();
    assert_eq!(texts(&from), ["old"]);
    from.selection_delete();
    to.paste(&clipboard, vec2(50.0, 50.0), THEN + 1).expect("paste");
    assert_eq!(texts_after_reopening(&disk, &[("p", &from), ("other", &to)]), ["typed"]);
}

#[test]
fn a_box_that_went_while_it_was_open_comes_back_for_good() {
    type Remove = fn(&Page, u64) -> Rect;
    let ways: [(&str, Remove, bool); 3] = [
        ("remove_element", |page, id| page.remove_element(id), false),
        ("spread", |page, id| page.spread(&[], 0.0, &[id]).expect("spread").expect("something goes"), true),
        ("selection_delete", |page, id| page.select_ids(&[id]).1.union(&page.selection_delete()), true),
    ];
    for (name, remove, keeps_text) in ways {
        for typed in ["", "typed"] {
            let disk = SimDisk::default();
            let (page, id) = typing(&disk, typed);
            let depth = page.undo_depth_for_tests();
            assert!(!remove(&page, id).is_empty());
            assert_eq!(page.undo_depth_for_tests(), depth + 1, "{name}: one step");
            page.log_changes(true).expect("log");
            assert!(texts(&open(&disk.after_kill(disk.steps()), "p")).is_empty(), "{name}: gone");
            page.undo().expect("undo");
            let shown = texts(&page);
            assert_eq!(shown, [if keeps_text && !typed.is_empty() { "typed" } else { "old" }], "{name}, {typed:?}: shown again");
            page.log_changes(true).expect("log");
            assert_eq!(texts(&open(&disk.after_kill(disk.steps()), "p")), shown, "{name}, {typed:?}: after a crash");
            assert_eq!(texts_after_reopening(&disk, &[("p", &page)]), shown, "{name}, {typed:?}: after opening the page again");
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Two pages
// ---------------------------------------------------------------------------------------------

/// Ink and boxes are cut from one page and put on the other one, the gap is closed, and that can
/// be undone and done again, while every page may be logged and saved at any time. Everything has
/// a time of its own. Whenever it ends, and by whatever, each of them is on one of the pages.
/// Undo and redo are moves as well: the page that gets the content back is written first.
#[test]
fn what_is_cut_from_one_page_and_put_on_another_is_never_on_none() {
    const NAMES: [&str; 2] = ["p", "other"];
    let times = |page: &Page| -> Vec<i64> { page.view().elements.iter().map(|e| e.created_ms()).collect() };
    let (mut ends, mut doubled, mut back_and_forth) = (0, 0, [0, 0]);
    for seed in 0..80u64 {
        let mut rng = Rng(77 + seed);
        let disk = SimDisk::default();
        let pages = NAMES.map(|name| open(&disk, name));
        let mut clock = THEN;
        let mut write = |page: &Page, rng: &mut Rng| {
            clock += 1;
            let at = vec2(rng.range(20.0, 200.0), rng.range(20.0, 400.0));
            if rng.unit() < 0.25 {
                page.add_box(kind::TEXT, Affine::translation(at.x, at.y), 60.0, 20.0, format!("{{\"text\":\"{clock}\"}}"), clock).expect("box");
            } else {
                add(page, Brush::Ballpoint, clock, line_samples(at, at + vec2(15.0, 3.0), 3.0));
            }
        };
        for page in &pages {
            (0..8).for_each(|_| write(page, &mut rng));
            page.save().expect("save");
        }
        // Pages in the order in which they are to be written, and what is safe since when.
        let mut order: Vec<Arc<Page>> = Vec::new();
        let mut safe = vec![(disk.steps(), [times(&pages[0]), times(&pages[1])].concat())];
        let mut last_move = None;
        for _ in 0..50 {
            let k = index(&mut rng, 2);
            match index(&mut rng, 14) {
                0..=2 => {
                    let (from, to) = (&pages[k], &pages[1 - k]);
                    let view = from.view();
                    let going: Vec<u64> = view.elements.iter().map(|e| e.id()).filter(|_| rng.unit() < 0.3).collect();
                    let staying: Vec<u64> = view.elements.iter().map(|e| e.id()).filter(|id| !going.contains(id)).collect();
                    if going.is_empty() {
                        continue;
                    }
                    pages.iter().for_each(|page| page.move_begin());
                    let (copies, _) = to.copy_elements(from, &going, &Affine::translation(0.0, 5.0)).expect("copy");
                    assert_eq!(copies.len(), going.len());
                    assert!(from.spread(&staying, -2.0, &going).expect("spread").is_some());
                    pages.iter().for_each(|page| page.move_end());
                    order.extend([to.clone(), from.clone()]);
                    last_move = Some((k, false));
                }
                3 | 12 | 13 => {
                    let Some((from, undone)) = last_move else { continue };
                    let gives = if undone { from } else { 1 - from };
                    pages.iter().for_each(|page| page.move_begin());
                    assert!(pages.iter().all(|page| if undone { page.redo() } else { page.undo() }.is_some()));
                    pages.iter().for_each(|page| page.move_end());
                    order.extend([pages[1 - gives].clone(), pages[gives].clone()]);
                    last_move = Some((from, !undone));
                    back_and_forth[usize::from(undone)] += 1;
                }
                4..=6 if !order.is_empty() => {
                    let next = order.remove(0);
                    next.move_done();
                    next.log_changes(true).expect("log");
                }
                7 => {
                    pages[k].log_changes(false).expect("log");
                }
                8 => {
                    pages[k].log_changes(true).expect("log");
                }
                9 => {
                    pages[k].save().expect("save");
                }
                _ => {
                    write(&pages[k], &mut rng);
                    last_move = None;
                }
            }
            if order.is_empty() {
                for page in &pages {
                    page.log_changes(true).expect("log");
                }
                safe.push((disk.steps(), [times(&pages[0]), times(&pages[1])].concat()));
            }
        }
        for steps in safe[0].0..=disk.steps() {
            let (_, expected) = safe.iter().rfind(|(at, _)| *at <= steps).expect("the beginning");
            for cut in [false, true, true] {
                let left = if cut { disk.after_power_cut(steps, &mut rng) } else { disk.after_kill(steps) };
                let found = NAMES.map(|name| times(&open(&left, name))).concat();
                let once: BTreeSet<i64> = found.iter().copied().collect();
                let missing: Vec<&i64> = expected.iter().filter(|time| !once.contains(time)).collect();
                assert!(missing.is_empty(), "seed {seed}, step {steps}, power cut {cut}: {missing:?} are gone");
                doubled += usize::from(once.len() < found.len());
                ends += 1;
            }
        }
        // And in the end everything is there, once.
        order.iter().for_each(|page| page.move_done());
        for page in &pages {
            page.save().expect("save");
        }
        let left = disk.after_kill(disk.steps());
        let mut found = NAMES.map(|name| times(&open(&left, name))).concat();
        found.sort_unstable();
        assert_eq!(found, (THEN + 1..=clock).collect::<Vec<i64>>(), "seed {seed}");
    }
    println!("{ends} ends, {doubled} with something on both pages, {back_and_forth:?} moves undone and done again");
    assert!(back_and_forth.iter().all(|count| *count > 100), "{back_and_forth:?}");
    assert!(doubled > 0, "no end was between the two pages");
}
