package de.finnbusse.betternotes

import android.app.Application
import android.content.Context
import android.util.Log
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.app.LibraryState
import de.finnbusse.betternotes.feature.handwriting.MlKitStarter
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.share.IncomingShare
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class BetterNotesApp : Application() {
    lateinit var container: AppContainer
        private set

    /** What [onCreate] leaves to the background: first what an earlier process left half done. */
    internal lateinit var startUp: Job
        private set

    /** After [startUp], a moment later: what compares files with rows, and what only looks. */
    internal lateinit var quietly: Job
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        MlKitStarter.watchOwnActivities(this)
        // Before anything else can open the library: it is shown once it is whole (LibrarySafety).
        container.libraryState.value = LibraryState.RECOVERING
        // The library is shown with the settings (LibraryGate): nobody shall have to wait for them.
        container.scope.launch { container.settings.isRead.first { it } }
        startUp = container.scope.launch {
            // Once per process, before anything reads the library: finish or roll back a restore
            // that was interrupted by a process death. A sync that started the process does the same.
            try {
                BackupManager(container).recoverInterruptedRestore()
            } catch (e: Exception) {
                Log.w("BetterNotesApp", "restore recovery failed: ${e.javaClass.simpleName}")
            }
            container.awaitLibrary()
            container.indexer.start()
            container.librarySafety.settleLeftovers()
        }
        quietly = container.scope.launch {
            startUp.join()
            container.librarySafety.afterStart()
            step("tidying earlier states") {
                container.restoreLock.withLock {
                    // Nothing may be concluded from a database that does not know everything.
                    if (!container.librarySafety.isComplete) return@withLock
                    val pageIds = container.db.safetyDao().getPageFileRefs().mapTo(HashSet()) { it.id }
                    withContext(Dispatchers.IO) { container.earlierStates.tidy(pageIds) }
                }
            }
            // Its first look clears up what was taken out of it.
            step("own papers") { container.ownPapers }
            step("tidying shared files") { withContext(Dispatchers.IO) { IncomingShare.sweep(container) } }
            // It tells the user what is wrong. A process the system started for a backup has nobody to tell.
            container.presence.changes.first { container.presence.inFront }
            // Compare database and files once per process. Reports, never changes anything.
            step("library check") { container.libraryVerifier.check() }
        }
    }

    private inline fun step(name: String, work: () -> Unit) {
        try {
            work()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("BetterNotesApp", "$name failed: ${e.javaClass.simpleName}")
        }
    }

    /**
     * The system is short of memory or the app just left the screen: the process may be killed
     * without another word, so everything still in memory goes to disk now.
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        flushPages()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        flushPages()
    }

    private fun flushPages() {
        if (!::container.isInitialized) return
        container.scope.launch {
            try {
                container.pageStore.flushAll()
                container.librarySafety.describe()
            } catch (e: Exception) {
                Log.w("BetterNotesApp", "saving on low memory failed: ${e.javaClass.simpleName}")
            }
        }
    }
}

val Context.appContainer: AppContainer
    get() = (applicationContext as BetterNotesApp).container
