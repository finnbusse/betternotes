//! `NativePdf` entry point for the printed lines of pages. The work is done in
//! [`bn_pdf::rows`].

use jni::objects::{JIntArray, JString};
use jni::sys::jstring;

use crate::util::*;

native!(NativePdf: fn textRows(env, path: JString<'l>, pages: JIntArray<'l>) -> jstring = std::ptr::null_mut(); {
    let path = string(env, &path)?;
    let pages: Vec<i64> = read_ints(env, &pages, "pages")?.into_iter().map(i64::from).collect();
    let rows = bn_pdf::text_rows_json(&path, &pages)?;
    Ok(env.new_string(rows).map_err(jni_fail)?.into_raw())
});
