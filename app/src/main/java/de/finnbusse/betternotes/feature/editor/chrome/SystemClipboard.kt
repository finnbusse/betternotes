package de.finnbusse.betternotes.feature.editor.chrome

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.content.FileProvider
import de.finnbusse.betternotes.core.data.DocumentFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Where a paste takes its content from. */
internal enum class PasteSource { ENGINE, SYSTEM_TEXT, SYSTEM_IMAGE, NONE }

/** What the Android clipboard offers, read from its description only (no content access, no toast). */
internal data class SystemClip(
    val kind: Kind,
    /** When it was put on the clipboard, `System.currentTimeMillis()` base; 0 = unknown. */
    val timestamp: Long,
    /** Put there by this app when a selection was copied (an image of the same content as the engine clipboard). */
    val ours: Boolean,
) {
    enum class Kind { TEXT, IMAGE }
}

/**
 * Chooses what a paste inserts. The engine clipboard keeps ink as ink, so it wins whenever it
 * holds the latest copy; the Android clipboard wins when the engine has nothing or when something
 * newer was copied in another app (plain text becomes a text box, an image an image element).
 * Our own clip (the picture of the last copied selection) never beats the engine. Pure, for tests.
 */
internal fun pasteSource(engineHasClip: Boolean, engineCopiedAt: Long, system: SystemClip?): PasteSource {
    val fromSystem = when (system?.kind) {
        SystemClip.Kind.TEXT -> PasteSource.SYSTEM_TEXT
        SystemClip.Kind.IMAGE -> PasteSource.SYSTEM_IMAGE
        null -> PasteSource.NONE
    }
    return when {
        !engineHasClip -> fromSystem
        system == null || system.ours -> PasteSource.ENGINE
        system.timestamp == 0L && engineCopiedAt > 0L -> PasteSource.ENGINE
        system.timestamp > engineCopiedAt -> fromSystem
        else -> PasteSource.ENGINE
    }
}

/**
 * The editor's bridge to the Android clipboard: reads what it offers, pastes text and images
 * from it and publishes copied selections as an image for other apps.
 */
internal object SystemClipboard {
    /** Label of the clips this app writes; lets [describe] recognise them. */
    const val LABEL = "BetterNotes selection"

    /** When a selection last went into the engine clipboard (`System.currentTimeMillis()`); shared by all windows. */
    @Volatile
    var engineCopiedAt: Long = 0L
        private set

    fun markEngineCopy(now: Long = System.currentTimeMillis()) {
        engineCopiedAt = now
    }

    private fun manager(context: Context): ClipboardManager? = context.getSystemService(ClipboardManager::class.java)

    /** What the clipboard offers right now, or null when it holds nothing we can insert. */
    fun describe(context: Context): SystemClip? {
        val description = runCatching { manager(context)?.primaryClipDescription }.getOrNull() ?: return null
        val kind = when {
            description.hasMimeType("image/*") -> SystemClip.Kind.IMAGE
            description.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) ||
                description.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML) ||
                description.hasMimeType("text/*") -> SystemClip.Kind.TEXT
            else -> return null
        }
        return SystemClip(kind, description.timestamp, description.label?.toString() == LABEL)
    }

    /** The plain text of the clip, or null when there is none. */
    fun text(context: Context): String? {
        val clip = runCatching { manager(context)?.primaryClip }.getOrNull() ?: return null
        if (clip.itemCount == 0) return null
        return runCatching { clip.getItemAt(0).coerceToText(context)?.toString() }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    /** The image URI of the clip, or null. */
    fun imageUri(context: Context): Uri? {
        val clip = runCatching { manager(context)?.primaryClip }.getOrNull() ?: return null
        if (clip.itemCount == 0) return null
        return clip.getItemAt(0).uri
    }

    /**
     * Puts [bitmap] (a rendering of the copied selection) on the Android clipboard through the
     * FileProvider, so it can be pasted into other apps. Earlier clip images are removed.
     */
    suspend fun publishImage(context: Context, files: DocumentFiles, bitmap: Bitmap): Boolean {
        val file = withContext(Dispatchers.IO) {
            runCatching {
                val dir = File(files.exportsDir, CLIP_DIR).apply { mkdirs() }
                dir.listFiles().orEmpty().forEach { it.delete() }
                File(dir, "selection_${System.currentTimeMillis()}.png").also { target ->
                    target.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
            }.getOrNull()
        } ?: return false
        return runCatching {
            val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
            val clip = ClipData(LABEL, arrayOf("image/png"), ClipData.Item(uri))
            manager(context)?.setPrimaryClip(clip) ?: return false
            true
        }.getOrDefault(false)
    }

    private const val CLIP_DIR = "clipboard"
}
