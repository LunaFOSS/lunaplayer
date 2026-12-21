package com.lunaplayer.app

import android.accessibilityservice.AccessibilityServiceInfo
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Uses one uniquely named profile; preserves other saved profiles and restores starting settings. */
@RunWith(AndroidJUnit4::class)
class AppearanceProfilesRuntimeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val model get() = ViewModelProvider(compose.activity)[LunaViewModel::class.java]

    @Test fun savedAppearanceCanBePreviewedAppliedBySectionRenamedAndReopened() {
        checkRequestedBuild()
        compose.waitUntil(15_000) { model.library.value.settingsLoaded }
        val original = model.library.value.settings
        val profileStore = AppearanceProfileStore(File(context.filesDir, "appearance-profiles.json"))
        val name = "Runtime appearance ${System.nanoTime()}"
        val renamed = "$name renamed"
        try {
            val saved = AppSettings(theme = "dark", minimumDurationSeconds = original.minimumDurationSeconds,
                appearance = AppearancePreferences(background = "blurred", backgroundBrightness = 1.7f, accent = "mint",
                    navigation = NavigationAppearance(miniPlayerLayout = "comfortable", miniPlayerControlsPlacement = "below")))
            compose.runOnUiThread { model.settings(saved) }
            compose.onNode(hasContentDescription("Settings", substring = false) and hasClickAction()).performClick()
            compose.onNodeWithText("Appearance", substring = false).performClick()
            compose.onNodeWithText("Presets").performClick()
            compose.onNodeWithText("My appearance profiles").performClick()
            await(hasText("Save current") and isEnabled())
            compose.onNodeWithText("Save current").performClick()
            compose.onNode(hasSetTextAction()).performTextInput(name)
            compose.onNodeWithText("Save", substring = false).performClick()
            await(hasText(name, substring = false))
            val current = saved.copy(appearance = saved.appearance.copy(accent = "rose", background = "solid", backgroundBrightness = .8f,
                navigation = saved.appearance.navigation.copy(miniPlayerLayout = "compact")))
            compose.runOnUiThread { model.settings(current) }
            compose.onNodeWithText(name, substring = false).performClick()
            for (section in listOf("Player", "Navigation", "Library presentation", "Interface")) {
                compose.onNodeWithTag("Appearance profile sections").performScrollToNode(sectionCheckbox(section))
                compose.onNode(sectionCheckbox(section)).performClick()
            }
            compose.onNodeWithText("Preview mini player").performClick()
            await(hasText("Mini player preview", substring = false))
            compose.onNode(hasContentDescription("Back", substring = false) and hasAnyAncestor(
                isDialog() and hasAnyDescendant(hasText("Mini player preview", substring = false)))).performClick()
            assertEquals(current, model.library.value.settings)
            compose.onNodeWithText("Apply selected sections").performClick()
            compose.waitUntil(10_000) { LibraryStore(context).settings.appearance.background == "blurred" }
            assertEquals("rose", model.library.value.settings.appearance.accent)
            assertEquals("comfortable", model.library.value.settings.appearance.navigation.miniPlayerLayout)
            assertEquals(1.7f, model.library.value.settings.appearance.backgroundBrightness)
            compose.activityRule.scenario.recreate()
            await(hasText(name, substring = false))
            compose.onNodeWithContentDescription("Options for $name").performClick()
            compose.onNodeWithText("Rename", substring = false).performClick()
            compose.onNode(hasSetTextAction()).performTextReplacement(renamed)
            compose.onNodeWithText("Rename", substring = false).performClick()
            await(hasText(renamed, substring = false))
            assertTrue(runBlocking { profileStore.load() }.any { it.name == renamed })
            compose.onNodeWithContentDescription("Options for $renamed").performClick()
            compose.onNodeWithText("Delete saved profile").performClick()
            compose.onNodeWithText("Delete", substring = false).performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText(renamed, substring = false).fetchSemanticsNodes().isEmpty() }
            assertFalse(runBlocking { profileStore.load() }.any { it.name == renamed })
            android.util.Log.i("LunaRuntimeAcceptance", "appearance profiles: save, scoped review, mini preview without mutation, background+mini apply preserving accent, activity recreation, rename and scoped deletion passed")
        } finally {
            runBlocking { profileStore.load().filter { it.name == name || it.name == renamed }.forEach { profileStore.delete(it.id) } }
            compose.runOnUiThread { model.settings(original) }
            compose.waitUntil(10_000) { LibraryStore(context).settings == original }
        }
    }
    @Test fun documentsPickerExportsSelectedSectionsAndImportWaitsForExplicitApply() {
        checkRequestedBuild()
        compose.waitUntil(15_000) { model.library.value.settingsLoaded }
        val original = model.library.value.settings
        val profileStore = AppearanceProfileStore(File(context.filesDir, "appearance-profiles.json"))
        val stamp = System.nanoTime()
        val name = "Runtime export $stamp"
        val filename = "luna-profile-runtime-$stamp.json"
        val path = "/sdcard/Download/$filename"
        try {
            val saved = AppSettings(appearance = AppearancePreferences(background = "blurred", backgroundBrightness = 1.8f, accent = "mint"))
            compose.runOnUiThread { model.settings(saved) }
            compose.onNode(hasContentDescription("Settings", substring = false) and hasClickAction()).performClick()
            compose.onNodeWithText("Appearance", substring = false).performClick()
            compose.onNodeWithText("Presets").performClick()
            compose.onNodeWithText("My appearance profiles").performClick()
            await(hasText("Save current") and isEnabled())
            compose.onNodeWithText("Save current").performClick()
            compose.onNode(hasSetTextAction()).performTextInput(name)
            compose.onNodeWithText("Save", substring = false).performClick()
            await(hasText(name, substring = false))
            compose.onNodeWithContentDescription("Options for $name").performClick()
            compose.onNodeWithText("Export", substring = false).performClick()
            for (section in AppearanceProfileSection.entries.filter { it != AppearanceProfileSection.BACKGROUND }) {
                compose.onNode(sectionCheckbox(section.label)).performScrollTo().performClick()
            }
            compose.onNodeWithText("Choose file").performClick()
            nativeAwait { it.className?.toString() == "android.widget.EditText" }
            openDownloads()
            val input = nativeAwait { it.className?.toString() == "android.widget.EditText" }
            assertTrue(input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, filename)
            }))
            nativeClick("Save") { it.text?.toString().equals("Save", ignoreCase = true) && it.isEnabled }
            await(hasText("Appearance profile exported.", substring = false))
            val exported = AppearanceProfileCodec.decode(shell("cat $path"))
            assertEquals(name, exported.name)
            assertEquals(setOf(AppearanceProfileSection.BACKGROUND), exported.sections)
            val target = saved.copy(appearance = saved.appearance.copy(background = "solid", backgroundBrightness = .7f, accent = "rose"))
            compose.runOnUiThread { model.settings(target) }
            compose.onNodeWithText("Import", substring = false).performClick()
            nativeAwait { it.packageName?.toString()?.contains("documentsui") == true }
            openDownloads()
            nativeClick(filename) { it.text?.toString() == filename }
            await(hasText("Review imported appearance", substring = false))
            assertEquals(target, model.library.value.settings)
            compose.onNode(sectionCheckbox("Background")).assertIsOn()
            compose.onNode(sectionCheckbox("Interface")).assertDoesNotExist()
            // SystemUI animates icon tint independently of Compose after DocumentsUI exits.
            // Verify the rendered result within a bounded interval, not at an arbitrary frame.
            val tintStart = SystemClock.elapsedRealtime()
            val statusHeight = context.resources.getIdentifier("status_bar_height", "dimen", "android")
                .takeIf { it != 0 }?.let(context.resources::getDimensionPixelSize) ?: 64
            var readable = false
            var readableSince = 0L
            do {
                val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                try {
                    var brightPixels = 0
                    for (y in 0 until statusHeight.coerceAtMost(screenshot.height)) for (x in 0 until screenshot.width) {
                        val pixel = screenshot.getPixel(x, y)
                        if (android.graphics.Color.red(pixel) > 200 && android.graphics.Color.green(pixel) > 200 &&
                            android.graphics.Color.blue(pixel) > 200) brightPixels++
                    }
                    val now = SystemClock.elapsedRealtime()
                    if (brightPixels > 50) {
                        if (readableSince == 0L) readableSince = now
                        readable = now - readableSince >= 400
                    } else readableSince = 0L
                } finally { screenshot.recycle() }
                if (!readable) SystemClock.sleep(50)
            } while (!readable && SystemClock.elapsedRealtime() - tintStart < 2_000)
            assertTrue("Status icons stay readable on the dark import screen after DocumentsUI", readable)
            android.util.Log.i("LunaRuntimeAcceptance", "profile import status icons readable after ${SystemClock.elapsedRealtime() - tintStart}ms")
            compose.onNodeWithText("Apply selected sections").performClick()
            compose.waitUntil(10_000) { LibraryStore(context).settings.appearance.backgroundBrightness == 1.8f }
            assertEquals("blurred", model.library.value.settings.appearance.background)
            assertEquals("rose", model.library.value.settings.appearance.accent)
            assertEquals(1, runBlocking { profileStore.load() }.count { it.name == name })
            android.util.Log.i("LunaRuntimeAcceptance", "appearance profile document roundtrip: real Android CreateDocument/GetContent, background-only JSON validated, imported review did not mutate preferences, explicit apply retained unrelated accent")
        } finally {
            // Filename is a generated ASCII fixture identifier, never a user-selected path.
            shell("rm -f $path")
            runBlocking { profileStore.load().filter { it.name == name }.forEach { profileStore.delete(it.id) } }
            compose.runOnUiThread { model.settings(original) }
            compose.waitUntil(10_000) { LibraryStore(context).settings == original }
        }
    }

    private fun sectionCheckbox(label: String) = hasText(label, substring = false) and isToggleable() and hasAnyAncestor(isDialog())

    private fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand(command)).bufferedReader().use { it.readText() }

    private fun openDownloads() {
        val automation = instrumentation.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS }
        nativeClick("Show roots") {
            it.contentDescription?.toString() in listOf("Show roots", "Open navigation drawer", "Show navigation drawer")
        }
        nativeClick("Downloads root") { it.text?.toString() == "Downloads" && isRootEntry(it) }
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (nativeFind(automation.rootInActiveWindow) { it.text?.toString() == "Downloads" && isRootEntry(it) } == null) return
            SystemClock.sleep(50)
        }
        throw AssertionError("The document picker roots drawer did not close after selecting Downloads")
    }

    private fun isRootEntry(node: AccessibilityNodeInfo): Boolean {
        var parent = node.parent
        var rootList = false
        while (parent != null) {
            val id = parent.viewIdResourceName?.substringAfter(":id/").orEmpty()
            if (parent.className?.toString()?.contains("Toolbar") == true || id.contains("toolbar") || id.contains("breadcrumb")) return false
            if (id in setOf("roots_list", "roots_layout", "roots_container") ||
                parent.className?.toString() == "android.widget.ListView") rootList = true
            parent = parent.parent
        }
        return rootList || clickableAncestor(node) != null
    }

    private fun nativeAwait(match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        do {
            nativeFind(instrumentation.uiAutomation.rootInActiveWindow, match)?.let { return it }
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < deadline)
        throw AssertionError("No matching document picker node; package=${instrumentation.uiAutomation.rootInActiveWindow?.packageName}")
    }
    private fun nativeFind(node: AccessibilityNodeInfo?, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isVisibleToUser && match(node)) return node
        for (index in 0 until node.childCount) nativeFind(node.getChild(index), match)?.let { return it }
        return null
    }
    private fun nativeClick(label: String, match: (AccessibilityNodeInfo) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        do {
            // DocumentsUI replaces its roots and breadcrumbs during drawer transitions.
            // Resolve a fresh matching row each time; never click a cached outgoing node.
            val node = nativeFind(instrumentation.uiAutomation.rootInActiveWindow) {
                match(it) && clickableAncestor(it) != null
            }
            if (node != null && clickableAncestor(node)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < deadline)
        throw AssertionError("Document picker control did not accept click: $label")
    }

    private fun clickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        while (current != null && (!current.isClickable || !current.isEnabled || !current.isVisibleToUser)) current = current.parent
        return current
    }

    private fun await(matcher: SemanticsMatcher) {
        compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(matcher).assertIsDisplayed()
    }
}
