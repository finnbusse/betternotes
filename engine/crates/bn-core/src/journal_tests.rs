//! Tests of the page log (`journal.rs`), see `docs/DATA-SAFETY.md`: what a killed process and a
//! power cut leave, at every single step on a simulated disk and with a real process that is
//! killed; which log belongs to which page file; and that a log never harms a page.

use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::Instant;

use crate::erase::{EraseMode, EraseSession};
use crate::geom::{vec2, Affine};
use crate::journal::{log_path, settle_drafts};
use crate::model::{kind, Brush, Element, ElementList, Stroke};
use crate::page::{lock, Page};
use crate::sim_disk::SimDisk;
use crate::storage::{self, encode, Health};
use crate::testutil::{handwriting, line_samples, stroke_data, temp_dir, Rng};

// ---------------------------------------------------------------------------------------------
// Power cuts and killed processes at every step
// ---------------------------------------------------------------------------------------------

const PAGE: &str = "/docs/d/pages/p.bnp";

fn index(rng: &mut Rng, n: usize) -> usize {
    ((rng.unit() * n as f32) as usize).min(n - 1)
}

/// What the page would look like when it is opened again now.
fn picture(page: &Page) -> Vec<u8> {
    let content = settle_drafts(page.content_for_tests());
    encode(&content.elements, content.next_id)
}

/// Everything the page ever was, and what was promised when.
#[derive(Default)]
struct Promises {
    /// `(steps on the disk so far, the page)`, oldest first.
    states: Vec<(usize, Vec<u8>)>,
    /// `(steps, state)`: from this step on the state, or a later one, survives a power cut.
    cut: Vec<(usize, usize)>,
    /// The same for the end of the process.
    kill: Vec<(usize, usize)>,
}

impl Promises {
    fn note(&mut self, disk: &SimDisk, page: &Page) {
        let now = picture(page);
        if self.states.last().is_none_or(|(_, last)| *last != now) {
            self.states.push((disk.steps(), now));
        }
    }

    fn latest(&self) -> usize {
        self.states.len() - 1
    }

    /// The page as it was found (`found`) has to be a state that existed and is not older than
    /// what was promised after `steps` steps.
    fn check(&self, promised: &[(usize, usize)], steps: usize, found: &[u8], what: &str) {
        let oldest = promised.iter().filter(|(at, _)| *at <= steps).map(|(_, state)| *state).max().unwrap_or(0);
        let known = self.states.iter().enumerate().filter(|(_, (at, _))| *at <= steps);
        let matches: Vec<usize> = known.filter(|(_, (_, state))| state == found).map(|(i, _)| i).collect();
        assert!(!matches.is_empty(), "{what}: the page is something it never was");
        assert!(matches.iter().any(|i| *i >= oldest), "{what}: state {oldest} was promised, {matches:?} found");
    }
}

/// Does something to the page like a user would.
fn act(page: &Arc<Page>, rng: &mut Rng) {
    let (x, y) = (rng.range(0.0, 100.0), rng.range(0.0, 100.0));
    match index(rng, 20) {
        0..=8 => {
            let to = vec2(x + rng.range(2.0, 30.0), y + rng.range(-9.0, 9.0));
            page.add_stroke(|id| Stroke::new(stroke_data(id, Brush::Fountain, 1.4, line_samples(vec2(x, y), to, 4.0))));
        }
        9 | 10 => {
            let mode = if rng.unit() < 0.5 { EraseMode::Pixel } else { EraseMode::Stroke };
            let mut session = EraseSession::new(page.clone(), mode, 4.0, kind::ALL).expect("session");
            session.move_to(&[x, 0.0, x, 60.0], 2).expect("erase");
            session.move_to(&[x, 110.0], 1).expect("erase");
        }
        11 | 12 => drop(page.undo()),
        13 => drop(page.redo()),
        14 => {
            page.add_box(kind::TEXT, Affine::translation(x, y), 60.0, 20.0, format!("{{\"text\":\"{x}\"}}"), 5).expect("box");
        }
        15 => {
            // Typing; the text is on the page some time later.
            let boxes: Vec<u64> = page.view().elements.iter().filter(|e| e.kind_bit() == kind::TEXT).map(|e| e.id()).collect();
            if !boxes.is_empty() {
                let id = boxes[index(rng, boxes.len())];
                match index(rng, 5) {
                    0 => drop(page.set_box_payload(id, format!("{{\"text\":\"final {x}\"}}"))),
                    1 => page.set_draft(id, None, 0.0),
                    2 => page.set_draft(id, Some(String::new()), 0.0),
                    _ => page.set_draft(id, Some(format!("{{\"text\":\"typing {x}\"}}")), y),
                }
            }
        }
        16..=18 => {
            page.select_rect(crate::geom::Rect { l: 0.0, t: 0.0, r: x, b: y }, kind::ALL);
            match index(rng, 5) {
                0 => drop(page.selection_transform(&Affine::translation(3.0, -2.0)).expect("move")),
                1 => drop(page.selection_set_color(0xFF00_0000 | (x as u32))),
                2 => drop(page.selection_delete()),
                3 => drop(page.selection_duplicate(5.0, 5.0).expect("duplicate")),
                _ => drop(page.selection_reorder(rng.unit() < 0.5)),
            }
        }
        _ => {
            let ids: Vec<u64> = page.view().elements.iter().map(|e| e.id()).collect();
            if !ids.is_empty() {
                page.remove_element(ids[index(rng, ids.len())]);
            }
        }
    }
}

fn open(disk: &SimDisk) -> Arc<Page> {
    Page::open_on(disk.shared(), Path::new(PAGE)).expect("a page always opens")
}

/// Uses a page for `turns` turns: writes, erases, logs, saves, closes. While the file is being
/// saved, another stroke is finished now and then and logged.
fn use_page(disk: &SimDisk, rng: &mut Rng, turns: usize) -> Promises {
    let mut page = open(disk);
    let promises = Arc::new(Mutex::new(Promises::default()));
    let note = |page: &Page| lock(&promises).note(disk, page);
    let promise = |state: usize, cut: bool| {
        let mut promises = lock(&promises);
        promises.kill.push((disk.steps(), state));
        if cut {
            promises.cut.push((disk.steps(), state));
        }
    };
    // What opening does to the disk (deleting a log that is not needed any more) changes nothing.
    *lock(&promises) = Promises { states: vec![(0, picture(&page))], cut: vec![(0, 0)], kill: vec![(0, 0)] };
    for _ in 0..turns {
        act(&page, rng);
        note(&page);
        let state = lock(&promises).latest();
        match index(rng, 10) {
            0..=4 => {
                page.log_changes(true).expect("log");
                promise(state, true);
            }
            5 | 6 => {
                page.log_changes(false).expect("log");
                promise(state, false);
            }
            7 | 8 => {
                // What is typed is only in the log.
                page.log_changes(false).expect("log");
                promise(state, false);
                if rng.unit() < 0.5 {
                    let (seed, page, disk, promises) = (rng.unit(), page.clone(), disk.clone(), promises.clone());
                    disk.clone().interrupt_with(Some(Box::new(move |path| {
                        if path.to_string_lossy().contains(".log") {
                            return;
                        }
                        act(&page, &mut Rng(1 + (seed * 1e6) as u64));
                        let mut promises = lock(&promises);
                        promises.note(&disk, &page);
                        let state = promises.latest();
                        page.log_changes(true).expect("log");
                        promises.kill.push((disk.steps(), state));
                        promises.cut.push((disk.steps(), state));
                    })));
                }
                let written = page.save().expect("save");
                disk.interrupt_with(None);
                if written {
                    promise(state, true);
                }
            }
            _ => {
                // Another page is shown: this one is saved, closed and opened again later.
                page.save().expect("save");
                page.close_log();
                drop(page);
                page = open(disk);
                note(&page);
            }
        }
    }
    drop(page);
    Arc::try_unwrap(promises).ok().expect("the interrupt is gone").into_inner().expect("not poisoned")
}

#[test]
fn whatever_was_confirmed_survives_a_power_cut_or_the_end_of_the_process_at_every_step() {
    let started = Instant::now();
    let (mut looked_at, mut recovered) = (0, 0);
    for seed in 1..=60u64 {
        let mut rng = Rng(seed.wrapping_mul(0x9E37_79B9_7F4A_7C15));
        let mut disk = SimDisk::default();
        // The page goes through three crashes, each somewhere in the middle of using it.
        for life in 0..3 {
            let promises = use_page(&disk, &mut rng, 25);
            let steps = disk.steps();
            for step in 0..=steps {
                for cut in [true, true, false] {
                    let left = if cut { disk.after_power_cut(step, &mut rng) } else { disk.after_kill(step) };
                    let what = format!("seed {seed}, life {life}, step {step} of {steps}, {}", if cut { "power cut" } else { "killed" });
                    let page = open(&left);
                    assert_eq!(page.health(), Health::Ok, "{what}");
                    promises.check(if cut { &promises.cut } else { &promises.kill }, step, &picture(&page), &what);
                    assert_eq!(page.is_dirty(), page.recovery().recovered, "{what}");
                    assert!(!page.recovery().kept, "{what}: nothing was left over that could not be placed: {:?}", left.names());
                    looked_at += 1;
                    recovered += usize::from(page.recovery().recovered);
                }
            }
            // The process ends, the next one opens the page, and then the power fails.
            for _ in 0..40 {
                let step = index(&mut rng, steps + 1);
                let next = disk.after_kill(step);
                let page = open(&next);
                if rng.unit() < 0.5 && page.is_dirty() {
                    page.save().expect("save");
                }
                drop(page);
                for later in 0..=next.steps() {
                    let left = next.after_power_cut(later, &mut rng);
                    let what = format!("seed {seed}, life {life}, killed at step {step} of {steps}, power cut at {later}");
                    promises.check(&promises.cut, step, &picture(&open(&left)), &what);
                }
            }
            disk = disk.after_power_cut(index(&mut rng, steps + 1), &mut rng);
        }
    }
    println!("{looked_at} crashes, {recovered} with a log that was needed, {:?}", started.elapsed());
    assert!(recovered * 4 > looked_at, "the log hardly ever mattered: {recovered} of {looked_at}");
}

/// Lines of page text move from page to page while every page may be logged and saved at any time.
/// Whenever it ends, and by whatever, each word is on one of the pages.
#[test]
fn what_moves_between_pages_is_on_one_of_them_at_every_step() {
    const WORDS: u32 = 30;
    let path = |k: usize| PathBuf::from(format!("/docs/d/pages/{k}.bnp"));
    let open_all = |disk: &SimDisk| -> Vec<Arc<Page>> { (0..3).map(|k| Page::open_on(disk.shared(), &path(k)).expect("open")).collect() };
    let words = |page: &Page| -> Vec<u32> {
        payload(page, 1).map(|text| text.split(' ').filter_map(|word| word.parse().ok()).collect()).unwrap_or_default()
    };
    let put = |page: &Page, words: &[u32]| {
        let text: Vec<String> = words.iter().map(u32::to_string).collect();
        page.set_box_payload(1, text.join(" "));
    };
    let mut ends = 0;
    for seed in 0..150 {
        let mut rng = Rng(900 + seed);
        let disk = SimDisk::default();
        let pages = open_all(&disk);
        for (k, page) in pages.iter().enumerate() {
            text(page, "");
            put(page, &(k as u32 * 10..k as u32 * 10 + 10).collect::<Vec<u32>>());
            page.save().expect("save");
        }
        let start = disk.steps();
        // The pages in the order they are to be written, move after move.
        let mut order: Vec<Arc<Page>> = Vec::new();
        for _ in 0..70 {
            let page = &pages[index(&mut rng, 3)];
            match index(&mut rng, 10) {
                0..=2 => {
                    let k = index(&mut rng, 2);
                    let (front, back) = (&pages[k], &pages[k + 1]);
                    pages.iter().for_each(|page| page.move_begin());
                    let (mut a, mut b) = (words(front), words(back));
                    let pushed = rng.unit() < 0.5;
                    if pushed {
                        let kept = a.len() - (1 + index(&mut rng, 4)).min(a.len());
                        b.splice(0..0, a.split_off(kept));
                    } else {
                        let taken = (1 + index(&mut rng, 4)).min(b.len());
                        a.extend(b.drain(..taken));
                    }
                    // Whichever changes first in memory.
                    put(back, &b);
                    put(front, &a);
                    pages.iter().for_each(|page| page.move_end());
                    let mut turn = vec![0, 1, 2];
                    if pushed {
                        turn.reverse();
                    }
                    order.extend(turn.into_iter().map(|k| pages[k].clone()));
                }
                3..=5 if !order.is_empty() => {
                    let next = order.remove(0);
                    next.move_done();
                    next.log_changes(true).expect("log");
                }
                6 => page.log_changes(false).expect("log"),
                7 => page.log_changes(true).expect("log"),
                8 => {
                    page.save().expect("save");
                }
                _ => drop(page.add_stroke(|id| Stroke::new(stroke_data(id, Brush::Fountain, 1.4, line_samples(vec2(1.0, 1.0), vec2(9.0, 9.0), 4.0))))),
            }
        }
        let all: Vec<u32> = (0..WORDS).collect();
        for steps in start..=disk.steps() {
            for (left, what) in [(disk.after_power_cut(steps, &mut rng), "power cut"), (disk.after_kill(steps), "killed")] {
                let found: std::collections::BTreeSet<u32> = open_all(&left).iter().flat_map(|page| words(page)).collect();
                let missing: Vec<&u32> = all.iter().filter(|word| !found.contains(word)).collect();
                assert!(missing.is_empty(), "seed {seed}, {what} at step {steps}: {missing:?} are gone");
                ends += 1;
            }
        }
        // And in the end everything is there, once.
        for page in order {
            page.move_done();
        }
        for page in &pages {
            page.save().expect("save");
        }
        let left = open_all(&disk.after_kill(disk.steps()));
        assert_eq!(left.iter().flat_map(|page| words(page)).collect::<Vec<u32>>(), all, "seed {seed}");
        assert!(pages.iter().zip(&left).all(|(page, left)| !page.is_dirty() && ids(page) == ids(left)), "seed {seed}");
    }
    println!("{ends} ends");
}

// ---------------------------------------------------------------------------------------------
// One guarantee at a time, on the real disk
// ---------------------------------------------------------------------------------------------

fn page_path(name: &str) -> PathBuf {
    temp_dir(name).join("pages").join("p.bnp")
}

fn add(page: &Page, y: f32) -> u64 {
    page.add_stroke(|id| Stroke::new(stroke_data(id, Brush::Fountain, 1.4, line_samples(vec2(10.0, y), vec2(60.0, y + 3.0), 4.0)))).0
}

fn text(page: &Page, payload: &str) -> u64 {
    page.add_box(kind::TEXT, Affine::translation(5.0, 5.0), 80.0, 20.0, payload.to_owned(), 5).expect("box")
}

fn payload(page: &Page, id: u64) -> Option<String> {
    page.view().elements.iter().find(|e| e.id() == id).and_then(|e| e.as_box()).map(|b| b.payload.clone())
}

fn ids(page: &Page) -> Vec<u64> {
    page.view().elements.iter().map(|e| e.id()).collect()
}

fn names(path: &Path) -> Vec<String> {
    let dir = path.parent().expect("dir");
    let mut names: Vec<String> =
        std::fs::read_dir(dir).expect("dir").flatten().map(|e| e.file_name().to_string_lossy().into_owned()).collect();
    names.sort();
    names
}

fn kept_logs(path: &Path) -> Vec<String> {
    names(path).into_iter().filter(|n| n.starts_with("p.bnp.log.damaged-")).collect()
}

/// The page is gone without being saved or closed, as when the process is killed.
fn killed(page: Arc<Page>) {
    drop(page);
}

#[test]
fn finished_work_is_there_after_the_process_ended_without_a_save() {
    let path = page_path("log-basic");
    let page = Page::open(&path).expect("open");
    let (a, b, c) = (add(&page, 10.0), add(&page, 20.0), add(&page, 30.0));
    page.log_changes(true).expect("log");
    page.remove_element(b);
    page.select_rect(crate::geom::Rect { l: 0.0, t: 0.0, r: 100.0, b: 15.0 }, kind::ALL);
    page.selection_transform(&Affine::translation(0.0, 100.0)).expect("move");
    page.selection_set_color(0xFF11_2233);
    page.log_changes(true).expect("log");
    let before = picture(&page);
    killed(page);
    assert_eq!(names(&path), ["p.bnp.log"], "the page file is only written after a pause");

    let page = Page::open(&path).expect("open again");
    assert_eq!((page.health(), ids(&page)), (Health::Ok, vec![a, c]));
    assert_eq!(picture(&page), before);
    assert!(page.recovery().recovered && !page.recovery().kept);
    assert!(page.is_dirty(), "the next save writes it into the page file");
    assert_eq!(add(&page, 40.0), 4, "ids go on");
    assert!(page.save().expect("save"));
    page.close_log();
    assert_eq!(names(&path), ["p.bnp"], "nothing is left over once the page file has everything");
}

#[test]
fn text_being_typed_comes_back_but_is_neither_saved_nor_an_undo_step() {
    let path = page_path("log-draft");
    let page = Page::open(&path).expect("open");
    let old = text(&page, "old");
    let gone = text(&page, "new box");
    page.save().expect("save");
    let undo = page.undo_depth_for_tests();
    page.set_draft(old, Some("typed".into()), 44.0);
    page.set_draft(gone, Some(String::new()), 0.0);
    page.set_draft(999, Some("no such box".into()), 0.0);
    page.log_changes(true).expect("log");
    assert_eq!((page.is_dirty(), page.undo_depth_for_tests()), (false, undo));
    assert_eq!(payload(&page, old).as_deref(), Some("old"), "the page itself does not change while typing");
    // A save for another reason keeps the text in the log.
    add(&page, 50.0);
    page.save().expect("save");
    assert_eq!(storage::load(&path).expect("file").elements.len(), 3);
    page.close_log();
    killed(page);

    let page = Page::open(&path).expect("open again");
    assert_eq!(payload(&page, old).as_deref(), Some("typed"));
    let height = page.view().elements.iter().find_map(|e| e.as_box().filter(|b| b.id == old).map(|b| b.h));
    assert_eq!((height, payload(&page, gone)), (Some(44.0), None));
    assert!(page.is_dirty());

    // The final text ends it.
    page.set_draft(old, Some("half".into()), 0.0);
    page.log_changes(true).expect("log");
    assert!(page.set_box_payload(old, "whole".into()));
    page.log_changes(true).expect("log");
    killed(page);
    let page = Page::open(&path).expect("open again");
    assert_eq!(payload(&page, old).as_deref(), Some("whole"));

    // So does leaving the text as it was.
    page.set_draft(old, Some("cancelled".into()), 0.0);
    page.log_changes(true).expect("log");
    page.set_draft(old, None, 0.0);
    page.log_changes(true).expect("log");
    page.save().expect("save");
    page.close_log();
    killed(page);
    let page = Page::open(&path).expect("open again");
    assert_eq!((payload(&page, old).as_deref(), page.is_dirty()), (Some("whole"), false));
}

/// A page file with one stroke and a log with `count` more, one record each. Returns the ids on
/// the page after each record.
fn page_with_log(path: &Path, count: usize) -> Vec<Vec<u64>> {
    let page = Page::open(path).expect("open");
    add(&page, 5.0);
    page.save().expect("save");
    let mut states = vec![ids(&page)];
    for i in 0..count {
        add(&page, 10.0 + i as f32);
        page.log_changes(true).expect("log");
        states.push(ids(&page));
    }
    killed(page);
    states
}

#[test]
fn damage_to_a_log_never_harms_the_page_and_never_deletes_anything() {
    let source = page_path("log-damage-source");
    let states = page_with_log(&source, 6);
    let file = std::fs::read(&source).expect("file");
    let log = std::fs::read(log_path(&source)).expect("log");
    let open_with = |bytes: &[u8]| {
        let disk = SimDisk::default();
        disk.put(Path::new(PAGE), &file);
        disk.put(&log_path(Path::new(PAGE)), bytes);
        let page = open(&disk);
        assert_eq!(page.health(), Health::Ok);
        let at = states.iter().position(|state| *state == ids(&page)).expect("the page is one of its earlier states");
        (at, disk, page)
    };
    // Cut off anywhere: everything written completely before that place.
    let mut reached = 0;
    for len in 0..=log.len() {
        let (at, disk, page) = open_with(&log[..len]);
        assert!(at >= reached, "cut off at {len}");
        reached = at;
        let cut = [&log[..len], &vec![0; log.len() - len][..]].concat();
        // (A record that ends with a zero is complete one byte earlier.)
        assert!((at..=at + 1).contains(&open_with(&cut).0), "zero from {len}");
        // The start of a log is put in place as a whole: without it something is wrong, and what
        // is left is kept. Any later end is what a power cut leaves.
        assert!(!page.recovery().kept || at == 0, "cut off at {len}: {:?}", disk.names());
    }
    assert_eq!(reached, states.len() - 1);
    // Any single bit wrong: what is behind it cannot be used, but it is kept.
    for i in 0..log.len() {
        let mut flipped = log.clone();
        flipped[i] ^= 1 << (i % 8);
        let (at, disk, page) = open_with(&flipped);
        if at < states.len() - 2 {
            assert!(page.recovery().kept, "flip at {i}, state {at}");
            assert!(disk.names().iter().any(|n| n.contains(".log.damaged-")), "flip at {i}: {:?}", disk.names());
        }
        page.save().expect("save");
        page.close_log();
        assert!(!disk.names().iter().any(|n| n.ends_with(".log")), "flip at {i}: {:?}", disk.names());
        assert_eq!(ids(&open(&disk)), states[at]);
    }
}

#[test]
fn a_record_that_is_missing_in_the_middle_ends_the_log() {
    let source = page_path("log-gap");
    let states = page_with_log(&source, 4);
    let log = std::fs::read(log_path(&source)).expect("log");
    let starts: Vec<usize> = (0..log.len()).filter(|i| log[*i..].starts_with(&[0xB5, b'r', b'e', b'c'])).collect();
    // Two marks, then one record for each stroke but the first.
    assert_eq!(starts.len(), 5);
    let gap = [&log[..starts[3]], &log[starts[4]..]].concat();
    std::fs::write(log_path(&source), gap).expect("write");
    let page = Page::open(&source).expect("open");
    assert_eq!((ids(&page), page.recovery().kept), (states[2].clone(), true));
}

#[test]
fn a_record_that_did_not_fit_leaves_nothing_behind() {
    let disk = SimDisk::default();
    let page = open(&disk);
    add(&page, 1.0);
    page.log_changes(true).expect("log");
    let log = log_path(Path::new(PAGE));
    let before = disk.shared().read(&log).expect("log");
    disk.fail_after(Some(0));
    add(&page, 2.0);
    assert!(page.log_changes(true).is_err());
    assert!(page.save().is_err());
    assert_eq!(disk.shared().read(&log).expect("log"), before);
    assert_eq!((page.is_dirty(), ids(&page).len()), (true, 2), "the page has it, and tries again");
    disk.fail_after(None);
    page.log_changes(true).expect("log");
    assert_eq!(ids(&open(&disk.after_kill(disk.steps()))).len(), 2);
}

#[test]
fn garbage_with_a_valid_checksum_is_no_danger() {
    let mut rng = Rng(77);
    let source = page_path("log-garbage");
    page_with_log(&source, 1);
    let file = std::fs::read(&source).expect("file");
    let log = std::fs::read(log_path(&source)).expect("log");
    for _ in 0..3000 {
        let mut bytes = log.clone();
        crate::journal::push_garbage_for_tests(&mut bytes, &mut rng);
        let disk = SimDisk::default();
        disk.put(Path::new(PAGE), &file);
        disk.put(&log_path(Path::new(PAGE)), &bytes);
        let page = open(&disk);
        assert!(ids(&page).starts_with(&[1]) || page.recovery().recovered);
    }
}

#[test]
fn a_log_is_never_applied_to_a_page_file_it_does_not_name() {
    // Version 1.0 or 1.1 opens the page after a crash: it does not know the log, writes on and saves.
    let path = page_path("log-foreign");
    page_with_log(&path, 3);
    let log = std::fs::read(log_path(&path)).expect("log");
    let mut old_app = storage::load(&path).expect("file");
    let theirs = Stroke::new(stroke_data(2, Brush::Fountain, 3.0, line_samples(vec2(0.0, 90.0), vec2(9.0, 90.0), 4.0)));
    old_app.elements.push_back(Arc::new(Element::Stroke(theirs)));
    let written = encode(&old_app.elements, 3);
    storage::save(&path, &written, true).expect("save");

    let page = Page::open(&path).expect("open");
    assert_eq!(ids(&page), [1, 2], "the page is what the old version made of it");
    assert_eq!(std::fs::read(&path).expect("file"), written);
    assert!(!page.is_dirty() && page.recovery().kept);
    let kept = kept_logs(&path);
    assert_eq!(kept.len(), 1, "three strokes are only in the log: it is kept");
    assert_eq!(std::fs::read(path.with_file_name(&kept[0])).expect("kept"), log);

    // From here on the page is safe again.
    add(&page, 70.0);
    page.log_changes(true).expect("log");
    killed(page);
    let page = Page::open(&path).expect("open");
    assert_eq!((ids(&page), page.recovery().kept), (vec![1, 2, 3], false));
    assert_eq!(kept_logs(&path), kept);
}

#[test]
fn a_log_that_only_repeats_the_page_is_deleted() {
    let path = page_path("log-superfluous");
    page_with_log(&path, 3);
    let recovered = Page::open(&path).expect("open");
    // The same page written by somebody who did not tell the log.
    let elements = recovered.view().elements.clone();
    killed(recovered);
    storage::save(&path, &encode(&elements, 99), true).expect("save");
    let page = Page::open(&path).expect("open");
    assert_eq!((ids(&page).len(), page.is_dirty(), page.recovery().kept), (4, false, false));
    assert_eq!(names(&path), ["p.bnp", "p.bnp.prev"]);
}

#[test]
fn a_log_of_a_newer_version_is_kept() {
    let path = page_path("log-newer");
    page_with_log(&path, 2);
    let mut log = std::fs::read(log_path(&path)).expect("log");
    log[4] = 2;
    let crc = crc32fast::hash(&log[..16]);
    log[16..20].copy_from_slice(&crc.to_le_bytes());
    std::fs::write(log_path(&path), &log).expect("write");
    let page = Page::open(&path).expect("open");
    assert_eq!((ids(&page), page.recovery().kept, kept_logs(&path).len()), (vec![1], true, 1));
}

#[test]
fn a_damaged_page_file_loses_nothing_while_the_log_is_there() {
    let path = page_path("log-previous");
    let page = Page::open(&path).expect("open");
    for i in 0..5 {
        add(&page, 10.0 * i as f32);
        page.log_changes(true).expect("log");
        page.save().expect("save");
    }
    add(&page, 70.0);
    page.log_changes(true).expect("log");
    let before = picture(&page);
    killed(page);
    let mut bytes = std::fs::read(&path).expect("file");
    let middle = bytes.len() / 2;
    bytes[middle] ^= 0x40;
    std::fs::write(&path, &bytes).expect("damage");

    let page = Page::open(&path).expect("open");
    assert_eq!((page.health(), picture(&page)), (Health::Restored, before.clone()), "previous generation and log");
    page.save().expect("save");
    page.close_log();
    let names = names(&path);
    assert!(names.iter().any(|n| n.starts_with("p.bnp.damaged-")), "{names:?}");
    let page = Page::open(&path).expect("open");
    assert_eq!((page.health(), picture(&page)), (Health::Ok, before));
}

/// A page that was saved only once has no previous generation, but its log still goes back to the
/// empty page. At every step in which both are there the page file is damaged once.
#[test]
fn a_page_saved_only_once_comes_back_from_its_log_when_its_file_is_damaged() {
    let disk = SimDisk::default();
    let page = open(&disk);
    let mut promised = vec![(0, picture(&page))];
    let mut log = |page: &Page| {
        page.log_changes(true).expect("log");
        promised.push((disk.steps(), picture(page)));
    };
    for i in 0..3 {
        add(&page, 10.0 * i as f32);
        log(&page);
    }
    page.save().expect("save");
    for i in 3..6 {
        add(&page, 10.0 * i as f32);
        log(&page);
    }
    drop(page);
    let (main, mut damaged) = (Path::new(PAGE), 0);
    for step in 0..=disk.steps() {
        let left = disk.after_kill(step);
        let names = left.names();
        if !names.iter().any(|n| n.ends_with("p.bnp")) {
            continue;
        }
        assert!(!names.iter().any(|n| n.ends_with(".prev")), "{names:?}");
        let mut bytes = left.shared().read(main).expect("file");
        let middle = bytes.len() / 2;
        bytes[middle] ^= 0x10;
        left.put(main, &bytes);
        let page = open(&left);
        // What was written but not confirmed yet may be there already.
        let latest = promised.iter().rposition(|(at, _)| *at <= step).expect("promised");
        let found = picture(&page);
        assert_eq!(page.health(), Health::Restored, "step {step}: {names:?}");
        assert!(promised[latest..].iter().take(2).any(|(_, state)| *state == found), "step {step}");
        assert!(page.save().expect("save"));
        page.close_log();
        let names = left.names();
        assert!(names.iter().any(|n| n.contains("p.bnp.damaged-")), "the unreadable file is kept: {names:?}");
        let again = open(&left);
        assert_eq!((again.health(), &picture(&again)), (Health::Ok, &found), "step {step}");
        damaged += 1;
    }
    assert!(damaged >= 4, "{damaged}");
}

/// The same when there is a previous generation that cannot be read either; it is kept as well.
#[test]
fn a_page_with_two_unreadable_files_comes_back_from_a_log_that_has_all_of_it() {
    let path = page_path("log-whole");
    let page = Page::open(&path).expect("open");
    add(&page, 5.0);
    page.log_changes(true).expect("log");
    page.save().expect("save");
    add(&page, 15.0);
    page.save().expect("save");
    add(&page, 25.0);
    page.log_changes(true).expect("log");
    let before = picture(&page);
    killed(page);
    std::fs::write(&path, b"garbage").expect("damage");
    std::fs::write(storage::previous_path(&path), b"more garbage").expect("damage");
    let page = Page::open(&path).expect("open");
    assert_eq!((page.health(), picture(&page)), (Health::Restored, before.clone()));
    for i in 0..3 {
        page.save().expect("save");
        add(&page, 40.0 + i as f32);
    }
    let names = names(&path);
    assert!(names.iter().any(|n| n.starts_with("p.bnp.damaged-")) && names.iter().any(|n| n.starts_with("p.bnp.prev.damaged-")), "{names:?}");
}

/// A log that only says what was added to a page file is of no use without that file.
#[test]
fn a_page_nobody_can_read_leaves_its_log_alone() {
    let path = page_path("log-unreadable");
    let page = Page::open(&path).expect("open");
    add(&page, 5.0);
    page.save().expect("save");
    killed(page);
    let page = Page::open(&path).expect("open");
    add(&page, 15.0);
    page.log_changes(true).expect("log");
    killed(page);
    std::fs::write(&path, b"garbage").expect("damage");
    let log = std::fs::read(log_path(&path)).expect("log");
    let page = Page::open(&path).expect("open");
    assert_eq!(page.health(), Health::Damaged);
    page.log_changes(true).expect("nothing to do");
    page.set_draft(1, Some("x".into()), 0.0);
    page.close_log();
    assert_eq!(std::fs::read(log_path(&path)).expect("log"), log);
    page.reset_damaged().expect("start again");
    assert_eq!(kept_logs(&path).len(), 1, "starting again keeps the log with the damaged files");
    add(&page, 5.0);
    page.log_changes(true).expect("log");
    killed(page);
    assert_eq!(ids(&Page::open(&path).expect("open")), [1]);
}

#[test]
fn something_else_in_the_place_of_the_log_changes_nothing() {
    let path = page_path("log-directory");
    std::fs::create_dir_all(log_path(&path).join("x")).expect("dir");
    let page = Page::open(&path).expect("open");
    add(&page, 5.0);
    page.log_changes(true).expect("it is moved out of the way");
    assert!(page.save().expect("save"));
    page.close_log();
    assert_eq!(ids(&Page::open(&path).expect("open")), [1]);
    assert_eq!(kept_logs(&path).len(), 1);
}

#[test]
fn a_full_disk_never_costs_anything_that_was_safe() {
    let mut rng = Rng(4711);
    for room in 0..40 {
        let disk = SimDisk::default();
        let page = open(&disk);
        let mut promises = Promises::default();
        promises.note(&disk, &page);
        promises.cut.push((0, 0));
        disk.fail_after(Some(room));
        let mut failed = false;
        for i in 0..14 {
            act(&page, &mut rng);
            add(&page, i as f32);
            promises.note(&disk, &page);
            let safe = if i % 3 == 2 { page.save().is_ok() && !page.is_dirty() } else { page.log_changes(true).is_ok() };
            failed |= !safe;
            if safe {
                promises.cut.push((disk.steps(), promises.latest()));
            }
        }
        assert!(failed, "room {room}: the disk was never full");
        // There is room again: the next save has everything.
        disk.fail_after(None);
        page.save().expect("save");
        let end = disk.steps();
        promises.cut.push((end, promises.latest()));
        page.log_changes(true).expect("log");
        for step in 0..=disk.steps() {
            for _ in 0..3 {
                let left = disk.after_power_cut(step, &mut rng);
                promises.check(&promises.cut, step, &picture(&open(&left)), &format!("room {room}, step {step}"));
            }
        }
        // Deleting always works, and nothing piles up.
        page.save().expect("save");
        page.close_log();
        assert!(disk.names().iter().all(|n| !n.contains(".tmp-")), "{:?}", disk.names());
    }
}

#[test]
fn a_log_stays_small_and_goes_with_the_page() {
    let path = page_path("log-size");
    let page = Page::open(&path).expect("open");
    let elements = written_page(1500);
    let mut largest = 0;
    for (i, element) in elements.iter().enumerate() {
        let data = element.as_stroke().expect("stroke").data().clone();
        page.add_stroke(|id| Stroke::new(crate::model::StrokeData { id, ..data }));
        page.log_changes(false).expect("log");
        largest = largest.max(std::fs::metadata(log_path(&path)).expect("log").len());
        if i % 30 == 29 {
            page.save().expect("save");
        }
    }
    println!("largest log {largest} bytes, page file {} bytes", std::fs::metadata(&path).expect("file").len());
    assert!(largest <= crate::journal::LOG_LIMIT, "{largest}");
    page.save().expect("save");
    page.close_log();
    assert_eq!(names(&path), ["p.bnp", "p.bnp.prev"]);
}

#[test]
fn writing_logging_and_saving_at_the_same_time_loses_nothing() {
    let path = page_path("log-threads");
    let page = Page::open(&path).expect("open");
    std::thread::scope(|scope| {
        for t in 0..3 {
            let page = page.clone();
            scope.spawn(move || {
                for i in 0..60 {
                    add(&page, (t * 60 + i) as f32);
                    page.log_changes(i % 7 == 0).expect("log");
                }
            });
        }
        scope.spawn(|| (0..40).for_each(|_| assert!(page.save().is_ok())));
    });
    let before = picture(&page);
    killed(page);
    let page = Page::open(&path).expect("open");
    assert_eq!(ids(&page).len(), 180);
    assert_eq!(picture(&page), before);
}

// ---------------------------------------------------------------------------------------------
// A real process that is really killed
// ---------------------------------------------------------------------------------------------

const VICTIM: &str = "BN_TEST_PAGE_OF_A_PROCESS_THAT_IS_KILLED";

/// Not a test of its own: run by the test below in a process of its own, until it is killed.
/// Writes strokes and says on standard output what is safe.
#[test]
fn a_process_that_writes_until_it_is_killed() {
    use std::io::Write;
    let Some(path) = std::env::var_os(VICTIM) else { return };
    let page = Page::open(Path::new(&path)).expect("open");
    let say = |what: String| {
        let mut out = std::io::stdout().lock();
        out.write_all(format!("\n{what}\n").as_bytes()).expect("say");
        out.flush().expect("say");
    };
    let saver = page.clone();
    std::thread::spawn(move || loop {
        saver.save().expect("save");
        std::thread::sleep(std::time::Duration::from_micros(700));
    });
    for i in 0u32.. {
        let id = add(&page, (i % 200) as f32);
        // Written before it is logged: the page may have it from here on.
        say(format!("made {id}"));
        page.log_changes(i % 5 == 0).expect("log");
        say(format!("safe {id}"));
        if i % 4 == 3 {
            page.remove_element(id);
            page.log_changes(false).expect("log");
            say(format!("gone {id}"));
        }
    }
}

#[test]
fn a_killed_process_leaves_every_finished_stroke() {
    use std::io::Read;
    use std::process::{Command, Stdio};
    let path = page_path("log-kill");
    let exe = std::env::current_exe().expect("this program");
    let mut rng = Rng(2025);
    let (mut kills, mut recovered, mut strokes) = (0, 0, 0);
    // The page goes on through all of them.
    let mut expected: Vec<u64> = Vec::new();
    while kills < 300 {
        let mut child = Command::new(&exe)
            .args(["journal_tests::a_process_that_writes_until_it_is_killed", "--exact", "--nocapture", "--test-threads=1"])
            .env(VICTIM, &path)
            .stdout(Stdio::piped())
            .stderr(Stdio::null())
            .spawn()
            .expect("start");
        std::thread::sleep(std::time::Duration::from_micros(rng.range(2_000.0, 45_000.0) as u64));
        child.kill().expect("SIGKILL");
        let mut said = String::new();
        child.stdout.take().expect("output").read_to_string(&mut said).expect("output");
        child.wait().expect("wait");
        kills += 1;

        // The last line may be cut off.
        let whole = said.rsplit_once('\n').map_or("", |(whole, _)| whole);
        let (mut made, mut last) = (0, String::new());
        for (what, id) in whole.lines().filter_map(|line| line.split_once(' ')) {
            let Ok(id) = id.parse::<u64>() else { continue };
            match what {
                "made" => made = id,
                "safe" => expected.push(id),
                "gone" => expected.retain(|other| *other != id),
                _ => continue,
            }
            last = what.to_owned();
        }
        let page = Page::open(&path).expect("open");
        assert_eq!(page.health(), Health::Ok, "kill {kills}");
        assert!(!page.recovery().kept, "kill {kills}");
        recovered += usize::from(page.recovery().recovered);
        let found = ids(&page);
        // Nothing is known about the one step that was going on.
        let sure = |list: &[u64]| -> Vec<u64> {
            let open = expected.last().copied().filter(|_| last == "safe").unwrap_or(0);
            list.iter().copied().filter(|id| *id <= made.max(1) && *id != open && !(last == "made" && *id == made)).collect()
        };
        assert_eq!(sure(&found), sure(&expected), "kill {kills}, made {made}, last said {last:?}");
        assert!(found.iter().all(|id| *id <= made + 1 || made == 0), "kill {kills}");
        strokes += made as usize;
        expected = found;
        // Half of the time the next process has to find the log itself.
        if rng.unit() < 0.5 {
            page.save().expect("save");
            page.close_log();
        }
    }
    println!("{kills} kills, {recovered} with a log that was needed, last page {} strokes, {strokes}", expected.len());
    assert!(recovered > 50, "the log hardly ever mattered: {recovered}");
}

// ---------------------------------------------------------------------------------------------
// Measurements
// ---------------------------------------------------------------------------------------------

/// `count` strokes of handwriting in lines of 20.
fn written_page(count: usize) -> ElementList {
    let mut rng = Rng(7);
    let mut list = ElementList::new();
    let mut line = 0;
    while list.len() < count {
        for samples in handwriting(vec2(40.0, 40.0 + 20.0 * line as f32), 9.0, 20, &mut rng) {
            list.push_back(Arc::new(Element::Stroke(Stroke::new(stroke_data(list.len() as u64 + 1, Brush::Fountain, 1.4, samples)))));
        }
        line += 1;
    }
    list
}

/// `cargo test -p bn-core --lib costs -- --ignored --nocapture`
#[test]
#[ignore = "a measurement, not a test"]
fn what_saving_costs() {
    for count in [20usize, 300, 5000] {
        let elements = written_page(count);
        let samples: usize = elements.iter().filter_map(|e| e.as_stroke()).map(|s| s.samples.len()).sum();
        let path = temp_dir("cost").join("p.bnp");
        let t = Instant::now();
        let bytes = storage::encode(&elements, count as u64 + 1);
        let encode = t.elapsed();
        storage::save(&path, &bytes, true).expect("save");
        let mut times: Vec<_> = (0..15)
            .map(|_| {
                let t = Instant::now();
                storage::save(&path, &bytes, false).expect("save");
                t.elapsed()
            })
            .collect();
        times.sort();
        let page = Page::open(&path).expect("open");
        let log = |sync: bool| {
            let mut times: Vec<_> = (0..60)
                .map(|i| {
                    let data = elements[i % elements.len()].as_stroke().expect("stroke").data().clone();
                    page.add_stroke(|id| Stroke::new(crate::model::StrokeData { id, ..data }));
                    let t = Instant::now();
                    page.log_changes(sync).expect("log");
                    t.elapsed()
                })
                .collect();
            times.sort();
            (times[30], times[59])
        };
        let (synced, unsynced) = (log(true), log(false));
        println!("  log of one stroke: synced {synced:?}, not synced {unsynced:?} (median, worst); 120 strokes are {} bytes", std::fs::metadata(log_path(&path)).expect("log").len());
        println!("{count} strokes ({} samples each): file {} bytes, encode {encode:?}, save median {:?} worst {:?}", samples / count, bytes.len(), times[7], times[14]);
    }
}
