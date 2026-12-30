//! TEMPORARY, until `Pull::settle` finds the relations of a figure with itself and with the paper:
//! right angles, equal sides, round, straight on the paper. Then this file goes, and with it the one
//! call in `recognize`.

use std::f32::consts::{FRAC_PI_2, PI};

use super::super::figure::{main_axes, Figure, Node};
use crate::geom::{vec2, Vec2};

/// Angles (radians) that are taken for right ones, and for those of the paper.
const RIGHT: f32 = 0.2;
const UPRIGHT: f32 = 0.08;
/// Lengths that differ by less than this share are the same.
const EQUAL: f32 = 0.12;

/// `angle`, or that of the paper next to it.
fn upright(angle: f32) -> f32 {
    let nearest = (angle / FRAC_PI_2).round() * FRAC_PI_2;
    if (angle - nearest).abs() <= UPRIGHT { nearest } else { angle }
}

/// `a` and `b`, or twice their mean.
fn equal(a: f32, b: f32) -> (f32, f32) {
    if (a - b).abs() <= EQUAL * a.max(b) { (0.5 * (a + b), 0.5 * (a + b)) } else { (a, b) }
}

/// A direction of the paper is exact.
fn along(angle: f32, length: f32) -> Vec2 {
    let quarter = (angle / FRAC_PI_2).round();
    let exact = [vec2(1.0, 0.0), vec2(0.0, 1.0), vec2(-1.0, 0.0), vec2(0.0, -1.0)][(quarter as i32).rem_euclid(4) as usize];
    (if angle == quarter * FRAC_PI_2 { exact } else { vec2(1.0, 0.0).rotated(angle) }) * length
}

/// `figure` with what is nearly regular in it made exact.
pub(super) fn made_regular(figure: Figure) -> Figure {
    match &figure {
        Figure::Ellipse { center, u, v } => {
            let (u, v) = main_axes(*u, *v);
            let (a, b) = equal(u.length(), v.length());
            let angle = if a == b { 0.0 } else { upright(u.angle()) };
            Figure::Ellipse { center: *center, u: along(angle, a), v: along(angle + FRAC_PI_2, b) }
        }
        Figure::Path { nodes, closed: false, arrow } if nodes.len() == 2 => {
            let (middle, way) = ((nodes[0].at + nodes[1].at) * 0.5, nodes[1].at - nodes[0].at);
            let half = along(upright(way.angle()), 0.5 * way.length());
            Figure::Path { nodes: vec![Node::corner(middle - half), Node::corner(middle + half)], closed: false, arrow: *arrow }
        }
        Figure::Path { nodes, closed: true, .. } if nodes.len() == 4 && !nodes.iter().any(|node| node.smooth) => {
            let sides: Vec<Vec2> = (0..4).map(|i| nodes[(i + 1) % 4].at - nodes[i].at).collect();
            let turns: Vec<f32> = (0..4).map(|i| sides[i].cross(sides[(i + 1) % 4]).atan2(sides[i].dot(sides[(i + 1) % 4]))).collect();
            let side = turns[0].signum() * FRAC_PI_2;
            if turns.iter().any(|turn| (turn - side).abs() > RIGHT) {
                return figure;
            }
            // The mean direction of its sides, each turned back to the first one.
            let first = sides[0].angle();
            let off = |i: usize| (sides[i].angle() - side * i as f32 - first + PI).rem_euclid(2.0 * PI) - PI;
            let angle = upright(first + (1..4).map(off).sum::<f32>() / 4.0);
            let (a, b) = equal(0.5 * (sides[0].length() + sides[2].length()), 0.5 * (sides[1].length() + sides[3].length()));
            let center = nodes.iter().fold(Vec2::ZERO, |sum, node| sum + node.at) * 0.25;
            let (a, b) = (along(angle, 0.5 * a), along(angle + side, 0.5 * b));
            let corners = [-a - b, a - b, a + b, b - a].map(|arm| Node::corner(center + arm));
            Figure::Path { nodes: corners.to_vec(), closed: true, arrow: false }
        }
        _ => figure,
    }
}
