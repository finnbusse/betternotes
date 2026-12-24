package de.finnbusse.betternotes.feature.handwriting

import android.content.Context
import androidx.work.WorkerParameters
import de.finnbusse.betternotes.feature.settings.backup.UpkeepWorker

/** What version 1.2.1 has queued for the charger names this class, see `EarlierWorkers.kt`. */
class IndexBacklogWorker(context: Context, params: WorkerParameters) : UpkeepWorker(context, params)
