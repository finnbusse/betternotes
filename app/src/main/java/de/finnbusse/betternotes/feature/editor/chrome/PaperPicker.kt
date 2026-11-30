package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import de.finnbusse.betternotes.core.model.PageSpec

/**
 * Reusable paper chooser: template (with live previews), paper colour, line spacing and – when
 * [showSize] – page format and orientation. Stateless; used by the "new notebook" sheet of the
 * library and by the editor's page settings.
 */
@Composable
fun PaperPicker(
    spec: PageSpec,
    onSpecChange: (PageSpec) -> Unit,
    modifier: Modifier = Modifier,
    showSize: Boolean = true,
) = Unit
