#!/usr/bin/env bash
# Run only on the disposable Linux CI runner. Never select a developer's attached phone.
set -euo pipefail
: "${ANDROID_HOME:?Android SDK required}"
export PATH="$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$PATH"
api=${HARU_DEVICE_API:-29}
case "$api" in 25|29|33|35) ;; *) echo "Unsupported API: $api" >&2; exit 2 ;; esac
image="system-images;android-${api};google_apis;x86_64"
sdkmanager "emulator" "$image"
echo no | avdmanager create avd -n haru_ci -k "$image" --device pixel_2
sudo chgrp "$(id -gn)" /dev/kvm
sudo chmod g+rw /dev/kvm
export ANDROID_SERIAL=emulator-5554
adb start-server
emulator -avd haru_ci -port 5554 -no-window -no-audio -no-boot-anim -no-snapshot \
  -gpu swiftshader -camera-back none -camera-front none > "$RUNNER_TEMP/haru-emulator.log" 2>&1 &
pid=$!
trap 'kill "$pid" 2>/dev/null || true' EXIT
for _ in {1..150}; do
  if ! kill -0 "$pid" 2>/dev/null; then
    tail -60 "$RUNNER_TEMP/haru-emulator.log"
    exit 1
  fi
  if [[ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]]; then break; fi
  sleep 2
done
[[ "$(adb shell getprop sys.boot_completed | tr -d '\r')" == 1 ]]
adb shell wm dismiss-keyguard
for scale in window_animation_scale transition_animation_scale animator_duration_scale; do
  adb shell settings put global "$scale" 0
done
adb install android/app/build/outputs/apk/debug/app-debug.apk
adb install android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk

cases=(
  'com.hanestl.flule34.downloads.DownloadQueueTest'
  'com.hanestl.flule34.downloads.SafPublicationTest'
  'com.hanestl.flule34.downloads.DownloadRecoveryTest'
  'com.hanestl.flule34.downloads.LegacyDownloadTest'
  'com.hanestl.flule34.storage.LocalStoreTest'
  'com.hanestl.flule34.SettingsUpgradeTest'
  'com.hanestl.flule34.player.PlaybackServiceTest'
  'com.hanestl.flule34.NativeUiTest#offlineDownloadCardShowsOnlyApplicableActions'
  'com.hanestl.flule34.NativeUiTest#metadataGroupsExpandIndependently'
  'com.hanestl.flule34.NativeUiTest#ruleSubscriptionsDistinguishEmptyDirectoryFromEmptySearch'
  'com.hanestl.flule34.NativeUiTest#rulePlaylistFormFocusLimitsAndPrivateDraftStayLocal'
  'com.hanestl.flule34.NativeUiTest#discoverySearchHintTracksLocalAndRemoteDirectories'
  'com.hanestl.flule34.NativeUiTest#switchingSearchSiteKeepsTextButSeparatesFiltersAndTimelines'
  'com.hanestl.flule34.NativeUiTest#commentDraftSurvivesCancelButNotAnAccountOrVideoChange'
  'com.hanestl.flule34.NativeUiTest#successiveEpisodeSelectionsReturnInOrderWithoutDuplicatePages'
  'com.hanestl.flule34.player.PlayerCollapseFlingTest#cachedFailureRetriesWithoutReplacingPlayingMedia'
)
selection=$(IFS=,; echo "${cases[*]}")
result="$RUNNER_TEMP/haru-tests.log"
adb shell am instrument -w -e class "$selection" \
  com.hanestl.flule34.nativedebug.test/androidx.test.runner.AndroidJUnitRunner | tr -d '\r' | tee "$result"
# am instrument can return zero after a failure, crash or an empty selection.
count=$(sed -nE 's/^OK \(([0-9]+) tests\)$/\1/p' "$result")
[[ "$count" =~ ^[0-9]+$ && "$count" -ge 51 ]]
