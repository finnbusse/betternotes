package de.finnbusse.betternotes.feature.handwriting

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.db.PageIndexStateEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LineMemoryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun memoryOf(vararg lines: InkLine) =
        PageMemory("de-DE").withLines("de-DE", lines.mapIndexed { i, line -> LineKey.of(line) to "text $i" })

    private fun InkLine.scaled(factor: Float) = InkLine(
        InkBounds(bounds.left * factor, bounds.top * factor, bounds.right * factor, bounds.bottom * factor),
        strokes.map { s -> s.copy(points = s.points.map { it.copy(x = it.x * factor, y = it.y * factor) }) },
    )

    @Test
    fun aLineIsKnownWhereverItLiesButNotWhenItChanged() {
        val line = IndexerRig.line(3)
        val memory = memoryOf(IndexerRig.line(1), line)
        assertEquals("text 1", memory.textOf(LineKey.of(line)))
        assertEquals("text 1", memory.textOf(LineKey.of(IndexerRig.line(3, dx = 417.13f, dy = 733.9f))))
        assertNull(memory.textOf(LineKey.of(IndexerRig.line(3, strokes = 5))))
        assertNull(memory.textOf(LineKey.of(IndexerRig.line(4))))
        assertNull("stretched ink is other ink", memory.textOf(LineKey.of(line.scaled(1.2f))))
        val turned = line.copy(strokes = line.strokes.map { s -> s.copy(points = s.points.map { it.copy(y = -it.y) }) }, bounds = line.bounds.copy(top = -line.bounds.bottom, bottom = -line.bounds.top))
        assertNull("mirrored ink is other ink", memory.textOf(LineKey.of(turned)))
    }

    @Test
    fun aStrokeThatMovesWithinItsLineIsNoticedAlsoWithAKeyFromTheFile() {
        // A small mark in a line of thousands of points, as in 1,25: the size of the line stays the same.
        fun line(mark: Float, dx: Float = 0f) = InkLine(
            InkBounds(dx, 0f, dx + 400f, 30f),
            List(50) { s -> InkStroke(s.toLong(), List(60) { InkPoint(dx + s * 8f + it * 0.1f, it * 0.5f, s * 1_000L + it * 8) }) } +
                InkStroke(50, List(10) { InkPoint(dx + mark, 26f + it * 0.3f, 60_000L + it * 8) }),
        )
        LineMemory(folder.root).save("p", memoryOf(line(200f)))
        val read = LineMemory(folder.root).load("p")!!
        assertEquals("text 0", read.textOf(LineKey.of(line(200f))))
        assertEquals("text 0", read.textOf(LineKey.of(line(200f, dx = 611.37f))))
        for (by in listOf(-30f, -3f, -0.5f, 0.5f, 3f, 30f)) assertNull("moved by $by", read.textOf(LineKey.of(line(200f + by))))
    }

    @Test
    fun remembersHowOftenALineWasRefusedOnThePageAsItIs() {
        val state = PageIndexStateEntity("p", "d", 7, PageIndexStateEntity.TEXT_ONLY)
        LineMemory(folder.root).save("p", memoryOf(IndexerRig.line(1)).indexed(null, state, "", IndexedInk("eins", null), refusals = 2))
        val read = LineMemory(folder.root).load("p")!!
        assertEquals(2, read.refusalsAt(7))
        assertEquals(2, read.withLines("de-DE", emptyList()).withoutText().refusalsAt(7))
        assertEquals("a page that changed gets another chance", 0, read.refusalsAt(8))
        assertEquals(0, read.indexed(state, state.copy(indexedModifiedAt = 8), "", null).refusalsAt(8))
    }

    @Test
    fun survivesTheFile() {
        val memory = LineMemory(folder.root)
        val state = PageIndexStateEntity("p", "d", 7, "de-DE")
        val ink = IndexedInk("eins", "[]")
        memory.save("p", memoryOf(IndexerRig.line(1)).indexed(null, state, "getippt", ink))
        val read = LineMemory(folder.root).load("p")!!
        assertEquals("text 0", read.textOf(LineKey.of(IndexerRig.line(1))))
        assertTrue(read.holdsText(state, "getippt"))
        assertTrue(read.holdsInk(state, ink))
        assertFalse(read.holdsText(state, "anders"))
        assertFalse(read.withoutText().holdsText(state, "getippt"))
        // Another state row (a restored database, a deleted index): it says nothing about that one.
        assertFalse(read.holdsText(state.copy(indexedModifiedAt = 8), "getippt"))
        assertFalse(read.holdsText(null, "getippt"))
        assertFalse(read.holdsInk(state.copy(language = ""), ink))
    }

    @Test
    fun anythingButAWholeFileIsNoFile() {
        val memory = LineMemory(folder.root)
        assertNull(memory.load("p"))
        memory.save("p", memoryOf(IndexerRig.line(1), IndexerRig.line(2)))
        val file = folder.root.resolve("p")
        val whole = file.readBytes()
        assertNotNull(memory.load("p"))
        for (length in whole.indices) {
            file.writeBytes(whole.copyOf(length))
            assertNull("cut off at $length", memory.load("p"))
        }
        for (at in whole.indices) {
            file.writeBytes(whole.copyOf().also { it[at] = (it[at] + 1).toByte() })
            assertNull("byte $at", memory.load("p"))
        }
        // A name from elsewhere never leads out of the folder.
        memory.save("../p", memoryOf())
        assertFalse(folder.root.resolve("../p").exists())
        assertNull(memory.load("../p"))
    }

    @Test
    fun keepsToItsSize() {
        val one = memoryOf(IndexerRig.line(1))
        val memory = LineMemory(folder.root, maxBytes = one.encode().size * 10L)
        repeat(30) {
            memory.save("p$it", one)
            folder.root.resolve("p$it").setLastModified(1_000_000L + it * 10_000)
        }
        folder.root.resolve("p99.part").writeText("rest of a write that was cut short")
        memory.trim()
        assertEquals((20..29).map { "p$it" }.toSet(), memory.pages().toSet())
        assertFalse(folder.root.resolve("p99.part").exists())
        val many = PageMemory("de-DE").withLines("de-DE", List(PageMemory.MAX_LINES + 50) { LineKey.of(IndexerRig.line(it)) to "x" })
        memory.save("p", many)
        assertNotNull(memory.load("p"))
    }

    @Test
    fun remembersWhichModelsAreThere() {
        val file = folder.root.resolve("models")
        // Never updated: no older version can have loaded one. Otherwise only ML Kit can tell.
        assertEquals(false, FileModelNotes(file) { true }.isReady("de-DE"))
        val notes = FileModelNotes(file) { false }
        assertNull(notes.isReady("de-DE"))
        notes.note("de-DE", true)
        notes.note("en-US", false)
        val later = FileModelNotes(file) { false }
        assertEquals(true, later.isReady("de-DE"))
        assertEquals(false, later.isReady("en-US"))
        assertNull(later.isReady("fr-FR"))
        later.note("de-DE", null)
        assertNull(FileModelNotes(file) { false }.isReady("de-DE"))
    }
}
