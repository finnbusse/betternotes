package de.finnbusse.betternotes.feature.editor.render

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.text.StaticLayout
import android.text.TextPaint
import android.util.LruCache
import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.BoxElement
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.ImagePayload
import de.finnbusse.betternotes.core.model.TextPayload
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/** A box element with its parsed payload and cached drawing state. */
class BoxItem(val element: BoxElement) {
    val id: Long get() = element.id
    val image: ImagePayload? = if (element.kind == NativeEngine.KIND_IMAGE) runCatching { ElementJson.decodeFromString<ImagePayload>(element.payload) }.getOrNull() else null
    val text: TextPayload? = if (element.kind == NativeEngine.KIND_TEXT) runCatching { ElementJson.decodeFromString<TextPayload>(element.payload) }.getOrNull() ?: TextPayload() else null
    val m: FloatArray = FloatArray(6).also { a -> if (element.m.size >= 6) for (i in 0 until 6) a[i] = element.m[i] else { a[0] = 1f; a[3] = 1f } }
    val matrix: Matrix = Matrix().apply {
        setValues(floatArrayOf(m[0], m[2], m[4], m[1], m[3], m[5], 0f, 0f, 1f))
    }

    /** Page-space axis aligned bounds `[l, t, r, b]`. */
    val bounds: FloatArray = FloatArray(4).also { out ->
        val xs = floatArrayOf(0f, element.w, element.w, 0f)
        val ys = floatArrayOf(0f, 0f, element.h, element.h)
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        for (i in 0 until 4) {
            val x = m[0] * xs[i] + m[2] * ys[i] + m[4]
            val y = m[1] * xs[i] + m[3] * ys[i] + m[5]
            l = min(l, x); t = min(t, y); r = max(r, x); b = max(b, y)
        }
        out[0] = l; out[1] = t; out[2] = r; out[3] = b
    }

    internal var layout: StaticLayout? = null
    internal var layoutWidth = -1f

    /** Part of [layout]: draws its coloured and marked runs readable on the paper it is given before each draw. */
    internal val contrast = InkContrastSpan()
    internal var cachedKey: String? = null
    internal var cachedBucket = 0

    companion object {
        /**
         * Parses `NativeEngine.elementsJson`, reusing items of [old] whose element is unchanged
         * (they keep their cached text layout).
         */
        fun update(old: List<BoxItem>, json: String): List<BoxItem> {
            val elements = runCatching { ElementJson.decodeFromString<List<BoxElement>>(json) }.getOrDefault(emptyList())
            if (old.isEmpty()) return elements.map(::BoxItem)
            val byId = old.associateBy { it.id }
            return elements.map { e -> byId[e.id]?.takeIf { it.element == e } ?: BoxItem(e) }
        }

        /** Parses `NativeEngine.elementsJson`. */
        fun parse(json: String): List<BoxItem> =
            runCatching { ElementJson.decodeFromString<List<BoxElement>>(json) }.getOrDefault(emptyList()).map(::BoxItem)
    }
}

/**
 * Decoded images keyed by asset and size bucket (power of two ≥ on-screen size), plus built-in
 * sticker drawables. Decoding runs on a background thread, and what was requested for the screen
 * goes to the GPU from there ([GpuUploads]); [onLoaded] is posted to the main thread when a
 * requested image arrives.
 */
class ImageCache(
    private val context: Context,
    private val files: DocumentFiles,
    maxBytes: Int,
    private val uploads: GpuUploads = GpuUploads.shared,
) {
    private val lru = object : LruCache<String, Bitmap>(maxBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }
    private val loading = HashSet<String>()
    private val failed = HashSet<String>()
    private val executor = Executors.newFixedThreadPool(2) { r -> Thread(r, "bn-images").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 } }
    private val main = Handler(Looper.getMainLooper())
    private val stickers = HashMap<String, Drawable?>()

    /** Called on the main thread with the name of an asynchronously requested image that was decoded. */
    var onLoaded: ((asset: String) -> Unit)? = null

    /** True when no image is being loaded. */
    val isIdle: Boolean get() = synchronized(loading) { loading.isEmpty() }

    fun key(docId: String, asset: String, bucket: Int): String = "$docId/$asset@$bucket"

    /** Returns the bitmap at [bucket] or any cached neighbour, requesting the exact bucket in the background. */
    fun get(docId: String, asset: String, bucket: Int, exactKey: String): Bitmap? {
        lru.get(exactKey)?.let { return it }
        request(docId, asset, bucket, exactKey)
        var b = bucket / 2
        while (b >= MIN_BUCKET) { lru.get(key(docId, asset, b))?.let { return it }; b /= 2 }
        b = bucket * 2
        while (b <= MAX_BUCKET) { lru.get(key(docId, asset, b))?.let { return it }; b *= 2 }
        return null
    }

    private fun request(docId: String, asset: String, bucket: Int, key: String) {
        synchronized(loading) {
            if (key in failed || !loading.add(key)) return
        }
        executor.execute {
            val bmp = load(docId, asset, bucket)
            synchronized(loading) {
                loading.remove(key)
                if (bmp == null) failed += key
            }
            if (bmp != null) {
                uploads.upload(bmp)
                lru.put(key, bmp)
                main.post { onLoaded?.invoke(asset) }
            }
        }
    }

    /**
     * Up to version 1.1 an image pasted into another notebook did not bring its file along: it is
     * fetched from the notebook that still has it, once, the first time the image is shown.
     */
    private fun load(docId: String, asset: String, bucket: Int): Bitmap? {
        val file = files.assetFile(docId, asset)
        if (!file.isFile && !files.ensureAsset(docId, asset)) return null
        return decode(file, bucket)
    }

    /** Synchronous variant for the rasterizer (call off the main thread). */
    fun getBlocking(docId: String, asset: String, bucket: Int): Bitmap? {
        val key = key(docId, asset, bucket)
        lru.get(key)?.let { return it }
        val bmp = load(docId, asset, bucket) ?: return null
        lru.put(key, bmp)
        return bmp
    }

    /** The image [asset] of the notebook [docId] is the one of [fromDoc] that [from] has shown just now: it is seen at once. */
    internal fun borrow(from: ImageCache, fromDoc: String, docId: String, asset: String) {
        var b = MIN_BUCKET
        while (b <= MAX_BUCKET) {
            val key = key(docId, asset, b)
            synchronized(loading) { failed -= key }
            from.lru.get(key(fromDoc, asset, b))?.let { lru.put(key, it) }
            b *= 2
        }
    }

    /** Built-in sticker drawable `sticker_<id>`, or null when it does not exist. */
    @SuppressLint("DiscouragedApi")
    fun sticker(id: String): Drawable? = synchronized(stickers) {
        stickers.getOrPut(id) {
            val res = context.resources.getIdentifier("sticker_$id", "drawable", context.packageName)
            if (res == 0) null else runCatching { context.resources.getDrawable(res, context.theme)?.mutate() }.getOrNull()
        }
    }

    /** Drops everything (low memory). */
    fun clear() = lru.evictAll()

    /** Shrinks to half its budget. */
    fun trim() = lru.trimToSize(lru.maxSize() / 2)

    companion object {
        const val MIN_BUCKET = 128
        const val MAX_BUCKET = 4096

        fun bucketFor(px: Float): Int {
            var b = MIN_BUCKET
            while (b < px && b < MAX_BUCKET) b *= 2
            return b
        }

        /** Decodes [file] downsampled so its longest side is still ≥ [bucket] (or the original size). */
        fun decode(file: File, bucket: Int): Bitmap? {
            if (!file.isFile) return null
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, opts)
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
            var sample = 1
            val longest = max(opts.outWidth, opts.outHeight)
            while (longest / (sample * 2) >= bucket) sample *= 2
            val decode = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            return runCatching { BitmapFactory.decodeFile(file.absolutePath, decode) }.getOrNull()
        }
    }
}

/**
 * Draws box elements (images, text boxes) in page units. Shared by the interactive canvas
 * and [CanvasPageRasterizer]. Not thread-safe; create one per user.
 */
class BoxPainter(private val images: ImageCache) {
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val placeholder = Paint(Paint.ANTI_ALIAS_FLAG)
    private val src = Rect()
    private val dst = RectF()
    private val clip = Path()
    private val tmp = RectF()
    private val parts = GroundPainter()

    /**
     * Draws [item] onto [canvas] (page units).
     * @param pxPerPt on-screen scale, picks the image decode size
     * @param alpha 0..1 opacity multiplier (replay dimming)
     * @param blocking decode synchronously (rasterizer)
     * @param placeholderColor fill shown while an image loads (0 = nothing)
     * @param ground what the page is seen on: text whose stored colour would not be readable
     *   there is drawn in the contrasting neutral, part by part when it lies across a border
     */
    fun draw(
        canvas: Canvas, docId: String, item: BoxItem, pxPerPt: Float, alpha: Float, blocking: Boolean,
        placeholderColor: Int, ground: InkGround,
    ) {
        val w = item.element.w
        val h = item.element.h
        item.image?.let {
            canvas.save()
            canvas.concat(item.matrix)
            drawImage(canvas, docId, item, it, w, h, pxPerPt, alpha, blocking, placeholderColor)
            canvas.restore()
        }
        item.text?.let { drawText(canvas, item, it, w, h, alpha, ground) }
    }

    /** [draw] on plain [paper]; [InkContrast.AS_STORED] draws the stored colours. */
    fun draw(
        canvas: Canvas, docId: String, item: BoxItem, pxPerPt: Float, alpha: Float, blocking: Boolean,
        placeholderColor: Int = 0, paper: Int = InkContrast.AS_STORED,
    ) = draw(canvas, docId, item, pxPerPt, alpha, blocking, placeholderColor, if (paper == InkContrast.AS_STORED) InkGround.NONE else InkGround(paper, null, true))

    /**
     * Draws what [box] puts under the ink, in the coordinates of the box: its picture, or the
     * fill of a text box without the text. Blocking; false when the picture is not there.
     */
    internal fun drawGround(canvas: Canvas, docId: String, box: BackdropSource.Box, pxPerPt: Float): Boolean {
        if (box.image != null) return drawImage(canvas, docId, null, box.image, box.w, box.h, pxPerPt, 1f, blocking = true, placeholderColor = 0)
        drawFill(canvas, box.fill, box.radius, box.w, box.h, 1f)
        return true
    }

    /** Returns whether there was a picture to draw. [item] keeps the cache key of a non-[blocking] draw. */
    private fun drawImage(
        canvas: Canvas, docId: String, item: BoxItem?, p: ImagePayload, w: Float, h: Float,
        pxPerPt: Float, alpha: Float, blocking: Boolean, placeholderColor: Int,
    ): Boolean {
        val a = (p.opacity * alpha).coerceIn(0f, 1f)
        var drawn = false
        val rounded = p.cornerRadius > 0f
        if (rounded) {
            clip.reset()
            tmp.set(0f, 0f, w, h)
            clip.addRoundRect(tmp, p.cornerRadius, p.cornerRadius, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clip)
        }
        if (p.isBuiltInSticker) {
            val d = images.sticker(p.stickerId)
            if (d != null) {
                drawn = true
                d.setBounds(0, 0, max(1, w.toInt()), max(1, h.toInt()))
                d.alpha = (a * 255).toInt()
                canvas.save()
                canvas.scale(w / max(1, w.toInt()), h / max(1, h.toInt()))
                d.draw(canvas)
                canvas.restore()
            }
        } else {
            val cw = (p.crop.getOrElse(2) { 1f } - p.crop.getOrElse(0) { 0f }).coerceAtLeast(1e-3f)
            val ch = (p.crop.getOrElse(3) { 1f } - p.crop.getOrElse(1) { 0f }).coerceAtLeast(1e-3f)
            val needPx = max(w / cw, h / ch) * pxPerPt
            val bucket = ImageCache.bucketFor(needPx)
            val bmp = if (blocking || item == null) {
                images.getBlocking(docId, p.asset, bucket)
            } else {
                if (item.cachedBucket != bucket || item.cachedKey == null) {
                    item.cachedBucket = bucket
                    item.cachedKey = images.key(docId, p.asset, bucket)
                }
                images.get(docId, p.asset, bucket, item.cachedKey!!)
            }
            if (bmp != null) {
                drawn = true
                src.set(
                    (p.crop.getOrElse(0) { 0f } * bmp.width).toInt(),
                    (p.crop.getOrElse(1) { 0f } * bmp.height).toInt(),
                    (p.crop.getOrElse(2) { 1f } * bmp.width).toInt(),
                    (p.crop.getOrElse(3) { 1f } * bmp.height).toInt(),
                )
                dst.set(0f, 0f, w, h)
                bitmapPaint.alpha = (a * 255).toInt()
                canvas.drawBitmap(bmp, src, dst, bitmapPaint)
            } else if (placeholderColor != 0) {
                placeholder.color = placeholderColor
                canvas.drawRect(0f, 0f, w, h, placeholder)
            }
        }
        if (rounded) canvas.restore()
        return drawn
    }

    private fun drawFill(canvas: Canvas, fill: Int, radius: Float, w: Float, h: Float, alpha: Float) {
        fillPaint.color = fill
        fillPaint.alpha = (((fill ushr 24) and 0xFF) * alpha).toInt()
        tmp.set(0f, 0f, w, h)
        canvas.drawRoundRect(tmp, radius, radius, fillPaint)
    }

    /** Draws the full source image (ignoring the crop) into `rect` of the element's local space; used by crop mode. */
    fun drawUncropped(canvas: Canvas, docId: String, item: BoxItem, rect: RectF, pxPerPt: Float, alpha: Float) {
        val p = item.image ?: return
        if (p.isBuiltInSticker) return
        val bucket = ImageCache.bucketFor(max(rect.width(), rect.height()) * pxPerPt)
        val bmp = images.get(docId, p.asset, bucket, images.key(docId, p.asset, bucket)) ?: return
        canvas.save()
        canvas.concat(item.matrix)
        bitmapPaint.alpha = (alpha * 255).toInt()
        canvas.drawBitmap(bmp, null, rect, bitmapPaint)
        canvas.restore()
    }

    private fun drawText(canvas: Canvas, item: BoxItem, p: TextPayload, w: Float, h: Float, alpha: Float, ground: InkGround) {
        if (p.background != 0) {
            canvas.save()
            canvas.concat(item.matrix)
            drawFill(canvas, p.background, p.cornerRadius, w, h, alpha)
            canvas.restore()
        }
        val layout = layoutFor(item, p, w)
        parts.text(canvas, ground, p, item.bounds) { drawLayout(canvas, item, p, layout, alpha, it) }
    }

    /** Plain runs are drawn with the paint of the layout, runs with a colour or a marker by the spans of item.contrast. */
    private fun drawLayout(canvas: Canvas, item: BoxItem, p: TextPayload, layout: StaticLayout, alpha: Float, under: Int) {
        item.contrast.paper = under
        layout.paint.color = InkContrast.shown(p.color, under)
        layout.paint.alpha = (((p.color ushr 24) and 0xFF) * alpha).toInt()
        canvas.save()
        canvas.concat(item.matrix)
        canvas.translate(p.padding, p.padding)
        layout.draw(canvas)
        canvas.restore()
    }

    /** Cached layout of a text box. */
    fun layoutFor(item: BoxItem, p: TextPayload, w: Float): StaticLayout {
        val cached = item.layout
        if (cached != null && item.layoutWidth == w) return cached
        val layout = RichText.layout(RichText.toSpannable(p, item.contrast), p, w, RichText.paint(p, TextPaint()))
        item.layout = layout
        item.layoutWidth = w
        return layout
    }
}
