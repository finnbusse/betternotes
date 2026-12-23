package de.finnbusse.betternotes.feature.settings

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.settings.backup.SecretCipher
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup
import de.finnbusse.betternotes.feature.settings.backup.ServerProblem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections

/** What the settings do with the server backup happens off the main thread: it forces files to disk. */
@RunWith(AndroidJUnit4::class)
class ServerBackupViewModelTest : ServerBackupTestBase() {
    private fun waitUntil(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) {
            assertTrue(what, System.currentTimeMillis() < end)
            Thread.sleep(5)
        }
    }

    @Test
    fun whatTheUserDecidesIsNotWrittenOnTheMainThread() {
        runCatching { androidx.work.WorkManager.initialize(context, androidx.work.Configuration.Builder().setExecutor { it.run() }.build()) }
        repeat(2) { notebook("Heft $it") }
        sync()
        server.files.remove("$root/index.json")
        sync()

        // Every change of the bookkeeping ends with a look at the stored password.
        val onMain = Collections.synchronizedList(ArrayList<Boolean>())
        val cipher = object : SecretCipher {
            private val fake = FakeCipher()
            override fun encrypt(plain: ByteArray) = fake.encrypt(plain)
            override fun decrypt(data: ByteArray): ByteArray? {
                onMain += Looper.getMainLooper().isCurrentThread
                return fake.decrypt(data)
            }
        }
        val backup = ServerBackup(app, cipher, server.client)
        assertEquals(ServerProblem.INDEX_LOST, backup.status.value.problem)
        val vm = ServerBackupViewModel(app, backup)
        onMain.clear()

        vm.resolve()
        waitUntil("the index is to be rebuilt") { backup.status.value.problem == null }
        vm.setWifiOnly(false)
        vm.setEnabled(false)
        waitUntil("switched off") { !backup.status.value.config.enabled }
        assertTrue(onMain.size >= 3)
        assertTrue(onMain.none { it })
        vm.signOut()
        waitUntil("signed out") { !backup.status.value.config.configured }
        assertNull(backup.status.value.lastSuccessAt)
    }
}
