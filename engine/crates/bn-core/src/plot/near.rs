//! Numbers with a bound for what rounding has done to them.
//!
//! The program that looks for the places of a function must not invent any: `(x+1)²` and
//! `x²+2x+1` differ by rounding errors that change their sign hundreds of times. So every value
//! carries the most it can be off, worked out along with it. A sign counts only when the value is
//! larger than that, and a function runs through a place only when the bound for a little piece
//! around it is finite: where it has no value (a pole, a jump, a hole) it divides by something that
//! may be 0.

use super::expr::{Function, Op};

/// Half the distance of two neighbouring doubles, compared to their size.
const U: f64 = f64::EPSILON / 2.0;
/// More than what may be lost when a result is too small for a double.
const TINY: f64 = 1e-300;
/// Results below this may have lost digits that way.
const SMALL: f64 = 1e-290;
/// What counts as infinite is at least so large.
const HUGE: f64 = 1e300;
/// Largest whole exponent that is treated as repeated multiplication.
const LARGEST_POWER: f64 = 1e6;

/// A number, and how far off it may be.
#[derive(Clone, Copy, Debug, PartialEq)]
pub(super) struct Near {
    /// NaN: certainly no value. Infinite: too large for a double, but with this sign.
    pub v: f64,
    /// Infinite: may be anything, or have no value.
    pub e: f64,
}

impl Near {
    /// There is certainly no value.
    pub const GONE: Near = Near { v: f64::NAN, e: 0.0 };
    /// Nothing can be said.
    pub const UNKNOWN: Near = Near { v: 0.0, e: f64::INFINITY };

    fn exact(v: f64) -> Near {
        Near { v, e: 0.0 }
    }

    pub fn is_gone(self) -> bool {
        self.v.is_nan()
    }

    /// Whether there is a finite value. For a little piece of the axis: all over it, except that a root
    /// or an arcsine may end there.
    pub fn is_known(self) -> bool {
        self.v.is_finite() && self.e.is_finite()
    }

    /// -1 or 1 when that is certain, 0 otherwise.
    pub fn sign(self) -> i32 {
        if self.v.abs() > self.e {
            i32::from(self.v > 0.0) - i32::from(self.v < 0.0)
        } else {
            0
        }
    }

    /// Whether the value is 0 as far as anybody can tell.
    pub fn may_be_zero(self) -> bool {
        self.v.abs() <= self.e
    }

    pub fn minus(self, other: Near) -> Near {
        if self.is_gone() || other.is_gone() {
            return Near::GONE;
        }
        sum(self, Near { v: -other.v, ..other })
    }

    /// The largest amount the value can have.
    pub fn most(self) -> f64 {
        self.v.abs() + self.e
    }

    /// This result came from something that is not 0, but may be too small to tell.
    fn unless_too_small(self, is_zero: bool) -> Near {
        if self.v == 0.0 && !is_zero {
            Near { e: self.e + TINY, ..self }
        } else {
            self
        }
    }
}

/// The result `v` of numbers that let it be off by `e`, after one more rounding.
fn rounded(v: f64, e: f64) -> Near {
    if v.is_nan() || e.is_nan() {
        return Near::UNKNOWN;
    }
    if v.is_infinite() {
        // Around it there may be numbers that are not so large at all.
        return if e <= f64::MAX / 2.0 { Near::exact(v) } else { Near::UNKNOWN };
    }
    let lost = if v != 0.0 && v.abs() < SMALL { TINY } else { 0.0 };
    Near { v, e: e + 2.0 * U * v.abs() + lost }
}

fn sum(a: Near, b: Near) -> Near {
    let is_drowned = |small: Near| small.most() < HUGE / 1e10;
    if a.v.is_infinite() && b.v != a.v && !is_drowned(b) || b.v.is_infinite() && a.v != b.v && !is_drowned(a) {
        return Near::UNKNOWN;
    }
    rounded(a.v + b.v, a.e + b.e)
}

fn divide(a: Near, b: Near) -> Near {
    if b == Near::exact(0.0) {
        return Near::GONE;
    }
    if b.may_be_zero() {
        return Near::UNKNOWN;
    }
    if b.v.is_infinite() {
        return if a.v.is_finite() { Near { v: 0.0, e: a.most() / HUGE + TINY } } else { Near::UNKNOWN };
    }
    let v = a.v / b.v;
    rounded(v, (a.e + v.abs() * b.e) / (b.v.abs() - b.e)).unless_too_small(a.v == 0.0)
}

fn multiply(a: Near, b: Near) -> Near {
    if a.v.is_infinite() || b.v.is_infinite() {
        // Halves of something that large may be small enough again.
        let grows = |a: Near| a.v.abs() - a.e >= 1.0;
        return if grows(a) && grows(b) { Near::exact(a.v * b.v) } else { Near::UNKNOWN };
    }
    let v = a.v * b.v;
    // 0 times something that may have no value is not known either: this is NaN then.
    rounded(v, a.v.abs() * b.e + b.v.abs() * a.e + a.e * b.e).unless_too_small(a.v == 0.0 || b.v == 0.0)
}

fn power(a: Near, b: Near) -> Near {
    let p = b.v;
    if p.fract() == 0.0 && b.e == 0.0 && p.abs() < LARGEST_POWER {
        if p < 0.0 {
            return divide(Near::exact(1.0), power(a, Near::exact(-p)));
        }
        if p == 0.0 {
            return Near::exact(1.0);
        }
        let v = a.v.powf(p);
        // The library is right to a few units in the last place, whatever the exponent.
        let own = 4.0 * U * v.abs().min(f64::MAX);
        let e = if a.e == 0.0 { own } else { p * a.most().powf(p - 1.0) * a.e + own };
        return rounded(v, e).unless_too_small(a.v == 0.0);
    }
    if a.v + a.e < 0.0 {
        return Near::GONE;
    }
    if a == Near::exact(0.0) {
        return if p > b.e { Near::exact(0.0) } else { Near::GONE };
    }
    if a.v <= a.e {
        // The end of a root: whatever it is, it lies between 0 and this.
        let most = a.most().powf(p + b.e).max(a.most().powf(p - b.e));
        return if p > b.e { rounded(a.v.max(0.0).powf(p), most) } else { Near::UNKNOWN };
    }
    let v = a.v.powf(p);
    let off = (p.abs() + b.e) * a.e / (a.v - a.e) + a.v.ln().abs() * b.e;
    raised(v, a.v.ln() * p, off, 4.0 * U)
}

/// The result `v` of e^`exponent`, when that may be off by `off` and the result by its share `own`.
fn raised(v: f64, exponent: f64, off: f64, own: f64) -> Near {
    if v < SMALL {
        // It has lost its digits, but the largest it can be has not.
        return Near { v, e: (exponent + off).exp() * (1.0 + 1e-9) + TINY };
    }
    rounded(v, v.min(f64::MAX) * (off.exp_m1() + own))
}

fn call_infinite(function: Function, positive: bool) -> Near {
    match (function, positive) {
        (Function::Exp, false) => Near { v: 0.0, e: TINY },
        (Function::Exp, true) | (Function::Cosh | Function::Abs, _) => Near::exact(f64::INFINITY),
        (Function::Sqrt | Function::Ln, false) => Near::GONE,
        (Function::Sin | Function::Cos, _) => Near { v: 0.0, e: 1.0 },
        _ => Near::UNKNOWN,
    }
}

fn call(function: Function, a: Near) -> Near {
    let (x, e) = (a.v, a.e);
    if x.is_infinite() {
        return call_infinite(function, x > 0.0);
    }
    let v = function.apply(x);
    match function {
        Function::Sin | Function::Cos => rounded(v, e.min(2.0) + U),
        Function::Tan => {
            let cos = x.cos().abs() - e - U;
            if cos <= 0.0 {
                Near::UNKNOWN
            } else {
                rounded(v, e / (cos * cos))
            }
        }
        Function::Asin | Function::Acos => {
            if x.abs() - e > 1.0 {
                return Near::GONE;
            }
            // Upright at both ends, where it still moves by no more than the root of the way.
            let most = a.most();
            let steepest = if most < 1.0 { e / (1.0 - most * most).sqrt() } else { f64::INFINITY };
            let at_end = 4.0 * (e + (most - 1.0).max(0.0)).sqrt();
            rounded(function.apply(x.clamp(-1.0, 1.0)), steepest.min(at_end))
        }
        Function::Atan | Function::Tanh | Function::Abs => rounded(v, e),
        Function::Sinh | Function::Cosh => rounded(v, a.most().cosh() * e + 2.0 * U * v.abs().min(f64::MAX)),
        Function::Exp => raised(v, x, e, 2.0 * U),
        Function::Ln => {
            if x + e < 0.0 || a == Near::exact(0.0) {
                return Near::GONE;
            }
            if x <= e {
                Near::UNKNOWN
            } else {
                rounded(v, e / (x - e) + U)
            }
        }
        Function::Sqrt => {
            if x + e < 0.0 {
                Near::GONE
            } else if x > e {
                rounded(v, e / (2.0 * (x - e).sqrt()))
            } else {
                rounded(x.max(0.0).sqrt(), a.most().sqrt())
            }
        }
        Function::Cbrt => {
            if x.abs() > 2.0 * e {
                rounded(v, e / (3.0 * (x.abs() - e).cbrt().powi(2)))
            } else {
                rounded(v, 2.0 * a.most().cbrt())
            }
        }
    }
}

/// The result of one operation on numbers that are found by their references.
pub(super) fn apply(op: Op, at: impl Fn(usize) -> Near) -> Near {
    let two = |a: usize, b: usize, f: fn(Near, Near) -> Near| {
        let (a, b) = (at(a), at(b));
        if a.is_gone() || b.is_gone() {
            Near::GONE
        } else if a.e.is_infinite() || b.e.is_infinite() {
            Near::UNKNOWN
        } else {
            f(a, b)
        }
    };
    match op {
        Op::Const(v) | Op::Letter(_, v) => Near::exact(v),
        Op::X => Near::UNKNOWN,
        Op::Neg(a) => {
            let a = at(a);
            Near { v: -a.v, e: a.e }
        }
        Op::Add(a, b) => two(a, b, sum),
        Op::Sub(a, b) => two(a, b, Near::minus),
        Op::Mul(a, b) => two(a, b, multiply),
        Op::Div(a, b) => two(a, b, divide),
        Op::Pow(a, b) => two(a, b, power),
        Op::Call(function, a) => {
            let a = at(a);
            // Not even a sine is between -1 and 1 where it may have no value.
            if a.is_gone() || a.e.is_infinite() {
                a
            } else {
                call(function, a)
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::plot::expr::Term;
    use crate::plot::tests::random_term;
    use crate::testutil::Rng;

    fn near(term: &Term, x: f64, dx: f64) -> Near {
        term.near(x, dx, &mut Vec::new())
    }

    #[test]
    fn every_value_nearby_lies_within_the_bound() {
        let mut rng = Rng(0x6e65_6172);
        let (mut known, mut looked) = (0, 0);
        for _ in 0..4000 {
            let text = random_term(&mut rng, 4);
            let term = Term::parse(&text).unwrap_or_else(|e| panic!("{text}: {e:?}"));
            for term in [&term, &term.derivative()] {
                let mut f = term.evaluator();
                for _ in 0..12 {
                    let x = f64::from(rng.range(-8.0, 8.0));
                    let dx = 10f64.powf(f64::from(rng.range(-14.0, 0.0)));
                    // The places beside it are rounded as well.
                    let near = near(term, x, dx + x.abs() * f64::EPSILON);
                    looked += 1;
                    known += usize::from(near.is_known());
                    for k in -8..=8 {
                        let beside = x + dx * f64::from(k) / 8.0;
                        let v = f.at(beside);
                        if near.is_gone() {
                            // Doubles go on calculating with 1/0 as if it were a number.
                            assert!(
                                !v.is_finite() || super::tests::near(term, beside, 0.0).is_gone(),
                                "{text} at {x} ± {dx}: {v}, but there should be nothing"
                            );
                        } else if near.is_known() && !v.is_finite() {
                            // Only these may end there.
                            let may_end = text.contains("sqrt") || text.contains("arcsin");
                            assert!(may_end || super::tests::near(term, beside, 0.0).is_known(), "{text} at {x} ± {dx}: nothing at {beside}, but {near:?}");
                        } else if near.is_known() {
                            // The value itself is off by rounding, too.
                            let own = super::tests::near(term, beside, 0.0).e;
                            assert!((v - near.v).abs() <= near.e + own, "{text} at {x} ± {dx}: {v}, {near:?}");
                        }
                    }
                }
            }
        }
        assert!(known * 2 > looked, "the bounds must be good for something: {known} of {looked}");
    }

    /// A number as the sum of two doubles, about 30 digits, for sums and products.
    #[derive(Clone, Copy)]
    struct Double(f64, f64);

    impl Double {
        fn sum(a: f64, b: f64) -> Double {
            let s = a + b;
            let t = s - a;
            Double(s, (a - (s - t)) + (b - t))
        }

        fn plus(self, o: Double) -> Double {
            let s = Double::sum(self.0, o.0);
            Double::sum(s.0, s.1 + self.1 + o.1)
        }

        fn times(self, o: Double) -> Double {
            let p = self.0 * o.0;
            Double::sum(p, self.0.mul_add(o.0, -p) + self.0 * o.1 + self.1 * o.0)
        }
    }

    #[test]
    fn rounding_stays_within_the_bound() {
        // Polynomials whose terms cancel each other nearly completely, against thirty digits.
        let mut rng = Rng(77);
        for _ in 0..3000 {
            let root = (f64::from(rng.range(-6.0, 6.0)) * 8.0).round() / 8.0;
            let n = 2 + (rng.unit() * 6.0) as usize;
            // (x - root)^n, multiplied out: the coefficients are exact.
            let mut c = vec![1.0];
            for _ in 0..n {
                let mut next = vec![0.0; c.len() + 1];
                for (i, v) in c.iter().enumerate() {
                    next[i + 1] += v;
                    next[i] -= root * v;
                }
                c = next;
            }
            let text: Vec<String> = c.iter().enumerate().map(|(i, v)| format!("({v})*x^({i})")).collect();
            let term = Term::parse(&text.join("+")).expect("a polynomial");
            let x = root + f64::from(rng.range(-0.01, 0.01));
            let exact = c.iter().rev().fold(Double(0.0, 0.0), |sum, v| sum.times(Double(x, 0.0)).plus(Double(*v, 0.0)));
            let near = near(&term, x, 0.0);
            assert!((exact.0 - near.v).abs() <= near.e, "{text:?} at {x}: {} but {near:?}", exact.0);
            assert!(near.sign() == 0 || f64::from(near.sign()) == exact.0.signum(), "{text:?} at {x}");
        }
    }

    #[test]
    fn numbers_that_are_no_doubles_are_off() {
        for (text, x) in [
            ("0,1+0,2-0,3", 1.0),
            ("(1/3)*3-1", 0.0),
            ("sqrt(2)^(2)-2", 0.0),
            ("0,1*x-0,3", 3.0),
            ("sin(pi)", 0.0),
            ("ln(e^(3))-3", 0.0),
            ("2^(0,5)*2^(0,5)-2", 0.0),
        ] {
            let term = Term::parse(text).expect("a term");
            let near = near(&term, x, 0.0);
            assert!(near.is_known() && near.may_be_zero() && near.e < 1e-14, "{text}: {near:?}");
        }
    }

    #[test]
    fn what_is_missing_is_gone_and_what_may_be_missing_is_unknown() {
        let near = |text: &str, x: f64, dx: f64| near(&Term::parse(text).expect("a term"), x, dx);
        for (text, x) in [
            ("1/x", 0.0),
            ("ln(x)", -1.0),
            ("ln(x)", 0.0),
            ("sqrt(x)", -1e-9),
            ("x^(-2)", 0.0),
            ("arcsin(x)", 1.1),
            ("x^(0,5)", -1.0),
            ("1/(x-2)-1/(x-2)", 2.0),
        ] {
            assert!(near(text, x, 0.0).is_gone(), "{text} at {x}");
        }
        for (text, x) in [("1/x", 0.0), ("ln(x)", 0.0), ("x/abs(x)", 0.0), ("tan(x)", 1.57), ("e^(1/x)", 0.0), ("arctan(1/x)", 0.0), ("(x^(2)-1)/(x-1)", 1.0)]
        {
            assert!(!near(text, x, 1e-3).is_known(), "{text} around {x}");
        }
        for (text, x) in [("abs(x)", 0.0), ("cbrt(x)", 0.0), ("sqrt(x^(2))", 0.0), ("x^(3)", 0.0), ("arcsin(x/2)", 1.9)] {
            assert!(near(text, x, 1e-6).is_known(), "{text} around {x}");
        }
        // Too small or too large for a double, but with a sign that is certain or not.
        assert_eq!((near("e^(-x^(2))", 40.0, 0.0).sign(), near("e^(-x^(2))", 20.0, 0.0).sign()), (0, 1));
        assert_eq!((near("e^(x^(2))", 40.0, 0.0).sign(), near("-e^(x^(2))", 40.0, 0.0).sign()), (1, -1));
    }
}
