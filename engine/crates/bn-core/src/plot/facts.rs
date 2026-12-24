//! What is said about a function in words and numbers, beside its graph: the equation of a
//! tangent and the heights the graph reaches (`NativeEngine.plotTangent`, `plotReach`).

use super::expr::Term;

/// Number of evenly spaced places at which [`reach`] looks.
const PLACES: usize = 512;
/// The share of the values that lies below the third and above the fourth result of [`reach`].
const TAIL: f64 = 0.05;

/// Slope and intercept of the tangent to `term` at `x`. `None` where there is none, and for a term
/// that cannot be read.
pub fn tangent(term: &str, x: f64) -> Option<[f64; 2]> {
    let term = Term::parse(term).ok()?;
    let (height, slope) = (term.evaluator().at(x), term.derivative().evaluator().at(x));
    let line = [slope, height - slope * x];
    (x.is_finite() && height.is_finite() && line.iter().all(|v| v.is_finite())).then_some(line)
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
