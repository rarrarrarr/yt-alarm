# Small fixes

Plan written 2026-12-08, from the tech debt review. Nothing built yet. Two unrelated fixes, each its own commit,
in either order. Fix 1 touches `AlarmService`'s notification code: if docs/ring-split-plan.md step 1 has landed,
make the change in `RingNotifications` instead.

## 1. The app's own notification icons

The ringing notification and the fallback banner use `android.R.drawable.ic_lock_idle_alarm`, and the download
notification uses `android.R.drawable.stat_sys_download`. These are the platform's icons: each phone maker draws
them differently, some draw them badly, and in the status bar nothing says they're this app's.

- **A small icon for the alarm**, `res/drawable/ic_stat_alarm.xml`: the launcher's ‼️ as a 24 dp vector. A small
  icon is drawn from its alpha channel only, so the colour doesn't matter, but the shape must fill the icon.
  The launcher's `ic_launcher_foreground.xml` draws the mark in the middle of a 108-unit canvas (the adaptive-icon
  safe zone), which would come out tiny at 24 dp. Reuse its `pathData` inside a `group` that scales and
  translates it to fill a 24×24 viewport with about 2 dp of padding, so the two icons can't drift apart.
  Put a comment in each file pointing at the other.
- **Use it** in `notification()` and `postFallbackNotification()`, and `setColor` to `Palette.Accent` (salmon),
  which some phones use to tint the icon and the app name.
- **Downloads**: use the app's own `ic_download.xml` (already in `res/drawable`, the picker's download icon) as
  the download notification's small icon. It's three white strokes on a 24 dp canvas, which is what a small
  icon needs.
- **Check**: the status bar and the notification shade on the emulator (light and dark), the OnePlus and the
  main phone. Samsung and OxygenOS draw small icons differently from AOSP. Screenshot each: a filled square
  means the vector has an opaque background.

## 2. A snooze lost to a reinstall or force stop

A force stop cancels the app's alarms, and a reinstall that isn't an update doesn't get the update broadcast until
the app opens. `MainActivity.onResume` already sets the daily alarm again for that reason (`scheduleNext`), but not
a pending snooze. A snooze set before a force stop or a reinstall (for example, during a device test run or an
`adb install`) never rings, though the main screen still says "Snoozed until …".

This was left out earlier because `restoreSnooze` cleared an expired snooze, and on app open that could race the
snooze that was firing at that moment and lose the video it was to replay. Since 8758887 an expired snooze is only cleared
once it's more than an hour old (`AlarmRules.LATE_MS`), so a snooze ringing right now is never cleared by it.
One race is left: a snooze due a moment ago rings late (`setAt(now, LATE)`), which on app open would start a
second ring, or ring at once if the snooze had just been stopped.

- `AlarmScheduler.restoreSnooze(ringLate: Boolean = true)`. With `false`, it only sets a snooze still in the future
  again, and leaves a past one alone (neither rings it nor clears it). That stays the boot receiver's job, and the
  alarm's own `snoozeRang`'s.
- `MainActivity.onResume`'s `AppWork` block: `scheduler.restoreSnooze(ringLate = false)` after `scheduleNext()`.
  Opening the app means you're awake and using the phone, so a missed snooze shouldn't ring then anyway.
- Setting the snooze again when it's already set is harmless: the same request code and `FLAG_UPDATE_CURRENT`
  replace the alarm with an identical one.
- Tests in `SchedulingTest`, next to `openingTheAppSetsTheAlarmAgain`, with the fake clock:
  - a snooze 5 minutes ahead, the alarms cleared (as a force stop does): opening the app sets it again;
  - a snooze 2 minutes past: opening the app doesn't ring and doesn't clear it;
  - a snooze 2 hours past: opening the app leaves it too (the boot receiver clears those).
- Check on the emulator: Test in 10 s, Snooze, `adb shell am force-stop com.ytalarm`, open the app, and see the
  snooze in `adb shell dumpsys alarm` and ringing on time.

## Status

Fix 1: **dropped** 2026-12-08, the user's call. On the main phone (Samsung) the alarm notification already
shows the app's ‼️ icon, and the download icon in the status bar looks fine. Nothing to fix there.

Fix 2: built 2026-12-08 as planned. `restoreSnooze(ringLate = false)` after `scheduleNext()` in
`MainActivity.onResume`; three tests in `SchedulingTest` (`openingTheAppSetsASnoozeAgain`,
`openingTheAppLeavesASnoozeJustPast`, `openingTheAppLeavesASnoozeHoursPast`), 325 unit tests pass. Checked on the
OnePlus instead of the emulator: Snooze, `am force-stop` (the snooze's alarm gone from `dumpsys alarm`), open the
app (back, at the same time to the millisecond). Not watched ringing after that.
