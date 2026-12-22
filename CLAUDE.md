# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

YT Alarm: an Android alarm clock (Kotlin, Compose + Material 3, Hilt with KSP, minSdk 29) that rings with a YouTube
video, saved on the phone by yt-dlp (youtubedl-android) or streamed in a WebView, with a tone as the fallback. The
README explains features, build, signing and releases; [docs/decisions.md](docs/decisions.md) says why things are
built the way they are. Read the relevant decisions.md section before changing ringing, storage, threads or tests.

## Commands

```shell
./gradlew test                      # all unit + Robolectric tests, on the computer (what CI runs, with lint and assembleRelease)
./gradlew :app:testDebugUnitTest --tests com.ytalarm.alarm.SchedulingTest              # one class
./gradlew :app:testDebugUnitTest --tests 'com.ytalarm.alarm.SchedulingTest.someTest'   # one test
./gradlew lint                      # warningsAsErrors, no baseline: fix or disable with a reason in app/build.gradle.kts
./gradlew installDebug
./gradlew assembleRelease           # R8-shrunk; unsigned without the signing key
```

Device checks (need a connected phone; never in CI):

```shell
./gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.ytalarm.RingingDeviceTest
bash scripts/device-checks.sh          # device tests on any device
bash scripts/device-checks.sh --wipe   # test device only: also locked reboot test + release smoke test (clears app data, sets a PIN, reboots)
bash scripts/release-smoke-test.sh     # release build: needed after updating youtubedl-android, media3, WorkManager or Bouncy Castle
```

What an alarm did (any build, once unlocked): `adb shell cat /sdcard/Android/data/com.ytalarm/files/alarm-log.jsonl`
(in Git Bash, with `MSYS_NO_PATHCONV=1`). With more than one device, set `ANDROID_SERIAL`. Never use `--wipe` on a phone whose alarm someone relies on.

Staleness checks, run by hand after renames or library updates: `scripts/check-doc-names.sh`,
`scripts/check-version-comments.sh`, `scripts/check-suppressions.sh`. Scripts must run on bash 3.2 (macOS) and Git
Bash, so no GNU-only options; shared helpers are in `scripts/lib.sh`.

## Architecture

Packages by feature under `com.ytalarm`: `alarm` (scheduling, the ring), `videos` (saved-video library, downloads,
player), `ytdlp` (signature-checked yt-dlp updates), `alarmlog` (on-phone log of what each alarm did, crash log,
issue report), `pair` (two phones sharing one alarm over NFC/Bluetooth), `settings` (DataStore repository), `ui/*`
(one package per screen). Code shared by several features sits one level up (`AppIo`, `AppModule`, `StoresModule`).

- **Ring path**: AlarmManager → `AlarmReceiver` (starts the service first: the foreground-service exemption is
  short) → `AlarmService`, a foreground service that owns the ring. Its jobs are split into `RingNotifications`,
  `WalkToStop`, `AlarmTone`, `RingAudio` and `Ringing`; all on the main thread, no locks. `Ringing` (`@Singleton`)
  holds the ring state; no static state anywhere. Ways to allow STOP are a Hilt set of `StopCondition`s.
- **Sound source order**: saved file (media3 `PlayerView`), else WebView (unlocked and online only), else the tone.
- **Direct boot**: the alarm must set and ring before the first unlock, so settings (one Preferences DataStore) and
  saved videos live in device-protected storage, and nothing reads the disk in a constructor, so Hilt can build
  everything while the phone is locked. One DataStore per file, each a `@Singleton` in `StoresModule`.
- **Threads**: a screen's first state is read blocking in `ScreenViewModel`, so no DataStore call may run on the
  main thread (it deadlocks). `AppIo` puts all file reads/writes on IO and counts them for tests. Screens re-read
  on a change counter each write raises, not on DataStore's flow. `AppWork` is the app-wide scope for work that
  outlives its call. Durations use `SystemClock.elapsedRealtime()`; `WallClock` is for epoch times.
- **Pure rules** live in `*Rules.kt` objects with no Android imports (`AlarmRules`, `VideoRules`, `YtDlpRules`,
  `ExitRules`), tested with plain JUnit.
- **Hilt**: each binding a test may replace has its own module (`ClockModule`, `DispatcherModule`, `PlayerModule`,
  `SoundModule`, `AppScopeModule`). Device tests reach the app through `AppEntryPoint`.
- **UI**: three activities (main, settings, ring), no Navigation library; the ring screen is its own activity over
  the lock screen. Fixed colour scheme from the mockups in `Theme.kt`, not dynamic colour. WebView, `PlayerView` and
  `NumberPicker` stay Views in `AndroidView`.
- **Don't rename** manifest components, WorkManager workers or the alarm's receiver lightly: installed alarms and
  queued jobs store their class names.

## Tests

Where a new test goes and how tests are built: [docs/tests.md](docs/tests.md). The essentials:

- Tests mirror the main packages; device tests (`app/src/androidTest`) are the exception, in `com.ytalarm`, named
  `*DeviceTest`, extending `DeviceTest`.
- Robolectric tests using app classes are `@HiltAndroidTest` with `hiltFor(this)` as the first rule. Replace a
  binding with `@UninstallModules` + `@BindValue`; no mocking library.
- Never sleep: use `awaitIo()`, `ioIdling()`, `awaitAppWork()` (in `app/src/test`'s `TestSettings.kt`).
- Don't widen a timeout to fix a flaky test; find out why it was slow first.
- Check video playback by frames/screenshots, not `dumpsys audio`.
- Real YouTube downloads and yt-dlp updates can't run in CI (YouTube blocks datacenter IPs); they're checked by the
  release smoke test.

## Builds and releases

- Version code is the commit count, version name `1.0.<count>-<sha>[-dirty]` (from git in `app/build.gradle.kts`),
  so CI checks out full history. A release is a pushed annotated tag `v1.0.$(git rev-list --count HEAD)` whose
  message is the release notes (what changed for users since the last release, in Markdown); the workflow
  rejects any other tag.
- The bundled yt-dlp is pinned by version and SHA-256 in `app/ytdlp.properties`; update it only with
  `scripts/update-bundled-ytdlp.sh`.
- R8 is on for release; keep rules in `app/proguard-rules.pro`, mapping files in `mappings/`.
- Gradle's configuration cache stays off (it would store the decrypted signing password).
- GitHub Actions are pinned to full commit SHAs with the version in a comment.

## Docs and plans

Plans live in `docs/*-plan.md`, indexed in [docs/README.md](docs/README.md). When a plan is finished, move its
lasting decisions into `docs/decisions.md` and delete the plan; code comments point at decisions.md, not at plans.
`docs/architecture.svg` is generated by `scripts/architecture-svg.py`: edit the script and rerun it.
