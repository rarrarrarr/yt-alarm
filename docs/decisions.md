# Decisions

Why the app is built the way it is, and what was tried or ruled out, boiled down from the finished plans. The
plans themselves are gone from the tree: `git log --diff-filter=D --name-only -- docs/` finds the commit that
removed them, and `git show <that commit>^:docs/<name>.md` shows one whole (offline-video, compose, flows,
architecture, packages, ring-split, first-read, small-fixes, app-scope, test-reliability, two-phone).

When a plan is finished, add its lasting decisions here and delete it.

## Storage and direct boot

A phone that restarts overnight must still set and ring the alarm before anyone unlocks it, when normal storage
is locked.

- **Alarm settings: one Preferences DataStore in device-protected storage**, `datastore/alarm.preferences_pb`
  under `createDeviceProtectedStorageContext().filesDir`. Not `preferencesDataStoreFile()`: it uses the
  application context's folder, normal storage, whichever context it's called on. `SchedulingTest.settingsAreInDeviceStorage`
  and `scripts/reboot-test.sh --pin` check it.
- **Saved videos and their list (`videos/library.json`) are in device-protected storage too**, so a saved video
  plays before the first unlock. Streaming (the WebView) waits for the unlock.
- **The alarm log is in device-protected storage, with a copy for adb** (2026-12-17): a release build isn't
  debuggable, so `run-as` can't read its files, and it logs almost nothing to logcat. After each line, once the
  phone has been unlocked, the whole log is copied to `/sdcard/Android/data/com.ytalarm/files/alarm-log.jsonl`
  (shared storage, which doesn't exist before the first unlock). The copy falls behind while locked; the first line
  after the unlock (BOOT_COMPLETED's "Phone restarted") catches it up. Not in backups. Tone lines carry the saved
  video player's state (buffering or ready, position, decoders, error), since nothing else records a stall.
- **yt-dlp's status is in normal storage**, next to the library folder it describes.
- **Nothing reads the disk while it's being made.** DataStore opens its file on the first read. WorkManager starts
  on demand (its automatic start is off in the manifest), and youtubedl-android starts on the first download
  (`YoutubeDL.init` unpacks Python into normal storage). Hilt can then make everything while the phone is locked.
- **One DataStore per file**, as DataStore requires: `StoresModule` provides each as a `@Singleton`.
- **A damaged settings file reads as a new install's** (alarm off, app usable). A damaged yt-dlp status only
  costs its line in Settings.
- **Writes wait until the file is written** (`edit`, as `commit()` did): `apply()` once lost the alarm time when
  the process ended right after.
- **One `AlarmSettings` data class**, not a flow per setting: screens and the service need several at once, and
  DataStore sends the whole file anyway. Not Proto DataStore (a schema and a plugin for about twenty flat
  settings). No Room: the only list is a small JSON file.

## Threads

- **A screen's first state is read blocking on the main thread** (`ScreenViewModel`), so the first frame has it.
  Measured on the OnePlus 8 (2026-12-08): 2-6 ms, in a 179-210 ms cold start, so it stays. If it ever has to go:
  keep the splash screen up (`setKeepOnScreenCondition`) until a nullable state arrives.
- **Settings has a second blocking first read**: the yt-dlp status (`SettingsViewModel.ytDlp`), held in a
  StateFlow so `read()` needn't wait on DataStore. It's read once when the ViewModel is made, as the rest of the
  first read is. Not measured on its own (the 2-6 ms above is the main screen's); it's one small DataStore file.
- **Because of that, no DataStore call runs on the main thread.** DataStore runs part of a read in the caller's
  coroutine, so a read started on the main thread while the main thread blocks on another never finishes (this
  hung the tests once). `AppIo` puts the settings' reads and writes on the IO dispatcher whoever calls (and the app's other file
  reads and writes: the log, the video list, thumbnails).
- **`AppIo` also counts reads and writes under way**, for tests: Compose's idling and Robolectric's looper
  don't see IO. Running DataStore on the main looper in tests instead would deadlock against the blocking read
  above; revisit if that read goes.
- **Changes are announced by a counter each write raises once saved**, not by DataStore's flow, which sends from
  DataStore's own thread, where test idling doesn't look. Screens read again on that signal (`ScreenViewModel.changes`) and on
  resume (`refresh`, for permissions, which nothing announces). No timer as a safety net: it would hide a missed
  announcement instead of showing it.
- **`AppWork`**: one app-wide scope on the main thread for work that outlives its call (a receiver's `goAsync`,
  the start of a ring, `MainActivity.onResume`'s rescheduling).
- **`Downloader`'s one `runBlocking`** (`dropIfOlderThanBundled`, once per process, on a download's IO thread
  inside blocking yt-dlp code) stays.
- **Durations use `SystemClock.elapsedRealtime()`**, not an injected clock: Robolectric's looper already moves
  it. `WallClock` is for epoch times.

## Ringing

- **`AlarmService` owns a ring**: a foreground service keeps running when the screen goes. Its jobs are split
  into `RingNotifications`, `WalkToStop`, `AlarmTone`, `RingAudio` and `Ringing`. All of it runs on the main
  thread, so no locks.
- **No static state.** `Ringing` (a `@Singleton`) holds the ring through `RingControl`, the screen's reports by
  token, and the only `stopAllowed`/`snoozeAllowed`. The ring screen gives `Ringing.screenOpened` a close
  callback, so it closes at once when the ring ends, even in the background.
- **Ways to stop are `StopCondition`s** (walking the steps, tapping the paired phone), a Hilt set: STOP works once
  the ring is ready and any is met (`Ringing.stopAllowed`). Another way (a QR code, say) is one more.
- **`AlarmReceiver` starts the service first**: the exemption that lets an exact alarm start a foreground service
  is short. The service then does `snoozeRang` just before `startRing`, so a snooze replays its video rather than
  racing the receiver.
- **Snooze is saved before the ring stops**, so the process can't end with the snooze lost.
- **Where the sound comes from:** the saved file, else the WebView (unlocked and online only), else the tone. A
  player error mid-ring plays the tone; it doesn't switch to the WebView.
- **The tone tries** the alarm sound, the default alarm, the ringtone, the notification sound, then a
  `ToneGenerator` beep on the alarm stream. A sound not playing 2 s after it starts is dropped for the next; the
  beep never is.
- **"Raise the volume" is a minimum, never lowers**, and raises again when the ring screen shows: OxygenOS
  silently refuses `setStreamVolume` from an app not in front. Raised volumes are saved and put back after a crash.
- **One late window, an hour** (`AlarmRules.LATE_MS`), for an alarm or snooze missed during a reboot and for a ring
  cut off (process killed, app updated). A resumed ring replays the same video.
- **Android's backup kills the app, and that's left as it is** (2026-12-21). Google's scheduled backup (charging, on
  Wi-Fi) kills the app's process when it's done, even in front or ringing: it looks like a crash, but nothing failed.
  With the app closed, the alarm stays set. Mid-ring, measured on the OnePlus 8 with `bmgr backupnow com.ytalarm`:
  Android restarts the service and the ring is back after 6-7 s, 5 of them Android's shortest delay for an alarm.
  Rare enough, and short enough, not to give up Auto Backup for. The log's EXIT line says "by Android's backup" when
  the backup ran in the process that died (`BackupMark`); other backups leave no line, so they can't fill the log.
- **Opening the app sets the daily alarm and a future snooze again** (a force stop or reinstall cancels them),
  but never rings a past one: you're awake.
- **Sudden and loud on purpose**: no fade-in.
- **Ringing days** (2026-12-08): a row of day buttons under the time, in the phone's week order, filled in the
  card colour (salmon was too much there). Changed days show "Not set yet" until Set alarm, as a changed time does.
  Saved as one number, a bit per day; an alarm saved before days existed has none and rings every day. No days
  can't be set from the screen; if the rule ever gets none it rings every day, since a silent alarm is the worse
  mistake. A snooze and a late ring follow the ring that started them, not the days.
- **Vibration** (2026-12-09): on by default, a switch in Settings. 0.8 s on, 0.6 s off until the ring ends, as an
  alarm vibration (so silent mode and Do Not Disturb treat it as the alarm). It doesn't count as steps for walk to
  stop: on the OnePlus 8T, 30 s of it with the phone lying still counted none, with the step sensor or from motion.
- **The test alarm is an alarm like the others** (the user's call, 2026-12-09: parity): saved with its ring ID like
  a snooze, set again after a reboot or on opening the app, rung late if it came due during a reboot, and
  forgotten once it rings (`AlarmSettingsRepository.alarmRang`).
- **No device administrator to block Force stop** (2026-12-09). No app can come back from a force stop by itself;
  becoming a device admin would grey out Settings' Force stop button. Not needed: swiping the ring screen or the app
  away in Recent apps (or Close all) leaves the ring going, on the OnePlus 8 (OxygenOS 13) and a Galaxy S21. A ring
  cut off by a force stop rings again after an app update or a reboot within the hour.
  May come back with multi-device control.
- **No baseline profile** (measured 2026-12-10): the ring screen is fast enough cold. On the OnePlus 8 with the
  release build (v1.0.122), Test in 10 s with the app's process killed (`am kill`, which keeps alarms): Android's
  "Displayed" 168-178 ms, and 376-441 ms from the alarm starting the process to the ring screen's first frame
  (five runs). Under the 500 ms bar, so no `androidx.baselineprofile` module. Measure again if the ring screen
  grows heavier or the alarm log shows slow rings.

## Two phones

Two phones paired by touching them share one alarm, and a touch stops or snoozes both, so the alarm can't be
silenced from bed. No network at all; a web backend for a group of more than two phones may come later and reuse
the pairing and the stop. Code in `com.ytalarm.pair`; the hand checks are in
[two-phone-checklist.md](two-phone-checklist.md).

What the tests with a throwaway NFC app found (S21 on Android 15, OnePlus on Android 13, 2026-12-15; the app was
`experiments/nfc-test`, deleted with the plan):

- **Phone to phone NFC works with Host Card Emulation plus reader mode.** One phone reads while the other answers
  as a contactless card. Neither knows its role, so each switches reader mode on and off for random stretches
  (100–300 ms) until they drift out of step. In contact, a whole exchange takes 40–150 ms.
- **Android's own polling never works**: by the time the tag reaches the app the link is gone (0–2 ms, every time).
  Only reader mode, which hands the tag straight to the app.
- **A locked phone can't read**, even behind a screen shown over the lock screen: it only answers as a card. Two
  locked phones can't stop each other, and an ordinary app has no way around it (`addNfcUnlockHandler` is a system
  API). The ring screen says to unlock one, with an Unlock button (`requestDismissKeyguard`).
- **Screen off**: the S21 answers as a card; Android 13 phones answer only with the screen on.
- **Switching reader mode sometimes stalls for 1–2 s**, mostly when Android's own polling had grabbed the other
  phone; so every NFC call is off the main thread. On Android 15+ polling is turned off while a card
  (`setDiscoveryTechnology`), and back on only after the link ends (sooner cut off the last answer): 10 taps of 10,
  no stall. Older phones keep the occasional stall.
- **The card confirms one step before the reader**, so a link lost then leaves one phone stopped and the other
  ringing. Hence the **repeat window**: after confirming, the card answers the same reader again for 10 s
  (`TapProtocol.REPEAT_MS`), and keeps its screen on meanwhile (for the Android 13 card).
- **A first touch often fails** (a card service still starting, a link lost after SELECT): the first real pairing
  took three touches in about 3 s. Foreground dispatch stays on while a tap screen is in front, or Android's
  polling reads the other phone and shows "no app for this tag".

Decisions:

- **Pairing is a touch with explicit roles**: "Send my alarm" on one, "Get an alarm" on the other, because the
  copy replaces the receiving phone's alarm (it asks first). The same touch pairs them: an ECDH key exchange, the
  pair key HKDF over the secret and both hellos, and every later touch proves itself with that key. Only a phone
  you've touched can stop your alarm. One pair at a time; updating the alarm is pairing again.
- **The protocol is fixed at its edges**: the AID is F0 + "YTALARMP"; SELECT answers [version, mode] and ABORT
  says the same, so phones on different versions say so (`TapProtocol.VERSION`, 2 since the walking-too flag).
  The alarm is at most 16 KB, in 240-byte parts.
- **What's copied**: time, days, on/off, the wake-up video and start times, shuffle, snooze length, walk to stop.
  Kept per phone: volume, raise-volume, vibrate, quality, Wi-Fi only, save videos. Videos aren't sent over NFC:
  the shuffle list goes as video IDs, the receiver downloads the missing ones under its own Wi-Fi setting and sets
  its exclusions to the rest.
- **Shuffle picks the same video on both**: rings are numbered by ringing day since a fixed Monday, in rounds of
  one ring per video, each round shuffled by the app's own HMAC-driven Fisher-Yates over the key and the round
  (not the standard library's, which an update could change on one phone only). The first two swap where rounds
  meet, so "never twice in a row" holds with no look back. The pick comes from the synced list, not what's saved
  here: a phone without the video streams it rather than splitting from the other phone all morning.
- **A touch is a `StopCondition`** (`TapStop`, next to `NormalStop`). It stops both phones even with steps left,
  unless "Tapping phones needs walking too". Snooze takes a touch as well: the Snooze button chooses what the next
  touch does, and if the phones chose differently, **snooze wins** (`Action.resolve`): it's chosen on purpose.
  "Just this phone" snoozes one alone. A phone not ringing can stop the other from its main screen.
- **Bluetooth LE tells each phone the other rings.** Heard: only a touch stops it. Not heard (another room, a
  dead battery, an alarm that didn't go off), or lost for 10 s: the normal stop, so a ring is never stuck. The
  token is a random nonce for the ring plus an HMAC over it and the wall clock's minute (±1 accepted), not the
  due time, which differs by milliseconds after a snooze; 15 bytes under manufacturer ID 0xFFFF. Android 12+ only
  ("Nearby devices", `neverForLocation`): 10–11 would need location to scan, and go without.
- **The main screen uses NFC only while it needs it** (partner heard ringing, or the "Stop Galaxy's alarm" button
  for a minute at most): while an app has reader mode on, Google Wallet can't pay by tap.
- **"Not synced" is worked out, not marked**: this phone's settings hashed against the synced alarm's, and the
  other phone's hash from its last touch. A 16-byte SHA-256 of the settings alone (works before the first unlock),
  leaving out the shuffle list and start times, which fill in as downloads finish.
- **The pair lives in device-protected storage** (`pair/phone.json`) and is never backed up: a restored phone pairs
  again. **The key is a plain file, not the Keystore**, behind `PairStore`: the Keystore costs a test stand-in, care
  that the key isn't tied to the lock screen (unusable before the first unlock, wiped on a PIN change) and vendor
  bugs, for little while a stolen key only stops an alarm next to the paired phone. Move it there if the key comes
  to sign in to a web backend.
- **Each touch writes a TAP line in the alarm log** on both phones: the result, reader or card, how long, and the
  other phone's ring ID next to this one's, so the two logs can be matched.
- **Not built**: a QR code fallback for phones without NFC or card emulation (they don't show the feature); moving
  the copy to Bluetooth if copying by touch proves finicky.

## Saved videos and yt-dlp

- **youtubedl-android's `library` module only.** No ffmpeg (about 35 MB per ABI) or aria2c: yt-dlp fetches video
  and audio as two files and ExoPlayer plays them together. Two ABIs, arm64-v8a and x86_64 (the emulator), one
  APK each.
- **The files on disk have the last word** over `library.json`: a folder with `video.mp4` counts as saved, and an
  entry whose file has gone goes back to saving.
- **Shuffle stores the videos left out**, so new ones join it. It never picks yesterday's unless only one is in it.
  The last video can't be deleted. "Save videos" off streams the wake-up video and keeps the files.
- **The thumbnail is YouTube's `hqdefault.jpg`**, not yt-dlp's choice (often WebP).
- **Our own yt-dlp updater**, not the library's, which checks nothing. An update installs only if it's newer
  (never backwards), its `SHA2-256SUMS` is signed by yt-dlp's key built into the app (fingerprint pinned), the
  binary matches its checksum, and the version inside equals the release name (the signature doesn't cover the
  name). Android's `ZipFile` can't open yt-dlp (a zip after a `#!` line): it's read with `ZipInputStream`. Stable
  first, nightly as the fallback. If yt-dlp changes its key, updates stop until an app update.
- **The weekly check runs daily** and asks GitHub only when the last check is 7 days old, so an app update that
  reschedules it doesn't push it back.
- **The bundled yt-dlp is pinned** (`app/ytdlp.properties`, version and SHA-256, written after a gpg check by
  `scripts/update-bundled-ytdlp.sh`). Writing into the library's folder depends on its internals: test the swap
  again with each library upgrade.
- **No workflow updates the bundled yt-dlp pin** (considered 2026-12-09): the app updates yt-dlp itself, so an
  old pin costs only one failed first download on a fresh install. Run the script by hand when releasing.
- **Python 3.12 (bundled) works with yt-dlp until about late 2028**; after that the library needs an update.
- **Sideload only**: downloading from YouTube rules out Google Play. Real downloads can't run in CI (YouTube blocks
  datacenter IPs).

## UI

- **Jetpack Compose with Material 3, three activities, no Navigation library.** The ring screen has to be its own
  activity (over the lock screen, its own task and theme).
- **The mockups' colours as a fixed scheme**, not dynamic colour; tertiary set too, or the time picker's AM/PM is
  M3's purple. Mockups: https://claude.ai/artifact/RQYxpr9tbCuFvWDWSiWXtS
- **Android's `NumberPicker` stays** (in `AndroidView`): M3 has no number wheel.
- **The WebView and `PlayerView` stay Views** in `AndroidView`, their lifecycle in the activity.
- **Disabled buttons still check in `onClick`**: accessibility tools can click a disabled button.

## Code layout and Hilt

- **Packages by feature**, shared code one level up. Pure decisions live in `*Rules.kt` files with no Android
  imports.
- **Classes whose names are stored outside the app** (manifest components, WorkManager workers, the alarm's
  receiver) moved once, on 2026-12-07, because the user is the only user. With other users, don't rename them: an
  alarm set for the old name doesn't ring and a queued job fails.
- **Hilt with KSP**, chosen for the habits and testability more than need. Each binding a test may replace has a
  module of its own (`ClockModule`, `DispatcherModule`, `PlayerModule`, `SoundModule`, `AppScopeModule`).
  `DoNotDisturb` and the `*Rules` stay `object`s: no state.

## Tests and builds

- **Robolectric tests that touch injected classes are `@HiltAndroidTest`**, with `hiltFor(this)` as the first
  rule (it injects before any `@Before`). Device tests reach the app through `AppEntryPoint`.
- **Robolectric holds `System.currentTimeMillis` still**: test waits count sleeps, not time. A wait that times out
  cancels leftover `AppWork`, so one test fails, not every one after it.
- **Check that a video plays by its frames**, not by `dumpsys audio`; UiAutomator can't read the screen while a
  video plays.
- **Device tests don't run against a minified build** (they'd need test-only keep rules);
  `scripts/release-smoke-test.sh` checks the release build instead.
- **Gradle's configuration cache stays off**: it would store the DPAPI-decrypted signing password on disk.
- **A flaky device test is explained before it's changed**: widening a timeout hides the cause, which could be a
  real silent gap. `homeRingsToneAndComingBackResumesVideo` waits 12 s for the tone after Home because Android
  calls `onStop` only once the launcher reports idle (up to ~10 s on a busy emulator); measured, the video plays
  on until `onStop`, so the alarm is never silent meanwhile.
- **The smoke test's UI steps retry themselves** (`screen()`, `tap`, `ytdlp_status`, 3 tries each), so every
  caller gets it; a `uiautomator dump` taken while the keyboard opens can come back empty.
- **`scripts/device-checks.sh` is the one command for device checks**; `--wipe` marks a test device and adds the
  locked reboot test and the smoke test. It never waits for a missing device (the OnePlus's USB is finicky): it
  restarts adb once, then stops with a message.
- **Headphones are tested in Robolectric** (`ShadowAudioManager.setOutputDevices`): no binding was needed. On a
  real phone it stays a manual check (phone-checklist.md).
- **The fallback banner has a device test**: the `START_FOREGROUND` app op set to `deny` makes
  `startForegroundService` throw, as a real refusal does; the test allows it again before tapping the banner,
  since a real refusal applies only in the background (denied in the foreground too, the ring screen would keep
  retrying the service).
- **Device tests stay out of CI** (the user's choice of 2026-12-05). Most of them stream YouTube, which blocks
  CI's datacenter addresses; what would work there (`SavedVideoDeviceTest`, `LockScreenDeviceTest`, the banner and
  reboot tests) is a handful of tests for an emulator job of 10+ minutes. Worth it once the app has other users, or
  the tests that don't need YouTube grow into a meaningful set: then a `@NeedsYouTube` annotation to skip the
  streaming tests, and a nightly or `workflow_dispatch` emulator job with actions pinned to SHAs.
