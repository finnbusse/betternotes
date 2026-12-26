//! Fields that are only printed: what lies under the ink of the page, on a PDF or an image, and whether
//! the pen of a scribble turned at it.
//!
//! The engine does not know what is printed, so the app gives it a small picture of the ground around the
//! scribble. Lines are where light and dark meet in it; those that hang together are one drawing, such as
//! an outline, a table or a letter. As for ink, what tells shading from a scratch is that the printed line
//! goes on around the scribble.
//!
//! On squared paper every run ends near some line, but it also crosses lines all the way. Where that is
//! so, and where the ground is a photo, the print says nothing.

use super::contour::{Turns, DRAWN_LINE, FILLED_SHARE, GUIDED_REACH, GUIDED_SHARE, SHORT_OF};
use super::zigzag::{Turn, Zigzag};
use crate::geom::{vec2, Rect, Vec2};

/// Light and dark meet where neighbouring pixels differ by this much, of 255. Less is the grain of a photo,
/// a shadow on it, or a line hardly anybody sees.
const EDGE: i32 = 32;
/// Print goes on around a scribble when it is this high beside it, as a share of the height of the scribble.
const AROUND: f32 = 0.8;
/// A hand that stops short of a printed line shades when it has filled this share of the field. A word in
/// a cell of a table does not, however wide it is.
const FILLED: f32 = 0.6;
/// More of the way than this near a printed line, across the runs, and the ends say nothing.
const LINED: f32 = 0.6;
/// Places along the runs at which the way to the next printed line is measured.
const PLACES: usize = 16;

/// What lies under the ink on a part of the page, small.
pub struct Picture<'a> {
    /// `0xAARRGGBB` in rows from the top.
    pub pixels: &'a [u32],
    /// Pixels in a row.
    pub width: usize,
    /// The corner at the top left, on the page.
    pub origin: Vec2,
    /// Pixels for each page unit.
    pub scale: f32,
}

impl Picture<'_> {
    fn height(&self) -> usize {
        self.pixels.len().checked_div(self.width).unwrap_or(0)
    }
}

/// The part of the page [`guides`] wants to see.
pub fn area(zigzag: &Zigzag, mm: f32) -> Rect {
    let blur = zigzag.turns.iter().map(|turn| turn.blur).fold(0.0, f32::max);
    zigzag.bounds().inflate((2.0 * SHORT_OF * mm + blur).max((1.0 / FILLED - 1.0) * zigzag.height))
}

/// True when the pen of the scribble turned at printed lines on both sides, as it does when a printed
/// field is shaded.
pub fn guides(picture: &Picture, zigzag: &Zigzag, mm: f32) -> bool {
    let print = Print::new(picture, zigzag.axis.perp());
    let turns = Turns::new(zigzag);
    let height = |drawing: u32| print.heights[drawing as usize - 1];
    let line = |drawing: u32| height(drawing) >= DRAWN_LINE * mm;
    let is_at = |turn: &Turn, outwards: Vec2, further: f32, wanted: &dyn Fn(u32) -> bool| {
        let reach = GUIDED_REACH * mm + turn.blur;
        print.on_way(turn.at - outwards * reach, turn.at + outwards * reach.max(further * mm + turn.blur), wanted)
    };

    let guided = |share: f32, further: f32| {
        turns.share(share, |turn, outwards| is_at(turn, outwards, further, &line))
            || (1..=print.heights.len() as u32)
                .filter(|one| !line(*one) && height(*one) >= AROUND * zigzag.height)
                .any(|one| turns.share(share, |turn, outwards| is_at(turn, outwards, further, &|found| found == one)))
    };
    let ends_at_lines = guided(GUIDED_SHARE, 0.0);
    if !ends_at_lines && !(guided(FILLED_SHARE, SHORT_OF) && fills_its_field(&print, zigzag)) {
        return false;
    }
    !is_lined(&print, zigzag, GUIDED_REACH * mm + mean_blur(zigzag), &line)
}

fn mean_blur(zigzag: &Zigzag) -> f32 {
    zigzag.turns.iter().map(|turn| turn.blur).sum::<f32>() / zigzag.turns.len() as f32
}

/// True when there is a printed line within `reach` wherever a run may end.
fn is_lined(print: &Print, zigzag: &Zigzag, reach: f32, wanted: &dyn Fn(u32) -> bool) -> bool {
    let (from, to) = zigzag.core();
    let (mut near, mut all) = (0, 0);
    for p in zigzag.runs.iter().flat_map(|run| run.points()).filter(|p| (from..=to).contains(&p.dot(zigzag.axis))) {
        all += 1;
        near += usize::from(print.on_way(*p - zigzag.axis * reach, *p + zigzag.axis * reach, wanted));
    }
    near as f32 > LINED * all as f32
}

/// True when the scribble takes up most of the room between the printed lines on both sides of its runs.
fn fills_its_field(print: &Print, zigzag: &Zigzag) -> bool {
    let (axis, across) = (zigzag.axis, zigzag.axis.perp());
    let (from, to) = zigzag.core();
    let most = (1.0 / FILLED - 1.0) * zigzag.height;
    let on_axis = |p: &Vec2| vec2(p.dot(axis), p.dot(across));
    let points: Vec<Vec2> = zigzag.runs.iter().flat_map(|run| run.points()).map(on_axis).collect();
    let mut room = [[f32::INFINITY; PLACES]; 2];
    for place in 0..PLACES {
        let x = from + (to - from) * (place as f32 + 0.5) / PLACES as f32;
        let here = points.iter().filter(|p| (p.x - x).abs() <= (to - from) / PLACES as f32);
        let (low, high) = here.fold((f32::INFINITY, f32::NEG_INFINITY), |(low, high), p| (low.min(p.y), high.max(p.y)));
        if low <= high {
            for (side, start, way) in [(0, low, -1.0), (1, high, 1.0)] {
                room[side][place] = print.way_to(axis * x + across * start, across * way, most, &|_| true).unwrap_or(f32::INFINITY);
            }
        }
    }
    let sides: f32 = room
        .iter_mut()
        .map(|ways| {
            ways.sort_unstable_by(f32::total_cmp);
            ways[PLACES / 2]
        })
        .sum();
    sides <= most
}

/// The lines of a picture, and which of them hang together.
struct Print {
    width: usize,
    height: usize,
    origin: Vec2,
    scale: f32,
    /// For each pixel the drawing it belongs to, counted from 1, or 0 for the ground.
    parts: Vec<u32>,
    /// How far each drawing reaches across the runs, in page units.
    heights: Vec<f32>,
}

impl Print {
    fn new(picture: &Picture, across: Vec2) -> Print {
        let (width, height) = (picture.width, picture.height());
        let mut print =
            Print { width, height, origin: picture.origin, scale: picture.scale, parts: vec![0; width * height], heights: Vec::new() };
        if width < 3 || height < 3 || !(picture.scale > 0.0 && picture.scale.is_finite()) {
            return print;
        }
        let lightness = |p: u32| ((3 * (p >> 16 & 0xFF) + 6 * (p >> 8 & 0xFF) + (p & 0xFF)) / 10) as i32;
        let light: Vec<i32> = picture.pixels[..width * height].iter().map(|p| lightness(*p)).collect();
        const EDGES: u32 = u32::MAX;
        for y in 0..height {
            for x in 0..width {
                let (mut low, mut high) = (255, 0);
                for row in y.saturating_sub(1)..(y + 2).min(height) {
                    for v in &light[row * width + x.saturating_sub(1)..row * width + (x + 2).min(width)] {
                        (low, high) = (low.min(*v), high.max(*v));
                    }
                }
                if high - low >= EDGE {
                    print.parts[y * width + x] = EDGES;
                }
            }
        }
        let mut open = Vec::new();
        for start in 0..width * height {
            if print.parts[start] != EDGES {
                continue;
            }
            let name = print.heights.len() as u32 + 1;
            let (mut low, mut high) = (f32::INFINITY, f32::NEG_INFINITY);
            print.parts[start] = name;
            open.push(start);
            while let Some(at) = open.pop() {
                let (x, y) = (at % width, at / width);
                let p = vec2(x as f32, y as f32).dot(across);
                (low, high) = (low.min(p), high.max(p));
                for row in y.saturating_sub(1)..(y + 2).min(height) {
                    for next in row * width + x.saturating_sub(1)..row * width + (x + 2).min(width) {
                        if print.parts[next] == EDGES {
                            print.parts[next] = name;
                            open.push(next);
                        }
                    }
                }
            }
            // An edge is seen up to a pixel beside where it is, on both sides.
            print.heights.push((high - low - 2.0).max(0.0) / picture.scale);
        }
        print
    }

    fn drawing_at(&self, p: Vec2) -> u32 {
        let at = (p - self.origin) * self.scale;
        if !(at.x >= 0.0 && at.y >= 0.0 && at.x < self.width as f32 && at.y < self.height as f32) {
            return 0;
        }
        self.parts[at.y as usize * self.width + at.x as usize]
    }

    /// The way from `from` in the direction `way` to the first drawing that is `wanted`, when it is not longer than `most`.
    fn way_to(&self, from: Vec2, way: Vec2, most: f32, wanted: &dyn Fn(u32) -> bool) -> Option<f32> {
        let step = 0.5 / self.scale;
        (0..=(most / step).ceil() as usize).map(|i| i as f32 * step).find(|gone| {
            let found = self.drawing_at(from + way * *gone);
            found != 0 && wanted(found)
        })
    }

    /// True when one that is `wanted` lies on the way from `from` to `to`.
    fn on_way(&self, from: Vec2, to: Vec2, wanted: &dyn Fn(u32) -> bool) -> bool {
        self.way_to(from, (to - from).normalized(), from.distance(to), wanted).is_some()
    }
}
