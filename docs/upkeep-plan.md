# Dependency upkeep

Plan written 2026-12-08, from the tech debt review. Nothing built yet. Independent of the other plans.

## Why

Dependabot keeps most versions moving (weekly, one grouped PR, actions pinned by commit). Three things it doesn't
cover need a person to remember them:

- **The bundled yt-dlp** (`app/ytdlp.properties`). It only moves when someone runs
  `scripts/update-bundled-ytdlp.sh`. The app updates yt-dlp itself at runtime (weekly, signature-checked), so an
  old pin doesn't break existing installs. But a fresh install starts with it, and a stale pin is why the first
  download on a new phone tends to fail with a 403 before the app updates itself.
- **youtubedl-android** gets its own Dependabot PR, but merging one safely needs a release build checked by hand
  (keep rules, the folder `YtDlpUpdater` writes into). That's written down only in a comment in
  `gradle/libs.versions.toml`.
- **The Compose compiler plugin** has to match the Kotlin that AGP has built in, so Dependabot is told to skip it
  (`.github/dependabot.yml`). When an AGP update moves its built-in Kotlin, someone has to move the plugin too, and
  nothing points that out.

## Decisions

- **A scheduled workflow proposes the yt-dlp pin**, the same way Dependabot proposes versions: a PR to review,
  never a merge. It runs the existing script, so the signature check stays the one the script already does.
- **The workflow runs the checks itself.** A PR opened with the workflow's own `GITHUB_TOKEN` doesn't trigger
  other workflows (GitHub's rule, to prevent loops), so `ci.yml` won't run on it. The workflow runs
  `./gradlew test lint assembleRelease` before opening the PR and says in the PR whether they passed. The other
  ways round this (a personal token, or a GitHub App) are a secret to keep for little gain.
- **The release smoke test stays manual.** It needs an emulator and YouTube, which CI doesn't have. The PR's
  description says to run it before merging.
- **Runbooks go in README**, under a new "Updating dependencies" section, not in a plan that will be marked done.
  They're for every future update.

## Steps

### 1. `.github/workflows/ytdlp-pin.yml`

- `on: schedule` (weekly, a day after Dependabot's run) and `workflow_dispatch`.
- `permissions: contents: write, pull-requests: write`. The repository setting "Allow GitHub Actions to create
  and approve pull requests" must be on (Settings → Actions → General): the user turns it on; the workflow can't.
- Steps: checkout, JDK 25, Gradle (the same three actions as `ci.yml`, pinned to the same commit SHAs with
  their version comments), then `bash scripts/update-bundled-ytdlp.sh`. If `app/ytdlp.properties` didn't change,
  stop. Otherwise run `./gradlew test lint assembleRelease`, commit to a branch `ytdlp/<version>`, and
  `gh pr create` with a body that says:
  - the version, and the link to its release notes
  - the check results (passed or failed, with the failing task)
  - "Before merging: run `scripts/release-smoke-test.sh` on the emulator."
- If a branch for that version already exists, do nothing, so a PR left open isn't opened again each week.
- The script needs `gpg`, `curl` and `unzip`, all on `ubuntu-latest`.

### 2. README "Updating dependencies"

Checklists for the updates that need more than green CI:

- **youtubedl-android** (its own Dependabot PR): read the release notes for changes to where it unpacks yt-dlp
  (`YtDlpUpdater` writes into that folder) and for new reflection (R8 keep rules in `app/proguard-rules.pro`).
  Then on the PR's branch: `scripts/release-smoke-test.sh` on the emulator. Merge only if it passes.
- **AGP** (in Dependabot's grouped PR): look up the Kotlin version the new AGP has built in (its release notes).
  If it changed, move `kotlin` in `gradle/libs.versions.toml` to match (it sets the Compose compiler plugin)
  in the same PR, and update the comment there.
- **media3, WorkManager, Bouncy Castle**: `scripts/release-smoke-test.sh` before merging, as README's tests section
  already says. List them here too, so the reasons are all in one place.
- **The bundled yt-dlp** (step 1's PR, or by hand with the script): the smoke test, then merge.
- **targetSdk**: never moved by Dependabot. Move it on purpose, once a year or when a new Android version is on the
  phone, after reading that version's behavior changes for alarms, foreground services, full-screen intents and
  notifications. Those change almost every year.

### 3. Point the comments at README

`gradle/libs.versions.toml`'s comments for `youtubedl` and `kotlin`, and `.github/dependabot.yml`'s comments, say
"see README, Updating dependencies" instead of repeating the steps.

## Checks

- Run the workflow by hand (`workflow_dispatch`) once while the pin is current: it should stop without a PR.
- To see the PR path without waiting for a release: on a scratch branch, set `app/ytdlp.properties` to the
  previous release, run the workflow on that branch, see the PR it opens, then close it and delete the branches.
- README renders (headings, lists).

## Status

Nothing built yet.
