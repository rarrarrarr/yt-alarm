# Plans

Each plan says why, what was decided, and the steps, with a "Status" section at the end that records what was
done and found. A finished plan stays as written: it records what was true then, and code comments point at
some of them.

## To do, in this order

| Plan | What | Depends on |
| --- | --- | --- |
| [alarm-log-plan.md](alarm-log-plan.md) | A log on the phone of what each alarm did; then "report an issue" (steps 1-6 done; step 7's device checks pass; mornings on the main phone left) | — (the ring split it waited for is done) |
| [app-scope-plan.md](app-scope-plan.md) | `AppWork` and `Stores` into Hilt (steps 1-2 done; step 3, the busy counter, left) | — (step 3a: see its note on the first read) |

Any time, independent of the above:

| Plan | What |
| --- | --- |
| [test-reliability-plan.md](test-reliability-plan.md) | The flaky Home test, the smoke test's single tries, one command for the device checks, headphones and banner tests |
| [upkeep-plan.md](upkeep-plan.md) | A weekly PR for the bundled yt-dlp; README checklists for updates Dependabot can't judge |
| [phone-checklist.md](phone-checklist.md) | Not a plan: what's been built but never seen on a real phone |

## Done

| Plan | What |
| --- | --- |
| [small-fixes-plan.md](small-fixes-plan.md) | A snooze kept across a force stop or reinstall (the icon fix dropped) |
| [first-read-plan.md](first-read-plan.md) | Measured the screens' blocking first read: 2-6 ms on the OnePlus 8, so it stays |
| [ring-split-plan.md](ring-split-plan.md) | `AlarmService` split into `RingNotifications`, `WalkToStop`, `AlarmTone`, `RingAudio` and `Ringing`; no static state (main phone check still open) |
| [offline-video-plan.md](offline-video-plan.md) | Saved videos with yt-dlp, shuffle, signature-checked yt-dlp updates |
| [compose-plan.md](compose-plan.md) | Views to Compose |
| [flows-plan.md](flows-plan.md) | Polling to flows |
| [architecture-plan.md](architecture-plan.md) | Reads off the main thread, DataStore, Hilt |
| [packages-plan.md](packages-plan.md) | Packages by feature (the phone check after step 4 is still open) |
