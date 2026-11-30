//! `NativeEngine` entry points. The contract is the KDoc of
//! `app/src/main/java/de/finnbusse/betternotes/core/engine/NativeEngine.kt`.
//!
//! Every entry point runs inside [`guard`], so engine errors and panics surface as
//! `IllegalStateException` instead of crossing the FFI boundary. The functions only convert
//! between JNI and Rust types; all behaviour lives in `bn-core`.

use jni::objects::{JClass, JFloatArray, JString};
use jni::sys::{jboolean, jint, jlong, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

use bn_core::geom::Rect;
use bn_core::{Engine, EngineError};

use crate::util::{guard, JniResult};

fn engine() -> &'static Engine {
    Engine::global()
}

fn fail(error: EngineError) -> String {
    error.to_string()
}

fn jni_fail(error: jni::errors::Error) -> String {
    format!("JNI error: {error}")
}

fn to_jboolean(value: bool) -> jboolean {
    if value {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

fn string(env: &mut JNIEnv<'_>, value: &JString<'_>) -> JniResult<String> {
    Ok(env.get_string(value).map_err(jni_fail)?.into())
}

/// Writes `values` into the first elements of `array`, failing when the array is too short.
fn write_floats(env: &mut JNIEnv<'_>, array: &JFloatArray<'_>, values: &[f32], what: &str) -> JniResult<()> {
    let len = env.get_array_length(array).map_err(jni_fail)?;
    if (len as usize) < values.len() {
        return Err(format!("{what} must hold at least {} floats, got {len}", values.len()));
    }
    env.set_float_array_region(array, 0, values).map_err(jni_fail)
}

/// Writes a dirty rectangle (NaN when empty) and returns whether it is non-empty.
#[allow(dead_code)]
fn write_dirty(env: &mut JNIEnv<'_>, out: &JFloatArray<'_>, dirty: Rect) -> JniResult<bool> {
    write_floats(env, out, &dirty.to_array(), "outDirty")?;
    Ok(!dirty.is_empty())
}

#[no_mangle]
pub extern "system" fn Java_de_finnbusse_betternotes_core_engine_NativeEngine_abiVersion<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jint {
    guard(&mut env, 0, |_| Ok(bn_core::ABI_VERSION))
}

// ---------------------------------------------------------------------------------------------
// Pages
// ---------------------------------------------------------------------------------------------

#[no_mangle]
pub extern "system" fn Java_de_finnbusse_betternotes_core_engine_NativeEngine_pageOpen<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    path: JString<'l>,
) -> jlong {
    guard(&mut env, 0, |env| {
        let path = string(env, &path)?;
        Ok(engine().page_open(&path).map_err(fail)? as jlong)
    })
}

#[no_mangle]
pub extern "system" fn Java_de_finnbusse_betternotes_core_engine_NativeEngine_pageClose<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    page: jlong,
) {
    guard(&mut env, (), |_| engine().page_close(page as u64).map_err(fail))
}

#[no_mangle]
pub extern "system" fn Java_de_finnbusse_betternotes_core_engine_NativeEngine_pageSave<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    page: jlong,
) -> jboolean {
    guard(&mut env, JNI_FALSE, |_| {
        let page = engine().page(page as u64).map_err(fail)?;
        Ok(to_jboolean(page.save().map_err(fail)?))
    })
}

#[no_mangle]
pub extern "system" fn Java_de_finnbusse_betternotes_core_engine_NativeEngine_pageIsDirty<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    page: jlong,
) -> jboolean {
    guard(&mut env, JNI_FALSE, |_| Ok(to_jboolean(engine().page(page as u64).map_err(fail)?.is_dirty())))
}

#[no_mangle]
pub extern "system" fn Java_de_finnbusse_betternotes_core_engine_NativeEngine_pageRevision<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    page: jlong,
) -> jlong {
    guard(&mut env, 0, |_| Ok(engine().page(page as u64).map_err(fail)?.revision() as jlong))
}

#[no_mangle]
pub extern "system" fn Java_de_finnbusse_betternotes_core_engine_NativeEngine_pageElementCount<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    page: jlong,
    kind_mask: jint,
) -> jint {
    guard(&mut env, 0, |_| Ok(engine().page(page as u64).map_err(fail)?.element_count(kind_mask as u32) as jint))
}

#[no_mangle]
pub extern "system" fn Java_de_finnbusse_betternotes_core_engine_NativeEngine_pageContentBounds<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    page: jlong,
    out: JFloatArray<'l>,
) -> jboolean {
    guard(&mut env, JNI_FALSE, |env| {
        let bounds = engine().page(page as u64).map_err(fail)?.content_bounds();
        write_floats(env, &out, &bounds.unwrap_or(Rect::EMPTY).to_array(), "out")?;
        Ok(to_jboolean(bounds.is_some()))
    })
}
