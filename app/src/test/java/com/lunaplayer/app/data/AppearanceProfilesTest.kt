package com.lunaplayer.app.data

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppearanceProfilesTest {
    @get:Rule val temporary = TemporaryFolder()
    private val all = AppearanceProfileSection.entries.toSet()
    private val customized = AppSettings(theme = "light", waveformSeekbar = true, playerGestures = false,
        artworkBackground = true, animateArtworkBackground = false,
        appearance = AppearancePreferences(accent = "mint", font = "serif", background = "blurred", backgroundBrightness = 1.6f,
            player = PlayerAppearance(actionsPlacement = "corners", actions = listOf("favorite", "sound"), artworkScale = .82f),
            landscapePlayer = PlayerAppearance(metadata = "none", transportModes = false, actionsPlacement = "transport-bottom",
                actions = listOf("queue", "sound", "menu"), actionsOpacity = .65f),
            navigation = NavigationAppearance(style = "bar", showLabels = false, miniPlayerLayout = "comfortable",
                miniPlayerControls = listOf("previous", "play", "next", "favorite"), libraryCategories = listOf("Artists", "Tracks"))),
        libraryViews = mapOf("Albums" to "compact", "Tracks" to "grid"),
        libraryPresentation = mapOf("Tracks" to LibraryPresentation(showArtwork = false, showAlbum = false,
            showFormat = false, showTrackNumber = true, sort = "album", descending = true, tapAction = LibraryTapAction.ENQUEUE,
            titleSource = LibraryTitleSource.FILE_NAME, metadataFields = listOf(LibraryMetadataField.YEAR, LibraryMetadataField.ALBUM_ARTIST,
                LibraryMetadataField.DISC_TRACK), titlesOnly = true, showDuration = false)))

    @Test fun portableRoundTripAppliesVisualsAndPreservesBehaviorAndUnselectedScopes() {
        val profile = AppearanceProfileCodec.decode(AppearanceProfileCodec.encode(AppearanceProfileCodec.capture("My setup", customized)))
        val current = AppSettings(minimumDurationSeconds = 37, sort = "duration", descending = true, keepScreenOn = true,
            libraryPresentation = mapOf("Tracks" to LibraryPresentation(sort = "added", descending = false, tapAction = LibraryTapAction.PLAY_STAY)))
        val playerOnly = AppearanceProfileCodec.apply(profile, current, setOf(AppearanceProfileSection.PLAYER))
        assertEquals(customized.appearance.player, playerOnly.appearance.player)
        assertEquals(customized.appearance.landscapePlayer, playerOnly.appearance.landscapePlayer)
        assertEquals("Selecting Player leaves every library visual and playback choice untouched", current.libraryPresentation, playerOnly.libraryPresentation)
        assertTrue(playerOnly.waveformSeekbar)
        assertFalse(playerOnly.playerGestures)
        assertEquals(current.appearance.navigation, playerOnly.appearance.navigation)
        assertEquals(current.theme, playerOnly.theme)
        assertEquals(current.libraryViews, playerOnly.libraryViews)
        val applied = AppearanceProfileCodec.apply(profile, current, all)
        assertEquals(customized.appearance, applied.appearance)
        assertEquals(customized.theme, applied.theme)
        customized.libraryViews.forEach { (key, value) -> assertEquals(value, applied.libraryView(key)) }
        assertEquals(false, applied.libraryPresentationFor("Tracks").showAlbum)
        assertEquals(customized.libraryPresentationFor("Tracks").metadataFields, applied.libraryPresentationFor("Tracks").metadataFields)
        assertEquals(LibraryTitleSource.FILE_NAME, applied.libraryPresentationFor("Tracks").titleSource)
        assertTrue(applied.libraryPresentationFor("Tracks").titlesOnly)
        assertEquals(false, applied.libraryPresentationFor("Tracks").showDuration)
        assertEquals("added", applied.libraryPresentationFor("Tracks").sort)
        assertEquals(false, applied.libraryPresentationFor("Tracks").descending)
        assertEquals(LibraryTapAction.PLAY_STAY, applied.libraryPresentationFor("Tracks").tapAction)
        assertEquals(37, applied.minimumDurationSeconds)
        assertEquals("duration", applied.sort)
        assertTrue(applied.descending)
        assertTrue(applied.keepScreenOn)
        assertEquals(current.scanRules, applied.scanRules)
    }

    @Test fun interfaceProfileKeepsTheSystemChoiceAcrossDevices() {
        val sections = setOf(AppearanceProfileSection.INTERFACE)
        val source = AppSettings(theme = "dark", appearance = AppearancePreferences(accent = "system"))
        val profile = AppearanceProfileCodec.capture("Follow Android", source)
        val imported = AppearanceProfileCodec.decode(AppearanceProfileCodec.encode(profile, sections))
        val result = AppearanceProfileCodec.apply(imported, customized, sections)
        assertEquals("system", result.appearance.accent)
        assertEquals("dark", result.theme)
    }

    @Test fun navigationMiniPlayerAndLibraryAreIndependentDespiteSharedStorage() {
        val profile = AppearanceProfileCodec.capture("Separate sections", customized)
        val current = AppSettings()
        val mini = AppearanceProfileCodec.apply(profile, current, setOf(AppearanceProfileSection.MINI_PLAYER))
        assertEquals("comfortable", mini.appearance.navigation.miniPlayerLayout)
        assertEquals("floating", mini.appearance.navigation.style)
        assertEquals(libraryCategoryIds, mini.appearance.navigation.libraryCategories)
        val nav = AppearanceProfileCodec.apply(profile, current, setOf(AppearanceProfileSection.NAVIGATION))
        assertEquals("bar", nav.appearance.navigation.style)
        assertEquals("compact", nav.appearance.navigation.miniPlayerLayout)
        assertEquals(libraryCategoryIds, nav.appearance.navigation.libraryCategories)
        val library = AppearanceProfileCodec.apply(profile, current, setOf(AppearanceProfileSection.LIBRARY))
        assertEquals(listOf("Artists", "Tracks"), library.appearance.navigation.libraryCategories)
        assertEquals("floating", library.appearance.navigation.style)
        assertEquals("compact", library.appearance.navigation.miniPlayerLayout)
    }

    @Test fun selectiveExportLeavesUnspecifiedBackgroundSettingsAlone() {
        val profile = AppearanceProfileCodec.capture("Background", customized)
        val json = JSONObject(AppearanceProfileCodec.encode(profile, setOf(AppearanceProfileSection.BACKGROUND)))
        json.getJSONObject("sections").getJSONObject("background").remove("backgroundBrightness")
        val partial = AppearanceProfileCodec.decode(json.toString())
        assertEquals(setOf(AppearanceProfileSection.BACKGROUND), partial.sections)
        val target = AppSettings(theme = "light", appearance = AppearancePreferences(backgroundBrightness = 1.9f))
        val applied = AppearanceProfileCodec.apply(partial, target, all)
        assertEquals(1.9f, applied.appearance.backgroundBrightness)
        assertEquals("blurred", applied.appearance.background)
        assertEquals("light", applied.theme)
        assertEquals(target.appearance.player, applied.appearance.player)
    }

    @Test fun partialProfilesPreserveUnspecifiedLandscapeAndOrderedMetadata() {
        val json = JSONObject(AppearanceProfileCodec.encode(AppearanceProfileCodec.capture("Partial layouts", customized)))
        val sections = json.getJSONObject("sections")
        sections.getJSONObject("player").apply { remove("landscapeIndependent"); remove("landscapeAppearance") }
        val presentations = sections.getJSONObject("library").getJSONObject("presentation")
        presentations.keys().forEach { key -> presentations.getJSONObject(key).apply {
            remove("titleSource"); remove("metadataFields"); remove("titlesOnly"); remove("showDuration")
        } }
        val partial = AppearanceProfileCodec.decode(json.toString())
        val receiving = AppSettings(appearance = AppearancePreferences(
            landscapePlayer = PlayerAppearance(metadata = "artist", actions = listOf("favorite", "menu"), artworkScale = .7f)),
            libraryPresentation = mapOf("Tracks" to LibraryPresentation(titleSource = LibraryTitleSource.TAG_TITLE,
                metadataFields = listOf(LibraryMetadataField.FOLDER, LibraryMetadataField.GENRE, LibraryMetadataField.ALBUM),
                titlesOnly = false, showDuration = true, sort = "duration", descending = true, tapAction = LibraryTapAction.PLAY_STAY)))
        val restored = AppearanceProfileCodec.apply(partial, receiving, all)
        assertEquals(customized.appearance.player, restored.appearance.player)
        assertEquals(receiving.appearance.landscapePlayer, restored.appearance.landscapePlayer)
        val list = restored.libraryPresentationFor("Tracks")
        assertEquals(receiving.libraryPresentationFor("Tracks").metadataFields, list.metadataFields)
        assertEquals(LibraryTitleSource.TAG_TITLE, list.titleSource)
        assertFalse(list.titlesOnly)
        assertEquals(true, list.showDuration)
        assertEquals("duration", list.sort)
        assertEquals(true, list.descending)
        assertEquals(LibraryTapAction.PLAY_STAY, list.tapAction)
        assertFalse(list.showArtwork)
    }

    @Test fun sharedLayoutClearsLandscapeOverrideAndLibraryResetRestoresDefaults() {
        val portrait = PlayerAppearance(metadata = "artist", artworkScale = .77f)
        val shared = AppSettings(appearance = AppearancePreferences(player = portrait))
        val profile = AppearanceProfileCodec.decode(AppearanceProfileCodec.encode(AppearanceProfileCodec.capture("Shared player", shared)))
        val playerOnly = AppearanceProfileCodec.apply(profile, customized, setOf(AppearanceProfileSection.PLAYER))
        assertEquals(portrait, playerOnly.appearance.player)
        assertNull(playerOnly.appearance.landscapePlayer)
        assertEquals(portrait, playerOnly.appearance.playerForOrientation(true))
        assertEquals(customized.libraryPresentation, playerOnly.libraryPresentation)
        val libraryOnly = AppearanceProfileCodec.apply(profile, customized, setOf(AppearanceProfileSection.LIBRARY))
        assertEquals(customized.appearance.landscapePlayer, libraryOnly.appearance.landscapePlayer)
        val list = libraryOnly.libraryPresentationFor("Tracks")
        assertNull("Explicit null restores per-layout metadata defaults", list.metadataFields)
        assertNull(list.showDuration)
        assertEquals(LibraryTitleSource.TAG_TITLE, list.titleSource)
        assertFalse(list.titlesOnly)
        assertEquals("album", list.sort)
        assertEquals(LibraryTapAction.ENQUEUE, list.tapAction)
    }

    @Test fun malformedMetadataArraysAndTitleEnumsAreRejectedWhileEmptyMetadataRemainsIntentional() {
        val original = JSONObject(AppearanceProfileCodec.encode(AppearanceProfileCodec.capture("Metadata", customized)))
        fun replace(field: String, value: Any): JSONObject = JSONObject(original.toString()).apply {
            getJSONObject("sections").getJSONObject("library").getJSONObject("presentation").getJSONObject("Tracks").put(field, value)
        }
        for (invalid in listOf("ARTIST", 4, JSONObject(), JSONArray(listOf("UNKNOWN")), JSONArray(listOf(17)),
            JSONArray().put(JSONObject.NULL), JSONArray(List(LibraryMetadataField.entries.size + 1) { "ARTIST" }))) {
            assertThrows("Rejected malformed metadata: $invalid", IllegalArgumentException::class.java) {
                AppearanceProfileCodec.decode(replace("metadataFields", invalid).toString())
            }
        }
        for (invalid in listOf("UNKNOWN", "filename", 1, JSONObject.NULL)) {
            assertThrows(IllegalArgumentException::class.java) { AppearanceProfileCodec.decode(replace("titleSource", invalid).toString()) }
        }
        for (field in listOf("titlesOnly", "showDuration")) {
            assertThrows(IllegalArgumentException::class.java) { AppearanceProfileCodec.decode(replace(field, "true").toString()) }
        }
        val noMetadata = AppearanceProfileCodec.decode(replace("metadataFields", JSONArray()).toString())
        val applied = AppearanceProfileCodec.apply(noMetadata, AppSettings(), setOf(AppearanceProfileSection.LIBRARY))
        assertEquals(emptyList<LibraryMetadataField>(), applied.libraryPresentationFor("Tracks").metadataFields)
        assertTrue(applied.libraryPresentationFor("Tracks").titlesOnly)
    }

    @Test fun malformedFutureAndOversizedImportsAreRejectedBeforeApplyingAnything() {
        val original = JSONObject(AppearanceProfileCodec.encode(AppearanceProfileCodec.capture("Valid", customized)))
        fun reject(change: (JSONObject) -> Unit) {
            val json = JSONObject(original.toString()).also(change)
            assertThrows(IllegalArgumentException::class.java) { AppearanceProfileCodec.decode(json.toString()) }
        }
        reject { it.put("version", 2) }
        reject { it.put("schema", "audio-preset") }
        reject { it.put("name", " ") }
        reject { it.put("name", 17) }
        reject { it.put("sections", JSONObject()) }
        reject { it.getJSONObject("sections").put("background", "not an object") }
        reject { it.getJSONObject("sections").getJSONObject("background").put("backgroundDim", "0.5") }
        reject { it.getJSONObject("sections").getJSONObject("library").getJSONObject("presentation")
            .getJSONObject("Tracks").put("tapAction", "ENQUEUE") }
        assertThrows(IllegalArgumentException::class.java) { AppearanceProfileCodec.decode(original.toString() + " trailing") }
        assertThrows(IllegalArgumentException::class.java) { AppearanceProfileCodec.decode("[".repeat(1000) + "]".repeat(1000)) }
        assertThrows(IllegalArgumentException::class.java) { AppearanceProfileCodec.read(ByteArrayInputStream(ByteArray(AppearanceProfileCodec.MAX_BYTES + 1))) }
    }

    @Test fun libraryDefaultVisualsRestoreWithoutResettingCustomTapAndSortOrUnknownContexts() {
        val profile = AppearanceProfileCodec.capture("Defaults", AppSettings())
        val target = customized.copy(libraryViews = customized.libraryViews + ("Future context" to "special"),
            libraryPresentation = customized.libraryPresentation + ("Future context" to LibraryPresentation(showArtwork = false)))
        val applied = AppearanceProfileCodec.apply(profile, target, setOf(AppearanceProfileSection.LIBRARY))
        assertEquals("compact", applied.libraryView("Tracks"))
        assertEquals("special", applied.libraryViews["Future context"])
        assertFalse(applied.libraryPresentation.getValue("Future context").showArtwork)
        assertTrue(applied.libraryPresentationFor("Tracks").showArtwork)
        assertNull(applied.libraryPresentationFor("Tracks").showAlbum)
        assertEquals("album", applied.libraryPresentationFor("Tracks").sort)
        assertEquals(LibraryTapAction.ENQUEUE, applied.libraryPresentationFor("Tracks").tapAction)
    }

    @Test fun parserPreflightRejectsCommentHiddenNestingAndUnbalancedInput() {
        val deeplyNested = "[".repeat(10_000) + "]".repeat(10_000)
        for (comment in listOf("/* \" */", "/* }}}}}}}}}}}}}}}}}}}} */", "// \"\n", "# \"\n")) {
            val rejected = assertThrows(IllegalArgumentException::class.java) {
                AppearanceProfileCodec.decode(comment + deeplyNested)
            }
            assertTrue(rejected.message.orEmpty().contains("without comments"))
        }
        for (incomplete in listOf("{", "}", "{\"name\":\"unfinished")) {
            assertThrows(IllegalArgumentException::class.java) { AppearanceProfileCodec.decode(incomplete) }
        }
        // These characters are ordinary data inside strings, including escaped quotes.
        val name = "Rain / moon # two /* \"literals\" */"
        val profile = AppearanceProfileCodec.capture(name, AppSettings())
        assertEquals(name, AppearanceProfileCodec.decode(AppearanceProfileCodec.encode(profile)).name)
    }

    @Test fun partialLibraryImportsPreserveAbsentFieldsCategoriesAndLayouts() {
        val json = JSONObject(AppearanceProfileCodec.encode(AppearanceProfileCodec.capture("Partial", customized),
            setOf(AppearanceProfileSection.LIBRARY)))
        json.put("sections", JSONObject().put("library", JSONObject().put("presentation", JSONObject()
            .put("Tracks", JSONObject().put("showArtwork", true)))))
        val profile = AppearanceProfileCodec.decode(json.toString())
        val applied = AppearanceProfileCodec.apply(profile, customized, profile.sections)
        assertTrue(applied.libraryPresentationFor("Tracks").showArtwork)
        assertFalse(applied.libraryPresentationFor("Tracks").showFormat)
        assertEquals(false, applied.libraryPresentationFor("Tracks").showAlbum)
        assertEquals(true, applied.libraryPresentationFor("Tracks").showTrackNumber)
        assertEquals(customized.libraryViews, applied.libraryViews)
        assertEquals(customized.appearance, applied.appearance)
    }

    @Test fun atomicStoreSurvivesReopeningRenameDeleteDuplicateAndCapacityErrors() = runBlocking {
        val file = temporary.newFile("profiles.json").also { it.delete() }
        val store = AppearanceProfileStore(file)
        val one = AppearanceProfileCodec.capture("First", customized)
        assertProfile(one, store.save(one).single())
        assertProfile(one, AppearanceProfileStore(file).load().single())
        val renamed = one.renamed("Renamed")
        assertProfile(renamed, store.save(renamed).single())
        try { store.save(AppearanceProfileCodec.capture("RENAMED", AppSettings())); fail("Duplicate accepted") } catch (_: IllegalArgumentException) { }
        assertProfile(renamed, store.load().single())
        repeat(AppearanceProfileStore.MAX_PROFILES - 1) { store.save(AppearanceProfileCodec.capture("Profile $it", AppSettings())) }
        try { store.save(AppearanceProfileCodec.capture("Overflow", AppSettings())); fail("Limit ignored") } catch (_: IllegalArgumentException) { }
        assertEquals(AppearanceProfileStore.MAX_PROFILES, store.load().size)
        store.delete(one.id)
        assertFalse(store.load().any { it.id == one.id })
    }

    private fun assertProfile(expected: AppearanceProfile, actual: AppearanceProfile) {
        assertEquals(expected.id, actual.id)
        assertEquals(expected.name, actual.name)
        assertEquals(expected.sections, actual.sections)
        assertEquals(AppearanceProfileCodec.apply(expected, AppSettings(), all),
            AppearanceProfileCodec.apply(actual, AppSettings(), all))
    }
}
