//! Geometric shapes: straightening, recognition and construction.
//!
//! - [`straighten`]: `STROKE_STRAIGHTEN` for highlighter strokes
//! - [`Figure`]: what a stroke is as geometry, and how that is stored
//! - [`recognize`]: freehand stroke to figure (`strokeSnapShape`)
//! - [`Around`]: what is near a figure, and the hand that moves it
//! - [`Pull`]: a figure that follows a hand; [`Hint`]: what holds it then
//! - [`Onward`]: whether a hand that goes on after a rest pulls the figure or draws
//! - [`Grip`]: changing a figure that lies on a page
//! - `construct`: shape description to polyline, drag-to-create
//! - [`morph`]: gliding from the drawn line to the recognised shape
//! - [`edit`]: moving the corners of a finished shape

mod around;
mod construct;
pub mod edit;
mod figure;
mod grip;
pub mod morph;
mod onward;
mod pull;
mod recognize;
mod relate;
mod straighten;

pub use around::{Around, Hand, SNAP_ALWAYS, SNAP_CATCHES, SNAP_SCRATCHES};
pub use construct::{line_shape, shape_polyline, shape_samples, spanned_shape, transform_shape};
pub use figure::{main_axes, Figure, Handle, Motion, Node, Piece, Role, SHAPE_CURVE, SHAPE_MASK_ALL, SHAPE_PATH};
pub use grip::{figure_state, Grip, BODY};
pub use onward::Onward;
pub use pull::{Pace, Pull};
pub use recognize::{recognize, Asked, Found};
pub use relate::Hint;
pub use straighten::straighten;
