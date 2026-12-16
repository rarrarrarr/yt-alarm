#!/usr/bin/env bash
# Prints the NFC test app's log file from every connected phone (or only ANDROID_SERIAL's).
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
. "$here/../../scripts/lib.sh"
find_adb

if [ -n "${ANDROID_SERIAL:-}" ]; then
    serials=$ANDROID_SERIAL
else
    serials=$("$adb" devices | awk 'NR > 1 && $2 == "device" { print $1 }')
fi
for s in $serials; do
    model=$("$adb" -s "$s" shell getprop ro.product.model | tr -d '\r')
    echo "===== $model ($s)"
    # Device-protected storage, like the alarm's own data. MSYS_NO_PATHCONV: Git Bash would rewrite the path.
    MSYS_NO_PATHCONV=1 "$adb" -s "$s" shell run-as com.ytalarm.nfctest \
        cat /data/user_de/0/com.ytalarm.nfctest/files/nfc-log.txt 2>/dev/null || echo "(no log yet)"
done
