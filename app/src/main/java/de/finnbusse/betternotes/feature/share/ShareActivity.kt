package de.finnbusse.betternotes.feature.share

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.core.content.IntentCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.withStateAtLeast
import de.finnbusse.betternotes.MainActivity
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.appContainer
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.ui.theme.BetterNotesTheme

/**
 * Takes what another app shares, PDFs and pictures, and asks in a sheet over that app where it
 * shall go. A place is one tap; then the app opens there. Going back leaves no trace.
 */
class ShareActivity : ComponentActivity() {
    private lateinit var share: IncomingShare

    /** The sheet was closed when it was too late for that. */
    private var isLeft = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val before = savedInstanceState?.getString(STATE_SHARE)
        if (before == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) {
            // What was shared then has long arrived, or was not wanted.
            finishAndRemoveTask()
            return
        }
        val app = appContainer
        share = IncomingShare.of(app, before, uris(intent), intent.type)
        setContent {
            // Not before the real settings are known: a flash of the wrong colours would be seen.
            val settings by produceState<AppSettings?>(null) { value = app.settings.loaded() }
            settings?.let {
                BetterNotesTheme(it) {
                    CompositionLocalProvider(LocalAppContainer provides app) {
                        ShareSheet(share, onDismiss = ::leave)
                    }
                }
            }
            val stage = share.stage
            LaunchedEffect(stage) {
                when (stage) {
                    // Whoever has gone somewhere else meanwhile is not called back.
                    is ShareStage.Done -> lifecycle.withStateAtLeast(Lifecycle.State.STARTED) { open(stage.arrival) }
                    is ShareStage.Failed -> if (isLeft) finishAndRemoveTask()
                    else -> Unit
                }
            }
        }
    }

    private fun open(arrival: Arrival) {
        if (isFinishing) return
        ShareArrivals.of(appContainer).announce(arrival)
        share.handedOver(arrival)
        // Pictures go where the page is being looked at; new pages are turned to.
        startActivity(MainActivity.open(this, arrival.docId, arrival.pageIds.firstOrNull().takeIf { arrival.pictures.isEmpty() }))
        finishAndRemoveTask()
    }

    private fun leave() {
        if (share.discard()) finishAndRemoveTask() else isLeft = true
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::share.isInitialized) outState.putString(STATE_SHARE, share.id)
    }

    override fun onDestroy() {
        super.onDestroy()
        // Also when it was swept out of the recent apps.
        if (isFinishing && ::share.isInitialized) share.abandon()
    }

    private companion object {
        const val STATE_SHARE = "share"

        /** What [intent] hands over. Another app has written it: whatever is no address in it is not there. */
        fun uris(intent: Intent): List<Uri> = runCatching {
            val stream = when (intent.action) {
                Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
                Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty().filterNotNull()
                else -> emptyList()
            }
            stream.ifEmpty { intent.clipData?.let { clip -> List(clip.itemCount) { clip.getItemAt(it).uri }.filterNotNull() }.orEmpty() }
        }.getOrDefault(emptyList())
    }
}
