//! Handle registry: the process-wide entry point used by the JNI layer.
//!
//! Pages are reference counted by canonical path, so opening the same file twice yields the
//! same handle. Stroke and erase sessions have their own handles and keep their page alive.
//! Handles come from one monotonic counter and are never reused, so a stale or mistyped handle
//! is always detected instead of silently addressing something else.

use std::collections::HashMap;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};

use crate::erase::{EraseMode, EraseSession};
use crate::error::{EngineError, Result};
use crate::geom::{Affine, Rect, Vec2};
use crate::model::Brush;
use crate::page::{lock, Page};
use crate::select::Clipboard;
use crate::session::{EdgeGuide, StrokeSession};
use crate::shapes::{Grip, Hand};

struct PageEntry {
    page: Arc<Page>,
    key: PathBuf,
    refs: usize,
}

#[derive(Default)]
struct PageTable {
    by_handle: HashMap<u64, PageEntry>,
    by_path: HashMap<PathBuf, u64>,
}

/// A table of sessions of one kind, addressed by handle.
pub(crate) struct SessionTable<T> {
    kind: &'static str,
    sessions: Mutex<HashMap<u64, Arc<Mutex<T>>>>,
}

impl<T> SessionTable<T> {
    pub(crate) fn new(kind: &'static str) -> SessionTable<T> {
        SessionTable { kind, sessions: Mutex::new(HashMap::new()) }
    }

    pub(crate) fn insert(&self, handle: u64, session: T) {
        lock(&self.sessions).insert(handle, Arc::new(Mutex::new(session)));
    }

    fn invalid(&self, handle: u64) -> EngineError {
        EngineError::InvalidHandle { kind: self.kind, handle }
    }

    /// Runs `f` on the session. Calls on one session are serialised.
    pub(crate) fn with<R>(&self, handle: u64, f: impl FnOnce(&mut T) -> R) -> Result<R> {
        let session = lock(&self.sessions).get(&handle).cloned().ok_or_else(|| self.invalid(handle))?;
        let mut guard = lock(&session);
        Ok(f(&mut guard))
    }

    /// Removes the session and hands it to `f`.
    pub(crate) fn finish<R>(&self, handle: u64, f: impl FnOnce(&mut T) -> R) -> Result<R> {
        let session = lock(&self.sessions).remove(&handle).ok_or_else(|| self.invalid(handle))?;
        let mut guard = lock(&session);
        Ok(f(&mut guard))
    }
}

/// The engine: open pages, running sessions and the clipboard.
pub struct Engine {
    pages: Mutex<PageTable>,
    strokes: SessionTable<StrokeSession>,
    erases: SessionTable<EraseSession>,
    pulls: SessionTable<Grip>,
    /// Shared by all pages of the engine.
    clipboard: Mutex<Arc<Clipboard>>,
    next_handle: AtomicU64,
}

impl Default for Engine {
    fn default() -> Engine {
        Engine::new()
    }
}

/// Resolves `path` to a key that is equal for all spellings of the same file, even when the
/// file does not exist yet.
fn canonical_key(path: &Path) -> PathBuf {
    if let Ok(canonical) = fs::canonicalize(path) {
        return canonical;
    }
    let absolute = std::path::absolute(path).unwrap_or_else(|_| path.to_owned());
    match (absolute.parent(), absolute.file_name()) {
        (Some(parent), Some(name)) => fs::canonicalize(parent).map(|p| p.join(name)).unwrap_or(absolute),
        _ => absolute,
    }
}

impl Engine {
    /// Creates an independent engine (tests); production code uses [`Engine::global`].
    pub fn new() -> Engine {
        Engine {
            pages: Mutex::new(PageTable::default()),
            strokes: SessionTable::new("stroke"),
            erases: SessionTable::new("erase"),
            pulls: SessionTable::new("figure"),
            clipboard: Mutex::new(Arc::new(Clipboard::default())),
            next_handle: AtomicU64::new(1),
        }
    }

    /// The process-wide engine.
    pub fn global() -> &'static Engine {
        static ENGINE: OnceLock<Engine> = OnceLock::new();
        ENGINE.get_or_init(Engine::new)
    }

    pub(crate) fn new_handle(&self) -> u64 {
        self.next_handle.fetch_add(1, Ordering::Relaxed)
    }

    /// Opens the page at `path` (creating an empty page when the file is missing) or adds a
    /// reference to the already open page. Returns the page handle. A damaged page file does
    /// not make this fail; see [`Page::health`].
    pub fn page_open(&self, path: &str) -> Result<u64> {
        if path.is_empty() {
            return Err(EngineError::arg("empty page path"));
        }
        let key = canonical_key(Path::new(path));
        let retain = |table: &mut PageTable| {
            let handle = *table.by_path.get(&key)?;
            table.by_handle.get_mut(&handle)?.refs += 1;
            Some(handle)
        };
        if let Some(handle) = retain(&mut lock(&self.pages)) {
            return Ok(handle);
        }
        // Load outside the table lock so other pages stay reachable meanwhile.
        let page = Page::open(&key)?;
        let mut table = lock(&self.pages);
        if let Some(handle) = retain(&mut table) {
            return Ok(handle); // another thread opened the same page first
        }
        let handle = self.new_handle();
        table.by_path.insert(key.clone(), handle);
        table.by_handle.insert(handle, PageEntry { page, key, refs: 1 });
        Ok(handle)
    }

    /// Releases one reference; the page leaves memory at zero. Does not save: what is not in the
    /// page file stays in its log, if it was put there ([`Page::log_changes`]).
    pub fn page_close(&self, handle: u64) -> Result<()> {
        // The log is looked after while the page can still be found: whoever opens the page from
        // disk in the next moment sees the files as they stay.
        let last = lock(&self.pages).by_handle.get(&handle).filter(|entry| entry.refs == 1).map(|entry| entry.page.clone());
        if let Some(page) = last {
            page.close_log();
        }
        let mut table = lock(&self.pages);
        let entry = table.by_handle.get_mut(&handle).ok_or(EngineError::InvalidHandle { kind: "page", handle })?;
        entry.refs -= 1;
        if entry.refs == 0 {
            if let Some(entry) = table.by_handle.remove(&handle) {
                table.by_path.remove(&entry.key);
            }
        }
        Ok(())
    }

    /// The page behind `handle`.
    pub fn page(&self, handle: u64) -> Result<Arc<Page>> {
        lock(&self.pages)
            .by_handle
            .get(&handle)
            .map(|entry| entry.page.clone())
            .ok_or(EngineError::InvalidHandle { kind: "page", handle })
    }

    /// Copies the elements `ids` of page `source` to page `target`, which may be the same one
    /// ([`Page::copy_elements`]). Returns the new ids in z-order and the dirty area of `target`.
    pub fn page_copy_elements(&self, source: u64, ids: &[u64], target: u64, matrix: &Affine) -> Result<(Vec<u64>, Rect)> {
        let source = self.page(source)?;
        self.page(target)?.copy_elements(&source, ids, matrix)
    }

    // -----------------------------------------------------------------------------------------
    // Stroke sessions
    // -----------------------------------------------------------------------------------------

    /// Starts a stroke on `page` and returns the session handle (`NativeEngine.strokeBegin`).
    #[allow(clippy::too_many_arguments)]
    pub fn stroke_begin(
        &self,
        page: u64,
        brush: i32,
        argb: u32,
        width: f32,
        sensitivity: f32,
        flags: u32,
        time_ms: i64,
    ) -> Result<u64> {
        let page = self.page(page)?;
        page.ensure_writable()?;
        let brush = Brush::from_code(i64::from(brush))?;
        let session = StrokeSession::new(page, brush, argb, width, sensitivity, flags, time_ms)?;
        let handle = self.new_handle();
        self.strokes.insert(handle, session);
        Ok(handle)
    }

    /// Feeds samples to a stroke (`NativeEngine.strokeFeed`).
    pub fn stroke_feed(&self, stroke: u64, points: &[f32], n: usize) -> Result<()> {
        self.strokes.with(stroke, |session| session.feed(points, n))?
    }

    /// Feeds samples to a stroke and returns the wet geometry delta (`NativeEngine.strokeAdd`).
    pub fn stroke_add(&self, stroke: u64, points: &[f32], n: usize, predicted: &[f32], m: usize) -> Result<Vec<f32>> {
        self.strokes.with(stroke, |session| session.add(points, n, predicted, m))?
    }

    /// The colour the stroke would be committed with right now (`NativeEngine.strokeColor`).
    pub fn stroke_color(&self, stroke: u64) -> Result<u32> {
        self.strokes.with(stroke, |session| session.color())
    }

    /// Finishes a stroke; returns the new element id (0 when nothing was added) and the dirty area.
    pub fn stroke_end(&self, stroke: u64) -> Result<(u64, Rect)> {
        self.strokes.finish(stroke, |session| session.end())
    }

    /// Discards a stroke.
    pub fn stroke_cancel(&self, stroke: u64) -> Result<()> {
        self.strokes.finish(stroke, |_| ())
    }

    /// Tries to turn the stroke into a recognised shape; returns the `SHAPE_*` code or 0.
    pub fn stroke_snap_shape(&self, stroke: u64, allowed_mask: u32, hand: Hand, options: u32) -> Result<i32> {
        self.strokes.with(stroke, |session| session.snap_shape(allowed_mask, hand, options))
    }

    /// Forces the stroke to be the shape `shape` spanned from its first to its latest sample.
    pub fn stroke_set_shape(&self, stroke: u64, shape: i32, hand: Hand) -> Result<()> {
        self.strokes.with(stroke, |session| session.set_shape(shape, hand))?
    }

    /// The figure a stroke has become (`NativeEngine.strokeFigure`).
    pub fn stroke_figure(&self, stroke: u64) -> Result<Vec<f32>> {
        self.strokes.with(stroke, |session| session.figure_state())
    }

    /// How many undo steps ending the stroke would make right now (`NativeEngine.strokeSteps`).
    pub fn stroke_steps(&self, stroke: u64) -> Result<usize> {
        self.strokes.with(stroke, |session| session.steps())
    }

    /// Geometry of a recognised stroke while it glides into its shape (`NativeEngine.strokeMorph`).
    pub fn stroke_morph(&self, stroke: u64, t: f32) -> Result<Vec<f32>> {
        self.strokes.with(stroke, |session| session.morph(t))
    }

    /// The line of the shape a stroke has become (`NativeEngine.strokeShapeLine`).
    pub fn stroke_shape_line(&self, stroke: u64) -> Result<Vec<f32>> {
        self.strokes.with(stroke, |session| session.shape_line())
    }

    /// Ties the stroke to a straight edge or, with `None`, releases it (`NativeEngine.strokeSetGuide`).
    pub fn stroke_set_guide(&self, stroke: u64, guide: Option<EdgeGuide>) -> Result<()> {
        self.strokes.with(stroke, |session| session.set_guide(guide))?
    }

    // -----------------------------------------------------------------------------------------
    // Erase sessions
    // -----------------------------------------------------------------------------------------

    /// Starts an erase gesture on `page` and returns the session handle.
    pub fn erase_begin(&self, page: u64, mode: i32, radius: f32, kind_mask: u32) -> Result<u64> {
        let page = self.page(page)?;
        page.ensure_writable()?;
        let session = EraseSession::new(page, EraseMode::from_code(i64::from(mode))?, radius, kind_mask)?;
        let handle = self.new_handle();
        self.erases.insert(handle, session);
        Ok(handle)
    }

    /// Moves the eraser through `n` points; returns the dirty area (empty = nothing erased).
    pub fn erase_move(&self, erase: u64, points: &[f32], n: usize) -> Result<Rect> {
        self.erases.with(erase, |session| session.move_to(points, n))?
    }

    /// Ends an erase gesture; returns whether it erased anything.
    pub fn erase_end(&self, erase: u64) -> Result<bool> {
        self.erases.finish(erase, |session| session.end())
    }

    // -----------------------------------------------------------------------------------------
    // Figures in the hand
    // -----------------------------------------------------------------------------------------

    /// Takes hold of a figure ([`Grip::new`]) and returns the handle of the pull, 0 when there is nothing to
    /// hold (`NativeEngine.figureBegin`).
    pub fn figure_begin(&self, page: u64, id: u64, handle: i32, at: Vec2, hand: Hand) -> Result<u64> {
        let Some(grip) = Grip::new(self.page(page)?, id, handle, at, hand) else {
            return Ok(0);
        };
        let pull = self.new_handle();
        self.pulls.insert(pull, grip);
        Ok(pull)
    }

    /// The hand has moved; returns what the figure is now (`NativeEngine.figureMove`).
    pub fn figure_move(&self, pull: u64, at: Vec2, time_ms: f32) -> Result<Vec<f32>> {
        self.pulls.with(pull, |grip| grip.to(at, time_ms))
    }

    /// The ink of the figure as it is now (`NativeEngine.figureOutline`).
    pub fn figure_outline(&self, pull: u64) -> Result<Vec<f32>> {
        self.pulls.with(pull, |grip| grip.outline())
    }

    /// Lets go and stores the figure; returns the dirty area (empty = nothing is different).
    pub fn figure_end(&self, pull: u64) -> Result<Rect> {
        self.pulls.finish(pull, Grip::end)
    }

    /// Lets go and leaves the page as it is.
    pub fn figure_cancel(&self, pull: u64) -> Result<()> {
        self.pulls.finish(pull, |_| ())
    }

    // -----------------------------------------------------------------------------------------
    // Clipboard
    // -----------------------------------------------------------------------------------------

    /// Copies the selection of `page` to the clipboard. An empty selection leaves the
    /// clipboard untouched. Returns the number of copied elements.
    pub fn selection_copy(&self, page: u64) -> Result<usize> {
        let copied = self.page(page)?.selection_copy();
        let count = copied.len();
        if count > 0 {
            *lock(&self.clipboard) = Arc::new(copied);
        }
        Ok(count)
    }

    /// Number of elements on the clipboard.
    pub fn clipboard_count(&self) -> usize {
        lock(&self.clipboard).len()
    }

    /// Pastes the clipboard into `page` centred on `center`. Returns the number of pasted
    /// elements and the dirty area.
    pub fn clipboard_paste(&self, page: u64, center: Vec2, time_ms: i64) -> Result<(usize, Rect)> {
        let clipboard = lock(&self.clipboard).clone();
        self.page(page)?.paste(&clipboard, center, time_ms)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::{kind, Brush, Stroke};
    use crate::testutil::{temp_dir, wavy_stroke};

    #[test]
    fn pages_are_ref_counted_by_canonical_path() {
        let engine = Engine::new();
        let dir = temp_dir("engine-pages");
        let path = dir.join("p.bnp");
        let a = engine.page_open(path.to_str().expect("utf-8")).expect("open");
        let alias = dir.join("sub/../p.bnp");
        std::fs::create_dir_all(dir.join("sub")).expect("mkdir");
        let b = engine.page_open(alias.to_str().expect("utf-8")).expect("open alias");
        assert_eq!(a, b);
        assert_ne!(a, 0);
        let other = engine.page_open(dir.join("q.bnp").to_str().expect("utf-8")).expect("open other");
        assert_ne!(a, other);

        engine.page(a).expect("page").add_stroke(|id| Stroke::new(wavy_stroke(id, Brush::Felt, 0.0, 0.0, 2.0)));
        engine.page_close(a).expect("close once");
        assert_eq!(engine.page(a).expect("still open").element_count(kind::ALL), 1);
        engine.page_close(a).expect("close twice");
        assert!(matches!(engine.page(a), Err(EngineError::InvalidHandle { kind: "page", .. })));
        assert!(engine.page_close(a).is_err());

        // Closing does not save: reopening yields the empty page and a fresh handle.
        let c = engine.page_open(path.to_str().expect("utf-8")).expect("reopen");
        assert_ne!(c, a);
        assert_eq!(engine.page(c).expect("page").element_count(kind::ALL), 0);
        assert!(engine.page_open("").is_err());
        assert!(engine.page(0).is_err());
    }

    #[test]
    fn concurrent_opens_share_one_page() {
        let engine = Arc::new(Engine::new());
        let path = temp_dir("engine-race").join("p.bnp");
        let handles: Vec<u64> = (0..8)
            .map(|_| {
                let engine = engine.clone();
                let path = path.clone();
                std::thread::spawn(move || engine.page_open(path.to_str().expect("utf-8")).expect("open"))
            })
            .collect::<Vec<_>>()
            .into_iter()
            .map(|t| t.join().expect("thread"))
            .collect();
        assert!(handles.windows(2).all(|w| w[0] == w[1]));
        for _ in 0..8 {
            engine.page_close(handles[0]).expect("close");
        }
        assert!(engine.page(handles[0]).is_err());
    }
}
