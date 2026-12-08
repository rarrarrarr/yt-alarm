# Test reliability

Plan written 2026-12-08, from the tech debt review. Nothing built yet. Steps 1-3 can go any time. Step 4 is
easiest after docs/ring-split-plan.md.

## Why

The unit tests (304) are steady. The slow, on-device checks are not, and they're the ones that check the alarm
really rings:

- **`RingingDeviceTest.homeRingsToneAndComingBackResumesVideo` fails about one run in three** on the emulator,
  at "tone after Home" (5 s). It failed the same way before the change that first showed it, so it isn't a
  regression, but a flaky test gets ignored, and then a real failure goes unnoticed too.
- **`scripts/release-smoke-test.sh` has steps that try once**: `ytdlp_status` (tap Settings, swipe, read the
  screen) failed once, and the step that adds the missing video through the picker missed its taps once on a busy
  emulator. Both worked when done by hand.
- **Running them all is several commands**, each with its own conditions (emulator only, CLI helper stopped,
  `ANDROID_SERIAL`), so they get run less often than they should.
- **Two paths have no test on a device or in Robolectric**: the tone when headphones are connected, and the
  fallback banner when Android refuses the foreground service.

## Decisions

- **Find out why the Home test fails before changing it.** Widening a timeout hides the cause. If the cause is a
  real silent gap after Home, it's a bug in the alarm, not in the test.
- **Device tests stay out of CI for now** (the user's choice of 2026-12-05 stands; see step 5 for why that is
  still right). The local runner in step 3 is the replacement.
- **Scripts keep working on macOS and Linux**: bash 3.2, no GNU-only flags, as `scripts/lib.sh` already does.
- **The OnePlus 8 is a test device**, and may be wiped. Its USB is finicky: the runner checks `adb devices`
  first and stops at once with a message if it isn't there. It never waits for it.

## Steps

### 1. The Home test

A likely cause, to confirm: Android calls `onStop` on the activity being left only once the next activity (the
launcher) reports that it's idle, or after a timeout of about 10 s. On a busy emulator the launcher can take a
while, so `RingActivity.onStop` and with it `screenVisible(false)` can come several seconds after Home. The tone
starts on the watchdog's next check after that, so 5 s isn't always enough.

- Add temporary log lines with `SystemClock.elapsedRealtime()`: in `RingActivity.onPause`, `onStop`, and where the
  watchdog turns the tone on. Run the test in a loop (`-e class ...#homeRingsToneAndComingBackResumesVideo`,
  10 times) and read the times in the failing runs.
- If `onStop` is late: is the alarm silent in between? The WebView may pause its video as soon as it's hidden,
  before `onStop`. Watch `videoTime` in the same logs. Two outcomes:
  - **The video keeps playing until `onStop`**: nothing is silent, and the test's window is just too short. Make
    it 12 s (the 10 s idle timeout plus the watchdog's second) with a comment saying why.
  - **The video stops before `onStop`**: there's a silent gap of up to 10 s after Home, until `onStop` (or the
    stall check) starts the tone. That's a real bug. Report it to the ring screen earlier, from `onPause` when
    `!isChangingConfigurations`, or from `onTopResumedActivityChanged(false)`, and keep the test at 5 s. Check
    that a notification shade pulled down over the ring screen (which pauses without hiding the screen) doesn't
    start the tone for nothing.
- Remove the temporary logs. Record what was found in "Status".

### 2. The smoke test's single tries

- `screen()`: retry the `uiautomator dump` until the XML has at least one `node` (up to 3 tries, 1 s apart). A dump
  taken while the keyboard opens can come back empty, which is what made the "Add" tap miss.
- `tap`: retry inside itself (3 tries, a fresh `screen()` each time), so every caller gets it, instead of
  wrapping single calls.
- `ytdlp_status`: retry the whole read (tap Settings, swipe, read) up to 3 times until the text isn't empty,
  going back to the main screen between tries.
- The picker step: tap each element only once it's on screen (`wait_for 10 tap ...`).
- Run the smoke test 3 times on the emulator; all three must pass.

### 3. One command for the device checks

`scripts/device-checks.sh [serial]` runs, in order, and prints a summary of what passed and failed:

1. `adb devices` check for the serial (default: the only device; refuse to pick if there are two, as
   `ANDROID_SERIAL` does). Missing: say so and stop.
2. Force-stop the `android` CLI's helper, which holds UiAutomation and makes the device tests crash before they
   start ("Cannot call disconnect() while connecting UiAutomation"):
   `adb shell am force-stop com.android.cli.interact.instrumentation`. Harmless where it isn't running.
3. `./gradlew connectedDebugAndroidTest`.
4. On the emulator only: `scripts/reboot-test.sh --pin` and `scripts/release-smoke-test.sh` (both clear data or
   reboot). Real phones get `scripts/reboot-test.sh` without `--pin`, and only with `--reboot` given, since it reboots.
5. The summary, with the log file for each part.

README's tests section gets a line for it. The plans' "Checks" sections can then say "run `scripts/device-checks.sh`
on the emulator and the OnePlus".

### 4. The two untested paths

After the ring split, `RingAudio.silenced()` and `RingNotifications` are separate, which makes these easier:

- **Headphones**: a Robolectric test where the audio outputs include a wired headset, and the streamed video
  is playing: the tone plays. Robolectric's `ShadowAudioManager` can set output devices. If it can't do this for
  `getDevices(GET_DEVICES_OUTPUTS)`, put the headset check behind a small `AudioOutputs` binding in its own module
  and fake that. On a real phone it stays a manual check (plug in headphones, Test in 10 s).
- **The fallback banner on a device**: try `adb shell cmd appops set com.ytalarm START_FOREGROUND deny` on the
  emulator, then Test in 10 s. If that makes `startForeground` throw, the banner path runs for real, and a device test
  can check that the banner appears, that tapping it opens the ring screen, and that STOP ends it. Put the appop
  back in `@After`. If the appop doesn't make it throw, leave the path to its Robolectric tests
  (`startingRemovesFallbackBanner`, `screenStartsServiceWhenNotRinging`) and note that here.

### 5. Device tests in CI: not now

Recorded so it isn't proposed again without new facts:

- Most of `RingingDeviceTest` streams a YouTube video. YouTube blocks or throttles the datacenter addresses CI
  runs on (README: real downloads are tested by hand for this reason), so those tests would fail in CI for
  reasons that have nothing to do with the app.
- What would work there: `SavedVideoDeviceTest` (a generated clip, airplane mode), `LockScreenDeviceTest`, and
  perhaps the reboot test. That's 4-6 tests for an emulator job of 10 minutes or more per run.
- Worth it when: the app has other users (a regression would reach them before you), or the tests that don't
  need YouTube grow into a meaningful set. Then: an annotation such as `@NeedsYouTube` to skip the streaming tests
  in CI, and a nightly or manual (`workflow_dispatch`) emulator job, with every action pinned to a commit SHA.

### Seen since, not planned yet

- 2026-12-08, `gradlew testDebugUnitTest` (one run of two): `ComponentsTest.valueRowShowsItsValueAndClicks` failed with
  `UncaughtExceptionsBeforeTest`. The exception came from an earlier test: a DataStore write left over from
  `SchedulingTest.openingTheAppAfterTheAlarmTimeDoesNotRing` failed to rename `alarm.preferences_pb.tmp` ("multiple
  instances of DataStore for this file"), probably after the test had ended and Robolectric had moved on to a new
  folder. A write that outlives its test, like the ones `awaitAppWork` and `awaitSettings` exist to wait for.
  The rerun passed (337).

## Checks

- Steps 1-2: the Home test 10 times in a row, the smoke test 3 times, on the emulator. Then once on the OnePlus.
- Step 3: the script on the emulator, and on the OnePlus with its USB plugged in; once with nothing connected,
  to see that it stops with a clear message.
- Step 4: `gradlew test`; the banner device test 3 times if it exists.

## Status

**Step 1 done 2026-12-08: the test's window was too short, not a gap in the alarm.** Measured on the OnePlus 8
(the emulator is out) with temporary log lines (pressHome in the test; `RingActivity.onPause`/`onStop`; each
video report; the tone turning on), the test run 10 times: all passed. After Home, `onPause` came at 43-486 ms,
`onStop` at 575-1013 ms, and the tone ("no screen") 1-5 ms after `onStop`, every run. Up to `onStop` the video
reports kept saying playing (state 1) with its time advancing, as the page pauses it only in `onStop`. So the
alarm is never silent after Home; on the emulator `onStop` simply came later than the 5 s the test allowed (the
launcher's idle report, up to the ~10 s timeout). The test now waits 12 s, with a comment saying why. The
temporary logs are removed. Not rerun on the emulator.

**Step 2 done 2026-12-08.** `screen()` dumps again (up to 3 tries) until the XML has a `<node`; `tap` tries 3 times
with a fresh `screen()`, so every caller gets it; `ytdlp_status` repeats the whole read (as `ytdlp_status_once`) up
to 3 times, reopening the main screen between tries. The picker step already waited for each element
(`wait_for 20 tap ...`), so it was left alone. The script also runs on a phone now, with `--wipe` (it clears the
app's data). Run 3 times in a row on the OnePlus (1.0.99-44fafad plus the script change): all passed, every check
ok, including the signed nightly update. The output doesn't say whether any retry was needed in those runs.

**Step 3 done 2026-12-08**, changed for the emulator being out: `scripts/device-checks.sh [--wipe]`. `--wipe`
marks a test device (an emulator counts as one without it): it then also runs `reboot-test.sh --pin` and
`release-smoke-test.sh --wipe`, and clears the app at the end so nothing the checks set rings later. Without it,
only the device tests. The device is `ANDROID_SERIAL` or the only one connected (two: it refuses); if adb lists
nothing it restarts the adb server once, then stops with a message (checked with a serial that isn't connected).
README describes it. Run on the OnePlus with `--wipe`: all passed (device tests 16, 2 skipped: the reboot pair the
script runs; the locked reboot test; the smoke test), the PIN removed and no app alarms left after.
