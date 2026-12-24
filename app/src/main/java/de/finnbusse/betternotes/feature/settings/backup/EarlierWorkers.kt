package de.finnbusse.betternotes.feature.settings.backup

import android.content.Context
import androidx.work.WorkerParameters
import de.finnbusse.betternotes.app.Network
import de.finnbusse.betternotes.app.UpkeepWork

// Work that version 1.2.1 or an earlier one has queued names these classes. It is started once after
// the update and does what is to be done, like any other.

class TabletCopyWorker(context: Context, params: WorkerParameters) : UpkeepWorker(context, params) {
    override val work get() = UpkeepWork.DUE
}

/** It waited for the network the user allows, whichever that was. */
class ServerBackupWorker(context: Context, params: WorkerParameters) : UpkeepWorker(context, params) {
    override val work get() = UpkeepWork.SERVER
    override val network get() = Network.UNMETERED
}
