//! `NativePdf` entry point for the printed lines of a page.

use jni::objects::JString;
use jni::sys::{jint, jstring};

use crate::util::*;

// Stub: no page has printed lines.
native!(NativePdf: fn textRows(env, path: JString<'l>, _page_index: jint) -> jstring = std::ptr::null_mut(); {
    string(env, &path)?;
    Ok(env.new_string("[]").map_err(jni_fail)?.into_raw())
});
