#!/usr/bin/env bash
# Finds names in the docs that the code no longer has. Each `Name`, `Name.member` or `function()` in backticks in a
# Markdown file is looked up in the code (app/, scripts/, .github/ and the Gradle files); one with a part the code
# doesn't have, but once had (git history), is listed with the commit that last changed it. That's a class,
# function or setting renamed or removed while a doc still says the old name. Names the code never had, such as
# Android's or a library's, or a plan's, aren't listed: the docs name many.
#
#     bash scripts/check-doc-names.sh
#
# Fast: a few seconds. Worth a run after renaming or removing something. Exits 1 if anything is found.
set -euo pipefail
cd "$(dirname "$0")/.."

# Where the code is, for git: these scripts are left out, as they name no code.
code=(app scripts .github build.gradle.kts settings.gradle.kts gradle ':!*.md' ':!scripts/check-*.sh')

# Parts already looked up: found in the code, or gone (as "name<tab>commit").
found_parts=$'\n'
gone_parts=$'\n'
never_parts=$'\n'

# Sets $since to the commit that last changed part $1 in the code if the code had it once and hasn't now; to
# nothing if the code has it or never had it. Not run as $(...): the lookups it saves would be lost.
gone_since() {
    local part=$1 line
    since=""
    case $found_parts in *$'\n'"$part"$'\n'*) return ;; esac
    case $never_parts in *$'\n'"$part"$'\n'*) return ;; esac
    line=$(printf '%s' "$gone_parts" | grep -m1 "^$part"$'\t' || true)
    if [ -n "$line" ]; then
        since=${line#*$'\t'}
        return
    fi
    if git grep -qw -e "$part" -- "${code[@]}"; then
        found_parts="$found_parts$part"$'\n'
        return
    fi
    # The last commit that changed how often it appears. -S matches inside longer names too (LOW_MEMORY in
    # REASON_LOW_MEMORY), so the whole word must have been in the code just before that commit, or at it.
    local sha
    sha=$(git log -S"$part" --format=%h -1 -- "${code[@]}")
    if [ -z "$sha" ] || ! { git grep -qw -e "$part" "$sha^" -- "${code[@]}" 2>/dev/null ||
        git grep -qw -e "$part" "$sha" -- "${code[@]}"; }; then
        never_parts="$never_parts$part"$'\n'
        return
    fi
    since="$sha ($(git log -1 --format=%ad --date=short "$sha"))"
    gone_parts="$gone_parts$part"$'\t'"$since"$'\n'
}

spans=$(mktemp)
trap 'rm -f "$spans"' EXIT
any=""
for doc in $(git ls-files -- '*.md'); do
    grep -noE '`[^`]+`' "$doc" >"$spans" || continue
    while IFS= read -r hit; do
        n=${hit%%:*}
        name=${hit#*:}
        name=${name#\`}
        name=${name%\`}
        name=${name#@}
        name=${name%()}
        [[ $name =~ ^[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)*$ ]] || continue
        # A file name, not code.
        if [[ $name == *.* ]]; then
            case ${name##*.} in
                json | jsonl | md | kt | kts | xml | yml | yaml | sh | py | properties | toml | txt | pro | pb | \
                    preferences_pb | apk | aab | asc | png | svg | jar | zip) continue ;;
            esac
        fi
        IFS=. read -r -a parts <<<"$name"
        for part in "${parts[@]}"; do
            gone_since "$part"
            if [ -n "$since" ]; then
                if [ "$part" = "$name" ]; then
                    echo "$doc:$n: \`$name\` isn't in the code; last changed in $since"
                else
                    echo "$doc:$n: \`$name\`: \`$part\` isn't in the code; last changed in $since"
                fi
                any=1
            fi
        done
    done <"$spans"
done

if [ -n "$any" ]; then
    exit 1
fi
echo "Every name in the docs that the code once had, it still has."
