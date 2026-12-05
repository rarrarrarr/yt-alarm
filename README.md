# YT Alarm

An Android alarm clock that wakes you with a YouTube video.

Set a daily time and paste a YouTube link. When the alarm goes off, the video plays full screen with STOP and Open in YouTube buttons. If the video isn't playing within 20 seconds (no internet, embed blocked), the normal alarm tone plays instead.

Only STOP ends the alarm, on the ring screen or on its notification. If you leave the ring screen any other way (Back, Home, the power button), the video pauses and the alarm tone plays until you come back to it or tap STOP.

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

Tests run on the computer, with no phone or emulator. Plain unit tests cover the alarm's decisions in `Rules.kt` and `DoNotDisturb.kt`: the next ring time across clock changes, link parsing, when the tone plays, the volume raise. [Robolectric](https://robolectric.org) tests run the app's components on a simulated Android: scheduling and the boot/time-zone receivers, and the ringing service with its ring screen, volumes, Do Not Disturb and STOP. Gradle fetches everything they need; the first run also downloads Robolectric's copy of Android (into `~/.m2`).

```shell
./gradlew test
```

## License

MIT. See [LICENSE](LICENSE).
