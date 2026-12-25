//! What is said about a function in words and numbers, beside its graph: the equation of a
//! tangent, the heights the graph reaches, and whether it has gaps (`NativeEngine.plotTangent`,
//! `plotReach`, `plotIsEverywhere`).

use super::expr::{Function, Op, Term};

/// Number of evenly spaced places at which [`reach`] looks.
const PLACES: usize = 512;
/// The share of the values that lies below the third and above the fourth result of [`reach`].
const TAIL: f64 = 0.05;

/// Slope and intercept of the tangent to `term` at `x`. `None` where there is none, and for a term
/// that cannot be read.
pub fn tangent(term: &str, x: f64) -> Option<[f64; 2]> {
    let (height, slope) = Term::parse(term).ok()?.height_and_slope(x)?;
    let line = [slope, height - slope * x];
    line.iter().all(|v| v.is_finite()).then_some(line)
}

/// The smallest and the largest value of `term` between `from` and `to`, and the values that 5 %
/// and 95 % of all values stay below. `None` when there is no value, for an empty range and for a
/// term that cannot be read.
pub fn reach(term: &str, from: f64, to: f64) -> Option<[f64; 4]> {
    let term = Term::parse(term).ok()?;
    if !(from < to && (to - from).is_finite()) {
        return None;
    }
    let mut function = term.evaluator();
    let last = (PLACES - 1) as f64;
    let mut values: Vec<f64> = (0..PLACES).map(|i| function.at(from + (to - from) * (i as f64 / last))).filter(|v| v.is_finite()).collect();
    values.sort_by(f64::total_cmp);
    let end = values.len().checked_sub(1)?;
    let below = |share: f64| values[(share * end as f64).round() as usize];
    Some([values[0], values[end], below(TAIL), below(1.0 - TAIL)])
}

/// True when `term` has a value for every x, as far as one can tell from how it is written: x is
/// in no root, logarithm, tangent, arcsine, arccosine and divisor, not below a negative or broken
/// exponent, and in an exponent only over a positive number. False for a term that cannot be read.
pub fn is_everywhere(term: &str) -> bool {
    let Ok(term) = Term::parse(term) else { return false };
    let (steps, _) = term.steps();
    let constant = |at: usize| match steps[at] {
        Op::Const(value) | Op::Letter(_, value) => Some(value),
        _ => None,
    };
    // What depends on no x has been worked out already, so every other step has one.
    steps.iter().all(|step| match *step {
        Op::Const(value) | Op::Letter(_, value) => value.is_finite(),
        Op::X | Op::Neg(_) | Op::Add(..) | Op::Sub(..) | Op::Mul(..) => true,
        Op::Div(_, divisor) => constant(divisor).is_some_and(|v| v != 0.0),
        Op::Pow(base, exponent) => match constant(exponent) {
            Some(v) => v >= 0.0 && v.fract() == 0.0,
            None => constant(base).is_some_and(|v| v > 0.0),
        },
        Op::Call(function, _) => {
            !matches!(function, Function::Sqrt | Function::Ln | Function::Tan | Function::Asin | Function::Acos)
        }
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[track_caller]
    fn assert_near(got: Option<[f64; 2]>, expected: [f64; 2]) {
        let got = got.expect("a tangent");
        assert!(got.iter().zip(expected).all(|(a, b)| (a - b).abs() < 1e-12), "{got:?}, expected {expected:?}");
    }

    #[test]
    fn tangents_have_slope_and_intercept() {
        assert_eq!(tangent("x^(2)-3", 1.0), Some([2.0, -4.0]));
        assert_near(tangent("sin(x)", 0.0), [1.0, 0.0]);
        assert_near(tangent("0,5x+1", -7.5), [0.5, 1.0]);
        assert_near(tangent("e^(x)", 1.0), [std::f64::consts::E, 0.0]);
        for (term, x) in [("abs(x)", 0.0), ("sqrt(x)", 0.0), ("ln(x)", -1.0), ("1/x", 0.0), ("x^(2)", f64::NAN), ("x^(2)", f64::INFINITY), ("x+", 1.0), ("", 1.0)] {
            assert_eq!(tangent(term, x), None, "{term} at {x}");
        }
    }

    #[test]
    fn a_corner_that_is_none_has_a_tangent() {
        for (term, x, line) in [
            ("x*abs(x)", 0.0, [0.0, 0.0]),
            ("abs(x)^(3)", 0.0, [0.0, 0.0]),
            ("sqrt(x^(4))", 0.0, [0.0, 0.0]),
            ("sin(x)abs(x)+3", 0.0, [0.0, 3.0]),
            ("x+(x-2)*abs(x-2)", 2.0, [1.0, 0.0]),
        ] {
            let got = tangent(term, x).unwrap_or_else(|| panic!("{term} at {x}"));
            assert!(got.iter().zip(line).all(|(a, b)| (a - b).abs() < 1e-8), "{term} at {x}: {got:?}");
        }
        for (term, x) in [
            ("abs(x)", 0.0),
            ("abs(sin(x))", 0.0),
            ("0,001abs(x)", 0.0),
            ("sqrt(x^(2))", 0.0),
            ("cbrt(x)", 0.0),
            ("sqrt(abs(x))", 0.0),
            ("sqrt(x)", 0.0),
            ("sqrt(x)*x", 0.0),
            ("x/abs(x)", 0.0),
            ("arcsin(x)", 1.0),
        ] {
            assert_eq!(tangent(term, x), None, "{term} at {x}");
        }
    }

    #[test]
    fn functions_with_gaps_are_told_apart() {
        let whole = [
            "7", "x", "x^(2)-3", "0,5x+1", "3sin(2x)-cos(x)", "e^(-x^(2))", "2^(x)", "x^(3)/4", "x/(1+1)", "abs(x)", "sqrt(2)x", "ln(2)*x", "cbrt(x)", "arctan(x)",
            "x^(0)", "(1-0.250)*(x)+0.250*(x^(2)-3)", "tan(1)x",
        ];
        for term in whole {
            assert!(is_everywhere(term), "{term}");
        }
        let gaps = [
            "sqrt(x)", "ln(x)", "lg(x)", "tan(x)", "1/x", "1/(x^(2)+1)", "x^(-1)", "x^(0,5)", "x^(x)", "(-2)^(x)", "0^(x)", "x/0", "1/0", "arcsin(x)", "arccos(x/9)",
            "sin(1/x)", "(1-0.250)*(x)+0.250*(ln(x))", "x+", "",
        ];
        for term in gaps {
            assert!(!is_everywhere(term), "{term}");
        }
    }

    #[test]
    fn reach_tells_extremes_and_where_most_values_are() {
        // Half a place more or less.
        let near = |got: Option<[f64; 4]>, expected: [f64; 4]| {
            let got = got.expect("values");
            assert!(got.iter().zip(expected).all(|(a, b)| (a - b).abs() < 0.1), "{got:?}, expected {expected:?}");
        };
        near(reach("2x+1", -5.0, 5.0), [-9.0, 11.0, -8.0, 10.0]);
        near(reach("7", -5.0, 5.0), [7.0; 4]);
        near(reach("sqrt(x)", -4.0, 4.0), [0.0, 2.0, 0.2f64.sqrt(), 3.8f64.sqrt()]);
        // A pole does not hide where the rest of the graph is.
        let pole = reach("1/x", -5.0, 5.0).expect("values");
        assert!(pole[0] < -100.0 && pole[1] > 100.0 && pole[2] > -5.0 && pole[3] < 5.0, "{pole:?}");
        for (term, from, to) in [("ln(x)", -5.0, -1.0), ("1/0", 0.0, 1.0), ("x", 1.0, 1.0), ("x", f64::NAN, 1.0), ("x", -f64::MAX, f64::MAX), ("x+", 0.0, 1.0)] {
            assert_eq!(reach(term, from, to), None, "{term} from {from} to {to}");
        }
    }
}
