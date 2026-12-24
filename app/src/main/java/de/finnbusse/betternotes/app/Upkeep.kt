package de.finnbusse.betternotes.app

import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import de.finnbusse.betternotes.feature.audio.AudioState
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.UpkeepWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The one owner of the work after the app was left (`docs/DATA-SAFETY.md`, "One thing after the
 * other"). The parts bring the work, each as one bounded function; this decides when.
 *
 * - **At once**, in [onAppLeft]: what is only in memory goes to disk, then the descriptions. After
 *   that nothing can be lost any more, and the rest is queued with the system, which keeps the
 *   process from being frozen meanwhile. Short work follows directly: the widgets, which the user
 *   may be looking at now, the copy of the database, once a day of use, and the age of the
 *   replaced libraries.
 * - **Heavy work takes turns** ([inTurn]): the copy of the database, the copy on the tablet, the
 *   backup into a folder and the making of archives for a server never run at the same time,
 *   whoever started them. Only the way to the server is outside of it, because it can take long.
 * - **The user comes first** ([undisturbed]): the copy on the tablet and the backup into a folder
 *   stop when the app is on the screen again, and are queued again when it is left.
 */
class Upkeep internal constructor(
    private val app: AppContainer,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val onScreen: () -> Boolean = { ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) },
) {
    /** Taken before `AppContainer.restoreLock`, never the other way round. */
    private val turn = Mutex()
    private var watching = false

    /** Waits until no other heavy work runs and does [work]. Not to be called from within [work], nor with the restore lock. */
    suspend fun <T> inTurn(work: suspend () -> T): T = turn.withLock { work() }

    /** True while nobody looks at the app and no lesson is being recorded. */
    fun undisturbed(): Boolean = !onScreen() && app.audio.state.value !is AudioState.Recording

    /** Starts watching the app going to the background (idempotent; call from the main thread). */
    fun watch() {
        if (watching) return
        watching = true
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    app.scope.launch(io) { step("telling about a copy that stopped") { app.tabletCopy.onAppForeground() } }
                }

                override fun onStop(owner: LifecycleOwner) {
                    app.scope.launch(io) { onAppLeft() }
                }
            },
        )
    }

    /** Everything the app does because it was left, one step after the other. Never throws. */
    suspend fun onAppLeft() {
        step("saving") { app.pageStore.flushAll() }
        step("describing the library") { app.librarySafety.describe() }
        // Queued before anything that takes a while: the process may be stopped any moment. While
        // the user picks a backup to restore, none is started; the picker is another app.
        if (!app.autoBackup.isHeldOff) {
            step("the backup into a folder") { if (app.autoBackup.isDue()) UpkeepWorker.schedule(app.context) }
            step("the copy on the tablet") { app.tabletCopy.onAppBackground() }
            step("the backup to a server") { app.serverBackup.onAppBackground() }
        }
        if (onScreen()) return
        step("the widgets") { app.widgets.onAppLeft() }
        step("copying the database") { app.librarySafety.upkeep() }
        step("replaced libraries") { BackupManager(app, io).ageReplaced() }
        step("the widgets once more") { app.widgets.lookAgain() }
    }

    /** One step that fails must not keep the next one from its turn. */
    private suspend fun step(name: String, work: suspend () -> Unit) {
        try {
            work()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "$name failed: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "Upkeep"
    }
}
