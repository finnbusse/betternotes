package de.finnbusse.betternotes.feature.measure

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.annotation.RequiresApi
import de.finnbusse.betternotes.BuildConfig
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.UpkeepJob
import de.finnbusse.betternotes.core.Count
import java.text.NumberFormat

/** One number and what it is; [note] says what has to be known to read it. */
internal data class Line(val what: String, val value: String, val note: String? = null)

internal data class Section(val title: String, val lines: List<Line>)

/** The numbers in words, the same on the page and in the text that is shared. */
internal class MeasuredText(private val context: Context) {
    private val numbers = NumberFormat.getIntegerInstance(context.resources.configuration.locales[0])
    private val fine = NumberFormat.getNumberInstance(context.resources.configuration.locales[0]).apply {
        minimumFractionDigits = 1
        maximumFractionDigits = 1
    }

    fun sections(m: Measurement): List<Section> {
        val result = m.Result()
        return listOf(writing(m.frames), processor(result), battery(m.battery.use()), background(result))
    }

    /** The whole as text: the app, the tablet and numbers, nothing of what was written. */
    fun share(m: Measurement, refreshRate: Float): String = buildString {
        appendLine("BetterNotes ${BuildConfig.VERSION_NAME}")
        appendLine("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, ${numbers.format(refreshRate.toDouble())} Hz")
        appendLine(context.getString(R.string.measure_lasted, seconds(m.lasted())))
        for (section in sections(m)) {
            appendLine()
            appendLine(section.title)
            for (line in section.lines) appendLine(listOfNotNull("${line.what}: ${line.value}", line.note).joinToString(" · "))
        }
    }.trimEnd()

    private fun writing(frames: Frames): Section {
        val n = frames.total.count
        return Section(
            text(R.string.measure_writing),
            listOf(
                Line(text(R.string.measure_frames), numbers.format(n)),
                Line(text(R.string.measure_late), if (n == 0) numbers.format(0) else "${numbers.format(frames.late)} (${fine.format(100.0 * frames.late / n)}\u00A0%)"),
                Line(text(R.string.measure_frame_time), shares(frames.total), text(R.string.measure_shares)),
                Line(text(R.string.measure_graphics), shares(frames.graphics), text(R.string.measure_shares)),
                Line(text(R.string.measure_behind), shares(frames.behind), text(R.string.measure_estimate)),
                Line(text(R.string.measure_behind_predicted), shares(frames.behindPredicted), text(R.string.measure_estimate)),
            ),
        )
    }

    private fun processor(result: Measurement.Result) = Section(
        text(R.string.measure_processor),
        Part.entries.map { Line(text(it.label), seconds(result.threadMs(it))) } + listOf(
            Line(text(R.string.measure_of_it_saving), seconds(result.busyMs(Count.SAVE))),
            Line(text(R.string.measure_of_it_reading), seconds(result.busyMs(Count.PAGE_READ))),
            Line(text(R.string.measure_of_it_archives), seconds(result.busyMs(Count.ARCHIVE_BYTES))),
        ),
    )

    private fun battery(use: Battery.Use) = Section(
        text(R.string.measure_battery),
        listOf(
            when (use) {
                Battery.Use.Unknown -> Line(text(R.string.measure_per_hour), NOTHING, text(R.string.measure_battery_unknown))
                Battery.Use.TooShort -> Line(text(R.string.measure_per_hour), NOTHING, text(R.string.measure_battery_short))
                is Battery.Use.PerHour -> Line(text(R.string.measure_per_hour), "${numbers.format(use.mAh)}\u00A0mAh", text(R.string.measure_battery_whole))
            },
        ),
    )

    private fun background(result: Measurement.Result) = Section(
        text(R.string.measure_background),
        listOf(
            Line(text(R.string.measure_saves), numbers.format(result[Count.SAVE])),
            Line(text(R.string.measure_page_bytes), size(result.pageBytes)),
            Line(text(R.string.measure_forced), numbers.format(result.forced)),
            Line(text(R.string.measure_commits), numbers.format(result.commits)),
            Line(text(R.string.measure_lines_read), numbers.format(result[Count.LINE])),
            Line(text(R.string.measure_requests), numbers.format(result[Count.REQUEST])),
            Line(text(R.string.measure_sent), size(result[Count.SENT_BYTES])),
        ) + result.work.map { work ->
            val job = UpkeepJob.entries.firstOrNull { it.name == work.name }
            Line(if (job == null) work.name else text(job.label), listOf(time(work.at), seconds(work.ms), size(work.bytes)).joinToString(" · "))
        } + if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ends() else emptyList(),
    )

    /** Why the last processes of the app came to their end. */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun ends(): List<Line> = context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, ENDS).map { end ->
        val why = when (end.reason) {
            ApplicationExitInfo.REASON_LOW_MEMORY -> R.string.measure_end_memory
            ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE -> R.string.measure_end_crash
            ApplicationExitInfo.REASON_ANR -> R.string.measure_end_silent
            ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED -> R.string.measure_end_user
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> R.string.measure_end_resources
            else -> R.string.measure_end_other
        }
        Line(text(R.string.measure_end), "${text(why)} · ${DateUtils.formatDateTime(context, end.timestamp, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)}")
    }

    private fun shares(of: Histogram): String =
        if (of.count == 0) NOTHING else listOf(0.5, 0.95, 0.99).joinToString(" / ") { fine.format(of.below(it)) } + "\u00A0ms"

    private fun seconds(ms: Long): String = if (ms < 60_000) "${fine.format(ms / 1_000.0)}\u00A0s" else "${numbers.format(ms / 60_000)}\u00A0min ${numbers.format(ms / 1_000 % 60)}\u00A0s"
    private fun size(bytes: Long): String = Formatter.formatShortFileSize(context, bytes)
    private fun time(at: Long): String = DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_TIME)
    private fun text(id: Int): String = context.getString(id)

    private val Part.label: Int
        get() = when (this) {
            Part.MAIN -> R.string.measure_part_main
            Part.DRAWING -> R.string.measure_part_drawing
            Part.TILES -> R.string.measure_part_tiles
            Part.IMAGES -> R.string.measure_part_images
            Part.SELECTION -> R.string.measure_part_selection
            Part.PDF -> R.string.measure_part_pdf
            Part.REST -> R.string.measure_part_rest
        }

    private val UpkeepJob.label: Int
        get() = when (this) {
            UpkeepJob.DATABASE -> R.string.measure_job_database
            UpkeepJob.COPY -> R.string.measure_job_copy
            UpkeepJob.SERVER -> R.string.measure_job_server
            UpkeepJob.FOLDER -> R.string.measure_job_folder
            UpkeepJob.INDEX -> R.string.measure_job_index
            UpkeepJob.CHECK -> R.string.measure_job_check
        }

    private companion object {
        const val NOTHING = "–"
        const val ENDS = 5
    }
}
