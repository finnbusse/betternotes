//! `NativeEngine` entry points of the set square. The geometry is in [`bn_core::setsquare`].

use jni::objects::JFloatArray;
use jni::sys::{jboolean, jfloat, jint, jlong, JNI_FALSE};

use bn_core::geom::vec2;
use bn_core::setsquare::{self, Pose};
use bn_core::snapping::PaperGrid;

use crate::util::*;

native!(fn setSquareCatch(env, pose: JFloatArray<'l>, x: jfloat, y: jfloat, glass_mm_per_pt: jfloat, stroke_width: jfloat, out_guide: JFloatArray<'l>) -> jint = 0; {
    let pose = Pose::from_array(read_array(env, &pose, "pose")?);
    let Some((edge, guide)) = setsquare::catch(&pose, vec2(x, y), glass_mm_per_pt, stroke_width) else {
        write_floats(env, &out_guide, &[f32::NAN; 5], "outGuide")?;
        return Ok(0);
    };
    // A width of 0: the stroke keeps the one it was started with.
    write_floats(env, &out_guide, &[guide.a.x, guide.a.y, guide.b.x, guide.b.y, 0.0], "outGuide")?;
    Ok(edge as jint)
});

native!(fn setSquareSnap(env, handle: jlong, pose: JFloatArray<'l>, pivot_x: jfloat, pivot_y: jfloat, grid: JFloatArray<'l>, settle: jboolean, out: JFloatArray<'l>) -> jint = 0; {
    let page = page(handle)?;
    let pose = Pose::from_array(read_array(env, &pose, "pose")?);
    // `grid` is optional.
    let grid = if grid.is_null() { None } else { Some(PaperGrid::from_array(read_array(env, &grid, "grid")?)) };
    // `out` still holds what the previous call has shown; a new array of zeros holds nothing.
    let shown = Some(read_array(env, &out, "out")?).filter(|shown| *shown != [0.0; 3]).map(Pose::from_array);
    let (snapped, caught) =
        setsquare::snap(&page.view(), &pose, vec2(pivot_x, pivot_y), grid.as_ref(), settle != JNI_FALSE, shown.as_ref());
    write_floats(env, &out, &snapped.to_array(), "out")?;
    Ok(caught as jint)
});

#[cfg(test)]
mod tests {
    use bn_core::setsquare::{Edge, LENGTH, SNAP_ANGLE, SNAP_GRID, SNAP_LINE};

    #[test]
    fn constants_are_those_of_kotlin() {
        let path = concat!(env!("CARGO_MANIFEST_DIR"), "/../../../app/src/main/java/de/finnbusse/betternotes/core/engine/NativeEngine.kt");
        let kotlin = std::fs::read_to_string(path).expect("NativeEngine.kt");
        let declared = |name: &str| {
            let (_, rest) = kotlin.split_once(&format!("const val {name} = ")).unwrap_or_else(|| panic!("no {name}"));
            rest.lines().next().expect("a value").trim_end_matches('f').parse::<f32>().expect("a number")
        };
        assert_eq!(declared("SET_SQUARE_LENGTH"), LENGTH);
        assert_eq!(declared("SET_SQUARE_NO_EDGE"), 0.0);
        for (name, edge) in [("LONG", Edge::Long), ("LEFT", Edge::Left), ("RIGHT", Edge::Right)] {
            assert_eq!(declared(&format!("SET_SQUARE_{name}_EDGE")), f32::from(edge as u8));
        }
        for (name, bit) in [("ANGLE", SNAP_ANGLE), ("LINE", SNAP_LINE), ("GRID", SNAP_GRID)] {
            assert_eq!(declared(&format!("SET_SQUARE_SNAP_{name}")), bit as f32);
        }
    }
}
