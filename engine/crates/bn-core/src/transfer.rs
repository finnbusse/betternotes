//! Copying elements from one page to another (or to the same one).
//!
//! A copy keeps everything but its id: brush, colour, writing time and the order among the
//! copied elements, so ink still plays along with a recording after it was moved to a new page.
//! Colours are copied as they are stored; ink adapts to the paper it lies on when it is drawn.
//!
//! # Two pages, one lock
//!
//! Nothing in the engine ever holds the locks of two pages. The source is asked for an immutable
//! snapshot of its elements, and only then the target is locked. Copies in both directions at the
//! same time, next to tile renderers and savers, therefore cannot wait for each other, and there
//! is no lock order anybody has to keep.
//!
//! # Open text
//!
//! What is being typed into a text box is not on the page yet ([`Page::set_draft`]). The copy has
//! it all the same: whoever moves the box removes the original next.

use std::sync::Arc;

use crate::error::{EngineError, Result};
use crate::geom::{Affine, Rect};
use crate::model::Element;
use crate::page::{Page, PageState, DIRTY_MARGIN};
use crate::select::{stays_in_range, transformed};

impl PageState {
    /// Adds copies of `source`, mapped through `matrix`, on top of the page as one undo step.
    /// They get fresh ids and, when given, the creation time `created_ms`. Returns the new ids
    /// in the order of `source` and the dirty area; nothing happens on a read-only page.
    pub(crate) fn append_copies(&mut self, source: &[Arc<Element>], matrix: &Affine, created_ms: Option<i64>) -> (Vec<u64>, Rect) {
        if source.is_empty() || self.read_only {
            return (Vec::new(), Rect::EMPTY);
        }
        let mut elements = self.elements.clone();
        let mut ids = Vec::with_capacity(source.len());
        let mut dirty = Rect::EMPTY;
        for element in source {
            let id = self.alloc_id();
            let copy = transformed(element, matrix, id, created_ms);
            dirty.extend(&copy.bounds());
            elements.push_back(Arc::new(copy));
            ids.push(id);
        }
        self.commit(elements);
        (ids, dirty.inflate(DIRTY_MARGIN))
    }
}

impl Page {
    /// Copies the elements `ids` of the page `source`, which may be this one, mapped through
    /// `matrix`, on top of this page (`NativeEngine.pageCopyElements`). One undo step; both
    /// selections stay as they are. Returns the new ids in z-order and the dirty area. Ids that
    /// `source` does not have are skipped, and a read-only page takes nothing.
    ///
    /// Fails, changing nothing, when `matrix` is not finite, collapses the plane or moves an
    /// element out of the range a page file can store.
    pub fn copy_elements(&self, source: &Page, ids: &[u64], matrix: &Affine) -> Result<(Vec<u64>, Rect)> {
        if !matrix.is_finite() || matrix.invert().is_none() {
            return Err(EngineError::arg("the matrix of a copy must be finite and invertible"));
        }
        let mut wanted = ids.to_vec();
        wanted.sort_unstable();
        let is_wanted = |id: u64| wanted.binary_search(&id).is_ok();
        let elements = source.elements_with_open_text(is_wanted);
        let picked: Vec<Arc<Element>> = elements.iter().filter(|e| is_wanted(e.id())).cloned().collect();
        if !picked.iter().all(|e| stays_in_range(e, matrix)) {
            return Err(EngineError::arg("the matrix moves an element out of range"));
        }
        Ok(self.mutate(|state| state.append_copies(&picked, matrix, None)))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::geom::{vec2, Vec2};
    use crate::model::{kind, quantum, BoxElement, Brush, ElementList, Sample, ShapeKind, ShapeMeta, Stroke, StrokeData, STROKE_CUT_END};
    use crate::render::{Layer, Paper};
    use crate::render_tests::{fixture, viewport, Fixture};
    use crate::storage::{self, Health};
    use crate::testutil::{bent, figure_data, line_samples, open_page, smooth, stored, stroke_data, temp_dir, wavy_stroke};
    use std::sync::atomic::{AtomicBool, Ordering};
    use std::sync::mpsc;
    use std::time::Duration;

    const SHIFT: Affine = Affine { a: 1.0, b: 0.0, c: 0.0, d: 1.0, tx: 40.0, ty: -20.0 };

    fn ids(page: &Page) -> Vec<u64> {
        page.view().elements.iter().map(|e| e.id()).collect()
    }

    /// Adds one element of every kind, out of writing order. Returns their ids in z-order.
    fn fill(page: &Page) -> Vec<u64> {
        let ellipse = ShapeMeta { kind: ShapeKind::Ellipse, points: vec![vec2(50.0, 150.0), vec2(80.0, 150.0), vec2(50.0, 165.0)] };
        for (i, brush) in [Brush::Fountain, Brush::Ballpoint, Brush::Felt, Brush::Highlighter, Brush::Pencil].into_iter().enumerate() {
            page.add_stroke(|id| Stroke::new(StrokeData { created_ms: 9_000 - 700 * i as i64, ..wavy_stroke(id, brush, 10.0, 20.0 * i as f32, 1.5) }));
        }
        page.add_stroke(|id| {
            let samples = crate::shapes::shape_samples(&ellipse);
            Stroke::new(StrokeData { shape: Some(ellipse.clone()), created_ms: 5, ..stroke_data(id, Brush::Shape, 1.0, samples) })
        });
        page.add_stroke(|id| Stroke::new(StrokeData { flags: STROKE_CUT_END, sensitivity: 0.2, ..wavy_stroke(id, Brush::Fountain, 90.0, 5.0, 2.0) }));
        page.add_box(kind::IMAGE, Affine::translation(100.0, 60.0), 40.0, 30.0, "{\"asset\":\"a.png\"}".into(), 77).expect("box");
        page.add_box(kind::TEXT, Affine::translation(100.0, 100.0), 80.0, 14.0, "{\"text\":\"Ü\"}".into(), 78).expect("box");
        ids(page)
    }

    /// Asserts that `copy` is `original` in everything but the id.
    fn assert_same_but_id(original: &Element, copy: &Element) {
        assert_ne!(original.id(), copy.id());
        match (original, copy) {
            (Element::Stroke(a), Element::Stroke(b)) => assert_eq!(StrokeData { id: b.id, ..a.data().clone() }, *b.data()),
            (Element::Box(a), Element::Box(b)) => assert_eq!(BoxElement { id: b.id, ..a.clone() }, *b),
            _ => panic!("the copy is of another kind"),
        }
    }

    #[test]
    fn copies_keep_everything_but_their_id() {
        let (source, target) = (open_page("transfer-source"), open_page("transfer-target"));
        let all = fill(&source);
        target.add_stroke(|id| Stroke::new(wavy_stroke(id, Brush::Ballpoint, 0.0, 300.0, 1.0)));
        source.select_ids(&all[1..3]);
        target.select_ids(&[1]);
        let (before, revision) = (stored(&source.view().elements), source.revision());

        let (copies, dirty) = target.copy_elements(&source, &all, &Affine::IDENTITY).expect("copy");
        assert_eq!(copies, (2..2 + all.len() as u64).collect::<Vec<_>>());
        assert_eq!(ids(&target)[1..], copies, "on top of what was there, in z-order");
        let (from, to) = (source.view(), target.view());
        for (original, copy) in from.elements.iter().zip(to.elements.iter().skip(1)) {
            assert_same_but_id(original, copy);
            let area = copy.bounds();
            assert!(dirty.l <= area.l && dirty.t <= area.t && dirty.r >= area.r && dirty.b >= area.b);
        }
        assert!(!dirty.contains(vec2(20.0, 300.0)), "only the copies are dirty");
        assert_eq!((stored(&from.elements), source.revision()), (before, revision), "the source is only read");
        assert_eq!((source.selection_ids(), target.selection_ids()), (all[1..3].to_vec(), vec![1]), "selections stay");

        // Whatever was copied is stored in the format of today's page files.
        assert!(target.save().expect("save"));
        let reloaded = storage::load(target.path()).expect("load");
        assert_eq!(stored(&reloaded.elements), stored(&to.elements));
    }

    #[test]
    fn a_copy_is_one_undo_step_of_the_target() {
        let (source, target) = (open_page("transfer-undo-source"), open_page("transfer-undo-target"));
        let all = fill(&source);
        fill(&target);
        let before = stored(&target.view().elements);
        let (copies, dirty) = target.copy_elements(&source, &all, &SHIFT).expect("copy");
        let after = stored(&target.view().elements);
        assert_ne!(before, after);
        assert_eq!(target.undo(), Some(dirty), "undoing repaints what copying painted");
        assert_eq!(stored(&target.view().elements), before);
        assert_eq!(target.redo(), Some(dirty));
        assert_eq!(stored(&target.view().elements), after);
        assert_eq!(ids(&target)[all.len()..], copies);
        assert_eq!(ids(&source), all, "the source has no part in it");
    }

    #[test]
    fn a_page_can_be_copied_onto_itself() {
        let page = open_page("transfer-self");
        let all = fill(&page);
        let originals = page.view();
        let picked = [all[7], all[0], all[4]];
        let (copies, _) = page.copy_elements(&page, &picked, &Affine::IDENTITY).expect("copy");
        let view = page.view();
        assert_eq!(view.elements.len(), all.len() + 3);
        for (index, original) in originals.elements.iter().enumerate() {
            assert!(Arc::ptr_eq(original, &view.elements[index]), "the originals stay where they are");
        }
        for (copy, original) in [0, 4, 7].into_iter().enumerate() {
            assert_same_but_id(&originals.elements[original], &view.elements[all.len() + copy]);
            assert_eq!(view.elements[all.len() + copy].id(), copies[copy]);
        }
        page.undo().expect("one step");
        assert_eq!(stored(&page.view().elements), stored(&originals.elements));
    }

    #[test]
    fn the_matrix_moves_and_scales_the_copies() {
        let (source, target) = (open_page("transfer-matrix-source"), open_page("transfer-matrix-target"));
        let line = source.add_stroke(|id| Stroke::new(stroke_data(id, Brush::Ballpoint, 2.0, line_samples(vec2(10.0, 10.0), vec2(50.0, 10.0), 1.0)))).0;
        let image = source.add_box(kind::IMAGE, Affine::translation(5.0, 6.0), 40.0, 30.0, String::new(), 1).expect("box");
        let half = Affine { a: 0.5, b: 0.0, c: 0.0, d: 0.5, tx: 100.0, ty: 200.0 };
        let (copies, dirty) = target.copy_elements(&source, &[line, image], &half).expect("copy");
        assert_eq!(copies.len(), 2);
        let view = target.view();
        let stroke = view.elements[0].as_stroke().expect("stroke");
        assert_eq!((stroke.samples[0].pos(), stroke.width), (vec2(105.0, 205.0), 1.0));
        assert_eq!(view.elements[1].bounds(), Rect { l: 102.5, t: 203.0, r: 122.5, b: 218.0 });
        assert!(dirty.contains(vec2(105.0, 205.0)) && dirty.contains(vec2(122.0, 217.0)) && dirty.l > 95.0);
    }

    #[test]
    fn ids_may_be_unknown_repeated_and_in_any_order() {
        let (source, target) = (open_page("transfer-ids-source"), open_page("transfer-ids-target"));
        assert_eq!(target.copy_elements(&source, &[1, 2], &SHIFT).expect("empty page"), (vec![], Rect::EMPTY));
        let all = fill(&source);
        assert_eq!(target.copy_elements(&source, &[], &SHIFT).expect("no ids"), (vec![], Rect::EMPTY));
        assert_eq!(target.copy_elements(&source, &[0, 999, u64::MAX], &SHIFT).expect("unknown ids"), (vec![], Rect::EMPTY));
        assert!(!target.can_undo() && target.revision() == 0, "nothing copied, no undo step");
        let (copies, _) = target.copy_elements(&source, &[all[3], 999, all[1], all[3]], &SHIFT).expect("copy");
        assert_eq!(copies.len(), 2);
        let kinds: Vec<u32> = target.view().elements.iter().map(|e| e.kind_bit()).collect();
        assert_eq!(kinds, [kind::STROKE, kind::HIGHLIGHT], "z-order, not the order of the ids");
    }

    #[test]
    fn matrices_that_would_lose_ink_are_refused() {
        let (source, target) = (open_page("transfer-bad-source"), open_page("transfer-bad-target"));
        let all = fill(&source);
        for bad in [
            Affine { a: f32::NAN, ..SHIFT },
            Affine { ty: f32::INFINITY, ..SHIFT },
            Affine { a: 0.0, d: 0.0, ..SHIFT },
            Affine { a: 1.0, b: 1.0, c: 1.0, d: 1.0, ..SHIFT },
            Affine { a: 1e37, d: 1e-30, ..SHIFT },
            Affine { tx: f32::MAX, a: f32::MAX / 1e3, d: 1e-34, ..SHIFT },
        ] {
            assert!(target.copy_elements(&source, &all, &bad).is_err(), "{bad:?}");
        }
        assert!(!target.can_undo() && !target.is_dirty());
        // Far away is allowed as long as it can be stored as it is.
        let far = Affine::translation(quantum::POS_RANGE - 1_000.0, 1_000.0 - quantum::POS_RANGE);
        assert_eq!(target.copy_elements(&source, &all, &far).expect("far away").0.len(), all.len());
        assert!(target.save().expect("save"));
        let reloaded = storage::load(target.path()).expect("the file stays readable");
        for (original, copy) in source.view().elements.iter().zip(&reloaded.elements) {
            let (from, to) = (original.bounds(), copy.bounds());
            assert!((from.width() - to.width()).abs() < 2.0 && (from.height() - to.height()).abs() < 2.0, "{from:?} became {to:?}");
        }
    }

    /// The end of the range of numbers a page file has for ink. A line that is moved beyond it
    /// would become a dot there, and the caller removes the original.
    #[test]
    fn ink_is_copied_whole_or_not_at_all() {
        let page = open_page("transfer-edge");
        let line = line_samples(vec2(10.0, 10.0), vec2(110.0, 10.0), 4.0);
        let (id, _) = page.add_stroke(|id| Stroke::new(stroke_data(id, Brush::Fountain, 1.4, line)));
        let edge = quantum::POS_RANGE - 110.0;
        for (matrix, fits) in [
            (Affine::translation(edge, 0.0), true),
            (Affine::translation(edge + 1.0, 0.0), false),
            (Affine::translation(-quantum::POS_RANGE - 10.0, 0.0), true),
            (Affine::translation(5e6, 0.0), false),
            (Affine::translation(0.0, -5e6), false),
            (Affine { a: 1e5, ..SHIFT }, false),
        ] {
            let result = page.copy_elements(&page, &[id], &matrix);
            assert_eq!(result.is_ok(), fits, "{matrix:?}");
            let Ok((copies, _)) = result else { continue };
            let copy = page.view().stroke(copies[0]).expect("copy").path_bounds();
            assert!((copy.width() - 100.0).abs() < 1.0, "{matrix:?}: a line of 100 pt became {} pt", copy.width());
            // What lies at the very end can still be copied on the spot and moved back.
            assert_eq!(page.copy_elements(&page, &copies, &Affine::IDENTITY).expect("on the spot").0.len(), 1);
            assert!(page.spread(&copies, 5.0, &[]).expect("down").is_some());
        }
    }

    /// The corners of a shape are plain numbers, not samples: two copies in a row once made them
    /// infinite, and the saved page could not be read any more.
    #[test]
    fn copies_of_copies_of_shapes_can_be_stored() {
        let shapes = [(ShapeKind::Rectangle, 4), (ShapeKind::Ellipse, 3), (ShapeKind::Line, 2), (ShapeKind::Polygon, 5)];
        for matrix in [
            Affine { a: 1e20, b: 0.0, c: 0.0, d: 1.0, tx: 0.0, ty: 0.0 },
            Affine { a: 1e20, b: 0.0, c: 1e20, d: -1.0, tx: 0.0, ty: 0.0 },
            Affine::translation(3e38, -3e38),
        ] {
            let page = open_page("transfer-shapes");
            page.add_stroke(|id| Stroke::new(wavy_stroke(id, Brush::Fountain, 10.0, 20.0, 1.5)));
            let mut newest: Vec<u64> = shapes
                .iter()
                .map(|(kind, corners)| {
                    let points = (0..*corners).map(|i| vec2(100.0, 200.0) + vec2(80.0, -60.0).rotated(1.1 * i as f32)).collect();
                    let shape = ShapeMeta { kind: *kind, points };
                    let samples = crate::shapes::shape_samples(&shape);
                    page.add_stroke(|id| Stroke::new(StrokeData { shape: Some(shape), ..stroke_data(id, Brush::Shape, 1.0, samples) })).0
                })
                .collect();
            for _ in 0..3 {
                if let Ok((copies, _)) = page.copy_elements(&page, &newest, &matrix) {
                    newest = copies;
                }
            }
            assert!(page.save().expect("save"));
            let reloaded = storage::load(page.path()).expect("the page can be read again");
            assert_eq!(stored(&reloaded.elements), stored(&page.view().elements), "{matrix:?}");
        }
    }

    /// Copied to another page and brought to another size there, a figure is still the same figure.
    #[test]
    fn figures_with_bends_and_curves_are_copied_as_figures() {
        let nodes = [vec2(20.0, 20.0), vec2(90.0, 35.0), vec2(60.0, 80.0), vec2(120.0, 95.0)];
        let (from, to) = (open_page("transfer-figures"), open_page("transfer-figures-to"));
        let matrix = Affine { a: 1.5, b: 0.0, c: 0.0, d: 0.75, tx: 40.0, ty: -3.0 };
        for figure in [bent(&nodes, false), bent(&nodes, true), smooth(&nodes, false), smooth(&nodes, true)] {
            let (id, _) = from.add_stroke(|id| Stroke::new(figure_data(id, &figure)));
            let (copies, _) = from.copy_elements(&to, &[id], &matrix).expect("copied");
            assert_eq!(to.view().figure(copies[0]), Some(figure.transformed(&matrix)));
        }
        assert!(to.save().expect("save"));
        let reloaded = Page::open(to.path()).expect("open");
        assert!(reloaded.view().elements.iter().all(|e| reloaded.view().figure(e.id()).is_some()));
    }

    /// A shape an older version left far outside of what ink can reach.
    #[test]
    fn shapes_that_would_overflow_are_refused_as_a_whole() {
        let page = open_page("transfer-overflow");
        let shape = ShapeMeta { kind: ShapeKind::Line, points: vec![vec2(1e30, 1e30), vec2(2e30, 0.0)] };
        let samples = crate::shapes::shape_samples(&shape);
        let (far, _) = page.add_stroke(|id| Stroke::new(StrokeData { shape: Some(shape), ..stroke_data(id, Brush::Shape, 1.0, samples) }));
        let (near, _) = page.add_stroke(|id| Stroke::new(wavy_stroke(id, Brush::Fountain, 10.0, 20.0, 1.5)));
        // The second one would not even be infinite but no number at all.
        for matrix in [Affine { a: 1e10, ..SHIFT }, Affine { a: 1e10, c: -1e10, ..SHIFT }] {
            assert!(page.copy_elements(&page, &[near, far], &matrix).is_err(), "{matrix:?}");
            assert_eq!(ids(&page), [far, near]);
        }
    }

    #[test]
    fn read_only_pages_give_and_take_nothing() {
        let path = temp_dir("transfer-damaged").join("p.bnp");
        std::fs::write(&path, b"not a page").expect("write");
        let damaged = Page::open(&path).expect("open");
        assert_eq!(damaged.health(), Health::Damaged);
        let good = open_page("transfer-good");
        let all = fill(&good);
        assert_eq!(damaged.copy_elements(&good, &all, &SHIFT).expect("ignored"), (vec![], Rect::EMPTY));
        assert_eq!((damaged.revision(), damaged.element_count(kind::ALL)), (0, 0));
        assert_eq!(good.copy_elements(&damaged, &all, &SHIFT).expect("nothing there"), (vec![], Rect::EMPTY));
        assert_eq!(std::fs::read(&path).expect("read"), b"not a page");
    }

    #[test]
    fn ink_copied_to_dark_paper_is_stored_as_it_was_and_shown_readable() {
        let (light, dark) = (fixture("transfer-light"), fixture("transfer-dark"));
        let line = |y: f32| line_samples(vec2(10.0, y), vec2(90.0, y), 1.0);
        let (black, _) = light.draw(Brush::Ballpoint, 0xFF1F_1F1F, 4.0, &line(20.0));
        let (pencil, _) = light.draw(Brush::Pencil, 0xFF2A_2A2A, 4.0, &line(40.0));
        let ids = [black, pencil];
        let (copies, _) = dark.page.copy_elements(&light.page, &ids, &Affine::IDENTITY).expect("copy");
        assert_eq!(copies.len(), 2);
        let colours = |f: &Fixture| -> Vec<u32> { f.page.view().elements.iter().filter_map(|e| e.as_stroke()).map(|s| s.argb).collect() };
        assert_eq!(colours(&dark), colours(&light));

        let vp = viewport(Rect { l: 0.0, t: 0.0, r: 100.0, b: 60.0 }, 2.0);
        assert!(dark.tile(Layer::Ink, &vp, 0) == light.tile(Layer::Ink, &vp, 0), "without a paper both pages look the same");
        let shown = dark.tile(Layer::Ink, &vp, Paper::flags(0xFF16_181C)).1;
        let at = (40 * vp.width as usize + 100) * 4;
        assert_eq!(shown[at..at + 4], [0xF1, 0xEF, 0xEA, 0xFF], "black ink turns light on dark paper");
        // Copied back, it is the ink it was.
        light.page.copy_elements(&dark.page, &copies, &Affine::IDENTITY).expect("copy back");
        let view = light.page.view();
        assert_same_but_id(&view.elements[0], &view.elements[2]);
        assert_same_but_id(&view.elements[1], &view.elements[3]);
    }

    /// Two threads copy between two pages in opposite directions and a third one copies a page
    /// onto itself, while tiles are rendered, the pages are saved and history is moved. Every
    /// thread reports when it is done; a deadlock shows as a missing report.
    #[test]
    fn copies_in_both_directions_never_wait_for_each_other() {
        const ROUNDS: usize = 400;
        let f = fixture("transfer-threads");
        let other = f.engine.page_open(f.page.path().with_file_name("other.bnp").to_str().expect("utf-8")).expect("open");
        let engine = Arc::new(f.engine);
        let handles = [f.handle, other];
        let start: Vec<Vec<u64>> = handles.iter().map(|h| fill(&engine.page(*h).expect("page"))).collect();
        let running = Arc::new(AtomicBool::new(true));
        let (done, finished) = mpsc::channel();

        let mut writers = Vec::new();
        for (from, to) in [(0, 1), (1, 0), (0, 0)] {
            let (engine, ids, done) = (engine.clone(), start[from].clone(), done.clone());
            writers.push(std::thread::spawn(move || {
                for round in 0..ROUNDS {
                    let matrix = Affine::translation(round as f32, 0.0);
                    let (copies, _) = engine.page_copy_elements(handles[from], &ids, handles[to], &matrix).expect("copy");
                    assert_eq!(copies.len(), ids.len());
                }
                done.send(()).expect("report");
            }));
        }
        let mut readers = Vec::new();
        for handle in handles {
            let page = engine.page(handle).expect("page");
            let (saved, stop) = (page.clone(), running.clone());
            readers.push(std::thread::spawn(move || {
                while stop.load(Ordering::Relaxed) {
                    saved.save().expect("save");
                }
            }));
            let stop = running.clone();
            readers.push(std::thread::spawn(move || {
                let vp = viewport(Rect { l: 0.0, t: 0.0, r: 64.0, b: 64.0 }, 1.0);
                let mut pixels = vec![0u8; vp.byte_len()];
                while stop.load(Ordering::Relaxed) {
                    let view = page.view();
                    crate::render::render_tile(&view, Layer::Ink, &vp, 0, &mut pixels).expect("render");
                    assert!(view.elements.iter().zip(view.elements.iter().skip(1)).all(|(a, b)| a.id() < b.id()), "a torn snapshot");
                    std::hint::black_box((page.can_undo(), page.is_dirty(), page.revision()));
                }
            }));
        }
        for _ in &writers {
            finished.recv_timeout(Duration::from_secs(60)).expect("a copy hangs or failed");
        }
        running.store(false, Ordering::Relaxed);
        for thread in writers.into_iter().chain(readers) {
            thread.join().expect("thread");
        }
        // Nothing was lost and nothing copied twice.
        let count = |index: usize| engine.page(handles[index]).expect("page").element_count(kind::ALL);
        assert_eq!(count(0), start[0].len() + ROUNDS * (start[1].len() + start[0].len()));
        assert_eq!(count(1), start[1].len() + ROUNDS * start[0].len());
        for handle in handles {
            let page = engine.page(handle).expect("page");
            page.save().expect("save");
            assert_eq!(stored(&storage::load(page.path()).expect("load").elements), stored(&page.view().elements));
        }
    }

    /// A page of 20,000 strokes with 40 samples each.
    fn full_page(name: &str) -> (Arc<Page>, Vec<u64>) {
        let page = open_page(name);
        let elements: ElementList = (1..=20_000u64)
            .map(|id| {
                let at = vec2((id % 100) as f32 * 5.0, (id / 100) as f32 * 4.0);
                let samples: Vec<Sample> = line_samples(at, at + vec2(4.0, 3.0), 5.0 / 40.0);
                Arc::new(Element::Stroke(Stroke::new(stroke_data(id, Brush::Fountain, 1.2, samples))))
            })
            .collect();
        page.mutate(|state| state.commit(elements));
        let ids = ids(&page);
        (page, ids)
    }

    #[test]
    fn full_pages_are_copied_completely() {
        let (source, all) = full_page("transfer-full");
        let target = open_page("transfer-full-target");
        let mut shuffled = all.clone();
        shuffled.reverse();
        let (copies, _) = target.copy_elements(&source, &shuffled, &SHIFT).expect("copy");
        assert_eq!(copies.len(), 20_000);
        let (from, to) = (source.view(), target.view());
        let first = |view: &crate::page::PageView, i: usize| -> Vec2 { view.elements[i].as_stroke().expect("stroke").samples[0].pos() };
        assert!((0..20_000).step_by(997).all(|i| first(&to, i).distance(first(&from, i) + vec2(40.0, -20.0)) < 0.01));
        target.undo().expect("one step");
        assert_eq!(target.element_count(kind::ALL), 0);
    }

    #[test]
    #[ignore = "benchmark: cargo test -p bn-core --release -- --ignored --nocapture bench"]
    fn bench_copy_elements() {
        let (source, all) = full_page("transfer-bench");
        for count in [100, 1_000, 20_000] {
            let target = open_page("transfer-bench-target");
            let ms = crate::render_tests::time_ms(5, || {
                std::hint::black_box(target.copy_elements(&source, &all[..count], &SHIFT).expect("copy"));
            });
            println!("pageCopyElements: {count} strokes of 40 samples in {ms:.2} ms");
        }
    }
}
