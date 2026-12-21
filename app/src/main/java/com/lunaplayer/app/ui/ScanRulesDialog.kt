package com.lunaplayer.app.ui

import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lunaplayer.app.data.ScanRules

@Composable
fun ScanRulesDialog(initial: ScanRules, onDismiss: () -> Unit, onSave: (ScanRules) -> Unit) {
    var included by rememberSaveable { mutableStateOf(initial.includedFolders.joinToString("\n")) }
    var excluded by rememberSaveable { mutableStateOf(initial.excludedFolders.joinToString("\n")) }
    var names by rememberSaveable { mutableStateOf(initial.blockedNames.joinToString("\n")) }
    var patterns by rememberSaveable { mutableStateOf(initial.blockedPatterns.joinToString("\n")) }
    var pickExcluded by rememberSaveable { mutableStateOf(false) }
    var folderError by remember { mutableStateOf<String?>(null) }
    val rules = remember(included, excluded, names, patterns) { ScanRules(included.lines(), excluded.lines(), names.lines(), patterns.lines()).normalized() }
    val error = remember(rules) { rules.validationError() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val id = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrDefault("")
            if (uri.authority != "com.android.externalstorage.documents" || ':' !in id) {
                folderError = "Choose a folder on device storage, or enter its path below."
            } else {
                val volume = id.substringBefore(':')
                val root = if (volume == "primary") android.os.Environment.getExternalStorageDirectory().absolutePath else "/storage/$volume"
                val path = "$root/${id.substringAfter(':')}".trimEnd('/')
                if (pickExcluded) excluded = listOf(excluded, path).filter(String::isNotBlank).joinToString("\n")
                else included = listOf(included, path).filter(String::isNotBlank).joinToString("\n")
                folderError = null
            }
        }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ActionIcon(Icons.Rounded.Close, "Close scan rules", onDismiss)
                    Text("Scan rules", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    TextButton({ onSave(rules) }, enabled = error == null) { Text("Save & scan") }
                }
                val scroll = rememberLazyListState()
                Box(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(Modifier.fillMaxSize().testTag("scan-rules-list"), state = scroll,
                    contentPadding = PaddingValues(start = 20.dp, end = StandardScrollContentEnd, top = 20.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    item { Text("Folder rules include subfolders. Empty inclusion list scans all device audio. Paths can be absolute or relative, such as Music.", style = MaterialTheme.typography.bodySmall) }
                    item {
                        RuleField("Included folders", included) { included = it }
                        TextButton({ pickExcluded = false; picker.launch(null) }) { Text("Choose included folder") }
                    }
                    item {
                        RuleField("Excluded folders", excluded) { excluded = it }
                        TextButton({ pickExcluded = true; picker.launch(null) }) { Text("Choose excluded folder") }
                        folderError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                    item { RuleField("Excluded filenames", names) { names = it } }
                    item {
                        RuleField("Excluded filename regex", patterns, error != null) { patterns = it }
                        Text(error ?: "One rule per line. Names match exactly; regex matches any part of the filename. Both ignore case. Regex uses RE2 syntax (no look-around or backreferences).", style = MaterialTheme.typography.bodySmall,
                            color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    item { Text("Folder rules apply to the device scan. Filename exclusions also apply to files opened individually. Files are never deleted.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                FastScrollOverlay(scroll)
                }
            }
        }
    }
}

@Composable
private fun RuleField(label: String, value: String, invalid: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, minLines = 2, maxLines = 6, isError = invalid)
}
