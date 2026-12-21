# Third-party notices

Luna Player's own code is licensed under [GPL-3.0-only](LICENSE). Third-party
components retain their licenses and copyright notices. The APK displays its
notices in **Settings → About → Open source licenses**. Search the
[third-party notices](app/src/main/assets/third-party-notices.txt) and
[app license](app/src/main/assets/luna-license.txt) offline in their respective tabs.

## Release components

| Component | License | Source |
| --- | --- | --- |
| AndroidX, Jetpack Compose, Material Icons, and Graphics Path | Apache-2.0 | [AndroidX source](https://android.googlesource.com/platform/frameworks/support/), [Material Icons](https://github.com/google/material-design-icons), [Graphics Path releases](https://developer.android.com/jetpack/androidx/releases/graphics#graphics-path_version_101) |
| AndroidX Media3 1.11.0 | Apache-2.0 | [Media3 1.11.0 source](https://github.com/androidx/media/tree/1.11.0) |
| Kotlin standard library and JetBrains annotations | Apache-2.0 | [Kotlin](https://github.com/JetBrains/kotlin), [JetBrains annotations](https://github.com/JetBrains/java-annotations) |
| Kotlin coroutines and serialization | Apache-2.0 | [Coroutines](https://github.com/Kotlin/kotlinx.coroutines), [Serialization](https://github.com/Kotlin/kotlinx.serialization) |
| Guava and FailureAccess | Apache-2.0 | [Guava](https://github.com/google/guava) |
| JSpecify annotations | Apache-2.0 | [JSpecify](https://github.com/jspecify/jspecify) |
| Jaudiotagger 3.0.1 | LGPL-2.1-or-later | [Artifact metadata](https://central.sonatype.com/artifact/net.jthink/jaudiotagger/3.0.1), [corresponding source JAR](third-party/jaudiotagger-3.0.1-sources.jar) |
| RE2/J 1.8 | BSD-3-Clause | [RE2/J](https://github.com/google/re2j) |

See [release dependency sources](third-party/RELEASE_DEPENDENCIES.md) for the exact
coordinates and source locations. The [Apache-2.0](app/src/main/assets/licenses/Apache-2.0.txt),
[LGPL-2.1](app/src/main/assets/licenses/LGPL-2.1.txt) and
[RE2/J](app/src/main/assets/licenses/RE2J-LICENSE.txt) license texts
accompany the app. The packaged inventory includes platform and metadata modules resolved by Gradle. It excludes build tools and test dependencies.

The [audio sink](app/AUDIO_ENGINE.md) is a fork of Media3 1.11.0's
`DefaultAudioSink`, copyright (C) 2016 The Android Open Source Project. Its
source retains the Apache-2.0 header and identifies Luna Player's changes.
Media3's [Sonic implementation](https://github.com/androidx/media/blob/1.11.0/libraries/common/src/main/java/androidx/media3/common/audio/Sonic.java)
credits the Android Open Source Project and Bill Cox.

### Rebuilding with Jaudiotagger

Luna Player builds with upstream Jaudiotagger. The matching Jaudiotagger source
JAR preserves its authors' notices. It accompanies the app source and build
scripts in the source archive supplied alongside the APK on the
[release page](https://github.com/LunaFOSS/lunaplayer/releases).

To rebuild with a modified library, compile your changes to a Jaudiotagger JAR
and replace the Jaudiotagger dependency in [the app build file](app/build.gradle.kts)
with `implementation(files("/path/to/your/jaudiotagger.jar"))`. Follow the
[build instructions](README.md#build-and-verify) and sign your APK with your own
key. Back up app-private files before uninstalling an installed copy signed
with a different key. Reverse engineering to debug library modifications is
permitted under the LGPL.

## Build, test, and artwork

The [Gradle wrapper](https://github.com/gradle/gradle) and
[Android Gradle Plugin](https://android.googlesource.com/platform/tools/base/)
use Apache-2.0 terms. The checked-in wrapper preserves its license and script
headers. [JUnit 4](https://github.com/junit-team/junit4) uses EPL-1.0, and
[Robolectric](https://github.com/robolectric/robolectric) uses MIT. These test
dependencies are used in development and test builds.

Test audio consists of generated signals. The README shows Luna Player on Android with fictional tracks, generated tones and original landscape illustrations. These examples are outside the APK. The launcher artwork is part of Luna Player. The app uses Android font families and Material icons. Album artwork supplied by listeners remains the property of its rights holders. YouTube identifies an external search destination.
