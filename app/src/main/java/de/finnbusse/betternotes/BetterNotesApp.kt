package de.finnbusse.betternotes

import android.app.Application
import android.content.Context
import android.util.Log
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.app.LibraryState
import de.finnbusse.betternotes.feature.handwriting.MlKitStarter
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
            // Compare database and files once per process. Reports, never changes anything.
            try {
                container.restoreLock.withLock {
                    // Nothing may be concluded from a database that does not know everything.
                    if (!container.librarySafety.isComplete) return@withLock
                    val pageIds = container.db.safetyDao().getPageFileRefs().mapTo(HashSet()) { it.id }
                    withContext(Dispatchers.IO) { container.earlierStates.tidy(pageIds) }
                    container.libraryCheck.run()
                }
            } catch (e: Exception) {
                Log.w("BetterNotesApp", "library check failed: ${e.javaClass.simpleName}")
            }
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
