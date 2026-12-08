#!/usr/bin/env bash
# Checks that the daily alarm is set again after a reboot (RebootDeviceTest): sets it, reboots the
# device, waits for it to start, and checks Android has the alarm again. Your own alarm setting is
# put back afterwards.
#
#     bash scripts/reboot-test.sh          any device; unlock a phone with a PIN after the reboot
#     bash scripts/reboot-test.sh --pin    emulator (a device with no lock of its own) only
#
# --pin sets a PIN first and leaves the device locked after the reboot, the way a phone is after
# an overnight update: before the first unlock the app must still set the alarm, and it must ring.
# The alarm is set a few minutes ahead, and the script waits for it. The PIN is removed at the end,
# also when the test fails. On a device that already has a lock, setting the PIN fails and the
# script stops.
#
# This REBOOTS the device. With more than one connected, pick one: ANDROID_SERIAL=emulator-5554.
set -euo pipefail
export MSYS_NO_PATHCONV=1 # Git Bash on Windows: don't rewrite the device's paths

cd "$(dirname "$0")/.."

pin=""
[ "${1:-}" = --pin ] && pin=1357

. scripts/lib.sh
find_adb
sh() { "$adb" shell "$@" | tr -d '\r'; }
# Output is searched in a variable, never as "command | grep -q": with pipefail, grep -q stopping at its first match
# makes the command fail on the closed pipe, and a match would count as none.
has() { grep -qE "$1" <<<"$2"; }
# When this app's alarms are due (epoch millis), comma-separated, from dumpsys alarm; "none" if there are none.
# Read here, before an instrumented run force-stops the app: on Android 13 that cancels its alarms.
app_alarms() {
    local found
    found=$(grep -oE 'origWhen [0-9]+ whenElapsed -?[0-9]+ com\.ytalarm\}' <<<"$(sh dumpsys alarm)" | awk '{print $2}' | paste -sd, - || true)
    echo "${found:-none}"
}

instrument() { # phase, then extra "-e name value" arguments
    local phase=$1 out
    shift
    out=$("$adb" shell am instrument -w -e reboot "$phase" "$@" \
        -e class "com.ytalarm.RebootDeviceTest#${phase}Reboot" \
        com.ytalarm.test/androidx.test.runner.AndroidJUnitRunner | tr -d '\r')
    echo "$out" | grep -v '^$'
    last_out=$out
    grep -q '^OK (1 test)' <<<"$out"
}

wait_for_boot() {
    "$adb" wait-for-device
    until [ "$(sh getprop sys.boot_completed)" = 1 ]; do sleep 2; done
    # Wait until the app has been told about the boot. Starting the test earlier force-stops the
    # app, and a stopped app never receives the boot broadcast (seen on the emulator).
    sh am wait-for-broadcast-idle >/dev/null 2>&1 || sleep 30
}

lock_was_disabled=""
remove_pin() {
    [ -n "$lock_was_disabled" ] || return 0
    # Unlock by typing the PIN: that's what unlocks the phone's storage and sends BOOT_COMPLETED.
    sh input keyevent WAKEUP
    sh input keyevent 82 # swipe up to the PIN pad
    sleep 1
    sh input text "$pin"
    sh input keyevent 66 # Enter
    for _ in $(seq 30); do
        [ "$(sh am get-started-user-state 0)" = RUNNING_UNLOCKED ] && break
        sleep 1
    done
    sh locksettings clear --old "$pin" >/dev/null || true
    sh wm dismiss-keyguard >/dev/null || true
    sh am wait-for-broadcast-idle >/dev/null 2>&1 || sleep 30
    [ "$lock_was_disabled" = true ] && sh locksettings set-disabled true >/dev/null
    lock_was_disabled=""
    echo "PIN removed."
}
trap remove_pin EXIT

echo "Installing the app and its tests..."
./gradlew -q installDebug installDebugAndroidTest
# Open the app once, as a user would. After its data is cleared (pm clear) an app is "stopped" and gets no
# broadcasts, the boot ones included, until one of its activities is opened; instrumenting it doesn't count.
# Seen on the OnePlus 2026-12-08: no BOOT line in the log, no alarm before the first unlock.
sh monkey -p com.ytalarm -c android.intent.category.LAUNCHER 1 >/dev/null
sleep 3
sh input keyevent HOME

ahead=()
if [ -n "$pin" ]; then
    echo "Setting PIN $pin..."
    disabled=$(sh locksettings get-disabled)
    sh locksettings set-disabled false >/dev/null
    if ! has "set to" "$(sh locksettings set-pin "$pin")"; then
        [ "$disabled" = true ] && sh locksettings set-disabled true >/dev/null
        echo "Couldn't set a PIN: the device has a lock of its own. Use --pin on the emulator only."
        exit 1
    fi
    lock_was_disabled=$disabled
    ahead=(-e ringInMinutes 3)
fi

echo "Setting the daily alarm..."
# ${a[@]+...}: an empty array is "unbound" to set -u in bash 3.2 (macOS).
instrument before ${ahead[@]+"${ahead[@]}"}
# Whether a saved video should play when it rings (RebootDeviceTest reports it), or the tone.
expect=$(grep -o 'expect=[a-z]*' <<<"$last_out" | head -1 | cut -d= -f2)

echo "Rebooting..."
"$adb" reboot
wait_for_boot
echo "Booted."

failed=""
if [ -n "$pin" ]; then
    echo "Still locked, never unlocked since the reboot. Checking the alarm is set..."
    if has 'origWhen [0-9]+ whenElapsed -?[0-9]+ com\.ytalarm\}' "$(sh dumpsys alarm)"; then
        echo "  set."
    else
        echo "  NOT set: the app didn't set its alarm before the first unlock."
        failed=1
    fi
    echo "Waiting for it to ring (up to 5 minutes)..."
    rang=""
    for _ in $(seq 60); do
        if has 'ServiceRecord.*AlarmService' "$(sh dumpsys activity services com.ytalarm)"; then
            rang=1
            break
        fi
        sleep 5
    done
    if [ -n "$rang" ]; then
        sleep 8
        # Five looks a second apart: the video's sound pauses for a moment now and then (seen around
        # dumpsys and uiautomator calls), and one look can land in that moment.
        started=""
        for _ in 1 2 3 4 5; do
            started+=$(sh dumpsys audio | grep 'state:started' || true)$'\n'
            sleep 1
        done
        echo "  ringing. Playing as an alarm:"
        grep -o 'usage=USAGE_[A-Z_]*' <<<"$started" | sort -u | sed 's/^/    /' || true
        if ! grep -q 'usage=USAGE_ALARM' <<<"$started"; then
            echo "  NOT making a sound."
            failed=1
        elif grep -q 'usage=USAGE_ALARM content=CONTENT_TYPE_MOVIE' <<<"$started"; then
            echo "  The saved video is playing." # its sound plays as an alarm (VideoPlayer)
        elif [ "$expect" = video ]; then
            echo "  The tone is playing, but a saved video should have."
            failed=1
        else
            echo "  The tone is playing (no saved video for the alarm, so it can't play before the first unlock)."
        fi
        # The ring screen is Compose, whose androidx.startup setup doesn't run before the first unlock:
        # check it drew its buttons over the lock screen.
        # /data/local/tmp: the shared storage (/sdcard) is locked until the first unlock.
        sh uiautomator dump /data/local/tmp/ring.xml >/dev/null 2>&1 || true
        if has 'text="Snooze [0-9]* min"' "$(sh cat /data/local/tmp/ring.xml)"; then
            echo "  The ring screen shows its buttons."
        else
            echo "  The ring screen did NOT show its buttons."
            failed=1
        fi
        # STOP, tapped on the ring screen. Not a force stop: on Android 13 that also cancels tomorrow's alarm,
        # which the ring has just set.
        # The STOP button's bounds, "[x1,y1][x2,y2]": the last four numbers of its node.
        stop=$(grep -oE 'text="STOP"[^>]*bounds="[^"]*"' <<<"$(sh cat /data/local/tmp/ring.xml)" \
            | grep -oE '[0-9]+' | tail -4 | paste -sd' ' - || true)
        if [ -n "$stop" ]; then
            read -r x1 y1 x2 y2 <<<"$stop"
            sh input tap $(((x1 + x2) / 2)) $(((y1 + y2) / 2))
            for _ in $(seq 10); do
                has 'ServiceRecord.*AlarmService' "$(sh dumpsys activity services com.ytalarm)" || break
                sleep 1
            done
        fi
        if has 'ServiceRecord.*AlarmService' "$(sh dumpsys activity services com.ytalarm)"; then
            echo "  Couldn't tap STOP: force-stopping it (on Android 13 that also cancels tomorrow's alarm)."
            sh am force-stop com.ytalarm
        else
            echo "  Stopped with STOP."
        fi
    else
        echo "  did NOT ring before the first unlock."
        failed=1
    fi
    remove_pin
fi

echo "Checking the alarm was set again..."
if ! instrument after -e scheduled "$(app_alarms)"; then
    failed=1
fi
if [ -n "$failed" ]; then
    echo "FAIL: see above."
    exit 1
fi
echo "PASS: the daily alarm survived the reboot."
