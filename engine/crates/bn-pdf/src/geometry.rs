//! Affine maps between PDF user space and *display space*.
//!
//! Display space is what a viewer shows: pt, origin at the top-left corner of the visible page
//! area, y pointing down, with the crop box (falling back to the media box) and `/Rotate`
//! applied. Every coordinate the app exchanges with this crate is in display space; all other
//! modules convert through [`PageGeometry`].

/// 2-D affine transform in PDF convention: `x' = a*x + c*y + e`, `y' = b*x + d*y + f`
/// (row vector `[x y 1]` times `[a b 0; c d 0; e f 1]`).
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Matrix {
    pub a: f64,
    pub b: f64,
    pub c: f64,
    pub d: f64,
    pub e: f64,
    pub f: f64,
}

impl Matrix {
    pub const IDENTITY: Matrix = Matrix { a: 1.0, b: 0.0, c: 0.0, d: 1.0, e: 0.0, f: 0.0 };

    pub fn new(a: f64, b: f64, c: f64, d: f64, e: f64, f: f64) -> Matrix {
        Matrix { a, b, c, d, e, f }
    }

    pub fn translate(x: f64, y: f64) -> Matrix {
        Matrix::new(1.0, 0.0, 0.0, 1.0, x, y)
    }

    pub fn scale(sx: f64, sy: f64) -> Matrix {
        Matrix::new(sx, 0.0, 0.0, sy, 0.0, 0.0)
    }

    /// The transform that applies `self` first and `next` afterwards.
    pub fn then(&self, next: &Matrix) -> Matrix {
        Matrix {
            a: self.a * next.a + self.b * next.c,
            b: self.a * next.b + self.b * next.d,
            c: self.c * next.a + self.d * next.c,
            d: self.c * next.b + self.d * next.d,
            e: self.e * next.a + self.f * next.c + next.e,
            f: self.e * next.b + self.f * next.d + next.f,
        }
    }

    pub fn apply(&self, x: f64, y: f64) -> (f64, f64) {
        (self.a * x + self.c * y + self.e, self.b * x + self.d * y + self.f)
    }

    /// Applies only the linear part (for direction vectors).
    pub fn apply_vector(&self, x: f64, y: f64) -> (f64, f64) {
        (self.a * x + self.c * y, self.b * x + self.d * y)
    }

    pub fn determinant(&self) -> f64 {
        self.a * self.d - self.b * self.c
    }

    /// Inverse transform, or `None` when the matrix is singular.
    pub fn invert(&self) -> Option<Matrix> {
        let det = self.determinant();
        if !det.is_finite() || det.abs() < 1e-12 {
            return None;
        }
        let a = self.d / det;
        let b = -self.b / det;
        let c = -self.c / det;
        let d = self.a / det;
        let e = -(self.e * a + self.f * c);
        let f = -(self.e * b + self.f * d);
        Some(Matrix { a, b, c, d, e, f })
    }

    /// Bounding box of `rect` after transformation.
    pub fn apply_rect(&self, rect: &Rect) -> Rect {
        let corners = [
            self.apply(rect.x0, rect.y0),
            self.apply(rect.x1, rect.y0),
            self.apply(rect.x0, rect.y1),
            self.apply(rect.x1, rect.y1),
        ];
        let mut out = Rect { x0: f64::INFINITY, y0: f64::INFINITY, x1: f64::NEG_INFINITY, y1: f64::NEG_INFINITY };
        for (x, y) in corners {
            out.x0 = out.x0.min(x);
            out.y0 = out.y0.min(y);
            out.x1 = out.x1.max(x);
            out.y1 = out.y1.max(y);
        }
        out
    }

    /// Operands of a `cm` operator.
    pub fn to_array(&self) -> [f64; 6] {
        [self.a, self.b, self.c, self.d, self.e, self.f]
    }
}

/// Axis aligned rectangle; always normalised (`x0 <= x1`, `y0 <= y1`).
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Rect {
    pub x0: f64,
    pub y0: f64,
    pub x1: f64,
    pub y1: f64,
}

impl Rect {
    /// Builds a normalised rectangle from two corners in any order.
    pub fn from_corners(ax: f64, ay: f64, bx: f64, by: f64) -> Rect {
        Rect { x0: ax.min(bx), y0: ay.min(by), x1: ax.max(bx), y1: ay.max(by) }
    }

    pub fn width(&self) -> f64 {
        self.x1 - self.x0
    }

    pub fn height(&self) -> f64 {
        self.y1 - self.y0
    }

    pub fn is_empty(&self) -> bool {
        !(self.width() > 0.0 && self.height() > 0.0)
    }

    pub fn is_finite(&self) -> bool {
        self.x0.is_finite() && self.y0.is_finite() && self.x1.is_finite() && self.y1.is_finite()
    }

    pub fn intersect(&self, other: &Rect) -> Rect {
        Rect { x0: self.x0.max(other.x0), y0: self.y0.max(other.y0), x1: self.x1.min(other.x1), y1: self.y1.min(other.y1) }
    }
}

/// US Letter, the default media box when a page has none.
pub const DEFAULT_MEDIA_BOX: Rect = Rect { x0: 0.0, y0: 0.0, x1: 612.0, y1: 792.0 };

/// The visible area of a page and its rotation.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct PageGeometry {
    /// Effective crop box in user space (crop box ∩ media box, or the media box).
    pub view_box: Rect,
    /// Clockwise display rotation: 0, 90, 180 or 270.
    pub rotate: i32,
}

impl PageGeometry {
    /// Builds the geometry from the raw page attributes, applying the same rules as viewers:
    /// the crop box is clipped to the media box and ignored when the result is empty;
    /// `/Rotate` is normalised to 0..360 and must be a multiple of 90 (otherwise 0).
    pub fn new(media_box: Option<Rect>, crop_box: Option<Rect>, rotate: i64) -> PageGeometry {
        let media = media_box.filter(|r| r.is_finite() && !r.is_empty()).unwrap_or(DEFAULT_MEDIA_BOX);
        let view_box = match crop_box.filter(|r| r.is_finite()) {
            Some(crop) => {
                let clipped = crop.intersect(&media);
                if clipped.is_empty() {
                    media
                } else {
                    clipped
                }
            }
            None => media,
        };
        let normalised = rotate.rem_euclid(360);
        let rotate = if normalised % 90 == 0 { normalised as i32 } else { 0 };
        PageGeometry { view_box, rotate }
    }

    /// Width and height of the page as displayed, in pt.
    pub fn display_size(&self) -> (f64, f64) {
        let (w, h) = (self.view_box.width(), self.view_box.height());
        if self.rotate == 90 || self.rotate == 270 {
            (h, w)
        } else {
            (w, h)
        }
    }

    /// Maps PDF user space onto display space.
    pub fn user_to_display(&self) -> Matrix {
        let b = &self.view_box;
        let (w, h) = (b.width(), b.height());
        // Unrotated: flip y and move the crop box origin to the top-left corner.
        let unrotated = Matrix::new(1.0, 0.0, 0.0, -1.0, -b.x0, b.y1);
        // Clockwise rotation in y-down space of a w x h frame.
        let rotation = match self.rotate {
            90 => Matrix::new(0.0, 1.0, -1.0, 0.0, h, 0.0),
            180 => Matrix::new(-1.0, 0.0, 0.0, -1.0, w, h),
            270 => Matrix::new(0.0, -1.0, 1.0, 0.0, 0.0, w),
            _ => Matrix::IDENTITY,
        };
        unrotated.then(&rotation)
    }

    /// Maps display space onto PDF user space.
    pub fn display_to_user(&self) -> Matrix {
        // user_to_display is a rotation/reflection plus translation and always invertible.
        self.user_to_display().invert().unwrap_or(Matrix::IDENTITY)
    }

    pub fn rect_to_display(&self, rect: &Rect) -> Rect {
        self.user_to_display().apply_rect(rect)
    }

    pub fn rect_to_user(&self, rect: &Rect) -> Rect {
        self.display_to_user().apply_rect(rect)
    }
}

/// Rounds to 1/100 pt so JSON stays readable.
pub fn round2(value: f64) -> f64 {
    (value * 100.0).round() / 100.0
}

#[cfg(test)]
mod tests {
    use super::*;

    fn close(a: (f64, f64), b: (f64, f64)) -> bool {
        (a.0 - b.0).abs() < 1e-9 && (a.1 - b.1).abs() < 1e-9
    }

    #[test]
    fn matrix_then_and_invert() {
        let m = Matrix::translate(10.0, 5.0).then(&Matrix::scale(2.0, 3.0));
        assert!(close(m.apply(1.0, 1.0), (22.0, 18.0)));
        let inv = m.invert().unwrap();
        assert!(close(inv.apply(22.0, 18.0), (1.0, 1.0)));
        assert!(Matrix::scale(0.0, 1.0).invert().is_none());
    }

    #[test]
    fn unrotated_page_with_offset_crop_box() {
        let g = PageGeometry::new(
            Some(Rect::from_corners(0.0, 0.0, 600.0, 800.0)),
            Some(Rect::from_corners(50.0, 100.0, 550.0, 700.0)),
            0,
        );
        assert_eq!(g.display_size(), (500.0, 600.0));
        let m = g.user_to_display();
        assert!(close(m.apply(50.0, 700.0), (0.0, 0.0)));
        assert!(close(m.apply(550.0, 100.0), (500.0, 600.0)));
        assert!(close(m.apply(60.0, 690.0), (10.0, 10.0)));
    }

    #[test]
    fn rotations_map_corners_like_a_viewer() {
        // Portrait 200 x 300 media box with origin (10, 20).
        let media = Some(Rect::from_corners(10.0, 20.0, 210.0, 320.0));
        // The unrotated top-left corner of the page is user point (10, 320).
        let top_left_user = (10.0, 320.0);
        // A point 5 pt right of and 7 pt below that corner.
        let inner_user = (15.0, 313.0);

        let g0 = PageGeometry::new(media, None, 0);
        assert_eq!(g0.display_size(), (200.0, 300.0));
        assert!(close(g0.user_to_display().apply(top_left_user.0, top_left_user.1), (0.0, 0.0)));
        assert!(close(g0.user_to_display().apply(inner_user.0, inner_user.1), (5.0, 7.0)));

        // 90° clockwise: the old top-left corner is now at the top-right.
        let g90 = PageGeometry::new(media, None, 90);
        assert_eq!(g90.display_size(), (300.0, 200.0));
        assert!(close(g90.user_to_display().apply(top_left_user.0, top_left_user.1), (300.0, 0.0)));
        assert!(close(g90.user_to_display().apply(inner_user.0, inner_user.1), (293.0, 5.0)));

        // 180°: bottom-right.
        let g180 = PageGeometry::new(media, None, 180);
        assert_eq!(g180.display_size(), (200.0, 300.0));
        assert!(close(g180.user_to_display().apply(top_left_user.0, top_left_user.1), (200.0, 300.0)));
        assert!(close(g180.user_to_display().apply(inner_user.0, inner_user.1), (195.0, 293.0)));

        // 270° (= -90): bottom-left.
        let g270 = PageGeometry::new(media, None, -90);
        assert_eq!(g270.rotate, 270);
        assert_eq!(g270.display_size(), (300.0, 200.0));
        assert!(close(g270.user_to_display().apply(top_left_user.0, top_left_user.1), (0.0, 200.0)));
        assert!(close(g270.user_to_display().apply(inner_user.0, inner_user.1), (7.0, 195.0)));
    }

    #[test]
    fn display_to_user_round_trips_for_all_rotations() {
        for rotate in [0, 90, 180, 270] {
            let g = PageGeometry::new(
                Some(Rect::from_corners(-30.0, 40.0, 500.0, 900.0)),
                Some(Rect::from_corners(0.0, 100.0, 480.0, 850.0)),
                rotate,
            );
            let (w, h) = g.display_size();
            let to_user = g.display_to_user();
            let to_display = g.user_to_display();
            for (x, y) in [(0.0, 0.0), (w, 0.0), (0.0, h), (w, h), (12.5, 33.25)] {
                let (ux, uy) = to_user.apply(x, y);
                assert!(close(to_display.apply(ux, uy), (x, y)), "rotate {rotate}");
                // Every display point of the page lies inside the view box.
                assert!(ux >= -1e-9 && ux <= 480.0 + 1e-9 && uy >= 100.0 - 1e-9 && uy <= 850.0 + 1e-9);
            }
            let full = g.rect_to_user(&Rect::from_corners(0.0, 0.0, w, h));
            assert!((full.x0 - 0.0).abs() < 1e-9 && (full.y0 - 100.0).abs() < 1e-9);
            assert!((full.x1 - 480.0).abs() < 1e-9 && (full.y1 - 850.0).abs() < 1e-9);
        }
    }

    #[test]
    fn crop_box_is_clipped_and_invalid_values_fall_back() {
        let g = PageGeometry::new(
            Some(Rect::from_corners(0.0, 0.0, 100.0, 100.0)),
            Some(Rect::from_corners(50.0, 50.0, 200.0, 200.0)),
            45,
        );
        assert_eq!(g.view_box, Rect::from_corners(50.0, 50.0, 100.0, 100.0));
        assert_eq!(g.rotate, 0);
        let disjoint = PageGeometry::new(
            Some(Rect::from_corners(0.0, 0.0, 100.0, 100.0)),
            Some(Rect::from_corners(300.0, 300.0, 400.0, 400.0)),
            450,
        );
        assert_eq!(disjoint.view_box, Rect::from_corners(0.0, 0.0, 100.0, 100.0));
        assert_eq!(disjoint.rotate, 90);
        assert_eq!(PageGeometry::new(None, None, 0).view_box, DEFAULT_MEDIA_BOX);
    }
}
