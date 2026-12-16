# Plans

Each plan says why, what was decided, and the steps, with a "Status" section at the end that records what was
done and found. When a plan is finished, its lasting decisions go into [decisions.md](decisions.md) and the plan is
deleted; code comments point at decisions.md, not at plans.

## To do, in this order

| Plan | What | Depends on |
| --- | --- | --- |
| [alarm-log-plan.md](alarm-log-plan.md) | A log on the phone of what each alarm did; then "report an issue" (steps 1-6 done; step 7's device checks pass; mornings on the main phone left) | — (the ring split it waited for is done) |
| [two-phone-plan.md](two-phone-plan.md) | Two phones paired by a tap share one alarm; a tap stops or snoozes both; Bluetooth falls back when only one rings (not started) | — (its tap log lines use the alarm log) |

Any time, independent of the above:

| Plan | What |
| --- | --- |
| [modern-standards-plan.md](modern-standards-plan.md) | Backup rules, crashes and process deaths in the alarm log, a baseline profile if measured slow; practices that wait, and risks to watch |
| [phone-checklist.md](phone-checklist.md) | Not a plan: three checks to stage once on a real phone |
| [tests.md](tests.md) | Not a plan: where each kind of test goes, and how they're built |

## Done

Finished plans are deleted. Their lasting decisions, and how to get a deleted plan back from git, are in
[decisions.md](decisions.md).
