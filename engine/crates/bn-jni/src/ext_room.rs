//! `NativeEngine` entry points for making room between two lines of a page.

use jni::objects::{JFloatArray, JLongArray};
use jni::sys::{jboolean, jfloat, jlong, jlongArray, JNI_FALSE};

use bn_core::geom::Rect;

use crate::util::*;

// Stub: nothing lies below the gap.
native!(fn spreadPlan(env, handle: jlong, _y: jfloat, out: JFloatArray<'l>) -> jlongArray = std::ptr::null_mut(); {
    page(handle)?;
    write_floats(env, &out, &[f32::NAN, f32::NAN, f32::NAN, 0.0], "out")?;
    id_array(env, &[])
});

// Stub: nothing is moved.
native!(fn spreadApply(env, handle: jlong, move_ids: JLongArray<'l>, _dy: jfloat, remove_ids: JLongArray<'l>, out_dirty: JFloatArray<'l>) -> jboolean = JNI_FALSE; {
    page(handle)?;
    read_ids(env, &move_ids, "moveIds")?;
    read_ids(env, &remove_ids, "removeIds")?;
    Ok(to_jboolean(write_dirty(env, &out_dirty, Rect::EMPTY)?))
});
