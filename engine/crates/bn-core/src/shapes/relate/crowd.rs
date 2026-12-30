//! What a hand has to choose from: where there are many targets, coming near one of them says little; and what
//! many relations say together, like four corners that all come to the squares of the paper at once, says much.

use super::collect::{Found, With};
use super::solve::{dot, Basis};

/// On average over all places of a line, or of a plane, what is there is present by one in so many.
const MEAN: [f64; 2] = [2.0, 3.0];

/// Everything a hand could have meant where it is.
pub(crate) struct Crowd {
    /// How many numbers a row has.
    n: usize,
    /// The figure was drawn just now.
    is_drawn: bool,
    all: Vec<Rival>,
    /// For each of them two unit vectors, how its gaps change with what is free, and what would have to change
    /// for it, one after the other.
    rows: Vec<f64>,
    /// Those that come to something of their own for the hand.
    targets: Vec<Target>,
}

struct Rival {
    rank: usize,
    is_own: bool,
    /// It is about the squares of the paper.
    is_square: bool,
    odds: f64,
    /// 1 when the figure is there, 0 where the next one of its sort would be.
    presence: f64,
    /// Which target it is one of.
    target: usize,
}

struct Target {
    /// The first of its relations, and where its way begins: enough to see that most others go elsewhere.
    first: usize,
    begins: f64,
    /// How often one of them is meant.
    odds: f64,
    /// And the one that is meant most often.
    most: f64,
    /// The same, less the farther off it is.
    present: f64,
}

impl Crowd {
    pub fn new(n: usize, is_drawn: bool) -> Crowd {
        Crowd { n, is_drawn, all: Vec::new(), rows: Vec::new(), targets: Vec::new() }
    }

    /// Adds a relation the figure is `off`, and says its number.
    pub fn add(&mut self, found: &Found, off: f64, rows: &[Vec<f64>], gap: &[f64; 2]) -> usize {
        let presence = match found.with {
            // Where one line of the paper is far, the next one is near.
            With::Squares | With::Paper => 1.0 / MEAN[rows.len() - 1],
            With::Itself | With::Around => (1.0 - 2.0 * off / found.span).max(0.0),
        };
        self.all.push(Rival { rank: rows.len(), is_own: found.with == With::Itself, is_square: found.with == With::Squares, odds: found.odds, presence, target: 0 });
        for k in 0..2 {
            let row = &rows[k.min(rows.len() - 1)];
            let by = 1.0 / dot(row, row).sqrt().max(1e-12);
            self.rows.extend(row.iter().map(|v| v * by));
        }
        match rows {
            [row] => {
                let by = -gap[0] / dot(row, row);
                self.rows.extend(row.iter().map(|v| v * by));
            }
            _ => {
                let mut basis = Basis::new(self.n);
                rows.iter().zip(gap).for_each(|(row, gap)| _ = basis.push(row, -gap));
                self.rows.extend(basis.way());
            }
        }
        self.all.len() - 1
    }

    /// The rows of one of them, two and its way.
    fn rows(&self, i: usize) -> [&[f64]; 3] {
        let (one, more) = self.rows[3 * i * self.n..][..3 * self.n].split_at(self.n);
        let (other, way) = more.split_at(self.n);
        [one, other, way]
    }

    /// Whether the hand has to choose between the two. A form says nothing about a place; but in the hand all of
    /// it is a question of where the hand goes. Who draws on the squares means all of them.
    fn are_rivals(&self, one: &Rival, other: &Rival) -> bool {
        one.rank == other.rank && (!self.is_drawn || one.is_own == other.is_own && !(one.is_square && other.is_square))
    }

    /// Puts together those that come to the same for the hand, no farther than `same` from each other.
    pub fn gather(&mut self, same: f64) {
        let mut targets: Vec<Target> = Vec::new();
        for i in 0..self.all.len() {
            let (rival, rows) = (&self.all[i], self.rows(i));
            let begins = rows[2][0];
            let is_same = |target: &Target| {
                if (begins - target.begins).abs() > same || !self.are_rivals(rival, &self.all[target.first]) {
                    return false;
                }
                let others = self.rows(target.first);
                rows[2].iter().zip(others[2]).map(|(a, b)| (a - b).powi(2)).sum::<f64>() <= same * same
                    && like(rival.rank, rows, others) > 0.95
            };
            let at = targets.iter().position(is_same).unwrap_or(targets.len());
            if at == targets.len() {
                targets.push(Target { first: i, begins, odds: 0.0, most: 0.0, present: 0.0 });
            }
            targets[at].odds += rival.odds;
            targets[at].most = targets[at].most.max(rival.odds);
            targets[at].present += rival.odds * rival.presence;
            self.all[i].target = at;
        }
        self.targets = targets;
    }

    /// How many times as sure the relation with the number `i` is because others come to the same: whoever means
    /// any of them goes there. Which of them it is, is another question, and says how often each is meant.
    pub fn together(&self, i: usize) -> f64 {
        let target = &self.targets[self.all[i].target];
        if target.most > 0.0 { target.odds / target.most } else { 1.0 }
    }

    /// How many targets there are within reach of a hand that comes near this one by accident, this one counted.
    pub fn around(&self, i: usize) -> f64 {
        let (one, rows) = (&self.all[i], self.rows(i));
        let others = self.targets.iter().enumerate().filter(|(at, target)| *at != one.target && target.present > 0.0 && self.are_rivals(one, &self.all[target.first]));
        1.0 + MEAN[one.rank - 1] * others.map(|(_, target)| target.present * like(one.rank, rows, self.rows(target.first)).powi(2)).sum::<f64>()
    }
}

/// How much alike two relations are: 1 when they change the figure the same way, 0 when they have nothing to do
/// with each other.
fn like(rank: usize, a: [&[f64]; 3], b: [&[f64]; 3]) -> f64 {
    let square = |a: &[f64], b: &[f64]| dot(a, b).powi(2);
    match rank {
        1 => square(a[0], b[0]),
        _ => 0.5 * (square(a[0], b[0]) + square(a[0], b[1]) + square(a[1], b[0]) + square(a[1], b[1])),
    }
}
