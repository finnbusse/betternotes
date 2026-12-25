//! The derivative of a term as a term, written the way it stands in a maths book
//! (`NativeEngine.plotDerivative`).
//!
//! A term becomes a sum of products of powers. In this form like terms meet by themselves, and the
//! derivative is that of a sum, a product and a power. Whether `2(x+1)` or `2x+2` is the better
//! answer depends on the term, so the derivative is worked out with and without multiplying out,
//! and with and without common factors in front; the shortest text wins. That text is then read
//! back and compared with the derivative that is drawn, so whatever is shown is true.
//!
//! Letters that stand for numbers stay letters (`2ax`), so the text must be true whatever they stand
//! for: it is compared with several values of them.

use std::f64::consts::{E, PI};

use super::expr::{Function, Op, Term};
use super::letters::{Parameter, Values, MOST};

/// Longest derivative that is of use as a text, in signs as they are seen.
const MAX_SIGNS: usize = 24;
/// Sums and products that are formed before a term counts as too large for a text.
const MAX_STEPS: usize = 4_000;
/// Highest power of a bracket that is multiplied out, and most parts of what comes of it: nothing with
/// more of them gets short again, and each new part is compared with all of them.
const MAX_EXPANDED: f64 = 8.0;
const MAX_PARTS: usize = 64;
/// Most decimals of a number, and the largest number, that are written.
const DECIMALS: usize = 4;
const LARGEST: f64 = 1e9;
/// Largest divisor of a fraction that is recognised, and largest number under `ln` and `√`.
const MAX_DIVISOR: i32 = 60;
const MAX_ARGUMENT: i32 = 30;
/// Numbers closer than this, compared to their size, are the same.
const SAME: f64 = 1e-12;
/// How far the text may be from the derivative that is drawn, compared to its size.
const TRUE: f64 = 1e-7;
/// What letters stand for when a text is checked, besides their own values: each row is tried from each
/// of its places on. Numbers without anything in common, some below 0 and some far above.
const PROBES: [f64; MOST] = [0.73, 1.37, -1.61, 2.83, 7.19];
/// So many of these must tell something: with others the function may have no value anywhere.
const TELLING: usize = 2;

/// `constant` + factor · product + factor · product + …
#[derive(Clone, Debug, Default, PartialEq)]
struct Sum {
    constant: f64,
    parts: Vec<(f64, Product)>,
}

/// Bases with their exponents. No base is there twice, no exponent is 0.
type Product = Vec<(Base, Sum)>;

#[derive(Clone, Debug, PartialEq)]
enum Base {
    X,
    /// A letter that stands for a number.
    Letter(Parameter),
    /// A positive number under an exponent with x.
    Number(f64),
    /// Something in brackets.
    Group(Sum),
    Call(Function, Sum),
}

/// The number itself, or the short decimal it was before rounding errors came in.
fn snapped(v: f64) -> f64 {
    let near = (v * 1e6).round() / 1e6;
    if (v - near).abs() <= SAME * v.abs().max(1.0) {
        near
    } else {
        v
    }
}

impl Sum {
    fn number(v: f64) -> Sum {
        Sum { constant: snapped(v), parts: Vec::new() }
    }

    fn power(base: Base, exponent: Sum) -> Sum {
        Sum { constant: 0.0, parts: vec![(1.0, vec![(base, exponent)])] }
    }

    fn x() -> Sum {
        Sum::power(Base::X, Sum::number(1.0))
    }

    fn as_number(&self) -> Option<f64> {
        self.parts.is_empty().then_some(self.constant)
    }

    fn is(&self, v: f64) -> bool {
        self.as_number() == Some(v)
    }

    fn scaled(mut self, by: f64) -> Sum {
        if by == 0.0 {
            return Sum::default();
        }
        self.constant = snapped(self.constant * by);
        for (factor, _) in &mut self.parts {
            *factor = snapped(*factor * by);
        }
        self
    }

    fn plus(mut self, other: Sum) -> Sum {
        self.constant = snapped(self.constant + other.constant);
        for (factor, product) in other.parts {
            match self.parts.iter().position(|(_, mine)| same(mine, &product)) {
                Some(i) => {
                    self.parts[i].0 = snapped(self.parts[i].0 + factor);
                    if self.parts[i].0 == 0.0 {
                        self.parts.remove(i);
                    }
                }
                None => self.parts.push((factor, product)),
            }
        }
        self
    }

    /// The largest whole number that all parts can be divided by.
    fn shared_factor(&self) -> f64 {
        let numbers = self.parts.iter().map(|(factor, _)| *factor).chain(Some(self.constant));
        let divisor = numbers.fold(0.0, |a: f64, b| {
            let (mut a, mut b) = (a, if b.fract() == 0.0 && b.abs() <= LARGEST { b.abs() } else { 1.0 });
            while b > 0.0 {
                (a, b) = (b, a % b);
            }
            a
        });
        divisor.max(1.0)
    }

    /// The sum as one product with a factor in front.
    fn into_product(mut self) -> (f64, Product) {
        if self.parts.is_empty() {
            return (self.constant, Vec::new());
        }
        if self.constant == 0.0 && self.parts.len() == 1 {
            return self.parts.swap_remove(0);
        }
        (1.0, vec![(Base::Group(self), Sum::number(1.0))])
    }

    fn from_product(factor: f64, mut product: Product) -> Sum {
        match product.first() {
            None => return Sum::number(factor),
            // A bracket alone needs none.
            Some((Base::Group(_), exponent)) if product.len() == 1 && exponent.is(1.0) => {
                if let (Base::Group(sum), _) = product.swap_remove(0) {
                    return sum.scaled(factor);
                }
            }
            _ => {}
        }
        Sum { constant: 0.0, parts: if factor == 0.0 { Vec::new() } else { vec![(factor, product)] } }
    }
}

/// Whether two products have the same factors in any order.
fn same(a: &Product, b: &Product) -> bool {
    a.len() == b.len() && a.iter().all(|factor| b.contains(factor))
}

/// The product of two products.
fn merged(mut a: Product, b: Product) -> Product {
    for (base, exponent) in b {
        match a.iter().position(|(mine, _)| *mine == base) {
            Some(i) => {
                let sum = std::mem::take(&mut a[i].1).plus(exponent);
                if sum.is(0.0) {
                    a.remove(i);
                } else {
                    a[i].1 = sum;
                }
            }
            None => a.push((base, exponent)),
        }
    }
    a
}

/// Works with sums, multiplying brackets out or not. `None` stands for what gets too large or has
/// no value.
struct Algebra {
    expand: bool,
    steps: usize,
}

impl Algebra {
    fn step(&mut self) -> Option<()> {
        self.steps += 1;
        (self.steps <= MAX_STEPS).then_some(())
    }

    fn times(&mut self, a: Sum, b: Sum) -> Option<Sum> {
        self.step()?;
        if let Some(factor) = a.as_number() {
            return Some(b.scaled(factor));
        }
        if let Some(factor) = b.as_number() {
            return Some(a.scaled(factor));
        }
        if !self.expand {
            let ((f, a), (g, b)) = (a.into_product(), b.into_product());
            return Some(Sum::from_product(snapped(f * g), merged(a, b)));
        }
        let parts = |sum: &Sum| {
            let constant = (sum.constant != 0.0).then(|| (sum.constant, Vec::new()));
            sum.parts.iter().cloned().chain(constant).collect::<Vec<(f64, Product)>>()
        };
        let mut result = Sum::default();
        let right = parts(&b);
        for (f, p) in parts(&a) {
            for (g, q) in &right {
                self.step()?;
                result = result.plus(Sum::from_product(snapped(f * g), merged(p.clone(), q.clone())));
                if result.parts.len() > MAX_PARTS {
                    return None;
                }
            }
        }
        Some(result)
    }

    fn power(&mut self, base: Sum, exponent: Sum) -> Option<Sum> {
        self.step()?;
        if exponent.is(0.0) {
            return Some(Sum::number(1.0));
        }
        if exponent.is(1.0) {
            return Some(base);
        }
        if let Some(number) = base.as_number() {
            return match exponent.as_number() {
                Some(n) => Some(number.powf(n)).filter(|v| v.is_finite()).map(Sum::number),
                None if number == 1.0 => Some(base),
                None => (number > 0.0).then(|| Sum::power(Base::Number(number), exponent)),
            };
        }
        let whole = exponent.as_number().filter(|n| n.fract() == 0.0);
        if let Some(n) = whole {
            if base.constant == 0.0 && base.parts.len() == 1 {
                let (factor, product) = base.into_product();
                let mut raised = Vec::with_capacity(product.len());
                for (base, exponent) in product {
                    raised.push((base, exponent.scaled(n)));
                }
                return Some(factor.powf(n)).filter(|v| v.is_finite()).map(|factor| Sum::from_product(snapped(factor), raised));
            }
            if self.expand && (2.0..=MAX_EXPANDED).contains(&n) {
                let mut result = base.clone();
                for _ in 1..n as usize {
                    result = self.times(result, base.clone())?;
                }
                return Some(result);
            }
        }
        let base = match base.into_product() {
            (1.0, mut product) if product.len() == 1 && product[0].1.is(1.0) => product.swap_remove(0).0,
            // (e^x)^y = e^(xy), whatever y is.
            (1.0, mut product) if product.len() == 1 && matches!(product[0].0, Base::Number(_)) => {
                let (base, inner) = product.swap_remove(0);
                let exponent = self.times(inner, exponent)?;
                return Some(Sum::power(base, exponent));
            }
            (factor, product) => Base::Group(Sum { constant: 0.0, parts: vec![(factor, product)] }),
        };
        Some(Sum::power(base, exponent))
    }

    fn call(&mut self, function: Function, argument: Sum) -> Option<Sum> {
        self.step()?;
        if let Some(v) = argument.as_number() {
            return Some(function.apply(v)).filter(|v| v.is_finite()).map(Sum::number);
        }
        match function {
            Function::Sqrt => self.power(argument, Sum::number(0.5)),
            Function::Exp => self.power(Sum::number(E), argument),
            _ => Some(Sum::power(Base::Call(function, argument), Sum::number(1.0))),
        }
    }

    /// The function itself.
    fn read(&mut self, term: &Term) -> Option<Sum> {
        let (ops, value) = term.steps();
        let mut sums: Vec<Sum> = Vec::with_capacity(ops.len());
        for op in ops {
            let of = |i: usize| sums[i].clone();
            let sum = match *op {
                Op::Const(v) => Some(v).filter(|v| v.is_finite()).map(Sum::number)?,
                Op::Letter(letter, _) => Sum::power(Base::Letter(letter), Sum::number(1.0)),
                Op::X => Sum::x(),
                Op::Neg(a) => of(a).scaled(-1.0),
                Op::Add(a, b) => of(a).plus(of(b)),
                Op::Sub(a, b) => of(a).plus(of(b).scaled(-1.0)),
                Op::Mul(a, b) => self.times(of(a), of(b))?,
                Op::Div(a, b) => {
                    let (a, b) = (of(a), of(b));
                    match b.as_number() {
                        Some(0.0) => return None,
                        Some(divisor) => a.scaled(1.0 / divisor),
                        None => {
                            let inverse = self.power(b, Sum::number(-1.0))?;
                            self.times(a, inverse)?
                        }
                    }
                }
                Op::Pow(a, b) => self.power(of(a), of(b))?,
                Op::Call(function, a) => self.call(function, of(a))?,
            };
            self.step()?;
            sums.push(sum);
        }
        sums.into_iter().nth(value)
    }

    fn derivative(&mut self, sum: &Sum) -> Option<Sum> {
        let mut result = Sum::default();
        for (factor, product) in &sum.parts {
            for (i, (base, exponent)) in product.iter().enumerate() {
                self.step()?;
                let mut others = product.clone();
                others.remove(i);
                let rest = Sum::from_product(*factor, others);
                let own = self.power_derivative(base, exponent)?;
                result = result.plus(self.times(rest, own)?);
            }
        }
        Some(result)
    }

    /// The derivative of `base ^ exponent`.
    fn power_derivative(&mut self, base: &Base, exponent: &Sum) -> Option<Sum> {
        let one = || Sum::number(1.0);
        let (itself, inner) = match base {
            Base::X => (Sum::x(), one()),
            Base::Letter(_) => (Sum::power(base.clone(), one()), Sum::default()),
            Base::Number(v) => (Sum::number(*v), Sum::default()),
            Base::Group(sum) => (sum.clone(), self.derivative(sum)?),
            Base::Call(function, argument) => {
                let outer = self.outer_derivative(*function, argument)?;
                let inner = self.derivative(argument)?;
                (Sum::power(base.clone(), one()), self.times(outer, inner)?)
            }
        };
        if let Some(n) = exponent.as_number() {
            let less = self.power(itself, Sum::number(n - 1.0))?;
            return Some(self.times(less, inner)?.scaled(n));
        }
        let ln = self.call(Function::Ln, itself.clone())?;
        let by_exponent = self.derivative(exponent)?;
        let by_exponent = self.times(by_exponent, ln)?;
        let whole = Sum::power(base.clone(), exponent.clone());
        if inner.is(0.0) {
            return self.times(by_exponent, whole);
        }
        let inverse = self.power(itself, Sum::number(-1.0))?;
        let by_base = self.times(inner, inverse)?;
        let by_base = self.times(by_base, exponent.clone())?;
        self.times(by_exponent.plus(by_base), whole)
    }

    /// The derivative of `function` at `a`, without that of `a`.
    fn outer_derivative(&mut self, function: Function, a: &Sum) -> Option<Sum> {
        let of = |function: Function, exponent: f64| Sum::power(Base::Call(function, a.clone()), Sum::number(exponent));
        Some(match function {
            Function::Sin => of(Function::Cos, 1.0),
            Function::Cos => of(Function::Sin, 1.0).scaled(-1.0),
            Function::Tan => of(Function::Cos, -2.0),
            Function::Sinh => of(Function::Cosh, 1.0),
            Function::Cosh => of(Function::Sinh, 1.0),
            Function::Tanh => of(Function::Cosh, -2.0),
            Function::Asin | Function::Acos | Function::Atan => {
                let square = self.times(a.clone(), a.clone())?;
                match function {
                    Function::Atan => self.power(square.plus(Sum::number(1.0)), Sum::number(-1.0))?,
                    _ => {
                        let root = self.power(Sum::number(1.0).plus(square.scaled(-1.0)), Sum::number(-0.5))?;
                        root.scaled(if function == Function::Asin { 1.0 } else { -1.0 })
                    }
                }
            }
            Function::Ln => self.power(a.clone(), Sum::number(-1.0))?,
            Function::Cbrt => of(Function::Cbrt, -2.0).scaled(1.0 / 3.0),
            Function::Abs => self.times(a.clone(), of(Function::Abs, -1.0))?,
            Function::Exp | Function::Sqrt => return None, // they are powers
        })
    }

    /// The sum with what all its parts have in common, and all divisors, in front of a bracket.
    fn factored(&mut self, sum: &Sum) -> Option<Sum> {
        let mut parts: Vec<Product> = sum.parts.iter().map(|(_, product)| product.clone()).collect();
        let mut factors: Vec<f64> = sum.parts.iter().map(|(factor, _)| *factor).collect();
        if sum.constant != 0.0 {
            parts.push(Vec::new());
            factors.push(sum.constant);
        }
        let mut common: Product = Vec::new();
        for (base, first) in parts.iter().flatten() {
            if common.iter().any(|(known, _)| known == base) {
                continue;
            }
            let own = |product: &Product| product.iter().find(|(other, _)| other == base).map(|(_, exponent)| exponent.clone()).unwrap_or_default();
            let numbers: Option<Vec<f64>> = parts.iter().map(|product| own(product).as_number()).collect();
            match numbers {
                Some(numbers) => {
                    let least = numbers.into_iter().fold(f64::INFINITY, f64::min);
                    if least < 0.0 || (least > 0.0 && *base != Base::X) {
                        common.push((base.clone(), Sum::number(least)));
                    }
                }
                None if parts.iter().all(|product| own(product) == *first) => common.push((base.clone(), first.clone())),
                None => {}
            }
        }
        if common.is_empty() {
            return None;
        }
        let divisor: Product = common.iter().map(|(base, exponent)| (base.clone(), exponent.clone().scaled(-1.0))).collect();
        let mut rest = Sum::default();
        for (factor, product) in factors.into_iter().zip(parts) {
            let mut part = Sum::number(factor);
            for (base, exponent) in merged(product, divisor.clone()) {
                let itself = match base {
                    Base::X => Sum::x(),
                    Base::Number(v) => Sum::number(v),
                    Base::Group(sum) => sum,
                    other => Sum::power(other, Sum::number(1.0)),
                };
                let power = self.power(itself, exponent)?;
                part = self.times(part, power)?;
            }
            rest = rest.plus(part);
        }
        let shared = if common.iter().any(|(base, _)| matches!(base, Base::Letter(_))) { rest.shared_factor() } else { 1.0 };
        let (factor, product) = rest.scaled(1.0 / shared).into_product();
        Some(Sum::from_product(factor * shared, merged(product, common)))
    }
}

/// A positive number without rounding, with a decimal comma.
fn decimal(v: f64) -> Option<String> {
    let text = format!("{v:.DECIMALS$}");
    let exact = text.parse::<f64>().is_ok_and(|read| (read - v).abs() <= SAME * v) && v <= LARGEST;
    exact.then(|| text.trim_end_matches('0').trim_end_matches('.').replace('.', ","))
}

/// A positive number as `(p·K, q)` for `p·K/q`, where `K` is 1, π, e, a logarithm or a root. The
/// first part is `None` for 1.
fn fraction(v: f64) -> Option<(Option<String>, i32)> {
    let known = [(1.0, None), (PI, Some("π".to_owned())), (E, Some("e".to_owned()))].into_iter();
    let numbers = || (2..=MAX_ARGUMENT).map(|n| (n, f64::from(n)));
    let logarithms = numbers().map(|(n, v)| (v.ln(), Some(format!("ln({n})"))));
    let roots = numbers().filter(|(_, v)| v.sqrt().fract() != 0.0).map(|(n, v)| (v.sqrt(), Some(format!("sqrt({n})"))));
    known.chain(logarithms).chain(roots).find_map(|(unit, name)| {
        (1..=MAX_DIVISOR).find_map(|q| {
            let p = v / unit * f64::from(q);
            if !((p - p.round()).abs() <= SAME * p && (1.0..=LARGEST).contains(&p.round())) {
                return None;
            }
            let p = (p.round() != 1.0).then(|| p.round().to_string());
            let text = match (p, name.clone()) {
                (Some(p), Some(name)) => Some(p + &name),
                (p, name) => p.or(name),
            };
            Some((text, q))
        })
    })
}

/// The number in front of a product: what stands above the line, and what stands below it.
fn factor_text(v: f64, divided: bool) -> Option<(Option<String>, Option<String>)> {
    if v == 1.0 {
        return Some((None, None));
    }
    let short = decimal(v);
    if short.is_some() && (v.fract() == 0.0 || !divided || v > 1.0) {
        return Some((short, None));
    }
    let whole = |q: i32| (q > 1).then(|| q.to_string());
    if let Some((above, q)) = fraction(v) {
        return Some((above, whole(q)));
    }
    // `ln` of a number, π or e below the line.
    if let Some((below, p)) = fraction(1.0 / v) {
        return Some((whole(p), below));
    }
    short.map(|text| (Some(text), None))
}

/// What stands below the line, in brackets when it is a product.
fn divisor(factors: &[String]) -> String {
    let text = joined(factors);
    let number = text.starts_with(|c: char| c.is_ascii_digit()) && !text.contains('^');
    if factors.len() > 1 || (number && text.contains(|c: char| c.is_alphabetic())) {
        format!("({text})")
    } else {
        text
    }
}

fn name(function: Function) -> &'static str {
    match function {
        Function::Sin => "sin",
        Function::Cos => "cos",
        Function::Tan => "tan",
        Function::Asin => "arcsin",
        Function::Acos => "arccos",
        Function::Atan => "arctan",
        Function::Sinh => "sinh",
        Function::Cosh => "cosh",
        Function::Tanh => "tanh",
        Function::Exp => "exp",
        Function::Ln => "ln",
        Function::Sqrt => "sqrt",
        Function::Cbrt => "cbrt",
        Function::Abs => "abs",
    }
}

/// Factors side by side. A number needs no sign before letters and brackets, and neither does x
/// before a bracket or a letter that stands for a number before a power of x or a bracket. Two letters
/// have one between them, `a*b*s` is no `abs`, also when the second stands above x: `n*x^(n-1)`.
fn joined(factors: &[String]) -> String {
    let mut text = String::new();
    for factor in factors {
        let number = text.ends_with(|c: char| c.is_ascii_digit()) && !text.contains('^');
        let is_letter = !text.is_empty() && is_letter_last(&text);
        let touches = if number {
            !factor.starts_with(|c: char| c.is_ascii_digit())
        } else {
            (text.ends_with('x') || is_letter) && factor.starts_with('(') || is_letter && is_x(factor)
        };
        if !text.is_empty() && !touches {
            text.push('*');
        }
        text += factor;
    }
    text
}

/// Whether the last factor of a product is a letter alone.
fn is_letter_last(text: &str) -> bool {
    let mut back = text.chars().rev();
    let is_letter = back.next().and_then(Parameter::named).is_some();
    is_letter && back.next().is_none_or(|c| c == '*' || c.is_ascii_digit())
}

/// Whether a factor is x or a power of it with a number above.
fn is_x(factor: &str) -> bool {
    factor.strip_prefix('x').is_some_and(|rest| rest.is_empty() || rest.starts_with('^') && !rest.contains(|c: char| c.is_alphabetic()))
}

/// The number of each letter in front of x, for the order of parts that are alike otherwise.
fn letters_of(product: &Product) -> Vec<usize> {
    let mut letters: Vec<usize> = product
        .iter()
        .filter_map(|(base, _)| match base {
            Base::Letter(letter) => Some(letter.number()),
            _ => None,
        })
        .collect();
    letters.sort_unstable();
    letters
}

fn power_text(base: &Base, exponent: &Sum) -> Option<String> {
    let root = exponent.is(0.5);
    let base = match base {
        Base::X if root => "(x)".to_owned(),
        Base::X => "x".to_owned(),
        Base::Letter(letter) if root => format!("({})", letter.symbol()),
        Base::Letter(letter) => letter.symbol().to_string(),
        Base::Number(v) if *v == E => "e".to_owned(),
        Base::Number(v) if *v == PI => "π".to_owned(),
        Base::Number(v) => decimal(*v)?,
        Base::Group(sum) => format!("({})", sum_text(sum, true)?),
        Base::Call(function, argument) => {
            let call = format!("{}({})", name(*function), sum_text(argument, true)?);
            if root {
                format!("({call})")
            } else {
                call
            }
        }
    };
    if root {
        Some(format!("sqrt{base}"))
    } else if exponent.is(1.0) {
        Some(base)
    } else {
        Some(format!("{base}^({})", sum_text(exponent, true)?))
    }
}

fn product_text(factor: f64, product: &Product) -> Option<String> {
    // Letters by the alphabet, x, then brackets, powers with x above, functions.
    let rank = |(base, exponent): &(Base, Sum)| match base {
        Base::Letter(letter) if exponent.as_number().is_some() => (0, letter.number()),
        Base::X => (1, 0),
        Base::Group(_) => (2, 0),
        Base::Number(_) | Base::Letter(_) => (3, 0),
        Base::Call(..) => (4, 0),
    };
    let mut factors: Vec<&(Base, Sum)> = product.iter().collect();
    factors.sort_by_key(|factor| rank(factor));
    let (mut above, mut below) = (Vec::new(), Vec::new());
    for (base, exponent) in factors {
        match exponent.as_number() {
            Some(n) if n < 0.0 => below.push(power_text(base, &Sum::number(-n))?),
            _ => above.push(power_text(base, exponent)?),
        }
    }
    let (number, under) = factor_text(factor, !below.is_empty())?;
    above.splice(0..0, number);
    below.splice(0..0, under);
    if above.is_empty() {
        above.push("1".to_owned());
    }
    Some(if below.is_empty() { joined(&above) } else { format!("{}/{}", joined(&above), divisor(&below)) })
}

/// The sum as a text. `inside` brackets and exponents a lone minus sign does not come first.
fn sum_text(sum: &Sum, inside: bool) -> Option<String> {
    let mut parts: Vec<&(f64, Product)> = sum.parts.iter().collect();
    // The power of x, whatever letters stand in front of it.
    let degree = |part: &(f64, Product)| {
        let is_letter = |(base, exponent): &(Base, Sum)| matches!(base, Base::Letter(_)) && exponent.as_number().is_some();
        let mut others = part.1.iter().filter(|factor| !is_letter(factor));
        match (others.next(), others.next()) {
            (Some((Base::X, exponent)), None) => exponent.as_number(),
            (None, _) => Some(0.0),
            _ => None,
        }
    };
    if parts.iter().all(|part| degree(part).is_some()) {
        let by_degree = |a: &(f64, Product), b: &(f64, Product)| degree(b).partial_cmp(&degree(a)).unwrap_or(std::cmp::Ordering::Equal);
        parts.sort_by(|a, b| by_degree(a, b).then_with(|| letters_of(&a.1).cmp(&letters_of(&b.1))));
    }
    let mut signed: Vec<(bool, String)> = Vec::with_capacity(parts.len() + 1);
    for (factor, product) in parts {
        signed.push((*factor < 0.0, product_text(factor.abs(), product)?));
    }
    if sum.constant != 0.0 || signed.is_empty() {
        let v = sum.constant.abs();
        let text = match factor_text(v, false) {
            _ if v == 0.0 => "0".to_owned(),
            Some((above, below)) => above.unwrap_or("1".to_owned()) + &below.map(|q| format!("/{}", divisor(&[q]))).unwrap_or_default(),
            None => return None,
        };
        let first = inside && sum.constant > 0.0 && signed.iter().all(|(negative, _)| *negative);
        signed.insert(if first { 0 } else { signed.len() }, (sum.constant < 0.0, text));
    }
    let has_letter = || sum.parts.iter().flat_map(|(_, product)| product).any(|(base, _)| matches!(base, Base::Letter(_)));
    if inside && signed[0].0 && has_letter() {
        if let Some(i) = signed.iter().position(|(negative, _)| !negative) {
            signed[..=i].rotate_right(1);
        }
    }
    let mut text = String::new();
    for (i, (negative, part)) in signed.iter().enumerate() {
        match (i, negative) {
            (_, true) => text.push('-'),
            (0, false) => {}
            _ => text.push('+'),
        }
        text += part;
    }
    Some(text)
}

/// Number of signs as they are seen: a raised exponent has no `^` and no brackets, and a root is
/// one sign.
fn signs(text: &str) -> usize {
    let text = text.replace("sqrt", "√");
    let mut open: Vec<bool> = Vec::new();
    let mut before = ' ';
    let mut count = 0;
    for c in text.chars() {
        let hidden = match c {
            '^' => true,
            '(' => {
                open.push(before == '^');
                before == '^'
            }
            ')' => open.pop().unwrap_or(false),
            _ => false,
        };
        count += usize::from(!hidden);
        before = c;
    }
    count
}

/// At how many places `text` has the value of the derivative of `term`, and at how many only the
/// derivative has one, with these values of the letters in both. `None` when they differ anywhere.
fn compared(text: &str, term: &str, values: &Values) -> Option<(usize, usize)> {
    let (written, drawn) = (Term::with(values, text).ok()?, Term::with(values, term).ok()?.derivative());
    let (mut written, mut drawn) = (written.evaluator(), drawn.evaluator());
    let (mut alike, mut missing) = (0, 0);
    // Places near the origin and further out that are no round numbers.
    for i in 0..60 {
        let x = 0.013 * f64::from(i + 1).powf(1.7) * if i % 2 == 0 { 1.0 } else { -1.0 };
        let (a, b) = (written.at(x), drawn.at(x));
        if b.is_finite() {
            if !a.is_finite() {
                missing += 1;
            } else if (a - b).abs() <= TRUE * b.abs().max(1.0) {
                alike += 1;
            } else {
                return None;
            }
        }
    }
    Some((alike, missing))
}

/// Whether `text` is the derivative of `term`, for the values the letters have and for others. Letters
/// may have values for which the text has none: `a^(2)*x/abs(ax)` stays the derivative of `abs(ax)`
/// while a slider passes 0.
fn is_always_true(text: &str, term: &str, values: &Values, letters: &[Parameter]) -> bool {
    let Some((alike, missing)) = compared(text, term, values) else {
        return false;
    };
    if letters.is_empty() {
        return alike > 0 && missing == 0;
    }
    let mut telling = 0;
    for start in 0..PROBES.len() {
        let mut probe = *values;
        letters.iter().enumerate().for_each(|(i, letter)| probe.set(*letter, PROBES[(start + i) % PROBES.len()]));
        match compared(text, term, &probe) {
            Some((0, _)) => {}
            Some((_, 0)) => telling += 1,
            _ => return false,
        }
    }
    telling >= TELLING
}

/// The derivative of a term as a term, with the letters that stand for numbers in it. `None` when it would
/// have more than [`MAX_SIGNS`] signs, when it cannot be written without rounding, and for a term that
/// cannot be read.
pub fn derivative(term: &str) -> Option<String> {
    let (values, text_of_term) = Values::split(term);
    let (term, letters) = Term::read(&values, text_of_term, true).ok()?;
    let mut shortest: Option<(usize, String)> = None;
    for expand in [false, true] {
        let mut algebra = Algebra { expand, steps: 0 };
        let Some(sum) = algebra.read(&term).and_then(|sum| algebra.derivative(&sum)) else {
            continue;
        };
        let factored = Algebra { expand: true, steps: 0 }.factored(&sum);
        for text in [Some(sum), factored].iter().flatten().filter_map(|sum| sum_text(sum, false)) {
            let signs = signs(&text);
            if signs <= MAX_SIGNS && shortest.as_ref().is_none_or(|(least, _)| signs < *least) {
                shortest = Some((signs, text));
            }
        }
    }
    let (_, text) = shortest?;
    is_always_true(&text, text_of_term, &values, &letters).then_some(text)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testutil::Rng;

    #[test]
    fn derivatives_read_like_a_maths_book() {
        for (term, expected) in [
            ("x^(2)-3", "2x"),
            ("0,5x^(2)-3x+1", "x-3"),
            ("5", "0"),
            ("x", "1"),
            ("-x", "-1"),
            ("0,1x^(3)-x", "0,3x^(2)-1"),
            ("-x^(2)+3x", "-2x+3"),
            ("1+x+x^(2)+x^(3)", "3x^(2)+2x+1"),
            ("x^(3)/3", "x^(2)"),
            ("x^(2)/3", "2x/3"),
            ("(x+1)^(2)", "2x+2"),
            ("(x+1)^(5)", "5(x+1)^(4)"),
            ("(x-2)(x+3)", "2x+1"),
            ("x^(3)(x-1)", "4x^(3)-3x^(2)"),
            ("sin(x)", "cos(x)"),
            ("cos(x)", "-sin(x)"),
            ("tan(x)", "1/cos(x)^(2)"),
            ("2sin(3x)", "6cos(3x)"),
            ("sin(π*x)", "π*cos(π*x)"),
            ("sin(x)^(2)", "2sin(x)*cos(x)"),
            ("x*sin(x)", "sin(x)+x*cos(x)"),
            ("e^(x)", "e^(x)"),
            ("e^(-x)", "-e^(-x)"),
            ("2e^(x)", "2e^(x)"),
            ("e^(-0,5x)", "-0,5e^(-0,5x)"),
            ("e^(-x^(2))", "-2x*e^(-x^(2))"),
            ("e^(-x)*(x+1)", "-x*e^(-x)"),
            ("x^(2)*e^(x)", "(x^(2)+2x)*e^(x)"),
            ("2^(x)", "ln(2)*2^(x)"),
            ("2^(x+1)-3", "ln(2)*2^(x+1)"),
            ("ln(x)", "1/x"),
            ("1,5ln(x)", "1,5/x"),
            ("x*ln(x)", "ln(x)+1"),
            ("ln(x^(2)+1)", "2x/(x^(2)+1)"),
            ("sqrt(x)", "1/(2sqrt(x))"),
            ("sqrt(2x+1)", "1/sqrt(2x+1)"),
            ("sqrt(9-x^(2))", "-x/sqrt(9-x^(2))"),
            ("1/x", "-1/x^(2)"),
            ("1/(x-2)", "-1/(x-2)^(2)"),
            ("x/(x+1)", "1/(x+1)^(2)"),
            ("(x^(2)+1)/(x-1)", "(x^(2)-2x-1)/(x-1)^(2)"),
            ("abs(x)", "x/abs(x)"),
            ("abs(x)-1", "x/abs(x)"),
            ("arctan(x)", "1/(x^(2)+1)"),
            ("arcsin(x)", "1/sqrt(1-x^(2))"),
            ("x^(1,5)", "1,5sqrt(x)"),
            ("lg(x)", "1/(ln(10)*x)"),
            ("x/(2π)", "1/(2π)"),
            ("sin(x)/ln(2)", "cos(x)/ln(2)"),
        ] {
            assert_eq!(derivative(term).as_deref(), Some(expected), "the derivative of {term}");
        }
    }

    #[test]
    fn letters_stay_letters() {
        for (term, expected) in [
            ("a*x^(2)+b", "2ax"),
            ("a*x^(2)", "2ax"),
            ("a*x^(3)+b*x^(2)+c*x+d", "3ax^(2)+2bx+c"),
            ("d+c*x+b*x^(2)+a*x^(3)", "3ax^(2)+2bx+c"),
            ("x^(3)-k*x", "3x^(2)-k"),
            ("a*sin(b*x)+c", "a*b*cos(bx)"),
            ("a*sin(b*(x-c))+d", "a*b*cos(b(x-c))"),
            ("x^(n)", "n*x^(n-1)"),
            ("a*x^(n)", "a*n*x^(n-1)"),
            ("e^(-k*x)", "-k*e^(-kx)"),
            ("a*e^(k*x)", "a*k*e^(kx)"),
            ("a*(x-b)^(2)+c", "2a(x-b)"),
            ("(x-a)*(x-b)", "2x-a-b"),
            ("m*x+b", "m"),
            ("a", "0"),
            ("a*b*s*x", "a*b*s"),
            ("a/x", "-a/x^(2)"),
            ("x/a", "1/a"),
            ("x^(2)/(2a)", "x/a"),
            ("sqrt(a*x)", "a/(2sqrt(ax))"),
            ("ln(a*x)", "1/x"),
            ("a^(2)*x", "a^(2)"),
            ("a*b*x^(2)", "2a*bx"),
            ("a*(x+1)*x", "2ax+a"),
            ("a*x*sin(x)", "a*sin(x)+ax*cos(x)"),
            ("2a*sin(3x)", "6a*cos(3x)"),
        ] {
            for prefix in ["", "a=-2|b=0|c=0.5|k=1|n=0.5|", "a=0.25|n=-3|k=-1|b=7|m=0|s=12|"] {
                assert_eq!(derivative(&format!("{prefix}{term}")).as_deref(), Some(expected), "the derivative of {prefix}{term}");
            }
        }
        assert_eq!(derivative("a=2|a^(x)").as_deref(), Some("a^(x)*ln(a)"));
        assert_eq!(derivative("n=2|x^(n)").as_deref(), Some("n*x^(n-1)"), "2x is true for this value alone");
        // The text is the same for all values, also for those at which one of the two has none.
        for (term, expected) in [
            ("ln(a)*x", "ln(a)"),
            ("a^(x)", "a^(x)*ln(a)"),
            ("x/a", "1/a"),
            ("x^(2)/(a-1)", "2x/(a-1)"),
            ("x/ln(a)", "1/ln(a)"),
            ("abs(a*x)", "a^(2)*x/abs(ax)"),
            ("sqrt(a*x)", "a/(2sqrt(ax))"),
            ("sin(x)^(a)", "a*cos(x)*sin(x)^(a-1)"),
            ("sin^(a)(x)", "a*cos(x)*sin(x)^(a-1)"),
            ("ln^(a)(x)", "a*ln(x)^(a-1)/x"),
        ] {
            for a in ["-2", "-1", "0", "0.5", "1", "2", "3"] {
                assert_eq!(derivative(&format!("a={a}|{term}")).as_deref(), Some(expected), "the derivative of {term} with a = {a}");
            }
        }
        for none in ["a+b+c+d+k+m", "a*x+", "a=1|", "sin(a*x)*cos(b*x)*e^(c*x)", "ln(-a^(2)-1)", "a/0"] {
            assert_eq!(derivative(none), None, "{none}");
        }
    }

    #[test]
    fn long_and_wild_derivatives_have_no_text() {
        for term in ["", "x+", "sin(x)*cos(2x)*e^(3x)", "x^(x^(x))", "0,123456x^(2)", "1/0", "sin(e^(x^(2)))/x", "2^(0,1234567)x", "ln(-1)", "ln(-1-x^(2))"] {
            assert_eq!(derivative(term), None, "{term}");
        }
        // Nothing explodes, whatever is nested.
        let nested = |open: &str, close: &str, n: usize| open.repeat(n) + "x" + &close.repeat(n);
        for term in [nested("sin(", ")", 40), nested("(1+", ")^(8)", 20), nested("(x+1)*(", ")", 40), nested("e^(", ")", 40), "(x+1)(x-1)".repeat(80)] {
            derivative(&term);
        }
    }

    #[test]
    fn whatever_is_written_is_true_and_short() {
        let pieces = ["x", "2", "x^(2)", "sin(x)", "e^(-x)", "ln(x)", "sqrt(x)", "abs(x-1)", "0,5", "3", "π", "(x+1)", "cos(2x)", "1/3"];
        assert_true_and_short(&pieces, "", 1_000);
        let letters = ["x", "2", "x^(2)", "a", "b", "(x-a)", "e^(-k*x)", "sin(b*x)", "x^(n)", "a*x", "sqrt(a)", "ln(x)", "(a+b)", "1/a", "a^(2)"];
        assert_true_and_short(&letters, "", 1_000);
        assert_true_and_short(&letters, "a=0.3|b=-2.7|k=1.9|n=3|", 1_000);
    }

    fn assert_true_and_short(pieces: &[&'static str], prefix: &str, least: usize) {
        let signs_between = ["+", "-", "*", "/", "*"];
        let mut rng = Rng(5);
        let mut pick = |list: &[&'static str]| list[(rng.unit() * list.len() as f32) as usize % list.len()];
        let mut written = 0;
        for _ in 0..3_000 {
            let mut term = prefix.to_owned() + pick(pieces);
            for _ in 0..3 {
                term += pick(&signs_between);
                term += pick(pieces);
            }
            let Some(text) = derivative(&term) else {
                continue;
            };
            written += 1;
            assert!(signs(&text) <= MAX_SIGNS && text.is_ascii() || text.contains('π'), "{term}: {text}");
            assert!(!text.contains("+-") && !text.contains("--") && !text.contains("1x") || text.contains('1'), "{term}: {text}");
            let parsed = Term::parse(&format!("{prefix}{text}")).unwrap_or_else(|e| panic!("{term}: {text}: {e:?}"));
            let (mut a, truth) = (parsed.evaluator(), Term::parse(&term).expect("term").derivative());
            let mut b = truth.evaluator();
            for x in [0.31, 1.7, 2.9, -1.3] {
                let (a, b) = (a.at(x), b.at(x));
                assert!(!b.is_finite() || (a - b).abs() <= 1e-6 * b.abs().max(1.0), "{term} at {x}: {text} is {a}, not {b}");
            }
        }
        assert!(written > least, "{written}");
    }
}
