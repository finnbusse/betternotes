package de.finnbusse.betternotes.feature.handwriting

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException

/**
 * Remembers which language models are on the device, so that ML Kit is not started only to be
 * asked: not when the app starts, and never for somebody who has no model.
 */
internal interface ModelNotes {
    /** Whether the model of [tag] is on the device; null when only ML Kit can tell. */
    fun isReady(tag: String): Boolean?

    /** Notes the answer for [tag]; null = ask ML Kit next time (a download is under way, or something failed). */
    fun note(tag: String, ready: Boolean?)
}

/**
 * [ModelNotes] in a small file. It lies where neither a cloud backup nor a device transfer picks
 * it up, because the models do not travel either. Without a file ML Kit has to be asked once,
 * except when the app was never updated ([neverUpdated]): then no older version can have loaded a
 * model that nobody wrote down.
 */
internal class FileModelNotes(private val file: File, private val neverUpdated: () -> Boolean) : ModelNotes {
    constructor(context: Context) : this(
        File(context.noBackupFilesDir, "handwriting-models"),
        {
            runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }
                .map { it.firstInstallTime == it.lastUpdateTime }.getOrDefault(false)
        },
    )

    private val lock = Any()
    private var notes: MutableMap<String, String>? = null

    private fun load(): MutableMap<String, String> = notes ?: (
        try {
            if (file.isFile) {
                file.readLines().mapNotNull { line -> line.split('=').takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap(HashMap())
            } else {
                HashMap<String, String>().apply { if (neverUpdated()) put(ANY, NO) }
            }
        } catch (e: IOException) {
            HashMap()
        }
        ).also { notes = it }

    override fun isReady(tag: String): Boolean? = synchronized(lock) {
        val known = load()
        when (known[tag] ?: known[ANY]) {
            YES -> true
            NO -> false
            else -> null
        }
    }

    override fun note(tag: String, ready: Boolean?) = synchronized(lock) {
        val value = when (ready) {
            true -> YES
            false -> NO
            null -> ASK
        }
        val known = load()
        if (known[tag] == value) return@synchronized
        known[tag] = value
        try {
            val part = File(file.path + ".part")
            part.writeText(known.entries.joinToString("\n") { "${it.key}=${it.value}" })
            if (!part.renameTo(file)) part.delete()
        } catch (e: IOException) {
            Log.w(LOG_TAG, "model notes not written: ${e.javaClass.simpleName}")
        }
        Unit
    }

    private companion object {
        /** What holds for every language without a line of its own. */
        const val ANY = "*"
        const val YES = "yes"
        const val NO = "no"
        const val ASK = "ask"
    }
}
