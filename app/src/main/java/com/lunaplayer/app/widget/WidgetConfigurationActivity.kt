package com.lunaplayer.app.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RemoteViews
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.ui.AdaptiveTabRow
import com.lunaplayer.app.ui.isLandscapeWindow
import com.lunaplayer.app.ui.LunaTheme
import com.lunaplayer.app.ui.FastScrollBar
import com.lunaplayer.app.ui.FastScrollOverlay
import com.lunaplayer.app.ui.StandardScrollContentEnd
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Android's add/edit contract and an in-app entry point for launchers without a reconfigure menu. */
class WidgetConfigurationActivity : ComponentActivity() {
    private val model: WidgetConfigurationModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val manager = AppWidgetManager.getInstance(this)
        val info = if (id != AppWidgetManager.INVALID_APPWIDGET_ID) manager.getAppWidgetInfo(id) else null
        if ((id != AppWidgetManager.INVALID_APPWIDGET_ID && info?.provider?.packageName != packageName) ||
            (id == AppWidgetManager.INVALID_APPWIDGET_ID && intent.action == AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)) {
            finish(); return
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            LaunchedEffect(model.completedId) {
                if (model.completedId == id) {
                    setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
                    finish()
                }
            }
            BackHandler(enabled = model.saving) { /* Finish the save before returning the add/edit result. */ }
            LunaTheme(AppSettings()) {
                if (info == null) WidgetChooser(onBack = ::finish) { selected ->
                    startActivity(Intent(this, WidgetConfigurationActivity::class.java)
                        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, selected))
                } else {
                    val artworkProvider = info.provider == ComponentName(this, ArtworkPlayerWidget::class.java)
                    val initial by produceState<WidgetAppearance?>(null, id) {
                        value = withContext(Dispatchers.IO) { WidgetPreferences.draft(applicationContext, id, artworkProvider) }
                    }
                    initial?.let { appearance ->
                        WidgetEditor(id, artworkProvider, appearance, model.saving, model.error, ::finish, onSave = {
                            model.save(applicationContext, id, it, artworkProvider)
                        })
                    }
                }
            }
        }
    }

}

/** Save completion belongs to the edit session, so rotation cannot detach its host result. */
internal class WidgetConfigurationModel : ViewModel() {
    var saving by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var completedId by mutableStateOf<Int?>(null)
        private set

    fun save(context: Context, id: Int, appearance: WidgetAppearance, artwork: Boolean? = null) {
        if (saving) return
        saving = true; error = null
        val app = context.applicationContext
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) { runCatching { WidgetPreferences.save(app, id, appearance, artwork) }.getOrDefault(false) }
            if (!saved) {
                error = "Could not save widget settings. Try again."; saving = false
                return@launch
            }
            PlaybackWidgets.refresh(app) {
                viewModelScope.launch {
                    completedId = id
                    saving = false
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WidgetChooser(onBack: () -> Unit, onSelect: (Int) -> Unit) {
    val context = LocalContext.current
    val manager = remember(context) { AppWidgetManager.getInstance(context) }
    val waiting by produceState(0 to 0, context) {
        value = withContext(Dispatchers.IO) { WidgetPreferences.waitingCounts(context) }
    }
    val instances = remember(manager) {
        listOf(CompactPlayerWidget::class.java to "Compact widget", ArtworkPlayerWidget::class.java to "Artwork widget")
            .flatMap { (provider, label) -> manager.getAppWidgetIds(ComponentName(context, provider)).sorted().mapIndexed { index, id ->
                id to "$label ${index + 1}"
            } }
    }
    Scaffold(topBar = {
        TopAppBar(title = { Text("Customize widgets") }, navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
        })
    }) { padding ->
        val state = rememberLazyListState()
        Box(Modifier.fillMaxSize().padding(padding)) {
            LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(start = 16.dp, end = StandardScrollContentEnd, top = 16.dp, bottom = 16.dp)) {
                if (waiting.first + waiting.second > 0) item {
                    Text("Restored layouts · ${waiting.first} compact · ${waiting.second} artwork",
                        style = MaterialTheme.typography.titleSmall)
                    Text("Add widgets of the same type to your home screen to use these layouts in order.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else if (instances.isEmpty()) item { Text("Add a Luna Player widget to your home screen first.") }
                items(instances, key = { it.first }) { (id, label) ->
                    ListItem(headlineContent = { Text(label) }, supportingContent = { Text("Appearance and controls") },
                        modifier = Modifier.clickable { onSelect(id) })
                }
            }
            FastScrollBar(state, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
        }
    }
}

private val AppearanceSaver = Saver<WidgetAppearance, String>(
    save = { it.serialize() },
    restore = { WidgetAppearance.fromJson(it) },
)

private enum class EditorSection(val label: String) {
    LAYOUT("Layout"), BACKGROUND("Background"), TEXT("Text"), BUTTONS("Buttons"), ARTWORK("Artwork"),
}

private enum class ColorSetting(val label: String) {
    BACKGROUND("Background color"), TITLE("Title color"), METADATA("Metadata color"),
    ICON("Icon color"), BUTTON("Button color"), PANEL("Metadata panel color"),
}

private fun WidgetAppearance.colorFor(setting: ColorSetting): Int? = when (setting) {
    ColorSetting.BACKGROUND -> backgroundColor
    ColorSetting.TITLE -> title.color
    ColorSetting.METADATA -> metadata.color
    ColorSetting.ICON -> iconColor
    ColorSetting.BUTTON -> buttonColor
    ColorSetting.PANEL -> metadataPanelColor
}

private fun WidgetAppearance.withColor(setting: ColorSetting, color: Int?): WidgetAppearance = when (setting) {
    ColorSetting.BACKGROUND -> copy(backgroundColor = color)
    ColorSetting.TITLE -> copy(title = title.copy(color = color))
    ColorSetting.METADATA -> copy(metadata = metadata.copy(color = color))
    ColorSetting.ICON -> copy(iconColor = color)
    ColorSetting.BUTTON -> copy(buttonColor = color)
    ColorSetting.PANEL -> copy(metadataPanelColor = color)
}

private fun WidgetAppearance.defaultColor(setting: ColorSetting): Int {
    val palette = withColor(setting, null)
    return when (setting) {
        ColorSetting.BACKGROUND -> palette.resolvedBackgroundColor()
        ColorSetting.TITLE -> palette.resolvedTitleColor()
        ColorSetting.METADATA -> palette.resolvedMetadataColor()
        ColorSetting.ICON -> palette.resolvedIconColor()
        ColorSetting.BUTTON -> palette.resolvedButtonColor()
        ColorSetting.PANEL -> palette.resolvedMetadataPanelColor()
    }
}

/** The editor keeps a complete draft in saved instance state. Only Save touches the widget. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WidgetEditor(id: Int, artworkProvider: Boolean, initial: WidgetAppearance, saving: Boolean,
    error: String?, onBack: () -> Unit, onSave: (WidgetAppearance) -> Unit,
    preview: (@Composable (WidgetAppearance) -> Unit)? = null,
) {
    var appearance by rememberSaveable(id, stateSaver = AppearanceSaver) { mutableStateOf(initial) }
    var section by rememberSaveable(id) { mutableStateOf(EditorSection.BACKGROUND) }
    var colorSetting by rememberSaveable(id) { mutableStateOf<ColorSetting?>(null) }
    var discardDialog by rememberSaveable(id) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var presetMenu by remember { mutableStateOf(false) }
    val scrollStates = EditorSection.entries.map { rememberLazyListState() }
    val dirty = appearance != initial
    val back = { if (dirty) discardDialog = true else onBack() }
    BackHandler(enabled = !saving) { back() }
    val context = LocalContext.current
    val snapshot by produceState<PlaybackWidgets.Snapshot?>(null) {
        if (preview == null) value = withContext(Dispatchers.IO) { PlaybackWidgets.snapshot(context) }
    }
    val bitmap by produceState<Bitmap?>(null, snapshot?.track) {
        if (preview == null) value = withContext(Dispatchers.IO) { PlaybackWidgets.previewCover(context, snapshot?.track) }
    }
    val configuration = LocalConfiguration.current
    val shortScreen = configuration.screenHeightDp < 500
    Scaffold(topBar = {
        TopAppBar(title = { Text("Customize widget", maxLines = 1, overflow = TextOverflow.Ellipsis) }, navigationIcon = {
            IconButton(onClick = back, enabled = !saving) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
        }, actions = {
            TextButton(onClick = { onSave(appearance) }, enabled = !saving) {
                Text(if (saving) "Saving…" else "Save")
            }
            Box {
                IconButton(onClick = { menu = true }, enabled = !saving) { Icon(Icons.Rounded.MoreVert, "Widget options") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Revert changes") }, enabled = dirty,
                        onClick = { appearance = initial; menu = false })
                    DropdownMenuItem(text = { Text("Reset to defaults") }, onClick = {
                        appearance = WidgetAppearance.defaultFor(artworkProvider)
                        menu = false
                    })
                }
            }
        })
    }) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
            val sideBySide = isLandscapeWindow() && maxWidth >= 340.dp
            val compactPreview = sideBySide && maxWidth < 500.dp
            val previewHeight = when {
                sideBySide -> (maxHeight.value.toInt() - 124).coerceIn(72, 260)
                shortScreen -> 84
                else -> minOf(210, configuration.screenHeightDp / 4)
            }
            val previewPane: @Composable (Modifier) -> Unit = { pane ->
                Column(pane.padding(horizontal = if (compactPreview) 8.dp else 16.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                        if (!compactPreview) Text("Live preview", style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        Box {
                            TextButton(onClick = { presetMenu = true }, enabled = !saving) {
                                Text("Presets")
                                Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = null, Modifier.size(18.dp))
                            }
                            DropdownMenu(expanded = presetMenu, onDismissRequest = { presetMenu = false }) {
                                WidgetPreset.entries.forEach { preset ->
                                    DropdownMenuItem(text = { Text(preset.label) }, modifier = Modifier.semantics {
                                        contentDescription = "${preset.label} preset"
                                    }, onClick = {
                                        appearance = preset.appearance(artworkProvider); presetMenu = false
                                    })
                                }
                            }
                        }
                    }
                    if (preview != null) preview(appearance) else WidgetPreview(
                        id, artworkProvider, appearance, snapshot, bitmap,
                        maxHeight = previewHeight,
                    )
                    Spacer(Modifier.height(10.dp))
                }
            }
            // Each section keeps its own scroll position while the preview stays in view.
            val controls: @Composable BoxScope.() -> Unit = {
                LazyColumn(Modifier.fillMaxSize().testTag("Widget settings"), state = scrollStates[section.ordinal],
                    contentPadding = PaddingValues(start = 20.dp, end = StandardScrollContentEnd, top = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    when (section) {
                        EditorSection.LAYOUT -> {
                            item {
                                SettingHeading("Button placement")
                                Text("Automatic places buttons below text on tall widgets and beside it on short widgets. Short widgets adapt above/below choices to keep controls tappable.",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                WidgetControlsPlacement.entries.forEach { value ->
                                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                                        selected = appearance.controlsPlacement == value, enabled = !saving, role = Role.RadioButton,
                                        onClick = { appearance = appearance.copy(controlsPlacement = value) }), verticalAlignment = Alignment.CenterVertically) {
                                        RadioButton(selected = appearance.controlsPlacement == value, onClick = null, enabled = !saving)
                                        Text(value.label, Modifier.padding(start = 12.dp))
                                    }
                                }
                            }
                            item {
                                SettingHeading("Button row alignment")
                                Text("For rows above or below the text.", style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                ChoiceRow(WidgetTextAlignment.entries.map { it to it.label }, appearance.controlsAlignment, !saving) {
                                    appearance = appearance.copy(controlsAlignment = it)
                                }
                            }
                            item { ValueSlider("Button spacing", appearance.buttonSpacing, 0..16, "dp", !saving) { appearance = appearance.copy(buttonSpacing = it) } }
                            item {
                                SettingHeading("Spacing")
                                Text("Padding adapts to keep controls tappable.", style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            item { ValueSlider("Horizontal padding", appearance.horizontalPadding, 0..24, "dp", !saving) { appearance = appearance.copy(horizontalPadding = it) } }
                            item { ValueSlider("Vertical padding", appearance.verticalPadding, 0..24, "dp", !saving) { appearance = appearance.copy(verticalPadding = it) } }
                            item {
                                SettingHeading("Content position")
                                Text("Places the text and buttons together within taller widgets.",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                ChoiceRow(WidgetContentPosition.entries.map { it to it.label }, appearance.contentPosition, !saving) {
                                    appearance = appearance.copy(contentPosition = it)
                                }
                            }
                        }
                        EditorSection.BACKGROUND -> {
                            item {
                                SettingHeading("Palette")
                                ChoiceRow(listOf(false to "Dark", true to "Light"), appearance.light, !saving) {
                                    appearance = appearance.copy(light = it)
                                }
                                Text("Custom colors override the palette.", style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            item { ColorRow(ColorSetting.BACKGROUND, appearance, !saving) { colorSetting = it } }
                            item { ValueSlider("Background opacity", appearance.opacity, 0..100, "%", !saving) { appearance = appearance.copy(opacity = it) } }
                            item { ValueSlider("Corners", appearance.cornerRadius, 0..40, "dp", !saving) { appearance = appearance.copy(cornerRadius = it) } }
                        }
                        EditorSection.TEXT -> {
                            item { SettingHeading("Song title") }
                            item { WidgetToggle("Show title", null, appearance.title.visible, !saving) { appearance = appearance.copy(title = appearance.title.copy(visible = it)) } }
                            if (appearance.title.visible) {
                                item { TextFormatting("Title", appearance.title, !saving) { appearance = appearance.copy(title = it) } }
                                item { ValueSlider("Title size", appearance.title.sizeSp, 12..32, "sp", !saving) { appearance = appearance.copy(title = appearance.title.copy(sizeSp = it)) } }
                                item { ColorRow(ColorSetting.TITLE, appearance, !saving) { colorSetting = it } }
                            }
                            item { HorizontalDivider(); Spacer(Modifier.height(16.dp)); SettingHeading("Artist and album") }
                            item { WidgetToggle("Show metadata", null, appearance.metadata.visible, !saving) { appearance = appearance.copy(metadata = appearance.metadata.copy(visible = it)) } }
                            if (appearance.metadata.visible) {
                                item { WidgetToggle("Show album", null, appearance.showAlbum, !saving) { appearance = appearance.copy(showAlbum = it) } }
                                item { TextFormatting("Metadata", appearance.metadata, !saving) { appearance = appearance.copy(metadata = it) } }
                                item { ValueSlider("Metadata size", appearance.metadata.sizeSp, 10..24, "sp", !saving) { appearance = appearance.copy(metadata = appearance.metadata.copy(sizeSp = it)) } }
                                item { ColorRow(ColorSetting.METADATA, appearance, !saving) { colorSetting = it } }
                            }
                        }
                        EditorSection.BUTTONS -> {
                            item {
                                SettingHeading("Button style")
                                ChoiceRow(WidgetButtonStyle.entries.map { it to it.label }, appearance.buttonStyle, !saving) {
                                    appearance = appearance.copy(buttonStyle = it)
                                }
                            }
                            item { ColorRow(ColorSetting.ICON, appearance, !saving) { colorSetting = it } }
                            if (appearance.buttonStyle != WidgetButtonStyle.FLAT) item {
                                ColorRow(ColorSetting.BUTTON, appearance, !saving) { colorSetting = it }
                            }
                            item { ValueSlider("Icon size", appearance.iconSize, 16..36, "dp", !saving) { appearance = appearance.copy(iconSize = it) } }
                            item { SettingHeading("Visible controls") }
                            item { WidgetToggle("Previous track", null, appearance.showPrevious, !saving) { appearance = appearance.copy(showPrevious = it) } }
                            item { WidgetToggle("Next track", null, appearance.showNext, !saving) { appearance = appearance.copy(showNext = it) } }
                            item { WidgetToggle("Shuffle and repeat", "Shown when the widget has room.", appearance.showModes, !saving) { appearance = appearance.copy(showModes = it) } }
                            item { WidgetToggle("Customize shortcut", "Shown on tall widgets with artwork backgrounds.", appearance.showSettings, !saving) { appearance = appearance.copy(showSettings = it) } }
                            item {
                                HorizontalDivider(); Spacer(Modifier.height(16.dp)); SettingHeading("Button order")
                                Text("Left to right. Hidden controls keep their place.", style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            val order = appearance.orderedControls()
                            itemsIndexed(order, key = { _, control -> control.name }) { index, control ->
                                fun move(delta: Int) {
                                    val reordered = order.toMutableList()
                                    reordered.removeAt(index); reordered.add(index + delta, control)
                                    appearance = appearance.copy(controlsOrder = reordered)
                                }
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(control.label, Modifier.weight(1f))
                                    IconButton(enabled = !saving && index > 0, onClick = { move(-1) }) {
                                        Icon(Icons.Rounded.KeyboardArrowUp, "Move ${control.label} earlier")
                                    }
                                    IconButton(enabled = !saving && index < order.lastIndex, onClick = { move(1) }) {
                                        Icon(Icons.Rounded.KeyboardArrowDown, "Move ${control.label} later")
                                    }
                                }
                            }
                        }
                        EditorSection.ARTWORK -> {
                            item {
                                SettingHeading("Artwork placement")
                                Column {
                                    WidgetArtwork.entries.forEach { value ->
                                        Row(Modifier.fillMaxWidth().selectable(selected = appearance.artwork == value,
                                            enabled = !saving, role = Role.RadioButton) {
                                            appearance = appearance.copy(artwork = value)
                                        }, verticalAlignment = Alignment.CenterVertically) {
                                            RadioButton(selected = appearance.artwork == value, onClick = null, enabled = !saving)
                                            Text(value.label, Modifier.padding(start = 12.dp, top = 12.dp, bottom = 12.dp))
                                        }
                                    }
                                }
                            }
                            if (appearance.artwork != WidgetArtwork.NONE) {
                                item {
                                    SettingHeading("Image fit")
                                    ChoiceRow(listOf(true to "Crop to fill", false to "Fit whole cover"), appearance.fillArtwork, !saving) {
                                        appearance = appearance.copy(fillArtwork = it)
                                    }
                                }
                                item { ValueSlider("Artwork opacity", appearance.artworkOpacity, 0..100, "%", !saving) { appearance = appearance.copy(artworkOpacity = it) } }
                                item { ValueSlider("Artwork dimming", appearance.artworkDim, 0..100, "%", !saving) { appearance = appearance.copy(artworkDim = it) } }
                                item { ValueSlider("Artwork corners", appearance.artworkCorners, 0..40, "dp", !saving) { appearance = appearance.copy(artworkCorners = it) } }
                                item { WidgetToggle("Artwork shadow", null, appearance.artworkShadow, !saving) { appearance = appearance.copy(artworkShadow = it) } }
                            }
                            if (appearance.artwork == WidgetArtwork.BACKGROUND) item {
                                ValueSlider("Readability gradient", appearance.scrimOpacity, 0..100, "%", !saving) { appearance = appearance.copy(scrimOpacity = it) }
                            }
                            item { HorizontalDivider(); Spacer(Modifier.height(16.dp)); SettingHeading("Text backdrop") }
                            item { WidgetToggle("Metadata panel", "A separate background behind the title and metadata.", appearance.showMetadataPanel, !saving) { appearance = appearance.copy(showMetadataPanel = it) } }
                            if (appearance.showMetadataPanel) {
                                item { ColorRow(ColorSetting.PANEL, appearance, !saving) { colorSetting = it } }
                                item { ValueSlider("Metadata panel opacity", appearance.metadataPanelOpacity, 0..100, "%", !saving) { appearance = appearance.copy(metadataPanelOpacity = it) } }
                            }
                        }
                    }
                    error?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
                }
                FastScrollBar(scrollStates[section.ordinal], Modifier.align(Alignment.CenterEnd).fillMaxHeight())
            }
            Column(Modifier.fillMaxSize()) {
                if (!sideBySide) previewPane(Modifier.fillMaxWidth())
                AdaptiveTabRow(EditorSection.entries.map { it.label }, section.ordinal,
                    { section = EditorSection.entries[it] }, enabled = !saving)
                Row(Modifier.fillMaxWidth().weight(1f)) {
                    if (sideBySide) {
                        previewPane(Modifier.fillMaxWidth(.4f).fillMaxHeight()
                            .verticalScroll(rememberScrollState(), overscrollEffect = null))
                        VerticalDivider()
                    }
                    key(section) { Box(Modifier.weight(1f).fillMaxHeight(), content = controls) }
                }
            }
        }
    }
    colorSetting?.let { target ->
        WidgetColorDialog(target.label, appearance.colorFor(target), appearance.defaultColor(target),
            onDismiss = { colorSetting = null }, onApply = {
                appearance = appearance.withColor(target, it); colorSetting = null
            })
    }
    if (discardDialog) AlertDialog(onDismissRequest = { discardDialog = false },
        title = { Text("Discard widget changes?") }, text = { Text("Your saved widget will stay as it was.") },
        dismissButton = { TextButton(onClick = { discardDialog = false }) { Text("Keep editing") } },
        confirmButton = { TextButton(onClick = { discardDialog = false; onBack() }) { Text("Discard") } })
}

@Composable
private fun SettingHeading(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun <T> ChoiceRow(choices: List<Pair<T, String>>, selected: T, enabled: Boolean, onSelect: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        choices.forEach { (value, label) ->
            FilterChip(selected = selected == value, onClick = { onSelect(value) }, enabled = enabled, label = { Text(label) })
        }
    }
}

@Composable
private fun TextFormatting(label: String, style: WidgetTextStyle, enabled: Boolean, onChange: (WidgetTextStyle) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        var fonts by remember { mutableStateOf(false) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) {
                OutlinedButton(onClick = { fonts = true }, enabled = enabled, modifier = Modifier.fillMaxWidth()
                    .semantics { contentDescription = "$label font" }) {
                    Text(style.font.label, Modifier.weight(1f)); Icon(Icons.Rounded.KeyboardArrowDown, null, Modifier.size(18.dp))
                }
                DropdownMenu(expanded = fonts, onDismissRequest = { fonts = false }) {
                    WidgetFont.entries.forEach { font ->
                        DropdownMenuItem(text = { Text(font.label) }, onClick = { onChange(style.copy(font = font)); fonts = false })
                    }
                }
            }
            FilterChip(selected = style.bold, onClick = { onChange(style.copy(bold = !style.bold)) }, label = { Text("Bold") },
                enabled = enabled, modifier = Modifier.semantics { contentDescription = "$label bold" })
            FilterChip(selected = style.italic, onClick = { onChange(style.copy(italic = !style.italic)) }, label = { Text("Italic") },
                enabled = enabled, modifier = Modifier.semantics { contentDescription = "$label italic" })
        }
        ChoiceRow(WidgetTextAlignment.entries.map { it to it.label }, style.alignment, enabled) {
            onChange(style.copy(alignment = it))
        }
    }
}

@Composable
private fun WidgetToggle(label: String, supporting: String?, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
        .padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(label)
            supporting?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
        }
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}

/** Sliders are paired with exact entry, including Android accessibility's set-progress action. */
@Composable
private fun ValueSlider(label: String, value: Int, range: IntRange, unit: String, enabled: Boolean, step: Int = 1,
    onChange: (Int) -> Unit) {
    var editing by rememberSaveable(label) { mutableStateOf(false) }
    var input by rememberSaveable(label) { mutableStateOf("") }
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f))
            TextButton(onClick = { input = value.toString(); editing = true }, enabled = enabled,
                modifier = Modifier.semantics { contentDescription = "Edit $label" }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text(if (unit == "%") "$value%" else "$value $unit")
            }
        }
        Slider(value = value.toFloat().coerceIn(range.first.toFloat(), range.last.toFloat()),
            onValueChange = { onChange(((it / step).roundToInt() * step).coerceIn(range)) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = if (step > 1) (range.last - range.first) / step - 1 else 0, enabled = enabled,
            modifier = Modifier.fillMaxWidth().height(28.dp).semantics { contentDescription = label })
    }
    if (editing) {
        val parsed = input.toIntOrNull()
        val valid = parsed != null && parsed in range && (parsed - range.first) % step == 0
        AlertDialog(onDismissRequest = { editing = false }, title = { Text(label) }, text = {
            OutlinedTextField(value = input, onValueChange = { input = it.filter(Char::isDigit).take(3) },
                modifier = Modifier.semantics { contentDescription = "$label exact value" },
                label = { Text("Value ($unit)") }, supportingText = {
                    Text("${range.first}–${range.last} $unit" + if (step > 1) ", increments of $step" else "")
                },
                singleLine = true, isError = !valid, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        }, confirmButton = { TextButton(onClick = { onChange(requireNotNull(parsed)); editing = false }, enabled = valid) { Text("Apply") } },
            dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } })
    }
}

@Composable
private fun ColorRow(setting: ColorSetting, appearance: WidgetAppearance, enabled: Boolean, onClick: (ColorSetting) -> Unit) {
    val custom = appearance.colorFor(setting)
    val color = custom ?: appearance.defaultColor(setting)
    Surface(onClick = { onClick(setting) }, enabled = enabled, shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(setting.label)
                Text(if (custom == null) "Palette default" else colorHex(color), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            ColorSample(color, Modifier.size(30.dp))
        }
    }
}

private fun colorHex(color: Int): String = "#%08X".format(color)
private fun parseColorHex(value: String): Int? {
    val digits = value.removePrefix("#")
    if (digits.length != 6 && digits.length != 8) return null
    if (digits.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) return null
    return digits.toLongOrNull(16)?.let { if (digits.length == 6) (it or 0xFF000000L).toInt() else it.toInt() }
}

@Composable
private fun ColorSample(color: Int, modifier: Modifier = Modifier) {
    Box(modifier.clip(CircleShape).background(Color(0xFF898989)).border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)) {
        Box(Modifier.fillMaxSize().background(Color(color)))
    }
}

/** HSV + alpha avoids restricting the user to a fixed handful of theme colors. */
@Composable
internal fun WidgetColorDialog(label: String, initial: Int?, fallback: Int, onDismiss: () -> Unit, onApply: (Int?) -> Unit) {
    val start = initial ?: fallback
    val initialHsv = remember(start) { FloatArray(3).also { android.graphics.Color.colorToHSV(start, it) } }
    var hue by rememberSaveable(label) { mutableFloatStateOf(initialHsv[0]) }
    var saturation by rememberSaveable(label) { mutableFloatStateOf(initialHsv[1]) }
    var brightness by rememberSaveable(label) { mutableFloatStateOf(initialHsv[2]) }
    var alpha by rememberSaveable(label) { mutableIntStateOf(android.graphics.Color.alpha(start)) }
    var hex by rememberSaveable(label) { mutableStateOf(colorHex(start)) }
    fun currentColor(): Int = android.graphics.Color.HSVToColor(alpha, floatArrayOf(hue, saturation, brightness))
    fun refreshHex() { hex = colorHex(currentColor()) }
    fun choose(color: Int) {
        val hsv = FloatArray(3).also { android.graphics.Color.colorToHSV(color, it) }
        hue = hsv[0]; saturation = hsv[1]; brightness = hsv[2]; alpha = android.graphics.Color.alpha(color)
        hex = colorHex(color)
    }
    val scroll = rememberScrollState()
    AlertDialog(onDismissRequest = onDismiss, title = { Text(label) }, text = {
        Box {
        Column(Modifier.verticalScroll(scroll).padding(end = StandardScrollContentEnd), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ColorSample(parseColorHex(hex) ?: currentColor(), Modifier.size(44.dp))
                OutlinedTextField(value = hex, onValueChange = { raw ->
                    hex = raw.take(9)
                    parseColorHex(raw)?.let { color ->
                        val hsv = FloatArray(3).also { android.graphics.Color.colorToHSV(color, it) }
                        hue = hsv[0]; saturation = hsv[1]; brightness = hsv[2]; alpha = android.graphics.Color.alpha(color)
                    }
                }, label = { Text("Color hex") }, singleLine = true,
                    isError = parseColorHex(hex) == null, supportingText = { Text("#RRGGBB or #AARRGGBB") },
                    modifier = Modifier.weight(1f).semantics { contentDescription = "Color hex" },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii))
            }
            val swatches = listOf(0xFFFFFFFF, 0xFF1A1B1D, 0xFFB7B2EE, 0xFF7BCEEA, 0xFF8BD5AC, 0xFFF3CD81, 0xFFE9A3BC, 0x00FFFFFF)
            Column {
                swatches.chunked(4).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        row.forEach { value ->
                            val color = value.toInt()
                            Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button) { choose(color) }
                                .semantics { contentDescription = "Use ${colorHex(color)}" }, contentAlignment = Alignment.Center) {
                                ColorSample(color, Modifier.size(30.dp))
                            }
                        }
                    }
                }
            }
            ColorSlider("Hue", hue, 0f..360f, "${hue.roundToInt()}°") { hue = it; refreshHex() }
            ColorSlider("Saturation", saturation, 0f..1f, "${(saturation * 100).roundToInt()}%") { saturation = it; refreshHex() }
            ColorSlider("Brightness", brightness, 0f..1f, "${(brightness * 100).roundToInt()}%") { brightness = it; refreshHex() }
            ColorSlider("Color opacity", alpha.toFloat(), 0f..255f, "${(alpha / 255f * 100).roundToInt()}%") { alpha = it.roundToInt(); refreshHex() }
            TextButton(onClick = { onApply(null) }) { Text("Use palette default") }
        }
        FastScrollOverlay(scroll)
        }
    }, confirmButton = { TextButton(onClick = { onApply(parseColorHex(hex)) }, enabled = parseColorHex(hex) != null) { Text("Apply color") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
private fun ColorSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, displayed: String, onChange: (Float) -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth()) { Text(label, Modifier.weight(1f)); Text(displayed, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Slider(value = value, onValueChange = onChange, valueRange = range,
            modifier = Modifier.height(32.dp).semantics { contentDescription = label })
    }
}

@Composable
private fun WidgetPreview(id: Int, artworkProvider: Boolean, appearance: WidgetAppearance,
    snapshot: PlaybackWidgets.Snapshot?, bitmap: Bitmap?, maxHeight: Int) {
    val context = LocalContext.current
    val options = remember(id) { AppWidgetManager.getInstance(context).getAppWidgetOptions(id) }
    val widgetWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 320).takeIf { it > 0 } ?: 320
    val widgetHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, if (artworkProvider) 220 else 72)
        .takeIf { it > 0 } ?: if (artworkProvider) 220 else 72
    val latestRequest by rememberUpdatedState(PreviewRequest(appearance, snapshot, bitmap))
    // Process the latest request at most once every 40ms, including during a continuous drag.
    // Conflation drops obsolete frames without cancelling raster work halfway through.
    val remoteViews by produceState<RemoteViews?>(null, id, widgetWidth, widgetHeight) {
        snapshotFlow { latestRequest }.conflate().collect { request ->
            value = withContext(Dispatchers.Default) {
                val state = request.snapshot ?: PlaybackWidgets.Snapshot(null, false, false, 0)
                PlaybackWidgets.views(context, state, request.bitmap, widgetHeight >= 140,
                    widgetWidth, request.appearance, id, widgetHeight)
            }
            delay(40)
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
        .background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(8.dp), contentAlignment = Alignment.Center) {
        val scale = minOf(maxWidth.value / widgetWidth, maxHeight.toFloat() / widgetHeight, 1f)
        Box(Modifier.fillMaxWidth().height((widgetHeight * scale).dp), contentAlignment = Alignment.Center) {
            AndroidView(modifier = Modifier.requiredSize(widgetWidth.dp, widgetHeight.dp)
                .graphicsLayer { scaleX = scale; scaleY = scale }, factory = { FrameLayout(it).apply {
                    contentDescription = "Widget preview"
                    val inset = (8 * resources.displayMetrics.density).roundToInt()
                    setPadding(inset, inset, inset, inset)
                } }, update = { host ->
                val views = remoteViews
                if (views != null && host.tag !== views) {
                    host.removeAllViews()
                    val rendered = views.apply(context, host)
                    fun disableClicks(view: View) {
                        view.setOnClickListener(null); view.isClickable = false
                        if (view is ViewGroup) for (index in 0 until view.childCount) disableClicks(view.getChildAt(index))
                    }
                    disableClicks(rendered)
                    rendered.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    host.addView(rendered, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    host.tag = views
                }
            })
        }
    }
}

private data class PreviewRequest(val appearance: WidgetAppearance, val snapshot: PlaybackWidgets.Snapshot?, val bitmap: Bitmap?)
