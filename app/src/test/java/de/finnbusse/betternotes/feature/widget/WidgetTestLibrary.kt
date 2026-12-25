package de.finnbusse.betternotes.feature.widget

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.NewPage
import de.finnbusse.betternotes.core.data.PdfBackground
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.testing.Backdrops
import de.finnbusse.betternotes.testing.HandLettering
import de.finnbusse.betternotes.testing.RealInk
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.runBlocking

/** The notebooks of a pupil with pages written by hand, for the widgets. Titles by constant, ids by title. */
internal class WidgetTestLibrary(private val app: AppContainer) {
    val ids = LinkedHashMap<String, String>()
    val folders = LinkedHashMap<String, String>()

    fun id(title: String): String = ids.getValue(title)

    /** Creates a notebook that was opened [openedAgo] minutes ago and left at page [last] (from 0), which [ink] writes on. */
    fun add(
        title: String,
        openedAgo: Long?,
        type: DocumentType = DocumentType.NOTEBOOK,
        pages: Int = 1,
        last: Int = 0,
        cover: Int = 9,
        pinned: Boolean = false,
        template: PaperTemplate = PaperTemplate.GRID,
        paper: Int = PaperColors.WHITE,
        folder: String? = null,
        spec: PageSpec = PageSpec(595f, 842f, template, paper),
        pdf: String = "skript.pdf",
        ink: ((Pen) -> Unit)? = null,
    ): String = runBlocking {
        val doc = app.library.createDocument(type, title, folder?.let(folders::getValue), spec, cover)
        if (type == DocumentType.PDF) {
            app.pages.addPages(doc.id, 0, List(pages) { NewPage(spec, PdfBackground(pdf, it)) })
        } else {
            repeat(pages - 1) { app.pages.addPage(doc.id) }
        }
        val all = app.pages.getPages(doc.id)
        if (ink != null) for (page in setOf(all.first(), all[last])) RealInk.fill(app, doc.id, page.id) { ink(Pen(it)) }
        app.library.updateDocument(
            app.library.getDocument(doc.id)!!.copy(
                lastOpenedAt = openedAgo?.let { NOW - it * 60_000 },
                modifiedAt = NOW - (openedAgo ?: 9_000) * 60_000,
                favorite = pinned,
                lastPageIndex = last,
            ),
        )
        ids[title] = doc.id
        doc.id
    }

    /** Writes on the page [page] of [docId] as if by hand, saved like in the editor. */
    fun write(docId: String, page: Int, ink: (Pen) -> Unit) = runBlocking {
        RealInk.fill(app, docId, app.pages.getPages(docId)[page].id) { ink(Pen(it)) }
    }

    /** [docId] was opened [ago] minutes ago. */
    fun open(docId: String, ago: Long) = runBlocking { app.library.updateDocument(app.library.getDocument(docId)!!.copy(lastOpenedAt = NOW - ago * 60_000)) }

    fun folder(name: String, color: Int = 3) = runBlocking { folders[name] = app.library.createFolder(name, colorIndex = color).id }

    /** The whole library, as in the pictures. */
    fun seed() {
        runBlocking { app.settings.update { it.copy(dynamicColor = false, accent = AccentColor.INK) } }
        Backdrops.fakePdf(app, Backdrops.FakePdf { _, _, canvas -> Backdrops.printedPage(canvas, bar = true) })
        folder("Physik", 4)
        add(ANALYSIS, 5, pages = 24, last = 11, cover = 6, pinned = true, ink = ::integrals)
        add(BIOLOGY, 40, pages = 12, last = 4, cover = 3, template = PaperTemplate.DOTTED, ink = ::cells)
        add(IDEAS, 90, DocumentType.WHITEBOARD, pinned = true, cover = 1, template = PaperTemplate.DOTTED, ink = ::mindMap)
        add(PHYSICS, 200, pages = 18, last = 17, cover = 4, folder = "Physik", ink = ::freeFall)
        add(STARS, 400, pages = 6, last = 2, cover = 1, paper = PaperColors.INK, template = PaperTemplate.BLANK, ink = ::stars)
        add(SCRIPT, 900, DocumentType.PDF, pages = 86, last = 31, cover = 5, folder = "Physik")
        add(FORMULAS, 1600, pages = 6, cover = 0, pinned = true, paper = PaperColors.IVORY, template = PaperTemplate.RULED, ink = ::integrals)
        add(SHOPPING, 2000, template = PaperTemplate.RULED, ink = ::shopping)
        add(DIARY, 3000, pages = 31, last = 30, cover = 8, paper = PaperColors.SAND, template = PaperTemplate.RULED, ink = ::diary)
        add("Deutsch: Woyzeck", 4000, pages = 9, last = 3, cover = 2, template = PaperTemplate.RULED_MARGIN, ink = ::woyzeck)
        add("Englisch", 5000, pages = 14, last = 8, cover = 7, template = PaperTemplate.RULED_MARGIN, ink = ::vocabulary)
        add(LONG, 5500, pages = 120, last = 101, cover = 2, ink = ::plates)
        add("Chemie LK", 6000, pages = 21, last = 20, cover = 4, ink = ::benzene)
    }

    /** A PDF of slides, light ones or [dark] ones, with a title from edge to edge. */
    fun addSlides(title: String, ago: Long, dark: Boolean = false): String {
        Backdrops.fakePdf(app, Backdrops.FakePdf { asset, _, canvas -> if (asset == "skript.pdf") Backdrops.printedPage(canvas, bar = true) else slide(canvas, dark = asset == "dunkel.pdf") })
        val spec = PageSpec(842f, 474f, PaperTemplate.BLANK, PaperColors.WHITE)
        return add(title, ago, DocumentType.PDF, pages = 30, last = 11, cover = 5, spec = spec, pdf = if (dark) "dunkel.pdf" else "hell.pdf")
    }

    class Pen(private val page: Long) {
        fun write(text: String, x: Float, y: Float, size: Float = 11f, color: Int = INK, width: Float = 1.5f, brush: Int = NativeEngine.BRUSH_FOUNTAIN, slope: Float = 0f) {
            for (s in HandLettering.strokes(text, x, y, size, slope)) stroke(s.xs, s.ys, s.ps, color, width, brush)
        }

        fun curve(color: Int, width: Float, brush: Int = NativeEngine.BRUSH_FOUNTAIN, steps: Int = 80, at: (Float) -> Pair<Float, Float>) {
            val points = List(steps + 1) { at(it / steps.toFloat()) }
            stroke(FloatArray(points.size) { points[it].first }, FloatArray(points.size) { points[it].second }, FloatArray(points.size) { 0.55f }, color, width, brush)
        }

        fun line(x0: Float, y0: Float, x1: Float, y1: Float, color: Int = INK, width: Float = 1.3f, brush: Int = NativeEngine.BRUSH_BALLPOINT) =
            curve(color, width, brush, 24) { t -> x0 + (x1 - x0) * t to y0 + (y1 - y0) * t + 0.7f * sin(t * 9f + x0) }

        fun arrow(x0: Float, y0: Float, x1: Float, y1: Float, color: Int = INK, width: Float = 1.3f) {
            line(x0, y0, x1, y1, color, width)
            val angle = kotlin.math.atan2(y1 - y0, x1 - x0)
            for (side in listOf(2.6f, -2.6f)) line(x1 + 11f * cos(angle + side), y1 + 11f * sin(angle + side), x1, y1, color, width)
        }

        fun oval(cx: Float, cy: Float, rx: Float, ry: Float, color: Int = INK, width: Float = 1.5f) =
            curve(color, width) { t -> cx + rx * (1f + 0.02f * sin(t * 13f)) * cos(t * 6.45f - 1.4f) to cy + ry * sin(t * 6.45f - 1.4f) }

        fun mark(x0: Float, y: Float, x1: Float, color: Int = 0xFFFFE14D.toInt()) = line(x0, y, x1, y, color, 17f, NativeEngine.BRUSH_HIGHLIGHTER)

        private fun stroke(xs: FloatArray, ys: FloatArray, ps: FloatArray, color: Int, width: Float, brush: Int) {
            val n = xs.size
            val points = FloatArray(n * 5) { k ->
                val i = k / 5
                when (k % 5) { 0 -> xs[i]; 1 -> ys[i]; 2 -> ps[i]; 3 -> 0f; else -> i * 6f }
            }
            val s = NativeEngine.strokeBegin(page, brush, color, width, 1f, 0, NOW)
            NativeEngine.strokeAdd(s, points, n, null, 0)
            NativeEngine.strokeEnd(s, FloatArray(4))
        }
    }

    companion object {
        const val ANALYSIS = "Analysis II"
        const val BIOLOGY = "Biologie LK"
        const val IDEAS = "Ideen fürs Abibuch"
        const val PHYSICS = "Physik: Mechanik"
        const val STARS = "Sternbilder"
        const val SCRIPT = "Skript Optik"
        const val FORMULAS = "Formelsammlung"
        const val SHOPPING = "Einkaufsliste"
        const val DIARY = "Tagebuch"
        const val LONG = "Erdkunde: Plattentektonik und Vulkane"
        const val WORD = "Geschichtsklausurvorbereitung"
        const val SLIDES = "Informatik Folien"
        const val DARK_SLIDES = "Keynote Biologie"

        const val NOW = 1_796_066_400_000L

        private const val INK = 0xFF1B2A4A.toInt()
        private const val BLACK = 0xFF1C1B19.toInt()
        private const val RED = 0xFFC8402F.toInt()
        private const val BLUE = 0xFF2458C5.toInt()
        private const val GREEN = 0xFF2C7F56.toInt()

        /** A slide of a lecture, a light one or a [dark] one, with a title from edge to edge. */
        fun slide(canvas: Canvas, dark: Boolean) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            canvas.drawColor(if (dark) 0xFF14233F.toInt() else Color.WHITE)
            paint.color = if (dark) Color.WHITE else 0xFF14233F.toInt()
            paint.isFakeBoldText = true
            paint.textSize = 34f
            canvas.drawText("Sortieren: Quicksort und Mergesort", 36f, 76f, paint)
            paint.isFakeBoldText = false
            paint.textSize = 22f
            listOf("Pivot wählen, links kleiner, rechts größer", "Beide Hälften einzeln sortieren", "Im Mittel n log n Vergleiche").forEachIndexed { i, line -> canvas.drawText("\u2022 $line", 36f, 156f + i * 46f, paint) }
            listOf(60f, 130f, 90f, 200f, 40f, 170f, 110f, 150f).forEachIndexed { i, height ->
                paint.color = if (i == 3) 0xFFCC4A35.toInt() else 0xFF5C6EE0.toInt()
                canvas.drawRect(536f + i * 34f, 410f - height, 562f + i * 34f, 410f, paint)
            }
        }

        fun integrals(p: Pen) {
            p.mark(52f, 62f, 178f)
            p.write("Integrale", 54f, 70f, 16f, INK, 2f)
            p.write("Die Stammfunktion F von f:", 54f, 118f, 10.5f)
            p.write("f = 3x", 78f, 156f, 13f, BLUE, 1.7f)
            p.write("2", 142f, 141f, 6.5f, BLUE, 1.4f)
            p.write("+ 4x", 158f, 156f, 13f, BLUE, 1.7f)
            p.write("F = x", 292f, 156f, 13f, RED, 1.7f)
            p.write("3", 345f, 141f, 6.5f, RED, 1.4f)
            p.write("+ 2x", 362f, 156f, 13f, RED, 1.7f)
            p.write("2", 411f, 141f, 6.5f, RED, 1.4f)
            // the area under a curve
            p.arrow(86f, 398f, 330f, 398f)
            p.arrow(104f, 414f, 104f, 214f)
            for (i in 0..13) {
                val x = 138f + i * 11f
                p.line(x, 396f, x + 4f, 398f - height(x) + 4f, 0xFF7FA3E8.toInt(), 1f)
            }
            p.curve(BLUE, 2.1f) { t -> (112f + 200f * t).let { it to 398f - height(it) } }
            p.line(138f, 398f, 138f, 398f - height(138f), RED, 1.4f)
            p.line(284f, 398f, 284f, 398f - height(284f), RED, 1.4f)
            p.write("a", 134f, 418f, 9f, RED)
            p.write("b", 280f, 418f, 9f, RED)
            p.write("f", 318f, 236f, 11f, BLUE)
            p.write("Obere Grenze", 366f, 256f, 10f)
            p.write("minus", 366f, 284f, 10f)
            p.write("untere Grenze", 366f, 312f, 10f)
            p.line(364f, 324f, 492f, 322f, RED, 1.6f)
            p.write("F von b - F von a", 366f, 350f, 10f, INK)
            p.write("Aufgabe 3: gesucht ist der Inhalt", 54f, 470f, 10.5f)
            p.write("zwischen Parabel und Gerade.", 54f, 500f, 10.5f)
            p.write("Schnittstellen: x = 1 und x = 4", 54f, 540f, 10.5f, BLUE)
            p.write("A = 4 + 2 + 3 = ", 78f, 584f, 12f)
            p.write("Merke: unter der Achse negativ!", 54f, 640f, 10.5f, RED, 1.6f)
            p.write("Hausaufgabe bis Montag", 54f, 700f, 10.5f)
        }

        private fun height(x: Float): Float = ((x - 112f) / 200f).let { 46f + 190f * it - 118f * it * it + 14f * sin(it * 7f) }

        fun cells(p: Pen) {
            p.write("Mitose", 54f, 70f, 16f, GREEN, 2f)
            p.line(54f, 82f, 128f, 80f, GREEN, 1.6f)
            p.write("Erst teilt sich der Kern, dann alles andere.", 54f, 116f, 10.5f)
            val phases = listOf("Prophase", "Metaphase", "Anaphase", "Telophase")
            phases.forEachIndexed { i, name ->
                val cx = 150f + (i % 2) * 270f
                val cy = 220f + (i / 2) * 210f
                if (i < 3) p.oval(cx, cy, 78f, 58f, BLACK) else {
                    p.oval(cx - 40f, cy, 46f, 46f, BLACK)
                    p.oval(cx + 42f, cy, 46f, 46f, BLACK)
                }
                for (k in 0 until 5) {
                    val x = when (i) { 0 -> cx - 32f + k * 15f; 1 -> cx + (k % 2) * 7f - 4f; 2 -> cx + (if (k % 2 == 0) -34f else 30f); else -> cx + (if (k % 2 == 0) -44f else 40f) }
                    val y = when (i) { 0 -> cy - 18f + (k * 17f) % 34f; else -> cy - 28f + k * 13f }
                    p.curve(if (k % 2 == 0) RED else BLUE, 2.4f, steps = 16) { t -> x + 6f * sin(t * 5f) to y + 13f * t }
                }
                if (i in 1..2) for (k in 0..2) p.curve(0xFF8A9A90.toInt(), 0.9f, NativeEngine.BRUSH_BALLPOINT) { t -> cx - 74f + 148f * t to cy + (k - 1) * 40f * sin(t * 3.14f) }
                p.write(name, cx - 40f, cy + 86f, 10f)
            }
            p.mark(54f, 565f, 330f, 0xFFB8E6C1.toInt())
            p.write("Am Ende: zwei gleiche Kerne", 54f, 570f, 10.5f, BLACK)
            p.write("Interphase dauert am meisten Stunden", 54f, 606f, 10.5f)
        }

        fun freeFall(p: Pen) {
            p.write("Freier Fall", 54f, 70f, 16f, INK, 2f)
            p.write("Alle Dinge fallen gleich schnell, wenn", 54f, 112f, 10.5f)
            p.write("die Luft fehlt.", 54f, 138f, 10.5f)
            p.arrow(450f, 160f, 450f, 440f)
            p.write("s", 462f, 436f, 11f)
            for (i in 0..4) p.oval(410f, 172f + 14f * i * i, 9f, 9f, RED, 1.8f)
            p.mark(76f, 196f, 190f)
            p.write("s = ", 78f, 200f, 14f, BLUE, 1.8f)
            p.write("1", 122f, 190f, 8f, BLUE)
            p.line(118f, 194f, 134f, 194f, BLUE)
            p.write("2", 121f, 210f, 8f, BLUE)
            p.write("g t", 142f, 200f, 14f, BLUE, 1.8f)
            p.write("2", 178f, 184f, 7f, BLUE)
            p.write("t in Sekunden, s in Metern", 54f, 258f, 10.5f)
            p.arrow(80f, 420f, 300f, 420f)
            p.arrow(92f, 432f, 92f, 292f)
            p.curve(BLUE, 2f) { t -> 92f + 186f * t to 420f - 112f * t * t }
            p.write("t", 304f, 424f, 10f)
            p.write("Messung am Fallturm: 3 mal", 54f, 486f, 10.5f)
            p.write("Mittelwert bilden, dann g bestimmen", 54f, 516f, 10.5f)
        }

        fun stars(p: Pen) {
            val light = 0xFFF4EFE2.toInt()
            val gold = 0xFFF2C14E.toInt()
            p.write("Orion", 54f, 70f, 16f, light, 2f)
            val stars = listOf(170f to 150f, 330f to 170f, 214f to 290f, 250f to 282f, 286f to 272f, 180f to 420f, 344f to 400f, 262f to 110f)
            for ((a, b) in listOf(0 to 2, 1 to 4, 2 to 3, 3 to 4, 2 to 5, 4 to 6, 0 to 7, 7 to 1, 0 to 1, 5 to 6)) p.line(stars[a].first, stars[a].second, stars[b].first, stars[b].second, 0xFF7E8BB0.toInt(), 1f)
            stars.forEachIndexed { i, (x, y) -> for (r in 1..3) p.oval(x, y, r * (if (i < 2 || i > 4) 1.6f else 1.2f), r * 1.5f, gold, 2.4f) }
            p.write("Beteigeuze", 60f, 142f, 9f, light)
            p.write("Bellatrix", 350f, 168f, 9f, light)
            p.write("Saiph", 118f, 438f, 9f, light)
            p.write("Im Winter abends im Osten,", 54f, 500f, 10.5f, light)
            p.write("drei helle Sterne in einer Linie", 54f, 530f, 10.5f, light)
        }

        fun shopping(p: Pen) {
            listOf("Milch", "Brot", "Tomaten", "Haferflocken", "Kaffee").forEachIndexed { i, item ->
                p.oval(66f, 72f + i * 34f, 7f, 7f, BLACK)
                p.write(item, 88f, 78f + i * 34f, 12f, BLACK)
            }
            p.line(84f, 108f, 134f, 106f, RED)
        }

        fun diary(p: Pen) {
            p.write("Montag", 70f, 74f, 14f, INK, 1.8f)
            listOf(
                "Heute war der erste warme Tag. Wir", "sassen lange am Fluss und haben", "geredet, bis es dunkel wurde. Lena will",
                "im Sommer nach Schweden, mit dem", "Bus und ohne Plan. Ich bin dabei.", "", "Morgen: Buch abgeben, Oma anrufen",
                "und endlich das Fahrrad flicken.",
            ).forEachIndexed { i, text -> p.write(text, 70f, 117f + i * 25.5f, 9.5f) }
        }

        fun woyzeck(p: Pen) {
            p.write("Szene 1: Der Hauptmann", 96f, 74f, 13f, INK, 1.8f)
            listOf(
                "Woyzeck rasiert den Hauptmann.", "Er sagt fast nur: Ist gut, Herr", "Hauptmann. Dann der Bruch:", "Tugend muss man sich erst leisten",
                "wollen, wer arm ist, hat keine Wahl.",
            ).forEachIndexed { i, text -> p.write(text, 96f, 117f + i * 25.5f, 9.5f) }
            p.mark(96f, 291f, 350f)
            p.write("Frage: Wer ist hier der Dumme", 96f, 296f, 9.5f, RED, 1.6f)
            p.write("Sprache: Dialekt gegen Phrasen", 96f, 346f, 9.5f)
        }

        fun plates(p: Pen) {
            p.write("Plattengrenzen", 54f, 70f, 16f, 0xFF7A4A1E.toInt(), 2f)
            p.write("Der Meeresboden schiebt sich unter", 54f, 116f, 10.5f)
            p.write("den Kontinent und schmilzt.", 54f, 142f, 10.5f)
            p.curve(BLUE, 1.8f) { t -> 60f + 190f * t to 236f + 3f * sin(t * 24f) }
            p.curve(BLACK, 2f) { t -> 60f + 250f * t to 262f + 110f * t * t }
            p.curve(BLACK, 2f) { t -> 60f + 230f * t to 296f + 120f * t * t }
            p.curve(BLACK, 2f) { t -> 250f + 70f * t to 240f - 74f * t }
            p.curve(BLACK, 2f) { t -> 336f + 80f * t to 166f + 74f * t }
            p.curve(BLACK, 2f) { t -> 416f + 120f * t to 240f + 4f * sin(t * 12f) }
            for (i in 0..2) p.curve(RED, 2f, steps = 30) { t -> 320f + 8f * i + (i - 1) * 26f * t to 164f - 44f * t + 30f * t * t * (if (i == 1) 0f else 1f) }
            p.curve(RED, 2.2f) { t -> 328f + 5f * sin(t * 16f) to 360f - 190f * t }
            p.arrow(90f, 252f, 160f, 262f, BLUE, 1.6f)
            p.write("Magma", 346f, 340f, 10f, RED)
            p.write("Ozean", 112f, 222f, 10f, BLUE)
            p.write("Hier entstehen die meisten Feuerberge", 54f, 452f, 10.5f)
        }

        fun benzene(p: Pen) {
            p.write("Benzol", 54f, 70f, 16f, 0xFF8B4A9E.toInt(), 2f)
            p.write("Ein Kreis aus Kohlenstoff, die Elektronen", 54f, 114f, 10.5f)
            p.write("sind auf alle verteilt.", 54f, 140f, 10.5f)
            fun corner(cx: Float, i: Int, r: Float) = cx + r * cos(i * 1.0472f + 0.5236f) to 260f + r * sin(i * 1.0472f + 0.5236f)
            for (cx in listOf(160f, 390f)) for (i in 0..5) {
                val (x0, y0) = corner(cx, i, 62f)
                val (x1, y1) = corner(cx, i + 1, 62f)
                p.line(x0, y0, x1, y1, BLACK, 2f)
                if (cx < 200f && i % 2 == 0) {
                    val (x2, y2) = corner(cx, i, 50f)
                    val (x3, y3) = corner(cx, i + 1, 50f)
                    p.line(x2, y2, x3, y3, BLACK, 1.8f)
                }
            }
            p.oval(390f, 260f, 34f, 34f, RED, 2f)
            p.arrow(246f, 254f, 304f, 254f, BLUE, 1.8f)
            p.arrow(304f, 266f, 246f, 266f, BLUE, 1.8f)
            p.write("Mesomerie", 236f, 236f, 9.5f, BLUE)
            p.write("Alle Bindungen sind gleich lang.", 54f, 380f, 10.5f)
            p.write("Deshalb: kaum Addition!", 54f, 412f, 10.5f, RED, 1.6f)
        }

        fun vocabulary(p: Pen) {
            p.write("Words: weather", 96f, 74f, 14f, BLUE, 1.8f)
            listOf("drizzle" to "nieseln", "hail" to "Hagel", "gale" to "Sturm", "thunder" to "Donner", "frost" to "Frost", "mild" to "mild", "sleet" to "Schnee mit Wasser").forEachIndexed { i, (a, b) ->
                p.write(a, 96f, 117f + i * 25.5f, 10f)
                p.write("- $b", 220f, 117f + i * 25.5f, 10f, 0xFF5F5C56.toInt())
            }
        }

        fun mindMap(p: Pen) {
            p.oval(0f, 0f, 92f, 40f, BLACK, 2f)
            p.write("Abibuch", -48f, 6f, 14f, BLACK, 2f)
            val around = listOf(Triple(-230f, -120f, "Fotos"), Triple(210f, -130f, "Motto"), Triple(-240f, 90f, "Interviews"), Triple(220f, 100f, "Druckerei"), Triple(0f, 170f, "Geld"))
            val colors = listOf(RED, BLUE, GREEN, 0xFF8B4A9E.toInt(), 0xFFB7860B.toInt())
            around.forEachIndexed { i, (x, y, text) ->
                p.arrow(x * 0.42f, y * 0.36f, x * 0.72f, y * 0.76f, colors[i], 1.6f)
                p.oval(x, y, 70f, 30f, colors[i], 1.8f)
                p.write(text, x - HandLettering.width(text, 11f) / 2, y + 5f, 11f, BLACK, 1.6f)
            }
            p.write("bis Mai fertig!", 60f, 230f, 11f, RED, 1.6f)
        }
    }
}
