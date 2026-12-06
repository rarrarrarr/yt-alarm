# Moving the UI to Jetpack Compose

Plan written 2026-12-06, after the Material 3 switch (dd3eca2). Nothing here is built yet.

## Where we are

- About 1,300 lines of UI, all Views built in Kotlin (no XML layouts): `Ui.kt` (colours and view helpers),
  `MainActivity`, `VideoCard`, `VideoPicker` (bottom sheet), `SettingsActivity`, `OfflineSettings`, `RingActivity`.
- Material 3 comes from Material Components 1.14 (`MaterialButton`, `MaterialSwitch`, `MaterialTimePicker`,
  `BottomSheetDialog`, `MaterialAlertDialogBuilder`), coloured by `res/values/themes.xml`. `Ui.kt` repeats the
  same colours for what's drawn by hand.
- Screens refresh by polling: a `Handler` runs every second (card, picker, offline settings) or every 250 ms
  (STOP's step count) while the screen shows.
- Three activities, all `AppCompatActivity`. `RingActivity` is `directBootAware`, shows over the lock screen,
  and holds either a media3 `PlayerView` (saved video) or a `WebView` (YouTube embed).
- Tests that touch the UI: `AlarmServiceTest` (Robolectric) finds buttons by text in the ring screen's views
  and clicks them; `SavedVideoTest` checks which view the ring screen shows; the UiAutomator device tests find
  `By.text("STOP")` and the Snooze text.

The rest (scheduling, `AlarmService`, downloads, yt-dlp updates, `Rules`) doesn't change.

## What stays the same

- **Three activities.** No Navigation library and no single-activity rewrite. `RingActivity` has to stay its
  own activity (lock screen, turn screen on, its own theme and task), and Settings is one screen; a nav graph
  would add a library to replace one `startActivity`.
- **The look.** Same colours, sizes and spacing as now; this is a rewrite of how screens are built, not a
  redesign. Screenshots before and after should match.
- **Polling, at first** (replaced by flows afterwards: docs/flows-plan.md). Each screen keeps reading the same values on the same timer, now as a coroutine loop
  tied to the screen being resumed. Turning `Downloads.progress` and `AlarmService` state into `StateFlow`s is
  a separate, later change; mixing it in would make a regression hard to place.
- **The player and the WebView.** Compose has no YouTube player and media3's Compose player is still young;
  both stay as Views inside `AndroidView`. The ring screen's WebView lifecycle (play/pause from
  `onStart`/`onStop`, `destroy` in `onDestroy`, the renderer-crash handler, the JS bridge) stays in the
  activity, exactly as now.

## Build changes

`app/build.gradle.kts`:

- Plugin `org.jetbrains.kotlin.plugin.compose`, at the same version as the Kotlin that AGP 9.5 builds with
  (check the version when adding it; a mismatch fails the build with a clear message).
- `buildFeatures { compose = true }`.
- compileSdk 37.2 (was 37.0): Compose 1.13 (BOM 2026.12.00) needs 37.1 or later. Needs the SDK package
  `platforms;android-37.2` (`android sdk install platforms/android-37.2`). targetSdk stays 36, so nothing
  changes on the phone.
- Dependencies, versions from the Compose BOM:
  - `androidx.compose:compose-bom` (platform)
  - `androidx.compose.material3:material3`
  - `androidx.compose.ui:ui`, `ui-tooling-preview`; `debugImplementation` `ui-tooling`
  - `androidx.activity:activity-compose`
  - `androidx.lifecycle:lifecycle-runtime-compose` (for running the polling loop only while resumed)
  - tests: `androidx.compose.ui:ui-test-junit4`, and `debugImplementation` `ui-test-manifest`
- At the end: remove `com.google.android.material:material` and AppCompat once nothing uses them.
  `themes.xml` shrinks to a plain theme that only sets the window and system bar colours (the window shows
  before Compose draws, and the ring screen's black background must be there from the first frame).

APK size: Compose adds a few MB; next to youtubedl-android's bundled Python that's small.

## Phases

Each phase builds, passes `gradlew test`, and is its own commit. Compose and Views can live side by side
(an activity's content can be Compose while a dialog is still a View, and the reverse), so the app works
between phases.

### 1. Theme and shared pieces

Done 2026-12-06: Theme.kt, Components.kt, VideoText.kt.

- `Theme.kt`: `YtAlarmTheme` with a `darkColorScheme(...)` built from the values in `themes.xml` (primary
  #FFB4A8, surfaces, outline, error, the tertiary override so the time picker's AM/PM isn't purple), and the
  extra colours M3 has no slot for (`OK`, `ACCENT_CONTAINER` if used beyond primaryContainer) as a small
  `CompositionLocal` or plain constants. No dynamic colour, same reason as now.
- `Typography` with the sizes the screens use (64 sp clock, 22 sp titles, 16/15/14/13 sp body).
- Composables replacing `Ui.kt`'s builders: `TopBar(title, onBack?)`, `SectionHeader`, `SwitchRow`,
  `ValueRow`, `Pill` (filled/outlined, height), `Thumbnail(id, w, h)`, `NumberDialog`.
- `Ui.title`, `Ui.byline` and `Ui.state` are plain text logic: move them to `Rules.kt` (or keep in a
  `VideoText` object) so they can be unit tested and don't drag View code along.
- `@Preview`s for each, with fake entries, so they can be checked without the emulator (the `android` CLI can
  render previews).

### 2. Settings

The simplest screen, so it proves the setup. Done 2026-12-06, with SettingsScreenTest; checked on the
emulator against screenshots of the View version.

- `SettingsActivity` becomes a `ComponentActivity` with `setContent { YtAlarmTheme { SettingsScreen(...) } }`.
- `OfflineSettings` becomes a composable: Quality as an M3 `SingleChoiceSegmentedButtonRow`, Wi-Fi only as a
  `SwitchRow`, the saved videos list with the "Alarm" badge and delete (M3 `AlertDialog` to confirm), the
  yt-dlp version line.
- Snooze length and steps: `NumberDialog` (see the open question below).
- Step sensor permission request: `rememberLauncherForActivityResult(RequestPermission())` instead of
  `onRequestPermissionsResult`.
- The one-second refresh: a `LaunchedEffect` loop inside `LifecycleResumeEffect`/`repeatOnLifecycle(RESUMED)`.

### 3. Main screen, video card and picker

Done 2026-12-06, with MainScreenTest; checked on the emulator, and RingingDeviceTest passes (7). The time
picker keeps the keyboard button for typing the time (ic_keyboard/ic_clock, drawn in the mockups' stroke style).
The Compose sheet shows its video list on opening; the View sheet could open without it.

- `MainActivity` content: top bar, the clock (tap opens the picker), the permission problem box with Fix, the
  video card, Set alarm, Turn off / Test in 10 s, Settings, the status line.
- Time picker: Compose M3 `TimePicker` in a dialog, with `rememberTimePickerState(is24Hour = ...)`.
  `hour`/`minute` and "picker open" in `rememberSaveable`, which replaces the saved-instance-state code and the
  fragment-tag lookup that re-attaches the listener after rotation.
- The clock's content description (time, AM/PM, hint) goes in `semantics { contentDescription = ... }` on the
  clickable box, merged, so TalkBack reads it once.
- `VideoCard` becomes a composable taking the entry/shuffle state; it no longer needs its own "redraw only when
  changed" check, since Compose skips unchanged parts.
- `VideoPicker` becomes an M3 `ModalBottomSheet` (with `skipPartiallyExpanded = true`, as the current sheet
  opens fully expanded), sheet colour #211F26. The link field is an `OutlinedTextField`; the "one saved video has
  to stay in the shuffle" message stays a Toast (or a snackbar in the sheet).
- `refresh()`'s permission checks stay as a plain function returning `Pair<String, Intent>?`, read on resume.
- Thumbnails decode off the main thread (`produceState` on `Dispatchers.IO`); today they decode on it.
- `onResume`'s "ringing → go to the ring screen" stays in the activity.

### 4. Ring screen (last, most care)

Done 2026-12-06. AlarmServiceTest finds the buttons through the Compose test rule. Its `pass()` also advances
Compose's clock, which the 250 ms check runs on. Ui.kt is gone. On the emulator: RingingDeviceTest,
LockScreenDeviceTest and SavedVideoDeviceTest pass, and `scripts/reboot-test.sh --pin` too. That script now
also checks that the ring screen shows its buttons before the first unlock, and looks at the sound five times
rather than once: the saved video's sound pauses for a moment now and then.

- `RingActivity` becomes a `ComponentActivity`. `setShowWhenLocked`, `setTurnScreenOn`, keep-screen-on, the
  service calls, the WebView creation and its lifecycle all stay as they are; only the layout and the buttons
  move to Compose.
- Content area: `AndroidView` holding the `PlayerView` or the `WebView` the activity made, or the "can't play"
  text.
- STOP and Snooze: M3 `Button`/`OutlinedButton`, 84 dp tall, 20 dp corners, with `ButtonDefaults` colours that
  keep the disabled state readable (container SURFACE, text TEXT_DIM, outline OUTLINE_DIM), as now. STOP's
  text and size from `stepsLeft`, read in a 250 ms loop while started.
- Keep the guard in each `onClick` (steps left / snooze not allowed → do nothing): accessibility tools can still
  send a click to a disabled button.
- Full screen on black with the system bars: handle insets with `safeDrawingPadding()` instead of
  `fitsSystemWindows`.

### 5. Clean up

Done 2026-12-06. Ui.kt went in phase 4, and the other screens were rewritten in place. Material Components is
gone. youtubedl-android still brings in AppCompat 1.4.2 for itself; the app doesn't use it. `themes.xml` is now
based on `android:Theme.Material.NoActionBar` and sets the window and system bar colours, plus the text,
divider and accent colours of the number wheel (`NumberPicker`). Screenshots of every screen before and after
this phase match. The device tests and `scripts/reboot-test.sh --pin` pass.

- Delete the View helpers from `Ui.kt` (or the file), `VideoCard`/`VideoPicker`/`OfflineSettings` View classes.
- Remove Material Components and AppCompat dependencies; shrink `themes.xml`.
- README: mention Compose where it describes the UI.

## Tests

- **`AlarmServiceTest` and `SavedVideoTest` (Robolectric):** finding `Button`s in `decorView` stops working.
  Switch these to `createAndroidComposeRule<RingActivity>()` and
  `onNodeWithText("STOP").performClick()` / `assertIsNotEnabled()`. Robolectric runs Compose tests on the JVM,
  so they stay fast. Checks on which content shows (player vs WebView vs message) can look for the `AndroidView`'s
  view through the activity or use a test tag. This lands in phase 4, with the ring screen.
- **New Robolectric tests** become easy for the main screen and settings (e.g. "Set alarm with a new time shows
  the alarm set", "deleting the alarm video asks first"). Worth a few, not a full suite.
- **UiAutomator device tests:** Compose puts `Text` into the accessibility tree, so `By.text("STOP")` and the
  Snooze pattern still match. Rerun them anyway after phase 4.
- **Phase 4 must also pass, on the emulator:**
  - `RingingDeviceTest`, `LockScreenDeviceTest`, `SavedVideoDeviceTest`
  - `scripts/reboot-test.sh --pin` — ringing before the first unlock. Compose itself needs no locked storage,
    but androidx.startup initializers (which Compose pulls in) don't run before unlock; the ring screen must
    still draw. This is the riskiest spot of the whole move. (The script is also still owed from the M3 change.)
- Screenshots of each screen before phase 1 and after phase 5, compared side by side.

## Decisions (2026-12-06)

1. **Number wheel in Settings:** keep Android's `NumberPicker`, inside an M3 dialog via `AndroidView`.
2. **Polling:** keep it for this move. Moving `Downloads` and `AlarmService` state to flows comes right after,
   as its own change.
3. **Order:** Settings, Main, Ring. The reboot test was run first, on the Material 3 build before any Compose:
   `scripts/reboot-test.sh --pin` passed on the emulator (alarm set while still locked, rang as USAGE_ALARM,
   the saved video played).
