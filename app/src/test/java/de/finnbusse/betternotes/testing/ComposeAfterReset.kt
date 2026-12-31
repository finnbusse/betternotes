package de.finnbusse.betternotes.testing

import androidx.compose.ui.platform.AndroidUiDispatcher
import javax.annotation.Priority
import kotlin.coroutines.ContinuationInterceptor
import org.robolectric.annotation.internal.DoNotInstrument
import org.robolectric.internal.ClassTracker
import org.robolectric.internal.ShadowProvider

/**
 * After every test Robolectric empties the main looper. Compose has one dispatcher on it for the whole process: it posts
 * one message for all that waits there, and no other until that one has come. A test that ends in the middle of an
 * animation has it posted when the activity is closed already, because the animation is ended then and writes that to its
 * state. The message was thrown away, and Compose waited for it in all the tests that came after in the same process: what
 * the app wrote beside Compose was told to nobody any more, and a bar did not come back. On a device nobody empties the
 * looper.
 *
 * So what waits there is done here, once the looper is empty. Robolectric finds this class by its name in
 * `META-INF/services`; it shadows nothing.
 */
@DoNotInstrument // it is made before anything can be shadowed
@Priority(-1) // after Robolectric's own, which empties the looper
class ComposeAfterReset : ShadowProvider {
    override fun reset(classes: ClassTracker) {
        // only where something was composed: nothing of Compose is loaded for the other tests
        if (!classes.isClassLoaded("androidx.compose.ui.platform.GlobalSnapshotManager")) return
        val dispatcher = AndroidUiDispatcher.Main[ContinuationInterceptor]
        val message = AndroidUiDispatcher::class.java.getDeclaredField("dispatchCallback").apply { isAccessible = true }.get(dispatcher)
        (message as Runnable).run()
    }

    override fun getProvidedPackageNames() = emptyArray<String>()
    override fun getShadows() = emptyList<Map.Entry<String, String>>()
}
