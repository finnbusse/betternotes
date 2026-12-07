//! Stroke geometry: from input samples to fill contours.
//!
//! - [`brush`]: width models of the brushes
//! - [`pencil`]: the pencil's response to pressure and tilt (width and tone)
//! - [`centerline`]: smoothing spline and adaptive resampling
//! - [`outliner`]: hole-free outline generation
//! - [`builder`]: the incremental pipeline shared by wet ink and committed strokes
//! - [`contours`]: contour storage

pub mod brush;
pub mod builder;
pub mod centerline;
pub mod contours;
pub mod outliner;
pub mod pencil;

pub use builder::{build_contours, build_outline, StrokeBuilder, StrokeStyle};
pub use contours::{Contours, Outline};
pub use outliner::{polyline_contours, CapStyle, TOLERANCE};

#[cfg(test)]
mod tests;
