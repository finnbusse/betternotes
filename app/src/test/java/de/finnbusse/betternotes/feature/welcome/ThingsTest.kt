package de.finnbusse.betternotes.feature.welcome

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.core.app.ApplicationProvider
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.feature.news.FilmStrips
import de.finnbusse.betternotes.feature.news.stage.Painter
import de.finnbusse.betternotes.feature.news.stage.Writing
import de.finnbusse.betternotes.feature.welcome.lander.Thing
import de.finnbusse.betternotes.feature.welcome.lander.Things
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What floats out of the drop on the opening. */
@RunWith(RobolectricTestRunner::class)
class ThingsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun inLanguage(tag: String): Context =
        context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) })

    @Test fun `the hand can write every word on them`() {
        val words = listOf(
            R.string.welcome_thing_aha, R.string.welcome_thing_wow, R.string.welcome_thing_formula, R.string.welcome_thing_grade,
            R.string.welcome_thing_note, R.string.welcome_thing_hello, R.string.subject_ideas, R.string.subject_maths,
        )
        for (tag in listOf("de", "en")) for (id in words) inLanguage(tag).getString(id).let { assertTrue("$tag: $it", Writing.knows(it)) }
    }

    @Test fun `each one is whole within its size, in every language and theme`() {
        warmUpNativeGraphics()
        assertEquals("no name twice", Things.all.size, Things.all.map { it.name }.toSet().size)
        for (tag in listOf("de", "en")) for (dark in listOf(false, true)) for (thing in Things.all) {
            val picture = paint(thing, inLanguage(tag), dark)
            val alpha = IntArray(picture.width * picture.height).also { picture.getPixels(it, 0, picture.width, 0, 0, picture.width, picture.height) }
            val seen = alpha.count { it ushr 24 > 40 }
            assertTrue("$tag ${thing.name}: there is something", seen > 200)
            for (i in alpha.indices) {
                val x = i % picture.width
                val y = i / picture.width
                val atEdge = x == 0 || y == 0 || x == picture.width - 1 || y == picture.height - 1
                assertTrue("$tag ${thing.name} is cut off at $x, $y", !atEdge || alpha[i] ushr 24 < 40)
            }
        }
    }

    private fun paint(thing: Thing, context: Context, dark: Boolean): Bitmap {
        val scale = 1.5f
        val picture = Bitmap.createBitmap((thing.width * scale).toInt(), (thing.height * scale).toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(picture)
        canvas.translate(picture.width / 2f, picture.height / 2f)
        canvas.scale(scale, scale)
        thing.paint(Painter(canvas, if (dark) FilmStrips.dark else FilmStrips.light, context))
        return picture
    }
}
