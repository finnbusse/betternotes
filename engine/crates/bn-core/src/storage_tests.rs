//! Data-safety tests of the page files: damage of every kind is detected, the previous
//! generation takes over, damaged files are kept, unreadable pages are read-only and files of
//! released versions stay readable. `docs/DATA-SAFETY.md` refers to these tests by name.

use std::fs;
use std::path::{Path, PathBuf};
use std::sync::Arc;

use crate::disk::{disk_counters, Disk, RealDisk};
use crate::engine::Engine;
use crate::error::EngineError;
use crate::geom::{vec2, Affine, Rect};
use crate::model::{kind, BoxElement, Brush, Element, ElementList, ShapeKind, ShapeMeta, Stroke, StrokeData, STROKE_CUT_END, STROKE_CUT_START, STROKE_EXACT_COLOR};
use crate::page::Page;
use crate::storage::{self, check_file, decode, encode, previous_path, FileCheck, Health, DAMAGED_SUFFIX, FORMAT_VERSION, TEMP_SUFFIX};
use crate::testutil::{temp_dir, wavy_stroke};

/// A page written by version 1.0 of the app (five strokes, one text box).
const PAGE_1_0: &[u8] = include_bytes!("../testdata/page-1.0.bnp");
/// A page written by the engine of version 1.1 of the app (git commit 65be446): fountain pen,
/// ballpoint and highlighter strokes, three pencil strokes (one of them a line shape) and a text
/// box. Whole libraries of both versions are in `app/src/test/resources/golden`.
const PAGE_1_1: &[u8] = include_bytes!("../testdata/page-1.1.bnp");

fn strokes(count: u64) -> ElementList {
    (0..count).map(|i| Arc::new(Element::Stroke(Stroke::new(wavy_stroke(i + 1, Brush::Fountain, 20.0, 30.0 + 12.0 * i as f32, 1.4))))).collect()
}

/// The bytes of a page file with `count` strokes.
fn file(count: u64) -> Vec<u8> {
    encode(&strokes(count), count + 1)
}

fn page_path(name: &str) -> PathBuf {
    temp_dir(name).join("pages").join("p.bnp")
}

fn write(path: &Path, bytes: &[u8]) {
    fs::create_dir_all(path.parent().expect("parent")).expect("mkdir");
    fs::write(path, bytes).expect("write");
}

fn add(page: &Page, y: f32) -> u64 {
    page.add_stroke(|id| Stroke::new(wavy_stroke(id, Brush::Ballpoint, 10.0, y, 1.0))).0
}

/// Files next to `path` whose name contains `marker`, sorted.
fn siblings(path: &Path, marker: &str) -> Vec<PathBuf> {
    let mut found: Vec<PathBuf> = fs::read_dir(path.parent().expect("parent"))
        .expect("read dir")
        .flatten()
        .map(|e| e.path())
        .filter(|p| p.file_name().and_then(|n| n.to_str()).is_some_and(|n| n.contains(marker)))
        .collect();
    found.sort();
    found
}

/// Every way a file gets damaged in practice: cut off at many lengths (including zero), single
/// flipped bits everywhere, overwritten ranges, foreign content.
fn damaged_variants(good: &[u8]) -> Vec<(String, Vec<u8>)> {
    let mut variants = vec![("zero length".to_owned(), Vec::new())];
    for len in [1, 3, 4, 8, 19, 20, 21, good.len() / 4, good.len() / 2, good.len() - 5, good.len() - 1] {
        variants.push((format!("truncated to {len}"), good[..len].to_vec()));
    }
    for at in (0..good.len()).step_by((good.len() / 61).max(1)) {
        let mut flipped = good.to_vec();
        flipped[at] ^= 1 << (at % 8);
        // A flip in the version field makes the file look like one of a newer engine; that case
        // has its own test.
        if !(4..6).contains(&at) {
            variants.push((format!("bit flip at {at}"), flipped));
        }
    }
    let mut zeroed = good.to_vec();
    zeroed[good.len() / 3..good.len() / 3 + 64].fill(0);
    variants.push(("64 zero bytes".to_owned(), zeroed));
    let mut longer = good.to_vec();
    longer.extend_from_slice(b"appended");
    variants.push(("trailing bytes".to_owned(), longer));
    variants.push(("all zero".to_owned(), vec![0; good.len()]));
    variants.push(("garbage".to_owned(), (0..good.len()).map(|i| (i * 131 + 7) as u8).collect()));
    variants.push(("text".to_owned(), b"this is not a page file, it only has its name".to_vec()));
    variants
}

// ---------------------------------------------------------------------------------------------
// Detection
// ---------------------------------------------------------------------------------------------

#[test]
fn every_single_bit_flip_and_every_truncation_is_detected() {
    let good = file(3);
    assert!(decode(&good).is_ok());
    for at in 0..good.len() {
        for bit in 0..8 {
            let mut flipped = good.clone();
            flipped[at] ^= 1 << bit;
            assert!(decode(&flipped).is_err(), "flip of bit {bit} in byte {at} must be detected");
            assert!(storage::verify(&flipped).is_err(), "the envelope check alone must detect bit {bit} in byte {at}");
        }
    }
    for len in 0..good.len() {
        assert!(storage::verify(&good[..len]).is_err(), "truncation at {len} must be detected");
    }
    for (what, bytes) in damaged_variants(&file(40)) {
        assert!(decode(&bytes).is_err(), "{what} must be detected");
    }
}

#[test]
fn a_damaged_length_field_cannot_cause_a_huge_allocation() {
    // The uncompressed length is the one header field no checksum covers. A flipped high bit
    // claims hundreds of megabytes; that is rejected before anything is allocated.
    let mut bytes = file(3);
    bytes[8..12].copy_from_slice(&0x2000_0000u32.to_le_bytes());
    assert!(matches!(decode(&bytes), Err(EngineError::Corrupt(message)) if message == "implausible size"));
    // Real pages are far below the bound, also when they compress extremely well.
    let mut repetitive = ElementList::new();
    for i in 0..3000u64 {
        repetitive.push_back(Arc::new(Element::Stroke(Stroke::new(wavy_stroke(i + 1, Brush::Felt, 20.0, 30.0, 2.0)))));
    }
    assert_eq!(decode(&encode(&repetitive, 3001)).expect("decodes").elements.len(), 3000);
}

#[test]
fn format_versions_are_told_apart() {
    assert_eq!(FORMAT_VERSION, 1, "raising the format version locks out every released app version: see docs/DATA-SAFETY.md");
    let good = file(3);
    let with_version = |version: u16| {
        let mut bytes = good.clone();
        bytes[4..6].copy_from_slice(&version.to_le_bytes());
        bytes
    };
    assert!(matches!(decode(&with_version(0)), Err(EngineError::Corrupt(_))), "version 0 never existed");
    for version in [2u16, 3, 255, 256, u16::MAX] {
        assert!(matches!(decode(&with_version(version)), Err(EngineError::UnsupportedVersion(v)) if v == version));
        let path = page_path("storage-newer");
        write(&path, &with_version(version));
        assert_eq!((check_file(&path, true), check_file(&path, false)), (FileCheck::Newer, FileCheck::Newer));
    }
}

#[test]
fn check_file_classifies_without_building_a_page() {
    let path = page_path("storage-check");
    assert_eq!((check_file(&path, true), check_file(&path, false)), (FileCheck::Missing, FileCheck::Missing));
    let good = file(40);
    write(&path, &good);
    assert_eq!((check_file(&path, true), check_file(&path, false)), (FileCheck::Valid, FileCheck::Valid));
    for (what, bytes) in damaged_variants(&good) {
        write(&path, &bytes);
        assert_eq!(check_file(&path, true), FileCheck::Damaged, "{what}");
        // The quick check reads only the header: it finds everything that changes the size or
        // the header, and leaves flips inside the body to the full check.
        let quick = check_file(&path, false);
        let checked_header = |b: &[u8]| [b[..8].to_vec(), b[12..16].to_vec()];
        let size_or_header_changed = bytes.len() != good.len() || checked_header(&bytes) != checked_header(&good);
        assert_eq!(quick == FileCheck::Damaged, size_or_header_changed, "{what}: quick check says {quick:?}");
    }
    // A directory in place of the file cannot be read.
    fs::remove_file(&path).expect("remove");
    fs::create_dir(&path).expect("mkdir");
    assert_eq!(check_file(&path, true), FileCheck::Unreadable);
}

// ---------------------------------------------------------------------------------------------
// Generations
// ---------------------------------------------------------------------------------------------

/// The last line of defence: whatever goes wrong in the engine, one broken number must not make
/// the rest of the page unreadable.
#[test]
fn a_number_that_is_none_does_not_make_the_page_unreadable() {
    for broken in [f32::NAN, f32::INFINITY, f32::NEG_INFINITY] {
        let mut elements = strokes(3);
        let shape = ShapeMeta { kind: ShapeKind::Line, points: vec![vec2(broken, 1.0), vec2(2.0, broken)] };
        elements.push_back(Arc::new(Element::Stroke(Stroke::new(StrokeData { shape: Some(shape), ..wavy_stroke(4, Brush::Shape, 5.0, 5.0, 1.0) }))));
        let matrix = Affine { a: broken, ty: broken, ..Affine::IDENTITY };
        elements.push_back(Arc::new(Element::Box(BoxElement {
            id: 5,
            kind: kind::IMAGE,
            matrix,
            w: broken,
            h: 1.0,
            created_ms: 1,
            payload: "{}".into(),
        })));
        let page = decode(&encode(&elements, 6)).expect("readable");
        assert_eq!(page.elements.len(), 5);
        let intact = |list: &ElementList| encode(&list.iter().take(3).cloned().collect(), 0);
        assert_eq!(intact(&page.elements), intact(&elements), "the others are as they were");
    }
}

#[test]
fn every_save_keeps_the_file_it_replaces() {
    let path = page_path("storage-generations");
    let page = Page::open(&path).expect("open");
    assert_eq!(page.health(), Health::Ok);
    add(&page, 10.0);
    assert!(page.save().expect("first save"));
    let first = fs::read(&path).expect("page file");
    assert!(!previous_path(&path).exists(), "the first save has nothing to keep");

    add(&page, 30.0);
    assert!(page.save().expect("second save"));
    let second = fs::read(&path).expect("page file");
    assert_eq!(fs::read(previous_path(&path)).expect("previous generation"), first);

    add(&page, 50.0);
    assert!(page.save().expect("third save"));
    assert_eq!(fs::read(previous_path(&path)).expect("previous generation"), second);
    assert_eq!(decode(&fs::read(&path).expect("page file")).expect("decodes").elements.len(), 3);
    assert!(!page.save().expect("clean"), "a clean page writes nothing and keeps both generations as they are");
    assert_eq!(fs::read(previous_path(&path)).expect("previous generation"), second);
    assert_eq!(fs::read_dir(path.parent().expect("parent")).expect("dir").count(), 2, "page file and previous generation, nothing else");
}

#[test]
fn the_replaced_file_becomes_the_previous_generation_without_being_written_again() {
    use std::os::unix::fs::MetadataExt;
    let path = page_path("storage-exchange");
    let file_at = |path: &Path| fs::metadata(path).expect("file").ino();
    let page = Page::open(&path).expect("open");
    add(&page, 10.0);
    page.save().expect("first save");
    for turn in 0..3 {
        let (replaced, bytes) = (file_at(&path), fs::read(&path).expect("page file"));
        add(&page, 30.0 + turn as f32);
        page.save().expect("save");
        assert_eq!(file_at(&previous_path(&path)), replaced, "the same file under its new name");
        assert_eq!(fs::read(previous_path(&path)).expect("previous generation"), bytes);
        assert_ne!(file_at(&path), replaced);
    }
    assert!(siblings(&path, TEMP_SUFFIX).is_empty());
}

/// Other tests write at the same time, so only the least that this one did can be told.
#[test]
fn what_a_page_costs_the_storage_is_counted() {
    let before = disk_counters();
    let path = page_path("storage-counted");
    let page = Page::open(&path).expect("open");
    add(&page, 10.0);
    page.log_changes(true).expect("log");
    page.save().expect("first save");
    add(&page, 30.0);
    page.save().expect("second save");
    let now = disk_counters();
    let written = fs::metadata(&path).expect("page file").len() + fs::metadata(previous_path(&path)).expect("previous generation").len();
    assert!(now[0] - before[0] > written, "both page files and their log");
    // Each page file and each of its names, and the stroke in the log.
    assert!(now[1] - before[1] >= 5, "forced writes");
    assert!(now[2] - before[2] >= 2, "new names");
}

#[test]
fn two_files_change_places_or_nothing_happens() {
    let disk = RealDisk;
    let path = page_path("storage-exchange-alone");
    let other = path.with_file_name("other");
    write(&path, b"one");
    assert!(disk.exchange(&path, &other).is_err(), "there is no other file");
    assert_eq!(fs::read(&path).expect("read"), b"one");
    write(&other, b"two");
    disk.exchange(&path, &other).expect("exchange");
    assert_eq!((fs::read(&path).expect("read"), fs::read(&other).expect("read")), (b"two".to_vec(), b"one".to_vec()));
}

#[test]
fn a_damaged_page_file_is_set_aside_and_the_previous_generation_takes_over() {
    let older = file(4);
    let newer = file(5);
    for (what, damaged) in damaged_variants(&newer) {
        let path = page_path("storage-fallback");
        write(&path, &damaged);
        write(&previous_path(&path), &older);

        let page = Page::open(&path).unwrap_or_else(|e| panic!("{what}: opening must not fail: {e}"));
        assert_eq!(page.health(), Health::Restored, "{what}");
        assert!(!page.is_read_only());
        assert_eq!(page.element_count(kind::ALL), 4, "{what}: the previous generation is shown");

        // The damaged file is kept, byte for byte, under a name that says so.
        let aside = siblings(&path, DAMAGED_SUFFIX);
        assert_eq!(aside.len(), 1, "{what}");
        assert_eq!(fs::read(&aside[0]).expect("damaged file"), damaged, "{what}");
        // The page file is whole again and the previous generation is still there.
        assert_eq!(fs::read(&path).expect("page file"), older, "{what}");
        assert_eq!(fs::read(previous_path(&path)).expect("previous generation"), older, "{what}");

        // Writing goes on normally, and reopening is healthy.
        add(&page, 300.0);
        assert!(page.save().expect("save"));
        drop(page);
        let reopened = Page::open(&path).expect("reopen");
        assert_eq!((reopened.health(), reopened.element_count(kind::ALL)), (Health::Ok, 5), "{what}");
        assert_eq!(siblings(&path, DAMAGED_SUFFIX).len(), 1, "{what}: still kept");
    }
}

#[test]
fn a_missing_page_file_is_restored_from_the_previous_generation() {
    let path = page_path("storage-missing");
    write(&previous_path(&path), &file(4));
    let page = Page::open(&path).expect("open");
    assert_eq!((page.health(), page.element_count(kind::ALL)), (Health::Restored, 4));
    assert_eq!(fs::read(&path).expect("page file"), file(4));
    assert!(siblings(&path, DAMAGED_SUFFIX).is_empty(), "nothing was damaged");
}

#[test]
fn an_unreadable_page_opens_read_only_and_nothing_on_disk_changes() {
    let good = file(5);
    for (what, damaged) in damaged_variants(&good) {
        // Without a previous generation, and with one that is damaged as well.
        for previous in [None, Some(&good[..good.len() / 2])] {
            let path = page_path("storage-damaged");
            write(&path, &damaged);
            if let Some(bytes) = previous {
                write(&previous_path(&path), bytes);
            }
            let before = snapshot(&path);

            let engine = Engine::new();
            let handle = engine.page_open(path.to_str().expect("utf-8")).unwrap_or_else(|e| panic!("{what}: {e}"));
            let page = engine.page(handle).expect("page");
            assert_eq!(page.health(), Health::Damaged, "{what}");
            assert!(page.is_read_only());
            assert_eq!(page.element_count(kind::ALL), 0);

            // Nothing can be drawn, added, pasted or undone into existence ...
            assert!(matches!(engine.stroke_begin(handle, 0, 0xFF00_0000, 2.0, 1.0, 0, 0), Err(EngineError::ReadOnly)), "{what}");
            assert!(matches!(engine.erase_begin(handle, 0, 5.0, kind::ALL), Err(EngineError::ReadOnly)), "{what}");
            assert_eq!(add(&page, 10.0), 0);
            assert_eq!(page.add_box(kind::TEXT, Affine::IDENTITY, 10.0, 10.0, "{}".to_owned(), 0).expect("ignored"), 0);
            assert_eq!(page.select_all(kind::ALL).0, 0);
            assert!(page.selection_delete().is_empty() && page.undo().is_none() && page.redo().is_none());
            // ... so the page is never dirty and a save never writes.
            assert!(!page.is_dirty() && page.revision() == 0);
            assert!(!page.save().expect("save is a no-op"));
            assert_eq!(snapshot(&path), before, "{what}: opening and saving must not touch the files");

            // Opening it again changes nothing either.
            engine.page_close(handle).expect("close");
            let again = Page::open(&path).expect("reopen");
            assert_eq!(again.health(), Health::Damaged);
            assert_eq!(snapshot(&path), before, "{what}");
        }
    }
}

/// Names and contents of all files next to `path`.
fn snapshot(path: &Path) -> Vec<(String, Vec<u8>)> {
    let mut files: Vec<(String, Vec<u8>)> = fs::read_dir(path.parent().expect("parent"))
        .expect("read dir")
        .flatten()
        .map(|e| (e.file_name().to_string_lossy().into_owned(), fs::read(e.path()).expect("read")))
        .collect();
    files.sort();
    files
}

#[test]
fn a_missing_page_file_with_an_unreadable_previous_generation_is_not_an_empty_page() {
    let path = page_path("storage-missing-damaged");
    write(&previous_path(&path), b"half a file");
    let page = Page::open(&path).expect("open");
    assert_eq!(page.health(), Health::Damaged, "what is left of the page must not be written over");
    assert_eq!(snapshot(&path).len(), 1);
}

#[test]
fn giving_up_on_a_damaged_page_keeps_its_files() {
    let good = file(5);
    let path = page_path("storage-reset");
    write(&path, &good[..good.len() - 9]);
    write(&previous_path(&path), b"also broken");
    let page = Page::open(&path).expect("open");
    assert_eq!(page.health(), Health::Damaged);

    assert!(page.reset_damaged().expect("reset"));
    assert_eq!(page.health(), Health::Ok);
    assert!(!page.is_read_only() && !path.exists() && !previous_path(&path).exists());
    let aside = siblings(&path, DAMAGED_SUFFIX);
    assert_eq!(aside.len(), 2, "page file and previous generation are both kept: {aside:?}");
    assert!(aside.iter().any(|p| fs::read(p).expect("read") == good[..good.len() - 9]));
    assert!(aside.iter().any(|p| fs::read(p).expect("read") == b"also broken"));

    // The page is an ordinary empty page now.
    assert_ne!(add(&page, 10.0), 0);
    assert!(page.save().expect("save"));
    assert_eq!(Page::open(&path).expect("reopen").element_count(kind::ALL), 1);
    assert!(!page.reset_damaged().expect("healthy pages are not reset"));
    assert_eq!(siblings(&path, DAMAGED_SUFFIX).len(), 2);
}

#[test]
fn an_earlier_state_is_taken_over_as_one_step_that_can_be_undone() {
    let path = page_path("storage-take-over");
    let earlier = path.with_file_name("earlier.bnp");
    write(&path, &file(3));
    write(&earlier, PAGE_1_0);
    let page = Page::open(&path).expect("open");
    let own: Vec<u64> = page.view().elements.iter().map(|e| e.id()).collect();
    page.select_all(kind::ALL);

    let dirty = page.take_over(&earlier).expect("take over");
    let state = storage::load(&earlier).expect("load");
    assert_eq!(page.element_count(kind::ALL), state.elements.len());
    assert!(page.view().selection.is_empty(), "nothing selected that is not there any more");
    for element in storage::load(&path).expect("load").elements.iter().chain(state.elements.iter()) {
        let b = element.bounds();
        assert!(dirty.l <= b.l && dirty.t <= b.t && dirty.r >= b.r && dirty.b >= b.b, "both states are redrawn");
    }
    assert_eq!(fs::read(&earlier).expect("read"), PAGE_1_0, "the earlier state is only read");
    let fresh = add(&page, 300.0);
    assert!(!own.contains(&fresh) && state.elements.iter().all(|e| e.id() != fresh), "ids stay unique");
    assert!(page.save().expect("save"));
    assert_eq!(storage::load(&previous_path(&path)).expect("prev").elements.len(), 3, "the present state is the previous generation");

    page.undo().expect("the new stroke");
    page.undo().expect("the earlier state");
    assert_eq!(page.view().elements.iter().map(|e| e.id()).collect::<Vec<_>>(), own);
}

#[test]
fn a_page_that_took_a_state_over_has_the_same_content() {
    let path = page_path("storage-same-content");
    let earlier = path.with_file_name("earlier.bnp");
    write(&path, &file(40));
    write(&earlier, &file(3));
    assert!(!storage::same_content(&path, &earlier));
    let page = Page::open(&path).expect("open");
    page.take_over(&earlier).expect("take over");
    assert!(page.save().expect("save"));
    assert_ne!(fs::read(&path).expect("read"), fs::read(&earlier).expect("read"), "the next id stays the higher one");
    assert!(storage::same_content(&path, &earlier));
    write(&earlier, b"nothing");
    assert!(!storage::same_content(&path, &earlier) && !storage::same_content(&earlier, &earlier), "what cannot be read is like nothing");
}

#[test]
fn an_earlier_state_that_cannot_be_read_changes_nothing() {
    let good = file(6);
    let path = page_path("storage-take-over-damaged");
    let earlier = path.with_file_name("earlier.bnp");
    write(&path, &file(2));
    let page = Page::open(&path).expect("open");
    assert!(page.take_over(&earlier).is_err(), "missing is not empty");
    for (what, bytes) in damaged_variants(&good) {
        write(&earlier, &bytes);
        assert!(page.take_over(&earlier).is_err(), "{what}");
    }
    assert_eq!(page.element_count(kind::ALL), 2);
    assert!(!page.is_dirty() && !page.can_undo());

    // A page that cannot be read itself stays as it is.
    let broken = page_path("storage-take-over-broken");
    write(&broken, b"nothing");
    write(&earlier, &good);
    let page = Page::open(&broken).expect("open");
    assert!(matches!(page.take_over(&earlier), Err(EngineError::ReadOnly)));
    assert_eq!(page.element_count(kind::ALL), 0);
}

#[test]
fn a_file_of_a_newer_engine_is_read_only_and_never_replaced() {
    let good = file(4);
    // A higher format version, and an intact file with content this version does not know
    // (here: a brush code from the future) - what an old engine sees of a new feature.
    let mut higher_version = good.clone();
    higher_version[4] = 2;
    let unknown_content = {
        let mut body = vec![2u8, 1, 0, 1, 99];
        body.extend_from_slice(&[0; 16]);
        let packed = lz4_flex::block::compress(&body);
        let mut bytes = b"BNPG".to_vec();
        bytes.extend_from_slice(&1u16.to_le_bytes());
        bytes.extend_from_slice(&0u16.to_le_bytes());
        bytes.extend_from_slice(&(body.len() as u32).to_le_bytes());
        bytes.extend_from_slice(&(packed.len() as u32).to_le_bytes());
        bytes.extend_from_slice(&crc32fast::hash(&packed).to_le_bytes());
        bytes.extend_from_slice(&packed);
        bytes
    };
    assert!(storage::verify(&unknown_content).is_ok() && decode(&unknown_content).is_err());

    for newer in [higher_version, unknown_content] {
        let path = page_path("storage-newer-page");
        write(&path, &newer);
        write(&previous_path(&path), &good);
        let before = snapshot(&path);
        let page = Page::open(&path).expect("open");
        // Not damaged: the readable previous generation must not replace it.
        assert_eq!(page.health(), Health::Newer);
        assert!(page.is_read_only() && page.element_count(kind::ALL) == 0);
        assert_eq!(add(&page, 10.0), 0);
        assert!(!page.save().expect("no-op"));
        assert!(!page.reset_damaged().expect("not resettable"), "only an update of the app helps");
        assert_eq!(snapshot(&path), before);
    }

    // Even the storage layer itself refuses to replace a file with a higher format version.
    let path = page_path("storage-newer-save");
    let mut higher_version = good.clone();
    higher_version[4] = 7;
    write(&path, &higher_version);
    assert!(matches!(storage::save(&path, &good, true), Err(EngineError::UnsupportedVersion(7))));
    assert_eq!(snapshot(&path), vec![("p.bnp".to_owned(), higher_version)], "no temporary file is left either");
}

#[test]
fn a_save_never_overwrites_a_file_it_cannot_verify() {
    // The page file is damaged while the page is open (or anything else put an unreadable file
    // there): the next save sets it aside instead of replacing it.
    let path = page_path("storage-save-guard");
    let page = Page::open(&path).expect("open");
    add(&page, 10.0);
    page.save().expect("save");
    let first = fs::read(&path).expect("read");
    add(&page, 30.0);
    page.save().expect("save");

    let mut damaged = fs::read(&path).expect("read");
    let middle = damaged.len() / 2;
    damaged[middle] ^= 0x40;
    fs::write(&path, &damaged).expect("damage");
    add(&page, 50.0);
    assert!(page.save().expect("save"));

    let aside = siblings(&path, DAMAGED_SUFFIX);
    assert_eq!(aside.len(), 1);
    assert_eq!(fs::read(&aside[0]).expect("read"), damaged);
    assert_eq!(fs::read(previous_path(&path)).expect("read"), first, "the damaged file did not become the previous generation");
    assert_eq!(decode(&fs::read(&path).expect("read")).expect("decodes").elements.len(), 3);
}

// ---------------------------------------------------------------------------------------------
// Failing and interrupted saves
// ---------------------------------------------------------------------------------------------

#[test]
fn a_failed_save_loses_nothing_and_can_be_repeated() {
    let path = page_path("storage-failing-save");
    let page = Page::open(&path).expect("open");
    add(&page, 10.0);
    page.save().expect("save");
    let saved = fs::read(&path).expect("read");
    add(&page, 30.0);

    // The directory becomes unusable (stands for: storage full, I/O error, read-only).
    let dir = path.parent().expect("parent").to_owned();
    let parked = dir.with_extension("parked");
    fs::rename(&dir, &parked).expect("park");
    fs::write(&dir, b"not a directory").expect("block");
    assert!(matches!(page.save(), Err(EngineError::Io { .. })));
    assert!(page.is_dirty(), "the page stays dirty, its content stays in memory");
    assert!(matches!(page.save(), Err(EngineError::Io { .. })), "and failing again changes nothing");
    assert_eq!(page.element_count(kind::ALL), 2);
    assert_eq!(fs::read(parked.join("p.bnp")).expect("read"), saved, "the saved file is untouched");
    assert_eq!(fs::read_dir(&parked).expect("dir").count(), 1, "no temporary files");

    // Storage works again: the retry writes everything.
    fs::remove_file(&dir).expect("unblock");
    fs::rename(&parked, &dir).expect("restore");
    assert!(page.save().expect("retry"));
    assert!(!page.is_dirty());
    assert_eq!(decode(&fs::read(&path).expect("read")).expect("decodes").elements.len(), 2);
    assert_eq!(fs::read(previous_path(&path)).expect("read"), saved);
}

/// What an interrupted save left behind: a description, the extra files (name suffix and
/// content) and the number of strokes the page must show afterwards.
type InterruptedSave = (&'static str, Vec<(String, Vec<u8>)>, usize);

#[test]
fn a_save_interrupted_at_any_point_leaves_a_complete_page_file() {
    // What a killed process or a power cut can leave behind, for each step of `storage::save`:
    // 1. a partial or complete temporary file, 2. additionally a new previous generation (or a
    // partial temporary file of it), 3. the renamed page file. The page file itself is only ever
    // replaced by one rename, so it is always the complete old or the complete new content.
    let (old, new) = (file(3), file(4));
    let temp = |path: &Path, tail: &str| path.with_file_name(format!("p.bnp{tail}"));
    let cases: Vec<InterruptedSave> = vec![
        ("killed while writing the temporary file", vec![(format!("{TEMP_SUFFIX}77-0"), new[..new.len() / 2].to_vec())], 3),
        ("killed after syncing the temporary file", vec![(format!("{TEMP_SUFFIX}77-0"), new.clone())], 3),
        (
            "killed while copying the previous generation",
            vec![(format!("{TEMP_SUFFIX}77-0"), new.clone()), (format!(".prev{TEMP_SUFFIX}77-1"), old[..7].to_vec())],
            3,
        ),
        ("killed before the final rename", vec![(format!("{TEMP_SUFFIX}77-0"), new.clone()), (".prev".to_owned(), old.clone())], 3),
    ];
    for (what, leftovers, expected) in cases {
        let path = page_path("storage-interrupted");
        write(&path, &old);
        for (tail, bytes) in &leftovers {
            write(&temp(&path, tail), bytes);
        }
        let page = Page::open(&path).expect("open");
        assert_eq!((page.health(), page.element_count(kind::ALL)), (Health::Ok, expected), "{what}");
        // The next successful save of the page clears the leftovers of the interrupted one.
        add(&page, 200.0);
        assert!(page.save().expect("save"));
        assert!(siblings(&path, TEMP_SUFFIX).is_empty(), "{what}: {:?}", siblings(&path, TEMP_SUFFIX));
        assert_eq!(fs::read(previous_path(&path)).expect("read"), old, "{what}");
        assert_eq!(Page::open(&path).expect("reopen").element_count(kind::ALL), expected + 1, "{what}");
    }
    // Temporary files of other pages in the same directory are none of this page's business.
    let path = page_path("storage-interrupted-other");
    let other = path.with_file_name(format!("q.bnp{TEMP_SUFFIX}5-5"));
    write(&other, b"someone else's save in progress");
    let page = Page::open(&path).expect("open");
    add(&page, 10.0);
    page.save().expect("save");
    assert!(other.exists());
}

// ---------------------------------------------------------------------------------------------
// Files of released versions
// ---------------------------------------------------------------------------------------------

#[test]
fn pages_of_every_released_version_open_healthy_and_are_kept_when_saved() {
    for (version, bytes, elements, pencil) in [("1.0", PAGE_1_0, 6, 0), ("1.1", PAGE_1_1, 7, 3)] {
        let decoded = decode(bytes).unwrap_or_else(|e| panic!("a {version} page must decode: {e}"));
        assert_eq!(decoded.elements.len(), elements, "{version}");
        let pencils = decoded.elements.iter().filter_map(|e| e.as_stroke()).filter(|s| s.brush == Brush::Pencil).count();
        assert_eq!(pencils, pencil, "pencil strokes of the {version} page");
        // The encoder still writes exactly the bytes that version wrote: one format, both ways.
        assert_eq!(encode(&decoded.elements, decoded.next_id), bytes, "{version}");

        let path = page_path("storage-released");
        write(&path, bytes);
        assert_eq!(check_file(&path, true), FileCheck::Valid);
        let page = Page::open(&path).expect("open");
        assert_eq!((page.health(), page.element_count(kind::ALL)), (Health::Ok, decoded.elements.len()), "{version}");
        assert!(page.content_bounds().is_some_and(|b: Rect| !b.is_empty()));
        // The first save by this version keeps the file of the old version as previous generation.
        add(&page, 700.0);
        assert!(page.save().expect("save"));
        assert_eq!(fs::read(previous_path(&path)).expect("read"), bytes, "{version}");
        assert_eq!(Page::open(&path).expect("reopen").element_count(kind::ALL), decoded.elements.len() + 1);
    }
    // The 1.1 page in detail: tone (alpha) and grain of the pencil strokes, the shape, the text.
    let page = decode(PAGE_1_1).expect("decodes");
    let strokes: Vec<&Stroke> = page.elements.iter().filter_map(|e| e.as_stroke()).collect();
    let brushes = [Brush::Fountain, Brush::Pencil, Brush::Ballpoint, Brush::Pencil, Brush::Highlighter, Brush::Pencil];
    assert_eq!(strokes.iter().map(|s| s.brush).collect::<Vec<_>>(), brushes);
    assert_eq!([strokes[1].argb, strokes[3].argb, strokes[5].argb], [0x9E26_2628, 0x59C6_2828, 0xE61F_5FBF]);
    assert!(strokes[1].has_grain() && !strokes[0].has_grain());
    let line = strokes[5].shape.as_ref().expect("the last pencil stroke is a line");
    assert_eq!((line.points.as_slice(), strokes[5].samples.len()), ([vec2(3.0, 4.0), vec2(80.0, 9.5)].as_slice(), 2));
    let text = page.elements.iter().find_map(|e| e.as_box()).expect("text box");
    assert_eq!((text.kind, text.payload.as_str(), text.created_ms), (kind::TEXT, "{\"text\":\"written by 1.1\"}", 1_760_000_000_000));
    assert_eq!(page.next_id, 8);
}

/// A page of version 1.2 with ink that keeps its exact colour (`STROKE_EXACT_COLOR`), and the
/// same page after the engine of version 1.1 (git commit 65be446) had opened it, rubbed out the
/// middle of the first stroke, moved and duplicated the second and saved it.
const PAGE_EXACT: &[u8] = include_bytes!("../testdata/page-1.2-exact.bnp");
const PAGE_EXACT_BY_1_1: &[u8] = include_bytes!("../testdata/page-1.2-exact-by-1.1.bnp");

#[test]
fn exact_ink_needs_no_new_format_and_survives_version_1_1() {
    let strokes_of = |bytes: &[u8]| -> Vec<(Brush, u8)> {
        let page = decode(bytes).expect("decodes");
        page.elements.iter().filter_map(|e| e.as_stroke()).map(|s| (s.brush, s.flags)).collect()
    };
    assert_eq!(u16::from_le_bytes([PAGE_EXACT[4], PAGE_EXACT[5]]), 1, "every released version opens it");
    let exact = STROKE_EXACT_COLOR;
    assert_eq!(strokes_of(PAGE_EXACT), [(Brush::Fountain, exact), (Brush::Ballpoint, exact), (Brush::Pencil, exact), (Brush::Shape, exact), (Brush::Fountain, 0)]);
    let page = decode(PAGE_EXACT).expect("decodes");
    assert_eq!(encode(&page.elements, page.next_id), PAGE_EXACT);

    // 1.1 kept the wish through everything it did, also next to its own flags.
    assert_eq!(PAGE_EXACT_BY_1_1[4..6], [1, 0]);
    assert_eq!(
        strokes_of(PAGE_EXACT_BY_1_1),
        [
            (Brush::Fountain, exact | STROKE_CUT_END),
            (Brush::Fountain, exact | STROKE_CUT_START),
            (Brush::Ballpoint, exact),
            (Brush::Pencil, exact),
            (Brush::Shape, exact),
            (Brush::Fountain, 0),
            (Brush::Ballpoint, exact),
        ]
    );
}
