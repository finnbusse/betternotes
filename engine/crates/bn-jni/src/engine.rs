//! `NativeEngine` entry points. The contract is the KDoc of
//! `app/src/main/java/de/finnbusse/betternotes/core/engine/NativeEngine.kt`.
//!
//! The functions only convert between JNI and Rust types and validate what Java hands over
//! (handles, array lengths, buffer capacities); all behaviour lives in `bn-core`. Functions that
//! belong to one feature are in the `ext_*` modules.

use std::path::Path;

use jni::objects::{JByteBuffer, JFloatArray, JLongArray, JString};
use jni::sys::{jboolean, jbyteArray, jfloat, jfloatArray, jint, jlong, jlongArray, jstring, JNI_FALSE};
use jni::JNIEnv;

use bn_core::geom::{vec2, Rect, Vec2};
use bn_core::page::Replay;
use bn_core::render::{self, Layer, Viewport};
use bn_core::session::EdgeGuide;
use bn_core::stroke::pencil;
use bn_core::{grain, handwriting, storage};

use crate::util::*;

/// Runs `draw` on the pixel memory of the direct `ByteBuffer` `dst` for a tile of the given
/// size. The slice only exists for the duration of the call.
fn with_tile<R>(
    env: &mut JNIEnv<'_>,
    dst: &JByteBuffer<'_>,
    width: jint,
    height: jint,
    draw: impl FnOnce(&mut [u8], u32, u32) -> JniResult<R>,
) -> JniResult<R> {
    let (w, h) = (count(width, "width")?, count(height, "height")?);
    let needed = w.checked_mul(h).and_then(|n| n.checked_mul(4)).ok_or("tile size overflows")?;
    if dst.is_null() {
        return Err("dst must not be null".into());
    }
    let address = env.get_direct_buffer_address(dst).map_err(|_| "dst must be a direct ByteBuffer".to_string())?;
    let capacity = env.get_direct_buffer_capacity(dst).map_err(jni_fail)?;
    if address.is_null() || capacity < needed {
        return Err(format!("dst holds {capacity} bytes, {needed} needed for a {w}x{h} tile"));
    }
    // SAFETY: `address` points to `capacity >= needed` bytes owned by the direct buffer `dst`.
    // The caller keeps the buffer alive and does not touch it while this native call runs,
    // and the slice does not outlive this function.
    let pixels = unsafe { std::slice::from_raw_parts_mut(address, needed) };
    draw(pixels, w as u32, h as u32)
}

// ---------------------------------------------------------------------------------------------
// Pages
// ---------------------------------------------------------------------------------------------

native!(fn abiVersion(_env) -> jint = 0; { Ok(bn_core::ABI_VERSION) });

native!(fn pageOpen(env, path: JString<'l>) -> jlong = 0; {
    let path = string(env, &path)?;
    Ok(engine().page_open(&path).map_err(fail)? as jlong)
});

native!(fn pageClose(_env, handle: jlong) -> () = (); { engine().page_close(handle as u64).map_err(fail) });

native!(fn pageSave(_env, handle: jlong) -> jboolean = JNI_FALSE; { Ok(to_jboolean(page(handle)?.save().map_err(fail)?)) });

native!(fn pageIsDirty(_env, handle: jlong) -> jboolean = JNI_FALSE; { Ok(to_jboolean(page(handle)?.is_dirty())) });

native!(fn pageHealth(_env, handle: jlong) -> jint = 0; { Ok(page(handle)?.health() as jint) });

native!(fn pageResetDamaged(_env, handle: jlong) -> jboolean = JNI_FALSE; {
    Ok(to_jboolean(page(handle)?.reset_damaged().map_err(fail)?))
});

native!(fn pageFileCheck(env, path: JString<'l>, full: jboolean) -> jint = 0; {
    let path = string(env, &path)?;
    Ok(storage::check_file(Path::new(&path), full != JNI_FALSE) as jint)
});

native!(fn pageRevision(_env, handle: jlong) -> jlong = 0; { Ok(page(handle)?.revision() as jlong) });

native!(fn pageElementCount(_env, handle: jlong, kind_mask: jint) -> jint = 0; {
    Ok(page(handle)?.element_count(kind_mask as u32) as jint)
});

native!(fn pageInkSince(_env, handle: jlong, since_ms: jlong) -> jint = 0; { Ok(page(handle)?.ink_since(since_ms) as jint) });

native!(fn pageContentBounds(env, handle: jlong, out: JFloatArray<'l>) -> jboolean = JNI_FALSE; {
    let bounds = page(handle)?.content_bounds();
    write_floats(env, &out, &bounds.unwrap_or(Rect::EMPTY).to_array(), "out")?;
    Ok(to_jboolean(bounds.is_some()))
});

native!(fn pageCopyElements(env, source: jlong, ids: JLongArray<'l>, target: jlong, matrix: JFloatArray<'l>, out_dirty: JFloatArray<'l>) -> jlongArray = std::ptr::null_mut(); {
    let ids = read_ids(env, &ids, "ids")?;
    let matrix = read_matrix(env, &matrix)?;
    write_dirty(env, &out_dirty, Rect::EMPTY)?;
    let (copies, dirty) = engine().page_copy_elements(source as u64, &ids, target as u64, &matrix).map_err(fail)?;
    write_dirty(env, &out_dirty, dirty)?;
    id_array(env, &copies)
});

// ---------------------------------------------------------------------------------------------
// Stroke input
// ---------------------------------------------------------------------------------------------

native!(fn strokeBegin(_env, handle: jlong, brush: jint, argb: jint, width: jfloat, sensitivity: jfloat, flags: jint, time_ms: jlong) -> jlong = 0; {
    let stroke = engine().stroke_begin(handle as u64, brush, argb as u32, width, sensitivity, flags as u32, time_ms).map_err(fail)?;
    Ok(stroke as jlong)
});

native!(fn strokeAdd(env, stroke: jlong, points: JFloatArray<'l>, n: jint, predicted: JFloatArray<'l>, m: jint) -> jfloatArray = std::ptr::null_mut(); {
    let n = count(n, "n")?;
    let points = read_floats(env, &points, n.saturating_mul(5), "points")?;
    // `predicted` is optional.
    let m = if predicted.is_null() { 0 } else { count(m, "m")? };
    let predicted = if m == 0 { Vec::new() } else { read_floats(env, &predicted, m.saturating_mul(5), "predicted")? };
    let delta = engine().stroke_add(stroke as u64, &points, n, &predicted, m).map_err(fail)?;
    float_array(env, &delta)
});

native!(fn strokeSnapShape(_env, stroke: jlong, allowed_mask: jint) -> jint = 0; {
    engine().stroke_snap_shape(stroke as u64, allowed_mask as u32).map_err(fail)
});

native!(fn strokeSetShape(_env, stroke: jlong, shape: jint) -> () = (); {
    engine().stroke_set_shape(stroke as u64, shape).map_err(fail)
});

native!(fn strokeSetGuide(env, stroke: jlong, guide: JFloatArray<'l>) -> () = (); {
    // `guide` is optional: null releases the stroke.
    let guide = if guide.is_null() { None } else { Some(EdgeGuide::from_array(read_array(env, &guide, "guide")?)) };
    engine().stroke_set_guide(stroke as u64, guide).map_err(fail)
});

native!(fn strokeColor(_env, stroke: jlong) -> jint = 0; {
    Ok(engine().stroke_color(stroke as u64).map_err(fail)? as jint)
});

native!(fn strokeEnd(env, stroke: jlong, out_dirty: JFloatArray<'l>) -> jlong = 0; {
    // Check the output array first so a bad array cannot lose the stroke.
    write_dirty(env, &out_dirty, Rect::EMPTY)?;
    let (id, dirty) = engine().stroke_end(stroke as u64).map_err(fail)?;
    write_dirty(env, &out_dirty, dirty)?;
    Ok(id as jlong)
});

native!(fn strokeCancel(_env, stroke: jlong) -> () = (); { engine().stroke_cancel(stroke as u64).map_err(fail) });

// ---------------------------------------------------------------------------------------------
// Eraser
// ---------------------------------------------------------------------------------------------

native!(fn eraseBegin(_env, handle: jlong, mode: jint, radius: jfloat, kind_mask: jint) -> jlong = 0; {
    Ok(engine().erase_begin(handle as u64, mode, radius, kind_mask as u32).map_err(fail)? as jlong)
});

native!(fn eraseMove(env, erase: jlong, points: JFloatArray<'l>, n: jint, out_dirty: JFloatArray<'l>) -> jboolean = JNI_FALSE; {
    let n = count(n, "n")?;
    let points = read_floats(env, &points, n.saturating_mul(2), "points")?;
    write_dirty(env, &out_dirty, Rect::EMPTY)?;
    let dirty = engine().erase_move(erase as u64, &points, n).map_err(fail)?;
    Ok(to_jboolean(write_dirty(env, &out_dirty, dirty)?))
});

native!(fn eraseEnd(_env, erase: jlong) -> jboolean = JNI_FALSE; {
    Ok(to_jboolean(engine().erase_end(erase as u64).map_err(fail)?))
});

// ---------------------------------------------------------------------------------------------
// Selection
// ---------------------------------------------------------------------------------------------

native!(fn selectLasso(env, handle: jlong, polygon: JFloatArray<'l>, n: jint, kind_mask: jint, out_dirty: JFloatArray<'l>) -> jint = 0; {
    let n = count(n, "n")?;
    let polygon: Vec<Vec2> = read_floats(env, &polygon, n.saturating_mul(2), "polygon")?.chunks_exact(2).map(|p| vec2(p[0], p[1])).collect();
    let result = page(handle)?.select_lasso(&polygon, kind_mask as u32);
    write_selected(env, &out_dirty, result)
});

native!(fn selectRect(env, handle: jlong, l: jfloat, t: jfloat, r: jfloat, b: jfloat, kind_mask: jint, out_dirty: JFloatArray<'l>) -> jint = 0; {
    let result = page(handle)?.select_rect(Rect::from_corners(vec2(l, t), vec2(r, b)), kind_mask as u32);
    write_selected(env, &out_dirty, result)
});

native!(fn selectAt(env, handle: jlong, x: jfloat, y: jfloat, tolerance: jfloat, kind_mask: jint, out_dirty: JFloatArray<'l>) -> jint = 0; {
    let result = page(handle)?.select_at(vec2(x, y), tolerance, kind_mask as u32);
    write_selected(env, &out_dirty, result)
});

native!(fn selectIds(env, handle: jlong, ids: JLongArray<'l>, out_dirty: JFloatArray<'l>) -> jint = 0; {
    let ids = read_ids(env, &ids, "ids")?;
    let result = page(handle)?.select_ids(&ids);
    write_selected(env, &out_dirty, result)
});

native!(fn selectAll(env, handle: jlong, kind_mask: jint, out_dirty: JFloatArray<'l>) -> jint = 0; {
    let result = page(handle)?.select_all(kind_mask as u32);
    write_selected(env, &out_dirty, result)
});

native!(fn selectionClear(env, handle: jlong, out_dirty: JFloatArray<'l>) -> jboolean = JNI_FALSE; {
    let dirty = page(handle)?.selection_clear();
    Ok(to_jboolean(write_dirty(env, &out_dirty, dirty)?))
});

native!(fn selectionIds(env, handle: jlong) -> jlongArray = std::ptr::null_mut(); {
    let ids = page(handle)?.selection_ids();
    id_array(env, &ids)
});

native!(fn selectionBounds(env, handle: jlong, out: JFloatArray<'l>) -> jint = 0; {
    let (mask, bounds) = page(handle)?.selection_bounds();
    write_floats(env, &out, &bounds.to_array(), "out")?;
    Ok(mask as jint)
});

native!(fn selectionStrokeStyle(env, handle: jlong, out: JFloatArray<'l>) -> jint = 0; {
    let (argb, width) = match page(handle)?.selection_stroke_style() {
        Some((color, width)) => (color.unwrap_or(0), width),
        None => (0, 0.0),
    };
    write_floats(env, &out, &[width], "out")?;
    Ok(argb as jint)
});

native!(fn selectionTransform(env, handle: jlong, matrix: JFloatArray<'l>, out_dirty: JFloatArray<'l>) -> jboolean = JNI_FALSE; {
    let matrix = read_matrix(env, &matrix)?;
    write_dirty(env, &out_dirty, Rect::EMPTY)?;
    let dirty = page(handle)?.selection_transform(&matrix).map_err(fail)?;
    Ok(to_jboolean(write_dirty(env, &out_dirty, dirty)?))
});

native!(fn selectionSetColor(env, handle: jlong, argb: jint, out_dirty: JFloatArray<'l>) -> jboolean = JNI_FALSE; {
    write_dirty(env, &out_dirty, Rect::EMPTY)?;
    let dirty = page(handle)?.selection_set_color(argb as u32);
    Ok(to_jboolean(write_dirty(env, &out_dirty, dirty)?))
});

native!(fn selectionScaleWidth(env, handle: jlong, factor: jfloat, out_dirty: JFloatArray<'l>) -> jboolean = JNI_FALSE; {
    write_dirty(env, &out_dirty, Rect::EMPTY)?;
    let dirty = page(handle)?.selection_scale_width(factor).map_err(fail)?;
    Ok(to_jboolean(write_dirty(env, &out_dirty, dirty)?))
});

native!(fn selectionDelete(env, handle: jlong, out_dirty: JFloatArray<'l>) -> jboolean = JNI_FALSE; {
    write_dirty(env, &out_dirty, Rect::EMPTY)?;
    let dirty = page(handle)?.selection_delete();
    Ok(to_jboolean(write_dirty(env, &out_dirty, dirty)?))
});

native!(fn selectionDuplicate(env, handle: jlong, dx: jfloat, dy: jfloat, out_dirty: JFloatArray<'l>) -> jint = 0; {
    write_dirty(env, &out_dirty, Rect::EMPTY)?;
    let result = page(handle)?.selection_duplicate(dx, dy).map_err(fail)?;
    write_selected(env, &out_dirty, result)
});

native!(fn selectionReorder(env, handle: jlong, to_front: jboolean, out_dirty: JFloatArray<'l>) -> jboolean = JNI_FALSE; {
    write_dirty(env, &out_dirty, Rect::EMPTY)?;
    let dirty = page(handle)?.selection_reorder(to_front != JNI_FALSE);
    Ok(to_jboolean(write_dirty(env, &out_dirty, dirty)?))
});

native!(fn selectionCopy(_env, handle: jlong) -> jint = 0; { Ok(engine().selection_copy(handle as u64).map_err(fail)? as jint) });

native!(fn clipboardCount(_env) -> jint = 0; { Ok(engine().clipboard_count() as jint) });

native!(fn clipboardPaste(env, handle: jlong, cx: jfloat, cy: jfloat, time_ms: jlong, out_dirty: JFloatArray<'l>) -> jint = 0; {
    write_dirty(env, &out_dirty, Rect::EMPTY)?;
    let result = engine().clipboard_paste(handle as u64, vec2(cx, cy), time_ms).map_err(fail)?;
    write_selected(env, &out_dirty, result)
});

// ---------------------------------------------------------------------------------------------
// Box elements
// ---------------------------------------------------------------------------------------------

native!(fn elementAdd(env, handle: jlong, kind: jint, matrix: JFloatArray<'l>, w: jfloat, h: jfloat, payload: JString<'l>, time_ms: jlong) -> jlong = 0; {
    let matrix = read_matrix(env, &matrix)?;
    let payload = string(env, &payload)?;
    Ok(page(handle)?.add_box(kind as u32, matrix, w, h, payload, time_ms).map_err(fail)? as jlong)
});

native!(fn elementSetPayload(env, handle: jlong, id: jlong, payload: JString<'l>) -> jboolean = JNI_FALSE; {
    let payload = string(env, &payload)?;
    Ok(to_jboolean(page(handle)?.set_box_payload(id as u64, payload)))
});

native!(fn elementSetBox(env, handle: jlong, id: jlong, w: jfloat, h: jfloat, matrix: JFloatArray<'l>) -> jboolean = JNI_FALSE; {
    // `matrix` is optional: null keeps the placement.
    let matrix = if matrix.is_null() { None } else { Some(read_matrix(env, &matrix)?) };
    Ok(to_jboolean(page(handle)?.set_box_geometry(id as u64, w, h, matrix).map_err(fail)?))
});

native!(fn elementRemove(env, handle: jlong, id: jlong, out_dirty: JFloatArray<'l>) -> jboolean = JNI_FALSE; {
    write_dirty(env, &out_dirty, Rect::EMPTY)?;
    let dirty = page(handle)?.remove_element(id as u64);
    Ok(to_jboolean(write_dirty(env, &out_dirty, dirty)?))
});

native!(fn elementsJson(env, handle: jlong, kind_mask: jint) -> jstring = std::ptr::null_mut(); {
    let json = page(handle)?.elements_json(kind_mask as u32);
    Ok(env.new_string(json).map_err(jni_fail)?.into_raw())
});

native!(fn elementHit(_env, handle: jlong, x: jfloat, y: jfloat, tolerance: jfloat, kind_mask: jint) -> jlong = 0; {
    Ok(page(handle)?.hit(vec2(x, y), tolerance, kind_mask as u32) as jlong)
});

native!(fn elementTime(_env, handle: jlong, id: jlong) -> jlong = 0; { Ok(page(handle)?.element_time(id as u64)) });

// ---------------------------------------------------------------------------------------------
// History
// ---------------------------------------------------------------------------------------------

native!(fn undo(env, handle: jlong, out_dirty: JFloatArray<'l>) -> jboolean = JNI_FALSE; {
    write_dirty(env, &out_dirty, Rect::EMPTY)?;
    let dirty = page(handle)?.undo();
    write_dirty(env, &out_dirty, dirty.unwrap_or(Rect::EMPTY))?;
    Ok(to_jboolean(dirty.is_some()))
});

native!(fn redo(env, handle: jlong, out_dirty: JFloatArray<'l>) -> jboolean = JNI_FALSE; {
    write_dirty(env, &out_dirty, Rect::EMPTY)?;
    let dirty = page(handle)?.redo();
    write_dirty(env, &out_dirty, dirty.unwrap_or(Rect::EMPTY))?;
    Ok(to_jboolean(dirty.is_some()))
});

native!(fn canUndo(_env, handle: jlong) -> jboolean = JNI_FALSE; { Ok(to_jboolean(page(handle)?.can_undo())) });

native!(fn canRedo(_env, handle: jlong) -> jboolean = JNI_FALSE; { Ok(to_jboolean(page(handle)?.can_redo())) });

// ---------------------------------------------------------------------------------------------
// Rendering
// ---------------------------------------------------------------------------------------------

native!(fn renderTile(env, handle: jlong, layer: jint, origin_x: jfloat, origin_y: jfloat, scale: jfloat, width: jint, height: jint, dst: JByteBuffer<'l>, flags: jint) -> jint = 0; {
    let view = page(handle)?.view();
    let layer = Layer::from_code(i64::from(layer)).map_err(fail)?;
    with_tile(env, &dst, width, height, |pixels, width, height| {
        let viewport = Viewport { origin: vec2(origin_x, origin_y), scale, width, height };
        Ok(jint::from(render::render_tile(&view, layer, &viewport, flags as u32, pixels).map_err(fail)?))
    })
});

native!(fn renderSelection(env, handle: jlong, origin_x: jfloat, origin_y: jfloat, scale: jfloat, width: jint, height: jint, dst: JByteBuffer<'l>) -> jint = 0; {
    let view = page(handle)?.view();
    with_tile(env, &dst, width, height, |pixels, width, height| {
        let viewport = Viewport { origin: vec2(origin_x, origin_y), scale, width, height };
        Ok(jint::from(render::render_selection(&view, &viewport, 0, pixels).map_err(fail)?))
    })
});

native!(fn renderSelectionOn(env, handle: jlong, origin_x: jfloat, origin_y: jfloat, scale: jfloat, width: jint, height: jint, dst: JByteBuffer<'l>, flags: jint) -> jint = 0; {
    let view = page(handle)?.view();
    with_tile(env, &dst, width, height, |pixels, width, height| {
        let viewport = Viewport { origin: vec2(origin_x, origin_y), scale, width, height };
        Ok(jint::from(render::render_selection(&view, &viewport, flags as u32, pixels).map_err(fail)?))
    })
});

native!(fn exportOutlines(env, handle: jlong, layer: jint) -> jbyteArray = std::ptr::null_mut(); {
    let layer = Layer::from_code(i64::from(layer)).map_err(fail)?;
    let bytes = render::export_outlines(&page(handle)?.view(), layer);
    byte_array(env, &bytes)
});

native!(fn pencilGrain(env, size: jint) -> jbyteArray = std::ptr::null_mut(); {
    let tile = grain::tile(count(size, "size")?).map_err(fail)?;
    byte_array(env, &tile)
});

native!(fn pencilGain(_env, argb: jint) -> jfloat = 0.0; { Ok(pencil::color_gain(argb as u32)) });

// ---------------------------------------------------------------------------------------------
// Audio replay
// ---------------------------------------------------------------------------------------------

native!(fn replaySet(env, handle: jlong, start_ms: jlong, end_ms: jlong, cursor_ms: jlong, out_dirty: JFloatArray<'l>) -> jboolean = JNI_FALSE; {
    let dirty = page(handle)?.set_replay(Some(Replay { start_ms, end_ms, cursor_ms }));
    Ok(to_jboolean(write_dirty(env, &out_dirty, dirty)?))
});

native!(fn replayClear(env, handle: jlong, out_dirty: JFloatArray<'l>) -> jboolean = JNI_FALSE; {
    let dirty = page(handle)?.set_replay(None);
    Ok(to_jboolean(write_dirty(env, &out_dirty, dirty)?))
});

// ---------------------------------------------------------------------------------------------
// Handwriting
// ---------------------------------------------------------------------------------------------

native!(fn handwritingLines(env, handle: jlong, selection_only: jboolean) -> jbyteArray = std::ptr::null_mut(); {
    let bytes = handwriting::handwriting_lines(&page(handle)?.view(), selection_only != JNI_FALSE);
    byte_array(env, &bytes)
});
