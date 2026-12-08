# Phone checklist

Written 2026-12-08, from the tech debt review: what has been built and tested on the emulator or in unit tests,
but never confirmed on a real phone. Collected from the session notes as of 2026-12-07; some may have been
confirmed since. Tick them off (or delete them) as they're seen, with the date and the phone.

The emulator has no step detector, no real speaker, a different launcher and no phone maker's changes, and
it never sleeps overnight. These checks are what the tests can't cover.

**Phones:** the main phone (Galaxy S21 Ultra, Android 15 / One UI 7: has a step detector, is the one that has to
work) and the OnePlus 8 (Android 13 / OxygenOS 13.1, a test phone that may be wiped; its USB is finicky).

The alarm log (docs/alarm-log-plan.md) will answer many of these from an ordinary morning instead of a staged
test: which sound played, whether a resume or late ring happened, whether the weekly yt-dlp check ran. Items it
will cover are marked *(log)*. Once it's built, read the log after a few mornings before staging those.

## Ringing

- [ ] The tone takes over after Back, Home and the power button; the video comes back after returning.
      OnePlus 2026-12-08: Home and back worked.
- [ ] The notification's Stop button ends the alarm. Opening the app while it rings goes back to the ring screen.
      OnePlus 2026-12-08: the notification's Stop worked.
- [ ] Headphones plugged in: the tone plays through the speaker as well.
- [ ] A stalled video (turn on airplane mode mid-stream): the tone within about 20 s.
- [ ] Do Not Disturb with media blocked: the tone takes over from the silent video.
- [ ] Media volume at 0, or the video muted: the tone. *(log)*
- [ ] The volume is raised to the minimum (80% by default) while ringing and put back on STOP. The "Raise the
      volume" setting and its slider look right.
- [ ] OnePlus: the volume is raised once the ring screen shows (6eb1a78), not refused. *(log)*
- [ ] Which sound plays when the chosen alarm sound can't be read, and whether it ever falls back to the beep.
      *(log)*

## After a restart, an update or a crash

- [ ] The battery-optimization "Fix" button opens the right setting and the warning goes once it's done.
- [ ] Time zone change: the alarm moves to the new local time.
- [ ] A ring cut off by an update (`adb install -r` mid-ring) rings again; after STOP, an update stays quiet. *(log)*
- [ ] A reboot mid-ring rings again after the reboot. *(log)*
- [ ] An alarm due during a reboot rings late after it, if less than an hour late (8758887). *(log)*
- [ ] A ring before the first unlock after a reboot: which sound plays (the chosen one may be unreadable then).
      *(log)*
- [ ] Volumes raised by a ring the process lost are put back.

## Walk to stop

- [ ] The "Physical activity" prompt appears and, once allowed, the step detector counts real steps without
      noticeable lag (under 2 s). OnePlus 2026-12-08: the app asked when walk to stop
      was turned on; once allowed, real steps counted.
- [ ] Shaking the phone: does it count? Note whether "Physical activity" was allowed (step detector) or not
      (accelerometer).
- [ ] A walk-to-stop alarm before the first unlock after a reboot.
- [ ] A saved video's sound keeps playing while walking with the screen off.

## Saved videos and yt-dlp

- [ ] A saved video rings in airplane mode (Test in 10 s).
- [ ] The weekly yt-dlp check runs (Settings shows the check date move). *(log)*
- [ ] After the packages move (step 4): the old-named yt-dlp check entry fails once and is queued again under
      its new name (`adb shell dumpsys jobscheduler | grep YtDlp`).

## The app itself

- [ ] After the packages move (step 4): "Alarm on" and the time survived, Test in 10 s rings, the launcher icon is
      still there.
- [ ] The "Test alarm" message isn't stale any more (fixed in 1008289).
- [ ] Obtainium installs an update by itself in the background (so far only by manual refresh; it may stop at
      the Play Protect scan prompt).

## Status

Not started as a list. Items are taken from the notes; none ticked yet.
