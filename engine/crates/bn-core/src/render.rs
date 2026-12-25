//! Tile rasteriser: stroke outlines to premultiplied RGBA8888.
//!
//! Rendering is a pure function of an immutable [`PageView`], so any number of tiles can be
//! rasterised concurrently while the page is being edited. Outlines are cached per stroke in
//! page units; a tile transforms the contours that intersect it into device space and fills
//! them with the coverage rasteriser of [`crate::raster`] (non-zero winding, anti-aliased).
//!
//! Strokes are filled one after another (source-over). Where the engine itself makes ink
//! translucent (replay dimming, highlighters in the selection sprite), consecutive strokes of
//! one colour are united first, so their overlaps do not show.
//!
//! Pencil strokes are translucent by nature and are filled through the paper grain of
//! [`crate::grain`]: the alpha of their colour is their average opacity, from which follows the
//! gain on the grain, and every pixel is coverage x colour x `min(1, gain x grain)` at that
//! page point. A stroke never darkens itself, but pencil strokes are never united with each
//! other, so shading builds up layer by layer.
//!
//! Ink colours are stored as chosen. When the caller names the paper the tile is composited
//! onto ([`RENDER_PAPER`]), neutral ink that would not contrast with it is drawn in the
//! contrasting neutral ([`Paper::ink`]); nothing stored changes, so another paper shows the
//! ink as it was. Where something else than the paper lies under the ink, a
//! [`Backdrop`] says so, and the rule is applied to the ground at each place ([`Paper::tone`]):
//! a stroke on one side of a border is drawn like any other, one that crosses it changes its
//! colour from pixel to pixel. Strokes marked as exact
//! ([`STROKE_EXACT_COLOR`](crate::model::STROKE_EXACT_COLOR)) are always drawn as stored.
//!
//! What a pixel shows depends only on the strokes that touch it, so a tile that was rendered
//! before is brought up to date ([`update_tile`]) by drawing again what lies around the strokes
//! that came, went or changed. Clipping leaves out pixels, it never changes one: contours are
//! accumulated in the same frame, in integers, whatever part of the tile is drawn.

use std::sync::Arc;

use crate::backdrop::{band, Backdrop, Place, LEVELS};
use crate::error::{EngineError, Result};
use crate::geom::{Rect, Vec2};
use crate::grain;
use crate::model::{Brush, Element, Stroke};
use crate::page::{difference, PageView};
use crate::raster::{even_odd_mask, Rasterizer};
use crate::stroke::{Contours, Outline};

/// Render flag: leave out selected elements (`NativeEngine.RENDER_SKIP_SELECTED`).
pub const RENDER_SKIP_SELECTED: u32 = 1;
/// Render flag: bits 8..=31 hold the colour (`0xRRGGBB`) of the paper the tile is composited
/// onto, and ink is drawn by [`Paper::ink`] (`NativeEngine.RENDER_PAPER`). Without it every
/// colour is drawn as stored.
pub const RENDER_PAPER: u32 = 2;
/// Render flags for [`render_selection_over`]: only one layer of the selected strokes
/// (`NativeEngine.RENDER_ONLY_INK`, `RENDER_ONLY_HIGHLIGHT`). Tiles are of one layer anyway.
pub const RENDER_ONLY_INK: u32 = 4;
/// See [`RENDER_ONLY_INK`].
pub const RENDER_ONLY_HIGHLIGHT: u32 = 8;
/// Render flag: leave out the strokes of a lifted plot (`NativeEngine.RENDER_SKIP_LIFTED`).
pub const RENDER_SKIP_LIFTED: u32 = 16;
/// Position of the paper colour in the render flags.
pub const RENDER_PAPER_SHIFT: u32 = 8;

/// Opacity of elements dimmed by the replay window.
const DIM_ALPHA: f32 = 0.25;
/// Opacity of highlighter strokes in the selection sprite.
const SELECTION_HIGHLIGHT_ALPHA: f32 = 0.5;
/// Largest tile edge in pixels.
const MAX_TILE: u32 = 16_384;

/// Render layer (`NativeEngine.LAYER_*`).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Layer {
    /// Pens and shapes, composited with normal blending.
    Ink,
    /// Highlighter strokes, rendered opaque and composited by the app with multiply/screen.
    Highlight,
}

impl Layer {
    /// Decodes a `LAYER_*` constant.
    pub fn from_code(code: i64) -> Result<Layer> {
        match code {
            0 => Ok(Layer::Ink),
            1 => Ok(Layer::Highlight),
            _ => Err(EngineError::arg(format!("unknown layer {code}"))),
        }
    }

    /// True when the stroke belongs to this layer.
    #[inline]
    pub fn contains(self, stroke: &Stroke) -> bool {
        (stroke.brush == Brush::Highlighter) == (self == Layer::Highlight)
    }
}

/// The page region a tile shows and its pixel size.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Viewport {
    /// Page position of the top-left pixel corner.
    pub origin: Vec2,
    /// Device pixels per pt.
    pub scale: f32,
    /// Tile width in pixels.
    pub width: u32,
    /// Tile height in pixels.
    pub height: u32,
}

impl Viewport {
    /// Number of bytes a tile occupies.
    pub fn byte_len(&self) -> usize {
        self.width as usize * self.height as usize * 4
    }

    fn validate(&self, dst_len: usize) -> Result<()> {
        if self.width == 0 || self.height == 0 || self.width > MAX_TILE || self.height > MAX_TILE {
            return Err(EngineError::arg(format!("tile size {}x{} out of range", self.width, self.height)));
        }
        if !(self.origin.is_finite() && self.scale.is_finite() && self.scale > 0.0) {
            return Err(EngineError::arg("non-finite tile origin or scale"));
        }
        if dst_len < self.byte_len() {
            return Err(EngineError::arg(format!("tile buffer holds {dst_len} bytes, {} needed", self.byte_len())));
        }
        Ok(())
    }

    /// The page area covered by the tile, grown by one pixel for anti-aliasing.
    fn page_rect(&self) -> Rect {
        self.page_rect_of(&Part::whole(self))
    }

    /// The page area covered by some of the pixels, grown by one pixel for anti-aliasing.
    fn page_rect_of(&self, part: &Part) -> Rect {
        let pixel = 1.0 / self.scale;
        Rect {
            l: self.origin.x + (part.l as f32 - 1.0) * pixel,
            t: self.origin.y + (part.t as f32 - 1.0) * pixel,
            r: self.origin.x + (part.r as f32 + 1.0) * pixel,
            b: self.origin.y + (part.b as f32 + 1.0) * pixel,
        }
    }

    /// The pixels of the tile that ink inside `area` can touch, with one more on every side.
    /// `None` when that is outside of the tile.
    fn part(&self, area: &Rect) -> Option<Part> {
        let first = |v: f32, origin: f32| (((v - origin) * self.scale).floor() - 1.0).max(0.0) as usize;
        let last = |v: f32, origin: f32, size: u32| ((((v - origin) * self.scale).ceil() + 1.0).max(0.0) as usize).min(size as usize);
        let part = Part {
            l: first(area.l, self.origin.x),
            t: first(area.t, self.origin.y),
            r: last(area.r, self.origin.x, self.width),
            b: last(area.b, self.origin.y, self.height),
        };
        (!area.is_empty() && part.l < part.r && part.t < part.b).then_some(part)
    }
}

/// Some of the pixels of a tile: the columns `l..r` of the rows `t..b`.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
struct Part {
    l: usize,
    t: usize,
    r: usize,
    b: usize,
}

impl Part {
    fn whole(viewport: &Viewport) -> Part {
        Part { l: 0, t: 0, r: viewport.width as usize, b: viewport.height as usize }
    }
}

/// The paper ink is seen on, reduced to what the readability rule needs. The rule is the one
/// of the app's `InkContrast.forPaper`, with the same arithmetic, so ink keeps its colour when
/// a wet stroke (coloured by the app) becomes a tile.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Paper {
    luminance: f32,
    /// RGB of the neutral that contrasts with the paper.
    neutral: u32,
}

impl Paper {
    /// Contrasting neutral on dark paper (`InkContrast.ON_DARK`).
    pub const ON_DARK: u32 = 0x00F1_EFEA;
    /// Contrasting neutral on light paper (`InkContrast.ON_LIGHT`).
    pub const ON_LIGHT: u32 = 0x001F_1F1F;
    /// Largest channel spread of a colour that counts as neutral (black, white, grey).
    const NEUTRAL_SPREAD: u32 = 36;
    /// Smallest luminance distance (0..1) between neutral ink and its paper.
    const MIN_CONTRAST: f32 = 0.4;

    /// The paper of the colour `rgb` (`0xRRGGBB`, higher bits ignored).
    pub fn new(rgb: u32) -> Paper {
        let (r, g, b) = channels(rgb);
        // `PaperColors.isDark`
        let dark = 0.299 * f64::from(r) + 0.587 * f64::from(g) + 0.114 * f64::from(b) < 110.0;
        Paper { luminance: luminance(rgb), neutral: if dark { Paper::ON_DARK } else { Paper::ON_LIGHT } }
    }

    /// The paper named by render flags, if any.
    pub fn from_flags(flags: u32) -> Option<Paper> {
        (flags & RENDER_PAPER != 0).then(|| Paper::new(flags >> RENDER_PAPER_SHIFT))
    }

    /// The render flags naming the paper of the colour `rgb`.
    pub fn flags(rgb: u32) -> u32 {
        RENDER_PAPER | (rgb & 0x00FF_FFFF) << RENDER_PAPER_SHIFT
    }

    /// True for black, white and grey, the only inks the rule ever changes.
    #[inline]
    pub fn is_neutral(argb: u32) -> bool {
        let (r, g, b) = channels(argb);
        r.max(g).max(b) - r.min(g).min(b) <= Paper::NEUTRAL_SPREAD
    }

    /// The colour ink stored as `argb` is drawn with on this paper: black, white and grey ink
    /// whose luminance is too close to the paper's becomes the contrasting neutral with the
    /// alpha of `argb`; coloured ink and greys that contrast stay as they are.
    #[inline]
    pub fn ink(&self, argb: u32) -> u32 {
        if !Paper::is_neutral(argb) {
            return argb;
        }
        if (luminance(argb) - self.luminance).abs() >= Paper::MIN_CONTRAST {
            return argb;
        }
        (argb & 0xFF00_0000) | self.neutral
    }

    /// The colours of ink stored as `argb` on a page of this paper with a backdrop
    /// (`InkContrast.onGround`): on the paper itself and on every other kind of ground.
    pub fn tone(&self, argb: u32) -> Tone {
        if !Paper::is_neutral(argb) {
            return Tone::uniform(argb);
        }
        let mut bands = GROUNDS.map(|ground| Paper::new(ground).ink(argb));
        let home = band(self.luminance);
        bands[home] = self.ink(argb);
        Tone { bands, home }
    }
}

/// The ground each band stands for when the rule is applied to it (`InkContrast.GROUNDS`). The
/// two next to the middle are chosen so that ink that would vanish anywhere in their band is
/// changed: black, grey and white ink then contrast with all of it.
const GROUNDS: [u32; LEVELS + 1] = [0x0014_1414, 0x0065_6565, 0x007C_7C7C, 0x009A_9A9A, 0x00FF_FFFF];

/// How ink of one stored colour looks on a page with a backdrop: its colour in every band of
/// ground, from dark to light.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Tone {
    bands: [u32; LEVELS + 1],
    /// The band of the paper.
    home: usize,
}

impl Tone {
    /// The same colour everywhere.
    pub fn uniform(argb: u32) -> Tone {
        Tone { bands: [argb; LEVELS + 1], home: 0 }
    }

    /// On ground like the paper.
    #[inline]
    pub fn argb(&self) -> u32 {
        self.bands[self.home]
    }

    /// Just inside the flipped area of `level`.
    #[inline]
    pub fn beyond(&self, level: usize) -> u32 {
        self.bands[if level >= self.home { level + 1 } else { level }]
    }

    /// The levels at which the colour changes, from the paper outwards, and the colour beyond.
    pub fn changes(&self) -> impl Iterator<Item = (usize, u32)> + '_ {
        let lighter = (self.home..LEVELS).map(|level| (level, self.bands[level], self.bands[level + 1]));
        let darker = (0..self.home).rev().map(|level| (level, self.bands[level + 1], self.bands[level]));
        lighter.chain(darker).filter(|(_, from, to)| from != to).map(|(level, _, to)| (level, to))
    }

    /// The colours in the page area `area`: only the changes that happen inside it are left.
    fn within(&self, backdrop: &Backdrop, area: impl FnOnce() -> Rect) -> Tone {
        if self.changes().next().is_none() {
            return Tone::uniform(self.argb());
        }
        let area = area();
        let (mut darkest, mut lightest) = (0, LEVELS);
        for (level, _) in self.changes() {
            match (backdrop.place(level, &area), level >= self.home) {
                (Place::Both, _) => {}
                (Place::Paper, true) | (Place::Flipped, false) => lightest = lightest.min(level),
                (Place::Paper, false) | (Place::Flipped, true) => darkest = darkest.max(level + 1),
            }
        }
        let tone = Tone { bands: std::array::from_fn(|band| self.bands[band.min(lightest).max(darkest)]), home: self.home };
        if tone.changes().next().is_none() { Tone::uniform(tone.argb()) } else { tone }
    }
}

#[inline]
fn channels(argb: u32) -> (u32, u32, u32) {
    ((argb >> 16) & 0xFF, (argb >> 8) & 0xFF, argb & 0xFF)
}

/// Relative luminance 0..1 (sRGB weights, no gamma), evaluated like `InkContrast.luminance`.
#[inline]
pub(crate) fn luminance(argb: u32) -> f32 {
    let (r, g, b) = channels(argb);
    (0.2126 * r as f32 + 0.7152 * g as f32 + 0.0722 * b as f32) / 255.0
}

/// What the ink of a tile is drawn on: the paper named by the render flags (none: colours as
/// stored) and what lies between it and the ink.
#[derive(Clone, Copy)]
struct Ground<'a> {
    paper: Option<Paper>,
    backdrop: Option<&'a Backdrop<'a>>,
}

impl Ground<'_> {
    /// The colours a stroke of `layer` is drawn with inside `area`, its bounds within the tile.
    /// Highlighters keep their colour everywhere: the app blends their layer with the ground.
    #[inline]
    fn shown(&self, stroke: &Stroke, layer: Layer, area: impl FnOnce() -> Rect) -> Tone {
        let Some(paper) = self.paper.filter(|_| layer == Layer::Ink && !stroke.has_exact_color()) else {
            return Tone::uniform(stroke.argb);
        };
        let Some(backdrop) = self.backdrop else {
            return Tone::uniform(paper.ink(stroke.argb));
        };
        paper.tone(stroke.argb).within(backdrop, area)
    }
}

/// The part of `a` inside `b`.
fn intersection(a: &Rect, b: &Rect) -> Rect {
    Rect { l: a.l.max(b.l), t: a.t.max(b.t), r: a.r.min(b.r), b: a.b.min(b.b) }
}

/// Scales the alpha channel of a non-premultiplied ARGB colour.
fn with_alpha(argb: u32, factor: f32) -> u32 {
    let alpha = ((argb >> 24) as f32 * factor).round().clamp(0.0, 255.0) as u32;
    (argb & 0x00FF_FFFF) | (alpha << 24)
}

/// How the coverage of a stroke becomes pixels.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
struct Paint {
    /// The colours in this tile, `0xAARRGGBB`, not premultiplied, all of the same alpha.
    tone: Tone,
    /// Fill through the paper grain (pencil strokes); the alpha is then the average opacity.
    grain: bool,
}

impl Paint {
    fn solid(argb: u32) -> Paint {
        Paint { tone: Tone::uniform(argb), grain: false }
    }

    /// The paint of `stroke` drawn with the colours `tone`, dimmed by the replay when asked to.
    fn of(stroke: &Stroke, tone: Tone, dimmed: bool) -> Paint {
        let shown = |argb: u32| if dimmed { with_alpha(argb, DIM_ALPHA) } else { argb };
        Paint { tone: Tone { bands: tone.bands.map(shown), home: tone.home }, grain: stroke.has_grain() }
    }
}

/// Accumulates contours of equal paint and fills them into the tile.
struct Canvas<'a> {
    pixels: &'a mut [u8],
    raster: Rasterizer,
    viewport: Viewport,
    /// The page area of the tile, and of the part of it that is drawn.
    clip: Rect,
    area: Rect,
    /// Paint of the accumulated coverage and whether more strokes may be united with it.
    pending: Option<(Paint, bool)>,
    /// The paper grain as seen through the viewport, set up by the first pencil stroke.
    grain: Option<grain::Sampler>,
    backdrop: Option<&'a Backdrop<'a>>,
    /// The flipped area of each level as pixels, set up by the first stroke that crosses its border.
    masks: [Option<Vec<u8>>; LEVELS],
    drew: bool,
}

impl<'a> Canvas<'a> {
    /// Validates the viewport, clears the tile and wraps it.
    fn new(viewport: &Viewport, backdrop: Option<&'a Backdrop<'a>>, dst: &'a mut [u8]) -> Result<Canvas<'a>> {
        Canvas::part(viewport, &Part::whole(viewport), backdrop, dst)
    }

    /// Like [`Canvas::new`] for some of the pixels; the others keep what they show.
    fn part(viewport: &Viewport, part: &Part, backdrop: Option<&'a Backdrop<'a>>, dst: &'a mut [u8]) -> Result<Canvas<'a>> {
        viewport.validate(dst.len())?;
        let pixels = &mut dst[..viewport.byte_len()];
        for row in pixels.chunks_exact_mut(viewport.width as usize * 4).take(part.b).skip(part.t) {
            row[part.l * 4..part.r * 4].fill(0);
        }
        let mut raster = Rasterizer::new(viewport.width as usize, viewport.height as usize);
        raster.clip(part.l, part.t, part.r, part.b);
        Ok(Canvas {
            pixels,
            raster,
            viewport: *viewport,
            clip: viewport.page_rect(),
            area: viewport.page_rect_of(part),
            pending: None,
            grain: None,
            backdrop,
            masks: std::array::from_fn(|_| None),
            drew: false,
        })
    }

    /// Adds the contours of one stroke that intersect what is drawn. With `unite`, the stroke is
    /// filled as one shape together with adjacent strokes of the same paint.
    fn add(&mut self, contours: &Contours, contour_bounds: Option<&[Rect]>, paint: Paint, unite: bool) {
        if self.pending != Some((paint, true)) || !unite {
            self.flush();
        }
        let (ox, oy, scale) = (self.viewport.origin.x, self.viewport.origin.y, self.viewport.scale);
        for (index, contour) in contours.iter().enumerate() {
            if contour_bounds.is_some_and(|bounds| !bounds[index].intersects(&self.area)) {
                continue;
            }
            let points = contour.chunks_exact(2).map(|p| ((p[0] - ox) * scale, (p[1] - oy) * scale));
            self.raster.contour(points);
            self.pending = Some((paint, unite));
        }
    }

    fn add_outline(&mut self, outline: &Outline, paint: Paint, unite: bool) {
        if outline.bounds.intersects(&self.area) {
            self.add(&outline.contours, Some(&outline.contour_bounds), paint, unite);
        }
    }

    /// Draws `strokes`, which belong to `layer` of `view`, one onto the other.
    fn draw<'s>(&mut self, view: &PageView, layer: Layer, flags: u32, strokes: impl Iterator<Item = (&'s Arc<Element>, &'s Stroke)>) {
        let ground = Ground { paper: Paper::from_flags(flags), backdrop: self.backdrop };
        for (element, stroke) in strokes {
            // Highlighters are drawn opaque: the app multiplies the tile onto the paper, and
            // overlapping strokes of one colour must not darken.
            let tone = match layer {
                Layer::Highlight => Tone::uniform(stroke.argb | 0xFF00_0000),
                Layer::Ink => ground.shown(stroke, layer, || intersection(&stroke.outline().bounds, &self.clip)),
            };
            let dimmed = view.is_dimmed(element);
            let paint = Paint::of(stroke, tone, dimmed);
            // Dimmed opaque ink is united so the dimming does not reveal overlaps (pencil strokes
            // show theirs anyway).
            self.add_outline(stroke.outline(), paint, dimmed && tone.argb() >> 24 == 0xFF && !paint.grain);
        }
    }

    /// Fills the accumulated coverage.
    fn flush(&mut self) {
        let Some((paint, _)) = self.pending.take() else {
            return;
        };
        let viewport = self.viewport;
        let (width, height) = (viewport.width as usize, viewport.height as usize);
        let mut argb = paint.tone.argb();
        let grain = if paint.grain {
            let grain = self.grain.get_or_insert_with(|| grain::Sampler::for_tile(viewport.origin, viewport.scale, width, height));
            grain.set_gain(grain::gain_for_alpha(argb >> 24));
            argb |= 0xFF00_0000;
            Some(grain)
        } else {
            None
        };
        if let Some(backdrop) = self.backdrop {
            for (level, _) in paint.tone.changes() {
                self.masks[level].get_or_insert_with(|| {
                    let device = |p: Vec2| ((p.x - viewport.origin.x) * viewport.scale, (p.y - viewport.origin.y) * viewport.scale);
                    even_odd_mask(width, height, backdrop.polygons(level).map(|polygon| polygon.map(device)))
                });
            }
        }
        let masks = &self.masks;
        let mut changes = paint.tone.changes().filter_map(|(level, rgb)| masks[level].as_deref().map(|mask| (rgb, mask))).peekable();
        match (changes.peek().is_some(), grain) {
            (true, grain) => self.raster.fill_changing(self.pixels, argb, changes, grain),
            (false, Some(grain)) => self.raster.fill_shaded(self.pixels, argb, grain),
            (false, None) => self.raster.fill(self.pixels, argb),
        }
        self.drew = true;
    }

    fn finish(mut self) -> bool {
        self.flush();
        self.drew
    }
}

/// Rasterises one layer of the page region described by `viewport` into `dst` (premultiplied
/// RGBA8888 rows). The region is always fully written. Returns whether anything was drawn.
/// `flags` are the `RENDER_*` bits.
pub fn render_tile(view: &PageView, layer: Layer, viewport: &Viewport, flags: u32, dst: &mut [u8]) -> Result<bool> {
    render_tile_over(view, layer, viewport, flags, None, dst)
}

/// [`render_tile`] on a page where more than its paper lies under the ink. Without
/// [`RENDER_PAPER`] the backdrop does not matter.
pub fn render_tile_over(
    view: &PageView,
    layer: Layer,
    viewport: &Viewport,
    flags: u32,
    backdrop: Option<&Backdrop>,
    dst: &mut [u8],
) -> Result<bool> {
    let mut canvas = Canvas::new(viewport, backdrop, dst)?;
    canvas.draw(view, layer, flags, strokes_in(view, layer, flags, viewport));
    Ok(canvas.finish())
}

/// What [`update_tile`] made of a tile.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum TileUpdate {
    /// Nothing is drawn on it (all pixels are transparent).
    Empty,
    /// It has new pixels.
    Drawn,
    /// It shows the same as before; nothing was written.
    Same,
}

/// [`render_tile_over`] for a tile that was rendered before: `dst` holds what the same call made
/// of the view `old` of the same page (anything when there is none), and afterwards what it makes
/// of `view`, to the bit. Only the pixels around the strokes that came, went or changed since are
/// drawn again.
pub fn update_tile(
    old: Option<&PageView>,
    view: &PageView,
    layer: Layer,
    viewport: &Viewport,
    flags: u32,
    backdrop: Option<&Backdrop>,
    dst: &mut [u8],
) -> Result<TileUpdate> {
    let drawn = |drew| if drew { TileUpdate::Drawn } else { TileUpdate::Empty };
    // The replay unites strokes, so what a stroke looks like depends on the ones next to it.
    let Some(old) = old.filter(|old| old.replay.is_none() && view.replay.is_none()) else {
        return Ok(drawn(render_tile_over(view, layer, viewport, flags, backdrop, dst)?));
    };
    viewport.validate(dst.len())?;
    let before: Vec<_> = strokes_in(old, layer, flags, viewport).map(|(element, _)| element).collect();
    let after: Vec<_> = strokes_in(view, layer, flags, viewport).map(|(element, _)| element).collect();
    let changed = difference(&before, &after).into_iter().filter_map(Element::as_stroke);
    let area = changed.fold(Rect::EMPTY, |area, stroke| area.union(&stroke.outline().bounds));
    let Some(part) = viewport.part(&area) else {
        return Ok(TileUpdate::Same);
    };
    let mut canvas = Canvas::part(viewport, &part, backdrop, dst)?;
    canvas.draw(view, layer, flags, strokes_in(view, layer, flags, viewport));
    canvas.finish();
    let clip = viewport.page_rect();
    let shown = |(_, stroke): (_, &Stroke)| stroke.outline().contour_bounds.iter().any(|bounds| bounds.intersects(&clip));
    Ok(drawn(strokes_in(view, layer, flags, viewport).any(shown)))
}

/// The strokes of `layer` that a tile can show, bottom first.
fn strokes_in<'a>(view: &'a PageView, layer: Layer, flags: u32, viewport: &Viewport) -> impl Iterator<Item = (&'a Arc<Element>, &'a Stroke)> {
    let clip = viewport.page_rect();
    let skip_selected = flags & RENDER_SKIP_SELECTED != 0 && !view.selection.is_empty();
    let skip_lifted = flags & RENDER_SKIP_LIFTED != 0 && !view.lifted.is_empty();
    view.elements.iter().filter_map(move |element| {
        let stroke = element.as_stroke()?;
        let left_out = || skip_selected && view.is_selected(stroke.id) || skip_lifted && view.is_lifted(stroke.id);
        let shown = layer.contains(stroke) && stroke.bounds().intersects(&clip) && !left_out();
        shown.then_some((element, stroke))
    })
}

/// Like [`render_tile`] but draws only the selected strokes of both layers, highlighters
/// first and at half opacity (the floating selection sprite). Of `flags` the paper
/// ([`RENDER_PAPER`]) matters: with it the sprite shows the ink as the tiles of that paper do;
/// and [`RENDER_ONLY_INK`] and [`RENDER_ONLY_HIGHLIGHT`], which leave the other layer out.
pub fn render_selection(view: &PageView, viewport: &Viewport, flags: u32, dst: &mut [u8]) -> Result<bool> {
    render_selection_over(view, viewport, flags, None, dst)
}

/// [`render_selection`] with the colours the ink has where it lies on its page.
pub fn render_selection_over(view: &PageView, viewport: &Viewport, flags: u32, backdrop: Option<&Backdrop>, dst: &mut [u8]) -> Result<bool> {
    let mut canvas = Canvas::new(viewport, backdrop, dst)?;
    if view.selection.is_empty() {
        return Ok(false);
    }
    let ground = Ground { paper: Paper::from_flags(flags), backdrop };
    for (layer, left_out) in [(Layer::Highlight, RENDER_ONLY_INK), (Layer::Ink, RENDER_ONLY_HIGHLIGHT)] {
        if flags & left_out != 0 {
            continue;
        }
        for element in &view.elements {
            let Some(stroke) = element.as_stroke() else {
                continue;
            };
            if !layer.contains(stroke) || !stroke.bounds().intersects(&canvas.clip) || !view.is_selected(stroke.id) {
                continue;
            }
            let dimmed = view.is_dimmed(element);
            let (tone, unite) = match layer {
                Layer::Highlight => (Tone::uniform(with_alpha(stroke.argb | 0xFF00_0000, SELECTION_HIGHLIGHT_ALPHA)), true),
                Layer::Ink => (
                    ground.shown(stroke, layer, || intersection(&stroke.outline().bounds, &canvas.clip)),
                    dimmed && stroke.argb >> 24 == 0xFF && !stroke.has_grain(),
                ),
            };
            canvas.add_outline(stroke.outline(), Paint::of(stroke, tone, dimmed), unite);
        }
        canvas.flush();
    }
    Ok(canvas.finish())
}

/// Fills raw contours (for example the wet geometry of a stroke in progress) with one colour.
pub fn fill_contours(contours: &Contours, argb: u32, viewport: &Viewport, dst: &mut [u8]) -> Result<bool> {
    let mut canvas = Canvas::new(viewport, None, dst)?;
    canvas.add(contours, None, Paint::solid(argb), false);
    Ok(canvas.finish())
}

/// Fills raw contours the way a pencil stroke of the colour `argb` is drawn: as one shape,
/// through the paper grain. With the wet geometry of a pencil stroke and its
/// `NativeEngine.strokeColor` this is pixel for pixel the committed stroke, and it is the
/// reference for how the app draws wet pencil ink.
pub fn fill_pencil_contours(contours: &Contours, argb: u32, viewport: &Viewport, dst: &mut [u8]) -> Result<bool> {
    let mut canvas = Canvas::new(viewport, None, dst)?;
    canvas.add(contours, None, Paint { grain: true, ..Paint::solid(argb) }, false);
    Ok(canvas.finish())
}

/// Vector outlines of every stroke of `layer` in z-order, in the binary layout documented at
/// `NativeEngine.exportOutlines`. Vector output has no grain: the alpha of a pencil stroke is
/// its average opacity, so the flat fill is as dark as the textured stroke. Colours are the
/// stored ones; whoever fills the outlines onto a paper applies the readability rule.
pub fn export_outlines(view: &PageView, layer: Layer) -> Vec<u8> {
    outlines(view, layer, |stroke, out| out.extend_from_slice(&stroke.argb.to_le_bytes()))
}

/// [`export_outlines`] with the colours each stroke is shown in (`NativeEngine.exportOutlinesOver`):
/// the colour on ground like the paper, then for every level the colour just inside its flipped
/// area. All of them are equal for a stroke of one colour.
pub fn export_outlines_over(view: &PageView, layer: Layer, flags: u32, backdrop: Option<&Backdrop>) -> Vec<u8> {
    let ground = Ground { paper: Paper::from_flags(flags), backdrop };
    outlines(view, layer, |stroke, out| {
        let tone = ground.shown(stroke, layer, || stroke.outline().bounds);
        for argb in std::iter::once(tone.argb()).chain((0..LEVELS).map(|level| tone.beyond(level))) {
            out.extend_from_slice(&argb.to_le_bytes());
        }
    })
}

/// Every stroke of `layer`: its head as written by `head`, then its contours.
fn outlines(view: &PageView, layer: Layer, head: impl Fn(&Stroke, &mut Vec<u8>)) -> Vec<u8> {
    let strokes: Vec<&Stroke> = view.elements.iter().filter_map(|e| e.as_stroke()).filter(|s| layer.contains(s)).collect();
    let mut out = Vec::new();
    out.extend_from_slice(&(strokes.len() as u32).to_le_bytes());
    for stroke in strokes {
        let contours = &stroke.outline().contours;
        head(stroke, &mut out);
        out.extend_from_slice(&(contours.len() as u32).to_le_bytes());
        for contour in contours.iter() {
            out.extend_from_slice(&((contour.len() / 2) as u32).to_le_bytes());
            for value in contour {
                out.extend_from_slice(&value.to_le_bytes());
            }
        }
    }
    out
}
