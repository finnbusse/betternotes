//! `NativeEngine` entry points of the pen gestures: shapes that glide into place and
//! scratching ink out.

use jni::objects::JFloatArray;
use jni::sys::{jfloat, jfloatArray, jint, jlong};

use bn_core::geom::Rect;

use crate::util::*;

native!(fn strokeMorph(env, stroke: jlong, t: jfloat) -> jfloatArray = std::ptr::null_mut(); {
    let delta = engine().stroke_morph(stroke as u64, t).map_err(fail)?;
    float_array(env, &delta)
});

// Stub: no stroke is a scratch.
native!(fn scratchErase(env, handle: jlong, _stroke_id: jlong, _glass_mm_per_pt: jfloat, out_dirty: JFloatArray<'l>) -> jint = 0; {
    page(handle)?;
    write_dirty(env, &out_dirty, Rect::EMPTY)?;
    Ok(0)
});
