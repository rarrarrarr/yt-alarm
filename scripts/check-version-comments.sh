#!/usr/bin/env bash
# Finds text that names a library or tool at a version other than the one the build uses. Comments and docs that
# give a reason tied to a version ("no getter replacement in Robolectric 4.18") may stop being true once
# Dependabot moves that version on. The versions come from gradle/libs.versions.toml and the Gradle wrapper. Each
# line it lists is worth a read: the reason may be gone, or the text may only need the new version.
#
#     bash scripts/check-version-comments.sh
#
# A name is a catalog key ("robolectric", "compose bom" for compose-bom) or one of the other names below, in any
# case, followed by a version. A shorter version covers its patches (4.18 matches 4.18.1); one ending in "+" is a
# minimum, listed only if the build's is older. Exits 1 if anything is found.
set -euo pipefail
cd "$(dirname "$0")/.."

# Other names for a catalog key, as key=name.
other_names="agp=AGP
agp=Android Gradle Plugin
work=WorkManager
youtubedl=youtubedl-android
media3=ExoPlayer
compose-bom=Compose BOM"

# Every name with the build's version, a tab between, lower case.
table=$(mktemp)
trap 'rm -f "$table"' EXIT
versions=$(awk '/^\[/ { s = ($0 == "[versions]") }
    s && /^[a-z0-9-]+ *= *"/ { v = $0; sub(/^[^"]*"/, "", v); sub(/".*/, "", v); print $1 "=" v }' gradle/libs.versions.toml)
gradle=$(grep -oE 'gradle-[0-9.]+-' gradle/wrapper/gradle-wrapper.properties | sed 's/^gradle-//; s/-$//')
versions="$versions"$'\n'"gradle=$gradle"
while IFS='=' read -r key version; do
    names="$key"$'\n'"${key//-/ }"$'\n'"$(printf '%s\n' "$other_names" | sed -n "s/^$key=//p")"
    printf '%s\n' "$names" | tr '[:upper:]' '[:lower:]' | sort -u | while IFS= read -r name; do
        if [ -n "$name" ]; then printf '%s\t%s\n' "$name" "$version"; fi
    done
done <<<"$versions" >"$table"

awk_program='
function cmp(a, b,   x, y, i, na, nb, n) {
    na = split(a, x, "."); nb = split(b, y, "."); n = na > nb ? na : nb
    for (i = 1; i <= n; i++) {
        if ((x[i] + 0) < (y[i] + 0)) return -1
        if ((x[i] + 0) > (y[i] + 0)) return 1
    }
    return 0
}
function stale(cited, build, atleast) {
    if (atleast) return cmp(build, cited) < 0
    return !(build == cited || index(build, cited ".") == 1)
}
BEGIN {
    while ((getline row < table) > 0) { split(row, f, "\t"); n++; name[n] = f[1]; ver[n] = f[2] }
    found = 0
}
# The versions themselves.
FILENAME ~ /libs\.versions\.toml$/ && /^[a-z0-9-]+ *= *"/ { next }
FILENAME ~ /gradle-wrapper\.properties$/ { next }
{
    l = tolower($0)
    for (i = 1; i <= n; i++) {
        from = 1
        while ((p = index(substr(l, from), name[i])) > 0) {
            p += from - 1
            from = p + 1
            if (p > 1 && substr(l, p - 1, 1) ~ /[a-z0-9_.-]/) continue
            rest = substr(l, p + length(name[i]))
            if (!match(rest, /^ v?[0-9]+(\.[0-9]+)+\+?/)) continue
            said = substr($0, p, length(name[i]) + RLENGTH)
            cited = substr(rest, 2, RLENGTH - 1)
            sub(/^v/, "", cited)
            atleast = sub(/\+$/, "", cited)
            if (stale(cited, ver[i], atleast)) {
                printf "%s:%d: says \"%s\", the build has %s\n", FILENAME, FNR, said, ver[i]
                found = 1
            }
        }
    }
}
END { exit found }
'

if git ls-files -z -- '*.kt' '*.kts' '*.toml' '*.md' '*.yml' '*.yaml' '*.xml' '*.pro' '*.sh' '*.py' '*.properties' |
    xargs -0 awk -v table="$table" "$awk_program"; then
    echo "No text names a version the build has moved on from."
else
    exit 1
fi
