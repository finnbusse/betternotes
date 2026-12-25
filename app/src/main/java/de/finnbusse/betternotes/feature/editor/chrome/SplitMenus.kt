package de.finnbusse.betternotes.feature.editor.chrome

import androidx.annotation.DrawableRes
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.feature.editor.SplitHost
import de.finnbusse.betternotes.feature.editor.SplitSide

/**
 * The menu of a tab. A notebook that lies in one of two halves ([side]) can be exchanged there, change
 * places with the other one or stay alone; any other tab can be laid into a half. Every tab can be
 * renamed and closed.
 *
 * @param alone it is the only tab
 */
@Composable
internal fun TabMenu(docId: String, side: SplitSide?, split: SplitHost?, alone: Boolean, onRename: () -> Unit, onClose: () -> Unit, onDone: () -> Unit) {
    fun act(what: () -> Unit): () -> Unit = {
        onDone()
        what()
    }
    PopoverMenu(width = 264.dp) {
        BnListGroup {
            if (split?.axis != null) {
                val stacked = split.isStacked
                if (side != null) {
                    MenuRow(stringResource(R.string.editor_split_another), icon = R.drawable.ms_library_books, onClick = act { split.choose(side) })
                    MenuRow(stringResource(R.string.editor_split_swap), icon = swapIcon(stacked), onClick = act(split::swap))
                    MenuRow(stringResource(R.string.editor_split_alone), icon = R.drawable.ms_crop_landscape, onClick = act { split.close(side.other) })
                } else if (alone) {
                    MenuRow(stringResource(R.string.editor_split_choose), icon = halfIcon(SplitSide.END, stacked), onClick = act { split.choose(SplitSide.END) })
                } else {
                    val names = if (split.isShown(docId)) LayOnSide else OpenOnSide
                    for (to in split.sidesFor(docId, tabs = 2)) {
                        MenuRow(stringResource(to.named(stacked, names)), icon = halfIcon(to, stacked), onClick = act { split.put(docId, to) })
                    }
                }
            }
            MenuRow(stringResource(R.string.action_rename), icon = R.drawable.ms_edit, onClick = act(onRename))
            MenuRow(stringResource(R.string.editor_tab_close), icon = R.drawable.ms_close, onClick = act(onClose))
        }
    }
}

/**
 * What the handle between two halves offers, in the order in which they lie: the first one alone,
 * both the other way round, the last one alone. A half that asks for a notebook cannot stay alone.
 *
 * @param byKey it was opened with a key, which goes on in it
 */
@Composable
internal fun DividerMenu(split: SplitHost, byKey: Boolean, onDone: () -> Unit) {
    val stacked = split.isStacked
    val first = remember { FocusRequester() }
    if (byKey) LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    val sides = SplitSide.entries.filter(split::canStayAlone)
    val gap = ChromeDefaults.PillPadding
    Row(Modifier.width((TileWidth + gap) * (sides.size + 1) + gap).padding(gap).focusRequester(first).focusGroup(), Arrangement.spacedBy(gap)) {
        val only = @Composable { side: SplitSide ->
            if (side in sides) {
                MenuTile(halfIcon(side, stacked), stringResource(side.named(stacked, OnlySide)), {
                    onDone()
                    split.close(side.other)
                }, description = stringResource(side.named(stacked, OnlySideHint)))
            }
        }
        only(SplitSide.START)
        MenuTile(swapIcon(stacked), stringResource(R.string.editor_split_swap_short), {
            onDone()
            split.swap()
        }, description = stringResource(R.string.editor_split_swap))
        only(SplitSide.END)
    }
}

/** As wide as a tile is, however many there are. */
private val TileWidth = 86.dp

private val OnlySide = intArrayOf(R.string.editor_split_only_left, R.string.editor_split_only_right, R.string.editor_split_only_top, R.string.editor_split_only_bottom)
internal val OnlySideHint = intArrayOf(R.string.editor_split_only_left_hint, R.string.editor_split_only_right_hint, R.string.editor_split_only_top_hint, R.string.editor_split_only_bottom_hint)
private val HalfIcon = intArrayOf(R.drawable.ms_splitscreen_left, R.drawable.ms_splitscreen_right, R.drawable.ms_splitscreen_top, R.drawable.ms_splitscreen_bottom)

@Composable
@DrawableRes
private fun halfIcon(side: SplitSide, stacked: Boolean): Int = side.named(stacked, HalfIcon)

@DrawableRes
private fun swapIcon(stacked: Boolean): Int = if (stacked) R.drawable.ms_swap_vert else R.drawable.ms_swap_horiz
