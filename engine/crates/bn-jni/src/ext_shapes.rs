//! `NativeEngine` entry points for changing a finished shape at its corners. The work is done in
//! [`bn_core::shapes::edit`].

use jni::objects::JFloatArray;
use jni::sys::{jboolean, jfloatArray, jint, jlong, JNI_FALSE};
use jni::JNIEnv;

use bn_core::geom::{vec2, Rect};
use bn_core::setsquare::PaperGrid;

use crate::util::*;

/// All coordinates in `points`. Whether they fit the shape is for the engine to say.
fn read_points(env: &mut JNIEnv<'_>, points: &JFloatArray<'_>) -> JniResult<Vec<f32>> {
    let len = if points.is_null() { 0 } else { env.get_array_length(points).map_err(jni_fail)? as usize };
    read_floats(env, points, len, "points")
}

native!(fn shapePoints(env, handle: jlong, id: jlong) -> jfloatArray = std::ptr::null_mut(); {
    let Some(corners) = page(handle)?.shape_points(id as u64) else {
        return Ok(std::ptr::null_mut());
    };
    let coords: Vec<f32> = corners.iter().flat_map(|p| [p.x, p.y]).collect();
    float_array(env, &coords)
});

native!(fn shapeSnap(env, handle: jlong, id: jlong, points: JFloatArray<'l>, index: jint, grid: JFloatArray<'l>, out: JFloatArray<'l>) -> jint = 0; {
    let page = page(handle)?;
    let coords = read_points(env, &points)?;
    // `grid` is optional.
    let grid = if grid.is_null() { None } else { Some(PaperGrid::from_array(read_array(env, &grid, "grid")?)) };
    // `out` still holds what the previous call has shown; a new array of zeros holds nothing.
    let shown = Some(read_array(env, &out, "out")?).filter(|shown| *shown != [0.0; 2]).map(|[x, y]| vec2(x, y));
    let (at, caught) = page.shape_snap(id as u64, &coords, count(index, "index")?, grid.as_ref(), shown).map_err(fail)?;
    write_floats(env, &out, &[at.x, at.y], "out")?;
    Ok(caught as jint)
});

native!(fn shapeOutline(env, handle: jlong, id: jlong, points: JFloatArray<'l>) -> jfloatArray = std::ptr::null_mut(); {
    let page = page(handle)?;
    let coords = read_points(env, &points)?;
    float_array(env, &page.shape_outline(id as u64, &coords))
});

native!(fn shapeSetPoints(env, handle: jlong, id: jlong, points: JFloatArray<'l>, out_dirty: JFloatArray<'l>) -> jboolean = JNI_FALSE; {
    let page = page(handle)?;
    let coords = read_points(env, &points)?;
    // An array that is too short has to fail before anything is changed.
    write_dirty(env, &out_dirty, Rect::EMPTY)?;
    Ok(to_jboolean(write_dirty(env, &out_dirty, page.shape_set_points(id as u64, &coords))?))
});

#[cfg(test)]
mod tests {
    use bn_core::shapes::edit::{CORNER_ANGLE, CORNER_EQUAL_SIDES, CORNER_GRID, CORNER_RIGHT_ANGLE};

    #[test]
    fn constants_are_those_of_kotlin() {
        let path = concat!(env!("CARGO_MANIFEST_DIR"), "/../../../app/src/main/java/de/finnbusse/betternotes/core/engine/NativeEngine.kt");
        let kotlin = std::fs::read_to_string(path).expect("NativeEngine.kt");
        let bits =
            [("ANGLE", CORNER_ANGLE), ("RIGHT_ANGLE", CORNER_RIGHT_ANGLE), ("EQUAL_SIDES", CORNER_EQUAL_SIDES), ("GRID", CORNER_GRID)];
        for (name, bit) in bits {
            assert!(kotlin.contains(&format!("const val CORNER_{name} = {bit}\n")), "{name}");
        }
    }
}
