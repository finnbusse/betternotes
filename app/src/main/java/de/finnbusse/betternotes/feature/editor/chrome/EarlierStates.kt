package de.finnbusse.betternotes.feature.editor.chrome

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.data.EarlierState
import de.finnbusse.betternotes.core.data.StateRestored
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.ui.PageFileThumbnail
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.components.DelayedLoading
import de.finnbusse.betternotes.core.ui.components.EmptyState
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.canvas.SharedPages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Date

/** Days between the day of [then] and the day of [now]: 0 = the same day, 1 = the day before. */
internal fun daysBefore(then: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
    fun day(stamp: Long): LocalDate = Instant.ofEpochMilli(stamp).atZone(zone).toLocalDate()
    return ChronoUnit.DAYS.between(day(then), day(now))
}

/** When a state was written: "Today, 10:42", "Yesterday, 13:05", "12 December, 08:15". */
@Composable
internal fun stateTime(savedAt: Long, now: Long = System.currentTimeMillis()): String {
    val time = DateFormat.getTimeFormat(LocalContext.current).format(Date(savedAt))
    return when (daysBefore(savedAt, now)) {
        0L -> stringResource(R.string.undo_state_today, time)
        1L -> stringResource(R.string.undo_state_yesterday, time)
        else -> {
            val pattern = DateFormat.getBestDateTimePattern(LocalConfiguration.current.locales[0], "dMMMM")
            stringResource(R.string.undo_state_on_day, DateFormat.format(pattern, savedAt), time)
        }
    }
}

/** Whether [page] can go back to an earlier state; false until that is known. */
@Composable
internal fun hasEarlierStates(page: PageEntity?): Boolean {
    val history = LocalAppContainer.current.pageHistory
    val some by produceState(false, page?.id, page?.thumbVersion) {
        value = page != null && history.of(page.docId, page.id).isNotEmpty()
    }
    return some
}

/** The earlier states of one page as a sheet of their own. */
@Composable
internal fun EarlierStatesSheet(page: PageEntity, onDismiss: () -> Unit, onRestored: (before: EarlierState?, message: String) -> Unit) {
    EditorSheet(onDismiss) { EarlierStatesContent(page, onBack = null, onRestored) }
}

/**
 * How [page] looked before, newest first: large previews with their time. A tap shows one of them
 * as large as it gets, with the one button that brings it back. [onRestored] gets the state the
 * page had until then (null when it was empty) and what to tell about it.
 */
@Composable
internal fun EarlierStatesContent(
    page: PageEntity,
    onBack: (() -> Unit)?,
    onRestored: (before: EarlierState?, message: String) -> Unit,
    modifier: Modifier = Modifier,
    initialState: EarlierState? = null,
) {
    val app = LocalAppContainer.current
    val haptics = rememberChromeHaptics()
    val states by produceState<List<EarlierState>?>(null, page.id, page.thumbVersion) {
        value = app.pageHistory.of(page.docId, page.id)
    }
    var opened by remember { mutableStateOf(initialState) }
    var restoring by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<Int?>(null) }
    val list = rememberLazyGridState()

    fun restore(state: EarlierState, message: String) {
        restoring = true
        failure = null
        // Runs to its end, even when the sheet closes meanwhile.
        app.scope.launch(Dispatchers.Main.immediate) {
            // What is just being typed is part of the present state, which is kept.
            SharedPages.finishTyping(page.docId, listOf(page.id))
            when (val result = app.pageHistory.restore(state)) {
                is StateRestored.Done -> {
                    haptics.confirm()
                    onRestored(result.before, message)
                }
                StateRestored.NoRoom -> failure = R.string.undo_state_no_room
                StateRestored.Failed -> failure = R.string.undo_state_failed
            }
            restoring = false
        }
    }

    BackHandler(enabled = opened != null) { opened = null }
    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    AnimatedContent(
        targetState = opened,
        modifier = modifier,
        transitionSpec = { fadeIn(effects) togetherWith fadeOut(effects) },
        label = "earlierState",
    ) { state ->
        if (state == null) {
            Column {
                StatesHeader(stringResource(R.string.undo_states), onBack)
                val shown = states
                when {
                    shown == null -> DelayedLoading(Modifier.fillMaxWidth().heightIn(min = 240.dp))
                    shown.isEmpty() -> Box(Modifier.fillMaxWidth().heightIn(min = 280.dp), Alignment.Center) {
                        EmptyState(
                            icon = R.drawable.ms_history,
                            title = stringResource(R.string.undo_states_none_title),
                            message = stringResource(R.string.undo_states_none_text),
                            titleStyle = MaterialTheme.typography.titleMediumEmphasized,
                        )
                    }
                    else -> {
                        Text(
                            stringResource(R.string.undo_states_text),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp),
                        )
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(168.dp),
                            state = list,
                            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(shown, key = { it.keptAt }) { item ->
                                StateCell(page, item) {
                                    failure = null
                                    opened = item
                                }
                            }
                        }
                    }
                }
            }
        } else {
            val time = stateTime(state.savedAt)
            val message = stringResource(R.string.undo_state_restored, time)
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                StatesHeader(time, onBack = { opened = null })
                // The paper takes the room the header and the button leave.
                Box(Modifier.weight(1f, fill = false).fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), Alignment.Center) {
                    StatePicture(page, state, widthPx = 1080, corner = 16.dp)
                }
                failure?.let {
                    Text(
                        stringResource(it),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                    )
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp), horizontalArrangement = Arrangement.End) {
                    PrimaryButton(stringResource(R.string.undo_state_restore), { restore(state, message) }, enabled = !restoring)
                }
            }
        }
    }
}

@Composable
private fun StatesHeader(title: String, onBack: (() -> Unit)?) {
    Row(Modifier.padding(start = if (onBack != null) 12.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) BnIconButton(R.drawable.ms_arrow_back, stringResource(R.string.action_back), onBack)
        SheetHeader(title, Modifier.weight(1f))
    }
}

@Composable
private fun StateCell(page: PageEntity, state: EarlierState, onClick: () -> Unit) {
    Column(
        Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(BnTheme.card)
            .clickable(onClick = onClick)
            .padding(10.dp),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(if (page.isInfinite) 4f / 3f else 0.74f), Alignment.Center) {
            StatePicture(page, state, widthPx = 480, corner = 12.dp)
        }
        Text(
            stateTime(state.savedAt),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 10.dp, bottom = 2.dp),
        )
    }
}

@Composable
private fun StatePicture(page: PageEntity, state: EarlierState, widthPx: Int, corner: Dp) {
    val aspect = if (page.isInfinite) 4f / 3f else (page.width / page.height).coerceIn(0.5f, 2f)
    val shape = RoundedCornerShape(corner)
    val shadow = Color.Black.copy(alpha = 0.08f)
    PageFileThumbnail(
        key = "${state.pageId}_${state.savedAt}_${state.keptAt}",
        page = page,
        files = listOf(state.file),
        modifier = Modifier.aspectRatio(aspect).shadow(1.dp, shape, ambientColor = shadow, spotColor = shadow).clip(shape),
        widthPx = widthPx,
        // A whiteboard is as large as what is on it: all of that is shown.
        contentScale = if (page.isInfinite) ContentScale.Fit else ContentScale.Crop,
    )
}
