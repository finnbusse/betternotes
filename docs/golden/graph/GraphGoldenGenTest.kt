package de.finnbusse.betternotes.feature.editor.graph

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.testing.Devices
import java.io.File
import kotlin.math.abs
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Writes `page.bnp` for GraphOlderAppTest into `app/build/golden/graph`.
 *
 * To make the files again: copy this file beside that test and run it; take the engine of 1.2.3 out of
 * the repository (`git archive b83a104 engine | tar -x -C <folder>`), put `again.rs` into its `crates/bn-core/examples`,
 * run `cargo run --release -p bn-core --example again -- page.bnp <folder>`, and copy what it writes.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class GraphGoldenGenTest : KnobPage() {
    @Test
    fun write() {
        // f(x) = a·x² − 2 has a cross on its low point; with a = −1 there is none, and the ink says so
        val low = "mark ff1b4fd8 1.1 0; a*x^(2)-2\nmark ff1b4fd8 1.1 1; a*x^(2)-2\n"
        open(spec = spec().replace("name ff1b4fd8", low + "name ff1b4fd8"))
        take(ticks = -2.5f)
        h.lift()
        rest()
        check(abs(value() + 1f) < 0.01f && "keep t1@0" in text()) { text() }
        File("build/golden/graph/page.bnp").apply { parentFile!!.mkdirs() }.writeBytes(bytes())
    }
}
