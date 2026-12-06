#!/usr/bin/env bash
# Moves the yt-dlp the app bundles (app/ytdlp.properties) to the latest stable release, checked the way the
# app checks its own updates (YtDlpUpdater):
#   1. SHA2-256SUMS is signed by yt-dlp's key, the one in the app (app/src/main/res/raw/ytdlp_signing_key.asc),
#      with fingerprint AC0CBBE6848D6A873464AF4E57CF65933B5A7581;
#   2. the downloaded yt-dlp has the checksum that file lists;
#   3. the version inside it is the release's name.
# Then it writes the version and checksum to app/ytdlp.properties. The build downloads that exact file and
# refuses any other (app/build.gradle.kts).
#
#     bash scripts/update-bundled-ytdlp.sh             the latest stable release
#     bash scripts/update-bundled-ytdlp.sh 2026.12.06  a given one
#
# Afterwards: run scripts/release-smoke-test.sh, then commit app/ytdlp.properties.
set -euo pipefail

cd "$(dirname "$0")/.."
. scripts/lib.sh

for tool in curl gpg unzip; do
    if ! command -v $tool >/dev/null; then
        echo "Needs $tool (macOS: brew install gnupg for gpg; Linux: your package manager)."
        exit 1
    fi
done

fingerprint=AC0CBBE6848D6A873464AF4E57CF65933B5A7581
key=app/src/main/res/raw/ytdlp_signing_key.asc
pin=app/ytdlp.properties

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

version=${1:-}
if [ -z "$version" ]; then
    release=$(curl -fsSL https://api.github.com/repos/yt-dlp/yt-dlp/releases/latest)
    version=$(grep -oE '"tag_name": *"[^"]+"' <<<"$release" | cut -d'"' -f4)
fi
if ! grep -qE '^[0-9]{4}\.[0-9]{2}\.[0-9]{2}(\.[0-9]+)?$' <<<"$version"; then
    echo "Unexpected release name \"$version\"."
    exit 1
fi
current=$( [ -f "$pin" ] && grep -E '^version=' "$pin" | cut -d= -f2 || true)
echo "Latest stable: $version (bundled now: ${current:-none})."

url=https://github.com/yt-dlp/yt-dlp/releases/download/$version
echo "Downloading $version..."
for f in SHA2-256SUMS SHA2-256SUMS.sig yt-dlp; do
    curl -fsSL -o "$work/$f" "$url/$f"
done

echo "Checking the signature..."
# Not chmod 700, which Windows can't do: gpg only warns, and the folder holds nothing but yt-dlp's public key.
mkdir "$work/gnupg"
gpg --homedir "$work/gnupg" --quiet --import "$key" 2>/dev/null
status=$(gpg --homedir "$work/gnupg" --status-fd 1 --verify "$work/SHA2-256SUMS.sig" "$work/SHA2-256SUMS" 2>/dev/null || true)
# VALIDSIG's last field is the primary key's fingerprint, whichever subkey signed.
if ! grep -qE "^\[GNUPG:\] VALIDSIG .* $fingerprint\$" <<<"$status"; then
    echo "SHA2-256SUMS isn't signed by yt-dlp's key ($fingerprint). Nothing changed."
    exit 1
fi

echo "Checking the checksum and the version inside..."
sums=$(cat "$work/SHA2-256SUMS")
sha=$(grep -E '^[0-9a-f]{64}  yt-dlp$' <<<"$sums" | cut -d' ' -f1 || true)
if [ -z "$sha" ] || [ "$(sha256_of "$work/yt-dlp")" != "$sha" ]; then
    echo "yt-dlp doesn't have the checksum SHA2-256SUMS lists. Nothing changed."
    exit 1
fi
# yt-dlp is a zip after a "#!" line, which unzip skips with a warning.
inside=$(unzip -p "$work/yt-dlp" yt_dlp/version.py 2>/dev/null || true)
inside=$(grep -oE "^__version__ = '[^']+'" <<<"$inside" | cut -d"'" -f2 || true)
if [ "$inside" != "$version" ]; then
    echo "The download is version ${inside:-unknown}, not $version. Nothing changed."
    exit 1
fi

cat >"$pin" <<EOF
# The yt-dlp the app bundles, in place of youtubedl-android's own, older one. The build downloads this stable
# release from GitHub and refuses it unless it has this SHA-256 (app/build.gradle.kts). Don't edit by hand:
# scripts/update-bundled-ytdlp.sh checks the release's signature and writes both.
version=$version
sha256=$sha
EOF
echo "Pinned yt-dlp $version ($sha) in $pin."
echo "Next: bash scripts/release-smoke-test.sh, then commit $pin."
