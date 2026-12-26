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

`ui/AdaptiveLayout.kt` uses window orientation to choose the page structure and the remaining width and height to fit individual controls. In landscape the library can place two tracks in a row. Each track retains its own item index so playback, alphabet jumps and scroll restoration use the same order. Short alphabet rails draw fewer labels and keep every populated section selectable.

## Settings and transfer

`LunaTheme` multiplies Android’s density by the interface scale and the system font scale by the independent text scale. Nested appearance previews remove the outer scale before applying the preview settings.

`data/SettingsTransfer.kt` maps stable field IDs to settings and validates changes by decoding and re-encoding them. `data/SettingsBackup.kt` streams these preferences and the selected collections, playback state and layouts in a versioned `lunaplayer.settings` JSON document. Both directions enforce a 128 MiB limit. The reader accepts version 1 preferences and version 2 backups and rejects duplicate keys, unknown fields and invalid values.

`SettingsTransfers` keeps the document in `LunaViewModel` through picker visits and rotation. The activity saves only the selection IDs. `ui/SettingsTransferScreen.kt` compares incoming values with the current snapshot. The same review controls support individual audio presets. Equalizer APO imports preserve unrelated stereo, limiter and ReplayGain settings.

When several listening records, rules or resume positions map to one local item, `data/BackupConflicts.kt` groups the original records for review. Decisions stay with the document in memory. Confirmation rematches the selected sections under the library lock and checks each decision against the current destination and source records before writing.

`data/BackupLinks.kt` matches references for selected songs against the local library. Review and confirmation both resolve tracks so a rescan cannot silently attach data to a reused Android media ID. Only the library supplies playable sources. Imports merge saved collections, keep the highest listening counters, and restore available queue entries paused on the player looper. The launcher assigns widget IDs, so layouts match by type and order. The local log switch transfers independently of any recorded events.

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
