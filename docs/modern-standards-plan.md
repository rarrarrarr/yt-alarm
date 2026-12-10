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
  process with nothing written, and so does everything else that ends it: a crash in native code (WebView,
  ExoPlayer's decoders, the bundled Python), a freeze Android kills (ANR), low memory, a force stop. The log is
  where a bad morning gets explained, and these are what a silent one would come from.
- **No baseline profile.** It makes the release build's cold start faster. The cold start that matters is the
  ring screen's, when the alarm fires with the app not running.
- **Some common practices aren't used**: text in string resources, screenshot tests, a formatter, coverage
  measurement, build provenance on releases. Each is cheap to add but is worth little while the app has one user.

## Decisions

- **Backups keep the settings and the video list, not what can be fetched again**: the saved videos, yt-dlp and
  its update state, and the alarm log (it describes the old phone's mornings).
- **Crashes and process deaths go to the local alarm log**, as everything else does. No crash-reporting service and
  nothing leaves the phone (long-term direction: local first). The log's "Report an issue" then carries them.
- **Two sources, because each misses what the other sees.** An uncaught-exception handler catches a Java/Kotlin
  crash as it happens, with its full stack trace. Android's record of how the app's processes ended
  (`ApplicationExitInfo`, Android 11+) is read on the next start and covers what the handler can't: native
  crashes, ANRs (with their stack traces), low memory, force stops. On Android 10 only the handler runs.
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

### 2. Crashes and process deaths in the alarm log

**a. The uncaught-exception handler (as it happens)**

- `App.onCreate` installs a default uncaught-exception handler that writes a `CRASH` line (the exception's class,
  message and the top of the stack, with the ring ID if one is ringing), then calls the previous handler, Android's,
  so the process still ends as Android expects ("keeps stopping", then killed).
- The write must finish before the process dies: a blocking append on the crashing thread, not the usual
  `AppWork` launch. Keep it short and guard it, so a failure while logging never hides the crash. Out of memory,
  the write may fail too; (b) still records the death.
- The line includes the process ID, so (b) can recognize the same death and not log it twice.

**b. How the last processes ended (on the next start), Android 11+**

- On start (`App`, in `AppWork`, off the main thread), read
  `ActivityManager.getHistoricalProcessExitReasons(packageName, 0, 0)` and log each exit newer than the last one
  logged as an `EXIT` line: the reason, Android's description, the importance the process had (foreground, a
  foreground service, cached...) and its time. Save the newest exit's timestamp (a settings key, device-protected
  like the log) so each is logged once; skip one whose process ID a `CRASH` line already has.
- **Not every exit is news.** Android kills cached background processes for memory all the time. Log a
  `LOW_MEMORY` or similar exit only when the process was in the foreground or running a foreground service (that
  is, likely ringing or downloading); always log crashes, native crashes, ANRs, `INITIALIZATION_FAILURE`, and force
  stops (`USER_STOPPED`, `USER_REQUESTED`: a force stop can cancel the app's alarms). Skip `EXIT_SELF`. Decide on
  the rest after seeing real ones.
- **The ring ID survives the process.** `ActivityManager.setProcessStateSummary` stores a few bytes that come
  back in that process's `ApplicationExitInfo`. Set it to the ring ID when a ring starts and clear it when it ends,
  so a death mid-ring is tied to its ring in the log, next to the `RESUMED` line the resumed ring writes.
- **ANRs come with stack traces** (`getTraceInputStream`). Keep only the main thread's top frames in the line; the
  log stays small (its 500-line cap).
- A native crash's tombstone is also available (`getTraceInputStream` for `REASON_CRASH_NATIVE`, Android 12+), but
  it's a binary protobuf; log only the reason and description at first.

**c. Showing them**

- The Recent alarms screen shows `CRASH` and `EXIT` lines in plain words, as `LogText` does for the rest ("The app
  crashed: …", "Android stopped the app: low memory, while ringing"), and Copy and "Report an issue" include them.
- Lines hold no personal data, as the log's rule says: exception text can include a video ID or a file path,
  which is fine; nothing else is added.

**Tests**

- Robolectric: throw on a thread with the handler installed and read the `CRASH` line back; the previous handler
  is still called.
- Exit reasons: put the `ActivityManager` read behind a small binding in its own Hilt module (per the testing
  habit), so tests feed it exits: logged once, filtered by reason and importance, deduplicated against a `CRASH`
  line, ring ID read from the summary. Robolectric's `ShadowActivityManager.addApplicationExitInfo` may do without
  the binding; try it first.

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

### 5. Risks, not work

- **YouTube changing its embed player or blocking yt-dlp.** Neither can be tested ahead of time. The tone covers a
  stream that doesn't play, saved videos cover the network, and the weekly yt-dlp update covers most breakage.
  Watch the alarm log's TONE lines ("video failed", "stalled") and YTDLP lines for a pattern.
- **targetSdk stays 36 (compileSdk 37) until a phone runs Android 17** (decided 2026-12-10). A target only changes
  behavior on phones running that version or later: the S21 (Android 15, likely its last) and the OnePlus 8
  (Android 13) would see no difference, and Android 17 runs an app targeting 36 in compatibility mode. Play's
  yearly target rule doesn't reach Obtainium installs. Raise it when a phone on Android 17 can run the device
  checks, or a library requires it: read Android 17's changes for apps targeting it (alarms, exact alarms,
  foreground services, full-screen intents, notifications, showing over the lock screen), raise it, and run the
  device checks (README, "Updates CI can't judge").

## Checks

- Step 1: on the OnePlus, `adb shell bmgr backupnow com.ytalarm`, then `adb shell dumpsys backup` or the transport's
  report for the size (well under 25 MB) and the files. Clear the app's data, `adb shell bmgr restore com.ytalarm`,
  and check the settings and video list came back and the videos didn't. Then see what the alarm does until the
  app is opened, and what a restored ring record does.
- Step 2, on the OnePlus (Android 13), each followed by opening the app and reading Recent alarms:
  - A crash: `adb shell am crash com.ytalarm` → one `CRASH` line, and no duplicate `EXIT` line for it.
  - A death mid-ring: Test in 10 s, then kill the app's process while it rings (debug build:
    `adb shell run-as com.ytalarm kill -9 <pid>`, the pid from `adb shell pidof com.ytalarm`) → an `EXIT` line with the ring's ID, next to `RESUMED`.
  - A force stop: `adb shell am force-stop com.ytalarm` → an `EXIT` line saying so.
  - An ANR, if a debug-only way to freeze the main thread is easy to add; otherwise left to the unit tests.
- Step 3: the measurements, recorded in "Status".

## Status

**Step 3 done 2026-12-10: no baseline profile needed.** Ring screen cold start on the OnePlus 8, release build,
five runs: "Displayed" 168-178 ms, process start to first frame 376-441 ms (docs/decisions.md, "No baseline
profile"). Done by killing the process (`am kill`) after Test in 10 s rather than force-stopping, which would have
cancelled the test alarm.

**Build provenance (from step 4) added 2026-12-10**, by the user's choice though nothing needs it yet: `release.yml`
attests the APKs and the mapping with `actions/attest` (the newer form of `attest-build-provenance`, which is now a
wrapper). First runs on the release after v1.0.121; check it there with `gh attestation verify`.

**Step 1 done 2026-12-09.** `res/xml/data_extraction_rules.xml` (Android 12+) and `backup_rules.xml` (10-11) include
only the settings and `videos/library.json`. The old phone's records are forgotten as decided above, by a marker:
`SettingsBackupAgent` (manifest, `fullBackupOnly`) only creates `files/restored` in `onRestoreFinished`; the settings'
first read runs the `ForgetOtherPhone` migration, which removes the ring, snooze, test alarm and daily due-time keys
(`OTHER_PHONE`) and deletes the marker. A migration, so it happens before anything (BootReceiver included) reads them.
Checked on the OnePlus with the local transport (put back to Google after):
- Before, with no rules: `bmgr backupnow` gave "Size quota exceeded" (32 MB of saved videos): nothing of the app's was
  being backed up. With the rules: success, 5.6 KB.
- `pm clear`, then `bmgr restore 1 com.ytalarm`: the settings, `library.json` and the marker came back; no videos, no
  log. The settings held a pending snooze; on opening the app it was gone, every setting kept, and the marker deleted.
- `pm clear` also cancels the app's alarms (dumpsys alarm: "data_cleared"), and takes its runtime permissions.
Not yet seen: a real Google restore (a reinstall or a new phone), and whether the alarm is set before the app is
first opened after one. Videos are downloaded again when the app is opened (queueAll), as before.

**Step 2 done 2026-12-09.** `alarmlog/CrashLog.kt`: `install()` (from `App.onCreate`) writes a `CRASH` line (exception,
message, root cause, first app frame as `where`, top 8 frames, thread, pid) with a blocking write of at most 2 s, then
hands the crash to Android's handler. `logExits()` (each start, in AppWork) reads `ProcessExits` (Android's exit records,
a binding in its own module) and writes an `EXIT` line per new death worth it (`ExitRules.worthLogging`): reason,
importance, time of death (`exitAt`), pid, Android's description, an ANR's main-thread frames. The first look ever
only saves where the records stand (`exits_logged_until`, forgotten on restore). Recent alarms says them in words
(`LogText`). Changed from the plan:
- **No `setProcessStateSummary`.** WebView, in the same process, writes its own data there (Chromium's version and
  crash keys), so the ring ID came back as garbage, and writing ours would have overwritten WebView's. The ring is
  found from the log instead (`ExitRules.ringingAt`): the last ring begun (RANG) and not yet ended by STOPPED or by
  an earlier death's EXIT line.
Checked on the OnePlus (Android 13): `am crash` gave one `CRASH` line and no duplicate `EXIT`; a force stop mid-ring
gave `EXIT` "user requested", "foreground", with that ring's ID; an app install gave `EXIT` "user requested"
("installPackageLI") with no ring. Not checked on a device: a kill mid-ring (OxygenOS refuses `kill` even through
`run-as`), an ANR, a native crash, low memory. Their paths are the same code with another reason; the unit tests cover
the rules.

**Seen during step 2's check (not changed):** a ring cut off by a force stop rings again on the next update or reboot
within the hour (AlarmScheduler.resumeRing), as one cut off by a crash does: until now the app couldn't tell them
apart. With the exit reasons it now can ("user requested"). **Decided 2026-12-10: it keeps ringing again.** The
user wants a force-stopped ring back as soon as possible, not left stopped (docs/decisions.md, "No device
administrator to block Force stop").

**Found during step 1's check, fixed:** Snooze with the app's main screen behind the ring screen (Test in 10 s, or the
app open when the alarm went off) rang again at once. Snooze closed the ring screen at once but rang on until the
snooze was saved; the main screen, back in front, saw the ring still under way and reopened the ring screen
(MainActivity.onResume); by then the ring had ended, so that screen took itself for the fallback banner's and
started the service: a new ring. Now Snooze leaves closing the screen to the ring (Ringing.ended), a second tap while
saving is ignored, and a ring screen started the service only when the banner opened it
(`AlarmService.ringIntent(fromBanner = true)`); otherwise, with nothing ringing, it closes. Regression tests fail on
the old code. Checked on the OnePlus: the same steps snooze once.
