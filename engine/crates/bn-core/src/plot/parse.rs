//! Reads a term the way it stands in a maths book.
//!
//! ```text
//! sum      = product { ("+" | "-") product }
//! product  = signed { ("*" | "/") signed | power }      no sign: 2x, x(x+1), 2|x|
//! signed   = { "+" | "-" } power
//! power    = raised [ "^" signed ]                      2^3^x = 2^(3^x), -x^2 = -(x^2)
//! raised   = primary { "²" | "⁻¹" | "ˣ" | … }
//! primary  = number | "x" | "e" | "π" | letter | "(" sum ")" | "|" sum "|" | function
//! function = name [ exponent ] ( "(" sum ")" | factors )
//! ```
//!
//! What a book leaves to the eye is settled like this:
//! - A product without a sign binds like one with it: `1/2x` is `(1/2)·x`.
//! - Without brackets a function reaches over the numbers, constants, letters and x that follow
//!   (`sin 2πx`, `ln x²`), and over brackets and roots right behind them (`sin 2(x+1)`). A space
//!   ends it: `sin x (x+1)` is a product. Only behind a number nobody can tell what that means
//!   (`sin 2 (x+1)`), so the bracket is a mistake there. A root reaches over one factor (`√2x` is
//!   `√2·x`).
//! - `sin²(x)` is `(sin x)²`, `sin⁻¹(x)` the inverse function. A letter that stands for -1 makes it the
//!   power that it is for all its other values.
//! - A `|` closes the innermost open `|` wherever that is possible.
//! - A number never follows a factor without a sign: `x2` is a mistake, not `2x`.
//! - A letter such as `a` stands for a number, which it gets in front of the term: `a=1.5|a*x^2`. Names win:
//!   `asin(x)` is the arcsine, `a*sin(x)` a product.

use super::expr::{Function, Program, Ref, Term};
use super::letters::{Parameter, Values, MOST};
use super::token::{Lexer, Token};

/// Deepest nesting of brackets, functions and exponents.
const MAX_DEPTH: usize = 64;
/// Most operations of a term, which bounds what one evaluation costs.
const MAX_OPS: usize = 1000;

/// What is wrong with a term (`NativeEngine.PLOT_*`).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum Fault {
    /// Nothing but spaces.
    Empty = 1,
    /// A number, a variable or a bracket has to follow.
    Incomplete = 2,
    /// A bracket or `|` without its partner.
    Bracket = 3,
    /// A character or sign that cannot stand there.
    Unexpected = 4,
    /// A name that is no function, constant or variable.
    Name = 5,
    /// A number that cannot be read.
    Number = 6,
    /// The term is nested too deeply, or endless.
    TooDeep = 7,
    /// A sixth letter that stands for a number.
    Letters = 8,
}

/// The first fault in a term.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct TermError {
    /// What is wrong.
    pub fault: Fault,
    /// The character it is about, counted like a Java string (UTF-16 units) and from behind the values in
    /// front of the term.
    pub at: usize,
}

type Parsed<T> = Result<T, TermError>;

struct Parser<'a> {
    lexer: Lexer<'a>,
    /// The token to be read next, and where it starts.
    token: Token,
    at: usize,
    program: Program,
    values: Values,
    /// The letters so far, in the order in which they appeared, and how often one was read.
    letters: Vec<Parameter>,
    letters_read: usize,
    /// Letters stay what they are instead of becoming their values.
    keeps: bool,
    depth: usize,
    /// Brackets open at the moment.
    open: usize,
    /// True when the innermost open bracket is a `|`, so that the next one may close it.
    in_bars: bool,
}

impl Term {
    /// Reads a term in x, which may have the values of its letters in front.
    pub fn parse(text: &str) -> Parsed<Term> {
        let (values, term) = Values::split(text);
        Term::with(&values, term)
    }

    /// Reads a term in x whose letters have these values.
    pub(super) fn with(values: &Values, text: &str) -> Parsed<Term> {
        Term::read(values, text, false).map(|(term, _)| term)
    }

    /// Reads a term in x whose letters have these values, and says which letters there are, in the order of
    /// their first appearance. When it `keeps` them they are still letters in it.
    pub(super) fn read(values: &Values, text: &str, keeps: bool) -> Parsed<(Term, Vec<Parameter>)> {
        if text.trim().is_empty() {
            return Err(TermError { fault: Fault::Empty, at: 0 });
        }
        let mut lexer = Lexer::new(text);
        let (token, at) = lexer.next()?;
        let mut parser =
            Parser { lexer, token, at, program: Program::default(), values: *values, letters: Vec::new(), letters_read: 0, keeps, depth: 0, open: 0, in_bars: false };
        let value = parser.sum()?;
        match parser.token {
            Token::End => Ok((Term::new(parser.program, value), parser.letters)),
            Token::Close(_) => parser.fault(Fault::Bracket),
            _ => parser.fault(Fault::Unexpected),
        }
    }
}

impl Parser<'_> {
    fn fault<T>(&self, fault: Fault) -> Parsed<T> {
        Err(TermError { fault, at: self.at })
    }

    fn advance(&mut self) -> Parsed<()> {
        (self.token, self.at) = self.lexer.next()?;
        Ok(())
    }

    /// Runs `read` one level deeper; everything recursive goes through here.
    fn nested<T>(&mut self, read: impl FnOnce(&mut Self) -> Parsed<T>) -> Parsed<T> {
        if self.depth == MAX_DEPTH || self.program.len() >= MAX_OPS {
            return self.fault(Fault::TooDeep);
        }
        self.depth += 1;
        let result = read(self)?;
        self.depth -= 1;
        Ok(result)
    }

    fn sum(&mut self) -> Parsed<Ref> {
        let mut left = self.product()?;
        loop {
            match self.token {
                Token::Plus => {
                    self.advance()?;
                    let right = self.product()?;
                    left = self.program.add(left, right);
                }
                Token::Minus => {
                    self.advance()?;
                    let right = self.product()?;
                    left = self.program.sub(left, right);
                }
                _ => return Ok(left),
            }
        }
    }

    fn product(&mut self) -> Parsed<Ref> {
        let mut left = self.signed()?;
        loop {
            match self.token {
                Token::Times => {
                    self.advance()?;
                    let right = self.signed()?;
                    left = self.program.mul(left, right);
                }
                Token::Over => {
                    self.advance()?;
                    let right = self.signed()?;
                    left = self.program.div(left, right);
                }
                Token::Bar if self.in_bars => return Ok(left),
                Token::X | Token::Constant(_) | Token::Letter(_) | Token::Function(_) | Token::Log(_) | Token::Open(_) | Token::Bar => {
                    let right = self.power()?;
                    left = self.program.mul(left, right);
                }
                _ => return Ok(left),
            }
        }
    }

    /// Skips signs; true when they make what follows negative.
    fn signs(&mut self) -> Parsed<bool> {
        let mut negative = false;
        while let Token::Plus | Token::Minus = self.token {
            negative ^= self.token == Token::Minus;
            self.advance()?;
        }
        Ok(negative)
    }

    /// What `read` finds behind the signs, with its sign.
    fn with_signs(&mut self, read: impl FnOnce(&mut Self) -> Parsed<Ref>) -> Parsed<Ref> {
        let negative = self.signs()?;
        let value = read(self)?;
        Ok(if negative { self.program.neg(value) } else { value })
    }

    fn signed(&mut self) -> Parsed<Ref> {
        self.with_signs(Self::power)
    }

    fn power(&mut self) -> Parsed<Ref> {
        if self.program.len() >= MAX_OPS {
            return self.fault(Fault::TooDeep);
        }
        let base = self.raised()?;
        if self.token != Token::Power {
            return Ok(base);
        }
        self.advance()?;
        let exponent = self.nested(Self::signed)?;
        Ok(self.program.pow(base, exponent))
    }

    fn raised(&mut self) -> Parsed<Ref> {
        let mut value = self.primary()?;
        while let Token::Raised { factor, x } = self.token {
            if self.program.len() >= MAX_OPS {
                return self.fault(Fault::TooDeep);
            }
            self.advance()?;
            let exponent = self.raised_exponent(factor, x);
            value = self.program.pow(value, exponent);
        }
        Ok(value)
    }

    fn raised_exponent(&mut self, factor: f64, x: bool) -> Ref {
        let factor = self.program.constant(factor);
        if !x {
            return factor;
        }
        let x = self.program.x();
        self.program.mul(factor, x)
    }

    fn primary(&mut self) -> Parsed<Ref> {
        match self.token {
            Token::Number(value) | Token::Constant(value) => {
                self.advance()?;
                Ok(self.program.constant(value))
            }
            Token::X => {
                self.advance()?;
                Ok(self.program.x())
            }
            Token::Letter(letter) => self.letter(letter),
            Token::Open(_) | Token::Bar => self.bracketed(),
            Token::Function(function) => self.application(Some(function), None),
            Token::Log(base) => self.application(None, Some(base)),
            Token::End => self.fault(Fault::Incomplete),
            // `()` and `(x+)` lack something, `)` alone has no partner.
            Token::Close(_) => self.fault(if self.open > 0 { Fault::Incomplete } else { Fault::Bracket }),
            _ => self.fault(Fault::Unexpected),
        }
    }

    /// A letter, as itself or as the number it stands for.
    fn letter(&mut self, letter: Parameter) -> Parsed<Ref> {
        if !self.letters.contains(&letter) {
            if self.letters.len() == MOST {
                return self.fault(Fault::Letters);
            }
            self.letters.push(letter);
        }
        self.letters_read += 1;
        self.advance()?;
        let value = self.values.of(letter);
        Ok(if self.keeps { self.program.letter(letter, value) } else { self.program.constant(value) })
    }

    /// A sum in brackets or between two `|`.
    fn bracketed(&mut self) -> Parsed<Ref> {
        let (opening, opened_at) = (self.token, self.at);
        let outer = std::mem::replace(&mut self.in_bars, opening == Token::Bar);
        self.open += 1;
        self.advance()?;
        let value = self.nested(Self::sum)?;
        match (opening, self.token) {
            (Token::Open(partner), Token::Close(close)) if partner == close => {}
            (Token::Bar, Token::Bar) => {}
            (_, Token::End) => return Err(TermError { fault: Fault::Bracket, at: opened_at }),
            (_, Token::Close(_)) => return self.fault(Fault::Bracket),
            _ => return self.fault(Fault::Unexpected),
        }
        self.advance()?;
        self.open -= 1;
        self.in_bars = outer;
        Ok(if opening == Token::Bar { self.program.call(Function::Abs, value) } else { value })
    }

    /// A function, or the logarithm to `base`, with its argument: `sin(x)`, `sin²(x)`, `ln 2x`.
    fn application(&mut self, function: Option<Function>, base: Option<f64>) -> Parsed<Ref> {
        self.advance()?;
        let (exponent_at, letters_read) = (self.at, self.letters_read);
        let exponent = match self.token {
            Token::Raised { factor, x } => {
                self.advance()?;
                Some(self.raised_exponent(factor, x))
            }
            Token::Power => {
                self.advance()?;
                Some(self.nested(|p| p.with_signs(Self::primary))?)
            }
            _ => None,
        };
        let mut function = function.unwrap_or(Function::Ln);
        let mut exponent = exponent;
        // Only a -1 that is written means the inverse: with a letter that is pulled through -1, `sin^a(x)`
        // stays the power it is beside it.
        if letters_read == self.letters_read && exponent.and_then(|e| self.program.constant_value(e)) == Some(-1.0) {
            function = function.inverse().ok_or(TermError { fault: Fault::Unexpected, at: exponent_at })?;
            exponent = None;
        }
        let argument = match self.token {
            Token::Open(_) => self.bracketed()?,
            _ => self.nested(|p| p.with_signs(|p| p.factors(function)))?,
        };
        let mut value = self.program.call(function, argument);
        if let Some(base) = base {
            let ln = self.program.constant(base.ln());
            value = self.program.div(value, ln);
        }
        Ok(match exponent {
            Some(exponent) => self.program.pow(value, exponent),
            None => value,
        })
    }

    /// The argument of a function without brackets.
    fn factors(&mut self, function: Function) -> Parsed<Ref> {
        let mut left = self.power()?;
        while !function.is_root() {
            match self.token {
                Token::X | Token::Constant(_) | Token::Letter(_) => {}
                Token::Bar if self.in_bars => break,
                Token::Function(next) if !next.is_root() => break,
                Token::Open(_) | Token::Bar | Token::Function(_) => {
                    if self.lexer.spaced && self.program.constant_value(left).is_none() {
                        break;
                    } else if self.lexer.spaced {
                        return self.fault(Fault::Unexpected);
                    }
                }
                _ => break,
            }
            let right = self.power()?;
            left = self.program.mul(left, right);
        }
        Ok(left)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testutil::Rng;
    use std::f64::consts::{E, LN_10, LN_2, PI};

    fn value(term: &str, x: f64) -> f64 {
        Term::parse(term).unwrap_or_else(|e| panic!("{term}: {e:?}")).evaluator().at(x)
    }

    #[track_caller]
    fn assert_value(term: &str, x: f64, expected: f64) {
        let got = value(term, x);
        let fits = got == expected || (got.is_nan() && expected.is_nan()) || (got - expected).abs() <= 1e-12 * expected.abs().max(1.0);
        assert!(fits, "{term} at {x}: {got}, expected {expected}");
    }

    /// Terms as they stand in a maths book, with their values at 0.7.
    fn terms_and_values() -> Vec<(&'static str, f64)> {
        let x: f64 = 0.7;
        vec![
            ("7", 7.0),
            ("x", x),
            ("0,5x", 0.5 * x),
            ("3.5x", 3.5 * x),
            (",5x", 0.5 * x),
            ("2x^2-3x+1", 2.0 * x * x - 3.0 * x + 1.0),
            ("0,5x^2 - 3x + 1", 0.5 * x * x - 3.0 * x + 1.0),
            ("2x² − 3x + 1", 2.0 * x * x - 3.0 * x + 1.0),
            ("x³", x * x * x),
            ("x⁻²", x.powi(-2)),
            ("x¹⁰", x.powi(10)),
            ("-x^2", -x * x),
            ("(-x)^2", x * x),
            ("--x", x),
            ("2*-x", -2.0 * x),
            ("x^2^3", x.powi(8)),
            ("x²^3", x.powi(6)),
            ("2^-x", 2f64.powf(-x)),
            ("2^-x²", 2f64.powf(-x * x)),
            ("x^0,5", x.sqrt()),
            ("0.5(x-2)(x+3)", 0.5 * (x - 2.0) * (x + 3.0)),
            ("x(x+1)", x * (x + 1.0)),
            ("(x+1)x", x * (x + 1.0)),
            ("[x+(1-x)]x", x),
            ("1/(x-2)", 1.0 / (x - 2.0)),
            ("1/2x", 0.5 * x),
            ("x/2/2", x / 4.0),
            ("6:3x", 2.0 * x),
            ("½x²", 0.5 * x * x),
            ("e^x", x.exp()),
            ("eˣ", x.exp()),
            ("e⁻ˣ", (-x).exp()),
            ("e^(-x²)", (-x * x).exp()),
            ("e^(-0,5x)", (-0.5 * x).exp()),
            ("e^2x", E * E * x),
            ("xe^x", x * x.exp()),
            ("(x-1)e^(-x)", (x - 1.0) * (-x).exp()),
            ("exp(2x)", (2.0 * x).exp()),
            ("e", E),
            ("πx", PI * x),
            ("2pix", 2.0 * PI * x),
            ("sin(x)", x.sin()),
            ("2sin(x)", 2.0 * x.sin()),
            ("sin x + 1", x.sin() + 1.0),
            ("sin 2πx", (2.0 * PI * x).sin()),
            ("sin 2(x+1)", (2.0 * (x + 1.0)).sin()),
            ("cos π(x−1)", (PI * (x - 1.0)).cos()),
            ("ln 2x(x+1)", (2.0 * x * (x + 1.0)).ln()),
            ("sin² 2(x+1)", (2.0 * (x + 1.0)).sin().powi(2)),
            ("sin 2(x+1)(x-1)x + 1", (2.0 * (x + 1.0) * (x - 1.0) * x).sin() + 1.0),
            ("sin 2(x+1) cos x", (2.0 * (x + 1.0)).sin() * x.cos()),
            ("ln 2|x-3|", (2.0 * (3.0 - x)).ln()),
            ("sin 2√x", (2.0 * x.sqrt()).sin()),
            ("|sin 2|", 2f64.sin()),
            ("sin x (x+1)", x.sin() * (x + 1.0)),
            ("sin 2x (x+1)", (2.0 * x).sin() * (x + 1.0)),
            ("sin(2)(x+1)", 2f64.sin() * (x + 1.0)),
            ("sin(x)(x+1)", x.sin() * (x + 1.0)),
            ("√2(x+1)", 2f64.sqrt() * (x + 1.0)),
            ("ln 2 · (x+1)", LN_2 * (x + 1.0)),
            ("sinx cosx", x.sin() * x.cos()),
            ("xsin(x)", x * x.sin()),
            ("sin(x)^2", x.sin().powi(2)),
            ("sin²(x)", x.sin().powi(2)),
            ("sin^2(x)+cos^2(x)", 1.0),
            ("sin⁻¹(x)", x.asin()),
            ("tan^-1(x)", x.atan()),
            ("tan(x)", x.tan()),
            ("arcsin(x)+acos(x)", PI / 2.0),
            ("arctan x", x.atan()),
            ("sinh(x)", x.sinh()),
            ("cosh(x)", x.cosh()),
            ("tanh(x)", x.tanh()),
            ("ln(x)", x.ln()),
            ("ln x²", (x * x).ln()),
            ("ln(x)²", x.ln() * x.ln()),
            ("lg(100x)", 2.0 + x.ln() / LN_10),
            ("log(x)", x.ln() / LN_10),
            ("ld(x)", x.ln() / LN_2),
            ("log_2(x)", x.ln() / LN_2),
            ("log₂(x)", x.ln() / LN_2),
            ("log2(8)x", 3.0 * x),
            ("log₁₀(x)", x.ln() / LN_10),
            ("wurzel(x)", x.sqrt()),
            ("sqrt(x)", x.sqrt()),
            ("√x", x.sqrt()),
            ("√(x+1)", (x + 1.0).sqrt()),
            ("√2x", 2f64.sqrt() * x),
            ("√x²", x),
            ("∛(8x)", 2.0 * x.cbrt()),
            ("|x-2|", 2.0 - x),
            ("2|x|", 2.0 * x),
            ("||x|-1|", 1.0 - x),
            ("x|x|", x * x),
            ("(x|x|)", x * x),
            ("|2·|x|-3|", 3.0 - 2.0 * x),
            ("|2|x|-3|", 6.0 * x),
            ("sin|x|", x.sin()),
            ("abs(-x)", x),
            ("Betrag(-X)", x),
            ("Sin(X)", x.sin()),
            ("f(x) = 2x", 2.0 * x),
            ("f'(x)=2x", 2.0 * x),
            ("y=2x", 2.0 * x),
            ("2·x × 3 ÷ 4", 1.5 * x),
        ]
    }

    #[test]
    fn terms_of_a_maths_book_have_the_right_values() {
        for (term, expected) in terms_and_values() {
            assert_value(term, 0.7, expected);
        }
    }

    #[test]
    fn terms_are_undefined_where_the_function_is() {
        for (term, x) in [("ln(x)", -1.0), ("√x", -0.01), ("x^0,5", -4.0), ("x^x", -0.5), ("x/x", 0.0), ("arcsin(x)", 1.1), ("0*ln(x)", -1.0)] {
            assert_value(term, x, f64::NAN);
        }
        assert_value("1/x", 0.0, f64::INFINITY);
        assert_value("ln(x)", 0.0, f64::NEG_INFINITY);
        assert_value("x^x", -1.0, -1.0);
        assert_value("x^0", 0.0, 1.0);
    }

    #[test]
    fn faults_name_their_place() {
        use Fault::*;
        let cases: &[(&str, Fault, usize)] = &[
            ("", Empty, 0),
            ("  \t", Empty, 0),
            ("2x +", Incomplete, 4),
            ("2x + ", Incomplete, 5),
            ("-", Incomplete, 1),
            ("x^", Incomplete, 2),
            ("3,", Incomplete, 2),
            ("sin", Incomplete, 3),
            ("sin(", Incomplete, 4),
            ("sin()", Incomplete, 4),
            ("(x+)", Incomplete, 3),
            ("|", Incomplete, 1),
            ("|x|x|", Incomplete, 5),
            ("f(x)=", Incomplete, 5),
            ("log_", Incomplete, 4),
            ("x⁻", Incomplete, 2),
            ("(x+1", Bracket, 0),
            ("2(x+(1-x)", Bracket, 1),
            ("sin(x", Bracket, 3),
            ("|x-2", Bracket, 0),
            ("x)", Bracket, 1),
            (")", Bracket, 0),
            ("(x]", Bracket, 2),
            ("|x)", Bracket, 2),
            ("*x", Unexpected, 0),
            ("2+*3", Unexpected, 2),
            ("2 3", Unexpected, 2),
            ("x2", Unexpected, 1),
            ("(x 3)", Unexpected, 3),
            ("x²3", Unexpected, 2),
            ("²", Unexpected, 0),
            ("x=2", Unexpected, 1),
            ("x$", Unexpected, 1),
            ("x+😀", Unexpected, 2),
            ("x,", Unexpected, 1),
            ("ln⁻¹(x)", Unexpected, 2),
            ("sin 2 (x+1)", Unexpected, 6),
            ("ln 2 |x|", Unexpected, 5),
            ("cos π √x", Unexpected, 6),
            ("log_x", Unexpected, 4),
            ("ux²+vx+w", Name, 0),
            ("x²+vx+w", Name, 3),
            ("2x+w", Name, 3),
            ("xy", Name, 1),
            ("sim(x)", Name, 0),
            ("ax²+bx+c+dx+kx+mx", Letters, 15),
            ("a=2|2x+w", Name, 3),
            ("a=2|b=-1.5|ax+b)", Bracket, 4),
            ("a=2|", Empty, 0),
            ("a=2|f(x)=ax+", Incomplete, 8),
            ("a=2,5|x", Unexpected, 1),
            ("a=2|ax=2", Unexpected, 2),
            ("a2", Unexpected, 1),
            ("log_a(x)", Unexpected, 4),
            ("xäx", Name, 1),
            ("1,2,3", Number, 3),
            ("1.2.3x", Number, 3),
            ("3,x", Number, 1),
            ("2+1,2,", Number, 5),
        ];
        for (term, fault, at) in cases {
            assert_eq!(Term::parse(term).err(), Some(TermError { fault: *fault, at: *at }), "{term:?}");
        }
        let digits = "9".repeat(400);
        assert_eq!(Term::parse(&digits).err(), Some(TermError { fault: Number, at: 0 }));
        // The first fault counts, and positions are those of a Java string.
        assert_eq!(Term::parse("x+*2$").err(), Some(TermError { fault: Unexpected, at: 2 }));
        assert_eq!(Term::parse("f(x)=2x+😀").err(), Some(TermError { fault: Unexpected, at: 8 }));
    }

    /// Whatever a number does in a term, a letter that stands for it does the same to the last bit.
    #[test]
    fn letters_are_their_values() {
        // Every number becomes a letter, but for the -1 that means the inverse of a function: no letter does.
        for (term, expected) in terms_and_values().into_iter().filter(|(term, _)| !term.contains("tan^-1")) {
            // A name behind a letter would become part of another name.
            let (mut prefix, mut with_letters, mut numbers) = (String::new(), String::new(), String::new());
            let mut rest = term;
            let mut count = 0;
            while let Some(c) = rest.chars().next() {
                let digits = rest.len() - rest.trim_start_matches(|c: char| c.is_ascii_digit() || matches!(c, ',' | '.')).len();
                let is_base = with_letters.ends_with("log") || with_letters.ends_with('_');
                if digits == 0 || is_base || count == MOST {
                    let len = digits.max(c.len_utf8());
                    (with_letters, numbers) = (with_letters + &rest[..len], numbers + &rest[..len]);
                    rest = &rest[len..];
                    continue;
                }
                let letter = ["a", "b", "k", "n", "t"][count];
                count += 1;
                let number = rest[..digits].replace(',', ".");
                let number = if number.starts_with('.') { format!("0{number}") } else { number };
                prefix += &format!("{letter}={number}|");
                let sign = if rest[digits..].starts_with(|c: char| c.is_ascii_alphabetic() && !matches!(c, 'x' | 'e' | 'p')) { "*" } else { "" };
                (with_letters, numbers) = (with_letters + letter + sign, numbers + &rest[..digits] + sign);
                rest = &rest[digits..];
            }
            let term = prefix + &with_letters;
            assert_value(&term, 0.7, expected);
            let (with_letters, numbers) = (Term::parse(&term).expect(&term), Term::parse(&numbers).expect(&numbers));
            assert_eq!(with_letters, numbers, "{term}");
            let (mut a, mut b) = (with_letters.derivative(), numbers.derivative());
            assert_eq!(a.evaluator().at(0.7).to_bits(), b.evaluator().at(0.7).to_bits(), "{term}");
            (a, b) = (a.derivative(), b.derivative());
            assert_eq!(a, b, "{term}");
        }
        assert_value("a=-1.5|b=-2|a*x^2+b", 0.7, -1.5 * 0.49 - 2.0);
        assert_value("a=-2|a^2+x", 0.7, 4.7);
        assert_value("a*x^2+b", 0.7, 1.49);
        assert_value("a=3|A·X", 0.7, 3.0 * 0.7);
        assert_value("a=3|f(x)=ax", 0.7, 3.0 * 0.7);
        assert_value("k=2|sin kx", 0.7, 1.4f64.sin());
        assert_value("k=2|sin k(x+1)", 0.7, 3.4f64.sin());
        assert_value("n=0.5|x^n", 0.7, 0.7f64.sqrt());
        assert_value("n=3|x^n", 0.7, 0.7 * 0.7 * 0.7);
        assert!(Term::parse("a=0|x/a").is_ok());
        for sine in ["sin^(a)(x)", "sin^a(x)", "sin^(b*a)(x)", "sin^(b+a-1)(x)"] {
            for (a, expected) in [("-1.001", 0.7f64.sin().powf(-1.001)), ("-1", 1.0 / 0.7f64.sin()), ("-0.999", 0.7f64.sin().powf(-0.999))] {
                assert_value(&format!("a={a}|{sine}"), 0.7, expected);
            }
        }
        assert_value("a=-1|ln^(a)(x)", 0.7, 1.0 / 0.7f64.ln());
        assert_value("a=-1|a+sin^-1(x)", 0.7, 0.7f64.asin() - 1.0);
    }

    #[test]
    fn names_win_over_letters() {
        let x: f64 = 0.7;
        let (a, b, k, n, s, t): (f64, f64, f64, f64, f64, f64) = (1.5, 0.25, 3.0, 2.0, -1.0, 0.5);
        for (term, letters, expected) in [
            ("asin(x)", "", x.asin()),
            ("a*sin(x)", "a", a * x.sin()),
            ("abs(x)", "", x),
            ("abs x", "", x),
            ("a*b*s", "abs", a * b * s),
            ("abx", "ab", a * b * x),
            ("bsx", "bs", b * s * x),
            ("tan(x)", "", x.tan()),
            ("t*a*n", "tan", t * a * n),
            ("tax", "ta", t * a * x),
            ("exp(x)", "", x.exp()),
            ("ex", "", E * x),
            ("cbrt(x)", "", x.cbrt()),
            ("sqrt(x)", "", x.sqrt()),
            ("atan(x)", "", x.atan()),
            ("tank", "k", k.tan()),
            ("cost", "t", t.cos()),
            ("2pix", "", 2.0 * PI * x),
            ("e^(-k*x)", "k", (-k * x).exp()),
            ("b*x+a*x^2+b", "ba", b * x + a * x * x + b),
            ("K*x+k", "k", k * x + k),
        ] {
            let term = format!("a={a}|b={b}|k={k}|n={n}|s={s}|t={t}|{term}");
            assert_value(&term, x, expected);
            assert_eq!(crate::plot::letters(&term), letters, "{term}");
        }
        assert_eq!(["a+b+c+d+k", "a+b+c+d+k+m", "a+", "", "x"].map(crate::plot::letters), ["abcdk", "", "", "", ""]);
        // An unknown name begins with the letters right before it.
        for (term, at) in [("2si", 1), ("s=2|2si", 1), ("(x+kg)", 3), ("2s i", 3), ("axw", 2), ("a*w", 2), ("sinu", 3), ("wa", 0)] {
            assert_eq!(Term::parse(term).err(), Some(TermError { fault: Fault::Name, at }), "{term}");
        }
    }

    #[test]
    fn nesting_and_length_are_limited() {
        let nested = |n: usize| format!("{}x{}", "(".repeat(n), ")".repeat(n));
        assert_eq!(value(&nested(MAX_DEPTH), 3.0), 3.0);
        assert_eq!(Term::parse(&nested(MAX_DEPTH + 1)).err().map(|e| e.fault), Some(Fault::TooDeep));
        for endless in ["(", "|", "-(", "sin ", "x^", "√", "2^-", "1+", "x", "x*", "((x)", "sin 2(", "sin 2(x)"] {
            let error = Term::parse(&endless.repeat(100_000)).err().unwrap_or_else(|| panic!("{endless}"));
            assert!(matches!(error.fault, Fault::TooDeep | Fault::Unexpected), "{endless}: {error:?}");
        }
        // Raised signs are operations like any others.
        for (start, raised) in [("x", "² "), ("x", "ˣ"), ("(2+tan(tan(9x)))", "⁻¹ "), ("sin", "² "), ("2", "³ ")] {
            let error = Term::parse(&format!("{start}{}", raised.repeat(2_000))).err();
            assert!(matches!(error, Some(TermError { fault: Fault::TooDeep | Fault::Unexpected, .. })), "{start}{raised}…: {error:?}");
        }
        assert_value(&format!("x{}", "² ".repeat(8)), 1.01, 1.01f64.powi(256));
        assert_eq!(value(&format!("{}x", "-".repeat(100_000)), 3.0), 3.0, "signs cost nothing");
    }

    /// Whatever is typed, reading it ends, never panics and points into the text.
    #[test]
    fn any_text_is_a_term_or_has_a_fault() {
        let pieces: Vec<&str> = "0 1 9 , . x X e π pi a b n K a=2| sin cos tan ln log log_ √ ∛ exp abs wurzel ( ) [ ] | + - − * · / ^ ² ⁻ ¹ ˣ ½ = y f(x)= a ä 😀 _ ₂"
            .split(' ')
            .chain([" ", "\n", "\u{0}", "\u{301}"])
            .collect();
        let mut rng = Rng(0x5EED);
        let mut valid = 0;
        for _ in 0..40_000 {
            let mut text = String::new();
            let len = rng.range(1.0, 60.0) as usize;
            for _ in 0..len {
                text.push_str(pieces[(rng.unit() * pieces.len() as f32) as usize]);
            }
            match Term::parse(&text) {
                Ok(term) => {
                    valid += 1;
                    let derivative = term.derivative();
                    for x in [f64::NAN, f64::INFINITY, -1e300, -1.0, 0.0, 1.0, 1e-300] {
                        term.evaluator().at(x);
                        derivative.evaluator().at(x);
                    }
                }
                Err(error) => assert!(error.at <= text.encode_utf16().count(), "{text:?}: {error:?}"),
            }
        }
        assert!(valid > 100, "only {valid} valid terms");
    }

    #[test]
    fn derivatives_match_difference_quotients() {
        let terms = [
            "7", "x", "-x", "2x²-3x+1", "0,5(x-2)(x+3)", "x^3/(x²+1)", "1/(x-2)", "(x+1)/3", "e^x", "xe^(-x²)", "2^x", "x^x", "sin(x)cos(2x)",
            "tan(x)", "sin²(x)", "arcsin(x/3)", "arccos(x/3)", "arctan(x²)", "sinh(x)", "cosh(x)", "tanh(x)", "ln(x)", "lg(x²+1)", "√x", "∛x",
            "|x-1|", "|sin(3x)|", "√(x²+1)/x", "ln(ln(x+2))", "x^2,5", "π^x-x^π",
        ];
        for text in terms {
            let term = Term::parse(text).expect(text);
            let (derivative, mut f) = (term.derivative(), term.evaluator());
            for x in [0.3, 0.9, 1.7, 2.6] {
                let h = 1e-5;
                let quotient = (f.at(x - 2.0 * h) - 8.0 * f.at(x - h) + 8.0 * f.at(x + h) - f.at(x + 2.0 * h)) / (12.0 * h);
                let got = derivative.evaluator().at(x);
                assert!((got - quotient).abs() <= 1e-7 * quotient.abs().max(1.0), "({text})' at {x}: {got}, expected {quotient}");
            }
        }
        let slope = |text: &str, x: f64| Term::parse(text).expect(text).derivative().evaluator().at(x);
        assert!(slope("|x|", 0.0).is_nan(), "a corner has no slope");
        assert!(slope("ln(x)", -1.0).is_nan(), "no slope where there is no function");
        assert_eq!(slope("x²", 0.0), 0.0);
        let second = Term::parse("ln(x)").expect("term").derivative().derivative();
        assert_eq!(second.evaluator().at(2.0), -0.25);
        assert!(second.evaluator().at(-2.0).is_nan());
    }

    /// The derivative of nested products stays small because it shares what they have in common.
    #[test]
    fn derivatives_grow_with_the_length_of_a_term() {
        let mut text = "x".to_owned();
        for _ in 0..60 {
            text = format!("(x+1/{text})");
        }
        let term = Term::parse(&text).expect("term");
        let (own, derived) = (term.operations(), term.derivative().operations());
        assert!(derived < 10 * own, "{own} operations became {derived}");
    }

    #[test]
    fn tangents_touch() {
        let term = Term::parse("0,5x²-3x+1").expect("term");
        let tangent = term.tangent(2.0).expect("tangent");
        assert_eq!([0.0, 2.0, 4.0].map(|x| tangent.evaluator().at(x)), [-1.0, -3.0, -5.0]);
        assert!(Term::parse("|x|").expect("term").tangent(0.0).is_none());
        assert!(Term::parse("√x").expect("term").tangent(0.0).is_none(), "vertical");
        assert!(Term::parse("ln(x)").expect("term").tangent(-1.0).is_none());
        assert!(term.tangent(f64::NAN).is_none());
        let place = |text: &str| Term::parse(text).expect(text).constant();
        assert_eq!(place("π/2"), Some(PI / 2.0));
        assert_eq!(place("-1,5"), Some(-1.5));
        assert_eq!((place("x+1"), place("1/0"), place("ln(-1)")), (None, None, None));
    }
}
