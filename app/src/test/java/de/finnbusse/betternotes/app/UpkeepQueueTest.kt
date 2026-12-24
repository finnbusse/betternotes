package de.finnbusse.betternotes.app

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.impl.WorkManagerImpl
import de.finnbusse.betternotes.feature.settings.backup.ServerBackupWorker
import de.finnbusse.betternotes.feature.settings.backup.SystemQueue
import de.finnbusse.betternotes.feature.settings.backup.UpkeepQueue
import de.finnbusse.betternotes.feature.settings.backup.UpkeepWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/** What the system is told to wait for. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class UpkeepQueueTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val now = System.currentTimeMillis()
    private val manager: WorkManager by lazy {
        runCatching { WorkManager.initialize(context, Configuration.Builder().setExecutor { it.run() }.build()) }
        WorkManager.getInstance(context)
    }
    private val queue by lazy { manager.let { SystemQueue(context) } }

    @After
    fun cancel() {
        manager.cancelAllWork().result.get()
    }

    private fun info(work: UpkeepWork): WorkInfo = manager.getWorkInfosForUniqueWork(work.id).get().single { !it.state.isFinished }

    @Test
    fun whatIsDueWaitsForNothingButABatteryThatIsNotLowAndRoom() {
        queue.enqueue(UpkeepWork.DUE, UpkeepQueue.Request(at = now + 60_000, room = true), now)
        val work = info(UpkeepWork.DUE)
        assertEquals(60_000, work.initialDelayMillis)
        assertTrue(work.constraints.requiresBatteryNotLow())
        assertTrue(work.constraints.requiresStorageNotLow())
        assertFalse(work.constraints.requiresCharging())
        assertEquals(NetworkType.NOT_REQUIRED, work.constraints.requiredNetworkType)
        assertNull("no timer", work.periodicityInfo)
        assertFalse(queue.queued(UpkeepWork.DUE, now)!!.fixed)
    }

    @Test
    fun theBackupIntoAFolderWaitsForNothingButItsTime() {
        queue.enqueue(UpkeepWork.FOLDER, UpkeepQueue.Request(at = now + 60_000), now)
        val constraints = info(UpkeepWork.FOLDER).constraints
        assertFalse(constraints.requiresBatteryNotLow())
        assertFalse(constraints.requiresStorageNotLow())
        assertFalse(constraints.requiresCharging())
        assertEquals(NetworkType.NOT_REQUIRED, constraints.requiredNetworkType)
    }

    @Test
    fun theHeavyWorkWaitsForTheChargerAndNotForAnIdleTablet() {
        queue.enqueue(UpkeepWork.CHARGING, UpkeepQueue.Request(at = now, room = true), now)
        val work = info(UpkeepWork.CHARGING)
        assertTrue(work.constraints.requiresCharging())
        assertFalse("somebody reads on it every evening", work.constraints.requiresDeviceIdle())
        assertFalse(work.constraints.requiresBatteryNotLow())
        assertNull("no timer", work.periodicityInfo)
    }

    @Test
    fun theServerWaitsForTheNetworkTheUserAllows() {
        queue.enqueue(UpkeepWork.SERVER, UpkeepQueue.Request(at = now, network = Network.UNMETERED), now)
        assertEquals(NetworkType.UNMETERED, info(UpkeepWork.SERVER).constraints.requiredNetworkType)
        assertFalse("a tablet with a low battery may be switched off next", info(UpkeepWork.SERVER).constraints.requiresBatteryNotLow())
        assertEquals(Network.UNMETERED, queue.queued(UpkeepWork.SERVER, now)!!.network)
        queue.enqueue(UpkeepWork.SERVER, UpkeepQueue.Request(at = now, network = Network.METERED), now)
        assertEquals("in place of the other", NetworkType.CONNECTED, info(UpkeepWork.SERVER).constraints.requiredNetworkType)

        queue.enqueue(UpkeepWork.SERVER, UpkeepQueue.Request(at = now, network = Network.METERED, asked = true), now)
        val asked = info(UpkeepWork.SERVER)
        assertFalse("the user wants it now", asked.constraints.requiresBatteryNotLow())
        assertEquals(0, asked.initialDelayMillis)
        assertTrue("nothing takes its place", queue.queued(UpkeepWork.SERVER, now)!!.fixed)
        queue.cancel(UpkeepWork.SERVER)
        assertNull(queue.queued(UpkeepWork.SERVER, now))
    }

    /** The system makes them by name from what an earlier version has queued: a class that is gone would fail for ever. */
    @Test
    fun whatAnEarlierVersionQueuedIsStillUnderstood() {
        for (name in listOf(
            "de.finnbusse.betternotes.feature.settings.backup.UpkeepWorker",
            "de.finnbusse.betternotes.feature.settings.backup.TabletCopyWorker",
            "de.finnbusse.betternotes.feature.settings.backup.ServerBackupWorker",
            "de.finnbusse.betternotes.feature.handwriting.IndexBacklogWorker",
        )) {
            val worker = Class.forName(name)
            assertTrue(name, UpkeepWorker::class.java.isAssignableFrom(worker))
            assertNotNull(name, worker.getConstructor(Context::class.java, WorkerParameters::class.java))
        }
        assertEquals("the server backup keeps its name, so what waits is not queued twice", "server-backup", UpkeepWork.SERVER.id)
    }

    /** Nothing in the app names them any more, so R8 takes them out of a release unless a rule keeps them. */
    @Test
    fun theReleaseKeepsTheClassesThatEarlierWorkNames() {
        val rules = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "app/proguard-rules.pro") }.first { it.isFile }.readLines()
        assertTrue("-keep class * extends ${UpkeepWorker::class.java.name} { <init>(...); }" in rules)
    }

    /** The first lesson after the update has the times of this version, not those of what an earlier one queued. */
    @Test
    fun whatAnEarlierVersionQueuedMakesRoomForTheNextOne() {
        fun earlier() = OneTimeWorkRequestBuilder<ServerBackupWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
        manager.enqueueUniqueWork(UpkeepWork.SERVER.id, ExistingWorkPolicy.KEEP, earlier().build()).result.get()
        assertNull("nothing of this version is queued", queue.queued(UpkeepWork.SERVER, now))
        queue.enqueue(UpkeepWork.SERVER, UpkeepQueue.Request(at = now, network = Network.UNMETERED), now)
        assertTrue(UpkeepWorker::class.java.name in info(UpkeepWork.SERVER).tags)
        assertNotNull(queue.queued(UpkeepWork.SERVER, now))
    }

    /** The next attempt waits by the clock. A month was too much once: then the system would wait for a month. */
    @Test
    fun anAttemptThatWaitsForAClockThatWasPutBackIsNotWaitedFor() {
        fun failedOnce(at: Long) {
            queue.enqueue(UpkeepWork.SERVER, UpkeepQueue.Request(at = now, network = Network.UNMETERED), now)
            val id = info(UpkeepWork.SERVER).id.toString()
            runBlocking(Dispatchers.IO) {
                (manager as WorkManagerImpl).workDatabase.workSpecDao().run {
                    incrementWorkSpecRunAttemptCount(id)
                    setLastEnqueueTime(id, at)
                }
            }
        }
        failedOnce(now)
        assertTrue("the system does it by itself in a minute", queue.queued(UpkeepWork.SERVER, now)!!.fixed)
        failedOnce(now + 31L * 24 * 60 * 60_000)
        assertNull(queue.queued(UpkeepWork.SERVER, now))
    }
}
