package de.finnbusse.betternotes.app

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * What the user is doing right now, for background work that has to keep out of the way (the
 * content indexer): whether the app is on screen, which notebooks are open in an editor and which
 * of their pages are visible, and when the screen or a key was last touched.
 *
 * It only remembers what it is told and starts nothing. [touched] is called for every input event
 * and costs one field write. Any thread; [clock] is monotonic milliseconds.
 */
class UserPresence(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val lock = Any()
    private val notebooks = ArrayList<OpenNotebook>()
    private val closed = HashMap<String, Long>()
    private var following = false

    /** When the user last touched the app (the pen included). */
    @Volatile
    var lastInputAt: Long = clock()
        private set

    /** True while a window of the app is on screen. */
    @Volatile
    var inFront: Boolean = false
        private set

    /** When the app left the screen; null while it is in front and in a process that never had a window. */
    @Volatile
    var hiddenAt: Long? = null
        private set

    private val _changes = MutableStateFlow(0L)

    /**
     * Counts what may set work free: a page left the screen, a notebook was closed, the app came
     * or went. Input and pages that appear are not counted.
     */
    val changes: StateFlow<Long> = _changes.asStateFlow()

    /** The user touched the screen, moved the pen near it or pressed a key. */
    fun touched() {
        lastInputAt = clock()
    }

    /**
     * How long it takes until nobody has written for [restMs]: 0 unless a notebook is open in front of
     * the user. A finger on it counts like the pen, whoever scrolls in it wants it to follow.
     */
    fun writesFor(restMs: Long): Long {
        if (!inFront) return 0
        val left = (lastInputAt + restMs - clock()).coerceIn(0, restMs)
        return if (left > 0 && synchronized(lock) { notebooks.isNotEmpty() }) left else 0
    }

    /** How long it takes until nothing has been touched for [restMs]. */
    fun restsIn(restMs: Long): Long = (lastInputAt + restMs - clock()).coerceIn(0, restMs)

    fun shown() {
        touched()
        hiddenAt = null
        inFront = true
        _changes.update { it + 1 }
    }

    fun hidden() {
        if (!inFront) return
        hiddenAt = clock()
        inFront = false
        _changes.update { it + 1 }
    }

    /** An editor opened [docId]; it reports its visible pages and closes the entry when it goes. */
    fun open(docId: String): OpenNotebook = OpenNotebook(docId).also { synchronized(lock) { notebooks += it } }

    /** True while an editor (in any window or pane) shows [docId]. */
    fun isOpen(docId: String): Boolean = synchronized(lock) { notebooks.any { it.docId == docId } }

    /** True while an editor has page [pageId] in view. */
    fun isOnScreen(pageId: String): Boolean = synchronized(lock) { notebooks.any { pageId in it.visible } }

    /** When the last editor of [docId] was closed; null when none was in this process. */
    fun closedAt(docId: String): Long? = synchronized(lock) { closed[docId] }

    /** Follows the app coming to the front and leaving the screen; main thread, once per process. */
    fun follow(app: LifecycleOwner) {
        if (following) return
        following = true
        app.lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) = shown()
                override fun onStop(owner: LifecycleOwner) = hidden()
            },
        )
    }

    inner class OpenNotebook internal constructor(val docId: String) {
        internal var visible: List<String> = emptyList()
            private set

        /**
         * The pages with the indices [first] to [last] are in view, [idAt] names them. Called for
         * every frame of a scroll: it allocates only when the pages differ from the last ones.
         */
        fun show(first: Int, last: Int, idAt: (Int) -> String) {
            val before = visible
            if (before.size == last - first + 1 && before.indices.all { before[it] == idAt(first + it) }) return
            val now = (first..last).map(idAt)
            synchronized(lock) { visible = now }
            if (!now.containsAll(before)) _changes.update { it + 1 }
        }

        fun close() {
            val gone = synchronized(lock) {
                notebooks.remove(this).also { if (it && notebooks.none { other -> other.docId == docId }) closed[docId] = clock() }
            }
            if (gone) _changes.update { it + 1 }
        }
    }
}
