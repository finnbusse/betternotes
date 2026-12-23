//! `NativePdf` entry point for the printed lines of a page. The work is done in
//! [`bn_pdf::rows`].

use jni::objects::JString;
use jni::sys::{jint, jstring};

use crate::util::*;

native!(NativePdf: fn textRows(env, path: JString<'l>, page_index: jint) -> jstring = std::ptr::null_mut(); {
    let path = string(env, &path)?;
    let rows = bn_pdf::text_rows_json(&path, page_index as i64)?;
    Ok(env.new_string(rows).map_err(jni_fail)?.into_raw())
});
