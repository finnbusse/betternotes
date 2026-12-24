package de.finnbusse.betternotes.feature.widget

import android.util.Log
import de.finnbusse.betternotes.core.data.DurableFiles
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** What a widget shows. */
@Serializable
sealed interface WidgetSource {
    /** One notebook. */
    @Serializable
    @SerialName("notebook")
    data class Notebook(val docId: String) : WidgetSource

    /** The notebooks opened last. */
    @Serializable
    @SerialName("recent")
    data object Recent : WidgetSource

    /** The pinned notebooks. */
    @Serializable
    @SerialName("pinned")
    data object Pinned : WidgetSource

    /** The notebooks in one folder. */
    @Serializable
    @SerialName("folder")
    data class Folder(val folderId: String) : WidgetSource

    companion object {
        /** For intents and saved state. */
        fun write(source: WidgetSource): String = Json.encodeToString(serializer(), source)

        /** What [write] wrote; null for anything else. */
        fun read(text: String?): WidgetSource? = text?.let { runCatching { Json.decodeFromString(serializer(), it) }.getOrNull() }
    }
}

/**
 * What is known about the placed widgets, by widget id: what the user chose for each and what it
 * showed last. One small file of its own that no backup and no move to another device takes along
 * (the ids mean nothing there). Without the file, or with a broken one, the widgets ask again.
 */
internal class WidgetStore(private val file: File) {
    @Serializable
    private data class Entry(val source: WidgetSource? = null, val shown: String? = null)

    @Serializable
    private data class Content(val widgets: Map<Int, Entry> = emptyMap(), val gallery: Gallery? = null)

    /**
     * The pictures in the launcher's own list of widgets: when they were looked at last, by which
     * version of the app in which language, and what each showed (by the name of its [WidgetKind]).
     */
    @Serializable
    data class Gallery(val at: Long, val by: String, val shown: Map<String, String> = emptyMap())

    private var content: Content? = null

    /** The widgets that are known to be placed. */
    val ids: Set<Int> @Synchronized get() = read().widgets.keys

    /** The widgets [ids] are on the home screen. */
    @Synchronized
    fun add(ids: Collection<Int>) = change { before -> before.copy(widgets = ids.associateWith { Entry() } + before.widgets) }

    /**
     * The widgets on the home screen are those [named] names: the others are forgotten. It is asked
     * in here, so that none is missed for which something is chosen at the same moment.
     */
    @Synchronized
    fun <T> settle(named: () -> Map<Int, T>): Map<Int, T> = named().also { now ->
        change { before -> before.copy(widgets = now.mapValues { (id, _) -> before.widgets[id] ?: Entry() }) }
    }

    /** What the user chose for [id]; null when nothing was chosen. */
    @Synchronized
    fun source(id: Int): WidgetSource? = read().widgets[id]?.source

    /** What [id] showed when it was drawn last ([setShown]). */
    @Synchronized
    fun shown(id: Int): String? = read().widgets[id]?.shown

    @Synchronized
    fun setSource(id: Int, source: WidgetSource) = change { it.copy(widgets = it.widgets + (id to (it.widgets[id] ?: Entry()).copy(source = source))) }

    /** Notes what each widget shows now, except for those that were taken away while they were drawn. */
    @Synchronized
    fun setShown(signatures: Map<Int, String>) = change { before ->
        before.copy(widgets = before.widgets.mapValues { (id, entry) -> signatures[id]?.let { entry.copy(shown = it) } ?: entry })
    }

    /** The pictures in the launcher's list; null when there was none yet. */
    var gallery: Gallery?
        @Synchronized get() = read().gallery
        @Synchronized set(value) = change { it.copy(gallery = value) }

    /** The widgets [ids] were taken off the home screen. */
    @Synchronized
    fun remove(ids: Collection<Int>) = change { it.copy(widgets = it.widgets - ids.toSet()) }

    /** The launcher was restored: what [from] showed is now [to], place by place. */
    @Synchronized
    fun move(from: IntArray, to: IntArray) = change { before ->
        val moved = from.zip(to).mapNotNull { (old, new) -> before.widgets[old]?.let { new to it.copy(shown = null) } }
        before.copy(widgets = before.widgets - from.toSet() + moved)
    }

    private fun read(): Content = content ?: load().also { content = it }

    private fun load(): Content = try {
        if (file.exists()) format.decodeFromString(Content.serializer(), file.readText()) else Content()
    } catch (e: Exception) {
        Log.w(TAG, "widget file not readable: ${e.javaClass.simpleName}")
        Content()
    }

    private fun change(edit: (Content) -> Content) {
        val before = read()
        val after = edit(before)
        if (after == before) return
        content = after
        try {
            DurableFiles.write(file, format.encodeToString(Content.serializer(), after))
        } catch (e: Exception) {
            // A full disk: the process still knows it, and the next change writes it all again.
            Log.w(TAG, "widget file not written: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "WidgetStore"
        val format = Json { ignoreUnknownKeys = true }
    }
}
