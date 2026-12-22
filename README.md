# YT Alarm

An Android alarm clock that wakes you with a YouTube video.

Set a time (tap the time to change it), pick the days it rings on (every day unless you turn some off), tap **Set alarm**, and choose a YouTube video: tap **Change** on the wake-up video card and paste a link. The app saves the video on the phone (see [Saved videos](#saved-videos)). When the alarm goes off, the video plays full screen with SNOOZE and STOP buttons. Snooze rings again after the snooze length (8 minutes unless you change it in Settings) and replays the same video. If the video isn't playing within 20 seconds (a saved file that won't play, or, while streaming, no internet or a blocked embed), the normal alarm tone plays instead.

Only STOP or Snooze ends the alarm, on the ring screen or on its notification. If you leave the ring screen any other way (Back, Home, the power button), a saved video's sound keeps playing; a streamed video pauses and the alarm tone plays until you come back to it or tap STOP.

**Walk to stop** (in Settings, off by default): STOP stays off until you've walked a number of steps (6 unless you change it, about 12 feet), so you have to get out of bed. Steps count with the screen off too. The phone's step sensor counts them if it has one and you allow "Physical activity"; otherwise they're counted from the phone's motion, which shaking it can fool. The notification has no Stop button then. Snooze still works unless you also turn on "Snooze needs walking too". If you turn on "Unlock without walking", STOP (and Snooze) work anyway after 10 minutes of ringing; it's off unless you choose it. Without it, if step counting fails, STOP stays off until you force-stop the app (Settings > Apps > YT Alarm > Force stop); Snooze still works unless it needs walking too. A phone with no sensor to count steps at all doesn't ask for any.

While it rings, media and alarm volume are raised to at least 80%, and put back when you stop it. It also vibrates, unless you turn off "Vibrate" in Settings.

The alarm rings whether the phone is locked or in use. If you fell asleep watching a video, that video pauses and the alarm takes over the screen.

## Saved videos

Videos are downloaded with [yt-dlp](https://github.com/yt-dlp/yt-dlp), run on the phone by [youtubedl-android](https://github.com/yausername/youtubedl-android), and play from the file:

- **No internet needed at ring time**, and no ads.
- **The sound plays as an alarm:** at the alarm volume (raised while ringing), through the speaker even with headphones in, and through Do Not Disturb when it lets alarms through.
- **It plays after a restart before you've unlocked the phone**, as after an overnight update. A streamed video can't play then (Android keeps WebView's files locked), so the alarm rings with the tone.

Until a video is saved, the alarm streams it. The card on the main screen shows whether it's saved, how far saving has got, or that it failed, with **Try again**.

You can save several videos. **Change** opens the list: paste a link and tap **Add**, then pick the wake-up video. With **Shuffle** on, the alarm picks a different saved video each time, never the one it played last (unless only one is in the shuffle). Uncheck videos to leave them out; newly saved ones join automatically, and one always has to stay in.

A link with a start time, such as YouTube's **Share › Start at** (`...&t=57s`), makes the alarm play that video from there, and loop back to there rather than to the beginning; the list shows "starts at 0:57". Pasting the same video again with another start time, or none, changes it.

**Settings > Offline video:**

- **Save videos on the phone:** turn it off and the alarm streams the wake-up video as before; downloads stop, shuffle is off, and saved files are kept.
- **Quality:** 360p, 720p (default) or 1080p, for videos saved from then on.
- **Download on Wi-Fi only** (on by default).
- **Saved videos**, with their size, and a delete button on each video that can go. With shuffle off the wake-up video can't be deleted; with it on, any can as long as one stays in the shuffle.

Downloads run in the background (they show a notification) and carry on after the app closes or the phone restarts.

### yt-dlp updates

The app bundles a recent stable yt-dlp, in place of the older one youtubedl-android comes with, so the first download works without an update. Which release is pinned, by version and SHA-256, in `app/ytdlp.properties`; the build downloads it from GitHub and fails if the checksum differs. To move it to the latest stable release, with the same checks the app makes (below):

```shell
bash scripts/update-bundled-ytdlp.sh
```

then run the release smoke test (Tests) and commit `app/ytdlp.properties`. An app update that bundles a newer yt-dlp replaces an older one on the phone.

YouTube changes often, and an old yt-dlp stops working ("HTTP Error 403"). So the app also updates yt-dlp itself: after a download fails (the stable release, then the nightly one), and once a week. Each check asks GitHub's API for the latest release of [yt-dlp/yt-dlp](https://github.com/yt-dlp/yt-dlp/releases) or [yt-dlp/yt-dlp-nightly-builds](https://github.com/yt-dlp/yt-dlp-nightly-builds/releases), and downloads that release's `yt-dlp`, `SHA2-256SUMS` and `SHA2-256SUMS.sig` from GitHub. It installs the update only if:

1. it's newer than the installed yt-dlp (never an older one);
2. `SHA2-256SUMS` is signed by yt-dlp's signing key, which is built into the app, with fingerprint `AC0CBBE6848D6A873464AF4E57CF65933B5A7581`;
3. the downloaded `yt-dlp` has the checksum that file lists;
4. the version inside the download is the release's name.

Otherwise it keeps the yt-dlp it has. Settings shows the yt-dlp version, when it was updated and last checked, and why an update wasn't installed. If yt-dlp ever changes its signing key, updates stop until an app update brings the new key.

The app is larger for it: yt-dlp runs on a copy of Python bundled in the app, and the APK is about 50 MB. It's built for 64-bit ARM phones and the x86-64 emulator only, so it doesn't install on older 32-bit phones. Downloading from YouTube also means it can't go on Google Play; install it yourself.

## Setup

When something would stop the alarm from working, the app shows a **Fix** button. Tap it until it disappears. The permissions it asks for are:

- Notifications
- Full-screen alerts (Android 14+)
- Alarms & reminders
- Display over other apps (lets the alarm take over the screen while the phone is in use; without it, the alarm rings as a banner)

Use **Test in 10 s** to check that everything works.

## How it works

An alarm starts in Android's AlarmManager, which wakes AlarmReceiver. It starts AlarmService, which plays the video in the ring screen and falls back to a tone when the video isn't heard; pink below is that path. Everything the app keeps is on the phone, in storage it can read before the first unlock, so an alarm rings even then. Only downloads, yt-dlp updates, backups and issue reports leave the phone. Hilt wires the parts together.

![YT Alarm's parts: AlarmManager starts AlarmReceiver, AlarmService and the ring screen; the screens and BootReceiver set alarms through AlarmScheduler; data stays on the phone](docs/architecture.svg)

`scripts/architecture-svg.py` draws it: change the boxes or arrows there and run it again.

## Build

Requires Android 10 (API 29) or later. The screens are [Jetpack Compose](https://developer.android.com/compose) with Material 3, in the mockups' colours (`Theme.kt`); the ring screen holds the video in a media3 `PlayerView` (saved) or a `WebView` (streamed). Set `ANDROID_HOME` and `JAVA_HOME`, or open the project in Android Studio, then:

```shell
./gradlew installDebug
```

Tests run on the computer, with no phone or emulator. Plain unit tests cover the alarm's decisions in `AlarmRules.kt`, `VideoRules.kt`, `YtDlpRules.kt` and `DoNotDisturb.kt`: the next ring time across clock changes, link parsing, when the tone plays, the volume raise, picking and deleting saved videos, and the yt-dlp update checks, including the signature on a real yt-dlp release's checksum file (and a tampered copy). [Robolectric](https://robolectric.org) tests run the app's components on a simulated Android: scheduling and the boot/time-zone receivers, the ringing service with its ring screen, the main screen and Settings, volumes, Do Not Disturb, STOP and Snooze, saved videos playing (before the first unlock too), the video list, downloads with a fake downloader, and installing yt-dlp updates from a fake GitHub. Real YouTube downloads and real yt-dlp updates are tested by hand: YouTube blocks the servers CI runs on. Gradle fetches everything they need; the first run also downloads Robolectric's copy of Android (into `~/.m2`). Where a new test goes: [docs/tests.md](docs/tests.md).

```shell
./gradlew test
```

Device tests (`app/src/androidTest`) ring a real alarm on a connected phone or emulator, with internet: the video plays, Home switches to the tone and coming back resumes the video, STOP, Snooze and the notification's Stop end it, Do Not Disturb, a time zone change, and the banner the alarm rings with when Android refuses its foreground service. These stream the video, with saving videos turned off while they run. The saved-video tests make a short clip with the phone's video encoder, save it as the wake-up video, turn on airplane mode, and check from screenshots that it plays, also after Home. They use the test alarm, put back Do Not Disturb, the time zone, airplane mode, your wake-up video and your daily alarm afterwards, and leave the app installed. They grant the app notifications and "Display over other apps".

```shell
./gradlew connectedDebugAndroidTest
```

With both a phone and an emulator connected, pick one with `ANDROID_SERIAL` (from `adb devices`). Unlock the phone first. The lock screen tests (the alarm ringing over a PIN lock screen) set a PIN and remove it afterwards, so they only run on a device without a lock of its own, such as the emulator; elsewhere they're skipped.

The reboot test checks that the daily alarm is set again after a restart. It reboots the device:

```shell
bash scripts/reboot-test.sh
```

With `--pin` (a device without a lock of its own: the emulator or a test phone) it sets a PIN and leaves the device locked after the reboot, as a phone is after an overnight update, and checks the alarm still gets set and rings before the first unlock: with the saved video if the alarm has one to play, otherwise with the tone, and with the ring screen showing its buttons. It removes the PIN afterwards.

The tests above run debug builds, which R8 doesn't shrink. R8 can break code that libraries reach by reflection, which shows only in the release build, so check that build itself before putting it on the phone, and after updating youtubedl-android, media3, WorkManager or Bouncy Castle. It clears the app's data, so it runs on an emulator, or on a test phone with `--wipe`, and needs the signing key:

```shell
bash scripts/release-smoke-test.sh
```

It installs the release APK, then checks a video downloads (unpacking Python, reading the video's details), "Test in 10 s" plays the saved video, yt-dlp updates with its signature checked, and nothing crashed. For the update it adds a video that doesn't exist: its download fails, so the app updates to the nightly yt-dlp (the bundled one is already the latest stable). When it fails on a missing class or constructor, add a keep rule to `app/proguard-rules.pro`; `mappings/` has the build's mapping file to read the stack trace.

To run all of the device checks above in one go, with a summary at the end (each check's output in `build/device-checks/`):

```shell
bash scripts/device-checks.sh          # any device: the device tests only
bash scripts/device-checks.sh --wipe   # a test phone or emulator: also the locked reboot test and the smoke test
```

`--wipe` lets it clear the app's data, set a PIN and reboot, so never use it on the phone you rely on. It stops at once if the device isn't connected, and clears the app at the end so nothing the checks set rings later.

### Checks for what goes stale

Three scripts find text and settings that the code has moved on from. Nothing runs them yet (not CI): run them now and then, and after renames or a batch of library updates.

```shell
bash scripts/check-doc-names.sh         # names in the docs that the code once had and no longer does (seconds)
bash scripts/check-version-comments.sh  # comments and docs naming a library version the build has moved on from (seconds)
bash scripts/check-suppressions.sh      # @Suppress, @SuppressLint and lint disables that suppress nothing now (a minute each)
```

### Updates CI can't judge

- **youtubedl-android**: before merging its Dependabot PR, run the release smoke test on its branch. The app writes yt-dlp updates into the library's folder, and R8 may strip what it reaches by reflection; neither shows in debug builds.
- **targetSdk**: Dependabot never moves it. Before raising it, read that Android version's behavior changes for alarms, foreground services, full-screen intents and notifications.

## Signing

Without a key, `assembleRelease` makes unsigned APKs (`app-arm64-v8a-release-unsigned.apk` and the x86_64 one) and debug builds use the SDK's debug key. To sign with your own key, make one once, outside the repo, and keep it backed up: an update installs only if it's signed with the same key, so losing it means uninstalling the app (and its alarm and saved videos) to install a new build.

```shell
keytool -genkeypair -keystore "$HOME/.android/ytalarm-release.jks" -alias ytalarm -keyalg RSA -keysize 4096 -validity 36500
```

(`keytool` comes with Java, e.g. Android Studio's `jbr/bin`.) It asks for one password: its keystores (PKCS12) use the same one for the key.

On Windows, keep the password encrypted for your Windows account (DPAPI) rather than in plain text. In PowerShell:

```powershell
$pw = Read-Host "Keystore password" -AsSecureString
# Check it opens the keystore before saving it: Read-Host asks once and doesn't show what you type.
$env:YTALARM_PW = [Net.NetworkCredential]::new('', $pw).Password
keytool -list -keystore "$HOME\.android\ytalarm-release.jks" -storepass:env YTALARM_PW *> $null
if ($LASTEXITCODE -eq 0) { $pw | ConvertFrom-SecureString | Set-Content "$HOME\.android\ytalarm-release.pass"; "Saved." } else { "Wrong password: nothing saved." }
Remove-Item Env:YTALARM_PW
```

Only you, on this PC, can decrypt that file; copied elsewhere, or read by another Windows user, it's useless. (Programs running as you can still decrypt it.) Then tell Gradle where both files are, in `~/.gradle/gradle.properties`, not the project's:

```properties
SIGNING_STORE_FILE=C:/Users/you/.android/ytalarm-release.jks
SIGNING_STORE_PASSWORD_DPAPI_FILE=C:/Users/you/.android/ytalarm-release.pass
SIGNING_KEY_ALIAS=ytalarm
```

Elsewhere, or in CI, give the password itself as `SIGNING_STORE_PASSWORD` instead (it wins over the file). For a keystore whose key has a password of its own, add `SIGNING_KEY_PASSWORD`. Environment variables of the same names work too. With a key, release builds are signed (`app-arm64-v8a-release.apk` for phones, `app-x86_64-release.apk` for the emulator, installed with `./gradlew installRelease`), and so are debug builds, with the same key, so the two install over each other. A phone with a build signed by another key (such as the SDK's debug key) needs the app uninstalled once first.

## Releases

Pushing a tag that starts with `v` makes GitHub Actions build the release APKs signed with the release key and publish them, with R8's mapping, as a GitHub release (`.github/workflows/release.yml`):

```shell
git log --oneline $(git describe --tags --abbrev=0)..HEAD   # what's new since the last release
tag=v1.0.$(git rev-list --count HEAD) && git tag -a $tag && git push origin $tag
```

`git tag -a` opens an editor for the release notes, in Markdown: a summary line, a blank line, then what changed for someone using the app, not a list of commits. Use bold for headings: git drops lines that start with `#`. They become the release's text. The tag must be the version the commit builds, `1.0.<commit count>`; the workflow stops at once if it isn't, or if the tag has no notes.

Each release's files carry build provenance: an attestation, signed through GitHub, that this repository's release workflow built them from the tagged commit. Check a downloaded file with:

```shell
gh attestation verify yt-alarm-1.0.121-d9d9c03-arm64-v8a.apk --repo rarrarrarr/yt-alarm
```

The workflow stops before publishing if an APK isn't signed with the key the phone's app has (`EXPECTED_CERT_SHA256` in the workflow; change it only for a new key). The key lives in the repo's `release` environment, which only `v*` tags may use. Set it up once, in PowerShell with the [GitHub CLI](https://cli.github.com/):

```powershell
# The environment, open to v* tags only.
'{"deployment_branch_policy":{"protected_branches":false,"custom_branch_policies":true}}' | gh api -X PUT repos/rarrarrarr/yt-alarm/environments/release --input -
gh api -X POST repos/rarrarrarr/yt-alarm/environments/release/deployment-branch-policies -f name='v*' -f type=tag
# Its secrets. The password is asked for, not typed on the command line.
[Convert]::ToBase64String([IO.File]::ReadAllBytes("$HOME\.android\ytalarm-release.jks")) | gh secret set KEYSTORE_BASE64 --env release
gh secret set SIGNING_STORE_PASSWORD --env release
gh secret set SIGNING_KEY_ALIAS --env release --body ytalarm
```

## Working on it with Claude Code

The repo turns on Google's [Android CLI plugin](https://github.com/android/android-cli-plugin) (`.claude/settings.json`), which teaches Claude Code to use the [Android CLI](https://developer.android.com/tools/agents/android-cli) (`android`). After you trust the folder in Claude Code, install the plugin once if it isn't there yet:

```shell
claude plugin install android-cli@android-cli-plugin --scope project
```

## License

MIT. See [LICENSE](LICENSE).
