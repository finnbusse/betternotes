package de.finnbusse.betternotes.feature.handwriting

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class IndexBacklogWorkerTest {
    @Test
    fun aBacklogWaitsForTheChargerAndIsQueuedOnce() {
        val context: Context = ApplicationProvider.getApplicationContext()
        runCatching { WorkManager.initialize(context, Configuration.Builder().setExecutor { it.run() }.build()) }
        val manager = WorkManager.getInstance(context)
        repeat(3) { IndexBacklogWorker.schedule(context) }
        val work = manager.getWorkInfosForUniqueWork(IndexBacklogWorker.WORK_NAME).get().single()
        assertEquals(WorkInfo.State.ENQUEUED, work.state)
        assertTrue(work.constraints.requiresCharging())
        assertTrue(work.constraints.requiresBatteryNotLow())
        assertFalse(work.constraints.requiresDeviceIdle())
        assertEquals(NetworkType.NOT_REQUIRED, work.constraints.requiredNetworkType)
        assertEquals("no timer", null, work.periodicityInfo)
        manager.cancelAllWork().result.get()
    }
}
