//! Flat storage for closed fill contours.

use crate::geom::{vec2, Rect, Vec2};

/// A list of closed polygons stored as one flat coordinate array.
///
/// All contours produced by the engine have the same orientation and are meant to be filled
/// with the non-zero winding rule, so overlapping contours simply merge.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Contours {
    coords: Vec<f32>,
    /// Vertex index one past the end of each closed contour.
    ends: Vec<u32>,
}

impl Contours {
    /// An empty list.
    pub fn new() -> Contours {
        Contours::default()
    }

    /// An empty list with room for that many vertices.
    pub fn with_room(vertices: usize) -> Contours {
        Contours { coords: Vec::with_capacity(2 * vertices), ends: Vec::with_capacity(1) }
    }

    /// Number of closed contours.
    #[inline]
    pub fn len(&self) -> usize {
        self.ends.len()
    }

    /// True when there is no closed contour.
    #[inline]
    pub fn is_empty(&self) -> bool {
        self.ends.is_empty()
    }

    /// Total number of vertices in closed contours.
    pub fn vertex_count(&self) -> usize {
        self.ends.last().map_or(0, |&end| end as usize)
    }

    /// Appends a vertex to the contour under construction.
    #[inline]
    pub fn push(&mut self, p: Vec2) {
        self.coords.push(p.x);
        self.coords.push(p.y);
    }

    /// Closes the contour under construction. Degenerate contours (fewer than three vertices)
    /// are dropped.
    pub fn close(&mut self) {
        let start = self.vertex_count();
        let end = self.coords.len() / 2;
        if end - start >= 3 {
            self.ends.push(end as u32);
        } else {
            self.coords.truncate(start * 2);
        }
    }

    fn range(&self, index: usize) -> (usize, usize) {
        let start = if index == 0 { 0 } else { self.ends[index - 1] as usize };
        (start, self.ends[index] as usize)
    }

    /// Coordinates `x0, y0, x1, y1, …` of contour `index`.
    #[inline]
    pub fn contour(&self, index: usize) -> &[f32] {
        let (start, end) = self.range(index);
        &self.coords[start * 2..end * 2]
    }

    /// Iterates over the coordinate slices of all contours.
    pub fn iter(&self) -> impl Iterator<Item = &[f32]> + '_ {
        (0..self.len()).map(move |i| self.contour(i))
    }

    /// Appends the contours `from..` of `other`.
    pub fn extend_from(&mut self, other: &Contours, from: usize) {
        for i in from..other.len() {
            let base = self.vertex_count();
            self.coords.truncate(base * 2);
            self.coords.extend_from_slice(other.contour(i));
            self.ends.push((self.coords.len() / 2) as u32);
        }
    }

    /// Bounding box of contour `index`.
    pub fn contour_bounds(&self, index: usize) -> Rect {
        Rect::from_points(self.contour(index).chunks_exact(2).map(|c| vec2(c[0], c[1])))
    }

    /// Signed area of contour `index` (shoelace formula); the sign tells the orientation.
    pub fn signed_area(&self, index: usize) -> f32 {
        let c = self.contour(index);
        let n = c.len() / 2;
        let mut area = 0.0f64;
        for i in 0..n {
            let j = (i + 1) % n;
            area += f64::from(c[i * 2]) * f64::from(c[j * 2 + 1]) - f64::from(c[j * 2]) * f64::from(c[i * 2 + 1]);
        }
        (area * 0.5) as f32
    }

    /// The contours as a picture of their own, in the `strokeAdd` wire format: a reset with
    /// everything in the tail.
    pub fn to_wire(&self) -> Vec<f32> {
        let mut wire = Vec::with_capacity(3 + self.len() + 2 * self.vertex_count());
        wire.extend_from_slice(&[1.0, 0.0, self.len() as f32]);
        self.write_wire(0, &mut wire);
        wire
    }

    /// Appends the contours `from..` in the `strokeAdd` wire format: `len, x0, y0, …` each.
    pub fn write_wire(&self, from: usize, out: &mut Vec<f32>) {
        for i in from..self.len() {
            let c = self.contour(i);
            out.push((c.len() / 2) as f32);
            out.extend_from_slice(c);
        }
    }
}

/// The fill geometry of a committed stroke with the boxes used for culling.
#[derive(Clone, Debug, PartialEq)]
pub struct Outline {
    /// Fill contours (same orientation, non-zero rule).
    pub contours: Contours,
    /// Tight bounds of all contours.
    pub bounds: Rect,
    /// Bounds per contour, parallel to `contours`.
    pub contour_bounds: Vec<Rect>,
}

impl Outline {
    /// Wraps contours and computes their bounds.
    pub fn new(contours: Contours) -> Outline {
        let contour_bounds: Vec<Rect> = (0..contours.len()).map(|i| contours.contour_bounds(i)).collect();
        let bounds = contour_bounds.iter().fold(Rect::EMPTY, |acc, r| acc.union(r));
        Outline { contours, bounds, contour_bounds }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn degenerate_contours_are_dropped() {
        let mut c = Contours::new();
        c.push(vec2(0.0, 0.0));
        c.push(vec2(1.0, 0.0));
        c.close();
        assert!(c.is_empty());
        for p in [vec2(0.0, 0.0), vec2(2.0, 0.0), vec2(2.0, 2.0), vec2(0.0, 2.0)] {
            c.push(p);
        }
        c.close();
        assert_eq!((c.len(), c.vertex_count()), (1, 4));
        assert_eq!(c.signed_area(0), 4.0);
        let mut wire = Vec::new();
        c.write_wire(0, &mut wire);
        assert_eq!(wire, [4.0, 0.0, 0.0, 2.0, 0.0, 2.0, 2.0, 0.0, 2.0]);
        let mut d = Contours::new();
        d.extend_from(&c, 0);
        d.extend_from(&c, 0);
        assert_eq!(d.len(), 2);
        assert_eq!(Outline::new(d).bounds, Rect { l: 0.0, t: 0.0, r: 2.0, b: 2.0 });
    }
}
