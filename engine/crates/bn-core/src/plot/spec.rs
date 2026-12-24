//! The text that describes a plot; the format is documented at [`super`].

use super::expr::Term;
use crate::error::{EngineError, Result};
use crate::geom::{dvec2, DVec2};
use crate::model::WIDTH_RANGE;

/// Smallest distance of two ticks in pt, and most of them along one axis.
const MIN_TICK: f64 = 2.0;
const MAX_TICKS: f64 = 500.0;
/// Largest page coordinate, and longest axis, in pt.
const MAX_COORDINATE: f64 = 1e6;
const MAX_LENGTH: f64 = 1e4;

/// Colour and width of a line.
#[derive(Clone, Copy, Debug, PartialEq)]
pub(super) struct Ink {
    pub argb: u32,
    pub width: f32,
}

/// How a coordinate system lies on the page. The area is relative to the origin, y down.
#[derive(Clone, Copy, Debug, PartialEq)]
pub(super) struct Frame {
    pub origin: DVec2,
    /// Distance of two ticks to the right and up, in pt.
    pub tick: DVec2,
    /// What a tick stands for.
    pub unit: DVec2,
    pub left: f64,
    pub top: f64,
    pub right: f64,
    pub bottom: f64,
}

/// A graph to be drawn.
#[derive(Clone, Debug)]
pub(super) struct Graph {
    pub ink: Ink,
    pub dashed: bool,
    pub term: Term,
}

/// The name of a graph.
#[derive(Clone, Debug)]
pub(super) struct Name {
    pub argb: u32,
    pub letter: &'static str,
    pub term: Term,
}

/// Everything a description asks for.
#[derive(Clone, Debug)]
pub(super) struct Spec {
    pub frame: Frame,
    /// Ink of the axes, when they are to be drawn.
    pub axes: Option<Ink>,
    /// Decimal sign of the numbers.
    pub decimal: char,
    pub graphs: Vec<Graph>,
    /// Graphs with the width of their line that are not drawn, but keep writing away.
    pub avoided: Vec<(f64, Term)>,
    /// Left, top, right and bottom of where writing gives way to those, relative to the origin.
    pub within: Option<[f64; 4]>,
    pub names: Vec<Name>,
    /// The ink keeps its colours on every ground.
    pub exact: bool,
}

/// Letters that name graphs.
const LETTERS: [&str; 3] = ["f", "g", "h"];

/// The words of a line, and what is left of it as text.
struct Words<'a> {
    line: &'a str,
    rest: &'a str,
}

impl<'a> Words<'a> {
    fn new(line: &'a str) -> Words<'a> {
        Words { line, rest: line.trim() }
    }

    fn fail<T>(&self, what: &str) -> Result<T> {
        let start: String = self.line.chars().take(80).collect();
        Err(EngineError::arg(format!("{what} in the line {start:?} of a plot")))
    }

    fn word(&mut self) -> Result<&'a str> {
        if self.rest.is_empty() {
            return self.fail("something is missing");
        }
        let (word, rest) = self.rest.split_once(char::is_whitespace).unwrap_or((self.rest, ""));
        self.rest = rest.trim_start();
        Ok(word)
    }

    fn end(&self) -> Result<()> {
        if self.rest.is_empty() {
            Ok(())
        } else {
            self.fail("too much")
        }
    }

    fn number(&mut self) -> Result<f64> {
        let word = self.word()?;
        if word == "pi" {
            return Ok(std::f64::consts::PI);
        }
        match word.parse::<f64>() {
            Ok(value) if value.is_finite() => Ok(value),
            _ => self.fail("no number"),
        }
    }

    /// Exactly `N` numbers.
    fn numbers<const N: usize>(mut self) -> Result<[f64; N]> {
        let mut numbers = [0.0; N];
        for number in &mut numbers {
            *number = self.number()?;
        }
        self.end()?;
        Ok(numbers)
    }

    fn colour(&mut self) -> Result<u32> {
        let word = self.word()?;
        let is_colour = word.len() == 8 && word.bytes().all(|b| b.is_ascii_hexdigit());
        match is_colour.then_some(word).and_then(|w| u32::from_str_radix(w, 16).ok()) {
            Some(argb) => Ok(argb),
            None => self.fail("no colour"),
        }
    }

    fn width(&mut self) -> Result<f32> {
        let width = self.number()? as f32;
        if !(width.is_finite() && width > 0.0) {
            return self.fail("no width");
        }
        Ok(width.clamp(WIDTH_RANGE.0, WIDTH_RANGE.1))
    }

    fn ink(&mut self) -> Result<Ink> {
        Ok(Ink { argb: self.colour()?, width: self.width()? })
    }

    fn term(&self, text: &str) -> Result<Term> {
        Term::parse(text).or_else(|e| self.fail(&format!("{:?} at {} of the term", e.fault, e.at)))
    }

    /// What a graph shows that is described by the rest of the line. `None` for a tangent where
    /// there is none.
    fn shown(&self, kind: &str) -> Result<Option<Term>> {
        Ok(match kind {
            "tangent" => {
                let Some((place, term)) = self.rest.split_once(';') else {
                    return self.fail("no place and term");
                };
                let (place, term) = (self.term(place)?, self.term(term)?);
                place.constant().and_then(|x| term.tangent(x))
            }
            "derivative" => Some(self.term(self.rest)?.derivative()),
            _ => Some(self.term(self.rest)?),
        })
    }

    /// Ink, style and what the graph shows.
    fn graph(mut self, kind: &str) -> Result<Option<Graph>> {
        let ink = self.ink()?;
        let dashed = match self.word()? {
            "solid" => false,
            "dashed" => true,
            _ => return self.fail("neither solid nor dashed"),
        };
        Ok(self.shown(kind)?.map(|term| Graph { ink, dashed, term }))
    }

    /// Width and what the graph shows.
    fn avoided(mut self, kind: &str) -> Result<Option<(f64, Term)>> {
        let width = f64::from(self.width()?);
        Ok(self.shown(kind)?.map(|term| (width, term)))
    }

    /// Colour, letter and the graph that is named.
    fn name(mut self) -> Result<Name> {
        let argb = self.colour()?;
        let word = self.word()?;
        let Some(letter) = LETTERS.into_iter().find(|letter| *letter == word) else {
            return self.fail("no name");
        };
        Ok(Name { argb, letter, term: self.term(self.rest)? })
    }
}

/// Takes the value of a line that must be there exactly once.
fn once<T>(value: Option<T>, name: &str) -> Result<T> {
    value.ok_or_else(|| EngineError::arg(format!("a plot needs the line {name:?}")))
}

impl Spec {
    pub fn parse(text: &str) -> Result<Spec> {
        let (mut origin, mut ticks, mut units, mut area, mut within) = (None, None, None, None, None);
        let mut exact = false;
        let mut axes = None;
        let mut decimal = ',';
        let (mut graphs, mut avoided, mut names) = (Vec::new(), Vec::new(), Vec::new());
        for line in text.lines().filter(|line| !line.trim().is_empty()) {
            let mut words = Words::new(line);
            let name = words.word()?;
            let twice = match name {
                "origin" => origin.replace(words.numbers::<2>()?).is_some(),
                "ticks" => ticks.replace(words.numbers::<2>()?).is_some(),
                "units" => units.replace(words.numbers::<2>()?).is_some(),
                "area" => area.replace(words.numbers::<4>()?).is_some(),
                "within" => within.replace(words.numbers::<4>()?).is_some(),
                "exact" => {
                    words.end()?;
                    std::mem::replace(&mut exact, true)
                }
                "axes" => {
                    let ink = words.ink()?;
                    words.end()?;
                    axes.replace(ink).is_some()
                }
                "decimal" => {
                    decimal = match words.word()? {
                        "," => ',',
                        "." => '.',
                        _ => return words.fail("no decimal sign"),
                    };
                    words.end()?;
                    false
                }
                "graph" | "derivative" | "tangent" => {
                    graphs.extend(words.graph(name)?);
                    false
                }
                "avoid" | "avoid-derivative" | "avoid-tangent" => {
                    avoided.extend(words.avoided(name.trim_start_matches("avoid-"))?);
                    false
                }
                "name" => {
                    names.push(words.name()?);
                    false
                }
                _ => return words.fail("an unknown word"),
            };
            if twice {
                return Err(EngineError::arg(format!("a plot has the line {name:?} twice")));
            }
        }
        let [x, y] = once(origin, "origin")?;
        let [l, t, r, b] = once(area, "area")?;
        let ([dx, dy], [ux, uy]) = (once(ticks, "ticks")?, once(units, "units")?);
        let frame =
            Frame { origin: dvec2(x, y), tick: dvec2(dx, dy), unit: dvec2(ux, uy), left: l - x, top: t - y, right: r - x, bottom: b - y };
        frame.validate(axes.is_some())?;
        let within = within.map(|[l, t, r, b]| [l - x, t - y, r - x, b - y]);
        Ok(Spec { frame, axes, decimal, graphs, avoided, within, names, exact })
    }
}

impl Frame {
    fn validate(&self, with_axes: bool) -> Result<()> {
        let corners = [self.origin.x, self.origin.y, self.left, self.top, self.right, self.bottom];
        if corners.iter().any(|v| v.abs() > MAX_COORDINATE) {
            return Err(EngineError::arg("a plot must lie on the page"));
        }
        if !(self.left < self.right && self.top < self.bottom) {
            return Err(EngineError::arg("the area of a plot is empty"));
        }
        if !(self.unit.x > 0.0 && self.unit.y > 0.0) {
            return Err(EngineError::arg("the units of a plot must be positive"));
        }
        let (width, height) = (self.right - self.left, self.bottom - self.top);
        if width.max(height) > MAX_LENGTH {
            return Err(EngineError::arg("the area of a plot is too large"));
        }
        if !(self.tick.x >= (width / MAX_TICKS).max(MIN_TICK) && self.tick.y >= (height / MAX_TICKS).max(MIN_TICK)) {
            return Err(EngineError::arg("the ticks of a plot are too close"));
        }
        if with_axes && !(self.left <= 0.0 && self.right >= 0.0 && self.top <= 0.0 && self.bottom >= 0.0) {
            return Err(EngineError::arg("the origin of axes must lie in their area"));
        }
        Ok(())
    }
}
