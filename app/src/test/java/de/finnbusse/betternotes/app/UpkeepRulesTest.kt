package de.finnbusse.betternotes.app

import de.finnbusse.betternotes.app.UpkeepJob.CHECK
import de.finnbusse.betternotes.app.UpkeepJob.COPY
import de.finnbusse.betternotes.app.UpkeepJob.DATABASE
import de.finnbusse.betternotes.app.UpkeepJob.FOLDER
import de.finnbusse.betternotes.app.UpkeepJob.INDEX
import de.finnbusse.betternotes.app.UpkeepJob.SERVER
import de.finnbusse.betternotes.feature.settings.backup.AutoBackupError
import de.finnbusse.betternotes.feature.settings.backup.AutoBackupRules
import de.finnbusse.betternotes.feature.settings.backup.AutoBackupState
import de.finnbusse.betternotes.feature.settings.backup.TabletCopyState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What is done, in which order, and what it waits for: decided without a tablet. */
class UpkeepRulesTest {
    private val now = 1_800_000_000_000L
    private val minute = 60_000L
    private val hour = 60 * minute
    private val day = 24 * hour

    private val battery = Power(charging = false)
    private val charger = Power(charging = true)

    private fun copy(ago: Long? = 25 * hour, changed: Boolean = true, lastBytes: Long = 0, cutRuns: Int = 0) =
        UpkeepState.Copy(TabletCopyState(lastSuccessAt = ago?.let { now - it }, lastBytes = lastBytes, cutRuns = cutRuns), changed)

    private fun server(ago: Long? = 5 * hour, changed: Boolean = true, wifiOnly: Boolean = true) = UpkeepState.Server(ago?.let { now - it }, changed, wifiOnly)

    private fun folder(ago: Long? = 37 * hour, changed: Boolean = true, failedAgo: Long? = null) = UpkeepState.Folder(
        AutoBackupState(
            enabled = true, folderUri = "content://f", lastSuccessAt = ago?.let { now - it },
            lastAttemptAt = failedAgo?.let { now - it }, lastError = failedAgo?.let { AutoBackupError.FOLDER_UNAVAILABLE },
        ),
        changed,
    )

    /** Nothing to do. */
    private val idle = UpkeepState(leftAt = now, checkedAt = now)

    /** Everything there is to do. */
    private val everything = UpkeepState(
        leftAt = now, databaseDone = false, copy = copy(), server = server(), folder = folder(), backlog = true, checkedAt = now - 20 * hour, usedAt = now - hour,
    )

    private fun inOrder(state: UpkeepState, power: Power, network: Network = Network.UNMETERED): List<UpkeepJob> {
        var left = state
        return generateSequence { UpkeepRules.next(left, power, network, now)?.also { left = left.copy(tried = left.tried + it) } }.toList()
    }

    private fun waits(state: UpkeepState, charging: Boolean = false) = UpkeepRules.waits(state, charging, now).mapValues { (it.value - now) / minute }

    @Test
    fun onTheChargerEverythingIsDoneInItsOrder() {
        assertEquals(listOf(DATABASE, COPY, SERVER, FOLDER, INDEX, CHECK), inOrder(everything, charger))
        assertEquals("without a network", listOf(DATABASE, COPY, FOLDER, INDEX, CHECK), inOrder(everything, charger, Network.NONE))
        assertEquals("nothing to do", emptyList<UpkeepJob>(), inOrder(idle, charger))
    }

    @Test
    fun onBatteryOnlyWhatCannotWait() {
        assertEquals(listOf(DATABASE, COPY, SERVER, FOLDER), inOrder(everything, battery))
        assertEquals("a backup into the folder waits for the charger for a while", listOf(DATABASE, COPY, SERVER), inOrder(everything.copy(folder = folder(ago = 30 * hour)), battery))
        assertEquals("the battery is low", emptyList<UpkeepJob>(), inOrder(everything, battery.copy(low = true)))
        assertEquals("low, but charging", listOf(DATABASE, COPY, SERVER, FOLDER, CHECK), inOrder(everything, charger.copy(low = true)))
    }

    /** Without a charger in reach every day still has its copies, and nothing waits for ever. */
    @Test
    fun aTabletThatNeverSeesAChargerIsNotForgotten() {
        assertEquals(
            mapOf(UpkeepWork.DUE to 0L, UpkeepWork.CHARGING to 0L, UpkeepWork.SERVER to 0L),
            waits(everything),
        )
        // This morning, after what was done yesterday evening.
        val morning = everything.copy(copy = copy(ago = 10 * hour), folder = folder(ago = 10 * hour), checkedAt = now - 10 * hour)
        assertEquals("the copy of today does not wait until tonight", 3L, waits(morning.copy(databaseDone = true)).getValue(UpkeepWork.DUE))
        assertEquals(listOf(DATABASE, COPY, SERVER), inOrder(morning.copy(copy = copy(ago = 24 * hour)), battery))
        val onlyFolder = idle.copy(folder = folder(ago = 10 * hour))
        assertEquals("a day and a half at the latest, on the charger earlier", mapOf(UpkeepWork.DUE to 26 * 60L, UpkeepWork.CHARGING to 8 * 60L), waits(onlyFolder))
        val onlyCheck = idle.copy(checkedAt = now - 10 * hour, usedAt = now)
        assertEquals("a week at the latest", mapOf(UpkeepWork.DUE to 7 * 24 * 60L - 600, UpkeepWork.CHARGING to 8 * 60L), waits(onlyCheck))
        assertEquals("never checked yet", 7 * 24 * 60L, waits(idle.copy(checkedAt = null, usedAt = now)).getValue(UpkeepWork.DUE))
        assertEquals("handwriting from earlier is read when somebody searches", mapOf(UpkeepWork.CHARGING to 0L), waits(idle.copy(backlog = true)))
    }

    @Test
    fun aLibraryNobodyUsesIsNotReadAgain() {
        val drawer = idle.copy(checkedAt = now - 30 * day, usedAt = now - 31 * day, copy = copy(ago = 3 * hour, changed = false))
        assertEquals(emptyList<UpkeepJob>(), inOrder(drawer, charger))
        assertEquals(emptyMap<UpkeepWork, Long>(), waits(drawer, charging = true))
        assertEquals("the clock was put back", listOf(CHECK), inOrder(idle.copy(checkedAt = now + day), charger))
    }

    @Test
    fun theServerGetsOneCopyAnHourOnBatteryAndAtOnceOnTheCharger() {
        val fresh = idle.copy(server = server(ago = 20 * minute))
        assertNull(UpkeepRules.next(fresh, battery, Network.UNMETERED, now))
        assertEquals("whoever plugs the tablet in does not wait for the hour", mapOf(UpkeepWork.SERVER to 40L, UpkeepWork.CHARGING to 0L), waits(fresh))
        assertEquals("the hour is over", SERVER, UpkeepRules.next(fresh, battery, Network.UNMETERED, now + 40 * minute))
        assertEquals(SERVER, UpkeepRules.next(fresh, charger, Network.UNMETERED, now))
        assertEquals(mapOf(UpkeepWork.SERVER to 0L), waits(fresh, charging = true))
        assertEquals("the first one", SERVER, UpkeepRules.next(idle.copy(server = server(ago = null)), battery, Network.UNMETERED, now))
        assertEquals("the clock was put back", SERVER, UpkeepRules.next(idle.copy(server = server(ago = -hour)), battery, Network.UNMETERED, now))
        assertNull("nothing changed", UpkeepRules.next(idle.copy(server = server(changed = false)), charger, Network.UNMETERED, now))
        assertNull("not over the mobile net", UpkeepRules.next(idle.copy(server = server()), battery, Network.METERED, now))
        assertEquals("unless that is allowed", SERVER, UpkeepRules.next(idle.copy(server = server(wifiOnly = false)), battery, Network.METERED, now))
        assertEquals("tried again after a failure, without another hour", SERVER, UpkeepRules.next(fresh.copy(again = SERVER), battery, Network.UNMETERED, now))
    }

    @Test
    fun whatTheUserAskedForIsDoneAtOnceAndFirst() {
        val asked = everything.copy(server = server(ago = minute, changed = false), asked = true)
        assertEquals(SERVER, UpkeepRules.next(asked, battery.copy(low = true), Network.METERED, now))
        assertEquals("while the app is open", SERVER, UpkeepRules.next(asked.copy(disturbed = true), battery, Network.UNMETERED, now))
        assertEquals(listOf(SERVER, DATABASE, COPY, FOLDER, INDEX, CHECK), inOrder(asked, charger))
        assertNull("without any network", UpkeepRules.next(asked, battery.copy(low = true), Network.NONE, now))
    }

    @Test
    fun theServerGetsTheArchivesOfTheCopy() {
        val soon = idle.copy(copy = copy(ago = 30 * minute), server = server())
        assertEquals("the copy would have time, but not twice the work", listOf(COPY, SERVER), inOrder(soon, battery))
        assertEquals("nothing for the server, no hurry", emptyList<UpkeepJob>(), inOrder(soon.copy(server = server(ago = minute)), battery))
        val large = soon.copy(copy = copy(ago = 30 * minute, lastBytes = 500L * 1024 * 1024))
        assertEquals("a large notebook is not written every hour for that", listOf(SERVER), inOrder(large, battery))
        assertEquals("the copy is as it should be", listOf(SERVER), inOrder(soon.copy(copy = copy(ago = 30 * minute, changed = false)), battery))
        assertEquals("beside the user only the server", listOf(SERVER), inOrder(soon.copy(disturbed = true), battery))
    }

    @Test
    fun theUserIsNotDisturbedUnlessItHasWaitedForTooLong() {
        assertEquals(listOf(SERVER, FOLDER), inOrder(everything.copy(disturbed = true), charger))
        assertEquals(listOf(SERVER), inOrder(everything.copy(disturbed = true, folder = folder(ago = 30 * hour)), charger))
    }

    @Test
    fun aCopyThatNeverGetsToItsEndHasTimeOnTheCharger() {
        val cut = idle.copy(
            copy = UpkeepState.Copy(TabletCopyState(lastSuccessAt = now - 30 * hour, cutRuns = 2, cutAt = now - 10 * minute, cutBytes = 500L * 1024 * 1024), changed = true),
        )
        assertEquals(mapOf(UpkeepWork.DUE to 230L, UpkeepWork.CHARGING to 0L), waits(cut))
        val checks = idle.copy(copy = UpkeepState.Copy(TabletCopyState(lastSuccessAt = now - hour, checksWaiting = true), changed = false))
        assertEquals("what is left of the weekly check, too", mapOf(UpkeepWork.CHARGING to 0L), waits(checks))
    }

    @Test
    fun theBackupIntoAFolder() {
        fun due(folder: UpkeepState.Folder, charging: Boolean) = AutoBackupRules.dueAt(folder.state, now, folder.changed, charging)?.let { (it - now) / minute }
        assertEquals("the first one at once", 0L, due(folder(ago = null), charging = false))
        assertEquals(6 * 60L, due(folder(ago = 30 * hour), charging = false))
        assertEquals("on the charger a little less than a day", -12 * 60L, due(folder(ago = 30 * hour), charging = true))
        assertNull("nothing changed", due(folder(changed = false), charging = true))
        assertEquals("not again within an hour after a failure", 50L, due(folder(failedAgo = 10 * minute), charging = true))
        assertEquals("the clock was put back", 0L, due(folder(ago = -hour), charging = false))
    }

    @Test
    fun theSameQuestionHasTheSameAnswer() {
        repeat(3) { assertEquals(UpkeepRules.next(everything, battery, Network.NONE, now), UpkeepRules.next(everything.copy(), battery, Network.NONE, now)) }
        // What was tried in this round is not tried again in it.
        assertEquals(COPY, UpkeepRules.next(everything.copy(tried = setOf(DATABASE)), battery, Network.NONE, now))
    }
}
