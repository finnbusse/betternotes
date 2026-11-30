//! `NativePdf` entry points. The contract is the KDoc of
//! `app/src/main/java/de/finnbusse/betternotes/core/engine/NativePdf.kt`.

use jni::objects::{JClass, JString};
use jni::sys::{jint, jstring};
use jni::JNIEnv;

use crate::util::{guard, JniResult};

fn read(env: &mut JNIEnv, value: &JString) -> JniResult<String> {
    if value.is_null() {
        return Err("argument must not be null".into());
    }
    env.get_string(value).map(Into::into).map_err(|e| format!("invalid string argument: {e}"))
}

fn write(env: &mut JNIEnv, value: String) -> JniResult<jstring> {
    env.new_string(value).map(|s| s.into_raw()).map_err(|e| format!("cannot create result string: {e}"))
}

#[no_mangle]
pub extern "system" fn Java_de_finnbusse_betternotes_core_engine_NativePdf_inspect<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    path: JString<'l>,
) -> jstring {
    guard(&mut env, std::ptr::null_mut(), |env| {
        let path = read(env, &path)?;
        let json = bn_pdf::inspect_json(&path)?;
        write(env, json)
    })
}

#[no_mangle]
pub extern "system" fn Java_de_finnbusse_betternotes_core_engine_NativePdf_pageLinks<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    path: JString<'l>,
    page_index: jint,
) -> jstring {
    guard(&mut env, std::ptr::null_mut(), |env| {
        let path = read(env, &path)?;
        let json = bn_pdf::page_links_json(&path, page_index as i64)?;
        write(env, json)
    })
}

#[no_mangle]
pub extern "system" fn Java_de_finnbusse_betternotes_core_engine_NativePdf_extractText<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    path: JString<'l>,
    from: jint,
    to: jint,
) -> jstring {
    guard(&mut env, std::ptr::null_mut(), |env| {
        let path = read(env, &path)?;
        let json = bn_pdf::extract_text_json(&path, from as i64, to as i64);
        write(env, json)
    })
}

#[no_mangle]
pub extern "system" fn Java_de_finnbusse_betternotes_core_engine_NativePdf_compose<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    plan_json: JString<'l>,
) -> jstring {
    guard(&mut env, std::ptr::null_mut(), |env| {
        // Errors are returned as text so the caller can fall back; only JNI failures throw.
        let result = match read(env, &plan_json) {
            Ok(plan) => bn_pdf::compose_json(&plan),
            Err(message) => message,
        };
        write(env, result)
    })
}
