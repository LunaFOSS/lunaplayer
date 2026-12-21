package com.lunaplayer.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppearancePreferencesTest {
    @Test fun roundTripPreservesIndependentPresentationAndUnrelatedSettings() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("luna_library_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val store = LibraryStore(context)
        val appearance = AppearancePreferences(accent = "mint", font = "serif", textScale = 1.1f, uiScale = 1.25f,
            background = "blurred", backgroundDim = .72f, backgroundBlur = 39, backgroundBrightness = 1.7f,
            player = PlayerAppearance(artworkScale = .82f, actions = listOf("sound", "menu", "favorite"),
                swipeUp = "sound", artworkLongPress = "details", metadata = "separate",
                transportModes = false, seekbarPlacement = "below", remainingTime = true,
                actionsOpacity = .45f, actionsAlignment = "start", actionsPlacement = "corners"),
            navigation = NavigationAppearance(destinations = listOf("Settings", "Player", "Library"),
                startDestination = "Player", hideOnPlayer = true, showLabels = false,
                libraryCategories = listOf("Artists", "Tracks"), selectionIndicator = "dot", miniPlayerLayout = "comfortable",
                miniPlayerMetadata = "combined", miniPlayerControls = listOf("previous", "play", "favorite"),
                miniPlayerControlsPlacement = "below", miniPlayerProgressPlacement = "top", miniPlayerBackground = "accent"),
            scrollLetters = false, scrollHaptics = false)
        val settings = AppSettings(minimumDurationSeconds = 17, sort = "album", descending = true,
            libraryViews = mapOf("Tracks" to "grid"), appearance = appearance)
        store.settings = settings
        assertEquals(settings, LibraryStore(context).settings)
        assertEquals(appearance, AppearanceCodec.decode(AppearanceCodec.encode(appearance)))
    }

    @Test fun damagedValuesAreBoundedAndNavigationCannotLoseItsEscapeRoutes() {
        val decoded = AppearanceCodec.decode(JSONObject().apply {
            put("accent", "unknown"); put("font", "missing"); put("textScale", "NaN")
            put("backgroundDim", "Infinity"); put("cornerRadius", -900)
            put("player", JSONObject().put("artworkScale", -5).put("artworkCorners", 999)
                .put("actions", JSONArray(listOf("favorite", "bad", "favorite", "menu"))))
            put("navigation", JSONObject().put("destinations", JSONArray(listOf("Sound", "Sound", "bad")))
                .put("startDestination", "bad"))
        })
        assertEquals(1f, decoded.textScale)
        assertEquals(.55f, decoded.backgroundDim)
        assertEquals(0, decoded.cornerRadius)
        assertEquals(.65f, decoded.player.artworkScale)
        assertEquals(40, decoded.player.artworkCorners)
        assertEquals(listOf("favorite", "menu"), decoded.player.actions)
        assertEquals(listOf("Sound", "Library", "Player", "Settings"), decoded.navigation.destinations)
        assertEquals("Library", decoded.navigation.startDestination)
    }

    @Test fun playerPresetsRetainInterfaceAndNavigationPreferences() {
        val original = AppearancePreferences(font = "mono", accent = "blue", textScale = 1.15f,
            navigation = NavigationAppearance(style = "bar", showLabels = false))
        val artwork = original.withPlayerPreset("artwork")
        assertEquals(original.navigation, artwork.navigation)
        assertEquals(original.font, artwork.font)
        assertEquals(original.accent, artwork.accent)
        assertEquals(original.textScale, artwork.textScale)
        assertEquals("artwork", artwork.background)
        assertEquals("hidden", artwork.player.actionsPlacement)
        assertEquals(PlayerAppearance(), artwork.withPlayerPreset("balanced").player)
    }

    @Test fun miniPlayerControlsSurviveInvalidNavigationInput() {
        val damaged = NavigationAppearance(libraryCategories = listOf("bad", "Artists", "Artists"),
            miniPlayerControls = listOf("favorite", "next", "previous", "play"), miniPlayerControlsPlacement = "bad").normalized()
        assertEquals(listOf("Tracks", "Artists"), damaged.libraryCategories)
        assertEquals(listOf("favorite", "next", "previous", "play"), damaged.miniPlayerControls)
        assertEquals("end", damaged.miniPlayerControlsPlacement)
        assertEquals(damaged, AppearanceCodec.decode(AppearanceCodec.encode(AppearancePreferences(navigation = damaged))).navigation)
    }

    @Test fun artworkCornersLimitActionsToTheFirstFourValidChoices() {
        val actions = listOf("favorite", "favorite", "invalid", "queue", "sound", "playlist", "menu", "details", "artist", "album")
        val firstFour = listOf("favorite", "queue", "sound", "playlist")
        val requested = AppearancePreferences(player = PlayerAppearance(actionsPlacement = "corners", actions = actions))
        assertEquals(firstFour, requested.normalized().player.actions)
        assertEquals(firstFour, AppearanceCodec.decode(AppearanceCodec.encode(requested)).player.actions)
        for (placement in listOf("below", "overlay", "overlay-top", "artwork-bottom", "transport-top", "transport-bottom")) {
            assertEquals(8, requested.player.copy(actionsPlacement = placement).normalized().actions.size)
        }
    }

    @Test fun expandedActionsRejectDeletionAndPersistFourMiniControls() {
        val requested = AppearancePreferences(backgroundBrightness = 9f,
            player = PlayerAppearance(actions = listOf("artist", "album", "delete", "shuffle", "repeat", "bookmark", "sleep", "rules", "stop-after", "sound"),
                actionsOpacity = -.2f, actionsPlacement = "transport-bottom", actionsAlignment = "end"),
            navigation = NavigationAppearance(miniPlayerControls = listOf("favorite", "previous", "next", "play")))
        val saved = AppearanceCodec.decode(AppearanceCodec.encode(requested))
        assertEquals(2f, saved.backgroundBrightness)
        assertEquals(.2f, saved.player.actionsOpacity)
        assertEquals(8, saved.player.actions.size)
        assertFalse(saved.player.actions.contains("delete"))
        assertFalse(playerActionIds.any { it.contains("delete") })
        assertEquals(requested.navigation.miniPlayerControls, saved.navigation.miniPlayerControls)
        assertEquals("transport-bottom", saved.player.actionsPlacement)
        assertEquals("end", saved.player.actionsAlignment)
    }

    @Test fun landscapeFollowsPortraitUntilAnIndependentLayoutIsSaved() {
        val shared = AppearancePreferences(player = PlayerAppearance(metadata = "artist", artworkScale = .8f))
        assertNull(shared.landscapePlayer)
        assertEquals(shared.player, shared.playerForOrientation(true))
        val landscape = shared.player.copy(metadata = "none", actionsPlacement = "corners", actions = playerActionIds)
        val separate = shared.withPlayerForOrientation(true, landscape)
        val restored = AppearanceCodec.decode(AppearanceCodec.encode(separate))
        assertEquals(shared.player, restored.player)
        assertEquals("none", restored.playerForOrientation(true).metadata)
        assertEquals(playerActionIds.take(4), restored.landscapePlayer!!.actions)
        val changedPortrait = restored.withPlayerForOrientation(false, restored.player.copy(metadata = "separate"))
        assertEquals(restored.landscapePlayer, changedPortrait.landscapePlayer)
        val sharedAgain = AppearanceCodec.decode(AppearanceCodec.encode(changedPortrait.copy(landscapePlayer = null)))
        assertNull(sharedAgain.landscapePlayer)
        assertEquals(changedPortrait.player, sharedAgain.playerForOrientation(true))
    }

    @Test fun independentLandscapePersistsInLibraryStoreAndPresetsRespectSelectedOrientation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val portrait = PlayerAppearance(metadata = "artist", actions = listOf("favorite", "menu"))
        val separate = AppearancePreferences(player = portrait,
            landscapePlayer = PlayerAppearance(metadata = "none", actionsPlacement = "hidden", motion = "subtle"))
        val settings = AppSettings(appearance = separate, minimumDurationSeconds = 43)
        LibraryStore(context).settings = settings
        assertEquals(settings, LibraryStore(context).settings)
        val landscapePreset = separate.withPlayerPreset("details", landscape = true)
        assertEquals(portrait, landscapePreset.player)
        assertEquals("separate", landscapePreset.landscapePlayer!!.metadata)
        assertEquals("colors", landscapePreset.background)
        val portraitPreset = separate.withPlayerPreset("compact")
        assertEquals(separate.landscapePlayer, portraitPreset.landscapePlayer)
        assertEquals(.72f, portraitPreset.player.artworkScale)
    }

}
