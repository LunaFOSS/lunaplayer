package com.lunaplayer.app.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PickImportFileTest {
    @Test fun oneTimePickersRequestOpenableContentAndKeepFormatFilters() {
        val cover = PickImportFile.createIntent(ApplicationProvider.getApplicationContext(), ImportFile.Cover)
        assertEquals(Intent.ACTION_GET_CONTENT, cover.action)
        assertTrue(cover.hasCategory(Intent.CATEGORY_OPENABLE))
        assertEquals("image/*", cover.type)
        assertEquals(setOf("image/jpeg", "image/png"), cover.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.toSet())
        val settings = PickImportFile.createIntent(ApplicationProvider.getApplicationContext(), ImportFile.Settings)
        assertEquals("*/*", settings.type)
        assertEquals(setOf("application/json", "text/plain", "application/octet-stream"),
            settings.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.toSet())
    }

    @Test fun onlyAcceptsSuccessfulContentResults() {
        val source = Uri.parse("content://provider/cover.jpg")
        val result = Intent().setData(source).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertEquals(source, PickImportFile.parseResult(Activity.RESULT_OK, result))
        assertNull(PickImportFile.parseResult(Activity.RESULT_CANCELED, result))
        assertNull(PickImportFile.parseResult(Activity.RESULT_OK, Intent().setData(Uri.parse("file:///tmp/cover.jpg"))))
    }
}
