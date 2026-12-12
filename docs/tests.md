# Where tests go

How to run them is in the README ("Build"). This page says where a test belongs, so it can be found again. It holds
rules, not a list of tests: check the folders for what exists.

## Two kinds

| | `app/src/test` | `app/src/androidTest` |
| --- | --- | --- |
| Runs on | the computer: plain JUnit, or Robolectric (a simulated Android) | a phone (the OnePlus), through `scripts/device-checks.sh` |
| When | every build, and CI on every push | by hand, before a release that changes ringing; never in CI (decisions.md) |
| For | everything that can be checked without a real phone | what only a real phone shows: a real ring, real audio, the lock screen, a reboot, the release build |

Write the unit test first. Add a device test only for what Robolectric can't show, and say in it why.

## Which file

Tests mirror the code's packages: the test for `videos/VideoLibrary.kt` is `videos/VideoLibraryTest.kt`. A test file
is named after what it tests, with one test class per file.

| What the test is about | File |
| --- | --- |
| A rule with no Android in it (`AlarmRules`, `VideoRules`, `ExitRules`, ...) | a plain JUnit test named after the rule, next to the others for its file: `ToneNeededTest`, `RaisedVolumeTest`, `StepsLeftTest` for `AlarmRules` |
| When an alarm fires: the daily alarm, snooze, the test alarm, reboots, clock changes, late rings | `alarm/SchedulingTest` |
| A ring from start to end: sound, the ring screen, Snooze, Stop, headphones, the banner | `alarm/AlarmServiceTest` (a saved video ringing: `alarm/SavedVideoTest`) |
| Which day and time the alarm rings next | `alarm/NextRingTest` |
| What a screen shows, or what tapping it does | that screen's test: `ui/main/MainScreenTest`, `ui/settings/SettingsScreenTest`, `ui/log/AlarmLogScreenTest` |
| A log line's words | `alarmlog/LogTextTest` |
| Anything else | the test named after the class it tests; a new one if there's none |

Device tests are the exception to mirroring: they sit in the root package (`com.ytalarm`), named after what they
check on the phone (`RingingDeviceTest`, `LockScreenDeviceTest`, `RebootDeviceTest`), since each runs a whole
feature rather than one class.

A test that fits two rows goes where its assertion is: a Snooze tapped on the screen that must not ring again is an
`AlarmServiceTest`, since what it checks is the ring.

## How they're built

- **Robolectric tests that use the app's classes are `@HiltAndroidTest`**, with `hiltFor(this)` as the first rule
  (`app/src/test`'s `TestSettings.kt`). Hilt makes every object new for each test.
- **Replace a binding with a fake through Hilt**: `@UninstallModules` the module and `@BindValue` the fake, as
  `CrashLogTest` does with `ProcessExits` and `SchedulingTest` with the clock. No mocking library.
- **Waiting**: settings, the video list, the alarm log and thumbnails read and write on IO (`AppIo`), which Robolectric doesn't see. `awaitIo()` waits
  for them, `ioIdling()` makes Compose wait for them, `awaitAppWork()` waits for background work.
  Don't add sleeps.
- **Helpers** for settings no screen can set (a snooze already due, a ring under way) are in `TestSettings.kt`:
  `editSaved`, `startRingNow`.
- **Device tests extend `DeviceTest`**: it grants permissions, unlocks, stops any ring, puts back your settings and
  daily alarm, and fails a passing test that leaked memory (LeakCanary). The app's objects for device tests
  (`settings`, `scheduler`, `library`, the ring) come from `DeviceHelpers.kt`. One that can't, like `RebootDeviceTest`,
  says why.
- **StrictMode** is on in debug builds, so in device tests too (`StrictModeLog`): main-thread disk and network work
  and leaks go to logcat and to the alarm log as WARN lines, once per place and callers. `DeviceTest` fails a
  passing test during which one had the app's own code on its stack (`FailOnStrictMode`), naming where and who
  called it. One with none of the app's code is the phone's own and only logged (OxygenOS reads a file when the
  process makes its first view). `StrictModeDeviceTest` checks both; its OxygenOS half only runs when that class
  runs alone, in a fresh process. It only sees what a device test does: `VideoListDeviceTest` taps the screens that
  change the video list for that reason. Robolectric tests run `HiltTestApplication`, without StrictMode.
- **Don't widen a timeout to fix a flaky test**: find out why it was slow first (decisions.md).
