package com.lunaplayer.app.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import com.lunaplayer.app.debug.DebugLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/** Explicit track overrides win over the nearest folder. A folder includes its descendants. */
enum class PlaybackRuleScope { Track, Folder }
enum class PlaybackRuleFeature { Podcast, ExcludeShuffle }
data class PlaybackRule(val scope: PlaybackRuleScope, val key: String, val label: String,
    val podcast: Boolean? = null, val excludeShuffle: Boolean? = null) {
    fun value(feature: PlaybackRuleFeature) = if (feature == PlaybackRuleFeature.Podcast) podcast else excludeShuffle

    // Importing one override must not clear an independent choice for the other feature.
    internal fun mergedOver(local: PlaybackRule?): PlaybackRule = if (local == null) this else
        copy(podcast = podcast ?: local.podcast, excludeShuffle = excludeShuffle ?: local.excludeShuffle)
}
data class ResumePosition(val uri: String, val title: String, val folder: String, val positionMs: Long, val durationMs: Long)
data class PlaybackRulesState(
    val rules: Map<String, PlaybackRule> = emptyMap(),
    val positions: Map<String, ResumePosition> = emptyMap(),
    val rulesRevision: Long = 0,
    val ready: Boolean = false,
    val error: String? = null,
) {
    private val hasPodcastRules = rules.values.any { it.podcast != null }
    private val hasShuffleRules = rules.values.any { it.excludeShuffle != null }
    private fun hasRules(feature: PlaybackRuleFeature) = if (feature == PlaybackRuleFeature.Podcast) hasPodcastRules else hasShuffleRules
    fun rule(scope: PlaybackRuleScope, key: String) = rules[ruleId(scope, key)]
    fun enabled(track: Track, feature: PlaybackRuleFeature): Boolean {
        if (!hasRules(feature)) return false
        rule(PlaybackRuleScope.Track, track.uri)?.value(feature)?.let { return it }
        return folderEnabled(track.folder, feature)
    }
    fun folderEnabled(folder: String, feature: PlaybackRuleFeature): Boolean {
        if (!hasRules(feature) || folder.isBlank()) return false
        var path = normalizePlaybackFolder(folder)
        while (path.isNotBlank()) {
            rule(PlaybackRuleScope.Folder, path)?.value(feature)?.let { return it }
            val parent = path.substringBeforeLast('/', "")
            if (parent == path) break
            path = parent
        }
        return false
    }
    fun resumePosition(track: Track): Long = if (enabled(track, PlaybackRuleFeature.Podcast))
        positions[track.uri]?.positionMs?.coerceIn(0L, (track.durationMs - 1).takeIf { it > 0 } ?: Long.MAX_VALUE) ?: 0L else 0L
}
fun normalizePlaybackFolder(folder: String): String = folder.replace('\\', '/').split('/')
    .filter { it.isNotEmpty() && it != "." }.joinToString("/")
internal fun ruleId(scope: PlaybackRuleScope, key: String) = scope.name + ":" +
    if (scope == PlaybackRuleScope.Folder) normalizePlaybackFolder(key) else key

/** SQLite writes and snapshot publication run on one worker, never the UI or audio thread. */
class PlaybackRulesStore private constructor(context: Context) {
    private val executor = Executors.newSingleThreadExecutor { task -> Thread(task, "LunaPlaybackRules").apply { priority = Thread.MIN_PRIORITY } }
    private val database = Database(context.applicationContext)
    private val loaded = CountDownLatch(1)
    private val resetSequence = AtomicLong()
    private val allReset = AtomicLong()
    private val trackResets = ConcurrentHashMap<String, Long>()
    private val folderResets = ConcurrentHashMap<String, Long>()
    val resetRevision: Long get() = resetSequence.get()
    private val mutable = MutableStateFlow(PlaybackRulesState())
    val state = mutable.asStateFlow()
    private val listeners = CopyOnWriteArrayList<(Change) -> Unit>()
    sealed interface Change {
        data object Rules : Change
        data class Reset(val uris: Set<String>?, val revision: Long, val folder: String? = null,
            val restored: Boolean = false) : Change
    }
    init { executor.execute {
        runCatching {
            val db = database.readableDatabase
            val rules = buildMap {
                db.rawQuery("SELECT scope, target, label, podcast, exclude_shuffle FROM rules", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        val scope = runCatching { PlaybackRuleScope.valueOf(cursor.getString(0)) }.getOrNull() ?: continue
                        val rule = PlaybackRule(scope, cursor.getString(1), cursor.getString(2),
                            if (cursor.isNull(3)) null else cursor.getInt(3) != 0,
                            if (cursor.isNull(4)) null else cursor.getInt(4) != 0)
                        put(ruleId(scope, rule.key), rule)
                    }
                }
            }
            val positions = buildMap {
                db.rawQuery("SELECT uri, title, folder, position_ms, duration_ms FROM positions", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        val item = ResumePosition(cursor.getString(0), cursor.getString(1), cursor.getString(2), cursor.getLong(3), cursor.getLong(4))
                        put(item.uri, item)
                    }
                }
            }
            mutable.value = PlaybackRulesState(rules, positions, ready = true)
        }.onFailure {
            DebugLog.event("Playback", "Could not load playback rules", it)
            mutable.value = PlaybackRulesState(ready = true, error = "Could not load playback rules")
        }
        loaded.countDown()
    } }
    /** Blocks until disk reads finish. Never call from the main looper. */
    fun awaitReady() { loaded.await() }
    fun addListener(listener: (Change) -> Unit) { listeners.add(listener) }
    fun removeListener(listener: (Change) -> Unit) { listeners.remove(listener) }
    fun setRule(scope: PlaybackRuleScope, key: String, label: String, feature: PlaybackRuleFeature, value: Boolean?) = work {
        val target = if (scope == PlaybackRuleScope.Folder) normalizePlaybackFolder(key) else key
        require(target.isNotBlank())
        val id = ruleId(scope, target)
        val previous = mutable.value.rules[id] ?: PlaybackRule(scope, target, label)
        val next = if (feature == PlaybackRuleFeature.Podcast) previous.copy(podcast = value, label = label) else previous.copy(excludeShuffle = value, label = label)
        val rules = mutable.value.rules.toMutableMap()
        if (next.podcast == null && next.excludeShuffle == null) {
            database.writableDatabase.delete("rules", "scope=? AND target=?", arrayOf(scope.name, target)); rules.remove(id)
        } else {
            database.writableDatabase.writeRule(next)
            rules[id] = next
        }
        mutable.value = mutable.value.copy(rules = rules, rulesRevision = mutable.value.rulesRevision + 1)
        listeners.forEach { it(Change.Rules) }
    }
    fun clearRules(feature: PlaybackRuleFeature) = work {
        val column = if (feature == PlaybackRuleFeature.Podcast) "podcast" else "exclude_shuffle"
        database.writableDatabase.execSQL("UPDATE rules SET $column=NULL")
        database.writableDatabase.execSQL("DELETE FROM rules WHERE podcast IS NULL AND exclude_shuffle IS NULL")
        val rules = mutable.value.rules.mapValues { (_, rule) -> if (feature == PlaybackRuleFeature.Podcast) rule.copy(podcast = null) else rule.copy(excludeShuffle = null) }
            .filterValues { it.podcast != null || it.excludeShuffle != null }
        mutable.value = mutable.value.copy(rules = rules, rulesRevision = mutable.value.rulesRevision + 1)
        listeners.forEach { it(Change.Rules) }
    }
    fun checkpoint(track: Track, positionMs: Long, completed: Boolean = false, revision: Long = resetRevision) = work {
        if (revision < minimumResetRevision(track)) return@work
        if (!mutable.value.enabled(track, PlaybackRuleFeature.Podcast)) return@work
        val position = positionMs.coerceAtLeast(0)
        val previous = mutable.value.positions[track.uri]
        if (completed || position == 0L) {
            if (previous != null) {
                database.writableDatabase.delete("positions", "uri=?", arrayOf(track.uri))
                mutable.value = mutable.value.copy(positions = mutable.value.positions - track.uri)
            }
        } else if (previous?.positionMs != position || previous.title != track.title) {
            val next = ResumePosition(track.uri, track.title, normalizePlaybackFolder(track.folder), position, track.durationMs)
            database.writableDatabase.writePosition(next)
            mutable.value = mutable.value.copy(positions = mutable.value.positions + (track.uri to next))
        }
    }

    private fun SQLiteDatabase.writeRule(rule: PlaybackRule) {
        execSQL("INSERT OR REPLACE INTO rules VALUES(?, ?, ?, ?, ?)", arrayOf<Any?>(
            rule.scope.name, rule.key, rule.label, rule.podcast?.let { if (it) 1 else 0 },
            rule.excludeShuffle?.let { if (it) 1 else 0 }))
    }

    private fun SQLiteDatabase.writePosition(item: ResumePosition) {
        execSQL("INSERT OR REPLACE INTO positions VALUES(?, ?, ?, ?, ?)", arrayOf<Any>(
            item.uri, item.title, item.folder, item.positionMs, item.durationMs))
    }

    /** Called on an IO worker. Reserve the generation when enqueuing, in the same order as
     * resets. Only a committed restore can invalidate checkpoints from the active player. */
    internal fun merge(rules: Map<String, PlaybackRule>, positions: Map<String, ResumePosition>) {
        if (rules.isEmpty() && positions.isEmpty()) return
        val result = synchronized(this) {
            val revision = if (positions.isEmpty()) null else resetSequence.incrementAndGet()
            executor.submit {
                val previous = mutable.value
                val merged = rules.mapValues { (key, rule) -> rule.mergedOver(previous.rules[key]) }
                database.writableDatabase.transaction {
                    for (rule in merged.values) writeRule(rule)
                    for (position in positions.values) writePosition(position)
                }
                if (revision != null) {
                    for (uri in positions.keys) trackResets.merge(uri, revision) { old, new -> maxOf(old, new) }
                }
                mutable.value = previous.copy(
                    rules = if (rules.isEmpty()) previous.rules else previous.rules + merged,
                    positions = if (positions.isEmpty()) previous.positions else previous.positions + positions,
                    rulesRevision = if (rules.isEmpty()) previous.rulesRevision else previous.rulesRevision + 1,
                )
                if (rules.isNotEmpty()) listeners.forEach { it(Change.Rules) }
                if (revision != null) listeners.forEach { it(Change.Reset(positions.keys, revision, restored = true)) }
            }
        }
        result.get()
    }

    /** A reset also seeks an active matching podcast to its beginning. */
    @Synchronized fun resetPositions(uris: Set<String>? = null) {
        val revision = resetSequence.incrementAndGet()
        if (uris == null) { allReset.set(revision); trackResets.clear(); folderResets.clear() }
        else uris.forEach { trackResets[it] = revision }
        work { resetPositionsNow(uris, revision) }
    }
    private fun resetPositionsNow(uris: Set<String>?, revision: Long, folder: String? = null) {
        if (uris == null) database.writableDatabase.delete("positions", null, null)
        else {
            val db = database.writableDatabase
            db.beginTransaction()
            try { uris.forEach { db.delete("positions", "uri=?", arrayOf(it)) }; db.setTransactionSuccessful() }
            finally { db.endTransaction() }
        }
        mutable.value = mutable.value.copy(positions = if (uris == null) emptyMap() else mutable.value.positions - uris)
        listeners.forEach { it(Change.Reset(uris, revision, folder)) }
    }
    @Synchronized fun resetFolder(folder: String) {
        val normalized = normalizePlaybackFolder(folder)
        val revision = resetSequence.incrementAndGet()
        folderResets[normalized] = revision
        work { resetPositionsNow(mutable.value.positions.values.filter { it.folder == normalized || it.folder.startsWith("$normalized/") }.mapTo(hashSetOf()) { it.uri }, revision, normalized) }
    }
    private fun minimumResetRevision(track: Track): Long {
        var revision = maxOf(allReset.get(), trackResets[track.uri] ?: 0)
        if (folderResets.isEmpty()) return revision
        var folder = normalizePlaybackFolder(track.folder)
        while (folder.isNotBlank()) {
            revision = maxOf(revision, folderResets[folder] ?: 0)
            folder = folder.substringBeforeLast('/', "")
        }
        return revision
    }
    fun clearError() = work { mutable.value = mutable.value.copy(error = null) }
    private fun work(action: () -> Unit) { executor.execute { runCatching(action).onFailure {
        DebugLog.event("Playback", "Could not save playback rules", it)
        mutable.value = mutable.value.copy(error = "Could not save playback rules: ${it.message ?: "storage unavailable"}")
    } } }
    fun awaitWrites() { executor.submit {}.get() }
    internal fun closeForTest() { executor.submit { database.close() }.get(); executor.shutdown() }
    private class Database(context: Context) : SQLiteOpenHelper(context, "playback-rules.db", null, 2) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE rules(scope TEXT NOT NULL, target TEXT NOT NULL, label TEXT NOT NULL, podcast INTEGER, exclude_shuffle INTEGER, PRIMARY KEY(scope,target))")
            db.execSQL("CREATE TABLE positions(uri TEXT PRIMARY KEY NOT NULL, title TEXT NOT NULL, folder TEXT NOT NULL, position_ms INTEGER NOT NULL, duration_ms INTEGER NOT NULL)")
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }
    companion object {
        @Volatile private var instance: PlaybackRulesStore? = null
        fun get(context: Context): PlaybackRulesStore = instance ?: synchronized(this) { instance ?: PlaybackRulesStore(context).also { instance = it } }
        internal fun openForTest(context: Context) = PlaybackRulesStore(context)
    }
}
