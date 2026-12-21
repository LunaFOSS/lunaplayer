package com.lunaplayer.app.ui

import android.app.Activity
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContract

internal enum class ImportFile(val type: String, vararg val formats: String) {
    Cover("image/*", "image/jpeg", "image/png"),
    Settings("*/*", "application/json", "text/plain", "application/octet-stream"),
}

// These files are read once. Library tracks still need OpenMultipleDocuments for durable access.
internal object PickImportFile : ActivityResultContract<ImportFile, Uri?>() {
    override fun createIntent(context: Context, input: ImportFile) =
        Intent(Intent.ACTION_GET_CONTENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(input.type)
            .putExtra(Intent.EXTRA_MIME_TYPES, input.formats)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
        intent?.data?.takeIf { resultCode == Activity.RESULT_OK && it.scheme == ContentResolver.SCHEME_CONTENT }
}
