//! BetterNotes PDF toolkit: inspection, links, text, printed lines and export composition.
//!
//! Pure Rust (lopdf); builds for the Linux host and Android. The JSON entry points mirror the
//! `NativePdf` JNI contract (`app/src/main/java/de/finnbusse/betternotes/core/engine/NativePdf.kt`).
//! All coordinates exchanged with the app are in display space, see [`geometry`].

pub mod compose;
pub mod doc;
pub mod geometry;
pub mod inspect;
pub mod rows;
pub mod text;

use std::panic::{catch_unwind, AssertUnwindSafe};

fn json<T: serde::Serialize>(value: &T) -> Result<String, String> {
    serde_json::to_string(value).map_err(|e| e.to_string())
}

fn no_panic<T>(body: impl FnOnce() -> Result<T, String>) -> Result<T, String> {
    catch_unwind(AssertUnwindSafe(body)).unwrap_or_else(|_| Err("the PDF could not be processed".into()))
}

/// `NativePdf.inspect`: page count, display sizes, encryption, title and outline.
pub fn inspect_json(path: &str) -> Result<String, String> {
    no_panic(|| json(&inspect::inspect(path)?))
}

/// `NativePdf.pageLinks`: link annotations of one page in display space.
pub fn page_links_json(path: &str, page: i64) -> Result<String, String> {
    no_panic(|| json(&inspect::page_links(path, page)?))
}

/// `NativePdf.textRows`: printed lines of pages in display space.
pub fn text_rows_json(path: &str, pages: &[i64]) -> Result<String, String> {
    no_panic(|| json(&rows::text_rows(path, pages)?))
}

/// `NativePdf.extractText`: one string per page of `[from, to)`; never fails.
pub fn extract_text_json(path: &str, from: i64, to: i64) -> String {
    let texts = catch_unwind(|| text::extract_text(path, from, to)).unwrap_or_else(|_| vec![String::new(); to.saturating_sub(from).clamp(0, 1_000_000) as usize]);
    serde_json::to_string(&texts).unwrap_or_else(|_| "[]".into())
}

/// `NativePdf.compose`: empty string on success, otherwise the error.
pub fn compose_json(plan_json: &str) -> String {
    compose::compose_json(plan_json)
}
