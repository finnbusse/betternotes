package de.finnbusse.betternotes.core.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Node
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class DrawableFilesTest {
    /** An attribute behind the closing bracket is only text: the file is built and drawn, and the attribute does nothing. */
    @Test
    fun noDrawableHasTextBetweenItsElements() {
        val files = File("src/main/res").listFiles { dir -> dir.name.startsWith("drawable") }.orEmpty()
            .flatMap { it.listFiles { file -> file.extension == "xml" }.orEmpty().toList() }
        assertTrue("found only ${files.size} files", files.size > 100)
        val builder = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        assertEquals(emptyList<String>(), files.filter { textIn(builder.parse(it)).isNotBlank() }.map { it.name })
    }

    private fun textIn(node: Node): String = if (node.nodeType == Node.TEXT_NODE) {
        node.nodeValue
    } else {
        (0 until node.childNodes.length).joinToString("") { textIn(node.childNodes.item(it)) }
    }
}
