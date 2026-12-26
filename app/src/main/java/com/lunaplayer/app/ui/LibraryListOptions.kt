package com.lunaplayer.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.lunaplayer.app.data.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryListOptionsSheet(
    contextLabel: String,
    trackList: Boolean,
    layout: String,
    presentation: LibraryPresentation,
    globalDescending: Boolean,
    defaultOrderDescription: String,
    onLayout: (String) -> Unit,
    onPresentation: (LibraryPresentation) -> Unit,
    onReset: () -> Unit,
    onScan: () -> Unit,
    onImport: () -> Unit,
    onDismiss: () -> Unit,
) {
    val order = presentation.order(trackList, globalDescending)
    // Individual album and track number overrides count as a custom field selection.
    val metadataFields = presentation.metadataFields ?: presentation.fieldsFor(layout).takeIf {
        presentation.showAlbum != null || presentation.showTrackNumber != null
    }
    // A modal has its own ComposeView, whose default density would discard the app's text scale.
    val contentDensity = LocalDensity.current
    val landscape = isLandscapeWindow()
    val scope = if (contextLabel.startsWith("Tracks in "))
        "All ${contextLabel.removePrefix("Tracks in ").lowercase()} share these choices"
    else "Only the ${contextLabel.lowercase()} view"
    // Settings scroll independently of the sheet. Transferring an edge fling to the sheet
    // both stretches its contents and turns a normal return to the top into a dismissal.
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetMaxWidth = if (landscape) 880.dp else BottomSheetDefaults.SheetMaxWidth,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetGesturesEnabled = false,
        dragHandle = null,
    ) {
        CompositionLocalProvider(LocalDensity provides contentDensity) {
            // The sheet needs the full window height to position its bottom anchor.
            // Apply the height limit to the content inside it.
            Column(Modifier.fillMaxWidth().fillMaxHeight(.9f)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
                val padding = if (landscape) 4.dp else 16.dp
                Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = padding, bottom = padding)
                    .testTag("List options header"), verticalAlignment = Alignment.CenterVertically) {
                    if (landscape) {
                        Text("List options", style = MaterialTheme.typography.titleLarge)
                        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                            Text(contextLabel, style = MaterialTheme.typography.titleSmall)
                            Text(scope, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else {
                        Column(Modifier.weight(1f)) {
                            Text("List options", style = MaterialTheme.typography.headlineSmall)
                            Text(contextLabel, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(scope, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                        }
                    }
                    TextButton(onDismiss) { Text("Done") }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
                val scroll = rememberScrollState()
                val layoutChoices: @Composable () -> Unit = {
                    ListOptionsHeading("Layout")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("list" to "List", "compact" to "Compact list", "grid" to "Grid", "detailed" to "Detailed list").forEach { (mode, label) ->
                            FilterChip(layout == mode, { onLayout(mode) }, label = { Text(label) })
                        }
                    }
                    ListOptionsToggle("Show artwork", presentation.showArtwork) { onPresentation(presentation.copy(showArtwork = it)) }
                }
                val options: @Composable BoxScope.(Boolean) -> Unit = { split ->
                    Column(Modifier.fillMaxWidth().testTag("List options content")
                        .verticalScroll(scroll, overscrollEffect = null).padding(start = 24.dp, end = StandardScrollContentEnd, bottom = 24.dp)) {
                        if (!split) layoutChoices()
                        if (trackList) {
                            if (!split) {
                                LibraryTrackPreview(layout, presentation)
                                ListOptionsDivider()
                            }
                            ListOptionsHeading("Track title")
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                LibraryTitleSource.entries.forEach { source ->
                                    FilterChip(presentation.titleSource == source,
                                        { onPresentation(presentation.copy(titleSource = source)) },
                                        modifier = Modifier.testTag("List title ${source.name}"), label = { Text(source.label) })
                                }
                            }
                            ListOptionsHeading("Track details")
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(!presentation.titlesOnly && metadataFields == null,
                                    { onPresentation(presentation.copy(titlesOnly = false, metadataFields = null, showAlbum = null, showTrackNumber = null)) },
                                    label = { Text("Layout defaults") })
                                FilterChip(!presentation.titlesOnly && metadataFields != null,
                                    { onPresentation(presentation.copy(titlesOnly = false, metadataFields = presentation.fieldsFor(layout))) },
                                    label = { Text("Custom fields") })
                                FilterChip(presentation.titlesOnly, { onPresentation(presentation.copy(titlesOnly = true)) }, label = { Text("Titles only") })
                            }
                            when {
                                presentation.titlesOnly -> Text("Hides secondary text, audio format and duration. Your detail choices are kept.",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                metadataFields != null -> LibraryMetadataEditor(metadataFields) {
                                    onPresentation(presentation.copy(metadataFields = it))
                                }
                                else -> Text("${presentation.fieldsFor(layout).joinToString(" · ") { it.label }}. Follows this layout's defaults.",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (!presentation.titlesOnly) {
                                ListOptionsToggle("Show audio format", presentation.showFormat) { onPresentation(presentation.copy(showFormat = it)) }
                                ListOptionsToggle("Show duration", presentation.showsDuration(layout)) { onPresentation(presentation.copy(showDuration = it)) }
                            }
                        }
                        if (trackList || !split) ListOptionsDivider()
                        ListOptionsHeading("Order")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(order == null, { onPresentation(presentation.copy(sort = null, descending = null)) }, label = { Text("Default order") })
                            (if (trackList) libraryTrackSortOptions else libraryGroupSortOptions).forEach { (value, label) ->
                                FilterChip(order?.sort == value, {
                                    onPresentation(presentation.copy(sort = value, descending = presentation.descending ?: (trackList && globalDescending)))
                                }, modifier = Modifier.testTag("List sort $value"), label = { Text(label) })
                            }
                        }
                        if (order == null) Text(defaultOrderDescription, Modifier.padding(top = 4.dp, bottom = 8.dp),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(!order.descending, { onPresentation(presentation.copy(descending = false)) }, label = { Text("Ascending") })
                            FilterChip(order.descending, { onPresentation(presentation.copy(descending = true)) }, label = { Text("Descending") })
                        }
                        if (trackList) Text("Letters follow the selected sort field. For other orders, jump by track name without changing the order.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (trackList) {
                            ListOptionsDivider()
                            ListOptionsHeading("When a track is tapped")
                            LibraryTapAction.entries.forEach { action ->
                                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                                    .selectable(presentation.tapAction == action, role = Role.RadioButton,
                                        onClick = { onPresentation(presentation.copy(tapAction = action)) })
                                    .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(presentation.tapAction == action, onClick = null)
                                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                        Text(action.label, style = MaterialTheme.typography.bodyLarge)
                                        Text(action.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                        ListOptionsDivider()
                        TextButton(onReset) { Text("Reset this view") }
                        ListOptionsHeading("Add music")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onScan) { Text("Scan device") }
                            TextButton(onImport) { Text("Open audio files") }
                        }
                    }
                    FastScrollOverlay(scroll)
                }
                SettingsPanes(Modifier.fillMaxWidth().weight(1f), summary = {
                    if (trackList) LibraryTrackPreview(layout, presentation)
                    layoutChoices()
                }, content = options)
            }
        }
    }
}

@Composable
private fun LibraryMetadataEditor(fields: List<LibraryMetadataField>, onChange: (List<LibraryMetadataField>) -> Unit) {
    Text("Shown in this order. Fields without a value are skipped.", Modifier.padding(vertical = 8.dp),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    fields.forEachIndexed { index, field ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("${index + 1}. ${field.label}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            IconButton({ onChange(fields.toMutableList().apply { add(index - 1, removeAt(index)) }) }, enabled = index > 0) {
                Icon(Icons.Rounded.KeyboardArrowUp, "Move ${field.label} earlier")
            }
            IconButton({ onChange(fields.toMutableList().apply { add(index + 1, removeAt(index)) }) }, enabled = index < fields.lastIndex) {
                Icon(Icons.Rounded.KeyboardArrowDown, "Move ${field.label} later")
            }
            IconButton({ onChange(fields - field) }) { Icon(Icons.Rounded.Close, "Remove ${field.label} field") }
        }
    }
    if (fields.isEmpty()) Text("No secondary text", style = MaterialTheme.typography.bodyMedium)
    val available = LibraryMetadataField.entries.filterNot { it in fields }
    if (available.isNotEmpty()) {
        Text("Add a field", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            available.forEach { field -> AssistChip({ onChange(fields + field) }, modifier = Modifier.testTag("Add metadata ${field.name}"), label = { Text(field.label) },
                leadingIcon = { Icon(Icons.Rounded.Add, null, Modifier.size(16.dp)) }) }
        }
    }
}

@Composable
private fun ListOptionsDivider() {
    HorizontalDivider(Modifier.padding(top = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
}

@Composable
private fun ListOptionsHeading(label: String) {
    Text(label, Modifier.padding(top = 16.dp, bottom = 6.dp), style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun ListOptionsToggle(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(8.dp))
        .toggleable(value, role = Role.Switch, onValueChange = onChange), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f).padding(end = 12.dp), style = MaterialTheme.typography.bodyLarge)
        Switch(value, onCheckedChange = null)
    }
}
