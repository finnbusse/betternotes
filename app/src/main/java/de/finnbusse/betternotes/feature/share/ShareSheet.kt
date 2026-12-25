package de.finnbusse.betternotes.feature.share

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.DelayedLoading
import de.finnbusse.betternotes.feature.editor.chrome.NotebookPickerDialog
import de.finnbusse.betternotes.feature.editor.chrome.NotebookThumbnail
import de.finnbusse.betternotes.feature.editor.chrome.PickerRow
import de.finnbusse.betternotes.feature.editor.chrome.ProgressLine
import de.finnbusse.betternotes.feature.library.components.LibrarySheet
import de.finnbusse.betternotes.feature.pdf.ImportFailure
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/** What the sheet shows, in the order in which it comes. */
private enum class ShareStep { LOADING, PLACES, WORKING, FAILED }

/**
 * Asks where [share] shall go. One tap answers it; going back leaves everything as it was
 * ([onDismiss], once the sheet is out of sight).
 */
@Composable
internal fun ShareSheet(share: IncomingShare, onDismiss: () -> Unit) {
    val app = LocalAppContainer.current
    val documents by remember(app) { documentsOnceReady(app) }.collectAsState(null)
    val stage = share.stage
    // The sheet comes with its rows in it, unless they keep everybody waiting.
    var late by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(LATE_MS)
        late = true
    }
    var shown by remember { mutableStateOf(false) }
    if (stage is ShareStage.Failed || stage !is ShareStage.Done && (late || share.isKnown && documents != null)) shown = true
    if (!shown) return

    // Most are there before anybody could read how far they are.
    var slow by remember { mutableStateOf(false) }
    LaunchedEffect(stage == ShareStage.Working) {
        slow = false
        if (stage != ShareStage.Working) return@LaunchedEffect
        delay(SLOW_MS)
        slow = true
    }
    val failed = remember { mutableStateOf<ShareStage.Failed?>(null) }
    if (stage is ShareStage.Failed) failed.value = stage
    val step = when {
        stage is ShareStage.Failed -> ShareStep.FAILED
        slow -> ShareStep.WORKING
        documents == null || !share.isKnown -> ShareStep.LOADING
        else -> ShareStep.PLACES
    }
    var picking by rememberSaveable { mutableStateOf(false) }

    val why = failed.value?.why
    LibrarySheet(stringResource(if (step == ShareStep.FAILED) failureTitle(why) else R.string.share_title), onDismiss) {
        StepContent(step, Modifier.weight(1f, fill = false), depth = { it.ordinal }) { shownStep ->
            Column(Modifier.fillMaxWidth()) {
                when (shownStep) {
                    ShareStep.LOADING -> DelayedLoading(Modifier.fillMaxWidth().height(160.dp))
                    ShareStep.PLACES -> Places(share, documents.orEmpty(), onOther = { picking = true })
                    ShareStep.WORKING -> ProgressLine(stringResource(R.string.share_working), share.progress, Modifier.padding(bottom = 8.dp))
                    ShareStep.FAILED -> Failure(why, onDismiss)
                }
            }
        }
    }
    if (picking && step == ShareStep.PLACES) {
        NotebookPickerDialog(
            count = 0,
            move = false,
            excludeDocId = "",
            onDismiss = { picking = false },
            onPick = {
                picking = false
                share.choose(SharePlace.of(it))
            },
            title = stringResource(R.string.share_other_title),
            whiteboards = share.pictures > 0,
        )
    }
}

@Composable
private fun ColumnScope.Places(share: IncomingShare, documents: List<DocumentEntity>, onOther: () -> Unit) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Text(
        when {
            share.offered > IncomingShare.MAX_FILES -> stringResource(R.string.share_files_first, IncomingShare.MAX_FILES, share.offered)
            share.offered == 1 -> share.names.firstOrNull().orEmpty()
            else -> pluralStringResource(R.plurals.share_files, share.offered, share.offered)
        },
        style = MaterialTheme.typography.bodyMedium,
        color = quiet,
        maxLines = 1,
        overflow = TextOverflow.MiddleEllipsis,
    )
    Spacer(Modifier.height(16.dp))
    val likely = remember(documents, share.pictures) { SharePlace.likely(documents, share.pictures) }
    BnListGroup(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
        likely.forEach { place ->
            val choose = { share.choose(place) }
            when (place) {
                is SharePlace.After -> PickerRow(RowShape, titleOf(place.document), place.position.takeIf { it > 0 }?.let { stringResource(R.string.share_after_page, it) }, choose) { NotebookThumbnail(place.document) }
                is SharePlace.On if place.document.type == DocumentType.WHITEBOARD -> PickerRow(RowShape, titleOf(place.document), stringResource(R.string.share_on_board), choose) { NotebookThumbnail(place.document) }
                is SharePlace.On -> PickerRow(RowShape, stringResource(R.string.share_on_page, place.index + 1), null, choose) { BnIcon(R.drawable.ms_image, null, Modifier.size(22.dp), quiet) }
                SharePlace.NewNotebook -> Unit
            }
        }
        PickerRow(RowShape, stringResource(R.string.library_new_notebook), null, { share.choose(SharePlace.NewNotebook) }) { BnIcon(R.drawable.ms_add, null, Modifier.size(22.dp), quiet) }
        val offered = likely.mapNotNullTo(HashSet()) { place -> (place as? SharePlace.After)?.document?.id ?: (place as? SharePlace.On)?.document?.id }
        if (documents.any { it.id !in offered && (share.pictures > 0 || it.type != DocumentType.WHITEBOARD) }) {
            PickerRow(RowShape, stringResource(R.string.share_other), null, onOther) { BnIcon(R.drawable.ms_docs, null, Modifier.size(22.dp), quiet) }
        }
    }
}

@Composable
private fun ColumnScope.Failure(why: SharedFile.LeftOut?, onClose: () -> Unit) {
    val text = when (why?.reason) {
        ImportFailure.PASSWORD_PROTECTED -> R.string.library_import_locked_text
        ImportFailure.UNREADABLE -> R.string.library_import_unreadable_text.takeIf { !why.isPicture }
        ImportFailure.IO, null -> R.string.library_import_io_text
    }
    if (text != null) Text(stringResource(text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(20.dp))
    TextButton(onClick = onClose, shapes = ButtonDefaults.shapes(), modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.action_close)) }
}

private fun failureTitle(why: SharedFile.LeftOut?): Int = when (why?.reason) {
    ImportFailure.PASSWORD_PROTECTED -> R.string.library_import_locked_title
    ImportFailure.UNREADABLE -> R.string.library_import_unreadable_title
    ImportFailure.IO, null -> R.string.library_import_io_title
}

@Composable
private fun titleOf(document: DocumentEntity): String = document.title.ifBlank { stringResource(R.string.editor_untitled) }

/** The documents as soon as the library may be opened; nothing is read before. */
private fun documentsOnceReady(app: AppContainer): Flow<List<DocumentEntity>> = flow {
    app.awaitLibrary()
    emitAll(app.library.observeDocuments())
}

private val RowShape = RoundedCornerShape(6.dp)
private const val LATE_MS = 700L
private const val SLOW_MS = 300L
