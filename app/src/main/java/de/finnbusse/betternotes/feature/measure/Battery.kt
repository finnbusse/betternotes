package de.finnbusse.betternotes.feature.measure

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.SystemClock
import androidx.core.content.ContextCompat

/** What the whole tablet has taken from its battery while it was not charging. */
internal class Battery(private val context: Context, private val clock: () -> Long = SystemClock::elapsedRealtime) {
    sealed interface Use {
        /** This tablet does not tell. */
        data object Unknown : Use

        /** Not long enough without the charger yet to say something. */
        data object TooShort : Use
        data class PerHour(val mAh: Double) : Use
    }

    private val manager = context.getSystemService(BatteryManager::class.java)
    private val plug = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = if (intent.action == Intent.ACTION_POWER_CONNECTED) pause() else resume()
    }

    /** Taken so far, µAh and ms, and where the stretch that is under way began. */
    private var taken = 0L
    private var during = 0L
    private var from: Int? = null
    private var since = 0L

    fun start() {
        ContextCompat.registerReceiver(
            context, plug,
            IntentFilter(Intent.ACTION_POWER_CONNECTED).apply { addAction(Intent.ACTION_POWER_DISCONNECTED) },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        if (!manager.isCharging) resume()
    }

    fun stop() {
        context.unregisterReceiver(plug)
        pause()
    }

    /** What the battery still holds, µAh; null when the tablet does not say. */
    private fun charge(): Int? = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER).takeIf { it > 0 }

    @Synchronized
    private fun resume() {
        from = charge()
        since = clock()
    }

    @Synchronized
    private fun pause() {
        val from = from ?: return
        val now = charge() ?: return
        taken += (from - now).coerceAtLeast(0)
        during += clock() - since
        this.from = null
    }

    @Synchronized
    fun use(): Use {
        val now = charge() ?: return Use.Unknown
        val from = from
        val taken = taken + if (from != null) (from - now).coerceAtLeast(0) else 0
        val during = during + if (from != null) clock() - since else 0
        return if (during < ENOUGH_MS) Use.TooShort else Use.PerHour(taken / 1_000.0 * HOUR_MS / during)
    }

    companion object {
        const val ENOUGH_MS = 15 * 60_000L
        private const val HOUR_MS = 3_600_000.0
    }
}
