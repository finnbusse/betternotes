//! A small single-stroke alphabet, so that the numbers of a coordinate system are ink like
//! everything else: digits, signs, `π`, the names of axes and functions with the prime of a
//! derivative, and the letters that stand for a number, in the manner of technical lettering.
//!
//! Glyphs are drawn on a grid in which a digit is 1 high, with the baseline at 0 and y pointing
//! up. Each one is a list of strokes, each stroke straight lines and arcs drawn in one go.
//! [`super::read`] recognises numbers by comparing ink with the same strokes.

use crate::geom::{dvec2, DVec2};

/// One step of a pen on the glyph grid.
#[derive(Clone, Copy)]
enum Step {
    /// A straight line to the point, or the start of the stroke.
    To(f64, f64),
    /// An arc of the ellipse around `(x, y)` with the radii `(rx, ry)`, from one angle to the
    /// other in degrees, counterclockwise when they grow; a straight line leads to its start.
    Arc(f64, f64, f64, f64, f64, f64),
}

use Step::{Arc, To};

/// A character: how far the next one is away, and its strokes.
pub(super) struct Glyph {
    pub symbol: char,
    width: f64,
    strokes: &'static [&'static [Step]],
}

/// Angle between two points of an arc, in degrees.
const ARC_STEP: f64 = 12.0;
/// No stroke of the alphabet has more points.
pub(super) const MAX_POINTS: usize = 80;
/// Space between two characters.
const SPACING: f64 = 0.24;

const GLYPHS: [Glyph; 34] = [
    Glyph { symbol: '0', width: 0.58, strokes: &[&[Arc(0.29, 0.5, 0.29, 0.5, 90.0, 450.0)]] },
    Glyph { symbol: '1', width: 0.3, strokes: &[&[To(0.0, 0.72), To(0.3, 1.0), To(0.3, 0.0)]] },
    Glyph { symbol: '2', width: 0.56, strokes: &[&[Arc(0.28, 0.71, 0.27, 0.29, 165.0, -38.0), To(0.0, 0.0), To(0.56, 0.0)]] },
    Glyph {
        symbol: '3',
        width: 0.56,
        strokes: &[&[Arc(0.26, 0.755, 0.24, 0.245, 150.0, -90.0), Arc(0.26, 0.265, 0.3, 0.265, 80.0, -150.0)]],
    },
    Glyph { symbol: '4', width: 0.6, strokes: &[&[To(0.4, 1.0), To(0.0, 0.28), To(0.6, 0.28)], &[To(0.43, 0.55), To(0.43, 0.0)]] },
    Glyph { symbol: '5', width: 0.56, strokes: &[&[To(0.52, 1.0), To(0.1, 1.0), To(0.05, 0.54), Arc(0.25, 0.31, 0.31, 0.31, 118.0, -145.0)]] },
    Glyph {
        symbol: '6',
        width: 0.58,
        strokes: &[&[Arc(0.78, 0.31, 0.78, 0.76, 114.0, 180.0), Arc(0.29, 0.31, 0.29, 0.31, 180.0, 540.0)]],
    },
    Glyph { symbol: '7', width: 0.56, strokes: &[&[To(0.0, 1.0), To(0.56, 1.0), To(0.18, 0.0)]] },
    Glyph {
        symbol: '8',
        width: 0.56,
        strokes: &[&[Arc(0.28, 0.765, 0.235, 0.235, 270.0, 630.0), Arc(0.28, 0.265, 0.28, 0.265, 90.0, -270.0)]],
    },
    Glyph {
        symbol: '9',
        width: 0.58,
        strokes: &[&[Arc(0.29, 0.69, 0.29, 0.31, 0.0, 360.0), Arc(-0.2, 0.69, 0.78, 0.76, 0.0, -66.0)]],
    },
    Glyph { symbol: '-', width: 0.4, strokes: &[&[To(0.0, 0.46), To(0.4, 0.46)]] },
    Glyph { symbol: ',', width: 0.1, strokes: &[&[To(0.1, 0.04), To(0.0, -0.18)]] },
    Glyph { symbol: '.', width: 0.04, strokes: &[&[To(0.0, 0.02), To(0.04, 0.02)]] },
    Glyph {
        symbol: 'π',
        width: 0.66,
        strokes: &[
            &[Arc(0.12, 0.52, 0.12, 0.14, 180.0, 90.0), To(0.66, 0.66)],
            &[To(0.24, 0.66), To(0.17, 0.0)],
            &[To(0.47, 0.66), Arc(0.59, 0.14, 0.13, 0.14, 180.0, 290.0)],
        ],
    },
    Glyph { symbol: 'x', width: 0.52, strokes: &[&[To(0.0, 0.66), To(0.52, 0.0)], &[To(0.52, 0.66), To(0.0, 0.0)]] },
    Glyph { symbol: 'y', width: 0.52, strokes: &[&[To(0.0, 0.66), To(0.26, 0.02)], &[To(0.52, 0.66), To(0.14, -0.3)]] },
    Glyph { symbol: 'f', width: 0.4, strokes: &[&[Arc(0.38, 0.8, 0.22, 0.22, 62.0, 180.0), To(0.16, 0.0)], &[To(0.0, 0.62), To(0.36, 0.62)]] },
    Glyph {
        symbol: 'g',
        width: 0.5,
        strokes: &[&[Arc(0.25, 0.35, 0.25, 0.31, 40.0, 400.0)], &[To(0.5, 0.66), To(0.5, -0.06), Arc(0.25, -0.06, 0.25, 0.24, 0.0, -140.0)]],
    },
    Glyph { symbol: '′', width: 0.16, strokes: &[&[To(0.16, 1.02), To(0.03, 0.68)]] },
    Glyph { symbol: 'h', width: 0.48, strokes: &[&[To(0.0, 1.0), To(0.0, 0.0)], &[To(0.0, 0.4), Arc(0.24, 0.4, 0.24, 0.26, 180.0, 0.0), To(0.48, 0.0)]] },
    Glyph { symbol: ' ', width: 0.1, strokes: &[] },
    Glyph { symbol: '=', width: 0.44, strokes: &[&[To(0.0, 0.57), To(0.44, 0.57)], &[To(0.0, 0.29), To(0.44, 0.29)]] },
    Glyph { symbol: 'a', width: 0.5, strokes: &[&[Arc(0.25, 0.33, 0.25, 0.33, 0.0, 360.0)], &[To(0.5, 0.66), To(0.5, 0.0)]] },
    Glyph { symbol: 'b', width: 0.5, strokes: &[&[To(0.0, 1.0), To(0.0, 0.0)], &[Arc(0.25, 0.33, 0.25, 0.33, 180.0, 540.0)]] },
    Glyph { symbol: 'c', width: 0.46, strokes: &[&[Arc(0.26, 0.33, 0.26, 0.33, 48.0, 312.0)]] },
    Glyph { symbol: 'd', width: 0.5, strokes: &[&[Arc(0.25, 0.33, 0.25, 0.33, 0.0, 360.0)], &[To(0.5, 1.0), To(0.5, 0.0)]] },
    Glyph {
        symbol: 'k',
        width: 0.44,
        strokes: &[&[To(0.0, 1.0), To(0.0, 0.0)], &[To(0.42, 0.66), To(0.0, 0.24)], &[To(0.13, 0.37), To(0.44, 0.0)]],
    },
    Glyph {
        symbol: 'm',
        width: 0.78,
        strokes: &[
            &[To(0.0, 0.66), To(0.0, 0.0)],
            &[To(0.0, 0.44), Arc(0.195, 0.45, 0.195, 0.21, 180.0, 0.0), To(0.39, 0.0)],
            &[To(0.39, 0.44), Arc(0.585, 0.45, 0.195, 0.21, 180.0, 0.0), To(0.78, 0.0)],
        ],
    },
    Glyph { symbol: 'n', width: 0.46, strokes: &[&[To(0.0, 0.66), To(0.0, 0.0)], &[To(0.0, 0.42), Arc(0.23, 0.43, 0.23, 0.23, 180.0, 0.0), To(0.46, 0.0)]] },
    Glyph { symbol: 'p', width: 0.5, strokes: &[&[To(0.0, 0.66), To(0.0, -0.34)], &[Arc(0.25, 0.33, 0.25, 0.33, 180.0, 540.0)]] },
    Glyph { symbol: 'q', width: 0.5, strokes: &[&[Arc(0.25, 0.33, 0.25, 0.33, 0.0, 360.0)], &[To(0.5, 0.66), To(0.5, -0.34)]] },
    Glyph { symbol: 'r', width: 0.3, strokes: &[&[To(0.0, 0.66), To(0.0, 0.0)], &[To(0.0, 0.38), Arc(0.26, 0.38, 0.26, 0.28, 180.0, 78.0)]] },
    Glyph { symbol: 's', width: 0.42, strokes: &[&[Arc(0.21, 0.495, 0.19, 0.165, 42.0, 270.0), Arc(0.21, 0.165, 0.21, 0.165, 90.0, -142.0)]] },
    Glyph {
        symbol: 't',
        width: 0.34,
        strokes: &[&[To(0.13, 0.92), To(0.13, 0.17), Arc(0.3, 0.17, 0.17, 0.17, 180.0, 282.0)], &[To(0.0, 0.66), To(0.32, 0.66)]],
    },
];

/// The strokes of a glyph as lines through points, on the glyph grid.
pub(super) fn strokes_of(glyph: &Glyph) -> impl Iterator<Item = Vec<DVec2>> + '_ {
    glyph.strokes.iter().map(|steps| {
        let mut line = Vec::new();
        for step in *steps {
            match *step {
                To(x, y) => line.push(dvec2(x, y)),
                Arc(x, y, rx, ry, from, to) => {
                    let n = ((to - from).abs() / ARC_STEP).ceil();
                    line.extend((0..=n as usize).map(|i| {
                        let (sin, cos) = (from + (to - from) * i as f64 / n).to_radians().sin_cos();
                        dvec2(x + rx * cos, y + ry * sin)
                    }));
                }
            }
        }
        // Where one arc continues another the point is there twice.
        line.dedup_by(|a, b| a.distance(*b) < 1e-9);
        line
    })
}

/// All characters.
pub(super) fn alphabet() -> &'static [Glyph] {
    &GLYPHS
}

fn glyph(symbol: char) -> Option<&'static Glyph> {
    GLYPHS.iter().find(|glyph| glyph.symbol == symbol)
}

/// Distance from the start of a glyph to the start of the next one.
pub(super) fn advance(glyph: &Glyph) -> f64 {
    glyph.width + SPACING
}

/// Width of `text` when digits are 1 high.
pub(super) fn width(text: &str) -> f64 {
    let widths = text.chars().filter_map(glyph).map(advance);
    (widths.sum::<f64>() - SPACING).max(0.0)
}

/// Writes `text` with its baseline starting at `at` and digits `height` pt high. Characters
/// outside the alphabet are left out.
pub(super) fn write(text: &str, at: DVec2, height: f64) -> Vec<Vec<DVec2>> {
    let mut lines = Vec::new();
    let mut x = at.x;
    for glyph in text.chars().filter_map(glyph) {
        for mut line in strokes_of(glyph) {
            for p in &mut line {
                *p = dvec2(x + p.x * height, at.y - p.y * height);
            }
            lines.push(line);
        }
        x += advance(glyph) * height;
    }
    lines
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn strokes_stay_small_and_inside_their_glyph() {
        for glyph in alphabet() {
            // The hook of an f hangs over.
            let right = glyph.width + if glyph.symbol == 'f' { 0.1 } else { 0.02 };
            for line in strokes_of(glyph) {
                assert!((2..=MAX_POINTS).contains(&line.len()), "{}: {} points", glyph.symbol, line.len());
                for p in line {
                    assert!((-0.02..=right).contains(&p.x) && (-0.341..=1.03).contains(&p.y), "{}: {p:?}", glyph.symbol);
                }
            }
        }
    }

    #[test]
    fn writing_takes_the_width_it_says() {
        for text in ["0", "10", "-2,5", "3π", "0.75", "x"] {
            let lines = write(text, dvec2(100.0, 50.0), 7.0);
            let (mut left, mut right) = (f64::INFINITY, f64::NEG_INFINITY);
            for p in lines.iter().flatten() {
                (left, right) = (left.min(p.x), right.max(p.x));
                assert!(p.y <= 50.0 + 0.31 * 7.0 && p.y >= 43.0 - 0.1, "{text}: {p:?}");
            }
            assert!((left - 100.0).abs() < 0.2 && (right - 100.0 - width(text) * 7.0).abs() < 0.2, "{text}: {left}..{right}");
        }
        assert_eq!(width(""), 0.0);
        assert!((width("a = 1") - (0.5 + 0.1 + 0.44 + 0.1 + 0.3 + 4.0 * SPACING)).abs() < 1e-12, "a space has a width");
        assert!(write("äß", dvec2(0.0, 0.0), 7.0).is_empty(), "nothing for unknown characters");
    }
}
