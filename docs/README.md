# Plans

Each plan says why, what was decided, and the steps, with a "Status" section at the end that records what was
done and found. When a plan is finished, its lasting decisions go into [decisions.md](decisions.md) and the plan is
deleted; code comments point at decisions.md, not at plans.

## To do, in this order

| Plan | What | Depends on |
| --- | --- | --- |
| [alarm-log-plan.md](alarm-log-plan.md) | A log on the phone of what each alarm did; then "report an issue" (steps 1-6 done; step 7's device checks pass; mornings on the main phone left) | — (the ring split it waited for is done) |

Any time, independent of the above:

| Plan | What |
| --- | --- |
| [test-reliability-plan.md](test-reliability-plan.md) | The flaky Home test, the smoke test's single tries, one command for the device checks, headphones and banner tests |
| [upkeep-plan.md](upkeep-plan.md) | A weekly PR for the bundled yt-dlp; README checklists for updates Dependabot can't judge |
| [phone-checklist.md](phone-checklist.md) | Not a plan: what's been built but never seen on a real phone |

## Done

Finished plans are deleted. Their lasting decisions, and how to get a deleted plan back from git, are in
[decisions.md](decisions.md).
