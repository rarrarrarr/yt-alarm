# Modern standards

Plan written 2026-12-09, from a review of what a current Android app does that this one doesn't. Nothing built
yet. The tech debt from the 2026-12-08 review is all done or dropped (docs/decisions.md); this is what's left
beyond it, in order of value. Steps 1-3 are recommended, step 4's items are recorded with the reason they wait,
and step 5 is risks to watch rather than work.

## Why

The app is already on current practice in most ways: Compose with Material 3, ViewModels with StateFlow, Hilt
with KSP, a version catalog, R8 with resource shrinking, signed releases from CI with the certificate checked,
actions pinned to SHAs, lint failing on any warning with no baseline, and libraries kept current by Dependabot.
What's missing:

- **Backup is on by default, with no rules, and probably failing.** The manifest sets neither `allowBackup` nor
  any backup rules, so Android's Auto Backup takes the app's files, saved videos included. Over 25 MB, Android
  skips the app's whole backup, so the settings aren't backed up either: a new phone or a reinstall starts
  empty.
- **A crash leaves no trace.** The alarm log records what each alarm did, but an uncaught exception ends the
  process with nothing written. The log is where a bad morning gets explained.
- **No baseline profile.** It makes the release build's cold start faster. The cold start that matters is the
  ring screen's, when the alarm fires with the app not running.
- **Some common practices aren't used**: text in string resources, screenshot tests, a formatter, coverage
  measurement, build provenance on releases. Each is cheap to add but is worth little while the app has one user.

## Decisions

- **Backups keep the settings and the video list, not what can be fetched again**: the saved videos, yt-dlp and
  its update state, and the alarm log (it describes the old phone's mornings).
- **Crashes go to the local alarm log**, as everything else does. No crash-reporting service and nothing leaves the
  phone (docs/decisions.md, long-term direction: local first). The log's "Report an issue" then carries them.
- **Measure before building a baseline profile**, as the first-read plan did: the release build's cold start was
  already 179-210 ms on the OnePlus 8 (2026-12-08, the main screen). Build it only if the ring screen's is slow.
- **Step 4's items wait for a reason that would change**: another user, a translation, a second contributor. Each
  says what would make it worth doing.

## Steps

### 1. Backup rules

Where things are today (all in device-protected storage unless noted):

| What | Where | Back up? |
| --- | --- | --- |
| Settings | `datastore/alarm.preferences_pb` | yes |
| Video list (IDs, titles, start times) | `videos/library.json` | yes |
| Saved videos | `videos/<id>/` | no: large, downloaded again |
| Alarm log | `alarm-log.jsonl` | no: about the old phone |
| yt-dlp update state | `datastore/ytdlp.preferences_pb`, normal storage | no: checked again weekly |
| yt-dlp itself | `noBackupFilesDir` | already excluded |

- Android 12+ reads `android:dataExtractionRules` (separate `<cloud-backup>` and `<device-transfer>` sections);
  Android 10-11 (minSdk 29) reads `android:fullBackupContent`. Write both, in `res/xml/`, with the same rules:
  include the two files above (domain `device_file`), exclude the rest. Once an `<include>` is given, only what's
  included is backed up, which keeps future files out by default.
- Device transfer (a cable or Wi-Fi from the old phone at setup) has no 25 MB limit. Saved videos could go along
  there, sparing the downloads. Leave them out anyway: they're downloaded again on Wi-Fi, and one rule for both
  is simpler. Revisit if a new phone's first alarm ever has no saved video.
- **What a restore brings back** has to be safe on a phone that isn't ringing:
  - The alarm on, with nothing in AlarmManager: a restored app isn't started until it's opened, so no boot
    broadcast. Opening the app sets it (`MainActivity.onResume`, scheduleNext). Check whether Android sends
    anything at restore that would set it sooner; if not, the main screen could say so after a restore. Decide
    once it's been seen.
  - Records that only make sense on the old phone: a ring cut off (`ringing_since`, `raised_volumes`), a snooze,
    the test alarm, `daily_due`. All are skipped when too old (an hour), but a device transfer can be minutes
    after the old phone's last ring. Either clear them after a restore (a `BackupAgent`'s `onRestoreFinished`, or
    a "restored" marker), or show that none can ring or change volumes on the new phone. Test it before choosing.
- Tests: a Robolectric test that the rules XML parses and names the right paths is of little use; check it for
  real instead (Checks).

### 2. Crashes in the alarm log

- `App.onCreate` installs a default uncaught-exception handler that writes a `CRASH` line (the exception's class,
  message and the top of the stack, with the ring ID if one is ringing), then calls the previous handler so the
  process still ends as Android expects.
- The write must finish before the process dies: a blocking append on the crashing thread, not the usual
  `AppWork` launch. Keep it short and guard it, so a failure while logging never hides the crash.
- The Recent alarms screen shows `CRASH` lines in plain words, as `LogText` does for the rest, and Copy and
  "Report an issue" include them.
- Lines hold no personal data, as the log's rule says: exception text can include a video ID or a file path, which
  is fine; nothing else is added.
- Tests: Robolectric, throw on a thread with the handler installed and read the line back; the previous handler is
  still called.

### 3. Baseline profile: measure first

- Measure the ring screen's cold start on the OnePlus 8 with the release build: force-stop the app, fire "Test in
  10 s", and read `ActivityTaskManager: Displayed com.ytalarm/.ui.ring.RingActivity` from logcat. Five runs.
- Under about 500 ms: record it in decisions.md and stop.
- Over: add the `androidx.baselineprofile` Gradle plugin and a `:baselineprofile` module with a generator that
  opens the main screen and the ring screen, generate on the OnePlus, commit the profile, and measure again.

### 4. Practices that wait

Each is recorded with what would make it worth doing.

- **Text in string resources.** Every screen's text is written in the Kotlin code (`Text("...")`), with no
  `strings.xml` entries for it. Needed for a translation; until then it only moves text away from where it's used.
  Worth it when: a translation is wanted. Then move each screen's text in one change per screen.
- **Screenshot tests** (Roborazzi runs on Robolectric, which the tests already use). They catch unintended UI
  changes. Worth it when: UI changes happen without you looking at them, such as Dependabot's Compose updates
  once there are other users. Start with the ring screen and the main screen.
- **A formatter or static analysis** (ktlint, detekt). Keeps a codebase consistent across several people. Worth it
  when: someone else contributes. Lint already fails the build on any warning.
- **Coverage measurement** (Kover). Shows code no test reaches. Worth it when: the test suite stops being written
  test by test with each change, as it is now. A one-off run could still show untested corners; cheap to try once.
- **Build provenance on releases** (`actions/attest-build-provenance`, pinned to a SHA). Lets anyone check that an
  APK was built by this repository's workflow from a given commit. Worth it when: others install the app. The
  certificate check in `release.yml` already covers you.

### 5. Risks, not work

- **YouTube changing its embed player or blocking yt-dlp.** Neither can be tested ahead of time. The tone covers a
  stream that doesn't play, saved videos cover the network, and the weekly yt-dlp update covers most breakage.
  Watch the alarm log's TONE lines ("video failed", "stalled") and YTDLP lines for a pattern.
- **targetSdk 36, one behind compileSdk 37.** Raising it opts into Android 17's behavior changes. Do it on
  purpose: read the changes for alarms, exact alarms, foreground services, full-screen intents and notifications,
  then raise it and run the device checks (README, "Updates CI can't judge").

## Checks

- Step 1: on the OnePlus, `adb shell bmgr backupnow com.ytalarm`, then `adb shell dumpsys backup` or the transport's
  report for the size (well under 25 MB) and the files. Clear the app's data, `adb shell bmgr restore com.ytalarm`,
  and check the settings and video list came back and the videos didn't. Then see what the alarm does until the
  app is opened, and what a restored ring record does.
- Step 2: Robolectric tests; on the OnePlus, a debug-only way to crash (or `adb shell am crash com.ytalarm`), then
  the line on the Recent alarms screen.
- Step 3: the measurements, recorded in "Status".

## Status

Nothing built yet.
