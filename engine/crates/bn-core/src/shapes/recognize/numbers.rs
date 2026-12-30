//! How many numbers it takes to say what a figure is.
//!
//! A side that is as long as another one, or square to it, needs no number of its own but only that to be
//! said. So a square is simpler than any other quadrilateral, and stairs with twenty steps are not much
//! more than stairs with three.

use std::f64::consts::{FRAC_PI_2, PI};

use super::hand::HAND;
use crate::geom::DVec2;

/// The price of a number that is `off`, in units of what a hand is, from one that is there already.
fn price(off: f64) -> f64 {
    (HAND.same + 0.5 * off * off).min(1.0)
}

/// How far apart two angles are that are the same again after `period`.
fn apart(a: f64, b: f64, period: f64) -> f64 {
    ((a - b + 0.5 * period).rem_euclid(period) - 0.5 * period).abs()
}

/// The numbers of a path with corners at `joints`; the first is there again at the end when it is closed.
/// The bends of its pieces are not counted.
pub(super) fn of_path(joints: &[DVec2], closed: bool) -> f64 {
    let sides: Vec<(f64, f64)> = joints.windows(2).map(|w| w[1] - w[0]).map(|d| (d.length(), d.y.atan2(d.x))).collect();
    let turn = |i: usize| sides[i].1 - sides[i - 1].1;
    let mut numbers = Vec::with_capacity(2 * sides.len());
    for (i, (length, direction)) in sides.iter().enumerate() {
        // Only the sides next to it are asked: among many of them one always fits.
        let before = |by: usize| i.checked_sub(by).map(|j| sides[j]);
        let square = before(1).map(|side| (apart(*direction, side.1, PI) - FRAC_PI_2).abs());
        let parallel = before(2).map(|side| apart(*direction, side.1, PI));
        let upright = apart(*direction, 0.0, FRAC_PI_2);
        let turned = (1..i).rev().take(2).flat_map(|j| [turn(j), -turn(j)]).map(|t| apart(turn(i), t, 2.0 * PI));
        let off = turned.chain(square).chain(parallel).fold(upright, f64::min);
        // Short sides say less about their direction.
        numbers.push(price(off / (HAND.same_angle + HAND.place / length.max(1e-9))));
        let same = [before(1), before(2)].into_iter().flatten().map(|side| (side.0 - length).abs()).fold(f64::INFINITY, f64::min);
        numbers.push(price(same / (HAND.place + HAND.same_length * length)));
    }
    if closed {
        // Two of them follow from the others.
        numbers[2..].sort_by(f64::total_cmp);
        numbers.truncate(numbers.len() - 2);
    }
    // Beside its numbers a side has to be worth its while: the pen slips farther than some are long.
    let sides = sides.iter().map(|(length, _)| HAND.piece + HAND.tiny / (1.0 + (length / HAND.tiny_at).powi(4)));
    2.0 + numbers.iter().sum::<f64>() + sides.sum::<f64>()
}

/// The numbers of an ellipse that is not round and does not lie straight.
pub(super) const FREE_OF_ELLIPSE: f64 = 5.0;

/// The numbers of an ellipse with these half axes.
pub(super) fn of_ellipse(u: DVec2, v: DVec2) -> f64 {
    let (a, b) = (u.length().max(v.length()), u.length().min(v.length()));
    let round = price((a - b) / (HAND.place + HAND.same_length * a));
    let long = if u.length() >= v.length() { u } else { v };
    let turned = apart(long.y.atan2(long.x), 0.0, FRAC_PI_2);
    if round < 1.0 { 3.0 + round } else { 4.0 + price(turned / HAND.same_angle) }
}
