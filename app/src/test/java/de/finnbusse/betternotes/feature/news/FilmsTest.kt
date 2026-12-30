package de.finnbusse.betternotes.feature.news

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.feature.news.stage.Writing
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The films about new features, moment by moment. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w384dp-h832dp-port-xhdpi")
class FilmsTest {
    /** Every film in five moments: its beginning, its best one, and the way between. */
    @Test
    fun strips() {
        for (id in Scenes.ids) {
            val scene = Scenes.of(id)!!
            FilmStrips.strip("film_$id", scene, listOf(0f, .15f, .3f, .5f, .75f, 1f).map { it * scene.seconds }.plus(scene.still).sorted().take(6))
        }
    }

    @Test
    fun aFeatureWithoutAFilmHasItsIcon() {
        FilmStrips.strip("film_sign", Scenes.sign(R.drawable.ms_shapes), listOf(0f, 4f, 7.5f))
    }

    /** What stands on the pages is written with letters the hand has, in both languages. */
    @Test
    fun theHandKnowsAllItWrites() {
        for (language in listOf("de", "en")) {
            RuntimeEnvironment.setQualifiers("+$language")
            val context = ApplicationProvider.getApplicationContext<Context>()
            for (field in R.string::class.java.fields.filter { it.name.startsWith("film_") }) {
                val text = context.getString(field.getInt(null))
                assertTrue("${field.name} in $language: $text", Writing.knows(text))
            }
        }
    }
}
