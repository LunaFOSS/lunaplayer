package com.lunaplayer.app.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lunaplayer.app.SettingsTransfers
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import com.lunaplayer.app.data.*
import com.lunaplayer.app.playback.PlaybackState
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import kotlin.math.roundToInt

internal fun playerExportName(type: String, extension: String = "json") = "LunaPlayer-$type-${LocalDate.now()}.$extension"

@Composable
internal fun SettingsTransferScreen(transfers: SettingsTransfers, playback: PlaybackState, sound: SoundActions,
    onBack: () -> Unit, onProfiles: () -> Unit, initialPresets: Boolean, active: Boolean) {
    val state by transfers.state.collectAsStateWithLifecycle()
    val review = state.review
    val activity = LocalActivity.current
    var presets by rememberSaveable { mutableStateOf(initialPresets) }
    var pending by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val importer = rememberLauncherForActivityResult(PickImportFile) { uri ->
        if (uri != null) transfers.read(uri)
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null && pending.isNotEmpty()) transfers.export(uri, pending.toSet())
        pending = emptyList()
    }
    DisposableEffect(transfers) {
        onDispose { if (activity?.isChangingConfigurations != true) transfers.leave() }
    }
    val back: () -> Unit = { if (review != null && !state.busy) transfers.close() else onBack() }
    BackHandler(active, onBack = back)
    Column(Modifier.fillMaxSize()) {
        PageHeader(when {
            review == null -> "Export and import"
            review.version == null -> "Export settings"
            else -> "Import settings"
        }, onBack = back, parentTitle = if (review != null) "Export and import" else "Settings")
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        state.error?.let { Text(it, Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.error) }
        state.message?.let { Text(it, Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.primary) }
        if (review == null) {
            val scroll = rememberLazyListState()
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val paired = canPairSettings(maxWidth)
                LazyColumn(state = scroll, modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 20.dp, end = StandardScrollContentEnd, top = 12.dp, bottom = 12.dp)) {
                    item {
                        SettingsSections(paired, first = {
                            Text("Choose what to save in one JSON file and what to bring back. Music stays on your device.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            SettingsAction(Icons.Outlined.FileUpload, "Export settings", transfers::prepareExport,
                                "Settings, favorites, playlists, history, saved layouts and more")
                            SettingsAction(Icons.Outlined.FileDownload, "Import settings", {
                                if (!state.busy) importer.launch(ImportFile.Settings)
                            }, "Review changes before applying them")
                            Text("On a new device, scan or add your music first so Luna Player can match saved tracks.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }) {
                            if (!paired) HorizontalDivider(Modifier.padding(top = 20.dp))
                            SettingsAction(Icons.Outlined.Palette, "Appearance profiles", onProfiles, "Save or share one visual setup")
                            SettingsAction(Icons.Outlined.Equalizer, "Audio presets", { presets = true }, "Sound settings in JSON or Equalizer APO format")
                        }
                    }
                }
                FastScrollOverlay(scroll)
            }
        } else {
            TransferChoices(review.rows, review.version, enabled = !state.busy && playback.connected,
                waiting = !playback.connected, review = review,
                resolutions = state.resolutions, onResolve = transfers::resolve) { selected ->
                if (review.version == null) {
                    pending = selected.toList()
                    exporter.launch(playerExportName("settings"))
                } else transfers.restore(selected)
            }
        }
    }
    if (presets) SoundPresets(playback, sound) { presets = false }
}

@Composable
private fun TransferNotes(review: BackupReview, selected: Set<String>) {
    val importing = review.version != null
    val notes = buildList {
        if (!importing) {
            add("Settings are saved as readable JSON. Your selection may include song names, file paths and listening activity.")
        } else {
            if (selected.any { it in listOf("favorites", "playlists", "history", "bookmarks", "rules", "positions", "profiles", "presets", "outputs") }) {
                add("Saved items merge with this device. Matching entries update in place. Listening totals keep the higher values.")
            }
            if (review.missing > 0 && selected.any { it in listOf("favorites", "playlists", "history", "bookmarks", "positions", "rules", "queue") }) {
                add("Unmatched songs will be skipped (${review.missing}). Scan or add missing music and reopen this file to match them.")
            }
            if ("playlists" in selected && review.skippedPlaylists > 0) add("Playlists with missing songs will stay unchanged (${review.skippedPlaylists}).")
            if ("queue" in selected) {
                if (review.missingQueue > 0) add("${review.missingQueue} unavailable queue entries will be skipped.")
                if (review.replacesQueue) add("The imported queue will replace your current queue and start paused.")
                else add("Your current tracks will stay in the queue.")
            }
            if ("widgets" in selected) add("Layouts apply to widgets of the same type in order. Extra layouts wait for new widgets.")
            if ("logs.recording" in selected && review.rows.any { it.id == "logs.recording" && it.incoming == true }) {
                add("Local logging will be enabled on this device.")
            }
        }
    }
    for (text in notes) Text(text, style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
}

@Composable
private fun ConflictNotice(
    affected: List<TransferRow>, conflicts: List<BackupConflict>, resolutions: BackupResolutions,
    remaining: Int, onDeselect: () -> Unit, onReview: () -> Unit,
) {
    Surface(modifier = Modifier.fillMaxWidth().padding(top = 8.dp), shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(if (remaining == 0) "Matches reviewed" else "Multiple records match the same item",
                style = MaterialTheme.typography.titleSmall)
            Text("Affected sections · ${affected.joinToString { it.title }}", style = MaterialTheme.typography.bodySmall)
            if (remaining > 0) {
                Text("Choose which records to use, or leave these sections out and import the rest.",
                    Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall)
                TextButton(onDeselect) { Text("Deselect affected sections") }
            } else {
                val skipped = conflicts.count { resolutions[it.key] == BackupResolution.Skip }
                Text("${conflicts.size - skipped} resolved · $skipped skipped", style = MaterialTheme.typography.bodySmall)
                TextButton(onReview) { Text("Review choices") }
            }
        }
    }
}

@Composable
internal fun TransferChoices(rows: List<TransferRow>, sourceVersion: String?, enabled: Boolean,
    waiting: Boolean, review: BackupReview? = null,
    resolutions: BackupResolutions = emptyMap(), onResolve: (BackupResolutions) -> Unit = {},
    onConfirm: (Set<String>) -> Unit) {
    val importing = sourceVersion != null
    val ids = rows.map { it.id }
    var selected by rememberSaveable(ids, importing) {
        mutableStateOf(rows.filter { !importing || it.changed }.map { it.id })
    }
    var open by rememberSaveable(ids) { mutableStateOf<String?>(null) }
    var changesOnly by rememberSaveable(importing) { mutableStateOf(importing) }
    val visible = rows.filter { !changesOnly || it.changed }
    val groups = visible.groupBy { it.group }
    val conflicts = review?.conflicts.orEmpty()
    val selectedIds = selected.intersect(visible.map { it.id }.toSet())
    val selectedConflicts = remember(conflicts, selectedIds) { conflicts.filter { it.key.section in selectedIds } }
    val counts = remember(conflicts) { conflicts.groupingBy { it.key.section }.eachCount() }
    val remaining = selectedConflicts.count { it.key !in resolutions }
    var resolving by rememberSaveable(ids) { mutableStateOf(false) }
    if (resolving && selectedConflicts.isNotEmpty()) {
        BackupConflictsDialog(selectedConflicts, resolutions, onResolve, onClose = { resolving = false })
    }
    val scroll = rememberLazyListState()
    fun choose(group: List<TransferRow>, include: Boolean) {
        val keys = group.map { it.id }.toSet()
        selected = if (include) (selected + keys).distinct() else selected.filterNot { it in keys }
    }
    val summary: @Composable () -> Unit = {
        if (!sourceVersion.isNullOrEmpty()) Text("From Luna Player $sourceVersion")
        if (importing) {
            val count = rows.count { it.changed }
            Text("$count ${if (count == 1) "change" else "changes"} · ${rows.size - count} unchanged")
            if (selectedIds.any { it.startsWith("audio.") || it.startsWith("playback.") || it == "transport" }) {
                Text("Sound and output changes can affect current playback.", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (selectedConflicts.isNotEmpty()) {
            val affected = rows.filter { it.id in counts && it.id in selectedIds }
            ConflictNotice(affected, selectedConflicts, resolutions, remaining,
                onDeselect = { choose(affected, false) }, onReview = { resolving = true })
        }
        if (review != null) TransferNotes(review, selectedIds)
        FlowRow(verticalArrangement = Arrangement.Center) {
            TextButton({ choose(visible, true) }) { Text("All") }
            TextButton({ choose(visible, false) }) { Text("None") }
            if (importing) FilterChip(changesOnly, {
                if (!changesOnly) choose(rows.filterNot { it.changed }, false)
                changesOnly = !changesOnly
            }, { Text("Changes only") })
        }
    }
    SettingsPanes(Modifier.fillMaxSize(), summary = summary, footer = {
        if (waiting) Text("Waiting for playback settings…", Modifier.padding(horizontal = 20.dp))
        Button({
            if (remaining > 0) resolving = true else onConfirm(selectedIds)
        }, enabled = selectedIds.isNotEmpty() && (enabled || remaining > 0),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text(when {
                remaining > 0 -> "Resolve matches ($remaining)"
                importing -> "Apply selected (${selectedIds.size})"
                else -> "Export selected (${selectedIds.size})"
            })
        }
    }) { split ->
        LazyColumn(state = scroll, contentPadding = PaddingValues(start = 20.dp, end = StandardScrollContentEnd, bottom = 16.dp),
            modifier = Modifier.fillMaxSize()) {
            if (!split) item { summary() }
            for ((group, fields) in groups) {
                item(key = group) {
                    val count = fields.count { it.id in selected }
                    val state = when (count) {
                        0 -> ToggleableState.Off
                        fields.size -> ToggleableState.On
                        else -> ToggleableState.Indeterminate
                    }
                    HorizontalDivider()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(48.dp).semantics { contentDescription = "Select $group" }.triStateToggleable(state, role = Role.Checkbox) {
                            choose(fields, count != fields.size)
                        }, contentAlignment = Alignment.Center) { TriStateCheckbox(state, null) }
                        Row(Modifier.weight(1f).heightIn(min = 56.dp).clickable {
                            open = if (open == group) null else group
                        }, verticalAlignment = Alignment.CenterVertically) {
                            Text(group, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            Text("$count / ${fields.size}", style = MaterialTheme.typography.bodyMedium)
                            Icon(if (open == group) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
                        }
                    }
                }
                if (open == group) items(fields, key = { it.id }) { row ->
                    val checked = row.id in selected
                    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox) {
                        choose(listOf(row), it)
                    }.padding(start = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked, null, Modifier.padding(8.dp))
                        Column {
                            Text(row.title)
                            counts[row.id]?.let { count ->
                                Text(if (count == 1) "1 item with multiple matches" else "$count items with multiple matches",
                                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            }
                            val value = describe(row.id, row.current)
                            val detail = when {
                                !row.changed -> value
                                row.id !in counts && row.incoming is BackupSummary && value == row.incoming.detail -> "$value · Contents differ"
                                row.incoming is BackupSummary -> "Here · $value\nFile · ${row.incoming.detail}"
                                else -> "$value → ${describe(row.id, checkNotNull(row.incoming))}"
                            }
                            Text(detail,
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        FastScrollOverlay(scroll)
    }
}

private fun describe(key: String, value: Any): String = when {
    value is BackupSummary -> value.detail
    value == JSONObject.NULL -> "Follow portrait"
    value is Boolean -> if (value) "On" else "Off"
    value is Number && key in setOf("appearance.uiScale", "appearance.textScale") -> "${(value.toFloat() * 100).roundToInt()}%"
    value is JSONArray && key.startsWith("scan.") -> (0 until minOf(3, value.length())).joinToString(", ") {
        value.getString(it)
    }.ifEmpty { "None" } + if (value.length() > 3) " and ${value.length() - 3} more" else ""
    value is JSONArray -> (0 until value.length()).joinToString(", ") { describe("", value.get(it)) }.ifEmpty { "None" }
    value is JSONObject -> value.keys().asSequence().filter { it != "id" }
        .joinToString(" · ") { "${settingName(it)} ${describe(it, value.get(it))}" }
    value is String -> value.replace('_', ' ').replace('-', ' ').replaceFirstChar { it.uppercase() }
    else -> value.toString()
}
