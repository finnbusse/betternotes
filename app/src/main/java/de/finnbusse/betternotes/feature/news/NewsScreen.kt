package de.finnbusse.betternotes.feature.news

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.ui.SheetHost
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.BnListRow
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.library.components.HeaderButton
import de.finnbusse.betternotes.feature.library.components.LocalShellChrome
import de.finnbusse.betternotes.feature.library.components.PaneHeader
import de.finnbusse.betternotes.feature.measure.MeasuringSheet
import de.finnbusse.betternotes.feature.settings.onHeld
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * What every version brought, the newest first: a page of the settings. A tap on an entry shows it. [onBack] is null
 * where the menu of the settings stands beside it. The number of the running version was held for a while: [onDebugging].
 */
@Composable
internal fun NewsScreen(onBack: (() -> Unit)?, onDebugging: () -> Unit, modifier: Modifier = Modifier) {
    val app = LocalAppContainer.current
    val now = app.news.now
    val releases = remember(now) { News.until(now) }
    val chrome = LocalShellChrome.current
    // Which feature is open, by its id: that outlives the app being put aside.
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    var measures by rememberSaveable { mutableStateOf(false) }

    Column(modifier.fillMaxSize()) {
        PaneHeader(
            title = stringResource(R.string.news_title),
            navigation = onBack?.let { back -> { HeaderButton(R.drawable.ms_arrow_back, stringResource(R.string.action_back), back) } },
        )
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val room = maxWidth - chrome.contentPadding * 2
            val aside = room >= AsideFrom
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = chrome.contentPadding, end = chrome.contentPadding, top = 4.dp, bottom = 40.dp),
            ) {
                itemsIndexed(releases, key = { _, release -> release.version.toString() }) { at, release ->
                    Column(Modifier.widthIn(max = MaxWidth)) {
                        if (at > 0) Spacer(Modifier.height(if (aside) 36.dp else 32.dp))
                        // Seven taps on the version that is running open the measuring page.
                        val number = if (at == 0) Modifier.onHeld(onDebugging).onSevenTaps { measures = true } else Modifier
                        if (aside) {
                            Row {
                                Column(Modifier.width(NumberWidth).padding(top = 12.dp)) {
                                    Number(release.version, BnTheme.type.numeral, number)
                                    Day(release.day)
                                }
                                Brought(release, Modifier.weight(1f), columns = if (room - NumberWidth >= TwoColumnsFrom) 2 else 1, firstLine = 16.dp) { openId = it }
                            }
                        } else {
                            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 10.dp)) {
                                Number(release.version, MaterialTheme.typography.titleLarge, number.alignByBaseline())
                                Spacer(Modifier.weight(1f))
                                Day(release.day, Modifier.alignByBaseline())
                            }
                            Brought(release) { openId = it }
                        }
                    }
                }
            }
        }
    }

    val shown = releases.firstOrNull { release -> release.features.any { it.id == openId } }
    NewsWindow(
        steps = remember(shown) { shown?.steps().orEmpty() },
        first = shown?.features?.indexOfFirst { it.id == openId } ?: 0,
        onGo = {
            openId = null
            it.go(app)
        },
        onClose = { openId = null },
    )
    SheetHost(Unit.takeIf { measures }) { MeasuringSheet { measures = false } }
}

/** When a version came, as the language of the app writes it. */
@Composable
private fun Day(day: LocalDate, modifier: Modifier = Modifier) {
    val locale = LocalConfiguration.current.locales[0]
    Text(
        remember(day, locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale).format(day) },
        modifier,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun Number(version: Version, style: TextStyle, modifier: Modifier) {
    val spoken = stringResource(R.string.settings_version, version.toString())
    Text(
        version.toString(),
        modifier.semantics {
            heading()
            contentDescription = spoken
        },
        style = style,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
    )
}

/** The features of [release] as rows, in one or two [columns], and the quiet line below them; alone, it begins at [firstLine]. */
@Composable
private fun Brought(release: Release, modifier: Modifier = Modifier, columns: Int = 1, firstLine: Dp = 0.dp, onOpen: (id: String) -> Unit) = Column(modifier) {
    if (release.features.isNotEmpty()) {
        BnListGroup {
            for (line in release.features.chunked(columns)) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    for (feature in line) {
                        BnListRow(
                            headline = stringResource(feature.name),
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            supporting = stringResource(feature.line),
                            icon = feature.icon,
                            headlineMaxLines = 2,
                            supportingMaxLines = 3,
                            onClick = { onOpen(feature.id) },
                        )
                    }
                }
            }
        }
    }
    if (release.also != null) {
        Text(
            stringResource(release.also),
            Modifier.padding(horizontal = 16.dp).padding(top = if (release.features.isEmpty()) firstLine else 12.dp).widthIn(max = 560.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Seven taps, none more than a second after the last one. Nothing shows that they do something. */
private fun Modifier.onSevenTaps(act: () -> Unit): Modifier = pointerInput(Unit) {
    var taps = 0
    var last = 0L
    awaitEachGesture {
        val down = awaitFirstDown()
        val up = waitForUpOrCancellation() ?: return@awaitEachGesture
        taps = if (down.uptimeMillis - last <= 1_000) taps + 1 else 1
        last = up.uptimeMillis
        if (taps == 7) {
            taps = 0
            act()
        }
    }
}

/** From this width the number of a version stands beside what it brought, … */
private val AsideFrom: Dp = 560.dp

/** … in a column as wide as this, … */
private val NumberWidth: Dp = 152.dp

/** … and from this width its features stand in two columns. */
private val TwoColumnsFrom: Dp = 560.dp

/** Wider the list does not get: a row is still one glance. */
private val MaxWidth: Dp = 1040.dp
