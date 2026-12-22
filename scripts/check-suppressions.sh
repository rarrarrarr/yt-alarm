#!/usr/bin/env bash
# Finds suppressions that no longer suppress anything. Each name in an @Suppress or @SuppressLint in the Kotlin
# code, and each check lint is told to skip (`disable +=` in app/build.gradle.kts), is taken out on its own, the
# code is checked without it, and it's put back. One that changes nothing is listed: delete it, with the comment
# that explains it.
#
#     bash scripts/check-suppressions.sh
#
# How each is checked:
#   - a Kotlin compiler warning (an UPPER_CASE name, as DEPRECATION): its file's source set is compiled again in
#     full, and it's needed if the file then has more warnings ("w:" lines) than with it. Warnings don't fail the
#     build, so they're counted.
#   - a lint check (a CamelCase name, as BatteryLife) in app/src/main, or a disabled one: needed if lint fails
#     without it (lint fails on any warning).
#   - a lint check suppressed in test code: lint doesn't check tests, so it's listed as not checked.
#   - a disabled check that reports newer releases (GradleDependency, NewerVersionAvailable...; release_checks
#     below): not checked, and listed on its own. It fails only while an update is out, so it would show as not
#     needed whenever none is, though the line must stay.
#
# Slow: a full compile or a lint run for each, about a minute apiece. Run it now and then, as after a batch of
# library updates. Every file is put back as it was, on Ctrl-C too; if the script is killed outright, `git diff`
# shows the one left changed. An annotation spread over several lines isn't found. Exits 1 if any isn't needed.
set -euo pipefail
cd "$(dirname "$0")/.."

out=build/check-suppressions # Gradle's output and the file being changed's copy
mkdir -p "$out"
log="$out/gradle.log"
backup="$out/backup"

# The file changed right now, put back on exit.
current=""
restore() {
    if [ -n "$current" ]; then
        cp "$backup" "$current"
        current=""
    fi
}
trap restore EXIT
trap 'restore; exit 130' INT TERM

# KSP's incremental mode off: changing the app's code then compiling its tests leaves KSP's snapshot behind
# ("Number of loaded files in snapshots differs").
gradle() { ./gradlew --console=plain -Pksp.incremental=false "$@" >"$log" 2>&1 </dev/null; }

compile_task() {
    case $1 in
        app/src/main/*) echo :app:compileDebugKotlin ;;
        app/src/test/*) echo :app:compileDebugUnitTestKotlin ;;
        app/src/androidTest/*) echo :app:compileDebugAndroidTestKotlin ;;
        *) echo "" ;;
    esac
}

# How many compiler warnings Gradle's output $1 has for file $2.
warnings_in() { grep -c "^w: .*/$(basename "$2"):" "$1" || true; }

# Takes name $3 out of the annotation or `disable +=` on line $2 of file $1: just the name if others share it,
# else the annotation, else the whole line. Fails if the line doesn't change.
take_out() {
    current=$1
    cp "$1" "$backup"
    perl -i -pe 'BEGIN { $n = shift; $x = shift }
        if ($. == $n) {
            s/,\s*"\Q$x\E"// or s/"\Q$x\E"\s*,\s*// or s/\@(?:file:)?Suppress(?:Lint)?\(\s*"\Q$x\E"\s*\)[ \t]*// or $_ = "\n";
        }' "$2" "$3" "$1"
    ! cmp -s "$1" "$backup"
}

# Every suppression, as file|line|name.
list="$out/suppressions"
: >"$list"
git grep -nE '@(file:)?Suppress(Lint)?\(' -- 'app/src/*.kt' | while IFS= read -r hit; do
    file=${hit%%:*}
    rest=${hit#*:}
    line=${rest%%:*}
    text=${rest#*:}
    for name in $(printf '%s\n' "$text" | perl -ne 'print "$1\n" while /\@(?:file:)?Suppress(?:Lint)?\(([^)]*)\)/g' |
        grep -oE '"[^"]+"' | tr -d '"'); do
        echo "$file|$line|$name" >>"$list"
    done
done
grep -nE '^[[:space:]]*disable \+=' app/build.gradle.kts | while IFS= read -r hit; do
    line=${hit%%:*}
    for name in $(printf '%s\n' "${hit#*:}" | grep -oE '"[^"]+"' | tr -d '"'); do
        echo "app/build.gradle.kts|$line|$name" >>"$list"
    done
done
echo "$(wc -l <"$list" | tr -d ' ') suppressions to check (Gradle's output: $log)"

# Disabled checks that report newer releases, not problems in the code.
release_checks=" AndroidGradlePluginVersion GradleDependency NewerVersionAvailable OldTargetApi "

needed=""
unneeded=""
unchecked=""
release=""
lint_checked_before=""
while IFS='|' read -r file line name <&3; do
    where="$file:$line $name"
    printf '%s ... ' "$where"
    if [ "$file" = app/build.gradle.kts ] && [[ $release_checks == *" $name "* ]]; then
        echo "not checked (reports newer releases)"
        release="$release  $where"$'\n'
        continue
    fi
    if [[ $name =~ ^[A-Z][A-Z0-9_]*$ ]]; then
        task=$(compile_task "$file")
        if [ -z "$task" ]; then
            echo "not checked (no source set)"
            unchecked="$unchecked  $where: not in a source set this knows"$'\n'
            continue
        fi
        # The warnings with every suppression in place, once per source set.
        base="$out/base${task//:/_}.log"
        if [ ! -f "$base" ]; then
            gradle "$task" --rerun || { echo; echo "$task fails as it is: see $log" >&2; exit 2; }
            cp "$log" "$base"
        fi
        take_out "$file" "$line" "$name" || { echo "couldn't take it out"; unchecked="$unchecked  $where: couldn't take it out"$'\n'; restore; continue; }
        if gradle "$task" --rerun; then
            if [ "$(warnings_in "$log" "$file")" -gt "$(warnings_in "$base" "$file")" ]; then
                result=needed
            else
                result=unneeded
            fi
        else
            result=needed # it doesn't compile without it
        fi
        restore
    elif [ "$file" = app/build.gradle.kts ] || [[ $file == app/src/main/* ]]; then
        if [ -z "$lint_checked_before" ]; then
            gradle :app:lintDebug || { echo; echo "lint fails as it is: see $log" >&2; exit 2; }
            lint_checked_before=1
        fi
        take_out "$file" "$line" "$name" || { echo "couldn't take it out"; unchecked="$unchecked  $where: couldn't take it out"$'\n'; restore; continue; }
        if gradle :app:lintDebug; then result=unneeded; else result=needed; fi
        restore
    else
        echo "not checked (lint doesn't check tests)"
        unchecked="$unchecked  $where: lint doesn't check test code"$'\n'
        continue
    fi
    echo "$result"
    if [ "$result" = needed ]; then needed="$needed  $where"$'\n'; else unneeded="$unneeded  $where"$'\n'; fi
done 3<"$list"

echo
[ -n "$needed" ] && printf 'Still needed:\n%s' "$needed"
[ -n "$unchecked" ] && printf 'Not checked:\n%s' "$unchecked"
[ -n "$release" ] && printf 'Kept on purpose, not checked (they report newer releases):\n%s' "$release"
if [ -n "$unneeded" ]; then
    printf 'NOT NEEDED (nothing changed without it):\n%s' "$unneeded"
    exit 1
fi
echo "Every suppression checked is still needed."
