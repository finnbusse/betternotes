package de.finnbusse.betternotes.feature.news

import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.BuildConfig
import de.finnbusse.betternotes.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** What the app says about its versions: complete, in order, in both languages. */
class NewsTest {
    private val running = checkNotNull(Version.of(BuildConfig.VERSION_NAME))

    private fun texts(folder: String): Map<String, String> {
        val strings = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/$folder/strings_news.xml")).getElementsByTagName("string")
        return (0 until strings.length).associate { (strings.item(it) as Element).let { text -> text.getAttribute("name") to text.textContent } }
    }

    private fun versions(vararg numbers: String) = numbers.map { Version.of(it) }

    /** Fails when the version is raised and nothing says what it brings: see `versionName` in `app/build.gradle.kts`. */
    @Test
    fun theVersionThatIsRunningHasAnEntry() = assertNotNull("no entry for $running in News.kt", News.all.find { it.version == running })

    @Test
    fun theNewestComesFirst() {
        News.all.zipWithNext { newer, older ->
            assertTrue("${newer.version} stands before ${older.version}", newer.version > older.version)
            assertTrue("the day of ${newer.version}", newer.day >= older.day)
        }
    }

    @Test
    fun everyEntrySaysSomethingAndHasAnIdOfItsOwn() {
        for (release in News.all) assertTrue("${release.version} is empty", release.features.isNotEmpty() || release.also != null)
        val ids = News.all.flatMap { it.features }.map { it.id }
        assertEquals(ids.toSet().size, ids.size)
    }

    @Test
    fun everyTextIsThereInBothLanguagesAndPlain() {
        val english = texts("values")
        val german = texts("values-de")
        assertEquals(english.keys, german.keys)
        for ((name, text) in english + german.mapKeys { "de/${it.key}" }) {
            assertTrue("$name is empty", text.isNotBlank())
            assertTrue("$name: $text", listOf("!", "entdecke", "spannend", "exciting", "discover").none { it in text.lowercase() })
        }
        // Nothing is left over in the files, and nothing in the list says what belongs elsewhere.
        val used = News.all.flatMap { release -> release.features.flatMap { listOf(it.name, it.line, it.text) } + listOfNotNull(release.also) }
        val names = R.string::class.java.fields.filter { it.name.startsWith("news_") }.associate { it.getInt(null) to it.name }
        assertEquals("a text that is used twice", used.size, used.toSet().size)
        assertTrue(used.all { it in names })
        assertTrue(News.all.flatMap { it.features }.all { names[it.line] == names[it.name] + "_line" && names[it.text] == names[it.name] + "_text" })
    }

    @Test
    fun aVersionThatIsBeingMadeIsNotSeen() {
        assertEquals(versions("1.4.1", "1.4"), News.until(Version(1, 4, 1)).take(2).map { it.version })
        assertEquals(versions("1.5.1", "1.5"), News.until(Version(1, 5, 1)).take(2).map { it.version })
        assertEquals(Version(1, 0), News.until(Version(9, 9)).last().version)
    }

    @Test
    fun afterAnUpdateWholeVersionsAreShownAsLongAsTheyAreFewSteps() {
        fun shown(seen: Version, now: Version) = News.since(seen, now).map { it.version }
        val never = Version(0, 0)
        assertEquals(versions("1.4.2", "1.4"), shown(never, Version(1, 4, 2)))
        assertEquals(5, News.since(never, Version(1, 4, 2)).sumOf { it.features.size })
        assertEquals(emptyList<Version>(), shown(Version(1, 4, 2), Version(1, 4, 2)))
        assertEquals(versions("1.5"), shown(Version(1, 4, 2), Version(1, 5)))
        assertEquals(versions("1.6"), shown(Version(1, 5, 1), Version(1, 6)))
        assertEquals(versions("1.6", "1.5.1"), shown(Version(1, 5), Version(1, 6)))
        // Nothing but repairs is no reason to show anything.
        assertEquals(emptyList<Version>(), shown(Version(1, 4), Version(1, 4, 1)))
        // One version is shown whole, however much it brought, and nothing is left out in between.
        for (release in News.all) {
            val news = News.since(never, release.version)
            val withSomething = News.until(release.version).filter { it.features.isNotEmpty() }
            assertEquals(withSomething.take(news.size), news)
            assertTrue(news.size == 1 || news.sumOf { it.features.size } <= 6)
        }
    }

    /** What one can go through oneself says so in a word of its own on the button. */
    @Test
    fun theWelcomeHasAWay() {
        val ways = News.all.flatMap { it.features }.mapNotNull { feature -> feature.way?.let { feature.id to it.word } }
        assertEquals(listOf("willkommen" to R.string.news_welcome_go), ways)
    }

    @Test
    fun versionsAreReadAndCompared() {
        assertEquals(Version(1, 4), Version.of("1.4.0"))
        assertEquals("the preview", Version(1, 5), Version.of("1.5.0-vorschau"))
        assertEquals("1.4", Version(1, 4).toString())
        assertEquals("1.4.2", Version(1, 4, 2).toString())
        assertTrue(Version(1, 10) > Version(1, 9, 9))
        for (name in listOf("", "1", "1.x", "1.2.3.4", "abc", "-1.5")) assertEquals(null, Version.of(name))
    }

    @Test
    fun theFormFollowsFromTheRoom() {
        for (phone in listOf(360 to 740, 384 to 832, 411 to 914)) assertEquals(NewsForm.SHEET, NewsForm.of(phone.first.dp, phone.second.dp))
        assertEquals("a phone that lies", NewsForm.LYING, NewsForm.of(832.dp, 384.dp))
        assertEquals("the tablet", NewsForm.LYING, NewsForm.of(1707.dp, 971.dp))
        assertEquals("half of it", NewsForm.UPRIGHT, NewsForm.of(853.dp, 971.dp))
        assertEquals("a third of it", NewsForm.SHEET, NewsForm.of(560.dp, 971.dp))
    }
}
