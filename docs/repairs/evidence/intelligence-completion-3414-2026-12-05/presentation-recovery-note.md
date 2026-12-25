# Presentation, freshness and scoped recovery implementation

## Binding and ownership

- Repository: tailscale-signin/GPT_Mobile_AI-improved.
- Working branch: feature/windows-native-benchmark-kit (parent PR #2651).
- Implementation base SHA: 8e49f5cf9e09f39162f2dfc7b9d1917a053a686d, initially clean.
- PR target: main. Root owns live head/base reconciliation, generated references, broad/hosted validation and publication.
- This agent made no changes to AgentRunner.kt, ChatRepositoryImpl.kt, generated maps, workflows, release scope or repository documentation, and made no commits or pushes.

## Implemented behavior

1. `GitHubAssistantPresentation` is a pure typed presentation boundary. It decodes one exact standalone `message.part.v1`/`type=text` object containing only schema/type/text. It rejects nested container shapes before JSON allocation and bounds candidate envelopes to 65,536 characters. Unknown/malformed/extra-action objects retain their bytes. Decoding produces text only; existing control guards still reject an unparsed tool frame and no ToolCall is created.
2. Paragraph handling preserves requested JSON/code/schema examples and explicitly requested plans, fenced/quoted/indented examples, unknown envelopes and mixed plan+observation prose. Conservative standalone future-tense reading/inspection progress is removed from substantive candidates, deduplicated and separately published only with a known MODEL_TEXT owner. Literal progress tags in explicitly requested structured text bypass the progress parser and preserve exact streaming bytes.
3. `GitHubOutputContinuationSession` applies presentation projection only after the complete logical response boundary, so an envelope split across output-length continuations retains its partial bytes until completion. Private saved-page reads remain untouched. New state_scope/resume_scope/next_action_scope fields explicitly say PROVIDER_OUTPUT; task_acceptance_source=ENGINEERING_ACCEPTANCE_LEDGER and task_completion_evaluated=false preserve the distinction from task completion.
4. `GitHubReportFreshness` and the renderer retain a separately reverified historical value/time only when the existing verifier returns HISTORICAL for the same receipt, pointer, semantic type and valid observation timestamp. The original current-state claim remains STALE, claims_verified/completion eligibility are unchanged, and the historical display is stored outside acceptance claims. Missing/revoked/unknown/future-clock evidence cannot become a historical verified observation through this path.
5. A complete valid required-criterion claim-index mapping emits refresh_scope=COMPLETE_REQUIRED_CLAIM_MAPPING and refresh_required_receipt_ids. This affects refresh scheduling only. Missing/malformed maps preserve the conservative legacy scope. The execution-continuation owner integrates validation of this native subset against independently collected stale receipt IDs.
6. `GitHubReportRecovery` supplies closed missing-resource/next-action descriptions for saved-page notes, rejected tool arguments, missing authorized capability, required context capacity and acceptance proof/mapping. It does not grant retries or tool authority. Approval, real budget and existing extraction recovery owners keep their precedence. Report state/resume fields explicitly identify TASK_ACCEPTANCE, not provider output.
7. `GitHubPartialReport` includes retained observation timestamps in receipt citations.

## Shared wiring confirmed read-only

Root has applied:
- `GitHubVerifiedSession.verificationRequests`: candidate(draft,task) before draftExcerpt and catalog ranking; candidate_role=UNVERIFIED_ANSWER_TEXT and explicit receipt-only claim policy. Missing diagnosis/closure proof is distinguished from retained issue identity.
- `ChatRepositoryImpl`: GitHubOutputContinuationSession.userRequest receives the accepted task or effective GitHub task.
- `GitHubExecutionContinuation.staleReceiptIds`: assigned to tool_contract_repair; agreed native marker, valid distinct nonblank subset of independently collected STALE IDs, conservative fallback otherwise. Verify final owner result before claiming integrated coverage.

## Files changed by this agent

Production (under app/src/main/kotlin/dev/chungjungsoo/gptmobile):
- data/agent/GitHubAssistantPresentation.kt (new)
- data/agent/GitHubPublicProgress.kt
- data/agent/GitHubOutputContinuationSession.kt
- data/agent/ToolControlOutput.kt
- data/github/GitHubReportFreshness.kt (new)
- data/github/GitHubReportRecovery.kt (new)
- data/github/GitHubEvidencePolicy.kt (rendering/recovery only; verifier and acceptance predicates unchanged)
- data/github/GitHubPartialReport.kt

Tests (corresponding app/src/test/kotlin package):
- data/agent/GitHubAssistantPresentationTest.kt (new)
- data/agent/GitHubPublicProgressTest.kt
- data/agent/GitHubOutputContinuationSessionTest.kt
- data/github/GitHubReportFreshnessTest.kt (new)
- data/github/GitHubReportRecoveryTest.kt (new)
- data/github/GitHubEvidencePolicyTest.kt

## Executed validation

- Portable behavior suite: **26/26 passed** using Kotlin 2.4.20 / JUnit 4.13.2 after final formatting. Exact source hashes, commands and scope are in `/tmp/gptmobile-audit-3414/presentation-recovery-validation/receipt.json`; compile/JUnit logs are alongside it.
- It compiles whole presentation/progress/freshness/recovery production helpers, whole tests and PublicProgressParser owner. Only the exact OutputLineage and TextDelta declarations are selected from their larger source owners. This is explicitly not a full Android/output-session/verification-policy integration run.
- `ktlint --format` on the 14 owned source/test files completed with exit 0; log `/tmp/gptmobile-audit-3414/presentation-recovery-ktlint.log`.
- `git diff --check` completed with exit 0 at the final local review.
- Reproducible portable driver: `/tmp/gptmobile-audit-3414/run-presentation-recovery-tests.py`.

## Hosted integration gates prepared

- `GitHubOutputContinuationSessionTest.completedPresentationSeparatesProgressAndScopesItsCheckpointWithoutClaimingTaskCompletion`
- `GitHubOutputContinuationSessionTest.presentationEnvelopeSplitAcrossOutputContinuationsIsDecodedOnlyAtTheCompleteBoundary`
- `GitHubOutputContinuationSessionTest.decodedPresentationControlTextStillCannotDispatchATool`
- `GitHubEvidencePolicyTest.staleCurrentClaimsRetainHistoricalValueAndTimeWithoutPassingAcceptance`
- `GitHubEvidencePolicyTest.savedPageFailureNamesTheMissingReaderResourceInsteadOfClaimingCallExhaustion`

These production integration tests have been added but were not executed by this agent; root owns the actual Android/CI gate. No live provider/device qualification or formal completion promotion is claimed from the portable suite.
