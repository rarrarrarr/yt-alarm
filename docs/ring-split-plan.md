# Splitting AlarmService

Plan written 2026-12-08, after the clock and dispatcher work and the removal of the old settings migrations.
Nothing built yet.

## Why

`alarm/AlarmService.kt` is 671 lines, and it handles everything about a ringing alarm:

- the service's lifecycle: foreground start and the fallback banner, `START_STICKY`, a ring cut off and resumed
- the tone: which sound plays, the beep if none does, and starting and stopping it
- the watchdog: the check once a second that decides whether the tone has to play
- walk to stop: the sensors, the step count, the 10-minute unlock, and whether STOP and Snooze work yet
- audio: audio focus, raising the volumes and raising them again when the screen shows, putting them back,
  muted media, headphones, Do Not Disturb
- notifications: the ringing notification, its buttons, the channels, the fallback banner
- the saved video's player
- **what the ring screen reports**, kept in the `companion object` as static fields: a reference to the
  `RingActivity` itself (`@SuppressLint("StaticFieldLeak")`), whether it's visible, whether the video failed or
  started, the last position, muted, the last progress time. Plus the published `ring` StateFlow and the
  running service in `instance`.

The service and the screen talk through those static fields and `instance?.` calls. `RingActivity`,
`RingViewModel`, `MainActivity`, `BootReceiver`, three unit test classes and the device tests all reach
into `AlarmService.instance` or the companion object.

What this costs:

- **Every change lands in one file.** The planned features (ringing days, vibration), the alarm log
  (docs/alarm-log-plan.md, steps 2-3: `TONE`, `SOUND`, `VOLUME`, `STOPPED` lines) and the long-term direction
  (several devices ringing one alarm, a stop that two devices confirm) all touch this file.
- **"Can STOP work yet?" is decided in three places**: `onStartCommand` (the notification's buttons),
  `notification()` (which buttons it shows) and `RingViewModel`. A new way to stop, such as a QR code or a second
  device confirming, would have to be added in all three.
- **Static state outlives a test.** `AlarmServiceTest`'s `@After` has to stop whatever ring is left over,
  and the device tests read the service's internals through `instance`.

## Decisions

- **Behavior doesn't change.** This is a refactor. The existing tests are the safety net: 39 in
  `AlarmServiceTest`, 11 in `SavedVideoTest`, the ringing ones in `SchedulingTest` and `VideoLibraryTest`, and
  16 device tests. Keep their assertions as they are, and change only how a test reaches the code it checks.
- **`AlarmService` keeps its name and package** (`com.ytalarm.alarm.AlarmService`). It's in the manifest, and
  the notification's PendingIntents and Android's record of a foreground service hold its name (see
  docs/packages-plan.md). The classes split out of it are new, so they can go anywhere: they stay in `alarm/`.
  `alarm/` will have about 15 files. Splitting it into `alarm/` (scheduling) and `ringing/` would move
  `AlarmService` again, so not now.
- **The service stays the owner of a ring.** Android keeps a foreground service running when the screen
  goes, so the service still starts the ring, ends it and holds the player. What moves out are the jobs it
  does along the way, each into a class with an `@Inject` constructor.
- **No static state.** What the companion object holds moves into one `@Singleton`, `Ringing`, injected
  wherever it's used. It holds no `Activity`. The screen identifies itself with a token, and closes itself when
  the ring ends (see step 5).
- **Main thread only**, as today. The watchdog, the screen's reports and the sensors all run on the main
  looper, so the new classes need no locks. Say so in each class's comment, as the companion object does now.
- **Safe before the first unlock.** A ring can start before the first unlock after a reboot, so constructors
  read nothing from disk and do no work, as the global CLAUDE.md asks of alarm apps. Notification channels are
  created when first needed, as now, not in a constructor.
- **A Hilt module of its own for each binding a test may replace**: the tone's sounds (Robolectric has no alarm
  sound) and the step sensor. This follows the rule `PlayerModule`, `ClockModule` and `DispatcherModule` already
  follow.
- **Elapsed time stays `SystemClock.elapsedRealtime()`.** The watchdog, the tone check and the walk escape
  measure durations, not the time of day. Robolectric's looper moves `SystemClock` already (`pass()` in
  `AlarmServiceTest`), so injecting an `ElapsedClock` would add plumbing with no gain in what tests can check.
  `WallClock` stays for epoch times.
- **`AppWork` stays as it is.** The service launches its settings reads and writes through it, and tests wait
  for it (`awaitAppWork`). Replacing it is a separate change.
- **No interface for "ways to stop" yet.** Walk to stop is the only condition today. Step 4 puts the decision
  in one place (`Ringing.stopAllowed`), which is where a QR code or a second device would plug in. Build the
  interface when a second way to stop exists.

## The new shape

| Class | What it does | From AlarmService |
| --- | --- | --- |
| `RingNotifications` | the ringing notification and its buttons, the channels, the fallback banner, cancelling it | `notification()`, `createChannels`, `postFallbackNotification`, the IDs and channel names |
| `WalkToStop` | the sensors (step detector, else accelerometer through `AccelSteps`), the step count, the 10-minute unlock; `stepsLeft`, `stopAllowed`, `snoozeAllowed` | `countSteps`, `stepListener`, `stepTaken`, `stepsNeeded`/`stepsTaken`/`snoozeNeedsSteps`/`walkEscape`/`accelSteps` |
| `AlarmTone` | the tone: the sounds to try in order, the ringtone and the beep, wrapped around `Tone`; whether it's on and since when | `toneCandidates`, `ringtone()`, `beep()`, `startTone`, `stopTone`, `tone`/`toneWanted`/`toneSince` |
| `RingAudio` | audio focus, raising the volumes, raising them again, putting them back; muted media; headphones; Do Not Disturb blocking media | `takeAudioFocus`, `raiseVolumes`, `screenShown`, `mediaMuted`, `headphonesConnected`, `HEADPHONES`, the volume half of `stopAlarm`. It uses `Volumes`, which stays separate (see step 3) |
| `Ringing` (`@Singleton`) | the ring in progress: the running ring (through a small `RingControl` interface the service implements), the screen's reports, `ring: StateFlow<RingState>`, `stop()`, `snooze()`, `stopAllowed`, `snoozeAllowed` | the whole `companion object` except constants and notifications, and `instance` |
| `AlarmService` | the Android service: `onStartCommand`, foreground, sticky, `begin`, `ready`, the watchdog's `check`, the player, `stopAlarm` putting the pieces back | what's left, about 200 lines |

`Tone`, `AccelSteps`, `AlarmRules` and `DoNotDisturb` stay as they are: they're already small and tested on
their own (`ToneTest`, `StepsTest`, `RingingRulesTest`).

`RingState` moves out of `AlarmService.Companion` to the top level, next to `Ringing`. `RingViewModel` names
it today as `AlarmService.Companion.RingState`.

## Steps

Each step is its own commit and passes the checks below before the next one starts. They go from leaves to
the centre: steps 1-3 take jobs out of the service without touching how the service and the screen talk; steps 4-5
change that once the file is small enough to read in one go.

### 1. `RingNotifications`

Move the notification code into an injected class. `AlarmService` and `AlarmReceiver` (which posts the fallback
banner) get it injected. Keep `AlarmService.postFallbackNotification` for one step as a one-line delegate, so the tests
that call it don't change yet.

The notification's buttons depend on the walk settings (`ringSettings`), so `RingNotifications.ringing(settings)`
takes them as a parameter rather than reading the service.

Lowest-risk step, and it shows whether the Hilt injection into the receiver and service works as expected.

### 2. `WalkToStop`

Move the sensor code and the step state. `WalkToStop.start(settings)` returns whether any sensor could count
(today `countSteps()`), and `stop()` unregisters. It tells the service about each step with a callback, so the
service can publish.

Sensors: a `StepSensors` binding in its own module, with the real `SensorManager` behind it. `AlarmServiceTest`
keeps using Robolectric's shadow accelerometer (`walkToStopCountsAccelerometerSteps` stays as it is). The
module is there for a later test that wants to send steps directly.

`stepTaken()` is `internal` for tests today: it moves with the class, and the tests call it there.

### 3. `AlarmTone` and `RingAudio`

- `AlarmTone`: `keepPlaying()`, `stop()`, `isOn`, `since`, `beeping`. It builds the `Tone` from the candidates
  when the ring begins. The sounds come from a `SoundSource` binding in its own module, so a test could check
  which sound is tried in which order without Robolectric's `RingtoneManager`.
- `RingAudio`: `takeFocus()`, `raise(settings)` (suspends: it saves what it changes first, as today),
  `raiseAgain()` (once per ring, as `screenShown` does now), `putBack()`, and `silenced(): Boolean`
  (headphones, Do Not Disturb, muted media: the part of `check()` that asks the phone).
- `Volumes` stays a class of its own, turned from an `object` into an injected `@Singleton`. It has two users:
  `RingAudio`, and `AlarmScheduler.ringMissed`, which puts back the volumes of a ring too old to resume
  (`Volumes.putBackLater`) with no ring and no `RingAudio` around. Merging it into `RingAudio` would make the
  scheduler depend on the ring's audio class to reach one function. Its pure part already lives in
  `AlarmRules.raisedVolume`.
- Tests that come with this step: `AlarmTone` with a fake `SoundSource` tries the alarm sound first, then the
  default-alarm link, the ringtone, the notification sound, then the beep. Today only `noSoundLoadsBeeps` covers
  the end of that chain. It's the order that decides what you hear when your chosen sound can't be read (before
  the first unlock, say), and no phone has heard it yet.

The OxygenOS fix from 6eb1a78 (raise again once the screen shows) is subtle: `volumeRefusedAtFirstIsRaisedOnceTheScreenShows`
and `volumeTurnedDownWhileRingingStaysDown` must pass unchanged.

### 4. `Ringing`, with the old calls kept as delegates

Make `Ringing`, a `@Singleton`, and move the companion object's state into it:

- **The running ring.** The service registers itself when it begins and unregisters in `stopAlarm`, through
  `RingControl`: an interface with `stopAlarm()`, `check()`, `ringingVideo`, `ringSettings`, `ready`,
  `videoPlayer`, `stepsLeft`. `Ringing` holds a `RingControl?`, not an `AlarmService`, so `Ringing` can be tested
  without a service.
- **The screen's reports**: `screenOpened(): ScreenToken`, `screenVisible(token, visible)`,
  `screenClosed(token)`, `videoPosition(...)`, `videoFailed()`. The token replaces the `RingActivity` reference;
  the `screen !== a` checks become token checks. It's a fresh `Any()` per screen.
- **One decision for STOP and Snooze**: `stopAllowed` and `snoozeAllowed` here, used by the notification's
  actions, the notification's buttons and `RingViewModel`.
- **`ring: StateFlow<RingState>`** and `publish()`.
- **`stop(c)` and `snooze(c)`** as today, through `RingControl` and `RingNotifications`.

`AlarmService.Companion` keeps its functions for this step, as one-line delegates to `Ringing`, reached through
an entry point, so the callers and tests compile unchanged. That lets this step be checked by the same tests
before anything else moves.

The one change in behavior to watch: today `stop()` closes the ring screen with `screen?.finishAndRemoveTask()`.
`Ringing` no longer holds the screen, so in this step it keeps a list of "close" callbacks the screen registers
with its token, called when the ring ends. Step 5 replaces that with the screen watching `ring`.
`notificationStopActionEndsEverything` and `notificationSnoozeActionSnoozes` check that the screen finishes.

Tests that come with this step, in a new `RingingTest` (no service, a fake `RingControl`): a report with a stale
token is ignored; a screen that closes after a new one opened doesn't clear the new one's state; `stopAllowed`
and `snoozeAllowed` follow `RingControl`. The tokens are new code, so they get tests now.

### 5. Callers use `Ringing`; delete the delegates

- `RingActivity`: injects `Ringing`. It gets a token in `onCreate` and reports through it. It closes itself when `ring`
  goes from ringing to not ringing. It doesn't close if it never saw a ring: opened from the fallback banner, the
  screen starts the service itself, so it starts out with nothing ringing. Add a `ringing: Boolean` to
  `RingState` for this. `ready` alone can't tell "nothing ringing" from "ended", because both are `true`.
  Then drop step 4's close callbacks.
- `RingViewModel`, `MainActivity`, `BootReceiver`: inject `Ringing` instead of reading `AlarmService.instance`.
- `AppEntryPoint` gets `ringing()` for the device tests. `DeviceTest`'s `ringing`, `tonePlaying`, `stopAlarm()`,
  `videoTime` and `SavedVideoDeviceTest`'s `playerPosition` go through it.
- Unit tests: `AlarmServiceTest`, `SavedVideoTest`, `SchedulingTest` and `VideoLibraryTest` inject `Ringing`.
  `AlarmService.instance` becomes `ringing.current`, `AlarmService.videoPosition(...)` becomes
  `ringing.videoPosition(...)`, and so on. `@After` still stops a ring left over, but on an injected object,
  which Hilt makes again for each test, so nothing static is left over between tests.
- Delete the companion object, except constants. Delete the `@SuppressLint("StaticFieldLeak")`.
- `grep -rn "AlarmService\.\(instance\|Companion\|stop\|snooze\|video\|screen\|ring\b\)"` over `app/src` should find
  nothing.
- Tests that come with this step, for the new way the screen closes: it closes on a notification STOP; opened
  from the fallback banner before the ring starts, it stays open until the ring starts and then ends.

## Checks

For every step:

- `gradlew test` (304 today) and `gradlew lint`, from clean if lint misbehaves (see the packages plan).
- `gradlew assembleRelease`: R8 must still build. Hilt-injected classes need no keep rules.

After steps 4 and 5, also:

- Device tests on the emulator (`ANDROID_SERIAL=emulator-5554`, CLI helper stopped) and on the OnePlus 8
  (`ANDROID_SERIAL=d158807a`, if `adb devices` shows it). The OnePlus is where the volume refusal happens.
- `scripts/reboot-test.sh --pin`: a ring before the first unlock, which creates `Ringing` and the other new
  classes while storage is locked.
- `scripts/release-smoke-test.sh`.
- By hand on the OnePlus: Test in 10 s; Home while ringing (tone), back (video); STOP from the notification
  closes the screen; walk to stop counts real steps.

Then on the main phone, before a real morning: install over its release, Test in 10 s, check the alarm time.

## Later

Not part of this plan, but it's why the seams are where they are (see the long-term direction: alarm log,
web management, several devices ringing one alarm, a stop two devices confirm, paired alarms with a partner):

- **The alarm log** (docs/alarm-log-plan.md) adds its lines in one place per event: `RANG` and `STOPPED` in
  `Ringing`, `TONE` and `SOUND` in `AlarmTone`, `VOLUME` in `RingAudio`. The ring ID lives on `Ringing`'s current
  ring. Doing this plan first means steps 2-3 of the log plan don't have to thread `AlarmLog` through a
  670-line file.
- **Another way to stop** (QR code, NFC, a second device confirming) becomes a condition inside
  `Ringing.stopAllowed`. `WalkToStop` is the first such condition, which is when a `StopCondition` interface
  becomes worth it.
- **A partner seeing who's up**: `Ringing.ring` is the state a sync layer would watch and report. The rule from
  the alarm log plan stays: each device rings by itself, and the network only reports and helps stop. Nothing
  in `Ringing` waits on the network.
- **Vibration** (next after ringing days) becomes a sibling of `AlarmTone`, started and stopped by the same
  watchdog decision or its own setting, without growing the service.

## Settled questions

- **This plan before the alarm log** (the user agreed, 2026-12-08): steps 1-5 here, then the log's steps.
- **`Volumes` stays separate** (recommended 2026-12-08; the user left it to the plan): it has two users,
  `RingAudio` and `AlarmScheduler.ringMissed`. See step 3.
- **No separate step for new tests** (recommended 2026-12-08; the user left it to the plan). The first draft
  had a step 6 for them. Each test now comes with the step that writes the code it checks: the sound order with
  step 3, the screen tokens with step 4, the screen closing with step 5. The parts that only move code are
  covered by the tests that already exist.

## Status

- Step 1 done 2026-12-08: `RingNotifications` (the ringing notification, the fallback banner and cancelling it,
  the channels, the button actions), injected into `AlarmService` and `AlarmReceiver`. Two differences from the
  plan: no `postFallbackNotification` delegate was kept, since its one test call could just inject
  `RingNotifications`; and `FALLBACK_ID` is `internal`, because `AlarmService.stop` (companion, no instance)
  still cancels the banner itself until step 4 moves it into `Ringing`. Checks: unit tests (304), lint and the
  release build pass. Lint crashed once when run in the same Gradle call as the tests (the stale-build-files bug);
  after `gradlew clean`, run separately, it passed.
- Step 2 done 2026-12-08: `WalkToStop`, a `@Singleton` that `start(settings, ringStartedAt, onChange)` sets up
  afresh for each ring; it owns the sensors, the count and the escape's timer (which had been on the service's
  handler). The service keeps `stepsLeft`, `stopAllowed` and `snoozeAllowed` as one-line reads of it until step 4.
  Not built: the `StepSensors` module. No test needs it (Robolectric's shadow accelerometer still drives
  `walkToStopCountsAccelerometerSteps`), so it waits for a test that does. Checks: unit tests (304), lint, release
  build. `AlarmService.kt` is 525 lines (671 before step 1).
- Step 3 done 2026-12-08: `AlarmTone` (with `SoundSource`, its real `RingtoneSounds` and `SoundModule` in the same
  file), `RingAudio`, and `Volumes` as an injected `@Singleton` that `AlarmScheduler` also injects. `RingAudio.raise`
  takes a `stopped` lambda for the two checks the service made around its suspensions. The sound-order test
  pins `RingtoneSounds.uris()` (Robolectric's `RingtoneManager`) rather than going through a fake `SoundSource`:
  the order lives in that list, and `Tone`'s moving on from a silent sound is already `ToneTest`'s. 4 new tests in
  `RingtoneSoundsTest`. Checks: unit tests (308), lint, release build. `AlarmService.kt` is 407 lines.
- Steps 4 and 5 done together, 2026-12-08. Step 4's one-line stand-ins couldn't work: `videoPosition` and
  `videoFailed` are called with no `Context` (the WebView's bridge, tests), so a stand-in couldn't reach the
  injected `Ringing` without a static reference, which is what the plan removes. `Ringing` holds the ring
  (`current: RingControl?`, which `AlarmService` implements), the screen's reports by token, `stopAllowed` and
  `snoozeAllowed` (now the only place they're decided), `stop()`, `snooze()` and `state`. `RingState` is top-level.
  The companion object keeps only `ringIntent`. One difference from step 5: the ring screen doesn't watch `state`
  to close itself; it hands `screenOpened` a close callback, which `Ringing` calls when the ring ends and forgets
  on `screenClosed`. That closes it at once, as `finishAndRemoveTask()` did before (Robolectric's checks of
  `isFinishing` need that), and also when the screen is in the background, where a lifecycle-aware collector
  wouldn't run. The callback holds the activity only between `onCreate` and `onDestroy`, in an injected object
  rather than a static field. New tests: `RingingTest` (13, with a fake `RingControl`) and
  `screenOpenedBeforeTheRingClosesWhenItEnds`. Checks: unit tests (322), lint, release build; device tests on the
  OnePlus 8: 14 pass, 2 reboot tests skipped (they run under `scripts/reboot-test.sh`). Then on the emulator, after
  the commit (99b292e): `reboot-test.sh --pin` passed (rang locked, saved video playing, buttons shown) and
  `release-smoke-test.sh` passed on 1.0.83-99b292e (download, Test in 10 s with the saved video, signed yt-dlp
  update to nightly, no crashes). By hand on the OnePlus (the user, 2026-12-08): Test in 10 s, Home and back, STOP
  from the notification and walk to stop with real steps all worked; walk to stop needed the step-counter
  ("Physical activity") permission allowed first. Left: the main phone, before a real morning.
  `AlarmService.kt` is 287 lines, `Ringing.kt` 195.
