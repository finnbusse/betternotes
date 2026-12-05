//! Straightening of nearly straight strokes (`STROKE_STRAIGHTEN`, used by the highlighter).

use crate::geom::{vec2, Vec2};

/// Largest angle (radians) to the horizontal or vertical that snaps to it exactly (5°).
const AXIS_SNAP: f32 = 0.0873;

/// Decides whether the stroke through `points` is meant to be a straight line. Returns the end
/// points of the replacement line, snapped to exactly horizontal or vertical when the stroke
/// is within 5° of an axis.
///
/// The stroke qualifies when it is clearly longer than wide, never strays from its chord by
/// more than about half the stroke width (plus a few percent of its length) and does not
/// double back.
pub fn straighten(points: &[Vec2], width: f32) -> Option<(Vec2, Vec2)> {
    let (&a, &b) = (points.first()?, points.last()?);
    let chord = b - a;
    let length = chord.length();
    if length < (2.0 * width).max(6.0) {
        return None;
    }
    let dir = chord * (1.0 / length);
    let tolerance = (0.5 * width).min(6.0) + 0.03 * length;
    let mut path = 0.0;
    let mut prev = a;
    for &p in points {
        let rel = p - a;
        let along = rel.dot(dir);
        if rel.cross(dir).abs() > tolerance || along < -tolerance || along > length + tolerance {
            return None;
        }
        path += p.distance(prev);
        prev = p;
    }
    if path > 1.2 * length + tolerance {
        return None;
    }

    let angle = dir.y.atan2(dir.x).abs(); // 0..=PI
    let from_horizontal = angle.min(std::f32::consts::PI - angle);
    if from_horizontal <= AXIS_SNAP {
        let y = (a.y + b.y) * 0.5;
        Some((vec2(a.x, y), vec2(b.x, y)))
    } else if (angle - std::f32::consts::FRAC_PI_2).abs() <= AXIS_SNAP {
        let x = (a.x + b.x) * 0.5;
        Some((vec2(x, a.y), vec2(x, b.y)))
    } else {
        Some((a, b))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn wobbly(a: Vec2, b: Vec2, amplitude: f32) -> Vec<Vec2> {
        let normal = (b - a).normalized().perp();
        (0..=60)
            .map(|i| {
                let t = i as f32 / 60.0;
                // The envelope keeps both end points exactly on the chord.
                a.lerp(b, t) + normal * (amplitude * (t * 17.0).sin() * 4.0 * t * (1.0 - t))
            })
            .collect()
    }

    #[test]
    fn nearly_horizontal_stroke_snaps_to_horizontal() {
        let (a, b) = straighten(&wobbly(vec2(10.0, 100.0), vec2(210.0, 108.0), 2.0), 14.0).expect("straight");
        assert_eq!(a.y, b.y);
        assert!((a.y - 104.0).abs() < 2.5);
        assert_eq!((a.x, b.x), (10.0, 210.0));
    }

    #[test]
    fn nearly_vertical_stroke_snaps_to_vertical() {
        let (a, b) = straighten(&wobbly(vec2(50.0, 300.0), vec2(46.0, 100.0), 1.0), 10.0).expect("straight");
        assert_eq!(a.x, b.x);
        assert!(a.y > b.y);
    }

    #[test]
    fn diagonal_stroke_keeps_its_direction() {
        let points = wobbly(vec2(0.0, 0.0), vec2(100.0, 60.0), 1.5);
        let (a, b) = straighten(&points, 12.0).expect("straight");
        assert_eq!((a, b), (points[0], points[60]));
    }

    #[test]
    fn curved_short_and_doubled_strokes_are_left_alone() {
        assert!(straighten(&wobbly(vec2(0.0, 0.0), vec2(200.0, 0.0), 20.0), 12.0).is_none(), "too wavy");
        assert!(straighten(&[vec2(0.0, 0.0), vec2(5.0, 0.0)], 12.0).is_none(), "too short");
        assert!(straighten(&[], 12.0).is_none());
        let mut back_and_forth = wobbly(vec2(0.0, 0.0), vec2(100.0, 0.0), 0.5);
        back_and_forth.extend(wobbly(vec2(100.0, 0.0), vec2(20.0, 0.0), 0.5));
        back_and_forth.push(vec2(100.0, 0.0));
        assert!(straighten(&back_and_forth, 12.0).is_none(), "doubles back");
        let arc: Vec<Vec2> = (0..=40).map(|i| vec2(100.0, 0.0).rotated(i as f32 * 0.04)).collect();
        assert!(straighten(&arc, 3.0).is_none(), "an arc is not a line");
    }
}
