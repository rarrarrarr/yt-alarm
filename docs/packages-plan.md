# Packages by feature

Plan written 2026-12-07, after the architecture plan was finished (docs/architecture-plan.md).

All 31 Kotlin files in `app/src/main` are in one package, `com.ytalarm`, and the tests are too. This plan
groups them by feature: each feature's classes, ViewModel and composables together, rather than all
ViewModels in one place. Behavior doesn't change; only where the code lives.

## Decisions

- **Group by feature, not by type.** When you change the main screen, its activity code, ViewModel and
  composables should be in one place.
- **The seven classes named in the manifest don't move** (steps 1-3; reversed for six of them by step 4):
  `App`, `MainActivity`, `SettingsActivity`, `RingActivity`, `AlarmService`, `AlarmReceiver`, `BootReceiver`.
  Several of their full names are stored outside the app:
  - The alarm scheduled on the phone points at `com.ytalarm.AlarmReceiver`. After an update that renamed it, the
    alarm would fire at a class that no longer exists and not ring, until something rescheduled.
  - The launcher's icon points at `com.ytalarm.MainActivity`. Some launchers drop the icon if it's renamed.
  - Recent apps cards and pending notifications hold the activity and service names too.
  
  They stay thin: each activity keeps its lifecycle code, and its screen's composables move out (step 2).
- **WorkManager's two workers don't move either** (found during step 3; reversed by step 4): `DownloadWorker`
  and `YtDlpCheckWorker`. WorkManager stores each job's class name on the phone. A job queued before an update
  that renamed its class fails when it runs, and with `KEEP` the weekly yt-dlp check stays queued under the old
  name until it fails, up to a week later. They left `Downloads.kt` and `YtDlpUpdater.kt` for `Workers.kt` in the root package.
- **Step 4: move them after all** (decided 2026-12-07). The user is the app's only user, so they chose the
  proper layout over keeping the stored names working. What an update with the moves costs, once:
  - The alarm: the update's `MY_PACKAGE_REPLACED` reaches `BootReceiver` (under its new name), which sets
    the alarm again for the new `AlarmReceiver`. An old alarm left pointing at the old name is dropped by
    Android. So no rescheduling should be needed, but check, because a failure here is silent.
  - The launcher icon may drop off the home screen. Notifications and the Recent apps card from before the
    update go nowhere when tapped.
  - WorkManager jobs queued before the update fail once. Downloads are queued again when the app opens.
    The yt-dlp check runs daily (checking GitHub weekly), so its old entry fails within a day and is
    queued again on the next app open, boot or update.
  - Settings, saved videos and the alarm time are stored by file name, not class name: not affected.
  With other users this would be the wrong trade; the global CLAUDE.md's rule for new apps puts these
  classes in their final package on day one.
- **Split `Rules.kt` by feature** (decided 2026-12-07). Its rules cover six unrelated subjects, and its tests
  are already split by subject. Each feature gets a `*Rules.kt` with the same header and no Android imports,
  so "pure decisions live in a `*Rules` file" stays easy to see and enforce.
- **`Stores.kt` stays in the root package** (decided 2026-12-07). Both the alarm settings and yt-dlp's status
  use it. In `settings/`, the yt-dlp code would depend on another feature's package for plumbing neither
  owns. Shared pieces live one level up from the features that share them.
- **Device tests stay in the root package.** They test the app through the manifest classes, which stay there.
  `scripts/reboot-test.sh` also names `com.ytalarm.RebootDeviceTest`.
- **Not part of this plan:** replacing `Stores.get` with Hilt `@Singleton` providers. With Hilt, each DataStore
  could be opened once per app by Hilt itself. But that changes how the settings files are opened, which is
  the direct-boot path, so it's its own change with its own testing, if it's done at all.

## The layout

```text
com.ytalarm/
  App.kt, AppModule.kt, AppEntryPoint.kt, Stores.kt          app-wide
  alarm/      AlarmService, Receivers, AlarmScheduler, AlarmRules, Tone, Steps, DoNotDisturb
  settings/   AlarmSettingsRepository
  videos/     VideoLibrary, VideoRules, VideoFiles, VideoText, VideoPlayer, Downloads (with DownloadWorker),
              Downloader
  ytdlp/      YtDlpUpdater (with YtDlpCheckWorker), YtDlpRules
  ui/         ScreenViewModel, Theme, Components            shared by all three screens
  ui/main/    MainActivity, MainScreen, MainViewModel, VideoCard, VideoPicker
  ui/settings/ SettingsActivity, SettingsScreen, SettingsViewModel, OfflineSettings
  ui/ring/    RingActivity, RingScreen, RingViewModel
```

As of step 4. Until then, steps 1-3 kept the six manifest classes and both workers (in `Workers.kt`) in the
root package.

The first sketch had `ui/theme/` for Theme and Components. Components isn't theme, and both are shared by
every screen, so they sit directly in `ui/` next to `ScreenViewModel`, by the same rule as `Stores.kt`.

Packages will depend on each other both ways (`settings` uses `videos` and `alarm`, `alarm` uses `settings`).
That's fine in one module, and untangling it isn't a goal here.

## Splitting Rules.kt

Each rule goes where it's used:

| Rule | Goes to | Used by |
| --- | --- | --- |
| `STALL_MS`, `SCREEN_GRACE_MS`, `PLAYING`, `WALK_ESCAPE_MS`, `RESUME_MS` | `alarm/AlarmRules` | AlarmService, AlarmSettingsRepository, SettingsActivity, tests |
| `resumeRing`, `nextRing`, `toneNeeded`, `isProgress`, `stepsLeft`, `raisedVolume` | `alarm/AlarmRules` | AlarmService, AlarmScheduler, AlarmSettingsRepository |
| `pickVideo`, `shufflePool`, `canDelete`, `canLeaveShuffle`, `parseVideoId` | `videos/VideoRules` | AlarmScheduler, AlarmSettingsRepository, VideoLibrary, MainViewModel, VideoCard, VideoPicker, OfflineSettings |
| `ytDlpVersion`, `isNewerYtDlp`, `checksumOf` | `ytdlp/YtDlpRules` | YtDlpUpdater |
| `size`, `duration` | `videos/VideoText` (display text, next to what uses it), with their tests | VideoText, VideoCard, OfflineSettings |

Keep them as `object`s, so a call reads `AlarmRules.nextRing(...)` as it did `Rules.nextRing(...)`.

## Steps

Each step is its own commit and gets checked on its own (see "Checks"). Do them in this order: each one is
smaller to review when the one before it has already landed.

### 1. Split Rules.kt, in the root package

Make `AlarmRules.kt`, `VideoRules.kt` and `YtDlpRules.kt` in `com.ytalarm` and move the rules as in the table.
Move `size` and `duration` into `VideoText`, and their tests into `VideoTextTest`. Point the call sites at the new objects. No package changes yet, so the diff
is only the split. README's "Tests" section says the decisions are in `Rules.kt`: name the three new files.

### 2. Move the screens' composables out of the activity files, in the root package

- `MainActivity.kt`: `MainScreen` and its private helpers (`AlarmTimeDialog`, `Clock`, `Problem`,
  `statusLine`) to `MainScreen.kt`.
- `SettingsActivity.kt`: `SettingsScreen` to `SettingsScreen.kt`.
- `RingActivity.kt`: both `RingScreen`s, `RingButton` and the preview to `RingScreen.kt`. The WebView and
  PlayerView code stays in the activity, which owns their lifecycle.

A `private` declaration used by both the activity and its screen won't compile once they're in different
files: make it `internal`, or move it to the side that uses it.

### 3. Move the files into their packages

- `git mv` each file, so history follows it. Change its `package` line, and add the imports the compiler
  asks for. Android Studio's Move refactoring does both. From a script, let the compiler find the missing
  imports.
- Move the unit tests to match their subjects:
  - `alarm/`: SchedulingTest, NextRingTest, RingingRulesTest, StepsTest, ToneTest
  - `videos/`: VideoLibraryTest, DownloadsTest, VideoRulesTest, ParseVideoIdTest, VideoTextTest
  - `ytdlp/`: YtDlpUpdaterTest, YtDlpCheckTest
  - `ui/main/`: MainScreenTest. `ui/settings/`: SettingsScreenTest. `ui/`: ComponentsTest
  - Root package, with the classes they test: AlarmServiceTest, SavedVideoTest, DownloadWorkerTest (`DownloadWorker` stays in
    the root package, see Decisions), TestSettings.kt (shared helpers)
- `internal` is visible across the whole module, so the tests can still reach what they use. Only imports change.
- Hilt needs nothing new: `AppModule` can provide classes from any package, and `@HiltViewModel` works anywhere.
- Look for full class names outside Kotlin: `grep -rn "com\.ytalarm\.[A-Z]"` over `app/src/main/res`,
  `app/proguard-rules.pro`, `scripts/` and the manifest. As of writing, only `scripts/reboot-test.sh` names one
  (`RebootDeviceTest`, which stays put). The manifest's names are relative (`.MainActivity`) and don't move.
- `README.md` names files without paths (`Theme.kt`, the `*Rules.kt` files), so it needs no change here. Leave the older plans in `docs/` as they are: they record
  what was true when they were written.

### 4. Move the manifest classes and the workers into their features

Separate commit, after the phone check of step 3.

- `alarm/`: `AlarmService.kt`, `Receivers.kt` (`AlarmReceiver`, `BootReceiver`).
- `ui/main/`: `MainActivity.kt`. `ui/settings/`: `SettingsActivity.kt`. `ui/ring/`: `RingActivity.kt`. Each
  activity then sits next to its screen and ViewModel.
- `DownloadWorker` back into `videos/Downloads.kt`, and `YtDlpCheckWorker` back into `ytdlp/YtDlpUpdater.kt`,
  where they were before step 3. Delete `Workers.kt`.
- `App`, `AppWork`, `AppModule`, `AppEntryPoint` and `Stores` stay in the root package: they're app-wide, so
  the root is their proper place, not a leftover.
- Manifest: `.alarm.AlarmService`, `.alarm.AlarmReceiver`, `.alarm.BootReceiver`, `.ui.main.MainActivity`,
  `.ui.settings.SettingsActivity`, `.ui.ring.RingActivity`. Update its comment about `DownloadWorker` if needed.
- Tests: `AlarmServiceTest` and `SavedVideoTest` (the service playing a saved video) to `alarm/`,
  `DownloadWorkerTest` back to `videos/`. `TestSettings.kt` stays in the root: it's shared. The device tests
  stay in the root too: they test the whole app, and `scripts/reboot-test.sh` names `com.ytalarm.RebootDeviceTest`.
- `scripts/release-smoke-test.sh`: `open_app` starts `$pkg/.MainActivity`, which becomes
  `$pkg/.ui.main.MainActivity`. `worker_done` matches `class=$pkg\.$1`, so pass it `videos.DownloadWorker`
  and `ytdlp.YtDlpCheckWorker` (or match the class name's end).
- Look again for names in strings: `grep -rnE "\.(MainActivity|SettingsActivity|RingActivity|AlarmService|AlarmReceiver|BootReceiver)\b|DownloadWorker|YtDlpCheckWorker"`
  over `scripts/`, the manifest, `README.md` and `.github/`. Tests compare `AlarmReceiver::class.java.name` and
  the like, which follow the move by themselves.
- Mark the reversed decisions in this plan (done when this step was written) and update the layout above.

## Checks

For every step:

- `gradlew test` (278) and `gradlew lint`.
- `gradlew assembleRelease`: R8 must still build. `app/proguard-rules.pro` names no `com.ytalarm` class, so
  nothing there should need to change.

After step 3, also:

- Emulator, with `ANDROID_SERIAL=emulator-5554` and the CLI helper force-stopped first: the full device tests
  (16), `scripts/reboot-test.sh --pin`, and `scripts/release-smoke-test.sh` (R8 with the new package names).
- Install over the current release on the emulator, then confirm the daily alarm still shows in
  `adb shell dumpsys alarm` for `com.ytalarm/.AlarmReceiver` without opening the app. That's the check that
  the manifest classes really didn't move.
- Then on the phone, as with the architecture plan: install over its release, open the app, check the alarm
  time and settings, and Test in 10 s.

After step 4, also:

- The same emulator checks as after step 3, with the smoke test's names updated.
- Install over the current release (step 3's) on the emulator without opening the app. `adb shell dumpsys alarm`
  should show the alarm for `com.ytalarm/.alarm.AlarmReceiver`, not the old name. Then look at
  `adb logcat -s WM-WorkerWrapper` for old worker names failing, open the app, and check the yt-dlp check is
  queued again under `com.ytalarm.ytdlp.YtDlpCheckWorker` (`adb shell dumpsys jobscheduler`).
- On the phone: install over its release, then before going to bed: open the app, check "Alarm on" and the time,
  Test in 10 s, and put the launcher icon back if it went.

## Status

- Step 1 done 2026-12-07: unit tests (278), lint and the release build pass. `duration` turned out to be
  used by `VideoText` and `OfflineSettings`, so it moved to `VideoText` with `size` instead of being deleted.
- Step 2 done 2026-12-07: `MainScreen.kt`, `SettingsScreen.kt` and `RingScreen.kt`. Nothing `private` was shared
  between an activity and its screen. Unit tests (278), lint and the release build pass.
- Step 3 done 2026-12-07, except the phone check. `DownloadWorker` and `YtDlpCheckWorker` stayed in the root
  package (`Workers.kt`, see Decisions). The new test order showed that `SchedulingTest`'s boot tests used
  WorkManager without setting it up; the error had surfaced in no test until `ComponentsTest` ran after them.
  It now sets up WorkManager before each test. Checks: unit tests (278), lint and the release build, from clean;
  device tests (14 pass, the 2 reboot ones are for the script; the two Home tests failed once on the busy
  emulator and passed on rerun); `reboot-test.sh --pin`; the release smoke test (its last step, adding a missing
  video, missed its taps and was done by hand: the video failed to save and yt-dlp updated to nightly);
  installing over v1.0.63 kept the alarm for `com.ytalarm/.AlarmReceiver` without opening the app.
- Step 4 done 2026-12-07, except the phone check. Found on the way: the device tests' `openApp()` started
  `$pkg/.MainActivity` by name (the earlier grep missed `androidTest`); it now uses `MainActivity::class.java.name`.
  The smoke test's "Add" tap ran once, right as the keyboard opened, when a UI dump can come back empty; it now
  retries like the other taps (this was also why its last step failed after step 3). Checks: unit tests (278),
  lint and the release build, from clean; device tests 14 pass (the Home test's "tone after Home" flake still
  turns up about one run in three); `reboot-test.sh --pin` (saved video played while locked); the smoke test
  (one run couldn't read yt-dlp's status in Settings, also a single-attempt step; by hand it showed nightly,
  signature checked). Installing over v1.0.68 mid-download, without opening the app: the alarm was set again for
  `.alarm.AlarmReceiver`. The old `.AlarmReceiver` alarm stays in AlarmManager for the same time, but its
  broadcast reaches no receiver (tried with `am broadcast -n com.ytalarm/.AlarmReceiver`): nothing runs, nothing
  crashes. The interrupted download failed once (`ClassNotFoundException: com.ytalarm.DownloadWorker`) and ran
  again as `com.ytalarm.videos.DownloadWorker` when the app opened. The old yt-dlp check entry couldn't be forced
  early (WorkManager delays a periodic job run before its time), so its fail-and-requeue wasn't seen.
