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

use crate::error::{EngineError, Result};
use crate::geom::Rect;
use crate::model::Brush;
use crate::page::{lock, Page};
use crate::session::StrokeSession;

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
    /// reference to the already open page. Returns the page handle.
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

    /// Releases one reference; the page leaves memory at zero. Does not save.
    pub fn page_close(&self, handle: u64) -> Result<()> {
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
        let brush = Brush::from_code(i64::from(brush))?;
        let session = StrokeSession::new(page, brush, argb, width, sensitivity, flags, time_ms)?;
        let handle = self.new_handle();
        self.strokes.insert(handle, session);
        Ok(handle)
    }

    /// Feeds samples to a stroke and returns the wet geometry delta (`NativeEngine.strokeAdd`).
    pub fn stroke_add(&self, stroke: u64, points: &[f32], n: usize, predicted: &[f32], m: usize) -> Result<Vec<f32>> {
        self.strokes.with(stroke, |session| session.add(points, n, predicted, m))?
    }

    /// Finishes a stroke; returns the new element id (0 when nothing was added) and the dirty area.
    pub fn stroke_end(&self, stroke: u64) -> Result<(u64, Rect)> {
        self.strokes.finish(stroke, |session| session.end())
    }

    /// Discards a stroke.
    pub fn stroke_cancel(&self, stroke: u64) -> Result<()> {
        self.strokes.finish(stroke, |_| ())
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
