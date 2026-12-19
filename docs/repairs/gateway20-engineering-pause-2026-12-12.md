# Durable user pause and resume

Repository: `tailscale-signin/GPT_Mobile_AI-improved`. Parent PR: #2651.
Base: PR head `ff7fc91816fa1b1db8f722ba2736e5abe4ebbe10`; working branch: `gateway20-controls-20261212`.
Intent: implement AI07 user pause/resume at the existing engineering checkpoint
boundary, and expose pending decisions without granting merge approval.

Pause is a separate durable request. It does not revoke the current lease or
discard an accepted external write's outcome. The Gateway confirms a pause only
after the current checkpoint, delegated runs, terminal processes, validation
containers, and physical mutation receipts establish quiescence. Unknown outcomes
remain pending.

Resume retains the same job, source, request, execution binding, deadline and
budget. It refreshes authority and source identity and never reuses merge
approval. The existing Stop/cancel path remains independent.

## Behavior and boundaries

`engineering_pause_controls` stores separate pause cycles. The current phase,
revision and active lease remain authoritative for the worker's original result.
Confirmed pauses are excluded from the existing due/claim scheduler. No second
executor or new task is created. Restart reads the same control journal.

While a pause is pending, **Keep running** withdraws only its intent under the
observed revision. It does not release a lease, replace an outcome receipt,
change the request or extend its deadline. A subsequent pause names the previous
pause receipt, including when the worker still owns the same job revision.
Unresolved publication markers continue through the existing read-only
reconciliation path after withdrawal. Existing `NEEDS_INPUT` barriers remain.

Resume requires the current pause ID, job revision and checkpoint source. The
Gateway refreshes the original binding, repository permission and source, then
rechecks ownership, deadline and binding revocation in the same SQLite writer
transaction. Resume clears merge approval; a parked `MERGE` returns to `CI` for
fresh readiness and separate explicit approval. `MERGE_READY` and `NEEDS_INPUT`
retain their existing barriers. A duplicate control response never repeats work.
Full Mode retains the parked merge node as blocked and appends a separate CI
revalidation node with the original merge's upstream dependencies. It does not
complete the unexecuted merge or create a dependency on its nonexistent success.

Pause does not send Stop to an accepted agent or process. Its observation path
does not call the agent deadline-cancellation owner. Dispatched/unknown GitHub,
agent and model receipts, unconfirmed workspace commands/integrations, and
unobserved terminal work keep it pending. The terminal read includes live task
descendants even after their tracked parent exits. Only the exact registered idle
language-server PID and Linux start-time identity are exempt; its children are
counted. This retains idle language services without mistaking their background
children for completed work. Existing externally scheduled CI is not cancelled
by parking the Gateway's orchestration checkpoint.

Normal validation records each generated container identity before Docker
dispatch in `engineering_validation_resources`. The same optional lifecycle
hook is shared with host schedules; the original validator remains the removal
owner. Cleanup uncertainty survives restart and prevents a second validation
attempt or other automatic execution. Commands in one approved parallel suite
share an attempt identity. After the producer has returned, one bounded,
read-only exact-name inventory can establish that its original container is
absent. A missing dispatch-return receipt cannot be upgraded by an empty
inventory: it remains pending, as does a legacy cleanup report without an exact
resource identity. Cancellation still invalidates new dispatch, while the
original producer may retain its actual retirement result after losing its job
lease. These observations never extend the task deadline or clear input barriers.
Bounded journal pruning preserves any older retired resource still named by the
current validation report; later exploratory suites cannot erase its cleanup proof.

The Android control policy validates pause observations against the exact task,
request, repository, branch, scope, phase, source and revision. A stale or foreign
observation cannot produce a current Paused label or enable Resume. A transient,
process-local stamp records only a successful scope-verified job observation.
Saved jobs, observation failures, changed route epochs and expired stamps are
read-only and labeled as last observed. A one-shot local timer expires eligibility
after 30 seconds or at the original deadline, without adding network polling.
Explicit control refreshes the same selected checkpoint before dispatch; it
cannot silently adopt a different source, pause cycle, scope or deadline.
Both conversation headers stop active animation for a confirmed pause. Explicit Pause, Keep running,
Resume and Stop use the existing priority control path; they do not submit another
job or bypass the resource-aware automatic observation owner.

The pending-decisions section combines input barriers, merge readiness/review,
uncertain workspace commands, pause controls, and delegated-agent input/plan
decisions. Agent projection inspects at most 32 retained runs in a consistent
snapshot and includes original run IDs, source mismatch classifications, and
explicit uninspected/unavailable counts. It opens the existing Agents decision
owner and supplies no approval or merge shortcut.
Authenticated cold-history hydration supplies source identity for archived
tasks, so compaction cannot manufacture a perpetual missing-agent decision.

## Validation

The reproducible scoped runner is:

```sh
python3 scripts/validation/gateway_engineering_controls_host.py \
  --dependencies /path/to/pinned-jars --output /path/to/new-receipt
```

It compiles complete production control/freshness/decision policy files with their JUnit
tests and executes the real SQLite store, checkpoint, ASGI route and process
observation owners. Backend/provider responses and Docker inventory transport are
declared fixtures. Process and validator tests start and observe real local subprocesses;
it does not qualify Docker isolation. Receipts identify exact working-tree source
hashes, dependency hashes and logs. Android integration source hashes are recorded
separately from the portable files that were actually compiled.

The focused suite covers lease/checkpoint and withdrawal races, duplicate pause
cycles/resume, restart, cancellation/revocation, source movement, original limits,
legacy/physical unknown writes, model/agent/workspace uncertainty, process
descendants, and stale/omitted decision observations. Adjacent ownership,
workspace-command, terminal, LSP, validation, resource-pool, engineering and
recovery suites cover the modified existing owners. Full Mode readiness/approval
continuity and authenticated cold-history compaction have real SQLite regressions.

At this final working-tree checkpoint the scoped runner passed **48 Python tests
and 31 portable Kotlin tests**. The expanded adjacent selection passed **179 tests**
before the final narrow journal-retention fix (including nine validation-resource
cases also in the focused selection). The resource selection was rerun after that
fix: **10 passed**, including preservation of the original cleanup proof through
132 later validation attempts.
Kotlin formatting, Python import/compilation through the executed suites and
`git diff --check` passed. These populations have their own source-bound logs;
they are not device qualification or independent release acceptance totals.

The local final scoped receipt is
`engineering-controls-final-retention-host/receipt.json`, SHA-256
`374c393f56bf0e20887d152fc28dcda0cf074c9e9339e61e18420ca86313124e`.
It binds the exact working-tree sources at the recorded base, not a later
integrated or published revision. Integration must run its own current gates.

Android Ktor control-route regressions are included in
`GatewayEngineeringClientTest` for explicit headers, exact source/pause identity,
refusal to convert pause into merge approval, and omission of the transient
observation stamp from serialization. Full Android compilation and those Android
caller tests require the unchanged resource gate and were not run
in this host-only worktree. No device process-death, sleep, Room/Hilt/Compose,
Docker integration, Windows runtime, or live mutation qualification is claimed.

AI07 and AI06 have complete identified source paths in this scoped implementation;
mandatory live/device qualification remains separate. No ledger or qualification
scenario status was changed in this branch.
