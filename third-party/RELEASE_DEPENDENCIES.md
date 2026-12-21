# Release dependency sources

This records the resolved Android release package classpath. The versions may
differ from the minimum versions requested in the build file. Build tools and
instrumentation tests have separate classpaths.

AndroidX artifacts use [Google Maven](https://dl.google.com/dl/android/maven2/index.html).
The other artifacts use [Maven Central](https://repo.maven.apache.org/maven2/).
To find a published library source JAR, use the Maven group path, artifact and
version in the inventory, then select the matching `-sources.jar` classifier. For
example, Media3 publishes a [source JAR for media3-exoplayer 1.11.0](https://dl.google.com/dl/android/maven2/androidx/media3/media3-exoplayer/1.11.0/media3-exoplayer-1.11.0-sources.jar).

AndroidX Graphics Path 1.0.1 also ships native code. Its [release notes and source revision](https://developer.android.com/jetpack/androidx/releases/graphics#graphics-path_version_101)
identify the corresponding C++ implementation and build files in [the AndroidX source tree](https://android.googlesource.com/platform/frameworks/support/+/8a05a22af450d589ef911d772a001a49dcb05b71/graphics/graphics-path/).

The Jaudiotagger [source JAR](jaudiotagger-3.0.1-sources.jar) is
included in the release source archive. SHA-256
`d9c79a145944e6bc37579403843c9da84cd81459e42c9877351802ee284f5858`.
The resolved Guava `listenablefuture` placeholder is the empty conflict-avoidance
artifact. The implementation is in Guava.

## Checking the inventory

The [packaged notices](../app/src/main/assets/third-party-notices.txt) list the resolved coordinates, including metadata and platform modules. Review the dependency tree, each changed component’s license and bundled notices before updating this inventory.

~~~sh
./gradlew :app:dependencies --configuration releaseRuntimeClasspath
./gradlew :app:assembleRelease
python3 tools/package_release.py app/build/outputs/apk/release/output-metadata.json dist/verification
~~~

The packager compares the inventory with Gradle's `app/build/outputs/sdk-dependencies/release/sdkDependencies.txt`, checks the Jaudiotagger source digest and verifies that the unsigned APK includes the current notices and license texts. Update the [component credits](../THIRD_PARTY_NOTICES.md) when the dependency list changes.
