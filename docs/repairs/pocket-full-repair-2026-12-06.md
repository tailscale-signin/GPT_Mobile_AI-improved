# Pocket streaming captions and diagnostic repair — 2026-12-06

## Source and scope

The only open PR at intake was [#2651](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/pull/2651),
`feature/windows-native-benchmark-kit`, at `3a45e9e61682704f2ea4fcb0f8bd3f81755d3910`.
Main was `6435462ac6f306d63b720205a9f2aafc33de1e4d`. The complete open issue inventory
contained 25 issues, #3293–#3317, excluding the PR. There were no open inline PR
review threads at the observed intake. The final pre-publication refresh added #3318,
for 26 open issues; its newly reported memory pause is included below.

The supplied capture is Android 0.9.66.19 (153), revision
`2aa52032895c023867615c14e7eb689e787bb121`, on ASUSAI2501C / Android 16.
Its 2,802 records contain 19 raw errors and 44 raw warnings, with 86 dropped
noncritical records. Its 57 classified incidents are not 57 independent bugs.
No retained fatal exception, ANR or OS exit evidence establishes a process crash.
The capture contains cancelled Pocket prewarming, but no Pocket synthesis or
caption playback. Caption root causes below come from current source and
reproducing behavior tests, not an invented playback trace.

## Pocket caption repairs

Selecting an acoustic timing pack previously hid every SDK-estimated word in
`VoiceCaptionTiming`, even when the aligner was cold, missing, rejected, failed or
late. Multilingual sealed/replayed phrases additionally replaced usable SDK words
with a single phrase span. Both routes could make enabling word timing remove
the live highlights that worked without it.

The reader now keeps available estimated words visible within their actual
presented-audio intervals. The wrapper preserves SDK word cues. Acoustic
corrections retain their queue priority and may correct an estimate only at the
observed audio position. Provenance remains estimated until a measured correction
arrives; fallback does not qualify acoustic accuracy. The live status reports
estimated timing and whether refinement is preparing, unavailable, incomplete or
late.

Compiled or otherwise cue-less Pocket keeps exact source-phrase metadata even
when optional alignment is disabled. No individual word boundaries are invented
for that phrase. A completed source with no SDK cues gets a final phrase fallback
without introducing an overlapping phrase ahead of delayed SDK words.

When optional alignment yields to the speech reserve, the last window could be
discarded permanently because no later PCM callback remained to submit another.
That terminal window can now retry once under the same reserve gate, original
playback and privacy owner, and only while no fresher window exists. Cancellation,
supersession and cleanup retain bounded ownership and audio zeroization. Synthesis
does not wait for this work or alter speech rate. The capture implementation ID is
`pocket-playback-pcm-v12-live-fallback`, invalidating older timing qualification.

## Recognition and execution repairs

The capture shows a Nemotron recognition run accepting 296 audio chunks but
reporting no text. The recognizer's silence deadline set `NO_SPEECH` before
shutdown, which prevented `decoder.finish()` from flushing its buffered tail.
The repaired deadline ends capture, drains accepted PCM and finalizes a healthy
decoder before deciding whether its final transcript is empty. Actual microphone,
native, permission and cancellation failures keep their priority. This fixes the
demonstrated lifecycle defect; the log contains no signal-energy measurement that
could prove the user was speaking during that particular run.

ART twice reported 18,648 code units for the prepared tool-execution coroutine,
above its 16,383-unit compilation threshold. Each prepared call now owns its state
in a dedicated object with separate invocation, result, delivery, cancellation and
settlement phases. Dynamic authority/schema checks, one physical dispatch,
unknown-write reconciliation, Combined accounting and noncancellable settlement
remain intact. The packaged DEX checker now includes every `ToolExecutionBudget`
nested class and continuation, so future method renames cannot omit this owner
from the existing size gate. Packaged size still requires the built APK.

The newly reported #3318 showed a temporary `JavaHeapWorkDeferred` admission pause
being converted to permanent `APP_ERROR` during replay preparation. The runner
now propagates a typed memory pause before provider invocation to the existing
durable memory-wait owner. Once invocation has started, ordinary failure and
no-replay semantics remain unchanged. The existing wait owner still checks
accepted authority, checkpoints, uncertain operations, input identity and task
deadlines before admitting a wait; this repair does not grant automatic replay.

## Diagnostic interpretation

Strict Sherpa numeric model-version records and exact optional FARF logging
configuration/exit messages no longer count as inference failures. Their raw
evidence is retained. Opaque redacted path messages, runtime permission denials,
model failures and fatal events keep their failure classifications.

The two known FastRPC notification-cleanup messages are identified as driver
cleanup requiring confirmation of the same operation's retirement. They remain
actionable; a nearby successful event does not silently resolve an unattributed
native failure. The application does not alter Android/vendor access controls to
remove these messages. Missing optional platform services and ignored scheduler
hints are distinguished from failed app operations by the existing classifier.

Gateway metadata succeeded in this capture while readiness explicitly reported
`SELECTED_MODEL_NOT_LOADED`, and two tasks used the client because their profiles
were unsupported by the Gateway route. These observations do not establish a
network outage or authorize changing the user's selected model/profile.

## Open issue actions

| Issues | Action and boundary |
| --- | --- |
| #3293 | Confirm the already-published typed local-model selection repair (`7df87635b76b509b953025f999b1ab426feb856e`) on the current branch. Missing downloads and incompatible accelerator packs retain concrete guidance; no implicit download or hardware fallback. |
| #3294–#3312 | Confirm the already-published DNS-cause/repeat-history repair at the same commit. Closed DNS causes survive owned history and negotiated diagnostic sanitizers. The redacted reports do not identify the hostname or prove an external DNS service was repaired. |
| #3315–#3317 | Bind the observed latest PR independently of optional review acquisition. Permit immutable comparison/source reads only at the PR base or observed runtime/previous-head baselines from this accepted task. Implementation remains on the current PR head. Preserve creation timestamps in native PR-list projection so multiple open PRs can be ordered by creation. |
| #3313–#3314 | Preserve incomplete capability qualification as partial; repair invalidated-revision recovery guidance so a generic resume cannot mask required cleanup and a new revision-bound suite. Missing capability evidence is not converted into passing results. |
| #3318 | Preserve typed pre-dispatch replay-memory deferral for the existing durable wait owner. Add regressions for refusal before provider invocation and for retained partial output with no replay after invocation. Full runner/coordinator integration remains an Android JVM gate. |

Issue closure follows the user's explicit action-based rule. A closed report is
not evidence that an unreleased build ran on the handset or that all 68 capability
scenarios passed. Each closure links the action and states its verification limits.

## Validation and remaining qualification

The focused host suites passed **347 cases** on their declared source/boundary
scopes. Intake-source controls compile and fail the expected repaired behaviors;
those deliberate failures are not failures of the repaired candidate.

| Scope | Current source | Intake-source control |
| --- | ---: | --- |
| Pocket wrapper, capture, worker, queue and reader | 158 passed | 7 failures in the 62-case focused control |
| Complete recognition lifecycle with explicit capture/native ports | 54 passed | 4 failures in 54 cases |
| Prepared tool budget and lifecycle | 13 passed | New lifecycle and existing identity regressions |
| Native diagnostic classifier | 5 passed | 3 failures in 5 cases |
| GitHub planner, guard and acceptance | 85 passed | 4 failures in 85 cases |
| GitHub immutable revision/recovery | 5 passed | 3 failures in 5 cases |
| Exact native PR projection into the actual planner | 2 passed | Both cases fail |
| Inherited local selection and DNS repeat history | 18 passed | Repairs already present at intake |
| Exact planning catch and actual memory gate | 7 passed | 2 failures in 7 cases |

The task checkpoint records final commands, counts and exact source identities.
The combined `bash scripts/validate-local.sh fast` gate passed: 1,276 Python
tests ran (seven skipped), followed by clean regex/resource checks. All 34 changed
Kotlin files passed ktlint; 264 current receipt source identities match the final
working files. Metadata regeneration keeps the existing 512 KiB runtime map cap
by condensing reviewed prose, without changing the reader or its limits.

Small reproducible host receipts are under
`docs/repairs/evidence/pocket-full-repair-2026-12-06/`.

- Caption regressions compile the actual wrapper, capture, worker, frame map,
  playback queue and reader. They include long incremental UTF-8 replies, replay,
  captions off/on, missing/error/rejected alignment, pause/resume, correction
  priority and the bounded terminal retry. Explicit native/Android boundary ports
  do not establish actual CTC inference or physical audio synchronization.
- Recognizer regressions compile the complete lifecycle owner with documented
  capture/runtime ports. They exercise finalization ordering and failure ownership,
  not the physical Nemotron model or microphone.
- Native diagnostic regressions compile the whole classifier and exact production
  parser declarations. They include controls proving that permission failures,
  unknown messages and fatal events remain visible.
- Planning-memory tests compile the exact catch with the real heap gate and
  classifiers. Complete runner/coordinator and durable scheduler execution remains
  selected in Android CI.
- Focused tool and source-binding tests retain their declared compiled source and
  boundary scope. New and affected classes are selected in early Android CI; the
  full unit suite and existing required checks still run independently.
- The unchanged full Android compiler memory gate refused local compilation
  because cgroup headroom could not be verified. No memory requirement was lowered
  and no refused compilation was started. Hosted Android qualification and a
  physical-device timing check remain separate from host behavior tests.

This change does not claim a merged PR, signed release, repaired external DNS,
loaded Gateway model, flawless acoustic boundaries or complete live capability
qualification.
