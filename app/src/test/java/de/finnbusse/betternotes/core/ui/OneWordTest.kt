package de.finnbusse.betternotes.core.ui

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** The app has one word for a notebook, "Heft" and "notebook" (docs/DESIGN.md, Typography). */
class OneWordTest {
    @Test
    fun aNotebookIsCalledOneThingInGerman() = nobodySays("values-de", Regex("Notizheft|Notizbuch|Notizbücher|Dokument", RegexOption.IGNORE_CASE))

    @Test
    fun aNotebookIsCalledOneThingInEnglish() = nobodySays("values", Regex("document", RegexOption.IGNORE_CASE))

    private fun nobodySays(folder: String, other: Regex) {
        val said = File("src/main/res/$folder").listFiles { file -> file.extension == "xml" }!!.flatMap(::texts)
        assertTrue("${said.size} texts", said.size > 500)
        assertEquals(emptyList<String>(), said.filter { (name, text) -> name != ANOTHER_APP && other.containsMatchIn(text.replace(FOLDER, "")) }.map { (name, text) -> "$name: $text" })
    }

    /** The texts of a resource file with their names; those for one and for several share one. */
    private fun texts(file: File): List<Pair<String, String>> {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        return listOf("string", "item").flatMap { tag ->
            val found = document.getElementsByTagName(tag)
            (0 until found.length).map { found.item(it) as Element }
        }.map { element -> element.getAttribute("name").ifEmpty { (element.parentNode as Element).getAttribute("name") } to element.textContent }
    }

    private companion object {
        /** What stands on the screen of GoodNotes. */
        const val ANOTHER_APP = "library_goodnotes_intro"

        /** The folder of Android with the copies. */
        const val FOLDER = "Documents/BetterNotes"
    }
}
