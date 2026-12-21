package com.lunaplayer.app.data

import android.database.sqlite.SQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ScanSelectionTest {
    @Test fun generatedMediaStoreSelectionIncludesSubfoldersAndExcludesOnlyExactPathPrefixes() {
        SQLiteDatabase.create(null).use { database ->
            database.execSQL("CREATE TABLE audio (_id INTEGER, relative_path TEXT, _data TEXT)")
            listOf("Music_100%/", "Music_100%/Album/", "Music_100%/Voice/", "Music_100%/Voices/", "Musicx100x/", "Music_100%extra/").forEachIndexed { index, folder ->
                database.execSQL("INSERT INTO audio VALUES (?, ?, ?)", arrayOf<Any>(index, folder, "/storage/emulated/0/${folder}song.mp3"))
            }
            val rules = ScanRules(includedFolders = listOf("Music_100%"), excludedFolders = listOf("Music_100%/Voice")).compile()
            for (modern in listOf(true, false)) {
                val (selection, arguments) = rules.sqlSelection(modern)
                val result = mutableListOf<Int>()
                database.query("audio", arrayOf("_id"), selection, arguments, null, null, "_id").use { cursor ->
                    while (cursor.moveToNext()) result += cursor.getInt(0)
                }
                assertEquals(listOf(0, 1, 3), result)
            }
        }
    }
}
