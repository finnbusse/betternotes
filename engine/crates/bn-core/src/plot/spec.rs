//! The text that describes a plot; the format is documented at [`super`].

use std::f64::consts::PI;

use super::expr::Term;
use super::memory::short;
use super::parse::TermError;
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
#[derive(Clone, Debug, PartialEq, Eq)]
pub(super) struct Shown {
    pub kind: Kind,
    /// Where a tangent touches, empty for the others.
    pub place: String,
    pub term: String,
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
    /// What has been rubbed out.
    pub without: Vec<Key>,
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
    /// The function, `None` for a tangent where there is none.
    pub fn function(&self) -> std::result::Result<Option<Function>, TermError> {
        let term = Term::parse(&self.term)?;
        if self.kind != Kind::Tangent {
            return Ok(Some(Function::new(self.kind, term)));
        }
        let line = Term::parse(&self.place)?.constant().and_then(|x| term.tangent(x));
        Ok(line.map(|line| Function::new(self.kind, line)))
    }

    /// The place, `None` when it is no fixed number.
    pub fn at(&self) -> Option<f64> {
        Term::parse(&self.place).ok()?.constant()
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
            Key::Axis(_) | Key::Curve(_) | Key::Mark(_) => None,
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

    fn term(&self, text: &str) -> Result<Term> {
        Term::parse(text).or_else(|e| self.fail(&format!("{:?} at {} of the term", e.fault, e.at)))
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
    fn shown(&self, kind: Kind) -> Result<Option<(Shown, Function)>> {
        let (place, term) = if kind == Kind::Tangent { self.place()? } else { ("", self.rest) };
        let shown = Shown { kind, place: place.into(), term: term.into() };
        let function = shown.function().or_else(|e| self.fail(&format!("{:?} at {} of the term", e.fault, e.at)))?;
        Ok(function.map(|function| (shown, function)))
    }

    /// Ink, style and what the graph shows.
    fn graph(mut self, kind: Kind) -> Result<Option<Graph>> {
        let ink = self.ink()?;
        let dashed = match self.word()? {
            "solid" => false,
            "dashed" => true,
            _ => return self.fail("neither solid nor dashed"),
        };
        Ok(self.shown(kind)?.map(|(shown, function)| Graph { ink, dashed, shown, function, gaps: Vec::new() }))
    }

    /// Width and what the graph shows.
    fn avoided(mut self, kind: Kind) -> Result<Option<(f64, Function)>> {
        let width = f64::from(self.width()?);
        Ok(self.shown(kind)?.map(|(_, function)| (width, function)))
    }

    /// Ink, when the cross has some, its place and the graph on which it stands. `None` when the place
    /// is no fixed number.
    fn mark(mut self, kind: Kind, drawn: bool) -> Result<Option<Mark>> {
        let ink = if drawn { Some(self.ink()?) } else { None };
        let (place, term) = self.place()?;
        let x = self.term(place)?.constant();
        let function = Function::new(kind, self.term(term)?);
        let shown = Shown { kind, place: place.into(), term: term.into() };
        Ok(x.map(|x| Mark { ink, shown, function, x }))
    }

    /// Colour, letter and the graph that is named.
    fn name(mut self) -> Result<Name> {
        let argb = self.colour()?;
        let Some(letter) = Letter::named(self.word()?) else {
            return self.fail("no name");
        };
        Ok(Name { argb, letter, term: self.term(self.rest)?, text: self.rest.into() })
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
    /// graph (`f`).
    fn without(mut self) -> Result<Key> {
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
        let (mut axes, mut stretch) = (None, None);
        let mut decimal = ',';
        let (mut graphs, mut avoided, mut names) = (Vec::<Graph>::new(), Vec::new(), Vec::new());
        let (mut marks, mut without) = (Vec::new(), Vec::new());
        // Whether a graph stands right before this line, and whether it is drawn.
        let mut behind = None;
        for line in text.lines().filter(|line| !line.trim().is_empty()) {
            let mut words = Words::new(line);
            let name = words.word()?;
            if name == "gap" {
                match behind {
                    None => return words.fail("no graph before the gap"),
                    Some(false) => {}
                    Some(true) => {
                        let gap = words.gap()?;
                        graphs.last_mut().into_iter().for_each(|graph| graph.gaps.push(gap));
                    }
                }
                continue;
            }
            behind = None;
            let twice = match name {
                "origin" => origin.replace(words.numbers::<2>()?).is_some(),
                "ticks" => ticks.replace(words.numbers::<2>()?).is_some(),
                "units" => units.replace(words.numbers::<2>()?).is_some(),
                "area" => area.replace(words.numbers::<4>()?).is_some(),
                "within" => within.replace(words.numbers::<4>()?).is_some(),
                "stretch" => stretch.replace(words.numbers::<2>()?).is_some(),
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
                    marks.extend(words.mark(kind, name.starts_with("mark"))?);
                    false
                }
                "without" => {
                    without.push(words.without()?);
                    false
                }
                "name" => {
                    names.push(words.name()?);
                    false
                }
                "avoid" | "avoid-derivative" | "avoid-tangent" => {
                    let kind = name.strip_prefix("avoid-").and_then(Kind::named).unwrap_or(Kind::Graph);
                    avoided.extend(words.avoided(kind)?);
                    false
                }
                _ => {
                    let Some(kind) = Kind::named(name) else {
                        return words.fail("an unknown word");
                    };
                    let graph = words.graph(kind)?;
                    behind = Some(graph.is_some());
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
        if !(sx.min(sy) >= 1.0 / MAX_STRETCH && sx.max(sy) <= MAX_STRETCH) {
            return Err(EngineError::arg("a plot cannot be stretched that much"));
        }
        let relative = |[l, t, r, b]: [f64; 4]| [(l - x) / sx, (t - y) / sy, (r - x) / sx, (b - y) / sy].map(|v| settled(v, LENGTH_DECIMALS));
        let [left, top, right, bottom] = relative([l, t, r, b]);
        let (tick, unit) = (dvec2(settled(dx / sx, TICK_DECIMALS), settled(dy / sy, TICK_DECIMALS)), dvec2(ux, uy));
        let frame = Frame { origin: dvec2(x, y), stretch: dvec2(sx, sy), tick, unit, left, top, right, bottom };
        frame.validate(axes.is_some())?;
        Ok(Spec { frame, axes, decimal, graphs, avoided, within: within.map(relative), marks, names, without, exact })
    }
}

/// A number in a description, rounded where nothing depends on it.
fn number(value: f64) -> String {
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
        for words in self.without.iter().filter_map(|key| key.words()) {
            line("without", &[words]);
        }
        if self.exact {
            text += "exact\n";
        }
        text
    }
}

/// `v` with so many decimals.
fn settled(v: f64, decimals: i32) -> f64 {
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
