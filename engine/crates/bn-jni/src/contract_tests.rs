//! The Kotlin objects declare the entry points, this crate implements them, and nothing but the
//! JVM would notice a difference, at run time and as undefined behaviour. These tests read both
//! sides as text and compare them.

use std::collections::BTreeMap;

const KOTLIN: &str = concat!(env!("CARGO_MANIFEST_DIR"), "/../../../app/src/main/java/de/finnbusse/betternotes/core/engine/");

const SOURCES: [&str; 9] = [
    include_str!("engine.rs"),
    include_str!("ext_figures.rs"),
    include_str!("ext_gestures.rs"),
    include_str!("ext_plot.rs"),
    include_str!("ext_room.rs"),
    include_str!("ext_rows.rs"),
    include_str!("ext_setsquare.rs"),
    include_str!("ext_shapes.rs"),
    include_str!("pdf.rs"),
];

/// `Object.function` to its parameter types followed by its return type, in Kotlin's words.
type Signatures = BTreeMap<String, Vec<String>>;

fn kotlin_source(object: &str) -> String {
    let path = format!("{KOTLIN}{object}.kt");
    std::fs::read_to_string(&path).unwrap_or_else(|e| panic!("{path}: {e}"))
}

/// `source` without comments. None of the files has comment signs inside a string.
fn without_comments(source: &str) -> String {
    let mut code = String::with_capacity(source.len());
    let mut rest = source;
    while let Some(start) = [rest.find("/*"), rest.find("//")].into_iter().flatten().min() {
        code.push_str(&rest[..start]);
        let (end, skip) = if rest[start..].starts_with("/*") { ("*/", 2) } else { ("\n", 0) };
        rest = rest[start..].find(end).map_or("", |i| &rest[start + i + skip..]);
    }
    code + rest
}

/// The types of a parameter list; parameters without a type (the environment) are left out.
fn parameter_types(list: &str) -> impl Iterator<Item = &str> {
    list.split(',').filter_map(|p| p.split_once(':')).map(|(_, ty)| ty.trim())
}

fn declared(object: &str) -> Signatures {
    let code = without_comments(&kotlin_source(object));
    let mut found = Signatures::new();
    for declaration in code.split("external fun ").skip(1) {
        let (name, rest) = declaration.split_once('(').expect("parameters");
        let (list, rest) = rest.split_once(')').expect("end of parameters");
        let result = rest.lines().next().and_then(|line| line.strip_prefix(':')).map_or("Unit", str::trim);
        // Whether something may be null is not part of a JNI signature.
        let types = parameter_types(list).chain([result]).map(|ty| ty.trim_end_matches('?').to_owned()).collect();
        assert!(found.insert(format!("{object}.{name}"), types).is_none(), "{name} is overloaded");
    }
    found
}

/// The Kotlin type a JNI type stands for.
fn kotlin_type(jni: &str) -> &str {
    match jni.trim_end_matches("<'l>") {
        "()" => "Unit",
        "jlong" => "Long",
        "jint" => "Int",
        "jfloat" => "Float",
        "jdouble" => "Double",
        "jboolean" => "Boolean",
        "JString" | "jstring" => "String",
        "JFloatArray" | "jfloatArray" => "FloatArray",
        "JDoubleArray" | "jdoubleArray" => "DoubleArray",
        "JLongArray" | "jlongArray" => "LongArray",
        "JIntArray" => "IntArray",
        "jbyteArray" => "ByteArray",
        "JByteBuffer" => "ByteBuffer",
        other => panic!("no Kotlin type for {other}"),
    }
}

fn implemented() -> Signatures {
    let mut found = Signatures::new();
    for source in SOURCES {
        let code = without_comments(source);
        // Entry points are written with the macro or, in `pdf.rs`, spelled out.
        let by_macro = code.split("native!(").skip(1).map(|text| {
            let (head, rest) = text.split_once("fn ").expect("a function");
            (head.trim().strip_suffix(':').unwrap_or("NativeEngine").to_owned(), rest, " = ")
        });
        let spelled_out = code.split("fn Java_de_finnbusse_betternotes_core_engine_").skip(1).map(|text| {
            let (object, rest) = text.split_once('_').expect("an object");
            (object.to_owned(), rest, " {")
        });
        for (object, function, end) in by_macro.chain(spelled_out) {
            let (name, rest) = function.split_once('(').expect("parameters");
            let (list, rest) = rest.split_once(") -> ").expect("a result");
            let result = rest.split(end).next().expect("a result");
            let types = parameter_types(list)
                .filter(|ty| !ty.starts_with("JNIEnv") && !ty.starts_with("JClass"))
                .chain([result.trim()])
                .map(|ty| kotlin_type(ty).to_owned())
                .collect();
            let key = format!("{object}.{}", name.trim_end_matches("<'l>"));
            assert!(found.insert(key.clone(), types).is_none(), "{key} is defined twice");
        }
    }
    found
}

#[test]
fn every_declaration_is_implemented_with_its_types() {
    let mut declared_functions = declared("NativeEngine");
    declared_functions.extend(declared("NativePdf"));
    let implemented = implemented();
    assert!(declared_functions.len() > 70, "only {} declarations were found", declared_functions.len());
    for (name, types) in &declared_functions {
        assert_eq!(implemented.get(name), Some(types), "{name} (left: Rust, right: Kotlin)");
    }
    for name in implemented.keys() {
        assert!(declared_functions.contains_key(name), "{name} is not declared in Kotlin");
    }
}

/// The constants of `NativeEngine` with their values in the engine.
#[test]
fn both_sides_have_the_same_constants() {
    use bn_core::plot::{special, Fault};
    use bn_core::render::{RENDER_ONLY_HIGHLIGHT, RENDER_ONLY_INK, RENDER_PAPER, RENDER_PAPER_SHIFT, RENDER_SKIP_LIFTED, RENDER_SKIP_SELECTED};
    use bn_core::setsquare::{Edge, LENGTH, SNAP_ANGLE, SNAP_GRID, SNAP_LINE};
    use bn_core::model::ShapeKind;
    use bn_core::shapes::{SHAPE_CURVE, SHAPE_MASK_ALL, SHAPE_PATH, SNAP_ALWAYS, SNAP_CATCHES, SNAP_SCRATCHES};
    use bn_core::shapes::edit::{CORNER_ANGLE, CORNER_EQUAL_SIDES, CORNER_GRID, CORNER_RIGHT_AFTER, CORNER_RIGHT_ANGLE, CORNER_RIGHT_BEFORE};

    let kotlin = kotlin_source("NativeEngine");
    let declared = |name: &str| {
        let (_, rest) = kotlin.split_once(&format!("const val {name} = ")).unwrap_or_else(|| panic!("no {name}"));
        let value = rest.lines().next().expect("a value");
        match value.strip_prefix("0x") {
            Some(digits) => i32::from_str_radix(digits, 16).expect("a number") as f32,
            None => value.trim_end_matches('f').parse::<f32>().expect("a number"),
        }
    };
    assert_eq!(declared("SET_SQUARE_LENGTH"), LENGTH);
    for (name, value) in [
        ("ABI", bn_core::ABI_VERSION),
        ("SHAPE_LINE", ShapeKind::Line as i32),
        ("SHAPE_ARROW", ShapeKind::Arrow as i32),
        ("SHAPE_RECTANGLE", ShapeKind::Rectangle as i32),
        ("SHAPE_ELLIPSE", ShapeKind::Ellipse as i32),
        ("SHAPE_TRIANGLE", ShapeKind::Triangle as i32),
        ("SHAPE_POLYGON", ShapeKind::Polygon as i32),
        ("SHAPE_PATH", SHAPE_PATH),
        ("SHAPE_CURVE", SHAPE_CURVE),
        ("SHAPE_MASK_ALL", SHAPE_MASK_ALL as i32),
        ("SNAP_ALWAYS", SNAP_ALWAYS as i32),
        ("SNAP_CATCHES", SNAP_CATCHES as i32),
        ("SNAP_SCRATCHES", SNAP_SCRATCHES as i32),
        ("CORNER_ANGLE", CORNER_ANGLE as i32),
        ("CORNER_RIGHT_ANGLE", CORNER_RIGHT_ANGLE as i32),
        ("CORNER_EQUAL_SIDES", CORNER_EQUAL_SIDES as i32),
        ("CORNER_GRID", CORNER_GRID as i32),
        ("CORNER_RIGHT_BEFORE", CORNER_RIGHT_BEFORE as i32),
        ("CORNER_RIGHT_AFTER", CORNER_RIGHT_AFTER as i32),
        ("SET_SQUARE_NO_EDGE", 0),
        ("SET_SQUARE_LONG_EDGE", Edge::Long as i32),
        ("SET_SQUARE_LEFT_EDGE", Edge::Left as i32),
        ("SET_SQUARE_RIGHT_EDGE", Edge::Right as i32),
        ("SET_SQUARE_SNAP_ANGLE", SNAP_ANGLE as i32),
        ("SET_SQUARE_SNAP_LINE", SNAP_LINE as i32),
        ("SET_SQUARE_SNAP_GRID", SNAP_GRID as i32),
        ("PLOT_OK", 0),
        ("PLOT_EMPTY", Fault::Empty as i32),
        ("PLOT_INCOMPLETE", Fault::Incomplete as i32),
        ("PLOT_BRACKET", Fault::Bracket as i32),
        ("PLOT_UNEXPECTED", Fault::Unexpected as i32),
        ("PLOT_NAME", Fault::Name as i32),
        ("PLOT_NUMBER", Fault::Number as i32),
        ("PLOT_TOO_DEEP", Fault::TooDeep as i32),
        ("PLOT_LETTERS", Fault::Letters as i32),
        ("PLOT_HIGH", special::HIGH as i32),
        ("PLOT_LOW", special::LOW as i32),
        ("PLOT_BEND", special::BEND as i32),
        ("PLOT_SADDLE", special::SADDLE as i32),
        ("PLOT_CROSSING", special::CROSSING as i32),
        ("PLOT_ZERO", special::ZERO as i32),
        ("PLOT_Y_AXIS", special::Y_AXIS as i32),
        ("PLOT_WITH", special::WITH as i32),
        ("RENDER_SKIP_SELECTED", RENDER_SKIP_SELECTED as i32),
        ("RENDER_PAPER", RENDER_PAPER as i32),
        ("RENDER_ONLY_INK", RENDER_ONLY_INK as i32),
        ("RENDER_ONLY_HIGHLIGHT", RENDER_ONLY_HIGHLIGHT as i32),
        ("RENDER_SKIP_LIFTED", RENDER_SKIP_LIFTED as i32),
        ("RENDER_PAPER_SHIFT", RENDER_PAPER_SHIFT as i32),
        ("SPREAD_HEADER", crate::ext_room::HEADER as i32),
    ] {
        assert_eq!(declared(name), value as f32, "{name}");
    }
}
