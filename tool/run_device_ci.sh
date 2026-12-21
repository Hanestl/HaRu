#!/usr/bin/env bash
# Run only on the disposable Linux CI runner. Never select a developer's attached phone.
set -euo pipefail
: "${ANDROID_HOME:?Android SDK required}"
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$PATH"
api=${HARU_DEVICE_API:-29}
case "$api" in 24|25|29|33|35|37) ;; *) echo "Unsupported API: $api" >&2; exit 2 ;; esac
image="system-images;android-${api};google_apis;x86_64"
if [[ "$api" == 37 ]]; then image="system-images;android-37.0;google_apis;x86_64"; fi
sdkmanager "emulator" "$image"
# Keep the command-line tools and emulator on the same isolated AVD directory.
export ANDROID_USER_HOME="$RUNNER_TEMP/haru-android"
export ANDROID_EMULATOR_HOME="$ANDROID_USER_HOME"
export ANDROID_AVD_HOME="$ANDROID_USER_HOME/avd"
mkdir -p "$ANDROID_AVD_HOME"
avdmanager create avd -n haru_ci -k "$image" --device pixel_2 --path "$ANDROID_AVD_HOME/haru_ci.avd" <<< no
test -s "$ANDROID_AVD_HOME/haru_ci.ini"
emulator -list-avds | grep -Fx haru_ci
sudo chgrp "$(id -gn)" /dev/kvm
sudo chmod g+rw /dev/kvm
export ANDROID_SERIAL=emulator-5554
adb start-server
# SwiftShader runners have no hardware video device. Avoid the host AVC bridge
# on newer images; the guest still has to decode and display the real H.264 clip.
codec_flags=()
if (( api >= 35 )); then codec_flags=(-feature -HardwareDecoder); fi
emulator -avd haru_ci -port 5554 -no-window -no-audio -no-boot-anim -no-snapshot \
  -gpu swiftshader "${codec_flags[@]}" -camera-back none -camera-front none > "$RUNNER_TEMP/haru-emulator.log" 2>&1 &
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
adb shell svc power stayon true
for scale in window_animation_scale transition_animation_scale animator_duration_scale; do
  adb shell settings put global "$scale" 0
done
adb install android/app/build/outputs/apk/debug/app-debug.apk
adb install android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk

# Run the entire offline suite by default. The excluded classes require live media
# or a user-selected external app. SDK filters are applied by AndroidJUnitRunner.
runner=com.hanestl.flule34.nativedebug.test/androidx.test.runner.AndroidJUnitRunner
excluded=com.hanestl.flule34.player.SiteDecodeTest,com.hanestl.flule34.downloads.ExternalPlaybackTest
args=(-e notClass "$excluded")
result="$RUNNER_TEMP/haru-tests.log"
run_suite() {
  adb shell am instrument -w "${args[@]}" "$@" "$runner" | tr -d '\r' | tee "$result"
}
# Discovery uses the same filters as execution. A partial or crashed run cannot pass.
count_tests() {
  sed -nE 's/^OK \(([0-9]+) tests?\)$/\1/p' "$result"
}
run_suite -e log true
expected=$(count_tests)
[[ "$expected" =~ ^[0-9]+$ && "$expected" -gt 0 ]]
run_suite
actual=$(count_tests)
if [[ "$actual" != "$expected" ]]; then
  echo "Expected $expected offline tests on API $api; completed ${actual:-none}." >&2
  exit 1
fi
