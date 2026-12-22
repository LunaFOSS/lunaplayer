package com.lunaplayer.app.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.data.PlayerSettings
import com.lunaplayer.app.data.PlayerSettingsFile
import com.lunaplayer.app.data.SettingsTransfer
import com.lunaplayer.app.data.readBounded
import com.lunaplayer.app.playback.AudioPresetCodec
import com.lunaplayer.app.playback.PlaybackState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

// An individual preset contains only the bounded sound fields and fits in saved state.
private val incomingFileSaver = Saver<PlayerSettingsFile?, String>(
    save = { file -> file?.let { JSONObject(it.values).toString() } },
    restore = { text ->
        val values = JSONObject(text)
        PlayerSettingsFile("", values.keys().asSequence().associateWith { values.get(it) })
    },
)

@Composable
internal fun SoundPresets(state: PlaybackState, actions: SoundActions, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var exportText by rememberSaveable { mutableStateOf("") }
    fun message(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    var incoming by rememberSaveable(stateSaver = incomingFileSaver) { mutableStateOf<PlayerSettingsFile?>(null) }
    val importer = rememberLauncherForActivityResult(PickImportFile) { uri ->
        if (uri != null) scope.launch {
            try {
                incoming = withContext(Dispatchers.IO) {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { readBounded(it, 1024 * 1024) }
                        ?: error("Preset could not be opened")
                    require(bytes.size <= 1024 * 1024) { "Preset is too large" }
                    SettingsTransfer.audioPreset(bytes.decodeToString(throwOnInvalidSequence = true))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                message(error.message ?: "Preset could not be imported")
            }
        }
    }
    fun write(uri: Uri?) {
        val text = exportText
        exportText = ""
        if (uri != null) scope.launch {
            try {
                check(text.isNotEmpty())
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) }
                        ?: error("Preset could not be saved")
                }
                message("Preset exported")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message("Preset could not be exported")
            }
        }
    }
    val jsonExporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json"), ::write)
    val apoExporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain"), ::write)
    val file = incoming
    if (file != null) {
        val current = PlayerSettings(AppSettings(), state.audio, state.options, state.skipSilence)
        val rows = remember(current, file) { SettingsTransfer.rows(current, file) }
        val back = { incoming = null }
        Dialog(back, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                    PageHeader("Import audio preset", onBack = back, parentTitle = "Audio presets")
                    TransferChoices(rows, "", enabled = state.connected, waiting = !state.connected) { selected ->
                        actions.audio(SettingsTransfer.apply(current, file, selected).audio)
                        incoming = null
                        onDismiss()
                    }
                }
            }
        }
        return
    }
    AlertDialog(onDismissRequest = onDismiss, title = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Audio presets", Modifier.weight(1f))
            SoundHelpButton("Audio presets", SoundHelp.Presets)
        }
    }, text = {
        val scroll = rememberLazyListState()
        Box {
            LazyColumn(state = scroll, contentPadding = PaddingValues(end = StandardScrollContentEnd)) {
                item { TextButton({ saving = true }, enabled = state.connected) { Text("Save current settings") } }
                items(state.presets, key = { it }) { name ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton({ actions.applyPreset(name); onDismiss() }, Modifier.weight(1f), enabled = state.connected) {
                            Text(name, Modifier.fillMaxWidth())
                        }
                        IconButton({ actions.deletePreset(name) }, enabled = state.connected) {
                            Icon(Icons.Rounded.DeleteOutline, "Delete preset $name")
                        }
                    }
                }
                item {
                    HorizontalDivider()
                    Column {
                        TextButton({ importer.launch(ImportFile.Settings) }, enabled = state.connected) { Text("Import preset") }
                        TextButton({
                            exportText = AudioPresetCodec.exportJson(state.audio)
                            jsonExporter.launch(playerExportName("preset"))
                        }, enabled = state.connected) { Text("Export preset (JSON)") }
                        TextButton({
                            runCatching {
                                exportText = AudioPresetCodec.exportEqualizerApo(state.audio)
                                apoExporter.launch(playerExportName("equalizer", "txt"))
                            }.onFailure { message(it.message ?: "Preset could not be exported") }
                        }, enabled = state.connected) { Text("Export Equalizer APO") }
                    }
                }
            }
            FastScrollOverlay(scroll)
        }
    }, confirmButton = { TextButton(onDismiss) { Text("Close") } })
    if (saving) SoundTextDialog("Save preset", "Name", "", "Save", { saving = false }) { actions.savePreset(it); saving = false }
}

@Composable
internal fun SoundTextDialog(title: String, label: String, initial: String, confirm: String,
    onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var value by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = {
        OutlinedTextField(value, { value = it.take(120) }, label = { Text(label) }, singleLine = true)
    }, confirmButton = { TextButton({ onConfirm(value.trim()) }, enabled = value.isNotBlank()) { Text(confirm) } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}
