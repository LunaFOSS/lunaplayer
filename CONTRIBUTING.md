# Contributing to Luna Player

Start with the [build requirements](README.md#build-and-verify). Please keep changes focused. Describe what a listener can do, how you verified it and any limitations. For a substantial change to storage, playback or permissions, discuss the behavior in an issue first.

## Reports and changes

- Include the version and build from **Settings → About**, Android version, device, audio format, storage provider and output route where relevant. Share a minimal recording you have permission to distribute if it helps reproduce a decoder issue.
- Remove private filenames, artwork, metadata, account names and notifications from reports. Local logging is optional. Review any attachment before uploading.
- Preserve offline operation, existing Android support and the distinction between playing a file and importing it. Never test destructive operations on the only copy of a recording.
- Use comments for decisions and constraints that are hard to see in the code. Describe current behavior. Put change history in Git and release notes. Keep tests that protect a distinct outcome or failure mode.
- Check dependency licenses, packaged notices and rebuild instructions when adding or changing dependencies. Contributions to Luna Player are under [GPL-3.0-only](LICENSE).

## Checks

```sh
./gradlew :app:testDebugUnitTest --tests '*LibraryStoreTest'
./gradlew :check :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease
bash .github/scripts/test-ci.sh
```

Use JVM tests for parsing, queue ordering and signal processing. Use Robolectric for Android state, permissions and Compose interactions. Exercise real decoders, device controls, file grants and widgets on Android. Check the optimized build for changes to codecs, reflection, tags or the media session.

For an optimized local install with the Android debug key, run `./gradlew :app:assembleRelease -PsignReleaseWithDebugKey=true`. The output is `app/build/outputs/apk/release/app-release.apk`. Keep local builds separate from public releases.

### Android tests

The instrumentation suite replaces app state. Use a disposable emulator and substitute its serial below. It needs platform tools and a compatible launcher for widget tests.

```sh
./gradlew -PsignReleaseWithDebugKey=true -Pluna.testBuildType=release :app:assembleRelease :app:assembleReleaseAndroidTest
./tools/validate_release_android.sh emulator-5554 dist/validation PlaybackRuntimeTest TagRepositoryRuntimeTest
```

Omit the test names to run the device suite. Run `python3 tools/generate_instrumentation_rules.py` when changing APIs used across the two APKs or their dependencies. Review the generated rules. Only the instrumented release build keeps those additional entry points.

## Release signing

Use a dedicated signing identity for `lunaplayer`. The maintainer's default keystore is `~/LunaSigning/lunaplayer/release.jks` with alias `lunaplayer`. Keep an offline backup of the keystore and passwords. The signing certificate and its subject are public. Keep private material outside the checkout, build logs and artifacts.

```sh
./build-release.sh
# Or supply a different existing keystore and alias
./build-release.sh /path/to/release.jks lunaplayer
```

The helper prompts for hidden passwords and uses a single-use Gradle process. For unattended local signing supply `LUNA_KEYSTORE_FILE`, `LUNA_KEYSTORE_PASSWORD`, `LUNA_KEY_ALIAS` and `LUNA_KEY_PASSWORD` together, scoped to that invocation. Unset them for normal development. Gradle rejects partial credentials, conflicting debug signing and distribution keys for instrumented builds.

## GitHub releases

1. Enable Actions for `LunaFOSS/lunaplayer` and allow the actions pinned in [CI](.github/workflows/ci.yml) and [release preparation](.github/workflows/release.yml). Restrict workflow changes and release tags to trusted maintainers.
2. Configure the repository secrets below from the dedicated key. Never paste credentials into an issue or workflow file.
3. Set `versionName` and increase `versionCode` in [the app build file](app/build.gradle.kts). Verify the reviewed commit in **Build and test → Verify**. Check the installer, notices and [source archive](THIRD_PARTY_NOTICES.md#rebuilding-with-jaudiotagger).
4. When ready for a draft, push an annotated tag named `v<versionName>` pointing to that commit. The tag itself is visible independently of the draft. A prerelease suffix such as `-rc.1` marks a prerelease.
5. Review the draft manually. Check the public certificate fingerprint against your trusted copy, verify the checksum, install on a test device, test playback and edit the release notes before publishing. An existing draft or release stops creation. Inspect it before retrying.

| Repository secret | Value |
| --- | --- |
| `LUNA_KEYSTORE_BASE64` | Base64 of the complete dedicated keystore, on one line |
| `LUNA_KEYSTORE_PASSWORD` | Keystore password |
| `LUNA_KEY_ALIAS` | Signing entry alias |
| `LUNA_KEY_PASSWORD` | Entry password, also required if it matches the store password |

Optionally set the Actions repository variable `LUNA_CERT_SHA256` to the independently recorded SHA-256 fingerprint of this app’s signing certificate. Use hex digits with or without colons. When set, the job stops before signing if the certificate differs.

CI runs on pushes and pull requests. It verifies cached Robolectric downloads and retries transient repository failures using a second Maven Central endpoint. Pushes can reuse a successful verification for the same commit from this repository. Pull requests never sign releases.

The tag job downloads the verified unsigned APK, build metadata, commit ID, source archive and mapping. It checks the commit, package, version and alignment, signs outside Gradle and verifies the certificate. Only the signing step receives the keystore secrets. The job checks the tag again before creating a draft. Review all five files together.

| File | Purpose |
| --- | --- |
| `LunaPlayer-<version>.apk` | Optimized installer |
| `LunaPlayer-<version>.apk.sha256` | Installer checksum |
| `LunaPlayer-<version>-signing-certificate.txt` | Certificate details and fingerprints |
| `LunaPlayer-<version>-mapping.txt` | R8 mapping for decoding stack traces |
| `LunaPlayer-<version>-source.zip` | Build sources, wrapper, notices and Jaudiotagger sources |

<!-- luna-tools begin -->
## Shared maintenance

This checkout builds independently. You can propose changes here without a second checkout.
The LunaFOSS maintainers sync the Gradle and Robolectric CI helpers, their download tests,
the APK checker and the Dependabot configuration from `luna-tools`. Run
`bash .github/scripts/test-ci.sh` after editing the scripts.

When updating dependencies, review licenses, notices and the final APK permissions.
After building the unsigned release with `ANDROID_HOME` set, run
`python3 .github/scripts/check-apk.py app/build/outputs/apk/release/app-release-unsigned.apk`.
Explain any permission change in the pull request and update `.github/apk-policy.json`
only after verifying why the installed app needs it.
<!-- luna-tools end -->
