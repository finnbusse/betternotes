//! Puts words side by side: which of them form a line, where columns part it, how high it is.

use super::words::Word;
use super::TextRow;
use crate::geometry::round2;

// In font sizes:
/// Words have the same baseline when it differs by less than this.
const SAME_BASELINE: f64 = 0.05;
/// Words close to each other are in one line when their baselines are this close …
const CLOSE_BASELINE: f64 = 0.35;
/// … and there is less room than this between them.
const CLOSE: f64 = 1.0;
/// How far the baseline of small print (exponents, indices, inline fractions) may be above and
/// below that of its line.
const RAISED: f64 = 0.55;
const LOWERED: f64 = 0.4;
/// Small print is at most this far from its line.
const NEXT_TO: f64 = 0.3;
/// A wider gap parts a line in any case.
const COLUMN_GAP: f64 = 3.0;
/// A narrower gap parts it when the lines around have it too, down to this width when the text
/// after it is aligned …
const GUTTER: f64 = 0.4;
/// … and down to this one when it is not.
const RAGGED_GUTTER: f64 = 0.8;
/// Text that starts at the same place up to this is aligned.
const ALIGNED: f64 = 0.15;
/// The text on one side of a gutter is at least this wide in one of the lines, so that list
/// markers stay with their text.
const COLUMN: f64 = 2.5;
/// Parts of a word that are set differently touch each other.
const TOUCHING: f64 = 0.08;
/// Gaps between spaced letters are equal up to this.
const EQUAL: f64 = 0.03;

/// Lines above and below that are asked whether a gap is one between two columns.
const GUTTER_REACH: usize = 12;
/// How many of them have to have text on either side of it, and how many aligned text.
const GUTTER_LINES: usize = 4;
const ALIGNED_LINES: usize = 3;
/// Single letters with equal gaps are spaced letters from this number on, not a formula.
const SPACED_LETTERS: usize = 8;
/// Words whose slopes differ by more than about 0.7 degrees are never in one line.
const SAME_SLOPE: f64 = 0.012;
/// Letters are small print when they are smaller than those of the line by this factor.
const SMALL: f64 = 0.85;
/// Sizes that differ by more than this factor are never in one line (initials, watermarks).
const MAX_RATIO: f64 = 2.5;

/// Words side by side.
struct Line {
    /// From left to right.
    words: Vec<Word>,
    /// Mean height of the baseline where it crosses the left edge of the page.
    level: f64,
    /// Mean font size.
    size: f64,
    /// Width of the words, without the gaps.
    width: f64,
    l: f64,
    r: f64,
}

/// A gap between two words: its ends and the index of the word after it.
#[derive(Clone, Copy)]
struct Gap {
    l: f64,
    r: f64,
    next: usize,
}

/// The rows made of the words of a page, from top to bottom and from left to right.
pub(super) fn rows(mut words: Vec<Word>) -> Vec<TextRow> {
    let mut rows: Vec<(f64, TextRow)> = Vec::new();
    // Usually all words have the same slope: none, or that of a page scanned askew.
    while let Some(slope) = weighted_median(words.iter().map(|w| (w.slope, w.r - w.l))) {
        let same: Vec<Word> = words.iter().copied().filter(|w| (w.slope - slope).abs() <= SAME_SLOPE).collect();
        words.retain(|w| (w.slope - slope).abs() > SAME_SLOPE);
        let mut lines = part_columns(side_by_side(&same, slope), slope);
        attach_small_print(&mut lines);
        rows.extend(lines.iter().filter_map(|line| Some((line.level, line.row(slope)?))));
    }
    rows.sort_by(|a, b| a.0.total_cmp(&b.0).then(a.1.l.total_cmp(&b.1.l)));
    rows.into_iter().map(|(_, row)| row).collect()
}

/// The value with half of the weight below it.
fn weighted_median(values: impl Iterator<Item = (f64, f64)>) -> Option<f64> {
    let mut values: Vec<(f64, f64)> = values.collect();
    values.sort_by(|a, b| a.0.total_cmp(&b.0));
    let mut left = values.iter().map(|(_, weight)| weight).sum::<f64>() * 0.5;
    let found = values.iter().find(|(_, weight)| {
        left -= weight;
        left <= 0.0
    });
    found.or(values.last()).map(|(value, _)| *value)
}

impl Word {
    /// Height of the baseline where it would cross the left edge of the page.
    fn level(&self, slope: f64) -> f64 {
        let middle = (self.l + self.r) * 0.5;
        self.y + self.slope * (middle - self.l) - slope * middle
    }
}

impl Line {
    /// A line of at least one word.
    fn new(words: Vec<Word>, slope: f64) -> Line {
        let width: f64 = words.iter().map(|w| w.r - w.l).sum();
        let mean = |of: &dyn Fn(&Word) -> f64| words.iter().map(|w| of(w) * (w.r - w.l)).sum::<f64>() / width;
        Line {
            level: mean(&|w| w.level(slope)),
            size: mean(&|w| w.size),
            width,
            l: words.iter().fold(f64::INFINITY, |l, w| l.min(w.l)),
            r: words.iter().fold(f64::NEG_INFINITY, |r, w| r.max(w.r)),
            words,
        }
    }

    /// Takes in the words of another line.
    fn join(&mut self, other: Line) {
        let share = other.width / (self.width + other.width);
        self.level += (other.level - self.level) * share;
        self.size += (other.size - self.size) * share;
        self.width += other.width;
        (self.l, self.r) = (self.l.min(other.l), self.r.max(other.r));
        self.words.extend(other.words);
        self.words.sort_by(|a, b| a.l.total_cmp(&b.l));
    }

    /// The gaps between the words from a width of `min` on.
    fn gaps(&self, min: f64) -> Vec<Gap> {
        let mut r = f64::INFINITY;
        let mut gaps = Vec::new();
        for (next, word) in self.words.iter().enumerate() {
            if word.l - r >= min {
                gaps.push(Gap { l: r, r: word.l, next });
            }
            r = if next == 0 { word.r } else { r.max(word.r) };
        }
        gaps
    }

    /// The gap up to which two words are parts of the same one.
    fn joining_gap(&self) -> f64 {
        let touching = TOUCHING * self.size;
        let single = self.words.iter().filter(|word| word.letters == 1).count();
        if single < SPACED_LETTERS || 5 * single < 4 * self.words.len() {
            return touching;
        }
        // Letters set one by one with a gap after each.
        let gaps = self.gaps(touching);
        let Some(usual) = weighted_median(gaps.iter().map(|gap| (gap.r - gap.l, 1.0))) else { return touching };
        let equal = gaps.iter().filter(|gap| (gap.r - gap.l - usual).abs() <= EQUAL * self.size).count();
        if 5 * equal >= 4 * gaps.len() { usual + 2.0 * EQUAL * self.size } else { touching }
    }

    fn row(&self, slope: f64) -> Option<TextRow> {
        let weights = || self.words.iter().map(|w| w.r - w.l);
        let size = weighted_median(self.words.iter().map(|w| w.size).zip(weights()))?;
        let level = weighted_median(self.words.iter().map(|w| w.level(slope)).zip(weights()))?;
        let y = level + slope * (self.l + self.r) * 0.5;
        let is_main = |w: &&Word| w.size >= SMALL * size && (w.level(slope) - level).abs() <= 0.1 * size;
        let height = |of: fn(&Word) -> f64| self.words.iter().filter(is_main).map(of).fold(0.0, f64::max);
        let (up, down) = (height(|w| w.up), height(|w| w.down));

        let joining = self.joining_gap();
        let mut ends: Vec<f64> = Vec::with_capacity(2 * self.words.len());
        for word in &self.words {
            match ends.last_mut() {
                Some(r) if word.l <= *r + joining => *r = r.max(word.r),
                _ => ends.extend([word.l, word.r]),
            }
        }
        let (l, r) = (*ends.first()?, *ends.last()?);
        Some(TextRow { l: round2(l), t: round2(y - up), r: round2(r), b: round2(y + down), w: ends.into_iter().map(round2).collect() })
    }
}

/// Gathers the words into lines, from top to bottom.
fn side_by_side(words: &[Word], slope: f64) -> Vec<Line> {
    let lines = words.iter().map(|word| Line::new(vec![*word], slope)).collect();
    let lines = gather(lines, SAME_BASELINE, f64::INFINITY);
    gather(lines, CLOSE_BASELINE, CLOSE)
}

/// Joins lines whose baselines and ends are at most `tolerance` and `reach` font sizes apart.
fn gather(mut lines: Vec<Line>, tolerance: f64, reach: f64) -> Vec<Line> {
    lines.sort_by(|a, b| a.level.total_cmp(&b.level));
    let mut gathered: Vec<Line> = Vec::new();
    for line in lines {
        let offset = |other: &Line| (line.level - other.level).abs();
        // The lines come from top to bottom, so only the last ones are close enough.
        let above = gathered.iter_mut().rev().take_while(|other| offset(other) <= tolerance * line.size);
        let is_same = |other: &&mut Line| {
            let (small, large) = (line.size.min(other.size), line.size.max(other.size));
            offset(other) <= tolerance * small && large <= MAX_RATIO * small && line.l.max(other.l) - line.r.min(other.r) <= reach * small
        };
        match above.filter(is_same).min_by(|a, b| offset(a).total_cmp(&offset(b))) {
            Some(other) => other.join(line),
            None => gathered.push(line),
        }
    }
    gathered
}

/// Parts the lines, which come from top to bottom, where there is room between two columns.
fn part_columns(lines: Vec<Line>, slope: f64) -> Vec<Line> {
    let cuts = |(index, line): (usize, &Line)| -> Vec<usize> {
        let mut gaps = line.gaps(GUTTER * line.size);
        gaps.retain(|gap| gap.r - gap.l > COLUMN_GAP * line.size || is_gutter(&lines, index, *gap));
        gaps.into_iter().map(|gap| gap.next).collect()
    };
    let cuts: Vec<Vec<usize>> = lines.iter().enumerate().map(cuts).collect();
    let mut parted = Vec::with_capacity(lines.len());
    for (mut line, cuts) in lines.into_iter().zip(cuts) {
        for next in cuts.into_iter().rev() {
            parted.push(Line::new(line.words.split_off(next), slope));
        }
        parted.push(Line::new(line.words, slope));
    }
    parted
}

/// True when the lines around have the gap of the line `index` as well, or are on one side of it.
fn is_gutter(lines: &[Line], index: usize, gap: Gap) -> bool {
    let size = lines[index].size;
    // What the lines have in common of the gap, and the text they have on both sides of it.
    let Gap { mut l, mut r, .. } = gap;
    let mut starts: Vec<f64> = Vec::new();
    let (mut on_left, mut width_left, mut width_right) = (0, 0.0f64, 0.0f64);
    let mut ask = |line: &Line| {
        let end = line.words.iter().map(|w| w.r).filter(|end| *end < r).fold(f64::NEG_INFINITY, f64::max);
        let start = line.words.iter().map(|w| w.l).filter(|start| *start > l && *start > end).fold(f64::INFINITY, f64::min);
        let is_crossed = line.words.iter().any(|w| w.l < start && w.r > end);
        if is_crossed || r.min(start) - l.max(end) < GUTTER * size {
            return false;
        }
        (l, r) = (l.max(end), r.min(start));
        if end.is_finite() {
            on_left += 1;
            width_left = width_left.max(end - line.l);
        }
        if start.is_finite() {
            starts.push(start);
            width_right = width_right.max(line.r - start);
        }
        true
    };
    ask(&lines[index]);
    lines[..index].iter().rev().take(GUTTER_REACH).take_while(|line| ask(line)).count();
    lines[index + 1..].iter().take(GUTTER_REACH).take_while(|line| ask(line)).count();

    let aligned = starts.iter().filter(|start| **start - r <= ALIGNED * size).count();
    on_left >= GUTTER_LINES
        && starts.len() >= GUTTER_LINES
        && width_left.min(width_right) >= COLUMN * size
        && (aligned >= ALIGNED_LINES || r - l >= RAGGED_GUTTER * size)
}

/// Gives exponents, indices and the like to the line they are at.
fn attach_small_print(lines: &mut Vec<Line>) {
    lines.sort_by(|a, b| a.level.total_cmp(&b.level));
    let largest = lines.iter().fold(0.0, |size: f64, line| size.max(line.size));
    for small in 0..lines.len() {
        let Line { level, size, l, r, .. } = lines[small];
        let is_host = |host: &Line| {
            let offset = level - host.level;
            size <= SMALL * host.size
                && host.size <= MAX_RATIO * size
                && (-RAISED * host.size..=LOWERED * host.size).contains(&offset)
                && l <= host.r + NEXT_TO * host.size
                && r >= host.l - NEXT_TO * host.size
        };
        let above = (0..small).rev().take_while(|i| level - lines[*i].level <= LOWERED * largest);
        let below = (small + 1..lines.len()).take_while(|i| lines[*i].level - level <= RAISED * largest);
        let hosts = above.chain(below).filter(|i| !lines[*i].words.is_empty() && is_host(&lines[*i]));
        let host = hosts.min_by(|a, b| (level - lines[*a].level).abs().total_cmp(&(level - lines[*b].level).abs()));
        if let Some(host) = host {
            let words = std::mem::take(&mut lines[small].words);
            // The height of the line stays as it is.
            lines[host].words.extend(words);
            lines[host].words.sort_by(|a, b| a.l.total_cmp(&b.l));
        }
    }
    lines.retain(|line| !line.words.is_empty());
}
