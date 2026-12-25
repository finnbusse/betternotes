//! Terms in x as straight-line programs.
//!
//! A [`Term`] is a list of operations; each one refers to earlier ones by their index, so the
//! list is evaluated front to back without recursion, and a part that is used several times is
//! computed once. This also makes the derivative simple: one pass over the operations appends
//! the derivative of each, which shares what the function already computes and therefore grows
//! with the length of the term, never with its nesting.

use std::f64::consts::E;

use super::letters::Parameter;
use super::near::{self, Near};

/// How far beside a place its slope is taken when the derivative has no value there, compared to
/// the size of x, how much both sides may differ, and how far the function may be from the line.
const BESIDE: f64 = 1e-5;
const SAME_SLOPE: f64 = 1e-6;
const OFF_LINE: f64 = 1e-3;
/// Up to here every whole number is a double.
const EVERY_INTEGER: f64 = (1u64 << 53) as f64;

/// Index of an operation in its program.
pub(super) type Ref = usize;

/// Functions of one argument. Logarithms to other bases are quotients of natural ones.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(super) enum Function {
    Sin,
    Cos,
    Tan,
    Asin,
    Acos,
    Atan,
    Sinh,
    Cosh,
    Tanh,
    Exp,
    Ln,
    Sqrt,
    Cbrt,
    Abs,
}

impl Function {
    pub fn apply(self, v: f64) -> f64 {
        match self {
            Function::Sin => v.sin(),
            Function::Cos => v.cos(),
            Function::Tan => v.tan(),
            Function::Asin => v.asin(),
            Function::Acos => v.acos(),
            Function::Atan => v.atan(),
            Function::Sinh => v.sinh(),
            Function::Cosh => v.cosh(),
            Function::Tanh => v.tanh(),
            Function::Exp => v.exp(),
            Function::Ln => v.ln(),
            Function::Sqrt => v.sqrt(),
            Function::Cbrt => v.cbrt(),
            Function::Abs => v.abs(),
        }
    }

    /// What `sin⁻¹` and its relatives mean on every calculator.
    pub fn inverse(self) -> Option<Function> {
        match self {
            Function::Sin => Some(Function::Asin),
            Function::Cos => Some(Function::Acos),
            Function::Tan => Some(Function::Atan),
            _ => None,
        }
    }

    /// Roots: without brackets they reach over one factor only.
    pub fn is_root(self) -> bool {
        matches!(self, Function::Sqrt | Function::Cbrt)
    }
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub(super) enum Op {
    Const(f64),
    /// A letter with its value, where the letter itself is of interest ([`super::formula`]). Everywhere
    /// else it is a constant.
    Letter(Parameter, f64),
    X,
    Neg(Ref),
    Add(Ref, Ref),
    Sub(Ref, Ref),
    Mul(Ref, Ref),
    Div(Ref, Ref),
    Pow(Ref, Ref),
    Call(Function, Ref),
}

fn power(base: f64, exponent: f64) -> f64 {
    // By far the most frequent powers, without the general routine.
    if exponent == 2.0 {
        base * base
    } else if exponent == 3.0 {
        base * base * base
    } else {
        base.powf(exponent)
    }
}

/// Operations in the order of their evaluation. Operations on constants are carried out at once.
#[derive(Clone, Debug, Default, PartialEq)]
pub(super) struct Program {
    ops: Vec<Op>,
    /// How far off the constants among them may be, 0 for everything else: `0,1` is no double, and
    /// a third that was worked out here is not quite one. NaN for `1/0`, which is infinite for a
    /// double and nothing at all in truth.
    loose: Vec<f64>,
}

/// A constant as [`Program::loose`] tells it.
fn constant_near(v: f64, loose: f64) -> Near {
    if loose.is_nan() {
        Near::GONE
    } else {
        Near { v, e: loose }
    }
}

impl Program {
    /// Number of operations so far.
    pub fn len(&self) -> usize {
        self.ops.len()
    }

    fn push(&mut self, op: Op) -> Ref {
        let loose = match op {
            Op::Const(value) | Op::Letter(_, value) if value.fract() != 0.0 || value.abs() > EVERY_INTEGER => value.abs() * f64::EPSILON,
            _ => 0.0,
        };
        self.push_loose(op, loose)
    }

    fn push_loose(&mut self, op: Op, loose: f64) -> Ref {
        self.ops.push(op);
        self.loose.push(loose);
        self.ops.len() - 1
    }

    /// Adds what `op` makes of constants, which is `value`.
    fn push_worked_out(&mut self, op: Op, value: f64) -> Ref {
        let near = near::apply(op, |at| constant_near(self.constant_value(at).unwrap_or(f64::NAN), self.loose[at]));
        self.push_loose(Op::Const(value), if near.is_gone() { f64::NAN } else { near.e })
    }

    /// The value of an operation that does not depend on x.
    pub fn constant_value(&self, a: Ref) -> Option<f64> {
        match self.ops[a] {
            Op::Const(value) => Some(value),
            _ => None,
        }
    }

    fn binary(&mut self, a: Ref, b: Ref, op: Op, apply: impl Fn(f64, f64) -> f64) -> Ref {
        match (self.constant_value(a), self.constant_value(b)) {
            (Some(a), Some(b)) => self.push_worked_out(op, apply(a, b)),
            _ => self.push(op),
        }
    }

    pub fn constant(&mut self, value: f64) -> Ref {
        self.push(Op::Const(value))
    }

    /// A letter that is kept: nothing that depends on it is worked out.
    pub fn letter(&mut self, letter: Parameter, value: f64) -> Ref {
        self.push(Op::Letter(letter, value))
    }

    pub fn x(&mut self) -> Ref {
        self.push(Op::X)
    }

    pub fn neg(&mut self, a: Ref) -> Ref {
        match self.constant_value(a) {
            Some(value) => self.push_worked_out(Op::Neg(a), -value),
            None => self.push(Op::Neg(a)),
        }
    }

    pub fn add(&mut self, a: Ref, b: Ref) -> Ref {
        self.binary(a, b, Op::Add(a, b), |a, b| a + b)
    }

    pub fn sub(&mut self, a: Ref, b: Ref) -> Ref {
        self.binary(a, b, Op::Sub(a, b), |a, b| a - b)
    }

    pub fn mul(&mut self, a: Ref, b: Ref) -> Ref {
        self.binary(a, b, Op::Mul(a, b), |a, b| a * b)
    }

    pub fn div(&mut self, a: Ref, b: Ref) -> Ref {
        self.binary(a, b, Op::Div(a, b), |a, b| a / b)
    }

    pub fn pow(&mut self, a: Ref, b: Ref) -> Ref {
        if self.constant_value(a) == Some(E) {
            return self.call(Function::Exp, b);
        }
        if self.constant_value(b) == Some(1.0) {
            return a;
        }
        self.binary(a, b, Op::Pow(a, b), power)
    }

    pub fn call(&mut self, function: Function, a: Ref) -> Ref {
        match self.constant_value(a) {
            Some(value) => self.push_worked_out(Op::Call(function, a), function.apply(value)),
            None => self.push(Op::Call(function, a)),
        }
    }

    /// `a + b` for the derivative, which may leave out a zero.
    fn sum(&mut self, a: Ref, b: Ref) -> Ref {
        match (self.constant_value(a), self.constant_value(b)) {
            (Some(0.0), _) => b,
            (_, Some(0.0)) => a,
            _ => self.add(a, b),
        }
    }

    /// `a * b` for the derivative, which may leave out ones and what is multiplied by zero:
    /// where the function itself is not defined, its derivative is not drawn anyway.
    fn product(&mut self, a: Ref, b: Ref) -> Ref {
        match (self.constant_value(a), self.constant_value(b)) {
            (Some(0.0), _) | (_, Some(1.0)) => a,
            (_, Some(0.0)) | (Some(1.0), _) => b,
            _ => self.mul(a, b),
        }
    }

    /// `a / b` for the derivative, see [`Program::product`].
    fn quotient(&mut self, a: Ref, b: Ref) -> Ref {
        if self.constant_value(a) == Some(0.0) {
            return a;
        }
        self.div(a, b)
    }

    /// Derivative of `function(a)`, the value of which is operation `value`, without the inner
    /// derivative. Quotients are returned as `(1, divisor)`.
    fn outer_derivative(&mut self, function: Function, a: Ref, value: Ref) -> (Ref, Option<Ref>) {
        let one = self.constant(1.0);
        match function {
            Function::Sin => (self.call(Function::Cos, a), None),
            Function::Cos => {
                let sin = self.call(Function::Sin, a);
                (self.neg(sin), None)
            }
            Function::Tan => {
                let square = self.mul(value, value);
                (self.add(one, square), None)
            }
            Function::Asin | Function::Acos => {
                let square = self.mul(a, a);
                let rest = self.sub(one, square);
                let root = self.call(Function::Sqrt, rest);
                (one, Some(if function == Function::Asin { root } else { self.neg(root) }))
            }
            Function::Atan => {
                let square = self.mul(a, a);
                (one, Some(self.add(one, square)))
            }
            Function::Sinh => (self.call(Function::Cosh, a), None),
            Function::Cosh => (self.call(Function::Sinh, a), None),
            Function::Tanh => {
                let square = self.mul(value, value);
                (self.sub(one, square), None)
            }
            Function::Exp => (value, None),
            Function::Ln => (one, Some(a)),
            Function::Sqrt => {
                let two = self.constant(2.0);
                (one, Some(self.mul(two, value)))
            }
            Function::Cbrt => {
                let three = self.constant(3.0);
                let square = self.mul(value, value);
                (one, Some(self.mul(three, square)))
            }
            // 1 or -1, and undefined at the corner.
            Function::Abs => (self.div(a, value), None),
        }
    }

    /// Appends the derivative of `a ^ b`, the value of which is operation `value`.
    fn power_derivative(&mut self, (a, da): (Ref, Ref), (b, db): (Ref, Ref), value: Ref) -> Ref {
        if let Some(exponent) = self.constant_value(b) {
            let less = self.constant(exponent - 1.0);
            let power = self.pow(a, less);
            let outer = self.product(b, power);
            return self.product(outer, da);
        }
        let ln = self.call(Function::Ln, a);
        let by_exponent = self.product(ln, db);
        let relative = self.quotient(da, a);
        let by_base = self.product(b, relative);
        let sum = self.sum(by_exponent, by_base);
        self.product(value, sum)
    }

    /// Appends the derivatives of the first `len` operations; returns where they are.
    fn differentiate(&mut self, len: usize) -> Vec<Ref> {
        let zero = self.constant(0.0);
        let one = self.constant(1.0);
        let mut d: Vec<Ref> = Vec::with_capacity(len);
        for i in 0..len {
            let derivative = match self.ops[i] {
                Op::Const(_) | Op::Letter(..) => zero,
                Op::X => one,
                Op::Neg(a) => self.neg(d[a]),
                Op::Add(a, b) => self.sum(d[a], d[b]),
                Op::Sub(a, b) if self.constant_value(d[b]) == Some(0.0) => d[a],
                Op::Sub(a, b) => self.sub(d[a], d[b]),
                Op::Mul(a, b) => {
                    let left = self.product(d[a], b);
                    let right = self.product(a, d[b]);
                    self.sum(left, right)
                }
                Op::Div(a, b) if self.constant_value(b).is_some() => self.quotient(d[a], b),
                Op::Div(a, b) => {
                    // (a' - a/b * b') / b, with the quotient that is known already
                    let part = self.product(i, d[b]);
                    let minus = self.neg(part);
                    let upper = self.sum(d[a], minus);
                    self.quotient(upper, b)
                }
                Op::Pow(a, b) => self.power_derivative((a, d[a]), (b, d[b]), i),
                Op::Call(function, a) => match self.outer_derivative(function, a, i) {
                    (_, Some(divisor)) => self.quotient(d[a], divisor),
                    (outer, None) => self.product(outer, d[a]),
                },
            };
            d.push(derivative);
        }
        d
    }
}

/// A function of x.
#[derive(Clone, Debug, PartialEq)]
pub struct Term {
    program: Program,
    value: Ref,
    /// What must be finite as well for the value to count: the functions this is a derivative of.
    domain: Vec<Ref>,
}

impl Term {
    pub(super) fn new(program: Program, value: Ref) -> Term {
        Term { program, value, domain: Vec::new() }
    }

    /// The derivative. It is undefined wherever this function is: `ln(x)` has none for
    /// negative x, although `1/x` has values there.
    pub fn derivative(&self) -> Term {
        let mut program = self.program.clone();
        let derivatives = program.differentiate(self.program.len());
        let mut domain = self.domain.clone();
        domain.push(self.value);
        Term { program, value: derivatives[self.value], domain }
    }

    /// Height and slope of this function at `x`; `None` where it has no value or no tangent.
    pub(super) fn height_and_slope(&self, x: f64) -> Option<(f64, f64)> {
        let derivative = self.derivative();
        let (mut f, mut df) = (self.evaluator(), derivative.evaluator());
        let height = f.at(x);
        if !(x.is_finite() && height.is_finite()) {
            return None;
        }
        let slope = df.at(x);
        if slope.is_finite() {
            return Some((height, slope));
        }
        // `x·|x|` is flat at 0, although `x/|x|` in its derivative has no value there. The slope is
        // where both sides lead, if they agree and the function follows it.
        let mut side = |step: f64| {
            let (near, far) = (df.at(x + 0.5 * step), df.at(x + step));
            let slope = 2.0 * near - far;
            let follows = (f.at(x + step) - height - slope * step).abs() <= OFF_LINE * step.abs() * (1.0 + slope.abs());
            follows.then_some(slope)
        };
        let step = BESIDE * x.abs().max(1.0);
        let (left, right) = (side(-step)?, side(step)?);
        let agree = (left - right).abs() <= SAME_SLOPE * (1.0 + left.abs().max(right.abs()));
        agree.then_some((height, 0.5 * (left + right)))
    }

    /// The straight line that touches this function at `x`; `None` where it has no tangent.
    pub fn tangent(&self, x: f64) -> Option<Term> {
        let (height, slope) = self.height_and_slope(x)?;
        let mut program = Program::default();
        let (at, height, slope) = (program.constant(x), program.constant(height), program.constant(slope));
        let run = program.x();
        let run = program.sub(run, at);
        let rise = program.mul(slope, run);
        let value = program.add(height, rise);
        Some(Term::new(program, value))
    }

    /// The value of a term without x (`π/2`), `None` when it depends on x or is not a number.
    pub fn constant(&self) -> Option<f64> {
        self.program.constant_value(self.value).filter(|value| value.is_finite())
    }

    /// The value for every x that is no farther than `dx` from `x`, with the most it can be off.
    /// `room` is where it is worked out; what it holds before and after does not matter.
    pub(super) fn near(&self, x: f64, dx: f64, room: &mut Vec<Near>) -> Near {
        room.clear();
        for (op, loose) in self.program.ops.iter().zip(&self.program.loose) {
            let near = match *op {
                Op::Const(v) | Op::Letter(_, v) => constant_near(v, *loose),
                Op::X => Near { v: x, e: dx },
                op => near::apply(op, |at| room[at]),
            };
            room.push(near);
        }
        if self.domain.iter().any(|d| room[*d].is_gone()) {
            Near::GONE
        } else if self.domain.iter().any(|d| !room[*d].is_known()) {
            Near::UNKNOWN
        } else {
            room[self.value]
        }
    }

    /// The parts of this term that leave a single place without a value where they are 0: divisors,
    /// what a logarithm is taken of, and what has a negative exponent.
    pub(super) fn risky(&self) -> Vec<Term> {
        let risky = |op: &Op| match *op {
            Op::Div(_, at) | Op::Call(Function::Ln, at) => self.program.constant_value(at).is_none().then_some(at),
            Op::Pow(at, exponent) => self.program.constant_value(exponent).is_some_and(|p| p < 0.0).then_some(at),
            _ => None,
        };
        let mut found: Vec<Ref> = self.program.ops.iter().filter_map(risky).collect();
        found.sort_unstable();
        found.dedup();
        found.into_iter().map(|at| self.part(at)).collect()
    }

    /// The part of this term that ends with the operation `at`.
    fn part(&self, at: Ref) -> Term {
        let program = Program { ops: self.program.ops[..=at].to_vec(), loose: self.program.loose[..=at].to_vec() };
        Term::new(program, at)
    }

    /// The operations in the order of their evaluation, and which of them is the value.
    pub(super) fn steps(&self) -> (&[Op], Ref) {
        (&self.program.ops, self.value)
    }

    /// Number of operations of one evaluation.
    pub(super) fn operations(&self) -> usize {
        self.program.len()
    }

    /// Prepares the evaluation at many places.
    pub fn evaluator(&self) -> Evaluator<'_> {
        self.evaluator_in(Vec::new())
    }

    /// The same with room that is there already, which [`Evaluator::into_room`] gives back.
    pub(super) fn evaluator_in(&self, mut room: Vec<f64>) -> Evaluator<'_> {
        room.resize(self.program.len(), 0.0);
        Evaluator { term: self, values: room }
    }
}

/// Evaluates a term without allocating.
pub struct Evaluator<'a> {
    term: &'a Term,
    values: Vec<f64>,
}

impl Evaluator<'_> {
    /// The room it worked in, for the next one.
    pub(super) fn into_room(self) -> Vec<f64> {
        self.values
    }

    /// The value at `x`: NaN where the function is not defined, infinite at some poles.
    pub fn at(&mut self, x: f64) -> f64 {
        let v = &mut self.values;
        for (i, op) in self.term.program.ops.iter().enumerate() {
            v[i] = match *op {
                Op::Const(value) | Op::Letter(_, value) => value,
                Op::X => x,
                Op::Neg(a) => -v[a],
                Op::Add(a, b) => v[a] + v[b],
                Op::Sub(a, b) => v[a] - v[b],
                Op::Mul(a, b) => v[a] * v[b],
                Op::Div(a, b) => v[a] / v[b],
                Op::Pow(a, b) => power(v[a], v[b]),
                Op::Call(function, a) => function.apply(v[a]),
            };
        }
        if self.term.domain.iter().all(|d| v[*d].is_finite()) {
            v[self.term.value]
        } else {
            f64::NAN
        }
    }
}
