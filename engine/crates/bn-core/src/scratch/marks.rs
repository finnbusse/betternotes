//! The dots of "i", "j" and the umlauts. They lie above the letters, where a scratch does not
//! come by, but nobody wants to keep them without their letters.

use super::{Line, Made, Trace, PROBE_STEP};
use crate::geom::{Rect, Vec2};
use crate::model::{kind, ElementList, Stroke};

/// A dot is smaller than this share of the height of a small letter in both directions ...
const DOT: f32 = 0.5;
/// ... its letter is the ink nearest to it below, and not farther away than this many heights.
const ABOVE: f32 = 1.3;
/// Dots are put on the letters right away or when the word is finished, but not later than this
/// after its last stroke, ms.
const MAX_DELAY: i64 = 10_000;
/// The height of letters without most of their ascenders, descenders and dots: that of the band
/// which leaves this share of the ink out at either end.
const OUTSIDE_LETTERS: f32 = 0.1;

/// Ids of the dots whose letter is among `letters`, the strokes that go. Strokes begun after
/// `newest` do not count, and neither does what is `made` by the app. `mm` is the length of a
/// millimetre on the glass in page units.
pub fn dots_of(letters: &[(&Stroke, Trace)], elements: &ElementList, newest: i64, made: &Made, mm: f32) -> Vec<u64> {
    let mut ink = Vec::new();
    letters.iter().for_each(|(_, trace)| ink.extend(trace.straight_pieces(mm)));
    let height = height_of_letters(&ink, Vec2 { x: 0.0, y: 1.0 });
    let area = letters.iter().fold(Rect::EMPTY, |all, (stroke, _)| all.union(&stroke.path_bounds())).inflate(ABOVE * height);
    let latest = letters.iter().map(|(stroke, _)| stroke.created_ms).max().map_or(newest, |last| last.saturating_add(MAX_DELAY));

    let is_dot = |stroke: &&Stroke| {
        let bounds = stroke.path_bounds();
        bounds.width().max(bounds.height()) < DOT * height
    };
    let around = elements
        .iter()
        .filter_map(|e| e.as_stroke())
        .filter(|s| s.kind_bit() == kind::STROKE && s.created_ms <= newest && s.bounds().intersects(&area) && !made.has(s));
    let (dots, others): (Vec<&Stroke>, Vec<&Stroke>) = around.partition(is_dot);
    let goes = |id: u64| letters.iter().any(|(letter, _)| letter.id == id);
    let dots: Vec<&Stroke> = dots.into_iter().filter(|dot| dot.created_ms <= latest && !goes(dot.id)).collect();
    if dots.is_empty() {
        return Vec::new();
    }
    let hosts: Vec<(&Stroke, Trace)> = others.into_iter().map(|stroke| (stroke, Trace::new(stroke, PROBE_STEP * mm))).collect();
    let has_letter = |dot: &&Stroke| {
        let at = dot.path_bounds().center();
        let distance = |trace: &Trace| trace.0.iter().filter(|p| p.y > at.y).map(|p| p.distance(at)).fold(f32::INFINITY, f32::min);
        let nearest = hosts.iter().map(|(stroke, trace)| (stroke, distance(trace))).min_by(|a, b| a.1.total_cmp(&b.1));
        nearest.is_some_and(|(host, distance)| distance <= ABOVE * height && host.created_ms <= dot.created_ms && goes(host.id))
    };
    dots.into_iter().filter(has_letter).map(|dot| dot.id).collect()
}

/// How far the letters of `ink` reach in the direction `up`.
pub fn height_of_letters(ink: &[Line], up: Vec2) -> f32 {
    /// A line is taken as so many pieces.
    const PIECES: usize = 6;
    let pieces_of = |line: &Line| {
        let (a, b, length) = (line.a.dot(up), line.b.dot(up), line.length() / PIECES as f32);
        (0..PIECES).map(move |i| (a + (b - a) * (i as f32 + 0.5) / PIECES as f32, length))
    };
    let mut pieces: Vec<(f32, f32)> = ink.iter().flat_map(pieces_of).collect();
    pieces.sort_unstable_by(|a, b| a.0.total_cmp(&b.0));
    let total: f32 = pieces.iter().map(|piece| piece.1).sum();
    let (mut below, mut low, mut high) = (0.0, f32::INFINITY, f32::NEG_INFINITY);
    for (at, length) in pieces {
        if below + length > OUTSIDE_LETTERS * total && below < (1.0 - OUTSIDE_LETTERS) * total {
            (low, high) = (low.min(at), high.max(at));
        }
        below += length;
    }
    (high - low).max(0.0)
}
