//! Helpers shared by all JNI entry points: the macro that defines them, error handling and the
//! conversion of arguments and results.
//!
//! Every entry point runs inside [`guard`], so engine errors and panics surface as
//! `IllegalStateException` instead of crossing the FFI boundary.

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::Arc;

use jni::objects::{JFloatArray, JIntArray, JLongArray, JString};
use jni::sys::{jboolean, jbyteArray, jfloatArray, jint, jlong, jlongArray, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

use bn_core::geom::{vec2, Affine, Rect, Vec2};
use bn_core::page::Page;
use bn_core::snapping::PaperGrid;
use bn_core::{Engine, EngineError};

/// Error type of JNI entry point bodies; the message becomes the Java exception message.
pub type JniResult<T> = Result<T, String>;

/// Defines one entry point of `NativeEngine`, or of the object named before the colon. The body
/// runs inside [`guard`] with `$env` bound to the JNI environment and must evaluate to a
/// `JniResult` of the return type; `$default` is what Java receives when an exception is pending.
macro_rules! native {
    (fn $($function:tt)*) => {
        $crate::util::native!(NativeEngine: fn $($function)*);
    };
    ($object:ident: fn $name:ident($env:ident $(, $arg:ident: $ty:ty)* $(,)?) -> $ret:ty = $default:expr; $body:block) => {
        #[allow(non_snake_case)]
        #[export_name = concat!("Java_de_finnbusse_betternotes_core_engine_", stringify!($object), "_", stringify!($name))]
        pub extern "system" fn $name<'l>(mut env: jni::JNIEnv<'l>, _class: jni::objects::JClass<'l> $(, $arg: $ty)*) -> $ret {
            $crate::util::guard(&mut env, $default, |$env| $body)
        }
    };
}
pub(crate) use native;

/// Runs `body`, converting an `Err` or a panic into a pending `java.lang.IllegalStateException`
/// and returning `default` to the JVM in that case.
pub fn guard<'l, T>(env: &mut JNIEnv<'l>, default: T, body: impl FnOnce(&mut JNIEnv<'l>) -> JniResult<T>) -> T {
    let result = catch_unwind(AssertUnwindSafe(|| body(env)));
    let message = match result {
        Ok(Ok(value)) => return value,
        Ok(Err(message)) => message,
        Err(panic) => {
            if let Some(text) = panic.downcast_ref::<&str>() {
                format!("engine panic: {text}")
            } else if let Some(text) = panic.downcast_ref::<String>() {
                format!("engine panic: {text}")
            } else {
                "engine panic".to_string()
            }
        }
    };
    if !env.exception_check().unwrap_or(false) {
        let _ = env.throw_new("java/lang/IllegalStateException", message);
    }
    default
}

/// The engine all entry points work on.
pub fn engine() -> &'static Engine {
    Engine::global()
}

/// The exception message of an engine error.
pub fn fail(error: EngineError) -> String {
    error.to_string()
}

/// The exception message of a failed JNI call.
pub fn jni_fail(error: jni::errors::Error) -> String {
    format!("JNI error: {error}")
}

/// The page behind a handle.
pub fn page(handle: jlong) -> JniResult<Arc<Page>> {
    engine().page(handle as u64).map_err(fail)
}

/// The JNI form of a truth value.
pub fn to_jboolean(value: bool) -> jboolean {
    if value {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

/// A count passed from Java; negative values are programming errors.
pub fn count(n: jint, what: &str) -> JniResult<usize> {
    usize::try_from(n).map_err(|_| format!("{what} must not be negative, got {n}"))
}

/// The content of a Java string.
pub fn string(env: &mut JNIEnv<'_>, value: &JString<'_>) -> JniResult<String> {
    Ok(env.get_string(value).map_err(jni_fail)?.into())
}

/// Fails unless `array` holds at least `needed` floats. Returns its length.
pub fn check_floats(env: &mut JNIEnv<'_>, array: &JFloatArray<'_>, needed: usize, what: &str) -> JniResult<usize> {
    if array.is_null() {
        return Err(format!("{what} must not be null"));
    }
    let len = env.get_array_length(array).map_err(jni_fail)? as usize;
    if len < needed {
        return Err(format!("{what} must hold at least {needed} floats, got {len}"));
    }
    Ok(len)
}

/// Reads the first `needed` floats of `array`, failing when the array is shorter.
pub fn read_floats(env: &mut JNIEnv<'_>, array: &JFloatArray<'_>, needed: usize, what: &str) -> JniResult<Vec<f32>> {
    check_floats(env, array, needed, what)?;
    let mut values = vec![0f32; needed];
    env.get_float_array_region(array, 0, &mut values).map_err(jni_fail)?;
    Ok(values)
}

/// Reads the first `N` floats of `array`, failing when the array is shorter.
pub fn read_array<const N: usize>(env: &mut JNIEnv<'_>, array: &JFloatArray<'_>, what: &str) -> JniResult<[f32; N]> {
    check_floats(env, array, N, what)?;
    let mut values = [0f32; N];
    env.get_float_array_region(array, 0, &mut values).map_err(jni_fail)?;
    Ok(values)
}

/// Reads what the previous call of the same gesture has written into its result array. `None`
/// when it is a new one: nothing but zeros.
pub fn read_shown<const N: usize>(env: &mut JNIEnv<'_>, out: &JFloatArray<'_>) -> JniResult<Option<[f32; N]>> {
    Ok(Some(read_array(env, out, "out")?).filter(|shown| *shown != [0.0; N]))
}

/// Reads the printed grid of a page (`[x0, y0, dx, dy]`, and `left, top, right, bottom` of where it is printed when
/// there are eight numbers), `None` when the caller passes null.
pub fn read_grid(env: &mut JNIEnv<'_>, grid: &JFloatArray<'_>) -> JniResult<Option<PaperGrid>> {
    if grid.is_null() {
        return Ok(None);
    }
    let has_edges = env.get_array_length(grid).map_err(jni_fail)? >= 8;
    let grid = if has_edges { read_array::<8>(env, grid, "grid")?.to_vec() } else { read_array::<4>(env, grid, "grid")?.to_vec() };
    Ok(Some(PaperGrid::from_slice(&grid)))
}

/// Reads an affine map (`[a, b, c, d, tx, ty]`).
pub fn read_matrix(env: &mut JNIEnv<'_>, array: &JFloatArray<'_>) -> JniResult<Affine> {
    Ok(Affine::from_array(read_array(env, array, "matrix")?))
}

/// Reads the first `needed` integers of `array` as unsigned words.
pub fn read_words(env: &mut JNIEnv<'_>, array: &JIntArray<'_>, needed: usize, what: &str) -> JniResult<Vec<u32>> {
    if array.is_null() {
        return Err(format!("{what} must not be null"));
    }
    let len = env.get_array_length(array).map_err(jni_fail)? as usize;
    if len < needed {
        return Err(format!("{what} must hold at least {needed} integers, got {len}"));
    }
    let mut values = vec![0i32; needed];
    env.get_int_array_region(array, 0, &mut values).map_err(jni_fail)?;
    Ok(values.into_iter().map(|v| v as u32).collect())
}

/// Reads all integers in `array`.
pub fn read_ints(env: &mut JNIEnv<'_>, array: &JIntArray<'_>, what: &str) -> JniResult<Vec<i32>> {
    if array.is_null() {
        return Err(format!("{what} must not be null"));
    }
    let mut values = vec![0i32; env.get_array_length(array).map_err(jni_fail)? as usize];
    env.get_int_array_region(array, 0, &mut values).map_err(jni_fail)?;
    Ok(values)
}

/// Closed polygons given as `counts` (points of each) and `points` (x, y one after the other).
pub fn read_polygons(env: &mut JNIEnv<'_>, points: &JFloatArray<'_>, counts: &JIntArray<'_>) -> JniResult<Vec<Vec<Vec2>>> {
    if counts.is_null() {
        return Err("counts must not be null".into());
    }
    let n = env.get_array_length(counts).map_err(jni_fail)? as usize;
    let counts = read_words(env, counts, n, "counts")?;
    let total: usize = counts.iter().map(|&c| c as usize).sum();
    let points = read_floats(env, points, total.saturating_mul(2), "points")?;
    let mut rest = points.chunks_exact(2).map(|p| vec2(p[0], p[1]));
    Ok(counts.iter().map(|&c| rest.by_ref().take(c as usize).collect()).collect())
}

/// Reads all element ids in `array`.
pub fn read_ids(env: &mut JNIEnv<'_>, array: &JLongArray<'_>, what: &str) -> JniResult<Vec<u64>> {
    if array.is_null() {
        return Err(format!("{what} must not be null"));
    }
    let mut values = vec![0i64; env.get_array_length(array).map_err(jni_fail)? as usize];
    env.get_long_array_region(array, 0, &mut values).map_err(jni_fail)?;
    Ok(values.into_iter().map(|id| id as u64).collect())
}

/// Writes `values` into the first elements of `array`, failing when the array is too short.
pub fn write_floats(env: &mut JNIEnv<'_>, array: &JFloatArray<'_>, values: &[f32], what: &str) -> JniResult<()> {
    check_floats(env, array, values.len(), what)?;
    env.set_float_array_region(array, 0, values).map_err(jni_fail)
}

/// Writes a dirty rectangle (four NaN when empty) and returns whether it is non-empty.
pub fn write_dirty(env: &mut JNIEnv<'_>, out: &JFloatArray<'_>, dirty: Rect) -> JniResult<bool> {
    write_floats(env, out, &dirty.to_array(), "outDirty")?;
    Ok(!dirty.is_empty())
}

/// Writes the dirty area of a selection change and returns the number of selected elements.
pub fn write_selected(env: &mut JNIEnv<'_>, out: &JFloatArray<'_>, (selected, dirty): (usize, Rect)) -> JniResult<jint> {
    write_dirty(env, out, dirty)?;
    Ok(selected as jint)
}

/// A new Java `float[]`.
pub fn float_array(env: &mut JNIEnv<'_>, values: &[f32]) -> JniResult<jfloatArray> {
    let array = env.new_float_array(values.len() as jint).map_err(jni_fail)?;
    env.set_float_array_region(&array, 0, values).map_err(jni_fail)?;
    Ok(array.into_raw())
}

/// A new Java `long[]` of element ids.
pub fn id_array(env: &mut JNIEnv<'_>, ids: &[u64]) -> JniResult<jlongArray> {
    let values: Vec<i64> = ids.iter().map(|id| *id as i64).collect();
    let array = env.new_long_array(values.len() as jint).map_err(jni_fail)?;
    env.set_long_array_region(&array, 0, &values).map_err(jni_fail)?;
    Ok(array.into_raw())
}

/// A new Java `byte[]`.
pub fn byte_array(env: &mut JNIEnv<'_>, bytes: &[u8]) -> JniResult<jbyteArray> {
    Ok(env.byte_array_from_slice(bytes).map_err(jni_fail)?.into_raw())
}
