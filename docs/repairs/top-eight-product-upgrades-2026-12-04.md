# Top-eight product improvements

## Scope and source

This change implements the eight accepted review recommendations on PR #2651,
`feature/windows-native-benchmark-kit`, starting from
`7fa9fc40839dfa108fd672d1d5eed29aeb2efbcc`. The integration base is
`6435462ac6f306d63b720205a9f2aafc33de1e4d` on `main`.

Project/document workspaces and an About This Response inspector were explicitly
excluded. Existing authority, replay, memory, CI, signing and publication gates
remain in force. The candidate remains Android 0.9.66.19, build 153.

## 1. Dependable saved task recovery

Saved provider waits now wait for WorkManager's enqueue acknowledgement and then
recheck the message, run and wait fence before reporting successful reattachment.
The workflow recovery card observes the live unique-work state, matched to the
saved run/fence/deadline. A saved timestamp cannot establish scheduler ownership.
Missing ownership offers Schedule resume; unknown observations remain unknown.
Approval, unavailable evidence and uncertain-operation reconciliation take
precedence over automatic continuation. Existing task criteria, finite allowances,
budget renewal and no-replay checks continue to control execution.

Main entry points: `ProviderWaitReattachment`, `ProviderWaitOwnership`,
`GitHubTaskRecoveryStatus` and `GitHubWorkflowExecutionPanel`.

## 2. Candidate readiness and delivery

The Builds tab can pin the selected branch's immutable commit for the current
visit. Refresh reads checks for that same commit and observes the branch before
and after the request. A moving branch is shown explicitly; choosing its newest
commit requires the dedicated Use latest branch as candidate action.

Check inventory completeness, check/status source identity, and matching PR
repository/branch/head are required for the corresponding observations. Empty,
partial, skipped and unavailable checks remain distinct. The card separately
describes implemented source, check evidence, PR merge state, loaded publication
metadata and the installed app's reported source. Successful CI cannot imply
publication or installation. Stable/prerelease filters leave workflow previews
under their existing separate source. Existing APK verification is unchanged.

The candidate pin is visit-scoped, not a remote release lock. Current review,
signing, provenance and publication gates must still run. Build and context DTOs
and retrieval tokenization are separated from larger transport/retrieval classes
without changing their wire identities.

Main entry points: `GitHubBuildCatalog.candidateReadiness`,
`GitHubReleaseCandidate`, `ReleaseReadinessCard`, `GitHubBuildsViewModel`.

## 3. Tool Health and targeted repair

Tool Health extends the existing encrypted per-profile registry and its execution
events. It displays successful/failed execution history, current contract
identity, and additions/removals/contract or metadata changes across the two
retained verified inventory generations. Discovery or admission checks are
labelled separately from real execution success.

A repair refreshes only the selected source under its exact current authority.
Connection settings remain accessible, and observed backoff controls when the
refresh becomes available. No new registry, credential store or database schema
is introduced; a history receipt does not grant tool access.

Main entry points: `ProfileToolInventoryChanges`, `ProfileToolHealthPresentation`,
`ProfileToolHealthSheet`, `ProfileToolIntelligencePanel`, `AgentToolResolver`.

## 4. Change-impact preview and better context candidates

The proposal review can inspect dependencies and test candidates through the
existing phone or Gateway repository map. Evidence must match the selected
repository and proposal SHA. A branch change invalidates the preview. Unindexed
seeds, unresolved relationships, result caps and partial source coverage remain
visible. Existing Gateway JVM call-index evidence is reused only when its
qualified source identity matches. Suggested tests never mean executed tests.

The preview explains retained paths and caps a request at the first 20 proposal
paths and 60 displayed candidates, with an explicit notice when more paths need
inspection. Local semantic ranking can now include up to 12 retained reference
neighbors before diverse sampling, within the existing 48-summary bound. Exact
declared names are retained separately from normalized lexical search terms so
camel-case and multiple declarations connect to their actual references. Legacy
catalogs without exact names cannot invent these relationships. It does
not perform an eager repository read or establish compiler authority. Nonlexical
summary matches retain their own reason in the prepared context.

Main entry points: `GitHubChangeImpact`, `GitHubChangeImpactPreview`,
`GitHubHybridRanking`, `GitHubTaskContextBundle`.

## 5. Benchmark setup, recovery and repeatability

The primary benchmark overview now offers metadata-only Check setup and shows
planned cases, schema/setup probes and request expectations before starting.
Time/request/cost observations come only from a compatible qualified prior run;
unknown values remain unknown. The overview retains the primary setup failure
and links to the existing current-suite retry. Correcting the profile settings
keeps this repair action available; the prior failure remains labeled as a saved
result from an earlier configuration. Same-test repeat restrictions are unchanged.

Repeat same test creates a new explicit request using the original frozen plan.
Profile configuration, suite, adapted case manifest, rotation and execution
policy must match. Comparison additionally checks app, device/runtime where
applicable, loading/cache conditions and qualified scores. Historical or
incompatible results cannot become a controlled comparison.

Main entry points: `BenchmarkOverviewPresentation`, `BenchmarkOverviewCard`,
`ProfileBenchmarkViewModel`, `UnifiedProfileBenchmarkPanel`.

## 6. Live caption timing health

Voice Setup displays current/last playback caption observations, including
on-time, late and expired acoustic cues. Replay and route changes isolate the
measurements, and the existing route-calibration controls can be reset. Numeric
health observations join the existing performance export without transcript text.
The observer does not modify PCM, playback speed or the acoustic alignment
algorithm. Missing or heuristic timing does not become measured acoustic timing.

These measurements do not qualify Portuguese/Azores pronunciation or handset
caption accuracy. Those still require the existing speech and device acceptance
procedures.

Main entry points: `VoiceLiveCaptionHealth`, `VoiceCaptionHealthPanel`,
`KokoroVoiceOutput`, `VoicePerformanceExport`.

## 7. Optimize for this phone

Missing thermal or memory readings remain unknown/null. Optional preparation,
delegation and comparison trials wait when telemetry cannot establish admission,
including when available memory is unknown;
ordinary explicit inference retains its existing severe-heat and memory checks.
The reviewed optimization setup shows the model, candidate processors, context,
trial count and bounded time before starting. Comparing additional processors
requires an explicit choice. Starting rechecks profile, artifact and runtime
identity rather than reusing a stale preview.

Measured/qualified results bind to exact device, firmware, model artifact and
runtime configuration. GGUF offload-layer count is now part of the evidence key;
older records without this identity cannot qualify a new offload configuration.
Explicit backend choices remain intact.

Main entry points: `DeviceHardwareState`, `PhoneOptimization`,
`PhoneOptimizationPanel`, `LocalRuntimeSettingsViewModel`,
`RuntimeEvidenceIdentity`.

## 8. Consistent progress and recovery presentation

Ordinary and Combined chat retain the latest public substantive finding above
current activity. Saved run states distinguish waiting, interrupted, partial and
completed work; durable state cannot invent a successful answer. Expanded history
is retained. Research uses the same compact heading and an attempt-scoped receipt
history while preserving its existing safe retry/reconciliation actions.
Benchmark, recovery, preparation, tool repair and release cards use explicit
current activity, outcome and next-action wording. Private reasoning and provider
internals are not exposed as progress.

Main entry points: `TaskProgressPresentation`, `TaskProgressHeading`,
`UniversalChatActivityFeed`, `ResearchProgressPresentation`.

## Verification and remaining qualification

Focused host JVM regressions compile the changed production logic with explicit
platform/domain dependency ports where Android is required. They cover source
identity, stale results, interrupted ownership, schema changes, controlled
benchmark repetition, unknown telemetry and real PCM-queue caption observation.
The companion task checkpoint retains production source hashes and the declared test boundaries. At the original integration commit `f9304322`, all 207 focused test executions passed: release/impact/retrieval 24, catalogue transport 14, recovery/tool health 33, voice/phone 72, benchmarks 26, and chat/research progress 38. The canonical fast gate passed 1,206 tests with seven environment-dependent skips, and all 99 changed Kotlin files passed ktlint.

A follow-up integration review after `fa872812` corrected exact-name reference
expansion, unknown-memory admission for optional work, and benchmark repair
after settings changes. The production parser/catalog/ranking suite passed nine
tests, and the production admission suite passed six tests. Restoring the old
reference-matching algorithm reproduced the new regression failures. The added
full-panel Compose transition regression requires hosted Android execution.
Source hashes and test boundaries are recorded in the companion checkpoint.

Hosted catalogue run `47461561764` at `1f2bfa6a` exposed a test-clock race in the
concurrent candidate-read fixtures. Their virtual admission deadline could expire
while MockEngine completed work on a real IO thread. Repeated unchanged host
execution reproduced both affected cases; a scratch diagnostic copy identified
the queued-request deadline as the cause. The correction shares each test's
virtual clock with its mock HTTP engine and isolates the default request scheduler.
It retains the production concurrency and deadline and exercises the third queued
evidence read. Before the concurrent ETag update, the corrected 14-test host suite
passed 100 bounded repetitions (1,400 executions of those same tests) with no
failures and an independent 14-test rerun.

Concurrent commits `5eaa361e` and `7302c2d9` additionally make fresh candidate
reads unconditional by omitting cached ETags. Both commits are preserved, and
the combined test asserts two unconditional branch observations, the queued
evidence read and pinned source identities. Ordinary catalogue caching remains
unchanged. All 14 catalogue tests passed against the reconciled production source,
and both changed Kotlin files passed formatting. Reconciled production/test hashes
and host-port boundaries are recorded separately in the companion checkpoint.
Hosted catalogue/APK workflow `47465511919` then passed all 37 tests at
`58c69383`. This result does not qualify the remaining full Android checks.

During qualification of `58c69383`, the release unit-test log stopped advancing
after the final `RunToolAdmissionSnapshotTest` case. A bounded host reproduction
identified a non-terminating loop exercised by the existing saved-page capacity fixture:
the note fitter repeatedly counted its appended ellipsis, so a one-code-point
prefix plus ellipsis could never shrink further when the source envelope could
not fit. The hosted job was still in progress when this was diagnosed; no hosted
failure or full-suite result is inferred from that observation.

The correction halves a counter initialized from the original note and takes each
prefix from that original text. It reaches the ellipsis-only form while retaining
Unicode code-point boundaries, exact source receipts, replay admission limits,
append validation and the existing first-usable/original fallback. The companion
checkpoint records the bounded negative control and source-bound host evidence.
All four capacity regressions passed against the complete production fitter and
receipt validator; unused surrounding runtime boundaries use explicit throwing
ports. The cases cover impossible source capacity, a small positive allowance,
Unicode prefixes and fitting across multiple rows. Formatting and independent
review passed. The corrected combined revision requires fresh hosted qualification
before merge.

The production Android memory preflight returned UNKNOWN on this host: 8,517,058,560
bytes MemAvailable, unverified cgroup headroom, and a required 9,395,240,960 bytes
(8960 MiB). The gate was not lowered and no full Android compilation was started.
Full Android/Compose/WorkManager/SQLite execution, native handset timing and fresh
live-provider benchmark qualification remain separate gates. No merge, APK
publication or installation is established by these source changes or host tests.

For handset acceptance, exercise process restart and provider-wait rescheduling;
check stable/preview selection and a moving candidate branch; refresh one tool
source after a contract change; inspect a partially indexed proposal; perform a
fresh benchmark and an identical frozen-plan repeat; compare repeated playback on
speaker and Bluetooth; and review/start a phone comparison after changing its
profile. Confirm stale views rebind, unavailable measurements remain explicit,
and saved outcomes remain available after navigating away and back.

The bounded feature map contains 71 reviewed features. To retain its existing 512 KiB reader limit, 108 supplementary navigation references unchanged from the task starting head moved to the existing source-bound archive. Every feature, routing fixture, invariant, source file and test remains; this task's changed sources stay in active navigation.
