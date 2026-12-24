package de.finnbusse.betternotes.testing

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Tests with Compose use the rules of `androidx.compose.ui.test.(junit4.)v2`: coroutines of the
 * composition go on on the main thread, as in the app. With the older rules of the same names they
 * go on on whatever thread woke them, for example the database's, and the canvas is then touched
 * from two threads.
 */
@RunWith(AndroidJUnit4::class)
class ComposeRuleTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun coroutinesOfTheCompositionStayOnTheMainThread() {
        val after = java.util.Collections.synchronizedList(ArrayList<Boolean>())
        suspend fun away() {
            withContext(Dispatchers.IO) { Thread.sleep(20) }
            after += Looper.myLooper() == Looper.getMainLooper()
        }
        compose.setContent {
            val scope = rememberCoroutineScope()
            LaunchedEffect(Unit) { away() }
            Text("Los", Modifier.clickable { scope.launch { away() } })
        }
        compose.onNodeWithText("Los").performClick()
        compose.waitUntil(5_000) { after.size == 2 }
        assertTrue("$after", after.all { it })
    }
}
