package de.finnbusse.betternotes.feature.editor.render

import android.text.SpannableStringBuilder
import android.text.Spanned
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.TextFlow
import de.finnbusse.betternotes.core.model.TextPayload
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Paragraph formatting on spans that grew over several paragraphs, and the fixed line pitch of page text. */
@RunWith(AndroidJUnit4::class)
class RichTextParagraphTest {
    private fun listed(sb: Spanned): List<Int> = sb.toString().split('\n').let { paras ->
        var at = 0
        paras.map { p ->
            val n = sb.getSpans(at, at + p.length, ListMarkerSpan::class.java).count { sb.getSpanStart(it) <= at && sb.getSpanEnd(it) >= at + p.length }
            at += p.length + 1
            n
        }
    }

    @Test
    fun turningTheListOffForOneParagraphKeepsItsNeighbours() {
        // Enter at the end of a list item extends its span over the new paragraphs
        val sb = SpannableStringBuilder("one\ntwo\nthree\n")
        sb.setSpan(ListMarkerSpan(2, 1, 12f), 0, sb.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        RichText.applyParagraph(sb, sb.length, sb.length, null, 0, 12f)
        assertEquals(listOf(1, 1, 1, 0), listed(sb))
        RichText.applyParagraph(sb, 4, 4, null, 0, 12f)
        assertEquals(listOf(1, 0, 1, 0), listed(sb))
    }

    @Test
    fun pageTextLinesKeepThePitch() {
        val p = TextPayload(
            text = (1..12).joinToString("\n") { "Line $it with some words" },
            fontSize = 14f,
            flow = TextFlow(story = "s", pitch = 25.5f),
        )
        val layout = RichText.layout(RichText.toSpannable(p), p, 400f)
        for (i in 0 until layout.lineCount) {
            assertEquals("line $i", Math.round((i + 1) * 25.5f), layout.getLineBottom(i))
        }
    }
}
