package de.finnbusse.betternotes.feature.widget

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import de.finnbusse.betternotes.MainActivity

/**
 * What a tap on a widget does. Every one names its widget and its target in the data of the
 * intent: the system tells two of them apart by that, so no widget ever opens what another shows.
 */
internal object WidgetIntents {
    /** To a widget provider: the widget the user asked for in the app is on the home screen. */
    const val ACTION_PLACED = "de.finnbusse.betternotes.action.WIDGET_PLACED"

    /** What the new widget shows, as [WidgetSource.write] writes it. */
    const val EXTRA_SOURCE = "de.finnbusse.betternotes.WIDGET_SOURCE"

    /** Opens [docId] where it was left. */
    fun open(context: Context, widgetId: Int, docId: String): PendingIntent =
        app(context, widgetId, MainActivity.ACTION_OPEN, docId)

    /** Opens [docId] at a fresh page at its end. */
    fun newPage(context: Context, widgetId: Int, docId: String): PendingIntent =
        app(context, widgetId, MainActivity.ACTION_NEW_PAGE, docId)

    /** A new notebook or whiteboard, ready to write ([MainActivity.ACTION_NEW_NOTEBOOK] and the like), the import or the search. */
    fun action(context: Context, widgetId: Int, action: String): PendingIntent = app(context, widgetId, action)

    /** The library, at [folderId] or at the top. */
    fun notes(context: Context, widgetId: Int, folderId: String?): PendingIntent =
        app(context, widgetId, MainActivity.ACTION_NOTES, folderId, MainActivity.EXTRA_FOLDER_ID)

    /** Lets the user choose what [widgetId] shows. */
    fun choose(context: Context, widgetId: Int): PendingIntent = pending(
        context,
        WidgetChooserActivity.intent(context, widgetId).setData(address(widgetId, "choose")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
    )

    /**
     * Told when the launcher has placed the widget of [kind] the user asked for in the app. The
     * launcher's answer adds the id of the widget, so this one has to be mutable.
     */
    fun placed(context: Context, kind: WidgetKind, source: WidgetSource): PendingIntent {
        val target = WidgetSource.write(source)
        val intent = Intent(context, kind.provider).setAction(ACTION_PLACED).setData(address(0, "placed", target)).putExtra(EXTRA_SOURCE, target)
        val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(context, 0, intent, mutable or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /** An app that is already open is told ([MainActivity.onNewIntent]) instead of started a second time. */
    private fun app(context: Context, widgetId: Int, action: String, target: String? = null, extra: String = MainActivity.EXTRA_DOC_ID): PendingIntent = pending(
        context,
        Intent(context, MainActivity::class.java)
            .setAction(action)
            .setData(address(widgetId, action.substringAfterLast('.'), target.orEmpty()))
            .apply { if (target != null) putExtra(extra, target) }
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
    )

    private fun pending(context: Context, intent: Intent): PendingIntent =
        PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun address(widgetId: Int, vararg path: String): Uri =
        Uri.Builder().scheme("betternotes-widget").authority("$widgetId").apply { path.forEach(::appendPath) }.build()
}
