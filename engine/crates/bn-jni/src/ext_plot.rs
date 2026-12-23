//! `NativeEngine` entry points for coordinate systems and graphs of functions. The work is done
//! in [`bn_core::plot`].

use jni::objects::{JFloatArray, JString};
use jni::sys::{jboolean, jbyteArray, jint, jlong, JNI_FALSE};

use bn_core::geom::Rect;
use bn_core::plot;

use crate::util::*;

native!(fn plotCheck(env, expr: JString<'l>) -> jint = 0; { Ok(plot::check(&string(env, &expr)?)) });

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
    let values = axes.as_ref().map_or([f32::NAN; 10], plot::Axes::to_array);
    write_floats(env, &out, &values, "out")?;
    Ok(to_jboolean(axes.is_some()))
});
