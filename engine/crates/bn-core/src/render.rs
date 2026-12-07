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

use crate::error::{EngineError, Result};
use crate::geom::{Rect, Vec2};
use crate::grain;
use crate::model::{Brush, Stroke};
use crate::page::PageView;
use crate::raster::Rasterizer;
use crate::stroke::{Contours, Outline};

/// Render flag: leave out selected elements (`NativeEngine.RENDER_SKIP_SELECTED`).
pub const RENDER_SKIP_SELECTED: u32 = 1;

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
        let pixel = 1.0 / self.scale;
        Rect {
            l: self.origin.x - pixel,
            t: self.origin.y - pixel,
            r: self.origin.x + (self.width as f32 + 1.0) * pixel,
            b: self.origin.y + (self.height as f32 + 1.0) * pixel,
        }
    }
}

/// Scales the alpha channel of a non-premultiplied ARGB colour.
fn with_alpha(argb: u32, factor: f32) -> u32 {
    let alpha = ((argb >> 24) as f32 * factor).round().clamp(0.0, 255.0) as u32;
    (argb & 0x00FF_FFFF) | (alpha << 24)
}

/// How the coverage of a stroke becomes pixels.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
struct Paint {
    /// Colour, `0xAARRGGBB`, not premultiplied.
    argb: u32,
    /// Fill through the paper grain (pencil strokes); the alpha is then the average opacity.
    grain: bool,
}

impl Paint {
    fn solid(argb: u32) -> Paint {
        Paint { argb, grain: false }
    }

    /// The paint of `stroke` drawn with the colour `base`, dimmed by the replay when asked to.
    fn of(stroke: &Stroke, base: u32, dimmed: bool) -> Paint {
        Paint { argb: if dimmed { with_alpha(base, DIM_ALPHA) } else { base }, grain: stroke.has_grain() }
    }
}

/// Accumulates contours of equal paint and fills them into the tile.
struct Canvas<'a> {
    pixels: &'a mut [u8],
    raster: Rasterizer,
    viewport: Viewport,
    clip: Rect,
    /// Paint of the accumulated coverage and whether more strokes may be united with it.
    pending: Option<(Paint, bool)>,
    /// The paper grain as seen through the viewport, set up by the first pencil stroke.
    grain: Option<grain::Sampler>,
    drew: bool,
}

impl<'a> Canvas<'a> {
    /// Validates the viewport, clears the tile and wraps it.
    fn new(viewport: &Viewport, dst: &'a mut [u8]) -> Result<Canvas<'a>> {
        viewport.validate(dst.len())?;
        let pixels = &mut dst[..viewport.byte_len()];
        pixels.fill(0);
        Ok(Canvas {
            pixels,
            raster: Rasterizer::new(viewport.width as usize, viewport.height as usize),
            viewport: *viewport,
            clip: viewport.page_rect(),
            pending: None,
            grain: None,
            drew: false,
        })
    }

    /// Adds the contours of one stroke that intersect the tile. With `unite`, the stroke is
    /// filled as one shape together with adjacent strokes of the same paint.
    fn add(&mut self, contours: &Contours, contour_bounds: Option<&[Rect]>, paint: Paint, unite: bool) {
        if self.pending != Some((paint, true)) || !unite {
            self.flush();
        }
        let (ox, oy, scale) = (self.viewport.origin.x, self.viewport.origin.y, self.viewport.scale);
        for (index, contour) in contours.iter().enumerate() {
            if contour_bounds.is_some_and(|bounds| !bounds[index].intersects(&self.clip)) {
                continue;
            }
            let points = contour.chunks_exact(2).map(|p| ((p[0] - ox) * scale, (p[1] - oy) * scale));
            self.raster.contour(points);
            self.pending = Some((paint, unite));
        }
    }

    fn add_outline(&mut self, outline: &Outline, paint: Paint, unite: bool) {
        if outline.bounds.intersects(&self.clip) {
            self.add(&outline.contours, Some(&outline.contour_bounds), paint, unite);
        }
    }

    /// Fills the accumulated coverage.
    fn flush(&mut self) {
        let Some((paint, _)) = self.pending.take() else {
            return;
        };
        if paint.grain {
            let viewport = self.viewport;
            let grain = self.grain.get_or_insert_with(|| {
                grain::Sampler::for_tile(viewport.origin, viewport.scale, viewport.width as usize, viewport.height as usize)
            });
            grain.set_gain(grain::gain_for_alpha(paint.argb >> 24));
            self.raster.fill_shaded(self.pixels, paint.argb | 0xFF00_0000, grain);
        } else {
            self.raster.fill(self.pixels, paint.argb);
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
pub fn render_tile(view: &PageView, layer: Layer, viewport: &Viewport, flags: u32, dst: &mut [u8]) -> Result<bool> {
    let mut canvas = Canvas::new(viewport, dst)?;
    let skip_selected = flags & RENDER_SKIP_SELECTED != 0 && !view.selection.is_empty();
    for element in &view.elements {
        let Some(stroke) = element.as_stroke() else {
            continue;
        };
        if !layer.contains(stroke) || !stroke.bounds().intersects(&canvas.clip) {
            continue;
        }
        if skip_selected && view.is_selected(stroke.id) {
            continue;
        }
        // Highlighters are drawn opaque: the app multiplies the tile onto the paper, and
        // overlapping strokes of one colour must not darken.
        let base = if layer == Layer::Highlight { stroke.argb | 0xFF00_0000 } else { stroke.argb };
        let dimmed = view.is_dimmed(element);
        let paint = Paint::of(stroke, base, dimmed);
        // Dimmed opaque ink is united so the dimming does not reveal overlaps (pencil strokes
        // show theirs anyway).
        canvas.add_outline(stroke.outline(), paint, dimmed && base >> 24 == 0xFF && !paint.grain);
    }
    Ok(canvas.finish())
}

/// Like [`render_tile`] but draws only the selected strokes of both layers, highlighters
/// first and at half opacity (the floating selection sprite).
pub fn render_selection(view: &PageView, viewport: &Viewport, dst: &mut [u8]) -> Result<bool> {
    let mut canvas = Canvas::new(viewport, dst)?;
    if view.selection.is_empty() {
        return Ok(false);
    }
    for layer in [Layer::Highlight, Layer::Ink] {
        for element in &view.elements {
            let Some(stroke) = element.as_stroke() else {
                continue;
            };
            if !layer.contains(stroke) || !stroke.bounds().intersects(&canvas.clip) || !view.is_selected(stroke.id) {
                continue;
            }
            let dimmed = view.is_dimmed(element);
            let (base, unite) = match layer {
                Layer::Highlight => (with_alpha(stroke.argb | 0xFF00_0000, SELECTION_HIGHLIGHT_ALPHA), true),
                Layer::Ink => (stroke.argb, dimmed && stroke.argb >> 24 == 0xFF && !stroke.has_grain()),
            };
            canvas.add_outline(stroke.outline(), Paint::of(stroke, base, dimmed), unite);
        }
        canvas.flush();
    }
    Ok(canvas.finish())
}

/// Fills raw contours (for example the wet geometry of a stroke in progress) with one colour.
pub fn fill_contours(contours: &Contours, argb: u32, viewport: &Viewport, dst: &mut [u8]) -> Result<bool> {
    let mut canvas = Canvas::new(viewport, dst)?;
    canvas.add(contours, None, Paint::solid(argb), false);
    Ok(canvas.finish())
}

/// Fills raw contours the way a pencil stroke of the colour `argb` is drawn: as one shape,
/// through the paper grain. With the wet geometry of a pencil stroke and its
/// `NativeEngine.strokeColor` this is pixel for pixel the committed stroke, and it is the
/// reference for how the app draws wet pencil ink.
pub fn fill_pencil_contours(contours: &Contours, argb: u32, viewport: &Viewport, dst: &mut [u8]) -> Result<bool> {
    let mut canvas = Canvas::new(viewport, dst)?;
    canvas.add(contours, None, Paint { argb, grain: true }, false);
    Ok(canvas.finish())
}

/// Vector outlines of every stroke of `layer` in z-order, in the binary layout documented at
/// `NativeEngine.exportOutlines`. Vector output has no grain: the alpha of a pencil stroke is
/// its average opacity, so the flat fill is as dark as the textured stroke.
pub fn export_outlines(view: &PageView, layer: Layer) -> Vec<u8> {
    let strokes: Vec<&Stroke> = view.elements.iter().filter_map(|e| e.as_stroke()).filter(|s| layer.contains(s)).collect();
    let mut out = Vec::new();
    out.extend_from_slice(&(strokes.len() as u32).to_le_bytes());
    for stroke in strokes {
        let contours = &stroke.outline().contours;
        out.extend_from_slice(&stroke.argb.to_le_bytes());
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
