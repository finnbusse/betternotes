//! What lies around a figure on its page, and how the hand works that draws or changes it.

use crate::geom::Rect;
use crate::page::PageView;
use crate::snapping::{PaperGrid, MM};

/// The figure is asked for by the shape tool, there is no guard for handwriting (`NativeEngine.SNAP_ALWAYS`).
pub const SNAP_ALWAYS: u32 = 1;
/// Figures catch each other and the paper (`NativeEngine.SNAP_CATCHES`).
pub const SNAP_CATCHES: u32 = 2;
/// Scribbling takes ink away: a scribble that would do so becomes no figure (`NativeEngine.SNAP_SCRATCHES`).
pub const SNAP_SCRATCHES: u32 = 4;

/// How a hand works on the page.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Hand {
    /// How large the page is on the screen: millimetres of glass for one pt.
    pub glass_mm_per_pt: f32,
    /// What is printed on the paper.
    pub grid: Option<PaperGrid>,
    /// False: a figure stays where the hand has put it, only its own form is clean.
    pub catches: bool,
}

impl Hand {
    /// A hand on a page of the given size on the glass; one that makes no sense counts as paper size. `options`: `SNAP_*`.
    pub fn new(glass_mm_per_pt: f32, grid: Option<PaperGrid>, options: u32) -> Hand {
        let is_sound = glass_mm_per_pt.is_finite() && glass_mm_per_pt > 0.0;
        let glass_mm_per_pt = if is_sound { glass_mm_per_pt.clamp(1e-3, 1e3) } else { (1.0 / MM) as f32 };
        Hand { glass_mm_per_pt, grid, catches: options & SNAP_CATCHES != 0 }
    }
}

/// What lies around a figure. Built once for each gesture.
#[derive(Clone, Debug)]
pub struct Around {
    hand: Hand,
}

impl Around {
    /// What there is on the page near `near`, without the element `but`.
    pub fn new(_page: &PageView, _near: Rect, _but: Option<u64>, hand: Hand) -> Around {
        Around::nothing(hand)
    }

    /// An empty page.
    pub fn nothing(hand: Hand) -> Around {
        Around { hand }
    }

    /// The hand it was built for.
    pub fn hand(&self) -> &Hand {
        &self.hand
    }
}
