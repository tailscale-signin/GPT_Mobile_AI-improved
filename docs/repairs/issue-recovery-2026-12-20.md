# Android issue follow-up and intelligence review

The review covered 65 issue threads on GPT Mobile AI draft PR #2651. The starting revision was `270cd56aef3a17db4f512100db44818ab04be94b` on `feature/windows-native-benchmark-kit`, targeting `main` at `6435462ac6f306d63b720205a9f2aafc33de1e4d`. The integration includes the simultaneous Combined composer update at `f351f2901410f81d6af49c6cbbabadfc0cfe08c5`. The threads contained 150 distinct incident IDs including 31 follow-up reports. For 39 incidents the batch omitted detailed context.

The repository owner requested closure after action. The tables distinguish changes in this review from verification of repairs already on the draft. Closure records the action taken. It does not confirm that an upstream site has recovered, a particular historical operation completed, or a new APK has been installed. No original user prompts, provider responses or credentials are included here.

## Changes on the draft

| Reports | Change and verification target |
| --- | --- |
| #4031 | Retry a wrapped SQLite lock within the existing local transaction allowance. Preserve ownership, admission, cancellation and prior reservation failures. Test with a transient lock and a wrapped ownership rejection. |
| #4033, #4037, #4062 | Refuse mismatched repository status evidence. Plan a bounded live refresh when a required repository identity is absent or different. Check that an unrelated commit cannot satisfy health or workflow checks. |
| #4034, #4056, #4057, #4063 | Checkpoint completed directory pairs when a pinned comparison hits an I/O or read-budget failure. Keep the unfinished pair pending and surface the original error. |
| #4035, #4064 | Retain PR creation times from native list responses. Verify selection when an older PR was updated more recently. Missing or ambiguous comparison revisions still require evidence. |
| #4038, #4042, #4078, #4079, #4080, #4081, #4082, #4083, #4084, #4085, #4087, #4092, #4094, #4095 | Stop offering the exhausted search operation for the current reply when the aggregate proves that every selected engine is blocked. Preserve independent readers and the final synthesis opportunity. Keep the existing result-byte ceiling. |
| #4039, #4076, #4077, #4085, #4086, #4087 | Separate MCP catalogue, credential and cooldown errors before a call from uncertain execution. Test both transports. Reconcile uncertain writes before any repeat. |
| #4040, #4090 | Retain first-frame partial text and usage when a stream also carries an error. Suppress replay after visible output. |
| #4041, #4075, #4095 | Account for the serialized request, estimation safety margin and the next tool exchange when sizing the working context. Keep the actual route limit and final request check. A genuine over-limit request can still be refused. |
| #4043, #4046, #4048, #4066, #4068, #4073 | Reset an overly short learned timeout after a stalled page. Bound the recovery probe by the caller's remaining deadline. |
| #4044, #4045, #4047, #4049 | Respect an origin's cooldown before reserving another page. Verify separate access, payment and availability failures with independent sources still eligible. |
| #4052, #4067, #4093 | Reduce priority for unsuccessful reads and give specific recovery guidance when a tool returns a generic failure. Preserve explicit recovery instructions. The last two reports omit the operation, so their underlying exceptions remain unknown. |
| #4053 | Count table data rows for row-count requests. Ignore unrelated list entries. |
| #4055, #4058 | Accept equivalent saved local-only delegation settings after migration. Replan a durable checklist on a typed pre-dispatch tool catalogue change through the HTTP bridge. Block delivery changes and actual permission or route changes. |
| #4069, #4071 | Require the base revision for changes and make the comparison schema discoverable when another action was selected. Validate choice fields without selecting a user option. |
| #4072 | Recover a mismatched Markdown source label only from a unique, exact registered URL. Keep unread evidence distinct and reject ambiguous mappings. |
| #4074 | Track the current citation through successive equivalent authorized PR list refreshes. Preserve differing observations for verification. |
| #4075, #4089, #4090 | Handle one explicit unsupported output-field rejection on an eligible custom route within its existing allowance. Recheck the revised payload against the same limit. The longer field name may reduce the available output slightly. Give configuration guidance for opaque 400 and NVIDIA 410 responses. The redacted payloads do not establish a particular rejected field. |
| #4088 | Carry section headings into claim matching and final validation so distinct populations and interventions remain separate. Test adjacent sections and conflicting evidence. |
| #4091, #4092 | Preserve the observed 5xx service cooldown and distinguish an unsent generation failure from a dispatched outage. Retain uncertainty about acceptance and existing restrictions on replay. |

## Existing draft behavior checked in this review

| Reports | Verification |
| --- | --- |
| #4032 | Check that only an eligible unpinned first page can refresh a changed PR head. Preserve pinned revisions. |
| #4036 | Exercise the task deadline and bounded recovery paths. Expired work must keep its incomplete status. |
| #4050 | Test issue pagination expiry and restart with the original query filters and current authority. |
| #4051, #4054 | Test independent milestone discovery and issue prerequisites. A pull request number cannot supply a missing issue selector. |
| #4059, #4070, #4071 | Exercise saved-page recovery and claim repair. Preserve evidence requirements when no matching observation exists. |
| #4060 | Verify repository selection and guidance on missing or ambiguous connections. Never infer a write target. |
| #4061 | Add a regression for 14 authorized declarations with no bound executor and subsequent readiness recovery. |
| #4065 | Check extraction deadlines, retained checkpoints and bounded retries. A timed-out check cannot certify a claim. |

## Intelligence review

In ordinary PRO research, review slots now prioritize a cited source and a relevant correction before filling the remaining space with distinct evidence. Repeated errors no longer hide a different acquisition failure when two failure slots are available. A URL used for prioritization grants no new citation or execution authority. The selection tests cover exact URL case, unrelated records, duplicated failures and short budgets.

The focused tests use JVM, Robolectric, local HTTP fixtures or controlled transports. No historical remote commands were replayed. Device, live service and release qualification require independent evidence.
