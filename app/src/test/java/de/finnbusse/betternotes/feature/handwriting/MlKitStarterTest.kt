package de.finnbusse.betternotes.feature.handwriting

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.mlkit.common.model.RemoteModelManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** ML Kit itself, as far as it goes without Play services: started for a reason and not before. */
@RunWith(AndroidJUnit4::class)
class MlKitStarterTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun theAppStartsWithoutMlKitAndTheFirstUseStartsIt() {
        val providers = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PROVIDERS).providers.orEmpty()
        assertEquals(emptyList<String>(), providers.map { it.name }.filter { "mlkit" in it })
        assertFalse(MlKitStarter.started)

        // The settings show the list of languages without starting it.
        val backend = MlKitInkBackend(context)
        assertEquals(emptyList<HwrLanguage>(), HandwritingRecognizer.CURATED_LANGUAGES.filterNot { backend.isSupported(it.tag) })
        assertFalse(backend.isSupported("tlh"))
        assertFalse(MlKitStarter.started)

        repeat(2) { MlKitStarter.ensure(context) }
        assertTrue(MlKitStarter.started)
        assertNotNull(RemoteModelManager.getInstance())
    }
}
