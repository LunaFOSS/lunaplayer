package com.lunaplayer.app.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import com.lunaplayer.app.data.*
import com.lunaplayer.app.playback.PlaybackState
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import kotlin.math.roundToInt

internal fun playerExportName(type: String, extension: String = "json") = "LunaPlayer-$type-${LocalDate.now()}.$extension"

internal val incomingFileSaver = Saver<PlayerSettingsFile?, String>(
    save = { it?.let(SettingsTransfer::encode) },
    restore = { SettingsTransfer.read(it.byteInputStream()) },
)

@Composable
internal fun SettingsTransferScreen(settings: AppSettings, onSettings: (AppSettings) -> Unit,
    playback: PlaybackState, sound: SoundActions, onBack: () -> Unit, onProfiles: () -> Unit,
    initialPresets: Boolean, active: Boolean) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    var presets by rememberSaveable { mutableStateOf(initialPresets) }
    var exporting by rememberSaveable { mutableStateOf(false) }
    var incoming by rememberSaveable(stateSaver = incomingFileSaver) { mutableStateOf<PlayerSettingsFile?>(null) }
    var pendingExport by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    val current = PlayerSettings(settings, playback.audio, playback.options, playback.skipSilence)
    val file = incoming
    val reviewing = exporting || file != null
    fun close() { message = null; problem = null; exporting = false; incoming = null }
    fun operation(block: suspend () -> Unit) {
        busy = true
        problem = null
        message = null
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: IllegalArgumentException) { problem = e.message ?: "Invalid settings file." }
            catch (_: Exception) { problem = "Could not transfer settings. Check the file and try again." }
            finally { busy = false }
        }
    }
    val importer = rememberLauncherForActivityResult(PickImportFile) { uri ->
        if (uri != null) operation {
            val read = withContext(Dispatchers.IO) {
                val document = checkNotNull(resolver.openInputStream(uri)).use(SettingsTransfer::read)
                SettingsTransfer.rows(current, document)
                document
            }
            incoming = read
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val text = pendingExport
        pendingExport = ""
        if (uri != null) operation {
            check(text.isNotEmpty())
            withContext(Dispatchers.IO) {
                checkNotNull(resolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(text) }
            }
            close()
            message = "Settings exported"
        }
    }
    val back: () -> Unit = { if (reviewing) close() else onBack() }
    BackHandler(active, onBack = back)
    Column(Modifier.fillMaxSize()) {
        PageHeader(when {
            exporting -> "Export settings"
            file != null -> "Import settings"
            else -> "Export and import"
        }, onBack = back, parentTitle = if (reviewing) "Export and import" else "Settings")
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        problem?.let { Text(it, Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.error) }
        message?.let { Text(it, Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.primary) }
        if (!reviewing) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp)) {
                item {
                    SettingsAction(Icons.Outlined.FileUpload, "Export settings", { if (!busy) { close(); exporting = true } },
                        "Choose settings to save as JSON")
                    SettingsAction(Icons.Outlined.FileDownload, "Import settings", { if (!busy) importer.launch(ImportFile.Settings) },
                        "Review changes and choose what to apply")
                    Text("Excludes music, playlists, history, scan rules, saved profiles and presets, widget instances, and track or folder overrides.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    HorizontalDivider(Modifier.padding(top = 20.dp))
                    SettingsAction(Icons.Outlined.Palette, "Appearance profiles", onProfiles, "Save, export or import a visual setup")
                    SettingsAction(Icons.Outlined.Equalizer, "Audio presets", { presets = true }, "Sound settings in JSON or Equalizer APO format")
                }
            }
        } else {
            val rows = remember(current, file) { SettingsTransfer.rows(current, file) }
            TransferChoices(rows, file?.versionName, enabled = !busy && playback.connected, waiting = !playback.connected) { selected ->
                operation {
                    if (file == null) {
                        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
                        pendingExport = SettingsTransfer.export(current, selected, version)
                        exporter.launch(playerExportName("settings"))
                    } else {
                        val result = SettingsTransfer.apply(current, file, selected)
                        if (result.app != current.app) onSettings(result.app)
                        if (result.audio != current.audio) sound.audio(result.audio)
                        if (result.options != current.options) sound.options(result.options)
                        if (result.skipSilence != current.skipSilence) sound.skipSilence(result.skipSilence)
                        close()
                        message = "Settings applied"
                    }
                }
            }
        }
    }
    if (presets) SoundPresets(playback, sound) { presets = false }
}

@Composable
internal fun TransferChoices(rows: List<TransferRow>, sourceVersion: String?, enabled: Boolean,
    waiting: Boolean, onConfirm: (Set<String>) -> Unit) {
    val importing = sourceVersion != null
    val ids = rows.map { it.id }
    var selected by rememberSaveable(ids, importing) {
        mutableStateOf(rows.filter { !importing || it.changed }.map { it.id })
    }
    var open by rememberSaveable(ids) { mutableStateOf<String?>(null) }
    var changesOnly by rememberSaveable(importing) { mutableStateOf(importing) }
    val visible = rows.filter { !changesOnly || it.changed }
    val groups = visible.groupBy { it.group }
    val scroll = rememberLazyListState()
    fun choose(group: List<TransferRow>, include: Boolean) {
        val keys = group.map { it.id }.toSet()
        selected = if (include) (selected + keys).distinct() else selected.filterNot { it in keys }
    }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f)) {
            LazyColumn(state = scroll, contentPadding = PaddingValues(start = 20.dp, end = StandardScrollContentEnd, bottom = 16.dp),
                modifier = Modifier.fillMaxSize()) {
                item {
                    if (!sourceVersion.isNullOrEmpty()) Text("From Luna Player $sourceVersion")
                    if (importing) {
                        val count = rows.count { it.changed }
                        Text("$count ${if (count == 1) "change" else "changes"} · ${rows.size - count} unchanged")
                        if (rows.any { it.id.startsWith("audio.") || it.id.startsWith("playback.") }) {
                            Text("Sound and output changes can affect current playback.", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    FlowRow(verticalArrangement = Arrangement.Center) {
                        TextButton({ choose(visible, true) }) { Text("All") }
                        TextButton({ choose(visible, false) }) { Text("None") }
                        if (importing) FilterChip(changesOnly, {
                            if (!changesOnly) choose(rows.filterNot { it.changed }, false)
                            changesOnly = !changesOnly
                        }, { Text("Changes only") })
                    }
                }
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
                                val value = describe(row.id, row.current)
                                Text(if (row.changed) "$value → ${describe(row.id, checkNotNull(row.incoming))}" else value,
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
            FastScrollOverlay(scroll)
        }
        if (waiting) Text("Waiting for playback settings…", Modifier.padding(horizontal = 20.dp))
        Button({ onConfirm(selected.toSet()) }, enabled = enabled && selected.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text(if (importing) "Apply selected (${selected.size})" else "Export selected (${selected.size})")
        }
    }
}

private fun describe(key: String, value: Any): String = when {
    value == JSONObject.NULL -> "Follow portrait"
    value is Boolean -> if (value) "On" else "Off"
    value is Number && key in setOf("appearance.uiScale", "appearance.textScale") -> "${(value.toFloat() * 100).roundToInt()}%"
    value is JSONArray -> (0 until value.length()).joinToString(", ") { describe("", value.get(it)) }.ifEmpty { "None" }
    value is JSONObject -> value.keys().asSequence().filter { it != "id" }
        .joinToString(" · ") { "${settingName(it)} ${describe(it, value.get(it))}" }
    value is String -> value.replace('_', ' ').replace('-', ' ').replaceFirstChar { it.uppercase() }
    else -> value.toString()
}
