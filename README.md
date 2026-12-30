# Luna Player

Luna Player is an offline music player for Android 8.0 (API 26) and later. Browse your own files, tune playback and arrange the player, library and home screen widgets to suit how you listen.

[Download an APK](https://github.com/LunaFOSS/lunaplayer/releases) · [Build and verify](#build-and-verify) · [Contributing](CONTRIBUTING.md) · [Report an issue](https://github.com/LunaFOSS/lunaplayer/issues)

<p align="center">
  <a href=".github/images/library.png"><picture>
    <source media="(prefers-color-scheme: dark)" srcset=".github/images/dark/library.png">
    <img src=".github/images/library.png" width="32%" alt="Track list with album covers, favorites, an alphabet scrollbar and the mini-player"></picture></a>
  <a href=".github/images/player.png"><picture>
    <source media="(prefers-color-scheme: dark)" srcset=".github/images/dark/player.png">
    <img src=".github/images/player.png" width="32%" alt="Afterglow playing with a waveform seek bar and colors drawn from the sunset cover"></picture></a>
  <a href=".github/images/equalizer.png"><picture>
    <source media="(prefers-color-scheme: dark)" srcset=".github/images/dark/equalizer.png">
    <img src=".github/images/equalizer.png" width="32%" alt="Graphic equalizer with a frequency response curve and adjustable bands"></picture></a>
</p>

*Screenshots use fictional music and sample data. Select any image to see it full size.*

## Install and start listening

1. Download `LunaPlayer-<version>.apk` from [GitHub Releases](https://github.com/LunaFOSS/lunaplayer/releases). Open it on Android and approve installation. The release includes a SHA-256 checksum and signing certificate report.
2. Choose **Scan device** to add audio indexed by Android or **Open audio files** to pick individual files. Opening a song from another app plays it without adding it to your library.
3. Tap a song to play. Use **List options** to choose how each list looks and **Settings → Appearance** to configure the player, mini-player, theme and navigation.

## Features

### Library and playlists

Browse albums, artists, folders and genres. Search tags and filenames, filter favorites or jump to a letter. Create playlists, revisit recent tracks and see how often you play each song.

<p align="center">
  <a href=".github/images/albums.png"><picture>
    <source media="(prefers-color-scheme: dark)" srcset=".github/images/dark/albums.png">
    <img src=".github/images/albums.png" width="32%" alt="Album grid with cover art, album titles and artist names"></picture></a>
  <a href=".github/images/most-played.png"><picture>
    <source media="(prefers-color-scheme: dark)" srcset=".github/images/dark/most-played.png">
    <img src=".github/images/most-played.png" width="32%" alt="Most played playlist showing the play count and duration of each song"></picture></a>
  <a href=".github/images/track-information.png"><picture>
    <source media="(prefers-color-scheme: dark)" srcset=".github/images/dark/track-information.png">
    <img src=".github/images/track-information.png" width="32%" alt="Track information with credits, audio properties and actions to share the file or edit tags"></picture></a>
</p>

Open **Track information** to inspect tags or share the audio file. You can edit text and front covers in supported MP3, FLAC and Ogg Vorbis files, or standard text and track numbers in supported M4A files. Files opened for one-time playback are read-only.

### Player layouts

Choose a simple seek bar or a waveform. Place quick actions around the cover, change what swipes do and use album art as the background. Save your layouts as appearance profiles.

<p align="center">
  <a href=".github/images/player-minimal.png"><picture>
    <source media="(prefers-color-scheme: dark)" srcset=".github/images/dark/player-minimal.png">
    <img src=".github/images/player-minimal.png" width="32%" alt="Quiet Tides with a serif title, a simple seek bar and three playback controls"></picture></a>
  <a href=".github/images/player-corners.png"><img src=".github/images/player-corners.png" width="32%" alt="Slow Transit with a full-screen artwork background and quick actions in the four corners of the cover"></a>
  <a href=".github/images/player-waveform.png"><img src=".github/images/player-waveform.png" width="32%" alt="Cascade with a blurred artwork background, a waveform and audio format details"></a>
</p>

### Playback and sound

Reorder the queue, play a track next, loop a section, save bookmarks or set a sleep timer. Set resume and shuffle rules for individual tracks or whole podcast folders.

Adjust graphic or parametric EQ, tone, stereo balance, ReplayGain, speed and pitch. Configure silence skipping, crossfade and presets for different audio outputs.

<p align="center">
  <a href=".github/images/tone.png"><picture>
    <source media="(prefers-color-scheme: dark)" srcset=".github/images/dark/tone.png">
    <img src=".github/images/tone.png" width="32%" alt="Tone controls for bass, treble and stereo balance"></picture></a>
  <a href=".github/images/bookmarks.png"><picture>
    <source media="(prefers-color-scheme: dark)" srcset=".github/images/dark/bookmarks.png">
    <img src=".github/images/bookmarks.png" width="32%" alt="An A–B loop from 1:18 to 1:32 and bookmarks for the first chorus and piano solo"></picture></a>
  <a href=".github/images/audio-output.png"><picture>
    <source media="(prefers-color-scheme: dark)" srcset=".github/images/dark/audio-output.png">
    <img src=".github/images/audio-output.png" width="32%" alt="Audio path from a FLAC file to wired headphones, with left and right channel meters"></picture></a>
</p>

### Appearance and widgets

Preview the player and mini-player as you adjust the layout. Choose which controls appear on each widget and use the cover as a thumbnail or as the whole background. Compact and artwork widgets have separate settings.

<p align="center">
  <a href=".github/images/appearance.png"><picture>
    <source media="(prefers-color-scheme: dark)" srcset=".github/images/dark/appearance.png">
    <img src=".github/images/appearance.png" width="32%" alt="Player preview with separate portrait and landscape layouts and sliders for artwork size and corners"></picture></a>
  <a href=".github/images/mini-player.png"><picture>
    <source media="(prefers-color-scheme: dark)" srcset=".github/images/dark/mini-player.png">
    <img src=".github/images/mini-player.png" width="32%" alt="Mini-player preview with four controls and settings for artwork, text and button placement"></picture></a>
  <a href=".github/images/widget.png"><picture>
    <source media="(prefers-color-scheme: dark)" srcset=".github/images/dark/widget.png">
    <img src=".github/images/widget.png" width="32%" alt="Widget editor showing button styles and a live preview with artwork filling the background"></picture></a>
</p>

### Landscape

On wide screens, the library fits more tracks side by side. The player can follow your portrait settings or use a separate landscape layout.

<p align="center">
  <a href=".github/images/library-landscape.png"><picture>
    <source media="(prefers-color-scheme: dark)" srcset=".github/images/dark/library-landscape.png">
    <img src=".github/images/library-landscape.png" width="48%" alt="Landscape library with two columns of tracks and playback controls beside the navigation bar"></picture></a>
  <a href=".github/images/player-landscape.png"><picture>
    <source media="(prefers-color-scheme: dark)" srcset=".github/images/dark/player-landscape.png">
    <img src=".github/images/player-landscape.png" width="48%" alt="Blue Hour in landscape with the cover beside the waveform and playback controls"></picture></a>
</p>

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

Luna Player uses Kotlin, Jetpack Compose and AndroidX Media3. OpenAI Codex contributed to development, tests and documentation.

Luna Player is free software under the [GNU General Public License, version 3 only](LICENSE) (`GPL-3.0-only`), without warranty. See the [third-party notices](THIRD_PARTY_NOTICES.md) for library licenses, attributions and rebuild instructions.
