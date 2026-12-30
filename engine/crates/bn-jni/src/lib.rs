//! JNI surface of the BetterNotes native library (`libbetternotes_engine.so`).
//!
//! - [`engine`]: `de.finnbusse.betternotes.core.engine.NativeEngine` (ink engine, `bn-core`)
//! - [`pdf`]: `de.finnbusse.betternotes.core.engine.NativePdf` (PDF toolkit, `bn-pdf`)
//!
//! The functions of single features have a module each: [`ext_gestures`], [`ext_setsquare`],
//! [`ext_room`], [`ext_shapes`], [`ext_figures`], [`ext_plot`] (all `NativeEngine`) and [`ext_rows`]
//! (`NativePdf`).
//! `contract_tests` compares every signature with the Kotlin declaration it implements.

mod engine;
mod ext_figures;
mod ext_gestures;
mod ext_plot;
mod ext_room;
mod ext_rows;
mod ext_setsquare;
mod ext_shapes;
mod pdf;
mod util;

#[cfg(test)]
mod contract_tests;
