//! Programmatically generated fixture PDFs.
#![allow(dead_code)]

use std::path::{Path, PathBuf};

use lopdf::{dictionary, Document, Object, ObjectId, Stream, StringFormat};

pub fn temp_dir(name: &str) -> PathBuf {
    let dir = std::env::temp_dir().join(format!("bn-pdf-tests-{}-{name}", std::process::id()));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).unwrap();
    dir
}

pub fn path_str(path: &Path) -> String {
    path.to_str().unwrap().to_string()
}

fn rect(values: [f64; 4]) -> Object {
    Object::Array(values.iter().map(|v| Object::Real(*v as f32)).collect())
}

fn string(s: &str) -> Object {
    Object::String(s.as_bytes().to_vec(), StringFormat::Literal)
}

fn uri_link(r: [f64; 4], uri: &str) -> Object {
    Object::Dictionary(dictionary! {
        "Type" => "Annot",
        "Subtype" => "Link",
        "Rect" => rect(r),
        "A" => dictionary! { "S" => "URI", "URI" => string(uri) },
    })
}

/// Four page source document:
/// - page 0: inherited MediaBox `[0 0 600 800]` and resources, text, four links
///   (URI, explicit GoTo → page 2, named string dest `chap2` → page 3, named name dest
///   `intro` → page 0)
/// - page 1: CropBox `[50 100 550 700]`, `/Rotate 90`, kerned text, one URI link
/// - page 2: own MediaBox `[10 20 310 420]`, `/Rotate 180`, a form field with an appearance
/// - page 3: `/Rotate 270` inherited from an intermediate pages node, text inside a form XObject
///
/// Plus an outline, Info title and both kinds of named destinations.
pub fn write_source(path: &Path) {
    let mut doc = Document::with_version("1.7");
    let root_pages = doc.new_object_id();
    let mid_pages = doc.new_object_id();
    let page_ids: Vec<ObjectId> = (0..4).map(|_| doc.new_object_id()).collect();
    let font = doc.add_object(dictionary! { "Type" => "Font", "Subtype" => "Type1", "BaseFont" => "Helvetica" });

    // Page 0
    let c0 = doc.add_object(Stream::new(
        dictionary! {},
        b"BT /F1 12 Tf 72 700 Td (Hello) Tj 40 0 Td (World) Tj ET\nBT /F1 12 Tf 72 650 Td [(Kern) -50 (ing)] TJ 0 -20 Td [(Two) -400 (Words)] TJ ET\n0 0 1 rg 72 600 100 20 re f\n"
            .to_vec(),
    ));
    let goto = Object::Dictionary(dictionary! {
        "Type" => "Annot", "Subtype" => "Link", "Rect" => rect([72.0, 600.0, 172.0, 620.0]),
        "A" => dictionary! { "S" => "GoTo", "D" => vec![page_ids[2].into(), "Fit".into()] },
    });
    let named_string = Object::Dictionary(dictionary! {
        "Type" => "Annot", "Subtype" => "Link", "Rect" => rect([72.0, 500.0, 172.0, 520.0]),
        "Dest" => string("chap2"),
    });
    let named_name = doc.add_object(dictionary! {
        "Type" => "Annot", "Subtype" => "Link", "Rect" => rect([72.0, 400.0, 172.0, 420.0]),
        "A" => dictionary! { "S" => "GoTo", "D" => Object::Name(b"intro".to_vec()) },
    });
    doc.objects.insert(
        page_ids[0],
        Object::Dictionary(dictionary! {
            "Type" => "Page", "Parent" => root_pages, "Contents" => c0,
            "Annots" => vec![uri_link([72.0, 690.0, 200.0, 710.0], "https://example.org/hello"), goto, named_string, named_name.into()],
        }),
    );

    // Page 1
    let c1 = doc.add_object(Stream::new(dictionary! {}, b"BT /F1 12 Tf 100 600 Td (Rotated page) Tj ET\n".to_vec()));
    doc.objects.insert(
        page_ids[1],
        Object::Dictionary(dictionary! {
            "Type" => "Page", "Parent" => root_pages, "Contents" => vec![c1.into()],
            "CropBox" => rect([50.0, 100.0, 550.0, 700.0]), "Rotate" => 90,
            "Annots" => vec![uri_link([100.0, 200.0, 150.0, 260.0], "https://example.org/rotated")],
        }),
    );

    // Page 2: form field with an appearance stream
    let appearance = doc.add_object(Stream::new(
        dictionary! { "Type" => "XObject", "Subtype" => "Form", "BBox" => rect([0.0, 0.0, 100.0, 20.0]),
            "Resources" => dictionary! { "Font" => dictionary! { "F1" => font } } },
        b"BT /F1 10 Tf 2 6 Td (Field value) Tj ET".to_vec(),
    ));
    let widget = doc.add_object(dictionary! {
        "Type" => "Annot", "Subtype" => "Widget", "FT" => "Tx", "T" => string("name"),
        "Rect" => rect([50.0, 100.0, 150.0, 120.0]), "AP" => dictionary! { "N" => appearance },
    });
    let c2 = doc.add_object(Stream::new(dictionary! {}, b"BT /F2 12 Tf 30 380 Td (Upside down) Tj ET\n".to_vec()));
    doc.objects.insert(
        page_ids[2],
        Object::Dictionary(dictionary! {
            "Type" => "Page", "Parent" => root_pages, "Contents" => c2,
            "MediaBox" => rect([10.0, 20.0, 310.0, 420.0]), "Rotate" => 180,
            "Resources" => dictionary! { "Font" => dictionary! { "F2" => font } },
            "Annots" => vec![widget.into()],
        }),
    );

    // Page 3: text inside a form XObject, rotation inherited
    let form = doc.add_object(Stream::new(
        dictionary! { "Type" => "XObject", "Subtype" => "Form", "BBox" => rect([0.0, 0.0, 600.0, 800.0]),
            "Resources" => dictionary! { "Font" => dictionary! { "F9" => font } } },
        b"BT /F9 14 Tf 100 100 Td (Inside form) Tj ET".to_vec(),
    ));
    let c3 = doc.add_object(Stream::new(dictionary! {}, b"q /Fm1 Do Q".to_vec()));
    doc.objects.insert(
        page_ids[3],
        Object::Dictionary(dictionary! {
            "Type" => "Page", "Parent" => mid_pages, "Contents" => c3,
            "Resources" => dictionary! { "XObject" => dictionary! { "Fm1" => form } },
        }),
    );
    doc.objects.insert(
        mid_pages,
        Object::Dictionary(dictionary! {
            "Type" => "Pages", "Parent" => root_pages, "Kids" => vec![page_ids[3].into()], "Count" => 1, "Rotate" => 270,
        }),
    );
    doc.objects.insert(
        root_pages,
        Object::Dictionary(dictionary! {
            "Type" => "Pages",
            "Kids" => vec![page_ids[0].into(), page_ids[1].into(), page_ids[2].into(), mid_pages.into()],
            "Count" => 4,
            "MediaBox" => rect([0.0, 0.0, 600.0, 800.0]),
            "Resources" => dictionary! { "Font" => dictionary! { "F1" => font } },
        }),
    );

    // Outline: Intro (page 0) > Sub (page 1); Chapter 2 (named → page 3)
    let outlines = doc.new_object_id();
    let intro = doc.new_object_id();
    let sub = doc.new_object_id();
    let chapter = doc.new_object_id();
    doc.objects.insert(sub, Object::Dictionary(dictionary! { "Title" => string("Sub"), "Parent" => intro, "Dest" => vec![page_ids[1].into(), "Fit".into()] }));
    doc.objects.insert(
        intro,
        Object::Dictionary(dictionary! { "Title" => string("Intro"), "Parent" => outlines, "Next" => chapter, "First" => sub, "Last" => sub, "Count" => 1,
            "Dest" => Object::Name(b"intro".to_vec()) }),
    );
    doc.objects.insert(
        chapter,
        Object::Dictionary(dictionary! { "Title" => string("Chapter 2"), "Parent" => outlines, "Prev" => intro,
            "A" => dictionary! { "S" => "GoTo", "D" => string("chap2") } }),
    );
    doc.objects.insert(outlines, Object::Dictionary(dictionary! { "Type" => "Outlines", "First" => intro, "Last" => chapter, "Count" => 3 }));

    let catalog = doc.add_object(dictionary! {
        "Type" => "Catalog",
        "Pages" => root_pages,
        "Outlines" => outlines,
        "Dests" => dictionary! { "intro" => vec![page_ids[0].into(), "XYZ".into(), 0.into(), 800.into(), 0.into()] },
        "Names" => dictionary! { "Dests" => dictionary! { "Kids" => vec![Object::Dictionary(dictionary! {
            "Limits" => vec![string("a"), string("z")],
            "Names" => vec![string("chap2"), vec![page_ids[3].into(), "Fit".into()].into()],
        })] } },
    });
    let info = doc.add_object(dictionary! { "Title" => string("Fixture Title"), "Producer" => string("fixtures") });
    doc.trailer.set("Root", catalog);
    doc.trailer.set("Info", info);
    doc.save(path).unwrap();
}

/// Overlay document as `android.graphics.pdf.PdfDocument` would write it: one page per size,
/// each with a filled rectangle at its top-left corner and a line of text.
pub fn write_overlay(path: &Path, sizes: &[(i64, i64)]) {
    let mut doc = Document::with_version("1.4");
    let pages = doc.new_object_id();
    let font = doc.add_object(dictionary! { "Type" => "Font", "Subtype" => "Type1", "BaseFont" => "Helvetica" });
    let kids: Vec<Object> = sizes
        .iter()
        .map(|(w, h)| {
            let content = format!("1 0 0 rg 0 {} 20 20 re f\nBT /F1 10 Tf 30 {} Td (Overlay ink) Tj ET\n", h - 20, h - 15);
            let mut stream = Stream::new(dictionary! {}, content.into_bytes());
            stream.compress().unwrap();
            let c = doc.add_object(stream);
            doc.add_object(dictionary! {
                "Type" => "Page", "Parent" => pages, "MediaBox" => vec![0.into(), 0.into(), (*w).into(), (*h).into()],
                "Resources" => dictionary! { "Font" => dictionary! { "F1" => font } }, "Contents" => c,
            })
            .into()
        })
        .collect();
    doc.objects.insert(pages, Object::Dictionary(dictionary! { "Type" => "Pages", "Kids" => kids, "Count" => sizes.len() as i64 }));
    let catalog = doc.add_object(dictionary! { "Type" => "Catalog", "Pages" => pages });
    doc.trailer.set("Root", catalog);
    doc.save(path).unwrap();
}

/// A one page document encrypted with the user password "secret".
pub fn write_encrypted(path: &Path) {
    let mut doc = Document::with_version("1.5");
    doc.trailer.set("ID", Object::Array(vec![string("0123456789abcdef"), string("fedcba9876543210")]));
    let pages = doc.new_object_id();
    let c = doc.add_object(Stream::new(dictionary! {}, b"BT /F1 12 Tf 72 700 Td (Secret) Tj ET".to_vec()));
    let page = doc.add_object(dictionary! { "Type" => "Page", "Parent" => pages, "MediaBox" => rect([0.0, 0.0, 612.0, 792.0]), "Contents" => c });
    doc.objects.insert(pages, Object::Dictionary(dictionary! { "Type" => "Pages", "Kids" => vec![page.into()], "Count" => 1 }));
    let catalog = doc.add_object(dictionary! { "Type" => "Catalog", "Pages" => pages });
    doc.trailer.set("Root", catalog);
    let state = lopdf::EncryptionState::try_from(lopdf::EncryptionVersion::V2 {
        document: &doc,
        owner_password: "owner",
        user_password: "secret",
        key_length: 128,
        permissions: lopdf::Permissions::all(),
    })
    .unwrap();
    doc.encrypt(&state).unwrap();
    doc.save(path).unwrap();
}
