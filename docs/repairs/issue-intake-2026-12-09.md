# December 9 issue intake and corrective work

Scope: GPT Mobile AI draft PR #2651, branch `feature/windows-native-benchmark-kit`. This intake covers all 51 open debug reports #3482–#3532 returned by the repository search at the review cutoff. The reports are from build 153, source revisions 01103a63, f3d2e0ee and dbcd5fd3. Exact branch head observed before writing this record: `0ac2ae14621b901374dcdcc8772b2be6e1e2a105`. No source report payload, device identifier, credentials, or diagnostic hashes are copied here.

## Delivered in this intake

- [345397c](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/commit/345397c24be0f3650a5450d008fb8fa6e001948d): two source-level regression tests for a synthetic 4,156-file PR. Preserve the 3,000 observed rows and 1,156 missing files, refuse a false complete-review claim, and permit metadata-only context without asserting file completeness.
- [0ac2ae1](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/commit/0ac2ae14621b901374dcdcc8772b2be6e1e2a105): two multi-range argument regression tests. Cover mixed finite intersections and bounded EOF, exact selector/path retention, and reject a split that cannot retain every range within the eight-range contract.
- Reviewed current branch implementation and existing regression tests for pagination boundaries, graph diff prerequisites, selector correction, voice failure classification and output continuation. New tests are **not yet executed**. No production runtime fix, physical device repair, complete live integration test, or release is claimed for these new commits.

## Issue disposition

Individual duplicate reports may be closed following the owner's action-based resolution instruction, only after a comment links the canonical open report and this ledger. Existing action-specific guard or correction coverage and newly committed regression coverage may justify administrative closure; reopening is appropriate if a later installed build reproduces the failure. An administrative closure is not evidence that the failure stopped. Keep one open owner for each unresolved cause. Do not modify approved diagnostic payloads.

| Reports | Observed condition and branch evidence | Action / remaining work |
| --- | --- | --- |
| #3532, #3531 | Upstream exception, no observed tool start/finish or retained result. | Keep #3532 open; consolidate #3531. Preserve typed cause and provider checkpoint before classifying the interruption; do not invent a network or execution cause. |
| #3530, #3528, #3527 | HTTP 200 PR context marked incomplete. Current PR has 4,156 changed files; REST lists at most 3,000. `GitHubPullFileInventory`, `GitHubPaginationBoundary`; new large-PR test. | Keep #3530 open; consolidate #3528 and #3527. Distinguish API ceiling from missing pages, preserve partial records, provide metadata-only context and authorized pinned Gateway comparison for full file inventory. Do not assert this is the proven cause of every report. |
| #3529 | Graph diff dispatched without observed base selector (precheck). Current `RepositoryGraphTool` schema requires `options.base_sha`; `RepositoryGraphPrerequisiteTest.missingOrMalformedDiffBaseIsRejectedBeforeRouteSelectionOrQuery`. | Existing explicit guard and regression reviewed; close intake action. Keep exact revision checks and require a valid discovered base rather than inventing it. |
| #3525, #3524, #3523 | Multiple source ranges contain both end_line and max_lines. `ToolArgumentValidator.boundedReadCorrection` and `GitHubOperationArguments.readWindowFailures`; new multi-range test. | Regression action completed; close individual intake reports, qualify hosted tests. Finite intersections remain proposals, never silent automatic narrowing. |
| #3526 | Approval-boundary chat failure with unavailable causal evidence. | Keep open; preserve typed approval error, pending proposal and recovery state. |
| #3522 | Status observation unavailable during acceptance verification. | Keep open; bind observations to exact head, operation and authority, refresh missing status without upgrading unverified results. |
| #3521, #3514 | Acceptance criteria unverified after extraction. | Keep #3521 open; consolidate #3514. Schedule missing evidence separately from final prose; retain unmet requirements. |
| #3520 | Issue inventory pagination incomplete. | Keep open; resume exact filter/cursor with durable observation coverage, no false completeness. |
| #3519 | Tag inventory pagination incomplete. | Keep open; preserve exact page and filter identities, resume gaps. |
| #3518 | Claim extraction timed out. | Keep open; durable batches and bounded repair budget; continue only unresolved claims. |
| #3517, #3516 | Gateway capability connect timeout. | Keep #3517 open; consolidate #3516. Qualify configured route, retained diagnostics and bounded read-only fallback; no unapproved route switch. |
| #3515 | Check inventory incomplete after ten pages. | Keep open; pin observed revision, preserve earlier pages, resume gaps and differentiate upstream check-list limits from full verification. |
| #3513, #3510, #3509, #3502, #3500 | GitHub acceptance remains incomplete; #3513 and #3500 include prerequisite blocks, no cleanup reserve or unavailable operation identities; other reports lack enough detail. | Keep #3513 and #3500 open as separate acceptance/final-synthesis checkpoints. Consolidate symptom-only #3510, #3509, #3502 into #3513, retaining original report links. |
| #3512 | Research saved policy revision changed; saved action preserved. | Keep open; verify recovery UX supports reviewing current settings without replaying the obsolete action. |
| #3511, #3492, #3491, #3488 | Tool catalog selector shape rejected. Current `ToolCatalogSelectorRecoveryTest` covers scalar proposals, exact advertised projections and unauthorized/malformed selectors. | Keep #3511 open for installed-build regression; consolidate #3492, #3491 and #3488. |
| #3508, #3507, #3506, #3505 | Same synthesis failure stack at KokoroVoiceOutput.loadModelExclusive. | Keep #3508 open; consolidate #3507, #3506, #3505. Distinguish missing model assets, prior quarantined native owner and closed playback; preserve leases, never bypass quarantine; qualify physical-device playback. |
| #3504, #3483 | Generic chat failure, no typed cause. | Keep #3504 open; consolidate #3483. Capture upstream typed failure without fabricating an incident cause. |
| #3503 | Audio focus denied, distinct from model loading. | Keep open; qualify focus ownership and bounded reacquisition on handset. |
| #3501 | Dispatch policy changed at delivery. | Keep open; preserve policy fence while restoring already accepted public output and pending task state. |
| #3499 | Commit operation preflight rejected after transient network activity. | Keep open; retain original read identity and precheck cause across durable recovery. |
| #3498, #3497, #3496, #3493 | DNS failure during GitHub reads across commit, CI, PR and branch operations. `GitHubReadRetry` bounds retries and preserves server delays; `GitHubFailureRecoveryClassificationTest` preserves typed failures. | Keep #3498 open; consolidate #3497, #3496, #3493 with their separate operation contexts. Check configured DNS/connectivity, durable wait and same-authority read retry. |
| #3495 | Response stream aborted, incomplete continuation. | Keep open; preserve visible prefix, permit safe resume only when replay contract allows. |
| #3494, #3482 | Microphone busy with silenced initial capture and no PCM. `AndroidVoiceCaptureTest` covers permitted capture, focus loss and reopening before PCM. | Keep #3494 open; consolidate #3482. Device qualification required; distinguish Android policy denial from local recorder error. |
| #3490, #3489 | TLS failure before generation. | Keep #3490 open; consolidate #3489. Preserve certificate validation; verify trust, configuration and transport error identity; no insecure fallback. |
| #3487, #3485 | Output continuation no progress. `GitHubOutputContinuationSessionTest` includes exhausted repair and retained-prefix/no-progress cases. | Keep #3487 open; consolidate #3485. Preserve partial output and bounded recovery without resetting spent requests. |
| #3486, #3484 | Result-byte exhaustion; #3484 also catalog selector rejection. | Keep both open; verify the exact remaining-byte allowance, compact results before dispatch and preserve selector repair and typed budget failures. |

## Qualification and closure boundary

- New test source has been committed to the active draft; CI must run against the current PR revision.
- Existing regression names were inspected, not re-run. Several reports describe a deliberate safety guard, but the installed build may still fail to recover from the guard.
- All canonical unresolved reports remain open. Duplicate closure is tracking consolidation, not a declaration of repaired runtime behavior. If new reports arrive, compare them to the current head and link them to the corresponding open owner or reopen the regression.
- Do not merge or release on this ledger alone. Respect existing CI and physical-device gates and concurrent worker changes.
