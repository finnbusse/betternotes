package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.layout.layout
import android.graphics.Bitmap
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperSize
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.ui.components.BnChip
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.library.components.FieldLabel
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private const val PtPerMm = 72f / 25.4f

/** Ruling distances (pt) offered for [template]; empty when the template has no adjustable spacing. */
internal fun spacingPresets(template: PaperTemplate): List<Float> = when (template) {
    PaperTemplate.RULED, PaperTemplate.RULED_MARGIN, PaperTemplate.CORNELL -> listOf(7f, 9f, 11f)
    PaperTemplate.GRID, PaperTemplate.GRID_MARGIN, PaperTemplate.DOTTED -> listOf(4f, 5f, 7f)
    PaperTemplate.ISOMETRIC -> listOf(5f, 6f, 8f)
    PaperTemplate.MUSIC -> listOf(1.6f, 2f, 2.4f)
    PaperTemplate.BLANK, PaperTemplate.GRAPH_MM -> emptyList()
}.map { it * PtPerMm }

/** "9" or "1,6" – a spacing in pt as millimetres without trailing zeros. */
internal fun spacingMillimetres(spacingPt: Float): String {
    val mm = (spacingPt / PtPerMm * 10f).roundToInt() / 10f
    return if (mm == mm.toInt().toFloat()) mm.toInt().toString() else String.format(Locale.getDefault(), "%.1f", mm)
}

/** The page format matching [spec] in either orientation, or null for custom sizes. */
internal fun paperSizeOf(spec: PageSpec): PaperSize? = PaperSize.entries.firstOrNull { size ->
    (abs(size.width - spec.width) < 1f && abs(size.height - spec.height) < 1f) ||
        (abs(size.height - spec.width) < 1f && abs(size.width - spec.height) < 1f)
}

@StringRes
internal fun templateLabel(template: PaperTemplate): Int = when (template) {
    PaperTemplate.BLANK -> R.string.template_blank
    PaperTemplate.RULED -> R.string.template_ruled
    PaperTemplate.RULED_MARGIN -> R.string.template_ruled_margin
    PaperTemplate.GRID -> R.string.template_grid
    PaperTemplate.GRID_MARGIN -> R.string.template_grid_margin
    PaperTemplate.DOTTED -> R.string.template_dotted
    PaperTemplate.CORNELL -> R.string.template_cornell
    PaperTemplate.GRAPH_MM -> R.string.template_graph_mm
    PaperTemplate.ISOMETRIC -> R.string.template_isometric
    PaperTemplate.MUSIC -> R.string.template_music
}

@StringRes
private fun sizeLabel(size: PaperSize): Int = when (size) {
    PaperSize.A4 -> R.string.editor_paper_size_a4
    PaperSize.A5 -> R.string.editor_paper_size_a5
    PaperSize.A3 -> R.string.editor_paper_size_a3
    PaperSize.LETTER -> R.string.editor_paper_size_letter
    PaperSize.TABLET -> R.string.editor_paper_size_tablet
    PaperSize.SQUARE -> R.string.editor_paper_size_square
}

/**
 * Reusable paper chooser: template (with live previews), paper colour, line spacing and – when
 * [showSize] – page format and orientation. Stateless; used by the "new notebook" sheet of the
 * library and by the editor's page settings.
 *
 * Built for an edge-to-edge sheet: sections are inset by [contentPadding]. Inside a sheet that
 * already pads its content (library sheets), pass `contentPadding = 0.dp` and that padding as
 * [bleed], so the template row still runs to the sheet edges.
 */
@Composable
fun PaperPicker(
    spec: PageSpec,
    onSpecChange: (PageSpec) -> Unit,
    modifier: Modifier = Modifier,
    showSize: Boolean = true,
    contentPadding: Dp = 24.dp,
    bleed: Dp = 0.dp,
) {
    val haptics = rememberChromeHaptics()
    val inset = Modifier.padding(horizontal = contentPadding)
    Column(modifier) {
        Column {
            FieldLabel(stringResource(R.string.editor_paper_template), inset)
            LazyRow(
                // Starts where the chosen template can be seen, with the one before it.
                state = rememberLazyListState((PaperTemplate.entries.indexOf(spec.template) - 1).coerceAtLeast(0)),
                modifier = Modifier.bleed(bleed),
                contentPadding = PaddingValues(horizontal = contentPadding + bleed),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(PaperTemplate.entries, key = { it.name }) { template ->
                    TemplateCard(
                        template = template,
                        spec = spec,
                        selected = template == spec.template,
                        onClick = {
                            haptics.tick()
                            onSpecChange(spec.copy(template = template, spacing = template.defaultSpacing))
                        },
                    )
                }
            }
        }
        Column(inset) {
            FieldLabel(stringResource(R.string.editor_paper_color))
            PaperColorRow(spec.paperColor, { onSpecChange(spec.copy(paperColor = it)) })
        }
        val presets = remember(spec.template) { spacingPresets(spec.template) }
        if (presets.isNotEmpty()) {
            Column(inset) {
                FieldLabel(stringResource(R.string.editor_paper_spacing))
                val nearest = presets.minByOrNull { abs(it - spec.spacing) } ?: presets.first()
                ConnectedChoice(
                    choices = presets.map { Choice(it, stringResource(R.string.editor_paper_mm, spacingMillimetres(it))) },
                    selected = nearest,
                    onSelect = { onSpecChange(spec.copy(spacing = it)) },
                    modifier = Modifier.widthIn(max = 420.dp).fillMaxWidth(),
                )
            }
        }
        if (showSize) {
            Column(inset) {
                FieldLabel(stringResource(R.string.editor_paper_format))
                val current = paperSizeOf(spec)
                val landscape = spec.width > spec.height
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PaperSize.entries.forEach { size ->
                        BnChip(
                            label = stringResource(sizeLabel(size)),
                            selected = size == current,
                            onClick = {
                                haptics.tick()
                                val (w, h) = if (landscape && size != PaperSize.SQUARE) size.landscape() else size.width to size.height
                                onSpecChange(spec.copy(width = w, height = h))
                            },
                            neutral = true,
                        )
                    }
                }
                if (current != PaperSize.SQUARE) {
                    Spacer(Modifier.height(8.dp))
                    ConnectedChoice(
                        choices = listOf(
                            Choice(false, stringResource(R.string.editor_paper_portrait)),
                            Choice(true, stringResource(R.string.editor_paper_landscape)),
                        ),
                        selected = landscape,
                        onSelect = { toLandscape ->
                            if (toLandscape != landscape) onSpecChange(spec.copy(width = spec.height, height = spec.width))
                        },
                        modifier = Modifier.widthIn(max = 420.dp).fillMaxWidth(),
                    )
                }
            }
        }
    }
}

/** The colours of paper as a row of [ColorSwatch]es, the first of them on the edge of its label. */
@Composable
internal fun PaperColorRow(selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val haptics = rememberChromeHaptics()
    FlowRow(
        modifier.offset(x = -swatchInset(PaperDot, 48.dp)),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        PaperColors.all.forEach { color ->
            ColorSwatch(
                color = color,
                selected = color == selected,
                onClick = {
                    haptics.tick()
                    onSelect(color)
                },
                label = stringResource(paperColorLabel(color)),
                dotSize = PaperDot,
                width = 48.dp,
                height = 48.dp,
            )
        }
    }
}

/** Paper is lighter than ink: its dots are larger. */
private val PaperDot = 30.dp

/** What a colour of [PaperColors.all] is called. */
@StringRes
internal fun paperColorLabel(color: Int): Int = when (color) {
    PaperColors.WHITE -> R.string.editor_paper_white
    PaperColors.IVORY -> R.string.editor_paper_ivory
    PaperColors.SAND -> R.string.editor_paper_sand
    PaperColors.MINT -> R.string.editor_paper_mint
    PaperColors.SKY -> R.string.editor_paper_sky
    PaperColors.ROSE -> R.string.editor_paper_rose
    PaperColors.MIST -> R.string.editor_paper_mist
    PaperColors.SLATE -> R.string.editor_paper_slate
    else -> R.string.editor_paper_ink
}

/** Widens the element by [amount] on both sides, so it runs under the parent's padding to its edges. */
internal fun Modifier.bleed(amount: Dp): Modifier = if (amount <= 0.dp) this else layout { measurable, constraints ->
    if (!constraints.hasBoundedWidth) return@layout measurable.measure(constraints).let { layout(it.width, it.height) { it.place(0, 0) } }
    val extra = amount.roundToPx() * 2
    val placeable = measurable.measure(constraints.copy(minWidth = constraints.minWidth + extra, maxWidth = constraints.maxWidth + extra))
    layout(placeable.width - extra, placeable.height) { placeable.place(-extra / 2, 0) }
}

/** A small sheet of paper showing [template] the way the page will look, rendered by the real rasteriser. */
@Composable
private fun TemplateCard(template: PaperTemplate, spec: PageSpec, selected: Boolean, onClick: () -> Unit) {
    val rasterizer = LocalAppContainer.current.rasterizer
    // Whiteboards have no page size; preview them on a 4:3 sheet.
    val width = if (spec.width > 0f) spec.width else 600f
    val height = if (spec.height > 0f) spec.height else 450f
    val spacing = if (template == spec.template) spec.spacing else template.defaultSpacing
    val bitmap by produceState<Bitmap?>(null, template, spec.paperColor, spacing, width, height) {
        value = runCatching {
            rasterizer.render(
                PageEntity(
                    id = "paper-preview-${template.name}",
                    docId = "",
                    position = 0,
                    width = width,
                    height = height,
                    template = template,
                    paperColor = spec.paperColor,
                    spacing = spacing,
                    createdAt = 0,
                    modifiedAt = 0,
                ),
                widthPx = 280,
            )
        }.getOrNull()
    }
    Column(
        Modifier
            .width(104.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(if (selected) BnTheme.cardSelected else BnTheme.card)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.fillMaxWidth().height(110.dp), Alignment.Center) {
            Box(
                Modifier
                    .aspectRatio((width / height).coerceIn(0.5f, 2f))
                    .shadow(1.dp, RoundedCornerShape(8.dp), ambientColor = Color.Black.copy(alpha = 0.08f), spotColor = Color.Black.copy(alpha = 0.08f))
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(spec.paperColor)),
            ) {
                bitmap?.let { rendered ->
                    Image(
                        bitmap = remember(rendered) { rendered.asImageBitmap() },
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.FillBounds,
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(templateLabel(template)),
            style = if (selected) MaterialTheme.typography.labelMediumEmphasized else MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            minLines = 2,
            textAlign = TextAlign.Center,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
