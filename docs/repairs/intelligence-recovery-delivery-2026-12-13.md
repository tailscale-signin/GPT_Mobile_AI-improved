# Intelligence recovery and delivery patch

This patch implements the December 13 recovery design against the existing draft PR #2651. It addresses the sixteen retained reports #3739–3754 without converting their missing evidence into conclusions. The implementation starts from `39a5dfdaa65fe62572723a5ecf5ea5d938aa4304`; the integration checkpoint records subsequent concurrent commits, verification and publication separately.

## Behavior

Tool effects now have an explicit contract independent of whether results may be shared. Only trusted read operations can participate in bounded read recovery. Successful members of a multi-engine search remain available while an eligible failed member consumes another allowance from the original run. An aggregate can retain useful read results while one member still requires reconciliation. Explicit reconciliation debt blocks repeat dispatch through both the runner and provider-native callbacks, including calls prepared before the first result settles. A failed or unanswered mutation retains its original receipt and reconciliation obligation. A later local refusal has its own attempt identity and cannot retrospectively classify the earlier operation as unsent.

The existing tool checkpoint owns dispatch claims, retry lineage and the one answer-only synthesis reservation. An observational projection records dispatch, acceptance, effect, recovery, completion and delivery independently. The projection grants no execution or budget authority. Legacy checkpoints retain unresolved receipt and journal debt. Unknown future projections remain preserved, and unsupported versions cannot become permission to execute.

Gateway capability recovery uses the existing durable provider-wait queue. An eligible, known-unsent capability failure can pause within the original deadline and accepted controls. Resumption requires current ownership, privacy authority, profile and route identity, network state and runtime readiness. The existing metadata probe retains ownership of its bounded attempts. TLS, authorization, malformed capability data and isolation failures remain explicit failures. Gateway-bound waits use schema 3 and retain their binding through later waits; downgraded or conflicting checkpoints cannot resume. The task does not silently change model, endpoint or account.

Answer delivery first checks saved content and settles existing output. A remaining eligible interruption may reserve one no-tools synthesis through the original run owner. Persistence and rendering are separate observations: a committed background reply is available, but is not described as rendered. A normal or recoverable terminal path commits its answer or truthful partial/waiting status with the fenced run outcome. Tool results carrying explicit reconciliation debt keep both ordinary and provider-internal execution partial even when the model supplies answer text. Fatal VM, process and storage failures preserve earlier checkpoints and do not claim successful final delivery.

Diagnostic producers acquire bounded processing admission before formatting, redacting or traversing their payload. Safe input boundaries, UTF-8 output limits, aggregate JSON traversal limits and shared concurrency limits cap retained work. The existing memory-pressure owner selects normal, constrained or emergency behavior. Fatal reporting uses a minimal nonrecursive path before delegating to the installed fatal handler. Privacy authority is explicit through logical work and is checked at the physical transport boundary; a failed context installation is not interpreted as unrestricted work.

Voice recovery distinguishes input-policy silencing, another internal owner, unconfirmed physical release, permission denial, system mute, route interruption and unknown causes. A granted output focus is not proof that microphone input is available. Model epochs, voice-session generations and capture attempts have separate names and observations. Silenced input stops its automatic reopen loop; the user can retry after resolving the input condition. Transient pre-PCM recorder faults retain their existing one-retry limit. Physical release fences still prevent another owner or a stale callback from releasing a newer recording.

Voice status retains the typed recovery cause while preserving the chat and any reviewable dictated draft. Status text describes waiting, release uncertainty or the required permission/route action. It does not claim recording or replay a prior message simply because another recorder was created.

## Incident identity and recurrence

Each report retains its UUID. The new bounded episode observation contains a process-session digest, an evidence-derived operation/capture digest, a current-attempt digest, a recurrence-signature digest and the basis for correlation. A versioned checkpoint projection can link an original uncertain operation with a later local refusal while retaining different current attempts. Unsupported projections are not interpreted.

Without a run/operation or typed capture identity, the episode basis is `UNAVAILABLE`. Adjacent crash timestamps do not prove a cascade. Repeated exception signatures group investigation but do not establish duplicate reports, repair, successful execution or shared ownership. The bounded correlation history reports counts only within the same build/commit and retained history.

Administrative issue closure remains separate from source implementation, executed regression evidence, exact-build device verification and publication. Existing repair-verification records retain these distinctions.

The Android reporter and Python issue service share closed enum, hash and typed-counter validation for `VOICE_CAPTURE_RECOVERY_V1` and `INCIDENT_EPISODE_EVIDENCE_V1`. Native GitHub reporting declares support. A configured external reporting service must advertise support before accepting the new approved payload; release readiness checks preserve this deployment boundary.

## Verification and evidence limits

The immutable incident corpus is at `app/src/test/resources/intelligence-recovery/incident-corpus-v1.json`. It contains all sixteen original public issue bodies and approved report attachments from reported build 153, commit `d971e5c7d9330bb41700c875a39417d3cb4baa1c`. Each body is checked against its retained SHA-256; parsed reports must equal their attachments. The corpus is original evidence, not a successful reproduction of the faults.

Focused host harnesses compile current production owners with pinned, checksum-verified compiler/runtime dependencies and explicitly declared platform ports. Their receipts record whole-source hashes, any extracted source-slice hashes, dependency hashes and test output. They do not establish Android `AudioRecord`, Room, JNI, actual handset memory behavior or live-provider performance. Full Android compile and tests remain in canonical CI.

The voice capture harness covers capture ownership, policy silencing, explicit retry, physical retirement, stale callbacks, typed generation namespaces and episode observations. The session harness covers the full voice-session owner, retained drafts, caption/playback behavior and recovery UI state. Diagnostic, tool, Gateway and answer harnesses cover their production owners with fault injection; their concrete executed results are recorded in the integration evidence and task checkpoint.

`scripts/qualify_intelligence_recovery.py` validates the corpus and summarizes matched trial observations. It requires a fixed case denominator, exact source SHA, corpus digest, model/route/accepted-policy digests and a single observation environment. Host injection, physical handset capture, Windows Gateway capture and live-provider capture cannot be pooled. Missing cases remain missing. First-pass success and recovered success have separate counts. `PARTIAL` and `WAITING` are not task success. Unknown latency or cost is not zero. Broken privacy, mutation, deadline or ownership invariants and unsupported success claims fail the observation.

This measurement reader does not grant release approval, invent device results or establish improvement without matched baseline and candidate trials. Four committed case manifests specify the separate denominators. Their `NOT_A_RESULT` marker is intentional.

## Concurrent integration and CI corrections

The draft publication at `b69d170d71549040f7c3c0809ef71006faf60eaa` is preserved together with subsequent concurrent changes through `a02b8e83a3237cf84a7d551d9621df01e952fb91`. These include structured answer verification and benchmark reporting. The exact latest head must still pass hosted verification before merging.

An integrated structured-answer regression discarded the final JSON response when an internally handled tool event and final text arrived in the same provider round. The correction validates the final buffered text after the last internal tool boundary, preserves original tool receipts and distinguishes external tool rounds. It does not acquire an additional rewrite owner. Malformed or incomplete output retains its partial/error outcome. Five new regressions failed against the unchanged owner; all 130 owner-suite tests pass with the correction. This is scoped host evidence, not an Android Runner or physical-device result.

The pure report renderer now loads signing dependencies only when constructing or using an authenticated publisher. An isolated Python process without site packages accepts all sixteen retained incident reports while authenticated publication still requires `cryptography`. The 11 qualification tests and a separate 151-test incident/signing suite pass. Signing is not stubbed or made optional.

The required secret-history fixture now includes the production scanner's import closure. A closed registry independently reproduces 360 public metadata declarations from immutable published source objects, pinned dependency archives, retained public header bytes and numeric recipes. Exact inventory paths, matched fields and public values are checked with altered-path/value/field and neighboring-credential controls. No new checksum-shape or directory-wide exemption is introduced. Each of 3,945 scanner controls has an independent root commit and exact expected rule, path, line, redaction and finding count. All 683 earlier controls remain present. An executed comparison established equivalent results for those controls before adopting the batched scanner process; the history options and existing deadlines are unchanged.

The complete local wrapper passes its three history-integrity scenarios and all scanner controls, then correctly fails on 115 historical occurrences of two unresolved records. The separately frozen CI ref inventory includes 792 remote branches, 252 tags and the exact PR merge commit, and its baseline contains 3,199 findings. Of these, 3,026 bind to verified public metadata and 173 occurrences refer to the same two unresolved records. Counts from these different ref scopes must not be substituted for one another.

The unresolved records are the `repository_provider_access.py` checksum in a retained December 12 host receipt and the static failure-replay fixture's `failureKey`. Their original source bytes or generating recipe have not been recovered. Both remain actual negative scanner controls and remain release blockers. The patch does not classify them as harmless, suppress them, rewrite their history, or claim that administrative issue closure resolves them.

The exact concurrent implementation and evidence paths are included in `release-scope.json`. The existing scoped qualification, device limitations, signing requirements and publication workflow remain in force. The task checkpoint and correction evidence record source implementation, host results, history blockers, current-head CI, merged-main checks and publication independently.

## Target-device and live-route qualification

The required physical cohort is the affected ASUS Android 16 handset, its actual Windows Gateway and the selected real provider routes. Record the candidate source SHA, signed APK digest, installed APK identity, Gateway executable/package digest, model identity, accepted policy identity, route/account scope digests and the original task deadline before running each cohort. Retain the corresponding after-run identity to reject an app update or route switch during collection. Existing device, Gateway and provider validators retain their authority.

Use the existing trusted `Android device validation` workflow only on its configured `self-hosted, android-device` runner. The app's instrumented tests, device properties and signed artifact checks must come from that run. The local host harness must not be relabeled as this workflow or as physical ASUS evidence. When a physical runner, installed candidate or selected live route is unavailable, record `NOT_RUN` or `NOT_QUALIFIED` with that reason.

For the handset cohort, exercise first capture, policy-silenced input followed by explicit retry, route change, process restart, protected-chat restoration, background answer availability followed by reopening, and bounded diagnostic work under measured memory pressure. Verify no old dictated message is resent, no stale owner releases the current recorder, partial drafts remain reviewable and diagnostic exports exclude protected text. Do not induce an OOM on an unrelated application or claim that a host-injected allocation failure reproduces the reported heap exhaustion.

For the Windows cohort, run capability admission offline and then online within the original deadline. Repeat after authentication revocation and route changes; these must remain blocked rather than resume under new authority. Exercise an uncertain operation using a controlled idempotent test resource and verify that reconciliation uses its original key, request digest, service/account identity and observation window. No real user mutation should be used as an uncontrolled retry probe.

For the provider cohort, retain successful search members around a transient failed read, interrupt an actual response stream, and verify answer-only synthesis serializes no tools. A successful trial requires persisted visible answer content and settled side effects. Record first-pass and recovered results, elapsed latency and reported cost separately. Preserve missing upstream cost as missing.

The committed manifests are:

| Environment | Manifest | Cases |
| --- | --- | ---: |
| Host fault injection | `host_fault_injection-cases.json` | 24 |
| ASUS physical capture | `physical_device_capture-cases.json` | 7 |
| Windows Gateway | `windows_gateway_capture-cases.json` | 4 |
| Live provider | `live_provider_capture-cases.json` | 4 |

The counts specify measurement cohorts, not the number of JUnit tests. A test-suite pass does not fill these trial rows automatically.

## Integration, rollout and rollback

All edits are integrated into the current draft PR branch after fetching and preserving concurrent commits. Remote publication uses an expected-head lease. A rejected lease requires a new fetch and reconciliation; no force push is permitted. The review gate must identify the current head and base before marking the PR ready or merging. Required verification, Kotlin analysis, merged-main checks, signing and publication remain owned by the repository's existing workflows.

Introduce read-member recovery through its immutable accepted `SearchMergePolicy` option. The option is captured with policy/cache identity; a control change cannot grant a running task additional permission or reset its deadline. Passive policy comparison produces observations only. New optional synthesis remains restricted to routes with explicit no-tools serialization support. Unsupported Gateway, local or custom routes keep their existing safe delivery behavior.

Rollback disables new recovery admission for future accepted runs while retaining durable journals, uncertain-write receipts, answer reservations and existing waits. It must not downgrade a schema-4 checkpoint into a reader that discards safety fields, erase an unresolved receipt, clear answer delivery fences or reset accepted run budgets. Preserve diagnostic code/protocol compatibility for any reports already approved by the user.

Publication is complete only when the designated release exists with the expected source, version, signed assets and verified checksums. The task checkpoint records publication separately from implementation and CI. Physical target qualification remains an independent claim even after a scoped signed release is published.
