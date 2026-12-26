//! again <page of a later version> <folder>: what this version makes of it.
use bn_core::geom::Affine;
use bn_core::model::kind;
use bn_core::page::Page;
use bn_core::render::{export_outlines, Layer};
use std::path::Path;

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let (from, to) = (Path::new(&args[1]), Path::new(&args[2]));
    std::fs::create_dir_all(to).unwrap();
    let copy = |name: &str| {
        let path = to.join(name);
        std::fs::copy(from, &path).unwrap();
        Page::open(&path).expect("opens")
    };
    let page = copy("written.bnp");
    println!("health {:?}, read only {}, {} strokes", page.health(), page.is_read_only(), page.element_count(kind::ALL));
    std::fs::write(to.join("outlines.bin"), export_outlines(&page.view(), Layer::Ink)).unwrap();
    // writes something else on it, and takes a copy of one stroke away again
    let first = page.view().elements.iter().find_map(|e| e.as_stroke().map(|s| s.data().clone())).unwrap();
    page.add_stroke(|id| {
        let mut data = first.clone();
        data.id = id;
        for s in &mut data.samples { s.y += 300.0; }
        bn_core::model::Stroke::new(data)
    });
    assert!(page.save().unwrap());

    let page = copy("moved.bnp");
    page.select_all(kind::ALL);
    page.selection_transform(&Affine::translation(20.0, 40.0)).unwrap();
    assert!(page.save().unwrap());
    println!("done");
}
