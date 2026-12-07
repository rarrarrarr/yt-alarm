# Replacing polling with flows

Plan written 2026-12-06, after the Compose move (docs/compose-plan.md). **All five steps built 2026-12-06**,
checked on the emulator only; see "Status" at the end for where it differs from the plan.

## Where we are

Compose screens re-read their state on a timer, `pollWhile` in `Components.kt` (a counter that goes up every
N ms while the screen is resumed or started):

| Screen | Every | Reads | From |
|---|---|---|---|
| Ring (`RingScreen`) | 250 ms | `stepsLeft`, `snoozeAllowed`, `videoNotPlaying` | `AlarmService` fields and companion |
| Main (`MainScreen`, `VideoCard`, `VideoPicker`) | 1 s | `AlarmState`, `CardState`, `PickerState` | AlarmScheduler prefs, `VideoLibrary`, `Downloads.progress` |
| Settings (`SettingsScreen`, `OfflineSettings`) | 1 s | `Prefs`, `OfflineState` (with the yt-dlp line) | AlarmScheduler prefs, `VideoLibrary`, `Downloads.progress`, the `ytdlp` prefs |

Each screen also has a `changed` counter, bumped by its own buttons so a change shows before the next tick.

## The idea

Each source of state says when it changes, as a Kotlin `StateFlow` (or a `Flow` of change signals), and the
screens collect it with `collectAsStateWithLifecycle()`, which, like `pollWhile`, stops while the screen is in
the background. A screen then redraws when something changed and only then.

What polling gave for free and flows don't: a write that doesn't announce itself still showed within a
second. So every write has to go through one place that announces it. Each step below names those places.

**No timer as a safety net.** Screens already re-read on resume (`LifecycleResumeEffect`), and that stays,
so anything missed shows on coming back to the screen. A slow timer as well would hide a missed write
instead of showing it.

## Steps

Each step builds, passes `gradlew test`, and works on its own, so a session can stop after any of them.

### 1. Ring screen: `AlarmService.ring: StateFlow<RingState>`

- `data class RingState(val stepsLeft: Int, val snoozeAllowed: Boolean, val videoNotPlaying: Boolean)` in a
  `MutableStateFlow` in `AlarmService`'s companion. With nothing ringing it holds the not-ringing value
  (0 steps, Snooze allowed, no message), as the screen assumes today for `instance == null`.
- A private `publish()` recomputes it from the service's fields. Called from: `begin()`, a step counted (the
  sensor listener and `stepTaken()`), `startTone()`/`stopTone()` (they change `tonePlaying`, which
  `videoNotPlaying` reads), `videoPosition` (sets `videoStarted`), `videoFailed`, `screenCreated` (resets
  them), and `stopAlarm()` (back to not ringing). `StateFlow` drops equal values, so calling it often is
  free. The sensor listener runs on the main thread; `MutableStateFlow` is thread-safe either way.
- **Time:** with "Unlock without walking", `stepsLeft` drops to 0 after `Rules.WALK_ESCAPE_MS` of ringing
  with no event. `begin()` posts a one-shot `handler.postDelayed(::publish, WALK_ESCAPE_MS)` (removed with
  the handler's other callbacks on stop).
- `RingScreen` collects it; `pollWhile(250, …)` goes. `RingActivity`'s STOP/Snooze clicks keep reading
  `instance?.stepsLeft` directly (a click must see the true value, not the last drawn one).
- The 1 s watchdog `Handler` stays: it does work (stall, mute, Do Not Disturb checks), not screen refresh.
- Tests: `AlarmServiceTest` steps the clock for the screen to catch up (`mainClock.advanceTimeBy`); with a
  flow it should only need `waitForIdle()`. Add a test that the 10-minute escape enables STOP with no step.

### 2. Downloads: `DownloadWorker` becomes a `CoroutineWorker`, progress through WorkManager

- `DownloadWorker : CoroutineWorker`. `doWork()` is `suspend`; `Downloads.save` stays blocking and runs in
  `withContext(Dispatchers.IO)` (CoroutineWorker's default dispatcher is already `Dispatchers.Default`; IO
  suits a download that blocks on yt-dlp). `isStopped` and `onStopped()` (cancels yt-dlp) still work.
- Progress: `setProgress(workDataOf(PERCENT to p))` instead of `Downloads.progress[id] = p`. WorkManager
  stores progress in its database, so send only whole-percent changes (the notification keeps its 5% step).
  The callback from `save` is not suspend: progress is sent with `setProgressAsync` from it, or `save`
  reports into a `MutableStateFlow<Int>` that a coroutine in `doWork` forwards. Use the second (one place
  that throttles, no blocking from yt-dlp's thread).
- `setForegroundAsync(...).get()` becomes `setForeground(...)` (suspend), with the same catch.
- The UI: `Downloads.progress(c): Flow<Map<String, Int>>` from
  `WorkManager.getWorkInfosByTagFlow(TAG)`: running jobs' `progress.getInt(PERCENT, -1)`, by the id in their
  tags (add `tag("id:$id")` when queueing, since a WorkInfo doesn't carry its input data). Only while unlocked:
  `WorkManager.getInstance` before the first unlock is the same problem Downloads already guards; the main
  and Settings screens aren't directBootAware, so they don't run then.
- `Downloads.progress` (the `ConcurrentHashMap`) goes. Bonus: progress now also shows for a job WorkManager
  runs in another process start (it didn't before: "Only this process's downloads").
- Tests: `DownloadWorkerTest` moves from `TestWorkerBuilder` to `TestListenableWorkerBuilder` and
  `runBlocking { worker.doWork() }`; "no progress left behind" becomes a check on the progress sent.
  `work-testing` already has it.

### 3. Video list: `VideoLibrary.changes`

- `VideoLibrary` keeps a `MutableStateFlow<Long>` version, bumped at the end of `write()` (every change
  already goes through it: `add`, `update`, `remove`, and `all()` when the files on disk disagree).
  Downloads in WorkManager run in the same process, so they bump it too.
- Screens use it as a key: `remember(version, …) { CardState.read(c) }`, as they use `tick` now. The state
  is still read from disk on a change, not kept in memory: the files on disk have the last word.

### 4. Settings: prefs change flows

- `AlarmScheduler.changes(c): Flow<Unit>` and `YtDlpUpdater.changes(c)` (the `ytdlp` prefs), each a
  `callbackFlow` around `registerOnSharedPreferenceChangeListener`. The listener is held weakly by Android,
  so the `callbackFlow` holds it for as long as it's collected. Listeners fire only for writes through the
  same `SharedPreferences` object in the same process: `prefs(c)` returns Android's cached object, and
  everything runs in one process, so that's every write (the service's snooze and next-day reschedule, the
  receivers, the workers).
- `MainScreen`, `SettingsScreen`, `OfflineSettings`, `VideoCard`, `VideoPicker` key their reads on these
  instead of `tick`. Permission problems and `stepCountingText` stay read on resume, as now.
- Time: the status line's "Snoozed until" compares with the clock, but the snooze firing removes
  `snooze_until`, which is a prefs change, so it updates.

### 5. Clean-up

- Delete `pollWhile`. Drop the `tick` parameters of `VideoCard`, `VideoPicker`, `OfflineSettings`. Keep the
  `changed` counters only where a click changes something no flow covers (most go: the flows now announce
  the screens' own writes too).
- Update the comments that describe polling (RingScreen, SettingsScreen, VideoCard, OfflineSettings) and
  compose-plan.md's note that flows come later.

## Checks

- `gradlew test` after each step; `gradlew lint`.
- Emulator: RingingDeviceTest, SavedVideoDeviceTest, LockScreenDeviceTest, `scripts/reboot-test.sh --pin`.
- `scripts/release-smoke-test.sh` after step 2 (the worker change, under R8): download, progress on the
  card, signed yt-dlp update, Test in 10 s.
- By hand on the emulator: walk-to-stop count drops at once on each step (step through
  `adb emu sensor set acceleration …` or a test hook), a download's percentage moves on the card and in
  Settings, deleting/retrying/adding a video shows at once, snoozing from the ring screen shows "Snoozed
  until" on the main screen.

## Status (2026-12-06)

Built, all steps. Where it differs from the plan above:

- Steps 3 and 4 became one composable, `changes()` in `Components.kt`: a count that goes up on any change to
  the video list, the alarm prefs or the yt-dlp prefs, and on each resume (which replaced `MainScreen`'s own
  resume counter for permissions). The screens key their reads on it. Only Settings keeps a counter of its
  own, for the "Physical activity" prompt's answer, which changes no setting.
- Step 2: the progress data carries the video's id (`DownloadWorker.ID`), so no per-video tag is needed and
  jobs queued by an older version report progress too. The worker stops yt-dlp from the progress
  coroutine's `finally` when `isStopped`, since CoroutineWorker's `onStopped` is final.
- The ring screen's 10-minute escape has its own timer, though the watchdog's tone checks also publish
  each second.
- The card behind the picker sheet now updates as a video is added (MainScreenTest checks both show it).

Checked: `gradlew test` (all pass, with new tests: a step shows with no time passing, changes made
elsewhere show at once, the worker's progress), lint, all device tests, `scripts/release-smoke-test.sh`
(release build under R8: download, Test in 10 s, signed nightly update, no crashes),
`scripts/reboot-test.sh --pin`.

Not seen yet: a download's percentage moving on screen (on the emulator downloads finish too fast to
watch), walk to stop on the phone with real steps, anything on the phone.

Later (2026-12-06): `changes()` became `appChanges()` in `ScreenViewModel.kt`, a Flow each screen's ViewModel
(MainViewModel, SettingsViewModel; RingViewModel follows `AlarmService.ring`) reads its state again on. The
screens call `refresh()` on resume, and Settings after the "Physical activity" prompt, in place of the counters.
