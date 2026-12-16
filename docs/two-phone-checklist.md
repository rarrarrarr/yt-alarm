# Two-phone checklist

What tapping two phones together needs checked by hand: NFC and Bluetooth can't be tested on one device. Written
2026-12-16, when the two-phone plan was done; none of it has been seen yet except one pairing on an older build.
Every touch writes a "Phones touched" line in the alarm log (Settings → Recent alarms) on both phones: the result,
which phone read, how long it took, and the other phone's ring. Check those lines along the way. Delete an item
once it's been seen, with the date in the commit.

**Phones:** the main phone (Galaxy S21 Ultra, Android 15) and the OnePlus 8 (Android 13), the same debug build on
both. Pair them again first: their pairing is from an older build, with no synced alarm.

**Pairing** (Settings → Two phones)

- [ ] **Both on "Send my alarm"**, touched: each says to choose "Get an alarm" on one of them.
- [ ] **Send on one, Get on the other**: the getting phone asks first, then both say paired; the alarm, snooze and
      walk-to-stop settings match, and the shuffle's videos start downloading on the getting phone.
- [ ] **Pulled apart mid-touch, then touched again**: it still pairs.
- [ ] **No "no app for this tag"** toast on either phone after pairing, while still touching.
- [ ] **Shuffle on, a ring on both**: the same video plays on both phones (once both have downloaded it).

**Stop and snooze by touching** (Test in 10 s on both, or the same alarm time)

- [ ] **Both ringing, touched**: both stop. Try it so that each phone does the reading once (the log line says
      "as reader" or "as card").
- [ ] **Pulled apart early, touched again within 10 s**: the phone still ringing stops.
- [ ] **One locked, one unlocked**: touching works. **Both locked**: the ring screen says to unlock one, and its
      Unlock button brings up the real unlock prompt.
- [ ] **"Tapping phones needs walking too"** on: a touch waits for the steps, then the ring stops by itself.
- [ ] **Snooze on one, then touched**: both snooze and ring again together.
- [ ] **"Just this phone"** snoozes only that phone (with the other phone off, or out of Bluetooth range).

**Bluetooth: the partner is ringing**

- [ ] **"Nearby devices"** is asked for on both (Two phones screen).
- [ ] **Both ringing**: STOP reads "Touch the phones" on both until they touch (Android may drop some beacons
      under `neverForLocation`: check ours gets through). "Just this phone" and the notification's Snooze are off.
- [ ] **One phone turned off mid-ring**: the other's STOP works again after about 10 s.
- [ ] **Screen off** on one while both ring: it still hears the other.

**From the main screen** (one phone ringing, the other not)

- [ ] **The main screen arms by itself** while the partner rings ("Galaxy's alarm is ringing…"), and a touch stops
      it; try each phone as the reader.
- [ ] **"Stop Galaxy's alarm"** (the button, for a partner it can't hear) stops it too. With the other phone not
      ringing, it says that phone isn't ringing.
- [ ] **Google Wallet still pays** after the button has given up (a minute) or been cancelled.

**Keeping the two alarms the same**

- [ ] **Change the alarm on one**: its main screen says "Not synced". Touch the phones during a ring: the other's
      says its partner changed. Send/Get again: both say synced.
