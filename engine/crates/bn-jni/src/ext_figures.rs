//! `NativeEngine` entry points for figures: what a stroke is as geometry, and changing one with the
//! hand. The work is done in [`bn_core::shapes`].

use jni::objects::JFloatArray;
use jni::sys::{jboolean, jfloat, jfloatArray, jint, jlong, JNI_FALSE};
use jni::JNIEnv;

use bn_core::geom::{vec2, Rect};
use bn_core::shapes::Hand;

use crate::util::*;

/// How the hand works on the page: the parameters `glassMmPerPt`, `grid` and `options`.
fn read_hand(env: &mut JNIEnv<'_>, glass_mm_per_pt: jfloat, grid: &JFloatArray<'_>, options: jint) -> JniResult<Hand> {
    Ok(Hand::new(glass_mm_per_pt, read_grid(env, grid)?, options as u32))
}

/// A new Java `float[]`, null for nothing.
fn optional_array(env: &mut JNIEnv<'_>, values: Option<Vec<f32>>) -> JniResult<jfloatArray> {
    values.map_or(Ok(std::ptr::null_mut()), |values| float_array(env, &values))
}

native!(fn strokeSnapShape(env, stroke: jlong, allowed_mask: jint, glass_mm_per_pt: jfloat, grid: JFloatArray<'l>, options: jint) -> jint = 0; {
    let hand = read_hand(env, glass_mm_per_pt, &grid, options)?;
    engine().stroke_snap_shape(stroke as u64, allowed_mask as u32, hand, options as u32).map_err(fail)
});

native!(fn strokeSetShape(env, stroke: jlong, shape: jint, glass_mm_per_pt: jfloat, grid: JFloatArray<'l>, options: jint) -> () = (); {
    let hand = read_hand(env, glass_mm_per_pt, &grid, options)?;
    engine().stroke_set_shape(stroke as u64, shape, hand).map_err(fail)
});

native!(fn strokeFigure(env, stroke: jlong) -> jfloatArray = std::ptr::null_mut(); {
    let state = engine().stroke_figure(stroke as u64).map_err(fail)?;
    float_array(env, &state)
});

native!(fn strokeSteps(_env, stroke: jlong) -> jint = 0; { Ok(engine().stroke_steps(stroke as u64).map_err(fail)? as jint) });

native!(fn figureState(env, handle: jlong, id: jlong) -> jfloatArray = std::ptr::null_mut(); {
    let state = page(handle)?.view().figure_state(id as u64);
    optional_array(env, state)
});

native!(fn figureLine(env, handle: jlong, id: jlong) -> jfloatArray = std::ptr::null_mut(); {
    let line = page(handle)?.view().figure_line(id as u64);
    optional_array(env, line)
});

native!(fn figureAt(_env, handle: jlong, x: jfloat, y: jfloat, reach: jfloat) -> jlong = 0; {
    Ok(page(handle)?.view().figure_at(vec2(x, y), reach) as jlong)
});

native!(fn figureBegin(env, handle: jlong, id: jlong, place: jint, x: jfloat, y: jfloat, glass_mm_per_pt: jfloat, grid: JFloatArray<'l>, options: jint) -> jlong = 0; {
    let hand = read_hand(env, glass_mm_per_pt, &grid, options)?;
    Ok(engine().figure_begin(handle as u64, id as u64, place, vec2(x, y), hand).map_err(fail)? as jlong)
});

native!(fn figureMove(env, pull: jlong, x: jfloat, y: jfloat, time_ms: jfloat) -> jfloatArray = std::ptr::null_mut(); {
    let state = engine().figure_move(pull as u64, vec2(x, y), time_ms).map_err(fail)?;
    float_array(env, &state)
});

native!(fn figureOutline(env, pull: jlong) -> jfloatArray = std::ptr::null_mut(); {
    let outline = engine().figure_outline(pull as u64).map_err(fail)?;
    float_array(env, &outline)
});

native!(fn figureEnd(env, pull: jlong, out_dirty: JFloatArray<'l>) -> jboolean = JNI_FALSE; {
    // An array that is too short has to fail before anything is changed.
    write_dirty(env, &out_dirty, Rect::EMPTY)?;
    let dirty = engine().figure_end(pull as u64).map_err(fail)?;
    Ok(to_jboolean(write_dirty(env, &out_dirty, dirty)?))
});

native!(fn figureCancel(_env, pull: jlong) -> () = (); { engine().figure_cancel(pull as u64).map_err(fail) });
