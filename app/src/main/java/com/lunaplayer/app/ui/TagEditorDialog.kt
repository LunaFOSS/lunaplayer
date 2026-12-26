package com.lunaplayer.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lunaplayer.app.data.AudioTagField
import com.lunaplayer.app.data.AudioTagSnapshot
import com.lunaplayer.app.data.M4aTags
import com.lunaplayer.app.data.TagNames

/** In a short window, pin the actions above the scrolling form and on-screen keyboard. */
@Composable
internal fun TrackEditDialog(title: String, onDismissRequest: () -> Unit, keyLabel: String? = null,
    text: @Composable () -> Unit, confirmButton: @Composable () -> Unit, dismissButton: @Composable () -> Unit) {
    val landscape = isLandscapeWindow()
    val heading: @Composable () -> Unit = {
        Column {
            val lines = if (landscape) 1 else Int.MAX_VALUE
            Text(title, style = if (landscape) MaterialTheme.typography.titleLarge else LocalTextStyle.current,
                maxLines = lines, overflow = TextOverflow.Ellipsis)
            if (keyLabel != null) Text(keyLabel, style = MaterialTheme.typography.labelSmall,
                maxLines = lines, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (landscape) FullScreenInformationDialog(onDismissRequest) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { heading() }
                dismissButton()
                confirmButton()
            }
            HorizontalDivider()
            Box(Modifier.weight(1f).fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp)) { text() }
        }
    } else AlertDialog(onDismissRequest, title = heading, text = text,
        confirmButton = confirmButton, dismissButton = dismissButton)
}

@Composable
internal fun TagEditorDialog(snapshot: AudioTagSnapshot, busy: Boolean, error: String?,
    onDismiss: () -> Unit, onSave: (List<AudioTagField>) -> Unit, onGrantDocument: (() -> Unit)?) {
    var fields by remember(snapshot) { mutableStateOf(snapshot.fields.filter { it.editable }) }
    var adding by remember { mutableStateOf(false) }
    var discard by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val changed = fields != snapshot.fields.filter { it.editable }
    val dismiss = { if (!busy) { if (changed) discard = true else onDismiss() } }
    fun change(field: AudioTagField, values: List<String>) { fields = fields.map { if (it.key == field.key) it.copy(values = values) else it } }
    FullScreenInformationDialog(dismiss) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Edit tags", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton({ onSave(fields) }, enabled = changed && !busy) { Text("Save") }
                IconButton(dismiss, enabled = !busy) { Icon(Icons.Rounded.Close, "Close tag editor") }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth()) else HorizontalDivider()
            val scroll = rememberLazyListState()
            Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(Modifier.fillMaxSize().testTag("tag-editor-list"), state = scroll,
                contentPadding = PaddingValues(start = 20.dp, end = StandardScrollContentEnd, top = 20.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp), overscrollEffect = null) {
                item {
                    Text("${snapshot.format} · Changes are written only when you tap Save. Android may request write access.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (error != null) Text(error, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 12.dp))
                    if (onGrantDocument != null) TextButton(onGrantDocument, enabled = !busy) { Text("Grant write access") }
                }
                item {
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Find a field") }, singleLine = true)
                    TextButton({ adding = true }, enabled = !busy) { Icon(Icons.Rounded.Add, null); Text("Add field") }
                }
                items(fields.filter { query.isBlank() || it.key.contains(query, true) || it.label.contains(query, true) }, key = { it.key }) { field ->
                    Column(Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(field.label, style = MaterialTheme.typography.titleSmall)
                                if (field.label != field.key) SmallLabel(field.key)
                            }
                            IconButton({ fields = fields.filterNot { it.key == field.key } }, enabled = !busy) {
                                Icon(Icons.Rounded.DeleteOutline, "Remove ${field.key}")
                            }
                        }
                        field.values.forEachIndexed { index, text ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(text, { value -> change(field, field.values.toMutableList().apply { set(index, value) }) },
                                    Modifier.weight(1f).padding(bottom = 6.dp), enabled = !busy,
                                    label = { Text(if (field.values.size == 1) "Value" else "Value ${index + 1}") })
                                if (field.values.size > 1) IconButton({ change(field, field.values.filterIndexed { i, _ -> i != index }) }, enabled = !busy) {
                                    Icon(Icons.Rounded.Close, "Remove value ${index + 1} from ${field.key}")
                                }
                            }
                        }
                        if (tagAllowsMultipleValues(snapshot.format, field.key)) TextButton({ change(field, field.values + "") }, enabled = !busy) { Text("Add value") }
                        HorizontalDivider()
                    }
                }
                item { Text(if (snapshot.format == M4aTags.FORMAT) "Artwork, custom fields and repeated values remain unchanged."
                    else "Artwork and non-text fields remain unchanged.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            FastScrollOverlay(scroll)
            }
        }
    }
    if (adding) {
        var name by remember { mutableStateOf("") }
        var invalid by remember { mutableStateOf<String?>(null) }
        TrackEditDialog("Add field", onDismissRequest = { adding = false }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(when {
                    snapshot.format == M4aTags.FORMAT -> "Choose a standard M4A field. Custom fields are read-only."
                    snapshot.format.startsWith("ID3") -> "Choose a standard field or enter a custom name. Custom text fields use TXXX."
                    else -> "Choose a standard field or enter any Vorbis comment name."
                }, style = MaterialTheme.typography.bodySmall)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(TagNames.suggestions(snapshot.format)) { (label, key) -> AssistChip(onClick = { name = key }, label = { Text(label) }) }
                }
                OutlinedTextField(name, { name = it; invalid = null }, Modifier.fillMaxWidth(), label = { Text("Field name") }, singleLine = true)
                invalid?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }, confirmButton = {
            TextButton({ runCatching {
                val key = TagNames.normalizeNewKey(name, snapshot.format)
                require(fields.none { it.key == key } && snapshot.fields.none { !it.editable && it.key == key }) {
                    if (tagAllowsMultipleValues(snapshot.format, key)) "This field already exists. Add another value to it instead."
                    else "This field already exists."
                }
                fields = fields + AudioTagField(key, listOf("")); query = ""; adding = false
            }.onFailure { invalid = it.message } }, enabled = name.isNotBlank()) { Text("Add") }
        }, dismissButton = { TextButton({ adding = false }) { Text("Cancel") } })
    }
    if (discard) AlertDialog(onDismissRequest = { discard = false }, title = { Text("Discard tag edits?") },
        text = { Text("The audio file has not been changed.") },
        confirmButton = { TextButton({ discard = false; onDismiss() }) { Text("Discard") } },
        dismissButton = { TextButton({ discard = false }) { Text("Keep editing") } })
}

/** Edit one raw field while retaining the complete baseline for the existing verified transaction. */
internal fun replaceTagField(snapshot: AudioTagSnapshot, key: String, values: List<String>): List<AudioTagField> {
    require(snapshot.canEdit) { "This tag format is read-only." }
    val field = snapshot.fields.singleOrNull { it.key == key } ?: error("This field is no longer available.")
    require(field.editable) { "This field is read-only." }
    require(tagAllowsMultipleValues(snapshot.format, key) || values.size <= 1) { "This field has one text value." }
    return snapshot.fields.mapNotNull { existing ->
        if (existing.key != key) existing else values.takeIf { it.isNotEmpty() }?.let { existing.copy(values = it.toList()) }
    }
}

private fun tagAllowsMultipleValues(format: String, key: String): Boolean = format != M4aTags.FORMAT && !(format.startsWith("ID3") &&
    (key == "TRCK" || key == "TPOS" || key.startsWith("COMM:") || key.startsWith("USLT:") || key.startsWith("W") || key.startsWith("UFID:")))

@Composable
internal fun TagFieldEditorDialog(snapshot: AudioTagSnapshot, field: AudioTagField, busy: Boolean, error: String?,
    onDismiss: () -> Unit, onSave: (List<AudioTagField>) -> Unit, onGrantDocument: (() -> Unit)?) {
    var values by remember(snapshot, field.key) { mutableStateOf(field.values) }
    val changed = values != field.values
    TrackEditDialog("Edit ${field.label}", onDismissRequest = { if (!busy) onDismiss() },
        keyLabel = field.key.takeIf { field.label != it },
        text = {
            val scroll = rememberLazyListState()
            Box(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
            LazyColumn(Modifier.fillMaxWidth().testTag("single-tag-values"), state = scroll,
                contentPadding = PaddingValues(end = StandardScrollContentEnd), verticalArrangement = Arrangement.spacedBy(8.dp), overscrollEffect = null) {
                if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                if (error != null) item { Text(error, color = MaterialTheme.colorScheme.error) }
                if (onGrantDocument != null) item {
                    TextButton(onGrantDocument, enabled = !busy) { Text("Grant write access") }
                }
                if (values.isEmpty()) item {
                    Text("Field will be removed")
                    TextButton({ values = field.values }, enabled = !busy) { Text("Undo") }
                }
                itemsIndexed(values) { index, value ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(value, { edited -> values = values.toMutableList().apply { set(index, edited) } },
                            Modifier.weight(1f).testTag("single-tag-value-$index"), enabled = !busy,
                            label = { Text(if (values.size == 1) "Value" else "Value ${index + 1}") })
                        if (values.size > 1) IconButton({ values = values.filterIndexed { item, _ -> item != index } }, enabled = !busy) {
                            Icon(Icons.Rounded.Close, "Remove value ${index + 1}")
                        }
                    }
                }
                if (values.isNotEmpty()) item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        if (tagAllowsMultipleValues(snapshot.format, field.key)) TextButton({ values = values + "" }, enabled = !busy) { Text("Add value") }
                        TextButton({ values = emptyList() }, enabled = !busy) { Text("Remove field") }
                    }
                }
            }
            FastScrollOverlay(scroll)
            }
        },
        confirmButton = {
            TextButton({ onSave(replaceTagField(snapshot, field.key, values)) }, enabled = changed && !busy) { Text("Save") }
        },
        dismissButton = { TextButton(onDismiss, enabled = !busy) { Text("Cancel") } })
}
