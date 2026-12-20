#!/usr/bin/env bash
# Starts the freefall_test AVD headless on its own port, detached, and waits until it has booted.
# Does nothing if it is already up. Touches no other emulator or device.
set -euo pipefail
SDK="${ANDROID_HOME:-$HOME/Android/Sdk}"
ADB="$SDK/platform-tools/adb"
export ANDROID_SERIAL=emulator-5584
export ANDROID_AVD_HOME="$HOME/.android/avd"

booted() { [ "$("$ADB" -s "$ANDROID_SERIAL" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; }

if ! "$ADB" devices | grep -q "^$ANDROID_SERIAL\b"; then
    log="${TMPDIR:-/tmp}/freefall_test-emulator.log"
    # -no-metrics: the emulator sends no usage data to Google on this project's behalf
    setsid nohup "$SDK/emulator/emulator" -avd freefall_test -port 5584 -no-window -no-audio \
        -no-boot-anim -no-snapshot-save -no-metrics >"$log" 2>&1 </dev/null &
    echo "started freefall_test on $ANDROID_SERIAL (log: $log)"
fi
"$ADB" -s "$ANDROID_SERIAL" wait-for-device
for _ in $(seq 1 300); do booted && { echo "$ANDROID_SERIAL booted"; exit 0; }; sleep 2; done
echo "$ANDROID_SERIAL did not boot within 10 minutes" >&2
exit 1
