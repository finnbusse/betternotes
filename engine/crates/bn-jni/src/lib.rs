//! JNI surface of the BetterNotes engine (`de.finnbusse.betternotes.core.engine.NativeEngine`).

use jni::objects::JClass;
use jni::sys::jint;
use jni::JNIEnv;

#[no_mangle]
pub extern "system" fn Java_de_finnbusse_betternotes_core_engine_NativeEngine_abiVersion<'l>(
    _env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jint {
    bn_core::ABI_VERSION
}
