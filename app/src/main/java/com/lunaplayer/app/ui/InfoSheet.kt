package com.lunaplayer.app.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lunaplayer.app.data.*
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun InfoSheet(track: Track, repository: LibraryRepository, onSaved: (Track) -> Unit = {},
              onBeforeSave: suspend () -> String? = { null }, onAfterSave: suspend (String, Track?) -> Unit = { _, _ -> }, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val tags = remember(context) { TagRepository(context) }
    var current by remember(track.uri) { mutableStateOf(track) }
    var details by remember(track.uri) { mutableStateOf<TrackDetails?>(null) }
    var snapshot by remember(track.uri) { mutableStateOf<AudioTagSnapshot?>(null) }
    var failure by remember(track.uri) { mutableStateOf<String?>(null) }
    var tagFailure by remember(track.uri) { mutableStateOf<String?>(null) }
    var writeFailure by remember(track.uri) { mutableStateOf<String?>(null) }
    var revision by remember(track.uri) { mutableIntStateOf(0) }
    var editing by remember(track.uri) { mutableStateOf(false) }
    var fieldEditing by remember(track.uri) { mutableStateOf<AudioTagField?>(null) }
    var busy by remember(track.uri) { mutableStateOf(false) }
    var recovery by remember(track.uri) { mutableStateOf(false) }
    var selectedCover by remember(track.uri) { mutableStateOf<CoverImage?>(null) }
    var requestedCover by remember(track.uri) { mutableStateOf<CoverImage?>(null) }
    var artworkEditing by remember(track.uri) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var requestedFields by remember(track.uri) { mutableStateOf<List<AudioTagField>?>(null) }
    var requestedBaseline by remember(track.uri) { mutableStateOf<AudioTagSnapshot?>(null) }
    var restoreRequested by remember(track.uri) { mutableStateOf(false) }
    var attempt by remember(track.uri) { mutableIntStateOf(0) }
    var permission by remember(track.uri) { mutableStateOf<TagWritePermissionRequired?>(null) }
    val history = remember(context) { ListeningHistory.get(context) }
    val listening by remember(history, track.id) { history.observe(track.id) }.collectAsState(initial = TrackListeningStats())
    fun requestSave(fields: List<AudioTagField>) {
        requestedBaseline = snapshot; requestedCover = null
        requestedFields = fields; restoreRequested = false; busy = true; attempt++
    }
    val imagePicker = rememberLauncherForActivityResult(PickImportFile) { uri ->
        if (uri != null) scope.launch {
            busy = true; writeFailure = null
            try { selectedCover = tags.readCover(uri) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { writeFailure = error.message ?: "The image could not be opened." }
            finally { busy = false }
        }
    }
    val sender = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) { permission = null; attempt++ }
        else writeFailure = "Android did not grant write access. The audio file was not changed."
    }
    val legacyStorage = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) { permission = null; attempt++ }
        else writeFailure = "Storage write access was not granted. The audio file was not changed."
    }
    val document = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val selected = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && selected != null) {
            runCatching { tags.retainWriteGrant(current, selected, result.data?.flags ?: 0) }
                .onSuccess { permission = null; attempt++ }.onFailure { writeFailure = it.message }
        } else writeFailure = "Write access was not granted. The audio file was not changed."
    }
    LaunchedEffect(track.uri, revision) {
        failure = null; tagFailure = null
        launch {
            try { details = repository.details(current) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { failure = error.message ?: "Could not read this file." }
        }
        launch {
            recovery = tags.hasRecovery(current)
            try { snapshot = tags.read(current) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { tagFailure = error.message ?: "Raw tags could not be read." }
        }
    }
    LaunchedEffect(attempt) {
        if (attempt == 0) return@LaunchedEffect
        busy = true; writeFailure = null
        var updated: Track? = null
        var editToken: String? = null
        try {
            editToken = onBeforeSave()
            // A committed write must publish its refreshed metadata even if the dialog is recreated.
            withContext(NonCancellable) {
                updated = if (restoreRequested) tags.restoreOriginal(current)
                    else if (requestedCover != null) tags.saveArtwork(current, requireNotNull(requestedBaseline), requireNotNull(requestedCover))
                    else tags.save(current, requireNotNull(requestedBaseline), requireNotNull(requestedFields))
                current = requireNotNull(updated); onSaved(current)
            }
            editing = false; fieldEditing = null; artworkEditing = false; selectedCover = null; requestedCover = null; recovery = false; snapshot = null; details = null; revision++
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (required: TagWritePermissionRequired) {
            permission = required; writeFailure = required.message
            if (required.legacyWritePermission) legacyStorage.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            else required.consent?.let { sender.launch(IntentSenderRequest.Builder(it).build()) }
        } catch (error: Exception) {
            writeFailure = error.message ?: "The tags could not be saved."
            recovery = tags.hasRecovery(current)
        } finally {
            withContext(NonCancellable) {
                editToken?.let { token -> runCatching { onAfterSave(token, updated) }
                    .onFailure { writeFailure = it.message ?: "Playback could not reopen the file." } }
            }
            busy = false
        }
    }
    val grantDocument = {
        document.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            type = "audio/*"; addCategory(Intent.CATEGORY_OPENABLE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            putExtra(DocumentsContract.EXTRA_INITIAL_URI, Uri.parse(current.uri))
        })
    }
    val coverResolution = if (isLandscapeWindow()) 480 else 160
    TrackInformationSheet(current, details, failure, { Art(current, repository, it, maxSizePx = coverResolution) },
        { if (!busy) onDismiss() }, snapshot, tagFailure, writeFailure, busy, recovery,
        onEdit = if (current.isPlaybackOnly) null else ({ editing = true; fieldEditing = null; writeFailure = null; permission = null }),
        onEditArtwork = if (current.isPlaybackOnly) null else ({ artworkEditing = true; selectedCover = null; writeFailure = null; permission = null }),
        onEditField = if (current.isPlaybackOnly) null else ({ field -> fieldEditing = field; editing = false; writeFailure = null; permission = null }),
        onRestore = if (current.isPlaybackOnly) null else ({ restoreRequested = true; busy = true; attempt++ }),
        onGrantDocument = if (permission?.documentGrant == true) grantDocument else null, listening = listening)
    if (artworkEditing) ArtworkEditorDialog(selectedCover, snapshot, busy, writeFailure,
        onChoose = { imagePicker.launch(ImportFile.Cover) },
        onDismiss = { if (!busy) { artworkEditing = false; selectedCover = null } },
        onSave = {
            requestedBaseline = snapshot; requestedFields = null; requestedCover = selectedCover
            restoreRequested = false; busy = true; attempt++
        }, onGrantDocument = if (permission?.documentGrant == true) grantDocument else null)
    if (editing && snapshot != null) TagEditorDialog(requireNotNull(snapshot), busy, writeFailure,
        onDismiss = { if (!busy) editing = false }, onSave = ::requestSave,
        onGrantDocument = if (permission?.documentGrant == true) grantDocument else null)
    fieldEditing?.let { field -> snapshot?.let { baseline ->
        TagFieldEditorDialog(baseline, field, busy, writeFailure,
            onDismiss = { if (!busy) fieldEditing = null }, onSave = ::requestSave,
            onGrantDocument = if (permission?.documentGrant == true) grantDocument else null)
    } }
}

@Composable
internal fun TrackInformationSheet(
    track: Track, details: TrackDetails?, failure: String?,
    artwork: @Composable (Modifier) -> Unit, onDismiss: () -> Unit,
    tags: AudioTagSnapshot? = null, tagFailure: String? = null, writeFailure: String? = null,
    busy: Boolean = false, recovery: Boolean = false, onEdit: (() -> Unit)? = null,
    onRestore: (() -> Unit)? = null, onGrantDocument: (() -> Unit)? = null,
    onEditField: ((AudioTagField) -> Unit)? = null, onEditArtwork: (() -> Unit)? = null, listening: TrackListeningStats = TrackListeningStats(),
) {
    val clipboard = LocalClipboardManager.current
    val share = LocalTrackSharing.current
    var copied by remember(track.uri) { mutableStateOf(false) }
    var expanded by rememberSaveable(track.uri) { mutableStateOf(listOf("track")) }
    val properties = remember(details, tags) {
        val merged = details?.values.orEmpty().toMap(LinkedHashMap())
        tags?.commonMetadata?.forEach { (label, value) -> merged[label] = value }
        val textTags = setOf("Title", "Artist", "Album", "Album artist", "Genre", "Composer", "Author", "Writer")
        merged.map { (label, value) -> label to if (label in textTags) MetadataText.display(value) else value }
    }
    val sections = remember(properties) { informationSections(properties) }
    val listeningFields = remember(listening) {
        listOf("Plays" to listening.playCount.toString(), "Time listened" to formatDuration(listening.listenedMs),
            "Last played" to if (listening.lastPlayedAt > 0) DateFormat.getDateTimeInstance().format(Date(listening.lastPlayedAt)) else "Never")
    }
    fun toggle(key: String) { expanded = if (key in expanded) expanded - key else expanded + key }

    val title = properties.firstOrNull { it.first == "Title" }?.second ?: MetadataText.display(track.title)
    val artist = properties.firstOrNull { it.first == "Artist" }?.second ?: MetadataText.display(track.artist)
    val format = listOfNotNull(track.format, track.durationMs.takeIf { it > 0 }?.let(::formatDuration)).joinToString(" · ")
    val cover: @Composable (Dp) -> Unit = { size ->
        Box {
            artwork(Modifier.size(size))
            if (onEditArtwork != null) FilledTonalIconButton(onEditArtwork,
                enabled = tags != null && !busy && !recovery,
                modifier = Modifier.size(48.dp).align(Alignment.BottomEnd)) {
                Icon(Icons.Rounded.AddPhotoAlternate, "Edit album art", Modifier.size(22.dp))
            }
        }
    }
    val actions: @Composable (Boolean) -> Unit = { iconOnly ->
        if (share != null) InformationAction("Share audio file", Icons.Rounded.Share, !busy, iconOnly) { share(track) }
        if (onEdit != null) InformationAction("Edit tags", Icons.Rounded.Edit, tags?.canEdit == true && !busy && !recovery,
            iconOnly, description = "Edit tags", outlined = true, onClick = onEdit)
        InformationAction(if (copied) "Copied" else "Copy info", if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
            details != null || tags != null, iconOnly, description = "Copy track information") {
            val text = buildList {
                tags?.fields?.forEach { field -> field.values.forEach { add("${field.key}: $it") } }
                properties.forEach { add("${it.first}: ${it.second}") }
                listeningFields.forEach { add("${it.first}: ${it.second}") }
            }.joinToString("\n")
            clipboard.setText(AnnotatedString(text))
            copied = true
        }
    }

    fun LazyListScope.metadataRows() {
        if (recovery) item(key = "recovery") {
            InformationNotice("An interrupted tag edit has a recovery copy of the original audio.") {
                TextButton({ onRestore?.invoke() }, enabled = !busy) { Text("Restore original") }
            }
        }
        if (writeFailure != null) item(key = "write-error") {
            InformationNotice(writeFailure) {
                if (onGrantDocument != null) TextButton(onGrantDocument) { Text("Grant write access") }
            }
        }
        if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp)) }
        sections.forEach { section ->
            item(key = "section:${section.id}") {
                InformationSectionHeading(section.title, section.subtitle, section.icon,
                    section.fields.size, section.id in expanded, Modifier.testTag("info-section-${section.id}")) { toggle(section.id) }
            }
            if (section.id in expanded) itemsIndexed(section.fields, key = { _, field -> "property:${field.first}" }, contentType = { _, _ -> "field" }) { index, (label, value) ->
                InformationField(label, value, last = index == section.fields.lastIndex,
                    modifier = Modifier.testTag("info-value-$label"))
            }
        }
        item(key = "listening-heading") {
            InformationSectionHeading("Listening history", "${listening.playCount} plays · ${formatDuration(listening.listenedMs)} listened",
                Icons.Rounded.History, null, "listening" in expanded, Modifier.testTag("info-section-listening")) { toggle("listening") }
        }
        if ("listening" in expanded) itemsIndexed(listeningFields, key = { _, field -> "listening:${field.first}" }, contentType = { _, _ -> "field" }) { index, (label, value) ->
            InformationField(label, value, last = index == listeningFields.lastIndex)
        }
        item(key = "embedded-heading") {
            InformationSectionHeading("Embedded tags", tags?.format ?: "Original fields stored in the file", Icons.Rounded.Tag,
                tags?.fields?.size, "embedded" in expanded, Modifier.testTag("info-section-embedded")) { toggle("embedded") }
        }
        if ("embedded" in expanded) {
            when {
                tags != null -> {
                    item(key = "raw-explanation") {
                        InformationPanelEnd(last = tags.fields.isEmpty()) {
                            Text(if (tags.fields.isEmpty()) "No embedded fields" else if (tags.canEdit)
                                "Original field names and values. Use a pencil to edit one field."
                            else "Original field names and values. This format is read-only.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    itemsIndexed(tags.fields, key = { _, field -> "raw:${field.key}" }, contentType = { _, _ -> "raw-field" }) { index, field ->
                        InformationField(field.label, field.values.joinToString("\n"), last = index == tags.fields.lastIndex,
                            fieldKey = field.key.takeUnless { it == field.label }, stacked = true,
                            onEdit = if (field.editable && tags.canEdit && onEditField != null) ({ onEditField(field) }) else null,
                            editDescription = "Edit ${field.key}", editEnabled = !busy && !recovery)
                    }
                }
                tagFailure != null -> item(key = "tag-error") {
                    InformationPanelEnd { Text(tagFailure, style = MaterialTheme.typography.bodySmall) }
                }
                else -> item(key = "tags-loading") {
                    InformationPanelEnd { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                }
            }
        }
        when {
            failure != null -> item(key = "error") { InformationNotice(failure) {} }
            details == null -> item(key = "loading") { LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 16.dp)) }
        }
    }

    FullScreenInformationDialog(onDismiss) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            val split = maxWidth > maxHeight && maxWidth >= 560.dp
            val iconOnly = maxWidth < 672.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
            val coverPaneWidth = (maxWidth * .35f).coerceIn(204.dp, 360.dp)
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp)
                    .padding(vertical = if (split) 2.dp else 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Track information", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f),
                        maxLines = if (split) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
                    if (split) actions(iconOnly)
                    IconButton(onDismiss, enabled = !busy) { Icon(Icons.Rounded.Close, "Close track information") }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                val scroll = rememberLazyListState()
                Row(Modifier.fillMaxWidth().weight(1f)) {
                    if (split) {
                        InformationCoverPane(title, artist, format, cover, Modifier.width(coverPaneWidth).fillMaxHeight())
                        VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        LazyColumn(Modifier.fillMaxSize().testTag("track-details-list"), state = scroll,
                            contentPadding = PaddingValues(start = 16.dp, end = StandardScrollContentEnd,
                                top = if (split) 0.dp else 16.dp, bottom = 20.dp), overscrollEffect = null) {
                            if (!split) item(key = "track-heading") {
                                Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        cover(80.dp)
                                        InformationSummary(title, artist, format, Modifier.weight(1f).padding(start = 16.dp))
                                    }
                                    FlowRow(Modifier.fillMaxWidth().padding(top = 12.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)) { actions(false) }
                                }
                            }
                            metadataRows()
                        }
                        FastScrollOverlay(scroll)
                    }
                }
            }
        }
    }
}

@Composable
private fun InformationAction(label: String, icon: ImageVector, enabled: Boolean, iconOnly: Boolean,
    description: String? = null, outlined: Boolean = false, onClick: () -> Unit) {
    if (iconOnly) {
        IconButton(onClick, enabled = enabled) { Icon(icon, description ?: label) }
        return
    }
    val content: @Composable RowScope.() -> Unit = {
        Icon(icon, description, Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(label)
    }
    if (outlined) OutlinedButton(onClick, enabled = enabled, content = content)
    else TextButton(onClick, enabled = enabled, content = content)
}

@Composable
private fun InformationCoverPane(
    title: String, artist: String, format: String, cover: @Composable (Dp) -> Unit, modifier: Modifier,
) {
    val scroll = rememberScrollState()
    BoxWithConstraints(modifier) {
        val size = minOf(maxWidth - 40.dp, (maxHeight * .52f).coerceIn(88.dp, 256.dp))
        Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            cover(size)
            InformationSummary(title, artist, format, Modifier.fillMaxWidth(), centered = true)
        }
        FastScrollOverlay(scroll)
    }
}

@Composable
private fun InformationSummary(title: String, artist: String, format: String, modifier: Modifier, centered: Boolean = false) {
    val align = if (centered) TextAlign.Center else TextAlign.Start
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, Modifier.fillMaxWidth(), style = MaterialTheme.typography.titleLarge,
            textAlign = align, maxLines = 3, overflow = TextOverflow.Ellipsis)
        Text(artist, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium, textAlign = align,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(format, Modifier.fillMaxWidth(), style = MaterialTheme.typography.labelMedium, textAlign = align,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

internal data class InformationSection(
    val id: String, val title: String, val subtitle: String, val icon: ImageVector, val fields: List<Pair<String, String>>,
)

internal fun informationSections(properties: List<Pair<String, String>>): List<InformationSection> {
    val audio = setOf("Duration", "Container MIME", "Track count", "Bit rate", "Sample rate", "Audio MIME", "Channels", "Source bit depth", "Audio streams", "Language")
    val file = setOf("File name", "Folder", "File size", "Added", "Source", "URI", "Read status")
    return listOf(
        InformationSection("track", "Track details", "Song, album and credits", Icons.Rounded.MusicNote, properties.filter { it.first !in audio && it.first !in file }),
        InformationSection("audio", "Audio properties", "Format, quality and duration", Icons.Rounded.GraphicEq, properties.filter { it.first in audio }),
        InformationSection("file", "File & location", "Name, storage and location", Icons.Rounded.Folder, properties.filter { it.first in file }),
    ).filter { it.fields.isNotEmpty() }
}

@Composable
private fun informationPanelShape(top: Boolean = false, bottom: Boolean = false): RoundedCornerShape {
    val radius = LocalAppearance.current.cornerRadius.dp
    return RoundedCornerShape(topStart = if (top) radius else 0.dp, topEnd = if (top) radius else 0.dp,
        bottomStart = if (bottom) radius else 0.dp, bottomEnd = if (bottom) radius else 0.dp)
}

@Composable
private fun InformationSectionHeading(title: String, subtitle: String, icon: ImageVector, count: Int?, expanded: Boolean,
                                      modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(modifier.fillMaxWidth().padding(top = 16.dp), shape = informationPanelShape(top = true, bottom = !expanded),
        color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.fillMaxWidth().heightIn(min = 76.dp).clickable(role = Role.Button, onClick = onClick)
            .semantics { heading(); stateDescription = if (expanded) "Expanded" else "Collapsed" }
            .padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(subtitle + (count?.let { " · $it ${if (it == 1) "field" else "fields"}" } ?: ""),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Rounded.ExpandMore, null, Modifier.size(20.dp).rotate(if (expanded) 180f else 0f))
        }
    }
}

@Composable
private fun InformationField(label: String, value: String, last: Boolean, modifier: Modifier = Modifier,
                             fieldKey: String? = null, stacked: Boolean = false, onEdit: (() -> Unit)? = null,
                             editDescription: String = "Edit $label", editEnabled: Boolean = true) {
    Surface(modifier.fillMaxWidth(), shape = informationPanelShape(bottom = last), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column {
            BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                val vertical = stacked || maxWidth < 280.dp || LocalDensity.current.fontScale >= 1.35f
                val labelWidth = (maxWidth * .32f).coerceAtMost(144.dp)
                if (vertical) {
                    Column(Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (fieldKey != null) Text(fieldKey, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                            }
                            if (onEdit != null) IconButton(onEdit, enabled = editEnabled, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.Rounded.Edit, editDescription, Modifier.size(20.dp))
                            }
                        }
                        SelectionContainer { Text(value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp)) }
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(labelWidth))
                        SelectionContainer(Modifier.weight(1f)) { Text(value, style = MaterialTheme.typography.bodyMedium) }
                    }
                }
            }
            if (!last) HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
        }
    }
}

@Composable
private fun InformationPanelEnd(last: Boolean = true, content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = informationPanelShape(bottom = last), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Box(Modifier.padding(16.dp)) { content() }
    }
}

@Composable
private fun InformationNotice(message: String, action: @Composable () -> Unit) {
    Surface(Modifier.fillMaxWidth().padding(vertical = 8.dp), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.errorContainer) {
        Column(Modifier.padding(16.dp)) {
            Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer)
            action()
        }
    }
}

/** This opaque window covers app navigation, including the mini-player. */
@Composable
internal fun FullScreenInformationDialog(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    // A dialog creates a separate Compose view with the device density. Carry Luna's
    // selected text scale into that view so both metadata and tag editors honor it.
    val density = LocalDensity.current
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false,
        dismissOnClickOutside = false, decorFitsSystemWindows = false)) {
        CompositionLocalProvider(LocalDensity provides density) {
            Surface(Modifier.fillMaxSize().testTag("track-information-surface"), color = MaterialTheme.colorScheme.background, content = content)
        }
    }
}
