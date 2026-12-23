//! Geometric shapes: straightening, recognition and construction.
//!
//! - [`straighten`]: `STROKE_STRAIGHTEN` for highlighter strokes
//! - [`recognize`]: freehand stroke to shape (`strokeSnapShape`)
//! - `construct`: shape description to polyline, drag-to-create, adjusting a shape with the pen
//! - [`morph`]: gliding from the drawn line to the recognised shape
//! - [`edit`]: moving the corners of a finished shape

mod construct;
pub mod edit;
pub mod morph;
mod recognize;
mod straighten;

pub use construct::{line_shape, shape_polyline, shape_samples, spanned_shape, transform_shape, ShapeDraft};
pub use recognize::recognize;
pub use straighten::straighten;
