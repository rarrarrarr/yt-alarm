# The rest of the architecture move

Plan written 2026-12-06, after screen state moved into ViewModels (7ff4bfa). All steps are built; see "Status".

The global guidance for new Android apps asks for: each screen's state in a `ViewModel` as a `StateFlow`,
collected with `collectAsStateWithLifecycle()`; repositories that expose `Flow`s; DataStore instead of
SharedPreferences; no polling or `LiveData`; Hilt with KSP for dependency injection; R8 on for release.
yt-alarm wasn't started that way, but most of it is now in place:

| Item | State |
|---|---|
| ViewModel per screen, `StateFlow`, `collectAsStateWithLifecycle()` | Done (7ff4bfa): MainViewModel, SettingsViewModel, RingViewModel |
| Events go up as ViewModel calls | Done (7ff4bfa) |
| No polling, no LiveData | Done (docs/flows-plan.md) |
| WorkManager's Flow API | Done (`Downloads.progress`) |
| R8 on for release | Done (e1aef34) |
| Room | Not needed: the app's only list is `VideoLibrary`, a small JSON file. Not planned |
| Screen reads off the main thread | Done: step 1 |
| DataStore instead of SharedPreferences | Done: steps 2 and 3. One blocking read is left, on purpose: a screen's first frame |
| Hilt with KSP | Done: step 4 |

## Where we are

- **Settings live in two SharedPreferences files.**
  - `alarm` is in device-protected storage (`AlarmScheduler.prefs`), so the alarm can be set and ring after a
    restart before the first unlock. It's read about 35 times in `AlarmScheduler`, and through it by
    `AlarmService`, the receivers, `Downloads`, the workers and the three ViewModels.
  - `ytdlp` is in normal storage (`YtDlpUpdater.prefs`), next to the yt-dlp folder it describes. It's read
    by `YtDlpUpdater` and Settings' yt-dlp line.
- **Every write is synchronous** (`Prefs.save`, which uses `commit()`), because the process can end right
  after a setting changes: `apply()` once lost the alarm time that way.
- **Every read is synchronous too**, which the receivers rely on. `AlarmReceiver.onReceive` calls
  `scheduleNext`, `snoozeRang` and then `startForegroundService`. `BootReceiver` reschedules and queues
  downloads. `AlarmService` reads walk to stop, the snooze length and the wake-up video while it rings.
- **Changes are announced** by `SharedPreferences.changes()` (Prefs.kt), a `callbackFlow` over the change
  listener, plus `VideoLibrary.changes`. `appChanges()` (ScreenViewModel.kt) merges them for the ViewModels.
- **Screen reads run on the main thread.** `ScreenViewModel.read()` runs on `viewModelScope`'s main
  dispatcher. `VideoLibrary.all()` reads the list file and checks each video's files on disk, and the main
  screen calls it on every change.
- **The data classes are Kotlin `object`s that take a `Context`** (`AlarmScheduler`, `VideoLibrary`,
  `Downloads`). Tests swap parts through `internal var`s (`Downloads.makeDownloader`) and
  constructor parameters (`YtDlpUpdater`'s `Http`). Each ViewModel has a hand-written `Factory` that gets
  the `Application` from `CreationExtras`. The default factory can't be used: its `AndroidViewModelFactory`
  keeps the first `Application` it sees, which broke Robolectric tests (7ff4bfa).
- **There's no dependency injection.**

## Order, and why

1. **Screen reads off the main thread.** Small, and needs nothing below it.
2. **yt-dlp status to DataStore.** A small file in normal storage with few callers, so it tries out DataStore
   at low risk.
3. **Alarm settings to DataStore.** The risky one: direct boot, the receivers and the ringing service.
4. **Hilt with KSP.** Last, so that each class it injects already has its final shape. It's the step most
   worth questioning, too (see "Decisions").

Each step is its own commit and gets checked on its own (see "Checks"), as in the earlier plans.

## 1. Screen reads off the main thread

In `ScreenViewModel`, run the re-reads on `Dispatchers.IO`: `.map { read() }.flowOn(io)`.

**Keep the first read synchronous** (the `stateIn` initial value). Otherwise the first frame would have no
state, and every screen would need a loading state just to flash it for a few milliseconds. That leaves one
main-thread read when a screen opens; every later one runs off the main thread.

**Make the dispatcher a constructor parameter** (`io: CoroutineDispatcher = Dispatchers.IO`). Tests pass
`Dispatchers.Main` so that Compose's idling still waits for them. On a real IO thread,
`compose.onNodeWithText` would run before the state updates. The screen tests build their ViewModel by hand,
as `MainScreenTest.testMessageGoesOnceTheTestAlarmHasRung` already does. This also makes them independent of
the factories.

The action methods (`setAlarm`, `pick`, `addVideo`, …) still write synchronously on the main thread until
step 3. They're quick writes, and step 3 makes them suspend.

**`MainViewModel` reads its `SavedStateHandle` through `getStateFlow`** (time picked, message and its end).
Its own map isn't safe to read off the main thread while the buttons write it; a StateFlow's `value` is.

**Thumbnails** already decode on `Dispatchers.IO` (`Thumbnail` in Components.kt). Leave them.

Check: turn on StrictMode's disk-read detection in debug builds for a session and use every screen.
Afterwards, only the opening read should be reported.

Result (2026-12-06, emulator): every `read()` report came from the opening read. The rest were
`appChanges()` opening the two SharedPreferences files when a screen opens (steps 2 and 3 remove them), and
writes and reads outside `read()`: `MainActivity.onResume`, `BootReceiver`, the buttons and toggles
(step 3).

## 2. yt-dlp status to DataStore

- **A Preferences DataStore** named `ytdlp`, in normal storage like now, created once
  (`PreferenceDataStoreFactory.create`) with a `SharedPreferencesMigration` from the `ytdlp` file. The
  migration copies the keys once and deletes the old file.
- **`YtDlpUpdater`'s readers become one `Flow<YtDlpStatus>`**: version, channel, updated, checked, problem.
  They're `installedVersion`, `installedChannel`, `updatedAt`, `checkedAt` and `problem` now.
- **Its writes become `suspend`** (`dataStore.edit`). `edit` returns once the file is written, the same
  guarantee `commit()` gives now.
- **`YtDlpCheckWorker`** becomes a `CoroutineWorker` so that it can call them. `DownloadWorker` already is one.
- **`Downloads.save`**, which compares the installed version with the one last tried, reads it with `first()`.
  It's already called from `DownloadWorker`'s coroutine.
- **`YtDlpUpdater.changes()` goes away.** `appChanges()` maps the status flow to `Unit` instead.

`dropIfOlderThanBundled` and the bundled pin (`BuildConfig.YTDLP_BUNDLED`) don't change.

Tests: `YtDlpUpdaterTest` and `YtDlpCheckTest` run in `runTest`. DataStore writes a real file under
Robolectric, so the tests need no fake. Each test needs its own file, or a scope that's cancelled at the end
of the test: DataStore refuses two instances on the same file in one process.

### As built

The build differs from the plan above in these ways:
- **`appChanges()` doesn't include the status.** Only Settings shows it, so `SettingsViewModel` keeps it in a
  `StateFlow` (`SharingStarted.Eagerly`, first value read when the ViewModel is made) and adds it to its own
  `changes()`. `read()` reads the StateFlow's `value`.
- **`read()` doesn't suspend.** A first try had it call `status.first()`. That waits on DataStore's own
  thread, and Compose's idling in tests doesn't wait for it, so the screen tests checked the screen before it
  updated.
- **One DataStore per Application**, in a map. Robolectric gives each test a new Application, and an earlier
  test's ViewModels are never cleared, so they keep reading. With one cached store, they opened a second
  DataStore on their own test's file, and DataStore refused it.
- **`YtDlpUpdates` is no longer a `fun interface`**: its methods suspend, which a fun interface can't have.
  `update` holds a `Mutex` instead of `synchronized`, and runs on `Dispatchers.IO`.
- **`dropIfOlderThanBundled` suspends.** `YtDlpDownloader` calls it with `runBlocking`, once per process, on
  a download's IO thread.
- **Tests use `runBlocking`**, not `runTest`, which would have needed kotlinx-coroutines-test.
- **A corrupt status file is replaced with an empty one**: losing it only costs Settings' yt-dlp line until
  the next check.

Checked also by installing it over the previous release on the emulator: the nightly yt-dlp recorded there was
still shown in Settings.

## 3. Alarm settings to DataStore

The biggest step, so it's split in three, each its own commit:

- **3a. The store** (built): the settings move to a DataStore, with the migrations. `AlarmScheduler` keeps its
  synchronous functions, which block on the DataStore for now (`runBlocking`), as SharedPreferences' did.
  This tests the risky part (direct boot, the migrations, an update over the old version) on its own.
- **3b. The synchronous callers:** the receivers and the ringing service, as in "The synchronous callers"
  below.
- **3c. The rest:** suspending writes from the screens and `Downloads`, and the blocking functions go.
  Built differently from the plan below: see "As built (3c)".

### The store (3a, as built)

- **A Preferences DataStore** named `alarm`, in device-protected storage:
  `produceFile = { File(device.filesDir, "datastore/alarm.preferences_pb") }`, `device` being
  `createDeviceProtectedStorageContext()`. Not `preferencesDataStoreFile()`, as this plan first said: that
  uses the application context's folder, in normal storage, whichever context it's called on. Before the
  first unlock that storage can't be opened, and `scripts/reboot-test.sh --pin` would fail.
  `SchedulingTest.settingsAreInDeviceStorage` checks it.
- **Migrations, in this order** (corrected: the old `video` key comes from the file, so its move has to come
  after the copy, not before):
  1. The move from normal storage (`moveSharedPreferencesFrom`, only while unlocked). It stays for phones that
     skipped versions.
  2. `SharedPreferencesMigration` from the device-protected `alarm` file, which it then deletes.
  3. `MoveVideoSetting` (the old single `video` key; on a new install, the default video).

  All three run in the DataStore's migrations, so the first read in each process does them, before or after
  the first unlock.
- **One DataStore per file per Application**, in `Stores` (Stores.kt), which `YtDlpUpdater` now uses too.
- **A damaged file reads as empty**, as SharedPreferences did with a damaged file: the alarm off, the app
  usable.
- **Changes are announced by a counter** that each write raises once it's saved, not by the DataStore's
  flow, which sends from DataStore's own thread (see step 2). Prefs.kt is gone.
- **Tests** set settings through the store (`editAlarmSettings` in TestSettings.kt) once it's open. Before
  that, writing the old SharedPreferences file still works and goes through the migration.

Checked: `gradlew test`, lint, the device tests, `reboot-test.sh --pin` (set and rang before the first unlock,
the saved video playing) and the release smoke test. Also installed over the previous release on the emulator
with the alarm on, snoozed, walk to stop and snooze-needs-walking on, 1080p and Wi-Fi only off: all of it
was still there, and Android had both alarms again.

### The rest (3c, as planned)
- **Settings become typed:** an `AlarmSettings` data class (enabled, hour, minute, snooze minutes, snoozed
  until, snooze video, walk settings, wake video, shuffle and its exclusions, save videos, quality, Wi-Fi
  only, last played), built by a `Flow<AlarmSettings>`. The repository that holds it replaces
  `AlarmScheduler`'s getters. `AlarmScheduler` keeps the AlarmManager work (`scheduleNext`, `setAt`,
  `testIn`) and takes the settings it needs as arguments.
- **Writes become `suspend`** and announce themselves through the flow.

### The synchronous callers (3b)

These are what make the step risky. Each one keeps its current timing.

- **`AlarmReceiver`:** calls `startForegroundService` first, synchronously, as soon as `onReceive` runs. The
  exemption that lets an exact alarm start a foreground service from the background is short. Then
  `goAsync()` with a coroutine does `scheduleNext` and `snoozeRang`, and calls `finish()` when they're done.
  The fallback banner (`postFallbackNotification`) stays synchronous.
  - **A race to fix first** (found while planning 3a): `snoozeRang` sets the video a snooze replays, and the
    service's `startRing` reads it. With the service started first, `startRing` could run before
    `snoozeRang`, and a snooze would shuffle to another video. So the service does `snoozeRang` itself, just
    before `startRing`, and the receiver does it only when the service was refused (the fallback banner).
- **`BootReceiver`:** `goAsync()` for reschedule, restore snooze and queue downloads. `goAsync` allows about
  10 s, and the first read (migration included) takes milliseconds.
- **`AlarmService`:** `startForeground` happens before any read, as now. The settings it uses while ringing
  (walk to stop, steps, snooze needs walking, unlock without walking, the wake-up video or the shuffle) are
  read once with `first()` in `onStartCommand`'s coroutine, before it picks the video. The service already
  has a scope for its watchdog and tone checks. A settings change during a ring doesn't need to reach the
  ring in progress (it doesn't now either).
- **`RingActivity.onCreate`** reads the wake-up or last-played video to make the WebView. It gets it from
  `AlarmService.instance?.ringingVideo` as now. For the fallback-banner path it uses a `first()` in
  `lifecycleScope` before loading the page, with the tone covering the gap as it does when the video is late.
### As built (3b)

- **`AppWork`** (App.kt): one app-wide scope, on the main thread, for work that outlives the call that starts
  it. The receivers' `goAsync()` work runs in it and `finish()`es when done. So does `MainActivity.onResume`'s
  `scheduleNext` + `queueAll`, with the application context. Tests wait for it with `awaitAppWork()`
  (TestSettings.kt), which runs the main looper until it's done. With `goAsync()` returning null when a test
  calls `onReceive` directly, no `PendingResult` support is needed.
- **`AlarmReceiver`** starts the service first, then `scheduleNext` in `AppWork`. `snoozeRang` moved into the
  service, as above. The receiver still does it when the service is refused, and so does the service when it
  falls back to the banner. A second alarm while one rings is also forgotten there, as before.
- **`AlarmService.begin()`** does at once what needs no setting (volumes, audio focus, the watchdog). Then, in
  `AppWork`: `snoozeRang`, `settings()`, `startRing`, and `ready()` sets up walk to stop and the saved video's
  player, opens the ring screen and sets `ready`. Until `ready`:
  - STOP and Snooze are refused (`stopAllowed`, `snoozeAllowed`), from the ring screen and the notification.
  - The first notification has no buttons. `ready()` replaces it (`startForeground` again) with the ones the
    walk settings allow.
  - The watchdog plays no tone, unless it takes longer than the screen's grace period (3 s): if the read
    never ended, the tone would still play.
- **`RingActivity`** waits for `AlarmService.ring`'s `ready` before choosing between the player and the
  WebView. The full-screen notification can open it before the service is ready. From the fallback banner
  (nothing ringing) it reads the last video with `settings()` instead of blocking.
- **`AlarmSettings`**, the typed data class planned for 3c, exists already: `AlarmScheduler.settings()`
  returns it, and the service keeps the one its ring started with.
- **A deadlock, found and fixed:** DataStore runs part of a read in the caller's coroutine. A read started
  from a main-thread coroutine (`AppWork`) then needs the main thread for its next step. If a blocking read on
  the main thread (`runBlocking`, as the screens still do) waits for it meanwhile, neither ever continues: the
  unit tests hung at `openingTheAppWithTheAlarmOffSetsNothing`. `AlarmScheduler` now reads and writes on
  `Dispatchers.IO` whoever calls, and `YtDlpUpdater.status()` is `flowOn(Dispatchers.IO)`. **Keep that in
  3c**: while any blocking read is left, no DataStore call may run on the main thread.
- Checked: `gradlew test`, lint, the device tests, `reboot-test.sh --pin` and the release smoke test. By
  hand, with walk to stop on: the notification offered only Snooze and said to walk, and the ring screen
  showed the steps. Snooze worked, and Turn off cancelled it.

### The rest (3c)

- **`Downloads`** (queueAll, requeue, retry) reads quality, Wi-Fi only and the video list, from the main
  thread (screens, `MainActivity.onResume`) and from workers. These become `suspend` functions called from
  `viewModelScope` or the workers. (`MainActivity.onResume`'s `scheduleNext` + `queueAll` already run in
  `AppWork`, from 3b.)
- **`RingViewModel`** still reads the snooze length blocking when it's made. It can take it from the service's
  settings.
- **The ViewModels:** `read()` becomes a `combine` of the settings flow, the video list and the yt-dlp
  status, so `ScreenViewModel`'s re-read-on-signal approach gives way to real state flows. `refresh()` stays
  for the permissions, which nothing announces.

### As built (3c)

- **`AlarmScheduler`'s getters are gone.** Everything reads `settings(c)`, one `AlarmSettings`, and every
  function that writes or reads a setting suspends: the setters, `canDelete`, `deleteVideo`,
  `savedVideoWillPlay`, `snooze`, `cancelSnooze`, `enable`, `disable`. The blocking `prefs`/`save` are gone.
  The getters' descriptions moved onto `AlarmSettings`' fields.
- **No `combine`, no `Flow<AlarmSettings>`.** `ScreenViewModel` keeps re-reading on a signal, with `read()` now
  a suspend function. A screen's state comes from the settings, the video list, `SavedStateHandle`, the
  permissions and (Settings) the yt-dlp status, and only some of those are flows; after DataStore's first
  read the settings are in memory, so reading them again is cheap. `AlarmScheduler.changes` stays the signal.
- **The one blocking read left:** a screen's first state, `runBlocking { read() }` in `ScreenViewModel`, so
  the first frame has it (step 1's decision). It's safe because `AlarmScheduler` reads on IO (3b's deadlock).
- **The state builders take the settings:** `AlarmState.from`, `CardState.from`, `PickerState.from`,
  `OfflineState.from`, all from the one read.
- **The screens' buttons** launch in `viewModelScope`. Those that answer at once decide from the state shown:
  `pick` refuses to leave the last saved video out of the shuffle from the picker's state (`setInShuffle`
  checks again when it saves), and Set alarm takes the time shown.
- **`Downloads`**: `queueAll`, `requeue`, `retry` and `delete` suspend, and `queue` is given Wi-Fi only.
  `DownloadWorker` reads the quality with `settings()`.
- **`RingViewModel`** takes the snooze length from `AlarmService.ringSettings` (the settings the ring started
  with, now public), or reads it if there's no ring.
- **Snooze** (`AlarmService.snooze`) saves in `AppWork`, then stops the ring. Stopping first would be quicker
  by milliseconds, but the process could end before the snooze was saved.
- **Tests:** `settingsNow(c)` replaces the getters, and `runBlocking` wraps the suspending setters. Compose
  doesn't wait for IO, so `Stores.onIo` counts the reads and writes under way, until their callers resume
  (`Stores.busy`). The screen tests register `settingsIdling(app)` with Compose, and `settingsNow` and
  `awaitSettings` wait for the count. It's kept per Application: a test that ends mid-read never resumes
  (Robolectric drops the main thread's messages) and mustn't hold up the next.
- **Two test traps:**
  - Robolectric holds `System.currentTimeMillis` still, so a wait loop timed by the clock never times out.
    The test helpers count their sleeps instead.
  - A test that leaves `AppWork` running (a snooze not waited for) made every later `awaitAppWork` wait for
    it. On timing out, the helper now cancels what's left, so only one test fails.

### Tests

Learned in step 2: a screen's `read()` mustn't suspend on a DataStore, because Compose's test idling doesn't
wait for DataStore's thread. (3c: it does suspend now, and the tests wait with `Stores.busy`.)

### Done when

All of these pass: `scripts/reboot-test.sh --pin` (the alarm is set and rings before the first unlock), the
lock-screen and ringing device tests, the release smoke test, and an update installed over the previous
release on the phone, keeping its alarm time, snooze, video list and walk settings. Check that last one
before the phone's next morning alarm, not after.

## 4. Hilt with KSP

Chosen 2026-12-07, for the habits and for code that's easier to test (see "Decisions"). Split in two, each its
own commit:

- **4a. The setup** (built): the plugins, the app, the workers, the activities and the ViewModels. The
  `object`s stay as they are.
- **4b. The objects** (built) become injected `@Singleton` classes, and their callers take them injected.

### As built (4a)

- **Versions**, looked up 2026-12-07: Hilt 2.61, KSP 2.3.15, androidx.hilt 1.4.0. Both work with AGP 9.5.2's
  built-in Kotlin: Hilt's plugin supports AGP 9 from 2.59, and KSP fixed built-in Kotlin in 2.3.6 and 2.3.10.
  KSP's version no longer follows Kotlin's (since 2.3).
- **`App`** is `@HiltAndroidApp`. WorkManager still starts on demand, now with `HiltWorkerFactory`.
- **`AppModule`** (AppModule.kt): the IO dispatcher (`@IoDispatcher`), the clock (`WallClock`), and the
  downloader and updater, which replace `Downloads.makeDownloader` and `makeUpdates`.
- **The workers** are `@HiltWorker`, given the downloader and updater. `DownloadWorkerTest` makes the worker
  with a `WorkerFactory` that passes fakes.
- **The ViewModels** are `@HiltViewModel` with `@Inject` constructors, so the hand-written factories are gone.
  The screens get them with `hiltViewModel()`, and the activities are `@AndroidEntryPoint`. The screen tests
  still make their ViewModel by hand, with `Dispatchers.Main` and their own clock.
- **Robolectric** runs the real `App`, so `AlarmServiceTest`'s ring screen gets its ViewModel from the real
  component. No `@HiltAndroidTest` is needed until a test has to replace something injected.

### As built (4b)

- **The `object`s that hold state are `@Singleton` classes**, injected, and their functions no longer take
  a `Context`:
  - `VideoLibrary`.
  - `AlarmSettingsRepository` (new): the alarm settings' DataStore, `current()`, the `changes` signal, the
    setters, and what the alarm records as it rings (`startRing`, `snoozeRang`, the snooze). `AlarmSettings`
    and its defaults (`AlarmSettings.DEFAULT_VIDEO` …) are in the same file.
  - `AlarmScheduler`: only the AlarmManager work, from the repository's settings: `enable`, `disable`,
    `scheduleNext`, `snooze`, `restoreSnooze`, `cancelSnooze`, `testIn`, `savedVideoWillPlay`.
  - `Downloads`, and `YtDlpUpdater`, whose status, store, update lock and weekly check are now members. Its
    signature check is an injected `SignatureCheck`, and its `Http` is bound in `AppModule`.
- **Still `object`s:** the pure ones (`Rules`, `VideoFiles`, `VideoText`, `DoNotDisturb`, `YtDlpSignature`),
  `AppWork`, and `Stores`, which keeps one DataStore per file per Application.
- **Entry points:** `AlarmService` and both receivers are `@AndroidEntryPoint` with `@Inject` fields, as are
  `MainActivity` and `RingActivity`. The ViewModels take what they use in their constructors;
  `ScreenViewModel` takes the settings, the library and the downloads it watches.
- **`PlayerMaker`** (in `PlayerModule`, a module of its own) replaces `AlarmService.makePlayer`: tests
  uninstall the module and bind a fake.
- **Direct boot:** the constructors only keep the application context; each DataStore opens its file on the
  first read.
- **Tests:**
  - The Robolectric tests that use these classes are `@HiltAndroidTest` on `HiltTestApplication`, with
    `@Inject` fields. `hiltFor(this)` (TestSettings.kt) is their first rule: it injects before any `@Before`,
    which JUnit doesn't order. Compose rules come second (`order = 1`).
  - The screen tests still make their ViewModel by hand, passing the injected classes, `Dispatchers.Main`
    and their own clock. `DownloadWorkerTest` makes its worker with a `WorkerFactory` and fakes.
  - `HiltTestApplication` doesn't start WorkManager on demand as `App` does: a test class that queues a
    download calls `WorkManagerTestInitHelper` (as the screen tests already did).
  - The device tests run in the real app, so they reach its classes through `AppEntryPoint`, in the app's
    code because only that goes into its component.
  - The test helpers are extensions: `settings.now()`, `settings.editSaved {}`, `settings.saved()`.

### The plan

- **Plugins:** Hilt's Gradle plugin and KSP (`com.google.devtools.ksp`), at the latest stable versions,
  looked up when built, in `gradle/libs.versions.toml`.
  - **Check first** that they work with AGP 9.5's built-in Kotlin (2.2.10). KSP's version has to match
    Kotlin's, and Hilt's plugin only supports newer AGP versions from a particular release on. If either
    doesn't support this setup yet, stop and wait rather than pin around it.
- **`App`** gets `@HiltAndroidApp`. WorkManager stays on demand, which is needed before the first unlock:
  `App` already implements `Configuration.Provider`, and the configuration adds `HiltWorkerFactory`
  (`androidx.hilt:hilt-work`). `DownloadWorker` and `YtDlpCheckWorker` become `@HiltWorker`.
- **The `object`s become `@Singleton` classes** with `@ApplicationContext` injected: `AlarmScheduler`,
  `VideoLibrary`, `Downloads`, and the two DataStore repositories from steps 2 and 3. `Downloader` and
  `YtDlpUpdater.Http` are bound in a module (`@Binds`), so `Downloads.makeDownloader` goes away.
- **Android entry points** get `@AndroidEntryPoint`: the three activities, `AlarmService`, the receivers. The
  ViewModels become `@HiltViewModel` with `@Inject` constructors. Screens use `hiltViewModel()`, and the
  hand-written factories go.
- **Direct boot:** nothing injected may touch normal storage while it's being made. The DataStores open
  their files on the first read, not when they're created. WorkManager starts on first use, as now. Check
  this with `reboot-test.sh --pin`.
- **Tests:**
  - Most stay plain, with no Hilt. Constructor injection means a test builds the class it needs by hand,
    with fakes. Screen tests already pass their ViewModel in (`MainScreen(vm = …)`).
  - `AlarmServiceTest` and `SavedVideoTest` start the real `RingActivity` and service with Robolectric. As
    entry points those need `@HiltAndroidTest`, `HiltAndroidRule` and `HiltTestApplication`
    (`@Config(application = …)`), with test modules replacing the downloader and HTTP.
  - The UiAutomator device tests run against the real app and need no changes.
- **R8:** Hilt's generated code needs no keep rules of ours. Check with the release smoke test.

## Decisions

These are recommendations; the choice is yours:

- **Do step 4 at all?** For an app with three screens and no modules, Hilt mostly replaces three small
  factories and two test seams. In exchange the build gets slower (KSP), and Robolectric tests of entry
  points need Hilt's test setup. Recommended: do steps 1 to 3, then decide. Hilt pays off if the app gains
  more screens, modules or swappable parts. **Decided 2026-12-07: do it**, to build the habits, and for code
  that's easier to test.
- **Step 3: one `AlarmSettings` flow, or a flow per setting?** Recommended: one data class. Screens and the
  service need several settings together, and DataStore sends the whole file on each change anyway.
- **Proto DataStore instead of Preferences?** It's typed, but it needs a schema and the protobuf plugin. Not
  worth it for about twenty flat settings. Recommended: Preferences DataStore with a typed wrapper.

## Checks

For every step:
- `gradlew test` and `gradlew lint`.
- The device tests on the emulator (`connectedDebugAndroidTest`, with `ANDROID_SERIAL=emulator-5554` when
  the phone is plugged in too).
- `scripts/release-smoke-test.sh`, a release build under R8.
- From step 3 on, `scripts/reboot-test.sh --pin`.

Before installing on the phone: install as an update over the current release, open the app once, and check
`adb shell dumpsys alarm` for its alarm.

## Status

- Step 1: built. `gradlew test`, lint, the device tests and the release smoke test pass, and StrictMode
  checked as above.
- Step 2: built. `gradlew test`, lint, the device tests and the release smoke test pass, and the status
  survived an update over the previous release on the emulator.
- Step 3a: built and checked (see "The store (3a, as built)").
- Step 3b: built and checked (see "As built (3b)").
- Step 3c: built (see "As built (3c)"). `gradlew test`, lint, the device tests, `reboot-test.sh --pin` and the
  release smoke test pass. The settings file is unchanged from 3a, so no update test was needed.
- Step 4a: built. `gradlew test`, lint, the device tests, `reboot-test.sh --pin` and the release smoke test
  pass: Hilt starts before the first unlock, and R8 keeps what it needs (a download ran, so `HiltWorkerFactory`
  made the worker). `timeZoneChangeMovesDailyAlarm` failed once in the full device run (the alarm didn't move
  within 10 s) and passed in three runs after; 4a doesn't touch the receivers. Watch it.
- Step 4b: built. `gradlew test` (264), lint, `reboot-test.sh --pin`, the release smoke test and the device
  tests (16) pass. The device tests first failed one to four UI tests per full run (Recent apps, Home, the lock
  screen, a screenshot coming back empty). The cause wasn't the app: the emulator's virtual battery was set to
  unplugged, so the lock screen's 10 s timeout slept the screen during the lock screen test's cleanup, and the
  lock screen it left broke the tests after it. With the emulator on AC power, two waits in the tests were
  still too short for its slow animations; 5710059 lengthens them.
- The release smoke test now waits for the picker to open rather than a fixed 2 s, which failed on the slow
  emulator (4a's build too).
