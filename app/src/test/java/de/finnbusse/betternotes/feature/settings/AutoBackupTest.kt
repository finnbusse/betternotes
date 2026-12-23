package de.finnbusse.betternotes.feature.settings

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.feature.settings.backup.AutoBackup
import de.finnbusse.betternotes.feature.settings.backup.AutoBackupError
import de.finnbusse.betternotes.feature.settings.backup.AutoBackupRules
import de.finnbusse.betternotes.feature.settings.backup.AutoBackupState
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.ZoneOffset

@RunWith(AndroidJUnit4::class)
class AutoBackupTest {
    private val day = AutoBackupRules.INTERVAL_MS
    private val on = AutoBackupState(enabled = true, folderUri = "content://tree/x", lastSuccessAt = 1_000_000L, lastFingerprint = "old")

    @Test
    fun dueOnlyWhenOnChangedAndADayOld() {
        assertTrue(AutoBackupRules.isDue(on, 1_000_000L + day, "new"))
        // Not changed since the last backup.
        assertFalse(AutoBackupRules.isDue(on, 1_000_000L + 5 * day, "old"))
        // Changed, but the last backup is younger than a day.
        assertFalse(AutoBackupRules.isDue(on, 1_000_000L + day - 1, "new"))
        // Off, or no folder.
        assertFalse(AutoBackupRules.isDue(on.copy(enabled = false), 1_000_000L + day, "new"))
        assertFalse(AutoBackupRules.isDue(on.copy(folderUri = null), 1_000_000L + day, "new"))
        // Never backed up: due at once.
        assertTrue(AutoBackupRules.isDue(on.copy(lastSuccessAt = null, lastFingerprint = null), 5L, "anything"))
        // The clock went backwards: do not wait for it to catch up.
        assertTrue(AutoBackupRules.isDue(on, 10L, "new"))
    }

    @Test
    fun failedAttemptsAreRetriedAfterAnHour() {
        val failed = on.copy(lastAttemptAt = 1_000_000L + day, lastError = AutoBackupError.FOLDER_UNAVAILABLE)
        assertFalse(AutoBackupRules.isDue(failed, 1_000_000L + day + 10_000, "new"))
        assertTrue(AutoBackupRules.isDue(failed, 1_000_000L + day + AutoBackupRules.RETRY_MS, "new"))
        // A successful attempt does not hold back the next day's backup.
        assertTrue(AutoBackupRules.isDue(on.copy(lastAttemptAt = 1_000_000L), 1_000_000L + day, "new"))
    }

    @Test
    fun retentionKeepsTheNewestThreeAutomaticBackups() {
        val names = listOf(
            "BetterNotes-Auto-2026-12-01-0900.zip",
            "BetterNotes-Auto-2026-12-04-1800.zip",
            "BetterNotes-Backup-2026-11-30.zip",
            "BetterNotes-Auto-2026-12-03-0700.zip",
            "Urlaub.jpg",
            "BetterNotes-Auto-2026-12-05-1200.zip",
            "BetterNotes-Auto-2026-11-20-1200.zip",
        )
        assertEquals(
            listOf("BetterNotes-Auto-2026-12-01-0900.zip", "BetterNotes-Auto-2026-11-20-1200.zip"),
            AutoBackupRules.toDelete(names),
        )
        assertTrue(AutoBackupRules.toDelete(names.take(3)).isEmpty())
        assertEquals(
            "BetterNotes-Auto-2026-12-07-1530.zip",
            AutoBackupRules.fileName(java.time.LocalDateTime.of(2026, 12, 7, 15, 30).toInstant(ZoneOffset.UTC).toEpochMilli(), ZoneOffset.UTC),
        )
    }

    @Test
    fun fingerprintFollowsLibraryChanges() = runBlocking {
        val app = testContainer()
        val backup = AutoBackup(app)
        val empty = backup.fingerprint()
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, "Mathe")
        val one = backup.fingerprint()
        assertNotEquals(empty, one)
        assertEquals(one, backup.fingerprint())
        app.pages.addPage(doc.id)
        assertNotEquals(one, backup.fingerprint())
    }

    @Test
    fun unavailableFolderIsReportedQuietly() = runBlocking {
        val app = testContainer()
        val backup = AutoBackup(app)
        app.library.createDocument(DocumentType.NOTEBOOK, "Mathe")
        backup.setFolder(Uri.parse("content://com.example.gone/tree/primary%3ABackups"))
        assertTrue(backup.state.value.enabled)
        assertFalse(backup.runIfDue(now = 5_000_000L))
        val state = backup.state.value
        assertEquals(AutoBackupError.FOLDER_UNAVAILABLE, state.lastError)
        assertEquals(5_000_000L, state.lastAttemptAt)
        assertFalse(state.running)
        // Retried only after the retry gap.
        assertFalse(backup.runIfDue(now = 5_000_000L + 1_000))
        assertEquals(5_000_000L, backup.state.value.lastAttemptAt)
        // Switching off keeps the folder.
        backup.setEnabled(false)
        assertFalse(backup.state.value.enabled)
        assertEquals("content://com.example.gone/tree/primary%3ABackups", backup.state.value.folderUri)
    }

    @Test
    fun halfWrittenArchivesNeverCountAndAreCleanedUp() {
        val names = listOf(
            "BetterNotes-Auto-2026-12-01-0900.zip",
            "BetterNotes-Auto-2026-12-02-0900.zip",
            "BetterNotes-Auto-2026-12-03-0900.zip",
            // three interrupted attempts, all newer than the good backups
            "BetterNotes-Auto-2026-12-04-0900.zip.part",
            "BetterNotes-Auto-2026-12-04-1000.zip.part",
            "BetterNotes-Auto-2026-12-04-1100.zip.part",
            "BetterNotes-Backup-2026-11-30.zip",
        )
        assertEquals(
            listOf("BetterNotes-Auto-2026-12-04-0900.zip.part", "BetterNotes-Auto-2026-12-04-1000.zip.part", "BetterNotes-Auto-2026-12-04-1100.zip.part"),
            AutoBackupRules.toDelete(names),
        )
        val now = java.time.LocalDateTime.of(2026, 12, 7, 15, 30).toInstant(ZoneOffset.UTC).toEpochMilli()
        assertEquals("BetterNotes-Auto-2026-12-07-1530.zip.part", AutoBackupRules.partialName(now, ZoneOffset.UTC))
    }

    @Test
    fun theLastBackupThatLacksNothingIsNeverPushedOut() {
        fun name(day: Int) = "BetterNotes-Auto-2026-12-%02d-0900.zip".format(day)
        val folder = (1..3).map(::name).toMutableList()
        var known: String? = null
        // From the 4th on a page cannot be read; the versions before made whole backups or none.
        for (day in 4..9) {
            folder += name(day)
            known = AutoBackupRules.lastComplete(folder, name(day), whole = false, known = known)
            folder -= AutoBackupRules.toDelete(folder, needed = setOfNotNull(name(day), known)).toSet()
        }
        assertEquals(listOf(3, 7, 8, 9).map(::name), folder.sorted())
        // The page is well again: the old one may go.
        folder += name(10)
        known = AutoBackupRules.lastComplete(folder, name(10), whole = true, known = known)
        folder -= AutoBackupRules.toDelete(folder, needed = setOfNotNull(name(10), known)).toSet()
        assertEquals(name(10), known)
        assertEquals(listOf(8, 9, 10).map(::name), folder.sorted())
    }

    @Test
    fun aLibraryInTheMiddleOfARestoreIsNotBackedUp() = runBlocking {
        val app = testContainer()
        val backup = AutoBackup(app)
        app.library.createDocument(DocumentType.NOTEBOOK, "Mathe")
        backup.setFolder(Uri.parse("content://com.example.gone/tree/primary%3ABackups"))
        // A restore was cut short and cannot be brought to its end: what the server backup has to
        // know about it cannot be written.
        val filesDir = app.files.docsRoot.parentFile!!
        File(filesDir, "restore.journal").writeText("{\"token\":\"t-1\"}")
        val db = app.db.openHelper.writableDatabase
        db.execSQL("CREATE TABLE IF NOT EXISTS `restore_marker` (token TEXT NOT NULL)")
        db.execSQL("INSERT INTO `restore_marker` (token) VALUES ('t-1')")
        val inTheWay = File(app.context.noBackupFilesDir, "server_backup_state.json/x").apply { mkdirs() }
        assertFalse(backup.runIfDue(now = 5_000_000L))
        assertEquals("not even an attempt", null, backup.state.value.lastAttemptAt)
        // Settled: the backup is made (or tried) again.
        inTheWay.parentFile!!.deleteRecursively()
        backup.runIfDue(now = 5_000_000L)
        assertEquals(5_000_000L, backup.state.value.lastAttemptAt)
        assertFalse(File(filesDir, "restore.journal").exists())
    }

    @Test
    fun theWholeBackupHoldsTheRestoreLock() = runBlocking {
        val app = testContainer()
        val seen = java.util.Collections.synchronizedList(mutableListOf<Boolean>())
        val io = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                seen += app.restoreLock.isLocked
                kotlinx.coroutines.Dispatchers.IO.dispatch(context, block)
            }
        }
        val backup = AutoBackup(app, io)
        app.library.createDocument(DocumentType.NOTEBOOK, "Mathe")
        backup.setFolder(Uri.parse("content://com.example.gone/tree/primary%3ABackups"))
        seen.clear()
        // a restore is running: no backup, not even an attempt
        app.restoreLock.lock()
        assertFalse(backup.runIfDue(now = 5_000_000L))
        assertEquals(null, backup.state.value.lastAttemptAt)
        app.restoreLock.unlock()
        // the restore picker is open: held off
        backup.holdOff(true)
        assertFalse(backup.runIfDue(now = 5_000_000L))
        assertEquals(null, backup.state.value.lastAttemptAt)
        backup.holdOff(false)
        // otherwise everything the backup does off the main thread happens under the lock
        backup.runIfDue(now = 5_000_000L)
        assertEquals(5_000_000L, backup.state.value.lastAttemptAt)
        assertTrue(seen.isNotEmpty())
        assertTrue(seen.toString(), seen.all { it })
        assertFalse(app.restoreLock.isLocked)
    }
}
