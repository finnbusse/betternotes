package de.finnbusse.betternotes.feature.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.lifecycle.lifecycleScope
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.appContainer
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.ui.theme.BetterNotesTheme
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Asks what a widget shall show, in a sheet over the home screen: when the launcher places it,
 * when the user wants something else in its place, and when its notebook is gone. One tap chooses
 * and is all; going back changes nothing (and a new widget is not placed).
 */
class WidgetChooserActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val app = appContainer
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        setResult(Activity.RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        // Launchers start this from outside: only for a widget that is ours.
        val kind = app.widgets.kindOf(id)
        if (kind == null) {
            finish()
            return
        }
        setContent {
            // Not before the real settings are known: a flash of the wrong colours would be seen.
            val settings by produceState<AppSettings?>(null) { value = app.settings.loaded() }
            settings?.let {
                BetterNotesTheme(it) {
                    CompositionLocalProvider(LocalAppContainer provides app) {
                        WidgetChooser(kind, app.widgets.sourceOf(id, kind), onChoose = { source -> choose(id, source) }, onDismiss = ::finish)
                    }
                }
            }
        }
    }

    private fun choose(id: Int, source: WidgetSource) {
        val app = appContainer
        val drawn = app.scope.launch { app.widgets.choose(id, source) }
        lifecycleScope.launch {
            // Usually it is drawn by the time the sheet is gone. If not, it follows.
            withTimeoutOrNull(700) { drawn.join() }
            setResult(Activity.RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
            finish()
        }
    }

    companion object {
        fun intent(context: Context, widgetId: Int): Intent =
            Intent(context, WidgetChooserActivity::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
    }
}
