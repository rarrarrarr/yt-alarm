# Plan: saved videos, shuffle and a signature-checked yt-dlp

Status: agreed 2026-12-05. Phases are built in order; each one is tested before the next starts.
Mockups: https://claude.ai/artifact/RQYxpr9tbCuFvWDWSiWXtS

## Decisions

- **Downloader:** [youtubedl-android](https://github.com/yausername/youtubedl-android)
  (`io.github.junkfood02.youtubedl-android:library`), its `library` module only. No `ffmpeg` module (about 35 MB per
  ABI) and no `aria2c`: yt-dlp downloads the video and audio as two files and ExoPlayer plays them together.
  The larger APK is fine.
- **Videos stay until the user deletes them.** Several can be saved; one is the wake-up video, or **Shuffle** picks a
  different saved one each morning.
- **Picker:** **Change** on the main screen's video card opens it.
- **Updating yt-dlp:** after a failed download, and weekly. Stable first, nightly as the fallback. Every update is
  checked against yt-dlp's signing key, built into the app.
- **Settings** shows the yt-dlp version and when it last updated.

Facts these rely on (checked 2026-12-05):

- yt-dlp's stable (`yt-dlp/yt-dlp`) and nightly (`yt-dlp/yt-dlp-nightly-builds`) releases both publish `yt-dlp`,
  `SHA2-256SUMS` and `SHA2-256SUMS.sig`. The signatures verify with `public.key` from the yt-dlp repo: RSA, SHA-512,
  fingerprint `AC0CBBE6848D6A873464AF4E57CF65933B5A7581`, no expiry date.
- youtubedl-android 0.18.1 bundles Python 3.12.11 (bumped 2025-09-27), OpenSSL 3 and QuickJS. yt-dlp requires
  Python 3.11 or later, so 3.12 should keep working with yt-dlp updates until about late 2028 (3.12's end of life is
  October 2028).
- The library's own updater (`YoutubeDLUpdater.kt`) checks no checksum or signature. It installs into
  `noBackupFilesDir/youtubedl-android/yt-dlp/yt-dlp`, and the library only installs its bundled yt-dlp there when no
  copy exists yet.

## Phase 1: play a saved file instead of the WebView

**Built 2026-12-05** (`VideoFiles.kt`, `VideoPlayer.kt`, `AlarmService`, `RingActivity`; tests in `SavedVideoTest`).
Checked on the emulator with a yt-dlp download of the default video copied into
`/data/user_de/0/com.ytalarm/files/videos/2N0ShfOOEq4/`: it plays in airplane mode, its sound plays as an alarm
and carries on after Home with no tone, STOP ends it, and `scripts/reboot-test.sh --pin` reports "The saved video
is playing" before the first unlock. Found along the way: ExoPlayer reports a slow `release()` as an error, which
started the tone after STOP with no service left to stop it; `check()` now does nothing once stopped
(`SavedVideoTest.errorWhileStoppingDoesNotStartTheTone`). Not yet tried on the phone. If a player error happens
while ringing, the tone plays; it doesn't switch to the WebView mid-alarm.

Prove playback before any downloading exists, with a test MP4 and M4A copied onto the phone by hand
(`adb push`, then copied into place).

- **New dependencies:** `androidx.media3:media3-exoplayer` and `media3-ui`.
- **The player moves into `AlarmService`** (new `VideoPlayer.kt`): ExoPlayer plays the two files together, looping,
  with alarm audio settings (`USAGE_ALARM`). As an alarm sound it plays at the alarm volume the service already
  raises, through the speaker even with headphones in, and when Do Not Disturb lets alarms through.
- **`RingActivity`** only attaches a `PlayerView` to the service's player. Leaving the ring screen hides the picture;
  the sound keeps playing, so the tone no longer has to take over.
- **Where the video comes from:**
  1. The saved file, if it exists and opens.
  2. Otherwise, today's WebView player (only once the phone has been unlocked since the restart, and only online).
  3. Otherwise, the tone.
- **The watchdog (`Rules.toneNeeded`) stays.** The player's events supply the position and failures. For the saved
  file, the "silenced" check shrinks to: the alarm volume is 0, or Do Not Disturb blocks alarms. The WebView path
  keeps today's checks.
- **Before the first unlock:** the files are in device-protected storage, so the video plays then too. The
  `isUserUnlocked` guard applies only to the WebView path.
- **File layout** (the same one Phase 2 uses): `videos/<id>/video.mp4` and `videos/<id>/audio.m4a` under the
  device-protected `filesDir`.

### Trying a saved video on the emulator (until Phase 3 can download)

1. Get the files with yt-dlp on the computer, in a throwaway virtual environment
   (`python -m venv ytvenv && ytvenv/Scripts/python -m pip install yt-dlp`), then
   `yt-dlp -f "bv*[height<=720][vcodec^=avc1]" -o video.mp4 <link>` and `yt-dlp -f "ba[ext=m4a]" -o audio.m4a <link>`.
2. Copy them in (Git Bash: `export MSYS_NO_PATHCONV=1`, and give adb a `C:/...` path for the local files):
   `adb push video.mp4 audio.m4a /data/local/tmp/`, then
   `adb shell "run-as com.ytalarm sh -c 'mkdir -p /data/user_de/0/com.ytalarm/files/videos/<id> && cp /data/local/tmp/video.mp4 /data/local/tmp/audio.m4a /data/user_de/0/com.ytalarm/files/videos/<id>/'"`.
   `<id>` is the alarm's current video (the `video` value in `shared_prefs/alarm.xml` in the same folder).
3. `adb shell cmd connectivity airplane-mode enable`, wake and unlock (`input keyevent KEYCODE_WAKEUP`,
   `wm dismiss-keyguard`), tap **Test in 10 s**, and lock the screen.
4. Check: screenshots a few seconds apart show different frames; `dumpsys audio` shows the app's `AudioTrack` with
   `usage=USAGE_ALARM content=CONTENT_TYPE_MOVIE` started and no `MediaPlayer` (the tone); after STOP, no app track
   is active in `dumpsys media.audio_flinger`. `uiautomator dump` fails while the video plays, so tap STOP by
   position (its centre was 810,2237 on the 1080×2400 emulator).
5. Turn airplane mode off afterwards. The device tests cover the streaming path: move `videos` aside (`mv` with
   `run-as`) while they run.

## Phase 2: the video list and shuffle (no downloading yet)

**Built 2026-12-05** (`VideoLibrary.kt`; `Rules.pickVideo`, `canDelete`, `canLeaveShuffle`; `AlarmScheduler.startRing`,
`deleteVideo`, `setInShuffle`; tests in `VideoRulesTest` and `VideoLibraryTest`). The list is `videos/library.json`.
The files on disk have the last word: a folder with a `video.mp4` counts as saved even without an entry (so hand-copied
files still work, and a crash between moving a download into place and recording it loses nothing), and a saved entry
whose file has gone goes back to saving. The ring's video is chosen once, in `AlarmService.begin` (`startRing`), and
recorded as `last_played`; the ring screen streams that one when nothing is saved. Snooze stores it as `snooze_video`,
which becomes `replay_video` when the snooze rings; cancelling the snooze clears both. Nothing saved to pick (or the
wake-up video not saved yet, with shuffle off) streams `wake_video`. Deleting the wake-up video with shuffle on makes
the first saved video the wake-up video; the last entry in the list can never be deleted. Checked on the emulator: an
update from the Phase 1 build moved `video` over, found the hand-copied files as saved, and rang them in airplane mode;
Snooze stored the video. Shuffle and delete have no screens until Phase 5, so they're covered by tests only.

- **`VideoLibrary.kt`:** a JSON file in device-protected storage, one entry per video: id, title, channel, length;
  where the video, audio and thumbnail files are and their total size; when it was saved and at what quality; its
  state (saving, saved, failed) and the error message.
- **Files:** `videos/<id>/video.mp4`, `audio.m4a` and `thumb.jpg` under the device-protected `filesDir`.
- **New settings:** `wake_video` (the chosen video), `shuffle`, `shuffle_excluded` (the videos unchecked; storing
  exclusions means new videos join the shuffle automatically), `last_played` (so shuffle doesn't repeat yesterday's).
- **Picking, in `Rules`:** `pickVideo(saved, selected, shuffle, excluded, lastPlayed, random)`. It chooses from saved
  videos only. With shuffle on it never picks the same video twice in a row unless only one is in the shuffle.
  Snooze saves the video that's ringing, so it replays the same one.
- **Delete rules, in `Rules`:** with shuffle off, the wake-up video can't be deleted. With shuffle on, any video can,
  as long as one stays in the shuffle.
- **Moving over:** the current `video` setting becomes the first entry in the list, queued for download.

## Phase 3: downloading

**Built 2026-12-05** (`Downloader.kt`, `Downloads.kt` with `DownloadWorker`, `App.kt`; tests in `DownloadsTest`).
Differences from the plan below: the library doesn't start up in `App`. `YoutubeDL.init` unpacks Python into normal
storage, which is locked when the process starts before the first unlock to ring an alarm, so it starts on the first
download instead. `App` only gives WorkManager on-demand startup (its automatic start is turned off in the manifest),
for the same reason, and nothing queues work while the phone is locked. `jniLibs.useLegacyPackaging` stands in for
`extractNativeLibs`. New settings with no screen yet: `quality` (720) and `wifi_only` (on). A video is queued when
it's added (the link field), when the main screen opens, and after an app update or a reboot (BootReceiver); a failed
one waits for **Try again**, a temporary line on the main screen until Phase 5's card. The video-format choice falls back
to any MP4, then any stream, at the height cap, when there's no H.264. The thumbnail is YouTube's fixed
`hqdefault.jpg`, not yt-dlp's choice, which is often WebP; without it the video still counts as saved. The updater is a
`YtDlpUpdates` interface that installs nothing until Phase 4, so a failure goes straight to failed.

Checked on the emulator: the bundled yt-dlp (2025.11.12) failed with "HTTP Error 403: Forbidden", shown with Try again.
After copying in yt-dlp 2026.12.06 by hand (its `SHA2-256SUMS.sig` checked with gpg against the pinned key first), Try
again saved the default video (title, channel, length, a 30 MB video, 3 MB audio and the thumbnail), and it rang from
that file in airplane mode. So Phase 4 matters before any of this is useful on the phone. The debug APK is 52 MB.

- **New dependencies:** youtubedl-android `library` and `androidx.work`.
- **Build settings:** `abiFilters "arm64-v8a", "x86_64"` (the phone, plus the emulator);
  `android:extractNativeLibs="true"`, which the library requires; the library starts up in a new `Application` class.
- **`DownloadWorker`:** one WorkManager job per video id, run as a foreground job (`dataSync`). It needs an unmetered
  network when **Wi-Fi only** is on, any network otherwise. It downloads into a temporary folder and then moves the
  files into place, so a half-finished download never looks saved. Steps: title, channel and length; the video
  stream capped at the chosen quality; the audio stream; the thumbnail. Format sketch: `bv*[height<=720][vcodec^=avc1]`
  for video, `ba[ext=m4a]` for audio.
- **If it fails:** update to the latest stable yt-dlp (Phase 4) and retry; if it fails again, update to nightly and
  retry; if it still fails, mark the video failed with the error, shown on the main screen's card.
- **Permission:** `FOREGROUND_SERVICE_DATA_SYNC`.
- **Code layout:** downloading goes behind a `Downloader` interface, so tests can fake it.

## Phase 4: signature-checked yt-dlp updates (our own code, not the library's updater)

**Built 2026-12-06** (`YtDlpUpdater.kt` with `YtDlpSignature` and `YtDlpCheckWorker`; `Rules.ytDlpVersion`,
`isNewerYtDlp`, `checksumOf`; tests in `YtDlpCheckTest`, with yt-dlp 2026.12.06's real `SHA2-256SUMS` and `.sig` in
`app/src/test/resources/ytdlp/`, and `YtDlpUpdaterTest` against a fake GitHub). Additions to the plan below:

- **The version inside must match the release name.** The signature covers the checksum file, not the release's name,
  so a tampered API response could pass an older signed release off as newer. After the checksum, the updater reads
  `__version__` from `yt_dlp/version.py` inside the download and requires it to equal the release name (stable and
  nightly both do, checked 2026-12-06). Android's `ZipFile` can't open yt-dlp (a zip after a `#!` line; the JVM's can),
  so it skips that line and reads the entries with `ZipInputStream`. The emulator found this; Robolectric uses the
  JVM's zip code and can't.
- The signature must be the only one in the file, a binary-document signature, by an unrevoked key.
- The status (version, channel, updated, checked, problem) is in its own `ytdlp` preferences in normal storage, next to
  the library's folder. Settings shows it, for now as a line at the bottom until Phase 5's Offline video section.
- The weekly job runs daily and checks GitHub only if the last check is 7 days old, so an app update rescheduling it
  doesn't push the check back. It's scheduled whenever downloads are queued (the main screen, after a reboot or update).
- The build leaves Bouncy Castle's duplicate `META-INF/LICENSE.md` out of the APK.

Checked on the emulator: with the bundled 2025.11.12 the download got HTTP 403; the updater installed stable
2026.12.06 (its signature checked on the device), the retry saved the video, and Settings showed "yt-dlp 2026.12.06
(stable), Updated 6 Dec 2026". The weekly job itself hasn't been seen running.

`YtDlpUpdater.kt`, for one channel (stable or nightly):

1. Ask the GitHub API for the channel's latest release and its download links (`yt-dlp/yt-dlp` for stable,
   `yt-dlp/yt-dlp-nightly-builds` for nightly).
2. **Never go backwards:** compare release names as dates (`YYYY.MM.DD[.N]`) and only install one newer than what's
   installed. That also stops a replayed older signed release, and means that once nightly is installed, stable only
   replaces it when stable is newer.
3. Download `SHA2-256SUMS` and `SHA2-256SUMS.sig`. Check the signature with Bouncy Castle's OpenPGP library
   (`org.bouncycastle:bcpg-jdk18on`) against yt-dlp's public key, built in as `res/raw/ytdlp_signing_key.asc`, and
   require the signing key's fingerprint to be exactly `AC0CBBE6848D6A873464AF4E57CF65933B5A7581`.
4. Download `yt-dlp` to a temporary file and check its SHA-256 against the `yt-dlp` line in the checksum file.
5. Write it into the library's folder through a temporary file and a rename, so it's never half-written. Record the
   version, channel and check time in our own settings.

- **If any step fails:** install nothing, keep the current yt-dlp, and show the reason in Settings (for example
  "Update couldn't be verified").
- **When:** after a failed download (Phase 3), and weekly: a periodic WorkManager job with a network requirement,
  skipped if it checked within the last 7 days.
- **App updates:** when a new APK bundles a newer yt-dlp than the installed copy, delete the installed copy at
  startup so the library reinstalls the bundled one. The bundled version is a build constant.
- **Library coupling:** writing into the library's folder depends on its internals. Pin the library version, and
  test the swap again with each library upgrade.
- **Known limitation:** if yt-dlp changes its signing key, updates stop until an app update ships the new key. The
  Settings line says so.

## Phase 5: screens (as in the mockups)

**Built 2026-12-06** (`VideoCard.kt`, `VideoPicker.kt`, `OfflineSettings.kt`, shared pieces in `VideoViews.kt`, since renamed `Ui.kt`;
`Rules.duration` and `Rules.size`; the main screen's link field and the Phase 3 status line are gone). The look follows
the mockups for these parts only (dark card and sheet, salmon accent); the rest of the app was restyled afterwards (see
Theme below). Choices the mockups left open:

- **Save videos off:** the alarm streams the wake-up video and ignores shuffle (`startRing`, `AlarmService`), nothing
  downloads (`Downloads.queueAll`), and downloads in progress stop (`Downloads.cancelAll`, by a `download` tag on the
  jobs). The picker hides the Shuffle switch and lets any video be picked; Settings hides quality, Wi-Fi only and the
  list. Files stay.
- **Adding with shuffle on** puts the video in the list without making it the wake-up video, as the mockup's help text
  says; with shuffle off it becomes the wake-up video at once and streams until saved.
- **Card with shuffle on** shows the state of all the videos in the shuffle: any failed (with Try again for all of them),
  else the first one saving, else "All N saved for offline · size".
- **Failed videos** get Try again on the card (the wake-up video, or those in the shuffle) and on their row in Settings.
- **Wi-Fi only changed:** videos waiting to save are queued again with the new rule (one downloading starts over).
- **Delete** asks first. The picker's footer points to Settings for it, as in the mockup.
- Marks are text characters (✓, ↓, !, ⇄), not the mockups' SVG icons.

Checked on the emulator: the card (saved; shuffle), the picker (adding "Me at the zoo" by link: its title, progress and
thumbnail appeared; the radio buttons; Shuffle's checkboxes, refusing to uncheck the last one), Settings (quality,
switches, list, delete with its confirmation, no delete button on the last one in the shuffle, "Save videos" off hiding
the rest). The device tests weren't rerun.

- **Main screen:** the link field goes away. The wake-up video card shows the video or "Shuffle", and the download
  state: saved, saving with a percentage, or failed with **Try again**. **Change** opens the picker.
- **Picker:** a bottom-anchored `Dialog` with its own layout (at the time the app used plain framework views, no
  Material library; it's now Material 3's bottom sheet, see Theme below): a paste-a-link field with **Add**; the **Shuffle** switch; the list, radio buttons with shuffle off and
  checkboxes with it on. Videos still downloading appear but can't be picked.
- **Settings, Offline video section:** Save videos on the phone; Quality (360p, 720p, 1080p; new downloads only);
  Wi-Fi only; Saved videos, each row with a delete button following the delete rules; the yt-dlp version line.
- **"Save videos" off:** the alarm streams the video as today. Hide the saved list rather than delete the files.
- **Theme:** restyling the whole app to the mockups' look can be its own step afterwards. **Done 2026-12-06:** an app
  theme (`res/values/themes.xml`: background, accent for switches and dialogs, the time picker's colours), the mockups'
  SVG icons as vector drawables in place of the text marks, title bars, the main screen's large time that opens a time
  picker dialog (with "Not set yet" while it differs from the alarm that's on), Settings' rows with number dialogs, and
  the ring screen's buttons (STOP and Snooze turn dark with dim words while walk to stop keeps them off). The picker's
  chosen row uses the accent container colour, not the thumbnails' grey. The full-screen scroll views have no focus
  highlight: opened without a touch first, they took focus and greyed the whole screen.
  **Then Material 3 (Material Components 1.14.0), same day:** the theme is `Theme.Material3.Dark.NoActionBar` with
  the mockups' colours as its colour scheme (tertiary mapped to the warm container too, or the time picker's AM/PM is
  M3's purple), not dynamic colour. M3's own widgets: `MaterialButton` (outlined ones keep the mockups' light words,
  not M3's accent), `MaterialSwitch`, segmented buttons for Quality, `MaterialTimePicker` (so the main screen and
  Settings are `AppCompatActivity`), `MaterialAlertDialogBuilder`, and a `BottomSheetDialog` with a drag handle for the
  picker, with its radio buttons and checkboxes. The ring screen too (`AppCompatActivity`, `AppTheme.Ring`: the same
  scheme, full screen on black): STOP is a filled `MaterialButton`, Snooze an outlined one on the card colour. While
  walk to stop keeps one off, its words stay readable instead of M3's 38% disabled text. Number pickers stay framework
  `NumberPicker`s: M3 has no number wheel.

## Phase 6: tests and docs

**Built 2026-12-06.** Most of the unit and Robolectric tests were written with each phase (see their notes). Added now:
`DownloadWorkerTest` (the worker through WorkManager's `TestWorkerBuilder`, new test dependency `work-testing`), and in
`SavedVideoTest` the source before the first unlock (a saved file plays; with nothing saved the ring screen gives up and
the tone plays) and "Save videos" off. 230 unit tests in all.

Device tests: `DeviceTest` turns "Save videos" off for the streaming tests (a saved copy would replace the WebView they
check) and puts it back. `SavedVideoDeviceTest` encodes its own 6-second colour clip with `MediaCodec` (no video file in
the repo, no ffmpeg needed), makes it the wake-up video, turns on airplane mode, rings, and checks the picture changes
(screenshots) and that the sound carries on after Home. It reads the player rather than the screen: UiAutomator can't
read the screen while a video plays. `RebootDeviceTest` reports whether a saved video should play
(`AlarmScheduler.savedVideoWillPlay`), and `reboot-test.sh --pin` fails if the tone plays instead. On the emulator all 13
device tests pass (the 2 reboot ones skip outside the script), and `reboot-test.sh --pin` passed with the saved video
playing before the first unlock.

The README covers saved videos, shuffle, the settings, the updater with its checks and GitHub requests, the APK size,
64-bit only, and no Google Play; "the video can't play before the first unlock" now applies to streamed videos only.

- **Plain unit tests:** `pickVideo` (no repeats, edge cases); delete rules; comparing release names; reading the
  checksum file; the signature check, with a real `SHA2-256SUMS` and `.sig` saved under test resources, plus a
  tampered copy and a file with the wrong checksum.
- **Robolectric:** reading and writing the video list and moving the old `video` setting over; `DownloadWorker` with a
  fake downloader (retries, stable then nightly, the failed state); `AlarmService` choosing the source (saved file,
  then WebView, then tone).
- **Device tests:** copy test files into the video list with the phone in airplane mode, ring, and check the video
  plays by its frames (not by `dumpsys` audio state). `reboot-test.sh --pin` should then expect the video, not the tone.
- **Manual only:** real YouTube downloads and real yt-dlp updates. YouTube blocks GitHub's and other datacenter IPs.
- **README:** saved videos, shuffle, the updater with its signature check and the GitHub requests it makes, the larger
  APK; drop "the video can't play before the first unlock".

## Size and risks

- **APK size:** about +20–25 MB with the two ABIs (Python is about 14 MB per ABI compressed, plus QuickJS, Bouncy
  Castle and Media3).
- **Python:** the bundled 3.12 should work with yt-dlp updates until about late 2028; after that it needs a library
  update.
- **Sideload only:** downloading from YouTube rules out Google Play.
