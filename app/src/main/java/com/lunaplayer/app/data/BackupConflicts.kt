package com.lunaplayer.app.data

import java.text.DateFormat
import java.util.Date

/** A decision belongs to one section, destination and exact set of original records.
 * The document is immutable and retains file order across preview and confirmation. */
internal data class BackupConflictKey(val section: String, val target: String, val sources: List<String>)

internal data class BackupCandidate(val source: String, val label: String, val value: String)

internal data class BackupConflict(
    val key: BackupConflictKey,
    val title: String,
    val detail: String,
    val local: String?,
    val candidates: List<BackupCandidate>,
)

internal sealed interface BackupResolution {
    data object Skip : BackupResolution
    data object MergeHistory : BackupResolution
    data class Use(val source: String) : BackupResolution
}

internal typealias BackupResolutions = Map<BackupConflictKey, BackupResolution>

internal class BackupMatchesChanged : IllegalArgumentException(
    "Library matches changed. Review the selected sections again before importing."
)

/** Index by destination before converting any record. A previously unchanged key can
 * itself be the target of another ID, URI or folder, including a third or later alias. */
internal fun <T : Any> Map<String, T>.linkRecords(
    section: String,
    resolve: (BackupConflictKey) -> BackupResolution,
    destination: (String, T) -> String?,
    source: (String) -> String = { it },
    transform: (String, T) -> T = { _, item -> item },
    merge: ((List<T>) -> T)? = null,
): Map<String, T> {
    val first = linkedMapOf<String, String>()
    val collisions = linkedMapOf<String, MutableList<String>>()
    for ((key, item) in this) {
        val target = destination(key, item) ?: continue
        val previous = first.putIfAbsent(target, key) ?: continue
        collisions.getOrPut(target) { mutableListOf(previous) }.add(key)
    }
    return buildMap(first.size) {
        for ((target, key) in first) {
            val group = collisions[target]
            val item = if (group == null) this@linkRecords.getValue(key) else {
                val conflict = BackupConflictKey(section, target, group.map(source))
                when (val choice = resolve(conflict)) {
                    BackupResolution.Skip -> continue
                    BackupResolution.MergeHistory -> {
                        requireNotNull(merge) { "Only listening history can be combined." }
                        merge(group.map(this@linkRecords::getValue))
                    }
                    is BackupResolution.Use -> {
                        val winner = group.firstOrNull { source(it) == choice.source } ?: throw BackupMatchesChanged()
                        this@linkRecords.getValue(winner)
                    }
                }
            }
            put(target, transform(target, item))
        }
    }
}

/** Only build descriptions for disputed destinations. The source keys are never
 * opened as files, and neither these labels nor choices are written to a Bundle. */
internal fun CollectionBackup.describeConflicts(
    keys: List<BackupConflictKey>, current: BackupSnapshot, references: List<TrackReference>,
): List<BackupConflict> {
    if (keys.isEmpty()) return emptyList()
    val originals = keys.flatMapTo(hashSetOf()) { it.sources }
    val targets = keys.mapTo(hashSetOf()) { if (it.section == "rules") it.target.substringAfter(':') else it.target }
    val byId = HashMap<String, TrackReference>()
    val byUri = HashMap<String, TrackReference>()
    for (ref in references) {
        if (ref.id in originals) byId[ref.id] = ref
        if (ref.uri != null && ref.uri in originals) byUri[ref.uri] = ref
    }
    val tracks = hashMapOf<String, Track>()
    for (track in current.library) {
        if (!track.isLocalAudio || track.isPlaybackOnly) continue
        if (track.id in targets) tracks[track.id] = track
        if (track.uri in targets) tracks[track.uri] = track
    }
    val dates = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
    return keys.map { key ->
        val rule = key.section == "rules"
        val folder = rule && key.target.startsWith("Folder:")
        val target = if (rule) key.target.substringAfter(':') else key.target
        val track = if (folder) null else tracks[target]
        val candidates = key.sources.map { source ->
            val ref = when {
                folder -> null
                key.section == "history" -> byId[source]
                else -> byUri[source]
            }
            val originalKey = if (rule) key.target.substringBefore(':') + ":" + source else source
            BackupCandidate(source, ref?.path ?: source, checkNotNull(conflictValue(key.section, originalKey, dates)))
        }
        BackupConflict(key, track?.title?.ifBlank { libraryFileName(track) } ?: target.substringAfterLast('/'),
            track?.let { filePath(it.folder, libraryFileName(it)) } ?: target,
            current.collections.conflictValue(key.section, key.target, dates), candidates)
    }
}

internal fun filePath(folder: String, name: String) = if (folder.isBlank()) name else folder.trimEnd('/') + "/" + name

internal fun TrackListeningStats.describe(dates: DateFormat) = buildString {
    append(if (playCount == 1L) "1 play" else "$playCount plays")
    append(" · ${formatDuration(listenedMs)} listened")
    if (lastPlayedAt > 0) append(" · Last played ${dates.format(Date(lastPlayedAt))}")
}

internal fun PlaybackRule.describe() = buildList {
    podcast?.let { add(if (it) "Podcast mode on" else "Podcast mode off") }
    excludeShuffle?.let { add(if (it) "Excluded from shuffle" else "Included in shuffle") }
}.joinToString(" · ")

internal fun ResumePosition.describe() =
    if (durationMs > 0) "${formatDuration(positionMs)} of ${formatDuration(durationMs)}" else formatDuration(positionMs)
