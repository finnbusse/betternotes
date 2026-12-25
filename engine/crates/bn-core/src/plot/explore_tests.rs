//! What a finger finds on a curve: places, numbers, the nearest point and the fitting axes, against
//! lists that were worked out elsewhere, slow references and random functions.

use std::f64::consts::PI;
use std::time::Instant;

use super::expr::Term;
use super::fit::{fit, Axis};
use super::nearest::{Finger, View};
use super::special::*;
use super::tests::random_term;
use super::words::{at_place, running, Written};
use crate::testutil::Rng;

/// Functions with their zeros, extrema and points of inflection between -8 and 8.
const PLACES: &str = include_str!("../../testdata/plot-places.tsv");
/// Two terms for the same function.
const EQUAL: &str = include_str!("../../testdata/plot-equal.tsv");
/// Two functions and where they cross between -8 and 8.
const CROSSINGS: &str = include_str!("../../testdata/plot-crossings.tsv");

const TIP: u32 = HIGH | LOW;

/// Dots of the axis. What is said about a curve does not depend on where they lie.
const DOTS: [usize; 5] = [1024, 600, 641, 1333, 2999];

/// Exam and lesson functions with sizes from everyday life.
const LARGE: [&str; 24] = [
    "4000x*e^(-0,4x)",
    "25-20e^(-0,014x)",
    "3,3sin(π/6*x)+406",
    "(x-30)^2",
    "0,002x^3-0,3x^2+20x+500",
    "e^(-0,5*((x-100)/15)^2)/37,6",
    "40/(1+e^(-0,2x))",
    "tan(x)",
    "1/x",
    "x/(x^2-1)",
    "1/(x-2)^2",
    "sin(10x)",
    "sin(0,01x)",
    "5",
    "0",
    "20e^(-0,05x)",
    "x*sin(x)",
    "|x-30|",
    "sin(1/x)",
    "sqrt(x-20)",
    "ln(x-30)",
    "sqrt(400-x^2)",
    "x^3-300x",
    "20+8sin(2π/24*(x-8))",
];

/// What nobody types at school, but what a finger or a hurry makes of it.
const AWKWARD: [&str; 40] = [
    "x^(3)*(x-1)^(4)",
    "(x^(2)-1)^(5)",
    "x^(4)",
    "x^(5)-x^(3)",
    "abs(abs(x)-1)",
    "abs(x^(3)-3x)",
    "x*abs(x)",
    "sqrt(x^(2))",
    "cbrt(x)",
    "cbrt(x^(2)-1)",
    "x/abs(x)",
    "abs(x)/x+x",
    "e^(1/x)",
    "sin(1/x)",
    "x*sin(1/x)",
    "arctan(1/x)",
    "1/(e^(x)-1)",
    "tan(x)*cos(x)",
    "ln(abs(x))",
    "1/ln(abs(x))",
    "x^(x)",
    "0^(x)",
    "x-x",
    "x/x",
    "sin(x)^(2)+cos(x)^(2)",
    "sin(x)^(2)+cos(x)^(2)-1",
    "sqrt(-x^(2))",
    "sqrt(1-abs(x))",
    "arcsin(x)",
    "arcsin(sin(x))",
    "e^(e^(e^(x)))",
    "e^(-x^(2)*1000)",
    "10^(300)*x",
    "10^(-300)*x",
    "x^(1000)",
    "x^(999)-x^(998)",
    "1/x^(400)",
    "sin(1000x)",
    "sin(e^(x))",
    "(x^(2)-4)/(x-2)",
];

fn list(text: &str) -> Vec<f64> {
    text.split_whitespace().map(|word| word.parse().expect("a number")).collect()
}

fn lines(table: &str) -> impl Iterator<Item = Vec<&str>> {
    table.lines().map(|line| line.split('\t').collect())
}

fn find(term: &str, others: &[&str], reach: f64, steps: usize) -> Places {
    places(term, others, -reach, reach, steps).unwrap_or_else(|| panic!("{term} with {others:?}"))
}

fn xs(found: &Places, kinds: u32) -> Vec<f64> {
    found.places.iter().filter(|p| p.kinds & kinds != 0).map(|p| p.x).collect()
}

/// Whether `a` and `b` are the same places give or take `off`.
fn is_same(a: &[f64], b: &[f64], off: f64) -> bool {
    let has = |list: &[f64], x: f64| list.iter().any(|v| (v - x).abs() < off);
    a.iter().all(|x| has(b, *x)) && b.iter().all(|x| has(a, *x))
}

#[test]
fn the_places_of_school_functions_are_all_found_and_nothing_else() {
    let mut wrong = Vec::new();
    for line in lines(PLACES) {
        for dots in [1600, 641, 1007] {
            let found = find(line[0], &[], 8.0, dots);
            for (kinds, truth) in [ZERO, TIP, BEND].into_iter().zip(&line[1..]) {
                if !is_same(&xs(&found, kinds), &list(truth), 1e-4) {
                    wrong.push(format!("{} {kinds}, {dots} dots: {:?} instead of {truth}", line[0], xs(&found, kinds)));
                }
            }
        }
    }
    assert!(wrong.is_empty(), "{} of them:\n{}", wrong.len(), wrong.join("\n"));
}

#[test]
fn equal_terms_never_cross() {
    for line in lines(EQUAL) {
        for (reach, dots) in [(5.18, 1024), (5.0, 600), (50.0, 1024), (200.0, 777)] {
            assert_eq!(xs(&find(line[0], &line[1..], reach, dots), CROSSING), [0.0; 0], "{line:?} up to {reach}");
            let difference = find(&format!("({})-({})", line[0], line[1]), &[], reach, dots);
            assert!(difference.dense.is_empty() && xs(&difference, !Y_AXIS).is_empty(), "{line:?} up to {reach}: {difference:?}");
        }
    }
}

#[test]
fn all_crossings_are_found_and_belong_to_their_curves() {
    for line in lines(CROSSINGS) {
        for dots in [1600, 641, 1007] {
            let mut found = xs(&find(line[0], &[line[1]], 8.0, dots), CROSSING);
            // The list ends just before the ends of the axis.
            found.retain(|x| x.abs() < 8.0);
            assert!(is_same(&found, &list(line[2]), 1e-6), "{line:?}, {dots} dots: {found:?}");
        }
    }
    let found = find("x^2-3", &["0,5x+1", "((", "-x^2+2", "-3"], 5.0, 1024);
    let crossings: Vec<(f64, u32)> = found.places.iter().filter(|p| p.kinds & CROSSING != 0).map(|p| (p.x, p.kinds / WITH)).collect();
    let root = 2.5f64.sqrt();
    let truth = [(0.25 - 4.0625f64.sqrt(), 1), (-root, 4), (0.0, 8), (root, 4), (0.25 + 4.0625f64.sqrt(), 1)];
    assert_eq!(crossings.len(), truth.len(), "{crossings:?}");
    for (found, truth) in crossings.iter().zip(truth) {
        assert!((found.0 - truth.0).abs() < 1e-9 && found.1 == truth.1, "{found:?} should be {truth:?}");
    }
    // More than there is room for: the first ones count.
    let many: Vec<String> = (0..40).map(|i| format!("{i}")).collect();
    let many: Vec<&str> = many.iter().map(String::as_str).collect();
    let kinds = find("x", &many, 50.0, 1024).places.iter().fold(0, |all, p| all | p.kinds);
    assert_eq!(kinds / WITH, (1 << MOST_OTHERS) - 1);
}

#[test]
fn a_place_is_what_it_is_called() {
    let looks =
        [(-5.0, 5.0, 1024), (-5.0, 5.0, 600), (-5.0, 5.0, 256), (-5.0, 5.0, 4096), (-3.0, 5.5, 777), (-7.25, 2.5, 1000), (-2.4, 3.1, 1333), (-4.0, 4.0, 641)];
    for (term, x, truth) in [
        ("x^(2)", 0.0, LOW | ZERO | Y_AXIS),
        ("-x^(4)", 0.0, HIGH | ZERO | Y_AXIS),
        ("x^(3)", 0.0, BEND | SADDLE | ZERO | Y_AXIS),
        ("x^(5)+1", 0.0, BEND | SADDLE | Y_AXIS),
        ("x^(3)-3x", 0.0, BEND | ZERO | Y_AXIS),
        ("x^(3)-3x", 1.0, LOW),
        ("abs(x)", 0.0, LOW | ZERO | Y_AXIS),
        ("2-abs(x-1)", 1.0, HIGH),
        ("(x-1)^(3)*(x+2)", 1.0, BEND | SADDLE | ZERO),
        ("(x-2)^(2)*(x+1)", 2.0, LOW | ZERO),
        ("cbrt(x)", 0.0, BEND | ZERO | Y_AXIS),
        ("x*abs(x)", 0.0, BEND | SADDLE | ZERO | Y_AXIS),
        // The tips of these are closer together than anybody can see, and still two.
        ("10^(16)*x+1/x", -1e-8, HIGH),
        ("10^(16)*x+1/x", 1e-8, LOW),
        ("-sin(x)-10^(7)*x^(2)", 0.0, ZERO | Y_AXIS),
        ("-sin(x)-10^(7)*x^(2)", -5e-8, HIGH),
        // Upright, and still a zero.
        ("cbrt(cbrt(x-0,2))", 0.2, ZERO),
        ("sqrt(sqrt(sqrt(sqrt(x-2))))", 2.0, ZERO),
        ("abs(cbrt(x))", 0.0, LOW | ZERO | Y_AXIS),
        ("x/sqrt(abs(x))", 0.0, 0),
        ("x^(3)+0,001x", 0.0, BEND | ZERO | Y_AXIS),
        ("x-sin(x)", 0.0, BEND | SADDLE | ZERO | Y_AXIS),
        ("x+cos(x)", PI / 2.0, BEND | SADDLE),
        ("x^(3)-6x^(2)+12x-8", 2.0, BEND | SADDLE | ZERO),
        ("0,1x^(3)-0,3x^(2)+0,3x+1", 1.0, BEND | SADDLE),
        ("(2x-1)^(3)+4", 0.5, BEND | SADDLE),
        ("(x-1)^(5)*(x+2)", 1.0, BEND | SADDLE | ZERO),
        ("x^(7)", 0.0, BEND | SADDLE | ZERO | Y_AXIS),
        ("abs(x^(4))^(4)", 0.0, LOW | ZERO | Y_AXIS),
        ("sqrt(x-2)", 2.0, ZERO),
        ("sqrt(4-x^(2))", 2.0, ZERO),
        ("sqrt(x-2)+1", 2.0, 0),
        // Right beside a hole.
        ("arcsin(7x)+x/x-1,14", (0.14f64).sin() / 7.0, ZERO),
        ("1/x", 0.0, 0),
        ("x/abs(x)", 0.0, 0),
        ("tan(x)", PI / 2.0, 0),
        ("e^(x)", 0.0, Y_AXIS),
        ("5", 0.0, Y_AXIS),
        ("0", 0.0, Y_AXIS),
        // The curve bends to the other side at a corner, but there is no tangent that crosses it.
        ("abs(x^(2)-1)", 1.0, LOW | ZERO),
    ] {
        for (from, to, steps) in looks {
            let found = places(term, &[], from, to, steps).unwrap_or_else(|| panic!("{term} cannot be read"));
            let kinds = found.places.iter().find(|p| (p.x - x).abs() < 1e-9).map_or(0, |p| p.kinds);
            assert_eq!(kinds, truth, "{term} at {x}, {steps} dots from {from} to {to}");
        }
    }
}

#[test]
fn holes_are_found_and_nothing_else_is_one() {
    for (term, truth) in [
        ("(x^(2)-1)/(x-1)", vec![(1.0, 2.0)]),
        ("(x^(2)-4)/(x-2)", vec![(2.0, 4.0)]),
        ("sin(x)/x", vec![(0.0, 1.0)]),
        ("(1-cos(x))/x^(2)", vec![(0.0, 0.5)]),
        ("(x^(3)-x)/(x^(2)-1)", vec![(-1.0, -1.0), (1.0, 1.0)]),
        ("x/x", vec![(0.0, 1.0)]),
        ("x*x^(-1)", vec![(0.0, 1.0)]),
        ("(sqrt(x+1)-1)/x", vec![(0.0, 0.5)]),
        ("x^(2)*ln(abs(x))", vec![(0.0, 0.0)]),
        ("tan(x)*cos(x)", vec![]),
        ("1/x", vec![]),
        ("1/x^(2)", vec![]),
        ("x/abs(x)", vec![]),
        ("e^(1/x)", vec![]),
        ("arctan(1/x)", vec![]),
        ("sin(1/x)", vec![]),
        ("ln(x)", vec![]),
        ("ln(abs(x))", vec![]),
        // It leads to 0, but so slowly that nobody would see it.
        ("1/ln(abs(x))", vec![]),
        ("x^(2)-1", vec![]),
        ("e^(-1/x^(2))", vec![(0.0, 0.0)]),
        ("sqrt(x^(2)-1)/(x-1)", vec![]),
    ] {
        for dots in DOTS {
            let holes = find(term, &[], 5.0, dots).holes;
            assert!(holes.len() == truth.len(), "{term}, {dots} dots: {holes:?}");
            for (hole, truth) in holes.iter().zip(&truth) {
                assert!((hole.0 - truth.0).abs() < 1e-12 && (hole.1 - truth.1).abs() < 1e-6, "{term}: {hole:?} should be {truth:?}");
            }
            assert_eq!(holes_between(&Term::parse(term).expect("a term"), -5.0, 5.0, dots), holes, "{term}");
        }
    }
}

#[test]
fn exact_numbers_are_exact() {
    let place = |term: &str, others: &[&str], x: f64| {
        let all = DOTS.map(|dots| {
            let found = find(term, others, 5.18, dots);
            *found.places.iter().find(|p| (p.x - x).abs() < 1e-6).unwrap_or_else(|| panic!("{term}: {found:?}"))
        });
        let written = |p: &Place| (p.exact_x, p.exact_y, p.kinds);
        assert!(all.iter().all(|p| written(p) == written(&all[0])), "{term}: {all:?}");
        all[0]
    };
    let decimals = |n| Some(Exact::Decimals(n));
    for (term, x, exact) in [
        ("x^(2)-4", 2.0, decimals(0)),
        ("x^(2)-2,25", 1.5, decimals(1)),
        ("x^(2)-2,2401", 1.4967_f64, None),
        ("x^(2)-2,2801", 1.51, decimals(2)),
        ("3x-1", 1.0 / 3.0, None),
        ("x^(2)-2", std::f64::consts::SQRT_2, None),
        // A root that only looks round from afar.
        ("x-2,00001", 2.00001, None),
        ("x^(2)-0,0001", 0.01, decimals(2)),
        ("sin(2x)", PI / 2.0, Some(Exact::Pi(6))),
        ("sin(2x+π/6)", 5.0 * PI / 12.0, Some(Exact::Pi(5))),
        ("cos(x)", -PI / 2.0, Some(Exact::Pi(-6))),
    ] {
        let x = if term == "x^(2)-2,2401" { 2.2401f64.sqrt() } else { x };
        assert_eq!(place(term, &[], x).exact_x, exact, "{term}");
    }
    // 1.55 is the height of the low point, which is at a crooked place.
    let low = place("(x-sqrt(2))^(2)+1,55", &[], std::f64::consts::SQRT_2);
    assert_eq!((low.y, low.exact_x, low.exact_y), (1.55, None, decimals(2)));
    // Hardly above the axis, but above it.
    let low = place("(x-1)^(2)+0,00000001", &[], 1.0);
    assert!(low.kinds == LOW && low.y > 0.0 && low.exact_y.is_none(), "{low:?}");
}

#[test]
fn what_is_too_close_together_is_a_stretch() {
    let restless = find("sin(1/x)", &[], 5.0, 1024);
    assert_eq!(restless.dense.len(), 1, "{:?}", restless.dense);
    let (from, to) = restless.dense[0];
    assert!(from < 0.0 && to > 0.0 && to - from < 0.5 && !restless.places.iter().any(|p| p.x > from && p.x < to), "{restless:?}");
    assert!(restless.places.iter().any(|p| (p.x - 1.0 / PI).abs() < 1e-9 && p.kinds == ZERO), "{restless:?}");
    let all_over = find("sin(1000x)", &[], 5.0, 1024);
    assert!(all_over.places.is_empty() && all_over.dense.len() == 1, "{all_over:?}");
    // A fast one that can still be told apart.
    let fast = find("sin(10x)", &[], 5.18, 1024);
    assert_eq!((xs(&fast, ZERO).len(), fast.dense.len()), (33, 0));
}

#[test]
fn an_axis_that_is_none_has_no_places() {
    for (from, to) in [(1.0, 1.0), (2.0, 1.0), (f64::NAN, 1.0), (0.0, f64::INFINITY), (1e20, 1e20 + 1e5), (0.0, 1e-300)] {
        assert_eq!(places("x", &[], from, to, 1024), None, "{from}..{to}");
    }
    assert_eq!(places("x+", &[], -1.0, 1.0, 1024), None);
    // Any number of steps does.
    for steps in [0, 1, usize::MAX] {
        assert!(places("x", &[], -1.0, 1.0, steps).is_some_and(|found| found.places.len() == 1));
    }
}

/// Compares what is found with a grid forty times as fine: what is clearly a tip or a zero there has
/// been found, and what has been found is one.
fn compare_with_grid(text: &str, (from, to): (f64, f64), steps: usize) {
    let found = places(text, &[], from, to, steps).unwrap_or_else(|| panic!("{text} from {from} to {to}"));
    let term = Term::parse(text).expect("a term");
    let slope = term.derivative();
    let mut room = Vec::new();
    let mut at = |x: f64, dx: f64| term.near(x, dx, &mut room);
    let step = (to - from) / steps as f64;
    let is_dense = |x: f64| found.dense.iter().any(|(a, b)| x >= a - step && x <= b + step);
    let has = |x: f64, kinds: u32| found.places.iter().any(|p| p.kinds & kinds != 0 && (p.x - x).abs() <= step);

    let fine = step / 40.0;
    let grid: Vec<f64> = (0..steps * 40).map(|i| from + (i as f64 + 0.413) * fine).collect();
    let values: Vec<_> = grid.iter().map(|x| at(*x, 0.0)).collect();
    // Something that happens within a dot of the screen may be missed, so only what lasts longer counts.
    let lasts = |range: std::ops::Range<usize>, holds: &dyn Fn(usize) -> bool| range.end <= values.len() && range.into_iter().all(holds);
    for i in 80..values.len().saturating_sub(81) {
        let [a, b] = [values[i], values[i + 1]];
        if !(a.is_known() && b.is_known()) || is_dense(grid[i]) || !at(0.5 * (grid[i] + grid[i + 1]), 2.0 * fine).is_known() {
            continue;
        }
        if a.sign() * b.sign() < 0 && lasts(i - 80..i + 1, &|k| values[k].sign() == a.sign()) && lasts(i + 1..i + 81, &|k| values[k].sign() == b.sign()) {
            assert!(has(grid[i], ZERO), "{text}: a zero near {} is missing: {found:?}", grid[i]);
        }
        let rises = |k: usize| values[k + 1].minus(values[k]).sign();
        let way = rises(i - 1);
        // arcsin(x/x) has no slope anywhere, so nothing is said about its tips.
        let has_slope = [i - 3, i + 4].iter().all(|k| slope.near(grid[*k], 0.0, &mut Vec::new()).is_known());
        if has_slope && way != 0 && rises(i + 1) == -way && lasts(i - 80..i, &|k| rises(k) == way) && lasts(i + 1..i + 80, &|k| rises(k) == -way) {
            // Where the curve stands upright from one number to the next nobody knows how high its tip is.
            let (mut a, mut b) = (grid[i - 1], grid[i + 2]);
            for _ in 0..80 {
                let [p, q] = [a + (b - a) / 3.0, b - (b - a) / 3.0];
                if (at(p, 0.0).v - at(q, 0.0).v) * f64::from(way) < 0.0 {
                    a = p;
                } else {
                    b = q;
                }
            }
            let [tip, close, far] = [0.0, 1e-12 * step, step].map(|d| at(0.5 * (a + b) + d, 0.0).v);
            let is_upright = (close - tip).abs() > 0.01 * (far - tip).abs();
            assert!(is_upright || has(grid[i], if way > 0 { HIGH } else { LOW }), "{text}: a tip near {} is missing: {found:?}", grid[i]);
        }
    }
    for p in &found.places {
        let here = at(p.x, 0.0);
        assert!(here.is_known() && p.x >= from - 1e-9 * step && p.x <= to + 1e-9 * step, "{text}: {p:?}");
        let around = |d: f64, at: &mut dyn FnMut(f64, f64) -> super::near::Near| [at(p.x - d, 0.0), at(p.x + d, 0.0)];
        // The height belongs to the place. It can be known better than the place, where the curve bends
        // so little that rounding hides where.
        let off = if p.exact_x.is_none() && p.exact_y.is_some() { 1e-3 * step } else { 1e-7 * step };
        let steep = around(off, &mut at).iter().filter(|v| v.is_known()).map(|v| (v.v - here.v).abs() + v.e).fold(0.0, f64::max);
        assert!((p.y - here.v).abs() <= here.e + 10.0 * steep + 1e-12, "{text}: {p:?} is at {here:?}");
        if p.kinds & TIP != 0 {
            let up = if p.kinds & LOW != 0 { 1 } else { -1 };
            // From near to far until there is no doubt: the next pole or tip may be right beside it.
            for d in [1e-8, 1e-7, 1e-6, 1e-5, 1e-4] {
                let sides = around(d * step, &mut at).map(|v| v.minus(here).sign() * up);
                assert!(sides.iter().all(|s| *s >= 0), "{text}: {p:?} is no tip at {d}: {sides:?}");
                if sides == [1, 1] {
                    break;
                }
            }
        } else if p.kinds & ZERO != 0 {
            let changes = |d: f64, at: &mut dyn FnMut(f64, f64) -> super::near::Near| {
                let sides = around(d, at);
                sides.iter().any(|v| v.is_gone()) || sides[0].sign() * sides[1].sign() <= 0
            };
            // A very fast one has more of them close by, and 10^13 + 1/sin(x) has a pole right beside it.
            let last_digits = 8.0 * f64::EPSILON * p.x.abs();
            let distances = [1e-6 * step, 1e-8 * step, 1e-10 * step, 1e-12 * step, 1e-21 * step, 1e-6 * p.x.abs(), 1e-10 * p.x.abs(), last_digits];
            assert!(distances.iter().any(|d| changes(*d, &mut at)), "{text}: {p:?} is no zero");
        }
        // Level is what is level: beside it the curve is steeper, and where it is as steep it is not.
        let steepness = |x: f64| slope.near(x, 0.0, &mut Vec::new());
        let beside = [-1e-3, 1e-3].map(|d| steepness(p.x + d * step));
        // The formula of the slope may have no value at the place itself, as that of x|x| at 0, and the
        // curve may be much flatter on one side than on the other.
        let nearly =
            || [1e-6, -1e-6].map(|d| steepness(p.x + d * step)).into_iter().filter(|near| !near.is_gone()).min_by(|a, b| a.most().total_cmp(&b.most()));
        let here = Some(steepness(p.x)).filter(|near| !near.is_gone()).or_else(nearly).unwrap_or(super::near::Near::UNKNOWN);
        if p.kinds & SADDLE != 0 {
            assert!(p.kinds & BEND != 0 && beside.iter().all(|near| near.is_gone() || here.v.abs() <= near.most()), "{text}: {p:?} is no saddle, {here:?}");
        } else if p.kinds & BEND != 0 && steepness(p.x).is_known() && beside.iter().all(|near| near.is_known()) {
            // Where the formula of the slope has no value nothing is said about it.
            assert!(here.sign() != 0 || beside.iter().any(|near| here.most() > 1e-3 * near.v.abs()), "{text}: {p:?} is a saddle, {here:?}");
        }
    }
}

#[test]
fn random_functions_keep_nothing_back_and_invent_nothing() {
    let mut rng = Rng(0x7061_6765);
    for _ in 0..1500 {
        let middle = f64::from(rng.range(-2.0, 2.0));
        let range = if rng.unit() < 0.5 { (-6.0, 6.0) } else { (middle - 6.0, middle + 6.0) };
        let steps = rng.range(256.0, 700.0) as usize;
        compare_with_grid(&random_term(&mut rng, 3), range, steps);
    }
    for term in AWKWARD.iter().chain(&LARGE) {
        for steps in [256, 401, 600] {
            compare_with_grid(term, (-6.0, 6.0), steps);
            compare_with_grid(term, (-70.0, 70.0), steps);
            compare_with_grid(term, (-5.18, 7.31), steps);
        }
    }
}

#[test]
fn no_term_takes_longer_than_the_limit() {
    // As long as a term may be, and as restless.
    let long = format!("sin(1/x){}", "+sin(1/(x-0,1))*e^(sin(x))".repeat(18));
    let nested = (0..60).fold("x".to_string(), |inner, i| if i % 2 == 0 { format!("sin({inner}*7)") } else { format!("({inner}+x)") });
    for term in [long.as_str(), nested.as_str(), "sin(1/x)*sin(1/(x-1))*sin(1/(x+1))", "tan(tan(x))", "sin(e^(e^(x)))", "sin(1/sin(1/x))"] {
        let others = [term; MOST_OTHERS];
        let begin = Instant::now();
        let found = places(term, &others, -5.0, 5.0, 4096);
        // With optimisations it is a tenth of this; the machine may be busy.
        assert!(begin.elapsed().as_secs_f64() < 5.0, "{term}: {:?}", begin.elapsed());
        assert!(found.is_none_or(|found| found.places.iter().all(|p| p.x.is_finite() && p.y.is_finite())), "{term}");
    }
}

/// How the app writes a number.
fn say(number: Written, sign: bool) -> String {
    let about = if number.about && sign { "≈ " } else { "" };
    match number.twelfths {
        0 => format!("{about}{:.*}", number.decimals as usize, number.value).replace('.', ",").replace('-', "−"),
        n => format!("{about}{n}π/12"),
    }
}

#[test]
fn running_numbers_belong_together() {
    let said = |term: &str, x: f64, dx: i32, dy: i32, dp: f64| {
        let pair = running(&Term::parse(term).expect("a term"), x, dx, dy, dp);
        pair.map_or("stays".to_string(), |[x, y]| format!("{} | {}", say(x, true), say(y, true)))
    };
    for (term, x, (dx, dy, dp), text) in [
        ("x^(3)-3x", 1.0, (2, 2, 48.0), "1,00 | −2,00"),
        ("0,3x", 1.0, (2, 2, 48.0), "1,00 | 0,30"),
        ("5", 1.23, (2, 2, 48.0), "1,23 | 5,00"),
        // Not 0, although two decimals would say so.
        ("e^(-x^(2))", 2.5, (2, 2, 48.0), "2,50 | 0,002"),
        ("e^(-x^(2))", 5.0, (2, 2, 48.0), "5,00 | ≈ 0,0000"),
        ("sin(x)^(2)+cos(x)^(2)-1", 1.0, (2, 2, 48.0), "1,00 | 0,00"),
        ("x^(2)", 0.0, (2, 2, 48.0), "0,00 | 0,00"),
        // 0.00 has no value, 0.003 has one.
        ("ln(x)", 0.003, (2, 2, 24.0), "0,003 | −5,81"),
        ("1/x", 0.0001, (2, 2, 48.0), "0,0001 | 10000,00"),
        ("1/x", 0.0, (2, 2, 48.0), "stays"),
        ("sqrt(x)", -0.3, (2, 2, 48.0), "stays"),
        ("(x^(2)-1)/(x-1)", 1.0, (2, 2, 48.0), "stays"),
        // Rounded to 1 there is no value.
        ("(x^(2)-1)/(x-1)", 1.004, (2, 2, 48.0), "1,004 | 2,00"),
        // So steep that two decimals of x are somewhere else.
        ("100x", 0.004, (2, 0, 1.0), "0,00 | 0"),
        ("100x", 0.004, (2, 0, 48.0), "0,004 | 0,4"),
        ("x", f64::NAN, (2, 2, 48.0), "stays"),
    ] {
        assert_eq!(said(term, x, dx, dy, dp), text, "{term} at {x}");
    }
}

#[test]
fn running_numbers_are_never_wrong() {
    let mut rng = Rng(0x776f_7264);
    for _ in 0..4000 {
        let text = random_term(&mut rng, 3);
        let term = Term::parse(&text).expect("a term");
        let mut f = term.evaluator();
        for _ in 0..8 {
            let x = f64::from(rng.range(-6.0, 6.0));
            let (dx, dy) = ((rng.unit() * 3.0) as i32, (rng.unit() * 3.0) as i32);
            let Some([a, b]) = running(&term, x, dx, dy, 48.0) else {
                continue;
            };
            let near = term.near(a.value, 0.0, &mut Vec::new());
            let truth = f.at(a.value);
            if !truth.is_finite() {
                // The end of a root or an arcsine, where rounding decides whether there is one.
                assert!(near.is_known() && near.e > 0.0, "{text} at {x}: {a:?} has no value");
                continue;
            }
            assert!((a.value - x).abs() <= 0.5000001 * 10f64.powi(-dx) && a.decimals >= dx && a.decimals <= 4, "{text} at {x}: {a:?}");
            let shown = 0.5000001 * 10f64.powi(-b.decimals) + 1e-9 * truth.abs() + near.e;
            assert!((b.value - truth).abs() <= shown, "{text} at {x}: {b:?} is {truth}");
            assert!(b.value != 0.0 || b.about || near.may_be_zero(), "{text} at {x}: {b:?} is {truth}");
        }
    }
}

#[test]
fn a_caught_place_says_whether_it_is_rounded() {
    let said = |term: &str, others: &[&str], pi: bool| {
        let one = |p: &Place| at_place(p, 2, 2, pi).map(|number| say(number, true)).join(" | ");
        let all = DOTS.map(|dots| find(term, others, 5.18, dots).places.iter().filter(|p| p.kinds != Y_AXIS).map(one).collect::<Vec<_>>().join("; "));
        assert!(all.iter().all(|said| *said == all[0]), "{term}: {all:?}");
        all[0].clone()
    };
    for (term, others, pi, text) in [
        ("x^(2)-4", vec![], false, "−2 | 0; 0 | −4; 2 | 0"),
        ("x^(2)-3", vec![], false, "≈ −1,73 | 0; 0 | −3; ≈ 1,73 | 0"),
        // Three decimals are said as they are, four are not.
        ("x-1,125", vec![], false, "1,125 | 0"),
        ("x-1,0625", vec![], false, "≈ 1,06 | 0"),
        ("x^(2)-0,0001", vec![], false, "−0,01 | 0; 0 | −0,0001; 0,01 | 0"),
        ("(x-1)^(2)+0,00000001", vec![], false, "1 | ≈ 0,0000"),
        ("2sin(2x)-2", vec![], true, "-9π/12 | 0; -6π/12 | −2; -3π/12 | −4; 0 | −2; 3π/12 | 0; 6π/12 | −2; 9π/12 | −4"),
        ("x^(2)-3", vec!["0,5x+1"], false, "≈ −1,77 | ≈ 0,12; ≈ −1,73 | 0; 0 | −3; ≈ 1,73 | 0; ≈ 2,27 | ≈ 2,13"),
    ] {
        let said = said(term, &others, pi);
        if term.starts_with("2sin") {
            assert!(said.contains("−2") && said.contains("3π/12 | 0") && said.contains("-3π/12 | −4") && !said.contains('≈'), "{term}: {said}");
        } else {
            assert_eq!(said, text, "{term}");
        }
    }
}

const SCREEN: View = View { left: -5.2, right: 5.2, low: -4.2, high: 4.2, scale_x: 48.0, scale_y: 48.0 };

fn finger_on(term: &str) -> Finger {
    Finger::new(Term::parse(term).unwrap_or_else(|e| panic!("{term}: {e:?}")))
}

/// How near the curve comes to `finger` on the way from `x`, in steps of a fiftieth of a dp.
fn nearest_by_hand(term: &Term, view: &View, x: f64, finger: (f64, f64), way: f64) -> f64 {
    let mut f = term.evaluator();
    let length = |a: (f64, f64), b: (f64, f64)| ((a.0 - b.0) * view.scale_x).hypot((a.1 - b.1) * view.scale_y);
    let mut best = f64::INFINITY;
    for side in [-1.0, 1.0] {
        let (mut at, mut gone) = ((x, f.at(x)), 0.0);
        let longest = 0.02 / view.scale_x;
        let mut dx = longest;
        best = best.min(length(at, finger));
        while gone < way {
            let to = at.0 + side * dx;
            if to < view.left || to > view.right {
                break;
            }
            let next = (to, f.at(to));
            let step = length(at, next);
            if !next.1.is_finite() || step > 0.05 {
                dx *= 0.5;
                if dx < 1e-9 {
                    break;
                }
                continue;
            }
            if next.1 < view.low || next.1 > view.high {
                break;
            }
            gone += step;
            at = next;
            best = best.min(length(at, finger));
            dx = (dx * if step < 0.015 { 1.6 } else { 1.0 }).min(longest);
        }
    }
    best
}

/// What `f` returns, and the milliseconds it takes when nothing else holds it up: the least of some
/// runs that all do the same.
fn least_time<T>(mut f: impl FnMut() -> T) -> (T, f64) {
    let mut run = || {
        let begin = Instant::now();
        let result = f();
        (result, begin.elapsed().as_secs_f64() * 1e3)
    };
    let first = run();
    let least = (0..4).map(|_| run().1).fold(first.1, f64::min);
    (first.0, least)
}

/// Lets a finger wander about the curve; the worst times when it comes down and when it moves, in
/// milliseconds.
fn wander(text: &str, view: &View, rng: &mut Rng) -> Option<(f64, f64)> {
    let term = Term::parse(text).expect("a term");
    let mut f = term.evaluator();
    let grid = (0..4000).map(|i| view.left + (view.right - view.left) * (f64::from(i) + 0.31) / 4000.0);
    let seen: Vec<(f64, f64)> = grid.map(|x| (x, f.at(x))).filter(|p| p.1 >= view.low && p.1 <= view.high).collect();
    if seen.len() < 20 {
        return None;
    }
    let length = |a: (f64, f64), b: (f64, f64)| ((a.0 - b.0) * view.scale_x).hypot((a.1 - b.1) * view.scale_y);
    let mut finger = Finger::new(term.clone());
    let (mut down, mut most) = (0.0f64, 0.0f64);
    for _ in 0..2 {
        let start = seen[(rng.unit() * seen.len() as f32) as usize % seen.len()];
        let mut p = (start.0 + f64::from(rng.range(-8.0, 8.0)) / view.scale_x, start.1 + f64::from(rng.range(-8.0, 8.0)) / view.scale_y);
        let (found, time) = least_time(|| finger.at(view, p, None));
        let mut found = found.unwrap_or_else(|| panic!("{text}: nothing near {p:?}"));
        down = down.max(time);
        let truth = seen.iter().map(|q| length(*q, p)).fold(f64::INFINITY, f64::min);
        assert!(found.distance <= truth + 0.05, "{text}: coming down at {p:?} it is {found:?}, not {truth}");
        let mut direction = rng.range(0.0, std::f32::consts::TAU);
        for _ in 0..20 {
            direction += rng.range(-0.6, 0.6);
            let way = f64::from(rng.range(1.0, 15.0));
            let to = |at: f64, by: f32, scale: f64, low: f64, high: f64| (at + f64::from(by) * way / scale).clamp(low, high);
            p = (to(p.0, direction.cos(), view.scale_x, view.left, view.right), to(p.1, direction.sin(), view.scale_y, view.low, view.high));
            let (next, time) = least_time(|| finger.at(view, p, Some((found.x, way))));
            let next = next.unwrap_or_else(|| panic!("{text}: lost from {found:?}"));
            most = most.max(time);
            let truth = nearest_by_hand(&term, view, found.x, p, 22.0 + way);
            assert!(next.distance <= truth + 0.05, "{text}: from {} to {p:?} it is {next:?}, not {truth}", found.x);
            assert!((f.at(next.x) - next.y).abs() < 1e-9 && (length((next.x, next.y), p) - next.distance).abs() < 1e-9, "{text}: {next:?}");
            // It has not jumped over a pole: what lies between is on the curve all the way.
            found = next;
        }
    }
    Some((down, most))
}

#[test]
fn a_finger_finds_the_nearest_point() {
    let mut rng = Rng(0x6669_6e67);
    let mut curves = 0;
    for (i, line) in lines(PLACES).enumerate() {
        if i % 5 == 0 {
            let scale = [24.0, 48.0, 120.0][i / 5 % 3];
            curves += usize::from(wander(line[0], &View { scale_x: scale, scale_y: scale, ..SCREEN }, &mut rng).is_some());
        }
    }
    assert!(curves > 200, "{curves}");
}

#[test]
fn a_finger_stays_on_its_branch() {
    // From the right branch of 1/x to the far left, a few dp at a time and in one go.
    for step in [6.0, 60.0, 600.0] {
        let mut finger = finger_on("1/x");
        let mut found = finger.at(&SCREEN, (2.0, 0.6), None).expect("a point");
        let mut p = (2.0, 0.6);
        while p.0 > -5.0 {
            p.0 -= step / SCREEN.scale_x;
            found = finger.at(&SCREEN, p, Some((found.x, step))).expect("a point");
            assert!(found.x > 0.0, "at {p:?} it is on the other branch: {found:?}");
        }
    }
    // It runs over a hole, and never stops in one.
    let mut finger = finger_on("(x^(2)-1)/(x-1)");
    let mut x = 0.0;
    for i in 0..=100 {
        let p = f64::from(i) * 0.02;
        let found = finger.at(&SCREEN, (p, p + 1.0), Some((x, 1.4))).expect("a point");
        assert!((found.x - p).abs() < 1e-3 && found.y.is_finite(), "{p}: {found:?}");
        x = found.x;
    }
    // The edge of the axes ends the way.
    let found = finger_on("e^(x)").at(&SCREEN, (5.0, 4.0), None).expect("a point");
    assert!(found.y <= SCREEN.high && found.x < 1.5, "{found:?}");
    // A curve that is far too long to be followed is right at least where the finger is.
    let found = finger_on("sin(1000x)").at(&SCREEN, (3.3, 0.5), None).expect("a point");
    assert!(found.distance < 0.5, "{found:?}");
    // A steep line that is on the axes for less than a dot.
    let found = finger_on("5000(x-1,2345)").at(&SCREEN, (1.0, 0.5), None).expect("a point");
    assert!((found.x - 1.2346).abs() < 1e-3, "{found:?}");
}

#[test]
fn a_finger_beside_everything_finds_nothing() {
    assert_eq!(finger_on("x^(2)+10").at(&SCREEN, (0.0, 0.0), None), None);
    assert_eq!(finger_on("sqrt(-1-x^(2))").at(&SCREEN, (0.0, 0.0), None), None);
    assert_eq!(finger_on("sqrt(x)").at(&SCREEN, (0.0, 0.0), Some((-1.0, 3.0))), None);
    assert_eq!(finger_on("x").at(&SCREEN, (f64::NAN, 0.0), None), None);
    for view in [View { left: 5.2, ..SCREEN }, View { high: f64::NAN, ..SCREEN }, View { scale_x: 0.0, ..SCREEN }, View { scale_y: f64::INFINITY, ..SCREEN }] {
        assert_eq!(finger_on("x").at(&view, (0.0, 0.0), None), None, "{view:?}");
    }
    // The way of the finger may be nonsense.
    for way in [f64::NAN, -1.0, f64::INFINITY, 1e300] {
        assert!(finger_on("x").at(&SCREEN, (1.0, 1.0), Some((0.9, way))).is_some(), "{way}");
    }
}

#[test]
fn a_look_ends_whatever_the_term_is() {
    let mut rng = Rng(5);
    let long = format!("sin(1/x){}", "+sin(1/(x-0,1))*e^(sin(x))".repeat(18));
    for term in AWKWARD.iter().chain(&LARGE).copied().chain([long.as_str(), "sin(100000x)", "4tan(1000x)"]) {
        let mut finger = finger_on(term);
        for _ in 0..4 {
            let p = (f64::from(rng.range(-5.0, 5.0)), f64::from(rng.range(-4.0, 4.0)));
            let begin = Instant::now();
            let mut found = finger.at(&SCREEN, p, None);
            for _ in 0..10 {
                found = found.and_then(|found| finger.at(&SCREEN, p, Some((found.x, 10.0))));
                assert!(found.is_none_or(|found| found.x.is_finite() && found.y.is_finite()), "{term}: {found:?}");
            }
            assert!(begin.elapsed().as_secs_f64() < 4.0, "{term}: {:?}", begin.elapsed());
        }
    }
}

const X: Axis = Axis { from: -5, to: 5, unit: 1.0 };
const Y: Axis = Axis { from: -4, to: 4, unit: 1.0 };

#[test]
fn axes_fit_what_is_on_them() {
    let fitted = |terms: &[&str]| fit(terms, X, Y).unwrap_or_else(|| panic!("{terms:?}"));
    // Everything is on them already.
    for term in ["x^(2)", "x^(3)-3x", "e^(x)", "sin(x)", "2x+1", "ln(x)", "1/x", "0", "3", "x^(2)-3"] {
        assert_eq!(fitted(&[term]), (X, Y), "{term}");
    }
    for terms in LARGE.iter().map(|term| vec![*term]).chain([vec!["x^(2)", "2x+15"], vec!["x-120", "-x+80"], vec!["x^(3)-3x", "20x"]]) {
        let (x, y) = fitted(&terms);
        assert_eq!((x.to - x.from, y.to - y.from), (10, 8), "the size on the paper stays: {terms:?}");
        assert!(x.from <= 0 && x.to >= 0 && y.from <= 0 && y.to >= 0, "{terms:?}: {x:?} {y:?}");
        // Some of the curve can be seen.
        let term = Term::parse(terms[0]).expect("a term");
        let mut f = term.evaluator();
        let at = |axis: &Axis, tick: f64| (f64::from(axis.from) + tick) * axis.unit;
        let seen = (0..1000).filter(|i| (at(&y, 0.0)..=at(&y, 8.0)).contains(&f.at(at(&x, f64::from(*i) * 0.01 + 0.003)))).count();
        assert!(seen > 100, "{terms:?}: {seen} of 1000 on {x:?} {y:?}");
    }
    let (x, y) = fitted(&["4000x*e^(-0,4x)"]);
    assert!(x.unit * f64::from(x.to) >= 5.0 && y.unit * f64::from(y.to) >= 3678.8, "{x:?} {y:?}");
    let (x, _) = fitted(&["x^(2)", "2x+15"]);
    assert!(x.unit * f64::from(x.from) <= -3.0 && x.unit * f64::from(x.to) >= 5.0, "{x:?}");
    // Nothing to be seen, and nothing that can be read.
    assert_eq!(fit(&["sqrt(-x^(2)-1)"], X, Y), None);
    assert_eq!(fit(&["x+", ""], X, Y), None);
    assert_eq!(fit(&[], X, Y), None);
}

#[test]
fn fitting_twice_changes_nothing_more() {
    let starts = [(-5, 5, -4, 4), (-4, 4, -3, 3), (-3, 3, -2, 2), (0, 10, 0, 8), (-2, 8, -1, 7)];
    let school = lines(PLACES).step_by(40).map(|line| vec![line[0]]);
    let pairs = lines(CROSSINGS).step_by(12).map(|line| line[..2].to_vec());
    for (i, terms) in LARGE.iter().map(|term| vec![*term]).chain(school).chain(pairs).enumerate() {
        let (a, b, c, d) = starts[i % starts.len()];
        let axis = |from, to| Axis { from, to, unit: 1.0 };
        let Some(once) = fit(&terms, axis(a, b), axis(c, d)) else {
            continue;
        };
        assert_eq!(fit(&terms, once.0, once.1), Some(once), "{terms:?}");
    }
}

#[test]
fn an_axis_is_checked() {
    assert_eq!(Axis::from_array([-5.0, 5.0, 0.5]), Some(Axis { unit: 0.5, ..X }));
    for bad in [
        [1.0, 5.0, 1.0],
        [-5.0, -1.0, 1.0],
        [0.0, 0.0, 1.0],
        [-5.5, 5.0, 1.0],
        [-5.0, 5.0, 0.0],
        [-5.0, 5.0, f64::NAN],
        [-2000.0, 5.0, 1.0],
        [f64::NAN, 5.0, 1.0],
    ] {
        assert_eq!(Axis::from_array(bad), None, "{bad:?}");
    }
    assert_eq!(Axis::from_array(X.to_array()), Some(X));
}

#[test]
#[ignore = "benchmark: cargo test -p bn-core --release -- --ignored --nocapture bench_explore"]
fn bench_explore() {
    let mut rng = Rng(9);
    let (mut all, mut most) = (0.0, (0.0, ""));
    let mut count = 0;
    let terms: Vec<&str> = lines(PLACES).map(|line| line[0]).chain(AWKWARD).chain(LARGE).collect();
    for term in &terms {
        let begin = Instant::now();
        let _ = places(term, &[], -8.0, 8.0, 1600);
        let time = begin.elapsed().as_secs_f64() * 1e3;
        all += time;
        count += 1;
        if time > most.0 {
            most = (time, term);
        }
    }
    println!("places: {:.2} ms on average, {:.2} ms for {}", all / f64::from(count), most.0, most.1);
    let mut most = (0.0f64, 0.0f64, "");
    for term in &terms {
        // The slow reference does not get along with these.
        let is_mad = ["1000", "e^(x))", "1/x)"].iter().any(|part| term.contains(part));
        if let Some((down, moves)) = (!is_mad).then(|| wander(term, &SCREEN, &mut rng)).flatten() {
            most.0 = most.0.max(down);
            if moves > most.1 {
                (most.1, most.2) = (moves, term);
            }
        }
    }
    println!("nearest: {:.3} ms coming down, {:.3} ms moving ({})", most.0, most.1, most.2);
    let mut most = (0.0, "");
    for term in &LARGE {
        let begin = Instant::now();
        let _ = fit(&[term], X, Y);
        let time = begin.elapsed().as_secs_f64() * 1e3;
        if time > most.0 {
            most = (time, term);
        }
    }
    println!("fit: {:.1} ms for {}", most.0, most.1);
    let term = Term::parse("4000x*e^(-0,4x)").expect("a term");
    let begin = Instant::now();
    for i in 0..10_000 {
        let _ = std::hint::black_box(running(&term, f64::from(i) * 1e-3, 2, 2, 48.0));
    }
    println!("running: {:.2} us", begin.elapsed().as_secs_f64() * 1e2);
}
