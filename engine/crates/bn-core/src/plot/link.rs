//! How the lines of a slider say to which plot they belong.
//!
//! A slider lies anywhere on the page, and it has too few points for the text of its plot
//! ([`super::memory`]). Its points carry 48 bits instead, over and over again: which letter, which part
//! of the slider, the checksum of the text and one of these bits. A time has 24 bits; the highest
//! eight, which are the number of a word in a text and never 0 there, are 0 here, then follow four bits
//! that say which quarter (1 to 4) and twelve of the link.

use super::letters::Parameter;
use super::spec::Key;
use crate::model::{Sample, StrokeData};

const QUARTERS: usize = 4;
const BITS: usize = 12;

/// What a line of a slider is.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub(super) enum Piece {
    Ring,
    Rail,
    Value,
    Notch,
    NotchNumber,
}

impl Piece {
    const ALL: [Piece; 5] = [Piece::Ring, Piece::Rail, Piece::Value, Piece::Notch, Piece::NotchNumber];

    pub fn of(key: Key) -> Option<Piece> {
        match key {
            Key::Ring(_) => Some(Piece::Ring),
            Key::Rail(_) => Some(Piece::Rail),
            Key::Value(_) => Some(Piece::Value),
            Key::Notch(..) => Some(Piece::Notch),
            Key::NotchNumber(..) => Some(Piece::NotchNumber),
            _ => None,
        }
    }
}

/// What a line of a slider remembers.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(super) struct Link {
    /// The checksum of the text of its plot.
    pub sum: u32,
    pub letter: Parameter,
    pub piece: Piece,
}

impl Link {
    /// The times for the four quarters.
    fn times(self) -> [u32; QUARTERS] {
        let first = (self.letter.number() as u8) << 3 | self.piece as u8;
        let mut bytes = [0; 8];
        bytes[2] = first;
        bytes[3..7].copy_from_slice(&self.sum.to_be_bytes());
        bytes[7] = check(&bytes[2..7]);
        let bits = u64::from_be_bytes(bytes);
        std::array::from_fn(|i| ((i + 1) as u32) << BITS | (bits >> (BITS * (QUARTERS - 1 - i))) as u32 & 0xFFF)
    }

    /// What the line says, by what most of its points say about each quarter. `None` when they do not
    /// say everything, or nothing that can be right.
    pub fn of(stroke: &StrokeData) -> Option<Link> {
        if !is_linked(stroke) {
            return None;
        }
        let mut said: [Vec<(u16, u32)>; QUARTERS] = Default::default();
        for (quarter, part) in stroke.samples.iter().filter_map(carried) {
            match said[quarter].iter_mut().find(|(other, _)| *other == part) {
                Some((_, count)) => *count += 1,
                None => said[quarter].push((part, 1)),
            }
        }
        let mut bits = 0u64;
        for votes in &said {
            bits = bits << BITS | u64::from(votes.iter().max_by_key(|(_, count)| *count)?.0);
        }
        let bytes = &bits.to_be_bytes()[2..];
        if check(&bytes[..5]) != bytes[5] {
            return None;
        }
        let letter = Parameter::numbered(usize::from(bytes[0] >> 3))?;
        let piece = *Piece::ALL.get(usize::from(bytes[0] & 7))?;
        Some(Link { sum: u32::from_be_bytes([bytes[1], bytes[2], bytes[3], bytes[4]]), letter, piece })
    }

    /// Writes the link into all points of a line.
    pub fn write(self, stroke: &mut StrokeData) {
        for (sample, time) in stroke.samples.iter_mut().zip(self.times().into_iter().cycle()) {
            let (x, y, pressure, tilt, _) = sample.to_lattice();
            *sample = Sample::from_lattice(x, y, pressure, tilt, time);
        }
    }
}

fn check(bytes: &[u8]) -> u8 {
    crc32fast::hash(bytes) as u8
}

/// The quarter a point carries, from 0, and its bits.
fn carried(sample: &Sample) -> Option<(usize, u16)> {
    let (.., time) = sample.to_lattice();
    let quarter = (time >> BITS) as usize;
    (1..=QUARTERS).contains(&quarter).then(|| (quarter - 1, (time & 0xFFF) as u16))
}

/// Whether the line may be one of a slider: its first point decides, so that all others are looked at
/// once only.
pub(super) fn is_linked(stroke: &StrokeData) -> bool {
    stroke.shape.is_none() && stroke.is_polyline() && stroke.samples.first().is_some_and(|sample| carried(sample).is_some())
}
