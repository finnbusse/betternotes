//! JNI surface of the BetterNotes native library (`libbetternotes_engine.so`).
//!
//! - [`engine`]: `de.finnbusse.betternotes.core.engine.NativeEngine` (ink engine, `bn-core`)
//! - [`pdf`]: `de.finnbusse.betternotes.core.engine.NativePdf` (PDF toolkit, `bn-pdf`)

mod engine;
mod pdf;
mod util;
