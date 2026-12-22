package com.lunaplayer.app.playback

import android.util.JsonReader
import android.util.JsonWriter
import com.lunaplayer.app.data.Track
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.StringWriter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlaybackBackupTest {
    private fun read(text: String) = JsonReader(text.reader()).use(PlaybackBackup::read)

    @Test fun omittedSourceDoesNotDonateItsLoopOrPositionToAnotherTrack() {
        val first = Track("first", "content://media/1", "First")
        val last = Track("last", "content://media/2", "Last")
        val external = Track("external:temp", "content://private/1", "Temporary")
        val queue = QueueBackup(listOf(first, external, last), null, intArrayOf(2), 1, 7_000, false, 0, 500, 1_500)
        val local = queue.resolve { it }
        assertEquals(listOf(first, last), local.source)
        assertEquals(1, local.index)
        assertArrayEquals(intArrayOf(1), local.explicitNext)
        assertEquals(0L, local.positionMs)
        assertNull(local.loopStart)
        assertNull(local.loopEnd)
    }

    @Test fun largeQueueDoesNotUseTheSmallSettingsArrayLimitOrLeakUnselectedControls() {
        val ids = List(30_000) { "media:$it" }
        val tracks = ids.joinToString(",") { "\"" + it + "\"" }
        val backup = read("""{"transport":{"volume":0.5,"pitch":1,"speed":1,"sleepFinishingTrack":false},
            "queue":{"tracks":[$tracks],"index":29498,"positionMs":8527,"repeat":0,"shuffle":false,"next":[]}}""")
        val text = StringWriter().apply { JsonWriter(this).use { backup.write(it, setOf("queue")) } }.toString()
        val copy = read(text)
        assertEquals(ids, copy.queueIds)
        assertTrue(copy.matches(backup, "queue"))
        assertEquals("queue", copy.summaries.single().id)
    }

    @Test fun invalidQueuePositionsDuplicateEntriesAndUnboundedControlsAreRejected() {
        fun queue(order: String) = """{"queue":{"tracks":["a","b"],"index":0,"positionMs":100,
            "next":[],"repeat":0,"shuffle":true,"order":[$order]}}"""
        listOf(queue("0,0"), queue("0,2"), queue("-1"), queue("4294967296"),
            queue("1,0").replace("\"b\"", "\"external:temporary\""),
            """{"presets":[],"presets":[]}""",
            """{"transport":{"volume":100,"speed":1,"pitch":1,"sleepFinishingTrack":false}}"""
        ).forEach { text -> assertThrows(IllegalArgumentException::class.java) { read(text) } }
    }
}
