//! What a stroke is as geometry, and how it is stored.
//!
//! A [`Figure`] is a path through a few nodes or an ellipse. This is the only place that knows how
//! the kinds of shapes of a page file and figures correspond; everything else asks a figure for its
//! pieces, its line or its handles.
//!
//! **Curves.** One smooth node between two corners makes the arc of a circle through the three. More
//! of them make a spline: at each node it has the direction of the circle through this node and its two
//! neighbours, but never one that leads backwards. Each piece is a cubic whose arms have the length with
//! which it is an arc of a circle when both ends leave it at the same angle. So nodes on a circle give the
//! circle, no piece loops, turns back or swings farther out than half of its length, and a node
//! that is moved changes the two pieces before and the two after it and nothing else.
//!
//! **Storage.** The format of page files has no kind for a path with bends or curves, and an unknown one
//! would make older versions call the page damaged. Bent lines are therefore a [`ShapeKind::Line`] with
//! more points, which every version draws. A path with a smooth node is a polyline with the
//! flag [`STROKE_CURVE`]; what is a node says the tilt of its samples ([`Marks`]), which no version uses
//! to draw a polyline.

use std::f64::consts::{FRAC_PI_2, PI, TAU};

use super::construct::{arrow_head, default_barb, shape_polyline, shape_samples};
use crate::geom::{path_length, vec2, Affine, DVec2, Rect, Vec2};
use crate::model::{quantum, Sample, ShapeKind, ShapeMeta, StrokeData};
use crate::model::{STROKE_CURVE, STROKE_CUT_END, STROKE_CUT_START, STROKE_POLYLINE};

/// An open path of straight lines with bends (`NativeEngine.SHAPE_PATH`). Never stored.
pub const SHAPE_PATH: i32 = 7;
/// A path with a smooth node (`NativeEngine.SHAPE_CURVE`). Never stored.
pub const SHAPE_CURVE: i32 = 8;
/// The bits of all figures (`NativeEngine.SHAPE_MASK_ALL`).
pub const SHAPE_MASK_ALL: u32 = 0x1FE;

/// Largest distance (pt) of the flattened line from the curve.
const TOLERANCE: f64 = 0.01;
/// About as many points a curve has at most, unless it has more nodes.
const MAX_POINTS: f64 = 680.0;
/// Chords of a whole circle at least, however small it is.
const MIN_CHORDS: f64 = 24.0;
/// The arc through three points nearly in line would be of a circle this many times as large as they are, and more than
/// half of it, when the middle one lies outside of the two others.
const MAX_SPAN: f64 = 4.0;
/// An arc that rises less than this (pt) above its chord is straight.
const MIN_RISE: f64 = 1e-4;
/// The arms of a cubic that is half of a sine wave, as a share of its length.
const WAVE: f64 = 0.3642;
/// ... and the cosine of the steepest one.
const STEEP: f64 = 0.1;
/// Corners this near (pt) to those of a rectangle make one, wherever on the page they are.
const RIGHT: f32 = 0.02;

/// A place where the line of a path has a node.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Node {
    /// Where it is.
    pub at: Vec2,
    /// The line goes through without a corner. Says nothing at the ends of an open path.
    pub smooth: bool,
}

impl Node {
    /// A corner, or an end.
    pub fn corner(at: Vec2) -> Node {
        Node { at, smooth: false }
    }

    /// A node the line goes through smoothly.
    pub fn smooth(at: Vec2) -> Node {
        Node { at, smooth: true }
    }
}

/// What a stroke is as geometry.
#[derive(Clone, Debug, PartialEq)]
pub enum Figure {
    /// Nodes joined by pieces. Between two corners: straight; with one smooth node between them: the arc
    /// of a circle through the three; with more: a smooth curve through all.
    Path {
        /// The nodes in the order of the line.
        nodes: Vec<Node>,
        /// The last node is joined with the first one.
        closed: bool,
        /// The line has an arrow head at its last node.
        arrow: bool,
    },
    /// Centre and two conjugate half axes.
    Ellipse {
        /// The centre.
        center: Vec2,
        /// From the centre to the line.
        u: Vec2,
        /// The other half axis: the tangent at the end of one runs along the other.
        v: Vec2,
    },
}

/// The line of a path between one node and the next.
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Piece {
    /// A straight line.
    Straight {
        /// Where it begins.
        from: Vec2,
        /// Where it ends.
        to: Vec2,
    },
    /// Part of a circle. The two pieces at the one smooth node between two corners are parts of the same circle.
    Arc {
        /// Where it begins.
        from: Vec2,
        /// Where it ends.
        to: Vec2,
        /// The centre of the circle.
        center: DVec2,
        /// The angle it covers in radians, positive when it runs clockwise on the page.
        sweep: f64,
    },
    /// A cubic Bézier curve.
    Cubic([Vec2; 4]),
}

impl Piece {
    /// Where it begins and ends.
    pub fn ends(&self) -> (Vec2, Vec2) {
        match *self {
            Piece::Straight { from, to } | Piece::Arc { from, to, .. } | Piece::Cubic([from, _, _, to]) => (from, to),
        }
    }

    /// The point at `t` between 0 (its beginning) and 1 (its end), exact at both.
    pub fn at(&self, t: f32) -> Vec2 {
        let (from, to) = self.ends();
        if t <= 0.0 {
            return from;
        }
        if t >= 1.0 {
            return to;
        }
        match *self {
            Piece::Straight { from, to } => from.lerp(to, t),
            Piece::Arc { from, center, sweep, .. } => {
                let (sin, cos) = (sweep * f64::from(t)).sin_cos();
                let arm = DVec2::from(from) - center;
                (center + arm * cos + arm.perp() * sin).rounded()
            }
            Piece::Cubic(points) => {
                let [a, b, c, d] = points.map(DVec2::from);
                let t = f64::from(t);
                let s = 1.0 - t;
                (a * (s * s * s) + b * (3.0 * s * s * t) + c * (3.0 * s * t * t) + d * (t * t * t)).rounded()
            }
        }
    }

    /// Into how many chords it is divided to stay within `tolerance` of itself.
    fn chords(&self, tolerance: f64) -> f64 {
        match *self {
            Piece::Straight { .. } => 1.0,
            Piece::Arc { from, center, sweep, .. } => {
                let radius = center.distance(from.into());
                let step = 2.0 * (1.0 - (tolerance / radius.max(tolerance)).min(0.5)).acos();
                (sweep.abs() / step).max(MIN_CHORDS * sweep.abs() / TAU).ceil().max(1.0)
            }
            Piece::Cubic(points) => {
                let [a, b, c, d] = points.map(DVec2::from);
                let bend = (a - b * 2.0 + c).length().max((b - c * 2.0 + d).length());
                (0.75 * bend / tolerance).sqrt().ceil().max(1.0)
            }
        }
    }
}

/// What the hand may change of a figure. Few numbers; everything else follows from them.
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Motion {
    /// Everything, a little: right after recognition.
    Settle,
    /// One of [`Figure::handles`]. What the figure keeps then, a rectangle its right angles, follows from it.
    Handle(usize),
    /// The last node of an open path follows the pen; a closed figure is scaled and turned about its centre.
    Follow {
        /// Where the pen was when the figure was found.
        anchor: Vec2,
    },
    /// The whole figure is moved: its centre goes where the hand is.
    Body,
    /// The figure, one of any size, is stretched between a point and the hand (the shape tool).
    Span {
        /// Where the hand came down.
        from: Vec2,
    },
}

/// What a handle of a figure changes.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Role {
    /// An end or a corner.
    Corner = 0,
    /// A node the line goes through smoothly.
    Smooth = 1,
    /// The end of an axis of an ellipse.
    Axis = 2,
}

/// A place where a figure can be taken hold of to change it.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Handle {
    /// Where it is.
    pub at: Vec2,
    /// What it is.
    pub role: Role,
}

/// The two half axes of an ellipse, square to each other, given by any two conjugate ones. The first is
/// the one next to `u`, so what is square already stays as it is.
pub fn main_axes(u: Vec2, v: Vec2) -> (Vec2, Vec2) {
    let (a, b) = (DVec2::from(u), DVec2::from(v));
    if a.dot(b).abs() <= 1e-3 * a.length() * b.length() {
        return (u, v);
    }
    // The point of the ellipse at angle t is farthest from the centre where its way is square to it.
    let t = 0.5 * (2.0 * a.dot(b)).atan2(a.dot(a) - b.dot(b));
    let (sin, cos) = t.sin_cos();
    let (major, minor) = (a * cos + b * sin, b * cos - a * sin);
    let along = |axis: DVec2| axis.dot(a).abs() / axis.length().max(f64::MIN_POSITIVE);
    let (first, second) = if along(major) >= along(minor) { (major, minor) } else { (minor, major) };
    // On the same sides as they were.
    let first = if first.dot(a) < 0.0 { first * -1.0 } else { first };
    let second = if first.cross(second) * a.cross(b) < 0.0 { second * -1.0 } else { second };
    (first.rounded(), second.rounded())
}

/// How the line turns at `at` on its way from `before` to `after`: the angles from the direction it comes in to
/// its direction there, and from that to the direction it goes on in.
fn turns(before: DVec2, at: DVec2, after: DVec2) -> (f64, f64) {
    let (come, go) = (at - before, after - at);
    // Straight back is a turn to the same side at every node: a ring of two nodes is a circle.
    let turn = (come.cross(go) + 0.0).atan2(come.dot(go));
    let whole = turn.abs();
    // On the circle through the three the shorter chord takes the smaller part. More than a quarter turn
    // away from either chord the line would go backwards.
    let part = (come.length() * whole.sin()).atan2(go.length() + come.length() * whole.cos());
    let part = part.clamp((whole - FRAC_PI_2).max(0.0), whole.min(FRAC_PI_2));
    (part.copysign(turn), (whole - part).copysign(turn))
}

fn turned(v: DVec2, angle: f64) -> DVec2 {
    let (sin, cos) = angle.sin_cos();
    v * cos + v.perp() * sin
}

/// The curve from `from` to `to` that leaves the way straight there by `out` and ends `back` before it.
fn cubic(from: Vec2, to: Vec2, out: f64, back: f64) -> Piece {
    let (a, d) = (DVec2::from(from), DVec2::from(to));
    let chord = d - a;
    // With both angles the same this is the arc of a circle. Between two bends to different sides, as from the crest of
    // a wave to its trough, the line has to be done with the one before the other begins. However steep that is, an arm
    // is left: without one the line has no direction at its end.
    let arm = |here: f64, there: f64| {
        let wave = (-there / here).clamp(0.0, 1.0);
        let round = 2.0 / (3.0 * (1.0 + here.cos()));
        if wave > 0.0 { round + wave * (WAVE * here.cos().max(STEEP) - round) } else { round }
    };
    let (b, c) = (a + turned(chord, -out) * arm(out, back), d - turned(chord, back) * arm(back, out));
    Piece::Cubic([from, b.rounded(), c.rounded(), to])
}

/// The two pieces of the arc from `from` through `through` to `to`.
fn arc(from: Vec2, through: Vec2, to: Vec2) -> [Piece; 2] {
    let straight = [Piece::Straight { from, to: through }, Piece::Straight { from: through, to }];
    let [a, b, c] = [from, through, to].map(DVec2::from);
    if a.distance(b) < MIN_RISE || b.distance(c) < MIN_RISE {
        return straight;
    }
    let (center, sweeps) = if a.distance(c) < MIN_RISE {
        // Back where it began: the circle with both points opposite each other.
        (a.lerp(b, 0.5), [PI, PI])
    } else {
        let (ab, ac) = (b - a, c - a);
        let area = 2.0 * ab.cross(ac);
        let (bb, cc) = (ab.dot(ab), ac.dot(ac));
        let to_center = (ab.perp() * cc - ac.perp() * bb) * (1.0 / area);
        let radius = to_center.length();
        // Half of the turn at the centre is the angle at the third point.
        let sweep = |from: DVec2, to: DVec2, third: DVec2| 2.0 * (from - third).cross(to - third).atan2((from - third).dot(to - third));
        let sweeps = [sweep(a, b, c), sweep(b, c, a)];
        let whole = sweeps[0] + sweeps[1];
        let size = a.distance(b).max(b.distance(c)).max(a.distance(c));
        let rise = radius * (1.0 - (0.5 * whole.abs().min(PI)).cos());
        if !radius.is_finite() || rise < MIN_RISE || whole.abs() > PI && radius > MAX_SPAN * size {
            return straight;
        }
        (a + to_center, sweeps)
    };
    [Piece::Arc { from, to: through, center, sweep: sweeps[0] }, Piece::Arc { from: through, to, center, sweep: sweeps[1] }]
}

/// The pieces of a path, one from each node to the next.
fn joined(nodes: &[Node], closed: bool) -> Vec<Piece> {
    let n = nodes.len();
    if n < 2 || !nodes.iter().all(|node| node.at.is_finite()) {
        return Vec::new();
    }
    let count = if closed { n } else { n - 1 };
    let at = |i: usize| nodes[i % n].at;
    let exact = |i: usize| DVec2::from(at(i));
    let is_smooth = |i: usize| nodes[i % n].smooth && (closed || (1..n - 1).contains(&(i % n)));
    let mut pieces = Vec::with_capacity(count);
    for i in 0..count {
        let (from, to) = (at(i), at(i + 1));
        // Counted a round later, so that the node before the first one has a number.
        let piece = match (is_smooth(i), is_smooth(i + 1)) {
            (false, false) => Piece::Straight { from, to },
            (false, true) if !is_smooth(i + 2) => arc(from, to, at(i + 2))[0],
            (true, false) if !is_smooth(i + n - 1) => arc(at(i + n - 1), from, to)[1],
            (false, true) => {
                let (back, _) = turns(exact(i), exact(i + 1), exact(i + 2));
                cubic(from, to, back, back)
            }
            (true, false) => {
                let (_, out) = turns(exact(i + n - 1), exact(i), exact(i + 1));
                cubic(from, to, out, out)
            }
            (true, true) => {
                let (_, out) = turns(exact(i + n - 1), exact(i), exact(i + 1));
                let (back, _) = turns(exact(i), exact(i + 1), exact(i + 2));
                cubic(from, to, out, back)
            }
        };
        pieces.push(piece);
    }
    pieces
}

impl Figure {
    /// The figure the stroke is. `None` for ink drawn by hand, for pieces the eraser has left, for the
    /// curves, numbers and sliders of a graph. The axes and ticks of a graph are stored like the lines and arrows of
    /// a hand and are figures too.
    pub fn of(stroke: &StrokeData) -> Option<Figure> {
        match &stroke.shape {
            Some(shape) => Figure::from_shape(shape),
            None => Marks::of(stroke).map(|marks| marks.figure(stroke)),
        }
    }

    /// The figure a stored shape describes, `None` when it has not the points of its kind.
    pub fn from_shape(shape: &ShapeMeta) -> Option<Figure> {
        let points = shape.points.as_slice();
        if !points.iter().all(|p| p.is_finite()) {
            return None;
        }
        let path = |points: &[Vec2], closed: bool, arrow: bool| {
            Some(Figure::Path { nodes: points.iter().copied().map(Node::corner).collect(), closed, arrow })
        };
        match (shape.kind, points.len()) {
            (ShapeKind::Line, 2..) => path(points, false, false),
            (ShapeKind::Arrow, 4) => path(&points[..2], false, true),
            // Its nodes, and then a barb, the tip once more, and the other barb.
            (ShapeKind::Arrow, n @ 6..) if points[n - 2] == points[n - 4] => path(&points[..n - 3], false, true),
            (ShapeKind::Rectangle, 4) | (ShapeKind::Triangle, 3) | (ShapeKind::Polygon, 3..) => path(points, true, false),
            (ShapeKind::Ellipse, 3) => Some(Figure::Ellipse { center: points[0], u: points[1] - points[0], v: points[2] - points[0] }),
            _ => None,
        }
    }

    /// True when the line has a smooth node, so that a page file has no kind for it.
    pub fn is_curved(&self) -> bool {
        match self {
            Figure::Path { nodes, closed: true, .. } => nodes.iter().any(|node| node.smooth),
            Figure::Path { nodes, .. } => nodes.len() > 2 && nodes[1..nodes.len() - 1].iter().any(|node| node.smooth),
            Figure::Ellipse { .. } => false,
        }
    }

    /// True for a figure without ends.
    pub fn is_closed(&self) -> bool {
        matches!(self, Figure::Ellipse { .. } | Figure::Path { closed: true, .. })
    }

    /// True for the four corners of a rectangle.
    pub fn has_right_angles(&self) -> bool {
        let Figure::Path { nodes, closed: true, .. } = self else { return false };
        let [a, b, c, d] = nodes.as_slice() else { return false };
        let far = nodes.iter().map(|node| node.at.x.abs().max(node.at.y.abs())).fold(0.0, f32::max);
        // As far as single precision can tell, out where there is no page any more.
        let slack = RIGHT + 1e-6 * far;
        let (one, other) = (c.at - a.at, d.at - b.at);
        !self.is_curved() && (a.at.mid(c.at)).distance(b.at.mid(d.at)) <= slack && (one.length() - other.length()).abs() <= slack
    }

    /// False when a coordinate is not a number.
    pub fn is_finite(&self) -> bool {
        match self {
            Figure::Path { nodes, .. } => nodes.iter().all(|node| node.at.is_finite()),
            Figure::Ellipse { center, u, v } => center.is_finite() && u.is_finite() && v.is_finite(),
        }
    }

    /// What the figure is called by the app: `SHAPE_*`.
    pub fn code(&self) -> i32 {
        let kind = match self {
            _ if self.is_curved() => return SHAPE_CURVE,
            Figure::Ellipse { .. } => ShapeKind::Ellipse,
            Figure::Path { arrow: true, closed: false, .. } => ShapeKind::Arrow,
            Figure::Path { nodes, closed: false, .. } if nodes.len() > 2 => return SHAPE_PATH,
            Figure::Path { nodes, closed: true, .. } if nodes.len() == 3 => ShapeKind::Triangle,
            Figure::Path { nodes, closed: true, .. } if nodes.len() > 2 => {
                if self.has_right_angles() {
                    ShapeKind::Rectangle
                } else {
                    ShapeKind::Polygon
                }
            }
            Figure::Path { .. } => ShapeKind::Line,
        };
        kind as i32
    }

    /// The exact geometry of a path, one piece from each node to the next; the last piece of a closed one leads back
    /// to its first node. Nothing for an ellipse.
    pub fn pieces(&self) -> Vec<Piece> {
        match self {
            Figure::Path { nodes, closed, .. } => joined(nodes, *closed),
            Figure::Ellipse { .. } => Vec::new(),
        }
    }

    /// The line as points at most 0.01 pt off, without an arrow head, and the numbers of the points that are
    /// nodes. Closed lines end where they begin.
    pub fn line(&self) -> (Vec<Vec2>, Vec<usize>) {
        let Figure::Path { nodes, closed, .. } = self else {
            return (self.shape().map_or_else(Vec::new, |shape| shape_polyline(&shape)), Vec::new());
        };
        let pieces = self.pieces();
        let chords = fitting(&pieces);
        let mut line = Vec::with_capacity(chords.iter().sum::<usize>() + 1);
        let mut places = Vec::with_capacity(nodes.len());
        for (piece, n) in pieces.iter().zip(chords) {
            places.push(line.len());
            line.extend((0..n).map(|i| piece.at(i as f32 / n as f32)));
        }
        if *closed && !pieces.is_empty() {
            line.push(nodes[0].at);
        } else if let Some(last) = nodes.last() {
            places.push(line.len());
            line.push(last.at);
        }
        (line, places)
    }

    /// What is drawn: the line, with the usual head for an arrow.
    pub fn polyline(&self) -> Vec<Vec2> {
        let (mut line, _) = self.line();
        if self.has_head() {
            let head = head(&line, 1.0);
            line.extend(head);
        }
        line
    }

    fn has_head(&self) -> bool {
        matches!(self, Figure::Path { nodes, closed: false, arrow: true } if nodes.len() > 1)
    }

    /// The centre of an ellipse, the middle of all nodes of a path.
    pub fn center(&self) -> Vec2 {
        match self {
            Figure::Ellipse { center, .. } => *center,
            Figure::Path { nodes, .. } => {
                let sum = nodes.iter().fold(DVec2::default(), |sum, node| sum + node.at.into());
                (sum * (1.0 / nodes.len().max(1) as f64)).rounded()
            }
        }
    }

    /// The box around the line, without the width of the ink and without an arrow head.
    pub fn area(&self) -> Rect {
        match self {
            Figure::Ellipse { center, u, v } => {
                let reach = vec2(u.x.hypot(v.x), u.y.hypot(v.y));
                Rect::from_corners(*center - reach, *center + reach)
            }
            Figure::Path { nodes, .. } if !self.is_curved() => Rect::from_points(nodes.iter().map(|node| node.at)),
            Figure::Path { .. } => Rect::from_points(self.line().0),
        }
    }

    /// Where the figure can be taken hold of: every node of a path in order; of an ellipse the ends of both axes,
    /// first one of each and then those opposite.
    pub fn handles(&self) -> Vec<Handle> {
        match self {
            Figure::Path { nodes, closed, .. } => {
                let last = nodes.len().saturating_sub(1);
                let is_smooth = |i: usize, node: &Node| node.smooth && (*closed || i > 0 && i < last);
                let role = |i: usize, node: &Node| if is_smooth(i, node) { Role::Smooth } else { Role::Corner };
                nodes.iter().enumerate().map(|(i, node)| Handle { at: node.at, role: role(i, node) }).collect()
            }
            Figure::Ellipse { center, u, v } => {
                let (u, v) = main_axes(*u, *v);
                [u, v, -u, -v].map(|arm| Handle { at: *center + arm, role: Role::Axis }).to_vec()
            }
        }
    }

    /// The figure mapped by `m`. Exact for ellipses and straight paths; a curve becomes the one through the nodes
    /// where they are then. Like ink, no point ends up farther out than it can be stored.
    pub fn transformed(&self, m: &Affine) -> Figure {
        let place = |p: Vec2| {
            let p = m.apply(p);
            vec2(quantum::storable(p.x), quantum::storable(p.y))
        };
        match self {
            Figure::Path { nodes, closed, arrow } => {
                Figure::Path { nodes: nodes.iter().map(|node| Node { at: place(node.at), ..*node }).collect(), closed: *closed, arrow: *arrow }
            }
            Figure::Ellipse { center, u, v } => {
                let middle = place(*center);
                Figure::Ellipse { center: middle, u: place(*center + *u) - middle, v: place(*center + *v) - middle }
            }
        }
    }

    /// The figure as the shape of a page file, without an arrow head. `None` when it has no kind there.
    fn shape(&self) -> Option<ShapeMeta> {
        let kind = match self.code() {
            SHAPE_PATH => ShapeKind::Line,
            code => ShapeKind::from_code(i64::from(code))?,
        };
        let points = match self {
            Figure::Path { nodes, .. } => nodes.iter().map(|node| node.at).collect(),
            Figure::Ellipse { center, u, v } => vec![*center, *center + *u, *center + *v],
        };
        Some(ShapeMeta { kind, points })
    }

    /// The stroke that is this figure, with the id, colour, brush, width and time of `like`. When `like` is a
    /// figure itself, what is the same in both stays as it is: all of it, the size of an arrow head, or the pieces
    /// of a curve between nodes that have kept their places to each other.
    pub fn store(&self, like: &StrokeData) -> StrokeData {
        let old = Figure::of(like);
        if old.as_ref() == Some(self) {
            return like.clone();
        }
        if let Some(moved) = old.as_ref().and_then(|old| old.moved_to(self, like)) {
            return moved;
        }
        let flags = like.flags & !(STROKE_CUT_START | STROKE_CUT_END | STROKE_POLYLINE | STROKE_CURVE);
        let scale = if old.is_some_and(|old| old.has_head()) { head_scale(&drawn_line(like)) } else { 1.0 };
        match self.shape() {
            Some(mut shape) => {
                if self.has_head() {
                    let [a, tip, b] = head(&shape.points, scale);
                    // The simple arrow has only the ends of its barbs.
                    shape.points.extend(if shape.points.len() == 2 { vec![a, b] } else { vec![a, tip, b] });
                }
                StrokeData { flags, samples: shape_samples(&shape), shape: Some(shape), ..like.clone() }
            }
            None => StrokeData {
                flags: flags | STROKE_POLYLINE | STROKE_CURVE,
                samples: self.marked_samples(like, scale),
                shape: None,
                ..like.clone()
            },
        }
    }

    /// `stroke`, which is this figure, moved as a whole to where it is `there`: its line and its head stay as they are, also after
    /// they have been stretched. `None` when `there` is more than moved.
    fn moved_to(&self, there: &Figure, stroke: &StrokeData) -> Option<StrokeData> {
        // Less than the lattice can tell.
        let same = |a: Vec2, b: Vec2| (a.x - b.x).abs().max((a.y - b.y).abs()) <= 0.25 / quantum::POS;
        let (by, nodes) = match (self, there) {
            (Figure::Ellipse { center, u, v }, Figure::Ellipse { center: to, u: a, v: b }) if same(*u, *a) && same(*v, *b) => (*to - *center, Vec::new()),
            (Figure::Path { nodes, closed, arrow }, Figure::Path { nodes: to, closed: c, arrow: a }) => {
                let by = to.first()?.at - nodes.first()?.at;
                let is_moved = |(old, new): (&Node, &Node)| old.smooth == new.smooth && same(new.at - old.at, by);
                let is_same = nodes.len() == to.len() && (closed, arrow) == (c, a) && nodes.iter().zip(to).all(is_moved);
                is_same.then(|| (by, to.iter().map(|node| node.at).collect()))?
            }
            _ => return None,
        };
        // The points it was given are exact.
        let point = |(i, p): (usize, &Vec2)| nodes.get(i).copied().unwrap_or(*p + by);
        let shape = stroke.shape.as_ref().map(|shape| ShapeMeta { kind: shape.kind, points: shape.points.iter().enumerate().map(point).collect() });
        let moved = |sample: &Sample| Sample::quantized(sample.x + by.x, sample.y + by.y, sample.pressure, sample.tilt, sample.dt_ms);
        let samples = shape.as_ref().map_or_else(|| stroke.samples.iter().filter_map(moved).collect(), shape_samples);
        Some(StrokeData { samples, shape, ..stroke.clone() })
    }

    /// The samples of a curve with its nodes marked.
    fn marked_samples(&self, like: &StrokeData, scale: f32) -> Vec<Sample> {
        let Figure::Path { nodes, closed, .. } = self else { return Vec::new() };
        let kept = Marks::of(like).filter(|marks| marks.nodes.len() == nodes.len() && marks.closed == *closed);
        let pieces = self.pieces();
        let mut samples = Vec::new();
        for (i, (piece, n)) in pieces.iter().zip(fitting(&pieces)).enumerate() {
            samples.extend(mark(nodes[i].at, if nodes[i].smooth { Mark::Smooth } else { Mark::Corner }));
            let between = kept.as_ref().and_then(|marks| marks.piece(like, nodes, i));
            for sample in between.unwrap_or_else(|| (1..n).filter_map(|k| Sample::at(piece.at(k as f32 / n as f32))).collect()) {
                // On a very small curve neighbours fall together.
                if samples.last().is_none_or(|last: &Sample| last.pos() != sample.pos()) {
                    samples.push(sample);
                }
            }
        }
        match nodes.last() {
            Some(_) if *closed => samples.extend(mark(nodes[0].at, Mark::Back)),
            Some(last) => samples.extend(mark(last.at, if last.smooth { Mark::Smooth } else { Mark::Corner })),
            None => {}
        }
        if self.has_head() {
            let line: Vec<Vec2> = samples.iter().map(Sample::pos).collect();
            samples.extend(head(&line, scale).into_iter().filter_map(Sample::at));
        }
        samples
    }
}

/// How many chords each piece gets, so that all together are about [`MAX_POINTS`] at most.
fn fitting(pieces: &[Piece]) -> Vec<usize> {
    let chords = |tolerance: f64| pieces.iter().map(|piece| piece.chords(tolerance)).collect::<Vec<f64>>();
    let mut fine = chords(TOLERANCE);
    let count: f64 = fine.iter().sum();
    if count > MAX_POINTS {
        // The number goes with the root of the tolerance, but for the last chord of each piece.
        let least = pieces.len() as f64;
        let room = (MAX_POINTS - least).max(1.0);
        let ratio = count / room;
        fine = chords(TOLERANCE * ratio * ratio);
    }
    fine.into_iter().map(|n| n.clamp(1.0, MAX_POINTS) as usize).collect()
}

/// The head at the end of `line`, as it is drawn after its tip: a barb, the tip, the other barb. `scale`: how
/// large it is, 1 for the usual size.
fn head(line: &[Vec2], scale: f32) -> [Vec2; 3] {
    let Some(&tip) = line.last() else { return [Vec2::ZERO; 3] };
    let length = path_length(line);
    let barb = (default_barb(length) * scale).min(length);
    // It lies along the line, seen from as far away as it is long itself.
    let from = line[..line.len() - 1].iter().rev().find(|p| p.distance(tip) >= barb).or(line.first()).copied().unwrap_or(tip);
    let [a, b] = arrow_head(from, tip, barb);
    [a, tip, b]
}

/// The line of a stored figure, head and all, as exactly as it is known.
fn drawn_line(stroke: &StrokeData) -> Vec<Vec2> {
    stroke.shape.as_ref().map_or_else(|| stroke.samples.iter().map(Sample::pos).collect(), shape_polyline)
}

/// How large the head at the end of `line` is, 1 for the usual size.
fn head_scale(line: &[Vec2]) -> f32 {
    let Some(shaft) = line.len().checked_sub(3).filter(|n| *n > 1) else { return 1.0 };
    let (line, head) = line.split_at(shaft);
    let drawn = 0.5 * (head[0].distance(head[1]) + head[1].distance(head[2]));
    let scale = drawn / default_barb(path_length(line));
    // The usual size, and an arrow too small to tell.
    if scale.is_finite() && drawn >= 0.25 && (scale - 1.0).abs() > 2e-3 {
        scale
    } else {
        1.0
    }
}

/// What a sample of a stored curve is.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Mark {
    /// A point between two nodes, or of an arrow head.
    None = 0,
    /// A corner or an end.
    Corner = 16,
    /// A smooth node.
    Smooth = 32,
    /// The last sample of a closed curve: its first node once more.
    Back = 48,
}

impl Mark {
    /// The mark is the tilt, in steps of its lattice: every version keeps it and none draws a polyline with it.
    fn of(sample: &Sample) -> Option<Mark> {
        let (.., tilt, _) = sample.to_lattice();
        [Mark::None, Mark::Corner, Mark::Smooth, Mark::Back].into_iter().find(|mark| *mark as u32 == tilt)
    }
}

fn mark(at: Vec2, mark: Mark) -> Option<Sample> {
    Sample::at(at).map(|sample| Sample { tilt: quantum::tilt(mark as u32), ..sample })
}

/// The nodes marked in the samples of a stored curve.
struct Marks {
    /// The number of its sample and whether it is smooth.
    nodes: Vec<(usize, bool)>,
    closed: bool,
    arrow: bool,
}

impl Marks {
    /// Reads them. `None` when the stroke is no curve, was cut, or the marks make no sense: then it is ink.
    fn of(stroke: &StrokeData) -> Option<Marks> {
        if !stroke.is_curve() {
            return None;
        }
        let samples = &stroke.samples;
        let mut nodes = Vec::new();
        let mut closed = false;
        for (i, sample) in samples.iter().enumerate() {
            match Mark::of(sample)? {
                Mark::None => {}
                Mark::Back if i > 0 && i + 1 == samples.len() && sample.pos() == samples[0].pos() => closed = true,
                Mark::Back => return None,
                mark => nodes.push((i, mark == Mark::Smooth)),
            }
        }
        let (first, last) = (nodes.first()?.0, nodes.last()?.0);
        // What comes after the last node is the way back to the first one, or the head: barb, tip, barb.
        let after = samples.len() - 1 - last;
        let arrow = !closed && after == 3 && samples[last + 2].pos() == samples[last].pos();
        let is_whole = first == 0 && nodes.len() >= 2 && (closed || arrow || after == 0);
        is_whole.then_some(Marks { nodes, closed, arrow })
    }

    fn figure(&self, stroke: &StrokeData) -> Figure {
        let nodes = self.nodes.iter().map(|&(i, smooth)| Node { at: stroke.samples[i].pos(), smooth }).collect();
        Figure::Path { nodes, closed: self.closed, arrow: self.arrow }
    }

    /// The samples of `stroke` between the nodes `i` and `i + 1`, moved to where these are in `nodes`. `None` when the
    /// piece between them has to be another one: a node that has a say in it has not kept its place to the others.
    fn piece(&self, stroke: &StrokeData, nodes: &[Node], i: usize) -> Option<Vec<Sample>> {
        let n = nodes.len();
        let old = |k: usize| stroke.samples[self.nodes[k % n].0].pos();
        let by = nodes[i].at - old(i);
        // Both places are rounded.
        let has_stayed = |k: usize| {
            let off = nodes[k % n].at - old(k) - by;
            nodes[k % n].smooth == self.nodes[k % n].1 && off.x.abs().max(off.y.abs()) <= 1.01 / quantum::POS
        };
        // The node before has a say through a smooth node, and so has the one after.
        let before = !nodes[i].smooth || !self.closed && i == 0 || has_stayed(i + n - 1);
        let after = !nodes[(i + 1) % n].smooth || !self.closed && i + 2 >= n || has_stayed(i + 2);
        if !(before && has_stayed(i) && has_stayed(i + 1) && after) {
            return None;
        }
        let from = self.nodes[i].0 + 1;
        let to = self.nodes.get(i + 1).map_or(stroke.samples.len() - 1, |next| next.0);
        Some(stroke.samples[from..to].iter().filter_map(|sample| Sample::at(sample.pos() + by)).collect())
    }
}

#[cfg(test)]
mod tests;
