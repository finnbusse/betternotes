//! `inspect` and `pageLinks`.

use std::collections::HashSet;

use lopdf::{Dictionary, Object, ObjectId};
use serde::Serialize;

use crate::doc::{self, LoadedPdf};
use crate::geometry::round2;

/// Upper bound of outline entries reported (protects against cyclic or huge outlines).
const MAX_OUTLINE_ITEMS: usize = 10_000;
const MAX_OUTLINE_DEPTH: usize = 32;

#[derive(Serialize, Debug, PartialEq)]
pub struct PageSize {
    pub w: f64,
    pub h: f64,
}

#[derive(Serialize, Debug, PartialEq)]
pub struct OutlineItem {
    pub title: String,
    pub page: usize,
    pub level: usize,
}

#[derive(Serialize, Debug)]
#[serde(rename_all = "camelCase")]
pub struct Inspection {
    pub page_count: usize,
    pub encrypted: bool,
    pub title: Option<String>,
    pub pages: Vec<PageSize>,
    pub outline: Vec<OutlineItem>,
}

#[derive(Serialize, Debug, PartialEq)]
pub struct Link {
    pub l: f64,
    pub t: f64,
    pub r: f64,
    pub b: f64,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub uri: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub page: Option<usize>,
}

pub fn inspect(path: &str) -> Result<Inspection, String> {
    let pdf = doc::load(path)?;
    if pdf.locked {
        return Ok(Inspection { page_count: 0, encrypted: true, title: None, pages: Vec::new(), outline: Vec::new() });
    }
    let pages = pdf
        .pages
        .iter()
        .map(|id| {
            let (w, h) = doc::page_geometry(&pdf.doc, *id).display_size();
            PageSize { w: round2(w), h: round2(h) }
        })
        .collect();
    Ok(Inspection {
        page_count: pdf.pages.len(),
        encrypted: false,
        title: document_title(&pdf),
        pages,
        outline: outline(&pdf),
    })
}

fn document_title(pdf: &LoadedPdf) -> Option<String> {
    let info = doc::as_dict(&pdf.doc, pdf.doc.trailer.get(b"Info").ok()?)?;
    match doc::get(&pdf.doc, info, b"Title")? {
        Object::String(bytes, _) => {
            let title = doc::decode_text_string(bytes).trim().to_string();
            (!title.is_empty()).then_some(title)
        }
        _ => None,
    }
}

/// Flattened outline (bookmarks) in reading order. Items without a resolvable destination
/// take the page of their first descendant that has one, or are dropped.
pub fn outline(pdf: &LoadedPdf) -> Vec<OutlineItem> {
    let d = &pdf.doc;
    let Some(root) = d.catalog().ok().and_then(|c| doc::get_dict(d, c, b"Outlines")) else { return Vec::new() };
    let mut out = Vec::new();
    let mut seen = HashSet::new();
    walk_outline(pdf, root, 0, &mut seen, &mut out);
    out
}

fn walk_outline(pdf: &LoadedPdf, parent: &Dictionary, level: usize, seen: &mut HashSet<ObjectId>, out: &mut Vec<OutlineItem>) {
    if level > MAX_OUTLINE_DEPTH {
        return;
    }
    let d = &pdf.doc;
    let mut next = parent.get(b"First").ok().and_then(|o| o.as_reference().ok());
    while let Some(id) = next {
        if out.len() >= MAX_OUTLINE_ITEMS || !seen.insert(id) {
            return;
        }
        let Ok(item) = d.get_dictionary(id) else { return };
        let title = match doc::get(d, item, b"Title") {
            Some(Object::String(bytes, _)) => doc::decode_text_string(bytes).split_whitespace().collect::<Vec<_>>().join(" "),
            _ => String::new(),
        };
        let page = doc::item_dest(d, item).and_then(|dest| doc::dest_page(pdf, dest));
        let slot = out.len();
        out.push(OutlineItem { title, page: page.unwrap_or(usize::MAX), level });
        walk_outline(pdf, item, level + 1, seen, out);
        if page.is_none() {
            match out.get(slot + 1).filter(|child| child.level > level).map(|child| child.page) {
                Some(child_page) => out[slot].page = child_page,
                None => {
                    out.remove(slot);
                }
            }
        }
        next = item.get(b"Next").ok().and_then(|o| o.as_reference().ok());
    }
}

/// Link annotations of a page, in display space.
pub fn page_links(path: &str, page: i64) -> Result<Vec<Link>, String> {
    let pdf = doc::load_text(path)?;
    if pdf.locked {
        return Err("the PDF is password protected".into());
    }
    let page_id = pdf.page(page)?;
    Ok(links_of_page(&pdf, page_id))
}

pub fn links_of_page(pdf: &LoadedPdf, page_id: ObjectId) -> Vec<Link> {
    let d = &pdf.doc;
    let geometry = doc::page_geometry(d, page_id);
    let Ok(page) = d.get_dictionary(page_id) else { return Vec::new() };
    let Some(Object::Array(annots)) = doc::get(d, page, b"Annots") else { return Vec::new() };
    let mut links = Vec::new();
    for annot in annots {
        let Some(annot) = doc::as_dict(d, annot) else { continue };
        if doc::get_name(d, annot, b"Subtype") != Some(b"Link") {
            continue;
        }
        let Some(rect) = annot.get(b"Rect").ok().and_then(|r| doc::rect(d, r)) else { continue };
        let target = link_target(pdf, annot);
        let (uri, target_page) = match target {
            Some(LinkTarget::Uri(uri)) => (Some(uri), None),
            Some(LinkTarget::Page(p)) => (None, Some(p)),
            None => continue,
        };
        let r = geometry.rect_to_display(&rect);
        links.push(Link { l: round2(r.x0), t: round2(r.y0), r: round2(r.x1), b: round2(r.y1), uri, page: target_page });
    }
    links
}

pub enum LinkTarget {
    Uri(String),
    Page(usize),
}

pub fn link_target(pdf: &LoadedPdf, annot: &Dictionary) -> Option<LinkTarget> {
    let d = &pdf.doc;
    if let Some(action) = doc::get_dict(d, annot, b"A") {
        if doc::get_name(d, action, b"S") == Some(b"URI") {
            return match doc::get(d, action, b"URI")? {
                Object::String(bytes, _) => {
                    let uri = doc::decode_text_string(bytes).trim().to_string();
                    (!uri.is_empty()).then_some(LinkTarget::Uri(uri))
                }
                _ => None,
            };
        }
    }
    let dest = doc::item_dest(d, annot)?;
    doc::dest_page(pdf, dest).map(LinkTarget::Page)
}
