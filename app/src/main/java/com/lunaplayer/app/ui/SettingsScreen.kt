package com.lunaplayer.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CompareArrows
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lunaplayer.app.data.*
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class SettingsPage(val title: String, val summary: String, val icon: ImageVector) {
    SOUND("Sound & playback", "Equalizer, volume, transitions and device behavior", Icons.Outlined.Equalizer),
    LIBRARY("Library & scanning", "Audio sources, folders and scan filters", Icons.Outlined.LibraryMusic),
    RULES("Playback rules", "Podcast mode, shuffle exclusions and saved positions", Icons.AutoMirrored.Outlined.PlaylistPlay),
    WIDGETS("Home screen widgets", "Add a widget or change its layout and controls", Icons.Outlined.Widgets),
    TRANSFER("Export and import", "Settings, favorites, playlists and saved setups", Icons.AutoMirrored.Outlined.CompareArrows),
    LOGGING("Local logging", "Record, review and export diagnostics on this device", Icons.Outlined.BugReport),
    ABOUT("About", "Version, build, source and open source licenses", Icons.Outlined.Info),
}

private data class SettingsSearchItem(val title: String, val path: String, val keywords: String, val destination: String)
private val soundSettingsItems = listOf(
    SettingsSearchItem("Equalizer", "Sound & playback", "graphic parametric bands filters frequency audio sound presets import export", "Sound/Equalizer"),
    SettingsSearchItem("Tone & stereo", "Sound & playback", "bass treble balance mono width channels", "Sound/Tone"),
    SettingsSearchItem("Volume & ReplayGain", "Sound & playback", "gain loudness preamp limiter clipping normalization", "Sound/Gain"),
    SettingsSearchItem("Playback behavior", "Sound & playback", "previous restart threshold crossfade fade gapless speed pitch silence sleep loop bookmark navigation", "Sound/Playback"),
    SettingsSearchItem("Output & devices", "Sound & playback", "bluetooth headphones headset focus interruptions duck resample sample rate buffer decoder audio path", "Sound/Output"),
)
private val settingsSearchItems by lazy {
    appearanceSearchEntries.map { SettingsSearchItem(it.label, "Appearance › ${it.section.label}", it.keywords,
        "Appearance/${it.section.name}/${it.group}") } +
    SettingsSearchItem("Appearance profiles", "Appearance", "save restore import export backup presets setup", "Appearance/Profiles") +
    soundSettingsItems + listOf(
        SettingsSearchItem("Library & scanning", "Library", "minimum track length duration filter scan folders exclusions import open audio files device", "local:LIBRARY"),
        SettingsSearchItem("Podcast mode", "Playback rules", "resume folder episode", "action:podcasts"),
        SettingsSearchItem("Shuffle exclusions", "Playback rules", "skip exclude folder", "action:shuffle"),
        SettingsSearchItem("Remembered positions", "Playback rules", "resume reset saved progress", "action:positions"),
        SettingsSearchItem("Home screen widgets", "Widgets", "artwork compact background buttons placement customize", "local:WIDGETS"),
        SettingsSearchItem("Export and import", "Settings", "backup restore file settings playback appearance sound favorites playlists bookmarks history widgets queue scan rules profiles presets", "Transfer"),
        SettingsSearchItem("Audio presets", "Export and import", "equalizer APO JSON sound", "Transfer/Presets"),
        SettingsSearchItem("Open source licenses", "About", "legal copyright dependencies third-party third party notices GPL libraries licences open-source", "action:licenses"),
        SettingsSearchItem("App version", "About", "Luna Player release build number github source code", "local:ABOUT"),
        SettingsSearchItem("Local logging", "Settings", "debug diagnostic logs record view share export troubleshoot", "Diagnostics"),
    )
}

@Composable
fun SettingsScreen(
    settings: AppSettings,
    onSettingsChange: (AppSettings) -> Unit,
    onRescan: () -> Unit,
    onImport: () -> Unit,
    onScanRules: () -> Unit = {},
    modifier: Modifier = Modifier,
    rules: PlaybackRulesState = PlaybackRulesState(),
    onRule: PlaybackRuleChange = { _, _, _, _, _ -> },
    onClearRules: (PlaybackRuleFeature) -> Unit = {},
    onResetPosition: (String?) -> Unit = {},
    onResetFolderPositions: (String) -> Unit = {},
    onAddCompactWidget: () -> Unit = {},
    onAddArtworkWidget: () -> Unit = {},
    onCustomizeWidgets: () -> Unit = {},
    onAppearance: () -> Unit = {},
    onNavigateSetting: (String) -> Unit = {},
    active: Boolean = true,
) {
    var managedFeature by remember { mutableStateOf<PlaybackRuleFeature?>(null) }
    var showPositions by remember { mutableStateOf(false) }
    var showLicenses by rememberSaveable { mutableStateOf(false) }
    var page by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val pages = rememberSaveableStateHolder()
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    fun open(destination: String) {
        keyboard?.hide(); focus.clearFocus()
        when {
            destination.startsWith("local:") -> page = SettingsPage.valueOf(destination.substringAfter(':'))
            destination == "action:podcasts" -> managedFeature = PlaybackRuleFeature.Podcast
            destination == "action:shuffle" -> managedFeature = PlaybackRuleFeature.ExcludeShuffle
            destination == "action:positions" -> showPositions = true
            destination == "action:licenses" -> showLicenses = true
            else -> onNavigateSetting(destination)
        }
    }
    BackHandler(active && (page != null || query.isNotEmpty())) {
        if (page != null) page = null else { query = ""; focus.clearFocus() }
    }
    val landscape = isLandscapeWindow()
    val searchField: @Composable (Modifier) -> Unit = { field ->
        OutlinedTextField(query, { query = it }, field, singleLine = true,
            label = { Text("Search settings", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(Icons.Outlined.Search, null) },
            trailingIcon = if (query.isEmpty()) null else {
                { IconButton({ query = ""; focus.clearFocus() }) {
                    Icon(Icons.Outlined.Close, "Clear settings search")
                } }
            })
    }
    Column(modifier.fillMaxSize()) {
        PageHeader(page?.title ?: "Settings", onBack = if (page == null) null else ({ page = null }),
            backDescription = "Back to settings", parentTitle = page?.let { "Settings" }) {
            if (landscape && page == null) searchField(Modifier.fillMaxWidth(.6f).padding(end = 12.dp, bottom = 6.dp))
        }
        pages.SaveableStateProvider(page?.name ?: "index") {
            val scroll = rememberScrollState()
            BoxWithConstraints(Modifier.weight(1f)) {
                val paired = canPairSettings(maxWidth)
                Column(Modifier.fillMaxSize().verticalScroll(scroll, overscrollEffect = null)
                    .padding(start = 20.dp, end = StandardScrollContentEnd, bottom = 24.dp).testTag("Settings content")) {
                    when (page) {
                        null -> {
                            if (!landscape) searchField(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 12.dp))
                            if (query.isBlank()) {
                                SettingsRows(listOf(null) + SettingsPage.entries, paired) { category ->
                                    if (category == null) {
                                        SettingsAction(Icons.Outlined.Palette, "Appearance", onAppearance,
                                            "Player, mini player, backgrounds, navigation and text")
                                    } else SettingsAction(category.icon, category.title, {
                                        when (category) {
                                            SettingsPage.LOGGING -> open("Diagnostics")
                                            SettingsPage.TRANSFER -> open("Transfer")
                                            else -> page = category
                                        }
                                    }, category.summary)
                                }
                            } else {
                                val terms = query.trim().lowercase().split(Regex("\\s+"))
                                val matches = remember(query) { settingsSearchItems.filter { item ->
                                    val searchable = "${item.title} ${item.path} ${item.keywords}".lowercase()
                                    terms.all(searchable::contains)
                                } }
                                Text("${matches.size} ${if (matches.size == 1) "result" else "results"}", style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
                                if (matches.isEmpty()) Text("Try a setting name, such as artwork, restart, Bluetooth or scanning.",
                                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                SettingsRows(matches, paired) { item ->
                                    SettingsAction(Icons.Outlined.Tune, item.title, { open(item.destination) }, item.path)
                                }
                            }
                        }
                        SettingsPage.SOUND -> SettingsSections(paired, first = {
                            SettingsHeading("Adjust your sound")
                            soundSettingsItems.take(3).forEach { item -> SettingsAction(Icons.Outlined.Equalizer, item.title,
                                { open(item.destination) }, when (item.destination) {
                                    "Sound/Equalizer" -> "Graphic bands and parametric filters"
                                    "Sound/Tone" -> "Bass, treble, balance and channel controls"
                                    else -> "Preamp, loudness normalization and limiting"
                                }) }
                        }) {
                            SettingsHeading("Playback and devices")
                            SettingsAction(Icons.Outlined.PlayCircle, "Playback behavior", { open("Sound/Playback") }, "Restart, crossfade, speed, sleep and looping")
                            SettingsAction(Icons.Outlined.Headphones, "Output & devices", { open("Sound/Output") }, "Audio format, interruptions and connection behavior")
                        }
                        SettingsPage.LIBRARY -> SettingsSections(paired, first = {
                            SettingsHeading("Audio sources")
                            SettingsAction(Icons.Outlined.FolderOff, "Scan folders and exclusions", onScanRules, "Choose which folders and filenames are included")
                            SettingsAction(Icons.Outlined.Refresh, "Scan device", onRescan, "Refresh audio files available on this device")
                            SettingsAction(Icons.Outlined.FolderOpen, "Open audio files", onImport, "Choose individual files through Android")
                        }) {
                            SettingsHeading("Scan filter")
                            var minDuration by remember(settings.minimumDurationSeconds) { mutableFloatStateOf(settings.minimumDurationSeconds.toFloat()) }
                            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("Minimum track length", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                Text(if (minDuration < 1) "No filter" else "${minDuration.roundToInt()} sec", color = MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.labelLarge)
                            }
                            Text("Hide audio shorter than this duration from the library.", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                            Slider(minDuration, { minDuration = it }, valueRange = 0f..120f, steps = 7,
                                onValueChangeFinished = { onSettingsChange(settings.copy(minimumDurationSeconds = minDuration.roundToInt())) },
                                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Minimum track length in seconds" })
                            SettingsHeading("Browsing")
                            Text("Use List options in a library view for its layout, sorting, visible details and track-tap behavior.",
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            SettingsAction(Icons.AutoMirrored.Outlined.ViewList, "Library appearance", { open("Appearance/LIBRARY/0") }, "Categories and alphabet scrollbar")
                        }
                        SettingsPage.RULES -> SettingsSections(paired, first = {
                            SettingsHeading("Track and folder overrides")
                            SettingsAction(Icons.Outlined.Podcasts, "Podcast mode", { managedFeature = PlaybackRuleFeature.Podcast }, "Resume selected tracks or folders from their last position")
                            SettingsAction(Icons.Outlined.Shuffle, "Shuffle exclusions", { managedFeature = PlaybackRuleFeature.ExcludeShuffle }, "Keep selected tracks out of shuffled playback")
                        }) {
                            SettingsHeading("Saved progress")
                            SettingsAction(Icons.Outlined.History, "Remembered positions (${rules.positions.size})", { showPositions = true }, "Review or reset individual saved positions")
                        }
                        SettingsPage.WIDGETS -> SettingsSections(paired, first = {
                            SettingsHeading("Customize")
                            SettingsAction(Icons.Outlined.Tune, "Customize widgets", onCustomizeWidgets, "Preview artwork, colors, spacing and button placement")
                        }) {
                            SettingsHeading("Add to your home screen")
                            SettingsAction(Icons.Outlined.Widgets, "Add compact widget", onAddCompactWidget, "A small playback bar")
                            SettingsAction(Icons.Outlined.Album, "Add artwork widget", onAddArtworkWidget, "A larger artwork-focused player")
                        }
                        SettingsPage.ABOUT -> LunaAbout { showLicenses = true }
                        SettingsPage.TRANSFER, SettingsPage.LOGGING -> Unit
                    }
                }
                FastScrollOverlay(scroll)
            }
        }
    }
    managedFeature?.let { feature ->
        PlaybackRulesManager(feature, rules, onRule, onClearRules, onResetPosition, onResetFolderPositions) { managedFeature = null }
    }
    if (showPositions) ResumePositionsManager(rules, onResetPosition) { showPositions = false }
    if (showLicenses) OpenSourceLicensesDialog { showLicenses = false }
}

@Composable
internal fun SettingsSections(paired: Boolean, first: @Composable () -> Unit, second: @Composable () -> Unit) {
    if (paired) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
            Column(Modifier.weight(1f)) { first() }
            Column(Modifier.weight(1f)) { second() }
        }
    } else {
        first()
        second()
    }
}

@Composable
private fun <T> SettingsRows(items: List<T>, paired: Boolean, content: @Composable (T) -> Unit) {
    items.chunked(if (paired) 2 else 1).forEachIndexed { index, row ->
        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
        SettingsSections(paired, first = { content(row.first()) }) {
            if (row.size == 2) content(row[1])
        }
    }
}

@Composable
private fun SettingsHeading(title: String) {
    Text(title, Modifier.fillMaxWidth().padding(top = if (isLandscapeWindow()) 10.dp else 24.dp, bottom = 6.dp).semantics { heading() },
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun PlaybackRulesManager(feature: PlaybackRuleFeature, state: PlaybackRulesState, onRule: PlaybackRuleChange,
    onClearRules: (PlaybackRuleFeature) -> Unit, onResetPosition: (String?) -> Unit, onResetFolderPositions: (String) -> Unit,
    onClose: () -> Unit) {
    val entries by produceState(emptyList<PlaybackRule>(), state.rules, feature) { value = withContext(Dispatchers.Default) { state.rules.values.filter { it.value(feature) != null }.sortedWith(compareBy({ it.scope.name }, { it.label.lowercase() })) } }
    var confirmClear by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onClose,
        title = { Text(if (feature == PlaybackRuleFeature.Podcast) "Podcast mode" else "Shuffle exclusions") },
        text = {
            Column {
                Text(if (feature == PlaybackRuleFeature.Podcast) "Resume from the last position. Set tracks or folders from their playback rules."
                    else "Skipped by shuffle; direct playback and playlist membership stay available.", style = MaterialTheme.typography.bodySmall)
                if (entries.isEmpty()) Text("No rules", Modifier.padding(vertical = 24.dp))
                else Box(Modifier.fillMaxWidth().heightIn(max = 420.dp).padding(top = 12.dp)) {
                val scroll = rememberLazyListState()
                LazyColumn(Modifier.fillMaxWidth(), state = scroll, contentPadding = PaddingValues(end = StandardScrollContentEnd)) {
                    items(entries, key = { it.scope.name + it.key }) { rule ->
                        val label = if (rule.scope == PlaybackRuleScope.Folder && rule.label == IMPORTED_FOLDER_KEY)
                            IMPORTED_FOLDER_LABEL else rule.label
                        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(if (rule.scope == PlaybackRuleScope.Folder) Icons.Outlined.Folder else Icons.Outlined.MusicNote, null, Modifier.size(20.dp))
                                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                                    Text(label, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(if (rule.value(feature) == true) if (rule.scope == PlaybackRuleScope.Folder) "On · includes subfolders" else "On" else "Off · override",
                                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                IconButton({ onRule(rule.scope, rule.key, rule.label, feature, null) }) {
                                    Icon(Icons.Outlined.Close, "Remove rule for $label")
                                }
                            }
                            if (feature == PlaybackRuleFeature.Podcast) TextButton({
                                if (rule.scope == PlaybackRuleScope.Folder) onResetFolderPositions(rule.key) else onResetPosition(rule.key)
                            }) { Text("Reset position${if (rule.scope == PlaybackRuleScope.Folder) "s" else ""}") }
                        }
                    }
                }
                FastScrollOverlay(scroll)
                }
            }
        }, confirmButton = { TextButton(onClose) { Text("Done") } },
        dismissButton = { if (entries.isNotEmpty()) TextButton({ confirmClear = true }) { Text("Remove all rules") } })
    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false }, title = { Text("Remove all rules?") },
        text = { Text(if (feature == PlaybackRuleFeature.Podcast) "Podcast mode will be disabled. Saved positions stay available to reset separately." else "All tracks will be eligible for shuffle.") },
        confirmButton = { TextButton({ onClearRules(feature); confirmClear = false }) { Text("Remove all") } },
        dismissButton = { TextButton({ confirmClear = false }) { Text("Cancel") } })
}

@Composable
private fun ResumePositionsManager(state: PlaybackRulesState, onReset: (String?) -> Unit, onClose: () -> Unit) {
    val positions by produceState(emptyList<ResumePosition>(), state.positions) { value = withContext(Dispatchers.Default) { state.positions.values.sortedBy { it.title.lowercase() } } }
    var confirmClear by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onClose, title = { Text("Remembered positions") }, text = {
        if (positions.isEmpty()) Text("No remembered positions")
        else Box(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
        val scroll = rememberLazyListState()
        LazyColumn(Modifier.fillMaxWidth(), state = scroll, contentPadding = PaddingValues(end = StandardScrollContentEnd)) {
            items(positions, key = ResumePosition::uri) { position ->
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(position.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(formatDuration(position.positionMs), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton({ onReset(position.uri) }) { Icon(Icons.Outlined.RestartAlt, "Reset position for ${position.title}") }
                }
            }
        }
        FastScrollOverlay(scroll)
        }
    }, confirmButton = { TextButton(onClose) { Text("Done") } },
        dismissButton = { if (positions.isNotEmpty()) TextButton({ confirmClear = true }) { Text("Reset all") } })
    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false }, title = { Text("Reset all positions?") },
        text = { Text("Saved podcasts will start from the beginning, including the current track.") },
        confirmButton = { TextButton({ onReset(null); confirmClear = false }) { Text("Reset all") } },
        dismissButton = { TextButton({ confirmClear = false }) { Text("Cancel") } })
}

@Composable
internal fun SettingsAction(icon: ImageVector, title: String, onClick: () -> Unit, subtitle: String? = null) {
    val landscape = isLandscapeWindow()
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = if (landscape) 10.dp else 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.primary.copy(alpha = .1f)) {
            Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
            }
        }
        Column(Modifier.weight(1f).padding(horizontal = if (landscape) 10.dp else 14.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp)) }
        }
        Icon(Icons.Outlined.ChevronRight, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
