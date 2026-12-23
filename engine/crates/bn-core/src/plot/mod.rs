//! Coordinate systems and graphs of functions as ink (`NativeEngine.plotCheck`, `plotPreview`,
//! `plotCommit`, `plotReadAxes`).

mod expr;
mod parse;
mod token;

pub use expr::{Evaluator, Term};
pub use parse::{Fault, TermError};
