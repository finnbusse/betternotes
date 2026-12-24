package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer

/**
 * What a half shows in which a notebook is still to be chosen: the open tabs and the library.
 * [beside] is the notebook in the other half; it can be chosen as well, to have two of its pages at once.
 */
@Composable
internal fun SplitChooser(beside: String, onPick: (docId: String) -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val library = LocalAppContainer.current.library
    val documents by remember(library) { library.observeDocuments() }.collectAsStateWithLifecycle(initialValue = null)
    val folders by remember(library) { library.observeFolders() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val tabs by remember(library) { library.observeTabs() }.collectAsStateWithLifecycle(initialValue = emptyList())
    Box(modifier, Alignment.Center) {
        NotebookPicker(
            count = 0,
            move = false,
            documents = documents,
            folders = folders,
            excludeDocId = "",
            onDismiss = onDismiss,
            onPick = { onPick(it.id) },
            title = stringResource(R.string.editor_split_open),
            openTabs = tabs.map { it.docId }.filter { it != beside },
            whiteboards = true,
        )
    }
}
