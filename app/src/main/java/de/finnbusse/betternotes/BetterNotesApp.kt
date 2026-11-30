package de.finnbusse.betternotes

import android.app.Application
import android.content.Context
import de.finnbusse.betternotes.app.AppContainer

class BetterNotesApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.indexer.start()
    }
}

val Context.appContainer: AppContainer
    get() = (applicationContext as BetterNotesApp).container
