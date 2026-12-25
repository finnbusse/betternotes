//! Lines through points in `f64`: clipping, thinning out and dashes.
//!
//! Graphs are computed relative to the origin of their axes in double precision and rounded to
//! the storage lattice once, when they become samples of a stroke.

use crate::geom::{dvec2, DVec2};

/// Length of the line through `points`.
pub(super) fn length(points: &[DVec2]) -> f64 {
    points.windows(2).map(|w| w[0].distance(w[1])).sum()
}

/// The part of the segment `a`-`b` between the heights `top` and `bottom`.
fn clip_segment(a: DVec2, b: DVec2, top: f64, bottom: f64) -> Option<(DVec2, DVec2)> {
    if a.y.max(b.y) < top || a.y.min(b.y) > bottom {
        return None;
    }
    let cut = |p: DVec2| {
        let y = p.y.clamp(top, bottom);
        if y == p.y {
            p
        } else {
            dvec2(a.x + (b.x - a.x) * ((y - a.y) / (b.y - a.y)), y)
        }
    };
    Some((cut(a), cut(b)))
}

/// The pieces of the line that lie between the heights `top` and `bottom`, added to `pieces`.
pub(super) fn clip(points: &[DVec2], top: f64, bottom: f64, pieces: &mut Vec<Vec<DVec2>>) {
    let mut piece: Vec<DVec2> = Vec::new();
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

/// The pieces of the line that lie between `from` and `to` in x, added to `pieces`.
fn clip_beside(points: &[DVec2], from: f64, to: f64, pieces: &mut Vec<Vec<DVec2>>) {
    let turned = |points: &[DVec2]| points.iter().map(|p| dvec2(p.y, p.x)).collect::<Vec<_>>();
    let mut found = Vec::new();
    clip(&turned(points), from, to, &mut found);
    pieces.extend(found.iter().map(|piece| turned(piece)));
}

/// What is left of the line without the stretches `gaps` of x.
pub(super) fn without_gaps(points: &[DVec2], gaps: &[[f64; 2]]) -> Vec<Vec<DVec2>> {
    let mut gaps = gaps.to_vec();
    gaps.sort_by(|a, b| a[0].total_cmp(&b[0]));
    let mut pieces = Vec::new();
    let mut from = f64::NEG_INFINITY;
    for [start, end] in gaps {
        if start > from {
            clip_beside(points, from, start, &mut pieces);
        }
        from = from.max(end);
    }
    clip_beside(points, from, f64::INFINITY, &mut pieces);
    pieces.retain(|piece| length(piece) > 0.0);
    pieces
}

/// What is left of the line outside the circle around `centre`.
pub(super) fn outside(points: &[DVec2], centre: DVec2, radius: f64) -> Vec<Vec<DVec2>> {
    let mut pieces: Vec<Vec<DVec2>> = Vec::new();
    let mut piece: Vec<DVec2> = Vec::new();
    for w in points.windows(2) {
        let (from, way) = (w[0] - centre, w[1] - w[0]);
        // Where the segment is on the circle: way² t² + 2 from·way t + from² = radius².
        let (a, b, c) = (way.dot(way), from.dot(way), from.dot(from) - radius * radius);
        let root = b * b - a * c;
        let (enters, leaves) = if a > 0.0 && root > 0.0 { ((-b - root.sqrt()) / a, (-b + root.sqrt()) / a) } else { (1.0, 1.0) };
        let is_beside = enters >= 1.0 || leaves <= 0.0;
        if is_beside {
            if piece.is_empty() {
                piece.push(w[0]);
            }
            piece.push(w[1]);
            continue;
        }
        if enters > 0.0 {
            if piece.is_empty() {
                piece.push(w[0]);
            }
            piece.push(w[0].lerp(w[1], enters));
        }
        if !piece.is_empty() {
            pieces.push(std::mem::take(&mut piece));
        }
        if leaves < 1.0 {
            piece.extend([w[0].lerp(w[1], leaves), w[1]]);
        }
    }
    if !piece.is_empty() {
        pieces.push(piece);
    }
    pieces.retain(|piece| length(piece) > 0.0);
    pieces
}

/// The directions in which a line can leave its anchor and still pass all points so far:
/// between `low` and `high`, counterclockwise.
#[derive(Clone, Copy)]
struct Cone {
    low: DVec2,
    high: DVec2,
}

impl Cone {
    /// Directions that pass the point `v` (seen from the anchor, farther than `tolerance`).
    fn around(v: DVec2, tolerance: f64) -> Cone {
        let sin = tolerance / v.length();
        let cos = (1.0 - sin * sin).sqrt();
        Cone { low: v * cos - v.perp() * sin, high: v * cos + v.perp() * sin }
    }

    fn contains(&self, v: DVec2) -> bool {
        self.low.cross(v) >= 0.0 && v.cross(self.high) >= 0.0
    }

    /// The common part of two cones that share a direction.
    fn narrowed(self, other: Cone) -> Cone {
        Cone {
            low: if self.low.cross(other.low) > 0.0 { other.low } else { self.low },
            high: if self.high.cross(other.high) < 0.0 { other.high } else { self.high },
        }
    }
}

/// Leaves out points while the line stays within `tolerance` of every one of them. First and
/// last point stay. One pass: from an anchor the line reaches as far as a single segment can
/// pass everything in between, and the end of that segment is the next anchor.
pub(super) fn simplify(points: &[DVec2], tolerance: f64) -> Vec<DVec2> {
    let Some(&first) = points.first() else {
        return Vec::new();
    };
    let mut line = vec![first];
    let (mut anchor, mut last) = (first, first);
    let mut cone: Option<Cone> = None;
    let mut farthest = 0.0;
    for &p in &points[1..] {
        let mut v = p - anchor;
        let mut distance = v.length();
        // A line that turns back must not cut off the point it turned at.
        if cone.is_some_and(|cone| !cone.contains(v)) || distance + tolerance < farthest {
            line.push(last);
            anchor = last;
            cone = None;
            farthest = 0.0;
            v = p - anchor;
            distance = v.length();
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
pub(super) fn thin_columns(points: &[DVec2], column: f64) -> Vec<DVec2> {
    let mut thinned = Vec::new();
    let of = |p: &DVec2| (p.x / column).floor();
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
pub(super) fn dashes(points: &[DVec2], dash: f64, gap: f64) -> Vec<Vec<DVec2>> {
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

    fn distance(p: DVec2, line: &[DVec2]) -> f64 {
        line.windows(2).map(|w| p.distance_to_segment(w[0], w[1])).fold(f64::INFINITY, f64::min)
    }

    #[test]
    fn gaps_are_left_out() {
        let line = [dvec2(0.0, 0.0), dvec2(10.0, 10.0), dvec2(20.0, 0.0), dvec2(30.0, 0.0)];
        assert_eq!(without_gaps(&line, &[]), [line.to_vec()]);
        let left = without_gaps(&line, &[[15.0, 25.0], [2.0, 4.0], [3.0, 5.0]]);
        let expected = [vec![dvec2(0.0, 0.0), dvec2(2.0, 2.0)], vec![dvec2(5.0, 5.0), dvec2(10.0, 10.0), dvec2(15.0, 5.0)], vec![dvec2(25.0, 0.0), dvec2(30.0, 0.0)]];
        assert_eq!(left, expected);
        assert_eq!(without_gaps(&line, &[[-5.0, 50.0]]), [[]; 0]);
        assert_eq!(without_gaps(&line, &[[-5.0, 12.0], [30.0, 40.0]]), [vec![dvec2(12.0, 8.0), dvec2(20.0, 0.0), dvec2(30.0, 0.0)]]);
        // Straight up there is no x to cut at, so it is there or it is not.
        let up = [dvec2(5.0, 0.0), dvec2(5.0, 9.0)];
        assert_eq!((without_gaps(&up, &[[4.0, 6.0]]).len(), without_gaps(&up, &[[6.0, 7.0]]).len()), (0, 1));
    }

    #[test]
    fn a_circle_is_left_out() {
        let near = |a: DVec2, x: f64, y: f64| a.distance(dvec2(x, y)) < 1e-12;
        let line = [dvec2(-10.0, 0.0), dvec2(1.0, 0.0), dvec2(1.0, 10.0)];
        let left = outside(&line, dvec2(0.0, 0.0), 2.0);
        assert_eq!(left.len(), 2);
        assert!(near(left[0][1], -2.0, 0.0) && near(left[1][0], 1.0, 3f64.sqrt()) && near(left[1][1], 1.0, 10.0), "{left:?}");
        assert_eq!(outside(&line, dvec2(0.0, 5.0), 0.5), [line.to_vec()], "beside it");
        assert_eq!(outside(&line, dvec2(-5.0, 0.0), 1.0).len(), 2, "within one segment");
        assert_eq!(outside(&line, dvec2(0.0, 0.0), 50.0), [[]; 0], "all of it");
        assert_eq!(outside(&line[..1], dvec2(0.0, 0.0), 1.0), [[]; 0]);
    }

    #[test]
    fn clipping_cuts_at_both_heights() {
        let zigzag = [dvec2(0.0, 0.0), dvec2(10.0, 20.0), dvec2(20.0, 0.0), dvec2(30.0, 5.0), dvec2(40.0, -10.0), dvec2(50.0, -10.0)];
        let mut pieces = Vec::new();
        clip(&zigzag, 0.0, 10.0, &mut pieces);
        assert_eq!(pieces.len(), 2);
        assert_eq!(pieces[0], [dvec2(0.0, 0.0), dvec2(5.0, 10.0)]);
        assert_eq!(pieces[1][0], dvec2(15.0, 10.0));
        assert_eq!(pieces[1][3].y, 0.0);
        assert!((pieces[1][3].x - (30.0 + 10.0 / 3.0)).abs() < 1e-12);
        // Along the border and from far outside to far outside.
        pieces.clear();
        clip(&[dvec2(0.0, 10.0), dvec2(9.0, 10.0), dvec2(12.0, 40.0), dvec2(12.0, -30.0)], 0.0, 10.0, &mut pieces);
        assert_eq!(pieces, [vec![dvec2(0.0, 10.0), dvec2(9.0, 10.0), dvec2(9.0, 10.0)], vec![dvec2(12.0, 10.0), dvec2(12.0, 0.0)]]);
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
            let mut p = dvec2(0.0, 0.0);
            let mut heading = 0.0f64;
            let walk: Vec<DVec2> = (0..300)
                .map(|_| {
                    heading += f64::from(rng.range(-0.3, 0.3)) + if rng.unit() < 0.05 { std::f64::consts::PI } else { 0.0 };
                    let step = 10f64.powf(f64::from(rng.range(-3.0, 0.5)));
                    p = dvec2(p.x + step * heading.cos(), p.y + step * heading.sin());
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
        let straight: Vec<DVec2> = (0..=100).map(|i| dvec2(f64::from(i), 2.0 * f64::from(i))).collect();
        assert_eq!(simplify(&straight, 0.01), [straight[0], straight[100]]);
        let back = [dvec2(0.0, 0.0), dvec2(10.0, 0.0), dvec2(3.0, 0.0)];
        assert_eq!(simplify(&back, 0.01), back);
        assert!(simplify(&[], 1.0).is_empty());
        assert_eq!(simplify(&back[..1], 1.0), back[..1]);
    }

    #[test]
    fn columns_keep_the_extremes() {
        let dense: Vec<DVec2> = (0..=10_000).map(|i| dvec2(f64::from(i) * 0.001, 50.0 * (f64::from(i) * 0.7).sin())).collect();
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
        let corner = [dvec2(0.0, 0.0), dvec2(50.0, 0.0), dvec2(50.0, 30.0)];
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
