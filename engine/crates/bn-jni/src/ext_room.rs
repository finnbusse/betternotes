//! `NativeEngine` entry points for making room between two lines of a page.

use jni::objects::{JFloatArray, JLongArray};
use jni::sys::{jboolean, jfloat, jlong, jlongArray, JNI_FALSE};

use bn_core::geom::Rect;
use bn_core::spread;

use crate::util::*;

/// `NativeEngine.SPREAD_HEADER`.
const HEADER: usize = 6;

native!(fn spreadPlan(env, handle: jlong, x: jfloat, y: jfloat, out: JFloatArray<'l>) -> jlongArray = std::ptr::null_mut(); {
    let page = page(handle)?;
    read_array::<HEADER>(env, &out, "out")?;
    let room = env.get_array_length(&out).map_err(jni_fail)? as usize;
    let plan = spread::plan(&page.view(), x, y);
    let [left, right] = plan.sides;
    let mut values = vec![plan.split, plan.above_bottom, plan.below_top, plan.lines as f32, left, right];
    values.extend(plan.line_ends.iter().take(room - HEADER));
    write_floats(env, &out, &values, "out")?;
    id_array(env, &plan.below)
});

native!(fn spreadApply(env, handle: jlong, move_ids: JLongArray<'l>, dy: jfloat, remove_ids: JLongArray<'l>, out_dirty: JFloatArray<'l>) -> jboolean = JNI_FALSE; {
    let page = page(handle)?;
    let moved = read_ids(env, &move_ids, "moveIds")?;
    let removed = read_ids(env, &remove_ids, "removeIds")?;
    // Checked before the page changes.
    write_dirty(env, &out_dirty, Rect::EMPTY)?;
    let dirty = page.spread(&moved, dy, &removed).map_err(fail)?;
    Ok(to_jboolean(write_dirty(env, &out_dirty, dirty.unwrap_or(Rect::EMPTY))?))
});
