//! `NativeEngine` entry points for changing a finished shape at its corners.

use jni::objects::JFloatArray;
use jni::sys::{jboolean, jfloatArray, jint, jlong, JNI_FALSE};

use bn_core::geom::Rect;

use crate::util::*;

// Stub: no element is a shape that can be edited.
native!(fn shapePoints(_env, handle: jlong, _id: jlong) -> jfloatArray = std::ptr::null_mut(); {
    page(handle)?;
    Ok(std::ptr::null_mut())
});

// Stub: the corner stays where the pen put it.
native!(fn shapeSnap(env, handle: jlong, _id: jlong, points: JFloatArray<'l>, index: jint, _grid: JFloatArray<'l>, out: JFloatArray<'l>) -> jint = 0; {
    page(handle)?;
    let index = count(index, "index")?;
    let corners = read_floats(env, &points, index.saturating_add(1).saturating_mul(2), "points")?;
    write_floats(env, &out, &corners[index * 2..], "out")?;
    Ok(0)
});

// Stub: no geometry.
native!(fn shapeOutline(env, handle: jlong, _id: jlong, _points: JFloatArray<'l>) -> jfloatArray = std::ptr::null_mut(); {
    page(handle)?;
    float_array(env, &[])
});

// Stub: nothing is changed.
native!(fn shapeSetPoints(env, handle: jlong, _id: jlong, _points: JFloatArray<'l>, out_dirty: JFloatArray<'l>) -> jboolean = JNI_FALSE; {
    page(handle)?;
    Ok(to_jboolean(write_dirty(env, &out_dirty, Rect::EMPTY)?))
});
