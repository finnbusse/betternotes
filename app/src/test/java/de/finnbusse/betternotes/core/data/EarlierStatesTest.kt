package de.finnbusse.betternotes.core.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.testing.RealInk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.time.ZoneOffset

private const val MINUTE = 60_000L
private const val HOUR = 60 * MINUTE
private const val DAY = 24 * HOUR

/** Which states of a page are kept, and which give way (`docs/DATA-SAFETY.md`, "Earlier states of a page"). */
@RunWith(AndroidJUnit4::class)
class EarlierStatesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val files by lazy { DocumentFiles(folder.newFolder("files"), folder.newFolder("cache")) }
    private var wall = 20_000 * DAY + 9 * HOUR
    private var uptime = 5 * HOUR
    private var free = 50L shl 30
    private val clock by lazy { RetentionClock(files.trashClock, { wall }, { uptime }, { 1 }) }
    private lateinit var states: EarlierStates

    @Before
    fun setUp() {
        states = states()
    }

    private fun states(limits: EarlierStates.Limits = EarlierStates.Limits()) =
        EarlierStates(files, clock, limits, { wall }, { uptime }, { free }, { ZoneOffset.UTC })

    private fun pass(ms: Long) {
        wall += ms
        uptime += ms
    }

    /** What `PageStore` does for every save of the page [page]. */
    private fun change(page: String = "page", content: (Long) -> Unit) {
        val file = files.pageFile("doc", page)
        val handle = NativeEngine.pageOpen(file.path)
        try {
            content(handle)
            val replaced = states.before("doc", page)
            assertTrue(NativeEngine.pageSave(handle))
            file.setLastModified(wall)
            states.after("doc", page, replaced)
        } finally {
            NativeEngine.pageClose(handle)
        }
    }

    private var lines = 0

    private fun write(count: Int = 1, page: String = "page") = change(page) { handle ->
        repeat(count) { RealInk.scribble(handle, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 300f, 40f + 20f * (lines++ % 38), seed = lines.toFloat()) }
    }

    private fun erase(count: Int, page: String = "page") = change(page) { handle ->
        NativeEngine.selectAll(handle, NativeEngine.KIND_ALL, FloatArray(4))
        val ids = NativeEngine.selectionIds(handle).sorted().takeLast(count).toLongArray()
        NativeEngine.selectionClear(handle, FloatArray(4))
        assertEquals(count, NativeEngine.selectIds(handle, ids, FloatArray(4)))
        assertTrue(NativeEngine.selectionDelete(handle, FloatArray(4)))
    }

    private fun strokesIn(file: File): Int {
        val copy = File.createTempFile("look", ".bnp").also { file.copyTo(it, overwrite = true) }
        val handle = NativeEngine.pageOpen(copy.path)
        return NativeEngine.pageElementCount(handle, NativeEngine.KIND_STROKE).also { NativeEngine.pageClose(handle) }
    }

    private fun kept(page: String = "page") = states.of("doc", page).map { strokesIn(it.file) }

    // ---------------------------------------------------------------- when a state is kept

    @Test
    fun aSessionBeginsWithTheStateItFound() {
        val before = wall
        write(3)
        assertEquals("nothing to keep yet", emptyList<Int>(), kept())
        pass(DAY)
        repeat(5) {
            write()
            pass(MINUTE)
        }
        assertEquals("the page as it was yesterday, once", listOf(3), kept())
        val state = states.of("doc", "page").single()
        assertEquals(before, state.savedAt)
        assertEquals(NativeEngine.FILE_VALID, NativeEngine.pageFileCheck(state.file.path, true))
    }

    @Test
    fun aLongLessonLeavesAStateNowAndThen() {
        write(2)
        pass(HOUR)
        // Two hours of writing, a save every two minutes.
        repeat(60) {
            write()
            pass(2 * MINUTE)
        }
        val kept = kept()
        assertEquals("the start and one every 20 minutes: $kept", 6, kept.size)
        assertEquals("newest first", kept.sortedDescending(), kept)
        assertEquals(2, kept.last())
    }

    @Test
    fun whatIsErasedAtOnceIsKept() {
        write(12)
        pass(MINUTE)
        erase(4)
        assertEquals(listOf(12), kept())
        pass(MINUTE)
        erase(8)
        assertEquals("also when the rest goes", listOf(12), kept())
    }

    @Test
    fun aPageThatIsClearedCanComeBackEvenWithLittleOnIt() {
        write(1)
        pass(MINUTE)
        erase(1)
        assertEquals(listOf(1), kept())
    }

    @Test
    fun whatIsErasedStrokeByStrokeIsKeptAsItWasBefore() {
        write(16)
        pass(MINUTE)
        repeat(10) {
            erase(1)
            pass(5_000)
        }
        assertEquals("the page before the first stroke went", listOf(16), kept())
        assertTrue("the draft is not needed any more", files.earlierDrafts.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun whatIsErasedInGrowingPiecesIsKeptAsItWasBeforeTheFirst() {
        write(40)
        pass(MINUTE)
        // The first piece is not much by itself; the second is much of what was left.
        for (count in listOf(9, 12, 19)) {
            erase(count)
            pass(MINUTE)
        }
        assertTrue("the page before the first piece went: ${kept()}", 40 in kept())
        assertTrue("the draft is not needed any more", files.earlierDrafts.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun whatIsErasedBeforeAndAfterAPauseIsKeptAsItWasBefore() {
        write(40)
        pass(MINUTE)
        erase(5)
        pass(HOUR)
        erase(20)
        assertEquals("before the first piece went, and as the pause left it", listOf(35, 40), kept())
    }

    @Test
    fun whatIsErasedAcrossAPauseIsStillCountedFromTheFirst() {
        write(40)
        pass(MINUTE)
        erase(5)
        pass(HOUR)
        erase(3)
        assertEquals("as the pause left it", listOf(35), kept())
        pass(MINUTE)
        erase(4)
        assertEquals("a quarter is gone now, seen from the first piece", listOf(35, 40), kept())
    }

    @Test
    fun correctingWhileWritingKeepsNothing() {
        write(12)
        repeat(20) {
            pass(10_000)
            erase(1)
            pass(10_000)
            write(2)
        }
        assertEquals(emptyList<Int>(), kept())
    }

    @Test
    fun thePageAsItIsNowIsNotAnEarlierState() {
        write(3)
        pass(HOUR)
        write()
        pass(HOUR)
        erase(1)
        // Three strokes again: the page as it is now is not an earlier state of itself.
        assertEquals(listOf(4), kept())
        val files = files.earlierDir("doc", "page")
        assertEquals(2, files.list()!!.size)
    }

    // ---------------------------------------------------------------- the save comes first

    @Test
    fun littleStorageOrAFailureNeverTouchesTheSave() {
        write(3)
        pass(HOUR)
        free = 10L shl 20
        write()
        assertEquals("the ink needs the room", emptyList<Int>(), kept())
        free = 50L shl 30
        pass(HOUR)
        files.earlierRoot.deleteRecursively()
        files.earlierRoot.writeText("in the way")
        write()
        assertEquals(5, strokesIn(files.pageFile("doc", "page")))
        files.earlierRoot.delete()
    }

    // ---------------------------------------------------------------- giving way

    /** A page written on three times a day for [days] days. */
    private fun schoolDays(days: Int, page: String = "page") = repeat(days) {
        repeat(3) {
            write(1, page)
            pass(2 * HOUR)
        }
        pass(18 * HOUR)
    }

    @Test
    fun olderStatesThinOutToOneADay() {
        schoolDays(10)
        states.tidy(setOf("page"))
        val now = states.of("doc", "page")
        val (young, old) = now.partition { wall - it.keptAt < DAY }
        assertTrue("all of the last day", young.isNotEmpty())
        val days = old.map { it.savedAt / DAY }
        assertEquals("one of each day before", days.distinct(), days)
        assertTrue("$days", days.size >= 8)
        schoolDays(40)
        states.tidy(setOf("page"))
        assertTrue("none older than 30 days", states.of("doc", "page").all { wall - it.keptAt < 30 * DAY })
        assertTrue(states.of("doc", "page").size >= 28)
    }

    @Test
    fun theFullStateBeforeAMistakeStaysNextToTheLastOfItsDay() {
        write(20)
        pass(HOUR)
        erase(15)
        repeat(3) {
            pass(HOUR)
            write(1)
        }
        pass(5 * DAY)
        states.tidy(setOf("page"))
        assertTrue("the full page: ${kept()}", 20 in kept())
        assertEquals(2, kept().size)
    }

    @Test
    fun theLimitsHold() {
        states = states(EarlierStates.Limits(statesPerPage = 4))
        write(1)
        repeat(9) {
            pass(HOUR)
            write()
        }
        assertEquals("the newest", listOf(9, 8, 7, 6), kept())

        states = states(EarlierStates.Limits(totalBytes = 6000))
        repeat(5) { n ->
            write(2, "other$n")
            pass(HOUR)
            write(1, "other$n")
        }
        assertTrue("${states.sizeBytes()}", states.sizeBytes() <= 6000)
        assertEquals("the oldest went", emptyList<Int>(), kept())
        assertEquals("the newest is there", listOf(2), kept("other4"))
    }

    @Test
    fun theyMakeRoomWhenStorageIsLow() {
        write(5)
        pass(HOUR)
        write(5)
        assertEquals(listOf(5), kept())
        free = 1000
        states.giveWay()
        assertEquals(emptyList<Int>(), kept())
    }

    /** The first law: a state goes only while the page itself is there whole. */
    @Test
    fun theOnlyGoodCopyNeverGoes() {
        write(5)
        pass(HOUR)
        write(1)
        val page = files.pageFile("doc", "page")
        page.writeBytes(ByteArray(300) { 7 })
        pass(100 * DAY)
        free = 1000
        states.giveWay()
        states.tidy(setOf("page"))
        assertEquals(listOf(5), kept())
        page.delete()
        files.previousPageFile("doc", "page").delete()
        states.tidy(setOf("page"))
        assertEquals("the library still knows the page", listOf(5), kept())
        states.tidy(emptySet())
        assertEquals("nobody has the page any more, and its time is over", emptyList<Int>(), kept())
        assertFalse(files.earlierRoot.list().orEmpty().any { it == "doc" })
    }

    @Test
    fun aWrongDateDeletesNothing() {
        write(3)
        pass(HOUR)
        write(3)
        wall += 700 * DAY
        states.tidy(setOf("page"))
        assertEquals(listOf(3), kept())
        wall -= 1400 * DAY
        states.tidy(setOf("page"))
        assertEquals(listOf(3), kept())
    }

    @Test
    fun aCopyThatWasCutShortIsNeverAState() {
        write(3)
        pass(HOUR)
        write(3)
        val dir = files.earlierDir("doc", "page")
        val whole = states.of("doc", "page").single().file.readBytes()
        File(dir, "${wall + 1}-$wall.bnp").writeBytes(whole.copyOf(whole.size / 2))
        File(dir, ".${wall + 2}-$wall.bnp.tmp").writeBytes(whole)
        assertEquals(listOf(3), kept())
        states.tidy(setOf("page"))
        assertFalse(dir.list()!!.any { it.startsWith(".") })
    }
}
