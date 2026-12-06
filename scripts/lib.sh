# Shared by the scripts here (source it). Written for any bash 3.2 or later: Git Bash on Windows, macOS (whose bash
# is 3.2) and Linux, so GNU-only options are avoided.

# Sets $adb: the one on PATH, or else in the Android SDK, at ANDROID_HOME (or ANDROID_SDK_ROOT) or where Android
# Studio puts it on Windows, macOS or Linux.
find_adb() {
    adb=adb
    command -v adb >/dev/null && return 0
    local sdk
    for sdk in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}" "${LOCALAPPDATA:-}/Android/Sdk" \
        "$HOME/Library/Android/sdk" "$HOME/Android/Sdk"; do
        # Git Bash also finds adb.exe as adb.
        if [ -n "$sdk" ] && [ -x "$sdk/platform-tools/adb" ]; then
            adb="$sdk/platform-tools/adb"
            return 0
        fi
    done
    echo "Can't find adb: put the Android SDK's platform-tools on PATH, or set ANDROID_HOME to the SDK." >&2
    exit 1
}

# A file's SHA-256: sha256sum on Linux and Git Bash, shasum on macOS.
sha256_of() {
    if command -v sha256sum >/dev/null; then
        sha256sum "$1" | cut -d' ' -f1
    else
        shasum -a 256 "$1" | cut -d' ' -f1
    fi
}
