//! `NativeEngine` entry points for changing a finished shape at its corners. The work is done in
//! [`bn_core::shapes::edit`].

use jni::objects::JFloatArray;
use jni::sys::{jboolean, jfloatArray, jint, jlong, JNI_FALSE};
use jni::JNIEnv;

use bn_core::geom::{vec2, Rect};

use crate::util::*;

/// All coordinates in `points`. Whether they fit the shape is for the engine to say.
fn read_points(env: &mut JNIEnv<'_>, points: &JFloatArray<'_>) -> JniResult<Vec<f32>> {
    let len = check_floats(env, points, 0, "points")?;
    read_floats(env, points, len, "points")
}

native!(fn shapePoints(env, handle: jlong, id: jlong) -> jfloatArray = std::ptr::null_mut(); {
    let Some(corners) = page(handle)?.shape_points(id as u64) else {
        return Ok(std::ptr::null_mut());
    };
    let coords: Vec<f32> = corners.iter().flat_map(|p| [p.x, p.y]).collect();
    float_array(env, &coords)
});

native!(fn shapeBrush(_env, handle: jlong, id: jlong) -> jint = -1; {
    Ok(page(handle)?.stroke_ink(id as u64).map_or(-1, |(brush, _)| brush as jint))
});

native!(fn shapeColor(_env, handle: jlong, id: jlong) -> jint = 0; {
    Ok(page(handle)?.stroke_ink(id as u64).map_or(0, |(_, argb)| argb as jint))
});

native!(fn shapeSnap(env, handle: jlong, id: jlong, points: JFloatArray<'l>, index: jint, grid: JFloatArray<'l>, out: JFloatArray<'l>) -> jint = 0; {
    let page = page(handle)?;
    let coords = read_points(env, &points)?;
    let grid = read_grid(env, &grid)?;
    let shown = read_shown(env, &out)?.map(|[x, y]| vec2(x, y));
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
