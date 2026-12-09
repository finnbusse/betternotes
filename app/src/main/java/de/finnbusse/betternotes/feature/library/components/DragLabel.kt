package de.finnbusse.betternotes.feature.library.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.feature.library.LibraryDragState
import kotlin.math.roundToInt

/**
 * The small floating label that follows the finger while documents are dragged onto a folder.
 * Its position is read in the layout phase only, so moving the finger does not recompose.
 */
@Composable
fun DragLabel(state: LibraryDragState) {
    val payload = state.payload ?: return
    var origin by remember { mutableStateOf(Offset.Zero) }
    Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() }) {
        BnFloatingSurface(
            Modifier.offset {
                val p = state.pointer - origin
                // Up and to the right of the finger, so the target under it stays visible.
                IntOffset((p.x + 16.dp.toPx()).roundToInt(), (p.y - 56.dp.toPx()).roundToInt())
            },
        ) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp).widthIn(max = 280.dp), verticalAlignment = Alignment.CenterVertically) {
                BnIcon(R.drawable.ms_drive_file_move, null, Modifier.size(18.dp), MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(10.dp))
                Text(
                    payload.title ?: pluralStringResource(R.plurals.library_drag_documents, payload.ids.size, payload.ids.size),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
