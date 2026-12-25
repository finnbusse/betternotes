package de.finnbusse.betternotes.feature.pdf

import android.text.format.DateFormat
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.canvas.SharedPages
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The pages of a lesson or an evening: those something was written or put on today, where the device is. */
internal object TodaysPages {
    /** Until then it is still the day before: homework that takes until after midnight is one. */
    private const val DAY_BEGINS_HOUR = 4

    private fun day(clock: Clock): LocalDate = LocalDateTime.now(clock).minusHours(DAY_BEGINS_HOUR.toLong()).toLocalDate()

    fun beginning(clock: Clock): Long = day(clock).atTime(DAY_BEGINS_HOUR, 0).atZone(clock.zone).toInstant().toEpochMilli()

    /**
     * Ids of these pages of [docId] in their order. A page that was only opened or imported is none
     * of them, and neither is one whose ink only moved. Opens nothing but pages whose files have
     * changed since the day began: a thick notebook costs one look into its folder. Main thread.
     */
    suspend fun of(app: AppContainer, docId: String, clock: Clock = Clock.systemDefaultZone()): List<String> {
        val since = beginning(clock)
        val pages = app.pages.getPages(docId).map { it.id }
        SharedPages.finishTyping(docId, pages)
        app.pageStore.flushAll()
        val changed = withContext(Dispatchers.IO) {
            app.files.peekDocDir(docId).resolve("pages").listFiles { file -> file.lastModified() >= since }.orEmpty().mapTo(HashSet()) { it.name.substringBefore(DocumentFiles.PAGE_EXTENSION) }
        }
        // One that is open may have ink its file does not have: the storage is full, say.
        return pages.filter { id -> (id in changed || app.pageStore.isOpen(id)) && isWrittenOn(app, docId, id, since, id in changed) }
    }

    /**
     * Text has only the time its box was made at, and goes on being typed in it on other days: on a
     * page that [hasChanged] it counts. So does a page that cannot be read: the export says so then,
     * instead of leaving it out without a word.
     */
    private suspend fun isWrittenOn(app: AppContainer, docId: String, pageId: String, since: Long, hasChanged: Boolean): Boolean = try {
        app.pageStore.withPage(docId, pageId) {
            NativeEngine.pageInkSince(it.handle, since) > 0 ||
                (hasChanged || NativeEngine.pageIsDirty(it.handle)) && NativeEngine.pageElementCount(it.handle, NativeEngine.KIND_TEXT) > 0
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        hasChanged
    }

    /**
     * [title] with the date of today the way people write it on a sheet in [locale] ("Analysis II
     * 23.12."). Where that has a stroke, which no file name can have, the month is a word instead.
     * Of a title that is too long for a file name with a date less is left.
     */
    fun name(title: String, locale: Locale, clock: Clock = Clock.systemDefaultZone()): String {
        val pattern = listOf("ddMM", "dMMM").map { DateFormat.getBestDateTimePattern(locale, it) }.let { (digits, word) -> if ('/' in digits) word else digits }
        // A few languages write even that with one.
        val date = DateTimeFormatter.ofPattern(pattern, locale).format(day(clock)).replace('/', ' ')
        return "${title.take(ExportSupport.MAX_NAME_LENGTH - date.length - 1).trimEnd { it.isWhitespace() || it.isHighSurrogate() }} $date"
    }
}
