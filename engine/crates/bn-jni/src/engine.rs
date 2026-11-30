//! `NativeEngine` entry points. The contract is the KDoc of
//! `app/src/main/java/de/finnbusse/betternotes/core/engine/NativeEngine.kt`.

use jni::objects::JClass;
use jni::sys::jint;
use jni::JNIEnv;

use crate::util::guard;

#[no_mangle]
pub extern "system" fn Java_de_finnbusse_betternotes_core_engine_NativeEngine_abiVersion<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jint {
    guard(&mut env, 0, |_| Ok(bn_core::ABI_VERSION))
}
