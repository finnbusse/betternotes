//! Export composition: original PDF pages + overlay pages (ink, text, images drawn by the app)
//! → one output PDF.
//!
//! Every needed object of a source file is deep-copied into a fresh output document (ids are
//! renumbered on the fly, so nothing unused or dangling is carried over). An output page built
//! from a source page keeps its content (wrapped in `q … Q`), resources, annotations and
//! resolved inherited attributes; the matching overlay page is attached as a form XObject that
//! maps the overlay page onto the source page's display space.

use std::collections::{HashMap, HashSet};
use std::fs::{self, File};
use std::io::{BufWriter, Write};
use std::panic::{catch_unwind, AssertUnwindSafe};

use lopdf::{Dictionary, Document, Object, ObjectId, Stream};
use serde::Deserialize;

use crate::doc::{self, LoadedPdf, MAX_CONTENT_BYTES};
use crate::geometry::{Matrix, PageGeometry, Rect};

#[derive(Deserialize, Debug)]
pub struct Plan {
    pub output: String,
    #[serde(default)]
    pub overlay: Option<String>,
    #[serde(default)]
    pub title: Option<String>,
    pub pages: Vec<PlanPage>,
    #[serde(default)]
    pub links: Vec<PlanLink>,
}

#[derive(Deserialize, Debug)]
#[serde(rename_all = "camelCase")]
pub struct PlanPage {
    #[serde(default)]
    pub source: Option<String>,
    #[serde(default)]
    pub source_page: i64,
}

#[derive(Deserialize, Debug)]
pub struct PlanLink {
    pub page: usize,
    /// `[left, top, right, bottom]` in display space of the output page.
    pub rect: [f64; 4],
    pub uri: String,
}

/// Runs a JSON plan. Returns an empty string on success, otherwise a readable error.
/// Never panics.
pub fn compose_json(plan_json: &str) -> String {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let plan: Plan = serde_json::from_str(plan_json).map_err(|e| format!("invalid export plan: {e}"))?;
        compose(&plan)
    }));
    match result {
        Ok(Ok(())) => String::new(),
        Ok(Err(message)) => message,
        Err(panic) => {
            let detail = panic
                .downcast_ref::<&str>()
                .map(|s| s.to_string())
                .or_else(|| panic.downcast_ref::<String>().cloned())
                .unwrap_or_default();
            format!("PDF composition failed: {detail}")
        }
    }
}

/// Builds the output file described by `plan`.
pub fn compose(plan: &Plan) -> Result<(), String> {
    if plan.pages.is_empty() {
        return Err("the export contains no pages".into());
    }
    let mut composer = Composer::new(plan)?;
    composer.build_pages(plan)?;
    composer.add_plan_links(plan);
    composer.finish(plan)?;
    write_atomically(&mut composer.out, &plan.output)
}

/// A file pages are copied from, with its object id mapping into the output.
struct Source {
    pdf: LoadedPdf,
    /// Source object id → output object id.
    map: HashMap<ObjectId, ObjectId>,
    /// Source page index → output page that stands for it in links and destinations
    /// (its first occurrence).
    out_pages: HashMap<usize, ObjectId>,
}

struct Composer {
    out: Document,
    sources: Vec<Source>,
    /// Index into `sources` per plan page (`None` = overlay only).
    page_sources: Vec<Option<usize>>,
    overlay: Option<usize>,
    pages_id: ObjectId,
    out_page_ids: Vec<ObjectId>,
    /// Display geometry of each output page (for the plan's extra links).
    out_geometry: Vec<PageGeometry>,
    out_annots: Vec<Vec<Object>>,
    /// Shared `q` stream that opens the wrapper around original page content.
    open_stream: Option<ObjectId>,
}

impl Composer {
    fn new(plan: &Plan) -> Result<Composer, String> {
        let mut out = Document::with_version("1.7");
        let pages_id = out.new_object_id();
        let mut sources: Vec<Source> = Vec::new();
        let mut by_path: HashMap<&str, usize> = HashMap::new();
        let mut page_sources = Vec::with_capacity(plan.pages.len());
        let open = |path: &str, sources: &mut Vec<Source>| -> Result<usize, String> {
            let pdf = doc::load(path)?;
            if pdf.locked {
                return Err(format!("{path} is password protected"));
            }
            sources.push(Source { pdf, map: HashMap::new(), out_pages: HashMap::new() });
            Ok(sources.len() - 1)
        };
        for page in &plan.pages {
            match page.source.as_deref() {
                Some(path) => {
                    let index = match by_path.get(path) {
                        Some(i) => *i,
                        None => {
                            let i = open(path, &mut sources)?;
                            by_path.insert(path, i);
                            i
                        }
                    };
                    sources[index].pdf.page(page.source_page)?;
                    page_sources.push(Some(index));
                }
                None => page_sources.push(None),
            }
        }
        let overlay = match plan.overlay.as_deref() {
            Some(path) => Some(open(path, &mut sources)?),
            None => None,
        };
        if let Some(index) = overlay {
            let available = sources[index].pdf.pages.len();
            for (i, source) in page_sources.iter().enumerate() {
                if source.is_none() && i >= available {
                    return Err(format!("the overlay has {available} pages but page {} needs one", i + 1));
                }
            }
        } else if page_sources.iter().any(Option::is_none) {
            return Err("pages without a source need an overlay".into());
        }

        let out_page_ids: Vec<ObjectId> = plan.pages.iter().map(|_| out.new_object_id()).collect();
        for (i, page) in plan.pages.iter().enumerate() {
            if let Some(index) = page_sources[i] {
                sources[index].out_pages.entry(page.source_page as usize).or_insert(out_page_ids[i]);
            } else if let Some(index) = overlay {
                sources[index].out_pages.entry(i).or_insert(out_page_ids[i]);
            }
        }
        Ok(Composer {
            out,
            sources,
            page_sources,
            overlay,
            pages_id,
            out_page_ids,
            out_geometry: Vec::with_capacity(plan.pages.len()),
            out_annots: vec![Vec::new(); plan.pages.len()],
            open_stream: None,
        })
    }

    fn build_pages(&mut self, plan: &Plan) -> Result<(), String> {
        for (i, page) in plan.pages.iter().enumerate() {
            match self.page_sources[i] {
                Some(src) => self.build_source_page(i, src, page.source_page as usize)?,
                None => {
                    let overlay = self.overlay.ok_or("pages without a source need an overlay")?;
                    self.build_plain_page(i, overlay)?;
                }
            }
        }
        Ok(())
    }

    /// Output page `i` = page `page_index` of source `src` + overlay page `i` on top.
    fn build_source_page(&mut self, i: usize, src: usize, page_index: usize) -> Result<(), String> {
        let out_id = self.out_page_ids[i];
        let source_page = self.sources[src].pdf.pages[page_index];
        let geometry = doc::page_geometry(&self.sources[src].pdf.doc, source_page);

        let mut page = self.copy_page_dict(src, source_page, &geometry);
        let mut resources = self.copy_resources(src, source_page);
        let mut xobjects = take_xobject_dict(&mut resources, &self.out);

        // Original content, wrapped so its graphics state cannot leak into the overlay.
        let mut contents = vec![Object::Reference(self.open_stream())];
        for content_id in self.sources[src].pdf.doc.get_page_contents(source_page) {
            contents.push(self.import_ref(src, content_id));
        }
        let mut tail = b"\nQ\n".to_vec();

        // Annotations; form fields are flattened into the page content.
        let (annots, widgets) = self.copy_annotations(src, source_page, out_id);
        for (n, (form, matrix)) in widgets.into_iter().enumerate() {
            let name = unique_name(&xobjects, &format!("BnField{n}"));
            xobjects.set(name.clone(), form);
            tail.extend(draw_form(&name, &matrix));
        }

        // Overlay on top, mapped onto the display space of the source page.
        if let Some(overlay) = self.overlay {
            if let Some((form, overlay_geometry)) = self.overlay_form(overlay, i)? {
                let (ow, oh) = overlay_geometry.display_size();
                let (dw, dh) = geometry.display_size();
                let matrix = overlay_geometry
                    .user_to_display()
                    .then(&Matrix::scale(dw / ow, dh / oh))
                    .then(&geometry.display_to_user());
                let name = unique_name(&xobjects, "BnOverlay");
                xobjects.set(name.clone(), form);
                tail.extend(draw_form(&name, &matrix));
            }
        }

        if !xobjects.is_empty() {
            resources.set("XObject", Object::Dictionary(xobjects));
        }
        let mut tail_stream = Stream::new(Dictionary::new(), tail);
        let _ = tail_stream.compress();
        contents.push(Object::Reference(self.out.add_object(tail_stream)));

        page.set("Resources", Object::Dictionary(resources));
        page.set("Contents", Object::Array(contents));
        self.out_annots[i] = annots;
        self.out.objects.insert(out_id, Object::Dictionary(page));
        self.out_geometry.push(geometry);
        Ok(())
    }

    /// Output page `i` = overlay page `i` as it is.
    fn build_plain_page(&mut self, i: usize, overlay: usize) -> Result<(), String> {
        let out_id = self.out_page_ids[i];
        let source_page = self.sources[overlay].pdf.pages[i];
        let geometry = doc::page_geometry(&self.sources[overlay].pdf.doc, source_page);
        let mut page = self.copy_page_dict(overlay, source_page, &geometry);
        let resources = self.copy_resources(overlay, source_page);
        let contents: Vec<Object> = self.sources[overlay]
            .pdf
            .doc
            .get_page_contents(source_page)
            .into_iter()
            .map(|id| self.import_ref(overlay, id))
            .collect();
        let (annots, _) = self.copy_annotations(overlay, source_page, out_id);
        page.set("Resources", Object::Dictionary(resources));
        page.set("Contents", Object::Array(contents));
        self.out_annots[i] = annots;
        self.out.objects.insert(out_id, Object::Dictionary(page));
        self.out_geometry.push(geometry);
        Ok(())
    }

    /// New page dictionary with the inheritable attributes resolved.
    fn copy_page_dict(&mut self, src: usize, page_id: ObjectId, geometry: &PageGeometry) -> Dictionary {
        const DROPPED: [&[u8]; 14] = [
            b"Type", b"Parent", b"Annots", b"Contents", b"Resources", b"MediaBox", b"CropBox", b"Rotate", b"B",
            b"StructParents", b"AA", b"PieceInfo", b"Tabs", b"Thumb",
        ];
        let source = &self.sources[src].pdf.doc;
        let mut copied = Dictionary::new();
        if let Ok(original) = source.get_dictionary(page_id) {
            for (key, value) in original.iter() {
                if !DROPPED.contains(&key.as_slice()) {
                    copied.set(key.clone(), value.clone());
                }
            }
        }
        let media = doc::inherited(source, page_id, b"MediaBox").and_then(|o| doc::rect(source, o)).unwrap_or(geometry.view_box);
        let mut page = match self.import_object(src, Object::Dictionary(copied)) {
            Object::Dictionary(d) => d,
            _ => Dictionary::new(),
        };
        page.set("Type", Object::Name(b"Page".to_vec()));
        page.set("Parent", Object::Reference(self.pages_id));
        page.set("MediaBox", rect_object(&media));
        if geometry.view_box != media {
            page.set("CropBox", rect_object(&geometry.view_box));
        }
        if geometry.rotate != 0 {
            page.set("Rotate", Object::Integer(geometry.rotate as i64));
        }
        page
    }

    /// The page's (possibly inherited) resources as a new direct dictionary.
    fn copy_resources(&mut self, src: usize, page_id: ObjectId) -> Dictionary {
        let resources = doc::page_resources(&self.sources[src].pdf.doc, page_id).cloned().unwrap_or_default();
        match self.import_object(src, Object::Dictionary(resources)) {
            Object::Dictionary(d) => d,
            _ => Dictionary::new(),
        }
    }

    /// Form XObject made from overlay page `i`, or `None` when that page draws nothing.
    fn overlay_form(&mut self, overlay: usize, i: usize) -> Result<Option<(Object, PageGeometry)>, String> {
        let Some(&page_id) = self.sources[overlay].pdf.pages.get(i) else { return Ok(None) };
        let source = &self.sources[overlay].pdf.doc;
        let geometry = doc::page_geometry(source, page_id);
        let content = source
            .get_page_content_with_limit(page_id, MAX_CONTENT_BYTES)
            .map_err(|e| format!("cannot read overlay page {}: {e}", i + 1))?;
        if content.iter().all(u8::is_ascii_whitespace) {
            return Ok(None);
        }
        let group = source.get_dictionary(page_id).ok().and_then(|p| p.get(b"Group").ok()).cloned();
        let resources = self.copy_resources(overlay, page_id);
        let mut dict = Dictionary::new();
        dict.set("Type", Object::Name(b"XObject".to_vec()));
        dict.set("Subtype", Object::Name(b"Form".to_vec()));
        dict.set("FormType", Object::Integer(1));
        dict.set("BBox", rect_object(&geometry.view_box));
        dict.set("Resources", Object::Dictionary(resources));
        if let Some(group) = group {
            let group = self.import_object(overlay, group);
            dict.set("Group", group);
        }
        let mut stream = Stream::new(dict, content);
        let _ = stream.compress();
        Ok(Some((Object::Reference(self.out.add_object(stream)), geometry)))
    }

    /// Copies the annotations of a source page for output page `out_page`. Returns the
    /// annotation references and the flattened form fields (appearance form + placement).
    fn copy_annotations(&mut self, src: usize, page_id: ObjectId, out_page: ObjectId) -> (Vec<Object>, Vec<(Object, Matrix)>) {
        const HIDDEN: i64 = 2;
        const NO_VIEW: i64 = 32;
        let mut annots = Vec::new();
        let mut widgets = Vec::new();
        let entries: Vec<Dictionary> = {
            let d = &self.sources[src].pdf.doc;
            let Ok(page) = d.get_dictionary(page_id) else { return (annots, widgets) };
            match doc::get(d, page, b"Annots") {
                Some(Object::Array(items)) => items.iter().filter_map(|a| doc::as_dict(d, a).cloned()).collect(),
                _ => Vec::new(),
            }
        };
        for annot in entries {
            let (subtype, flags) = {
                let d = &self.sources[src].pdf.doc;
                (
                    doc::get_name(d, &annot, b"Subtype").map(<[u8]>::to_vec).unwrap_or_default(),
                    doc::get_number(d, &annot, b"F").unwrap_or(0.0) as i64,
                )
            };
            if flags & (HIDDEN | NO_VIEW) != 0 || subtype == b"Popup" {
                continue;
            }
            if subtype == b"Widget" {
                if let Some(widget) = self.flatten_widget(src, &annot) {
                    widgets.push(widget);
                }
                continue;
            }
            let mut copy = annot.clone();
            for key in [b"P".as_slice(), b"Popup", b"Parent", b"StructParent", b"IRT"] {
                copy.remove(key);
            }
            if subtype == b"Link" {
                // Internal jumps: rewrite to an explicit destination on an output page, or drop.
                let internal = {
                    let pdf = &self.sources[src].pdf;
                    let is_goto = doc::get_dict(&pdf.doc, &annot, b"A")
                        .is_some_and(|a| doc::get_name(&pdf.doc, a, b"S") == Some(b"GoTo"));
                    if annot.has(b"Dest") || is_goto {
                        let dest = doc::item_dest(&pdf.doc, &annot).and_then(|dest| {
                            let page = doc::dest_page(pdf, dest)?;
                            Some((self.sources[src].out_pages.get(&page).copied()?, dest.iter().skip(1).cloned().collect::<Vec<_>>()))
                        });
                        Some(dest)
                    } else {
                        None
                    }
                };
                match internal {
                    Some(None) => continue,
                    Some(Some((target, rest))) => {
                        copy.remove(b"A");
                        copy.remove(b"Dest");
                        let rest = match self.import_object(src, Object::Array(rest)) {
                            Object::Array(a) => a,
                            _ => Vec::new(),
                        };
                        let mut dest = vec![Object::Reference(target)];
                        dest.extend(rest);
                        let mut imported = match self.import_object(src, Object::Dictionary(copy)) {
                            Object::Dictionary(d) => d,
                            _ => continue,
                        };
                        imported.set("Dest", Object::Array(dest));
                        imported.set("P", Object::Reference(out_page));
                        annots.push(Object::Reference(self.out.add_object(imported)));
                        continue;
                    }
                    None => {}
                }
            }
            if let Object::Dictionary(mut imported) = self.import_object(src, Object::Dictionary(copy)) {
                imported.set("P", Object::Reference(out_page));
                annots.push(Object::Reference(self.out.add_object(imported)));
            }
        }
        (annots, widgets)
    }

    /// Appearance stream of a form field and the matrix that places it on the page.
    fn flatten_widget(&mut self, src: usize, annot: &Dictionary) -> Option<(Object, Matrix)> {
        let (appearance_id, placement) = {
            let d = &self.sources[src].pdf.doc;
            let ap = doc::get_dict(d, annot, b"AP")?;
            let normal = ap.get(b"N").ok()?;
            let appearance_id = match normal {
                Object::Reference(id) => match d.get_object(*id).ok()? {
                    Object::Stream(_) => *id,
                    Object::Dictionary(states) => {
                        let state = doc::get_name(d, annot, b"AS")?;
                        states.get(state).ok()?.as_reference().ok()?
                    }
                    _ => return None,
                },
                Object::Dictionary(states) => {
                    let state = doc::get_name(d, annot, b"AS")?;
                    states.get(state).ok()?.as_reference().ok()?
                }
                _ => return None,
            };
            let Object::Stream(form) = d.get_object(appearance_id).ok()? else { return None };
            let bbox = form.dict.get(b"BBox").ok().and_then(|o| doc::rect(d, o))?;
            let form_matrix = match doc::get(d, &form.dict, b"Matrix") {
                Some(Object::Array(v)) if v.len() == 6 => {
                    let n: Vec<f64> = v.iter().map(|o| doc::number(d, o).unwrap_or(0.0)).collect();
                    Matrix::new(n[0], n[1], n[2], n[3], n[4], n[5])
                }
                _ => Matrix::IDENTITY,
            };
            let rect = annot.get(b"Rect").ok().and_then(|o| doc::rect(d, o))?;
            let transformed = form_matrix.apply_rect(&bbox);
            if transformed.is_empty() || rect.is_empty() {
                return None;
            }
            // PDF 32000-1, 12.5.5: fit the transformed bounding box into the annotation rect.
            let placement = Matrix::translate(-transformed.x0, -transformed.y0)
                .then(&Matrix::scale(rect.width() / transformed.width(), rect.height() / transformed.height()))
                .then(&Matrix::translate(rect.x0, rect.y0));
            (appearance_id, placement)
        };
        let form = self.import_ref(src, appearance_id);
        if let Object::Reference(id) = form {
            if let Ok(Object::Stream(stream)) = self.out.get_object_mut(id) {
                stream.dict.set("Type", Object::Name(b"XObject".to_vec()));
                stream.dict.set("Subtype", Object::Name(b"Form".to_vec()));
            }
        }
        Some((form, placement))
    }

    fn add_plan_links(&mut self, plan: &Plan) {
        for link in &plan.links {
            let (Some(&page_id), Some(geometry)) = (self.out_page_ids.get(link.page), self.out_geometry.get(link.page)) else {
                continue;
            };
            let [l, t, r, b] = link.rect;
            let display = Rect::from_corners(l, t, r, b);
            if !display.is_finite() || display.is_empty() || link.uri.trim().is_empty() {
                continue;
            }
            let user = geometry.rect_to_user(&display);
            let mut action = Dictionary::new();
            action.set("S", Object::Name(b"URI".to_vec()));
            action.set("URI", Object::string_literal(ascii_uri(link.uri.trim())));
            let mut annot = Dictionary::new();
            annot.set("Type", Object::Name(b"Annot".to_vec()));
            annot.set("Subtype", Object::Name(b"Link".to_vec()));
            annot.set("Rect", rect_object(&user));
            annot.set("Border", Object::Array(vec![Object::Integer(0), Object::Integer(0), Object::Integer(0)]));
            annot.set("F", Object::Integer(4));
            annot.set("A", Object::Dictionary(action));
            annot.set("P", Object::Reference(page_id));
            let id = self.out.add_object(annot);
            self.out_annots[link.page].push(Object::Reference(id));
        }
    }

    fn finish(&mut self, plan: &Plan) -> Result<(), String> {
        for (i, annots) in std::mem::take(&mut self.out_annots).into_iter().enumerate() {
            if annots.is_empty() {
                continue;
            }
            if let Ok(Object::Dictionary(page)) = self.out.get_object_mut(self.out_page_ids[i]) {
                page.set("Annots", Object::Array(annots));
            }
        }

        let mut pages = Dictionary::new();
        pages.set("Type", Object::Name(b"Pages".to_vec()));
        pages.set("Kids", Object::Array(self.out_page_ids.iter().map(|id| Object::Reference(*id)).collect()));
        pages.set("Count", Object::Integer(self.out_page_ids.len() as i64));
        self.out.objects.insert(self.pages_id, Object::Dictionary(pages));

        let mut catalog = Dictionary::new();
        catalog.set("Type", Object::Name(b"Catalog".to_vec()));
        catalog.set("Pages", Object::Reference(self.pages_id));
        if let Some(src) = self.single_complete_source(plan) {
            let original = self.sources[src].pdf.doc.catalog().ok().cloned().unwrap_or_default();
            for key in [b"Names".as_slice(), b"Dests", b"Outlines", b"PageLabels", b"PageMode"] {
                if let Ok(value) = original.get(key) {
                    let imported = self.import_object(src, value.clone());
                    catalog.set(key.to_vec(), imported);
                }
            }
        }
        let catalog_id = self.out.add_object(catalog);

        let mut info = Dictionary::new();
        if let Some(title) = plan.title.as_deref().map(str::trim).filter(|t| !t.is_empty()) {
            info.set("Title", doc::encode_text_string(title));
        }
        info.set("Producer", Object::string_literal("BetterNotes"));
        info.set("Creator", Object::string_literal("BetterNotes"));
        let info_id = self.out.add_object(info);

        self.out.trailer.set("Root", Object::Reference(catalog_id));
        self.out.trailer.set("Info", Object::Reference(info_id));
        self.out.prune_objects();
        Ok(())
    }

    /// The source whose pages are all kept in their original order (and nothing else is
    /// exported); only then are its outline and named destinations carried over.
    fn single_complete_source(&self, plan: &Plan) -> Option<usize> {
        let first = self.page_sources.first().copied().flatten()?;
        let complete = self.page_sources.iter().all(|s| *s == Some(first))
            && plan.pages.iter().enumerate().all(|(i, p)| p.source_page == i as i64)
            && plan.pages.len() == self.sources[first].pdf.pages.len();
        complete.then_some(first)
    }

    fn open_stream(&mut self) -> ObjectId {
        if let Some(id) = self.open_stream {
            return id;
        }
        let id = self.out.add_object(Stream::new(Dictionary::new(), b"q\n".to_vec()));
        self.open_stream = Some(id);
        id
    }

    fn import_ref(&mut self, src: usize, id: ObjectId) -> Object {
        self.import_object(src, Object::Reference(id))
    }

    /// Deep-copies `object` (and everything it references) from source `src` into the output.
    fn import_object(&mut self, src: usize, object: Object) -> Object {
        import(&mut self.out, &mut self.sources[src], object)
    }
}

/// Copies `object` from `source` into `out`, following references iteratively.
fn import(out: &mut Document, source: &mut Source, mut object: Object) -> Object {
    let mut queue: Vec<(ObjectId, ObjectId)> = Vec::new();
    rewrite(out, source, &mut object, &mut queue);
    while let Some((old, new)) = queue.pop() {
        let mut copy = source.pdf.doc.get_object(old).cloned().unwrap_or(Object::Null);
        rewrite(out, source, &mut copy, &mut queue);
        out.objects.insert(new, copy);
    }
    object
}

/// Replaces every reference inside `object` by its output id (allocating ids for objects not
/// copied yet and queueing them). References to pages become the output page that stands for
/// them, or null; page tree nodes are never copied.
fn rewrite(out: &mut Document, source: &mut Source, object: &mut Object, queue: &mut Vec<(ObjectId, ObjectId)>) {
    match object {
        Object::Reference(id) => *object = map_ref(out, source, *id, queue),
        Object::Array(items) => items.iter_mut().for_each(|item| rewrite(out, source, item, queue)),
        Object::Dictionary(dict) => dict.iter_mut().for_each(|(_, v)| rewrite(out, source, v, queue)),
        Object::Stream(stream) => {
            let length = stream.content.len() as i64;
            stream.dict.set("Length", Object::Integer(length));
            stream.dict.iter_mut().for_each(|(_, v)| rewrite(out, source, v, queue));
        }
        _ => {}
    }
}

fn map_ref(out: &mut Document, source: &mut Source, id: ObjectId, queue: &mut Vec<(ObjectId, ObjectId)>) -> Object {
    if let Some(index) = source.pdf.page_index.get(&id) {
        return source.out_pages.get(index).map_or(Object::Null, |p| Object::Reference(*p));
    }
    if let Some(new) = source.map.get(&id) {
        return Object::Reference(*new);
    }
    match source.pdf.doc.get_object(id) {
        Err(_) => return Object::Null,
        Ok(Object::Dictionary(d)) if d.has_type(b"Pages") || d.has_type(b"Page") => return Object::Null,
        Ok(_) => {}
    }
    let new = out.new_object_id();
    source.map.insert(id, new);
    queue.push((id, new));
    Object::Reference(new)
}

/// Removes the `/XObject` sub-dictionary from `resources` and returns it as a direct (already
/// imported) dictionary so names can be added without touching shared objects.
fn take_xobject_dict(resources: &mut Dictionary, out: &Document) -> Dictionary {
    match resources.remove(b"XObject") {
        Some(Object::Dictionary(d)) => d,
        // Already imported: the referenced object lives in the output document.
        Some(Object::Reference(id)) => match out.get_object(id) {
            Ok(Object::Dictionary(d)) => d.clone(),
            _ => Dictionary::new(),
        },
        _ => Dictionary::new(),
    }
}

fn unique_name(dict: &Dictionary, base: &str) -> Vec<u8> {
    let mut name = base.as_bytes().to_vec();
    let mut n = 1;
    while dict.has(&name) {
        name = format!("{base}_{n}").into_bytes();
        n += 1;
    }
    name
}

fn draw_form(name: &[u8], m: &Matrix) -> Vec<u8> {
    let mut out = b"q ".to_vec();
    for v in m.to_array() {
        out.extend(format_number(v).into_bytes());
        out.push(b' ');
    }
    out.extend(b"cm /");
    out.extend(name);
    out.extend(b" Do Q\n");
    out
}

fn format_number(v: f64) -> String {
    if !v.is_finite() {
        return "0".into();
    }
    let s = format!("{v:.6}");
    let s = s.trim_end_matches('0').trim_end_matches('.');
    if s == "-0" || s.is_empty() {
        "0".into()
    } else {
        s.to_string()
    }
}

fn rect_object(r: &Rect) -> Object {
    Object::Array(
        [r.x0, r.y0, r.x1, r.y1]
            .iter()
            .map(|v| {
                let rounded = (v * 1000.0).round() / 1000.0;
                if rounded.fract() == 0.0 && rounded.abs() < 1e15 {
                    Object::Integer(rounded as i64)
                } else {
                    Object::Real(rounded as f32)
                }
            })
            .collect(),
    )
}

/// URIs in PDF are 7-bit ASCII; percent-encodes everything else.
fn ascii_uri(uri: &str) -> Vec<u8> {
    let mut out = Vec::with_capacity(uri.len());
    for b in uri.bytes() {
        if (0x21..0x7F).contains(&b) {
            out.push(b);
        } else {
            out.extend(format!("%{b:02X}").into_bytes());
        }
    }
    out
}

/// Writes the document to a temporary file next to `path` and renames it into place.
fn write_atomically(document: &mut Document, path: &str) -> Result<(), String> {
    let tmp = format!("{path}.part");
    let result = (|| -> Result<(), String> {
        let file = File::create(&tmp).map_err(|e| format!("cannot create {path}: {e}"))?;
        let mut writer = BufWriter::new(file);
        document.save_to(&mut writer).map_err(|e| format!("cannot write {path}: {e}"))?;
        writer.flush().map_err(|e| format!("cannot write {path}: {e}"))?;
        writer.into_inner().map_err(|e| format!("cannot write {path}: {e}"))?.sync_all().ok();
        fs::rename(&tmp, path).map_err(|e| format!("cannot write {path}: {e}"))
    })();
    if result.is_err() {
        let _ = fs::remove_file(&tmp);
    }
    result
}

/// All object ids referenced anywhere in `doc` (trailer included) that do not exist.
pub fn dangling_references(doc: &Document) -> Vec<ObjectId> {
    fn walk(object: &Object, doc: &Document, missing: &mut HashSet<ObjectId>) {
        match object {
            Object::Reference(id) => {
                if !doc.objects.contains_key(id) {
                    missing.insert(*id);
                }
            }
            Object::Array(items) => items.iter().for_each(|o| walk(o, doc, missing)),
            Object::Dictionary(d) => d.iter().for_each(|(_, o)| walk(o, doc, missing)),
            Object::Stream(s) => s.dict.iter().for_each(|(_, o)| walk(o, doc, missing)),
            _ => {}
        }
    }
    let mut missing = HashSet::new();
    doc.objects.values().for_each(|o| walk(o, doc, &mut missing));
    doc.trailer.iter().for_each(|(_, o)| walk(o, doc, &mut missing));
    let mut list: Vec<ObjectId> = missing.into_iter().collect();
    list.sort();
    list
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn numbers_and_uris_are_formatted_for_pdf() {
        assert_eq!(format_number(1.0), "1");
        assert_eq!(format_number(-0.0000001), "0");
        assert_eq!(format_number(0.5), "0.5");
        assert_eq!(format_number(-12.25), "-12.25");
        assert_eq!(ascii_uri("https://example.org/ä b"), b"https://example.org/%C3%A4%20b".to_vec());
    }

    #[test]
    fn unique_names_avoid_collisions() {
        let mut dict = Dictionary::new();
        dict.set("BnOverlay", Object::Null);
        dict.set("BnOverlay_1", Object::Null);
        assert_eq!(unique_name(&dict, "BnOverlay"), b"BnOverlay_2".to_vec());
        assert_eq!(unique_name(&dict, "Other"), b"Other".to_vec());
    }
}
