package com.lunaplayer.app.data

import android.util.JsonReader
import android.util.JsonWriter

/** An export can identify a song but can never grant access to a playback source. */
internal class BackupLinks(
    private val ids: Map<String, String> = emptyMap(),
    private val uris: Map<String, String> = emptyMap(),
    private val folders: Map<String, String> = emptyMap(),
    private val tracks: Map<String, Track> = emptyMap(),
    val missingIds: Set<String> = emptySet(),
    val missingUris: Set<String> = emptySet(),
    val missing: Int = 0,
) {
    val identity get() = ids.isEmpty() && uris.isEmpty() && folders.isEmpty() && missing == 0
    fun id(id: String) = ids[id] ?: id
    fun uri(uri: String) = uris[uri] ?: uri
    fun folder(folder: String) = folders[folder] ?: folder
    fun track(id: String): Track? = if (id in missingIds) null else tracks[id(id)]
}

internal class TrackReference(
    val id: String,
    private val name: String,
    private val folder: String,
    private val size: Long,
    private val duration: Long,
    val uri: String?,
) {
    val path get() = filePath(folder, name)

    // Tag or cover edits can change the file size without moving the recording.
    private fun fits(track: Track) = libraryFileName(track) == name &&
        (duration <= 0 || track.durationMs <= 0 || kotlin.math.abs(track.durationMs - duration) <= 1000) &&
        (size <= 0 || track.size <= 0 || size == track.size ||
            duration > 0 && track.durationMs > 0 && relativeFolder(track.folder) == relativeFolder(folder))

    companion object {
        const val MAX_REFERENCES = 500_000

        fun write(out: JsonWriter, track: Track, includeUri: Boolean) {
            require(track.id.length in 1..512 && libraryFileName(track).length <= 8192 &&
                track.folder.length <= 8192 && (!includeUri || track.uri.length <= 8192)) {
                "Song reference is too long."
            }
            out.beginObject().name("id").value(track.id)
                .name("name").value(libraryFileName(track)).name("folder").value(track.folder)
                .name("size").value(track.size.coerceAtLeast(0))
                .name("duration").value(track.durationMs.coerceAtLeast(0))
            if (includeUri) out.name("uri").value(track.uri)
            out.endObject()
        }

        fun read(input: JsonReader): List<TrackReference> {
            val ids = hashSetOf<String>()
            val uris = hashSetOf<String>()
            val refs = ArrayList<TrackReference>()
            input.beginArray()
            while (input.hasNext()) {
                require(refs.size < MAX_REFERENCES) { "Too many song references." }
                val item = readBackupObject(input, maxNodes = 7)
                fun text(key: String) = (item.get(key) as String).also { require(it.length <= 8192) }
                fun number(key: String) = (item.get(key) as Number).let {
                    require(it is Int || it is Long)
                    it.toLong().also { value -> require(value >= 0) }
                }
                val id = text("id")
                require(id.isNotBlank() && id.length <= 512 && !id.startsWith("external:") && ids.add(id))
                val uri = if (item.has("uri")) text("uri") else null
                if (uri != null) require(uris.add(uri) && (uri.startsWith("content://") || uri.startsWith("file:/")))
                require(item.length() == if (uri == null) 5 else 6)
                refs += TrackReference(id, text("name"), text("folder"), number("size"), number("duration"), uri)
            }
            input.endArray()
            return refs
        }

        /** Android may reuse MediaStore IDs. Prefer the original file, then a unique path or
         * filename match. Never start playback or attach a favorite to a known ID collision. */
        fun link(
            refs: List<TrackReference>, library: List<Track>, requiredIds: Sequence<String>,
            requiredUris: Sequence<String>, ruleFolders: Set<String>,
        ): BackupLinks {
            val missingIds = requiredIds.toHashSet()
            val missingUris = requiredUris.toHashSet()
            if (missingIds.isEmpty() && missingUris.isEmpty() && ruleFolders.isEmpty()) return BackupLinks()
            val tracks = library.asSequence().filter { it.isLocalAudio && !it.isPlaybackOnly }.associateBy { it.id }
            val ids = hashMapOf<String, String>()
            val uris = hashMapOf<String, String>()
            val folders = matchFolders(ruleFolders, tracks.values)
            val byName by lazy { tracks.values.groupBy(::libraryFileName) }
            var countedTwice = 0
            for (ref in refs) {
                if (ref.id !in missingIds && ref.uri !in missingUris) continue
                val original = tracks[ref.id]
                val match = if (original != null && ref.fits(original) && original.folder == ref.folder) original
                else {
                    val candidates = byName[ref.name].orEmpty().filter(ref::fits)
                    val relative = relativeFolder(ref.folder)
                    candidates.singleOrNull { relativeFolder(it.folder) == relative } ?: candidates.singleOrNull()
                }
                if (match == null) {
                    if (ref.id in missingIds && ref.uri in missingUris) countedTwice++
                    continue
                }
                missingIds.remove(ref.id)
                if (match.id != ref.id) ids[ref.id] = match.id
                if (ref.uri != null) {
                    missingUris.remove(ref.uri)
                    if (ref.uri != match.uri) uris[ref.uri] = match.uri
                }
            }
            return BackupLinks(ids, uris, folders, tracks, missingIds, missingUris,
                missingIds.size + missingUris.size - countedTwice)
        }

        // Rules can refer to a parent directory, even when no individual songs were exported.
        private fun matchFolders(rules: Set<String>, tracks: Collection<Track>): Map<String, String> {
            if (rules.isEmpty()) return emptyMap()
            val paths = hashSetOf<String>()
            for (track in tracks) {
                var path = normalizePlaybackFolder(track.folder)
                while (path.isNotEmpty() && paths.add(path)) path = path.substringBeforeLast('/', "")
            }
            fun relative(path: String) = relativeFolder("/$path").trimStart('/')
            val byPath = paths.groupBy(::relative)
            return buildMap {
                for (rule in rules) {
                    val key = normalizePlaybackFolder(rule)
                    if (key in paths) continue
                    byPath[relative(key)]?.singleOrNull()?.let { put(key, it) }
                }
            }
        }
    }
}
