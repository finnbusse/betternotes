//! A page: element snapshots, history, selection and replay state.
//!
//! Concurrency model: all mutations of a page run under one mutex ([`Page::mutate`]) and finish
//! by publishing an immutable [`PageView`]. Readers (rendering, export, queries) clone the
//! published `Arc` and never wait for a mutation in progress; the only shared lock they touch
//! is held for the duration of a pointer copy.

use std::collections::VecDeque;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU8, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, RwLock};

use crate::error::{EngineError, Result};
use crate::geom::{Affine, Rect, Vec2};
use crate::hit;
use crate::model::{kind, BoxElement, Element, ElementList, Stroke};
use crate::storage::{self, Health};

/// Maximum number of undo steps kept per page.
pub const UNDO_LIMIT: usize = 100;
/// Margin added to dirty rectangles so anti-aliased edges are always covered.
pub const DIRTY_MARGIN: f32 = 1.0;

/// Replay dimming window (`NativeEngine.replaySet`).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Replay {
    /// Start of the recording, epoch ms.
    pub start_ms: i64,
    /// End of the recording, epoch ms.
    pub end_ms: i64,
    /// Playback position, epoch ms.
    pub cursor_ms: i64,
}

impl Replay {
    /// True when an element created at `created_ms` has not been "written yet" at the cursor:
    /// it belongs to the recording and lies in `(cursor, end]`.
    #[inline]
    pub fn dims(&self, created_ms: i64) -> bool {
        created_ms >= self.start_ms && created_ms > self.cursor_ms && created_ms <= self.end_ms
    }
}

/// Immutable state of a page as seen by readers.
#[derive(Debug)]
pub struct PageView {
    /// Elements in z-order, bottom first.
    pub elements: ElementList,
    /// Ids of the selected elements, sorted ascending.
    pub selection: Arc<Vec<u64>>,
    /// Active replay window.
    pub replay: Option<Replay>,
}

impl PageView {
    /// True when the element with `id` is selected.
    #[inline]
    pub fn is_selected(&self, id: u64) -> bool {
        !self.selection.is_empty() && self.selection.binary_search(&id).is_ok()
    }

    /// True when the element is dimmed by the replay window.
    #[inline]
    pub fn is_dimmed(&self, element: &Element) -> bool {
        self.replay.is_some_and(|replay| replay.dims(element.created_ms()))
    }

    /// The element with `id`, looked for from the top, where what was just drawn or touched lies.
    pub fn element(&self, id: u64) -> Option<&Element> {
        self.elements.iter().rev().find(|e| e.id() == id).map(Arc::as_ref)
    }

    /// The stroke with `id`, `None` also for a box.
    pub fn stroke(&self, id: u64) -> Option<&Stroke> {
        self.element(id)?.as_stroke()
    }
}

/// Mutable state of a page; only accessible inside [`Page::mutate`].
pub(crate) struct PageState {
    pub elements: ElementList,
    undo: VecDeque<ElementList>,
    redo: Vec<ElementList>,
    pub selection: Arc<Vec<u64>>,
    pub replay: Option<Replay>,
    next_id: u64,
    revision: u64,
    saved_revision: u64,
    /// Changes whenever a history entry is created or history is navigated; lets multi-call
    /// gestures (erasing) detect that their undo step is no longer the current one.
    epoch: u64,
    /// Set while the page file could not be read (see [`Health::is_read_only`]): the content
    /// never changes, so the page is never dirty and never saved.
    pub(crate) read_only: bool,
}

impl PageState {
    /// Hands out a fresh element id. Ids are never reused, not even after undo.
    pub fn alloc_id(&mut self) -> u64 {
        let id = self.next_id;
        self.next_id += 1;
        id
    }

    /// Replaces the content as a new undo step. Ignored on a read-only page.
    pub fn commit(&mut self, elements: ElementList) {
        if self.read_only {
            return;
        }
        let previous = std::mem::replace(&mut self.elements, elements);
        if self.undo.len() == UNDO_LIMIT {
            self.undo.pop_front();
        }
        self.undo.push_back(previous);
        self.redo.clear();
        self.revision += 1;
        self.epoch += 1;
    }

    /// Replaces the content without creating an undo step (continuation of a gesture whose
    /// step already exists). Ignored on a read-only page.
    pub fn amend(&mut self, elements: ElementList) {
        if self.read_only {
            return;
        }
        self.elements = elements;
        self.revision += 1;
    }

    /// See the field documentation.
    pub fn epoch(&self) -> u64 {
        self.epoch
    }

    /// Position of the element with `id` in z-order.
    pub fn index_of(&self, id: u64) -> Option<usize> {
        self.elements.iter().position(|e| e.id() == id)
    }

    /// Replaces the selection and returns the area of the elements whose selection state changed.
    pub fn set_selection(&mut self, mut ids: Vec<u64>) -> Rect {
        ids.sort_unstable();
        ids.dedup();
        let old = std::mem::replace(&mut self.selection, Arc::new(ids));
        if *old == *self.selection {
            return Rect::EMPTY;
        }
        let mut dirty = Rect::EMPTY;
        for element in &self.elements {
            let id = element.id();
            if old.binary_search(&id).is_ok() != self.selection.binary_search(&id).is_ok() {
                dirty.extend(&element.bounds());
            }
        }
        dirty.inflate(DIRTY_MARGIN)
    }

    /// Drops selected ids that no longer exist.
    pub fn prune_selection(&mut self) {
        if self.selection.is_empty() {
            return;
        }
        let alive: Vec<u64> =
            self.elements.iter().map(|e| e.id()).filter(|id| self.selection.binary_search(id).is_ok()).collect();
        if alive.len() != self.selection.len() {
            let mut alive = alive;
            alive.sort_unstable();
            self.selection = Arc::new(alive);
        }
    }

    /// True when the element with `id` is selected.
    pub fn is_selected(&self, id: u64) -> bool {
        self.selection.binary_search(&id).is_ok()
    }
}

/// A page of a document, shared between the page handle and running sessions.
pub struct Page {
    path: PathBuf,
    state: Mutex<PageState>,
    view: RwLock<Arc<PageView>>,
    save_lock: Mutex<()>,
    /// A [`Health`] as `u8`; only [`Page::reset_damaged`] changes it after opening.
    health: AtomicU8,
    /// Set once leftovers of interrupted saves were removed (first successful save).
    swept: AtomicBool,
}

/// Locks a mutex, recovering the data if a panicking thread poisoned it. Page state is only
/// ever replaced by complete snapshots, so it is consistent even after a panic.
pub(crate) fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
}

/// Area in which two element lists render differently.
fn diff_bounds(old: &ElementList, new: &ElementList) -> Rect {
    let same = |a: &Arc<Element>, b: &Arc<Element>| Arc::ptr_eq(a, b);
    let prefix = old.iter().zip(new.iter()).take_while(|(a, b)| same(a, b)).count();
    let old_mid = old.len() - prefix;
    let new_mid = new.len() - prefix;
    let suffix = old.iter().rev().zip(new.iter().rev()).take(old_mid.min(new_mid)).take_while(|(a, b)| same(a, b)).count();
    let old_range: Vec<&Arc<Element>> = old.iter().skip(prefix).take(old_mid - suffix).collect();
    let new_range: Vec<&Arc<Element>> = new.iter().skip(prefix).take(new_mid - suffix).collect();

    // Elements present on both sides in the same relative order did not change; everything
    // else (added, removed, replaced, reordered) is dirty.
    let key = |e: &&Arc<Element>| Arc::as_ptr(e) as usize;
    let old_keys: std::collections::HashSet<usize> = old_range.iter().map(key).collect();
    let new_keys: std::collections::HashSet<usize> = new_range.iter().map(key).collect();
    let common_old: Vec<usize> = old_range.iter().map(key).filter(|k| new_keys.contains(k)).collect();
    let common_new: Vec<usize> = new_range.iter().map(key).filter(|k| old_keys.contains(k)).collect();
    let reordered = common_old != common_new;

    let mut dirty = Rect::EMPTY;
    for element in old_range.iter().filter(|e| reordered || !new_keys.contains(&key(e))) {
        dirty.extend(&element.bounds());
    }
    for element in new_range.iter().filter(|e| reordered || !old_keys.contains(&key(e))) {
        dirty.extend(&element.bounds());
    }
    dirty.inflate(DIRTY_MARGIN)
}

impl Page {
    /// Opens the page stored at `path`; a missing file yields an empty page. A damaged page
    /// file never makes this fail: the page is restored from its previous generation or opens
    /// read-only, see [`storage::open`] and [`Page::health`].
    pub fn open(path: &Path) -> Result<Arc<Page>> {
        let storage::Opened { data, health } = storage::open(path)?;
        let state = PageState {
            elements: data.elements,
            undo: VecDeque::new(),
            redo: Vec::new(),
            selection: Arc::new(Vec::new()),
            replay: None,
            next_id: data.next_id,
            revision: 0,
            saved_revision: 0,
            epoch: 0,
            read_only: health.is_read_only(),
        };
        let view = Arc::new(PageView { elements: state.elements.clone(), selection: state.selection.clone(), replay: None });
        Ok(Arc::new(Page {
            path: path.to_owned(),
            state: Mutex::new(state),
            view: RwLock::new(view),
            save_lock: Mutex::new(()),
            health: AtomicU8::new(health as u8),
            swept: AtomicBool::new(false),
        }))
    }

    /// What opening the page file found, see [`Health`].
    pub fn health(&self) -> Health {
        match self.health.load(Ordering::Relaxed) {
            1 => Health::Restored,
            2 => Health::Damaged,
            3 => Health::Newer,
            _ => Health::Ok,
        }
    }

    /// True when the page file could not be read: every mutation is ignored and [`Page::save`]
    /// writes nothing, so whatever is on disk stays available for a repair.
    pub fn is_read_only(&self) -> bool {
        self.health().is_read_only()
    }

    /// Fails with [`EngineError::ReadOnly`] on a read-only page (for entry points that start
    /// user input, so the caller learns that nothing will be recorded).
    pub fn ensure_writable(&self) -> Result<()> {
        if self.is_read_only() {
            return Err(EngineError::ReadOnly);
        }
        Ok(())
    }

    /// The user gave up on a damaged page: renames its unreadable files to `…damaged-<time>`
    /// (they are kept) and makes the page an empty writable one. Returns false when the page is
    /// not in the [`Health::Damaged`] state; a page with a newer format version stays read-only.
    pub fn reset_damaged(&self) -> Result<bool> {
        let _saving = lock(&self.save_lock);
        if self.health() != Health::Damaged {
            return Ok(false);
        }
        storage::set_aside_damaged(&self.path)?;
        self.mutate(|state| state.read_only = false);
        self.health.store(Health::Ok as u8, Ordering::Relaxed);
        Ok(true)
    }

    /// File the page is stored in.
    pub fn path(&self) -> &Path {
        &self.path
    }

    /// The current immutable view. Never blocks on a mutation.
    pub fn view(&self) -> Arc<PageView> {
        self.view.read().unwrap_or_else(|poisoned| poisoned.into_inner()).clone()
    }

    /// Runs a mutation under the page lock and publishes the resulting view.
    pub(crate) fn mutate<R>(&self, f: impl FnOnce(&mut PageState) -> R) -> R {
        let mut state = lock(&self.state);
        let result = f(&mut state);
        let view = Arc::new(PageView {
            elements: state.elements.clone(),
            selection: state.selection.clone(),
            replay: state.replay,
        });
        *self.view.write().unwrap_or_else(|poisoned| poisoned.into_inner()) = view;
        result
    }

    // -----------------------------------------------------------------------------------------
    // Persistence and queries
    // -----------------------------------------------------------------------------------------

    /// Writes the page atomically when it has unsaved changes, keeping the file it replaces as
    /// the previous generation ([`storage::save`]). Returns whether a file was written. A
    /// read-only page is never written.
    pub fn save(&self) -> Result<bool> {
        let _saving = lock(&self.save_lock);
        let (elements, next_id, revision) = {
            let state = lock(&self.state);
            if state.read_only || state.revision == state.saved_revision {
                return Ok(false);
            }
            (state.elements.clone(), state.next_id, state.revision)
        };
        // Encoding and I/O happen outside the page lock so input is never blocked by a save.
        let sweep = !self.swept.load(Ordering::Relaxed);
        storage::save(&self.path, &storage::encode(&elements, next_id), sweep)?;
        self.swept.store(true, Ordering::Relaxed);
        lock(&self.state).saved_revision = revision;
        Ok(true)
    }

    /// True when there are unsaved changes.
    pub fn is_dirty(&self) -> bool {
        let state = lock(&self.state);
        state.revision != state.saved_revision
    }

    /// Monotonic content revision.
    pub fn revision(&self) -> u64 {
        lock(&self.state).revision
    }

    /// Number of elements matching `kind_mask`.
    pub fn element_count(&self, kind_mask: u32) -> usize {
        self.view().elements.iter().filter(|e| e.kind_bit() & kind_mask != 0).count()
    }

    /// Number of elements of any kind created at or after `since_ms` (epoch ms).
    pub fn ink_since(&self, since_ms: i64) -> usize {
        self.view().elements.iter().filter(|e| e.created_ms() >= since_ms).count()
    }

    /// Bounding box of all content, `None` for an empty page.
    pub fn content_bounds(&self) -> Option<Rect> {
        let bounds = self.view().elements.iter().fold(Rect::EMPTY, |acc, e| acc.union(&e.bounds()));
        (!bounds.is_empty()).then_some(bounds)
    }

    // -----------------------------------------------------------------------------------------
    // Elements
    // -----------------------------------------------------------------------------------------

    /// Adds a finished stroke on top of the page. `build` receives the new id and returns the
    /// stroke. Returns the id and the dirty area (0 and nothing on a read-only page).
    pub fn add_stroke(&self, build: impl FnOnce(u64) -> Stroke) -> (u64, Rect) {
        self.mutate(|state| {
            if state.read_only {
                return (0, Rect::EMPTY);
            }
            let id = state.alloc_id();
            let stroke = build(id);
            let dirty = stroke.bounds().inflate(DIRTY_MARGIN);
            let mut elements = state.elements.clone();
            elements.push_back(Arc::new(Element::Stroke(stroke)));
            state.commit(elements);
            (id, dirty)
        })
    }

    /// Adds an image or text box on top of the page and returns its id (0 on a read-only page,
    /// where nothing is added).
    pub fn add_box(&self, kind_bit: u32, matrix: Affine, w: f32, h: f32, payload: String, created_ms: i64) -> Result<u64> {
        if kind_bit != kind::IMAGE && kind_bit != kind::TEXT {
            return Err(EngineError::arg(format!("element kind {kind_bit} is not a box kind")));
        }
        if !(matrix.is_finite() && w.is_finite() && h.is_finite()) {
            return Err(EngineError::arg("non-finite box geometry"));
        }
        Ok(self.mutate(|state| {
            if state.read_only {
                return 0;
            }
            let id = state.alloc_id();
            let mut elements = state.elements.clone();
            elements.push_back(Arc::new(Element::Box(BoxElement { id, kind: kind_bit, matrix, w, h, payload, created_ms })));
            state.commit(elements);
            id
        }))
    }

    /// Replaces the box with `id` by `change(box)`. Returns false when there is no such box or
    /// nothing changed.
    fn update_box(&self, id: u64, change: impl FnOnce(&BoxElement) -> BoxElement) -> bool {
        self.mutate(|state| {
            let Some(index) = state.index_of(id) else {
                return false;
            };
            let Some(old) = state.elements[index].as_box() else {
                return false;
            };
            let new = change(old);
            if new == *old {
                return false;
            }
            let mut elements = state.elements.clone();
            elements.set(index, Arc::new(Element::Box(new)));
            state.commit(elements);
            true
        })
    }

    /// Replaces the payload of a box element.
    pub fn set_box_payload(&self, id: u64, payload: String) -> bool {
        self.update_box(id, |old| BoxElement { payload, ..old.clone() })
    }

    /// Changes the local box and optionally the placement of a box element.
    pub fn set_box_geometry(&self, id: u64, w: f32, h: f32, matrix: Option<Affine>) -> Result<bool> {
        if !(w.is_finite() && h.is_finite() && matrix.is_none_or(|m| m.is_finite())) {
            return Err(EngineError::arg("non-finite box geometry"));
        }
        Ok(self.update_box(id, |old| BoxElement { w, h, matrix: matrix.unwrap_or(old.matrix), ..old.clone() }))
    }

    /// Removes the element with `id`. Returns the dirty area, empty when there was none.
    pub fn remove_element(&self, id: u64) -> Rect {
        self.mutate(|state| {
            let Some(index) = state.index_of(id) else {
                return Rect::EMPTY;
            };
            let mut elements = state.elements.clone();
            let removed = elements.remove(index);
            state.commit(elements);
            state.prune_selection();
            removed.bounds().inflate(DIRTY_MARGIN)
        })
    }

    /// Id of the top-most element of `kind_mask` at `p`, or 0.
    pub fn hit(&self, p: Vec2, tolerance: f32, kind_mask: u32) -> u64 {
        hit::top_most(&self.view().elements, p, tolerance, kind_mask).map_or(0, |e| e.id())
    }

    /// Creation time of the element with `id`, or 0 when unknown.
    pub fn element_time(&self, id: u64) -> i64 {
        self.view().element(id).map_or(0, Element::created_ms)
    }

    /// Box elements matching `kind_mask` as the JSON documented at `NativeEngine.elementsJson`.
    pub fn elements_json(&self, kind_mask: u32) -> String {
        let view = self.view();
        let mut out = String::from("[");
        for element in &view.elements {
            let Some(b) = element.as_box() else {
                continue;
            };
            if b.kind & kind_mask == 0 {
                continue;
            }
            if out.len() > 1 {
                out.push(',');
            }
            out.push_str(&format!("{{\"id\":{},\"kind\":{},\"m\":[", b.id, b.kind));
            for (i, v) in b.matrix.to_array().iter().enumerate() {
                if i > 0 {
                    out.push(',');
                }
                push_json_number(&mut out, *v);
            }
            out.push_str("],\"w\":");
            push_json_number(&mut out, b.w);
            out.push_str(",\"h\":");
            push_json_number(&mut out, b.h);
            out.push_str(",\"payload\":");
            push_json_string(&mut out, &b.payload);
            out.push_str(&format!(
                ",\"t\":{},\"sel\":{},\"dim\":{}}}",
                b.created_ms,
                view.is_selected(b.id),
                view.is_dimmed(element)
            ));
        }
        out.push(']');
        out
    }

    // -----------------------------------------------------------------------------------------
    // History
    // -----------------------------------------------------------------------------------------

    /// Reverts the latest undo step. Returns the dirty area, or `None` when there is no step.
    pub fn undo(&self) -> Option<Rect> {
        self.mutate(|state| {
            let previous = state.undo.pop_back()?;
            let current = std::mem::replace(&mut state.elements, previous);
            let mut dirty = diff_bounds(&current, &state.elements);
            state.redo.push(current);
            Self::after_history_jump(state, &mut dirty);
            Some(dirty)
        })
    }

    /// Re-applies the latest undone step. Returns the dirty area, or `None` when there is none.
    pub fn redo(&self) -> Option<Rect> {
        self.mutate(|state| {
            let next = state.redo.pop()?;
            let current = std::mem::replace(&mut state.elements, next);
            let mut dirty = diff_bounds(&current, &state.elements);
            state.undo.push_back(current);
            Self::after_history_jump(state, &mut dirty);
            Some(dirty)
        })
    }

    fn after_history_jump(state: &mut PageState, dirty: &mut Rect) {
        state.revision += 1;
        state.epoch += 1;
        // The selection is not part of the history; it is dropped so it cannot refer to
        // elements that no longer exist.
        dirty.extend(&state.set_selection(Vec::new()));
    }

    /// True when [`Page::undo`] would do something.
    pub fn can_undo(&self) -> bool {
        !lock(&self.state).undo.is_empty()
    }

    /// True when [`Page::redo`] would do something.
    pub fn can_redo(&self) -> bool {
        !lock(&self.state).redo.is_empty()
    }

    // -----------------------------------------------------------------------------------------
    // Replay
    // -----------------------------------------------------------------------------------------

    /// Sets or clears the replay window. Returns the area of the elements whose dim state changed.
    pub fn set_replay(&self, replay: Option<Replay>) -> Rect {
        self.mutate(|state| {
            let old = std::mem::replace(&mut state.replay, replay);
            if old == replay {
                return Rect::EMPTY;
            }
            let dims = |window: &Option<Replay>, t: i64| window.is_some_and(|w| w.dims(t));
            let mut dirty = Rect::EMPTY;
            for element in &state.elements {
                let t = element.created_ms();
                if dims(&old, t) != dims(&replay, t) {
                    dirty.extend(&element.bounds());
                }
            }
            dirty.inflate(DIRTY_MARGIN)
        })
    }
}

fn push_json_number(out: &mut String, v: f32) {
    if v.is_finite() {
        out.push_str(&format!("{v:?}"));
    } else {
        out.push_str("0.0");
    }
}

fn push_json_string(out: &mut String, s: &str) {
    out.push('"');
    for ch in s.chars() {
        match ch {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 || c == '\u{2028}' || c == '\u{2029}' => {
                out.push_str(&format!("\\u{:04x}", c as u32));
            }
            c => out.push(c),
        }
    }
    out.push('"');
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::Brush;
    use crate::testutil::{open_page, wavy_stroke};

    fn add(page: &Page, x: f32, y: f32) -> (u64, Rect) {
        page.add_stroke(|id| Stroke::new(wavy_stroke(id, Brush::Ballpoint, x, y, 1.0)))
    }

    #[test]
    fn save_load_and_dirty_tracking() {
        let p = open_page("page-save");
        assert!(!p.is_dirty());
        assert!(!p.save().expect("save"), "a clean page writes nothing");
        assert!(!p.path().exists());
        let (id, dirty) = add(&p, 10.0, 10.0);
        assert_eq!(id, 1);
        assert!(!dirty.is_empty());
        assert!(p.is_dirty());
        assert_eq!(p.revision(), 1);
        assert!(p.save().expect("save"));
        assert!(!p.is_dirty());
        assert!(!p.save().expect("save"));

        let reopened = Page::open(p.path()).expect("reopen");
        assert_eq!(reopened.element_count(kind::ALL), 1);
        assert_eq!(reopened.content_bounds(), p.content_bounds());
        // Ids continue after the stored ones.
        assert_eq!(add(&reopened, 0.0, 0.0).0, 2);
    }

    #[test]
    fn undo_redo_restores_snapshots_and_never_reuses_ids() {
        let p = open_page("page-undo");
        assert!(!p.can_undo() && p.undo().is_none() && p.redo().is_none());
        let (a, dirty_a) = add(&p, 10.0, 10.0);
        let (b, _) = add(&p, 200.0, 300.0);
        assert_eq!(p.element_count(kind::STROKE), 2);

        let dirty = p.undo().expect("undo");
        assert_eq!(p.element_count(kind::STROKE), 1);
        assert!(p.can_redo());
        // Only the removed stroke is dirty, not the untouched first one.
        assert!(!dirty.intersects(&dirty_a), "{dirty:?} vs {dirty_a:?}");
        p.undo().expect("undo");
        assert_eq!(p.element_count(kind::ALL), 0);
        assert!(!p.can_undo());
        p.redo().expect("redo");
        p.redo().expect("redo");
        assert_eq!(p.element_count(kind::STROKE), 2);
        assert!(!p.can_redo());

        p.undo().expect("undo");
        let (c, _) = add(&p, 50.0, 50.0);
        assert!(c > b && b > a, "ids are monotonic: {a} {b} {c}");
        assert!(!p.can_redo(), "a new edit clears the redo stack");
        assert_eq!(p.revision(), 8);
    }

    #[test]
    fn undo_history_is_capped() {
        let p = open_page("page-undo-cap");
        for i in 0..UNDO_LIMIT + 20 {
            add(&p, i as f32, 0.0);
        }
        let mut steps = 0;
        while p.undo().is_some() {
            steps += 1;
        }
        assert_eq!(steps, UNDO_LIMIT);
        assert_eq!(p.element_count(kind::ALL), 20);
    }

    #[test]
    fn box_elements_and_json() {
        let p = open_page("page-box");
        assert!(p.add_box(kind::STROKE, Affine::IDENTITY, 1.0, 1.0, String::new(), 0).is_err());
        let m = Affine { a: 1.0, b: 0.0, c: 0.0, d: 1.0, tx: 30.0, ty: 40.0 };
        let image = p.add_box(kind::IMAGE, m, 120.0, 80.0, "{\"asset\":\"a\\\"b.png\"}".into(), 1_700_000_000_000).expect("add");
        let text = p.add_box(kind::TEXT, m, 50.0, 20.0, "line1\nline2\ttab \u{1}".into(), 5).expect("add");
        assert_eq!(p.element_count(kind::IMAGE), 1);
        assert_eq!(
            p.elements_json(kind::IMAGE),
            "[{\"id\":1,\"kind\":4,\"m\":[1.0,0.0,0.0,1.0,30.0,40.0],\"w\":120.0,\"h\":80.0,\
             \"payload\":\"{\\\"asset\\\":\\\"a\\\\\\\"b.png\\\"}\",\"t\":1700000000000,\"sel\":false,\"dim\":false}]"
        );
        assert!(p.elements_json(kind::TEXT).contains("\"payload\":\"line1\\nline2\\ttab \\u0001\""));
        assert_eq!(p.elements_json(kind::STROKE), "[]");

        assert!(p.set_box_payload(text, "new".into()));
        assert!(!p.set_box_payload(text, "new".into()), "unchanged payload is not a change");
        assert!(!p.set_box_payload(999, "x".into()));
        assert!(p.set_box_geometry(image, 60.0, 40.0, None).expect("finite"));
        assert!(p.set_box_geometry(image, 60.0, 40.0, Some(Affine::translation(1.0, 2.0))).expect("finite"));
        assert!(p.set_box_geometry(image, f32::NAN, 40.0, None).is_err());
        assert_eq!(p.hit(Vec2 { x: 30.0, y: 20.0 }, 0.0, kind::ALL), image);
        assert_eq!(p.hit(Vec2 { x: 500.0, y: 500.0 }, 2.0, kind::ALL), 0);
        assert_eq!(p.element_time(image), 1_700_000_000_000);
        assert_eq!(p.element_time(12345), 0);

        p.set_replay(Some(Replay { start_ms: 0, end_ms: 10, cursor_ms: 2 }));
        assert!(p.elements_json(kind::TEXT).contains("\"dim\":true"));
        assert!(p.elements_json(kind::IMAGE).contains("\"dim\":false"));

        let dirty = p.remove_element(image);
        assert!(!dirty.is_empty());
        assert!(p.remove_element(image).is_empty());
        assert_eq!(p.element_count(kind::IMAGE), 0);
        p.undo().expect("undo remove");
        assert_eq!(p.element_count(kind::IMAGE), 1);
    }

    #[test]
    fn ink_since_counts_by_creation_time() {
        let p = open_page("page-since");
        assert_eq!(p.ink_since(i64::MIN), 0, "empty page");
        for created_ms in [100, 300, 200, 300] {
            p.add_stroke(|id| Stroke::new(crate::model::StrokeData { created_ms, ..wavy_stroke(id, Brush::Highlighter, 0.0, 0.0, 1.0) }));
        }
        let text = p.add_box(kind::TEXT, Affine::IDENTITY, 9.0, 9.0, String::new(), 250).expect("add");
        let counts = [i64::MIN, 100, 101, 250, 300, 301, i64::MAX].map(|since| p.ink_since(since));
        assert_eq!(counts, [5, 5, 4, 3, 2, 0, 0]);
        // Editing an old element does not make it new, removing one takes it out.
        assert!(p.set_box_payload(text, "later".into()));
        assert_eq!(p.ink_since(250), 3);
        p.remove_element(text);
        assert_eq!(p.ink_since(250), 2);
        p.undo().expect("undo");
        assert_eq!(p.ink_since(250), 3);
    }

    #[test]
    fn replay_dirty_covers_exactly_the_changed_elements() {
        let p = open_page("page-replay");
        let mut bounds = Vec::new();
        for i in 0..4 {
            let (_, b) = p.add_stroke(|id| {
                let mut data = wavy_stroke(id, Brush::Ballpoint, 100.0 * i as f32, 10.0, 1.0);
                data.created_ms = 1000 + 100 * i64::from(i);
                Stroke::new(data)
            });
            bounds.push(b);
        }
        // Window covers strokes 1..=3 (created 1100, 1200, 1300); cursor before all of them.
        let dirty = p.set_replay(Some(Replay { start_ms: 1050, end_ms: 1300, cursor_ms: 1050 }));
        assert!(!dirty.intersects(&bounds[0]) && dirty.intersects(&bounds[1]) && dirty.intersects(&bounds[3]));
        // Moving the cursor past stroke 1 only changes stroke 1.
        let dirty = p.set_replay(Some(Replay { start_ms: 1050, end_ms: 1300, cursor_ms: 1150 }));
        assert!(dirty.intersects(&bounds[1]) && !dirty.intersects(&bounds[2]) && !dirty.intersects(&bounds[0]));
        assert!(p.set_replay(Some(Replay { start_ms: 1050, end_ms: 1300, cursor_ms: 1150 })).is_empty());
        let view = p.view();
        let dimmed: Vec<bool> = view.elements.iter().map(|e| view.is_dimmed(e)).collect();
        assert_eq!(dimmed, [false, false, true, true]);
        // Clearing restores strokes 2 and 3.
        let dirty = p.set_replay(None);
        assert!(dirty.intersects(&bounds[2]) && dirty.intersects(&bounds[3]) && !dirty.intersects(&bounds[1]));
        assert!(p.set_replay(None).is_empty());
    }

    #[test]
    fn readers_see_consistent_snapshots_during_mutation() {
        let p = open_page("page-threads");
        let writer = {
            let p = p.clone();
            std::thread::spawn(move || {
                for i in 0..200 {
                    add(&p, i as f32, 0.0);
                    if i % 3 == 0 {
                        p.undo();
                    }
                }
            })
        };
        let readers: Vec<_> = (0..3)
            .map(|_| {
                let p = p.clone();
                std::thread::spawn(move || {
                    for _ in 0..2000 {
                        let view = p.view();
                        let ids: Vec<u64> = view.elements.iter().map(|e| e.id()).collect();
                        assert!(ids.windows(2).all(|w| w[0] < w[1]), "z-order of appended strokes is by id");
                    }
                })
            })
            .collect();
        writer.join().expect("writer");
        for reader in readers {
            reader.join().expect("reader");
        }
    }
}
