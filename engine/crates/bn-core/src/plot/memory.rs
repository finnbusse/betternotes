//! What a plot shows, remembered in its own ink.
//!
//! Every point of a stroke has a time of 24 bits, and for lines of even width nothing reads it. So
//! the points of the numbers and graphs of a plot carry a short text, over and over again: a point
//! has the number of a word (8 bits) and the word (16 bits). The text begins with its length and a
//! CRC-32. Whoever reads it takes for every word what most of the points say, so a good part of the
//! plot can be rubbed out, and what an eraser makes of the times at its cuts does no harm.
//!
//! The ink stays what it was for every version, and a copy of it remembers the same. Nothing about
//! the place on the page is in the text: that is read from the axes ([`super::ink`]).
//!
//! # The text
//!
//! ```text
//! 1 28.34 28.34 1 6p -146.7 -127.36 155.7 118.36 ,  version 1; ticks, units (6p = 6/12 of π), area, sign
//! g1f1f1f 1.4 x^2-3                                 colour, width and term of a graph
//! D2563eb 1.4 @0                                    a derivative (g, d, t), dashed (G, D, T), of term 0
//! t1f1f1f 0.9 1,5;@0                                a tangent with its place
//! m 1.1 -1;1;@0                                     crosses at -1 and 1, in the colour of the graph
//! n0 @0                                             the name f; its colour is that of the graph too
//! ```

use super::axes::Scale;
use super::spec::{Function, Graph, Ink, Kind, Letter, Mark, Name, Shown, Spec, LENGTH_DECIMALS, LETTERS, TICK_DECIMALS};
use crate::geom::dvec2;
use crate::model::{Sample, StrokeData};

/// The texts this version writes and reads begin with this.
const VERSION: &str = "1 ";
/// Most bytes of a text. A longer one is not remembered.
const MAX_BYTES: usize = 504;
/// Bytes in front of the text: its length and its checksum.
const HEAD: usize = 6;
/// Points a plot should have for every word.
const COPIES: usize = 3;
/// Pieces into which lines are cut for that are not shorter than this, in pt.
const LEAST_PIECE: f64 = 0.25;
/// So many different texts are looked for at most in the same strokes.
const MAX_TEXTS: usize = 8;
/// Decimals of units.
const DECIMALS: usize = 4;
/// How exactly the place of a cross is written when the text gets too long otherwise, in pt.
const MARK_SLACKS: [f64; 2] = [1e-3, 1e-2];
/// Twelfths of π are written with this behind their number.
const TWELFTHS: char = 'p';

/// A number with at most so many decimals, as short as it is.
pub(super) fn short(value: f64, decimals: usize) -> String {
    let text = format!("{value:.decimals$}");
    let text = if text.contains('.') { text.trim_end_matches('0').trim_end_matches('.') } else { &text };
    if text == "-0" {
        "0".into()
    } else {
        text.into()
    }
}

fn colour(argb: u32) -> String {
    match argb >> 24 {
        0xFF => format!("{:06x}", argb & 0xFF_FFFF),
        _ => format!("{argb:08x}"),
    }
}

fn unit(value: f64) -> Option<String> {
    Some(match Scale::new(value)? {
        Scale::Pi(parts) => format!("{parts}{TWELFTHS}"),
        scale @ Scale::Decimal(_) => short(scale.unit(), DECIMALS),
    })
}

/// The text by which `spec` can be drawn again, `None` when it has no axes or is too long.
pub(super) fn text_of(spec: &Spec) -> Option<String> {
    let begin = first_lines(spec)?;
    let whole = std::iter::once(None).chain(MARK_SLACKS.map(Some));
    whole.map(|slack| begin.clone() + &marks(spec, slack) + &names(spec)).find(|text| text.len() <= MAX_BYTES)
}

/// The axes and the graphs.
fn first_lines(spec: &Spec) -> Option<String> {
    spec.axes?;
    let frame = &spec.frame;
    let [tx, ty] = [frame.tick.x, frame.tick.y].map(|v| short(v, TICK_DECIMALS as usize));
    let [left, top, right, bottom] = [frame.left, frame.top, frame.right, frame.bottom].map(|v| short(v, LENGTH_DECIMALS as usize));
    let (ux, uy) = (unit(frame.unit.x)?, unit(frame.unit.y)?);
    let mut text = format!("{VERSION}{tx} {ty} {ux} {uy} {left} {top} {right} {bottom} {}\n", spec.decimal);
    for (i, graph) in spec.graphs.iter().enumerate() {
        let sign = match graph.shown.kind {
            Kind::Graph => 'g',
            Kind::Derivative => 'd',
            Kind::Tangent => 't',
        };
        let sign = if graph.dashed { sign.to_ascii_uppercase() } else { sign };
        let earlier = spec.graphs[..i].iter().position(|other| other.shown.term == graph.shown.term);
        let place = if graph.shown.kind == Kind::Tangent { format!("{};", graph.shown.place) } else { String::new() };
        text += &format!("{sign}{} {} {place}{}\n", colour(graph.ink.argb), width(spec, graph.ink), term(earlier, &graph.shown.term));
    }
    Some(text)
}

fn width(spec: &Spec, ink: Ink) -> String {
    spec.frame.unstretched(f64::from(ink.width)).to_string()
}

fn term(known: Option<usize>, text: &str) -> String {
    known.map_or_else(|| text.into(), |i| format!("@{i}"))
}

/// The graph that shows `kind` of the term `text`, or any other with that term.
fn known(spec: &Spec, kind: Kind, text: &str) -> Option<usize> {
    let with_term = |graph: &Graph| graph.shown.term == text;
    spec.graphs.iter().position(|graph| with_term(graph) && graph.shown.kind == kind).or_else(|| spec.graphs.iter().position(with_term))
}

/// `argb` unless it is the colour of the graph with this number.
fn own_colour(spec: &Spec, known: Option<usize>, argb: u32) -> String {
    if known.is_some_and(|i| spec.graphs[i].ink.argb == argb) {
        String::new()
    } else {
        colour(argb)
    }
}

/// The crosses, their places as they are written or, with `slack`, rounded where that is shorter.
fn marks(spec: &Spec, slack: Option<f64>) -> String {
    let mut text = String::new();
    let drawn: Vec<(&Mark, Ink)> = spec.marks.iter().filter_map(|mark| Some((mark, mark.ink?))).collect();
    for group in drawn.chunk_by(|(a, ink_a), (b, ink_b)| ink_a == ink_b && a.shown.kind == b.shown.kind && a.shown.term == b.shown.term) {
        let (first, ink) = group[0];
        let known = known(spec, first.shown.kind, &first.shown.term);
        let sign = if first.shown.kind == Kind::Derivative { 'M' } else { 'm' };
        let places: String = group.iter().map(|(mark, _)| place(spec, mark, slack) + ";").collect();
        text += &format!("{sign}{} {} {places}{}\n", own_colour(spec, known, ink.argb), width(spec, ink), term(known, &first.shown.term));
    }
    text
}

fn place(spec: &Spec, mark: &Mark, slack: Option<f64>) -> String {
    let written = &mark.shown.place;
    let Some(slack) = slack else {
        return written.clone();
    };
    let per_pt = dvec2(spec.frame.unit.x / spec.frame.tick.x, spec.frame.unit.y / spec.frame.tick.y);
    let decimals = (-(slack * per_pt.x).log10()).ceil().clamp(0.0, 15.0) as usize;
    let rounded = short(mark.x, decimals);
    // Beside a steep place, or where the graph ends, the rounded one would be somewhere else.
    let height = |x: f64| mark.function.term.evaluator().at(x);
    let is_same = rounded.parse::<f64>().is_ok_and(|x| (height(x) - height(mark.x)).abs() <= 2.0 * slack * per_pt.y);
    if is_same && rounded.len() < written.len() {
        rounded
    } else {
        written.clone()
    }
}

fn names(spec: &Spec) -> String {
    let line = |name: &Name| {
        let known = known(spec, name.letter.kind(), &name.text);
        format!("n{}{} {}\n", name.letter.0, own_colour(spec, known, name.argb), term(known, &name.text))
    };
    spec.names.iter().map(line).collect()
}

/// The plot that `text` describes, with its origin at 0. `None` for everything [`text_of`] does not
/// write.
pub(super) fn spec_of(text: &str) -> Option<Spec> {
    let mut lines = text.strip_prefix(VERSION)?.lines();
    let first: Vec<&str> = lines.next()?.split(' ').collect();
    let [tx, ty, ux, uy, left, top, right, bottom, decimal] = first[..] else {
        return None;
    };
    let unit = |word: &str| match word.strip_suffix(TWELFTHS) {
        Some(parts) => Some(Scale::Pi(parts.parse().ok()?).unit().to_string()),
        None => Some(word.to_string()),
    };
    let (ux, uy) = (unit(ux)?, unit(uy)?);
    // The axes get the ink they have on the page.
    let axes = format!("origin 0 0\nticks {tx} {ty}\nunits {ux} {uy}\narea {left} {top} {right} {bottom}\naxes ff000000 1\ndecimal {decimal}\n");
    let mut spec = Spec::parse(&axes).ok()?;
    for line in lines {
        let mut signs = line.chars();
        let sign = signs.next()?;
        read_line(&mut spec, sign, signs.as_str())?;
    }
    Some(spec)
}

/// Adds what a line behind its sign says.
fn read_line(spec: &mut Spec, sign: char, line: &str) -> Option<()> {
    let kind = match sign.to_ascii_lowercase() {
        'g' => Kind::Graph,
        'd' => Kind::Derivative,
        't' => Kind::Tangent,
        'm' if sign == 'M' => Kind::Derivative,
        'm' | 'n' => Kind::Graph,
        _ => return None,
    };
    let (letter, line) = if sign == 'n' { (line.get(..1)?.parse().ok()?, line.get(1..)?) } else { (0, line) };
    let (argb, rest) = line.split_once(' ')?;
    let (width, rest) = if sign == 'n' { (1.0, rest) } else { rest.split_once(' ').and_then(|(width, rest)| Some((width.parse().ok()?, rest)))? };
    let (places, term) = rest.rsplit_once(';').unwrap_or(("", rest));
    let known = term.strip_prefix('@').map(|i| spec.graphs.get(i.parse::<usize>().ok()?));
    let (term, colour_there) = match known {
        Some(graph) => (graph?.shown.term.clone(), Some(graph?.ink.argb)),
        None => (term.to_string(), None),
    };
    let argb = match argb.len() {
        0 => colour_there?,
        6 => 0xFF00_0000 | u32::from_str_radix(argb, 16).ok()?,
        8 => u32::from_str_radix(argb, 16).ok()?,
        _ => return None,
    };
    let ink = Ink { argb, width };
    let shown = |place: &str| Shown { kind, place: place.into(), term: term.clone() };
    match sign {
        'm' | 'M' => {
            for place in places.split(';') {
                let shown = shown(place);
                let (function, x) = (shown.function().ok()??, shown.at()?);
                spec.marks.push(Mark { ink: Some(ink), shown, function, x });
            }
        }
        'n' => {
            let function = super::expr::Term::parse(&term).ok()?;
            spec.names.push(Name { argb, letter: (letter < LETTERS.len()).then_some(Letter(letter))?, term: function, text: term });
        }
        _ => {
            let shown = shown(places);
            // Here a function that cannot be drawn would be one that was never written.
            let function: Function = shown.function().ok()??;
            spec.graphs.push(Graph { ink, dashed: sign.is_ascii_uppercase(), shown, function, gaps: Vec::new() });
        }
    }
    Some(())
}

/// The words of a text with its length and checksum in front.
pub(super) fn words(text: &str) -> Vec<u16> {
    let mut bytes = (text.len() as u16).to_le_bytes().to_vec();
    bytes.extend(crc32fast::hash(text.as_bytes()).to_le_bytes());
    bytes.extend(text.as_bytes());
    bytes.resize(bytes.len().next_multiple_of(2), 0);
    bytes.chunks_exact(2).map(|pair| u16::from_le_bytes([pair[0], pair[1]])).collect()
}

/// What a point carries: the number of a word, from 0, and the word.
fn carried(sample: &Sample) -> Option<(usize, u16)> {
    let (.., time) = sample.to_lattice();
    (time >> 16).checked_sub(1).map(|i| (i as usize, time as u16))
}

/// Whether any point of the stroke carries a word.
pub(super) fn carries(stroke: &StrokeData) -> bool {
    stroke.shape.is_none() && stroke.is_polyline() && stroke.samples.iter().any(|s| carried(s).is_some())
}

/// Writes `words` into the points of all strokes that are no shapes, one word after the other and
/// again from the start. Lines get more points when there are too few of them. Without words the
/// times are 0.
pub(super) fn write<'a>(strokes: impl Iterator<Item = &'a mut StrokeData>, words: &[u16]) {
    let mut strokes: Vec<&mut StrokeData> = strokes.filter(|stroke| stroke.shape.is_none()).collect();
    refine(&mut strokes, COPIES * words.len());
    let mut words = (1u32..).zip(words).cycle();
    for sample in strokes.iter_mut().flat_map(|stroke| &mut stroke.samples) {
        let time = words.next().map_or(0, |(i, word)| i << 16 | u32::from(*word));
        let (x, y, pressure, tilt, _) = sample.to_lattice();
        *sample = Sample::from_lattice(x, y, pressure, tilt, time);
    }
}

/// Puts points on the longest lines until there are about `wanted` in all.
fn refine(strokes: &mut [&mut StrokeData], wanted: usize) {
    let count: usize = strokes.iter().map(|stroke| stroke.samples.len()).sum();
    let Some(missing) = wanted.checked_sub(count).filter(|missing| *missing > 0) else {
        return;
    };
    let segments = || strokes.iter().flat_map(|stroke| stroke.samples.windows(2));
    let length: f64 = segments().map(|w| f64::from(w[0].pos().distance(w[1].pos()))).sum();
    // With pieces of this length each line has at least as many as fit, so one more than that is enough.
    let piece = (length / (missing + segments().count()) as f64).max(LEAST_PIECE);
    for stroke in strokes {
        let mut finer = Vec::with_capacity(stroke.samples.len());
        for w in stroke.samples.windows(2) {
            let (from, to) = (w[0].pos(), w[1].pos());
            let pieces = (f64::from(from.distance(to)) / piece).ceil().max(1.0) as usize;
            finer.push(w[0]);
            finer.extend((1..pieces).filter_map(|i| Sample::at(from.lerp(to, i as f32 / pieces as f32))));
        }
        finer.extend(stroke.samples.last());
        stroke.samples = finer;
    }
}

/// How often each word was read, by its number.
#[derive(Default)]
struct Votes(Vec<Vec<(u16, u32)>>);

impl Votes {
    fn of<'a>(strokes: impl IntoIterator<Item = &'a StrokeData>) -> Votes {
        let mut votes = Votes::default();
        for (i, word) in strokes.into_iter().flat_map(|stroke| &stroke.samples).filter_map(carried) {
            if votes.0.len() <= i {
                votes.0.resize_with(i + 1, Vec::new);
            }
            match votes.0[i].iter_mut().find(|(other, _)| *other == word) {
                Some((_, count)) => *count += 1,
                None => votes.0[i].push((word, 1)),
            }
        }
        votes
    }

    /// What most say about the word with this number.
    fn best(&self, i: usize) -> Option<u16> {
        self.0.get(i)?.iter().max_by_key(|(_, count)| *count).map(|(word, _)| *word)
    }

    fn text(&self) -> Option<String> {
        let length = usize::from(self.best(0)?);
        if length > MAX_BYTES {
            return None;
        }
        let words: Vec<u16> = (0..(HEAD + length).div_ceil(2)).map(|i| self.best(i)).collect::<Option<_>>()?;
        let bytes: Vec<u8> = words.iter().flat_map(|word| word.to_le_bytes()).collect();
        let (head, text) = (&bytes[2..HEAD], &bytes[HEAD..HEAD + length]);
        (crc32fast::hash(text).to_le_bytes() == *head).then(|| String::from_utf8(text.to_vec()).ok())?
    }
}

/// How many points of the stroke say the same as `best`, and how many something else.
fn compare(stroke: &StrokeData, best: impl Fn(usize) -> Option<u16>) -> (usize, usize) {
    let said = stroke.samples.iter().filter_map(carried).filter_map(|(i, word)| Some(best(i)? == word));
    said.fold((0, 0), |(same, other), is_same| if is_same { (same + 1, other) } else { (same, other + 1) })
}

/// Whether most points of the stroke carry the words of the text.
pub(super) fn agrees(stroke: &StrokeData, words: &[u16]) -> bool {
    let (same, _) = compare(stroke, |i| words.get(i).copied());
    2 * same > stroke.samples.len()
}

/// The texts the strokes carry, those that most of them have first.
pub(super) fn texts(strokes: &[&StrokeData]) -> Vec<String> {
    // The checksum tells one text from another.
    let votes = Votes::of(strokes.iter().copied());
    let mut sums = votes.0.get(1).cloned().unwrap_or_default();
    sums.sort_by_key(|(_, count)| std::cmp::Reverse(*count));
    let mut texts: Vec<String> = Vec::new();
    for text in sums.iter().take(MAX_TEXTS).filter_map(|(sum, _)| text_with(strokes, *sum)) {
        if !texts.contains(&text) {
            texts.push(text);
        }
    }
    texts
}

/// The text of the strokes that carry this word of its checksum. Where they do not have all of it,
/// it is completed by strokes that say the same about the words both have: first by those that agree
/// in all of them, then by those that an eraser may have cut at both ends.
fn text_with(strokes: &[&StrokeData], sum: u16) -> Option<String> {
    let mut group: Vec<&StrokeData> = strokes.iter().copied().filter(|stroke| stroke.samples.iter().any(|s| carried(s) == Some((1, sum)))).collect();
    let mut cuts = 0;
    loop {
        let votes = Votes::of(group.iter().copied());
        if let Some(text) = votes.text() {
            return Some(text);
        }
        let joins = |stroke: &&&StrokeData| {
            let (same, other) = compare(stroke, |i| votes.best(i));
            same > other && other <= cuts
        };
        let grown: Vec<&StrokeData> = strokes.iter().filter(joins).copied().collect();
        if grown.len() > group.len() {
            group = grown;
        } else if cuts == 0 {
            cuts = 2;
        } else {
            return None;
        }
    }
}
