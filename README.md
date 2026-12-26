# Luna Player

Luna Player is an offline music player for Android 8.0 (API 26) and later. Browse your own files, tune playback and arrange the player, library and home screen widgets to suit how you listen.

[Download an APK](https://github.com/LunaFOSS/lunaplayer/releases) · [Build and verify](#build-and-verify) · [Contributing](CONTRIBUTING.md) · [Report an issue](https://github.com/LunaFOSS/lunaplayer/issues)

<p>
  <img src=".github/images/library.png" width="31%" alt="Library with album thumbnails, an alphabet scrollbar and the mini-player">
  <img src=".github/images/player.png" width="31%" alt="Now playing with sunset artwork, matching colors and playback controls">
  <img src=".github/images/equalizer.png" width="31%" alt="Graphic equalizer with a frequency response curve and adjustable bands">
</p>

## Install and start listening

1. Download `LunaPlayer-<version>.apk` from [GitHub Releases](https://github.com/LunaFOSS/lunaplayer/releases). Open it on Android and approve installation. The release includes a SHA-256 checksum and signing certificate report.
2. Choose **Scan device** to add audio indexed by Android or **Open audio files** to pick individual files. Opening a song from another app plays it without adding it to your library.
3. Tap a song to play. Use **List options** to choose how each list looks and **Settings → Appearance** to configure the player, mini-player, theme and navigation.

## Features

- **Library.** Browse albums, artists, folders and genres. Search tags and filenames, filter favorites and jump through long lists by letter. Create playlists or browse listening history and most-played tracks.
- **Playback.** Reorder the queue, play a track next, repeat a section, save bookmarks or set a sleep timer. Set resume and shuffle rules for individual tracks or whole podcast folders.
- **Sound.** Adjust graphic or parametric EQ, tone, stereo balance, ReplayGain, speed and pitch. Configure silence skipping, crossfade and presets for different audio outputs.
- **Appearance.** Choose artwork backgrounds, a waveform seek bar, gestures and quick actions. Save layouts in appearance profiles. Configure compact and artwork widgets separately.
- **Track information.** Inspect embedded tags and share the audio file. Edit text and front covers in supported MP3, FLAC and Ogg Vorbis files, or standard text and track numbers in supported M4A files. Files opened for one-time playback are read-only.

## Storage and privacy

Luna Player requests no internet or network status permission. It has no analytics or automatic crash reports. External search passes the artist and title to an app or browser you choose. Android handles the document picker and sharing. Optional **Settings → Local logging** records events on the device. Review any log before sharing it.

The library references your files. If a document provider cannot grant ongoing read access, Luna Player imports a private copy. **Delete from device** permanently deletes the selected file after confirmation. For a private copy, the original remains with the provider.

**Before uninstalling or switching signing keys**, keep your originals and save any app-private copies elsewhere using Share. Android cannot install an update signed with an unrelated key. Uninstalling clears app data, and Luna Player excludes it from Android backup and device transfer.

## Back up and restore

Go to **Settings → Export and import → Export settings**. You can save everything in one JSON file or expand a group to choose individual settings. The file can include favorites, playlists, play counts and listening history, bookmarks, scan filters, playback rules, resume positions, the queue, sound and output presets, appearance profiles and widget layouts. **Local logging → Record local log** saves the switch only.

Keep the file private. It can contain song names, paths and listening activity. Save your music separately. Audio, log files and Android permissions stay on the device.

On a new device, scan or add your music first. Choose **Import settings**, review the changes and apply your selection. Favorites merge, matching playlists update in place and listening totals keep the higher values. Luna Player skips unmatched tracks and leaves playlists with missing songs unchanged. You can import again after adding the missing music. Importing a queue with available tracks replaces the current queue and leaves playback paused. Widget layouts apply in order by type. Add more widgets to use any remaining layouts.

If several records match the same song or folder, choose **Resolve matches**. Pick a record, skip that item to keep its local data, or merge listening histories using the highest play count, longest listening time and most recent play date. **Skip remaining** keeps all other unresolved items unchanged. **Deselect affected sections** leaves those entire sections out of the import. Nothing changes until you choose **Apply selected**.

## Build and verify

Use JDK 25, Android SDK Platform 37.0, Build Tools 36.0.0 and platform tools. Set `ANDROID_HOME` or add `sdk.dir=/path/to/Android/Sdk` to an untracked `local.properties`. Use the checked-in Gradle wrapper (`gradlew.bat` on Windows).

```sh
./gradlew :check :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease
```

This runs source checks, JVM and Robolectric tests, release lint and optimized APK checks. Install `app/build/outputs/apk/debug/app-debug.apk` for development. Release builds are unsigned by default. See [contributing](CONTRIBUTING.md) for device tests, signing and release preparation.

## About the project

Luna Player uses Kotlin, Jetpack Compose and AndroidX Media3. OpenAI Codex contributed to development, tests and documentation. The screenshots use generated music fixtures and fictional metadata.

Luna Player is free software under the [GNU General Public License, version 3 only](LICENSE) (`GPL-3.0-only`), without warranty. See the [third-party notices](THIRD_PARTY_NOTICES.md) for library licenses, attributions and rebuild instructions.
