package de.finnbusse.betternotes

import android.app.Application
import android.content.Context
import android.util.Log
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import kotlinx.coroutines.launch

class BetterNotesApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.scope.launch {
            // Once per process, before anything reads the library: finish or roll back a restore
            // that was interrupted by a process death. Not per window, so it never races a restore.
            try {
                BackupManager(container).recoverInterruptedRestore()
            } catch (e: Exception) {
                Log.w("BetterNotesApp", "restore recovery failed: ${e.javaClass.simpleName}")
            }
            container.indexer.start()
        }
    }
}

val Context.appContainer: AppContainer
    get() = (applicationContext as BetterNotesApp).container
