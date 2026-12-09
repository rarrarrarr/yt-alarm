# Phone checklist

What the tests can't cover and an ordinary morning won't show: checks to stage once on a real phone. Trimmed
2026-12-09 to what still matters. Everything else is either covered by tests, seen in daily use, or shown by the
alarm log (Settings → Recent alarms: which sound played, resumed and late rings, volume refusals, the weekly
yt-dlp check). Delete an item once it's been seen, with the date and the phone in the commit.

**Phones:** the main phone (Galaxy S21 Ultra, Android 15 / One UI 7, has a step detector: the one that has to
work) and the OnePlus 8 (Android 13 / OxygenOS 13.1, a test phone that may be wiped).

- [ ] **Headphones plugged in** (Test in 10 s, streamed video): the tone plays through the speaker as well.
- [ ] **Do Not Disturb with media blocked**: the tone takes over from the silent video.
- [ ] **Walk to stop before the first unlock** after a reboot: the steps count and STOP unlocks.
      Press "Test in 10 s" and reboot at once; leave it locked. It rings late after the boot, as any alarm does.
