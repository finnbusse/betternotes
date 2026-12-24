package de.finnbusse.betternotes.feature.editor.chrome.rows

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.feature.editor.chrome.MenuRow

/**
 * "Platz schaffen": the last row of the menu of a long press on the page and of the options of the
 * lasso. Whoever shows it has called `MakeRoom.look` before, and waited for `MakeRoom.looked` so
 * that the menu does not grow while it opens. It is there only while `MakeRoom.canOpen` is true.
 * [onClick] closes the menu and calls `MakeRoom.open`, in this order and at once: the line comes in
 * the frame in which the menu begins to go.
 */
@Composable
internal fun MakeRoomRow(onClick: () -> Unit, modifier: Modifier = Modifier) {
    MenuRow(stringResource(R.string.room_make), modifier, icon = R.drawable.ms_height, onClick = onClick)
}
