#!/usr/bin/env bash
# Checks that the daily alarm is set again after a reboot (RebootDeviceTest): sets it, reboots the
# device, waits for it to start, and checks Android has the alarm again. Your own alarm setting is
# put back afterwards.
#
# This REBOOTS the device. With more than one connected, pick one: ANDROID_SERIAL=emulator-5554.
# On a phone with a PIN, unlock it after the reboot: the app is only told about the reboot then.
set -euo pipefail
export MSYS_NO_PATHCONV=1 # Git Bash on Windows: don't rewrite the device's paths

cd "$(dirname "$0")/.."

adb=adb
if ! command -v adb >/dev/null; then
    sdk="${ANDROID_HOME:-${LOCALAPPDATA:-}/Android/Sdk}"
    adb="$sdk/platform-tools/adb"
fi

instrument() {
    local out
    out=$("$adb" shell am instrument -w -e reboot "$1" \
        -e class "com.ytalarm.RebootDeviceTest#$1Reboot" \
        com.ytalarm.test/androidx.test.runner.AndroidJUnitRunner | tr -d '\r')
    echo "$out" | grep -v '^$'
    grep -q '^OK (1 test)' <<<"$out"
}

echo "Installing the app and its tests..."
./gradlew -q installDebug installDebugAndroidTest

echo "Setting the daily alarm..."
instrument before

echo "Rebooting..."
"$adb" reboot
"$adb" wait-for-device
until [ "$("$adb" shell getprop sys.boot_completed | tr -d '\r')" = 1 ]; do sleep 2; done
# Wait until the app has been told about the boot. Starting the test earlier force-stops the
# app, and a stopped app never receives the boot broadcast (seen on the emulator).
"$adb" shell am wait-for-broadcast-idle >/dev/null 2>&1 || sleep 30
echo "Booted."

echo "Checking the alarm was set again..."
if instrument after; then
    echo "PASS: the daily alarm survived the reboot."
else
    echo "FAIL: see above."
    exit 1
fi
