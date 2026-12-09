# App-wide singletons into Hilt

Plan written 2026-12-08, from the tech debt review. Done (step 3 as 3b); see Status.

**Order:** after docs/ring-split-plan.md (it moves most of `AppWork`'s callers, and turns `Volumes` into an
injected class) and after docs/first-read-plan.md (step 2 here depends on the main thread never blocking).

Update 2026-12-08: the first-read plan ended at step 1 (the reads take 2-6 ms), so `ScreenViewModel` still makes
its first read with `runBlocking` on the main thread. Steps 1 and 2 here don't care. Step 3a does: with
`@IoDispatcher` bound to `Dispatchers.Main` in tests, that `runBlocking` would wait on the main thread for DataStore
work queued on that same thread, and deadlock. So 3a means also doing first-read-plan step 2 (state starts `null`,
splash), or taking 3b.

## Why

Hilt makes nearly everything in the app since the architecture plan, but three `object`s still hold state of
their own outside it:

- **`AppWork`** (`App.kt`): a process-wide `CoroutineScope` on the main thread. Receivers use it to finish their
  work after `onReceive` returns (with `goAsync()`), and the ring and `MainActivity.onResume` use it for work
  that must outlive the screen. 9 calls today, 6 of them in `AlarmService`. Tests wait for it through `AppWork.job`, and
  `awaitMain` cancels its leftover children so they don't run into the next test.
- **`Stores`** (`Stores.kt`): a map of open DataStores, keyed by Application and name, plus a counter of reads
  and writes in progress (`Stores.busy`). It exists because DataStore refuses two instances on one file in a
  process, and tests make `AlarmSettingsRepository` and `YtDlpUpdater` by hand, sometimes more than once per test.
  The counter exists so tests can wait for reads that run on IO, which neither Robolectric's looper nor Compose's
  idling sees.
- **`DoNotDisturb`**: stateless. See Decisions; it stays.

What it costs: state shared between tests by hand-written cleanup instead of by Hilt making it again for each
test. Test plumbing (`busy`) lives in production code. And two DataStore files are opened in a way the rest of the
app's objects aren't.

This is the lowest-value plan of the set. Nothing is broken. Do it when the plans before it are done, or when
one of these objects gets in the way.

## Decisions

- **`AppWork` becomes an injected `@Singleton` class with the same `launch(pending, block)`**, over a scope
  provided as `@ApplicationScope CoroutineScope` from a module of its own (`AppScopeModule`), so a test can
  replace it. Callers change from `AppWork.launch` to an injected `appWork.launch`; nothing else about them changes.
  The scope stays `SupervisorJob() + Dispatchers.Main.immediate`: the work runs on the main thread as it does now.
- **Each DataStore is provided by Hilt**, as a `@Singleton` with a qualifier (`@AlarmSettingsStore`,
  `@YtDlpStatusStore`), from a `StoresModule`. The repositories take it as a constructor parameter. Hilt then
  guarantees one per app, which is what `Stores.get` does by hand. Tests that build a repository by hand pass it
  the injected store, which also removes the "two instances on one file" problem.
- **Safe before the first unlock.** `PreferenceDataStoreFactory.create` opens nothing: `produceFile` runs on the
  first read. So providing the store when `AlarmSettingsRepository` is made, while the phone is still locked, reads
  no disk. The settings store's `produceFile` still points at device-protected storage. Check this with
  `scripts/reboot-test.sh --pin`: it's the direct-boot path, the reason the packages plan left `Stores` alone.
- **`DoNotDisturb` stays an `object`.** It holds no state. Its pure half (`blocksMedia(filter, categories)`,
  `blocksAlarms(filter, categories)`) is tested like `AlarmRules`, and its two `Context` functions read the
  system's current policy, which Robolectric's `NotificationManager` shadow already fakes. Injecting it would only
  add a binding.
- **`Volumes`** is done by the ring split plan (step 3), not here.

## Steps

### 1. `AppWork` injected

- `AppScopeModule` with `@Provides @Singleton @ApplicationScope fun scope(): CoroutineScope`, and the
  `@ApplicationScope` qualifier next to `@IoDispatcher` in `AppModule.kt`.
- `class AppWork @Inject constructor(@ApplicationScope private val scope: CoroutineScope)`, `@Singleton`, same
  `launch` and `job`. Keep it in `App.kt`, or give it its own file.
- Callers inject it: `AlarmReceiver`, `BootReceiver`, `MainActivity`, and whatever the ring split left using it
  (`AlarmService`, `Ringing`).
- Tests: `awaitAppWork()` keeps its signature and finds the instance through Hilt
  (`EntryPointAccessors.fromApplication(app, AppEntryPoint::class.java).appWork()`; add `appWork()` to
  `AppEntryPoint`). The cancel in `awaitMain` stays for now: a test that times out still shouldn't leave work
  running into the next one. Hilt makes the scope again for each test, so leftover work no longer carries over
  to the next test.

### 2. DataStores from Hilt

- `StoresModule` provides both stores, built as `Stores.get`'s lambdas build them today. They move unchanged:
  the corruption handler, the `AddDefaultVideo` migration (it needs `VideoLibrary`, which Hilt can pass in), the file paths.
- `AlarmSettingsRepository` and `YtDlpUpdater` take the store as a parameter. `internal val store` stays as a
  property for the test helpers (`editSaved`, `saved`).
- Tests that build these by hand (`YtDlpUpdaterTest.updater()`, and any others: `grep -rn "AlarmSettingsRepository(\|YtDlpUpdater("`
  over `app/src/test`) get the store injected and pass it in.
- `Stores.get` goes. `Stores` keeps only `busy` and `onIo` until step 3.

### 3. The busy counter

Two ways, try the first:

- **a. No counter.** Pass DataStore its scope (`PreferenceDataStoreFactory.create(scope = CoroutineScope(io + SupervisorJob()))`)
  so its work runs on the injected IO dispatcher. In Robolectric tests, bind `@IoDispatcher` to `Dispatchers.Main`
  (`DispatcherModule` is already its own module). Then every read and write runs on the main looper, which
  `shadowOf(looper).idle()` and Compose's idling already wait for, and `Stores.busy`, `awaitSettings` and
  `settingsIdling` can go.
  The catch: the test helpers that `runBlocking` on the test's main thread (`editSaved`, `saved`, `now()`,
  `startRingNow`) would deadlock waiting for work queued on that same thread. They'd need to become suspend
  helpers run with `runTest`, or to idle the looper while they wait. Try it on one test class first. If it spreads
  into rewriting the tests, take b.
- **b. Keep the counter, out of `Stores`.** Move `busy` and `onIo` into an injected `@Singleton` `SettingsIo` the
  repositories use, and the test helpers reach through Hilt. Production code still carries the counter, but
  as an injected object rather than a global, and `Stores.kt` is deleted.

Either way, update `ScreenViewModel`'s and `AlarmSettingsRepository.read`'s comments, which mention `Stores.busy`.

## Checks

- `gradlew test` (all of them: the waits are what this changes), `gradlew lint`, `gradlew assembleRelease`.
- Run the unit tests three times. Waiting problems show up as tests that pass alone and fail in a full run.
- After step 2: `scripts/reboot-test.sh --pin` (settings read before the first unlock), device tests, and
  installing over the current release on the emulator without opening the app: `adb shell dumpsys alarm` still shows the daily
  alarm, so the settings were read from the same file.
- On the phone after step 2: install over its release, check the alarm time and settings came through.

## Status

**Step 1 built 2026-12-08.** `AppWork` is an injected `@Singleton` over `@ApplicationScope` from `AppScopeModule`
(in `AppModule.kt`). The ring split had added callers the plan didn't list: `AlarmScheduler`, `AlarmTone` and
`RingAudio` take it in their constructors too, as `Ringing` does; `AlarmService`, both receivers and `MainActivity`
inject it. No test built any of them by hand. `awaitAppWork` finds it through `AppEntryPoint.appWork()`. The
cancel in `awaitMain` stays and now skips a test without Hilt: a new test's scope is new, but an old scope's
leftover work would still run on the shared main looper.
Checks: unit tests 3 runs, 408 pass each; lint, `assembleRelease`. On the OnePlus (`device-checks.sh --wipe`):
device tests and `reboot-test.sh --pin` pass; the release smoke test failed first only because OxygenOS's
"Use USB for" dialog and a com.oplus.metis permission prompt (both left by the reboot test) covered the screen.
Closed with Back, it passed alone. `device-checks.sh` now closes them itself (`to_home`) between the two.

**Step 2 built 2026-12-08.** `StoresModule` (in `Stores.kt`, with the `@AlarmSettingsStore` and `@YtDlpStatusStore`
qualifiers) provides both stores as `@Singleton`s. What makes each stays next to its keys: `AlarmSettingsRepository.Store.open`
(the file in device-protected storage, `AddDefaultVideo`, the corruption handler) and `YtDlpUpdater.openStore`.
Both repositories take the store as a constructor parameter, still `internal val store`. `YtDlpUpdaterTest` passes
its hand-built updaters the injected store. `Stores` keeps only `busy` and `onIo`.
Checks: unit tests 3 runs, 408 pass each; lint, `assembleRelease`. On the OnePlus (`device-checks.sh --wipe`): device
tests, `reboot-test.sh --pin` and the release smoke test all pass, the smoke test now with no hand-holding. Update
check on the OnePlus (no emulator): v1.0.101 installed fresh, daily alarm set for 07:00, then this build's release
installed over it with `adb install -r` without opening it: AlarmManager held a new AlarmReceiver alarm for the same
07:00, so the new code read "Alarm on" from the old file. Left: the main phone, after a release (alarm time and
settings come through).

**Step 3 built 2026-12-08, as 3b.** 3a wasn't tried: the screens' first read still blocks the main thread
(first-read-plan ended at step 1), and the note at the top says 3a would deadlock against it. `SettingsIo`
(`settings/SettingsIo.kt`, `@Singleton`) runs the settings' reads and writes on `@IoDispatcher` and counts them;
`AlarmSettingsRepository` takes it in place of the dispatcher (and no longer needs a Context). Since Hilt makes one
per test, the count is no longer kept per Application. `Stores.kt` became `StoresModule.kt` (module and
qualifiers only). `awaitSettings()` and `settingsIdling()` lost their Context parameter and find `SettingsIo`
through `AppEntryPoint.settingsIo()`.
Checks: unit tests 3 runs, 408 pass each; lint, `assembleRelease`; on the OnePlus (`device-checks.sh --wipe`) device
tests, `reboot-test.sh --pin` and the release smoke test pass. Left: the main phone after the release.
