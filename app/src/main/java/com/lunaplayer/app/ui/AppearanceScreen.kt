package com.lunaplayer.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lunaplayer.app.data.*
import com.lunaplayer.app.playback.PlaybackState
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.abs

enum class AppearanceSection(val label: String) {
    PLAYER("Player"), BACKGROUND("Background"), MINI_PLAYER("Mini player"), NAVIGATION("Navigation"), LIBRARY("Library"), INTERFACE("Interface")
}

/** Settings apply immediately; continuous sliders preview locally and persist on release. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppearanceScreen(
    settings: AppSettings,
    onSettingsChange: (AppSettings) -> Unit,
    onBack: () -> Unit,
    track: Track? = null,
    repository: LibraryRepository? = null,
    onPreviousBehavior: (() -> Unit)? = null,
    initialSection: AppearanceSection = AppearanceSection.PLAYER,
    initialGroup: Int? = null,
    initialProfiles: Boolean = false,
    active: Boolean = true,
) {
    var section by rememberSaveable(initialSection) { mutableStateOf(initialSection) }
    var previewExpanded by rememberSaveable { mutableStateOf(false) }
    var presetsOpen by remember { mutableStateOf(false) }
    var profilesOpen by rememberSaveable(initialProfiles) { mutableStateOf(initialProfiles) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var resetSection by rememberSaveable { mutableStateOf<AppearanceSection?>(null) }
    val landscapeWindow = isLandscapeWindow()
    var landscape by rememberSaveable { mutableStateOf(landscapeWindow) }
    var followPortraitConfirmation by rememberSaveable { mutableStateOf(false) }
    var displayed by remember(settings) { mutableStateOf(settings) }
    val a = displayed.appearance
    val p = a.playerForOrientation(landscape)
    val n = a.navigation
    val scrollStates = AppearanceSection.entries.map { rememberLazyListState() }
    val libraryScroll = rememberScrollState()
    val interfaceScroll = rememberScrollState()
    val primaryScroll = if (section == AppearanceSection.LIBRARY) libraryScroll else interfaceScroll
    var requestedGroup by rememberSaveable(initialSection, initialGroup) { mutableStateOf(initialGroup) }
    fun change(next: AppSettings) { displayed = next; onSettingsChange(next) }
    fun appearance(next: AppearancePreferences) = change(displayed.copy(appearance = next.normalized()))
    fun player(next: PlayerAppearance) = appearance(a.withPlayerForOrientation(landscape, next))
    fun previewPlayer(next: PlayerAppearance) { displayed = displayed.copy(appearance = a.withPlayerForOrientation(landscape, next)) }
    fun navigation(next: NavigationAppearance) = appearance(a.copy(navigation = next))
    fun preview(next: AppearancePreferences) { displayed = displayed.copy(appearance = next.normalized()) }
    fun commit() { onSettingsChange(displayed) }
    BackHandler(active, onBack)
    val actions: @Composable RowScope.() -> Unit = {
        IconButton({ searchOpen = true }) { Icon(Icons.Rounded.Search, "Search appearance settings") }
        Box {
            TextButton({ presetsOpen = true }) { Text("Presets"); Icon(Icons.Rounded.KeyboardArrowDown, null, Modifier.size(18.dp)) }
            DropdownMenu(presetsOpen, { presetsOpen = false }) {
                DropdownMenuItem(text = { Text("My appearance profiles") }, leadingIcon = {
                    Icon(Icons.Rounded.Bookmarks, null)
                }, onClick = { presetsOpen = false; profilesOpen = true })
                HorizontalDivider()
                listOf("balanced" to "Balanced", "artwork" to "Artwork", "compact" to "Compact", "details" to "Details").forEach { (id, label) ->
                    DropdownMenuItem(text = { Column { Text(label); Text("${if (landscape) "Landscape" else "Portrait"} + shared background · ${presetDescription(id)}",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } },
                        modifier = Modifier.semantics { contentDescription = "$label preset" }, onClick = {
                            val preset = a.withPlayerPreset(id, landscape)
                            change(displayed.copy(appearance = preset, artworkBackground = preset.background != "solid"))
                            presetsOpen = false
                        })
                }
            }
        }
    }
    val primaryGroup: @Composable () -> Unit = {
        when (section) {
            AppearanceSection.INTERFACE -> AppearanceGroup("Color") {
                LunaColors(displayed.theme, listOf("system", "light", "dark"), { change(displayed.copy(theme = it)) },
                    a.accent, appearanceAccentIds) { appearance(a.copy(accent = it)) }
            }
            AppearanceSection.LIBRARY -> AppearanceGroup("Fast scrolling") {
                AppearanceSwitch("Alphabet letters", "Jump through track and collection lists, including playlists and the queue. A–Z, # for numbers and punctuation, * for everything else.", a.scrollLetters) { appearance(a.copy(scrollLetters = it)) }
                AppearanceSwitch("Letter vibration", "Tactile feedback when crossing letters", a.scrollHaptics) { appearance(a.copy(scrollHaptics = it)) }
                Text("Drag the scrollbar to move quickly through any long list. Tap a letter to jump to that section.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else -> Unit
        }
    }
    val openPreview = { previewExpanded = true }
    val scroll = scrollStates[section.ordinal]
    val settingsList: @Composable (Boolean) -> Unit = { primaryBeside ->
        Box(Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize().testTag("Appearance settings"),
                state = scroll, contentPadding = PaddingValues(start = 16.dp, end = StandardScrollContentEnd, top = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)) {
                when (section) {
                    AppearanceSection.PLAYER -> {
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
                            AppearanceGroup(if (landscape) "Landscape layout" else "Portrait layout") {
                                Text(when {
                                    landscape && a.landscapePlayer == null -> "Following portrait. Change a setting below to create a separate landscape layout."
                                    landscape -> "Editing a separate landscape layout. Portrait stays as you set it."
                                    a.landscapePlayer == null -> "Portrait settings also apply to landscape until you customize it separately."
                                    else -> "Editing portrait. Landscape has its own layout."
                                }, style = MaterialTheme.typography.bodyMedium)
                                if (landscape) {
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton({ appearance(a.copy(landscapePlayer = a.player)) }) {
                                            Text(if (a.landscapePlayer == null) "Customize landscape" else "Copy portrait")
                                        }
                                        if (a.landscapePlayer != null) TextButton({ followPortraitConfirmation = true }) { Text("Use portrait again") }
                                    }
                                }
                                Text("Background, navigation and waveform stay shared. Other choices below belong to this orientation.",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            AppearanceGroup("Artwork") {
                                AppearanceSlider("Artwork size", p.artworkScale, .65f..1f, "${(p.artworkScale * 100).roundToInt()}%",
                                    { previewPlayer(p.copy(artworkScale = it)) }, ::commit)
                                AppearanceSlider("Artwork corners", p.artworkCorners.toFloat(), 0f..40f, "${p.artworkCorners} dp",
                                    { previewPlayer(p.copy(artworkCorners = it.roundToInt())) }, ::commit)
                            }
                            }
                        }
                        item {
                            AppearanceGroup("Track information") {
                                AppearanceChoices("Title alignment", p.titleAlignment, listOf("start" to "Left", "center" to "Centered")) { player(p.copy(titleAlignment = it)) }
                                AppearanceChoice("Artist and album", p.metadata, listOf("combined" to "One line", "separate" to "Separate lines", "artist" to "Artist only", "none" to "Hidden")) { player(p.copy(metadata = it)) }
                                AppearanceSwitch("Audio details", "Show format, sample rate and bit depth", p.showTechnicalInfo) { player(p.copy(showTechnicalInfo = it)) }
                                AppearanceSwitch("Queue position", "Show the current track number", p.showQueuePosition) { player(p.copy(showQueuePosition = it)) }
                            }
                        }
                        item {
                            AppearanceGroup("Controls") {
                                AppearanceChoices("Play button", p.controlsStyle, listOf("round" to "Round", "soft-square" to "Soft square")) { player(p.copy(controlsStyle = it)) }
                                AppearanceSwitch("Shuffle and repeat buttons", "Keep these in the main transport row", p.transportModes) { player(p.copy(transportModes = it)) }
                                AppearanceChoices("Seek bar position", p.seekbarPlacement, listOf("above" to "Above controls", "below" to "Below controls")) { player(p.copy(seekbarPlacement = it)) }
                                AppearanceSwitch("Remaining time", "Show time left instead of total duration", p.remainingTime) { player(p.copy(remainingTime = it)) }
                                AppearanceSwitch("Waveform seek bar", "Show the audio waveform in both orientations", displayed.waveformSeekbar) { change(displayed.copy(waveformSeekbar = it)) }
                            }
                        }
                        item {
                            AppearanceGroup("Quick actions") {
                                AppearanceChoice("Quick action placement", p.actionsPlacement, listOf("artwork-bottom" to "Below artwork", "below" to "Below track information", "transport-top" to "Above playback controls", "transport-bottom" to "Below playback controls", "overlay-top" to "Top of artwork", "overlay" to "Bottom of artwork", "corners" to "Artwork corners", "hidden" to "Hidden")) { player(p.copy(actionsPlacement = it)) }
                                if (p.actionsPlacement != "hidden") {
                                    if (p.actionsPlacement != "corners") AppearanceChoices("Quick action alignment", p.actionsAlignment,
                                        listOf("spread" to "Spread", "center" to "Centered", "start" to "Left", "end" to "Right")) { player(p.copy(actionsAlignment = it)) }
                                    AppearanceSlider("Quick action opacity", p.actionsOpacity, .2f..1f, "${(p.actionsOpacity * 100).roundToInt()}%",
                                        { previewPlayer(p.copy(actionsOpacity = it)) }, ::commit)
                                    Text(if (p.actionsPlacement == "corners") "Choose up to four, one per artwork corner."
                                        else "Choose up to eight. Extra actions stay available in More player actions when space is limited.", style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    val ordered = p.actions + playerActionIds.filterNot { it in p.actions }
                                    ordered.forEach { id ->
                                        AppearanceReorderRow(actionLabel(id), id in p.actions, p.actions.indexOf(id), p.actions.size,
                                            enabled = id in p.actions || p.actions.size < p.maxActions,
                                            onToggle = { checked -> player(p.copy(actions = if (checked) p.actions + id else p.actions - id)) },
                                            onMove = { delta -> player(p.copy(actions = moved(p.actions, id, delta))) })
                                    }
                                }
                            }
                        }
                        item {
                            AppearanceGroup("Gestures and motion") {
                                AppearanceSwitch("Player gestures", "Enable swiping in both orientations", displayed.playerGestures) { change(displayed.copy(playerGestures = it)) }
                                onPreviousBehavior?.let { open ->
                                    TextButton(open) {
                                        Icon(Icons.Rounded.Replay, null, Modifier.size(18.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Text("Previous track behavior")
                                    }
                                }
                                if (displayed.playerGestures) {
                                    val gestures = playerGestureIds.map { it to gestureLabel(it) }
                                    AppearanceChoice("Swipe up", p.swipeUp, gestures) { player(p.copy(swipeUp = it)) }
                                    val downGestures = gestures.map { (id, label) ->
                                        id to if (id == "library") "Return to previous page" else label
                                    }
                                    AppearanceChoice("Swipe down", p.swipeDown, downGestures) { player(p.copy(swipeDown = it)) }
                                }
                                AppearanceChoice("Tap artwork", p.artworkTap, listOf("controls" to "Show or hide actions", "play" to "Play or pause", "queue" to "Open queue", "favorite" to "Toggle favorite", "none" to "Do nothing")) { player(p.copy(artworkTap = it)) }
                                AppearanceChoice("Hold artwork", p.artworkLongPress, listOf("customize" to "Customize appearance", "details" to "Track details", "queue" to "Open queue", "favorite" to "Toggle favorite", "none" to "Do nothing")) { player(p.copy(artworkLongPress = it)) }
                                AppearanceChoices("Song transitions", p.motion, listOf("expressive" to "Expressive", "subtle" to "Subtle", "off" to "Off")) { player(p.copy(motion = it)) }
                            }
                        }
                    }
                    AppearanceSection.BACKGROUND -> {
                        item {
                            AppearanceGroup("Player background") {
                                Text("Background settings apply to both orientations.", style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                listOf("colors" to "Cover colors", "artwork" to "Full artwork", "blurred" to "Blurred artwork", "solid" to "Theme color").forEach { (id, label) ->
                                    Row(Modifier.fillMaxWidth().selectable(a.background == id, role = Role.RadioButton) {
                                        change(displayed.copy(appearance = a.copy(background = id), artworkBackground = id != "solid"))
                                    }.padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                                        RadioButton(a.background == id, null)
                                        Column(Modifier.padding(start = 12.dp).weight(1f)) {
                                            Text(label, style = MaterialTheme.typography.bodyLarge)
                                            Text(backgroundDescription(id), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                            }
                        }
                        if (a.background != "solid") item {
                            AppearanceGroup("Treatment") {
                                AppearanceSlider("Background dimming", a.backgroundDim, 0f..0.9f, "${(a.backgroundDim * 100).roundToInt()}%",
                                    { preview(a.copy(backgroundDim = it)) }, ::commit)
                                if (a.background in listOf("artwork", "blurred")) AppearanceSlider("Background brightness", a.backgroundBrightness, .5f..2f,
                                    "${(a.backgroundBrightness * 100).roundToInt()}%", { preview(a.copy(backgroundBrightness = it)) }, ::commit)
                                if (a.background == "blurred") AppearanceSlider("Background blur", a.backgroundBlur.toFloat(), 0f..48f, "${a.backgroundBlur}",
                                    { preview(a.copy(backgroundBlur = it.roundToInt())) }, ::commit)
                                if (a.background == "colors") AppearanceSwitch("Animated background", "Slowly move the cover-color gradient", displayed.animateArtworkBackground) {
                                    change(displayed.copy(animateArtworkBackground = it))
                                }
                                Text("Text keeps a contrast layer so controls remain readable.", style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    AppearanceSection.INTERFACE -> {
                        // Changing interface size can move Color into or out of the list during a drag.
                        if (!primaryBeside) item("color") { primaryGroup() }
                        item("type") {
                            AppearanceGroup("Type and shape") {
                                LunaInterfaceSize(a.uiScale) { appearance(a.copy(uiScale = it)) }
                                AppearanceChoice("Font", a.font, listOf("default" to "Default", "condensed" to "Condensed", "serif" to "Serif", "mono" to "Monospace")) { appearance(a.copy(font = it)) }
                                AppearanceSlider("Text size", a.textScale, .85f..1.25f, "${(a.textScale * 100).roundToInt()}%",
                                    { preview(a.copy(textScale = it)) }, ::commit)
                                AppearanceSlider("Interface corners", a.cornerRadius.toFloat(), 0f..32f, "${a.cornerRadius} dp",
                                    { preview(a.copy(cornerRadius = it.roundToInt())) }, ::commit)
                                Text("Text size also respects your Android font setting.", style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        item("display") { AppearanceGroup("Display") {
                            AppearanceSwitch("Keep screen awake", "While Luna Player is open", displayed.keepScreenOn) { change(displayed.copy(keepScreenOn = it)) }
                        } }
                    }
                    AppearanceSection.NAVIGATION -> {
                        item {
                            AppearanceGroup("Navigation bar") {
                                AppearanceChoices("Style", n.style, listOf("floating" to "Floating", "bar" to "Full width")) { navigation(n.copy(style = it)) }
                                AppearanceChoices("Selected destination", n.selectionIndicator, listOf("pill" to "Pill", "dot" to "Dot", "none" to "Color only")) { navigation(n.copy(selectionIndicator = it)) }
                                AppearanceSwitch("Show labels", null, n.showLabels) { navigation(n.copy(showLabels = it)) }
                                AppearanceSwitch("Hide on player", "More room for artwork", n.hideOnPlayer) { navigation(n.copy(hideOnPlayer = it)) }
                                AppearanceChoice("Open app to", n.startDestination, n.destinations.map { it to it }) { navigation(n.copy(startDestination = it)) }
                            }
                        }
                        item {
                            AppearanceGroup("Destinations") {
                                Text("Library, Player and Settings stay available. Move destinations into your preferred order.",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                (n.destinations + navigationDestinations.filterNot { it in n.destinations }).forEach { id ->
                                    AppearanceReorderRow(id, id in n.destinations, n.destinations.indexOf(id), n.destinations.size,
                                        required = id in listOf("Library", "Player", "Settings"),
                                        onToggle = { checked -> navigation(n.copy(destinations = if (checked) n.destinations + id else n.destinations - id)) },
                                        onMove = { delta -> navigation(n.copy(destinations = moved(n.destinations, id, delta))) })
                                }
                            }
                        }
                    }
                    AppearanceSection.MINI_PLAYER -> {
                        item { AppearanceGroup("Layout and information") {
                            AppearanceChoices("Size", n.miniPlayerLayout, listOf("compact" to "Compact", "comfortable" to "Comfortable")) { navigation(n.copy(miniPlayerLayout = it)) }
                            AppearanceSwitch("Mini player artwork", null, n.miniPlayerArtwork) { navigation(n.copy(miniPlayerArtwork = it)) }
                            AppearanceChoice("Secondary text", n.miniPlayerMetadata, listOf("artist" to "Artist", "album" to "Album", "combined" to "Artist and album", "none" to "Hidden")) { navigation(n.copy(miniPlayerMetadata = it)) }
                            AppearanceChoices("Surface", n.miniPlayerBackground, listOf("surface" to "Match navigation", "accent" to "Accent tint")) { navigation(n.copy(miniPlayerBackground = it)) }
                        } }
                        item { AppearanceGroup("Buttons") {
                            AppearanceChoices("Button placement", n.miniPlayerControlsPlacement, listOf("start" to "Before artwork", "end" to "After text", "below" to "Below text")) { navigation(n.copy(miniPlayerControlsPlacement = it)) }
                            Text("Choose up to four controls. Play stays available.", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (n.miniPlayerControls.size == 4 && n.miniPlayerControlsPlacement != "below") Text(
                                "On narrow screens, four controls move below the text to keep the title readable.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            (n.miniPlayerControls + miniPlayerControlIds.filterNot { it in n.miniPlayerControls }).forEach { id ->
                                AppearanceReorderRow(miniControlLabel(id), id in n.miniPlayerControls, n.miniPlayerControls.indexOf(id), n.miniPlayerControls.size,
                                    required = id == "play", enabled = id in n.miniPlayerControls || n.miniPlayerControls.size < 4,
                                    onToggle = { checked -> navigation(n.copy(miniPlayerControls = if (checked) n.miniPlayerControls + id else n.miniPlayerControls - id)) },
                                    onMove = { delta -> navigation(n.copy(miniPlayerControls = moved(n.miniPlayerControls, id, delta))) })
                            }
                        } }
                        item { AppearanceGroup("Progress") {
                            AppearanceSwitch("Mini player progress", null, n.miniPlayerProgress) { navigation(n.copy(miniPlayerProgress = it)) }
                            if (n.miniPlayerProgress) AppearanceChoices("Progress placement", n.miniPlayerProgressPlacement,
                                listOf("top" to "Top edge", "bottom" to "Bottom edge")) { navigation(n.copy(miniPlayerProgressPlacement = it)) }
                        } }
                    }
                    AppearanceSection.LIBRARY -> {
                        if (!primaryBeside) item("scrolling") { primaryGroup() }
                        item("categories") { AppearanceGroup("Library categories") {
                            Text("Choose which categories appear and put them in your preferred order. Tracks stays available.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            (n.libraryCategories + libraryCategoryIds.filterNot { it in n.libraryCategories }).forEach { id ->
                                AppearanceReorderRow(id, id in n.libraryCategories, n.libraryCategories.indexOf(id), n.libraryCategories.size,
                                    required = id == "Tracks",
                                    onToggle = { checked -> navigation(n.copy(libraryCategories = if (checked) n.libraryCategories + id else n.libraryCategories - id)) },
                                    onMove = { delta -> navigation(n.copy(libraryCategories = moved(n.libraryCategories, id, delta))) })
                            }
                        } }
                        item("list") { AppearanceGroup("List appearance") {
                            Text("Use List options in each library view to choose its layout, artwork, metadata, sorting and track-tap behavior.",
                                style = MaterialTheme.typography.bodyMedium)
                        } }
                    }
                }
                item {
                    TextButton({ resetSection = section }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Rounded.RestartAlt, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Reset ${if (section == AppearanceSection.PLAYER) (if (landscape) "landscape" else "portrait") else section.label.lowercase()} settings")
                    }
                }
            }
            FastScrollOverlay(scroll)
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val viewport = constraints
        val compactPreview = maxHeight < 550.dp
        val hasPreview = section.hasPlayerPreview || section.hasDockPreview
        val split = landscapeWindow && maxWidth >= (if (hasPreview) 488.dp else 560.dp) && maxHeight >= 200.dp
        val primaryBeside = split && !hasPreview
        val sideFraction = if (primaryBeside) .46f else if (maxWidth < 560.dp) .37f else .43f
        // Search entries refer to the same group in every layout. On a wide screen the
        // first group of Library and Interface has its own scroll position in the left pane.
        LaunchedEffect(section, requestedGroup) {
            val group = requestedGroup ?: return@LaunchedEffect
            if (primaryBeside && group == 0) primaryScroll.scrollTo(0)
            else scroll.scrollToItem((group - if (primaryBeside) 1 else 0).coerceAtLeast(0))
            requestedGroup = null
        }
        Column(Modifier.fillMaxSize()) {
            if (landscapeWindow) PageHeader("Appearance", onBack = onBack, actions = actions)
            else TopAppBar(title = { Text("Appearance") }, navigationIcon = {
                IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            }, actions = actions)
            if (!landscapeWindow) PortraitAppearancePreview(section, displayed, track, repository, landscape, compactPreview, openPreview)
            Row(verticalAlignment = Alignment.CenterVertically) {
                AdaptiveTabRow(AppearanceSection.entries.map { it.label }, section.ordinal,
                    { section = AppearanceSection.entries[it] }, Modifier.weight(1f))
                if (landscapeWindow && !split && hasPreview) {
                    // At large interface scales, keep the single settings pane tall enough to use.
                    if (section.hasPlayerPreview) IconButton({ landscape = !landscape }) {
                        if (landscape) Icon(Icons.Rounded.CropPortrait, "Switch to portrait layout")
                        else Icon(Icons.Rounded.CropLandscape, "Switch to landscape layout")
                    }
                    ExpandPreviewButton(openPreview)
                }
            }
            if (section.hasPlayerPreview && !landscapeWindow) PlayerOrientationTabs(landscape) { landscape = it }
            Row(Modifier.fillMaxWidth().weight(1f)) {
                if (split) {
                    Box(Modifier.fillMaxWidth(sideFraction).fillMaxHeight()) {
                        if (primaryBeside) {
                            Column(Modifier.fillMaxSize().verticalScroll(primaryScroll)
                                .padding(start = 16.dp, end = StandardScrollContentEnd, top = 16.dp, bottom = 16.dp)) {
                                primaryGroup()
                            }
                            FastScrollOverlay(primaryScroll)
                        } else {
                            SidePreview(section, displayed, track, repository, landscape, { landscape = it }, openPreview, viewport)
                        }
                    }
                    VerticalDivider()
                }
                settingsList(primaryBeside)
            }
        }
    }
    if (profilesOpen) AppearanceProfiles(displayed, ::change, { profilesOpen = false },
        playerPreview = { AppearancePreview(it, track, repository) },
        miniPreview = { MiniDockPreview(it, track, repository) })
    if (previewExpanded) Dialog(onDismissRequest = { previewExpanded = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (section.hasPlayerPreview && landscapeWindow) Box(Modifier.weight(1f)) {
                        PlayerOrientationTabs(landscape) { landscape = it }
                    } else Text("Preview", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton({ previewExpanded = false }) { Text("Done") }
                }
                if (section.hasPlayerPreview && !landscapeWindow)
                    PlayerOrientationTabs(landscape) { landscape = it }
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    if (section.hasDockPreview) MiniDockPreview(displayed, track, repository)
                    else OrientationPlayerPreview(displayed, track, repository, landscape)
                }
            }
        }
    }
    resetSection?.let { target ->
        val targetLabel = if (target == AppearanceSection.PLAYER) (if (landscape) "landscape" else "portrait") else target.label.lowercase()
        AlertDialog(onDismissRequest = { resetSection = null }, title = { Text("Reset $targetLabel settings?") },
            text = { Text(when {
                target != AppearanceSection.PLAYER -> "Only this section will return to its defaults."
                !landscape && a.landscapePlayer == null -> "Portrait and the landscape layout that follows it will return to defaults. Shared settings stay as you set them."
                else -> "Only the $targetLabel player layout will return to defaults. Shared settings stay as you set them."
            }) },
            confirmButton = { TextButton({ change(resetAppearanceSection(displayed, target, landscape)); resetSection = null }) { Text("Reset") } },
            dismissButton = { TextButton({ resetSection = null }) { Text("Cancel") } })
    }
    if (followPortraitConfirmation) AlertDialog(onDismissRequest = { followPortraitConfirmation = false },
        title = { Text("Use portrait settings for landscape?") },
        text = { Text("This removes your separate landscape layout. Future changes to portrait will apply to both orientations.") },
        confirmButton = { TextButton({ appearance(a.copy(landscapePlayer = null)); followPortraitConfirmation = false }) { Text("Use portrait") } },
        dismissButton = { TextButton({ followPortraitConfirmation = false }) { Text("Cancel") } })
    if (searchOpen) AppearanceSearchDialog(landscapeWindow, { searchOpen = false }) { closeButton ->
        // Dialog fields use their own window's focus/input connection. Request after that
        // composition mounts, including a fresh window after activity recreation.
        val searchFocus = remember { FocusRequester() }
        val resultsFocus = remember { FocusRequester() }
        val keyboard = LocalSoftwareKeyboardController.current
        var focusRequest by remember { mutableIntStateOf(0) }
        LaunchedEffect(focusRequest) {
            withFrameNanos { }
            searchFocus.requestFocus()
            keyboard?.show()
        }
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(searchQuery, { searchQuery = it }, label = { Text("Search appearance") },
                    singleLine = true, modifier = Modifier.weight(1f).focusRequester(searchFocus).testTag("Appearance search"),
                    trailingIcon = {
                        IconButton({
                            if (searchQuery.isEmpty()) { keyboard?.hide(); searchOpen = false }
                            else { searchQuery = ""; focusRequest++ }
                        }) { Icon(Icons.Rounded.Close, if (searchQuery.isEmpty()) "Close appearance search" else "Clear appearance search") }
                    }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        // Clearing the dialog's last focus target can immediately refocus its
                        // first editor. Move into the results so Search reliably ends editing.
                        resultsFocus.requestFocus()
                        keyboard?.hide()
                    }))
                closeButton?.invoke()
            }
            val matches = appearanceSearchEntries.filter { searchQuery.isBlank() ||
                "${it.label} ${it.section.label} ${it.keywords}".contains(searchQuery.trim(), ignoreCase = true) }
            val searchState = rememberLazyListState()
            LaunchedEffect(searchQuery) { searchState.scrollToItem(0) }
            val resultArea = if (landscapeWindow) Modifier.fillMaxSize() else Modifier.heightIn(max = 340.dp)
            Box(resultArea.padding(top = 12.dp)) {
                LazyColumn(state = searchState, modifier = Modifier.testTag("Appearance search results")
                    .focusRequester(resultsFocus).focusable(), contentPadding = PaddingValues(end = StandardScrollContentEnd)) {
                    if (matches.isEmpty()) item { Text("No matching settings", Modifier.padding(vertical = 16.dp)) }
                    matches.forEach { entry -> item {
                        ListItem(headlineContent = { Text(entry.label) }, supportingContent = { Text(entry.section.label) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable {
                                keyboard?.hide()
                                section = entry.section; searchOpen = false
                                requestedGroup = entry.group
                            })
                    } }
                }
                FastScrollOverlay(searchState)
            }
        }
    }
}

@Composable
private fun AppearanceSearchDialog(wide: Boolean, close: () -> Unit,
    content: @Composable ((@Composable () -> Unit)?) -> Unit) {
    val closeButton: @Composable () -> Unit = {
        val keyboard = LocalSoftwareKeyboardController.current
        TextButton({ keyboard?.hide(); close() }, Modifier.testTag("Close appearance search")) { Text("Close") }
    }
    if (wide) {
        Dialog(close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
            Surface(Modifier.fillMaxSize()) {
                Box(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 16.dp, vertical = 4.dp)) {
                    content(closeButton)
                }
            }
        }
    } else AlertDialog(onDismissRequest = close, title = { Text("Find a setting") },
        text = { content(null) }, confirmButton = closeButton)
}

private val AppearanceSection.hasDockPreview get() = this == AppearanceSection.MINI_PLAYER || this == AppearanceSection.NAVIGATION
private val AppearanceSection.hasPlayerPreview get() = this == AppearanceSection.PLAYER || this == AppearanceSection.BACKGROUND

@Composable
private fun PortraitAppearancePreview(section: AppearanceSection, settings: AppSettings, track: Track?,
    repository: LibraryRepository?, landscape: Boolean, short: Boolean, open: () -> Unit) {
    if (section.hasDockPreview) {
        Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp)) {
            Text("${if (section == AppearanceSection.MINI_PLAYER) "Mini-player" else "Navigation"} preview",
                Modifier.padding(horizontal = 20.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (short) TextButton(open, Modifier.padding(horizontal = 12.dp)) {
                Icon(Icons.Rounded.OpenInFull, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text("Open preview")
            } else Box(Modifier.clearAndSetSemantics { contentDescription = "Mini player preview" }) {
                MiniDockPreview(settings, track, repository)
            }
        }
    } else if (section.hasPlayerPreview) Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Row(Modifier.fillMaxWidth().height(if (short) 100.dp else 178.dp).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(if (landscape) (if (short) 132.dp else 160.dp) else (if (short) 65.dp else 105.dp)).fillMaxHeight()
                .clip(RoundedCornerShape(10.dp)).clearAndSetSemantics { contentDescription = "Player preview" },
                contentAlignment = Alignment.Center) {
                OrientationPlayerPreview(settings, track, repository, landscape)
            }
            Column(Modifier.weight(1f).padding(start = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${if (landscape) "Landscape" else "Portrait"} preview", style = MaterialTheme.typography.titleSmall)
                if (!landscape) Text(track?.title ?: "Your player", maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!short && !landscape) Text("Changes are saved automatically.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(open, contentPadding = PaddingValues(horizontal = 0.dp)) {
                    Icon(Icons.Rounded.OpenInFull, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text("Full screen preview")
                }
            }
        }
    }
}

@Composable
private fun ExpandPreviewButton(open: () -> Unit) {
    IconButton(open) { Icon(Icons.Rounded.OpenInFull, "Full screen preview", Modifier.size(20.dp)) }
}

@Composable
private fun SidePreview(section: AppearanceSection, settings: AppSettings, track: Track?,
    repository: LibraryRepository?, landscape: Boolean, onOrientation: (Boolean) -> Unit, open: () -> Unit, viewport: Constraints) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                if (section.hasPlayerPreview) PlayerOrientationTabs(landscape, onOrientation)
                else Text(if (section == AppearanceSection.MINI_PLAYER) "Mini-player preview" else "Navigation preview",
                    modifier = Modifier.padding(start = 8.dp), style = MaterialTheme.typography.titleSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            ExpandPreviewButton(open)
        }
        Box(Modifier.fillMaxWidth().weight(1f).padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .clearAndSetSemantics { contentDescription = if (section.hasPlayerPreview) "Player preview" else "Mini player preview" },
            contentAlignment = Alignment.Center) {
            if (section.hasPlayerPreview) OrientationPlayerPreview(settings, track, repository, landscape)
            else DockPreviewViewport(viewport) { MiniDockPreview(settings, track, repository) }
        }
    }
}

/** Measure with the page's actual space before shrinking into the preview. Otherwise
 * the narrow preview pane could choose a different navigation layout from the app. */
@Composable
private fun DockPreviewViewport(viewport: Constraints, content: @Composable () -> Unit) {
    Box(Modifier.layout { measurable, constraints ->
        val width = viewport.maxWidth.coerceAtLeast(1)
        val dock = measurable.measure(viewport.copy(minWidth = width, minHeight = 0))
        val scale = minOf(constraints.maxWidth.toFloat() / width, constraints.maxHeight.toFloat() / dock.height.coerceAtLeast(1))
        layout(constraints.maxWidth, constraints.maxHeight) {
            dock.placeWithLayer((constraints.maxWidth - dock.width) / 2, (constraints.maxHeight - dock.height) / 2) {
                scaleX = scale
                scaleY = scale
            }
        }
    }) { content() }
}

internal data class AppearanceSearchEntry(val label: String, val section: AppearanceSection, val group: Int, val keywords: String = "")
internal val appearanceSearchEntries = listOf(
    AppearanceSearchEntry("Artwork size and corners", AppearanceSection.PLAYER, 0, "cover scale rounded portrait landscape orientation layout follow copy"),
    AppearanceSearchEntry("Track information", AppearanceSection.PLAYER, 1, "title alignment artist album metadata audio details format queue position"),
    AppearanceSearchEntry("Playback controls", AppearanceSection.PLAYER, 2, "shuffle repeat waveform seek bar remaining time"),
    AppearanceSearchEntry("Quick actions", AppearanceSection.PLAYER, 3, "buttons order placement alignment opacity favorite playlist artist album bookmark sleep rules"),
    AppearanceSearchEntry("Gestures and motion", AppearanceSection.PLAYER, 4, "swipe tap hold long press transition animation previous restart threshold back"),
    AppearanceSearchEntry("Player background", AppearanceSection.BACKGROUND, 0, "full artwork cover color blurred theme dimming brightness exposure blur animated gradient"),
    AppearanceSearchEntry("Theme and accent", AppearanceSection.INTERFACE, 0, "color dark light system wallpaper dynamic teal indigo violet rose amber graphite neutral blue mint"),
    AppearanceSearchEntry("Type and shape", AppearanceSection.INTERFACE, 1, "font size interface zoom scale text serif condensed monospace corners"),
    AppearanceSearchEntry("Keep screen awake", AppearanceSection.INTERFACE, 2, "display"),
    AppearanceSearchEntry("Navigation bar", AppearanceSection.NAVIGATION, 0, "floating full width labels hide player open app start screen"),
    AppearanceSearchEntry("Destinations", AppearanceSection.NAVIGATION, 1, "tabs order library playlists player sound settings"),
    AppearanceSearchEntry("Mini player layout", AppearanceSection.MINI_PLAYER, 0, "artwork size metadata text surface tint preview"),
    AppearanceSearchEntry("Mini player buttons", AppearanceSection.MINI_PLAYER, 1, "placement order previous next favorite play"),
    AppearanceSearchEntry("Mini player progress", AppearanceSection.MINI_PLAYER, 2, "top bottom edge"),
    AppearanceSearchEntry("Fast scrolling", AppearanceSection.LIBRARY, 0, "scrollbar alphabet letters vibration haptic"),
    AppearanceSearchEntry("Library categories", AppearanceSection.LIBRARY, 1, "tabs order hide albums artists folders genres"),
)

internal fun resetAppearanceSection(settings: AppSettings, section: AppearanceSection, landscape: Boolean = false): AppSettings {
    val defaults = AppSettings()
    val a = settings.appearance
    return when (section) {
        AppearanceSection.PLAYER -> settings.copy(appearance = a.withPlayerForOrientation(landscape, defaults.appearance.player))
        AppearanceSection.BACKGROUND -> settings.copy(appearance = a.copy(background = defaults.appearance.background,
            backgroundDim = defaults.appearance.backgroundDim, backgroundBlur = defaults.appearance.backgroundBlur,
            backgroundBrightness = defaults.appearance.backgroundBrightness),
            artworkBackground = defaults.artworkBackground, animateArtworkBackground = defaults.animateArtworkBackground)
        AppearanceSection.INTERFACE -> settings.copy(theme = defaults.theme, keepScreenOn = defaults.keepScreenOn,
            appearance = a.copy(accent = defaults.appearance.accent, font = defaults.appearance.font,
                uiScale = defaults.appearance.uiScale, textScale = defaults.appearance.textScale, cornerRadius = defaults.appearance.cornerRadius))
        AppearanceSection.NAVIGATION -> settings.copy(appearance = a.copy(navigation = a.navigation.copy(
            destinations = navigationDestinations, style = "floating", showLabels = true, hideOnPlayer = false,
            startDestination = "Library", selectionIndicator = "pill")))
        AppearanceSection.MINI_PLAYER -> settings.copy(appearance = a.copy(navigation = a.navigation.copy(
            miniPlayerArtwork = true, miniPlayerProgress = true, miniPlayerLayout = "compact", miniPlayerMetadata = "artist",
            miniPlayerControls = listOf("play", "next"), miniPlayerControlsPlacement = "end", miniPlayerProgressPlacement = "bottom",
            miniPlayerBackground = "surface")))
        AppearanceSection.LIBRARY -> settings.copy(appearance = a.copy(scrollLetters = true, scrollHaptics = true,
            navigation = a.navigation.copy(libraryCategories = libraryCategoryIds)))
    }
}

@Composable
private fun AppearanceGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 4.dp))
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
        }
    }
}

@Composable
private fun AppearanceSwitch(label: String, detail: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Switch(checked, null)
    }
}

@Composable
private fun AppearanceChoices(label: String, selected: String, options: List<Pair<String, String>>, onChange: (String) -> Unit) {
    Column {
        Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 6.dp, bottom = 2.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (id, title) -> FilterChip(selected == id, { onChange(id) }, label = { Text(title) }) }
        }
    }
}

@Composable
private fun AppearanceChoice(label: String, selected: String, options: List<Pair<String, String>>, onChange: (String) -> Unit) {
    var expanded by rememberSaveable(label) { mutableStateOf(false) }
    Box {
        Row(Modifier.fillMaxWidth().clickable { expanded = true }.semantics { contentDescription = label }.padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.bodyLarge)
                Text(options.firstOrNull { it.first == selected }?.second.orEmpty(), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Rounded.UnfoldMore, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(expanded, { expanded = false }) {
            options.forEach { (id, title) -> DropdownMenuItem(text = { Text(title) }, leadingIcon = {
                if (id == selected) Icon(Icons.Rounded.Check, null) else Spacer(Modifier.size(24.dp))
            }, onClick = { onChange(id); expanded = false }) }
        }
    }
}

@Composable
private fun AppearanceSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, formatted: String,
    onPreview: (Float) -> Unit, onCommit: () -> Unit) {
    Column(Modifier.padding(top = 6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(formatted, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        Slider(value.coerceIn(range.start, range.endInclusive), onValueChange = onPreview, valueRange = range,
            onValueChangeFinished = onCommit, modifier = Modifier.semantics { contentDescription = label })
    }
}

@Composable
private fun AppearanceReorderRow(label: String, checked: Boolean, index: Int, count: Int, required: Boolean = false,
    enabled: Boolean = true, onToggle: (Boolean) -> Unit, onMove: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        if (required) Icon(Icons.Rounded.Check, null, Modifier.size(48.dp).padding(13.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        else Checkbox(checked, onToggle, enabled = enabled, modifier = Modifier.semantics { contentDescription = "Show $label" })
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        if (checked) {
            IconButton({ onMove(-1) }, enabled = index > 0, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Rounded.KeyboardArrowUp, "Move $label earlier")
            }
            IconButton({ onMove(1) }, enabled = index < count - 1, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Rounded.KeyboardArrowDown, "Move $label later")
            }
        }
    }
}

private fun moved(values: List<String>, id: String, delta: Int): List<String> {
    val index = values.indexOf(id)
    if (index < 0 || index + delta !in values.indices) return values
    return values.toMutableList().apply { removeAt(index); add(index + delta, id) }
}

private fun actionLabel(id: String): String = when (id) {
    "queue" -> "Queue"; "favorite" -> "Favorite"; "playlist" -> "Add to playlist"; "sound" -> "Sound"; "details" -> "Track details"; "artist" -> "Artist"; "album" -> "Album"; "library" -> "Library";
    "shuffle" -> "Shuffle"; "repeat" -> "Repeat"; "bookmark" -> "Bookmark position"; "stop-after" -> "Stop after this track";
    "sleep" -> "Sleep timer"; "rules" -> "Playback rules"; else -> "More options"
}
private fun gestureLabel(id: String): String = when (id) {
    "queue" -> "Open queue"; "library" -> "Open library"; "sound" -> "Open sound"; "favorite" -> "Toggle favorite"; "play" -> "Play or pause"; else -> "Do nothing"
}
private fun presetDescription(id: String): String = when (id) {
    "artwork" -> "Full artwork with fewer controls"; "compact" -> "Smaller cover and left-aligned text"; "details" -> "Separate metadata and audio details"; else -> "Large cover and familiar controls"
}
private fun backgroundDescription(id: String): String = when (id) {
    "colors" -> "A gradient drawn from the current cover"; "artwork" -> "The current cover fills the background"; "blurred" -> "A soft, blurred version of the cover"; else -> "A plain background that follows your theme"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayerOrientationTabs(landscape: Boolean, onChange: (Boolean) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val icons = maxWidth < 176.dp * LocalDensity.current.fontScale
        SecondaryTabRow(if (landscape) 1 else 0, containerColor = Color.Transparent) {
            Tab(!landscape, { onChange(false) }, Modifier.heightIn(min = 48.dp)) {
                if (icons) Icon(Icons.Rounded.CropPortrait, "Portrait")
                else Text("Portrait", style = MaterialTheme.typography.titleSmall, maxLines = 1)
            }
            Tab(landscape, { onChange(true) }, Modifier.heightIn(min = 48.dp)) {
                if (icons) Icon(Icons.Rounded.CropLandscape, "Landscape")
                else Text("Landscape", style = MaterialTheme.typography.titleSmall, maxLines = 1)
            }
        }
    }
}

/** Preserve the chosen window aspect even when previewing landscape on a portrait phone. */
@Composable
private fun OrientationPlayerPreview(settings: AppSettings, track: Track?, repository: LibraryRepository?, landscape: Boolean) {
    PlayerPreviewViewport(landscape) { AppearancePreview(settings, track, repository) }
}

@Composable
internal fun PlayerPreviewViewport(landscape: Boolean, content: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val width = if (landscape) 720.dp else 360.dp
        val height = if (landscape) 400.dp else 640.dp
        val scale = minOf(maxWidth / width, maxHeight / height)
        Box(Modifier.requiredSize(width, height).graphicsLayer { scaleX = scale; scaleY = scale }
            .testTag(if (landscape) "Landscape player preview" else "Portrait player preview")) {
            content()
        }
    }
}

@Composable
private fun AppearancePreview(settings: AppSettings, track: Track?, repository: LibraryRepository?) {
    val sample = track ?: remember { Track("appearance-preview", "", "Song title", "Artist", "Album", durationMs = 180_000) }
    val state = remember(sample) { PlaybackState(currentTrack = sample, queue = listOf(sample), connected = true,
        durationMs = sample.durationMs.takeIf { it > 0 } ?: 180_000, positionMs = (sample.durationMs.takeIf { it > 0 } ?: 180_000) / 3) }
    // Illustrative waveform belongs only to the editor; it never claims to analyze this track.
    val previewWaveform = remember { Waveform(180_000_000L, List(192) { index ->
        (.1f + .38f * abs(sin(index * .19f)) + .35f * abs(sin(index * .071f)) + .13f * abs(sin(index * 1.3f))).coerceIn(0f, 1f)
    }) }
    // The editor already uses LunaTheme. Remove its scale before applying the preview draft.
    val density = LocalDensity.current
    val parent = LocalAppearance.current
    CompositionLocalProvider(LocalDensity provides Density(density.density / parent.uiScale, density.fontScale / parent.textScale)) {
    LunaTheme(settings) {
        val content: @Composable () -> Unit = {
            Column(Modifier.fillMaxSize()) {
                PlayerLayout(sample, state, artwork = { item, modifier ->
                    if (repository != null) Art(item.takeIf { track != null }, repository, modifier, maxSizePx = 480,
                        cornerRadius = 0.dp)
                    else Box(modifier
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.MusicNote, null, Modifier.fillMaxSize(.3f), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }, menu = { IconButton({}) { Icon(Icons.Rounded.MoreVert, "More options") } },
                    onPlayPause = {}, onPrevious = {}, onNext = {}, onSeek = {}, onShuffle = {}, onQueue = {},
                    technicalInfo = { FormatBadge(track?.format ?: "Audio details") }, modifier = Modifier.weight(1f),
                    appearance = settings.appearance.player, landscapeAppearance = settings.appearance.landscapePlayer, gesturesEnabled = false,
                    waveform = previewWaveform.takeIf { settings.waveformSeekbar })
                AppDock("Player", settings.appearance.navigation, onNavigate = {}, preview = true)
            }
        }
        if (repository != null) ArtworkPlayerTheme(track, repository,
            enabled = settings.artworkBackground && settings.appearance.background != "solid",
            animated = false, appearance = settings.appearance, content = content)
        else Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, content = content)
    } }
}

private fun miniControlLabel(id: String): String = when (id) {
    "previous" -> "Previous track"; "next" -> "Next track"; "play" -> "Play or pause"; else -> "Favorite"
}

@Composable
private fun MiniDockPreview(settings: AppSettings, track: Track?, repository: LibraryRepository?) {
    val sample = track ?: remember { Track("mini-preview", "", "Song title", "Artist", "Album", durationMs = 180_000) }
    val density = LocalDensity.current
    val parent = LocalAppearance.current
    CompositionLocalProvider(LocalDensity provides Density(density.density / parent.uiScale, density.fontScale / parent.textScale)) {
        LunaTheme(settings) {
            AppDock("Library", settings.appearance.navigation, onNavigate = {}, miniPlayer = {
                MiniPlayerLayout(sample, false, 60_000, 180_000, settings.appearance.navigation,
                    artwork = { modifier ->
                        if (repository != null) Art(track, repository, modifier, maxSizePx = 160,
                            cornerRadius = (settings.appearance.cornerRadius / 2).dp)
                        else Box(modifier.clip(RoundedCornerShape((settings.appearance.cornerRadius / 2).dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.MusicNote, null, Modifier.size(24.dp))
                        }
                    })
            }, preview = true)
        }
    }
}
