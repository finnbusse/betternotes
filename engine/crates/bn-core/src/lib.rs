//! BetterNotes ink engine core.
//!
//! Module map:
//! - [`model`]: samples, strokes, box elements, the persistent element list
//! - [`storage`]: the `.bnp` page file format
//! - [`journal`]: the log of a page between two saves
//! - [`stroke`]: stroke geometry (brush models, smoothing, outlines)
//! - [`page`]: page state, snapshots, undo history, replay
//! - [`raster`]: anti-aliased coverage rasteriser
//! - [`grain`]: paper grain of pencil strokes
//! - [`render`]: tile renderer and outline export
//! - [`backdrop`]: what lies under the ink, light or dark
//! - [`session`]: stroke input sessions (wet ink)
//! - [`shapes`]: straightening, shape recognition and construction
//! - [`erase`]: stroke and pixel erasers
//! - [`select`]: selection, transforms, clipboard
//! - [`transfer`]: copying elements between pages
//! - [`handwriting`]: grouping strokes into lines of text
//! - [`scratch`]: scribbling over ink to erase it
//! - [`spread`]: making room between two lines
//! - [`setsquare`]: geometry of the set square
//! - [`snapping`]: catching angles, lines and the printed grid without flicker
//! - [`plot`]: coordinate systems and graphs of functions
//! - [`hit`]: hit testing
//! - [`engine`]: handle registry used by the JNI layer
//! - [`geom`], [`error`]: shared basics
//!
//! Everything is `Send + Sync`; see [`page`] for the concurrency model.

#![warn(missing_docs)]

pub mod backdrop;
mod disk;
pub mod engine;
pub mod erase;
pub mod error;
pub mod geom;
pub mod grain;
pub mod handwriting;
pub mod hit;
pub mod journal;
pub mod model;
pub mod page;
pub mod plot;
pub mod raster;
pub mod render;
pub mod scratch;
pub mod select;
pub mod session;
pub mod setsquare;
pub mod shapes;
pub mod snapping;
pub mod spread;
pub mod storage;
pub mod stroke;
pub mod transfer;

#[cfg(test)]
mod backdrop_tests;
#[cfg(test)]
mod engine_tests;
#[cfg(test)]
mod feature_log_tests;
#[cfg(test)]
mod handwriting_tests;
#[cfg(test)]
mod journal_tests;
#[cfg(test)]
mod paper_tests;
#[cfg(test)]
mod pencil_tests;
#[cfg(test)]
mod render_tests;
#[cfg(test)]
mod session_tests;
#[cfg(test)]
mod sim_disk;
#[cfg(test)]
mod storage_tests;
#[cfg(test)]
pub(crate) mod testutil;

pub use disk::disk_counters;
pub use engine::Engine;
pub use error::{EngineError, Result};

/// Engine ABI version, bumped whenever the JNI contract changes.
pub const ABI_VERSION: i32 = 14;
