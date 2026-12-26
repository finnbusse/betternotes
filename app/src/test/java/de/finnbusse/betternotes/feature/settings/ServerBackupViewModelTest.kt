package de.finnbusse.betternotes.feature.settings

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.settings.backup.RemoteBackup
import de.finnbusse.betternotes.feature.settings.backup.ReplacedPlan
import de.finnbusse.betternotes.feature.settings.backup.SecretCipher
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup
import de.finnbusse.betternotes.feature.settings.backup.ServerProblem
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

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

    private fun waitOnMain(what: String, condition: () -> Boolean) = waitUntil(what) {
        shadowOf(Looper.getMainLooper()).idle()
        condition()
    }

    private fun ServerBackupViewModel.ready(): RemoteBackup {
        loadRemote()
        waitOnMain("the backup is there") { restore.value is ServerRestoreState.Ready }
        return (restore.value as ServerRestoreState.Ready).remote
    }

    /** The files come in on another thread, which reports once more after "Abbrechen". */
    @Test
    fun whatIsReportedAfterCancellingDoesNotTakeTheListAway() {
        notebook("Physik")
        sync()
        val here = notebook("Chemie")
        val vm = ServerBackupViewModel(app, backup)
        val remote = vm.ready()
        val document = remote.index.documents.single().current.archive
        val reading = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        server.onRequest = {
            if (document in it) {
                reading.countDown()
                cancelled.await(20, TimeUnit.SECONDS)
            }
        }
        vm.restoreAll(remote, ReplacedPlan.KEPT)
        waitOnMain("the notebook is on its way") { reading.count == 0L }
        vm.cancelRestore(remote)
        cancelled.countDown()
        waitOnMain("cleaned up") { !File(context.cacheDir, "server-backup").exists() }
        assertTrue("${vm.restore.value}", vm.restore.value is ServerRestoreState.Ready)
        assertTrue(runBlocking { app.library.getDocument(here) } != null)
    }

    /** The library is about to be replaced and waits for someone who still reads it: that is too late to cancel. */
    @Test
    fun whileTheLibraryIsReplacedThereIsNoCancelling() = runBlocking {
        val physics = notebook("Physik")
        sync()
        val here = notebook("Chemie")
        val vm = ServerBackupViewModel(app, backup)
        val remote = vm.ready()
        app.restoreLock.withLock {
            vm.restoreAll(remote, ReplacedPlan.KEPT)
            waitOnMain("nothing to cancel any more") { (vm.restore.value as? ServerRestoreState.Restoring)?.cancellable == false }
            vm.cancelRestore(remote)
            assertTrue("${vm.restore.value}", vm.restore.value is ServerRestoreState.Restoring)
        }
        waitOnMain("restored") { vm.restore.value is ServerRestoreState.Restored }
        assertTrue(app.library.getDocument(physics) != null)
        assertNull(app.library.getDocument(here))
    }
}
