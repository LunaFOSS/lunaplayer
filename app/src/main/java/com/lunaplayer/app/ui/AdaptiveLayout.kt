package com.lunaplayer.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** The app window stays stable when the IME opens or a dock changes the content height. */
@Composable
internal fun isLandscapeWindow(): Boolean {
    val size = LocalWindowInfo.current.containerSize
    return size.width > size.height
}

/** Observe the threshold once per keyboard transition, without recomposing on each frame. */
@Composable
internal fun imeOpen(): Boolean {
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    return remember(ime, density) { derivedStateOf { ime.getBottom(density) > 0 } }.value
}

@Composable
internal fun canPairSettings(width: Dp) =
    isLandscapeWindow() && width >= 220.dp + 360.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)

/** A preview or summary follows its own scroll position beside a long list. On smaller
 * windows the caller places it in the list so only one scroll container is needed. */
@Composable
internal fun SettingsPanes(
    modifier: Modifier,
    summary: @Composable () -> Unit,
    footer: @Composable () -> Unit = {},
    content: @Composable BoxScope.(split: Boolean) -> Unit,
) {
    BoxWithConstraints(modifier) {
        if (canPairSettings(maxWidth)) {
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxWidth(.42f).fillMaxHeight()) {
                    Box(Modifier.weight(1f)) {
                        val scroll = rememberScrollState()
                        Column(Modifier.fillMaxSize().verticalScroll(scroll, overscrollEffect = null)
                            .padding(start = 20.dp, end = StandardScrollContentEnd, top = 12.dp, bottom = 16.dp)) {
                            summary()
                        }
                        FastScrollOverlay(scroll)
                    }
                    footer()
                }
                VerticalDivider()
                Box(Modifier.weight(1f).fillMaxHeight()) { content(true) }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) { content(false) }
                footer()
            }
        }
    }
}

/** Fill the entire page when each label fits. At large text sizes or in a narrow pane
 * use Material's scrolling tabs so selecting a category also brings it into view. */
@Composable
internal fun AdaptiveTabRow(
    labels: List<String>, selected: Int, onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true,
) {
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.titleSmall
    val density = LocalDensity.current
    val widest = remember(labels, style, measurer, density) {
        with(density) { labels.maxOf { measurer.measure(it, style, maxLines = 1).size.width }.toDp() }
    }
    val tabs: @Composable () -> Unit = {
        labels.forEachIndexed { index, label ->
            Tab(selected == index, { onSelect(index) }, enabled = enabled,
                text = { Text(label, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                selectedContentColor = MaterialTheme.colorScheme.primary,
                unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        HorizontalDivider(Modifier.align(Alignment.BottomCenter),
            color = MaterialTheme.colorScheme.outlineVariant)
        if (maxWidth / labels.size >= widest + 32.dp) {
            SecondaryTabRow(selected, containerColor = Color.Transparent,
                divider = {}, tabs = tabs)
        } else {
            SecondaryScrollableTabRow(selected, edgePadding = 8.dp, minTabWidth = 72.dp,
                containerColor = Color.Transparent, divider = {}, tabs = tabs)
        }
    }
}
