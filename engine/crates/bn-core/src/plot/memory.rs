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
//! The lines of a slider do not carry the text. They say to which one they belong ([`super::link`]).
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
//! kh1@0 t1@0                                        words of the app, which nothing here reads
//! la1.5 -3 3 273.46 -181.44                         a = 1.5 and its slider: ends in ticks, place of its 0
//! lb-2 -6 6 273.46 -136 0.5 0.7 0.7                 what a tick stands for, how much longer than the plot
//! lk3                                               a letter without a slider
//! ```
//!
//! The lines of the letters are the last ones, but are read first: the terms need their values. The place
//! of a slider is the way from the origin of the axes before the plot was stretched.

use std::collections::HashMap;

use super::axes::{Scale, PI_PARTS};
use super::expr::Term;
use super::letters::{plain_number, Parameter, Values};
use super::link::{Link, Piece};
use super::slider::Slider;
use super::spec::{place_of, Graph, Ink, Key, Kind, Letter, Mark, Name, Shown, Spec, LENGTH_DECIMALS, LETTERS, TICK_DECIMALS, VALUE_DECIMALS};
use crate::geom::dvec2;
use crate::model::{Sample, StrokeData, STROKE_CUT_END, STROKE_CUT_START};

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
/// So many different texts are looked for at most in the same strokes, and so often strokes are looked
/// for that complete one.
const MAX_TEXTS: usize = 8;
const MAX_ROUNDS: usize = 32;
/// Decimals of units.
const DECIMALS: usize = 4;
/// How exactly the place of a cross is written when the text gets too long otherwise, in pt.
const MARK_SLACKS: [f64; 2] = [1e-3, 1e-2];
/// Decimals of the place of a slider in pt, usually and when the text gets too long, and of how much
/// longer it is than the plot.
const PLACE_DECIMALS: [usize; 2] = [2, 0];
const RATIO_DECIMALS: usize = 6;
/// Width of the ring of a slider in a plot without graphs, in pt.
const RING_WIDTH: f32 = 1.4;
/// The line with the words of the app begins with this.
const KEPT: char = 'k';
/// Parts of π are written with this behind their number, and behind that how many of them π has unless
/// they are twelfths.
const PARTS_OF_PI: char = 'p';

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
        Scale::Pi(parts, PI_PARTS) => format!("{parts}{PARTS_OF_PI}"),
        Scale::Pi(parts, of) => format!("{parts}{PARTS_OF_PI}{of}"),
        scale @ Scale::Decimal(_) => short(scale.unit(), DECIMALS),
    })
}

/// The text by which `spec` can be drawn again, `None` when it has no axes or is too long. Before that the
/// places of sliders are rounded, then those of crosses, then the words of the app are left out.
pub(super) fn text_of(spec: &Spec) -> Option<String> {
    let begin = first_lines(spec)?;
    let [exact, whole] = PLACE_DECIMALS;
    let [close, near] = MARK_SLACKS.map(Some);
    let shorter = [(exact, None, &spec.kept[..]), (whole, None, &spec.kept), (whole, close, &spec.kept), (whole, near, &spec.kept), (whole, near, "")];
    let text = |(decimals, slack, kept): (usize, Option<f64>, &str)| {
        let kept = if kept.is_empty() { String::new() } else { format!("{KEPT}{kept}\n") };
        begin.clone() + &marks(spec, slack) + &names(spec) + &kept + &letters(spec, decimals)
    };
    shorter.into_iter().map(text).find(|text| text.len() <= MAX_BYTES)
}

/// What the letters stand for, and their sliders.
fn letters(spec: &Spec, decimals: usize) -> String {
    let frame = &spec.frame;
    let line = |(letter, value): &(Parameter, f64)| {
        let mut words = vec![format!("l{}{}", letter.symbol(), short(*value, VALUE_DECIMALS as usize))];
        if let Some(slider) = spec.sliders.iter().find(|slider| slider.letter == *letter) {
            let way = slider.origin - frame.origin;
            let place = [way.x / frame.stretch.x, way.y / frame.stretch.y].map(|v| short(v, decimals));
            let ratio = [slider.stretch.x / frame.stretch.x, slider.stretch.y / frame.stretch.y].map(|v| short(v, RATIO_DECIMALS));
            let is_longer = ratio.iter().any(|v| v != "1");
            words.extend([slider.from.to_string(), slider.to.to_string()]);
            words.extend(place);
            if slider.unit != 1.0 || is_longer {
                words.push(short(slider.unit, DECIMALS));
            }
            if is_longer {
                words.extend(ratio);
            }
        }
        words.join(" ") + "\n"
    };
    spec.letters.iter().map(line).collect()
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
    let unit = |word: &str| match word.split_once(PARTS_OF_PI) {
        Some((parts, "")) => Some(Scale::pi(parts.parse().ok()?, PI_PARTS)?.unit().to_string()),
        Some((parts, of)) => Some(Scale::pi(parts.parse().ok()?, of.parse().ok()?)?.unit().to_string()),
        None => Some(word.to_string()),
    };
    let (ux, uy) = (unit(ux)?, unit(uy)?);
    // The axes get the ink they have on the page.
    let axes = format!("origin 0 0\nticks {tx} {ty}\nunits {ux} {uy}\narea {left} {top} {right} {bottom}\naxes ff000000 1\ndecimal {decimal}\n");
    let mut spec = Spec::parse(&axes).ok()?;
    let (letters, lines): (Vec<&str>, Vec<&str>) = lines.partition(|line| line.starts_with('l'));
    let mut values = Values::default();
    for line in letters {
        let (letter, value) = read_letter(&mut spec, line)?;
        values.set(letter, value);
        spec.letters.push((letter, value));
    }
    for line in lines {
        let mut signs = line.chars();
        let sign = signs.next()?;
        if sign == KEPT {
            spec.kept = signs.as_str().into();
            continue;
        }
        read_line(&mut spec, &values, sign, signs.as_str())?;
    }
    let width = spec.graphs.first().map_or(RING_WIDTH, |graph| graph.ink.width);
    spec.sliders.iter_mut().for_each(|slider| slider.ink.width = width);
    Some(spec)
}

/// The letter of a line and what it stands for; its slider goes to the others.
fn read_letter(spec: &mut Spec, line: &str) -> Option<(Parameter, f64)> {
    let mut words = line.strip_prefix('l')?.split(' ');
    let mut first = words.next()?.chars();
    let (letter, value) = (Parameter::named(first.next()?)?, plain_number(first.as_str())?);
    let words: Vec<&str> = words.collect();
    if words.is_empty() {
        return Some((letter, value));
    }
    let (from, to) = (words.first()?.parse().ok()?, words.get(1)?.parse().ok()?);
    let numbers: Vec<f64> = words[2..].iter().map(|word| plain_number(word)).collect::<Option<_>>()?;
    let (origin, unit, stretch) = match numbers[..] {
        [x, y] => (dvec2(x, y), 1.0, dvec2(1.0, 1.0)),
        [x, y, unit] => (dvec2(x, y), unit, dvec2(1.0, 1.0)),
        [x, y, unit, sx, sy] if sx > 0.0 && sy > 0.0 => (dvec2(x, y), unit, dvec2(sx, sy)),
        _ => return None,
    };
    let ink = Ink { argb: 0xFF00_0000, width: RING_WIDTH };
    let slider = Slider { letter, ink, from, to, unit, origin, stretch, gaps: Vec::new() };
    if !slider.is_possible() || spec.sliders.iter().any(|other| other.letter == letter) {
        return None;
    }
    spec.sliders.push(slider);
    Some((letter, value))
}

/// Adds what a line behind its sign says.
fn read_line(spec: &mut Spec, values: &Values, sign: char, line: &str) -> Option<()> {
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
    let shown = |place: &str| Shown::read(kind, place, &term, values).ok();
    match sign {
        'm' | 'M' => {
            for place in places.split(';') {
                let (shown, function) = shown(place)?;
                spec.marks.push(Mark { ink: Some(ink), shown, function: function?, x: place_of(place).ok()?? });
            }
        }
        'n' => {
            let (function, letters) = Term::read(values, &term, false).ok()?;
            spec.names.push(Name { argb, letter: (letter < LETTERS.len()).then_some(Letter(letter))?, term: function, text: term, letters });
        }
        _ => {
            let (shown, function) = shown(places)?;
            // Here a function that cannot be drawn would be one that was never written.
            spec.graphs.push(Graph { ink, dashed: sign.is_ascii_uppercase(), shown, function: function?, gaps: Vec::new() });
        }
    }
    Some(())
}

/// The checksum of a text.
pub(super) fn sum(text: &str) -> u32 {
    crc32fast::hash(text.as_bytes())
}

/// Writes into all lines of a plot what it shows: the text into its own, and into those of its sliders to
/// which text they belong. A plot that has no text, or a too long one, remembers nothing.
pub(super) fn remember<'a>(spec: &Spec, strokes: impl Iterator<Item = (Key, &'a mut StrokeData)>) {
    let text = text_of(spec);
    let link = |key: Key| text.as_ref().zip(key.slider()).zip(Piece::of(key)).map(|((text, letter), piece)| Link { sum: sum(text), letter, piece });
    let words = text.as_ref().map(|text| words(text)).unwrap_or_default();
    let (sliders, plot): (Vec<_>, Vec<_>) = strokes.partition(|(key, _)| key.slider().is_some());
    write(plot.into_iter().map(|(_, stroke)| stroke), &words);
    for (key, stroke) in sliders {
        match link(key) {
            Some(link) => link.write(stroke),
            None => write(std::iter::once(stroke), &[]),
        }
    }
}

/// The words of a text with its length and checksum in front.
pub(super) fn words(text: &str) -> Vec<u16> {
    let mut bytes = (text.len() as u16).to_le_bytes().to_vec();
    bytes.extend(sum(text).to_le_bytes());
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

/// The text of the strokes that carry this word of its checksum.
fn text_with(strokes: &[&StrokeData], sum: u16) -> Option<String> {
    let with = |stroke: &StrokeData| stroke.samples.iter().any(|s| carried(s) == Some((1, sum)));
    let group = (0..strokes.len()).filter(|i| with(strokes[*i])).collect();
    complete(strokes, group, |text| self::sum(text) as u16 == sum)
}

/// The text of a group of strokes that carry its checksum. What they do not have themselves lies between
/// two of them on the page: a plot repeats its text from stroke to stroke. Where strokes are missing there
/// it is completed by others that say the same about the words both have: first by those that agree in
/// all of them, then by those that an eraser may have cut at both ends.
fn complete(strokes: &[&StrokeData], mut group: Vec<usize>, is_it: impl Fn(&str) -> bool) -> Option<String> {
    let votes = |group: &[usize]| Votes::of(group.iter().map(|i| strokes[*i]));
    if let Some(text) = votes(&group).text() {
        return Some(text);
    }
    let between = |pair: &[usize]| Votes::of(strokes[pair[0]..=pair[1]].iter().copied()).text().filter(|text| is_it(text));
    if let Some(text) = group.windows(2).find_map(between) {
        return Some(text);
    }
    let mut cuts = 0;
    for _ in 0..MAX_ROUNDS {
        let votes = votes(&group);
        if let Some(text) = votes.text() {
            return Some(text);
        }
        let joins = |i: &usize| {
            let (same, other) = compare(strokes[*i], |word| votes.best(word));
            same > other && other <= cuts
        };
        let grown: Vec<usize> = (0..strokes.len()).filter(joins).collect();
        if grown.len() > group.len() {
            group = grown;
        } else if cuts == 0 {
            cuts = 2;
        } else {
            break;
        }
    }
    None
}

/// The numbers of the two words of the checksum.
const SUM_WORDS: [usize; 2] = [1, 2];

/// What is known about the checksum of the text to which a stroke belongs: its two words.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub(super) struct Sum([Option<u16>; 2]);

impl Sum {
    /// What the stroke itself says, and its first and its last word. What an eraser made of the times at its
    /// cuts does not count.
    fn of(stroke: &StrokeData) -> (Sum, Option<[(usize, u16); 2]>) {
        let is_cut = |flag: u8| usize::from(stroke.flags & flag != 0);
        let samples = stroke.samples.get(is_cut(STROKE_CUT_START)..stroke.samples.len().saturating_sub(is_cut(STROKE_CUT_END))).unwrap_or_default();
        let mut sum = Sum::default();
        for (i, word) in samples.iter().filter_map(carried) {
            if let Some(n) = SUM_WORDS.iter().position(|number| *number == i) {
                sum.0[n] = Some(word);
                if sum.whole().is_some() {
                    break;
                }
            }
        }
        (sum, samples.first().and_then(carried).zip(samples.last().and_then(carried)).map(<[_; 2]>::from))
    }

    /// All of it.
    pub fn whole(self) -> Option<u32> {
        let [low, high] = self.0;
        Some(u32::from(low?) | u32::from(high?) << 16)
    }

    /// Both together, `None` when they are not of the same text.
    fn with(self, other: Sum) -> Option<Sum> {
        let mut sum = self;
        for (word, other) in sum.0.iter_mut().zip(other.0) {
            if word.is_some() && other.is_some() && *word != other {
                return None;
            }
            *word = word.or(other);
        }
        Some(sum)
    }

    /// The numbers of those of `texts`, given with their checksums, to which a stroke with this one may belong:
    /// it carries their words, or none at all when it is a scrap. Strokes of several plots that have been
    /// put on top of each other may seem to go on from one another. Then only their words count.
    pub fn texts_of(self, stroke: &StrokeData, is_scrap: bool, texts: &[(u32, Vec<u16>)]) -> Vec<usize> {
        let agreeing: Vec<usize> = (0..texts.len()).filter(|i| agrees(stroke, &texts[*i].1)).collect();
        let fitting = |i: &usize| self.is_unknown() || self.is(texts[*i].0);
        let own: Vec<usize> = (0..texts.len()).filter(fitting).collect();
        let both: Vec<usize> = agreeing.iter().copied().filter(fitting).collect();
        match (both.is_empty(), own.is_empty()) {
            (false, _) => both,
            // Of a text that is not among them.
            (true, true) => Vec::new(),
            (true, false) if agreeing.is_empty() && is_scrap => own,
            (true, false) => agreeing,
        }
    }

    /// Whether nothing is known about it.
    pub fn is_unknown(self) -> bool {
        self == Sum::default()
    }

    /// Whether it is that of the text with this checksum, as far as it is known.
    pub fn is(self, checksum: u32) -> bool {
        !self.is_unknown() && self.with(Sum([Some(checksum as u16), Some((checksum >> 16) as u16)])).is_some()
    }
}

/// Words by their numbers.
#[derive(Default)]
struct Said(Vec<Option<u16>>);

impl Said {
    /// Adds the words of a stroke, unless as many of them are others as the same.
    fn add(&mut self, stroke: &StrokeData) -> bool {
        let (same, other) = compare(stroke, |i| self.0.get(i).copied().flatten());
        if other > 0 && other >= same {
            return false;
        }
        for (i, word) in stroke.samples.iter().filter_map(carried) {
            if self.0.len() <= i {
                self.0.resize(i + 1, None);
            }
            self.0[i].get_or_insert(word);
        }
        true
    }
}

/// The checksums of the strokes of a page, which are in their order there. A plot writes its text from
/// stroke to stroke: one that is too short for a checksum goes on where the one before it ends. Where
/// strokes are missing in between, those before and after it tell when both are of the same text.
fn sums(strokes: &[&StrokeData]) -> Vec<Sum> {
    let mut sums: Vec<Sum> = Vec::with_capacity(strokes.len());
    // Where the strokes begin that go on from each other, what is known of them, and their last word.
    let (mut start, mut known, mut last) = (0, Sum::default(), None);
    // The last of them with a checksum, and the words that all of them carry.
    let (mut certain, mut said) = (0, Said::default());
    for (n, stroke) in strokes.iter().enumerate() {
        let (own, ends) = Sum::of(stroke);
        // The first word is the length: it says which word is the last one.
        let begins = ends.filter(|[(i, _), _]| *i == 0).map(|[(_, length), _]| (HEAD + usize::from(length)).div_ceil(2));
        let goes_on = last.zip(ends).is_some_and(|(last, [(first, _), _]): (usize, _)| last + 1 == begins.unwrap_or(first));
        let both = known.with(own).filter(|_| goes_on);
        if let Some(both) = both.filter(|_| said.add(stroke)) {
            known = both;
        } else {
            // When strokes of two texts only seemed to go on from each other, those of the second one begin
            // somewhere behind the last checksum. It is here when this is where a text begins.
            let is_here = !goes_on || begins.is_some();
            sums[start..if is_here { n } else { certain + 1 }].fill(known);
            (start, known, certain) = (n, own, n);
            said = Said::default();
            said.add(stroke);
        }
        if !own.is_unknown() {
            certain = n;
        }
        sums.push(own);
        last = ends.map(|[_, (last, _)]| last);
    }
    sums[start..].fill(known);

    let mut before = None;
    for n in 0..sums.len() {
        let sum = sums[n];
        if !sum.is_unknown() {
            if let Some(before) = before.replace(n).filter(|before| sums[*before] == sum) {
                sums[before..n].fill(sum);
            }
        }
    }
    sums
}

/// The strokes of a page that carry texts, by the checksums of these.
pub(super) struct Index<'a> {
    strokes: Vec<&'a StrokeData>,
    sums: Vec<Sum>,
    with: HashMap<u32, Vec<usize>>,
    /// Those of which only one word of it is known.
    partly: Vec<usize>,
}

impl<'a> Index<'a> {
    pub fn new(strokes: Vec<&'a StrokeData>) -> Index<'a> {
        let sums = sums(&strokes);
        let (mut with, mut partly): (HashMap<u32, Vec<usize>>, _) = (HashMap::new(), Vec::new());
        for (n, sum) in sums.iter().enumerate() {
            match sum.whole() {
                Some(checksum) => with.entry(checksum).or_default().push(n),
                None if sum.is_unknown() => {}
                None => partly.push(n),
            }
        }
        Index { strokes, sums, with, partly }
    }

    pub fn stroke(&self, number: usize) -> &'a StrokeData {
        self.strokes[number]
    }

    /// What is known of the checksum of the text to which a stroke belongs.
    pub fn sum(&self, number: usize) -> Sum {
        self.sums[number]
    }

    /// The numbers of the strokes that belong to the text with this checksum.
    pub fn numbers(&self, checksum: u32) -> impl Iterator<Item = usize> + '_ {
        let partly = self.partly.iter().filter(move |n| self.sums[**n].is(checksum));
        self.with.get(&checksum).into_iter().flatten().chain(partly).copied()
    }

    /// The text with this checksum.
    pub fn text(&self, checksum: u32) -> Option<String> {
        let is_it = |text: &str| sum(text) == checksum;
        let mut group: Vec<usize> = self.numbers(checksum).collect();
        group.sort_unstable();
        complete(&self.strokes, group, is_it).filter(|text| is_it(text))
    }

    /// The texts of these strokes, those that most of their points have first.
    pub fn texts(&self, numbers: &[usize]) -> Vec<String> {
        let mut counts: Vec<(u32, usize)> = Vec::new();
        for n in numbers {
            let Some(checksum) = self.sums[*n].whole() else {
                continue;
            };
            let count = self.strokes[*n].samples.len();
            match counts.iter_mut().find(|(other, _)| *other == checksum) {
                Some((_, all)) => *all += count,
                None => counts.push((checksum, count)),
            }
        }
        counts.sort_by_key(|(_, count)| std::cmp::Reverse(*count));
        let mut found: Vec<String> = counts.iter().take(MAX_TEXTS).filter_map(|(checksum, _)| self.text(*checksum)).collect();
        // What nobody can tell of the others may still come out of all of them together.
        let is_known = |n: &usize| found.iter().any(|text| self.sums[*n].is(sum(text)));
        if !numbers.iter().all(is_known) {
            for text in texts(&numbers.iter().map(|n| self.strokes[*n]).collect::<Vec<_>>()) {
                if !found.contains(&text) {
                    found.push(text);
                }
            }
        }
        found
    }
}
