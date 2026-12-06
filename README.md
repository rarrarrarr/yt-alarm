# YT Alarm

An Android alarm clock that wakes you with a YouTube video.

Set a daily time and paste a YouTube link. When the alarm goes off, the video plays full screen with SNOOZE and STOP buttons. Snooze rings again after the snooze length (8 minutes unless you change it in Settings). If the video isn't playing within 20 seconds (no internet, embed blocked), the normal alarm tone plays instead.

Only STOP or Snooze ends the alarm, on the ring screen or on its notification. If you leave the ring screen any other way (Back, Home, the power button), the video pauses and the alarm tone plays until you come back to it or tap STOP.

**Walk to stop** (in Settings, off by default): STOP stays off until you've walked a number of steps (6 unless you change it, about 12 feet), so you have to get out of bed. Steps count with the screen off too. The phone's step sensor counts them if it has one and you allow "Physical activity"; otherwise they're counted from the phone's motion, which shaking it can fool. The notification has no Stop button then. Snooze still works unless you also turn on "Snooze needs walking too". If you turn on "Unlock without walking", STOP (and Snooze) work anyway after 10 minutes of ringing; it's off unless you choose it. Without it, if step counting fails, STOP stays off until you force-stop the app (Settings > Apps > YT Alarm > Force stop); Snooze still works unless it needs walking too. A phone with no sensor to count steps at all doesn't ask for any.

While it rings, media and alarm volume are raised to at least 80%, and put back when you stop it.

The alarm rings whether the phone is locked or in use. If you fell asleep watching a video, that video pauses and the alarm takes over the screen.

## Setup

When something would stop the alarm from working, the app shows a **Fix** button. Tap it until it disappears. The permissions it asks for are:

- Notifications
- Full-screen alerts (Android 14+)
- Alarms & reminders
- Display over other apps (lets the alarm take over the screen while the phone is in use; without it, the alarm rings as a banner)

Use **Test in 10 s** to check that everything works.

## Build

Requires Android 10 (API 29) or later. Set `ANDROID_HOME` and `JAVA_HOME`, or open the project in Android Studio, then:

```shell
./gradlew installDebug
```

Tests run on the computer, with no phone or emulator. Plain unit tests cover the alarm's decisions in `Rules.kt` and `DoNotDisturb.kt`: the next ring time across clock changes, link parsing, when the tone plays, the volume raise. [Robolectric](https://robolectric.org) tests run the app's components on a simulated Android: scheduling and the boot/time-zone receivers, and the ringing service with its ring screen, volumes, Do Not Disturb, STOP and Snooze. Gradle fetches everything they need; the first run also downloads Robolectric's copy of Android (into `~/.m2`).

```shell
./gradlew test
```

Device tests (`app/src/androidTest`) ring a real alarm on a connected phone or emulator, with internet: the video plays, Home switches to the tone and coming back resumes the video, STOP, Snooze and the notification's Stop end it, Do Not Disturb, and a time zone change. They use the test alarm, put back Do Not Disturb, the time zone and your daily alarm afterwards, and leave the app installed. They grant the app notifications and "Display over other apps".

```shell
./gradlew connectedDebugAndroidTest
```

With both a phone and an emulator connected, pick one with `ANDROID_SERIAL` (from `adb devices`). Unlock the phone first. The lock screen tests (the alarm ringing over a PIN lock screen) set a PIN and remove it afterwards, so they only run on a device without a lock of its own, such as the emulator; elsewhere they're skipped.

The reboot test checks that the daily alarm is set again after a restart. It reboots the device:

```shell
bash scripts/reboot-test.sh
```

With `--pin` (emulator only) it sets a PIN and leaves the device locked after the reboot, as a phone is after an overnight update, and checks the alarm still gets set and rings before the first unlock. It removes the PIN afterwards.

Before the first unlock after a reboot the video can't play (Android keeps WebView's files locked), so the alarm rings with the tone.

## Working on it with Claude Code

The repo turns on Google's [Android CLI plugin](https://github.com/android/android-cli-plugin) (`.claude/settings.json`), which teaches Claude Code to use the [Android CLI](https://developer.android.com/tools/agents/android-cli) (`android`). After you trust the folder in Claude Code, install the plugin once if it isn't there yet:

```shell
claude plugin install android-cli@android-cli-plugin --scope project
```

## License

MIT. See [LICENSE](LICENSE).
