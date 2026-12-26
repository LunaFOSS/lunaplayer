package com.lunaplayer.app.ui

import kotlin.math.roundToInt
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.lunaplayer.app.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// Only one bounded profile is retained while its review, export or edit dialog is open.
private val focusedProfileSaver = listSaver<AppearanceProfile?, String>(
    save = { it?.let { profile -> listOf(profile.id, profile.name, profile.sectionsJson) }.orEmpty() },
    restore = { if (it.isEmpty()) null else AppearanceProfile(it[0], it[1], it[2]) },
)

@Composable
internal fun AppearanceProfiles(
    settings: AppSettings,
    onApply: (AppSettings) -> Unit,
    onDismiss: () -> Unit,
    playerPreview: @Composable (AppSettings) -> Unit,
    miniPreview: @Composable (AppSettings) -> Unit,
) {
    val context = LocalContext.current
    val store = remember { AppearanceProfileStore(File(context.filesDir, "appearance-profiles.json")) }
    val scope = rememberCoroutineScope()
    var profiles by remember { mutableStateOf<List<AppearanceProfile>>(emptyList()) }
    var busy by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var saveOpen by rememberSaveable { mutableStateOf(false) }
    var rename by rememberSaveable(stateSaver = focusedProfileSaver) { mutableStateOf<AppearanceProfile?>(null) }
    var delete by rememberSaveable(stateSaver = focusedProfileSaver) { mutableStateOf<AppearanceProfile?>(null) }
    var review by rememberSaveable(stateSaver = focusedProfileSaver) { mutableStateOf<AppearanceProfile?>(null) }
    var imported by rememberSaveable { mutableStateOf(false) }
    var export by rememberSaveable(stateSaver = focusedProfileSaver) { mutableStateOf<AppearanceProfile?>(null) }
    var exportText by rememberSaveable { mutableStateOf("") }
    fun operation(work: suspend () -> Unit) {
        busy = true; error = null; notice = null
        scope.launch {
            try { work() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "The appearance profile could not be saved." }
            finally { busy = false }
        }
    }
    LaunchedEffect(store) {
        try { profiles = store.load() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = "Saved profiles could not be opened. ${e.message.orEmpty()}" }
        finally { busy = false }
    }
    val importer = rememberLauncherForActivityResult(PickImportFile) { uri ->
        if (uri != null) operation {
            val profile = withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.use(AppearanceProfileCodec::read)
                    ?: error("The appearance file could not be opened.")
            }
            review = profile; imported = true
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) operation {
            withContext(Dispatchers.IO) {
                context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(exportText.toByteArray(Charsets.UTF_8)) }
                    ?: error("The appearance file could not be written.")
            }
            notice = "Appearance profile exported."
        }
    }
    ProfilePage("Appearance profiles", onDismiss) {
        val scroll = rememberLazyListState()
        ProfilePanels(actionsFirst = true, actions = { beside ->
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text("Save a visual setup, try another, and bring selected sections to another device.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp))
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    maxItemsInEachRow = if (beside) 1 else 2) {
                    FilledTonalButton({ saveOpen = true }, enabled = !busy && profiles.size < AppearanceProfileStore.MAX_PROFILES,
                        modifier = Modifier.weight(1f)) { Icon(Icons.Rounded.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Save current") }
                    OutlinedButton({ importer.launch(ImportFile.Settings) },
                        enabled = !busy, modifier = Modifier.weight(1f)) { Icon(Icons.Rounded.FileOpen, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Import") }
                }
                Text("${profiles.size} / ${AppearanceProfileStore.MAX_PROFILES} saved", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 12.dp))
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 8.dp)) }
                notice?.let { Text(it, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(vertical = 8.dp)) }
            }
        }) {
            Box(Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize().testTag("Appearance profiles list"), state = scroll,
                    contentPadding = PaddingValues(start = 16.dp, end = StandardScrollContentEnd, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (profiles.isEmpty() && !busy) item {
                        Text("Your saved setups will appear here. Built-in presets remain available in Appearance.",
                            Modifier.padding(vertical = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    items(profiles, key = { it.id }) { profile ->
                        var menu by remember { mutableStateOf(false) }
                        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                            Row(Modifier.fillMaxWidth().clickable(enabled = !busy) { review = profile; imported = false }
                                .padding(start = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(profile.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(profile.sections.joinToString(" · ") { it.label }, style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Box {
                                    IconButton({ menu = true }, enabled = !busy) { Icon(Icons.Rounded.MoreVert, "Options for ${profile.name}") }
                                    DropdownMenu(menu, { menu = false }) {
                                        DropdownMenuItem({ Text("Review and apply") }, { review = profile; imported = false; menu = false })
                                        DropdownMenuItem({ Text("Export") }, { export = profile; menu = false })
                                        DropdownMenuItem({ Text("Rename") }, { rename = profile; menu = false })
                                        DropdownMenuItem({ Text("Delete saved profile") }, { delete = profile; menu = false })
                                    }
                                }
                            }
                        }
                    }
                }
                FastScrollBar(scroll, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
            }
        }
    }
    if (saveOpen) ProfileNameDialog("Save current appearance", "", "Save", { saveOpen = false }) { name ->
        val snapshot = AppearanceProfileCodec.capture(name, settings)
        saveOpen = false
        operation { profiles = store.save(snapshot); notice = "Saved ${snapshot.name}." }
    }
    rename?.let { profile -> ProfileNameDialog("Rename appearance profile", profile.name, "Rename", { rename = null }) { name ->
        rename = null
        operation { profiles = store.save(profile.renamed(name)); notice = "Profile renamed." }
    } }
    delete?.let { profile -> AlertDialog(onDismissRequest = { delete = null }, title = { Text("Delete ${profile.name}?") },
        text = { Text("This removes the saved appearance profile. Your current appearance stays as it is.") },
        confirmButton = { TextButton({ delete = null; operation { profiles = store.delete(profile.id) } }) { Text("Delete") } },
        dismissButton = { TextButton({ delete = null }) { Text("Cancel") } }) }
    review?.let { profile -> ProfileReview(profile, settings, imported, busy, { review = null }, playerPreview, miniPreview, error) { selected, saveCopy ->
        val applied = AppearanceProfileCodec.apply(profile, settings, selected)
        if (saveCopy) operation {
            profiles = store.save(profile)
            onApply(applied); review = null; notice = "Applied ${profile.name} and saved a copy."
        } else { onApply(applied); review = null; notice = "Applied ${profile.name}." }
    } }
    export?.let { profile -> ProfileExport(profile, { export = null }) { selected ->
        exportText = AppearanceProfileCodec.encode(profile, selected)
        export = null
        val filename = profile.name.replace(Regex("[^\\p{L}\\p{N} ._-]"), "_").take(64)
        exporter.launch(playerExportName("appearance-$filename"))
    } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProfilePage(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {},
    content: @Composable () -> Unit) {
    // These are full-screen pages: own the system-bar regions as well as the content.
    // Scaffold applies the safe insets and the dialog sets its own icon contrast,
    // including when returning from Android's document picker.
    Dialog(onDismissRequest = onBack, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
    )) {
        val view = LocalView.current
        val window = (view.parent as? DialogWindowProvider)?.window
        val darkIcons = darkStatusIcons(MaterialTheme.colorScheme.surface)
        DisposableEffect(window, view, darkIcons) {
            val controller = window?.let { WindowCompat.getInsetsController(it, view) }
            val previousStatus = controller?.isAppearanceLightStatusBars
            val previousNavigation = controller?.isAppearanceLightNavigationBars
            controller?.isAppearanceLightStatusBars = darkIcons
            controller?.isAppearanceLightNavigationBars = darkIcons
            onDispose {
                if (previousStatus != null) controller.isAppearanceLightStatusBars = previousStatus
                if (previousNavigation != null) controller.isAppearanceLightNavigationBars = previousNavigation
            }
        }
        BackHandler(onBack = onBack)
        Surface(Modifier.fillMaxSize()) {
            Scaffold(topBar = {
                if (isLandscapeWindow()) PageHeader(title, onBack = onBack, actions = actions,
                    modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)))
                else TopAppBar(title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) }, navigationIcon = {
                    IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                }, actions = actions)
            }) { padding -> Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) { content() } }
        }
    }
}

/** Short windows keep profile actions available alongside the full-height list. */
@Composable
private fun ProfilePanels(actionsFirst: Boolean, actions: @Composable (Boolean) -> Unit, list: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val beside = isLandscapeWindow() && maxWidth >= 420.dp
        val actionHeight = maxHeight / 2
        if (beside) {
            Row(Modifier.fillMaxSize()) {
                val actionsScroll = rememberScrollState()
                Box(Modifier.fillMaxWidth(.4f).fillMaxHeight()) {
                    Column(Modifier.fillMaxSize().verticalScroll(actionsScroll).padding(end = 8.dp),
                        verticalArrangement = Arrangement.Center) { actions(true) }
                    FastScrollOverlay(actionsScroll)
                }
                VerticalDivider()
                Box(Modifier.weight(1f).fillMaxHeight().padding(top = 12.dp)) { list() }
            }
        } else Column(Modifier.fillMaxSize()) {
            val controls: @Composable () -> Unit = {
                if (actionHeight < 180.dp) {
                    val scroll = rememberScrollState()
                    Box(Modifier.heightIn(max = actionHeight)) {
                        Column(Modifier.verticalScroll(scroll)) { actions(false) }
                        FastScrollOverlay(scroll)
                    }
                } else actions(false)
            }
            if (actionsFirst) controls()
            Box(Modifier.weight(1f)) { list() }
            if (!actionsFirst) controls()
        }
    }
}

@Composable
internal fun ProfileReview(profile: AppearanceProfile, settings: AppSettings, imported: Boolean, busy: Boolean,
    onDismiss: () -> Unit, playerPreview: @Composable (AppSettings) -> Unit, miniPreview: @Composable (AppSettings) -> Unit,
    error: String? = null,
    onApply: (Set<AppearanceProfileSection>, Boolean) -> Unit) {
    var selected by rememberSaveable(profile.id) { mutableStateOf(profile.sections) }
    var saveCopy by rememberSaveable { mutableStateOf(false) }
    var preview by rememberSaveable { mutableStateOf<String?>(null) }
    val landscape = isLandscapeWindow()
    var landscapePreview by rememberSaveable { mutableStateOf(landscape) }
    val result = remember(profile, settings, selected) { AppearanceProfileCodec.apply(profile, settings, selected) }
    val offered = remember(profile, settings) { AppearanceProfileCodec.apply(profile, settings, profile.sections) }
    val density = LocalDensity.current
    val parent = LocalAppearance.current
    val baseDensity = Density(density.density / parent.uiScale, density.fontScale / parent.textScale)
    ProfilePage(if (imported) "Review imported appearance" else "Review appearance profile", onDismiss) {
        val scroll = rememberLazyListState()
        ProfilePanels(actionsFirst = false, actions = { beside ->
            Column(Modifier.padding(horizontal = 16.dp)) {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    maxItemsInEachRow = if (beside) 1 else 2) {
                    TextButton({ preview = "player" }, if (beside) Modifier.fillMaxWidth() else Modifier) { Text("Preview player") }
                    TextButton({ preview = "mini" }, if (beside) Modifier.fillMaxWidth() else Modifier) { Text("Preview mini player") }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
                FilledTonalButton({ onApply(selected, saveCopy) }, enabled = selected.isNotEmpty() && !busy,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)) { Text("Apply selected sections") }
            }
        }) {
            Box(Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize().testTag("Appearance profile sections"), state = scroll,
                    contentPadding = PaddingValues(start = 16.dp, end = StandardScrollContentEnd, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        Text(profile.name, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 12.dp))
                        Text("Choose the sections to apply. Music, audio settings, scanning and list playback behavior are preserved.",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp))
                    }
                    items(profile.sections.toList(), key = { it.key }) { section ->
                        ProfileSectionRow(section.label, profileSummary(section, offered), section in selected) {
                            selected = if (it) selected + section else selected - section
                        }
                    }
                    if (imported) item {
                        ProfileSectionRow("Save a copy", "Keep all imported sections in your saved profiles", saveCopy) { saveCopy = it }
                    }
                }
                FastScrollBar(scroll, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
            }
        }
    }
    preview?.let { kind -> ProfilePage(if (kind == "player") "Player preview" else "Mini player preview", { preview = null }) {
        CompositionLocalProvider(LocalDensity provides baseDensity) {
        LunaTheme(result) { Surface(Modifier.fillMaxSize()) {
            if (kind == "player") Column(Modifier.fillMaxSize()) {
                PlayerOrientationTabs(landscapePreview) { landscapePreview = it }
                Box(Modifier.weight(1f).fillMaxWidth()) { PlayerPreviewViewport(landscapePreview) { playerPreview(result) } }
            } else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) { miniPreview(result) }
        } }
        }
    } }
}

/** Keep the confirmation above the keyboard and leave room for sections even with a long profile name. */
@Composable
private fun ProfileForm(title: String, onDismiss: () -> Unit, confirm: String, enabled: Boolean, onConfirm: () -> Unit,
    content: @Composable () -> Unit) {
    val action: @Composable () -> Unit = { TextButton(onConfirm, enabled = enabled) { Text(confirm) } }
    if (isLandscapeWindow()) {
        ProfilePage(title, onDismiss, actions = { action() }) {
            Box(Modifier.fillMaxSize().imePadding().padding(horizontal = 16.dp)) { content() }
        }
    } else AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = content, confirmButton = action,
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}

@Composable
private fun ProfileExport(profile: AppearanceProfile, onDismiss: () -> Unit, onExport: (Set<AppearanceProfileSection>) -> Unit) {
    var selected by rememberSaveable(profile.id) { mutableStateOf(profile.sections) }
    ProfileForm("Export ${profile.name}", onDismiss, "Choose file", selected.isNotEmpty(), { onExport(selected) }) {
        val scroll = rememberLazyListState()
        Box(if (isLandscapeWindow()) Modifier.fillMaxSize() else Modifier.heightIn(max = 360.dp)) {
            LazyColumn(state = scroll, contentPadding = PaddingValues(end = StandardScrollContentEnd)) {
                items(profile.sections.toList(), key = { it.key }) { section ->
                    ProfileSectionRow(section.label, null, section in selected) { selected = if (it) selected + section else selected - section }
                }
            }
            FastScrollOverlay(scroll)
        }
    }
}

@Composable
private fun ProfileSectionRow(label: String, summary: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox, onValueChange = onChange).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked, null)
            Column(Modifier.padding(start = 10.dp).weight(1f)) {
                Text(label, style = MaterialTheme.typography.titleSmall)
                summary?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}

@Composable
private fun ProfileNameDialog(title: String, initial: String, confirm: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var value by rememberSaveable { mutableStateOf(initial) }
    val valid = runCatching { AppearanceProfileCodec.validName(value) }.isSuccess
    ProfileForm(title, onDismiss, confirm, valid, { onConfirm(value.trim()) }) {
        Box(Modifier.verticalScroll(rememberScrollState())) {
            OutlinedTextField(value, { value = it.take(80) }, label = { Text("Profile name") }, singleLine = true,
                supportingText = { Text("${value.length} / 80") }, modifier = Modifier.fillMaxWidth())
        }
    }
}

private fun profileSummary(section: AppearanceProfileSection, settings: AppSettings): String {
    val a = settings.appearance; val p = a.player; val n = a.navigation
    fun label(value: String) = value.replace('-', ' ').replaceFirstChar { it.uppercase() }
    return when (section) {
        AppearanceProfileSection.PLAYER -> "${(p.artworkScale * 100).toInt()}% artwork · ${p.actions.size} quick actions · ${label(p.motion)} motion" +
            (if (settings.waveformSeekbar) " · Waveform" else " · Standard seek bar") +
            (if (a.landscapePlayer == null) "\nLandscape follows portrait" else "\nSeparate landscape layout included")
        AppearanceProfileSection.BACKGROUND -> "${label(a.background)} · ${(a.backgroundBrightness * 100).toInt()}% brightness · ${(a.backgroundDim * 100).toInt()}% dimming"
        AppearanceProfileSection.MINI_PLAYER -> "${label(n.miniPlayerLayout)} · ${n.miniPlayerControls.size} controls · ${label(n.miniPlayerControlsPlacement)} placement"
        AppearanceProfileSection.NAVIGATION -> "${label(n.style)} · Opens to ${n.startDestination}\n${n.destinations.joinToString(" · ")}"
        AppearanceProfileSection.LIBRARY -> "${n.libraryCategories.joinToString(" · ")}\nList layouts, artwork and metadata · Alphabet letters ${if (a.scrollLetters) "on" else "off"}"
        AppearanceProfileSection.INTERFACE -> "${label(settings.theme)} · ${label(a.accent)} accent · ${label(a.font)} font · ${(a.uiScale * 100).roundToInt()}% interface · ${(a.textScale * 100).roundToInt()}% text"
    }
}
