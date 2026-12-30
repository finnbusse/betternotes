//! What holds a figure, as it is shown to the hand.

use crate::geom::Vec2;

/// Something that holds a figure: a point when both ends are the same, otherwise a line.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Hint {
    /// Where the line begins.
    pub from: Vec2,
    /// Where it ends.
    pub to: Vec2,
}
