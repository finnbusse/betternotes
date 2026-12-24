//! `NativeEngine` entry points for coordinate systems and graphs of functions. The work is done
//! in [`bn_core::plot`].

use jni::objects::{JDoubleArray, JFloatArray, JString};
use jni::sys::{jboolean, jbyteArray, jdouble, jint, jlong, jstring, JNI_FALSE};
use jni::JNIEnv;

use bn_core::geom::Rect;
use bn_core::plot;

use crate::util::*;

native!(fn plotCheck(env, expr: JString<'l>) -> jint = 0; { Ok(plot::check(&string(env, &expr)?)) });

/// Writes `values`, or NaN for each of them, and returns whether there are any.
fn write_values<const N: usize>(env: &mut JNIEnv<'_>, out: &JDoubleArray<'_>, values: Option<[f64; N]>) -> JniResult<jboolean> {
    if out.is_null() {
        return Err("out must not be null".into());
    }
    let len = env.get_array_length(out).map_err(jni_fail)? as usize;
    if len < N {
        return Err(format!("out must hold at least {N} doubles, got {len}"));
    }
    env.set_double_array_region(out, 0, &values.unwrap_or([f64::NAN; N])).map_err(jni_fail)?;
    Ok(to_jboolean(values.is_some()))
}

native!(fn plotTangent(env, term: JString<'l>, x0: jdouble, out: JDoubleArray<'l>) -> jboolean = JNI_FALSE; {
    let line = plot::tangent(&string(env, &term)?, x0);
    write_values(env, &out, line)
});

native!(fn plotDerivative(env, term: JString<'l>) -> jstring = std::ptr::null_mut(); {
    match plot::derivative(&string(env, &term)?) {
        Some(text) => Ok(env.new_string(text).map_err(jni_fail)?.into_raw()),
        None => Ok(std::ptr::null_mut()),
    }
});

native!(fn plotIsEverywhere(env, term: JString<'l>) -> jboolean = JNI_FALSE; {
    Ok(to_jboolean(plot::is_everywhere(&string(env, &term)?)))
});

native!(fn plotReach(env, term: JString<'l>, from: jdouble, to: jdouble, out: JDoubleArray<'l>) -> jboolean = JNI_FALSE; {
    let values = plot::reach(&string(env, &term)?, from, to);
    write_values(env, &out, values)
});

native!(fn plotPreview(env, spec: JString<'l>) -> jbyteArray = std::ptr::null_mut(); {
    let outlines = plot::preview(&string(env, &spec)?).map_err(fail)?;
    byte_array(env, &outlines)
});

native!(fn plotCommit(env, handle: jlong, spec: JString<'l>, time_ms: jlong, out_dirty: JFloatArray<'l>) -> jint = 0; {
    let page = page(handle)?;
    let spec = string(env, &spec)?;
    write_dirty(env, &out_dirty, Rect::EMPTY)?;
    let (added, dirty) = page.add_plot(&spec, time_ms).map_err(fail)?;
    write_dirty(env, &out_dirty, dirty)?;
    Ok(added as jint)
});

native!(fn plotReadAxes(env, handle: jlong, out: JFloatArray<'l>) -> jboolean = JNI_FALSE; {
    let axes = plot::read_axes(&page(handle)?.view());
    let values = axes.as_ref().map_or([f32::NAN; 11], plot::Axes::to_array);
    write_floats(env, &out, &values, "out")?;
    Ok(to_jboolean(axes.is_some()))
});
