//! `NativeEngine` entry points of the set square. The geometry is in [`bn_core::setsquare`].

use jni::objects::JFloatArray;
use jni::sys::{jboolean, jfloat, jint, jlong, JNI_FALSE};

use bn_core::geom::vec2;
use bn_core::setsquare::{self, Pose};

use crate::util::*;

native!(fn setSquareCatch(env, pose: JFloatArray<'l>, x: jfloat, y: jfloat, glass_mm_per_pt: jfloat, stroke_width: jfloat, out_guide: JFloatArray<'l>) -> jint = 0; {
    let pose = Pose::from_array(read_array(env, &pose, "pose")?);
    let Some((edge, guide)) = setsquare::catch(&pose, vec2(x, y), glass_mm_per_pt, stroke_width) else {
        write_floats(env, &out_guide, &[f32::NAN; 5], "outGuide")?;
        return Ok(0);
    };
    // A width of 0: the stroke keeps the one it was started with.
    write_floats(env, &out_guide, &[guide.a.x, guide.a.y, guide.b.x, guide.b.y, 0.0], "outGuide")?;
    Ok(edge as jint)
});

native!(fn setSquareSnap(env, handle: jlong, pose: JFloatArray<'l>, pivot_x: jfloat, pivot_y: jfloat, grid: JFloatArray<'l>, settle: jboolean, out: JFloatArray<'l>) -> jint = 0; {
    let page = page(handle)?;
    let pose = Pose::from_array(read_array(env, &pose, "pose")?);
    let grid = read_grid(env, &grid)?;
    let shown = read_shown(env, &out)?.map(Pose::from_array);
    let (snapped, caught) =
        setsquare::snap(&page.view(), &pose, vec2(pivot_x, pivot_y), grid.as_ref(), settle != JNI_FALSE, shown.as_ref());
    write_floats(env, &out, &snapped.to_array(), "out")?;
    Ok(caught as jint)
});
