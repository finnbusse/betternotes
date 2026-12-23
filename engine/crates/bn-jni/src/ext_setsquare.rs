//! `NativeEngine` entry points of the set square.

use jni::objects::JFloatArray;
use jni::sys::{jboolean, jfloat, jint, jlong};

use crate::util::*;

// Stub: no edge catches the pen.
native!(fn setSquareCatch(env, pose: JFloatArray<'l>, _x: jfloat, _y: jfloat, _glass_mm_per_pt: jfloat, _stroke_width: jfloat, out_guide: JFloatArray<'l>) -> jint = 0; {
    read_array::<3>(env, &pose, "pose")?;
    write_floats(env, &out_guide, &[f32::NAN; 5], "outGuide")?;
    Ok(0)
});

// Stub: the set square lies where the fingers put it.
native!(fn setSquareSnap(env, handle: jlong, pose: JFloatArray<'l>, _pivot_x: jfloat, _pivot_y: jfloat, _grid: JFloatArray<'l>, _settle: jboolean, out: JFloatArray<'l>) -> jint = 0; {
    page(handle)?;
    let pose: [f32; 3] = read_array(env, &pose, "pose")?;
    write_floats(env, &out, &pose, "out")?;
    Ok(0)
});
