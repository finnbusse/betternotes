//! Printed lines of a page with their words, for highlighters that follow the text
//! (`NativePdf.textRows`).
//!
//! The shown strings of the page are cut into `words`, which `lines` puts side by side.
//! Everything happens in display space, so crop box, rotation, form XObjects and scaled text
//! need no care here. Print that does not run from left to right on the page as shown (margin
//! notes, watermarks) is left out.

mod font;
mod lines;
mod widths;
mod words;

use std::panic::{catch_unwind, AssertUnwindSafe};

use lopdf::ObjectId;
use serde::Serialize;

use crate::doc::{self, LoadedPdf};
use crate::text::Walker;

/// Bytes of content read of a page. Pages with more are drawings, not text.
const MAX_BYTES: usize = 16 * 1024 * 1024;

/// A printed line in display space.
#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct TextRow {
    pub l: f64,
    pub t: f64,
    pub r: f64,
    pub b: f64,
    /// Left and right end of each word, from left to right.
    pub w: Vec<f64>,
}

/// The printed lines of each of the `pages` from top to bottom, those of different columns
/// apart; empty for a page that does not exist or whose content cannot be read. Fails only when
/// the file cannot.
pub fn text_rows(path: &str, pages: &[i64]) -> Result<Vec<Vec<TextRow>>, String> {
    let pdf = doc::load_text(path)?;
    if pdf.locked {
        return Err("the PDF is password protected".into());
    }
    let rows = |page: &i64| {
        let id = pdf.page(*page).ok()?;
        catch_unwind(AssertUnwindSafe(|| page_rows(&pdf, id))).ok()
    };
    Ok(pages.iter().map(|page| rows(page).unwrap_or_default()).collect())
}

/// The printed lines of one page of a loaded file.
pub fn page_rows(pdf: &LoadedPdf, page_id: ObjectId) -> Vec<TextRow> {
    let d = &pdf.doc;
    let Ok(content) = d.get_page_content_with_limit(page_id, MAX_BYTES) else { return Vec::new() };
    let geometry = doc::page_geometry(d, page_id);
    let mut walker = Walker::new(d, words::Words::new(geometry.display_size()), MAX_BYTES);
    walker.run(&content, doc::page_resources(d, page_id), geometry.user_to_display(), 0);
    lines::rows(walker.sink.finish())
}
