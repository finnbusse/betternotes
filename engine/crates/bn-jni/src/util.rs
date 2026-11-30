//! Helpers shared by all JNI entry points.

use jni::JNIEnv;
use std::panic::{catch_unwind, AssertUnwindSafe};

/// Error type of JNI entry point bodies; the message becomes the Java exception message.
pub type JniResult<T> = Result<T, String>;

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
