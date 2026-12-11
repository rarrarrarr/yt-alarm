# Alarm log

Plan written 2026-12-07, after the late ring (an alarm or snooze due during a reboot rings up to an hour
late, `AlarmRules.LATE_MS`). Steps 1-6 built; see Status.

**Order (decided 2026-12-08):** after the ring split (done; docs/decisions.md, "Ringing"). It gives each event below one
owner (`Ringing`, `AlarmTone`, `RingAudio`), so steps 2-3 here add each line in one place instead of in
`AlarmService`. Step 1 (`AlarmLog` itself) doesn't touch the service and can go first.

## Why

The app makes decisions nobody sees: an alarm rings late after a reboot, a cut-off ring resumes, the tone takes
over from a stalled video, a fallback sound replaces the chosen one, a missed alarm too old to ring is dropped.
When a morning goes wrong, the question is what happened, and today the only way to find out is adb and luck.

A log on the phone answers it. It also settles several things in the "not yet seen on the phone" list without
adb: which tone actually plays (and whether it falls back to the beep), whether the weekly yt-dlp check runs,
whether a resume or late ring ever happens for real, and how long the ring screen takes to appear.

## Decisions

- **On the phone only.** Nothing is uploaded. Lines hold video IDs, not titles or anything personal.
- **Device-protected storage**, like the settings: the alarm rings before the first unlock after a reboot,
  and that's one of the moments most worth logging.
- **One JSON object per line** (JSON Lines), in device-protected storage (`files/alarm-log.jsonl`), so a report,
  an upload or a web page can read it without parsing sentences; the screen turns it into plain words. Appending
  a line is cheap and can't corrupt what's already there. A line that doesn't parse (a write cut off by the
  process ending) is skipped when read.
- **A file, not DataStore or Room, for now.** DataStore rewrites its whole file on each write and isn't made for
  a growing list. Room is for when the log needs what a database gives: queries over more than fits in memory,
  or state per line such as "uploaded yet?" for a sync. 500 lines are read whole and filtered in memory in
  milliseconds. Room becomes worth it with uploading or several devices (see [Later](#later)); a Room database
  can live in device-protected storage too. So that the move costs nothing outside `AlarmLog`, callers only ever
  `add` an entry, read `recent()` or collect `changes`; none of them sees the file.
- **Capped**: the newest 500 lines. When it passes 600, rewrite it with the newest 500 (a rename, so it's never
  half-written). At a handful of lines a day that's months of history.
- **Never in the alarm's way.** Writes happen off the main thread on the injected IO dispatcher, after the
  ring has started, and a write that fails is dropped. The log must never delay or break a ring.
- **Testable from the start**: the injected `WallClock` gives each line its time, and the IO dispatcher is
  injected, so tests check exact lines.
- **One class, `AlarmLog`** (`com.ytalarm.alarmlog`), a `@Singleton` with an `@Inject` constructor that reads
  nothing from disk until first used (it may be created before the first unlock). A `Mutex` keeps lines whole;
  the app has one process.

## What gets logged

Each line is one event:

```json
{"v":1,"at":1765090800000,"kind":"FIRED","ring":"3f2a…","alarm":"daily","lateMs":0}
```

- `v`: the format's version, so lines written by an older app still read after a change.
- `at`: the time, in epoch millis from the injected clock; shown in local time.
- `kind`: an enum, so tests and the screen tell events apart without reading text.
- `ring`: the ring ID (next section), on every line about one alarm; absent on others (`BOOT`, `YTDLP`).
- The rest: fields for that kind, named in the table below. Adding a field later doesn't break old lines.

### The ring ID

A correlation ID: every line about one alarm carries the same random ID (a UUID), so "set, rang late after a
reboot, tone took over, snoozed" reads as one story, and later, lines from several devices about the same alarm
can be put together.

- **Made when the alarm is set** (`SET`) and saved with its due time, next to `daily_due` and `snooze_until`. So
  it survives a reboot: a late ring keeps the ID of the alarm it's catching up on.
- **Read when it fires** (`FIRED`) and kept for the whole ring, saved with `ringing_since`, so a resumed ring keeps it.
- **A snooze is a new ring** with its own ID, and its `SET` line names the ring it came from (`after`).
- **The Test alarm** gets one too, with `"alarm":"test"`.

| Kind | When | Detail |
|---|---|---|
| `SET` | the daily alarm or a snooze is set | for when; daily, snooze or test |
| `FIRED` | `AlarmReceiver` runs | which alarm, and how late it is |
| `LATE` | a missed alarm or snooze rings late after a reboot | which, and by how many minutes |
| `RESUMED` | a cut-off ring starts again | how long since it began |
| `DROPPED` | a missed alarm or snooze, or a cut-off ring, is too old to ring | which, and how old |
| `BANNER` | Android refused the foreground service: fallback notification | |
| `RANG` | the ring starts | video ID; saved, streamed, or the tone before the first unlock |
| `TONE` | the tone takes over from the video, or stops again | why: no screen, stalled, failed, muted, Do Not Disturb |
| `SOUND` | the tone's sound is chosen | alarm sound, default alarm, ringtone, notification sound or beep |
| `VOLUME` | volumes are raised, or put back | from and to, per stream; and any the phone refused (OxygenOS blocks volume changes from an app not in front; see AlarmService.screenShown) |
| `STOPPED` | STOP or Snooze | how: STOP, snooze, walk to stop (steps), escape after 10 minutes; how long it rang |
| `BOOT` | `BootReceiver` runs | which broadcast: locked boot, boot, update (with the new version), time or zone change |
| `YTDLP` | the weekly check runs, or a download updates yt-dlp | skipped (checked N days ago), up to date, installed X, or the problem |
| `WARN` | something failed and the app carried on without it (`AlarmLog.warn`) | what (notification, saved player, ring screen, service from banner, video list, download foreground; strict mode in debug builds), the exception's class and message, and where in the code |

`DROPPED` matters most: those are the silent failures. `AlarmScheduler.ringMissed` and `restoreSnooze` forget a
too-old alarm without a trace today; this is where they'd leave one.

The watchdog runs once a second: it logs changes only (tone on, tone off), never each check.

## The screen

Settings gets a "Recent alarms" row that opens a list, newest first, grouped by day, in plain words
("06:45 Rang: saved video 2N0ShfOOEq4", "06:52 Snoozed until 07:00"). A Copy button puts the whole log on the
clipboard, to paste into a bug report or a Claude session.

## Steps

1. **`AlarmLog` and its tests.** Add, read and trim; the file in device-protected storage; a failed write
   dropped. Tests: lines in order with the fake clock's times, the trim at 600 down to 500, the file's
   location (as `SchedulingTest.settingsAreInDeviceStorage`), a line written before "unlock".
2. **The alarm path.** `SET`, `FIRED`, `LATE`, `RESUMED`, `DROPPED`, `BANNER`, `RANG`, `STOPPED`, `BOOT`. Tests:
   extend `SchedulingTest` and `AlarmServiceTest` so each path they already drive also checks its log line.
3. **The ring's details.** `TONE`, `SOUND`, `VOLUME`. Tests in `AlarmServiceTest` and the tone tests.
4. **yt-dlp.** `YTDLP` from `YtDlpCheckWorker` and `YtDlpUpdater`. Tests in `YtDlpUpdaterTest`, next to the
   weekly-check tests.
5. **The screen.** The Settings row, the list and Copy. Compose tests as for the other screens.
6. **Report an issue.** A button on the log screen opens GitHub's new-issue page in the browser, filled in: a
   title, the app version, the Android version and the phone model, and the newest log lines, as many as fit
   (a link carries a few kilobytes: about a day of lines). Nothing is sent by the app: you read it on GitHub
   and submit it yourself, signed in to an account that can open issues on the repo. No token in the app.
   With a ring's line selected, the report takes that ring's lines (by ring ID) rather than the newest.
   Tests: the link's text, and that it stays under the length limit with a full log.
7. **Checks.** Unit tests, device tests, `scripts/reboot-test.sh --pin` (the log should show the locked
   boot and the ring before unlock), then the phone: a few mornings, then read the log.

Each step is its own commit; the log is useful from step 2 even without a screen (`adb shell run-as` can read it).

## Later

Not part of this plan, but it shapes it (see the long-term direction: web management, several devices ringing
one alarm, stopping only when two ringing devices confirm each other):

- **A device ID** field on each line, once there's more than one device. The ring ID already ties lines together.
- **Sending reports to an endpoint** (serverless) instead of through the browser, once reports come without
  someone reading them first, or from other people.
- **Uploading the log** for a web page. This is the point where Room earns its place: each line needs an
  "uploaded" mark, and the page needs queries.
- **The rule that stays:** each device sets its own alarm on itself. The network syncs settings and helps stop
  the alarm; it's never what makes a device ring.

## Open questions

- 500 lines, or keep by age (say 60 days)? Lines per day vary a lot (a morning of snoozes, a reboot).
- Does the Test alarm belong in it? Proposed: yes, marked as a test, since it's how the phone gets checked.
- Downloads: their failures already show on the video card. Leave them out unless they turn out to matter.

## Status

**Step 1 built 2026-12-08.** `com.ytalarm.alarmlog.AlarmLog` (with `LogKind` and `LogEntry`), not yet used by
anything. As planned, with these details:

- `add(kind, ring, vararg detail)` is a `suspend` function: it writes on the IO dispatcher under the `Mutex`, and
  catches everything but cancellation. Callers outside a coroutine (receivers, the service) will use
  `AppWork.launch`. `recent()` returns oldest first, as in the file; the screen reverses it.
- The line count is read from the file on the first write, so the trim at 600 also works across processes.
- `detail` values come back as `Long`, `Double`, `String` or `Boolean` (an `Int` is read as a `Long`). A detail
  named `v`, `at`, `kind` or `ring` is dropped, so it can't overwrite the line's own fields.
- A line with a kind this version doesn't know is skipped, as an unparseable one is.

Tests: `AlarmLogTest`, 12 (order and times, the exact JSON line, skipped lines, the trim and its count from an
earlier process, device storage, a write while locked, a failed write dropped, `changes`). 337 unit tests pass;
lint is clean.

**Step 2 built 2026-12-08.** `SET`, `FIRED`, `LATE`, `RESUMED`, `DROPPED`, `BANNER`, `RANG`, `STOPPED` and `BOOT`.

- **Ring IDs** are UUIDs, saved as `daily_ring` (with `daily_due`), `snooze_ring` (with `snooze_until`) and
  `ring_id` (with `ringing_since`). The alarm's intent carries `alarm` (daily, snooze, test, or `ring` for a
  resumed ring), `ring` and `due`: AlarmReceiver logs `FIRED` with `lateMs` from `due`, so a late ring after a
  reboot says how late it is from the alarm's own time. AlarmReceiver starts the service with the ring ID
  (`AlarmService.startIntent`). An alarm set by an older version has no extras: `"alarm":"unknown"` and a new ID.
- `scheduleNext` keeps the saved ID when it sets the same due time again (reboot, opening the app), and logs
  `SET` only for a new one. So the app doesn't log a `SET` every time it's opened.
- A snooze's `SET` names the ring it snoozed (`after`); `RingControl.ringId` carries it to `Ringing.snooze`.
- `DROPPED`: a daily alarm passed more than an hour ago at boot (`ringMissed`, once: `scheduleNext` then moves
  the due time on), a snooze too old (`restoreSnooze`), a cut-off ring too old (`resumeRing`, `"alarm":"ring"`).
  Not logged: a daily alarm passed while the app was force-stopped, which `scheduleNext` on opening moves on
  silently (it can't tell that from the alarm having just rung).
- `RANG`: `source` is `saved`, `stream`, or `tone` (stream before the first unlock, which RingActivity can't
  play). `STOPPED`: `how` is `stop`, `snooze`, `notification` (its Stop action) or `service ended` (onDestroy
  without STOP); `rangMs`; with walk to stop, `steps` walked and `escaped` when "Unlock without walking" let it go.
- The Test alarm is logged, marked `"alarm":"test"` (settles that open question).

Tests: 11 in `SchedulingTest` (one ID from SET to STOPPED, snooze `after`, late and dropped for daily, snooze and
ring, `BOOT`, an alarm from before the log) and 3 in `AlarmServiceTest` (`STOPPED` from the notification, steps,
escape). 351 unit tests pass; lint clean; device tests compile, not rerun. On the OnePlus (debug build): Test in
10 s then STOP wrote `SET`, `FIRED` (39 ms late), `RANG` (stream) and `STOPPED` (stop, 17 s), all one ring ID.

**Step 3 built 2026-12-08.** `TONE`, `SOUND`, `VOLUME`.

- `TONE`: logged only when the tone comes on (`"on":true` with `why`) or goes off (`"on":false`), never per
  check; not when STOP silences it (`STOPPED` says so). `why` comes from `AlarmRules.toneReason` (the first that
  applies, same rules as `toneNeeded`): `not started`, `no screen`, `video failed`, `stalled`, `headphones`,
  `do not disturb`, `media muted`, `video muted`, `not back yet`.
- `SOUND`: `AlarmTone` logs each sound `Tone` moves to (`Tone.playing`), once per ring per sound: `alarm sound`,
  `default alarm`, `ringtone`, `notification sound` (`SoundSource.names`, from `RingtoneSounds`) or `beep`.
- `VOLUME`: `action` is `raise` (ring start), `raise again` (ring screen in front, only the streams that were
  below), `put back` (end of ring) or `put back later` (a cut-off ring too old to resume; lists every stream it
  had raised, though `putBackLater` skips any changed since). Per stream `mediaFrom`/`mediaTo`,
  `alarmFrom`/`alarmTo`; `refused` names the streams the phone didn't take (read back after the change).

Tests: `toneReason` in `ToneNeededTest`, `Tone.playing` in `ToneTest`, the names in `RingtoneSoundsTest`, six
in `AlarmServiceTest` (tone on/off with the beep and the ring ID; no screen, muted video and Do Not Disturb as
reasons; raise and put back; raise again). 361 unit tests pass; lint clean. On the OnePlus: with volumes already
at 80% nothing was raised and nothing logged; with media 3/30 and alarm 3/16, `raise` to 24 and 13 then `put back`
(no refusal: the app was in front when the test ring began). Not seen on a phone yet: a `TONE` line, a refusal.

**Step 4 built 2026-12-08.** `YTDLP`, with no ring ID.

- Each check: `by` (`weekly` from `YtDlpCheckWorker`, `download` from a failed download's `update`; the worker
  now calls `YtDlpUpdater.check(channel, by)`, so the `YtDlpUpdates` interface is unchanged), `channel`, and
  `result`: `installed` (`version`, `before`), `up to date` (`version`), or `problem` (the same text Settings
  shows).
- The daily job's skip: `"result":"skipped"` with `checkedDaysAgo`, so the log shows that the job runs at all.
- An app update's bundled yt-dlp replacing an older installed one (`dropIfOlderThanBundled`): `"result":"bundled"`.

Tests: four in `YtDlpUpdaterTest`. 365 unit tests pass; lint clean. Not seen on a phone: `cmd jobscheduler run -f`
on the OnePlus ran the system job but WorkManager didn't run the worker (periodic work before its period is
skipped and rescheduled), so the first real line will come from the daily job on its own.

**Step 5 built 2026-12-08.** Settings ends with a "Recent alarms" row ("View") above the version line; it opens
`ui.log.AlarmLogActivity` (not exported), which shows `AlarmLogScreen`.

- `alarmlog.LogText` puts each line in words (no Android calls; `LogTextTest`). A line it can't word shows as its
  kind and fields. Days are headed "Tue 8 Dec 2026", newest day and line first; times are local, `HH:mm:ss`.
- Copy puts the whole log on the clipboard (`LogText.copy`): a heading with the app version and time zone, then
  each day, each line ending in the first 8 characters of its ring ID in brackets, so one alarm's lines can be
  picked out. The button then says "Copied". No Copy while the log is empty, which says "Nothing yet...".
- `AlarmLogViewModel` reads `AlarmLog.recent()` and again on each `changes`, so a line added while the screen
  is open shows at once. Not a `ScreenViewModel`: it reads no settings.
- Not done from the plan's sketch: selecting a ring's lines (that's step 6's "With a ring's line selected").

Tests: `LogTextTest` 9, `AlarmLogScreenTest` 4 (empty, lines under their day, a new line at once, Copy), and
`SettingsScreenTest.recentAlarmsOpensTheLog`. 379 unit tests pass; lint clean. On the OnePlus: the row and the
screen look right (screenshots taken), with the lines from the earlier test rings; Copy itself checked in tests only.

**Step 6 built 2026-12-08.** A "Report an issue" button at the foot of the log screen opens
`https://github.com/rarrarrarr/yt-alarm/issues/new` with the title and body filled in (`alarmlog.IssueReport`).

- Body: a prompt ("What happened, and what did you expect?"), then the app version, Android version and API
  level, the phone's maker and model, and the log's lines in the same words as Copy, newest first.
- As many of the newest lines as keep the link within `IssueReport.MAX_URL` (7,000 characters; GitHub takes
  about 8 KB); the body says how many older lines were left out. Spaces are `%20`, not `+`.
- Tapping a line selects its alarm (by the ring ID's first 8 characters): its lines are marked, the button reads
  "Report this alarm", and the report takes only those lines, titled "Alarm problem: ring <id>". Tapping a
  marked line again lets go.
- The repository is public, so a submitted issue is too; nothing is sent until you submit it on GitHub.

Tests: `IssueReportTest` 4 (fields, a chosen ring, a full log cut to fit, an empty log) and 2 more in
`AlarmLogScreenTest` (Report, select then report). 387 unit tests pass; lint clean.

On the OnePlus: selecting worked (one ring's six lines marked). The link first opened in the **GitHub app**
(installed there, signed out), which claims GitHub links; whether it keeps the title and body is unknown. The
user chose the browser "for now, since that's where we know it survives": `ui.log.Browser` sends the link to the
default browser (or else the first installed; with none, to any app), found through a `<queries>` entry for
`https` VIEW in the manifest. `BrowserTest` 2. Then on the OnePlus it opened in Chrome, at GitHub's sign-in
page (signed out there) with `return_to` the new-issue link. The filled-in issue itself not yet seen signed in.

**Step 7, checks (2026-12-08).**

- Device tests on the OnePlus (OxygenOS 13.1): 14 pass, 2 skipped (the reboot pair, run by the script only),
  as before the log. Its log then showed, for the first time from a phone's own records:
  - OxygenOS refusing the media raise as the ring starts (`"refused":"media"`), and `raise again` once the ring
    screen is in front (the 6eb1a78 fix, now visible without logcat).
  - The put-back under Do Not Disturb refused for both streams (`"refused":"media alarm"`), as noted before.
  - `SOUND` always `alarm sound`: the chosen sound plays on this phone, no fallback, no beep.
  - `TONE` reasons `no screen` (Home), `video failed` (a missing video), `do not disturb`.
- The emulator is out (the host hasn't the RAM; the user's call, 2026-12-08): `scripts/reboot-test.sh --pin`
  ran on the OnePlus instead (lock removed there, so the PIN could be set; it was removed again after). Before
  the first unlock the alarm was set again, rang as `USAGE_ALARM` with the saved video, and the ring screen showed
  its buttons. The log has the whole story: `BOOT` locked boot, `FIRED` daily 122 ms late, `VOLUME` raise, `SET`
  tomorrow's alarm (the expected time), `RANG` saved. adb lost the phone three times meanwhile (OxygenOS's "Use
  USB for" dialog after the reboot).
- The script's last check (`RebootDeviceTest.afterReboot`) failed: "daily alarm not set again (scheduled: [])".
  Not the app: `am instrument` force-stops the app before the test runs, and on Android 13 a force stop cancels
  its alarms (on the emulator's Android 16 they come back, so it passed there). The log's `SET` line at the ring
  shows the right time was set.
- Fixed in the script, **not yet run to the end**: it reads the app's alarms with `dumpsys alarm` before
  instrumenting `afterReboot` and passes them in (`-e scheduled`), which the test counts too; and it stops the
  ring by tapping its STOP button (bounds from the uiautomator dump) rather than `am force-stop`, which on
  Android 13 also cancelled the alarm the ring had just set for tomorrow (force stop is now only the fallback).
  The rerun was cut short: adb's server died mid-run, the script couldn't STOP, and the alarm rang 2+ minutes on
  the locked OnePlus until recovered by hand (adb server restart, force stop, PIN removed, app data cleared).
- Rerun on the OnePlus, 2026-12-08 (1.0.94-125af88). The first try failed: not set and no ring before the
  first unlock, and the log had no `BOOT` line at all (nor the `update` one after the install). The app had been
  cleared with `pm clear` after the cut-short run, which leaves it "stopped": Android sends a stopped app no
  broadcasts, the boot ones included, until one of its activities is opened, and `am instrument` doesn't count.
  A real user always opens the app to set the alarm, so the app isn't at fault. Opened from the launcher once,
  the second try **passed** to the end: `update`, `locked boot`, `FIRED` 87 ms late while locked, `RANG` as
  `USAGE_ALARM` (the tone: the cleared app had no saved video), the ring screen's buttons, STOP by tap,
  tomorrow's `SET`, and `afterReboot` OK. The script now opens the app after installing it.
- Left: a few real mornings on the main phone, reading Recent alarms after.

Remaining open questions: 500 lines or by age; downloads.
