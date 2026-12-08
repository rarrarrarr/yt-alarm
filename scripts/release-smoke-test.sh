#!/usr/bin/env bash
# Checks the release build itself, as R8 shrank it, on the code R8 can break: what libraries reach by
# reflection, which the unit and device tests (debug builds, no R8) never see. Installs the signed release
# APK, starts the app from scratch, and checks:
#
#   - a video downloads: youtubedl-android unpacks Python (Apache Commons Compress) and reads the video's
#     details (Jackson), run by WorkManager
#   - "Test in 10 s" rings and the saved video plays (media3 ExoPlayer)
#   - yt-dlp updates itself: the OpenPGP signature check (Bouncy Castle). The app bundles the latest stable
#     yt-dlp (app/ytdlp.properties), so nothing would update on its own: the script adds a video that doesn't
#     exist, and when it fails to download, the app falls back to the nightly yt-dlp, checking its signature.
#     That video becomes the wake-up video, so this comes last.
#   - the app didn't crash
#
#     bash scripts/release-smoke-test.sh           an emulator
#     bash scripts/release-smoke-test.sh --wipe    a phone whose app data may be lost (a test phone)
#
# It CLEARS THE APP'S DATA (alarm, settings, saved videos) to start from scratch, so Python is unpacked and
# yt-dlp updated again. So it runs on an emulator, or on a phone only with --wipe. Needs the release signing key (README, "Signing") and internet over
# Wi-Fi, as the emulator has. With more than one device connected, pick one: ANDROID_SERIAL=emulator-5554.
# Run it before putting a release build on the phone, and on updates to the libraries above.
set -euo pipefail
export MSYS_NO_PATHCONV=1 # Git Bash on Windows: don't rewrite the device's paths

cd "$(dirname "$0")/.."

pkg=com.ytalarm
out="build/release-smoke-test" # Gradle's output and the ring screen's screenshots

. scripts/lib.sh
find_adb
sh() { "$adb" shell "$@" | tr -d '\r'; }
log() { sh logcat -d "$@"; }

# Output is searched in a variable, never as "command | grep -q" or "| head": with pipefail, grep or head
# stopping early makes the command before it fail on the closed pipe, and a match would count as none.
has() { grep -qE "$1" <<<"$2"; }
first() { local m; m=$(grep -oE "$1" <<<"$2" || true); echo "${m%%$'\n'*}"; }

failed=""
fail() { echo "  FAIL: $*"; failed=1; }
ok() { echo "  ok: $*"; }

screen() { # the screen's UI as XML
    # A dump taken while the screen changes (the keyboard opening) can come back empty: try again.
    local xml
    for _ in 1 2 3; do
        sh uiautomator dump /data/local/tmp/smoke.xml >/dev/null 2>&1 || true
        xml=$(sh cat /data/local/tmp/smoke.xml 2>/dev/null || true)
        has '<node' "$xml" && break
        sleep 1
    done
    echo "$xml"
}

tap() { # taps the first element whose text matches the regex; fails if there's none, after 3 tries
    local el b try
    for try in 1 2 3; do
        el=$(first "text=\"$1\"[^>]*bounds=\"\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]\"" "$(screen)")
        b=$(first '\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]' "$el" | tr '[],' '   ')
        if [ -n "$b" ]; then
            set -- $b
            sh input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 ))
            return 0
        fi
        [ "$try" = 3 ] || sleep 1
    done
    return 1
}

wait_for() { # seconds, then a command; true once the command succeeds
    local secs=$1
    shift
    for _ in $(seq "$secs"); do
        "$@" && return 0
        sleep 1
    done
    return 1
}

worker_done() { has "Worker result .*class=$pkg\\.$1" "$(log -s WM-WorkerWrapper)"; }
top_activity() { first 'topResumedActivity=[^ ]+ [^ ]+ [^ ]+' "$(sh dumpsys activity activities)"; }
ringing() { has RingActivity "$(top_activity)"; }
open_app() { sh am start -n $pkg/.ui.main.MainActivity >/dev/null 2>&1; }

ytdlp_status() { # Settings' yt-dlp lines, from the main screen; goes back to it. Up to 3 tries.
    local text
    for _ in 1 2 3; do
        text=$(ytdlp_status_once || true)
        if [ -n "$text" ]; then
            echo "$text"
            return 0
        fi
        open_app # back to the main screen, wherever the try left off
        sleep 2
    done
    return 1
}

ytdlp_status_once() {
    local text
    tap Settings || return 1
    sleep 2
    sh input swipe 540 1800 540 400 300 # down to yt-dlp, near the end
    sleep 1
    text=$(first 'text="yt-dlp [^"]*"' "$(screen)" | cut -d'"' -f2)
    text=${text//&#10;/$'\n'} # the XML's line breaks (sed's \n works with GNU sed only)
    sh input keyevent BACK
    sleep 2
    echo "$text"
}

# A video ID that's well formed but, as far as anyone knows, belongs to no video.
missing_video=Zq9_nOtReAl

wipe=""
[ "${1:-}" = --wipe ] && wipe=1
if [ -z "$wipe" ] && [ "$(sh getprop ro.kernel.qemu)" != 1 ] && [ "$(sh getprop ro.boot.qemu)" != 1 ]; then
    echo "Not an emulator. This clears the app's data (alarm, settings, saved videos). On a phone where"
    echo "that's fine (a test phone, never your own), run it with --wipe."
    exit 1
fi

echo "Installing the release build..."
mkdir -p "$out"
if ! ./gradlew -q installRelease >"$out/gradle.log" 2>&1; then
    cat "$out/gradle.log"
    echo "Couldn't install. Without the signing key there's no installRelease (README, \"Signing\");"
    echo "an emulator with a build signed by another key needs: adb uninstall $pkg"
    exit 1
fi
version=$(first 'versionName=[^ ]+' "$(sh dumpsys package $pkg)")
version=${version#versionName=}
echo "Testing $version."

echo "Clearing the app's data and starting it..."
sh pm clear $pkg >/dev/null
sh pm grant $pkg android.permission.POST_NOTIFICATIONS
# Display over other apps, so the test alarm opens the ring screen rather than a banner.
sh appops set $pkg SYSTEM_ALERT_WINDOW allow
"$adb" logcat -c
"$adb" logcat -b crash -c
open_app

echo "Waiting for the yt-dlp check and the wake-up video's download (up to 5 minutes)..."
wait_for 300 worker_done ytdlp.YtDlpCheckWorker || fail "the yt-dlp check never finished"
wait_for 300 worker_done videos.DownloadWorker || fail "the download never finished (no Wi-Fi?)"
workers=$(log -s WM-WorkerWrapper)
if has "threw an exception" "$workers"; then
    fail "a worker crashed:"
    grep -A12 "threw an exception" <<<"$workers" | sed 's/^/    /'
fi

echo "Checking the main screen..."
open_app
sleep 3
main=$(screen)
saved=$(first 'text="Saved for offline[^"]*"' "$main")
if [ -n "$saved" ]; then
    ok "the video was saved ($(cut -d'"' -f2 <<<"$saved"))"
else
    fail "the video wasn't saved. The screen says:"
    grep -oE 'text="[^"]+"' <<<"$main" | cut -d'"' -f2 | sed 's/^/    /'
fi

echo "Checking yt-dlp in Settings..."
ytdlp=$(ytdlp_status || true)
sed 's/^/    /' <<<"$ytdlp"
if [ -z "$ytdlp" ]; then
    fail "couldn't find yt-dlp's status in Settings"
elif has "couldn't be verified|Update failed|Couldn't check" "$ytdlp"; then
    fail "a yt-dlp update failed"
elif has '^The version that came with the app' "$ytdlp"; then
    ok "the first download used the yt-dlp the app bundles"
else
    ok "yt-dlp was updated: a newer stable than the bundled one is out (scripts/update-bundled-ytdlp.sh)"
fi

echo "Ringing with \"Test in 10 s\"..."
"$adb" logcat -c
if tap "Test in 10 s"; then
    if wait_for 30 ringing; then
        sleep 5 # let the video start
        "$adb" exec-out screencap -p >"$out/ring-1.png"
        sleep 3
        "$adb" exec-out screencap -p >"$out/ring-2.png"
        played=$(log)
        if ! has 'ExoPlayerImpl: Init' "$played"; then
            fail "the saved video's player didn't start (streaming instead?)"
        elif has 'PlaybackException|ExoPlayerImplInternal: Playback error' "$played"; then
            fail "the player reported an error:"
            grep -E 'PlaybackException|Playback error' <<<"$played" | sed 's/^/    /'
        elif cmp -s "$out/ring-1.png" "$out/ring-2.png"; then
            fail "the picture didn't change in 3 s: the video isn't playing ($out/)"
        else
            ok "the saved video plays (frames 3 s apart differ: $out/)"
        fi
        tap STOP || sh am force-stop $pkg
    else
        fail "the ring screen didn't open; showing: $(top_activity)"
        sh am force-stop $pkg
    fi
else
    fail "couldn't find \"Test in 10 s\""
fi

echo "Adding a video that doesn't exist, so yt-dlp updates to nightly (up to 5 minutes)..."
open_app
couldnt_save() { has 'text="Couldn.t save' "$(screen)" || { sleep 4; false; }; }
# Each waits for what it taps rather than a fixed time: on a busy emulator the picker can take seconds to open,
# the first time Compose draws it.
if wait_for 20 tap Change && wait_for 20 tap "Paste a YouTube link"; then
    sh input text "$missing_video"
    wait_for 10 tap Add || true
    sleep 1
    sh input keyevent BACK # the keyboard
    sleep 1
    sh input keyevent BACK # the picker
    if wait_for 60 couldnt_save; then
        ytdlp=$(ytdlp_status || true)
        sed 's/^/    /' <<<"$ytdlp"
        if has "couldn't be verified|Update failed" "$ytdlp"; then
            fail "the yt-dlp update failed (\"signature doesn't match\": R8 may have broken Bouncy Castle)"
        elif has '\(nightly\)' "$ytdlp" && has '^Updated ' "$ytdlp"; then
            ok "yt-dlp updated to nightly, signature checked"
        else
            echo "  NOT CHECKED: no nightly newer than the installed yt-dlp, so the signature check didn't run."
        fi
    else
        fail "the missing video never failed to save. The screen says:"
        grep -oE 'text="[^"]+"' <<<"$(screen)" | cut -d'"' -f2 | sed 's/^/    /'
    fi
else
    fail "couldn't add a video in the picker"
fi

echo "Checking for crashes..."
crash=$(log -b crash)
crash=$(grep -A20 "Process: $pkg" <<<"$crash" || true)
if [ -n "$crash" ]; then
    fail "the app crashed:"
    sed 's/^/    /' <<<"$crash"
else
    ok "no crashes"
fi

if [ -n "$failed" ]; then
    echo "FAIL: $version, see above. R8 problems show as missing classes or constructors: add a keep rule"
    echo "to app/proguard-rules.pro (mapping: mappings/$version-mapping.txt)."
    exit 1
fi
echo "PASS: $version"
