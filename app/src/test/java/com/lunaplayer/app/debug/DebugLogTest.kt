package com.lunaplayer.app.debug

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DebugLogTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun startupEventsWaitForPersistedRecordingPreference() = runBlocking {
        val directory = temporary.newFolder()
        val first = DebugLog(directory)
        first.setRecording(true)
        first.close()
        val executor = Executors.newSingleThreadExecutor()
        val dispatcher = executor.asCoroutineDispatcher()
        val gate = CountDownLatch(1)
        executor.submit { gate.await(5, TimeUnit.SECONDS) }
        val reopened = DebugLog(directory, dispatcher = dispatcher)
        try {
            reopened.log("App", "Early startup event")
            assertFalse(reopened.ready.value)
            gate.countDown()
            assertTrue(reopened.snapshot().contains("Early startup event"))
        } finally {
            gate.countDown()
            reopened.close()
            dispatcher.close()
        }
    }

    @Test fun disabledLogDoesNotCreateFilesAndRecordingSurvivesRestart() = runBlocking {
        val directory = File(temporary.root, "logs")
        var log = DebugLog(directory)
        log.log("Test", "must not appear")
        assertEquals("", log.snapshot())
        assertFalse(directory.exists())
        log.setRecording(true)
        log.log("Test", "recorded event")
        log.close()
        log = DebugLog(directory)
        val restored = log.snapshot()
        assertTrue(log.recording.value)
        assertTrue(restored.contains("recorded event"))
        assertFalse(restored.contains("must not appear"))
        log.setRecording(false)
        log.log("Test", "must not appear after stop")
        log.close()
        log = DebugLog(directory)
        assertFalse(log.snapshot().contains("must not appear after stop"))
        assertFalse(log.recording.value)
        log.close()
    }

    @Test fun rotationIsByteBoundedAndKeepsNewestUnicodeEntries() = runBlocking {
        val directory = temporary.newFolder()
        val log = DebugLog(directory, maxFileBytes = 1024, fileCount = 3)
        log.setRecording(true)
        repeat(30) { index ->
            log.log("Test", "entry-$index ${"🎵".repeat(300)}")
            log.snapshot() // Drain each entry so this test exercises rotation, not overload shedding.
        }
        val text = log.snapshot()
        assertTrue(text.contains("entry-29"))
        assertFalse(text.contains("entry-0 "))
        assertFalse(text.contains('\uFFFD'))
        val files = directory.listFiles()!!.filter { it.extension == "log" }
        assertTrue(files.size <= 3)
        assertTrue(files.all { it.length() <= 1024 })
        assertTrue(files.sumOf(File::length) <= 3072)
        log.close()
    }

    @Test fun clearRemovesHistoryWithoutStoppingRecordingOrResurrectingQueuedEntries() = runBlocking {
        val directory = temporary.newFolder()
        val log = DebugLog(directory)
        log.setRecording(true)
        repeat(30) { log.log("Test", "old entry $it") }
        log.clear()
        assertEquals("", log.snapshot())
        assertTrue(log.recording.value)
        log.log("Test", "new entry")
        val snapshot = log.snapshot()
        assertTrue(snapshot.contains("new entry"))
        assertFalse(snapshot.contains("old entry"))
        log.close()
        val reopened = DebugLog(directory)
        assertFalse(reopened.snapshot().contains("old entry"))
        assertTrue(reopened.recording.value)
        reopened.close()
    }

    @Test fun exceptionsKeepCodeLocationsWithoutProviderMessagesOrPaths() = runBlocking {
        val log = DebugLog(temporary.newFolder())
        log.setRecording(true)
        val failure = IllegalStateException("Private Artist /storage/emulated/private.mp3",
            SecurityException("content://secret-provider/private-song"))
        log.log("Playback", "Decode failed", failure)
        val snapshot = log.snapshot()
        assertTrue(snapshot.contains("java.lang.IllegalStateException"))
        assertTrue(snapshot.contains("java.lang.SecurityException"))
        assertTrue(snapshot.contains("DebugLogTest.exceptionsKeepCodeLocations"))
        assertFalse(snapshot.contains("Private Artist"))
        assertFalse(snapshot.contains("content://"))
        assertFalse(snapshot.contains("/storage/"))
        log.close()
    }

    @Test fun busyWriterDoesNotBlockPlaybackAndReportsDroppedEntries() = runBlocking {
        val executor = Executors.newSingleThreadExecutor()
        val dispatcher = executor.asCoroutineDispatcher()
        val log = DebugLog(temporary.newFolder(), pendingCapacity = 2, dispatcher = dispatcher)
        val occupied = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            log.setRecording(true)
            executor.submit { occupied.countDown(); release.await(5, TimeUnit.SECONDS) }
            assertTrue(occupied.await(2, TimeUnit.SECONDS))
            val started = System.nanoTime()
            repeat(10_000) { log.log("Playback", "Event $it") }
            assertTrue("The caller must never wait for the log writer", System.nanoTime() - started < TimeUnit.SECONDS.toNanos(1))
            release.countDown()
            val snapshot = log.snapshot()
            assertTrue(snapshot.contains("events omitted while the log writer was busy"))
            assertFalse(snapshot.contains("Event 9999"))
        } finally {
            release.countDown()
            log.close()
            dispatcher.close()
        }
    }
}
