//! `NativeEngine` entry points for coordinate systems and graphs of functions. The work is done
//! in [`bn_core::plot`].

use std::sync::{Mutex, PoisonError};

use jni::objects::{JDoubleArray, JFloatArray, JString};
use jni::sys::{jboolean, jbyteArray, jdouble, jdoubleArray, jfloat, jfloatArray, jint, jlong, jstring, JNI_FALSE};
use jni::JNIEnv;

use bn_core::geom::{vec2, Rect, Vec2};
use bn_core::plot;
use bn_core::plot::fit::{fit, Axis};
use bn_core::plot::nearest::{Finger, View};
use bn_core::plot::{special, words, Term};

use crate::util::*;

native!(fn plotCheck(env, expr: JString<'l>) -> jint = 0; { Ok(plot::check(&string(env, &expr)?)) });

/// Fails unless `array` holds at least `needed` doubles.
fn check_doubles(env: &mut JNIEnv<'_>, array: &JDoubleArray<'_>, needed: usize, what: &str) -> JniResult<()> {
    if array.is_null() {
        return Err(format!("{what} must not be null"));
    }
    let len = env.get_array_length(array).map_err(jni_fail)? as usize;
    if len < needed {
        return Err(format!("{what} must hold at least {needed} doubles, got {len}"));
    }
    Ok(())
}

fn read_doubles<const N: usize>(env: &mut JNIEnv<'_>, array: &JDoubleArray<'_>, what: &str) -> JniResult<[f64; N]> {
    check_doubles(env, array, N, what)?;
    let mut values = [0.0; N];
    env.get_double_array_region(array, 0, &mut values).map_err(jni_fail)?;
    Ok(values)
}

/// Writes `values`, or NaN for each of them, and returns whether there are any.
fn write_values<const N: usize>(env: &mut JNIEnv<'_>, out: &JDoubleArray<'_>, values: Option<[f64; N]>) -> JniResult<jboolean> {
    check_doubles(env, out, N, "out")?;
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

native!(fn plotLetters(env, term: JString<'l>) -> jstring = std::ptr::null_mut(); {
    let letters = plot::letters(&string(env, &term)?);
    Ok(env.new_string(letters).map_err(jni_fail)?.into_raw())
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

native!(fn plotPlaces(env, term: JString<'l>, others: JString<'l>, from: jdouble, to: jdouble, steps: jint, dx: jint, dy: jint, pi: jboolean) -> jdoubleArray = std::ptr::null_mut(); {
    let (term, others) = (string(env, &term)?, string(env, &others)?);
    let others: Vec<&str> = others.lines().collect();
    let found = special::places(&term, &others, from, to, count(steps, "steps")?).unwrap_or_default();
    let values = words::to_array(&found, dx, dy, pi != JNI_FALSE);
    let array = env.new_double_array(values.len() as jint).map_err(jni_fail)?;
    env.set_double_array_region(&array, 0, &values).map_err(jni_fail)?;
    Ok(array.into_raw())
});

native!(fn plotRunning(env, term: JString<'l>, x: jdouble, dx: jint, dy: jint, dp_per_y: jdouble, out: JDoubleArray<'l>) -> jboolean = JNI_FALSE; {
    let term = Term::parse(&string(env, &term)?).ok();
    let pair = term.and_then(|term| words::running(&term, x, dx, dy, dp_per_y));
    let values = pair.map(|[x, y]| {
        let ([a, b, c, d], [e, f, g, h]) = (x.to_array(), y.to_array());
        [a, b, c, d, e, f, g, h]
    });
    write_values(env, &out, values)
});

/// The finger that was on a curve last, with the term of that: while it moves nothing has to be read or
/// made ready again.
static FINGER: Mutex<Option<(String, Finger)>> = Mutex::new(None);

native!(fn plotNearest(env, term: JString<'l>, view: JDoubleArray<'l>, px: jdouble, py: jdouble, last: jdouble, way: jdouble, out: JDoubleArray<'l>) -> jboolean = JNI_FALSE; {
    let term = string(env, &term)?;
    let [left, right, low, high, scale_x, scale_y] = read_doubles(env, &view, "view")?;
    let view = View { left, right, low, high, scale_x, scale_y };
    let last = (!last.is_nan()).then_some((last, way));
    let mut cached = FINGER.lock().unwrap_or_else(PoisonError::into_inner);
    if cached.as_ref().is_none_or(|(known, _)| *known != term) {
        *cached = Term::parse(&term).ok().map(|parsed| (term, Finger::new(parsed)));
    }
    let nearest = cached.as_mut().and_then(|(_, finger)| finger.at(&view, (px, py), last));
    drop(cached);
    write_values(env, &out, nearest.map(|nearest| [nearest.x, nearest.y, nearest.distance]))
});

native!(fn plotFit(env, terms: JString<'l>, axes: JDoubleArray<'l>, out: JDoubleArray<'l>) -> jboolean = JNI_FALSE; {
    let terms = string(env, &terms)?;
    let terms: Vec<&str> = terms.lines().collect();
    let [x_from, x_to, x_unit, y_from, y_to, y_unit] = read_doubles(env, &axes, "axes")?;
    let axis = |values: [f64; 3], name: &str| Axis::from_array(values).ok_or_else(|| format!("{values:?} is no {name} axis"));
    let fitted = fit(&terms, axis([x_from, x_to, x_unit], "x")?, axis([y_from, y_to, y_unit], "y")?);
    let values = fitted.map(|(x, y)| {
        let ([a, b, c], [d, e, f]) = (x.to_array(), y.to_array());
        [a, b, c, d, e, f]
    });
    write_values(env, &out, values)
});

/// The place of a tap, `None` for the plot that is selected.
fn place(x: jfloat, y: jfloat) -> Option<Vec2> {
    (!x.is_nan()).then_some(vec2(x, y))
}

native!(fn plotAt(env, handle: jlong, x: jfloat, y: jfloat, reach: jfloat, out: JFloatArray<'l>) -> jstring = std::ptr::null_mut(); {
    let found = page(handle)?.plot_at(place(x, y), f64::from(reach));
    let values = found.as_ref().map_or([f32::NAN; 11], |(_, axes)| axes.to_array());
    write_floats(env, &out, &values, "out")?;
    match found {
        Some((description, _)) => Ok(env.new_string(description).map_err(jni_fail)?.into_raw()),
        None => Ok(std::ptr::null_mut()),
    }
});

native!(fn plotKnobs(env, handle: jlong) -> jfloatArray = std::ptr::null_mut(); {
    let knobs = page(handle)?.view().plot_knobs();
    float_array(env, &knobs)
});

native!(fn plotLift(env, handle: jlong, x: jfloat, y: jfloat, reach: jfloat, out_dirty: JFloatArray<'l>) -> jboolean = JNI_FALSE; {
    let page = page(handle)?;
    write_dirty(env, &out_dirty, Rect::EMPTY)?;
    let lifted = page.lift_plot(place(x, y), f64::from(reach));
    write_dirty(env, &out_dirty, lifted.unwrap_or(Rect::EMPTY))?;
    Ok(to_jboolean(lifted.is_some()))
});

native!(fn plotDrop(env, handle: jlong, out_dirty: JFloatArray<'l>) -> jboolean = JNI_FALSE; {
    let page = page(handle)?;
    write_dirty(env, &out_dirty, Rect::EMPTY)?;
    let dirty = page.drop_plot();
    Ok(to_jboolean(write_dirty(env, &out_dirty, dirty)?))
});

native!(fn plotReplace(env, handle: jlong, spec: JString<'l>, time_ms: jlong, out_dirty: JFloatArray<'l>) -> jint = 0; {
    let page = page(handle)?;
    let spec = string(env, &spec)?;
    write_dirty(env, &out_dirty, Rect::EMPTY)?;
    let (count, dirty) = page.replace_plot(&spec, time_ms).map_err(fail)?;
    write_dirty(env, &out_dirty, dirty)?;
    Ok(count as jint)
});
