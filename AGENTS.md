# Working on Luna Player

Luna Player plays local music on Android 8.0 (API 26) and later. Start with the [README](README.md) and [contribution guide](CONTRIBUTING.md). The [app architecture](app/ARCHITECTURE.md) maps responsibilities to files. Kotlin paths below are relative to `app/src/main/java/com/lunaplayer/app/`.

## Ground rules

- Keep the app offline. Accept `content:` and `file:` audio through the local loaders. Preserve the permission checks for the merged manifest, the disabled WebView and emoji provider startup, and disabled platform media metrics. External search and sharing are deliberate handoffs to another app.
- `debug/DebugLog.kt` is the only application diagnostic log. It is local and off by default. Keep metadata, file paths, provider messages, search terms and credentials out of logs. Keep benchmarks, screenshots, tracing and test fixtures outside the shipping app.
- Preserve UI behavior, readable layouts and Android support. Do not change labels or defaults incidentally. Use the system theme and accent on first launch. Keep interface density independent of text scaling and apply each scale once in previews.
- Leave changes for maintainer review. Do not commit, push, tag, publish or change repository settings without explicit authorization. Never inspect real signing keys or expose secrets.

## Code, comments and tests

- Describe how the app works today in comments, tests and documentation, including this file. Put history and release changes in Git and release notes. Omit development diaries, comparisons with past implementations and explanations of removed behavior.
- Prefer a small function with a clear owner. Comment only when it explains a constraint, ordering requirement, platform quirk, format rule or failure mode that the code cannot express clearly. Keep upstream attribution intact.
- Avoid compatibility layers for obsolete development builds. Preserve Android API fallbacks and data written by published versions. Treat on-disk formats, settings IDs, URI identity and widget IDs as durable contracts. Plan a data-preserving transition before changing one.
- Keep tests that cover distinct behavior or real failure modes. Choose the lowest layer that reproduces the problem. Use generated audio and test providers. Do not assert source text, implementation call counts or incidental screen coordinates. Make artifact generation and profiling explicit opt-ins.
- Keep build and user guidance in the root guides. Update [third-party notices](THIRD_PARTY_NOTICES.md) and the packaged assets with any dependency, source fork or asset change.

## Library, navigation and state

- `LunaViewModel` serializes library work. `data/LibraryRepository` handles MediaStore and document grants, `LibraryStore` owns preferences and binary snapshots, and `LibraryIndex` prepares sorted groups. Show the cached preview promptly. Keep scans, indexing, artwork decoding and persistence off the UI thread. Reuse a combined snapshot only when its import generation matches.
- Only an explicit scan or picker selection adds music. An external open may reuse an existing track. For a temporary grant keep playback read-only, keep it out of durable records and never promote it to a permanent import.
- `LunaApp` hosts dialogs and the page history in `AppNavigation`. Back dismisses transient UI first, then restores the exact previous visit and scroll state. Keep searches scoped to a visit. `LiveScreens` isolates high-frequency playback updates from the library and window backdrop.
- Keep playback controls reachable without scrolling the main player. Check short phones, split screen, landscape, large text, gesture cancellation, system bars and TalkBack labels. Use the shared page scaffold and keep the library’s letter scrollbar separate.
- Every user setting and saved collection must support selective export and import. Give it a stable ID in `data/SettingsTransfer` or a section in `data/SettingsBackup`. Extend `SettingsRegistryCoverageTest` and test round trips for new stores. Validate the entire file before applying a selection. Include the local logging switch. Keep audio files, log contents, caches, temporary sources and Android grants on the device.

## Playback and file safety

- `playback/PlaybackService` owns the session, audio focus and decoder state on the player looper. Go through `PlayerConnection` from the UI. `LogicalQueue` retains ordering, duplicates, shuffle and Play next. `WindowedQueue` limits native items. Never materialize the entire library as Media3 items or save it in an Android Bundle.
- Keep the playback clock tied to native position. A requested pitch or speed stays visible until its own command token is acknowledged. Test spaced commits, elapsed playback, stalls, underruns and recovery on Android. Preserve the float PCM chain in `androidx/media3/exoplayer/audio/LunaAudioSink.java` when updating Media3.
- `data/PlaybackRules` resolves track overrides before the nearest folder rule. Resume, shuffle exclusions and completion must work across service restarts. Test widget controls with the activity closed, after resizing, and with multiple instances. Keep RemoteViews updates event-driven.
- A tag transaction owns a playback source guard across staging, verification and provider writes. Keep a recovery copy until the bytes on the provider are verified. Preserve encoded audio, unrelated artwork and unfamiliar metadata. Use only disposable files for write and deletion tests.
- `TrackDeletionCoordinator` owns consent and reconciliation. Preserve a pending operation across rotation and process death. Never retry destructive provider calls on startup. Release the guard and remove all aliases from the library and queue only when the outcome is known.

## Build and verify

Use the wrapper and JDK 25. Run one Gradle invocation at a time per checkout.

```sh
./gradlew :app:testDebugUnitTest --tests '*PlaybackPersistenceTest'
./gradlew :check :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease
bash .github/scripts/test-ci.sh
```

- `:check` covers source hygiene, JVM tests and release lint. `:app:assembleRelease` runs R8, resource shrinking and `checkReleaseReflection`. Confirm that the production build works without instrumentation rules. Run the [optimized Android tests](CONTRIBUTING.md#android-tests) for affected playback, provider, UI or widget paths. Record hardware versus emulation and distinguish synthetic catalogs from decoded tracks.
- The default release APK is unsigned. `-PsignReleaseWithDebugKey=true` is for local testing. `-Pluna.testBuildType=release` enables the extra test API keeps. Refresh those rules with `python3 tools/generate_instrumentation_rules.py`.
- The maintainer uses `./build-release.sh` with a dedicated `lunaplayer` key outside the repository. GitHub signs an already verified unsigned build in a separate job. Keep credentials out of ordinary Gradle runs. Preserve source, tag, package, alignment and certificate checks, the source archive with relink materials and manual publication of drafts. See [release signing](CONTRIBUTING.md#release-signing).
