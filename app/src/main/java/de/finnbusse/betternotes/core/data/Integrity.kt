package de.finnbusse.betternotes.core.data

import androidx.annotation.StringRes
import de.finnbusse.betternotes.R
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * Something about the safety of the user's notes that the user should be told, calmly and once.
 * Reported by the data layer through [IntegrityEvents]; the UI decides how to show it
 * ([messageRes] is a ready-made sentence, see `strings_safety.xml`). `docs/DATA-SAFETY.md`
 * describes what stands behind each event.
 */
sealed interface IntegrityEvent {
    /** The sentence to show for this event. */
    @get:StringRes
    val messageRes: Int

    /**
     * The file of a page was damaged; the page now shows its previous version (the state before
     * the last save). The damaged file was kept next to it. Nothing needs to be done.
     */
    data class PageRestored(val docId: String, val pageId: String) : IntegrityEvent {
        override val messageRes: Int get() = R.string.safety_page_restored
    }

    /**
     * The file of a page cannot be read and there is no previous version. The page is shown
     * empty and read-only and its file is kept. `PageStore.resetDamagedPage` lets the user start
     * over on that page (the file is still kept).
     */
    data class PageDamaged(val docId: String, val pageId: String) : IntegrityEvent {
        override val messageRes: Int get() = R.string.safety_page_damaged
    }

    /** A page was written by a newer version of the app; it is read-only until the app is updated. */
    data class PageFromNewerVersion(val docId: String, val pageId: String) : IntegrityEvent {
        override val messageRes: Int get() = R.string.safety_page_newer
    }

    /**
     * Saving a page fails. Its content stays in memory and saving is retried with growing
     * pauses and whenever the app goes to the background. [storageFull] tells the usual reason.
     */
    data class SaveFailing(val docId: String, val pageId: String, val storageFull: Boolean) : IntegrityEvent {
        override val messageRes: Int get() = if (storageFull) R.string.safety_save_failing_full else R.string.safety_save_failing
    }

    /** A page whose saving failed ([SaveFailing]) is safely on disk now. */
    data class SaveRecovered(val docId: String, val pageId: String) : IntegrityEvent {
        override val messageRes: Int get() = R.string.safety_save_recovered
    }

    /**
     * A page was moved to [targetDocId] (as [targetPageId]) but its newest changes could not be
     * saved or copied right after the move. They are not dropped: the page file stays under its old
     * id in the folder of [sourceDocId] (and a failing save goes on writing there), and the next
     * start makes it a page right behind the moved one (`LostAndFound`). The moved page has the
     * state saved just before the move. See `docs/DATA-SAFETY.md`.
     */
    data class MovedPageKeptBehind(val sourceDocId: String, val pageId: String, val targetDocId: String, val targetPageId: String) : IntegrityEvent {
        override val messageRes: Int get() = R.string.safety_moved_page_kept_behind
    }

    /**
     * The app ended while a page was being written, and some of what its log held could not be
     * brought back onto the page (the log is damaged, or an older version of the app wrote on the
     * page since). The log was kept as `<page>.bnp.log.damaged-<time>`.
     */
    data class PageChangesKept(val docId: String, val pageId: String) : IntegrityEvent {
        override val messageRes: Int get() = R.string.ink_page_changes_kept
    }

    /** Notebooks somebody had chosen in the welcome could not be made. They are kept, and the next start makes them (`WelcomeFinish`). */
    data object NotebooksNotMade : IntegrityEvent {
        override val messageRes: Int get() = R.string.library_msg_not_created
    }

    /** Free storage is nearly used up ([freeBytes] left); saving may start to fail. */
    data class StorageLow(val freeBytes: Long) : IntegrityEvent {
        override val messageRes: Int get() = R.string.safety_storage_low
    }

    /**
     * The database that lists folders, documents and pages was damaged beyond what SQLite can
     * read, and the library could not be rebuilt ([LibraryRebuilt] is what is told when it could).
     * A copy of the database was kept (`DatabaseSafety`), the page files of all documents are still
     * in place, and the next start tries again; restoring a backup brings the library back as well.
     */
    data object DatabaseReplaced : IntegrityEvent {
        override val messageRes: Int get() = R.string.safety_database_replaced
    }

    /**
     * The database did not know (all of) the notebooks whose files are there, and they were added
     * again (`LibraryRebuild`). [wholeLibrary]: the database itself had been lost. [withFound]: some
     * pages could not be told where they belong; they are in notebooks named "Found again".
     */
    data class LibraryRebuilt(val wholeLibrary: Boolean, val withFound: Boolean) : IntegrityEvent {
        override val messageRes: Int
            get() = when {
                withFound -> R.string.safety_library_rebuilt_found
                wholeLibrary -> R.string.safety_library_rebuilt
                else -> R.string.safety_documents_back
            }
    }

    /** Page files nobody referred to any more had something in them; they are [count] pages again (`LostAndFound`). */
    data class PagesFound(val count: Int) : IntegrityEvent {
        override val messageRes: Int get() = R.string.safety_pages_back
    }

    /**
     * The copy of the library in the tablet's shared storage is not kept up any more, because the
     * tablet is full ([noSpace]) or for another reason that lasts for days. What was copied stays.
     */
    data class CopyStopped(val noSpace: Boolean) : IntegrityEvent {
        override val messageRes: Int get() = if (noSpace) R.string.copy_notice_space else R.string.copy_notice_stopped
    }

    /** The check of the library at start-up found something ([report]); nothing was changed or deleted. */
    data class LibraryCheck(val report: IntegrityReport) : IntegrityEvent {
        override val messageRes: Int
            get() = if (report.damagedPages.isNotEmpty() || report.newerPages.isNotEmpty() || report.unreadablePages.isNotEmpty()) {
                R.string.safety_check_damaged
            } else {
                R.string.safety_check_missing
            }
    }
}

/**
 * Where the data layer reports [IntegrityEvent]s (`AppContainer.integrity`).
 *
 * - [events] is the live stream for a snackbar or banner.
 * - [pending] holds what was reported and not yet [acknowledge]d, oldest first, so a screen that
 *   starts after the event (the start-up check runs before any UI) can still show it.
 */
class IntegrityEvents {
    private val _events = MutableSharedFlow<IntegrityEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<IntegrityEvent> = _events

    private val _pending = MutableStateFlow<List<IntegrityEvent>>(emptyList())
    val pending: StateFlow<List<IntegrityEvent>> = _pending

    /** Reports [event]. An equal event that is still pending is not reported twice. */
    fun report(event: IntegrityEvent) {
        var isNew = false
        _pending.update { current ->
            isNew = event !in current
            if (!isNew) return@update current
            // A recovered save needs no "saving fails" notice any more, and the other way round.
            val superseded = when (event) {
                is IntegrityEvent.SaveRecovered -> current.filterNot { it is IntegrityEvent.SaveFailing && it.pageId == event.pageId }
                is IntegrityEvent.SaveFailing -> current.filterNot { it is IntegrityEvent.SaveRecovered && it.pageId == event.pageId }
                is IntegrityEvent.StorageLow -> current.filterNot { it is IntegrityEvent.StorageLow }
                is IntegrityEvent.LibraryCheck -> current.filterNot { it is IntegrityEvent.LibraryCheck }
                else -> current
            }
            (superseded + event).takeLast(MAX_PENDING)
        }
        if (isNew) _events.tryEmit(event)
    }

    /** The user has seen [event]. */
    fun acknowledge(event: IntegrityEvent) {
        _pending.update { it - event }
    }

    private companion object {
        const val MAX_PENDING = 50
    }
}
