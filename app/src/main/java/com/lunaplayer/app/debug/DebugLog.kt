package com.lunaplayer.app.debug

import android.content.Context
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

/** Opt-in diagnostics. The caller only enqueues bounded events; one IO worker owns all files.
 * Messages must contain fixed labels/counts, never media metadata, paths or user-entered text.
 * Throwable messages are deliberately omitted because Android providers put URIs in them. */
class DebugLog(
    private val directory: File,
    private val about: String = "Luna Player",
    private val maxFileBytes: Int = 128 * 1024,
    private val fileCount: Int = 4,
    pendingCapacity: Int = 256,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private sealed interface Command {
        data class Entry(val level: String, val tag: String, val text: String, val error: Throwable?) : Command
        data class Recording(val enabled: Boolean, val result: CompletableDeferred<Unit>) : Command
        data class Read(val result: CompletableDeferred<String>) : Command
        data class Clear(val result: CompletableDeferred<Unit>) : Command
    }
    private val commands = Channel<Command>(pendingCapacity)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val dropped = AtomicInteger()
    private val marker = File(directory, "recording")
    private val mutableRecording = MutableStateFlow(false)
    val recording = mutableRecording.asStateFlow()
    private val mutableReady = MutableStateFlow(false)
    val ready = mutableReady.asStateFlow()
    private val mutableChanges = MutableStateFlow(0L)
    val changes = mutableChanges.asStateFlow()
    private val mutableProblem = MutableStateFlow<String?>(null)
    val problem = mutableProblem.asStateFlow()
    private fun file(index: Int) = File(directory, "luna-$index.log")

    init { require(maxFileBytes >= 512 && fileCount in 1..8 && pendingCapacity > 0) }

    private val worker = scope.launch {
        mutableRecording.value = marker.isFile
        mutableReady.value = true
        if (recording.value) safely { append("I", "App", "Session started · $about") }
        for (command in commands) {
            try {
                when (command) {
                    is Command.Entry -> if (recording.value) {
                        val missed = dropped.getAndSet(0)
                        if (missed > 0) append("W", "Log", "$missed events omitted while the log writer was busy")
                        append(command.level, command.tag, command.text, command.error)
                    }
                    is Command.Recording -> {
                        if (command.enabled != recording.value) {
                            if (command.enabled) {
                                check(directory.isDirectory || directory.mkdirs())
                                check(marker.createNewFile() || marker.isFile)
                                dropped.set(0)
                                mutableRecording.value = true
                                append("I", "Log", "Recording started · $about")
                            } else {
                                // Commit the preference first; disk-full errors must not prevent stopping.
                                check(!marker.exists() || marker.delete())
                                mutableRecording.value = false
                                safely { append("I", "Log", "Recording stopped") }
                            }
                        }
                        mutableProblem.value = null
                        command.result.complete(Unit)
                    }
                    is Command.Read -> command.result.complete(buildString {
                        for (index in fileCount - 1 downTo 0) {
                            val file = file(index)
                            if (file.isFile) append(file.readText())
                        }
                    })
                    is Command.Clear -> {
                        for (index in 0 until fileCount) {
                            val file = file(index)
                            check(!file.exists() || file.delete())
                        }
                        dropped.set(0)
                        mutableChanges.value++
                        mutableProblem.value = null
                        command.result.complete(Unit)
                    }
                }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                mutableProblem.value = "Local log storage is unavailable. Check free space and try again."
                when (command) {
                    is Command.Recording -> command.result.completeExceptionally(failure)
                    is Command.Read -> command.result.completeExceptionally(failure)
                    is Command.Clear -> command.result.completeExceptionally(failure)
                    is Command.Entry -> Unit
                }
            }
        }
    }

    fun log(tag: String, text: String, error: Throwable? = null) {
        // Startup events wait behind preference loading; recording may already be persisted on.
        if (ready.value && !recording.value) return
        // Cap message retention even when the writer cannot keep up. Stack formatting is on IO.
        if (commands.trySend(Command.Entry(if (error == null) "I" else "E", tag.take(32), text.take(1024), error)).isFailure) {
            dropped.incrementAndGet()
        }
    }

    suspend fun setRecording(enabled: Boolean) {
        val result = CompletableDeferred<Unit>()
        commands.send(Command.Recording(enabled, result))
        result.await()
    }

    suspend fun snapshot(): String {
        val result = CompletableDeferred<String>()
        commands.send(Command.Read(result))
        return result.await()
    }

    suspend fun clear() {
        val result = CompletableDeferred<Unit>()
        commands.send(Command.Clear(result))
        result.await()
    }

    suspend fun close() { commands.close(); worker.join(); scope.cancel() }

    private fun safely(block: () -> Unit) {
        try { block() } catch (_: Exception) { mutableProblem.value = "Local log storage is unavailable. Check free space and try again." }
    }

    private fun append(level: String, tag: String, message: String, error: Throwable? = null) {
        val text = buildString {
            append(Instant.now()).append(' ').append(level).append(' ').append(tag).append(": ")
            append(message.replace('\n', ' ').replace('\r', ' '))
            if (error != null) {
                // Class and code locations diagnose failures without leaking provider messages.
                generateSequence(error) { it.cause?.takeUnless { cause -> cause === it } }.take(6).forEach { failure ->
                    append("\n  ").append(failure.javaClass.name)
                    failure.stackTrace.take(16).forEach { frame ->
                        append("\n    at ").append(frame.className).append('.').append(frame.methodName)
                            .append(':').append(frame.lineNumber)
                    }
                }
            }
            append('\n')
        }
        val limit = minOf(8 * 1024, maxFileBytes)
        var bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size > limit) {
            var end = limit - 4
            while (end > 0 && (bytes[end].toInt() and 0xc0) == 0x80) end--
            bytes = bytes.copyOf(end) + "…\n".toByteArray(Charsets.UTF_8)
        }
        check(directory.isDirectory || directory.mkdirs())
        if (file(0).length() + bytes.size > maxFileBytes) {
            val oldest = file(fileCount - 1)
            check(!oldest.exists() || oldest.delete())
            for (index in fileCount - 2 downTo 0) {
                val source = file(index)
                check(!source.exists() || source.renameTo(file(index + 1)))
            }
        }
        file(0).appendBytes(bytes)
        mutableChanges.value++
    }

    companion object {
        @Volatile private var installed: DebugLog? = null

        @Synchronized fun get(context: Context): DebugLog = installed ?: install(context)

        @Synchronized fun install(context: Context): DebugLog {
            installed?.let { return it }
            val app = context.applicationContext
            val info = app.packageManager.getPackageInfo(app.packageName, 0)
            val version = "Luna Player ${info.versionName} (${PackageInfoCompat.getLongVersionCode(info)}) · " +
                "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}"
            return DebugLog(File(app.filesDir, "diagnostics"), version).also { log ->
                installed = log
                val previous = Thread.getDefaultUncaughtExceptionHandler()
                Thread.setDefaultUncaughtExceptionHandler { thread, failure ->
                    if (log.recording.value) {
                        // Only the fatal path waits; normal playback never waits for logging.
                        runCatching { runBlocking { withTimeout(1500) {
                            log.commands.send(Command.Entry("E", "Crash", "Uncaught exception", failure))
                            log.snapshot()
                        } } }
                    }
                    previous?.uncaughtException(thread, failure)
                }
            }
        }

        fun event(tag: String, message: String, error: Throwable? = null) { installed?.log(tag, message, error) }
    }
}
