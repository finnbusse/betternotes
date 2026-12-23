//! Small indices for the layout of a page: what belongs together and what lies at a height.

use crate::geom::Rect;

/// Sets of parts that belong together (union-find).
pub(super) struct Groups(Vec<usize>);

impl Groups {
    /// Every part on its own.
    pub fn new(count: usize) -> Groups {
        Groups((0..count).collect())
    }

    /// The part that stands for the set of `i`.
    pub fn root(&mut self, mut i: usize) -> usize {
        while self.0[i] != i {
            self.0[i] = self.0[self.0[i]];
            i = self.0[i];
        }
        i
    }

    /// Makes one set of the sets of `a` and `b`.
    pub fn join(&mut self, a: usize, b: usize) {
        let (a, b) = (self.root(a), self.root(b));
        self.0[a.max(b)] = a.min(b);
    }
}

/// Rectangles by their upper end, each with the lowest end so far, to look only at those that
/// reach into a range.
pub(super) struct Shelf(Vec<(Rect, f32, usize)>);

impl Shelf {
    pub fn new(items: impl Iterator<Item = (usize, Rect)>) -> Shelf {
        let mut sorted: Vec<(Rect, f32, usize)> = items.map(|(i, area)| (area, area.b, i)).collect();
        sorted.sort_by(|a, b| a.0.t.total_cmp(&b.0.t));
        let mut lowest = f32::NEG_INFINITY;
        for item in &mut sorted {
            lowest = lowest.max(item.1);
            item.1 = lowest;
        }
        Shelf(sorted)
    }

    /// The items that touch `area`, by their upper end.
    pub fn touching(&self, area: Rect) -> impl Iterator<Item = usize> + '_ {
        let from = self.0.partition_point(|item| item.1 < area.t);
        self.0[from..].iter().take_while(move |item| item.0.t <= area.b).filter(move |item| item.0.intersects(&area)).map(|item| item.2)
    }
}
