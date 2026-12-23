//! `NativeEngine` entry points for coordinate systems and graphs of functions.

use jni::objects::{JFloatArray, JString};
use jni::sys::{jboolean, jbyteArray, jint, jlong, JNI_FALSE};

use bn_core::geom::Rect;

use crate::util::*;

// Stub: every term is accepted.
native!(fn plotCheck(env, expr: JString<'l>) -> jint = 0; {
    string(env, &expr)?;
    Ok(0)
});

// Stub: a list of no outlines.
native!(fn plotPreview(env, spec: JString<'l>) -> jbyteArray = std::ptr::null_mut(); {
    string(env, &spec)?;
    byte_array(env, &0u32.to_le_bytes())
});

// Stub: nothing is added.
native!(fn plotCommit(env, handle: jlong, spec: JString<'l>, _time_ms: jlong, out_dirty: JFloatArray<'l>) -> jint = 0; {
    page(handle)?;
    string(env, &spec)?;
    write_dirty(env, &out_dirty, Rect::EMPTY)?;
    Ok(0)
});

// Stub: the selection holds no axes.
native!(fn plotReadAxes(env, handle: jlong, out: JFloatArray<'l>) -> jboolean = JNI_FALSE; {
    page(handle)?;
    write_floats(env, &out, &[f32::NAN; 10], "out")?;
    Ok(JNI_FALSE)
});
