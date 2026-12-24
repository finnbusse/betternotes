package de.finnbusse.betternotes.feature.editor.render

import android.graphics.Bitmap
import android.graphics.Color
import java.nio.ByteBuffer

/**
 * Copies engine raster output (premultiplied RGBA8888 bytes, see `NativeEngine.renderTile`) into
 * `ARGB_8888` bitmaps. On Android the bitmap memory layout is RGBA, so this is a plain
 * `copyPixelsFromBuffer`. Host builds of the Android graphics stack (JVM tests and screenshots)
 * lay pixels out as BGRA; there red and blue are swapped first so colours stay true everywhere.
 */
object EnginePixels {
    /** True when `ARGB_8888` is stored as BGRA on this platform. */
    val swapRedBlue: Boolean by lazy {
        val probe = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        val buf = ByteBuffer.allocateDirect(4)
        buf.put(0, 0xFF.toByte()).put(1, 0).put(2, 0).put(3, 0xFF.toByte())
        probe.copyPixelsFromBuffer(buf)
        val swapped = Color.blue(probe.getPixel(0, 0)) == 0xFF
        probe.recycle()
        swapped
    }

    /** Copies the first `bitmap.width * bitmap.height` pixels of [buf] into [bitmap]. [buf] may be modified. */
    fun copy(buf: ByteBuffer, bitmap: Bitmap) {
        if (swapRedBlue) swapRedBlue(buf, bitmap.width * bitmap.height * 4)
        buf.rewind()
        bitmap.copyPixelsFromBuffer(buf)
    }

    /** The other way round: what [copy] put into [bitmap], as the engine made it. */
    fun read(bitmap: Bitmap, buf: ByteBuffer) {
        buf.rewind()
        bitmap.copyPixelsToBuffer(buf)
        if (swapRedBlue) swapRedBlue(buf, bitmap.width * bitmap.height * 4)
        buf.rewind()
    }

    private fun swapRedBlue(buf: ByteBuffer, bytes: Int) {
        var i = 0
        while (i < bytes) {
            val r = buf.get(i)
            buf.put(i, buf.get(i + 2))
            buf.put(i + 2, r)
            i += 4
        }
    }
}
