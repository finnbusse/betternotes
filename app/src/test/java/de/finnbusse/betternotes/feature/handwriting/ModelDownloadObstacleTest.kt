package de.finnbusse.betternotes.feature.handwriting

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities

/** What stands in the way of the model is said at once; ML Kit alone would wait for a network without an end. */
@RunWith(AndroidJUnit4::class)
class ModelDownloadObstacleTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    private fun problemOf(backend: MlKitInkBackend): HwrModelProblem {
        val failure = assertThrows(ModelDownloadException::class.java) { runBlocking { withTimeout(5_000) { backend.downloadModel("de-DE") } } }
        assertNull("ML Kit was asked", failure.cause)
        return failure.problem
    }

    @Test
    fun withoutANetworkItSaysSo() {
        shadowOf(connectivity).setDefaultNetworkActive(false)
        assertEquals(HwrModelProblem.OFFLINE, problemOf(MlKitInkBackend(context)))
    }

    @Test
    fun withoutRoomItSaysSo() {
        val online = ShadowNetworkCapabilities.newInstance()
        shadowOf(online).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(connectivity).setNetworkCapabilities(connectivity.activeNetwork, online)
        assertEquals(HwrModelProblem.STORAGE, problemOf(MlKitInkBackend(context, freeBytes = { 10_000_000L })))
    }
}
