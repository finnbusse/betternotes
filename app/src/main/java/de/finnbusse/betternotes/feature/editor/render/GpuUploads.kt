package de.finnbusse.betternotes.feature.editor.render

import android.graphics.Bitmap
import java.util.concurrent.locks.LockSupport

/**
 * Hands finished bitmaps to the GPU ahead of the frame that shows them. Without that a bitmap is
 * uploaded in the frame that first draws it, while the main thread waits. After [Bitmap.prepareToDraw]
 * the render thread does it in the pause between two frames. That pause is short, so what is
 * finished at the same moment (a row of tiles while scrolling) is spread over several: at most
 * [FRAME_BYTES] in each, or a single picture that is larger.
 */
class GpuUploads(
    private val prepare: (Bitmap) -> Unit = Bitmap::prepareToDraw,
    private val nanoTime: () -> Long = System::nanoTime,
    private val pause: (nanos: Long) -> Unit = LockSupport::parkNanos,
) {
    private var frame = 0L
    private var bytes = 0

    /**
     * Uploads [bitmap], which nobody writes to any more. Called on the thread that made it, before
     * it is given to the main thread; waits for the next frame when this one has its share.
     */
    fun upload(bitmap: Bitmap) {
        val size = bitmap.allocationByteCount
        while (true) {
            val wait = nanosToWait(size)
            if (wait == 0L) break
            pause(wait)
        }
        prepare(bitmap)
    }

    private fun nanosToWait(size: Int): Long = synchronized(this) {
        val now = nanoTime()
        val current = Math.floorDiv(now, FRAME_NANOS)
        if (current != frame) {
            frame = current
            bytes = 0
        }
        if (bytes > 0 && bytes + size > FRAME_BYTES) return (current + 1) * FRAME_NANOS - now
        bytes += size
        0L
    }

    companion object {
        /** Six tiles. */
        const val FRAME_BYTES = 6 shl 20

        /** One frame at 120 Hz. */
        const val FRAME_NANOS = 8_333_333L

        /** There is one render thread, so everybody shares its pauses. */
        val shared = GpuUploads()
    }
}
