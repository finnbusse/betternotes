//! Hit testing of elements against points.

use std::sync::Arc;

use crate::geom::{dist_sq_point_segment, Vec2};
use crate::model::{Element, ElementList, Stroke};

/// Squared distance from `p` to the centreline of the stroke (the polyline through its samples).
pub fn stroke_distance_sq(stroke: &Stroke, p: Vec2) -> f32 {
    let samples = &stroke.samples;
    match samples.len() {
        0 => f32::INFINITY,
        1 => (samples[0].pos() - p).length_sq(),
        _ => samples.windows(2).map(|w| dist_sq_point_segment(p, w[0].pos(), w[1].pos())).fold(f32::INFINITY, f32::min),
    }
}

/// True when `p` is within `tolerance` of the inked area of the stroke.
pub fn hits_stroke(stroke: &Stroke, p: Vec2, tolerance: f32) -> bool {
    if !stroke.bounds().inflate(tolerance).contains(p) {
        return false;
    }
    let reach = stroke.ink_radius() + tolerance;
    stroke_distance_sq(stroke, p) <= reach * reach
}

/// True when `p` hits the element (strokes within their width + `tolerance`, boxes inside
/// their box grown by `tolerance`).
pub fn hits_element(element: &Element, p: Vec2, tolerance: f32) -> bool {
    match element {
        Element::Stroke(stroke) => hits_stroke(stroke, p, tolerance),
        Element::Box(b) => b.contains(p, tolerance),
    }
}

/// The top-most element of `kind_mask` hit by `p`.
pub fn top_most(elements: &ElementList, p: Vec2, tolerance: f32, kind_mask: u32) -> Option<&Arc<Element>> {
    elements.iter().rev().find(|e| e.kind_bit() & kind_mask != 0 && hits_element(e, p, tolerance))
}
