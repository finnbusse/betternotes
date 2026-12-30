//! The line and the circle nearest to a set of points.
//!
//! Every stretch of the drawn line is tried as both. So a set is known by its sums only, and those of a
//! stretch are the difference of two that begin at the first point.

use crate::geom::{dvec2, DVec2};

/// The sums over a set of points of their number, x, y, x², xy, y², and with z = x² + y² of xz, yz and z².
#[derive(Clone, Copy, Debug, Default)]
pub(super) struct Sums([f64; 9]);

impl Sums {
    /// These points and `p`.
    pub fn with(&self, p: DVec2) -> Sums {
        let z = p.dot(p);
        self.plus(&Sums([1.0, p.x, p.y, p.x * p.x, p.x * p.y, p.y * p.y, p.x * z, p.y * z, z * z]))
    }

    pub fn plus(&self, other: &Sums) -> Sums {
        Sums(std::array::from_fn(|i| self.0[i] + other.0[i]))
    }

    pub fn minus(&self, other: &Sums) -> Sums {
        Sums(std::array::from_fn(|i| self.0[i] - other.0[i]))
    }

    pub fn count(&self) -> f64 {
        self.0[0]
    }

    /// The mean point and, about it, the means of x², xy, y², xz, yz and z².
    fn moments(&self) -> (DVec2, [f64; 6]) {
        let [n, x, y, xx, xy, yy, xz, yz, zz] = self.0;
        let per = 1.0 / n;
        let (x, y, xx, xy, yy, xz, yz, zz) = (x * per, y * per, xx * per, xy * per, yy * per, xz * per, yz * per, zz * per);
        // About the mean z is z + a x + b y + c.
        let (a, b, c, z) = (-2.0 * x, -2.0 * y, x * x + y * y, xx + yy);
        let mean = z + a * x + b * y + c;
        let with_x = xz + a * xx + b * xy + c * x - x * mean;
        let with_y = yz + a * xy + b * yy + c * y - y * mean;
        let squares = zz + a * a * xx + b * b * yy + c * c + 2.0 * (a * xz + b * yz + c * z + a * b * xy + a * c * x + b * c * y);
        (dvec2(x, y), [xx - x * x, xy - x * y, yy - y * y, with_x, with_y, squares])
    }
}

/// A line or a circle without ends.
#[derive(Clone, Copy, Debug)]
pub(super) enum Fit {
    Line { through: DVec2, along: DVec2 },
    Circle { center: DVec2, radius: f64 },
}

impl Fit {
    /// The line nearest to the points.
    pub fn line(sums: &Sums) -> Fit {
        let (through, [xx, xy, yy, ..]) = sums.moments();
        let angle = 0.5 * (2.0 * xy).atan2(xx - yy);
        Fit::Line { through, along: dvec2(angle.cos(), angle.sin()) }
    }

    /// The circle nearest to the points (after G. Taubin, by Newton's method), `None` when they are on a line.
    pub fn circle(sums: &Sums) -> Option<Fit> {
        let (mean, [xx, xy, yy, xz, yz, zz]) = sums.moments();
        let z = xx + yy;
        let (plane, spread) = (xx * yy - xy * xy, zz - z * z);
        let c2 = -3.0 * z * z - zz;
        let c1 = spread * z + 4.0 * plane * z - xz * xz - yz * yz;
        let c0 = xz * (xz * yy - yz * xy) + yz * (yz * xx - xz * xy) - spread * plane;
        let mut root = 0.0;
        for _ in 0..12 {
            let value = c0 + root * (c1 + root * (c2 + root * 4.0 * z));
            let slope = c1 + root * (2.0 * c2 + root * 12.0 * z);
            let next = root - value / slope;
            if !next.is_finite() || (next - root).abs() <= 1e-9 * z {
                break;
            }
            root = next.max(0.0);
        }
        let det = 2.0 * (root * root - root * z + plane);
        let center = dvec2(xz * (yy - root) - yz * xy, yz * (xx - root) - xz * xy) * (1.0 / det);
        let radius = (center.dot(center) + z).sqrt();
        (radius.is_finite() && radius < 50.0).then_some(Fit::Circle { center: mean + center, radius })
    }

    /// The sum of the squares of the distances of the points from it.
    pub fn off(&self, sums: &Sums) -> f64 {
        if sums.count() == 0.0 {
            return 0.0;
        }
        let (mean, [xx, xy, yy, xz, yz, zz]) = sums.moments();
        let square = match self {
            Fit::Line { through, along } => {
                let away = (mean - *through).cross(*along);
                xx * along.y * along.y - 2.0 * xy * along.x * along.y + yy * along.x * along.x + away * away
            }
            // The mean of (z - 2 d·p + d² - r²)² / 4 r², seen from the mean point.
            Fit::Circle { center, radius } => {
                let d = *center - mean;
                let (a, b, c, z) = (-2.0 * d.x, -2.0 * d.y, d.dot(d) - radius * radius, xx + yy);
                let sum = zz + a * a * xx + b * b * yy + c * c + 2.0 * (a * xz + b * yz + c * z + a * b * xy);
                sum / (4.0 * radius * radius)
            }
        };
        square.max(0.0) * sums.count()
    }

    /// The point on it that is nearest to `p`.
    pub fn nearest(&self, p: DVec2) -> DVec2 {
        match self {
            Fit::Line { through, along } => *through + *along * (p - *through).dot(*along),
            Fit::Circle { center, radius } => {
                let arm = p - *center;
                *center + arm * (radius / arm.length().max(1e-9))
            }
        }
    }

    /// Where both cross, next to `p`. Two that do not, but nearly, meet in the middle between them.
    pub fn meet(&self, other: &Fit, p: DVec2) -> Option<DVec2> {
        let (first, second) = match (*self, *other) {
            (Fit::Line { through: a, along: u }, Fit::Line { through: b, along: v }) => {
                let cross = u.cross(v);
                return (cross.abs() > 1e-3).then(|| a + u * ((b - a).cross(v) / cross));
            }
            (Fit::Line { through, along }, Fit::Circle { center, radius }) | (Fit::Circle { center, radius }, Fit::Line { through, along }) => {
                let foot = through + along * (center - through).dot(along);
                let left = radius * radius - (center - foot).dot(center - foot);
                if left <= 0.0 {
                    return Some((foot + Fit::Circle { center, radius }.nearest(foot)) * 0.5);
                }
                (foot + along * left.sqrt(), foot - along * left.sqrt())
            }
            (Fit::Circle { center: a, radius: r }, Fit::Circle { center: b, radius: s }) => {
                let (way, apart) = (b - a, a.distance(b));
                if apart < 1e-6 {
                    return None;
                }
                let along = (apart * apart + r * r - s * s) / (2.0 * apart);
                let (foot, left) = (a + way * (along / apart), r * r - along * along);
                if left <= 0.0 {
                    let middle = (self.nearest(foot) + other.nearest(foot)) * 0.5;
                    return Some(middle);
                }
                let up = way.perp() * (left.sqrt() / apart);
                (foot + up, foot - up)
            }
        };
        Some(if first.distance(p) <= second.distance(p) { first } else { second })
    }
}
