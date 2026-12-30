//! Geometric shapes: straightening, recognition and construction.
//!
//! - [`straighten`]: `STROKE_STRAIGHTEN` for highlighter strokes
//! - [`Figure`]: what a stroke is as geometry, and how that is stored
//! - [`recognize`]: freehand stroke to figure (`strokeSnapShape`)
//! - [`Around`]: what is near a figure, and the hand that moves it
//! - [`Pull`]: a figure that follows a hand; [`Hint`]: what holds it then
//! - `construct`: shape description to polyline, drag-to-create, adjusting a shape with the pen
//! - [`morph`]: gliding from the drawn line to the recognised shape
//! - [`edit`]: moving the corners of a finished shape

mod around;
mod construct;
pub mod edit;
mod figure;
pub mod morph;
mod pull;
mod recognize;
mod relate;
mod straighten;

pub use around::{Around, Hand, SNAP_ALWAYS, SNAP_CATCHES};
pub use construct::{line_shape, shape_polyline, shape_samples, spanned_shape, transform_shape, ShapeDraft};
pub use figure::{main_axes, Figure, Handle, Motion, Node, Piece, Role, SHAPE_CURVE, SHAPE_MASK_ALL, SHAPE_PATH};
pub use pull::{Pace, Pull};
pub use recognize::{recognize, Asked, Found};
pub use relate::Hint;
pub use straighten::straighten;
