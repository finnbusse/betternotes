//! The ink model: samples, strokes, box elements and the persistent element list of a page.

use std::ops::Deref;
use std::sync::{Arc, OnceLock};

use crate::error::{EngineError, Result};
use crate::geom::{vec2, Affine, Rect, Vec2};
use crate::stroke::{self, pencil, Outline};

/// Element kind bits (`NativeEngine.KIND_*`).
pub mod kind {
    /// Pen strokes and shapes (everything on the ink layer).
    pub const STROKE: u32 = 1;
    /// Highlighter strokes.
    pub const HIGHLIGHT: u32 = 2;
    /// Image box elements.
    pub const IMAGE: u32 = 4;
    /// Text box elements.
    pub const TEXT: u32 = 8;
    /// Every kind.
    pub const ALL: u32 = 15;
    /// Both stroke kinds.
    pub const STROKES: u32 = STROKE | HIGHLIGHT;
}

/// Brush of a stroke (`NativeEngine.BRUSH_*`).
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
#[repr(u8)]
pub enum Brush {
    /// Expressive pen: pressure, speed and tapered ends.
    Fountain = 0,
    /// Nearly constant width with round caps.
    Ballpoint = 1,
    /// Constant width with soft ends, slightly broader when tilted.
    Felt = 2,
    /// Constant width with chisel ends; lives on the highlight layer.
    Highlighter = 3,
    /// Uniform-width polyline with round joins, used for geometric shapes.
    Shape = 4,
    /// Graphite or coloured pencil: width from pressure and tilt, translucent and textured
    /// with the paper grain (see [`crate::stroke::pencil`]).
    Pencil = 5,
}

impl Brush {
    /// Decodes a `BRUSH_*` constant.
    pub fn from_code(code: i64) -> Result<Brush> {
        Ok(match code {
            0 => Brush::Fountain,
            1 => Brush::Ballpoint,
            2 => Brush::Felt,
            3 => Brush::Highlighter,
            4 => Brush::Shape,
            5 => Brush::Pencil,
            _ => return Err(EngineError::arg(format!("unknown brush {code}"))),
        })
    }

    /// Upper bound of `radius / (width / 2)` over all inputs, including caps and joins.
    /// Used for conservative bounds, so the brush models must never exceed it.
    pub fn max_radius_factor(self) -> f32 {
        match self {
            Brush::Fountain => 2.1,
            Brush::Ballpoint => 1.4,
            Brush::Felt => 1.45,
            Brush::Highlighter => 1.5,
            Brush::Shape => 1.25,
            // Firm pressure (1.15) with the pencil lying flat (3.0), at a mitred corner (1.2).
            Brush::Pencil => 4.2,
        }
    }
}

/// Geometric shape kinds (`NativeEngine.SHAPE_*`).
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
#[repr(u8)]
pub enum ShapeKind {
    /// Straight line between two points.
    Line = 1,
    /// Line with an arrow head at its second point.
    Arrow = 2,
    /// Rectangle given by its four corners.
    Rectangle = 3,
    /// Ellipse given by centre and two conjugate radius end points.
    Ellipse = 4,
    /// Triangle given by its corners.
    Triangle = 5,
    /// Closed polygon given by its corners.
    Polygon = 6,
}

impl ShapeKind {
    /// Decodes a `SHAPE_*` constant (`SHAPE_NONE` is not a kind).
    pub fn from_code(code: i64) -> Option<ShapeKind> {
        Some(match code {
            1 => ShapeKind::Line,
            2 => ShapeKind::Arrow,
            3 => ShapeKind::Rectangle,
            4 => ShapeKind::Ellipse,
            5 => ShapeKind::Triangle,
            6 => ShapeKind::Polygon,
            _ => return None,
        })
    }

    /// Bit of this kind in a `strokeSnapShape` mask.
    pub fn mask_bit(self) -> u32 {
        1 << (self as u32)
    }
}

/// Parametric description of a recognised shape. `points` are the key points listed at
/// [`ShapeKind`]; they transform exactly under affine maps, so the polyline of the stroke can
/// be regenerated crisply after scaling.
#[derive(Clone, Debug, PartialEq)]
pub struct ShapeMeta {
    /// What the points describe.
    pub kind: ShapeKind,
    /// Key points in page units.
    pub points: Vec<Vec2>,
}

impl ShapeMeta {
    /// Where a straight line or arrow begins and ends. `None` for all other shapes, also for a line with bends.
    pub fn ends(&self) -> Option<(Vec2, Vec2)> {
        match (self.kind, self.points.as_slice()) {
            (ShapeKind::Line | ShapeKind::Arrow, [a, b]) | (ShapeKind::Arrow, [a, b, _, _]) => Some((*a, *b)),
            _ => None,
        }
    }
}

/// Quantisation steps of stored samples. Samples are snapped to this lattice when they enter
/// the engine so that a saved and reloaded stroke reproduces exactly the same geometry.
pub mod quantum {
    /// Position lattice: 1/256 pt.
    pub const POS: f32 = 256.0;
    /// Pressure lattice: 1/1023.
    pub const PRESSURE: f32 = 1023.0;
    /// Tilt lattice: 1/64 rad.
    pub const TILT: f32 = 64.0;
    /// Time lattice: 1/8 ms.
    pub const TIME: f32 = 8.0;
    /// Largest stored position magnitude in lattice steps.
    pub const POS_LIMIT: f32 = 1_073_741_824.0;
    /// Largest stored position magnitude in pt (about 1.5 km).
    pub const POS_RANGE: f32 = POS_LIMIT / POS;
    /// Largest stored time in lattice steps (about 35 minutes).
    pub const TIME_LIMIT: f32 = 16_777_216.0;

    /// The coordinate closest to `v` that ink can be stored at; NaN stays NaN.
    #[inline]
    pub fn storable(v: f32) -> f32 {
        v.clamp(-POS_RANGE, POS_RANGE)
    }

    /// All pressure values; a table so every code path produces bit-identical floats cheaply.
    const PRESSURES: [f32; 1024] = {
        let mut table = [0.0; 1024];
        let mut i = 0;
        while i < table.len() {
            table[i] = i as f32 / PRESSURE;
            i += 1;
        }
        table
    };

    /// Position of a lattice step. The scale is a power of two, so this is exact.
    #[inline]
    pub fn position(step: i32) -> f32 {
        step as f32 * (1.0 / POS)
    }

    /// Pressure of a lattice step (clamped to the valid range).
    #[inline]
    pub fn pressure(step: u32) -> f32 {
        PRESSURES[(step as usize).min(PRESSURES.len() - 1)]
    }

    /// Tilt of a lattice step (clamped to the valid range).
    #[inline]
    pub fn tilt(step: u32) -> f32 {
        step.min(255) as f32 * (1.0 / TILT)
    }

    /// Time of a lattice step.
    #[inline]
    pub fn time(step: u32) -> f32 {
        step as f32 * (1.0 / TIME)
    }
}

/// One input sample of a stroke.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Sample {
    /// Position x in pt.
    pub x: f32,
    /// Position y in pt.
    pub y: f32,
    /// Pressure in `0..=1` (0.5 for devices without pressure).
    pub pressure: f32,
    /// Tilt from the surface normal in radians (0 = perpendicular).
    pub tilt: f32,
    /// Milliseconds since the stroke began.
    pub dt_ms: f32,
}

impl Sample {
    /// Snaps raw input to the storage lattice. Returns `None` for non-finite positions;
    /// other non-finite fields are replaced by neutral values.
    pub fn quantized(x: f32, y: f32, pressure: f32, tilt: f32, dt_ms: f32) -> Option<Sample> {
        if !(x.is_finite() && y.is_finite()) {
            return None;
        }
        let pressure = if pressure.is_finite() { pressure.clamp(0.0, 1.0) } else { 0.5 };
        let tilt = if tilt.is_finite() { tilt.abs().min(std::f32::consts::FRAC_PI_2) } else { 0.0 };
        let dt_ms = if dt_ms.is_finite() { dt_ms.max(0.0) } else { 0.0 };
        Some(Sample::from_lattice(
            (x * quantum::POS).round().clamp(-quantum::POS_LIMIT, quantum::POS_LIMIT) as i32,
            (y * quantum::POS).round().clamp(-quantum::POS_LIMIT, quantum::POS_LIMIT) as i32,
            (pressure * quantum::PRESSURE).round() as u32,
            (tilt * quantum::TILT).round() as u32,
            (dt_ms * quantum::TIME).round().min(quantum::TIME_LIMIT) as u32,
        ))
    }

    /// A sample with neutral pressure and tilt (used for generated geometry such as shapes).
    pub fn at(p: Vec2) -> Option<Sample> {
        Sample::quantized(p.x, p.y, 0.5, 0.0, 0.0)
    }

    /// Lattice coordinates `(x, y, pressure, tilt, time)` of the sample.
    pub fn to_lattice(&self) -> (i32, i32, u32, u32, u32) {
        (
            (self.x * quantum::POS).round() as i32,
            (self.y * quantum::POS).round() as i32,
            (self.pressure * quantum::PRESSURE).round() as u32,
            (self.tilt * quantum::TILT).round() as u32,
            (self.dt_ms * quantum::TIME).round() as u32,
        )
    }

    /// Inverse of [`Sample::to_lattice`].
    pub fn from_lattice(x: i32, y: i32, pressure: u32, tilt: u32, time: u32) -> Sample {
        Sample {
            x: quantum::position(x),
            y: quantum::position(y),
            pressure: quantum::pressure(pressure),
            tilt: quantum::tilt(tilt),
            dt_ms: quantum::time(time),
        }
    }

    /// Position of the sample.
    #[inline]
    pub fn pos(&self) -> Vec2 {
        vec2(self.x, self.y)
    }

    /// Linear interpolation of all channels, snapped to the lattice.
    pub fn lerp(&self, o: &Sample, t: f32) -> Sample {
        let mix = |a: f32, b: f32| a + (b - a) * t;
        Sample::quantized(
            mix(self.x, o.x),
            mix(self.y, o.y),
            mix(self.pressure, o.pressure),
            mix(self.tilt, o.tilt),
            mix(self.dt_ms, o.dt_ms),
        )
        .unwrap_or(*self)
    }
}

/// Stroke flag: the stroke starts at an eraser cut, so no start taper is applied.
pub const STROKE_CUT_START: u8 = 1;
/// Stroke flag: the stroke ends at an eraser cut, so no end taper is applied.
pub const STROKE_CUT_END: u8 = 2;
/// Stroke flag: the geometry is a uniform-width polyline through the samples (a piece of a
/// shape that was cut by the eraser).
pub const STROKE_POLYLINE: u8 = 4;
/// Stroke flag: the stroke is always drawn in its stored colour, also where neutral ink would
/// be shown in another one to stay readable ([`crate::render::Paper::ink`]). Since 1.2; older
/// versions keep the bit and draw every stroke as stored anyway.
pub const STROKE_EXACT_COLOR: u8 = 8;
/// Stroke flag: the polyline is a path with curves whose nodes are marked in its samples
/// ([`crate::shapes::Figure`]). Always together with [`STROKE_POLYLINE`]. Since 1.5; older versions
/// keep the bit, also in the pieces they cut, so it means nothing beside `STROKE_CUT_*`.
pub const STROKE_CURVE: u8 = 16;

/// Smallest and largest stroke width the engine stores, in pt.
pub const WIDTH_RANGE: (f32, f32) = (0.05, 400.0);

/// The persistent part of a stroke.
#[derive(Clone, Debug, PartialEq)]
pub struct StrokeData {
    /// Page-unique id.
    pub id: u64,
    /// Brush model.
    pub brush: Brush,
    /// Colour, `0xAARRGGBB`, not premultiplied.
    pub argb: u32,
    /// Nominal width in pt.
    pub width: f32,
    /// Pressure sensitivity `0..=1` (multiples of 1/255).
    pub sensitivity: f32,
    /// `STROKE_CUT_*`, [`STROKE_POLYLINE`], [`STROKE_EXACT_COLOR`] and [`STROKE_CURVE`].
    pub flags: u8,
    /// Creation time, epoch ms.
    pub created_ms: i64,
    /// Input samples on the storage lattice. For shapes: the vertices of the polyline.
    pub samples: Vec<Sample>,
    /// Shape description when the stroke is a recognised or constructed shape.
    pub shape: Option<ShapeMeta>,
}

impl StrokeData {
    /// True when the geometry is a uniform-width polyline through the samples.
    pub fn is_polyline(&self) -> bool {
        self.brush == Brush::Shape || self.shape.is_some() || self.flags & STROKE_POLYLINE != 0
    }

    /// True for a figure with curves that is still in one piece ([`STROKE_CURVE`]). Other lines of even width that are
    /// no shape were drawn by the app, or the eraser has left them.
    pub fn is_curve(&self) -> bool {
        let whole = STROKE_CURVE | STROKE_POLYLINE;
        self.shape.is_none() && self.flags & (whole | STROKE_CUT_START | STROKE_CUT_END) == whole
    }

    /// True when the stored colour is the one to draw on every ground.
    #[inline]
    pub fn has_exact_color(&self) -> bool {
        self.flags & STROKE_EXACT_COLOR != 0
    }

    /// True for freehand strokes of the pens: no highlighter, no shapes and nothing cut from
    /// them.
    pub fn is_handwriting(&self) -> bool {
        self.kind_bit() == kind::STROKE && !self.is_polyline() && !self.samples.is_empty()
    }

    /// Bounds of the centreline, without the thickness of the ink.
    pub fn path_bounds(&self) -> Rect {
        Rect::from_points(self.samples.iter().map(Sample::pos))
    }

    /// `KIND_STROKE` or `KIND_HIGHLIGHT`.
    pub fn kind_bit(&self) -> u32 {
        if self.brush == Brush::Highlighter {
            kind::HIGHLIGHT
        } else {
            kind::STROKE
        }
    }

    /// Half of the nominal width.
    #[inline]
    pub fn half_width(&self) -> f32 {
        self.width * 0.5
    }

    /// True when the stroke is drawn with the paper grain (pencil strokes, shapes included).
    #[inline]
    pub fn has_grain(&self) -> bool {
        self.brush == Brush::Pencil
    }

    /// Typical distance the ink reaches from the centreline: the nominal half width, for
    /// freehand pencil strokes scaled by their mean response to pressure and tilt.
    fn typical_radius(&self) -> f32 {
        if self.brush == Brush::Pencil && !self.is_polyline() {
            self.half_width() * pencil::mean_width_factor(&self.samples, self.sensitivity)
        } else {
            self.half_width()
        }
    }

    /// Clamps width and sensitivity to their stored ranges.
    fn sanitize(&mut self) {
        self.width = if self.width.is_finite() { self.width.clamp(WIDTH_RANGE.0, WIDTH_RANGE.1) } else { 1.0 };
        let sensitivity = if self.sensitivity.is_finite() { self.sensitivity.clamp(0.0, 1.0) } else { 1.0 };
        self.sensitivity = (sensitivity * 255.0).round() / 255.0;
    }
}

/// An immutable stroke with its lazily computed geometry.
#[derive(Debug)]
pub struct Stroke {
    data: StrokeData,
    bounds: Rect,
    ink_radius: f32,
    outline: OnceLock<Arc<Outline>>,
}

impl Stroke {
    /// Wraps stroke data; the outline is computed on first use.
    pub fn new(mut data: StrokeData) -> Stroke {
        data.sanitize();
        let reach = data.half_width() * data.brush.max_radius_factor() + 0.1;
        let bounds = data.path_bounds().inflate(reach);
        let ink_radius = data.typical_radius();
        Stroke { data, bounds, ink_radius, outline: OnceLock::new() }
    }

    /// Wraps stroke data whose outline is already known (a stroke that was just drawn).
    pub fn with_outline(data: StrokeData, outline: Outline) -> Stroke {
        let stroke = Stroke::new(data);
        let _ = stroke.outline.set(Arc::new(outline));
        stroke
    }

    /// The persistent data.
    pub fn data(&self) -> &StrokeData {
        &self.data
    }

    /// Conservative bounds: the sample box grown by the largest radius the brush can produce.
    /// Available without computing the outline.
    #[inline]
    pub fn bounds(&self) -> Rect {
        self.bounds
    }

    /// Distance the ink typically reaches from the centreline, for hit tests and erasers: half
    /// the nominal width, more for pencil strokes drawn with a flat pencil.
    #[inline]
    pub fn ink_radius(&self) -> f32 {
        self.ink_radius
    }

    /// The fill outline, computed and cached on first use.
    pub fn outline(&self) -> &Arc<Outline> {
        self.outline.get_or_init(|| Arc::new(stroke::build_outline(&self.data)))
    }
}

impl Deref for Stroke {
    type Target = StrokeData;
    fn deref(&self) -> &StrokeData {
        &self.data
    }
}

/// An image or text box. The engine stores, selects and transforms it; Kotlin draws it.
#[derive(Clone, Debug, PartialEq)]
pub struct BoxElement {
    /// Page-unique id.
    pub id: u64,
    /// `kind::IMAGE` or `kind::TEXT`.
    pub kind: u32,
    /// Placement of the local box `(0,0)-(w,h)` on the page.
    pub matrix: Affine,
    /// Local width.
    pub w: f32,
    /// Local height.
    pub h: f32,
    /// Opaque payload owned by the app.
    pub payload: String,
    /// Creation time, epoch ms.
    pub created_ms: i64,
}

impl BoxElement {
    /// Bounding box on the page.
    pub fn bounds(&self) -> Rect {
        self.matrix.map_box(self.w, self.h)
    }

    /// True when the page point lies inside the box grown by `tolerance` (page units).
    pub fn contains(&self, p: Vec2, tolerance: f32) -> bool {
        let Some(inverse) = self.matrix.invert() else {
            return false;
        };
        let local = inverse.apply(p);
        let slack = tolerance / self.matrix.mean_scale().max(1e-6);
        local.x >= -slack && local.y >= -slack && local.x <= self.w + slack && local.y <= self.h + slack
    }
}

/// An element of a page.
#[derive(Debug)]
pub enum Element {
    /// Ink.
    Stroke(Stroke),
    /// Image or text box.
    Box(BoxElement),
}

impl Element {
    /// Page-unique id.
    #[inline]
    pub fn id(&self) -> u64 {
        match self {
            Element::Stroke(s) => s.id,
            Element::Box(b) => b.id,
        }
    }

    /// The single `kind::*` bit of the element.
    #[inline]
    pub fn kind_bit(&self) -> u32 {
        match self {
            Element::Stroke(s) => s.kind_bit(),
            Element::Box(b) => b.kind,
        }
    }

    /// Conservative page bounds.
    #[inline]
    pub fn bounds(&self) -> Rect {
        match self {
            Element::Stroke(s) => s.bounds(),
            Element::Box(b) => b.bounds(),
        }
    }

    /// Creation time, epoch ms.
    #[inline]
    pub fn created_ms(&self) -> i64 {
        match self {
            Element::Stroke(s) => s.created_ms,
            Element::Box(b) => b.created_ms,
        }
    }

    /// The stroke, when the element is one.
    #[inline]
    pub fn as_stroke(&self) -> Option<&Stroke> {
        match self {
            Element::Stroke(s) => Some(s),
            Element::Box(_) => None,
        }
    }

    /// The box, when the element is one.
    #[inline]
    pub fn as_box(&self) -> Option<&BoxElement> {
        match self {
            Element::Box(b) => Some(b),
            Element::Stroke(_) => None,
        }
    }
}

/// Persistent element list in z-order (bottom first). Cloning is O(1); snapshots share structure.
pub type ElementList = im::Vector<Arc<Element>>;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn quantisation_is_idempotent() {
        let s = Sample::quantized(12.3456, -7.891, 0.337, 0.61, 13.37).expect("finite");
        let (x, y, p, t, d) = s.to_lattice();
        assert_eq!(Sample::from_lattice(x, y, p, t, d), s);
        assert_eq!(Sample::quantized(s.x, s.y, s.pressure, s.tilt, s.dt_ms), Some(s));
        assert!((s.x - 12.3456).abs() <= 0.5 / quantum::POS);
        assert!(Sample::quantized(f32::NAN, 0.0, 0.5, 0.0, 0.0).is_none());
        let odd = Sample::quantized(1.0, 1.0, f32::NAN, f32::INFINITY, -4.0).expect("finite position");
        assert_eq!((odd.pressure, odd.tilt, odd.dt_ms), (Sample::from_lattice(0, 0, 512, 0, 0).pressure, 0.0, 0.0));
    }

    #[test]
    fn box_contains_respects_matrix() {
        let b = BoxElement {
            id: 1,
            kind: kind::IMAGE,
            matrix: Affine { a: 2.0, b: 0.0, c: 0.0, d: 2.0, tx: 10.0, ty: 10.0 },
            w: 5.0,
            h: 5.0,
            payload: String::new(),
            created_ms: 0,
        };
        assert_eq!(b.bounds(), Rect { l: 10.0, t: 10.0, r: 20.0, b: 20.0 });
        assert!(b.contains(vec2(19.0, 11.0), 0.0));
        assert!(!b.contains(vec2(21.0, 11.0), 0.0));
        assert!(b.contains(vec2(21.0, 11.0), 1.5));
    }
}
