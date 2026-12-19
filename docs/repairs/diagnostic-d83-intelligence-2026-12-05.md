# D83 intelligence repair

This change implements the eighteen findings from diagnostic capture
`d83ac0bd-cc5d-41ff-836d-239c924aafe1`. The captured installation reported
`e4eceb0e1c57dd45cdb07f9c3fef3a4c5ea70baf`; implementation began from PR #2651
at `d6259e4acee530b5fd3f3d6bc023642f5373334a`, with main at
`6435462ac6f306d63b720205a9f2aafc33de1e4d`. The concurrent compiler repair
`9b023902d3caedc874ddd4235f80bb31acf740fb` and task-scoped/source-recovery follow-up
`cefd285e79890eb9a969f341b05cc946e3e32e83`, followed by acceptance-checkpoint
and report-compatibility repair `c2d4fa4a76f97fdf117baa4bd525f66509d7f7f2`, are preserved. The machine-readable
checkpoint is `diagnostic-d83-intelligence-2026-12-05-task.json`.

## Implementation map

Paths below are under `app/src/main/kotlin/dev/chungjungsoo/gptmobile/`.
Corresponding tests live under the same package in `app/src/test/kotlin/`.

| Finding | Behavior and owner | Regression boundary |
| --- | --- | --- |
| D01 | `data/agent/provider/LiteRtLmAdapter.kt` admits a candidate against the complete frozen native request before binding newly discovered tools. | Full system/history/control input remains charged; an oversized candidate cannot reach inference. |
| D02 | Native tool selection and GitHub corrective preparation prefer a useful authorized repository read within the existing call allowance. | Name-only discovery can reach a read; no permission or call budget is added. |
| D03 | `data/github/GitHubVerifiedSession.kt` produces a typed incomplete outcome for absent retained evidence. | The former no-evidence assertion is exercised by `GitHubNoEvidenceFinalizationTest`. |
| D04 | `data/github/GitHubVerificationCheckpoint.kt` retains the accepted request binding, digest and criteria through fallback. | Empty and partial fallback reports cannot silently remove accepted requirements. |
| D05 | `data/github/GitHubCausalFailure.kt` projects bounded root cause and effective recovery into the retained verdict, run acceptance and terminal diagnostics. | Renderer failure and original execution failure remain separate through restart. |
| D06 | `data/github/GitHubEffectiveRecovery.kt` requires the accepted contract and useful eligible retained input before verifier-only recovery. | A successful empty API list qualifies as input; an empty receipt store does not. |
| D07 | Verified repository sessions check explicitly disabled tools before primary generation. | User-disabled tools remain disabled and no new primary request is opened. Retained-only verification and saved claim extraction require useful settled input; unknown writes retain reconciliation. |
| D08 | `data/github/GitHubVerificationPreparation.kt` and the session finalize corrective admission failures, including zero-receipt exits. | A preparation-capacity failure cannot leave the verifier running after the run terminates. |
| D09 | `data/context/RequestRejectionReceipt.kt`, `PromptBudgetReceipt.kt` and `RequestDispatchContext.kt` retain rejected physical rounds and input origins separately from dispatched requests. | No rejected candidate becomes a successful dispatch or retroactively erases earlier work. |
| D10 | `data/knowledge/DocumentSearchIndex.kt` binds readiness to the database and committed schema generation, rebuilds disposable FTS objects, and retries one repairable race. | Real SQLite table loss, trigger loss, outer rollback, connection replacement and commit-boundary races; unavailable retrieval is explicit. |
| D11 | `LocalToolRecoveryPipelineTest` exercises the production decoder, canonicalizer, Runner admission and bounded argument recovery together. | Malformed, incomplete, ambiguous and disabled calls cannot dispatch; repaired authorized input can. Fresh tools readiness retains typed native/bridge/unknown protocol observations and existing runtime/schema identity binding. |
| D12 | `data/agent/provider/LocalPromptToolBridge.kt` budgets the complete tool-result envelope, including retained catalog guidance. | Guidance cannot escape the hard result limit or the subsequent native admission check. |
| D13 | `data/agent/tool/ProfileToolFailureKnowledge.kt` retains bounded, expiring planning observations for the same model/runtime/template, task scope and authority. | A matching repeated submission can plan a smaller candidate; changed authority or runtime cannot inherit the observation. |
| D14 | `data/accounting/ExecutionRequestObservations.kt` carries content-free admission observations through the provider/Runner/notice/timeline path. Chat execution details show actual observed context, planned/admitted output, tool protocol and route blocker. | Round accounting starts only at a collected stream boundary; sparse settings updates preserve known facts and output caps; rejection, cancellation and invocation identity cannot become invented usage or execution proof. |
| D15 | `data/github/PhoneRepositoryWarmupQueue.kt` distinguishes foreground, export and capacity deferrals and retains their next eligible condition. Released gates signal a bounded waiter. | Deferral does not consume failure/frontier progress; cancellation and bounded polling remain enforced. |
| D16 | `data/github/GatewayIndexSyncProgress.kt` identifies each sync operation and failure stage while MCP health remains configuration-scoped. | Unknown remote acceptance stays unknown; one failed configuration cannot poison another. |
| D17 | Behavioral regressions accompany each production change, with source hashes and deliberately broken negative controls for focused host scopes. | Hosted Android, complete Runner/Room/WorkManager integration, and actual hardware execution remain separate evidence. |
| D18 | `data/diagnostics/RunDiagnosticJournal.kt` captures the app commit when a new event is recorded; legacy events remain unknown. `ReleaseReadinessStep.kt` separates repair candidate, tested, merged, published, installed and device evidence. | An unconfirmed merge, matching version label, successful CI or historical report cannot establish installation or device reproduction. |

## Validation and limits

Portable receipts and recipes are retained under
`docs/repairs/evidence/diagnostic-d83-intelligence-2026-12-05/` and the linked
native, verification, tool-protocol and health evidence directories. Portable
receipts retain local source revisions as preparation identities and bind the
actual compiled bytes by digest; remote current-head CI identifies the delivered
combined revision. These receipts bind the
compiled source bytes and identify any platform ports. They do not claim a full
Android build or execution on the captured handset.

The local production compile guard returned `UNKNOWN`; no full Android compile
was started and the guard was retained. Full source integration, Android unit
tests, lint, minified method-size checks, emulator/native lanes, signing and
publication are qualified by the workflows for the final pushed revision.
The task checkpoint records the state at preparation time; live immutable
workflow and release identities are authoritative after pushing.

The original PR also exposed two CI blockers. A public Kotlin build-tools API
artifact checksum was mistaken for an API key in two historical receipts. Its
value matches the approved Gradle pin and the actual local artifact. The repair
allows only that complete field/value line at those two paths. The real pinned
scanner passed 334 initial positive/negative controls. Six further exact
receipt paths arrived in the concurrent source-recovery commits; their identical
approved artifact pin now has the same narrow protection and 382 controls pass,
including adjacent-secret,
different-field, different-path and changed-value cases; the observed complete
history scan found zero leaks. No historical receipt was rewritten.

The isolated unit compiler exhausted its 4 GiB heap on the observed marketplace
job. The concurrent worker's 6 GiB compiler change is preserved, and its tests
now require the matching 8,960 MiB verified headroom, including metaspace and
reserve. Each enlarged unit compile has a fresh blocking memory check. Global
Gradle limits, test execution heaps, unknown-memory refusal and swap exclusion
remain governed by their existing policies.

## Concurrent Gateway validation repair

The shared branch's real-Docker validation exposed tar transport overhead: the
exact `c2d4fa4a76f97fdf117baa4bd525f66509d7f7f2` tree contains 9,529 blobs and
126,701,461 content bytes, but its raw archive is 134,379,520 bytes. Compressed
transport carries every pinned blob in 35,061,641 bytes. The materializer pins
Git's internal compressor and retains the original 128 MiB transport, 256 MiB
expanded-content and 100,000-member bounds, rejecting unsafe paths/links and
checking cancellation before extraction. Generic command-output limits remain
unchanged. Seven real-Git boundary tests pass; removing compression, expansion
admission or member admission triggers the corresponding regression.

Concurrent commit `ababafa786865cb0a466e3b4959ff4dafa6db87a` is preserved in the
integration ancestry. Its archive-capacity intent is resolved by bounded
compressed transport. The Gateway package manifest is refreshed for the merged
implementation; hosted Docker and Windows tests still qualify the current head.

## Delivery contract

The user authorized implementation on the shared PR branch, draft delivery,
green current-head checks, merge, green main and publication. Recheck branch and
main identities before publishing the commit and before merging. A moved head
requires reconciliation and fresh qualification. Preserve the existing Android
`0.9.66.19 (153)` and Gateway `18.1.6` coordinated release scope; keep all prior
release limitations. Verify the final release commit, signed artifact identity,
provenance and public assets before declaring publication complete.
