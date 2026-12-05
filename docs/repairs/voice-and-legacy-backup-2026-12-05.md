# Voice capture, audio routing and older backup compatibility

## Scope

This repair starts from PR #2651, branch `feature/windows-native-benchmark-kit`,
commit `f2a539c58cb7334b20e4b689cdc0b764155a1975`. The observed base is `main` at
`6435462ac6f306d63b720205a9f2aafc33de1e4d`. Concurrent commits must be preserved.

The user reports broken voice mode and failures with older backups. No failing
archive was supplied. The initial complete open-issue inventory contains #3260,
#3261 and #3262; #3263 and #3264 arrived during the audit and were also inspected.
The reports identify installed build `a4e6edcdc34d4fe9f71f88b548e378bd5283a97d`.
An issue closure records repair or investigation action, not proof that every
device or requested engineering criterion passed.

## Backup failures reproduced

Conversation search adds derived SQLite tables through the live database's open
callback. These tables are not part of the versioned Room backup schema.
`CompleteBackupDatabase` previously treated them as canonical records:

- Restoring an older database failed required-table validation because it did
  not contain `conversation_search_*`.
- Creating a snapshot of an indexed live database could try to create an FTS
  shadow table twice, failing with `conversation_search_fts_segments` already
  existing.

Exclude this derived table family from schema, index and sequence export and
from canonical validation/copy/deletion. Keep the destination's installed search
schema. Canonical message deletion removes obsolete indexed chunks; imported
message insertion queues new indexing. Selective settings restore leaves
unselected conversations and their index intact. Caller rollback restores both
canonical data and search state together.

Encryption, authentication, canonical required-table and relationship checks,
privacy preservation and transaction boundaries are unchanged. This does not
recover a lost installation-bound key or make a corrupt archive valid.
Complete manager tests now install the production search callback so encrypted,
legacy and failure-preservation scenarios cover that integration boundary.

## Voice capture and route ownership

#3260 and #3261 report platform-silenced local input with permission granted,
audio focus granted, foreground state and no captured samples. These observations
do not identify the competing Android audio owner.

Normal recognition previously used `VOICE_RECOGNITION` without requesting
privacy-sensitive capture, while interruption monitoring used
`VOICE_COMMUNICATION`, whose default priority differs. Explicit user voice
capture now requests `AudioRecord.Builder.setPrivacySensitive(true)` while
retaining microphone permission, system mute and Android call arbitration.
See Android's [input-sharing policy](https://developer.android.com/media/platform/sharing-audio-input)
and [recorder builder contract](https://developer.android.com/reference/android/media/AudioRecord.Builder#setPrivacySensitive(boolean)).

The existing short startup-settling allowance also applies to an explicitly
owned communication route. An unowned communication mode, a phone call or system
mute cannot gain that allowance. Silenced PCM is never accepted as speech, and
the polling budget is not increased.

Both audio-route selectors now pause the session before asking the audio owner
to change routes. The owner stops playback and Android recognition, then waits
for confirmed interruption-monitor and foreground-capture retirement under the
same eight-second budget already used for recognition handoff. A failed,
cancelled, duplicate or superseded callback cannot change the route. Retained
words remain available; route selection does not automatically restart capture.

Closing the route owner withdraws this process's communication-device and mode
requests. It does not restore a nonnormal mode observed from another application,
which would create a new app-owned request after that application's call ended.
An unrelated active call cannot be acquired as an app-owned route.

## GitHub pagination recovery

#3262 reports an undispatched commit-page rejection. The current executor already
provides a strictly validated fresh page-one recovery call. Two checklist defects
prevented reliable use of that recovery:

- Local precheck rejections could spend the allowance intended for remote sample
  requests, leaving no room for the fresh read.
- The resume summary could report pagination complete while a rejected query's
  recovery remained pending.

Undispatched rejections no longer spend remote-read samples. Keep the rejected
query incomplete until its exact task, repository, tool and query-bound fresh
read succeeds. Missing tools, exhausted budgets and failed restarts retain the
blocker and never authorize unlimited retries or invented cursors.

#3263 is from the same task as #3262 and retains 68 unmet criteria, including
unexecuted workflows and conditional fixture work. The recovery correction does
not certify those criteria or grant fixture mutation permission.

## Provider output-limit evidence

#3264 reports a completed OpenRouter response ending at its effective allowance:
1,186 output tokens, `LENGTH`, with visible text retained. The report does not
prove a broken continuation budget. Existing bounded continuation and no-replay
rules remain intact.

A separate reproduced diagnostic defect dropped the failure stage: the adapter
assigned `OUTPUT_LIMIT` but passed its earlier null protocol-error code into the
failure-details helper. Pass the final failure code and preserve the observed
`response_stream` stage and partial-text boundary. Stronger existing typed error
evidence takes precedence; these fields grant no retry or replay permission.

## Validation and remaining boundaries

[Source identities, logs and qualification boundaries](evidence/voice-and-legacy-backup-2026-12-05/qualification.json)
record the focused checks below.

- Backup SQLite scope: 13 tests passed. The unchanged starting source fails four
  of those tests, reproducing both backup defects. Full production backup and
  search SQL execute through real SQLite with explicit Android-interface ports.
- Route/session scope: 44 tests passed using the complete production plugin,
  session and capture-handoff code. A scratch-only mutation that selects the
  route before confirmed release fails all five new route tests. Unrelated
  diagnostic, persistence and native boundaries use explicit host ports.
- Capture and route ownership: 20 methods passed on each of Android framework
  API 34 and API 36, for 40 test invocations. The real recorder builder and current
  capture/route-owner implementations are compiled; recorder/audio-service calls
  use framework test doubles and diagnostics use declared host ports.
- Commit-pagination scope: 19 tests passed. The starting source fails the five
  restart-recovery cases; the additional completion guard has a separate failing
  unrelated-query control. These 19 include the earlier 17-case scope.
- Output-limit evidence: five focused cases passed; the unchanged helper fails
  the two new terminal-boundary cases. This compiles the actual production helper
  with real serialization and JUnit; complete provider/Android integration stays
  in the hosted test suite.

The canonical `bash scripts/validate-local.sh fast` gate passed: 1,238 tests
reported, seven skipped, no failures; regex/resource/reference checks passed.
All 24 changed Kotlin files pass ktlint. The complete examined issue cohort was
closed by concurrent work during this repair; a fresh inventory contained zero
open issues. This repair preserves those states and adds precise follow-up
evidence after the source commit.

These scopes are not full Android application qualification. The unchanged
production compiler guard could not verify the required 8,960 MiB of RAM/cgroup
headroom in this local environment, so a full local Android build was not
started. Focused classes are included in the existing bounded early Android CI
step; the full suite, coverage and required aggregate gates remain in force.
Physical ASUS microphone capture, acoustic timing and GPU/NPU execution require
their own observations. Exact-head hosted status and issue actions are recorded
in the accompanying task checkpoint and PR discussion.
