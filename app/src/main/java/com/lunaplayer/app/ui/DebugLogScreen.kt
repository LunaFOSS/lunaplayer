package com.lunaplayer.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.debug.DebugLog
import kotlinx.coroutines.*
import java.io.File

/** A local diagnostic tool, reached through Settings. Exports require an explicit user action. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DebugLogScreen(onBack: () -> Unit, settings: AppSettings? = null,
    log: DebugLog = DebugLog.get(LocalContext.current), active: Boolean = true) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val recording by log.recording.collectAsState()
    val ready by log.ready.collectAsState()
    val problem by log.problem.collectAsState()
    var lines by remember(log) { mutableStateOf(emptyList<String>()) }
    var notice by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val scroll = rememberLazyListState()
    fun action(block: suspend () -> Unit) {
        scope.launch {
            busy = true
            try { block() }
            catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                notice = "Could not complete that action. Check available storage and try again."
            } finally { busy = false }
        }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) action {
            val snapshot = log.snapshot()
            withContext(Dispatchers.IO) {
                requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(snapshot) }
            }
            notice = "Log saved"
        }
    }
    LaunchedEffect(log) {
        log.changes.collect {
            // Batch live updates, including high-error-rate sessions, instead of recomposing per event.
            delay(250)
            try {
                val snapshot = log.snapshot()
                lines = withContext(Dispatchers.Default) { snapshot.lineSequence().filter(String::isNotEmpty).toList() }
            } catch (failure: Exception) { currentCoroutineContext().ensureActive() }
        }
    }
    BackHandler(active, onBack)
    Column(Modifier.fillMaxSize()) {
        PageHeader("Local logging", onBack = onBack, parentTitle = "Settings", backDescription = "Back to settings")
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(state = scroll, modifier = Modifier.fillMaxSize().testTag("Local log content"),
                contentPadding = PaddingValues(start = 20.dp, end = StandardScrollContentEnd, bottom = 24.dp)) {
                item {
                    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(end = 16.dp)) {
                            Text("Record local log", style = MaterialTheme.typography.titleMedium)
                            Text(if (recording) "Recording · stays on until you turn it off" else "Off · saved logs remain available",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(recording, onCheckedChange = { enabled -> action {
                            log.setRecording(enabled)
                            if (enabled && settings != null) log.log("Appearance", "Theme=${settings.theme}; textScale=${settings.appearance.textScale}")
                        } }, enabled = ready && !busy, modifier = Modifier.testTag("Record local log"))
                    }
                    Text("Records app navigation, playback events and errors. No audio, song names, file paths or search text. Keeps up to 512 KiB of recent entries on this device. Nothing is sent automatically.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(enabled = lines.isNotEmpty() && !busy, onClick = { action {
                            val all = log.snapshot()
                            val tail = if (all.length > 200_000) all.takeLast(200_000).substringAfter('\n') else all
                            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                                .setPrimaryClip(ClipData.newPlainText("Luna Player local log", tail))
                            notice = if (tail.length < all.length) "Copied newest entries. Save or share for the full log." else "Log copied"
                        } }) { Icon(Icons.Outlined.ContentCopy, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Copy") }
                        TextButton(enabled = lines.isNotEmpty() && !busy, onClick = { action {
                            val intent = createLogShareIntent(context, log)
                            val chooser = Intent.createChooser(intent, "Share local log")
                            notice = if (context.launchShareChooser(chooser, lifecycle)) null else SHARE_INTERRUPTED
                        } }) { Icon(Icons.Outlined.Share, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Share") }
                        TextButton(enabled = lines.isNotEmpty() && !busy, onClick = { save.launch(playerExportName("log", "txt")) }) {
                            Icon(Icons.Outlined.SaveAlt, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Save")
                        }
                        TextButton(enabled = ready && !busy, onClick = { confirmClear = true }) {
                            Icon(Icons.Outlined.DeleteSweep, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Clear")
                        }
                    }
                    (problem ?: notice)?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                        color = if (problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(bottom = 8.dp)) }
                    HorizontalDivider()
                    Text(if (recording) "Live log" else "Saved log", style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(vertical = 12.dp))
                    if (lines.isEmpty()) Text("No entries yet. Turn recording on, reproduce the issue, then return here to save or share the log.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                itemsIndexed(lines) { _, line ->
                    SelectionContainer { Text(line, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)) }
                }
            }
            FastScrollOverlay(scroll)
        }
    }
    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false }, title = { Text("Clear local log?") },
        text = { Text("Removes saved entries and temporary share files from Luna Player. Files already saved or shared elsewhere remain there. Recording keeps its current setting.") },
        confirmButton = { TextButton({
            confirmClear = false
            action {
                log.clear()
                withContext(Dispatchers.IO) {
                    val directory = File(context.cacheDir, "diagnostic-exports")
                    check(!directory.exists() || directory.deleteRecursively())
                }
                notice = "Local log cleared"
            }
        }) { Text("Clear") } }, dismissButton = { TextButton({ confirmClear = false }) { Text("Cancel") } })
}

/** The only exported copy is under this narrow FileProvider cache directory. */
internal suspend fun createLogShareIntent(context: Context, log: DebugLog): Intent {
    val snapshot = log.snapshot()
    val uri = withContext(Dispatchers.IO) {
        val directory = File(context.cacheDir, "diagnostic-exports").apply { mkdirs() }
        // Each URI remains an immutable snapshot for its receiver. Retain at most four exports.
        directory.listFiles()?.sortedByDescending(File::lastModified)?.drop(3)?.forEach { check(it.delete()) }
        val file = File.createTempFile("LunaPlayer-local-log-", ".txt", directory).apply { writeText(snapshot) }
        FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    }
    return Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply {
            clipData = ClipData.newRawUri("Luna Player local log", uri)
        }
}
