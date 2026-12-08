# The screens' first read, off the main thread

Plan written 2026-12-08, from the tech debt review. Nothing built yet.

## Why

The app has three `runBlocking` calls in production code:

| Where | What it blocks | Why it's there |
| --- | --- | --- |
| `ui/ScreenViewModel.kt:62` | the main thread, when the main screen or Settings opens | so the first frame has the settings to draw, not an empty screen |
| `ui/settings/SettingsViewModel.kt:67` | the main thread, when Settings opens | the yt-dlp line's first value, for the same reason |
| `videos/Downloader.kt:52` | a download's IO thread, once per process | `dropIfOlderThanBundled` suspends, and `ytdl()` is called from blocking code inside a `synchronized` block |

The two on the main thread are the debt. `ScreenViewModel`'s comment says the read takes "a few milliseconds
once DataStore has the file in memory". On a cold start the file isn't in memory yet: the first read loads
DataStore's classes, opens the file and parses it, all on the main thread, before the first frame. Nobody has
measured how long that takes on a phone, so we don't know if it's 5 ms or 150 ms. On the OnePlus 8, an older
and slower phone, it will be longer than on the S21.

The ring screen isn't affected: `RingViewModel` doesn't extend `ScreenViewModel`, and the ring path never blocks
on the settings.

## Decisions

- **Measure first** (step 1). If the cold first read is under one frame (16 ms) on the OnePlus 8, stop after
  step 1 and record the number here: the blocking is then a fair trade for no empty first frame.
- **No empty frame instead of the block.** The reason for the block is real: an empty main screen that fills in
  a frame later looks broken. The replacement is to keep the splash screen up until the first state has arrived,
  with `androidx.core:core-splashscreen`'s `setKeepOnScreenCondition`. Android 12 and later show a splash screen
  on every cold start anyway, and minSdk is 29, so the library gives Android 10 and 11 the same splash. The
  screen then never draws without its state, and the main thread never waits for the disk.
- **The state is nullable until the first read.** `ScreenViewModel.state` starts as `null` (`StateFlow<S?>`),
  and the screen composables draw nothing for `null`. That frame is hidden behind the splash in the activity, and
  tests wait for the state rather than for the first frame.
- **Settings opens from the main screen, not from a cold start**, so it has no splash. Its first read comes from
  a warm DataStore and is fast. Showing nothing for a frame is acceptable there. Measure it in step 1 too. If it's
  visible, hold the navigation until the state is ready rather than blocking.
- **`Downloader.kt` stays as it is.** It blocks an IO thread once per process, inside code that's blocking
  anyway (yt-dlp runs as a process). Making it suspend would mean making `Downloader.info` and `download`
  suspend, and the library calls they wrap block anyway. Its comment already says why it's fine. Move it to
  suspend only if `Downloader` becomes suspend for another reason.

## Steps

### 1. Measure

On the OnePlus 8 (`ANDROID_SERIAL=d158807a`) and the emulator, release build:

- Cold start: `adb shell am force-stop com.ytalarm`, then `adb shell am start -W -n com.ytalarm/.ui.main.MainActivity`
  five times; note `TotalTime`.
- The read itself: add a temporary `Trace.beginSection("firstRead")` / `endSection` around the `runBlocking` in
  `ScreenViewModel`. Record a Perfetto trace of a cold start (`adb shell perfetto` with the `view` and
  `app` categories, or Android Studio's profiler), and read the section's length. Also time it for opening
  Settings.
- Write the numbers in "Status" below. Don't commit the trace sections.

If the cold read is under 16 ms on the OnePlus, stop here.

### 2. The main screen

- Add `androidx.core:core-splashscreen` to `gradle/libs.versions.toml` (latest stable, looked up), and a
  `Theme.YtAlarm.Starting` splash theme in `themes.xml` with the app's background colour and the ‼️ icon as
  `windowSplashScreenAnimatedIcon`. `MainActivity` uses it in the manifest. `installSplashScreen()` before
  `super.onCreate`.
- `ScreenViewModel.state` starts as `null` instead of `runBlocking { read() }`. Everything else in the flow
  stays as it is: it reads on `io`.
- `MainActivity`: `setKeepOnScreenCondition { vm.state.value == null }`. The ViewModel is the one the screen
  uses (`by viewModels()` in the activity, which `hiltViewModel()` in the composable then finds).
- `MainScreen` draws nothing while the state is `null`.
- Tests: `MainScreenTest` builds the ViewModel by hand with `Dispatchers.Main`, so the first read now runs on
  the looper. Its tests must wait for the state before they look for nodes. `waitUntil { vm.state.value != null }`
  or the existing `settingsIdling` should cover it. Add one test: the screen shows nothing before the read
  and the alarm time after.

### 3. Settings

- `SettingsViewModel`'s `ytDlp` StateFlow starts from a placeholder status ("checking…") instead of
  `runBlocking { status.first() }`, or the yt-dlp line becomes part of `read()` (it was kept out so `read()`
  needn't wait for DataStore; with the read off the main thread, that reason is gone). Pick whichever is the
  smaller change; the second one removes a special case.
- `SettingsScreen` draws nothing while its state is `null`. If step 1 showed a visible blank frame when Settings
  opens, `MainScreen` waits for Settings' state before navigating. A ViewModel scoped to the activity can be made
  first; keep it simple and only do this if the blank is visible.
- `SettingsScreenTest`: as `MainScreenTest` in step 2.

### 4. Update the comments

`ScreenViewModel`'s class comment describes the blocking first read and "the app's one blocking read". Rewrite
it to say the state starts `null`, the splash covers it, and every read runs on `io`. README doesn't mention it.

## Checks

- `gradlew test`, `gradlew lint`, `gradlew assembleRelease`.
- Cold start on the OnePlus 8 and the emulator, release build: no blank frame between the splash and the main
  screen. Record the screen with `adb shell screenrecord` and step through it if unsure. Note `TotalTime`
  before and after; it may rise slightly, since the splash now waits for the read.
- Open Settings: no visible blank frame.
- Before the first unlock: the main screen isn't reachable then (the app's UI needs an unlocked phone), so
  nothing to check. The ring screen doesn't use `ScreenViewModel`.
- Device tests: `openApp()` waits for the main screen's nodes, so they should pass unchanged.

## Status

**Done at step 1 (2026-12-08): the reads are fast enough, so the blocking stays.** Measured on the OnePlus 8
(Android 13 / OxygenOS 13.1), release build 1.0.95-34dd690 plus temporary timing (`SystemClock.elapsedRealtimeNanos`
around each `runBlocking`, logged; not committed), after `pm clear`, one launch, notifications allowed and "Set
alarm (daily)" tapped so the settings file had real contents; one saved video. Each run started cold (`am force-stop`).

| Read | Runs | Time |
| --- | --- | --- |
| Main screen's first read (`ScreenViewModel`), cold start | 10 | 2.1-3.1 ms |
| Settings, the yt-dlp line (`SettingsViewModel`) | 9 | 1.0-3.1 ms |
| Settings' own first read | 5 | 4.2-5.8 ms |
| Cold start, `am start -W` `TotalTime` | 10 | 179-210 ms |

All under the 16 ms bar, on the slower of the two phones: the cold read is about 1.5% of the cold start.
Settings' two reads together are at most about 9 ms. Steps 2-4 aren't needed.
Not measured: the emulator (out, the host lacks the RAM); a phone with a long video list (the read lists the
saved videos; one here). Look again if either screen opens slowly. The Perfetto trace the plan suggested
was replaced by the logged timing, which measures the same span.

One consequence: `ScreenViewModel` still blocks the main thread for its first read, which matters to
docs/app-scope-plan.md step 3a (see its Order note).
