# Alarm log

Plan written 2026-12-07, after the late ring (an alarm or snooze due during a reboot rings up to an hour
late, `AlarmRules.LATE_MS`). Nothing built yet.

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
- **A plain text file, one line per event**, in device-protected storage (`files/alarm-log.txt`), not DataStore
  or Room. DataStore rewrites its whole file on each write and isn't made for a growing list. Room before the
  first unlock needs its database in device-protected storage, which is a lot of setup for a list nobody queries.
  Appending a line is cheap and can't corrupt what's already there.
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

Each line: the time (epoch millis, shown in local time), a kind, and a short detail. The kind is an enum, so
tests and the screen can tell events apart without parsing text.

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
| `VOLUME` | volumes are raised, or put back | from and to, per stream |
| `STOPPED` | STOP or Snooze | how: STOP, snooze, walk to stop (steps), escape after 10 minutes; how long it rang |
| `BOOT` | `BootReceiver` runs | which broadcast: locked boot, boot, update (with the new version), time or zone change |
| `YTDLP` | the weekly check runs, or a download updates yt-dlp | skipped (checked N days ago), up to date, installed X, or the problem |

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
6. **Checks.** Unit tests, device tests, `scripts/reboot-test.sh --pin` (the log should show the locked
   boot and the ring before unlock), then the phone: a few mornings, then read the log.

Each step is its own commit; the log is useful from step 2 even without a screen (`adb shell run-as` can read it).

## Open questions

- 500 lines, or keep by age (say 60 days)? Lines per day vary a lot (a morning of snoozes, a reboot).
- Does the Test alarm belong in it? Proposed: yes, marked as a test, since it's how the phone gets checked.
- Downloads: their failures already show on the video card. Leave them out unless they turn out to matter.
