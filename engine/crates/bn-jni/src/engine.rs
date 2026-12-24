//! `NativeEngine` entry points. The contract is the KDoc of
//! `app/src/main/java/de/finnbusse/betternotes/core/engine/NativeEngine.kt`.
//!
//! Every entry point runs inside [`guard`], so engine errors and panics surface as
//! `IllegalStateException` instead of crossing the FFI boundary. The functions only convert
//! between JNI and Rust types and validate what Java hands over (handles, array lengths,
//! buffer capacities); all behaviour lives in `bn-core`.

use std::path::Path;
use std::sync::Arc;

use jni::objects::{JByteBuffer, JClass, JFloatArray, JIntArray, JLongArray, JString};
use jni::sys::{jboolean, jbyteArray, jfloat, jfloatArray, jint, jlong, jlongArray, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

use bn_core::backdrop::{self, Backdrop, Composite, LEVELS};
use bn_core::geom::{vec2, Affine, Rect, Vec2};
use bn_core::page::{Page, Replay};
use bn_core::render::{self, Layer, TileUpdate, Viewport};
use bn_core::storage;
use bn_core::stroke::pencil;
use bn_core::{grain, handwriting, Engine, EngineError};

use crate::util::{guard, JniResult};

/// Defines one `NativeEngine` entry point. The body runs inside [`guard`] with `$env` bound to
/// the JNI environment and must evaluate to a `JniResult` of the return type; `$default` is
/// what Java receives when an exception is pending.
macro_rules! native {
    (fn $name:ident($env:ident $(, $arg:ident: $ty:ty)* $(,)?) -> $ret:ty = $default:expr; $body:block) => {
        #[allow(non_snake_case)]
        #[export_name = concat!("Java_de_finnbusse_betternotes_core_engine_NativeEngine_", stringify!($name))]
        pub extern "system" fn $name<'l>(mut env: JNIEnv<'l>, _class: JClass<'l> $(, $arg: $ty)*) -> $ret {
            guard(&mut env, $default, |$env| $body)
        }
    };
}

// ---------------------------------------------------------------------------------------------
// Conversion helpers
// ---------------------------------------------------------------------------------------------

fn engine() -> &'static Engine {
    Engine::global()
}

fn fail(error: EngineError) -> String {
    error.to_string()
}

fn jni_fail(error: jni::errors::Error) -> String {
    format!("JNI error: {error}")
}

fn page(handle: jlong) -> JniResult<Arc<Page>> {
    engine().page(handle as u64).map_err(fail)
}

fn to_jboolean(value: bool) -> jboolean {
    if value {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

/// A count passed from Java; negative values are programming errors.
fn count(n: jint, what: &str) -> JniResult<usize> {
    usize::try_from(n).map_err(|_| format!("{what} must not be negative, got {n}"))
}

fn string(env: &mut JNIEnv<'_>, value: &JString<'_>) -> JniResult<String> {
    Ok(env.get_string(value).map_err(jni_fail)?.into())
}

/// Reads the first `needed` floats of `array`, failing when the array is shorter.
fn read_floats(env: &mut JNIEnv<'_>, array: &JFloatArray<'_>, needed: usize, what: &str) -> JniResult<Vec<f32>> {
    if array.is_null() {
        return Err(format!("{what} must not be null"));
    }
    let len = env.get_array_length(array).map_err(jni_fail)? as usize;
    if len < needed {
        return Err(format!("{what} must hold at least {needed} floats, got {len}"));
    }
    let mut values = vec![0f32; needed];
    env.get_float_array_region(array, 0, &mut values).map_err(jni_fail)?;
    Ok(values)
}

/// Reads the first `needed` integers of `array` as unsigned words.
fn read_words(env: &mut JNIEnv<'_>, array: &JIntArray<'_>, needed: usize, what: &str) -> JniResult<Vec<u32>> {
    if array.is_null() {
        return Err(format!("{what} must not be null"));
    }
    let len = env.get_array_length(array).map_err(jni_fail)? as usize;
    if len < needed {
        return Err(format!("{what} must hold at least {needed} integers, got {len}"));
    }
    let mut values = vec![0i32; needed];
    env.get_int_array_region(array, 0, &mut values).map_err(jni_fail)?;
    Ok(values.into_iter().map(|v| v as u32).collect())
}

/// Closed polygons given as `counts` (points of each) and `points` (x, y one after the other).
fn read_polygons(env: &mut JNIEnv<'_>, points: &JFloatArray<'_>, counts: &JIntArray<'_>) -> JniResult<Vec<Vec<Vec2>>> {
    if counts.is_null() {
        return Err("counts must not be null".into());
    }
    let n = env.get_array_length(counts).map_err(jni_fail)? as usize;
    let counts = read_words(env, counts, n, "counts")?;
    let total: usize = counts.iter().map(|&c| c as usize).sum();
    let points = read_floats(env, points, total.saturating_mul(2), "points")?;
    let mut rest = points.chunks_exact(2).map(|p| vec2(p[0], p[1]));
    Ok(counts.iter().map(|&c| rest.by_ref().take(c as usize).collect()).collect())
}

fn read_matrix(env: &mut JNIEnv<'_>, array: &JFloatArray<'_>) -> JniResult<Affine> {
    let m = read_floats(env, array, 6, "matrix")?;
    Ok(Affine::from_array([m[0], m[1], m[2], m[3], m[4], m[5]]))
}

/// Writes `values` into the first elements of `array`, failing when the array is too short.
fn write_floats(env: &mut JNIEnv<'_>, array: &JFloatArray<'_>, values: &[f32], what: &str) -> JniResult<()> {
    if array.is_null() {
        return Err(format!("{what} must not be null"));
    }
    let len = env.get_array_length(array).map_err(jni_fail)? as usize;
    if len < values.len() {
        return Err(format!("{what} must hold at least {} floats, got {len}", values.len()));
    }
    env.set_float_array_region(array, 0, values).map_err(jni_fail)
}

/// Writes a dirty rectangle (four NaN when empty) and returns whether it is non-empty.
fn write_dirty(env: &mut JNIEnv<'_>, out: &JFloatArray<'_>, dirty: Rect) -> JniResult<bool> {
    write_floats(env, out, &dirty.to_array(), "outDirty")?;
    Ok(!dirty.is_empty())
}

/// Writes the dirty area of a selection change and returns the number of selected elements.
fn write_selected(env: &mut JNIEnv<'_>, out: &JFloatArray<'_>, (selected, dirty): (usize, Rect)) -> JniResult<jint> {
    write_dirty(env, out, dirty)?;
    Ok(selected as jint)
}

fn byte_array(env: &mut JNIEnv<'_>, bytes: &[u8]) -> JniResult<jbyteArray> {
    Ok(env.byte_array_from_slice(bytes).map_err(jni_fail)?.into_raw())
}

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

/// Runs `body` with what the direct `ByteBuffer` `backdrop` holds for the page area `area`, or
/// with `None` when it is null. The app never writes to a finished backdrop, so its bytes can be
/// read in place.
fn with_backdrop<R>(env: &mut JNIEnv<'_>, backdrop: &JByteBuffer<'_>, area: &Rect, body: impl FnOnce(&mut JNIEnv<'_>, Option<&Backdrop>) -> JniResult<R>) -> JniResult<R> {
    if backdrop.is_null() {
        return body(env, None);
    }
    let address = env.get_direct_buffer_address(backdrop).map_err(|_| "backdrop must be a direct ByteBuffer".to_string())?;
    let capacity = env.get_direct_buffer_capacity(backdrop).map_err(jni_fail)?;
    if address.is_null() {
        return Err("backdrop has no memory".into());
    }
    // SAFETY: the buffer is a parameter of the running native call, which keeps it alive, and
    // `address` points to `capacity` bytes that are never written after the buffer was filled.
    let bytes = unsafe { std::slice::from_raw_parts(address, capacity) };
    let backdrop = Backdrop::parse(bytes, area).map_err(fail)?;
    body(env, Some(&backdrop))
}

/// Every place of a page.
const EVERYWHERE: Rect = Rect { l: f32::NEG_INFINITY, t: f32::NEG_INFINITY, r: f32::INFINITY, b: f32::INFINITY };

/// The page area of a tile and of the pixels around it (nothing for a tile the renderer refuses).
fn tile_area(origin_x: jfloat, origin_y: jfloat, scale: jfloat, width: jint, height: jint) -> Rect {
    Rect { l: origin_x, t: origin_y, r: origin_x + width as f32 / scale, b: origin_y + height as f32 / scale }.inflate(2.0 / scale)
}

// ---------------------------------------------------------------------------------------------
// Pages
// ---------------------------------------------------------------------------------------------

native!(fn abiVersion(_env) -> jint = 0; { Ok(bn_core::ABI_VERSION) });

native!(fn diskCounters(env, out: JLongArray<'l>) -> () = (); {
    env.set_long_array_region(&out, 0, &bn_core::disk_counters().map(|n| n as i64)).map_err(jni_fail)
});

native!(fn pageOpen(env, path: JString<'l>) -> jlong = 0; {
    let path = string(env, &path)?;
    Ok(engine().page_open(&path).map_err(fail)? as jlong)
});

native!(fn pageClose(_env, handle: jlong) -> () = (); { engine().page_close(handle as u64).map_err(fail) });

native!(fn pageSave(_env, handle: jlong) -> jboolean = JNI_FALSE; { Ok(to_jboolean(page(handle)?.save().map_err(fail)?)) });

native!(fn pageSaveErased(_env, handle: jlong, until: jlong) -> jboolean = JNI_FALSE; {
    Ok(to_jboolean(page(handle)?.save_erased(until as u64).map_err(fail)?))
});

native!(fn pageIsDirty(_env, handle: jlong) -> jboolean = JNI_FALSE; { Ok(to_jboolean(page(handle)?.is_dirty())) });

native!(fn pageHealth(_env, handle: jlong) -> jint = 0; { Ok(page(handle)?.health() as jint) });

native!(fn pageResetDamaged(_env, handle: jlong) -> jboolean = JNI_FALSE; {
    Ok(to_jboolean(page(handle)?.reset_damaged().map_err(fail)?))
});

native!(fn pageLog(_env, handle: jlong, sync: jboolean) -> jboolean = JNI_FALSE; {
    Ok(to_jboolean(page(handle)?.log_changes(sync != JNI_FALSE).map_err(fail)?))
});

native!(fn pageDraft(env, handle: jlong, id: jlong, payload: JString<'l>, height: jfloat) -> () = (); {
    let payload = if payload.is_null() { None } else { Some(string(env, &payload)?) };
    page(handle)?.set_draft(id as u64, payload, height);
    Ok(())
});

native!(fn pageRecovery(_env, handle: jlong) -> jint = 0; {
    let recovery = page(handle)?.recovery();
    Ok(jint::from(recovery.recovered) | jint::from(recovery.kept) << 1)
});

native!(fn pageMoveBegin(_env, handle: jlong) -> () = (); { page(handle)?.move_begin(); Ok(()) });

native!(fn pageMoveEnd(_env, handle: jlong) -> () = (); { page(handle)?.move_end(); Ok(()) });

native!(fn pageMoveDone(_env, handle: jlong) -> () = (); { page(handle)?.move_done(); Ok(()) });

native!(fn pageTakeOver(env, handle: jlong, path: JString<'l>, out_dirty: JFloatArray<'l>) -> jboolean = JNI_FALSE; {
    write_dirty(env, &out_dirty, Rect::EMPTY)?;
    let path = string(env, &path)?;
    let dirty = page(handle)?.take_over(Path::new(&path)).map_err(fail)?;
    write_dirty(env, &out_dirty, dirty)?;
    Ok(JNI_TRUE)
});

native!(fn pageFilesAlike(env, path: JString<'l>, other: JString<'l>) -> jboolean = JNI_FALSE; {
    let (path, other) = (string(env, &path)?, string(env, &other)?);
    Ok(to_jboolean(storage::same_content(Path::new(&path), Path::new(&other))))
});

native!(fn pageFileCheck(env, path: JString<'l>, full: jboolean) -> jint = 0; {
    let path = string(env, &path)?;
    Ok(storage::check_file(Path::new(&path), full != JNI_FALSE) as jint)
});

native!(fn pageRevision(_env, handle: jlong) -> jlong = 0; { Ok(page(handle)?.revision() as jlong) });

native!(fn pageBoxesRevision(_env, handle: jlong) -> jlong = 0; { Ok(page(handle)?.view().boxes as jlong) });

native!(fn pageElementCount(_env, handle: jlong, kind_mask: jint) -> jint = 0; {
    Ok(page(handle)?.element_count(kind_mask as u32) as jint)
});

native!(fn pageContentBounds(env, handle: jlong, out: JFloatArray<'l>) -> jboolean = JNI_FALSE; {
    let bounds = page(handle)?.content_bounds();
    write_floats(env, &out, &bounds.unwrap_or(Rect::EMPTY).to_array(), "out")?;
    Ok(to_jboolean(bounds.is_some()))
});

// ---------------------------------------------------------------------------------------------
// Stroke input
// ---------------------------------------------------------------------------------------------

native!(fn strokeBegin(_env, handle: jlong, brush: jint, argb: jint, width: jfloat, sensitivity: jfloat, flags: jint, time_ms: jlong) -> jlong = 0; {
    let stroke = engine().stroke_begin(handle as u64, brush, argb as u32, width, sensitivity, flags as u32, time_ms).map_err(fail)?;
    Ok(stroke as jlong)
});

native!(fn strokeFeed(env, stroke: jlong, points: JFloatArray<'l>, n: jint) -> () = (); {
    let n = count(n, "n")?;
    let points = read_floats(env, &points, n.saturating_mul(5), "points")?;
    engine().stroke_feed(stroke as u64, &points, n).map_err(fail)
});

native!(fn strokeAdd(env, stroke: jlong, points: JFloatArray<'l>, n: jint, predicted: JFloatArray<'l>, m: jint) -> jfloatArray = std::ptr::null_mut(); {
    let n = count(n, "n")?;
    let points = read_floats(env, &points, n.saturating_mul(5), "points")?;
    // `predicted` is optional.
    let m = if predicted.is_null() { 0 } else { count(m, "m")? };
    let predicted = if m == 0 { Vec::new() } else { read_floats(env, &predicted, m.saturating_mul(5), "predicted")? };
    let delta = engine().stroke_add(stroke as u64, &points, n, &predicted, m).map_err(fail)?;
    let array = env.new_float_array(delta.len() as jint).map_err(jni_fail)?;
    env.set_float_array_region(&array, 0, &delta).map_err(jni_fail)?;
    Ok(array.into_raw())
});

native!(fn strokeSnapShape(_env, stroke: jlong, allowed_mask: jint) -> jint = 0; {
    engine().stroke_snap_shape(stroke as u64, allowed_mask as u32).map_err(fail)
});

native!(fn strokeSetShape(_env, stroke: jlong, shape: jint) -> () = (); {
    engine().stroke_set_shape(stroke as u64, shape).map_err(fail)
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
    if ids.is_null() {
        return Err("ids must not be null".into());
    }
    let mut values = vec![0i64; env.get_array_length(&ids).map_err(jni_fail)? as usize];
    env.get_long_array_region(&ids, 0, &mut values).map_err(jni_fail)?;
    let ids: Vec<u64> = values.into_iter().map(|id| id as u64).collect();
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
    let ids: Vec<i64> = page(handle)?.selection_ids().into_iter().map(|id| id as i64).collect();
    let array = env.new_long_array(ids.len() as jint).map_err(jni_fail)?;
    env.set_long_array_region(&array, 0, &ids).map_err(jni_fail)?;
    Ok(array.into_raw())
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

native!(fn selectionSetExact(env, handle: jlong, exact: jboolean, out_dirty: JFloatArray<'l>) -> jboolean = JNI_FALSE; {
    write_dirty(env, &out_dirty, Rect::EMPTY)?;
    let dirty = page(handle)?.selection_set_exact(exact != JNI_FALSE);
    Ok(to_jboolean(write_dirty(env, &out_dirty, dirty)?))
});

native!(fn selectionInk(_env, handle: jlong) -> jint = 0; { Ok(page(handle)?.selection_ink() as jint) });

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

native!(fn renderTileOver(env, handle: jlong, layer: jint, origin_x: jfloat, origin_y: jfloat, scale: jfloat, width: jint, height: jint, dst: JByteBuffer<'l>, flags: jint, ground: JByteBuffer<'l>) -> jint = 0; {
    let view = page(handle)?.view();
    let layer = Layer::from_code(i64::from(layer)).map_err(fail)?;
    let area = tile_area(origin_x, origin_y, scale, width, height);
    with_backdrop(env, &ground, &area, |env, ground| {
        with_tile(env, &dst, width, height, |pixels, width, height| {
            let viewport = Viewport { origin: vec2(origin_x, origin_y), scale, width, height };
            Ok(jint::from(render::render_tile_over(&view, layer, &viewport, flags as u32, ground, pixels).map_err(fail)?))
        })
    })
});

native!(fn updateTile(env, handle: jlong, layer: jint, origin_x: jfloat, origin_y: jfloat, scale: jfloat, width: jint, height: jint, dst: JByteBuffer<'l>, flags: jint, ground: JByteBuffer<'l>, view: JLongArray<'l>) -> jint = 0; {
    let page = page(handle)?;
    let layer = Layer::from_code(i64::from(layer)).map_err(fail)?;
    if env.get_array_length(&view).map_err(jni_fail)? < 1 {
        return Err("view must have one element".into());
    }
    let mut seen = [0i64];
    env.get_long_array_region(&view, 0, &mut seen).map_err(jni_fail)?;
    let (old, now) = (page.view_with(seen[0] as u64), page.view());
    let area = tile_area(origin_x, origin_y, scale, width, height);
    let update = with_backdrop(env, &ground, &area, |env, ground| {
        with_tile(env, &dst, width, height, |pixels, width, height| {
            let viewport = Viewport { origin: vec2(origin_x, origin_y), scale, width, height };
            render::update_tile(old.as_deref(), &now, layer, &viewport, flags as u32, ground, pixels).map_err(fail)
        })
    })?;
    env.set_long_array_region(&view, 0, &[now.id as i64]).map_err(jni_fail)?;
    Ok(match update {
        TileUpdate::Empty => 0,
        TileUpdate::Drawn => 1,
        TileUpdate::Same => 2,
    })
});

native!(fn renderSelectionOver(env, handle: jlong, origin_x: jfloat, origin_y: jfloat, scale: jfloat, width: jint, height: jint, dst: JByteBuffer<'l>, flags: jint, ground: JByteBuffer<'l>) -> jint = 0; {
    let view = page(handle)?.view();
    let area = tile_area(origin_x, origin_y, scale, width, height);
    with_backdrop(env, &ground, &area, |env, ground| {
        with_tile(env, &dst, width, height, |pixels, width, height| {
            let viewport = Viewport { origin: vec2(origin_x, origin_y), scale, width, height };
            Ok(jint::from(render::render_selection_over(&view, &viewport, flags as u32, ground, pixels).map_err(fail)?))
        })
    })
});

native!(fn exportOutlinesOver(env, handle: jlong, layer: jint, flags: jint, ground: JByteBuffer<'l>) -> jbyteArray = std::ptr::null_mut(); {
    let view = page(handle)?.view();
    let layer = Layer::from_code(i64::from(layer)).map_err(fail)?;
    let bytes = with_backdrop(env, &ground, &EVERYWHERE, |_, ground| Ok(render::export_outlines_over(&view, layer, flags as u32, ground)))?;
    byte_array(env, &bytes)
});

native!(fn backdropField(env, colors: JIntArray<'l>, layers: JIntArray<'l>, layer_count: jint, width: jint, height: jint, oversample: jint, origin_x: jfloat, origin_y: jfloat, cell: jfloat, paper: jint) -> jbyteArray = std::ptr::null_mut(); {
    let (width, height) = (count(width, "width")?, count(height, "height")?);
    let oversample = count(oversample, "oversample")?;
    let cells = width.checked_mul(height).ok_or("backdrop size overflows")?;
    let pixels = cells.saturating_mul(oversample).saturating_mul(oversample);
    let colors = read_words(env, &colors, pixels, "colors")?;
    // The app draws them as opaque colours; what it left transparent has no layer.
    let mut layers = read_words(env, &layers, pixels, "layers")?;
    for layer in &mut layers {
        *layer = if *layer >> 24 == 0 { backdrop::NO_LAYER } else { *layer & 0x00FF_FFFF };
    }
    let composite = Composite {
        colors: &colors,
        layers: &layers,
        layer_count: count(layer_count, "layerCount")?,
        width,
        height,
        oversample,
        origin: vec2(origin_x, origin_y),
        cell,
        paper: paper as u32,
    };
    let field = backdrop::field(&composite).map_err(fail)?;
    byte_array(env, &backdrop::encode_field(&field))
});

native!(fn backdropPart(env, points: JFloatArray<'l>, counts: JIntArray<'l>, polygons: JIntArray<'l>) -> jbyteArray = std::ptr::null_mut(); {
    let per_level = read_words(env, &polygons, LEVELS, "polygons")?;
    let mut rest = read_polygons(env, &points, &counts)?.into_iter();
    let levels: [Vec<Vec<Vec2>>; LEVELS] = std::array::from_fn(|level| rest.by_ref().take(per_level[level] as usize).collect());
    byte_array(env, &backdrop::encode_part(levels.each_ref().map(Vec::as_slice)))
});

native!(fn backdropPlace(env, ground: JByteBuffer<'l>, level: jint, l: jfloat, t: jfloat, r: jfloat, b: jfloat) -> jint = 0; {
    let level = count(level, "level")?;
    if level >= LEVELS {
        return Err(format!("unknown level {level}"));
    }
    let area = Rect { l, t, r, b };
    with_backdrop(env, &ground, &area, |_, ground| Ok(ground.map_or(0, |ground| ground.place(level, &area) as jint)))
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
