//! Scenes: what is on a page, what a hand means to draw next to it, and which relations must be true
//! afterwards. A scene is drawn with the noise of a hand, at any place, turned and as large as you
//! like; nothing in it is a coordinate the result is compared with.

use crate::geom::{dist_sq_point_segment, vec2, Affine, Vec2};
use crate::model::Stroke;
use crate::page::Page;
use crate::shapes::{Around, Figure, Hand, Motion, Node, Pull, SNAP_CATCHES};
use crate::snapping::PaperGrid;
use crate::testutil::{open_page, stroke_data, Rng};
use std::f32::consts::FRAC_PI_2;
use std::sync::Arc;

/// Points per millimetre of the page.
pub const MM: f32 = 72.0 / 25.4;

/// How far something is off, in pt.
pub type Off = Box<dyn Fn(&Figure, &[Figure]) -> f32>;

pub struct Scene {
    pub name: &'static str,
    /// What is on the page, in mm.
    pub page: Vec<Figure>,
    /// What the hand means.
    pub meant: Figure,
    /// Width of the squares of the paper in mm. The scene is not turned then.
    pub squares: Option<f32>,
    /// What must be true of the result and the page.
    pub must: Vec<(&'static str, Off)>,
}

/// What came of a scene.
pub struct Played {
    pub page: Vec<Figure>,
    pub drawn: Figure,
    pub got: Pull,
    pub glass: f32,
    pub squares: Option<f32>,
    /// What must be true and how far it is off.
    pub offs: Vec<(&'static str, f32)>,
}

impl Played {
    pub fn is_right(&self) -> bool {
        self.offs.iter().all(|(_, off)| *off < 0.02)
    }
}

/// How a scene is placed and drawn.
#[derive(Clone, Copy, Debug)]
pub struct Cast {
    /// How large the page is on the glass, 1 for its natural size.
    pub zoom: f32,
    /// How large, how far turned and where the scene is.
    pub scale: f32,
    pub turn: f32,
    pub shift: Vec2,
    /// How far the hand is off a place it aims at, in x and in y (mm on the glass, standard deviation;
    /// never more than twice that).
    pub tremble: f32,
    /// How far it is off a round it draws in one go, as a share of its size.
    pub slant: f32,
}

impl Cast {
    /// Some way to draw a scene that is `size` mm large on paper with squares, or on paper without: from as
    /// large as a hand to as large as the glass.
    pub fn any(rng: &mut Rng, size: f32, squares: bool) -> Cast {
        let glass = rng.range(60.0, 170.0);
        let scale = if squares { 1.0 } else { rng.range(0.4, 1.8) };
        Cast {
            zoom: (glass / (size * scale)).min(5.0),
            scale,
            turn: if squares { 0.0 } else { rng.range(0.0, 6.28) },
            shift: vec2(rng.range(100.0, 300.0), rng.range(100.0, 300.0)),
            tremble: 0.45,
            slant: 0.02,
        }
    }
}

/// A number of the normal distribution that is not one in a hundred.
pub fn normal(rng: &mut Rng) -> f32 {
    loop {
        let (u, v) = (rng.unit().max(1e-6), rng.unit());
        let n = (-2.0 * u.ln()).sqrt() * (6.283_185_5 * v).cos();
        if n.abs() <= 2.0 {
            return n;
        }
    }
}

pub fn path(points: &[(f32, f32)], closed: bool) -> Figure {
    Figure::Path { nodes: points.iter().map(|(x, y)| Node::corner(vec2(*x, *y))).collect(), closed, arrow: false }
}

pub fn line(a: (f32, f32), b: (f32, f32)) -> Figure {
    path(&[a, b], false)
}

pub fn circle(center: (f32, f32), radius: f32) -> Figure {
    Figure::Ellipse { center: vec2(center.0, center.1), u: vec2(radius, 0.0), v: vec2(0.0, radius) }
}

/// A figure as a hand draws it that means `figure`.
pub fn drawn(figure: &Figure, cast: &Cast, rng: &mut Rng) -> Figure {
    let off = cast.tremble * MM / cast.zoom;
    match figure.clone() {
        Figure::Path { nodes, closed, arrow } => {
            let meant = nodes.clone();
            let mut nodes: Vec<Node> = nodes.iter().map(|node| Node { at: node.at + vec2(normal(rng), normal(rng)) * off, ..*node }).collect();
            // Between two ends a curve is drawn in one go: it goes with them, and is off its form a little.
            for i in (1..nodes.len().max(1) - 1).filter(|i| meant[*i].smooth) {
                let [a, b] = [i - 1, i + 1].map(|k| nodes[k].at - meant[k].at);
                nodes[i].at = meant[i].at + a.mid(b) + vec2(normal(rng), normal(rng)) * (cast.slant * meant[i - 1].at.distance(meant[i + 1].at));
            }
            Figure::Path { nodes, closed, arrow }
        }
        Figure::Ellipse { center, u, v } => {
            let mut arm = |arm: Vec2| arm * (1.0 + cast.slant * normal(rng) + off * normal(rng) / arm.length());
            let (u, v) = (arm(u), arm(v));
            Figure::Ellipse { center: center + vec2(normal(rng), normal(rng)) * off, u, v }
        }
    }
}

/// A page with `figures` on it.
pub fn page_with(figures: &[Figure]) -> Arc<Page> {
    let page = open_page("relate");
    for figure in figures {
        page.add_stroke(|id| Stroke::new(figure.store(&stroke_data(id, crate::model::Brush::Shape, 1.2, Vec::new()))));
    }
    page
}

pub fn hand(zoom: f32, squares: Option<f32>, origin: Vec2) -> Hand {
    let grid = squares.map(|step| PaperGrid::from_array([origin.x, origin.y, step * MM, step * MM]));
    Hand::new(zoom / MM, grid, SNAP_CATCHES)
}

impl Scene {
    /// Its diagonal in mm.
    pub fn size(&self) -> f32 {
        let area = self.page.iter().fold(self.meant.area(), |area, figure| area.union(&figure.area()));
        area.width().hypot(area.height())
    }

    /// Whether a side of what is meant runs nearly level or upright by chance with `cast`: nobody can say
    /// then whether that was meant.
    pub fn is_ambiguous(&self, cast: &Cast) -> bool {
        let meant = self.meant.transformed(&self.placing(cast));
        let handles = meant.handles();
        let is_round = matches!(meant, Figure::Ellipse { .. });
        let sides = if meant.is_closed() { handles.len() } else { handles.len() - 1 };
        !is_round && (0..sides).any(|i| {
            let way = handles[(i + 1) % handles.len()].at - handles[i].at;
            let off = way.angle().rem_euclid(FRAC_PI_2);
            let off = off.min(FRAC_PI_2 - off);
            off > 0.001 && off < 0.14
        })
    }

    /// Some way to draw it that can be understood.
    pub fn cast(&self, rng: &mut Rng) -> Cast {
        loop {
            let cast = Cast::any(rng, self.size(), self.squares.is_some());
            if self.squares.is_some() || !self.is_ambiguous(&cast) {
                return cast;
            }
        }
    }

    /// Where the scene is with `cast`.
    pub fn placing(&self, cast: &Cast) -> Affine {
        let about = self.meant.center();
        let to = Affine::scale_rotate_about(about, cast.scale * MM, cast.turn);
        let shift = if self.squares.is_some() { vec2(0.0, 0.0) } else { cast.shift };
        // The squares of the paper begin at the origin of the scene.
        to.then(&Affine::translation(shift.x, shift.y))
    }

    /// Plays the scene: draws what is meant the way a hand would and settles it.
    pub fn play(&self, cast: &Cast, rng: &mut Rng) -> Played {
        let to = self.placing(cast);
        let page: Vec<Figure> = self.page.iter().map(|figure| figure.transformed(&to)).collect();
        let drawn = drawn(&self.meant.transformed(&to), cast, rng);
        let got = settled(&page, &drawn, hand(cast.zoom, self.squares, to.apply(vec2(0.0, 0.0))), 0.15 * MM / cast.zoom);
        let offs = self.must.iter().map(|(name, off)| (*name, off(got.figure(), &page))).collect();
        Played { page, drawn, got, glass: cast.zoom / MM, squares: self.squares, offs }
    }
}

/// `drawn` settled among `page`.
pub fn settled(page: &[Figure], drawn: &Figure, hand: Hand, rough: f32) -> Pull {
    let view = page_with(page).view();
    let around = Around::new(&view, drawn.area(), None, hand);
    let end = drawn.handles().last().map_or(Vec2::ZERO, |handle| handle.at);
    let mut pull = Pull::new(drawn.clone(), Motion::Follow { anchor: end }, around);
    pull.settle(rough);
    pull
}

/// How far the nodes, or the centre and the axes, of two figures are apart at most. Infinite for figures of
/// another kind.
pub fn apart(one: &Figure, other: &Figure) -> f32 {
    match (one, other) {
        (Figure::Path { nodes: a, closed: c, arrow: x }, Figure::Path { nodes: b, closed: d, arrow: y }) => {
            let is_like = a.len() == b.len() && c == d && x == y && a.iter().zip(b).all(|(a, b)| a.smooth == b.smooth);
            if is_like { a.iter().zip(b).map(|(a, b)| a.at.distance(b.at)).fold(0.0, f32::max) } else { f32::INFINITY }
        }
        (Figure::Ellipse { .. }, Figure::Ellipse { .. }) => {
            // Wherever the axes of a circle are.
            let line = |a: &Figure, b: &Figure| {
                let line = b.polyline();
                let off = |p: &Vec2| line.windows(2).map(|w| dist_sq_point_segment(*p, w[0], w[1])).fold(f32::INFINITY, f32::min).sqrt();
                a.polyline().iter().map(off).fold(0.0, f32::max)
            };
            one.center().distance(other.center()).max(line(one, other))
        }
        _ => f32::INFINITY,
    }
}

// What can be true, said without the relations that are tested.

pub fn node(figure: &Figure, i: usize) -> Vec2 {
    figure.handles()[i].at
}

pub fn center(figure: &Figure) -> Vec2 {
    figure.center()
}

/// How far `p` is from the line through node `i` of `figure` and the next one.
pub fn off_line(p: Vec2, figure: &Figure, i: usize) -> f32 {
    let n = figure.handles().len();
    let (a, b) = (node(figure, i), node(figure, (i + 1) % n));
    ((b - a).normalized().cross(p - a)).abs()
}

/// How far the line from node `i` of one is from being square to that of the other, at its end.
pub fn off_square(one: &Figure, i: usize, other: &Figure, k: usize) -> f32 {
    let side = |figure: &Figure, i: usize| node(figure, (i + 1) % figure.handles().len()) - node(figure, i);
    side(one, i).dot(side(other, k).normalized()).abs()
}

pub fn off_parallel(one: &Figure, i: usize, other: &Figure, k: usize) -> f32 {
    let side = |figure: &Figure, i: usize| node(figure, (i + 1) % figure.handles().len()) - node(figure, i);
    side(one, i).cross(side(other, k).normalized()).abs()
}

pub fn length(figure: &Figure, i: usize) -> f32 {
    node(figure, i).distance(node(figure, (i + 1) % figure.handles().len()))
}

/// The straight sides of a figure.
fn sides(figure: &Figure) -> Vec<(Vec2, Vec2)> {
    let Figure::Path { nodes, closed, .. } = figure else { return Vec::new() };
    let n = nodes.len();
    let ways = (0..if *closed { n } else { n - 1 }).map(|i| (nodes[i], nodes[(i + 1) % n]));
    ways.filter(|(a, b)| !a.smooth && !b.smooth).map(|(a, b)| (a.at, b.at)).collect()
}

/// The points of a figure: ends, corners, middles and centres, that of an arc as well.
fn points(figure: &Figure) -> Vec<Vec2> {
    let is_round = matches!(figure, Figure::Ellipse { .. });
    let corners = if is_round { Vec::new() } else { figure.handles().iter().map(|handle| handle.at).collect() };
    let middles = sides(figure).into_iter().map(|(a, b)| a.mid(b));
    let is_arc = matches!(figure, Figure::Path { nodes, .. } if nodes.len() == 3 && nodes[1].smooth);
    corners.into_iter().chain(middles).chain([figure.center()]).chain(is_arc.then(|| hub(figure))).collect()
}

/// Where the sides of figures cross, each as a figure that is only a point.
pub fn crossings(figures: &[Figure]) -> Vec<Figure> {
    let all: Vec<(Vec2, Vec2)> = figures.iter().flat_map(sides).collect();
    let mut found = Vec::new();
    for (i, (a, b)) in all.iter().enumerate() {
        for (c, d) in &all[i + 1..] {
            let across = (*b - *a).cross(*d - *c);
            let (t, s) = ((*c - *a).cross(*d - *c) / across, (*c - *a).cross(*b - *a) / across);
            if (0.0..=1.0).contains(&t) && (0.0..=1.0).contains(&s) {
                let at = a.lerp(*b, t);
                found.push(circle((at.x, at.y), 1e-3));
            }
        }
    }
    found
}

/// Whether `figure` has clearly nothing to do with `other`: nothing of it is nearer than `reach` to being on,
/// touching, or as large as something there, and no directions are nearer than `turn` to each other.
pub fn is_clear(figure: &Figure, other: &Figure, reach: f32, turn: f32) -> bool {
    let off = |p: Vec2, (a, b): (Vec2, Vec2)| {
        // Also from its continuation.
        let way = (b - a).normalized();
        let along = way.dot(p - a) / a.distance(b);
        if (-1.2..2.2).contains(&along) { way.cross(p - a).abs() } else { f32::INFINITY }
    };
    let lines_clear = |one: &Figure, two: &Figure| points(one).iter().all(|p| sides(two).iter().all(|side| off(*p, *side) > reach));
    let rounds_clear = |one: &Figure, two: &Figure| {
        let Figure::Ellipse { center, u, .. } = one else { return true };
        let r = u.length();
        let beside = |p: Vec2| (p.distance(*center) - r).abs() > reach;
        let touches = |side: (Vec2, Vec2)| (off(*center, side) - r).abs() <= reach;
        let round = match two {
            Figure::Ellipse { center: c, u: w, .. } => {
                let (way, s) = (c.distance(*center), w.length());
                (way - r - s).abs() > reach && (way - (r - s).abs()).abs() > reach && (r - s).abs() > 0.2 * r
            }
            _ => true,
        };
        points(two).iter().all(|p| beside(*p)) && !sides(two).into_iter().any(touches) && round
    };
    let turned = |(a, b): (Vec2, Vec2), (c, d): (Vec2, Vec2)| {
        let by = ((b - a).angle() - (d - c).angle()).rem_euclid(FRAC_PI_2);
        by.min(FRAC_PI_2 - by) > turn && (a.distance(b) / c.distance(d) - 1.0).abs() > 0.2
    };
    points(figure).iter().all(|p| points(other).iter().all(|q| p.distance(*q) > reach))
        && lines_clear(figure, other)
        && lines_clear(other, figure)
        && rounds_clear(figure, other)
        && rounds_clear(other, figure)
        && sides(figure).iter().all(|one| sides(other).iter().all(|two| turned(*one, *two)))
}

/// The radius of a circle, and how far it is from being one.
pub fn radius(figure: &Figure) -> (f32, f32) {
    let Figure::Ellipse { u, v, .. } = figure else { return (f32::NAN, f32::NAN) };
    (u.length(), (u.length() - v.length()).abs() + u.dot(*v).abs() / u.length())
}

/// An arc from the first point over the second to the third.
pub fn arc(points: [(f32, f32); 3]) -> Figure {
    let nodes = points.iter().enumerate().map(|(i, (x, y))| Node { at: vec2(*x, *y), smooth: i == 1 }).collect();
    Figure::Path { nodes, closed: false, arrow: false }
}

/// The centre of an arc: where the lines square to its two halves meet.
pub fn hub(arc: &Figure) -> Vec2 {
    let [a, b, c] = [0, 1, 2].map(|i| node(arc, i));
    let (p, q) = (b - a, c - b);
    let t = (c - a).dot(q) / (2.0 * p.cross(q));
    a.mid(b) + p.perp() * t
}

/// How far a circle is from touching the line from node `i` of `other`.
pub fn off_touching(circle: &Figure, other: &Figure, i: usize) -> f32 {
    (off_line(center(circle), other, i) - radius(circle).0).abs()
}
