//! `NativeEngine` entry points of the pen gestures: shapes that glide into place
//! ([`bn_core::shapes::morph`]) and scratching ink out ([`bn_core::scratch`]).

use jni::objects::JFloatArray;
use jni::sys::{jfloat, jfloatArray, jint, jlong};

use bn_core::geom::Rect;

use crate::util::*;

native!(fn strokeMorph(env, stroke: jlong, t: jfloat) -> jfloatArray = std::ptr::null_mut(); {
    let delta = engine().stroke_morph(stroke as u64, t).map_err(fail)?;
    float_array(env, &delta)
});

native!(fn scratchErase(env, handle: jlong, stroke_id: jlong, glass_mm_per_pt: jfloat, out_dirty: JFloatArray<'l>) -> jint = 0; {
    let page = page(handle)?;
    // An unusable array has to fail before ink is removed.
    write_dirty(env, &out_dirty, Rect::EMPTY)?;
    let (count, dirty) = page.scratch_out(stroke_id as u64, glass_mm_per_pt);
    write_dirty(env, &out_dirty, dirty)?;
    Ok(count as jint)
});
