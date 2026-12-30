//! The ellipse a line goes around.

use std::f64::consts::{PI, TAU};

use super::hand::HAND;
use super::joined::turn;
use crate::geom::{dvec2, DVec2};

/// A line that goes around its middle by less than this (radians) is no ellipse but an arc, and by more
/// nobody goes around.
const AROUND: (f64, f64) = (5.0, 20.0);
/// The shorter axis is at least this share of the longer one.
const FLATTEST: f64 = 0.06;

pub(super) struct Round {
    pub center: DVec2,
    pub u: DVec2,
    pub v: DVec2,
    /// How far the line is off it, in units of what a hand usually is, squared and added up.
    pub off: f64,
    /// How many times on its way a hand is off in another direction.
    pub parts: f64,
}

/// A conic a x² + b xy + c y² + d x + e y = 1.
type Conic = [f64; 5];

/// The solution of five linear equations, `None` when there is none.
fn solved(mut m: [[f64; 6]; 5]) -> Option<Conic> {
    for i in 0..5 {
        let best = (i..5).max_by(|a, b| m[*a][i].abs().total_cmp(&m[*b][i].abs()))?;
        m.swap(i, best);
        if m[i][i].abs() < 1e-12 {
            return None;
        }
        for j in i + 1..5 {
            let k = m[j][i] / m[i][i];
            for c in i..6 {
                m[j][c] -= k * m[i][c];
            }
        }
    }
    let mut x = [0.0; 5];
    for i in (0..5).rev() {
        x[i] = (m[i][5] - (i + 1..5).map(|j| m[i][j] * x[j]).sum::<f64>()) / m[i][i];
    }
    Some(x)
}

/// The value of the conic at `p` and how it grows there.
fn value([a, b, c, d, e]: &Conic, p: DVec2) -> (f64, DVec2) {
    let value = a * p.x * p.x + b * p.x * p.y + c * p.y * p.y + d * p.x + e * p.y - 1.0;
    (value, dvec2(2.0 * a * p.x + b * p.y + d, b * p.x + 2.0 * c * p.y + e))
}

/// The conic nearest to the points: least squares, in which each point counts as much as the conic grows
/// there, so that it is their distance that is made small.
fn nearest(points: &[DVec2]) -> Option<Conic> {
    let mut weights = vec![1.0; points.len()];
    let mut conic = None;
    for _ in 0..5 {
        let mut m = [[0.0; 6]; 5];
        for (p, weight) in points.iter().zip(&weights) {
            let row = [p.x * p.x, p.x * p.y, p.y * p.y, p.x, p.y, 1.0];
            for i in 0..5 {
                for j in i..6 {
                    m[i][j] += weight * row[i] * row[j];
                }
            }
        }
        for i in 1..5 {
            for j in 0..i {
                m[i][j] = m[j][i];
            }
        }
        let found = solved(m)?;
        for (p, weight) in points.iter().zip(&mut weights) {
            let grows = value(&found, *p).1;
            *weight = 1.0 / grows.dot(grows).max(1e-3);
        }
        conic = Some(found);
    }
    conic
}

/// The ellipse around which the line through `points` goes.
pub(super) fn ellipse(points: &[DVec2], step: f64, floor: f64) -> Option<Round> {
    let conic @ [a, b, c, d, e] = nearest(points)?;
    let det = 4.0 * a * c - b * b;
    if det <= 0.0 {
        return None;
    }
    let center = dvec2(b * e - 2.0 * c * d, b * d - 2.0 * a * e) * (1.0 / det);
    let turned = points.windows(2).map(|w| turn(w[0] - center, w[1] - center)).sum::<f64>().abs();
    if !(AROUND.0..=AROUND.1).contains(&turned) {
        return None;
    }
    // About its centre it is a x² + b xy + c y² = k, and its axes are those of the matrix.
    let k = -value(&conic, center).0;
    let angle = 0.5 * b.atan2(a - c);
    let (sin, cos) = angle.sin_cos();
    let along = (a * cos * cos + b * cos * sin + c * sin * sin) / k;
    let across = (a * sin * sin - b * cos * sin + c * cos * cos) / k;
    if along <= 0.0 || across <= 0.0 {
        return None;
    }
    let (long, short) = (along.sqrt().recip(), across.sqrt().recip());
    if long.max(short) > 1.5 || long.min(short) < FLATTEST * long.max(short) {
        return None;
    }
    // Ramanujan's formula for the way around it.
    let around = PI * (3.0 * (long + short) - ((3.0 * long + short) * (long + 3.0 * short)).sqrt()) * turned / TAU;
    let way = (points.len() - 1) as f64 * step;
    let (mut square, mut spread) = (0.0, 0.0);
    for w in points.windows(2) {
        let (value, grows) = value(&conic, w[0].lerp(w[1], 0.5));
        square += (value * value / grows.dot(grows)).min(1.0);
        // Its direction is square to where the conic grows.
        let aside = turn(grows.perp(), w[1] - w[0]);
        let aside = if aside.abs() > 0.5 * PI { aside.abs() - PI } else { aside };
        spread += aside * aside;
    }
    let per = 1.0 / (points.len() - 1) as f64;
    // Drawn twice it is no more off, and the hand is off its own size and not that of the way.
    let extent = 2.0 * long.max(short);
    let steady = HAND.steady * extent;
    let aim = HAND.aim + HAND.aim_short / extent;
    let longer = (way / around - 1.0).max(0.0) / (HAND.detour + HAND.place / around);
    let parts = TAU / HAND.swing;
    let off = parts * (HAND.round_off * square * per / (steady * steady + floor) + HAND.round_aimed * spread * per / (aim * aim) + longer);
    let gap = (1.0 - turned / TAU).max(0.0) * around;
    Some(Round { center, u: dvec2(cos, sin) * long, v: dvec2(-sin, cos) * short, off: off + HAND.gap * gap * gap, parts })
}
