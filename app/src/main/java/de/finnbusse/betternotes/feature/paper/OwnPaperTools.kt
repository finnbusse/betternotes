package de.finnbusse.betternotes.feature.paper

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.model.OwnPaper
import de.finnbusse.betternotes.core.model.OwnSheet
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.feature.editor.chrome.ProgressLine
import de.finnbusse.betternotes.feature.library.components.ActionBelow
import de.finnbusse.betternotes.feature.pdf.ImportFailure
import de.finnbusse.betternotes.feature.pdf.NoOwnPapers
import de.finnbusse.betternotes.feature.pdf.OwnPapers
import de.finnbusse.betternotes.feature.pdf.PaperResult
import de.finnbusse.betternotes.feature.pdf.RemovedPaper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** What can be done with the own papers from where paper is chosen, and what is just being done. */
@Stable
internal class OwnPaperTools(
    private val papers: OwnPapers,
    /** Lives as long as the sheet: whoever closes it does not want the paper any more. */
    private val here: CoroutineScope,
    /** What was asked for is done, whether the sheet stays or not. */
    private val anyway: CoroutineScope,
    private val onSheet: (OwnSheet?) -> Unit,
) {
    val there: Boolean get() = papers !== NoOwnPapers

    /** How far the PDF is read that is being taken in. */
    var progress by mutableStateOf<Float?>(null)
        private set
    var failure by mutableStateOf<ImportFailure?>(null)
        private set

    /** The paper that was taken out last, and whether it was the chosen one. */
    var removed by mutableStateOf<Pair<RemovedPaper, Boolean>?>(null)
        private set

    fun add(uri: Uri) {
        if (progress != null) return
        settle()
        here.launch {
            progress = 0f
            try {
                when (val result = papers.add(uri) { done -> here.launch { if (progress != null) progress = done } }) {
                    is PaperResult.Added -> onSheet(result.paper.sheet)
                    is PaperResult.Failed -> failure = result.reason
                }
            } finally {
                progress = null
            }
        }
    }

    fun choose(sheet: OwnSheet) {
        onSheet(sheet)
        anyway.launch { papers.choose(sheet.paper, sheet.page) }
    }

    fun rename(paper: OwnPaper, name: String) {
        anyway.launch { papers.rename(paper.id, name) }
    }

    fun remove(paper: OwnPaper, chosen: Boolean) {
        settle()
        anyway.launch {
            val gone = papers.remove(paper.id) ?: return@launch
            removed = gone to chosen
            if (chosen) onSheet(null)
        }
    }

    fun undo() {
        val (gone, chosen) = removed ?: return
        removed = null
        anyway.launch {
            papers.putBack(gone)
            if (chosen) onSheet(gone.paper.sheet)
        }
    }

    /** What was said has been read, and what was taken out stays out. */
    fun settle() {
        failure = null
        removed?.let { (gone, _) -> anyway.launch { papers.forget(gone) } }
        removed = null
    }
}

/** [onSheet] is told the sheet to take, null when it has gone. */
@Composable
internal fun rememberOwnPaperTools(onSheet: (OwnSheet?) -> Unit): OwnPaperTools {
    val app = LocalAppContainer.current
    val here = rememberCoroutineScope()
    val latest by rememberUpdatedState(onSheet)
    val tools = remember(app) { OwnPaperTools(app.ownPapers, here, CoroutineScope(app.scope.coroutineContext + Dispatchers.Main.immediate)) { latest(it) } }
    DisposableEffect(tools) { onDispose { tools.settle() } }
    return tools
}

/** What the line below the kinds of paper says. */
private enum class PaperLine { OFFER, READING, REMOVED }

/** The way to a paper of one's own; while a PDF is read how far it is, and after a paper was taken out the way back. */
@Composable
internal fun OwnPaperLine(tools: OwnPaperTools, modifier: Modifier = Modifier) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(tools::add) }
    val scheme = MaterialTheme.colorScheme
    val line = when {
        tools.progress != null -> PaperLine.READING
        tools.removed != null -> PaperLine.REMOVED
        else -> PaperLine.OFFER
    }
    val name = tools.removed?.first?.paper?.name
    StepContent(line, modifier, sized = true) { shown ->
        when (shown) {
            PaperLine.READING -> ProgressLine(stringResource(R.string.paper_reading), tools.progress ?: 1f, Modifier.padding(vertical = 12.dp))
            PaperLine.REMOVED -> {
                val gone = remember { name.orEmpty() }
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.paper_removed, gone),
                        Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                        color = scheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    TextButton(tools::undo, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.action_undo)) }
                }
            }
            PaperLine.OFFER -> Column {
                ActionBelow(stringResource(R.string.paper_from_pdf), { picker.launch(arrayOf("application/pdf")) }, R.drawable.ms_upload_file)
                tools.failure?.let {
                    Text(
                        stringResource(it.title),
                        Modifier.padding(bottom = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        color = scheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

private val ImportFailure.title: Int
    get() = when (this) {
        ImportFailure.PASSWORD_PROTECTED -> R.string.library_import_locked_title
        ImportFailure.UNREADABLE -> R.string.library_import_unreadable_title
        ImportFailure.IO -> R.string.library_import_io_title
    }
