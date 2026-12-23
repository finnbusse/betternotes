//! Lines through points in `f64`: clipping, thinning out and dashes.
//!
//! Graphs are computed relative to the origin of their axes in double precision and rounded to
//! the storage lattice once, when they become samples of a stroke.

/// A point in pt, y pointing down.
#[derive(Clone, Copy, Debug, PartialEq)]
pub(super) struct Point {
    pub x: f64,
    pub y: f64,
}

/// Shorthand constructor.
pub(super) const fn point(x: f64, y: f64) -> Point {
    Point { x, y }
}

impl Point {
    pub fn distance(self, other: Point) -> f64 {
        (self.x - other.x).hypot(self.y - other.y)
    }

    fn lerp(self, other: Point, t: f64) -> Point {
        point(self.x + (other.x - self.x) * t, self.y + (other.y - self.y) * t)
    }

    /// Distance to the segment `a`-`b`.
    pub fn distance_to_segment(self, a: Point, b: Point) -> f64 {
        let (dx, dy) = (b.x - a.x, b.y - a.y);
        let length_sq = dx * dx + dy * dy;
        let t = if length_sq > 0.0 { (((self.x - a.x) * dx + (self.y - a.y) * dy) / length_sq).clamp(0.0, 1.0) } else { 0.0 };
        self.distance(a.lerp(b, t))
    }
}

/// Length of the line through `points`.
pub(super) fn length(points: &[Point]) -> f64 {
    points.windows(2).map(|w| w[0].distance(w[1])).sum()
}

/// The part of the segment `a`-`b` between the heights `top` and `bottom`.
fn clip_segment(a: Point, b: Point, top: f64, bottom: f64) -> Option<(Point, Point)> {
    if a.y.max(b.y) < top || a.y.min(b.y) > bottom {
        return None;
    }
    let cut = |p: Point| {
        let y = p.y.clamp(top, bottom);
        if y == p.y {
            p
        } else {
            point(a.x + (b.x - a.x) * ((y - a.y) / (b.y - a.y)), y)
        }
    };
    Some((cut(a), cut(b)))
}

/// The pieces of the line that lie between the heights `top` and `bottom`, added to `pieces`.
pub(super) fn clip(points: &[Point], top: f64, bottom: f64, pieces: &mut Vec<Vec<Point>>) {
    let mut piece: Vec<Point> = Vec::new();
    for w in points.windows(2) {
        let Some((from, to)) = clip_segment(w[0], w[1], top, bottom) else {
            continue;
        };
        if piece.last() != Some(&from) {
            if !piece.is_empty() {
                pieces.push(std::mem::take(&mut piece));
            }
            piece.push(from);
        }
        piece.push(to);
    }
    if !piece.is_empty() {
        pieces.push(piece);
    }
}

/// The directions in which a line can leave its anchor and still pass all points so far:
/// between `low` and `high`, counterclockwise.
#[derive(Clone, Copy)]
struct Cone {
    low: Point,
    high: Point,
}

fn cross(a: Point, b: Point) -> f64 {
    a.x * b.y - a.y * b.x
}

impl Cone {
    /// Directions that pass the point `v` (seen from the anchor, farther than `tolerance`).
    fn around(v: Point, tolerance: f64) -> Cone {
        let sin = tolerance / v.x.hypot(v.y);
        let cos = (1.0 - sin * sin).sqrt();
        Cone { low: point(v.x * cos + v.y * sin, v.y * cos - v.x * sin), high: point(v.x * cos - v.y * sin, v.y * cos + v.x * sin) }
    }

    fn contains(&self, v: Point) -> bool {
        cross(self.low, v) >= 0.0 && cross(v, self.high) >= 0.0
    }

    /// The common part of two cones that share a direction.
    fn narrowed(self, other: Cone) -> Cone {
        Cone {
            low: if cross(self.low, other.low) > 0.0 { other.low } else { self.low },
            high: if cross(self.high, other.high) < 0.0 { other.high } else { self.high },
        }
    }
}

/// Leaves out points while the line stays within `tolerance` of every one of them. First and
/// last point stay. One pass: from an anchor the line reaches as far as a single segment can
/// pass everything in between, and the end of that segment is the next anchor.
pub(super) fn simplify(points: &[Point], tolerance: f64) -> Vec<Point> {
    let Some(&first) = points.first() else {
        return Vec::new();
    };
    let mut line = vec![first];
    let (mut anchor, mut last) = (first, first);
    let mut cone: Option<Cone> = None;
    let mut farthest = 0.0;
    for &p in &points[1..] {
        let mut v = point(p.x - anchor.x, p.y - anchor.y);
        let mut distance = v.x.hypot(v.y);
        // A line that turns back must not cut off the point it turned at.
        if cone.is_some_and(|cone| !cone.contains(v)) || distance + tolerance < farthest {
            line.push(last);
            anchor = last;
            cone = None;
            farthest = 0.0;
            v = point(p.x - anchor.x, p.y - anchor.y);
            distance = v.x.hypot(v.y);
        }
        if distance > tolerance {
            let around = Cone::around(v, tolerance);
            cone = Some(cone.map_or(around, |cone| cone.narrowed(around)));
            farthest = distance.max(farthest);
        }
        last = p;
    }
    if points.len() > 1 {
        line.push(last);
    }
    line
}

/// Thins out a line that is denser than ink can show: of all points in a column of the given
/// width only the first, the highest, the lowest and the last remain. No point of the old line
/// is farther than `column` from the new one.
pub(super) fn thin_columns(points: &[Point], column: f64) -> Vec<Point> {
    let mut thinned = Vec::new();
    let of = |p: &Point| (p.x / column).floor();
    for group in points.chunk_by(|a, b| of(a) == of(b)) {
        let extreme = |sign: f64| (0..group.len()).max_by(|a, b| (sign * group[*a].y).total_cmp(&(sign * group[*b].y))).unwrap_or(0);
        let mut kept = [0, extreme(1.0), extreme(-1.0), group.len() - 1];
        kept.sort_unstable();
        thinned.extend(kept.iter().enumerate().filter(|(i, k)| *i == 0 || kept[i - 1] != **k).map(|(_, k)| group[*k]));
    }
    thinned
}

/// Cuts the line into dashes. Dash and gap are stretched so that the line starts and ends with
/// a full dash; a line without room for two dashes stays whole.
pub(super) fn dashes(points: &[Point], dash: f64, gap: f64) -> Vec<Vec<Point>> {
    let total = length(points);
    let periods = ((total - dash) / (dash + gap)).round();
    if periods.is_nan() || periods < 1.0 {
        return vec![points.to_vec()];
    }
    let stretch = total / (periods * (dash + gap) + dash);
    let (dash, period) = (dash * stretch, (dash + gap) * stretch);
    let mut pieces = Vec::with_capacity(periods as usize + 1);
    let mut piece = vec![points[0]];
    // Length up to the current point, and where the dash or the gap it lies in ends.
    let (mut passed, mut number, mut drawing) = (0.0, 0.0, true);
    let mut change = dash;
    for w in points.windows(2) {
        let segment = w[0].distance(w[1]);
        while change < passed + segment && number < periods + 1.0 {
            let p = w[0].lerp(w[1], (change - passed) / segment);
            if drawing {
                piece.push(p);
                pieces.push(std::mem::take(&mut piece));
                number += 1.0;
                change = number * period;
            } else {
                piece.push(p);
                change = number * period + dash;
            }
            drawing = !drawing;
        }
        if drawing {
            piece.push(w[1]);
        }
        passed += segment;
    }
    if piece.len() > 1 {
        pieces.push(piece);
    }
    pieces
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testutil::Rng;

    fn distance(p: Point, line: &[Point]) -> f64 {
        line.windows(2).map(|w| p.distance_to_segment(w[0], w[1])).fold(f64::INFINITY, f64::min)
    }

    #[test]
    fn clipping_cuts_at_both_heights() {
        let zigzag = [point(0.0, 0.0), point(10.0, 20.0), point(20.0, 0.0), point(30.0, 5.0), point(40.0, -10.0), point(50.0, -10.0)];
        let mut pieces = Vec::new();
        clip(&zigzag, 0.0, 10.0, &mut pieces);
        assert_eq!(pieces.len(), 2);
        assert_eq!(pieces[0], [point(0.0, 0.0), point(5.0, 10.0)]);
        assert_eq!(pieces[1][0], point(15.0, 10.0));
        assert_eq!(pieces[1][3].y, 0.0);
        assert!((pieces[1][3].x - (30.0 + 10.0 / 3.0)).abs() < 1e-12);
        // Along the border and from far outside to far outside.
        pieces.clear();
        clip(&[point(0.0, 10.0), point(9.0, 10.0), point(12.0, 40.0), point(12.0, -30.0)], 0.0, 10.0, &mut pieces);
        assert_eq!(pieces, [vec![point(0.0, 10.0), point(9.0, 10.0), point(9.0, 10.0)], vec![point(12.0, 10.0), point(12.0, 0.0)]]);
        pieces.clear();
        clip(&zigzag, 40.0, 50.0, &mut pieces);
        clip(&zigzag[..1], 0.0, 50.0, &mut pieces);
        clip(&[], 0.0, 50.0, &mut pieces);
        assert!(pieces.is_empty());
    }

    #[test]
    fn simplified_lines_stay_close_and_keep_their_ends() {
        let mut rng = Rng(77);
        for case in 0..200 {
            // Walks with steps between tiny and large that sometimes turn back on themselves.
            let mut p = point(0.0, 0.0);
            let mut heading = 0.0f64;
            let walk: Vec<Point> = (0..300)
                .map(|_| {
                    heading += f64::from(rng.range(-0.3, 0.3)) + if rng.unit() < 0.05 { std::f64::consts::PI } else { 0.0 };
                    let step = 10f64.powf(f64::from(rng.range(-3.0, 0.5)));
                    p = point(p.x + step * heading.cos(), p.y + step * heading.sin());
                    p
                })
                .collect();
            let line = simplify(&walk, 0.05);
            assert!(line.len() < walk.len() && line.first() == walk.first() && line.last() == walk.last());
            // A point is close to the line, or to the end of it that was left out by turning back.
            for q in &walk {
                assert!(distance(*q, &line) <= 0.1 + 1e-9, "case {case}: {q:?} is {} away", distance(*q, &line));
            }
        }
        let straight: Vec<Point> = (0..=100).map(|i| point(f64::from(i), 2.0 * f64::from(i))).collect();
        assert_eq!(simplify(&straight, 0.01), [straight[0], straight[100]]);
        let back = [point(0.0, 0.0), point(10.0, 0.0), point(3.0, 0.0)];
        assert_eq!(simplify(&back, 0.01), back);
        assert!(simplify(&[], 1.0).is_empty());
        assert_eq!(simplify(&back[..1], 1.0), back[..1]);
    }

    #[test]
    fn columns_keep_the_extremes() {
        let dense: Vec<Point> = (0..=10_000).map(|i| point(f64::from(i) * 0.001, 50.0 * (f64::from(i) * 0.7).sin())).collect();
        let thinned = thin_columns(&dense, 0.1);
        assert!(thinned.len() <= 4 * 101 && thinned.len() > 300, "{}", thinned.len());
        assert_eq!((thinned.first(), thinned.last()), (dense.first(), dense.last()));
        assert!(thinned.windows(2).all(|w| w[0].x < w[1].x), "in their order, none twice");
        for p in &dense {
            assert!(distance(*p, &thinned) <= 0.1);
        }
    }

    #[test]
    fn dashes_begin_and_end_the_line() {
        let corner = [point(0.0, 0.0), point(50.0, 0.0), point(50.0, 30.0)];
        let pieces = dashes(&corner, 5.0, 3.0);
        assert_eq!(pieces.len(), 10);
        assert_eq!((pieces[0][0], pieces[9].last()), (corner[0], Some(&corner[2])));
        let lengths: Vec<f64> = pieces.iter().map(|p| length(p)).collect();
        assert!(lengths.iter().all(|l| (l - lengths[0]).abs() < 1e-9 && (l - 5.0).abs() < 0.4), "{lengths:?}");
        assert!(pieces.iter().any(|p| p.contains(&corner[1])) || pieces.windows(2).any(|w| w[0].last().map(|p| p.y) != Some(w[1][0].y)));
        assert_eq!(dashes(&corner[..2], 40.0, 30.0), [corner[..2].to_vec()], "no room for two");
        assert_eq!(dashes(&corner[..1], 5.0, 3.0), [corner[..1].to_vec()]);
    }
}
