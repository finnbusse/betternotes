//! A page: element snapshots, history, selection and replay state.
//!
//! Concurrency model: all mutations of a page run under one mutex ([`Page::mutate`]) and finish
//! by publishing an immutable [`PageView`]. Readers (rendering, export, queries) clone the
//! published `Arc` and never wait for a mutation in progress; the only shared lock they touch
//! is held for the duration of a pointer copy.

use std::collections::{HashMap, HashSet, VecDeque};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicU8, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, RwLock};

use crate::disk::{Disk, RealDisk};
use crate::error::{EngineError, Result};
use crate::geom::{Affine, Rect, Vec2};
use crate::hit;
use crate::journal::{self, Content, Draft, FilePrint, PageLog};
use crate::model::{kind, BoxElement, Element, ElementList, Stroke};
use crate::plot::Knobs;
use crate::storage::{self, Health, Recovery};

/// Maximum number of undo steps kept per page.
pub const UNDO_LIMIT: usize = 100;
/// How often something may go from a page between two saves until pages before that are forgotten
/// ([`Page::save_erased`]); the first of them never is.
const FULLER_LIMIT: usize = 32;
/// About a word, in [`amount`]s.
const ERASED: usize = 300;
/// Margin added to dirty rectangles so anti-aliased edges are always covered.
pub const DIRTY_MARGIN: f32 = 1.0;
/// How many views a page remembers, the current one included ([`Page::view_with`]). They share
/// almost everything with each other and with the undo steps.
const VIEWS_KEPT: usize = 128;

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
    /// Tells this view from every other one of any page since the program started; never 0.
    pub id: u64,
    /// The `id` of the first of the views that show the same box elements in the same state as
    /// this one and have the same plot lifted: as long as it stays, nothing but ink has changed.
    pub boxes: u64,
    /// Elements in z-order, bottom first.
    pub elements: ElementList,
    /// Ids of the selected elements, sorted ascending.
    pub selection: Arc<Vec<u64>>,
    /// Ids of the strokes of the plot that is open for a change, sorted ascending: they are on the
    /// page, but a tile can leave them out ([`Page::lift_plot`]). Some may be gone already.
    pub lifted: Arc<Vec<u64>>,
    /// Active replay window.
    pub replay: Option<Replay>,
    /// The sliders of its plots, shared by all views that show the same elements.
    pub(crate) knobs: Knobs,
}

impl PageView {
    fn next_id() -> u64 {
        static NEXT: AtomicU64 = AtomicU64::new(1);
        NEXT.fetch_add(1, Ordering::Relaxed)
    }

    /// True when the element with `id` is selected.
    #[inline]
    pub fn is_selected(&self, id: u64) -> bool {
        !self.selection.is_empty() && self.selection.binary_search(&id).is_ok()
    }

    /// True when the stroke with `id` belongs to the plot that is open for a change.
    #[inline]
    pub fn is_lifted(&self, id: u64) -> bool {
        !self.lifted.is_empty() && self.lifted.binary_search(&id).is_ok()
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
    /// Set by a mutation that added, changed and removed nothing but strokes.
    pub only_ink: bool,
    pub selection: Arc<Vec<u64>>,
    /// Strokes that are being changed elsewhere, see [`PageView::lifted`].
    pub lifted: Arc<Vec<u64>>,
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
    /// Text in open text boxes, see [`Page::set_draft`].
    drafts: Arc<Vec<Draft>>,
    /// While content moves to another page: what may be on the disk of this one until its turn
    /// comes, then what comes next, each with its revision. See [`Page::move_begin`].
    moves: VecDeque<(Content, u64)>,
    moving: bool,
    /// The page each time before something went from it, with its revision, since it was written to
    /// its file. See [`Page::save_erased`].
    fuller: VecDeque<(Content, u64)>,
    /// Something was added since the last of `fuller`.
    grown: bool,
}

/// Puts `ids` in the place of the `marked` ones and returns the area of the elements that are in only
/// one of both.
fn exchange(marked: &mut Arc<Vec<u64>>, mut ids: Vec<u64>, elements: &ElementList) -> Rect {
    ids.sort_unstable();
    ids.dedup();
    let old = std::mem::replace(marked, Arc::new(ids));
    if old == *marked {
        return Rect::EMPTY;
    }
    let mut dirty = Rect::EMPTY;
    for element in elements {
        let id = element.id();
        if old.binary_search(&id).is_ok() != marked.binary_search(&id).is_ok() {
            dirty.extend(&element.bounds());
        }
    }
    dirty.inflate(DIRTY_MARGIN)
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
        self.replaced(&previous);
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
        let previous = std::mem::replace(&mut self.elements, elements);
        self.replaced(&previous);
        self.revision += 1;
    }

    /// The elements were `previous` until now, at the present revision.
    fn replaced(&mut self, previous: &ElementList) {
        let last = previous.len().wrapping_sub(1);
        // What comes on top of the page leaves the one that was the last in its place.
        if previous.is_empty() || self.elements.get(last).is_some_and(|e| Arc::ptr_eq(e, &previous[last])) {
            self.grown = true;
        } else if std::mem::take(&mut self.grown) && self.revision != self.saved_revision {
            if self.fuller.len() == FULLER_LIMIT {
                // Not the first: most of what went later is on it, too.
                self.fuller.remove(1);
            }
            self.fuller.push_back((Content { elements: previous.clone(), ..self.content() }, self.revision));
        }
    }

    /// The page file has the page as it was at `revision`.
    fn saved(&mut self, revision: u64) {
        self.saved_revision = self.saved_revision.max(revision);
        let saved = self.saved_revision;
        self.fuller.retain(|(_, revision)| *revision > saved);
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
    pub fn set_selection(&mut self, ids: Vec<u64>) -> Rect {
        exchange(&mut self.selection, ids, &self.elements)
    }

    /// Replaces the lifted strokes ([`PageView::lifted`]) and returns the area of those that changed
    /// between lifted and not.
    pub fn set_lifted(&mut self, ids: Vec<u64>) -> Rect {
        exchange(&mut self.lifted, ids, &self.elements)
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

    /// The text box `id` got its final text or went away.
    fn drop_draft(&mut self, id: u64) {
        if self.drafts.iter().any(|draft| draft.id == id) {
            self.drafts = Arc::new(self.drafts.iter().filter(|draft| draft.id != id).cloned().collect());
        }
    }

    /// The elements, those boxes of which `wanted` says so with the text that is being typed into
    /// them. A box that was just emptied keeps what it had: nobody has left it yet.
    fn with_open_text(&self, wanted: impl Fn(u64) -> bool) -> ElementList {
        let typed = |draft: &&Draft| wanted(draft.id) && !draft.payload.is_empty();
        let drafts = self.drafts.iter().filter(typed).cloned().collect();
        journal::settle_drafts(Content { drafts: Arc::new(drafts), ..self.content() }).elements
    }

    /// The boxes of which `going` says so are about to leave the page. The text being typed into
    /// them counts as typed: undo brings the box back with it, and no draft is left behind that
    /// would change the box when the page is opened again.
    pub fn close_text(&mut self, going: impl Fn(u64) -> bool) {
        if self.drafts.iter().any(|draft| going(draft.id)) {
            self.elements = self.with_open_text(&going);
            self.drafts = Arc::new(self.drafts.iter().filter(|draft| !going(draft.id)).cloned().collect());
        }
    }

    /// What must not get lost.
    fn content(&self) -> Content {
        Content { elements: self.elements.clone(), next_id: self.next_id, drafts: self.drafts.clone() }
    }

    /// What may be written to the disk now, with its revision.
    fn for_disk(&self) -> (Content, u64) {
        self.moves.front().cloned().unwrap_or_else(|| (self.content(), self.revision))
    }
}

/// A page of a document, shared between the page handle and running sessions.
pub struct Page {
    path: PathBuf,
    disk: Arc<dyn Disk>,
    state: Mutex<PageState>,
    /// The latest views, the current one last (there always is one).
    views: RwLock<VecDeque<Arc<PageView>>>,
    save_lock: Mutex<()>,
    /// What is on disk beside the page file. Locked before `state`, never after it, and never
    /// touched by input.
    log: Mutex<PageLog>,
    recovery: Recovery,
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

/// The elements in which two lists differ: added, removed, replaced or, when the common ones are
/// not in the same order, everything between the first and the last difference.
pub(crate) fn difference<'a>(old: &[&'a Arc<Element>], new: &[&'a Arc<Element>]) -> Vec<&'a Element> {
    let same = |(a, b): &(&&Arc<Element>, &&Arc<Element>)| Arc::ptr_eq(a, b);
    let prefix = old.iter().zip(new).take_while(same).count();
    let (old, new) = (&old[prefix..], &new[prefix..]);
    let suffix = old.iter().rev().zip(new.iter().rev()).take_while(same).count();
    let (old, new) = (&old[..old.len() - suffix], &new[..new.len() - suffix]);

    // Elements present on both sides in the same relative order did not change.
    let key = |e: &&Arc<Element>| Arc::as_ptr(e) as usize;
    let old_keys: std::collections::HashSet<usize> = old.iter().map(key).collect();
    let new_keys: std::collections::HashSet<usize> = new.iter().map(key).collect();
    let common_old = old.iter().map(key).filter(|k| new_keys.contains(k));
    let common_new = new.iter().map(key).filter(|k| old_keys.contains(k));
    let reordered = !common_old.eq(common_new);

    let gone = old.iter().filter(|e| reordered || !new_keys.contains(&key(e)));
    let come = new.iter().filter(|e| reordered || !old_keys.contains(&key(e)));
    gone.chain(come).copied().map(Arc::as_ref).collect()
}

/// Area in which two element lists render differently.
fn diff_bounds(old: &ElementList, new: &ElementList) -> Rect {
    let (old, new): (Vec<_>, Vec<_>) = (old.iter().collect(), new.iter().collect());
    difference(&old, &new).iter().fold(Rect::EMPTY, |dirty, e| dirty.union(&e.bounds())).inflate(DIRTY_MARGIN)
}

/// How much there is to an element: the samples of a stroke, the payload of a box.
fn amount(element: &Element) -> usize {
    match element {
        Element::Stroke(stroke) => stroke.samples.len(),
        Element::Box(b) => b.payload.len(),
    }
}

fn amounts(elements: &ElementList) -> HashMap<u64, usize> {
    elements.iter().map(|e| (e.id(), amount(e))).collect()
}

impl Page {
    /// Opens the page stored at `path`; a missing file yields an empty page. A damaged page
    /// file never makes this fail: the page is restored from its previous generation or opens
    /// read-only, see [`Page::health`]. What was finished after the last save comes back from the
    /// log of the page ([`crate::journal`], [`Page::recovery`]); the page is dirty then.
    pub fn open(path: &Path) -> Result<Arc<Page>> {
        Page::open_on(RealDisk::shared(), path)
    }

    pub(crate) fn open_on(disk: Arc<dyn Disk>, path: &Path) -> Result<Arc<Page>> {
        let storage::Opened { content, health, file, print, recovery, log_left, log_foreign } = storage::open_on(&*disk, path)?;
        let state = PageState {
            elements: content.elements,
            undo: VecDeque::new(),
            redo: Vec::new(),
            only_ink: false,
            selection: Arc::new(Vec::new()),
            lifted: Arc::default(),
            replay: None,
            next_id: content.next_id,
            revision: u64::from(recovery.recovered),
            saved_revision: 0,
            epoch: 0,
            read_only: health.is_read_only(),
            drafts: Arc::default(),
            moves: VecDeque::new(),
            moving: false,
            fuller: VecDeque::new(),
            grown: true,
        };
        let id = PageView::next_id();
        let view = Arc::new(PageView {
            id,
            boxes: id,
            elements: state.elements.clone(),
            selection: state.selection.clone(),
            lifted: state.lifted.clone(),
            replay: None,
            knobs: Knobs::default(),
        });
        Ok(Arc::new(Page {
            path: path.to_owned(),
            log: Mutex::new(PageLog::new(disk.clone(), path, print, file, log_left, log_foreign)),
            disk,
            state: Mutex::new(state),
            views: RwLock::new(VecDeque::from([view])),
            save_lock: Mutex::new(()),
            recovery,
            health: AtomicU8::new(health as u8),
            swept: AtomicBool::new(false),
        }))
    }

    /// What the log of the page did for its content when the page was opened.
    pub fn recovery(&self) -> Recovery {
        self.recovery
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
        storage::set_aside_damaged(&*self.disk, &self.path)?;
        self.mutate(|state| state.read_only = false);
        self.health.store(Health::Ok as u8, Ordering::Relaxed);
        Ok(true)
    }

    /// Makes what is in the page file at `path` (an earlier state of this page) the content of
    /// this page, as one undo step like any other change. The file is only read. Returns the
    /// changed area. Fails, changing nothing, when the file is missing or cannot be read whole,
    /// or when this page is read-only.
    pub fn take_over(&self, path: &Path) -> Result<Rect> {
        self.ensure_writable()?;
        let data = storage::load_existing(path)?;
        Ok(self.mutate(|state| {
            // Ids stay unique across everything this page ever held (undo leads back there).
            state.next_id = state.next_id.max(data.next_id);
            let before = state.elements.clone();
            state.commit(data.elements);
            let mut dirty = diff_bounds(&before, &state.elements);
            dirty.extend(&state.set_selection(Vec::new()));
            dirty
        }))
    }

    /// File the page is stored in.
    pub fn path(&self) -> &Path {
        &self.path
    }

    /// The current immutable view. Never blocks on a mutation.
    pub fn view(&self) -> Arc<PageView> {
        let views = self.views.read().unwrap_or_else(|poisoned| poisoned.into_inner());
        views[views.len() - 1].clone()
    }

    /// The view with `id` when it is one of the latest of this page.
    pub fn view_with(&self, id: u64) -> Option<Arc<PageView>> {
        let views = self.views.read().unwrap_or_else(|poisoned| poisoned.into_inner());
        views.iter().rev().find(|view| view.id == id).cloned()
    }

    /// The elements the latest step has taken off the page, as a view of nothing but them, in which
    /// all of them are selected: what is needed to draw them while they go. None when the page is
    /// not the one of `revision` any more, or the step took nothing away.
    pub fn taken_away(&self, revision: u64) -> Option<PageView> {
        let (before, now) = {
            let state = lock(&self.state);
            if state.revision != revision {
                return None;
            }
            (state.undo.back()?.clone(), state.elements.clone())
        };
        let left: HashSet<u64> = now.iter().map(|e| e.id()).collect();
        let elements: ElementList = before.iter().filter(|e| !left.contains(&e.id())).cloned().collect();
        if elements.is_empty() {
            return None;
        }
        let mut selection: Vec<u64> = elements.iter().map(|e| e.id()).collect();
        selection.sort_unstable();
        let id = PageView::next_id();
        let (lifted, replay) = (Arc::default(), self.view().replay);
        Some(PageView { id, boxes: id, elements, selection: Arc::new(selection), lifted, replay, knobs: Knobs::default() })
    }

    /// Runs a mutation under the page lock and publishes the resulting view. A mutation that
    /// changed nothing publishes nothing.
    pub(crate) fn mutate<R>(&self, f: impl FnOnce(&mut PageState) -> R) -> R {
        let mut state = lock(&self.state);
        let revision = state.revision;
        state.only_ink = false;
        let result = f(&mut state);
        let last = self.view();
        let same_boxes = state.selection == last.selection && state.lifted == last.lifted && state.replay == last.replay;
        // Whatever replaces the elements also moves the revision on.
        if same_boxes && state.revision == revision {
            return result;
        }
        let id = PageView::next_id();
        let view = Arc::new(PageView {
            id,
            boxes: if same_boxes && state.only_ink { last.boxes } else { id },
            elements: state.elements.clone(),
            selection: state.selection.clone(),
            lifted: state.lifted.clone(),
            replay: state.replay,
            knobs: if state.revision == revision { last.knobs.clone() } else { Knobs::default() },
        });
        let mut views = self.views.write().unwrap_or_else(|poisoned| poisoned.into_inner());
        if views.len() == VIEWS_KEPT {
            views.pop_front();
        }
        views.push_back(view);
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
        let Some((content, revision)) = self.unsaved() else {
            return Ok(false);
        };
        // Encoding and I/O happen outside the page lock so input is never blocked by a save.
        let revision = match self.replace_file(&content)? {
            true => revision,
            // The log cannot be written (storage full). It may hold strokes finished since: they
            // go into this file too, and the log goes when it is in place.
            false => self.replace_file_and_log()?,
        };
        lock(&self.state).saved(revision);
        Ok(true)
    }

    /// Writes the page as it was before something went from it that never was in a page file, when
    /// that is more than a word: it becomes the previous generation with the next save, and whoever
    /// keeps earlier states finds it there. The log leads from it to the page as it is now.
    /// Returns true when a file was written; there may be another one to write. Only what had gone at
    /// the revision `until` counts, so this comes to an end however much is erased meanwhile.
    /// [`Page::save`] has to follow. Does nothing unless the log has what is on the page now: that goes first.
    pub fn save_erased(&self, until: u64) -> Result<bool> {
        self.save_erased_beyond(ERASED, until)
    }

    pub(crate) fn save_erased_beyond(&self, limit: usize, until: u64) -> Result<bool> {
        let _saving = lock(&self.save_lock);
        let (fuller, now) = {
            let state = lock(&self.state);
            if state.read_only || !state.moves.is_empty() || state.fuller.is_empty() {
                return Ok(false);
            }
            (state.fuller.clone(), state.elements.clone())
        };
        let filed = lock(&self.log).page_file().elements.clone();
        let (now, filed) = (amounts(&now), amounts(&filed));
        let elsewhere = |id: u64| now.get(&id).max(filed.get(&id)).copied().unwrap_or(0);
        let gone = |content: &Content| content.elements.iter().map(|e| amount(e).saturating_sub(elsewhere(e.id()))).sum::<usize>();
        let Some((content, revision)) = fuller.iter().take_while(|(_, revision)| *revision < until).find(|(content, _)| gone(content) > limit) else {
            return Ok(false);
        };
        // What is on the page now goes first; without a log that is for `save` to do.
        let written = self.log_changes(true)? && self.replace_file(content)?;
        if written {
            lock(&self.state).saved(*revision);
        }
        Ok(written)
    }

    #[cfg(test)]
    pub(crate) fn content_for_tests(&self) -> Content {
        lock(&self.state).content()
    }

    #[cfg(test)]
    pub(crate) fn undo_depth_for_tests(&self) -> usize {
        lock(&self.state).undo.len()
    }

    /// The content with its revision when it is not in the page file yet.
    fn unsaved(&self) -> Option<(Content, u64)> {
        let state = lock(&self.state);
        let (content, revision) = state.for_disk();
        (!state.read_only && revision != state.saved_revision).then_some((content, revision))
    }

    /// Replaces the page file by one with `content`. The log is told before, so it leads from the
    /// new file to whatever else was written. Returns false, changing nothing, when it cannot be.
    fn replace_file(&self, content: &Content) -> Result<bool> {
        let bytes = storage::encode(&content.elements, content.next_id);
        let prepared = storage::prepare(&*self.disk, &self.path, &bytes)?;
        let announced = {
            let mut log = lock(&self.log);
            let (now, _) = lock(&self.state).for_disk();
            log.announce(FilePrint::of(&bytes), content, &now)
        };
        let Ok(unsynced) = announced else {
            prepared.discard();
            return Ok(false);
        };
        if let Some(part) = unsynced {
            let synced = part.sync().is_ok();
            let mut log = lock(&self.log);
            if !log.confirm(&part, synced) {
                log.not_saved();
                prepared.discard();
                return Ok(false);
            }
        }
        let replaced = prepared.commit();
        let mut log = lock(&self.log);
        match replaced {
            Ok(kept) => log.saved(kept),
            Err(e) => {
                log.not_saved();
                return Err(e);
            }
        }
        self.sweep();
        Ok(true)
    }

    /// Replaces the page file by one with everything on the page while nothing is logged, and
    /// deletes the log. Returns the revision that was written.
    fn replace_file_and_log(&self) -> Result<u64> {
        let mut log = lock(&self.log);
        let (content, revision) = lock(&self.state).for_disk();
        let bytes = storage::encode(&content.elements, content.next_id);
        let kept = storage::prepare(&*self.disk, &self.path, &bytes)?.commit()?;
        log.overtaken(FilePrint::of(&bytes), content, kept);
        self.sweep();
        Ok(revision)
    }

    /// Removes what interrupted saves left behind, once. The log must be locked: its own
    /// temporary files are among them.
    fn sweep(&self) {
        if !self.swept.swap(true, Ordering::Relaxed) {
            storage::sweep_temp_files(&*self.disk, &self.path);
        }
    }

    /// Puts everything that changed since the last call into the log of the page, so that it
    /// survives the end of the process although the page file is only written after a pause. With
    /// `sync` it survives a power cut as well when this returns. Costs a few hundred bytes for a
    /// stroke. Does nothing on a read-only page. When it fails the page is as safe as it is
    /// without a log: nothing is lost from memory, and the next [`Page::save`] writes everything.
    ///
    /// Returns true when everything that is on the page is on the disk now, in its file or in its
    /// log; not before it was synced, and not while content that moves has to wait
    /// ([`Page::move_begin`]). Never for a read-only page, of which nothing is kept.
    pub fn log_changes(&self, sync: bool) -> Result<bool> {
        let (unsynced, all) = {
            let mut log = lock(&self.log);
            let (now, all) = {
                let state = lock(&self.state);
                if state.read_only {
                    return Ok(false);
                }
                (state.for_disk().0, state.moves.is_empty())
            };
            (log.write(&now)?, all)
        };
        let Some(part) = unsynced else { return Ok(all) };
        if !sync {
            return Ok(false);
        }
        let synced = part.sync();
        let safe = lock(&self.log).confirm(&part, synced.is_ok());
        synced.map_err(|e| storage::io_error(&self.path, e))?;
        Ok(safe && all)
    }

    /// The last user of the page lets go of it. Its log is deleted when the page file has
    /// everything; otherwise it stays for the next [`Page::open`].
    pub fn close_log(&self) {
        let _saving = lock(&self.save_lock);
        let mut log = lock(&self.log);
        let clean = {
            let state = lock(&self.state);
            !state.read_only && state.revision == state.saved_revision && state.drafts.is_empty()
        };
        log.close(clean);
    }

    /// Remembers the text `payload` that is being typed into the text box `id` (`height`: what the
    /// box would need, 0 to leave it). It is not on the page yet: nothing is drawn, no undo step
    /// is made and [`Page::save`] does not write it. It is in the log with the next
    /// [`Page::log_changes`], and when the app ends before the box is left it is on the page when
    /// the page opens again. An empty payload stands for a box that would go. `None` forgets the
    /// text; so does [`Page::set_box_payload`] and [`Page::remove_element`] of the box.
    pub fn set_draft(&self, id: u64, payload: Option<String>, height: f32) {
        let mut state = lock(&self.state);
        if state.read_only {
            return;
        }
        match payload {
            None => state.drop_draft(id),
            Some(payload) => {
                let draft = Draft { id, payload, height: if height.is_finite() { height.max(0.0) } else { 0.0 } };
                if !state.drafts.contains(&draft) {
                    let others = state.drafts.iter().filter(|other| other.id != id).cloned();
                    state.drafts = Arc::new(others.chain([draft]).collect());
                }
            }
        }
    }

    /// The elements as they are to be copied: with the text that is being typed into the boxes of
    /// which `wanted` says so.
    pub(crate) fn elements_with_open_text(&self, wanted: impl Fn(u64) -> bool) -> ElementList {
        lock(&self.state).with_open_text(wanted)
    }

    /// Writes the page to a file of its own at `to`, with the text that is being typed into its
    /// boxes, for whoever copies page files while the app is used. Returns false, writing nothing,
    /// when there is none: the page file has everything then once it is saved. A box that
    /// was just emptied keeps what it had, and what is about to move is still where it was, as in
    /// the page file ([`Page::move_begin`]). Nothing about the page changes, its text stays open,
    /// and neither its file nor its log is touched. The folder has to be there; what is left of a
    /// copy that failed is for the caller to delete.
    pub fn save_open_text(&self, to: &Path) -> Result<bool> {
        let content = {
            let state = lock(&self.state);
            if state.read_only {
                return Ok(false);
            }
            state.for_disk().0
        };
        let is_new = |draft: &&Draft| {
            let old = content.elements.iter().find(|e| e.id() == draft.id).and_then(|e| e.as_box());
            !draft.payload.is_empty() && old.is_some_and(|b| b.payload != draft.payload)
        };
        let typed: Vec<Draft> = content.drafts.iter().filter(is_new).cloned().collect();
        if typed.is_empty() {
            return Ok(false);
        }
        let copy = journal::settle_drafts(Content { drafts: Arc::new(typed), ..content });
        std::fs::write(to, storage::encode(&copy.elements, copy.next_id)).map_err(|e| storage::io_error(to, e))?;
        Ok(true)
    }

    /// Content is about to move between this page and others. Every page has a file and a log of
    /// its own, which anybody may write at any time; until [`Page::move_done`] they get the page as
    /// it is now, so that nothing is gone from here on the disk before it is safe there.
    pub fn move_begin(&self) {
        let mut state = lock(&self.state);
        if std::mem::replace(&mut state.moving, true) {
            return;
        }
        let now = (state.content(), state.revision);
        match state.moves.back_mut() {
            // An earlier move is not written yet. What was done after it belongs to its end.
            Some(last) => *last = now,
            None => state.moves.push_back(now),
        }
    }

    /// The content has moved ([`Page::move_begin`]).
    pub fn move_end(&self) {
        let mut state = lock(&self.state);
        if std::mem::replace(&mut state.moving, false) {
            let now = (state.content(), state.revision);
            state.moves.push_back(now);
        }
    }

    /// Whatever this page gave away in the oldest move that is not written yet is safe on the
    /// other pages: from now on this page may be written as it was after that move, or later.
    /// Called once per page and move, in the order of the moves.
    pub fn move_done(&self) {
        let mut state = lock(&self.state);
        state.moves.pop_front();
        if state.moves.len() < 2 && !state.moving {
            state.moves.clear();
        }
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
            state.only_ink = true;
            (id, dirty)
        })
    }

    /// Adds a stroke that has become a figure as two undo steps with one id: `line`, as the hand drew it, and
    /// `figure` in its place. Nobody ever sees the page between the two. Returns the id and the dirty area as
    /// [`Page::add_stroke`] does.
    pub fn add_figure(&self, line: impl FnOnce(u64) -> Stroke, figure: impl FnOnce(u64) -> Stroke) -> (u64, Rect) {
        self.mutate(|state| {
            if state.read_only {
                return (0, Rect::EMPTY);
            }
            let id = state.alloc_id();
            let (line, figure) = (line(id), figure(id));
            let dirty = line.bounds().union(&figure.bounds()).inflate(DIRTY_MARGIN);
            let mut elements = state.elements.clone();
            elements.push_back(Arc::new(Element::Stroke(line)));
            state.commit(elements.clone());
            // The line has not gone, it has another form: that is no state to keep a file of.
            state.grown = false;
            elements.set(elements.len() - 1, Arc::new(Element::Stroke(figure)));
            state.commit(elements);
            state.grown = true;
            state.only_ink = true;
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

    /// Replaces the box with `id` by `change(box)`, together with `text_done` forgetting the text
    /// being typed into it. Returns false when there is no such box or nothing changed.
    fn update_box(&self, id: u64, text_done: bool, change: impl FnOnce(&BoxElement) -> BoxElement) -> bool {
        self.mutate(|state| {
            if text_done {
                state.drop_draft(id);
            }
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
            state.grown = true;
            true
        })
    }

    /// Replaces the payload of a box element.
    pub fn set_box_payload(&self, id: u64, payload: String) -> bool {
        self.update_box(id, true, |old| BoxElement { payload, ..old.clone() })
    }

    /// Changes the local box and optionally the placement of a box element.
    pub fn set_box_geometry(&self, id: u64, w: f32, h: f32, matrix: Option<Affine>) -> Result<bool> {
        if !(w.is_finite() && h.is_finite() && matrix.is_none_or(|m| m.is_finite())) {
            return Err(EngineError::arg("non-finite box geometry"));
        }
        Ok(self.update_box(id, false, |old| BoxElement { w, h, matrix: matrix.unwrap_or(old.matrix), ..old.clone() }))
    }

    /// Removes the element with `id`. Returns the dirty area, empty when there was none.
    pub fn remove_element(&self, id: u64) -> Rect {
        self.mutate(|state| {
            state.drop_draft(id);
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
        self.view().elements.iter().find(|e| e.id() == id).map_or(0, |e| e.created_ms())
    }

    /// Ids of all elements in z-order.
    pub fn element_ids(&self) -> Vec<u64> {
        self.view().elements.iter().map(|e| e.id()).collect()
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
            state.replaced(&current);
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
            state.replaced(&current);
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
    use crate::testutil::{temp_dir, wavy_stroke};

    fn page(name: &str) -> Arc<Page> {
        Page::open(&temp_dir(name).join("page.bnp")).expect("open")
    }

    fn add(page: &Page, x: f32, y: f32) -> (u64, Rect) {
        page.add_stroke(|id| Stroke::new(wavy_stroke(id, Brush::Ballpoint, x, y, 1.0)))
    }

    #[test]
    fn save_load_and_dirty_tracking() {
        let p = page("page-save");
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
        let p = page("page-undo");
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
    fn ink_leaves_the_boxes_as_they_are_and_everything_else_does_not() {
        let p = page("page-boxes");
        let text = p.add_box(kind::TEXT, Affine::IDENTITY, 50.0, 20.0, "a".into(), 5).expect("add");
        let boxes = |p: &Page| p.view().boxes;
        let mut seen = boxes(&p);
        let mut ids = Vec::new();
        for i in 0..5 {
            ids.push(add(&p, 100.0, 100.0 * i as f32).0);
        }
        let mut eraser = crate::erase::EraseSession::new(p.clone(), crate::erase::EraseMode::Pixel, 4.0, kind::STROKES).expect("session");
        assert!(!eraser.move_to(&[130.0, 0.0, 130.0, 20.0], 2).expect("move").is_empty());
        assert!(!eraser.move_to(&[130.0, 120.0], 1).expect("move").is_empty());
        assert_eq!(boxes(&p), seen, "strokes come and go, the boxes stay");
        assert!(p.element_count(kind::STROKES) > 5);

        let mut changed = |what: &str| {
            let now = boxes(&p);
            assert_ne!(now, seen, "{what}");
            seen = now;
        };
        assert!(p.undo().is_some());
        changed("undo may bring boxes back");
        assert!(p.redo().is_some());
        changed("redo");
        assert_eq!(p.select_ids(&[text]).0, 1);
        changed("the box is selected");
        p.selection_transform(&Affine::translation(5.0, 0.0)).expect("finite");
        changed("the box moved");
        p.set_replay(Some(Replay { start_ms: 0, end_ms: 10, cursor_ms: 2 }));
        changed("the box is dimmed");
        assert!(p.set_box_payload(text, "b".into()));
        changed("the text changed");
        assert!(!p.remove_element(text).is_empty());
        changed("the box is gone");
        assert!(p.set_replay(Some(Replay { start_ms: 0, end_ms: 10, cursor_ms: 2 })).is_empty());
        assert_eq!(boxes(&p), seen, "nothing happened");
    }

    #[test]
    fn views_are_told_apart_and_the_latest_are_kept() {
        let p = page("page-views");
        let first = p.view();
        for i in 0..VIEWS_KEPT - 1 {
            add(&p, i as f32, 0.0);
        }
        assert!(Arc::ptr_eq(&p.view_with(first.id).expect("still there"), &first));
        assert!(Arc::ptr_eq(&p.view_with(p.view().id).expect("the current one"), &p.view()));
        let other = page("page-views-other");
        assert!(other.view_with(first.id).is_none(), "a view belongs to one page");
        assert!(p.view_with(0).is_none());
        add(&p, 0.0, 50.0);
        assert!(p.view_with(first.id).is_none(), "old views are let go");
    }

    #[test]
    fn undo_history_is_capped() {
        let p = page("page-undo-cap");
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
        let p = page("page-box");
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
        let ids = p.element_ids();
        assert!(ids.contains(&image) && ids.iter().all(|id| p.element_time(*id) != 0));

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
        let p = page("page-since");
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
        let p = page("page-replay");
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
        let p = page("page-threads");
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
