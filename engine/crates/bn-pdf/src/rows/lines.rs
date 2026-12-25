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
/// A narrower gap parts it when the lines around have it too: down to this width when the text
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
/// Single letters with equal gaps are spaced letters from this number on.
const SPACED_LETTERS: usize = 8;
/// Words whose slopes differ by more than about 0.7 degrees are never in one line.
const SAME_SLOPE: f64 = 0.012;
/// A gap between columns is wider than the usual one between words by at least this factor:
/// words may be aligned by chance, and are in a font whose letters all have one width.
const UNUSUAL: f64 = 1.3;
/// Lines above and below a number in the margin that are looked at, …
const MARGIN_REACH: usize = 4;
/// … how far away they may be, in font sizes, …
const MARGIN_NEAR: f64 = 10.0;
/// … and how many of them there have to be.
const MARGIN_LINES: usize = 3;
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

impl Gap {
    fn width(&self) -> f64 {
        self.r - self.l
    }
}

/// The rows made of the words of a page, from top to bottom and from left to right.
pub(super) fn rows(mut words: Vec<Word>) -> Vec<TextRow> {
    let mut rows: Vec<(f64, TextRow)> = Vec::new();
    // Usually all words have the same slope: none, or that of a page scanned askew.
    while let Some(slope) = weighted_median(words.iter().map(|w| (w.slope, w.r - w.l))) {
        let same: Vec<Word> = words.iter().copied().filter(|w| (w.slope - slope).abs() <= SAME_SLOPE).collect();
        words.retain(|w| (w.slope - slope).abs() > SAME_SLOPE);
        let mut lines = part_margins(part_columns(side_by_side(&same, slope), slope), slope);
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

    /// Font size of most of the line. Small print makes the mean size smaller.
    fn main_size(&self) -> f64 {
        weighted_median(self.words.iter().map(|w| (w.size, w.r - w.l))).unwrap_or(self.size)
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
        let single = self.words.iter().filter(|word| word.letters == 1);
        // The gaps of a term are as equal, but it has digits and signs.
        let letters = single.clone().filter(|word| word.is_letter).count();
        if single.count() < SPACED_LETTERS || 5 * letters < 4 * self.words.len() {
            return touching;
        }
        // Letters set one by one with a gap after each.
        let gaps = self.gaps(touching);
        let Some(usual) = weighted_median(gaps.iter().map(|gap| (gap.width(), 1.0))) else { return touching };
        let equal = gaps.iter().filter(|gap| (gap.width() - usual).abs() <= EQUAL * self.size).count();
        if 5 * equal >= 4 * gaps.len() { usual + 2.0 * EQUAL * self.size } else { touching }
    }

    fn row(&self, slope: f64) -> Option<TextRow> {
        let weights = || self.words.iter().map(|w| w.r - w.l);
        let size = self.main_size();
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
    let gaps: Vec<Vec<Gap>> = lines.iter().map(|line| line.gaps(0.0)).collect();
    let widths = lines.iter().zip(&gaps).flat_map(|(line, gaps)| gaps.iter().map(|gap| (gap.width() / line.size, 1.0)));
    let usual = weighted_median(widths.filter(|(width, _)| *width < RAGGED_GUTTER)).unwrap_or(0.0);
    let min = GUTTER.max(UNUSUAL * usual);

    let mut parted = Vec::with_capacity(lines.len());
    for (index, line) in lines.iter().enumerate() {
        let size = line.size;
        let is_cut = |gap: &&Gap| {
            gap.width() > COLUMN_GAP * size || (gap.width() >= min * size && Gutter::is_at(&lines, &gaps, index, **gap, min * size))
        };
        let mut from = 0;
        for next in gaps[index].iter().filter(is_cut).map(|gap| gap.next).chain([line.words.len()]) {
            parted.push(Line::new(line.words[from..next].to_vec(), slope));
            from = next;
        }
    }
    parted
}

/// The room between two columns: what the gaps of lines below each other have in common.
struct Gutter {
    l: f64,
    r: f64,
    /// Number of lines with text on the left, and the width of the widest.
    lefts: usize,
    width_left: f64,
    /// The lines with text on the right, the line in question first, and the width of the widest.
    rights: Vec<Right>,
    width_right: f64,
}

/// The text of a line on the right of a gutter.
struct Right {
    start: f64,
    /// The gap in front of it is as wide as the next one in the line. In justified text those
    /// between words are, and they may be aligned by chance.
    is_word_gap: bool,
}

impl Gutter {
    /// True when a gap of the line `index` is a part of a gutter that is at least `min` wide.
    fn is_at(lines: &[Line], gaps: &[Vec<Gap>], index: usize, gap: Gap, min: f64) -> bool {
        let mut gutter = Gutter { l: gap.l, r: gap.r, lefts: 0, width_left: 0.0, rights: Vec::new(), width_right: 0.0 };
        let mut go_on = |i: usize| gutter.go_through(&lines[i], &gaps[i], min);
        go_on(index);
        (0..index).rev().take(GUTTER_REACH).all(&mut go_on);
        (index + 1..lines.len()).take(GUTTER_REACH).all(&mut go_on);

        let size = lines[index].size;
        if gutter.lefts.min(gutter.rights.len()) < GUTTER_LINES || gutter.width_left.min(gutter.width_right) < COLUMN * size {
            return false;
        }
        let r = gutter.r;
        let is_aligned = |right: &Right| right.start - r <= ALIGNED * size;
        if gutter.rights.iter().filter(|right| is_aligned(right)).count() >= ALIGNED_LINES {
            gutter.rights.retain(is_aligned);
        } else if r - gutter.l < RAGGED_GUTTER * size || gutter.rights[0].is_word_gap {
            return false;
        }
        let word_gaps = gutter.rights.iter().filter(|right| right.is_word_gap).count();
        2 * word_gaps <= gutter.rights.len()
    }

    /// Narrows the gutter to the room that a line leaves; false when it leaves less than `min`.
    fn go_through(&mut self, line: &Line, gaps: &[Gap], min: f64) -> bool {
        let before = Gap { l: f64::NEG_INFINITY, r: line.l, next: 0 };
        let after = Gap { l: line.r, r: f64::INFINITY, next: line.words.len() };
        let common = |gap: &Gap| gap.r.min(self.r) - gap.l.max(self.l);
        let Some(gap) = gaps.iter().chain([&before, &after]).max_by(|a, b| common(a).total_cmp(&common(b))) else { return false };
        if common(gap) < min {
            return false;
        }
        // Lines with all their text further away are those of other columns.
        let reach = COLUMN_GAP * line.size;
        let is_near = gap.l >= self.l - reach || gap.r <= self.r + reach;
        (self.l, self.r) = (self.l.max(gap.l), self.r.min(gap.r));
        if is_near && gap.l.is_finite() {
            self.lefts += 1;
            self.width_left = self.width_left.max(gap.l - line.l);
        }
        if is_near && gap.r.is_finite() {
            let is_like = |other: &Gap| (other.width() - gap.width()).abs() <= EQUAL * line.size;
            let is_beside = |pair: &[Gap]| pair[0].next == gap.next && is_like(&pair[1]) || pair[1].next == gap.next && is_like(&pair[0]);
            self.rights.push(Right { start: gap.r, is_word_gap: gaps.windows(2).any(is_beside) });
            self.width_right = self.width_right.max(line.r - gap.r);
        }
        true
    }
}

/// Parts the numbers of the lines, which stand in the margin of a text, from the text.
fn part_margins(lines: Vec<Line>, slope: f64) -> Vec<Line> {
    let gap = |a: &Word, b: &Word| b.l.max(a.l) - b.r.min(a.r);
    // Whether `number` is one, next to a word whose neighbour on the other side is `then`.
    let is_cut = |index: usize, number: &Word, word: &Word, then: Option<&Word>| {
        let usual = then.map_or(0.0, |then| gap(word, then));
        number.is_number && gap(number, word) >= (GUTTER * lines[index].size).max(UNUSUAL * usual) && is_margin(&lines, index, number)
    };
    let mut parted = Vec::with_capacity(lines.len());
    for (index, line) in lines.iter().enumerate() {
        let first = matches!(&line.words[..], [number, word, rest @ ..] if is_cut(index, number, word, rest.first()));
        let last = matches!(&line.words[usize::from(first)..], [rest @ .., word, number] if is_cut(index, number, word, rest.last()));
        let text = usize::from(first)..line.words.len() - usize::from(last);
        for part in [0..text.start, text.clone(), text.end..line.words.len()] {
            if !part.is_empty() {
                parted.push(Line::new(line.words[part].to_vec(), slope));
            }
        }
    }
    parted
}

/// True when the lines around have nothing but numbers where this one of the line `index` stands.
fn is_margin(lines: &[Line], index: usize, number: &Word) -> bool {
    let line = &lines[index];
    let is_near = |other: &&Line| {
        (other.level - line.level).abs() <= MARGIN_NEAR * line.size && other.l < line.r && other.r > line.l && other.words.iter().any(|word| !word.is_number)
    };
    let above = lines[..index].iter().rev().filter(is_near).take(MARGIN_REACH);
    let below = lines[index + 1..].iter().filter(is_near).take(MARGIN_REACH);
    let is_free = |other: &Line| other.words.iter().all(|word| word.is_number || word.l >= number.r || word.r <= number.l);
    let mut around = 0;
    above.chain(below).all(|other| {
        around += 1;
        is_free(other)
    }) && around >= MARGIN_LINES
}

/// Gives exponents, indices and the like to the line they are at.
fn attach_small_print(lines: &mut Vec<Line>) {
    lines.sort_by(|a, b| a.level.total_cmp(&b.level));
    let sizes: Vec<f64> = lines.iter().map(Line::main_size).collect();
    let largest = sizes.iter().copied().fold(0.0, f64::max);
    for small in 0..lines.len() {
        let size = sizes[small];
        let Line { level, l, r, .. } = lines[small];
        let is_host = |host: &Line, main: f64| {
            let offset = level - host.level;
            size <= SMALL * main
                && main <= MAX_RATIO * size
                && (-RAISED * main..=LOWERED * main).contains(&offset)
                && l <= host.r + NEXT_TO * main
                && r >= host.l - NEXT_TO * main
        };
        let above = (0..small).rev().take_while(|i| level - lines[*i].level <= LOWERED * largest);
        let below = (small + 1..lines.len()).take_while(|i| lines[*i].level - level <= RAISED * largest);
        let hosts = above.chain(below).filter(|i| !lines[*i].words.is_empty() && is_host(&lines[*i], sizes[*i]));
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
