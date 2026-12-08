# Plans

Each plan says why, what was decided, and the steps, with a "Status" section at the end that records what was
done and found. A finished plan stays as written: it records what was true then, and code comments point at
some of them.

## To do, in this order

| Plan | What | Depends on |
| --- | --- | --- |
| [alarm-log-plan.md](alarm-log-plan.md) | A log on the phone of what each alarm did; then "report an issue" (steps 1-6 done; step 7's device checks pass; mornings on the main phone left) | — (the ring split it waited for is done) |
| [first-read-plan.md](first-read-plan.md) | The screens' first settings read off the main thread, behind the splash screen | — (measure first; may end at step 1) |
| [app-scope-plan.md](app-scope-plan.md) | `AppWork` and `Stores` into Hilt | first read |

Any time, independent of the above:

| Plan | What |
| --- | --- |
| [test-reliability-plan.md](test-reliability-plan.md) | The flaky Home test, the smoke test's single tries, one command for the device checks, headphones and banner tests |
| [upkeep-plan.md](upkeep-plan.md) | A weekly PR for the bundled yt-dlp; README checklists for updates Dependabot can't judge |
| [small-fixes-plan.md](small-fixes-plan.md) | The app's own notification icons (the snooze fix is done) |
| [phone-checklist.md](phone-checklist.md) | Not a plan: what's been built but never seen on a real phone |

## Done

| Plan | What |
| --- | --- |
| [ring-split-plan.md](ring-split-plan.md) | `AlarmService` split into `RingNotifications`, `WalkToStop`, `AlarmTone`, `RingAudio` and `Ringing`; no static state (main phone check still open) |
| [offline-video-plan.md](offline-video-plan.md) | Saved videos with yt-dlp, shuffle, signature-checked yt-dlp updates |
| [compose-plan.md](compose-plan.md) | Views to Compose |
| [flows-plan.md](flows-plan.md) | Polling to flows |
| [architecture-plan.md](architecture-plan.md) | Reads off the main thread, DataStore, Hilt |
| [packages-plan.md](packages-plan.md) | Packages by feature (the phone check after step 4 is still open) |
