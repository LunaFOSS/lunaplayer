package com.lunaplayer.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.lunaplayer.app.data.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h850dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class ArtworkBrightnessTest {
    @get:Rule val compose = createComposeRule()

    @Test fun blurredArtworkCanBrightenAndDimWithoutChangingItsSource() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cover = File.createTempFile("brightness-test-", ".png", context.cacheDir)
        Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.rgb(40, 60, 80)) }
            .let { bitmap -> cover.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle() }
        val original = cover.readBytes()
        val repository = LibraryRepository(context)
        val track = Track("brightness-${cover.name}", "content://test/brightness", "Brightness", artworkUri = Uri.fromFile(cover).toString())
        var brightness by mutableFloatStateOf(1f)
        try {
            compose.setContent {
                val appearance = AppearancePreferences(background = "blurred", backgroundBrightness = brightness, backgroundBlur = 12)
                LunaTheme(AppSettings(appearance = appearance)) {
                    Box(Modifier.size(180.dp).testTag("brightness-background")) {
                        ArtworkPlayerTheme(track, repository, enabled = true, animated = false, appearance = appearance) {
                            Box(Modifier.fillMaxSize())
                        }
                    }
                }
            }
            fun artworkPixel(): Color {
                val pixels = compose.onNodeWithTag("brightness-background").captureToImage().toPixelMap()
                return pixels[pixels.width / 2, pixels.height / 2]
            }
            // The thumbnail is cached before the worker finishes blurring it. Wait for
            // its blue tint to reach the screen and replace the neutral backdrop.
            compose.waitUntil(10_000) {
                val pixel = artworkPixel()
                pixel.blue > pixel.red
            }
            val source = requireNotNull(repository.cachedThumbnail(track, 256, true))
            val normal = artworkPixel().luminance()
            compose.runOnIdle { brightness = 2f }
            val bright = artworkPixel().luminance()
            compose.runOnIdle { brightness = .5f }
            val dim = artworkPixel().luminance()
            assertTrue("Brightening the blurred background ($normal to $bright)", bright > normal * 1.5f)
            assertTrue("Dimming the blurred background ($normal to $dim)", dim < normal)
            assertArrayEquals("Source artwork is never rewritten", original, cover.readBytes())
            assertSame("Exposure changes reuse the decoded thumbnail", source, repository.cachedThumbnail(track, 256, true))
        } finally { cover.delete() }
    }
}
