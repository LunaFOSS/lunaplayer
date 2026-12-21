# Architecture

Luna Player uses one Android app module. The activity and Media3 session service share a process. Main application code lives under `app/src/main/java/com/lunaplayer/app/`.

| Area | Owns |
| --- | --- |
| `LunaApplication.kt` | Startup privacy settings, dependency logging policy and installation of the opt-in local log |
| `MainActivity.kt` | Activity lifecycle and Android entry points |
| `LunaApp.kt`, `AppNavigation.kt` | App shell, page navigation, contextual return paths and saved page state |
| `LiveScreens.kt` | Bridges between app screens and lifecycle-aware data and playback state |
| `LunaViewModel.kt` | The observable library, scan and import operations, and user edits to the catalog, playlists and favorites |
| `data/` | MediaStore and document access, cached catalog and indexes, library settings, artwork, metadata, listening history and waveform data |
| `playback/` | Media3 session, player connection, logical queue and native window, playback persistence and audio processing |
| `ui/` | Compose screens, browsing presentation, player, settings, dialogs and search state |
| `ui/PlayerArtworkMotion.kt`, `ui/QueueSheet.kt` | Artwork departures and selection acknowledgement, queue viewport and queue occurrence actions |
| `widget/` | Launcher widget rendering, controls and per-instance appearance |
| `debug/` | Opt-in local diagnostics |

The forked Media3 audio sink lives at `app/src/main/java/androidx/media3/exoplayer/audio/LunaAudioSink.java`. Its [provenance and maintained differences](AUDIO_ENGINE.md) are documented separately.

## Library and navigation

`LibraryRepository` owns scans, metadata access and artwork. `LibraryStore` persists the catalog and user settings. `LibraryIndex` builds the browsing groups and supports filtered views. A saved catalog lets the UI open before the full index is ready. Scanning, metadata reads, index construction and image decoding belong on background workers.

The library ViewModel and widget artwork worker each register memory callbacks for their lifetime. When Android requests memory or hides the UI, they drop cached artwork references. Visible bitmaps remain valid and thumbnails can be loaded again from disk.

`LunaViewModel` publishes a library snapshot. The screen renders the snapshot with its own selection, presentation and filters. Search is scoped to the current Library or Playlists visit and closes on navigation away. The queue and player consume playback updates separately from the library so position ticks do not rebuild library lists.

## Settings and transfer

`LunaTheme` multiplies Android’s density by the interface scale and the system font scale by the independent text scale. Nested appearance previews remove the outer scale before applying the preview settings.

`data/SettingsTransfer.kt` declares the portable fields in the versioned `lunaplayer.settings` JSON file. It combines library preferences with playback options and active sound settings. Each field or set of related fields has a stable ID. Imports reject unknown IDs, unsupported versions, duplicate keys, invalid values and files over 128 KiB. Decoding and re-encoding the proposed changes checks for invalid settings that a preference reader would otherwise silently normalize.

`ui/SettingsTransferScreen.kt` presents the available settings and compares incoming values with the current state. Applying selected IDs merges them into current settings and uses the normal settings and playback callbacks. Keep paths, catalog data, playback sessions and diagnostic state outside the portable fields. Audio preset imports use the same review controls. Equalizer APO imports preserve unrelated stereo, limiter and ReplayGain settings.

## Player and queue

`PlayerConnection` bridges the UI and `PlaybackService`. The service is the owner of MediaSession, native playback state, sound option application and the playback clock. A logical queue preserves playback order even for a large library. `WindowedQueue` prepares the current source and a few upcoming items for the decoder. Restarting the activity or opening a different screen should leave service playback intact.

Playback speed and pitch can change the mapping between rendered samples and track time. Keep requested settings pending until their matching command token is acknowledged, and use the active player's native position as the clock. See the [audio engine](AUDIO_ENGINE.md) for processor order, crossfade ownership and output behavior.

## Files, tags and widgets

Playback accepts local files and Android content URIs. Audio import uses `OpenMultipleDocuments` so the library can keep a read grant or save a private copy. External playback never calls the importer. Covers, settings, sound presets and appearance profiles use `PickImportFile` for a single read through Android’s content picker.

Provider access is independent of the UI and can change while the app is open. Mutations validate the target and its access. A tag transaction first acquires a token-owned playback guard, then stages and checks the edit before writing. The verification includes encoded audio and metadata that should remain untouched. Keep a recovery copy until the provider write is verified. See [Tag inspection and editing](TAG_EDITING.md).

Widgets use RemoteViews and event-driven playback snapshots. Each widget has its own appearance settings. It can launch the player or send transport controls through a short-lived connection without loading the library. See [Playback rules, artwork and widgets](PLAYBACK_RULES_AND_WIDGETS.md).

## Test locations

- `app/src/test/` contains JVM and Robolectric checks for state, data and UI behavior.
- `app/src/androidTest/` exercises the installed app, Android decoding and framework behavior.
- `app/src/sharedTest/` holds generated audio fixtures used by both suites.

See [Contributing](../CONTRIBUTING.md#checks) for test commands and the boundary between JVM and installed-app checks.
