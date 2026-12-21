package com.lunaplayer.app

import android.content.IntentSender
import android.net.Uri
import com.lunaplayer.app.data.*
import com.lunaplayer.app.playback.PlayerConnection
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

internal sealed interface DeletionPermission {
    data class System(val sender: IntentSender, val deletesOnApproval: Boolean) : DeletionPermission
    data object Document : DeletionPermission
    data object Storage : DeletionPermission
}
internal data class DeletionPrompt(val id: String = UUID.randomUUID().toString(), val permission: DeletionPermission, val launched: Boolean = false)
internal data class TrackDeletionUi(val track: Track, val busy: Boolean = false, val prompt: DeletionPrompt? = null)
internal data class DeletionPermissionResult(val allowed: Boolean, val uri: Uri? = null, val flags: Int = 0)

/** The confirmation never mutates a file. The source lease spans provider consent, mutation,
 * verification and catalog cleanup. Rotation retains this coordinator in the activity VM. */
internal class TrackDeletionCoordinator(
    private val scope: CoroutineScope,
    private val repository: TrackDeletionRepository,
    private val player: PlayerConnection,
    private val complete: suspend (DeleteTarget, String) -> Unit,
    private val message: (String) -> Unit,
) {
    private val mutable = MutableStateFlow<TrackDeletionUi?>(null)
    val state = mutable.asStateFlow()
    private var permissionResult: CompletableDeferred<DeletionPermissionResult>? = null
    private var running = false
    private var unresolvedPending = false

    fun request(track: Track) {
        if (track.isPlaybackOnly) message("Manage this file in the app that opened it.")
        else if (unresolvedPending) message("An earlier deletion is still waiting for Android or its provider. Finish that operation before deleting another file.")
        else if (!running) mutable.value = TrackDeletionUi(track)
    }
    fun cancel() { if (!running) mutable.value = null }
    fun promptLaunched(id: String) {
        val current = mutable.value ?: return
        val prompt = current.prompt?.takeIf { it.id == id } ?: return
        mutable.value = current.copy(prompt = prompt.copy(launched = true))
    }
    fun permissionResult(result: DeletionPermissionResult) {
        val waiting = permissionResult
        if (waiting != null) waiting.complete(result)
        else scope.launch {
            // ActivityResultRegistry can restore Android's pending result into a fresh VM.
            // Wait for initial reconciliation, then record that the system dialog has ended.
            while (running) delay(20)
            recoverPending(systemResultReceived = true)
        }
    }
    fun launchFailed(message: String) {
        this.message(message)
        permissionResult?.complete(DeletionPermissionResult(false))
    }

    fun confirm() {
        val track = mutable.value?.takeIf { !it.busy }?.track ?: return
        if (running) return
        running = true
        mutable.value = TrackDeletionUi(track, busy = true)
        scope.launch {
            var target: DeleteTarget? = null
            var token: String? = null
            var awaitingExternalResult = false
            var failure: String? = null
            var canceled = false
            try {
                val selected = repository.prepare(track).also { target = it }
                token = player.prepareForDeletion(track)
                repository.remember(selected, requireNotNull(token))
                unresolvedPending = true
                var step = withContext(NonCancellable) { repository.delete(selected) }
                var rounds = 0
                while (step != DeleteStep.Deleted) {
                    check(++rounds <= 2) { "The provider did not grant deletion access. Nothing was removed from the library." }
                    val permission = when (val current = step) {
                        is DeleteStep.Consent -> DeletionPermission.System(current.sender, current.deletesOnApproval)
                        DeleteStep.DocumentGrant -> DeletionPermission.Document
                        DeleteStep.StoragePermission -> DeletionPermission.Storage
                        DeleteStep.Deleted -> error("Already deleted")
                    }
                    if (permission is DeletionPermission.System && permission.deletesOnApproval)
                        repository.remember(selected, requireNotNull(token), awaitingSystemResult = true)
                    val result = CompletableDeferred<DeletionPermissionResult>().also { permissionResult = it }
                    mutable.value = TrackDeletionUi(track, busy = true, prompt = DeletionPrompt(permission = permission))
                    awaitingExternalResult = true
                    val granted = result.await()
                    awaitingExternalResult = false
                    repository.remember(selected, requireNotNull(token), awaitingSystemResult = false)
                    permissionResult = null
                    mutable.value = TrackDeletionUi(track, busy = true)
                    if (!granted.allowed) { canceled = true; break }
                    step = withContext(NonCancellable) {
                        if (permission is DeletionPermission.System && permission.deletesOnApproval) {
                            check(repository.verifySystemDeletion(selected)) { "Android did not confirm that the file was deleted. The library entry was kept." }
                            DeleteStep.Deleted
                        } else {
                            if (permission == DeletionPermission.Document)
                                repository.retainDocumentGrant(selected, requireNotNull(granted.uri), granted.flags)
                            repository.delete(selected, permissionRetried = true)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                canceled = true
                throw cancelled
            } catch (error: Exception) {
                failure = error.message ?: "The audio file could not be deleted."
            } finally {
                val selected = target
                val guard = token
                // If the activity is destroyed while Android owns a live consent request,
                // keep the lease and journal. A later activity reconciles its actual result.
                // Never reopen a source while Android may still be deleting it.
                if (!awaitingExternalResult || mutable.value?.prompt?.launched != true) {
                    withContext(NonCancellable) {
                        if (selected != null && guard != null) {
                            when (repository.probe(selected)) {
                                SourcePresence.ABSENT -> {
                                    try {
                                        complete(selected, guard)
                                        repository.forget(); unresolvedPending = false
                                        failure = null
                                        message("Deleted from device: ${track.title}")
                                    } catch (error: Exception) {
                                        // The source has gone; do not call this a failed deletion.
                                        message("File deleted. Library cleanup is incomplete; reopen Luna Player to finish. ${error.message.orEmpty()}")
                                    }
                                }
                                SourcePresence.PRESENT -> {
                                    runCatching { player.completeDeletion(guard, emptySet()) }
                                        .onFailure { failure = "The file was kept, but playback could not be restored. Reopen Luna Player. ${it.message.orEmpty()}" }
                                    if (failure?.contains("could not be restored") != true) { repository.forget(); unresolvedPending = false }
                                    if (canceled && failure == null) message("Deletion canceled. The file was kept.")
                                }
                                SourcePresence.UNKNOWN -> {
                                    // Preserve catalog and durable reconciliation record. Do not
                                    // claim success based on an inaccessible or unavailable provider.
                                    failure = "The provider is unavailable, so deletion could not be verified. The library entry was kept and playback remains paused. Reopen Luna Player when the provider is available."
                                }
                            }
                        }
                        failure?.let(message)
                    }
                }
                running = false
                mutable.value = null
                permissionResult = null
            }
        }
    }

    /** Startup only inspects an interrupted operation; it never reissues a deletion request. */
    suspend fun recoverPending(systemResultReceived: Boolean = false) {
        if (running) return
        // Own the operation before the first suspension, including guard reattachment.
        running = true
        try {
            val pending = repository.pending() ?: return
            unresolvedPending = true
            if (pending.awaitingSystemResult && !systemResultReceived) {
                player.prepareForDeletion(pending.target.track, pending.guardToken)
                message("A file deletion is awaiting Android’s result. Playback stays protected until Android’s dialog finishes.")
                return
            }
            if (pending.awaitingSystemResult) repository.remember(pending.target, pending.guardToken, awaitingSystemResult = false)
            when (repository.probe(pending.target)) {
                SourcePresence.ABSENT -> {
                    // Reattach the journal-owned lease without ever reopening the old queue.
                    val token = player.prepareForDeletion(pending.target.track, pending.guardToken)
                    complete(pending.target, token)
                    repository.forget(); unresolvedPending = false
                    message("Finished library cleanup for a file deleted from device.")
                }
                SourcePresence.PRESENT -> {
                    player.completeDeletion(pending.guardToken, emptySet())
                    repository.forget(); unresolvedPending = false
                }
                SourcePresence.UNKNOWN -> {
                    player.prepareForDeletion(pending.target.track, pending.guardToken)
                    message("An interrupted deletion is waiting for its document provider. Playback stays paused; no further files were deleted.")
                }
            }
        } catch (failure: Exception) {
            message("Could not finish checking an interrupted deletion. ${failure.message.orEmpty()}")
        } finally { running = false }
    }
}
