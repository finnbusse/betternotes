mod common;

use bn_pdf::geometry::Matrix;
use bn_pdf::{compose, doc, inspect, text};
use common::*;
use lopdf::content::Content;
use lopdf::{Document, Object, ObjectId};
use serde_json::{json, Value};

fn source_fixture(dir: &std::path::Path) -> String {
    let path = dir.join("source.pdf");
    write_source(&path);
    path_str(&path)
}

#[test]
fn inspect_reports_display_sizes_title_and_outline() {
    let dir = temp_dir("inspect");
    let source = source_fixture(&dir);
    let info: Value = serde_json::from_str(&bn_pdf::inspect_json(&source).unwrap()).unwrap();
    assert_eq!(info["pageCount"], 4);
    assert_eq!(info["encrypted"], false);
    assert_eq!(info["title"], "Fixture Title");
    let sizes: Vec<(f64, f64)> = info["pages"]
        .as_array()
        .unwrap()
        .iter()
        .map(|p| (p["w"].as_f64().unwrap(), p["h"].as_f64().unwrap()))
        .collect();
    assert_eq!(sizes, vec![(600.0, 800.0), (600.0, 500.0), (300.0, 400.0), (800.0, 600.0)]);
    assert_eq!(
        info["outline"],
        json!([
            {"title": "Intro", "page": 0, "level": 0},
            {"title": "Sub", "page": 1, "level": 1},
            {"title": "Chapter 2", "page": 3, "level": 0},
        ])
    );
}

#[test]
fn inspect_flags_password_protected_files_and_rejects_garbage() {
    let dir = temp_dir("encrypted");
    let path = dir.join("locked.pdf");
    write_encrypted(&path);
    let info: Value = serde_json::from_str(&bn_pdf::inspect_json(&path_str(&path)).unwrap()).unwrap();
    assert_eq!(info["encrypted"], true);
    assert_eq!(info["pageCount"], 0);
    assert!(bn_pdf::page_links_json(&path_str(&path), 0).is_err());

    let garbage = dir.join("garbage.pdf");
    std::fs::write(&garbage, b"this is not a pdf at all").unwrap();
    assert!(bn_pdf::inspect_json(&path_str(&garbage)).is_err());
    assert!(bn_pdf::inspect_json(&path_str(&dir.join("missing.pdf"))).is_err());
}

#[test]
fn links_are_resolved_and_converted_to_display_space() {
    let dir = temp_dir("links");
    let source = source_fixture(&dir);
    let links: Value = serde_json::from_str(&bn_pdf::page_links_json(&source, 0).unwrap()).unwrap();
    assert_eq!(
        links,
        json!([
            {"l": 72.0, "t": 90.0, "r": 200.0, "b": 110.0, "uri": "https://example.org/hello"},
            {"l": 72.0, "t": 180.0, "r": 172.0, "b": 200.0, "page": 2},
            {"l": 72.0, "t": 280.0, "r": 172.0, "b": 300.0, "page": 3},
            {"l": 72.0, "t": 380.0, "r": 172.0, "b": 400.0, "page": 0},
        ])
    );
    // Rotate 90 with crop box origin (50, 100): display x = y - 100, display y = x - 50.
    let rotated: Value = serde_json::from_str(&bn_pdf::page_links_json(&source, 1).unwrap()).unwrap();
    assert_eq!(rotated, json!([{"l": 100.0, "t": 50.0, "r": 160.0, "b": 100.0, "uri": "https://example.org/rotated"}]));
    assert_eq!(bn_pdf::page_links_json(&source, 2).unwrap(), "[]");
    assert!(bn_pdf::page_links_json(&source, 4).is_err());
    assert!(bn_pdf::page_links_json(&source, -1).is_err());
}

#[test]
fn text_is_extracted_per_page_with_word_breaks() {
    let dir = temp_dir("text");
    let source = source_fixture(&dir);
    let texts: Vec<String> = serde_json::from_str(&bn_pdf::extract_text_json(&source, 0, 6)).unwrap();
    assert_eq!(texts, vec!["Hello World Kerning Two Words", "Rotated page", "Upside down", "Inside form", "", ""]);
    let middle: Vec<String> = serde_json::from_str(&bn_pdf::extract_text_json(&source, 1, 2)).unwrap();
    assert_eq!(middle, vec!["Rotated page"]);

    let garbage = dir.join("garbage.pdf");
    std::fs::write(&garbage, b"%PDF-1.4\n1 0 obj << /Type /Catalog >> broken").unwrap();
    assert_eq!(bn_pdf::extract_text_json(&path_str(&garbage), 0, 2), r#"["",""]"#);
    assert_eq!(bn_pdf::extract_text_json(&path_str(&dir.join("missing.pdf")), 0, 1), r#"[""]"#);
    assert_eq!(bn_pdf::extract_text_json(&source, 3, 1), "[]");
    assert_eq!(text::extract_text(&source, -2, 1), vec![String::new(), String::new(), "Hello World Kerning Two Words".to_string()]);
}

fn page_ids(document: &Document) -> Vec<ObjectId> {
    document.page_iter().collect()
}

fn xobject_names(document: &Document, page: ObjectId) -> Vec<String> {
    let resources = doc::page_resources(document, page).unwrap();
    match doc::get_dict(document, resources, b"XObject") {
        Some(x) => x.iter().map(|(k, _)| String::from_utf8_lossy(k).into_owned()).collect(),
        None => Vec::new(),
    }
}

fn annotations(document: &Document, page: ObjectId) -> Vec<lopdf::Dictionary> {
    let dict = document.get_dictionary(page).unwrap();
    match doc::get(document, dict, b"Annots") {
        Some(Object::Array(items)) => items.iter().map(|a| doc::as_dict(document, a).unwrap().clone()).collect(),
        _ => Vec::new(),
    }
}

/// The `cm` matrix applied right before `/name Do` on a page.
fn form_matrix(document: &Document, page: ObjectId, name: &str) -> Option<Matrix> {
    let content = Content::decode(&document.get_page_content(page)).unwrap();
    let mut last_cm = None;
    for op in &content.operations {
        match op.operator.as_str() {
            "cm" => {
                let v: Vec<f64> = op.operands.iter().map(|o| o.as_float().unwrap() as f64).collect();
                last_cm = Some(Matrix::new(v[0], v[1], v[2], v[3], v[4], v[5]));
            }
            "Do" if op.operands[0].as_name().unwrap() == name.as_bytes() => return last_cm,
            _ => {}
        }
    }
    None
}

fn assert_close(a: (f64, f64), b: (f64, f64)) {
    assert!((a.0 - b.0).abs() < 0.01 && (a.1 - b.1).abs() < 0.01, "{a:?} != {b:?}");
}

#[test]
fn compose_keeps_every_page_and_maps_the_overlay_onto_display_space() {
    let dir = temp_dir("compose-full");
    let source = source_fixture(&dir);
    let overlay = dir.join("overlay.pdf");
    // Integer sizes, as PdfDocument writes them (one of them deliberately off by a few pt).
    write_overlay(&overlay, &[(600, 800), (600, 500), (300, 400), (790, 590)]);
    let output = dir.join("out.pdf");
    let plan = json!({
        "output": path_str(&output),
        "overlay": path_str(&overlay),
        "title": "Exported – Notizen",
        "pages": (0..4).map(|i| json!({"source": source, "sourcePage": i})).collect::<Vec<_>>(),
        "links": [{"page": 1, "rect": [10.0, 20.0, 110.0, 40.0], "uri": "https://example.org/added"}],
    });
    assert_eq!(bn_pdf::compose_json(&plan.to_string()), "");

    let out = Document::load(&output).unwrap();
    assert!(compose::dangling_references(&out).is_empty(), "{:?}", compose::dangling_references(&out));
    let pages = page_ids(&out);
    assert_eq!(pages.len(), 4);

    let info: Value = serde_json::from_str(&bn_pdf::inspect_json(&path_str(&output)).unwrap()).unwrap();
    assert_eq!(info["title"], "Exported – Notizen");
    assert_eq!(info["pages"], json!([{"w": 600.0, "h": 800.0}, {"w": 600.0, "h": 500.0}, {"w": 300.0, "h": 400.0}, {"w": 800.0, "h": 600.0}]));
    // Named destinations and outline survive because every page is kept in order.
    assert_eq!(info["outline"].as_array().unwrap().len(), 3);
    let catalog = out.catalog().unwrap();
    assert!(catalog.has(b"Names") && catalog.has(b"Dests") && catalog.has(b"Outlines"));
    let producer = doc::get(&out, doc::as_dict(&out, out.trailer.get(b"Info").unwrap()).unwrap(), b"Producer").unwrap();
    assert_eq!(producer.as_str().unwrap(), b"BetterNotes");

    let overlay_sizes = [(600.0, 800.0), (600.0, 500.0), (300.0, 400.0), (790.0, 590.0)];
    for (i, page) in pages.iter().enumerate() {
        // Every content stream parses and the original text is still there.
        Content::decode(&out.get_page_content(*page)).unwrap();
        assert!(xobject_names(&out, *page).contains(&"BnOverlay".to_string()), "page {i}");
        // The overlay's top-left corner lands on the display origin, its bottom-right corner on
        // the display's bottom-right corner, whatever the rotation and crop box.
        let geometry = doc::page_geometry(&out, *page);
        let (dw, dh) = geometry.display_size();
        let (ow, oh) = overlay_sizes[i];
        let m = form_matrix(&out, *page, "BnOverlay").unwrap().then(&geometry.user_to_display());
        assert_close(m.apply(0.0, oh), (0.0, 0.0));
        assert_close(m.apply(ow, 0.0), (dw, dh));
        assert_close(m.apply(ow / 2.0, oh / 4.0), (dw / 2.0, dh * 0.75));
    }
    let texts: Vec<String> = serde_json::from_str(&bn_pdf::extract_text_json(&path_str(&output), 0, 4)).unwrap();
    assert!(texts[0].starts_with("Hello World"));
    assert!(texts[0].contains("Overlay ink"));
    assert!(texts[3].contains("Inside form"));

    // Links: originals (internal targets rewritten) plus the extra one.
    let links: Value = serde_json::from_str(&bn_pdf::page_links_json(&path_str(&output), 0).unwrap()).unwrap();
    let targets: Vec<Value> = links.as_array().unwrap().iter().map(|l| l.get("page").cloned().unwrap_or(l["uri"].clone())).collect();
    assert_eq!(targets, vec![json!("https://example.org/hello"), json!(2), json!(3), json!(0)]);
    let rotated: Value = serde_json::from_str(&bn_pdf::page_links_json(&path_str(&output), 1).unwrap()).unwrap();
    assert_eq!(
        rotated,
        json!([
            {"l": 100.0, "t": 50.0, "r": 160.0, "b": 100.0, "uri": "https://example.org/rotated"},
            {"l": 10.0, "t": 20.0, "r": 110.0, "b": 40.0, "uri": "https://example.org/added"},
        ])
    );
    for page in &pages {
        for annot in annotations(&out, *page) {
            assert_eq!(annot.get(b"P").unwrap().as_reference().unwrap(), *page);
        }
    }

    // The form field is flattened into the page content.
    assert!(annotations(&out, pages[2]).is_empty());
    assert!(xobject_names(&out, pages[2]).contains(&"BnField0".to_string()));
    let field = form_matrix(&out, pages[2], "BnField0").unwrap();
    assert_close(field.apply(0.0, 0.0), (50.0, 100.0));
    assert_close(field.apply(100.0, 20.0), (150.0, 120.0));
}

#[test]
fn compose_reorders_duplicates_and_mixes_sources() {
    let dir = temp_dir("compose-mixed");
    let source = source_fixture(&dir);
    let other = dir.join("other.pdf");
    write_overlay(&other, &[(200, 100)]);
    let overlay = dir.join("overlay.pdf");
    write_overlay(&overlay, &[(300, 400), (500, 700), (600, 800), (600, 800), (200, 100)]);
    let output = dir.join("mixed.pdf");
    let plan = json!({
        "output": path_str(&output),
        "overlay": path_str(&overlay),
        "title": "Mixed",
        "pages": [
            {"source": source, "sourcePage": 2},
            {"source": null},
            {"source": source, "sourcePage": 0},
            {"source": source, "sourcePage": 0},
            {"source": path_str(&other), "sourcePage": 0},
        ],
        "links": [{"page": 1, "rect": [0.0, 0.0, 50.0, 50.0], "uri": "https://example.org/blank"}],
    });
    assert_eq!(bn_pdf::compose_json(&plan.to_string()), "");
    let out = Document::load(&output).unwrap();
    assert!(compose::dangling_references(&out).is_empty());
    let pages = page_ids(&out);
    assert_eq!(pages.len(), 5);
    let info: Value = serde_json::from_str(&bn_pdf::inspect_json(&path_str(&output)).unwrap()).unwrap();
    assert_eq!(
        info["pages"],
        json!([{"w": 300.0, "h": 400.0}, {"w": 500.0, "h": 700.0}, {"w": 600.0, "h": 800.0}, {"w": 600.0, "h": 800.0}, {"w": 200.0, "h": 100.0}])
    );
    // Not a complete single source: no outline, no named destinations.
    assert_eq!(info["outline"], json!([]));
    assert!(!out.catalog().unwrap().has(b"Names"));

    // Source page 0 appears twice; the jump to source page 3 is dropped (page not exported),
    // jumps to pages 2 and 0 point to their first occurrence.
    for index in [2, 3] {
        let links: Value = serde_json::from_str(&bn_pdf::page_links_json(&path_str(&output), index).unwrap()).unwrap();
        let targets: Vec<Value> = links.as_array().unwrap().iter().map(|l| l.get("page").cloned().unwrap_or(l["uri"].clone())).collect();
        assert_eq!(targets, vec![json!("https://example.org/hello"), json!(0), json!(2)]);
    }
    let annots_a: Vec<_> = out.get_dictionary(pages[2]).unwrap().get(b"Annots").unwrap().as_array().unwrap().clone();
    let annots_b: Vec<_> = out.get_dictionary(pages[3]).unwrap().get(b"Annots").unwrap().as_array().unwrap().clone();
    assert!(annots_a.iter().all(|a| !annots_b.contains(a)), "duplicated pages need their own annotations");

    let blank: Value = serde_json::from_str(&bn_pdf::page_links_json(&path_str(&output), 1).unwrap()).unwrap();
    assert_eq!(blank, json!([{"l": 0.0, "t": 0.0, "r": 50.0, "b": 50.0, "uri": "https://example.org/blank"}]));
    let texts: Vec<String> = serde_json::from_str(&bn_pdf::extract_text_json(&path_str(&output), 0, 5)).unwrap();
    assert!(texts[0].contains("Upside down"));
    assert_eq!(texts[1], "Overlay ink");
    assert!(texts[4].contains("Overlay ink"));
}

#[test]
fn compose_without_sources_uses_overlay_pages() {
    let dir = temp_dir("compose-plain");
    let overlay = dir.join("overlay.pdf");
    write_overlay(&overlay, &[(595, 842), (842, 595)]);
    let output = dir.join("plain.pdf");
    let plan = json!({
        "output": path_str(&output),
        "overlay": path_str(&overlay),
        "title": "Plain",
        "pages": [{"source": null}, {"source": null}],
        "links": [],
    });
    assert_eq!(bn_pdf::compose_json(&plan.to_string()), "");
    let info = inspect::inspect(&path_str(&output)).unwrap();
    assert_eq!(info.page_count, 2);
    assert_eq!(info.title.as_deref(), Some("Plain"));
    assert!(compose::dangling_references(&Document::load(&output).unwrap()).is_empty());
}

#[test]
fn compose_reports_errors_instead_of_failing() {
    let dir = temp_dir("compose-errors");
    let source = source_fixture(&dir);
    let overlay = dir.join("overlay.pdf");
    write_overlay(&overlay, &[(600, 800)]);
    assert!(bn_pdf::compose_json("{not json").starts_with("invalid export plan"));
    let missing = json!({"output": path_str(&dir.join("a.pdf")), "overlay": path_str(&overlay),
        "pages": [{"source": path_str(&dir.join("nope.pdf")), "sourcePage": 0}]});
    assert!(!bn_pdf::compose_json(&missing.to_string()).is_empty());
    let bad_page = json!({"output": path_str(&dir.join("b.pdf")), "overlay": path_str(&overlay),
        "pages": [{"source": source, "sourcePage": 9}]});
    assert!(bn_pdf::compose_json(&bad_page.to_string()).contains("page 9"));
    let short_overlay = json!({"output": path_str(&dir.join("c.pdf")), "overlay": path_str(&overlay),
        "pages": [{"source": null}, {"source": null}]});
    assert!(!bn_pdf::compose_json(&short_overlay.to_string()).is_empty());
    let bad_output = json!({"output": path_str(&dir.join("no/such/dir/out.pdf")), "overlay": path_str(&overlay),
        "pages": [{"source": null}]});
    assert!(bn_pdf::compose_json(&bad_output.to_string()).contains("cannot create"));
    assert!(!dir.join("a.pdf").exists() && !dir.join("c.pdf").exists());
    let empty = json!({"output": path_str(&dir.join("d.pdf")), "pages": []});
    assert!(!bn_pdf::compose_json(&empty.to_string()).is_empty());
}

/// Writes the fixtures used by the app's JVM tests:
/// `BN_PDF_FIXTURE_DIR=… cargo test -p bn-pdf -- --ignored write_app_fixtures`.
#[test]
#[ignore]
fn write_app_fixtures() {
    let dir = std::path::PathBuf::from(std::env::var("BN_PDF_FIXTURE_DIR").expect("BN_PDF_FIXTURE_DIR"));
    std::fs::create_dir_all(&dir).unwrap();
    write_source(&dir.join("fixture.pdf"));
    write_encrypted(&dir.join("locked.pdf"));
}
