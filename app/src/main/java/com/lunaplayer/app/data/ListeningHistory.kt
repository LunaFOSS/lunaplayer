package com.lunaplayer.app.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import com.lunaplayer.app.debug.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/** Kept outside the catalog: listening never causes a catalog rewrite or reindex. */
data class TrackListeningStats(val playCount: Long = 0, val listenedMs: Long = 0, val lastPlayedAt: Long = 0)

class ListeningHistory private constructor(context: Context) {
    private val dispatcher = Executors.newSingleThreadExecutor { task ->
        Thread(task, "LunaListeningHistory").apply { priority = Thread.MIN_PRIORITY }
    }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val database = HistoryDatabase(context.applicationContext)
    private val changes = MutableStateFlow(0L)
    val revision = changes.asStateFlow()

    /** Called by the playback looper; all SQLite work is serialized on our storage worker. */
    fun record(id: String, listenedMs: Long, plays: Long, playedAt: Long) {
        if (listenedMs <= 0 && plays <= 0) return
        scope.launch {
            runCatching {
                val db = database.writableDatabase
                db.beginTransaction()
                try {
                    db.execSQL("INSERT OR IGNORE INTO listening VALUES(?, 0, 0, 0)", arrayOf(id))
                    db.execSQL("UPDATE listening SET plays = plays + ?, listened_ms = listened_ms + ?, last_played = MAX(last_played, ?) WHERE track_id = ?",
                        arrayOf<Any>(plays, listenedMs, playedAt, id))
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
                changes.value++
            }.onFailure { DebugLog.event("History", "Could not save listening history", it) }
        }
    }

    suspend fun snapshot(): Map<String, TrackListeningStats> = withContext(dispatcher) {
        buildMap {
            database.readableDatabase.rawQuery("SELECT track_id, plays, listened_ms, last_played FROM listening", null).use { cursor ->
                while (cursor.moveToNext()) put(cursor.getString(0), TrackListeningStats(cursor.getLong(1), cursor.getLong(2), cursor.getLong(3)))
            }
        }
    }

    /** A repeated import must neither count a listen twice nor erase newer activity. */
    internal suspend fun merge(stats: Map<String, TrackListeningStats>) = withContext(dispatcher) {
        if (stats.isEmpty()) return@withContext
        database.writableDatabase.transaction {
            compileStatement("INSERT OR IGNORE INTO listening VALUES(?, ?, ?, ?)").use { insert ->
                for ((id, item) in stats) {
                    insert.bindString(1, id)
                    insert.bindLong(2, item.playCount)
                    insert.bindLong(3, item.listenedMs)
                    insert.bindLong(4, item.lastPlayedAt)
                    if (insert.executeInsert() == -1L) {
                        execSQL("UPDATE listening SET plays = MAX(plays, ?), listened_ms = MAX(listened_ms, ?), " +
                            "last_played = MAX(last_played, ?) WHERE track_id = ?",
                            arrayOf<Any>(item.playCount, item.listenedMs, item.lastPlayedAt, id))
                    }
                }
            }
        }
        changes.value++
    }

    fun observe(id: String) = revision.map {
        withContext(dispatcher) {
            database.readableDatabase.rawQuery("SELECT plays, listened_ms, last_played FROM listening WHERE track_id = ?", arrayOf(id)).use {
                if (it.moveToFirst()) TrackListeningStats(it.getLong(0), it.getLong(1), it.getLong(2)) else TrackListeningStats()
            }
        }
    }.distinctUntilChanged()

    // The serial dispatcher runs this after all previously queued writes.
    suspend fun awaitWrites() = withContext(dispatcher) { Unit }

    private class HistoryDatabase(context: Context) : SQLiteOpenHelper(context, "listening-history.db", null, 2) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE listening(track_id TEXT PRIMARY KEY NOT NULL, plays INTEGER NOT NULL, listened_ms INTEGER NOT NULL, last_played INTEGER NOT NULL)")
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    companion object {
        @Volatile private var instance: ListeningHistory? = null
        fun get(context: Context): ListeningHistory = instance ?: synchronized(this) {
            instance ?: ListeningHistory(context).also { instance = it }
        }
    }
}

internal const val SMART_MOST_PLAYED = "smart:most-played"
internal const val SMART_RECENTLY_PLAYED = "smart:recently-played"
internal const val SMART_NEVER_PLAYED = "smart:never-played"
internal fun isListeningList(id: String) = id in setOf(SMART_MOST_PLAYED, SMART_RECENTLY_PLAYED, SMART_NEVER_PLAYED)

/** Build on a worker, using catalog order as the stable tie breaker. */
fun listeningLists(catalog: LibraryIndex, stats: Map<String, TrackListeningStats>): List<LibraryGroup> {
    val played = ArrayList<Track>()
    val never = ArrayList<Track>()
    catalog.tracks.forEach { if ((stats[it.id]?.playCount ?: 0) > 0) played.add(it) else never.add(it) }
    fun group(id: String, name: String, tracks: List<Track>) =
        LibraryGroup(id, name, "${tracks.size} tracks", tracks, tracks.sumOf(Track::durationMs))
    return listOf(
        group(SMART_MOST_PLAYED, "Most played", played.sortedByDescending { stats[it.id]?.playCount ?: 0 }),
        group(SMART_RECENTLY_PLAYED, "Recently played", played.sortedByDescending { stats[it.id]?.lastPlayedAt ?: 0 }),
        group(SMART_NEVER_PLAYED, "Never played", never),
    )
}
