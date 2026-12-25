package de.finnbusse.betternotes.feature.pdf

import android.text.format.DateFormat
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.engine.NativeEngine
import java.time.Clock
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The pages of a lesson: those something was written or put on since midnight, where the device is. */
internal object TodaysPages {
    fun midnight(clock: Clock): Long = LocalDate.now(clock).atStartOfDay(clock.zone).toInstant().toEpochMilli()

    /**
     * Ids of these pages of [docId] in their order. A page that was only opened or imported is none
     * of them, and neither is one whose ink only moved. Opens nothing but pages whose files have
     * changed since midnight: a thick notebook costs one look into its folder.
     */
    suspend fun of(app: AppContainer, docId: String, clock: Clock = Clock.systemDefaultZone()): List<String> {
        val since = midnight(clock)
        app.pageStore.flushAll()
        val changed = withContext(Dispatchers.IO) {
            app.files.peekDocDir(docId).resolve("pages").listFiles { file -> file.lastModified() >= since }.orEmpty().mapTo(HashSet()) { it.name.substringBefore(DocumentFiles.PAGE_EXTENSION) }
        }
        // One that is open may have ink its file does not have: the storage is full, say.
        return app.pages.getPages(docId).map { it.id }.filter { id -> (id in changed || app.pageStore.isOpen(id)) && isWrittenOn(app, docId, id, since) }
    }

    private suspend fun isWrittenOn(app: AppContainer, docId: String, pageId: String, since: Long): Boolean = try {
        app.pageStore.withPage(docId, pageId) { NativeEngine.pageInkSince(it.handle, since) > 0 }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    /**
     * [title] with the date of today the way people write it on a sheet in [locale] ("Analysis II
     * 23.12."). Where that has a stroke, which no file name can have, the month is a word instead.
     */
    fun name(title: String, locale: Locale, clock: Clock = Clock.systemDefaultZone()): String {
        val pattern = listOf("ddMM", "dMMM").map { DateFormat.getBestDateTimePattern(locale, it) }.let { (digits, word) -> if ('/' in digits) word else digits }
        // A few languages write even that with one.
        return "$title ${DateTimeFormatter.ofPattern(pattern, locale).format(LocalDate.now(clock)).replace('/', ' ')}"
    }
}
