//! Splits a typed term into tokens: decimal commas and points, names without spaces between
//! them (`xe^x`, `2πx`), and the signs a phone keyboard or a copied text may contain.

use super::expr::Function;
use super::letters::Parameter;
use super::parse::{Fault, TermError};

/// The smallest units of a term.
#[derive(Clone, Copy, Debug, PartialEq)]
pub(super) enum Token {
    /// Digits, or a fraction sign such as `½`.
    Number(f64),
    /// `e` or `π`.
    Constant(f64),
    X,
    /// A letter that stands for a number.
    Letter(Parameter),
    Function(Function),
    /// A logarithm to the given base; `log` without one is the logarithm to base 10.
    Log(f64),
    Plus,
    Minus,
    Times,
    Over,
    Power,
    /// An exponent in raised characters: `²`, `⁻¹`, `ˣ`. With `x` it is `factor * x`.
    Raised { factor: f64, x: bool },
    /// An opening bracket, told by the one that closes it.
    Open(char),
    Close(char),
    /// `|`, which opens or closes depending on where it stands.
    Bar,
    End,
}

/// Everything that has a name. A name stands before the names it begins with. Letters that stand for
/// numbers come after all of them: `abs` is a name, `a*b*s` a product.
const NAMES: [(&str, Token); 26] = [
    ("arcsin", Token::Function(Function::Asin)),
    ("arccos", Token::Function(Function::Acos)),
    ("arctan", Token::Function(Function::Atan)),
    ("wurzel", Token::Function(Function::Sqrt)),
    ("betrag", Token::Function(Function::Abs)),
    ("sqrt", Token::Function(Function::Sqrt)),
    ("cbrt", Token::Function(Function::Cbrt)),
    ("asin", Token::Function(Function::Asin)),
    ("acos", Token::Function(Function::Acos)),
    ("atan", Token::Function(Function::Atan)),
    ("sinh", Token::Function(Function::Sinh)),
    ("cosh", Token::Function(Function::Cosh)),
    ("tanh", Token::Function(Function::Tanh)),
    ("sin", Token::Function(Function::Sin)),
    ("cos", Token::Function(Function::Cos)),
    ("tan", Token::Function(Function::Tan)),
    ("exp", Token::Function(Function::Exp)),
    ("abs", Token::Function(Function::Abs)),
    ("log", Token::Log(10.0)),
    ("ln", Token::Function(Function::Ln)),
    ("lg", Token::Log(10.0)),
    ("ld", Token::Log(2.0)),
    ("lb", Token::Log(2.0)),
    ("pi", Token::Constant(std::f64::consts::PI)),
    ("e", Token::Constant(std::f64::consts::E)),
    ("x", Token::X),
];

/// Reads tokens from the front of a term.
pub(super) struct Lexer<'a> {
    rest: &'a str,
    /// Position of `rest` in the term, counted like a Java string (UTF-16 units).
    at: usize,
    /// True when there is a space in front of the last token.
    pub spaced: bool,
    /// Where the letters begin that stand right before `rest`.
    letters: Option<usize>,
}

fn is_separator(c: char) -> bool {
    matches!(c, ',' | '.')
}

/// The digit a raised or lowered character stands for; `zero` is the first of its row.
fn shifted_digit(c: char, zero: char) -> Option<u32> {
    let digit = match c {
        '¹' if zero == '⁰' => 1,
        '²' if zero == '⁰' => 2,
        '³' if zero == '⁰' => 3,
        _ => (c as u32).checked_sub(zero as u32)?,
    };
    (digit < 10).then_some(digit)
}

/// Length of the start of `text` that names the function, as in `f(x) =` or `y =`.
fn definition_len(text: &str) -> usize {
    let Some(end) = text.find('=') else {
        return 0;
    };
    let name: String = text[..end].chars().filter(|c| !c.is_whitespace()).collect();
    let mut letters = name.strip_suffix("(x)").unwrap_or(&name).chars();
    let named = letters.next().is_some_and(|c| c.is_ascii_alphabetic()) && letters.all(|c| c.is_ascii_digit() || matches!(c, '\'' | '′'));
    if name.eq_ignore_ascii_case("y") || (named && name.ends_with("(x)")) {
        end + 1
    } else {
        0
    }
}

impl<'a> Lexer<'a> {
    pub fn new(term: &'a str) -> Lexer<'a> {
        let mut lexer = Lexer { rest: term, at: 0, spaced: false, letters: None };
        lexer.skip(definition_len(term));
        lexer
    }

    /// Moves on by `bytes`, which must end between two characters.
    fn skip(&mut self, bytes: usize) {
        let (passed, rest) = self.rest.split_at(bytes);
        self.at += passed.encode_utf16().count();
        self.rest = rest;
    }

    fn peek(&self) -> Option<char> {
        self.rest.chars().next()
    }

    /// Skips the characters for which `belongs` holds and returns them.
    fn take_while(&mut self, belongs: impl Fn(char) -> bool) -> &'a str {
        let text = self.rest;
        let len = text.find(|c| !belongs(c)).unwrap_or(text.len());
        self.skip(len);
        &text[..len]
    }

    fn fault<T>(&self, fault: Fault) -> Result<T, TermError> {
        Err(TermError { fault, at: self.at })
    }

    /// The next token and where it starts; [`Token::End`] once nothing is left.
    pub fn next(&mut self) -> Result<(Token, usize), TermError> {
        self.spaced = !self.take_while(char::is_whitespace).is_empty();
        let at = self.at;
        let letters = self.letters.take().filter(|_| !self.spaced);
        let Some(c) = self.peek() else {
            return Ok((Token::End, at));
        };
        let token = match c {
            '0'..='9' | ',' | '.' => return Ok((self.number()?, at)),
            '⁺' | '⁻' | 'ˣ' => return Ok((self.raised()?, at)),
            _ if shifted_digit(c, '⁰').is_some() => return Ok((self.raised()?, at)),
            _ if c.is_ascii_alphabetic() => {
                let start = letters.unwrap_or(at);
                let token = self.name(start)?;
                self.letters = matches!(token, Token::Letter(_)).then_some(start);
                return Ok((token, at));
            }
            '+' => Token::Plus,
            '-' | '−' | '–' | '‐' => Token::Minus,
            '*' | '·' | '×' | '⋅' | '∙' => Token::Times,
            '/' | ':' | '÷' | '∕' => Token::Over,
            '^' => Token::Power,
            '(' => Token::Open(')'),
            '[' => Token::Open(']'),
            ')' | ']' => Token::Close(c),
            '|' => Token::Bar,
            'π' => Token::Constant(std::f64::consts::PI),
            '√' => Token::Function(Function::Sqrt),
            '∛' => Token::Function(Function::Cbrt),
            '½' => Token::Number(0.5),
            '¼' => Token::Number(0.25),
            '¾' => Token::Number(0.75),
            '⅓' => Token::Number(1.0 / 3.0),
            '⅔' => Token::Number(2.0 / 3.0),
            _ => return self.fault(if c.is_alphabetic() { Fault::Name } else { Fault::Unexpected }),
        };
        self.skip(c.len_utf8());
        Ok((token, at))
    }

    /// Digits with at most one decimal sign, which needs digits behind it.
    fn number(&mut self) -> Result<Token, TermError> {
        let start = self.at;
        let whole = self.take_while(|c| c.is_ascii_digit());
        let mut text = whole.to_owned();
        if self.peek().is_some_and(is_separator) {
            let separator = self.at;
            let behind = &self.rest[1..];
            if !behind.starts_with(|c: char| c.is_ascii_digit()) {
                if whole.is_empty() {
                    return self.fault(Fault::Unexpected);
                }
                if behind.trim_start().is_empty() {
                    self.skip(self.rest.len());
                    return self.fault(Fault::Incomplete);
                }
                return Err(TermError { fault: Fault::Number, at: separator });
            }
            self.skip(1);
            text.push('.');
            text.push_str(self.take_while(|c| c.is_ascii_digit()));
            if self.peek().is_some_and(is_separator) {
                return self.fault(Fault::Number);
            }
        }
        match text.parse::<f64>() {
            Ok(value) if value.is_finite() => Ok(Token::Number(value)),
            _ => Err(TermError { fault: Fault::Number, at: start }),
        }
    }

    /// The longest known name at the front or, without one, a letter that stands for a number; more names
    /// may follow without a space. An unknown one begins with the letters before it, at `start`: in `si` the
    /// `s` is no number either.
    fn name(&mut self, start: usize) -> Result<Token, TermError> {
        let known = NAMES.iter().find(|(name, _)| self.rest.get(..name.len()).is_some_and(|text| text.eq_ignore_ascii_case(name)));
        let Some(&(name, token)) = known else {
            let Some(letter) = self.peek().and_then(Parameter::named) else {
                return Err(TermError { fault: Fault::Name, at: start });
            };
            self.skip(1);
            return Ok(Token::Letter(letter));
        };
        self.skip(name.len());
        if name == "log" {
            return self.base();
        }
        Ok(token)
    }

    /// The base behind `log`: `log_2`, `log₂` or `log2`.
    fn base(&mut self) -> Result<Token, TermError> {
        let marked = self.peek() == Some('_');
        if marked {
            self.skip(1);
        }
        let digits = self.take_while(|c| c.is_ascii_digit() || shifted_digit(c, '₀').is_some());
        if digits.is_empty() {
            return match (marked, self.peek()) {
                (false, _) => Ok(Token::Log(10.0)),
                (true, None) => self.fault(Fault::Incomplete),
                (true, Some(_)) => self.fault(Fault::Unexpected),
            };
        }
        let digit = |c: char| c.to_digit(10).or_else(|| shifted_digit(c, '₀')).unwrap_or(0);
        Ok(Token::Log(digits.chars().fold(0.0, |value, c| value * 10.0 + f64::from(digit(c)))))
    }

    /// An exponent in raised characters: a sign, digits and `ˣ`, each of them optional.
    fn raised(&mut self) -> Result<Token, TermError> {
        let signs = self.take_while(|c| matches!(c, '⁺' | '⁻'));
        let sign = if signs.chars().filter(|c| *c == '⁻').count() % 2 == 1 { -1.0 } else { 1.0 };
        let digits = self.take_while(|c| shifted_digit(c, '⁰').is_some());
        let x = self.peek() == Some('ˣ');
        if x {
            self.skip('ˣ'.len_utf8());
        }
        if digits.is_empty() && !x {
            return self.fault(if self.rest.trim_start().is_empty() { Fault::Incomplete } else { Fault::Unexpected });
        }
        let number = digits.chars().filter_map(|c| shifted_digit(c, '⁰')).fold(0.0, |value, digit| value * 10.0 + f64::from(digit));
        Ok(Token::Raised { factor: sign * if digits.is_empty() { 1.0 } else { number }, x })
    }
}
