# Two phones, one alarm

Plan written 2026-12-15, after a day of tests with a throwaway NFC app (`experiments/nfc-test`) on the S21
(Android 15) and the OnePlus (Android 13). Steps 1 to 9 done (2026-12-15 and 16).

## Why

The long-term idea (see the project notes): several phones ring the same alarm, and stopping it takes them
together, so the alarm can't be silenced from bed. The first version is two phones, paired by touching them,
working with no network at all. A web backend that manages a group of more than two phones comes later and
should be able to reuse the pairing and the stop.

## What the tests found

These shape the decisions below; the numbers come from `experiments/nfc-test` (its `pull-logs.sh` pulls the logs).

- **Phone to phone NFC works with Host Card Emulation plus reader mode.** One phone reads while the other answers
  as a contactless card. Neither phone knows which role it has, so each switches reader mode on and off for random
  stretches (100–300 ms) and they drift out of step. Once in contact, a clean tap confirms in 0.04–0.15 s; the
  whole challenge-and-answer exchange takes 40–150 ms.
- **Android's own polling never works** for this: it finds the other phone, but by the time the tag reaches the app
  the link is gone (lost after 0–2 ms, every time). Only reader mode, which hands the tag straight to the app.
- **A locked phone can't read.** With the lock screen up, even hidden behind a screen shown over it (as the ring
  screen is), the phone only answers as a card. Two locked phones can't stop each other. There's no way around it
  for an ordinary app (the only lock-screen reading API, `addNfcUnlockHandler`, is a system API).
- **Screen off:** the S21 (Android 15) answered as a card with its screen off (`requireDeviceScreenOn="false"`).
  Android 13 phones don't: their card answers only with the screen on.
- **Switching reader mode costs 10–30 ms a call, but sometimes stalls for 1–2 s**, on both phones, mostly when the
  phone's own polling had grabbed the other phone. On the main thread that freezes the screen.
- **Turning polling off while a card** (`setDiscoveryTechnology`, Android 15) removes the stalls. As first written
  it cut the link before the last answer went out (turning polling back on at once); with the fix (wait for the
  link to end before changing NFC settings), 10 taps of 10 confirmed on both phones, with no stall (longest call
  48 ms) and no lost answer. Without it, in the same session: 3 of 4, with 1.0–1.3 s stalls in 3.
- **The card confirms one step before the reader**, so a link lost at that moment leaves the reader unconfirmed:
  one phone stopped, the other still ringing. Seen five times in one round. The fix, the card answering the same
  reader again for 10 s after it confirms, recovered it in a later round: the reader came back 4 s later and
  confirmed.
- **A reader's link still drops sometimes before the card has heard anything** (about 190 ms in): the card can't
  know a reader is connecting, so it switches to reader mode itself. It costs a retry, about a second.

- **The first real pairing (S21 sending, OnePlus getting, 2026-12-15) took three touches in about 3 s.** The first
  (S21 reading) was lost while the OnePlus was still starting its card service; the second (OnePlus reading) was
  lost after SELECT; the third went through in about 120 ms: SELECT, hello, one GET (the alarm was 21 bytes, shuffle
  off), finish, about 315 bytes both ways. Both phones saved the pair. Then the OnePlus showed "no app for this
  tag": once paired it turned foreground dispatch off, and its own polling read the S21, still touching. Fixed:
  dispatch stays on while a tap screen is in front.

## Decisions

### Pairing and copying the alarm (one tap)

- **Pairing is a tap.** "Send my alarm" on one phone, "Get an alarm" on the other, both unlocked, then touch them.
  Explicit roles, because copying replaces the receiving phone's alarm; the receiving phone asks first.
- **The same tap pairs the phones.** Each makes an EC key pair; they swap public keys and each derives the same
  secret (ECDH, built into Android at every version the app supports). That secret is the pair's key: every later
  tap proves itself with it. Only a phone you've physically touched can ever stop your alarm.
- **What's copied:** the alarm's time and days, the wake-up video, shuffle and its list, snooze length, and the
  walk-to-stop settings. Kept per phone: volume, raise-volume, vibrate, quality, Wi-Fi only, save videos. A few KB
  at most, sent as several messages (one holds about 250 bytes); it should still take well under a second.
- **Videos aren't sent over NFC** (tens of MB). The receiving phone downloads each by ID, under its own Wi-Fi-only
  setting, and shows the download. Not downloaded by ring time: the usual fallbacks (stream, then the tone).
- **The shuffle list is sent as the videos in it** (the sender's pool: saved and not excluded), since the two
  phones' video lists differ. The receiving phone adds and starts downloading the ones it hasn't got, and sets its
  `shuffleExcluded` to every video it has that isn't in the list; those stay saved, just out of the shuffle. No hook
  on finished downloads is needed: the pool is "saved and not excluded", so each sent video joins the shuffle the
  moment it's saved, as an added video does today. The set is written whole, not through `setInShuffle` (whose
  "can't take out the last one" rule would refuse while the downloads are pending); until the first one finishes,
  the pool may be empty and the ring falls back to the wake-up video, which is copied too.
- **If syncing the settings by tap proves finicky** (too slow, or too many messages lost), move the copy to
  Bluetooth and keep the tap for pairing and stopping.

### The ring screen

- **Unlocked: alternate**, reader mode on and off at random 100–300 ms.
- **Locked: card only.** It can't read anyway. The screen shows "Tap phones: unlock one first" with a button that
  opens the real unlock prompt (`requestDismissKeyguard`): looking unlocked isn't enough.
- **NFC calls off the main thread**, so a stall doesn't freeze the ring screen.
- **Polling off while a card, on Android 15+** (`setDiscoveryTechnology`), turned back on only after the link ends.
  Older phones can't, and keep the occasional stall.
- **The card answers only while it should:** while ringing, or in the repeat window after a tap. Otherwise
  "not armed". The card service is always registered, since Android starts it whenever a reader asks.

### Stopping and snoozing

- **A confirmed tap stops both phones**, even with walk-to-stop steps left. A setting can require the steps too.
- **Snooze takes a tap as well.** The ring screen's Snooze button chooses what the next tap does; the tap carries
  it ("stop" or "snooze") to the other phone, and both snooze for the shared snooze length, so they ring again
  together. If the two phones chose differently, **snooze wins**: it's chosen on purpose, stop is just what a tap
  does otherwise (`Action.resolve`).
- **A phone that isn't ringing can stop the other** with a tap, from the main screen too: for when one person is
  already up. It must be unlocked (to read) and paired.
- **The main screen uses NFC only while the partner is seen ringing** (over Bluetooth), and then says so: "Your
  partner's alarm is ringing: tap phones to stop it". Not all the time: while an app has reader mode on, the phone
  can't pay by tap (Google Wallet can't answer as a card), so the app being open would quietly break that.
- **After confirming, the card keeps answering the same phone for 10 s, and keeps its screen on**, so a reader
  that missed the last answer can finish (an Android 13 card stops answering when its screen goes off).
- **Where it goes:** `Ringing.stopAllowed`. The tap is the second way to stop, so this is when the `StopCondition`
  interface that docs/decisions.md waits for gets made.

### When only one phone rings

The other may have a dead battery, be in another building, or its alarm may not have gone off. A tap can't
happen, so the ring needs a way out.

- **The phones tell each other they're ringing over Bluetooth LE**, without being asked. A ringing phone
  advertises a short token made from the pair's key and the minute (step 8: so others can't follow or fake it),
  and scans for its partner's.
- **Partner not seen: the normal stop, at once** (walk-to-stop steps, or the Stop button). A ring starts this way,
  since Bluetooth takes a second or two to see the partner; walking the steps takes far longer, so that's no
  loophole. The phones are expected to be in range of each other (decided 2026-12-15); in a big house, or separate
  cabins, they won't see each other and this always falls back. Fine for now.
- **Partner seen ringing: the tap is needed** (or the steps too, per the setting above), from then on.
- **Partner lost:** unseen for about 10 s, not one missed advert (they do go missing), and the ring falls back to
  the normal stop again; so the rule doesn't flip back and forth mid-ring.

### Keeping the two alarms the same

- **Editing a paired alarm marks it "Not synced: tap phones to update"** on that phone. With no network, the other
  phone only learns of a change on the next tap. A web backend (later) will push changes to every phone in the
  group, more than two.
- **Each tap compares the two alarms** (a hash of the shared settings), so a phone also learns when the *other*
  side changed.
- **Shuffle picks the same video on both phones.** Today `VideoRules.pickVideo` picks at random from the videos saved
  on that phone, avoiding its own `lastPlayed`: two phones would differ. Paired, the pick is a function of what
  both share: the shared shuffle list as sent (in its own order), and a seed made from the pair's key and the
  ring's due time. "Not the last one again" uses the previous ring's pick, worked out the same way, not
  `lastPlayed`. The pick is made from the shared list, not from what this phone has saved: a phone whose download
  of the picked video hasn't finished falls back as usual (stream, then the tone) rather than picking another,
  which would split the two phones for the whole morning. Once both have every video, they always match.

### Storage, backup and versions

- **The pair (the other phone's name, the key, the last synced hash) lives in device-protected storage**, because
  an alarm rings before the first unlock after a reboot. In its own file, not the settings DataStore.
- **The key is a plain file, not in the Android Keystore, for now**, behind a small interface so it can move. The
  Keystore would keep the key from being read out even with root or `run-as`; the cost is a test stand-in
  (Robolectric has no Keystore), care that its key isn't tied to the lock screen (or it's unusable before the
  first unlock, and wiped when the PIN changes), and vendor bugs. Not worth it while the most a stolen key does is
  stop an alarm, next to the paired phone. Other apps can't read the file, and it's never backed up. Move it to the
  Keystore if the key comes to sign in to the web backend.
- **Never backed up**: the backup rules name only the settings and the video list, so a restored or new phone
  pairs again.
- **Before the first unlock** both phones are locked, so no tap can work; the "partner not seen" fallback, or the
  normal stop after the wait, covers it.
- **Every exchange starts with a protocol version**, so phones on different app versions see that they don't match
  and say so, instead of failing oddly.
- **Phones without NFC or card emulation** don't show the feature. A QR code fallback (one phone shows it, the other
  scans) is the likely answer; not built yet.

### Log and tests

- **The alarm log gets a line for each tap**: the result, its role, how long it took, and the other phone's ring ID
  next to this one's (the ring ID was made for matching rings across phones).
- **The protocol is tested in plain JUnit** (it has no Android in it): pairing, the messages and their splitting,
  the proofs, the repeat window, versions. `TapBench` joins a reader to a card in memory and can lose or change
  any answer. The NFC and Bluetooth parts can't be tested on one device; they get a two-phone checklist like
  [phone-checklist.md](phone-checklist.md).
- **Manifest components get their final names on day one** (the card service, any receiver), in their final package:
  renaming one later breaks installs already out there.

## Steps

1. ~~**The protocol, alone**~~ (done): `com.ytalarm.pair` (`TapProtocol` describes the messages; `TapCard`,
   `TapReader`), tests in `PairingTest`, `TapTest`, `TapMessagesTest`. What it settled:
   - Both phones are armed the same way (`Armed`: Send, Receive or Tap) and either can end up reader or card.
   - SELECT answers [version, mode], and a reader that stops there sends ABORT [version, mode], so both screens
     can say why. Those two messages must never change.
   - The AID is F0 + "YTALARMP", not the test app's, so both can be installed at once.
   - The pairing key pair lives as long as the "Send"/"Get" screen, so a retry after a lost link derives the same
     key, and the card's repeat window recognizes the reader by its public key.
   - The pair key is HKDF over the ECDH secret and both hello messages; each proof covers the alarm as sent.
   - The alarm (opaque bytes here; its encoding is step 3) is at most 16 KB, in 240-byte parts.
2. ~~**The NFC layer**~~ (done): `Taps` (a singleton: what the phone is armed for, the card, the outcomes, the
   on/off loop), `TapCardService`, `NfcRadio` (every NFC call, in `NfcModule` so tests can swap it); tests in
   `TapsTest`, `TapCardServiceTest`. What it settled:
   - A screen that wants taps calls `taps.attach(this)` in onCreate; the loop runs while it's resumed and the phone
     is armed. The card answers whether or not a screen is up.
   - The lock state is read again on screen on/off and unlock broadcasts while a screen is attached, and exposed
     as `Taps.locked` for the ring screen's "unlock one first".
   - Foreground dispatch stays on while armed, as in the test app, so a read by Android's own polling comes to the
     app (and is ignored) instead of opening another app over the ring screen.
   - A card exchange counts as under way until the link ends, or 1.5 s after its last command. Stopping waits
     (up to 3 s) for a read or a card exchange to end before touching NFC.
   - `TapCardService` is direct-boot aware: a phone before its first unlock can still answer.
   - Checked on the OnePlus: Android lists it as the default for its AID, next to the test app's.
3. ~~**Pair and copy**~~ (done): `SharedAlarm` (what's copied, and its encoding), `AlarmCopy` (this phone's, to send;
   another's, to take), `PairStore` / `FilePairStore`, and the Two phones screen (`ui.pair`), from a Settings row
   that phones without NFC don't show. Tests in `SharedAlarmTest`, `AlarmCopyTest`, `PairStoreTest`,
   `PairScreenTest` (which pairs for real: a `TapReader` reads the screen's card). What it settled:
   - The alarm's on/off is copied too, and each video's start time (`t=`). The shuffle list is sent only with
     shuffle on; when the sender's is off, the receiver's exclusions stay as they were.
   - The receiver saves the shared settings in one write (`AlarmSettingsRepository.saveShared`), then has
     `AlarmScheduler` turn the alarm on or off.
   - The pair is `pair/phone.json` in device-protected storage. The backup rules include only the settings and the
     video list, so it's never backed up and nothing has to drop it on a restore.
   - One pair at a time: pairing again replaces it (the "Get an alarm" question says so). The phone's name is the
     one set in its settings, else its model.
   - A pairing that went through counts even if Cancel came during it: the other phone has paired too.
   - Checked on the OnePlus alone: the screen, and reader mode switching every 200–300 ms while armed, stopping on
     Cancel. Then between the S21 and the OnePlus: paired on the third touch (see What the tests found).
4. ~~**Same shuffle on both phones**~~ (done): `SharedShuffle` (the pick), `PairedShuffle` (from the pairing, for a
   ring), `startRing`'s `paired`; tests in `SharedShuffleTest`, `PairedShuffleTest`. What it settled, in place of
   "a seed from the key and the due time, avoiding the previous ring's pick":
   - Rings are numbered: the nth ringing day (of the synced days) since a fixed Monday. They go in rounds of one
     ring per video, each round the list in an order shuffled from the key and the round, so every video plays
     once a round; where two rounds meet, the new round's first two swap if its first was the old round's last.
     That makes "never twice in a row" exact with no look back, so a phone that missed a ring still agrees. Two
     videos simply alternate.
   - The shuffle is the app's own (HMAC-driven Fisher-Yates), not the standard library's, so an update to that
     can't change the order on one phone only.
   - The pairing now keeps the synced alarm (`Pairing.synced`: what was sent, or got) on both phones; the list and
     days come from it, not from each phone's settings. A pairing saved by step 3's builds has none and picks as
     an unpaired phone does until paired again.
   - The date is the ring's due date, which `AlarmReceiver` now passes to `AlarmService`; a ring with none (a
     restart of the service) uses today's.
   - The paired pick is played only with this phone's shuffle on, and even when it isn't saved here (it streams);
     a snooze replays its own video, and a resumed ring keeps its own, as before.
5. ~~**Stop by tap**~~ (done): `StopCondition` (`WalkToStop` and `TapStop`, a Hilt set), `TapStop` (arms the phone
   while it rings), the "Tapping phones needs walking too" setting (`walkToTap`), the ring screen's tap line and
   "Stopped" state; tests in `TapStopTest`. What it settled:
   - STOP works once any way to stop is met (`Ringing.stopAllowed`). Until step 8 the steps always are one, so the
     tap is a second way, not yet a needed one.
   - A ring is armed from when it's ready (paired, the phone has NFC) until it ends, so the card answers whether or
     not the ring screen is up; the ring screen attaches `Taps` to read.
   - With "Tapping phones needs walking too" on, a tap waits for the steps, then stops the ring by itself (the
     screen says so). The setting is copied with walk to stop: `SharedAlarm` flag 5, so `TapProtocol.VERSION` is 2.
   - Stopped by a tap, the ring screen stays up for the 10 s window, silent, saying so, with Close; that's what
     keeps the screen on. The log's STOPPED line says `how: tap`.
   - The alarm hash a tap sends is empty until step 9.
   - Locked, the screen says to unlock one of the phones, with an Unlock button (`requestDismissKeyguard`).
6. ~~**Snooze by tap**~~ (done): `TapStop.choose` and `due`, `Ringing.snooze(byTap)`; tests in `TapStopTest`. What it
   settled:
   - Paired and armed, the first press of Snooze only chooses snooze for the tap ("Touch the phones together to
     snooze both"); the button then reads "Just this phone" and snoozes this one alone, for when the other phone
     isn't there. Step 8 decides whether that stays once the partner is seen ringing.
   - Choosing goes through the Snooze button, so "Snooze needs walking too" still holds it back. The tap itself, as
     for stop, waits for the steps only with "Tapping phones needs walking too".
   - Each phone snoozes for its own snooze length, which is the shared one while synced.
   - A snooze tap gets the same 10 s window and screen ("Snoozed by touching the phones"); the log says
     `how: tap snooze`. A snooze tap never makes STOP work.
7. ~~**Stop from the main screen**~~ (done): `PartnerStop` and `PartnerStopViewModel` (`ui.main`); the main screen
   attaches `Taps`; tests in `PartnerStopTest`. What it settled:
   - Until step 8 the phone can't know its partner rings, so a paired phone's main screen has a "Stop Galaxy's
     alarm" button. It arms the phone for a minute at most (tap-to-pay stays out of the way the rest of the time),
     with Cancel, and keeps the screen on while armed and for the 10 s window after the tap.
   - It arms as a tap with no ring ID. The ringing phone does what the tap says (stop, or snooze if it chose that),
     and this one says which: "Stopped Galaxy's alarm." / "Snoozed …".
   - A tap between two phones neither of which rings (both on this button) does nothing: each sees the other's ring
     ID is empty and says "Galaxy isn't ringing.", still armed.
   - The screen disarms only what it armed itself, so a ring that starts meanwhile keeps its arming.
8. ~~**Bluetooth LE: "my partner is ringing"**~~ (done): `RingBeacon` (and `BleRadio`, in `BleModule` so tests can
   swap it), `RingToken`, `NormalStop`, `TapStop.needed`; the Two phones screen asks for "Nearby devices"; tests in
   `RingTokenTest`, `TapStopTest`, `PartnerStopTest`. What it settled:
   - The token isn't made from the ring's due time: a snooze's due time differs by milliseconds between the phones.
     It's a random nonce for the ring plus an HMAC (pair key) over the nonce and the wall clock's minute; the
     partner accepts the minute before and after, the phone knows its own by the nonce, and it's advertised again
     each minute. 15 bytes of manufacturer data under 0xFFFF (Bluetooth's ID for tests and internal use), scanned
     for with a filter so the scan carries on with the screen off.
   - Android 12+ only ("Nearby devices", `BLUETOOTH_SCAN` with `neverForLocation`, and `BLUETOOTH_ADVERTISE`).
     Android 10–11 would need the location permission to scan; they go without, as if the partner were never
     seen. No `connectedDevice` foreground-service type: `AlarmService` already runs in the foreground, and scanning
     and advertising need no type of their own.
   - A ring starts beaconing once it's ready, paired, from `TapStop`. Heard: only a tap stops it (`NormalStop` is
     the steps unless `TapStop.needed`), STOP reads "Touch the phones", and Snooze still chooses snooze for the tap
     but "Just this phone" and the notification's Snooze are off (`Ringing.snoozeAloneAllowed`). Unheard for 10 s:
     back to the normal stop.
   - A phone whose NFC is off doesn't need the tap even when the partner is heard: it couldn't be tapped.
   - The main screen listens while in front and, while the partner is heard, arms by itself with no time limit
     ("Galaxy's alarm is ringing…"); it disarms 10 s after it last heard it. The button stays, for a partner it
     can't hear.
9. ~~**"Not synced: tap phones to update"**~~ (done): `PairSync` (`SyncStatus`), `SharedAlarm.syncHash` and `of`,
   `PairStore.saveTheirHash`, `syncText` on the main screen (under "Stop Galaxy's alarm") and the Two phones screen;
   tests in `PairSyncTest`, `PairStoreTest`, `TapStopTest`, `PartnerStopTest`, `PairScreenTest`. What it settled:
   - Nothing is marked when the alarm is edited: "not synced" is worked out each time, from this phone's settings
     hashed against the synced alarm's hash, and the other phone's hash from its last tap (kept in `phone.json`).
     Both changed the same way counts as synced.
   - The hash leaves out the shuffle list and the videos' start times: a phone that got an alarm adds the shuffle's
     videos to its pool one by one as they save, and paired rings pick from the synced list anyway. It's made from
     the settings alone, so it works before the first unlock. 16 bytes of SHA-256.
   - Updating is pairing again (Send my alarm on one, Get an alarm on the other, then a touch), which replaces the
     synced alarm on both and forgets the hash heard. The screens say which way round.
10. **The log lines and the two-phone checklist.**

## Status

Steps 1 to 9 done; step 10 next. `experiments/nfc-test` holds the test app the findings came from; delete it when
this plan is done.

Not yet tried on the two phones (the S21 and the OnePlus):
- Step 3 paired once, on a build before the foreground-dispatch fix. Still untried: both phones on "Send my
  alarm" (should say to choose "Get an alarm" on one), pulling them apart mid-tap and touching again (the repeat
  window), and that the "no app for this tag" toast is gone.
- Step 5 isn't on the phones yet: a ring on both, touched (each as reader and as card), touched again after
  pulling apart early (the repeat window), locked (one unlocked), and with "Tapping phones needs walking too".
- Step 6 isn't on the phones yet: Snooze on one then a touch, read by either phone (both snooze, and ring again together),
  and "Just this phone".
- Step 7 isn't on the phones yet: "Stop Galaxy's alarm" on the one not ringing (each as reader and as card), the
  other phone not ringing, and that Google Wallet still pays once it has given up or been cancelled.
- Step 8 isn't on the phones yet: "Nearby devices" asked for on both; both ringing, each hearing the other
  (`neverForLocation` filters out some beacons: check ours gets through), STOP off until the tap; one phone turned off
  mid-ring (STOP back after about 10 s); the screen off; the main screen arming by itself.
- Step 9 isn't on the phones yet: change the alarm on one (its main screen says "Not synced"), tap to stop a ring
  (the other's says its partner changed), then Send/Get to update (both synced again).
- Step 4 isn't on the phones yet. Their pairing is from step 3's build and has no synced alarm, so they must pair
  again before shuffle picks the same on both.
