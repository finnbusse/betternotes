package de.finnbusse.betternotes.feature.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import de.finnbusse.betternotes.appContainer
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What the launcher tells about the widgets of one kind; [Widgets] does the work. The names of
 * the classes are what a launcher remembers a placed widget by: they never change.
 */
abstract class WidgetProvider(private val kind: WidgetKind) : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_LOCALE_CHANGED -> work(context) { refresh() }
            WidgetIntents.ACTION_PLACED -> {
                val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
                val source = WidgetSource.read(intent.getStringExtra(WidgetIntents.EXTRA_SOURCE))
                if (source != null) work(context) { choose(id, source) }
            }
            else -> super.onReceive(context, intent)
        }
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = work(context) { redraw(kind, ids) }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) =
        work(context) { resized(kind, id) }

    override fun onDeleted(context: Context, ids: IntArray) = context.appContainer.widgets.removed(ids)

    /** Followed by [onUpdate] for the new ids. */
    override fun onRestored(context: Context, oldIds: IntArray, newIds: IntArray) = context.appContainer.widgets.moved(kind, oldIds, newIds)

    /**
     * Keeps the process for as long as a broadcast may take. The library may be about to be
     * repaired: then the widgets stay as they are, and the work goes on if the process lives.
     */
    private fun work(context: Context, block: suspend Widgets.() -> Unit) {
        val app = context.appContainer
        val broadcast: PendingResult? = goAsync()
        val job = app.scope.launch { app.widgets.block() }
        app.scope.launch {
            withTimeoutOrNull(LIMIT_MS) { job.join() }
            broadcast?.finish()
        }
    }

    private companion object {
        /** The system gives a broadcast ten seconds. */
        const val LIMIT_MS = 8_000L
    }
}

/** One notebook. */
class NotebookWidget : WidgetProvider(WidgetKind.NOTEBOOK)

/** The notebooks opened last. */
class RecentWidget : WidgetProvider(WidgetKind.RECENT)

/** The pinned notebooks. */
class PinnedWidget : WidgetProvider(WidgetKind.PINNED)

/** The notebooks of a folder; placed from the menu of the folder in the app. */
class FolderWidget : WidgetProvider(WidgetKind.FOLDER)

/** The quick access. */
class QuickWidget : WidgetProvider(WidgetKind.QUICK)
