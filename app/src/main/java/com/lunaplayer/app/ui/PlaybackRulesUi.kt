package com.lunaplayer.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lunaplayer.app.data.*

typealias PlaybackRuleChange = (PlaybackRuleScope, String, String, PlaybackRuleFeature, Boolean?) -> Unit

@Composable
fun TrackPlaybackRulesDialog(track: Track, state: PlaybackRulesState, onRule: PlaybackRuleChange,
    onResetPosition: () -> Unit = {}, onClose: () -> Unit) {
    AlertDialog(onDismissRequest = onClose, title = { Text("Playback rules") }, text = {
        val scroll = rememberScrollState()
        Box {
            Column(Modifier.verticalScroll(scroll).padding(end = StandardScrollContentEnd)) {
                Text(track.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("Podcast mode resumes where you stopped. Shuffle exclusions still allow direct playback. Track rules override folders.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp))
                PlaybackRuleFeature.entries.forEach { feature ->
                    val label = if (feature == PlaybackRuleFeature.Podcast) "Podcast mode" else "Exclude from shuffle"
                    RuleSwitch(label, state.enabled(track, feature)) { enabled -> onRule(PlaybackRuleScope.Track, track.uri, track.title, feature, enabled) }
                    if (state.rule(PlaybackRuleScope.Track, track.uri)?.value(feature) != null && track.folder.isNotBlank()) {
                        TextButton({ onRule(PlaybackRuleScope.Track, track.uri, track.title, feature, null) }, contentPadding = PaddingValues(0.dp)) {
                            Text("Use folder ${if (feature == PlaybackRuleFeature.Podcast) "podcast" else "shuffle"} rule", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                state.positions[track.uri]?.let { position ->
                    TextButton(onResetPosition) { Text("Reset position · ${formatDuration(position.positionMs)}") }
                }
                if (track.folder.isNotBlank()) {
                    HorizontalDivider(Modifier.padding(vertical = 12.dp))
                    Text("Folder", style = MaterialTheme.typography.titleSmall)
                    Text(track.folderLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp, bottom = 8.dp))
                    FolderPlaybackRules(track.folder, state, onRule)
                }
            }
            FastScrollOverlay(scroll)
        }
    }, confirmButton = { TextButton(onClose) { Text("Done") } })
}

@Composable
fun FolderPlaybackRules(folder: String, state: PlaybackRulesState, onRule: PlaybackRuleChange) {
    PlaybackRuleFeature.entries.forEach { feature ->
        RuleSwitch(if (feature == PlaybackRuleFeature.Podcast) "Folder podcast mode" else "Exclude folder from shuffle", state.folderEnabled(folder, feature)) {
            onRule(PlaybackRuleScope.Folder, folder, folder, feature, it)
        }
    }
}

@Composable
private fun RuleSwitch(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Switch, onValueChange = onChange).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(end = 12.dp))
        Switch(checked, onCheckedChange = null)
    }
}
