#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.."
# Deliberately requires an explicit emulator serial: fixtures replace app state.
LUNA_TEST_SERIAL=${1:?Usage: validate_release_android.sh emulator-PORT [output-directory] [test-class-or-method...]}
case "$LUNA_TEST_SERIAL" in emulator-*) ;; *) echo 'Use an isolated emulator; tests replace Luna Player app state.' >&2; exit 2 ;; esac
LUNA_TEST_OUTPUT=${2:-dist/validation}
LUNA_ANDROID_SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
if [[ -n "$LUNA_ANDROID_SDK" ]]; then
  LUNA_ADB="$LUNA_ANDROID_SDK/platform-tools/adb"
else
  LUNA_ADB=$(command -v adb) || { echo 'Set ANDROID_HOME or add Android platform-tools to PATH.' >&2; exit 2; }
fi
mkdir -p "$LUNA_TEST_OUTPUT"
"$LUNA_ADB" -s "$LUNA_TEST_SERIAL" install -r app/build/outputs/apk/release/app-release.apk
"$LUNA_ADB" -s "$LUNA_TEST_SERIAL" install -r app/build/outputs/apk/androidTest/release/app-release-androidTest.apk
"$LUNA_ADB" -s "$LUNA_TEST_SERIAL" shell pm revoke com.lunaplayer.app android.permission.READ_MEDIA_AUDIO || true
"$LUNA_ADB" -s "$LUNA_TEST_SERIAL" logcat -c
: > "$LUNA_TEST_OUTPUT/acceptance-metrics.txt"
: > "$LUNA_TEST_OUTPUT/runtime-errors.txt"
LUNA_TEST_CASES=(
  'CollectionWorkflowRuntimeTest'
  'LibrarySearchRuntimeTest'
  'PageNavigationRuntimeTest'
  'MostPlayedRuntimeTest'
  'AppearanceSearchRuntimeTest'
  'QueueSearchRuntimeTest'
  'PaddedMp3RuntimeTest'
  'ExternalPlaybackRuntimeTest'
  'TrackLetterRailRuntimeTest'
  'QueueNavigationRuntimeTest'
  'PlaybackFeedbackRuntimeTest'
  'TrackActionsRuntimeTest'
  'TrackNavigationRuntimeTest'
  'PlayerOrientationRuntimeTest'
  'FavoritesVisibilityRuntimeTest'
  'TrackSharingRuntimeTest'
  'LocalLoggingRuntimeTest'
  'LunaSmokeTest#darkPlayerEntryKeepsLightStatusIconsThroughoutColdAndWarmArtworkLoads'
  'StandardScrollbarRuntimeTest'
  'SettingsDirectoryRuntimeTest'
  'SettingsPolishRuntimeTest'
  'CustomizationRuntimeTest'
  'CustomizationPolishRuntimeTest'
  'TrackDeletionRuntimeTest'
  'PlayerMotionRuntimeTest'
  'PreviousRestartRuntimeTest'
  'AppearanceProfilesRuntimeTest'
  'AppearanceRuntimeTest'
  'PodcastRuntimeTest'
  'WidgetRuntimeTest'
  'WaveformPerformanceRuntimeTest'
  'PlaybackRuntimeTest'
  'AdvancedPlaybackRuntimeTest'
  'SoundScreenRuntimeTest'
  'NotificationRuntimeTest'
  'ListeningHistoryRuntimeTest'
  'WaveformRepositoryTest'
  'WaveformPlaybackRuntimeTest'
  'TagRepositoryRuntimeTest'
  'TagViewerRuntimeTest'
  'SearchChooserRuntimeTest'
  'LibraryRuntimeTest'
  'LunaSmokeTest#selectedAudioCanPlayPauseFavoriteAndInspectSourceProperties'
  'LunaSmokeTest#playlistCreatedFromTrackMenuKeepsAddedTracksAndSupportsRemoval'
  'LunaSmokeTest#appearanceChoicesSurviveActivityRecreation'
  'LunaSmokeTest#searchBackAndLibraryViewsPreserveNavigation'
  'LunaSmokeTest#playerLinksAndSwipeKeepBackHistory'
  'LunaSmokeTest#horizontalTrackSwipesKeepNativePlaybackAdvancing'
  'LunaSmokeTest#artworkCornersFadeOnPhysicalTapAndReturnWithoutBlockingSwipes'
  'LunaSmokeTest#statusBarSharesArtworkAndRestoresNeutralTheme'
  'LunaSmokeTest#titleOpensAllTracksAndListeningListsStaySeparateFromEditablePlaylists'
)
if (( $# > 2 )); then LUNA_TEST_CASES=("${@:3}"); fi
for LUNA_TEST_CASE in "${LUNA_TEST_CASES[@]}"; do
  "$LUNA_ADB" -s "$LUNA_TEST_SERIAL" shell am force-stop com.lunaplayer.app
  LUNA_TEST_LOG="$LUNA_TEST_OUTPUT/${LUNA_TEST_CASE//#/-}.txt"
  "$LUNA_ADB" -s "$LUNA_TEST_SERIAL" shell am instrument -w -r -e requireRelease true -e class "com.lunaplayer.app.$LUNA_TEST_CASE" com.lunaplayer.app.test/androidx.test.runner.AndroidJUnitRunner > "$LUNA_TEST_LOG"
  cat "$LUNA_TEST_LOG"
  # Capture each class before later codec logs can evict its measurements.
  "$LUNA_ADB" -s "$LUNA_TEST_SERIAL" logcat -d -s LunaRuntimeAcceptance:I LunaAdvancedAcceptance:I LunaLibraryAcceptance:I LunaWaveformTest:I LunaWaveformPlayback:I LunaWaveformBenchmark:I LunaWidgetAcceptance:I LunaPodcastAcceptance:I '*:S' >> "$LUNA_TEST_OUTPUT/acceptance-metrics.txt"
  "$LUNA_ADB" -s "$LUNA_TEST_SERIAL" logcat -d -s AndroidRuntime:E '*:S' >> "$LUNA_TEST_OUTPUT/runtime-errors.txt"
  if ! grep -Eq '^OK \([0-9]+ tests?\)' "$LUNA_TEST_LOG"; then
    "$LUNA_ADB" -s "$LUNA_TEST_SERIAL" logcat -d > "$LUNA_TEST_OUTPUT/failure-logcat.txt"
    exit 1
  fi
  "$LUNA_ADB" -s "$LUNA_TEST_SERIAL" logcat -c
done
