# Gateway admission and answer delivery recovery

Implementation lane for GATE-01–05 and ANS-01–06 of the December 13 Intelligence Recovery and Delivery design. Starting source: `39a5dfdaa65fe62572723a5ecf5ea5d938aa4304`. These changes extend the existing run, provider-wait, journal, provider-dispatch and message-publication owners.

## Production behavior

An observed transient Gateway capability admission failure can park the existing task only when its current inference was never dispatched, its accepted authority is still valid, and the durable tool journal is atomically proven unstarted. Current-run tool events, retained remote commands/jobs, output, and uncertain operation evidence reject that wait. The saved wait records the original deadline and exact journal-byte checkpoint. A quota wait before resumed inference retains those original fences. Wakeup revalidates the accepted profile, model, credentials, permissions, task input, run/message fence, deadline and journal. It then forces the existing shared capability caches to refresh and rechecks the route, network epoch and observed runtime before inference can be armed. The existing metadata probe remains the only physical retry owner. No provider/model fallback is added.

TLS, authentication, rejected capability decoding and unverified isolation do not acquire capability-wait authority. A Gateway DNS failure cannot fall through to ordinary provider connectivity recovery. A resumed Gateway that no longer proves capabilities cannot be treated as a direct llama endpoint. The UI distinguishes a saved Gateway capability wait from dispatched inference and from quota or GitHub transport waits.

Gateway-bound waits use checkpoint schema 3, including a later quota wait that retains the original Gateway fence. This version boundary is required because an older schema-2 reader ignores unknown JSON fields: it must reject the entire newer wait rather than resume without fresh capability and journal checks. Current readers reject schema-2 rows containing Gateway scope or evidence, incomplete or conflicting schema-3 bindings, noninitial Gateway modes and unknown newer versions. Ordinary schema-2 provider waits remain supported. The shared schema check is used by both scheduling projection and resume admission; it grants no dispatch authority itself.

Delivery observations preserve the distinction between transformed stream completion, physical provider completion, reasoning, filtered progress, model text, retained text, application/error reports and unattributed output. Physical completion remains unknown unless separately observed; pipeline completion does not manufacture that proof. The bounded local receipt contains counts and identity/digest data, not provider text. A fenced atomic terminal publication attaches its durable body revision and outcome; UI rendering remains unknown. The shared observed-outcome record reports persisted answer/status facts while leaving execution acceptance and verification independent.

Existing saved-answer, queued-result and workflow-buffer delivery remain first. After an actually empty completed round, the runner can reserve at most one answer-only synthesis in the existing durable tool journal. It requires settled successful retained evidence, no pending or uncertain operation, remaining accepted rounds/time, the original owner, and an explicitly supported dispatcher. The same original provider/model is opened with both client and Gateway tool permissions disabled. Opaque Gateway, custom, local and free-provider protocols remain ineligible for this optional path. The synthesis gets one physical request and inherits the parent budget; it cannot reopen optional review, output continuation or tool repair. Any returned tool call is rejected before execution. An unsupported, exhausted or still-empty path publishes an explicit incomplete outcome and retains prior work.

The existing transaction still makes terminal publication once. A duplicate or stale compare-and-swap returns false without another write; a receipt can identify the original durable answer. An empty body cannot be committed as successful completion. Fatal termination and failed storage retain the earlier checkpoint semantics and do not claim that a terminal record was written.

## Acceptance mapping

| Row | Production owners and behavior | Focused regression / remaining gate |
| --- | --- | --- |
| GATE-01 | `gatewayCapabilityWait`, `ProviderWaitStore.deferRunningResult`, existing INITIAL wait; original deadline and older journal effects checked | `GatewayCapabilityWaitTest`; full `ProviderWaitRecoveryTest`/Room lifecycle remains hosted |
| GATE-02 | Existing `GatewayControlNegotiation` and `GatewayAPIImpl` caches; existing two-attempt `LocalEndpointConnectionPolicy.probe` unchanged | `GatewayCapabilityResumeNegotiationTest` executes ten concurrent waiting observers; added real `MockEngine` case in `GatewayCapabilityDiscoveryTest` remains hosted |
| GATE-03 | Existing profile/policy/permission/input and owner fences; preserved journal bytes; fresh network/runtime check before arming inference | `GatewayCapabilityWaitTest`, `GatewayCapabilityResumeNegotiationTest`, tool checkpoint regression in dependency `43ec04e`; full process/restart gate remains hosted |
| GATE-04 | Typed eligible transient causes only; no TLS/auth/decode/isolation recovery and no direct-route downgrade | `GatewayCapabilityWaitTest`, `GatewayCapabilityResumeNegotiationTest` |
| GATE-05 | No new fallback; original selected dispatcher and accepted constraints retained; distinct progress-only Gateway wait label | `AnswerOnlySynthesisDispatchTest`; `ProviderWaitScheduleTest` added kind/deadline case; device presentation remains unexecuted |
| ANS-01 | `AnswerDeliveryObservation` → stream `ApiState.Notice` → existing reducer timeline → `AnswerDeliveryReceipt` → atomic publication | `AnswerDeliveryReceiptTest`; no renderer acknowledgement is invented |
| ANS-02 | Existing `QueuedAnswerRecovery`, saved segment/checkpoint and `IntelligenceWorkflowSession` candidate/buffer delivery preserved ahead of new synthesis | Whole workflow regression suite executed; existing `QueuedAnswerRecoveryTest` remains full Android gate |
| ANS-03 | `AgentRunner.recoverRoundWithoutCalls`, durable `ToolBatchCheckpoint.tryReserveAnswerSynthesis`, `AnswerOnlySynthesisScope`, same-route dispatcher with `withoutTools`, single inherited physical request | `AnswerOnlySynthesisDispatchTest`; updated `AgentRunnerEmptyAnswerTest` and `GitHubTaskRecoveryTest` remain full-runner hosted gate; actual checkpoint behavior tested by tools lane |
| ANS-04 | Existing fenced `finishRunningWithMessage`/`commitFinishedMessage` transaction adds bound receipt and rejects empty completion; same status is not rewritten | Added `AnswerDeliveryPersistenceTest` requires Room/Android; portable receipt tests executed; fatal/storage behavior retained |
| ANS-05 | Durable terminal receipt is independent of a UI draw; original message/run fences retained | Portable receipt negative owner/body checks executed; existing startup and queued-result tests retained, no prompt resend or startup changes in this lane |
| ANS-06 | Reasoning/progress/report/retained/unattributed counts are distinct from model-answer bytes; outcome projection does not certify acceptance | `AnswerDeliveryReceiptTest` negative report/progress regression, existing acceptance owners unchanged |

## Qualification

Receipts under `docs/repairs/evidence/intelligence-gateway-answer-2026-12-13` bind every compiled whole source, exact declaration slice and declared port to SHA-256. The host suites are deliberately scoped. Their counts overlap and must not be added into an independent-test total.

- Gateway wait, fresh shared negotiation and answer-delivery helper suite: 10 tests.
- Gateway schema migration follow-up: 14 tests, including the same 10 and four new actual checkpoint serialization/version/fence tests; the updated receipt is separate and does not qualify Room or WorkManager.
- Whole selected-provider dispatcher/reasoning suite, including two new answer-only route/constraint tests: 58 tests.
- Whole intelligence workflow, answer/output wrappers, active controls and journal suite: 56 tests.
- Kotlin formatting and diff whitespace checks are separate checks, not execution proof.

The full Android build, Room transaction tests, full AgentRunner tests, WorkManager/process recovery, actual HTTP MockEngine integration, target ASUS device/Windows Gateway replay, and live provider qualification are not established by these host receipts. Root owns exact integrated-head CI and all release gates. This lane neither pushes nor publishes.

## Integration

The shared outcome and journal contracts originate in `b55c19a`; the atomic unstarted-journal capture API and further tool recovery verification are in `43ec04e330bd9c1a4fc1234d676c26a27d74250c`. Privacy source-context arguments use the diagnostics/privacy lane's `ConversationPrivacyContext` API. New optional observation fields default to unknown/absent; newer observed-outcome JSON is preserved and never grants authority. Gateway recovery authority uses the explicit wait-schema version boundary described above. No database table or additional scheduler is introduced. Generated architecture/navigation maps and the final release scope are updated only by root after integration.
