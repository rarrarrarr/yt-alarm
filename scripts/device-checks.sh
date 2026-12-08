#!/usr/bin/env bash
# Runs the checks that need a device, one after the other, and prints what passed and failed:
#
#   1. the device tests (./gradlew connectedDebugAndroidTest)
#   2. the reboot test, locked with a PIN (scripts/reboot-test.sh --pin)       test devices only
#   3. the release smoke test (scripts/release-smoke-test.sh)                  test devices only
#
#     bash scripts/device-checks.sh           any device: the device tests only
#     bash scripts/device-checks.sh --wipe    a test phone (or an emulator): everything
#
# --wipe says the device may lose the app's data: 2 and 3 clear it, set a PIN, reboot. An emulator counts as a test
# device without it. Never use --wipe on a phone whose alarm you rely on. At the end of a --wipe run the app's data
# is cleared, so nothing set by the checks (an alarm, a snooze) rings later.
#
# With more than one device connected, pick one: ANDROID_SERIAL=d158807a bash scripts/device-checks.sh --wipe
# Each check's output goes to build/device-checks/.
set -euo pipefail
export MSYS_NO_PATHCONV=1 # Git Bash on Windows: don't rewrite the device's paths

cd "$(dirname "$0")/.."

. scripts/lib.sh
find_adb

wipe=""
[ "${1:-}" = --wipe ] && wipe=1

# The device: ANDROID_SERIAL, or else the only one connected. A missing device is reported at once, not waited for
# (USB can be finicky). If adb lists nothing at all, its server may have died: restart it once.
devices() { "$adb" devices | tr -d '\r' | awk 'NR > 1 && $2 == "device" { print $1 }'; }
listed=$(devices)
if [ -z "$listed" ]; then
    "$adb" kill-server >/dev/null 2>&1 || true
    "$adb" start-server >/dev/null 2>&1 || true
    listed=$(devices)
fi
if [ -n "${ANDROID_SERIAL:-}" ]; then
    if ! grep -qx "$ANDROID_SERIAL" <<<"$listed"; then
        echo "$ANDROID_SERIAL isn't connected (adb devices: ${listed:-none}). Check the cable, then run this again."
        exit 1
    fi
else
    case $(grep -c . <<<"$listed" || true) in
        0) echo "No device connected. Plug one in (or start an emulator), then run this again."; exit 1 ;;
        1) ANDROID_SERIAL=$listed ;;
        *) echo "More than one device connected ($(paste -sd' ' - <<<"$listed")). Pick one: ANDROID_SERIAL=<serial>"; exit 1 ;;
    esac
fi
export ANDROID_SERIAL

sh() { "$adb" shell "$@" | tr -d '\r'; }
emulator=""
[ "$(sh getprop ro.kernel.qemu)" = 1 ] || [ "$(sh getprop ro.boot.qemu)" = 1 ] && emulator=1
model=$(sh getprop ro.product.model)
if [ -n "$emulator" ] || [ -n "$wipe" ]; then test_device=1; else test_device=""; fi

out=build/device-checks
mkdir -p "$out"
echo "Device: $ANDROID_SERIAL ($model)$([ -n "$emulator" ] && echo ", emulator")."
[ -n "$test_device" ] || echo "Not a test device (no --wipe): the device tests only."

# The android CLI's helper holds UiAutomation, and the device tests then crash before they start ("Cannot call
# disconnect() while connecting UiAutomation"). Harmless where it isn't running.
sh am force-stop com.android.cli.interact.instrumentation >/dev/null 2>&1 || true

results=""
run() { # name, log file, then the command
    local name=$1 log="$out/$2"
    shift 2
    echo "== $name (log: $log)"
    if "$@" >"$log" 2>&1; then
        results="$results  pass  $name"$'\n'
        echo "   passed"
    else
        results="$results  FAIL  $name ($log)"$'\n'
        echo "   FAILED: last lines of $log:"
        tail -15 "$log" | sed 's/^/     /'
    fi
}

# Closes what a reboot leaves over the home screen, which the next check's taps would hit instead: on OxygenOS the
# "Use USB for" dialog and a com.oplus.metis permission prompt. Back until the launcher has the focus, then Home.
to_home() {
    local home focus
    home=$(sh cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME |
        tail -1 | cut -d/ -f1)
    for _ in 1 2 3 4 5; do
        focus=$(sh dumpsys window | grep -m1 mCurrentFocus || true)
        case $focus in *"$home"/*) break ;; esac
        sh input keyevent KEYCODE_BACK
        sleep 1
    done
    sh input keyevent KEYCODE_HOME
}

run "device tests" device-tests.log ./gradlew connectedDebugAndroidTest
if [ -n "$test_device" ]; then
    run "reboot test, locked" reboot-test.log bash scripts/reboot-test.sh --pin
    to_home
    run "release smoke test" release-smoke-test.log bash scripts/release-smoke-test.sh --wipe
    # Nothing the checks set may ring later.
    sh am force-stop com.ytalarm >/dev/null 2>&1 || true
    sh pm clear com.ytalarm >/dev/null 2>&1 || true
fi

echo
echo "Summary ($ANDROID_SERIAL):"
printf '%s' "$results"
if grep -q FAIL <<<"$results"; then exit 1; fi
