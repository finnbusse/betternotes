//! `NativeEngine` entry points of the pen gestures: shapes that glide into place
//! ([`bn_core::shapes::morph`]) and scratching ink out ([`bn_core::scratch`]).

use jni::objects::{JByteBuffer, JFloatArray, JIntArray, JLongArray};
use jni::sys::{jfloat, jfloatArray, jint, jlong, jlongArray};

use bn_core::geom::{vec2, Rect};
use bn_core::render::{self, Viewport};
use bn_core::scratch::Picture;

use crate::engine::{tile_area, with_backdrop, with_tile};
use crate::util::*;

native!(fn strokeMorph(env, stroke: jlong, t: jfloat) -> jfloatArray = std::ptr::null_mut(); {
    let delta = engine().stroke_morph(stroke as u64, t).map_err(fail)?;
    float_array(env, &delta)
});

native!(fn strokeShapeLine(env, stroke: jlong) -> jfloatArray = std::ptr::null_mut(); {
    let line = engine().stroke_shape_line(stroke as u64).map_err(fail)?;
    float_array(env, &line)
});

native!(fn scratchNear(env, handle: jlong, stroke_id: jlong, glass_mm_per_pt: jfloat, out_area: JFloatArray<'l>) -> jint = 0; {
    let (samples, area) = page(handle)?.scratch_near(stroke_id as u64, glass_mm_per_pt);
    write_dirty(env, &out_area, area)?;
    Ok(samples.min(jint::MAX as usize) as jint)
});

native!(fn scratchPlan(env, handle: jlong, stroke_id: jlong, glass_mm_per_pt: jfloat, under: JIntArray<'l>, width: jint, height: jint, left: jfloat, top: jfloat, px_per_pt: jfloat) -> jlongArray = std::ptr::null_mut(); {
    let page = page(handle)?;
    let width = count(width, "width")?;
    let pixels = match under.is_null() {
        true => Vec::new(),
        false => read_words(env, &under, width.saturating_mul(count(height, "height")?), "under")?,
    };
    let under = Picture { pixels: &pixels, width, origin: vec2(left, top), scale: px_per_pt };
    let plan = page.scratch_plan(stroke_id as u64, glass_mm_per_pt, (!pixels.is_empty()).then_some(&under));
    id_array(env, &plan)
});

native!(fn scratchErase(env, handle: jlong, stroke_id: jlong, ids: JLongArray<'l>, out_dirty: JFloatArray<'l>) -> jint = 0; {
    let page = page(handle)?;
    let ids = read_ids(env, &ids, "ids")?;
    // An unusable array has to fail before ink is removed.
    write_dirty(env, &out_dirty, Rect::EMPTY)?;
    let (count, dirty) = page.scratch_erase(stroke_id as u64, &ids);
    write_dirty(env, &out_dirty, dirty)?;
    Ok(count as jint)
});

native!(fn renderTaken(env, handle: jlong, revision: jlong, origin_x: jfloat, origin_y: jfloat, scale: jfloat, width: jint, height: jint, dst: JByteBuffer<'l>, flags: jint, ground: JByteBuffer<'l>) -> jint = 0; {
    let taken = page(handle)?.taken_away(revision as u64);
    let area = tile_area(origin_x, origin_y, scale, width, height);
    with_backdrop(env, &ground, &area, |env, ground| {
        with_tile(env, &dst, width, height, |pixels, width, height| {
            let Some(taken) = taken else {
                pixels.fill(0);
                return Ok(0);
            };
            let viewport = Viewport { origin: vec2(origin_x, origin_y), scale, width, height };
            Ok(jint::from(render::render_selection_over(&taken, &viewport, flags as u32, ground, pixels).map_err(fail)?))
        })
    })
});
