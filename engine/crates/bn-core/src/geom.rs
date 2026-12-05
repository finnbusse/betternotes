//! Small 2-D geometry toolkit: vectors, rectangles, affine maps and distance queries.
//!
//! Everything is in page units (pt) with the y axis pointing down.

use std::ops::{Add, AddAssign, Mul, Neg, Sub};

/// A point or vector.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Vec2 {
    /// Horizontal component.
    pub x: f32,
    /// Vertical component (down).
    pub y: f32,
}

/// Shorthand constructor.
#[inline]
pub const fn vec2(x: f32, y: f32) -> Vec2 {
    Vec2 { x, y }
}

impl Vec2 {
    /// The origin.
    pub const ZERO: Vec2 = vec2(0.0, 0.0);

    /// Dot product.
    #[inline]
    pub fn dot(self, o: Vec2) -> f32 {
        self.x * o.x + self.y * o.y
    }

    /// z component of the 3-D cross product.
    #[inline]
    pub fn cross(self, o: Vec2) -> f32 {
        self.x * o.y - self.y * o.x
    }

    /// Squared length.
    #[inline]
    pub fn length_sq(self) -> f32 {
        self.dot(self)
    }

    /// Euclidean length.
    #[inline]
    pub fn length(self) -> f32 {
        self.length_sq().sqrt()
    }

    /// Distance to another point.
    #[inline]
    pub fn distance(self, o: Vec2) -> f32 {
        (self - o).length()
    }

    /// Unit vector in the same direction; the zero vector stays zero.
    #[inline]
    pub fn normalized(self) -> Vec2 {
        let len = self.length();
        if len > 0.0 {
            self * (1.0 / len)
        } else {
            Vec2::ZERO
        }
    }

    /// The vector rotated by +90° (`(x, y) -> (-y, x)`).
    #[inline]
    pub fn perp(self) -> Vec2 {
        vec2(-self.y, self.x)
    }

    /// Linear interpolation towards `o`.
    #[inline]
    pub fn lerp(self, o: Vec2, t: f32) -> Vec2 {
        vec2(self.x + (o.x - self.x) * t, self.y + (o.y - self.y) * t)
    }

    /// Midpoint between `self` and `o`.
    #[inline]
    pub fn mid(self, o: Vec2) -> Vec2 {
        vec2((self.x + o.x) * 0.5, (self.y + o.y) * 0.5)
    }

    /// True when both components are finite.
    #[inline]
    pub fn is_finite(self) -> bool {
        self.x.is_finite() && self.y.is_finite()
    }

    /// The vector rotated by `angle` radians.
    #[inline]
    pub fn rotated(self, angle: f32) -> Vec2 {
        let (s, c) = angle.sin_cos();
        vec2(self.x * c - self.y * s, self.x * s + self.y * c)
    }

    /// Direction angle (`atan2(y, x)`).
    #[inline]
    pub fn angle(self) -> f32 {
        self.y.atan2(self.x)
    }
}

impl Add for Vec2 {
    type Output = Vec2;
    #[inline]
    fn add(self, o: Vec2) -> Vec2 {
        vec2(self.x + o.x, self.y + o.y)
    }
}

impl AddAssign for Vec2 {
    #[inline]
    fn add_assign(&mut self, o: Vec2) {
        self.x += o.x;
        self.y += o.y;
    }
}

impl Sub for Vec2 {
    type Output = Vec2;
    #[inline]
    fn sub(self, o: Vec2) -> Vec2 {
        vec2(self.x - o.x, self.y - o.y)
    }
}

impl Mul<f32> for Vec2 {
    type Output = Vec2;
    #[inline]
    fn mul(self, k: f32) -> Vec2 {
        vec2(self.x * k, self.y * k)
    }
}

impl Neg for Vec2 {
    type Output = Vec2;
    #[inline]
    fn neg(self) -> Vec2 {
        vec2(-self.x, -self.y)
    }
}

/// Axis-aligned rectangle `[l, r] x [t, b]`. The empty rectangle has inverted infinite edges so
/// that it is the neutral element of [`Rect::union`].
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Rect {
    /// Left edge.
    pub l: f32,
    /// Top edge.
    pub t: f32,
    /// Right edge.
    pub r: f32,
    /// Bottom edge.
    pub b: f32,
}

impl Rect {
    /// The empty rectangle.
    pub const EMPTY: Rect = Rect { l: f32::INFINITY, t: f32::INFINITY, r: f32::NEG_INFINITY, b: f32::NEG_INFINITY };

    /// Rectangle spanned by two arbitrary corners.
    pub fn from_corners(a: Vec2, b: Vec2) -> Rect {
        Rect { l: a.x.min(b.x), t: a.y.min(b.y), r: a.x.max(b.x), b: a.y.max(b.y) }
    }

    /// Bounding box of a point set.
    pub fn from_points(points: impl IntoIterator<Item = Vec2>) -> Rect {
        let mut rect = Rect::EMPTY;
        for p in points {
            rect.add_point(p);
        }
        rect
    }

    /// True when the rectangle contains no point (also for NaN edges).
    #[inline]
    pub fn is_empty(&self) -> bool {
        !(self.l <= self.r && self.t <= self.b)
    }

    /// Grows the rectangle to contain `p`.
    #[inline]
    pub fn add_point(&mut self, p: Vec2) {
        self.l = self.l.min(p.x);
        self.t = self.t.min(p.y);
        self.r = self.r.max(p.x);
        self.b = self.b.max(p.y);
    }

    /// Smallest rectangle containing both.
    #[inline]
    pub fn union(&self, o: &Rect) -> Rect {
        if o.is_empty() {
            return *self;
        }
        if self.is_empty() {
            return *o;
        }
        Rect { l: self.l.min(o.l), t: self.t.min(o.t), r: self.r.max(o.r), b: self.b.max(o.b) }
    }

    /// In-place [`Rect::union`].
    #[inline]
    pub fn extend(&mut self, o: &Rect) {
        *self = self.union(o);
    }

    /// The rectangle grown by `d` on every side; the empty rectangle stays empty.
    #[inline]
    pub fn inflate(&self, d: f32) -> Rect {
        if self.is_empty() {
            return Rect::EMPTY;
        }
        Rect { l: self.l - d, t: self.t - d, r: self.r + d, b: self.b + d }
    }

    /// True when the two (closed) rectangles overlap.
    #[inline]
    pub fn intersects(&self, o: &Rect) -> bool {
        self.l <= o.r && o.l <= self.r && self.t <= o.b && o.t <= self.b
    }

    /// True when `p` lies inside or on the border.
    #[inline]
    pub fn contains(&self, p: Vec2) -> bool {
        p.x >= self.l && p.x <= self.r && p.y >= self.t && p.y <= self.b
    }

    /// Centre point.
    #[inline]
    pub fn center(&self) -> Vec2 {
        vec2((self.l + self.r) * 0.5, (self.t + self.b) * 0.5)
    }

    /// Width (0 for the empty rectangle).
    #[inline]
    pub fn width(&self) -> f32 {
        (self.r - self.l).max(0.0)
    }

    /// Height (0 for the empty rectangle).
    #[inline]
    pub fn height(&self) -> f32 {
        (self.b - self.t).max(0.0)
    }

    /// `[l, t, r, b]`, or four NaN for the empty rectangle (the JNI "nothing changed" marker).
    pub fn to_array(&self) -> [f32; 4] {
        if self.is_empty() {
            [f32::NAN; 4]
        } else {
            [self.l, self.t, self.r, self.b]
        }
    }
}

/// Affine map `x' = a*x + c*y + tx`, `y' = b*x + d*y + ty` (the `NativeEngine` matrix layout).
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Affine {
    /// x scale.
    pub a: f32,
    /// y skew.
    pub b: f32,
    /// x skew.
    pub c: f32,
    /// y scale.
    pub d: f32,
    /// x translation.
    pub tx: f32,
    /// y translation.
    pub ty: f32,
}

impl Affine {
    /// The identity map.
    pub const IDENTITY: Affine = Affine { a: 1.0, b: 0.0, c: 0.0, d: 1.0, tx: 0.0, ty: 0.0 };

    /// Builds the map from `[a, b, c, d, tx, ty]`.
    pub fn from_array(m: [f32; 6]) -> Affine {
        Affine { a: m[0], b: m[1], c: m[2], d: m[3], tx: m[4], ty: m[5] }
    }

    /// `[a, b, c, d, tx, ty]`.
    pub fn to_array(&self) -> [f32; 6] {
        [self.a, self.b, self.c, self.d, self.tx, self.ty]
    }

    /// Pure translation.
    pub fn translation(dx: f32, dy: f32) -> Affine {
        Affine { tx: dx, ty: dy, ..Affine::IDENTITY }
    }

    /// Uniform scale by `s` and rotation by `angle` about `center`.
    pub fn scale_rotate_about(center: Vec2, s: f32, angle: f32) -> Affine {
        let (sin, cos) = angle.sin_cos();
        let (a, b, c, d) = (s * cos, s * sin, -s * sin, s * cos);
        Affine { a, b, c, d, tx: center.x - a * center.x - c * center.y, ty: center.y - b * center.x - d * center.y }
    }

    /// Maps a point.
    #[inline]
    pub fn apply(&self, p: Vec2) -> Vec2 {
        vec2(self.a * p.x + self.c * p.y + self.tx, self.b * p.x + self.d * p.y + self.ty)
    }

    /// The composition "first `self`, then `next`".
    pub fn then(&self, next: &Affine) -> Affine {
        Affine {
            a: next.a * self.a + next.c * self.b,
            b: next.b * self.a + next.d * self.b,
            c: next.a * self.c + next.c * self.d,
            d: next.b * self.c + next.d * self.d,
            tx: next.a * self.tx + next.c * self.ty + next.tx,
            ty: next.b * self.tx + next.d * self.ty + next.ty,
        }
    }

    /// Determinant of the linear part.
    #[inline]
    pub fn det(&self) -> f32 {
        self.a * self.d - self.b * self.c
    }

    /// Geometric mean of the two scale factors (`sqrt(|det|)`).
    #[inline]
    pub fn mean_scale(&self) -> f32 {
        self.det().abs().sqrt()
    }

    /// True when every coefficient is finite.
    pub fn is_finite(&self) -> bool {
        self.to_array().iter().all(|v| v.is_finite())
    }

    /// Inverse map, or `None` when the map is singular.
    pub fn invert(&self) -> Option<Affine> {
        let det = self.det();
        if !det.is_finite() || det.abs() < 1e-12 {
            return None;
        }
        let k = 1.0 / det;
        let (a, b, c, d) = (self.d * k, -self.b * k, -self.c * k, self.a * k);
        Some(Affine { a, b, c, d, tx: -(a * self.tx + c * self.ty), ty: -(b * self.tx + d * self.ty) })
    }

    /// Bounding box of the image of the local box `(0,0)-(w,h)`.
    pub fn map_box(&self, w: f32, h: f32) -> Rect {
        Rect::from_points([vec2(0.0, 0.0), vec2(w, 0.0), vec2(w, h), vec2(0.0, h)].map(|p| self.apply(p)))
    }
}

/// Squared distance from `p` to the segment `a`-`b` together with the closest parameter in `[0, 1]`.
#[inline]
pub fn closest_on_segment(p: Vec2, a: Vec2, b: Vec2) -> (f32, f32) {
    let ab = b - a;
    let len_sq = ab.length_sq();
    let t = if len_sq > 0.0 { ((p - a).dot(ab) / len_sq).clamp(0.0, 1.0) } else { 0.0 };
    ((a + ab * t - p).length_sq(), t)
}

/// Squared distance from `p` to the segment `a`-`b`.
#[inline]
pub fn dist_sq_point_segment(p: Vec2, a: Vec2, b: Vec2) -> f32 {
    closest_on_segment(p, a, b).0
}

/// True when the open segments `a0`-`a1` and `b0`-`b1` cross each other.
fn segments_cross(a0: Vec2, a1: Vec2, b0: Vec2, b1: Vec2) -> bool {
    let d1 = (a1 - a0).cross(b0 - a0);
    let d2 = (a1 - a0).cross(b1 - a0);
    let d3 = (b1 - b0).cross(a0 - b0);
    let d4 = (b1 - b0).cross(a1 - b0);
    ((d1 > 0.0 && d2 < 0.0) || (d1 < 0.0 && d2 > 0.0)) && ((d3 > 0.0 && d4 < 0.0) || (d3 < 0.0 && d4 > 0.0))
}

/// Squared distance between two segments (0 when they intersect).
pub fn dist_sq_segment_segment(a0: Vec2, a1: Vec2, b0: Vec2, b1: Vec2) -> f32 {
    if segments_cross(a0, a1, b0, b1) {
        return 0.0;
    }
    dist_sq_point_segment(a0, b0, b1)
        .min(dist_sq_point_segment(a1, b0, b1))
        .min(dist_sq_point_segment(b0, a0, a1))
        .min(dist_sq_point_segment(b1, a0, a1))
}

/// Even-odd point-in-polygon test; the polygon is implicitly closed.
pub fn point_in_polygon(p: Vec2, polygon: &[Vec2]) -> bool {
    let mut inside = false;
    let mut prev = match polygon.last() {
        Some(last) => *last,
        None => return false,
    };
    for &cur in polygon {
        if (cur.y > p.y) != (prev.y > p.y) {
            let x = cur.x + (p.y - cur.y) / (prev.y - cur.y) * (prev.x - cur.x);
            if p.x < x {
                inside = !inside;
            }
        }
        prev = cur;
    }
    inside
}

/// Hermite smooth step between `e0` and `e1`.
#[inline]
pub fn smoothstep(e0: f32, e1: f32, x: f32) -> f32 {
    if e1 <= e0 {
        return if x >= e1 { 1.0 } else { 0.0 };
    }
    let t = ((x - e0) / (e1 - e0)).clamp(0.0, 1.0);
    t * t * (3.0 - 2.0 * t)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rect_union_and_empty() {
        let mut r = Rect::EMPTY;
        assert!(r.is_empty());
        assert!(r.to_array().iter().all(|v| v.is_nan()));
        r.add_point(vec2(1.0, 2.0));
        r.add_point(vec2(-1.0, 5.0));
        assert_eq!(r, Rect { l: -1.0, t: 2.0, r: 1.0, b: 5.0 });
        assert_eq!(r.union(&Rect::EMPTY), r);
        assert_eq!(Rect::EMPTY.union(&r), r);
        assert!(Rect::EMPTY.inflate(3.0).is_empty());
        assert!(r.intersects(&Rect { l: 1.0, t: 5.0, r: 2.0, b: 6.0 }));
        assert!(!r.intersects(&Rect { l: 1.1, t: 0.0, r: 2.0, b: 6.0 }));
    }

    #[test]
    fn affine_compose_and_invert() {
        let m = Affine { a: 2.0, b: 0.5, c: -1.0, d: 3.0, tx: 4.0, ty: -2.0 };
        let n = Affine::translation(1.0, 1.0);
        let p = vec2(3.0, 7.0);
        assert_eq!(m.then(&n).apply(p), n.apply(m.apply(p)));
        let back = m.invert().expect("invertible").apply(m.apply(p));
        assert!((back - p).length() < 1e-4);
        assert!(Affine { a: 1.0, b: 2.0, c: 2.0, d: 4.0, tx: 0.0, ty: 0.0 }.invert().is_none());
        let rot = Affine::scale_rotate_about(vec2(1.0, 1.0), 2.0, std::f32::consts::FRAC_PI_2);
        assert!((rot.apply(vec2(2.0, 1.0)) - vec2(1.0, 3.0)).length() < 1e-5);
    }

    #[test]
    fn distances_and_polygon() {
        assert_eq!(dist_sq_point_segment(vec2(0.0, 1.0), vec2(-1.0, 0.0), vec2(1.0, 0.0)), 1.0);
        assert_eq!(dist_sq_point_segment(vec2(3.0, 0.0), vec2(-1.0, 0.0), vec2(1.0, 0.0)), 4.0);
        assert_eq!(dist_sq_segment_segment(vec2(-1.0, 0.0), vec2(1.0, 0.0), vec2(0.0, -1.0), vec2(0.0, 1.0)), 0.0);
        assert_eq!(dist_sq_segment_segment(vec2(-1.0, 0.0), vec2(1.0, 0.0), vec2(0.0, 2.0), vec2(0.0, 5.0)), 4.0);
        let square = [vec2(0.0, 0.0), vec2(2.0, 0.0), vec2(2.0, 2.0), vec2(0.0, 2.0)];
        assert!(point_in_polygon(vec2(1.0, 1.0), &square));
        assert!(!point_in_polygon(vec2(3.0, 1.0), &square));
        assert!(!point_in_polygon(vec2(1.0, 1.0), &[]));
    }
}
