//! The text that describes a plot; the format is documented at [`super`].

use std::f64::consts::PI;

use super::expr::Term;
use super::letters::{Parameter, Values, MOST};
use super::memory::short;
use super::parse::{Fault, TermError};
use super::slider::Slider;
use crate::error::{EngineError, Result};
use crate::geom::{dvec2, DVec2};
use crate::model::WIDTH_RANGE;

/// Smallest distance of two ticks in pt, and most of them along one axis.
const MIN_TICK: f64 = 2.0;
const MAX_TICKS: f64 = 500.0;
/// Largest page coordinate, and longest axis, in pt.
const MAX_COORDINATE: f64 = 1e6;
const MAX_LENGTH: f64 = 1e4;

/// By how much a plot may have been stretched since it was drawn, at most.
const MAX_STRETCH: f64 = 1e3;
/// Width of a cross that only keeps writing away.
pub(super) const MARK_WIDTH: f64 = 1.1;
/// Lengths of the unstretched plot in pt have so many decimals, and those of its ticks, which add up.
/// So what is left of a rounding, when a plot comes back from the page, never decides whether
/// there is room for a number, and everything is written where it was.
pub(super) const LENGTH_DECIMALS: i32 = 3;
pub(super) const TICK_DECIMALS: i32 = 6;
/// Most bytes of what the app keeps in a plot.
const MAX_KEPT: usize = 160;
/// Largest value of a letter, and most decimals of one that is remembered.
const MAX_VALUE: f64 = 1e6;
pub(super) const VALUE_DECIMALS: i32 = 4;

/// Colour and width of a line.
#[derive(Clone, Copy, Debug, PartialEq)]
pub(super) struct Ink {
    pub argb: u32,
    pub width: f32,
}

/// How a coordinate system lies on the page. All lengths are those before it was stretched; the
/// area is relative to the origin, y down.
#[derive(Clone, Copy, Debug, PartialEq)]
pub(super) struct Frame {
    pub origin: DVec2,
    /// How much longer everything is on the page.
    pub stretch: DVec2,
    /// Distance of two ticks to the right and up, in pt.
    pub tick: DVec2,
    /// What a tick stands for.
    pub unit: DVec2,
    pub left: f64,
    pub top: f64,
    pub right: f64,
    pub bottom: f64,
}

/// What a curve shows.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(super) enum Kind {
    Graph,
    Derivative,
    Tangent,
}

/// What a curve shows, as it is written.
#[derive(Clone, Debug, PartialEq)]
pub(super) struct Shown {
    pub kind: Kind,
    /// Where a tangent touches, empty for the others.
    pub place: String,
    pub term: String,
    /// The letters of the term that stand for numbers, in the order of their first appearance.
    pub letters: Vec<(Parameter, f64)>,
}

/// A function as it is drawn.
#[derive(Clone, Debug)]
pub(super) struct Function {
    pub term: Term,
    /// The function of which it is the derivative.
    pub of: Option<Term>,
}

/// A graph to be drawn.
#[derive(Clone, Debug)]
pub(super) struct Graph {
    pub ink: Ink,
    pub dashed: bool,
    pub shown: Shown,
    pub function: Function,
    /// Stretches of x that have been rubbed out.
    pub gaps: Vec<[f64; 2]>,
}

/// A cross on a graph or, without ink, only its place.
#[derive(Clone, Debug)]
pub(super) struct Mark {
    pub ink: Option<Ink>,
    /// The graph as it is written, and where the cross stands on it.
    pub shown: Shown,
    pub function: Function,
    pub x: f64,
}

/// The name of a graph: f, g, h, or one of them with a prime.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub(super) struct Letter(pub usize);

/// Names of graphs, in their order.
pub(super) const LETTERS: [&str; 6] = ["f", "g", "h", "f′", "g′", "h′"];

/// The name of a graph.
#[derive(Clone, Debug)]
pub(super) struct Name {
    pub argb: u32,
    pub letter: Letter,
    pub term: Term,
    /// The term as it is written.
    pub text: String,
    /// The letters of the term that stand for numbers.
    pub letters: Vec<Parameter>,
}

/// One of the two axes.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub(super) enum Side {
    X,
    Y,
}

/// What a line of a plot belongs to.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub(super) enum Key {
    Axis(Side),
    /// The tick with this number, counted from the origin.
    Tick(Side, i64),
    /// The `x` or `y` at the tip.
    AxisName(Side),
    /// What is written at the tick with this number.
    Number(Side, i64),
    /// The graph with this index.
    Curve(usize),
    /// The cross with this index.
    Mark(usize),
    Name(Letter),
    /// The line of the slider of a letter.
    Rail(Parameter),
    /// Its tick with this number, counted from its 0.
    Notch(Parameter, i64),
    /// What is written at that tick.
    NotchNumber(Parameter, i64),
    /// The name and the value above it.
    Value(Parameter),
    /// The knob at the value.
    Ring(Parameter),
    /// All of the slider.
    Slider(Parameter),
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
    pub avoided: Vec<(f64, Function)>,
    /// Left, top, right and bottom of where writing gives way to those, relative to the origin.
    pub within: Option<[f64; 4]>,
    pub marks: Vec<Mark>,
    pub names: Vec<Name>,
    /// What the letters stand for that are in the terms or have a slider.
    pub letters: Vec<(Parameter, f64)>,
    pub sliders: Vec<Slider>,
    /// What has been rubbed out.
    pub without: Vec<Key>,
    /// Words of the app that the plot remembers and nothing here reads.
    pub kept: String,
    /// The ink keeps its colours on every ground.
    pub exact: bool,
}

impl Kind {
    const ALL: [Kind; 3] = [Kind::Graph, Kind::Derivative, Kind::Tangent];

    pub fn word(self) -> &'static str {
        match self {
            Kind::Graph => "graph",
            Kind::Derivative => "derivative",
            Kind::Tangent => "tangent",
        }
    }

    fn named(word: &str) -> Option<Kind> {
        Kind::ALL.into_iter().find(|kind| kind.word() == word)
    }
}

impl Function {
    /// `term` or its derivative.
    pub fn new(kind: Kind, term: Term) -> Function {
        match kind {
            Kind::Derivative => Function { term: term.derivative(), of: Some(term) },
            Kind::Graph | Kind::Tangent => Function { term, of: None },
        }
    }
}

impl Shown {
    /// What is written like this when the letters have these values, and the function: `None` for a
    /// tangent where there is none.
    pub fn read(kind: Kind, place: &str, term: &str, values: &Values) -> std::result::Result<(Shown, Option<Function>), TermError> {
        let (function, letters) = Term::read(values, term, false)?;
        let shown = Shown { kind, place: place.into(), term: term.into(), letters: letters.into_iter().map(|letter| (letter, values.of(letter))).collect() };
        if kind != Kind::Tangent {
            return Ok((shown, Some(Function::new(kind, function))));
        }
        let line = place_of(place)?.and_then(|x| function.tangent(x));
        Ok((shown, line.map(|line| Function::new(kind, line))))
    }
}

/// The place of a tangent or a cross, `None` when it is no fixed number. A letter in it is a mistake.
pub(super) fn place_of(text: &str) -> std::result::Result<Option<f64>, TermError> {
    let (term, letters) = Term::read(&Values::default(), text, false)?;
    match letters.is_empty() {
        true => Ok(term.constant()),
        false => Err(TermError { fault: Fault::Name, at: 0 }),
    }
}

impl Letter {
    /// The name that is written like this, with a prime or an apostrophe.
    pub fn named(word: &str) -> Option<Letter> {
        let word = word.replace('\'', "′");
        LETTERS.into_iter().position(|letter| letter == word).map(Letter)
    }

    pub fn text(self) -> &'static str {
        LETTERS[self.0]
    }

    /// The name as it is written in a description.
    fn plain(self) -> String {
        self.text().replace('′', "'")
    }

    /// What it names of its term: a prime stands for the derivative.
    pub fn kind(self) -> Kind {
        if self.0 < LETTERS.len() / 2 {
            Kind::Graph
        } else {
            Kind::Derivative
        }
    }
}

impl Key {
    /// The words that stand for it behind `without`, `None` for what is told in another way.
    pub fn words(self) -> Option<String> {
        let side = |side: Side| if side == Side::X { "x" } else { "y" };
        match self {
            Key::Tick(at, k) => Some(format!("{}-tick {k}", side(at))),
            Key::Number(at, k) => Some(format!("{} {k}", side(at))),
            Key::AxisName(at) => Some(side(at).into()),
            Key::Name(letter) => Some(letter.plain()),
            Key::Notch(letter, k) => Some(format!("{} tick {k}", letter.symbol())),
            Key::NotchNumber(letter, k) => Some(format!("{} number {k}", letter.symbol())),
            Key::Value(letter) => Some(format!("{} name", letter.symbol())),
            Key::Ring(letter) => Some(format!("{} ring", letter.symbol())),
            Key::Slider(letter) => Some(format!("{} slider", letter.symbol())),
            Key::Axis(_) | Key::Curve(_) | Key::Mark(_) | Key::Rail(_) => None,
        }
    }

    /// The letter to whose slider it belongs.
    pub fn slider(self) -> Option<Parameter> {
        match self {
            Key::Rail(letter) | Key::Notch(letter, _) | Key::NotchNumber(letter, _) | Key::Value(letter) | Key::Ring(letter) | Key::Slider(letter) => {
                Some(letter)
            }
            _ => None,
        }
    }
}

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
            return Ok(PI);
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

    fn whole_number(&mut self) -> Result<i64> {
        self.word()?.parse().or_else(|_| self.fail("no whole number"))
    }

    fn letter(&mut self) -> Result<Parameter> {
        let mut signs = self.word()?.chars();
        match (signs.next().and_then(Parameter::named), signs.next()) {
            (Some(letter), None) => Ok(letter),
            _ => self.fail("no letter that stands for a number"),
        }
    }

    /// What a term gave, or the mistake in it.
    fn read<T>(&self, read: std::result::Result<T, TermError>) -> Result<T> {
        read.or_else(|e| self.fail(&format!("{:?} at {} of the term", e.fault, e.at)))
    }

    /// The place in front of a semicolon and the term behind it.
    fn place(&self) -> Result<(&'a str, &'a str)> {
        match self.rest.split_once(';') {
            Some((place, term)) => Ok((place.trim(), term.trim())),
            None => self.fail("no place and term"),
        }
    }

    /// What a graph shows that is described by the rest of the line. `None` for a tangent where
    /// there is none.
    fn shown(&self, kind: Kind, values: &Values) -> Result<Option<(Shown, Function)>> {
        let (place, term) = if kind == Kind::Tangent { self.place()? } else { ("", self.rest) };
        let (shown, function) = self.read(Shown::read(kind, place, term, values))?;
        Ok(function.map(|function| (shown, function)))
    }

    /// Ink, style and what the graph shows.
    fn graph(mut self, kind: Kind, values: &Values) -> Result<Option<Graph>> {
        let ink = self.ink()?;
        let dashed = match self.word()? {
            "solid" => false,
            "dashed" => true,
            _ => return self.fail("neither solid nor dashed"),
        };
        Ok(self.shown(kind, values)?.map(|(shown, function)| Graph { ink, dashed, shown, function, gaps: Vec::new() }))
    }

    /// Width and what the graph shows.
    fn avoided(mut self, kind: Kind, values: &Values) -> Result<Option<(f64, Function)>> {
        let width = f64::from(self.width()?);
        Ok(self.shown(kind, values)?.map(|(_, function)| (width, function)))
    }

    /// Ink, when the cross has some, its place and the graph on which it stands. `None` when the place
    /// is no fixed number.
    fn mark(mut self, kind: Kind, drawn: bool, values: &Values) -> Result<Option<Mark>> {
        let ink = if drawn { Some(self.ink()?) } else { None };
        let (place, term) = self.place()?;
        let x = self.read(place_of(place))?;
        let (shown, function) = self.read(Shown::read(kind, place, term, values))?;
        Ok(x.zip(function).map(|(x, function)| Mark { ink, shown, function, x }))
    }

    /// Colour, letter and the graph that is named.
    fn name(mut self, values: &Values) -> Result<Name> {
        let argb = self.colour()?;
        let Some(letter) = Letter::named(self.word()?) else {
            return self.fail("no name");
        };
        let (term, letters) = self.read(Term::read(values, self.rest, false))?;
        Ok(Name { argb, letter, term, text: self.rest.into(), letters })
    }

    /// A letter and what it stands for.
    fn value(mut self) -> Result<(Parameter, f64)> {
        let (letter, value) = (self.letter()?, self.number()?);
        self.end()?;
        if value.abs() > MAX_VALUE {
            return self.fail("too large a number");
        }
        // One that went through a calculation still counts as what it was.
        let near = settled(value, VALUE_DECIMALS);
        Ok((letter, if (value - near).abs() <= 1e-9 { near } else { value } + 0.0))
    }

    /// Ink, letter, the ends in ticks, what a tick stands for, the place of the 0 and, unless it is 1, how
    /// much longer the slider is than it was drawn.
    fn slider(mut self) -> Result<Slider> {
        let (ink, letter) = (self.ink()?, self.letter()?);
        let (from, to, unit) = (self.whole_number()?, self.whole_number()?, self.number()?);
        let origin = dvec2(self.number()?, self.number()?);
        let stretch = if self.rest.is_empty() { dvec2(1.0, 1.0) } else { dvec2(self.number()?, self.number()?) };
        self.end()?;
        let slider = Slider { letter, ink, from, to, unit, origin, stretch, gaps: Vec::new() };
        let is_possible = slider.is_possible() && origin.x.abs().max(origin.y.abs()) <= MAX_COORDINATE && is_stretch(stretch);
        if is_possible {
            Ok(slider)
        } else {
            self.fail("no such slider")
        }
    }

    /// The rest of the line as it is: signs that every text can hold, and not too many.
    fn kept(self) -> Result<String> {
        let is_plain = self.rest.bytes().all(|b| (0x20..0x7F).contains(&b));
        match !self.rest.is_empty() && is_plain && self.rest.len() <= MAX_KEPT {
            true => Ok(self.rest.into()),
            false => self.fail("nothing that can be kept"),
        }
    }

    /// Start and end of a stretch of x.
    fn gap(self) -> Result<[f64; 2]> {
        let line = Words { ..self };
        let [from, to] = self.numbers()?;
        if from > to {
            return line.fail("a gap that ends before it starts");
        }
        Ok([from, to])
    }

    /// What has been rubbed out: a number (`x 3`), a tick (`x-tick 3`), the name of an axis (`x`) or of a
    /// graph (`f`), something of a slider (`a ring`, `a name`, `a tick 3`, `a number 3`) or all of it
    /// (`a slider`).
    fn without(mut self) -> Result<Key> {
        let mut words = Words { ..self };
        if let Ok(letter) = words.letter() {
            let key = match words.word()? {
                "slider" => Key::Slider(letter),
                "ring" => Key::Ring(letter),
                "name" => Key::Value(letter),
                "tick" => Key::Notch(letter, words.whole_number()?),
                "number" => Key::NotchNumber(letter, words.whole_number()?),
                _ => return words.fail("nothing that could be missing"),
            };
            words.end()?;
            return Ok(key);
        }
        let word = self.word()?;
        if let Some(letter) = Letter::named(word) {
            self.end()?;
            return Ok(Key::Name(letter));
        }
        let (side, is_tick) = match word {
            "x" => (Side::X, false),
            "y" => (Side::Y, false),
            "x-tick" => (Side::X, true),
            "y-tick" => (Side::Y, true),
            _ => return self.fail("nothing that could be missing"),
        };
        if self.rest.is_empty() && !is_tick {
            return Ok(Key::AxisName(side));
        }
        let Ok(k) = self.word()?.parse::<i64>() else {
            return self.fail("no number of a tick");
        };
        self.end()?;
        Ok(if is_tick { Key::Tick(side, k) } else { Key::Number(side, k) })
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
        let (mut axes, mut stretch, mut kept) = (None, None, None);
        let mut decimal = ',';
        let (mut graphs, mut avoided, mut names) = (Vec::<Graph>::new(), Vec::new(), Vec::new());
        let (mut marks, mut without) = (Vec::new(), Vec::new());
        let (mut values, mut letters, mut sliders) = (Values::default(), Vec::<(Parameter, f64)>::new(), Vec::<Slider>::new());
        // What stands right before this line that can have gaps.
        let mut behind = Behind::Nothing;
        for line in text.lines().filter(|line| !line.trim().is_empty()) {
            let mut words = Words::new(line);
            let name = words.word()?;
            if name == "gap" {
                let gaps = match behind {
                    Behind::Nothing => return words.fail("no graph before the gap"),
                    Behind::NoGraph => continue,
                    Behind::Graph => graphs.last_mut().map(|graph| &mut graph.gaps),
                    Behind::Slider => sliders.last_mut().map(|slider| &mut slider.gaps),
                };
                let gap = words.gap()?;
                gaps.into_iter().for_each(|gaps| gaps.push(gap));
                continue;
            }
            behind = Behind::Nothing;
            let twice = match name {
                "origin" => origin.replace(words.numbers::<2>()?).is_some(),
                "ticks" => ticks.replace(words.numbers::<2>()?).is_some(),
                "units" => units.replace(words.numbers::<2>()?).is_some(),
                "area" => area.replace(words.numbers::<4>()?).is_some(),
                "within" => within.replace(words.numbers::<4>()?).is_some(),
                "stretch" => stretch.replace(words.numbers::<2>()?).is_some(),
                "keep" => kept.replace(words.kept()?).is_some(),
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
                "mark" | "mark-derivative" | "avoid-mark" | "avoid-mark-derivative" => {
                    let kind = if name.ends_with("derivative") { Kind::Derivative } else { Kind::Graph };
                    marks.extend(words.mark(kind, name.starts_with("mark"), &values)?);
                    false
                }
                "without" => {
                    without.push(words.without()?);
                    false
                }
                "name" => {
                    names.push(words.name(&values)?);
                    false
                }
                "let" => {
                    let line = Words::new(line);
                    let (letter, value) = words.value()?;
                    let used = letters_in(&graphs, &marks, &names);
                    if letters.iter().any(|(other, _)| *other == letter) || used.contains(&letter) {
                        return line.fail("a letter that has a value already");
                    }
                    values.set(letter, value);
                    letters.push((letter, value));
                    false
                }
                "slider" => {
                    let slider = words.slider()?;
                    let is_new = !sliders.iter().any(|other| other.letter == slider.letter);
                    if !(is_new && letters.iter().any(|(letter, _)| *letter == slider.letter)) {
                        return Words::new(line).fail("a letter without a value, or with two sliders");
                    }
                    sliders.push(slider);
                    behind = Behind::Slider;
                    false
                }
                "avoid" | "avoid-derivative" | "avoid-tangent" => {
                    let kind = name.strip_prefix("avoid-").and_then(Kind::named).unwrap_or(Kind::Graph);
                    avoided.extend(words.avoided(kind, &values)?);
                    false
                }
                _ => {
                    let Some(kind) = Kind::named(name) else {
                        return words.fail("an unknown word");
                    };
                    let graph = words.graph(kind, &values)?;
                    behind = if graph.is_some() { Behind::Graph } else { Behind::NoGraph };
                    graphs.extend(graph);
                    false
                }
            };
            if twice {
                return Err(EngineError::arg(format!("a plot has the line {name:?} twice")));
            }
        }
        let [x, y] = once(origin, "origin")?;
        let [l, t, r, b] = once(area, "area")?;
        let ([dx, dy], [ux, uy]) = (once(ticks, "ticks")?, once(units, "units")?);
        let [sx, sy] = stretch.unwrap_or([1.0, 1.0]);
        if !is_stretch(dvec2(sx, sy)) {
            return Err(EngineError::arg("a plot cannot be stretched that much"));
        }
        let relative = |[l, t, r, b]: [f64; 4]| [(l - x) / sx, (t - y) / sy, (r - x) / sx, (b - y) / sy].map(|v| settled(v, LENGTH_DECIMALS));
        let [left, top, right, bottom] = relative([l, t, r, b]);
        let (tick, unit) = (dvec2(settled(dx / sx, TICK_DECIMALS), settled(dy / sy, TICK_DECIMALS)), dvec2(ux, uy));
        let frame = Frame { origin: dvec2(x, y), stretch: dvec2(sx, sy), tick, unit, left, top, right, bottom };
        frame.validate(axes.is_some())?;
        // A letter without a value counts 1, and one that nothing needs is forgotten.
        let used = letters_in(&graphs, &marks, &names);
        for letter in used {
            if !letters.iter().any(|(other, _)| *other == letter) {
                letters.push((letter, values.of(letter)));
            }
        }
        if letters.len() > MOST {
            return Err(EngineError::arg("a plot has too many letters that stand for numbers"));
        }
        let (within, kept) = (within.map(relative), kept.unwrap_or_default());
        let mut spec = Spec { frame, axes, decimal, graphs, avoided, within, marks, names, letters, sliders, without, kept, exact };
        spec.forget_unused();
        Ok(spec)
    }
}

/// What the line before can have gaps for.
enum Behind {
    Nothing,
    /// A tangent where there is none.
    NoGraph,
    Graph,
    Slider,
}

/// The letters in the terms of these, in the order of their first appearance.
fn letters_in(graphs: &[Graph], marks: &[Mark], names: &[Name]) -> Vec<Parameter> {
    let shown = graphs.iter().map(|graph| &graph.shown).chain(marks.iter().map(|mark| &mark.shown));
    let all = shown.flat_map(|shown| shown.letters.iter().map(|(letter, _)| *letter)).chain(names.iter().flat_map(|name| name.letters.iter().copied()));
    let mut letters = Vec::new();
    for letter in all {
        if !letters.contains(&letter) {
            letters.push(letter);
        }
    }
    letters
}

pub(super) fn is_stretch(stretch: DVec2) -> bool {
    stretch.x.min(stretch.y) >= 1.0 / MAX_STRETCH && stretch.x.max(stretch.y) <= MAX_STRETCH
}

impl Spec {
    /// Forgets the values of letters that are in no term and have no slider.
    pub fn forget_unused(&mut self) {
        let used = letters_in(&self.graphs, &self.marks, &self.names);
        self.letters.retain(|(letter, _)| used.contains(letter) || self.sliders.iter().any(|slider| slider.letter == *letter));
    }

    /// What a letter stands for.
    pub fn value(&self, letter: Parameter) -> f64 {
        self.letters.iter().find(|(other, _)| *other == letter).map_or(1.0, |(_, value)| *value)
    }

    /// Whether this part of a slider has been rubbed out, alone or with all of it.
    pub fn is_rubbed_out(&self, key: Key) -> bool {
        self.without.contains(&key) || key.slider().is_some_and(|letter| self.without.contains(&Key::Slider(letter)))
    }

    /// Fails when a value cannot stay on the page as it is: it has too many decimals to be remembered, or
    /// the knob would not stand on the line of its slider.
    pub fn check_values(&self) -> Result<()> {
        for (letter, value) in &self.letters {
            let is_beside = |slider: &&Slider| slider.letter == *letter && !slider.contains(*value) && !self.without.contains(&Key::Slider(*letter));
            if settled(*value, VALUE_DECIMALS) != *value || self.sliders.iter().any(|slider| is_beside(&slider)) {
                return Err(EngineError::arg(format!("{} cannot stay {value}", letter.symbol())));
            }
        }
        Ok(())
    }
}

/// A number in a description, rounded where nothing depends on it.
pub(super) fn number(value: f64) -> String {
    short(value, 9)
}

impl Spec {
    /// The description of the plot, one line per item as [`Spec::parse`] takes it. What only keeps
    /// writing away is left out.
    pub fn text(&self) -> String {
        let frame = &self.frame;
        let (from, to) = (frame.on_page(dvec2(frame.left, frame.top)), frame.on_page(dvec2(frame.right, frame.bottom)));
        let tick = dvec2(frame.tick.x * frame.stretch.x, frame.tick.y * frame.stretch.y);
        let mut text = String::new();
        let mut line = |name: &str, words: &[String]| text += &format!("{name} {}\n", words.join(" "));
        line("origin", &[frame.origin.x, frame.origin.y].map(number));
        line("ticks", &[tick.x, tick.y].map(number));
        line("units", &[frame.unit.x, frame.unit.y].map(|unit| if unit == PI { "pi".into() } else { unit.to_string() }));
        line("area", &[from.x, from.y, to.x, to.y].map(number));
        if frame.stretch != dvec2(1.0, 1.0) {
            line("stretch", &[frame.stretch.x, frame.stretch.y].map(number));
        }
        let ink = |ink: Ink| format!("{:08x} {}", ink.argb, ink.width);
        if let Some(axes) = self.axes {
            line("axes", &[ink(axes)]);
        }
        line("decimal", &[self.decimal.into()]);
        for (letter, value) in &self.letters {
            line("let", &[letter.symbol().into(), value.to_string()]);
        }
        let placed = |shown: &Shown| if shown.place.is_empty() { shown.term.clone() } else { format!("{}; {}", shown.place, shown.term) };
        for graph in &self.graphs {
            let style = if graph.dashed { "dashed" } else { "solid" };
            line(graph.shown.kind.word(), &[ink(graph.ink), style.into(), placed(&graph.shown)]);
            for gap in &graph.gaps {
                line("gap", &gap.map(|x| x.to_string()));
            }
        }
        for (mark, drawn) in self.marks.iter().filter_map(|mark| Some((mark, mark.ink?))) {
            let name = if mark.shown.kind == Kind::Derivative { "mark-derivative" } else { "mark" };
            line(name, &[ink(drawn), placed(&mark.shown)]);
        }
        for name in &self.names {
            line("name", &[format!("{:08x}", name.argb), name.letter.plain(), name.text.clone()]);
        }
        for slider in &self.sliders {
            line("slider", &slider.words());
            for gap in &slider.gaps {
                line("gap", &gap.map(number));
            }
        }
        for words in self.without.iter().filter_map(|key| key.words()) {
            line("without", &[words]);
        }
        if !self.kept.is_empty() {
            line("keep", std::slice::from_ref(&self.kept));
        }
        if self.exact {
            text += "exact\n";
        }
        text
    }
}

/// `v` with so many decimals.
pub(super) fn settled(v: f64, decimals: i32) -> f64 {
    let ten = 10f64.powi(decimals);
    (v * ten).round() / ten
}

impl Frame {
    /// How wide a line was before the plot was stretched.
    pub fn unstretched(&self, width: f64) -> f64 {
        settled(width / self.scale(), LENGTH_DECIMALS)
    }

    /// How much longer lengths are on the page that have no direction, such as the width of a line.
    pub fn scale(&self) -> f64 {
        (self.stretch.x * self.stretch.y).sqrt()
    }

    /// A point of the plot on the page.
    pub fn on_page(&self, p: DVec2) -> DVec2 {
        dvec2(self.origin.x + p.x * self.stretch.x, self.origin.y + p.y * self.stretch.y)
    }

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
