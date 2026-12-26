package com.lunaplayer.app

import android.content.Context
import android.net.Uri
import com.lunaplayer.app.data.BackupDocument
import com.lunaplayer.app.data.BackupMatchesChanged
import com.lunaplayer.app.data.BackupResolutions
import com.lunaplayer.app.data.BackupReview
import com.lunaplayer.app.data.BackupSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class TransferState(
    val review: BackupReview? = null,
    val resolutions: BackupResolutions = emptyMap(),
    val busy: Boolean = false,
    val message: String? = null,
    val error: String? = null,
)

/** Keep the document in the activity's ViewModel across rotation and picker visits.
 * Only small selection IDs belong in Android saved state. */
internal class SettingsTransfers(
    private val app: Context,
    private val scope: CoroutineScope,
    private val snapshot: suspend () -> BackupSnapshot,
    private val apply: suspend (BackupDocument, Set<String>, BackupResolutions) -> Unit,
) {
    private val mutable = MutableStateFlow(TransferState())
    val state = mutable.asStateFlow()
    private var incoming: BackupDocument? = null
    private var outgoing: BackupSnapshot? = null

    private var discardOnCompletion = false

    fun leave() {
        if (mutable.value.busy) discardOnCompletion = true else close()
    }

    fun close() {
        discardOnCompletion = false
        incoming = null
        outgoing = null
        mutable.value = TransferState()
    }

    private fun transfer(failure: String, block: suspend () -> Unit) {
        if (mutable.value.busy) return
        mutable.value = mutable.value.copy(busy = true, error = null, message = null)
        scope.launch {
            try {
                block()
            } catch (_: TimeoutCancellationException) {
                mutable.value = mutable.value.copy(error = "The player took too long to respond. Please try again.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val reason = (e as? IllegalArgumentException)?.message?.take(240)?.takeIf { it.isNotBlank() && it != "Failed requirement." }
                mutable.value = mutable.value.copy(error = reason ?: failure)
            } finally {
                if (discardOnCompletion) close() else mutable.value = mutable.value.copy(busy = false)
            }
        }
    }

    fun prepareExport() = transfer("Could not load your settings.") {
        val captured = snapshot()
        outgoing = captured
        mutable.value = TransferState(review = BackupReview(captured.rows))
    }

    fun export(uri: Uri, selected: Set<String>) = transfer("Could not write settings. Check the destination and try again.") {
        val captured = outgoing ?: snapshot()
        withContext(Dispatchers.IO) {
            val version = app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()
            checkNotNull(app.contentResolver.openOutputStream(uri, "wt")).use { captured.write(it, selected, version) }
        }
        outgoing = null
        mutable.value = TransferState(message = "Settings exported")
    }

    fun read(uri: Uri) = transfer("Could not read settings. Check the file and try again.") {
        val file = withContext(Dispatchers.IO) {
            checkNotNull(app.contentResolver.openInputStream(uri)).use(BackupDocument::read)
        }
        val current = snapshot()
        val preview = withContext(Dispatchers.Default) { file.review(current) }
        incoming = file
        mutable.value = TransferState(review = preview)
    }

    // Keep potentially thousands of decisions with the document, outside saved instance state.
    fun resolve(choices: BackupResolutions) {
        val state = mutable.value
        if (!state.busy && incoming != null) mutable.value = state.copy(resolutions = choices, error = null)
    }

    fun restore(selected: Set<String>) = transfer("Import could not finish. Review the settings before trying again.") {
        val review = checkNotNull(mutable.value.review)
        require(selected.isNotEmpty() && review.rows.map { it.id }.containsAll(selected))
        val file = checkNotNull(incoming)
        val choices = mutable.value.resolutions
        withContext(Dispatchers.Default) {
            require(review.conflicts.none { it.key.section in selected && it.key !in choices }) {
                "Review the remaining conflicts or deselect the affected sections."
            }
        }
        try {
            apply(file, selected, choices)
        } catch (changed: BackupMatchesChanged) {
            val current = snapshot()
            mutable.value = withContext(Dispatchers.Default) {
                val refreshed = file.review(current)
                val valid = refreshed.conflicts.mapTo(hashSetOf()) { it.key }
                mutable.value.copy(review = refreshed, resolutions = choices.filterKeys { it in valid })
            }
            throw changed
        }
        incoming = null
        mutable.value = TransferState(message = "Settings applied")
    }
}
