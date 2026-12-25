//! Letters that stand for a number, as `a` does in `a·x²`: one gives them a value and changes it with a
//! slider ([`super::slider`]).
//!
//! In the description of a plot the values have lines of their own. Everywhere else they travel in
//! front of the term: `a=1.5|b=-2|a*x^2+b`.

/// The letters in the order of their numbers, which ink remembers. `e`, `x`, `y`, `f`, `g` and `h` mean
/// something else, and the others are none of these: `i`, `j`, `l`, `o`, `u`, `v`, `w`, `z`.
const SYMBOLS: [char; 12] = ['a', 'b', 'c', 'd', 'k', 'm', 'n', 'p', 'q', 'r', 's', 't'];
/// Most letters of a term, and of a plot.
pub(super) const MOST: usize = 5;

/// A letter that stands for a number.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub(super) struct Parameter(u8);

impl Parameter {
    /// The one that is written like this, small or as a capital.
    pub fn named(symbol: char) -> Option<Parameter> {
        SYMBOLS.iter().position(|other| *other == symbol.to_ascii_lowercase()).and_then(Parameter::numbered)
    }

    pub fn numbered(number: usize) -> Option<Parameter> {
        (number < SYMBOLS.len()).then_some(Parameter(number as u8))
    }

    pub fn number(self) -> usize {
        usize::from(self.0)
    }

    pub fn symbol(self) -> char {
        SYMBOLS[self.number()]
    }
}

/// What the letters stand for. One without a value counts 1.
#[derive(Clone, Copy, Debug, PartialEq)]
pub(super) struct Values([f64; SYMBOLS.len()]);

impl Default for Values {
    fn default() -> Values {
        Values([1.0; SYMBOLS.len()])
    }
}

impl Values {
    pub fn of(&self, letter: Parameter) -> f64 {
        self.0[letter.number()]
    }

    pub fn set(&mut self, letter: Parameter, value: f64) {
        // There is only one 0.
        self.0[letter.number()] = value + 0.0;
    }

    /// The values in front of a term, any number of `letter=number|` without spaces and with a decimal
    /// point, and the term behind them. A number may have an exponent, as Kotlin writes `5.0E-4`. The
    /// last value of a letter counts.
    pub fn split(text: &str) -> (Values, &str) {
        let mut values = Values::default();
        let mut rest = text;
        while let Some((letter, value, behind)) = first_value(rest) {
            values.set(letter, value);
            rest = behind;
        }
        (values, rest)
    }
}

/// The value at the front of `text` and what follows it.
fn first_value(text: &str) -> Option<(Parameter, f64, &str)> {
    let mut signs = text.chars();
    let letter = Parameter::named(signs.next()?)?;
    let (number, behind) = signs.as_str().strip_prefix('=')?.split_once('|')?;
    let (digits, exponent) = number.split_once(['e', 'E']).unwrap_or((number, "0"));
    let is_whole = !exponent.contains('.') && plain_number(exponent).is_some();
    let value = plain_number(digits).filter(|_| is_whole).and_then(|_| number.parse().ok()).filter(|value: &f64| value.is_finite());
    Some((letter, value?, behind))
}

/// A number of digits with at most one decimal point between them and a minus sign in front.
pub(super) fn plain_number(text: &str) -> Option<f64> {
    let digits = text.strip_prefix('-').unwrap_or(text);
    let (whole, rest) = digits.split_once('.').unwrap_or((digits, "0"));
    let is_number = [whole, rest].iter().all(|digits| !digits.is_empty() && digits.bytes().all(|b| b.is_ascii_digit()));
    is_number.then(|| text.parse().ok()).flatten().filter(|value: &f64| value.is_finite())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn values_stand_in_front_of_a_term() {
        let letter = |symbol: char| Parameter::named(symbol).expect("a letter");
        let (values, term) = Values::split("a=1.5|b=-2|a*x^2+b");
        assert_eq!((term, values.of(letter('a')), values.of(letter('b')), values.of(letter('c'))), ("a*x^2+b", 1.5, -2.0, 1.0));
        let (values, term) = Values::split("K=0.25|k=7||x|");
        assert_eq!((term, values.of(letter('k'))), ("|x|", 7.0), "the last one counts, and a bar may follow");
        assert!(Values::split("a=-0|a").0.of(letter('a')).is_sign_positive());
        for (written, value) in [("5.0E-4", 0.0005), ("-1.0E-9", -1e-9), ("1e3", 1000.0), ("1.25E7", 12_500_000.0), ("0.0E-300", 0.0)] {
            assert_eq!(Values::split(&format!("a={written}|x")).0.of(letter('a')), value, "{written}");
        }
        for none in ["", "a", "a*x|b|", "a=|x|", "a=1,5|x", "a= 1|x", " a=1|x", "a=1e|x", "a=e3|x", "a=1e3.0|x", "a=1e+3|x", "a=1e3e3|x", "a=1e999|x", "a=1.|x", "a=.5|x", "a=--1|x", "a=-|x", "a=+1|x", "e=1|x", "x=1|x", "y=1|x", "ä=1|x", "a=1", "a=inf|x", "a=1.5.2|x"] {
            assert_eq!(Values::split(none), (Values::default(), none), "{none}");
        }
        assert_eq!(Values::split(&format!("a={}|x", "9".repeat(400))).1.len(), 404, "no such number");
        assert_eq!(Values::split(&("a=1|".repeat(50_000) + "x")).1, "x");
    }

    #[test]
    fn letters_have_numbers() {
        for (i, symbol) in SYMBOLS.into_iter().enumerate() {
            let letter = Parameter::named(symbol).expect("a letter");
            assert_eq!((letter.number(), letter.symbol(), Parameter::named(symbol.to_ascii_uppercase())), (i, symbol, Some(letter)));
        }
        // Ink on somebody's page says these numbers: none of them may ever change.
        let written = [('a', 0), ('b', 1), ('c', 2), ('d', 3), ('k', 4), ('m', 5), ('n', 6), ('p', 7), ('q', 8), ('r', 9), ('s', 10), ('t', 11)];
        assert!(written.into_iter().all(|(symbol, number)| Parameter::named(symbol).map(Parameter::number) == Some(number)));
        assert!("efghijlouvwxyzαä1".chars().all(|c| Parameter::named(c).is_none()));
        assert_eq!(Parameter::numbered(SYMBOLS.len()), None);
    }
}
