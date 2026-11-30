//! BetterNotes ink engine core.
//!
//! Module map:
//! - [`model`]: samples, strokes, box elements, the persistent element list
//! - [`storage`]: the `.bnp` page file format
//! - [`stroke`]: stroke geometry (brush models, smoothing, outlines)
//! - [`page`]: page state, snapshots, undo history, replay
//! - [`hit`]: hit testing
//! - [`engine`]: handle registry used by the JNI layer
//! - [`geom`], [`error`]: shared basics
//!
//! Everything is `Send + Sync`; see [`page`] for the concurrency model.

#![warn(missing_docs)]

pub mod engine;
pub mod error;
pub mod geom;
pub mod hit;
pub mod model;
pub mod page;
pub mod storage;
pub mod stroke;

#[cfg(test)]
pub(crate) mod testutil;

pub use engine::Engine;
pub use error::{EngineError, Result};

/// Engine ABI version, bumped whenever the JNI contract changes.
pub const ABI_VERSION: i32 = 1;
