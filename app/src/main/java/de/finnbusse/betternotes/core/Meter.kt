package de.finnbusse.betternotes.core

import android.os.Debug

/** What the app does that costs power or time. */
enum class Count {
    /** The page layer of a canvas was drawn again. */
    DRAW_PAGES,

    /** What lies above the page was drawn again: the overlay of a canvas, or the view that has only the ink under the pen. */
    DRAW_OVERLAY,

    /** Pixels of the views counted as [DRAW_OVERLAY]. */
    OVERLAY_PIXELS,

    /** A tile of the canvas was rendered, by the engine or from a PDF. */
    TILE,

    /** A page file was written. */
    SAVE,

    /** The picture of a page was drawn for the library, the page panel or a widget. */
    THUMBNAIL,

    /** A page was read for the search. */
    PAGE_READ,

    /** A line of handwriting was recognised. */
    LINE,

    /** A PDF was read for the highlighter: the printed lines of some of its pages. */
    PRINT_READ,

    /** Bytes of the archives made for a backup or the copy on the tablet. */
    ARCHIVE_BYTES,

    /** A request to the server of the backup. */
    REQUEST,

    /** Bytes sent to it. */
    SENT_BYTES,
}

/** Hears of everything there is to count, on the thread that does it and in the middle of it. */
interface MeterSink {
    fun add(what: Count, n: Long = 1L)

    /** What is counted as [what] has kept its thread busy for so long. */
    fun spent(what: Count, nanos: Long) = Unit

    /** A job of `Upkeep` begins or ends. */
    fun job(name: String, begins: Boolean) = Unit

    /**
     * The frame that is being drawn shows new ink under the pen: up to where it was at [sampledAt],
     * and a guess of its way until [shownUntil] (the same without a guess), ms of `uptimeMillis`.
     */
    fun ink(sampledAt: Long, shownUntil: Long) = Unit
}

/**
 * Where the app says what it does, for the school day in the tests (`SchoolDayTest`) and the hidden
 * measuring page. Nobody looks unless [sink] is set: then it costs one read of a field.
 */
object Meter {
    @Volatile
    @JvmField
    var sink: MeterSink? = null

    /** Does [work] and tells how long that kept this thread busy. */
    inline fun <T> spend(what: Count, work: () -> T): T {
        val sink = sink ?: return work()
        val start = Debug.threadCpuTimeNanos()
        try {
            return work()
        } finally {
            sink.spent(what, Debug.threadCpuTimeNanos() - start)
        }
    }
}
