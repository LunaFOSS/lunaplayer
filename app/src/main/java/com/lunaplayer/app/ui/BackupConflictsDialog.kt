package com.lunaplayer.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.lunaplayer.app.data.BackupConflict
import com.lunaplayer.app.data.BackupResolution
import com.lunaplayer.app.data.BackupResolutions

@Composable
internal fun BackupConflictsDialog(
    conflicts: List<BackupConflict>, resolutions: BackupResolutions,
    onChange: (BackupResolutions) -> Unit, onClose: () -> Unit,
) {
    val remaining = conflicts.count { it.key !in resolutions }
    val history = conflicts.any { it.key.section == "history" }
    var open by rememberSaveable {
        mutableIntStateOf(conflicts.indexOfFirst { it.key !in resolutions }.coerceAtLeast(0))
    }
    val active = conflicts.getOrNull(open)
    fun resolveRemaining(choice: BackupResolution) {
        val next = resolutions.toMutableMap()
        for (conflict in conflicts) {
            if (choice == BackupResolution.Skip || conflict.key.section == "history") {
                next.putIfAbsent(conflict.key, choice)
            }
        }
        onChange(next)
    }
    val summary: @Composable () -> Unit = {
        Text("Several backup records match each item. Choose a record or skip the item to keep this device’s data. " +
            "Changes take effect when you apply the import.", style = MaterialTheme.typography.bodyMedium)
        if (history) Text("Merging history keeps the highest play count, longest listening time and latest play date. Counts never add together.",
            Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (history) TextButton({ resolveRemaining(BackupResolution.MergeHistory) },
                enabled = conflicts.any { it.key.section == "history" && it.key !in resolutions }) {
                Text("Merge remaining histories")
            }
            TextButton({ resolveRemaining(BackupResolution.Skip) }, enabled = remaining > 0) { Text("Skip remaining") }
        }
    }
    FullScreenInformationDialog(onClose) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            PageHeader("Resolve matches", parentTitle = "$remaining of ${conflicts.size} remaining", onBack = onClose,
                backDescription = "Back to import review") {
                TextButton(onClose) { Text("Done") }
            }
            HorizontalDivider()
            val scroll = rememberLazyListState()
            SettingsPanes(Modifier.weight(1f).fillMaxWidth(), summary = summary) { split ->
                // Keep both the target list and the expanded set of records lazy. Only the
                // open index is saved here, never file paths or a large map of decisions.
                fun LazyListScope.targets(start: Int, end: Int) {
                    items(end - start, key = { start + it }, contentType = { "target" }) {
                        val index = start + it
                        val conflict = conflicts[index]
                        ConflictHeading(conflict, resolutions[conflict.key], open == index) {
                            open = if (open == index) -1 else index
                        }
                    }
                }
                LazyColumn(Modifier.fillMaxSize().testTag("Backup matches"), state = scroll,
                    contentPadding = PaddingValues(start = 20.dp, end = StandardScrollContentEnd, top = 12.dp, bottom = 16.dp)) {
                    if (!split) item(key = "summary") { summary() }
                    val offset = if (active == null) 0 else open + 1
                    targets(0, offset)
                    if (active != null) {
                        val selected = resolutions[active.key]
                        fun choose(choice: BackupResolution) = onChange(resolutions + (active.key to choice))
                        item(key = "skip") {
                            ConflictOption("Skip this item", active.local?.let { "On this device · $it" },
                                selected == BackupResolution.Skip) { choose(BackupResolution.Skip) }
                        }
                        if (active.key.section == "history") item(key = "merge") {
                            ConflictOption("Merge history", "Keep the highest values", selected == BackupResolution.MergeHistory) {
                                choose(BackupResolution.MergeHistory)
                            }
                        }
                        items(active.candidates.size, key = { "record-$open-$it" }, contentType = { "record" }) { index ->
                            val record = active.candidates[index]
                            val choice = BackupResolution.Use(record.source)
                            ConflictOption(record.label, record.value, selected == choice,
                                source = record.source.takeUnless { it == record.label }) { choose(choice) }
                        }
                    }
                    targets(offset, conflicts.size)
                }
                FastScrollOverlay(scroll)
            }
        }
    }
}

@Composable
private fun ConflictHeading(conflict: BackupConflict, choice: BackupResolution?, expanded: Boolean, onClick: () -> Unit) {
    val section = when (conflict.key.section) {
        "history" -> "Listening history"
        "rules" -> "Playback rules"
        else -> "Resume positions"
    }
    val status = when (choice) {
        BackupResolution.Skip -> "Skipped"
        BackupResolution.MergeHistory -> "Merge history"
        is BackupResolution.Use -> "Record selected"
        null -> "Choose a record"
    }
    Row(Modifier.fillMaxWidth().padding(top = 6.dp).clip(MaterialTheme.shapes.medium)
        .background(MaterialTheme.colorScheme.surfaceContainer)
        .semantics { heading(); stateDescription = if (expanded) "Expanded" else "Collapsed" }
        .clickable(role = Role.Button, onClick = onClick).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("$section · $status", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Text(conflict.title, style = MaterialTheme.typography.titleMedium)
            if (conflict.detail.isNotBlank()) Text(conflict.detail, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
    }
}

@Composable
private fun ConflictOption(title: String, detail: String?, selected: Boolean, source: String? = null, onChoose: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(MaterialTheme.shapes.medium)
        .selectable(selected, role = Role.RadioButton, onClick = onChoose).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick = null)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium)
            if (source != null) Text(source, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
