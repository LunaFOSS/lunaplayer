package com.lunaplayer.app

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.provider.Settings
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.data.LibraryStore
import com.lunaplayer.app.playback.PlaybackService
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppearanceSearchRuntimeTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val model get() = ViewModelProvider(compose.activity)[LunaViewModel::class.java]
    private lateinit var originalSettings: AppSettings
    private val fixture = object : ExternalResource() {
        override fun before() {
            checkRequestedBuild()
            originalSettings = LibraryStore(context).settings
            resetTestLibrary()
            LibraryStore(context).apply {
                settings = AppSettings()
                saveImportedTracks(AudioFixtures.tracks(context))
            }
        }
        override fun after() {
            context.stopService(Intent(context, PlaybackService::class.java))
            instrumentation.waitForIdleSync()
            LibraryStore(context).settings = originalSettings
        }
    }
    @get:Rule val rules: TestRule = RuleChain.outerRule(fixture).around(compose)

    @Test fun appearanceSearchOpensReadyToTypeAndKeepsRecoveryAndNavigationReachable() {
        compose.waitUntil(15_000) { model.library.value.settingsLoaded && model.library.value.ready }
        val automation = instrumentation.uiAutomation
        val originalFlags = automation.serviceInfo.flags
        val originalOrientation = compose.activity.requestedOrientation
        val originalHardwareIme = Settings.Secure.getString(context.contentResolver, "show_ime_with_hard_keyboard")
        automation.adoptShellPermissionIdentity(Manifest.permission.WRITE_SECURE_SETTINGS)
        try {
            Settings.Secure.putString(context.contentResolver, "show_ime_with_hard_keyboard", "1")
            automation.dropShellPermissionIdentity()
            automation.serviceInfo = automation.serviceInfo.apply {
                flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
            fun keyboardVisible() = automation.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            fun readyToType() {
                compose.waitUntil(5_000) { keyboardVisible() }
                compose.onNodeWithTag("Appearance search").assertIsFocused().assertIsDisplayed()
            }
            fun finishTyping() {
                compose.onNodeWithTag("Appearance search").performImeAction()
                compose.waitUntil(5_000) { !keyboardVisible() }
                compose.onNodeWithTag("Appearance search").assertIsNotFocused()
                compose.onNodeWithTag("Appearance search results").assertIsFocused()
            }
            compose.onNode(hasContentDescription("Settings", substring = false) and hasClickAction()).performClick()
            compose.onNodeWithText("Appearance", substring = false).performScrollTo().performClick()
            await(hasContentDescription("Search appearance settings"))
            compose.onNodeWithContentDescription("Search appearance settings").performTouchInput { click(center) }
            readyToType()
            // Inject real keys because performTextInput can focus the editor on its own.
            instrumentation.sendStringSync("opacity")
            compose.onNodeWithTag("Appearance search").assertTextContains("opacity")
            finishTyping()

            compose.onNodeWithContentDescription("Clear appearance search").performTouchInput { click(center) }
            readyToType()
            instrumentation.sendStringSync("missing-setting")
            compose.onNodeWithTag("Appearance search").assertTextContains("missing-setting")
            compose.onNodeWithText("No matching settings").assertIsDisplayed()
            compose.onNodeWithContentDescription("Clear appearance search").performTouchInput { click(center) }
            readyToType()
            compose.onNodeWithContentDescription("Close appearance search").performTouchInput { click(center) }
            compose.onNodeWithTag("Appearance search").assertDoesNotExist()
            compose.waitUntil(5_000) { !keyboardVisible() }

            compose.onNodeWithContentDescription("Search appearance settings").performTouchInput { click(center) }
            readyToType()
            instrumentation.sendStringSync("opacity")
            compose.activityRule.scenario.recreate()
            await(hasTestTag("Appearance search"))
            readyToType()
            compose.onNodeWithTag("Appearance search").assertTextContains("opacity")
            finishTyping()

            compose.runOnUiThread { compose.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            compose.waitUntil(15_000) {
                compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
                    compose.onAllNodesWithTag("Appearance search").fetchSemanticsNodes().isNotEmpty()
            }
            readyToType()
            compose.onNodeWithTag("Appearance search").assertTextContains("opacity")
            finishTyping()
            compose.onNodeWithTag("Close appearance search").assertIsDisplayed()
            compose.onNodeWithTag("Appearance search results").performScrollToNode(hasText("Quick actions", substring = false))
            compose.onNode(hasText("Quick actions", substring = false) and hasAnyAncestor(isDialog())).assertIsDisplayed()
            compose.onNode(hasText("Quick actions", substring = false) and hasAnyAncestor(isDialog())).performClick()
            compose.onNodeWithTag("Appearance search").assertDoesNotExist()
            await(hasText("Quick action placement", substring = false))
            compose.onNodeWithText("Quick action placement", substring = false).assertIsDisplayed()

            compose.onNodeWithContentDescription("Search appearance settings").performTouchInput { click(center) }
            readyToType()
            compose.onNodeWithTag("Close appearance search").performClick()
            compose.onNodeWithTag("Appearance search").assertDoesNotExist()
            compose.waitUntil(5_000) { !keyboardVisible() }
            assertTrue(model.player.state.value.queueSource.isEmpty())
            android.util.Log.i("LunaRuntimeAcceptance", "Appearance search: one physical magnifier tap focused dialog editor/opened IME; injected keys accepted without field tap; Search hid IME; Clear refocused; empty X closed; query survived recreation/landscape; result and explicit Close remained reachable; destination opened correct setting group without playback mutation")
        } finally {
            compose.runOnUiThread { compose.activity.requestedOrientation = originalOrientation }
            automation.adoptShellPermissionIdentity(Manifest.permission.WRITE_SECURE_SETTINGS)
            Settings.Secure.putString(context.contentResolver, "show_ime_with_hard_keyboard", originalHardwareIme)
            automation.serviceInfo = automation.serviceInfo.apply { flags = originalFlags }
            automation.dropShellPermissionIdentity()
        }
    }

    private fun await(matcher: SemanticsMatcher) {
        compose.waitUntil(10_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }
}
