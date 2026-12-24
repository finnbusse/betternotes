package de.finnbusse.betternotes.feature.editor.canvas

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import de.finnbusse.betternotes.core.data.DurableFiles
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.max

/**
 * Copies images into a document's assets directory: downsampled to at most [MAX_SIDE] px,
 * EXIF orientation applied. An image is complete on the disk before its name is returned, so a
 * page never refers to a part of one. Blocking; call on an I/O dispatcher.
 */
internal object ImageImport {
    const val MAX_SIDE = 4096

    class Imported(val name: String, val width: Int, val height: Int)

    fun importUri(context: Context, uri: Uri, assetsDir: File): Imported? {
        sweep(assetsDir)
        // ".part": never in a backup, should the app end now.
        val tmp = File(assetsDir, "$TEMP_PREFIX${UUID.randomUUID()}.part")
        return try {
            val input = context.contentResolver.openInputStream(uri) ?: return null
            input.use { inp -> tmp.outputStream().use { inp.copyTo(it) } }
            importFile(tmp, assetsDir)
        } catch (e: IOException) {
            null
        } catch (e: SecurityException) {
            null
        } finally {
            tmp.delete()
        }
    }

    /** Copies that were cut off when the app ended; no page has ever heard of them. */
    private fun sweep(assetsDir: File) {
        val old = System.currentTimeMillis() - 24L * 60 * 60 * 1000
        assetsDir.listFiles { file -> file.name.startsWith(TEMP_PREFIX) && file.lastModified() < old }?.forEach { it.delete() }
    }

    fun importFile(source: File, assetsDir: File): Imported? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(source.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val rotation = exifRotation(source)
            val mime = bounds.outMimeType ?: ""
            val longest = max(bounds.outWidth, bounds.outHeight)
            val keepOriginal = rotation == 0 && longest <= MAX_SIDE && mime in KEEP_TYPES
            if (keepOriginal) {
                val ext = when (mime) { "image/png" -> "png"; "image/webp" -> "webp"; else -> "jpg" }
                val name = "${UUID.randomUUID()}.$ext"
                DurableFiles.copy(source, File(assetsDir, name))
                return Imported(name, bounds.outWidth, bounds.outHeight)
            }
            var sample = 1
            while (longest / sample > MAX_SIDE * 2) sample *= 2
            val decoded = BitmapFactory.decodeFile(source.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
            var bmp = decoded
            val scale = MAX_SIDE.toFloat() / max(bmp.width, bmp.height)
            if (scale < 1f || rotation != 0) {
                val matrix = Matrix()
                if (scale < 1f) matrix.postScale(scale, scale)
                if (rotation != 0) matrix.postRotate(rotation.toFloat())
                bmp = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
                if (bmp !== decoded) decoded.recycle()
            }
            val png = bmp.hasAlpha()
            val name = "${UUID.randomUUID()}.${if (png) "png" else "jpg"}"
            DurableFiles.write(File(assetsDir, name), bmp, if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 92)
            val result = Imported(name, bmp.width, bmp.height)
            bmp.recycle()
            result
        } catch (e: IOException) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }
    }

    private fun exifRotation(file: File): Int = try {
        when (ExifInterface(file.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
    } catch (e: IOException) {
        0
    }

    private const val TEMP_PREFIX = ".import-"
    private val KEEP_TYPES = setOf("image/jpeg", "image/png", "image/webp")
}
