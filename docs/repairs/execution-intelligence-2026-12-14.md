# Execution intelligence implementation — December 14, 2026

Repository: `tailscale-signin/GPT_Mobile_AI-improved` · Draft PR #2651 · Branch: `feature/windows-native-benchmark-kit`.

## Delivery state

The accepted backlog contains 67 implementation requirements and five qualification requirements. Production changes and retained mechanisms are mapped below. Host checks cover the declared source owners; complete Android integration, matched answer-quality measurements, installed handset/Gateway behavior, merged-main checks and signed publication remain separate requirements. The task ledger records actual delivery state and must not be interpreted as a release certificate.

Implementation tree `d197f88202c666e6479fa7c2b5103ca862de2718` was pushed as `e894aa45a426a9369b7437df524b7b0d69e9d18b` with a non-forced compare-and-swap update, then independently fetched and compared. Concurrent changes through `7e770790e968351ce8fee070af3dc25b16f91718` are preserved, including benchmark readiness, mandatory search-test constructor fields and ordinary-byte initialization before independent-source calls. No force push or release-gate exception is part of this implementation.

The first hosted compiler run found an unresolved `chatPlatformModels` reference in the composer preview scope. The correction collects that existing StateFlow with lifecycle awareness in `ChatScreenContent`; the separate settings scope already collected it. The correction preserves model-override invalidation and awaits the full hosted compiler/test gate. Failed or superseded checks are not treated as passing evidence. Existing CI-attempt, release-freshness/branch-policy and Windows-restart qualification workflows now run against the actual PR head and label their artifacts with that same source SHA. They retain read-only credentials, unchanged acceptance checks and their previous push/manual triggers.

The hosted live-index case exposed a separate production defect: cross-revision fragment reuse changed an incomplete snapshot before its persisted cursor was checked. The repair validates the saved cursor first, then reuses matching immutable fragments under the existing authorization and same-revision lock. Four regression cases and 181 adjacent cases pass, including stale-cursor, failed-source retry, durable reopen and observed-wait controls; current-head hosted requalification remains required.

The Android process-restart qualifier now includes an opt-in, same-candidate and same-signer instrumentation observation of the owner-checked saved task graph. It compares bounded salted graph/owner digests before and after the actual force-stop, verifies that the probe itself did not restart the process and that historical graph data grants no action/completion authority, and blocks before stopping when the matching probe artifact or original graph is unavailable. Twelve qualifier regressions and 72 portable workspace-owner tests pass; actual installed probe execution is still unrun.

## Behavioral changes

- Retrieval captures a deterministic explicitly typed permissions map. Actual factory-attachment tests preserve missing, changed and revoked authority, provider identity and optional-comparison failure isolation.
- CI logs use bounded sanitization that preserves original line/UTF-16 coordinates and native GitHub markers. Raw immutable retention, sanitized projections, capture completion and model delivery remain distinct. Later reads recheck authority.
- Saved views retain their native source, scope, arguments, evidence kind and covered ranges. Mechanically issued cursors can batch bounded fragments without repeated cursor-choice inference. Refusals retain safe provenance and supported partial work.
- Compact verifier catalogs reserve required evidence before optional metadata. Recommendation paragraphs and exact claim mappings survive bounded selection and overflow handling. A log observation, hypothesis, proposed repair and executed repair have different proof requirements.
- CI status requests retain actual page size and selection identity. Check runs and legacy statuses have independent coverage; membership drift remains partial with an actionable next read. Known source paths are read at pinned revisions, and oversized comparisons retain explicit targeted coverage.
- Self-tests share authorized catalog state, schedule prerequisites and report available, attempted, verified, excluded, blocked and failed capabilities separately. Catalog, scheduler and graph phases receive separate observations.
- Result-budget debt survives restoration and profile changes. Mechanical planning keeps smaller allocations while substantive synthesis retains its own limits.
- Profile settings show configured effort, reasoning provenance, streaming override and sanitized route together. Explicit reasoning OFF and Gateway fallback-none policies remain in force.
- Diagnostics retain safe typed emergencies, independent capture/evidence coverage, interval unions and revision-aware incident recurrence without extending the incident reporting wire schema.

## Validation and practical limits

The original canonical fast gate passed: 1,663 script tests ran, with 10 declared skips and no failures. The integrated cursor/Android-observer follow-up passed 1,670 tests with 10 declared skips and no failures; its raw log and source-bound receipt are retained separately. All 95 originally changed Kotlin files passed pinned formatting, as did the subsequent probe changes. Staged release-scope and whitespace checks passed. Hosted production compilation passed at `b9a89d79` in three observed scopes, and GenieX unit-test compilation passed; full execution and the new candidate require their own hosted verdicts.

Fresh receipts are retained under `docs/repairs/evidence/execution-intelligence-2026-12-14/`, with source hashes, declared ports and compiler/test exits. Representative scopes include 147 retrieval tests, 100 budget tests, 32 capability/metadata tests, 153 diagnostic-processing tests, 71 diagnostic-capture tests, 65 profile/stage tests and six composer-selection tests, 80 incident/voice-capture tests, 77 search transport tests, 39 CI pipeline tests and six request-observation tests. These populations overlap and must not be summed as a count of unique requirements or end-to-end scenarios.

The original SortedMap expression, destructive log-redaction cases and resumed-result-budget defect are retained as negative controls. The composed GitHub archive replay passes 41 focused cases. The saved-evidence scope passes 16 tests and the claim/repair scope passes 33 tests. Canonical native log-to-model, refused-proposal session and complete Android tests remain subject to hosted execution. Local full Android attempts stopped during KAPT from heap/resource exhaustion before a complete source/test verdict.

No matched live-provider performance improvement is claimed against the archived 204,276-token run. The user handset, Windows Gateway and matched user provider route have not been observed. Actual isolated CPU-model/context/interruption and hosted policy/freshness runs at `42aec14f` are retained separately, together with the real index failure; later source changes do not inherit those passes. The current release request is Android 0.9.66.19 / Gateway 18.1.6 under the existing scoped policy. Gateway 20 remains a separate generation with outstanding end-to-end qualification, governed by its conditional 20.* gate. The generation audit and its applicability correction are in `execution-intelligence-2026-12-14-gateway-gaps.md`.

## Complete requirement map

The owner records contain implementation paths, regression names and scoped evidence. The backlog CSV retains each acceptance criterion.

| ID | Requirement | Implementation record | Qualification state |
|---|---|---|---|
| RT01 | Serialize permissions as Map | `execution-intelligence-2026-12-14-retrieval.json` | Implemented; integrated qualification pending |
| RT02 | Exercise actual factory attachment | `execution-intelligence-2026-12-14-retrieval.json` | Implemented; integrated qualification pending |
| RT03 | Preserve authority semantics | `execution-intelligence-2026-12-14-retrieval.json` | Implemented; integrated qualification pending |
| RT04 | Isolate optional comparison failures | `execution-intelligence-2026-12-14-retrieval.json` | Implemented; integrated qualification pending |
| RT05 | Qualify providers and persisted identity | `execution-intelligence-2026-12-14-retrieval.json` | Implemented; integrated qualification pending |
| LG01 | Create a dedicated CI log redaction path | `execution-intelligence-2026-12-14-retrieval.json` | Implemented; integrated qualification pending |
| LG02 | Preserve source locations | `execution-intelligence-2026-12-14-retrieval.json` | Implemented; integrated qualification pending |
| LG03 | Separate completeness dimensions | `execution-intelligence-2026-12-14-retrieval.json` | Implemented; integrated qualification pending |
| LG04 | Select the failed-step evidence first | `execution-intelligence-2026-12-14-retrieval.json` | Implemented; integrated qualification pending |
| LG05 | Retain privacy across chunk boundaries | `execution-intelligence-2026-12-14-retrieval.json` | Implemented; integrated qualification pending |
| LG06 | Keep immutable raw evidence and sanitized views distinct | `execution-intelligence-2026-12-14-retrieval.json` | Implemented; integrated qualification pending |
| LG07 | Test production log-to-model wiring | `execution-intelligence-2026-12-14-retrieval.json` | Implemented; integrated qualification pending |
| SV01 | Follow exact cursors mechanically | `execution-intelligence-2026-12-14-evidence.json` | Implemented; integrated qualification pending |
| SV02 | Bind continuation to evidence kind | `execution-intelligence-2026-12-14-evidence.json` | Implemented; integrated qualification pending |
| SV03 | Record covered ranges and replay reason | `execution-intelligence-2026-12-14-evidence.json` | Implemented; integrated qualification pending |
| SV04 | Unify live and saved-page progress | `execution-intelligence-2026-12-14-evidence.json` | Implemented; integrated qualification pending |
| SV05 | Batch bounded saved fragments | `execution-intelligence-2026-12-14-evidence.json` | Implemented; integrated qualification pending |
| SV06 | Handle a refused proposal without erasing work | `execution-intelligence-2026-12-14-evidence.json` | Implemented; integrated qualification pending |
| CI01 | Set page size at the actual dispatch boundary | `execution-intelligence-2026-12-14-github.json` | Implemented; integrated qualification pending |
| CI02 | Preserve true query identity | `execution-intelligence-2026-12-14-github.json` | Implemented; integrated qualification pending |
| CI03 | Recover from changing check membership | `execution-intelligence-2026-12-14-github.json` | Implemented; integrated qualification pending |
| CI04 | Choose current workflow attempts accurately | `execution-intelligence-2026-12-14-github.json` | Implemented; integrated qualification pending |
| CI05 | Separate status scope from exhaustive history | `execution-intelligence-2026-12-14-github.json` | Implemented; integrated qualification pending |
| CI06 | Treat an empty legacy status feed explicitly | `execution-intelligence-2026-12-14-github.json` | Implemented; integrated qualification pending |
| CI07 | Explain the actual blocker | `execution-intelligence-2026-12-14-github.json` | Implemented; integrated qualification pending |
| CI08 | Read exact failed-step sources before broad searches | `execution-intelligence-2026-12-14-github.json` | Implemented; integrated qualification pending |
| EV01 | Project compact evidence for the model | `execution-intelligence-2026-12-14-evidence.json` | Implemented; integrated qualification pending |
| EV02 | Reserve essential evidence per requested item | `execution-intelligence-2026-12-14-evidence.json` | Implemented; integrated qualification pending |
| EV03 | Preserve recommendation blocks | `execution-intelligence-2026-12-14-evidence.json` | Implemented; integrated qualification pending |
| EV04 | Make claim limits consistent | `execution-intelligence-2026-12-14-evidence.json` | Implemented; integrated qualification pending |
| EV05 | Use evidence types suited to the task | `execution-intelligence-2026-12-14-evidence.json` | Implemented; integrated qualification pending |
| EV06 | Make partial answer delivery durable | `execution-intelligence-2026-12-14-evidence.json` | Implemented; integrated qualification pending |
| EV07 | Bound repair without narrowing requested coverage | `execution-intelligence-2026-12-14-evidence.json` | Implemented; integrated qualification pending |
| ST01 | Reuse one authorized catalog snapshot | `execution-intelligence-2026-12-14-github.json` | Implemented; integrated qualification pending |
| ST02 | Schedule prerequisite reads first | `execution-intelligence-2026-12-14-github.json` | Implemented; integrated qualification pending |
| ST03 | Report separate capability states | `execution-intelligence-2026-12-14-github.json` | Implemented; integrated qualification pending |
| ST04 | Keep writes in an explicitly authorized fixture scope | `execution-intelligence-2026-12-14-github.json` | Implemented; integrated qualification pending |
| ST05 | Measure self-test overhead and publish useful progress | `execution-intelligence-2026-12-14-github.json` | Implemented; integrated qualification pending |
| MP01 | Prefer exact source locations | `execution-intelligence-2026-12-14-github.json` | Implemented; integrated qualification pending |
| MP02 | Keep coverage dimensions independent | `execution-intelligence-2026-12-14-github.json` | Implemented; integrated qualification pending |
| MP03 | Reuse immutable blobs and prioritize affected routes | `execution-intelligence-2026-12-14-github.json` | Implemented; integrated qualification pending |
| MP04 | Route oversized PRs to authorized Git or tree comparison | `execution-intelligence-2026-12-14-github.json` | Implemented; integrated qualification pending |
| BG01 | Separate retained source from model replay bytes | `execution-intelligence-2026-12-14-integration.json` | Implemented; integrated qualification pending |
| BG02 | Reserve useful answer and verification capacity | `execution-intelligence-2026-12-14-integration.json` | Implemented; integrated qualification pending |
| BG03 | Allocate by stage purpose | `execution-intelligence-2026-12-14-integration.json` | Implemented; integrated qualification pending |
| BG04 | Bound repairs without renewing debt | `execution-intelligence-2026-12-14-integration.json` | Implemented; integrated qualification pending |
| BG05 | Verify metadata budgeting integration | `execution-intelligence-2026-12-14-integration.json` | Implemented; integrated qualification pending |
| BG06 | Trigger replanning on semantic stagnation | `execution-intelligence-2026-12-14-evidence.json` | Implemented; integrated qualification pending |
| RV01 | Separate snapshot audit from change comparison | `execution-intelligence-2026-12-14-github.json` | Implemented; integrated qualification pending |
| RV02 | Resolve latest PR deterministically when requested | `execution-intelligence-2026-12-14-github.json` | Implemented; integrated qualification pending |
| RV03 | Refresh moving source before publication | `execution-intelligence-2026-12-14-github.json` | Implemented; integrated qualification pending |
| RV04 | Render user waiting and cancellation accurately | `execution-intelligence-2026-12-14-github.json` | Implemented; integrated qualification pending |
| RV05 | Reuse decisions only in their original scope | `execution-intelligence-2026-12-14-github.json` | Implemented; integrated qualification pending |
| UX01 | Display the effective settings together | `execution-intelligence-2026-12-14-integration.json` | Implemented; integrated qualification pending |
| UX02 | Keep reasoning choices explicit | `execution-intelligence-2026-12-14-integration.json` | Implemented; integrated qualification pending |
| UX03 | Resolve streaming conflicts visibly | `execution-intelligence-2026-12-14-integration.json` | Implemented; integrated qualification pending |
| UX04 | Measure capacity and dispatch stages | `execution-intelligence-2026-12-14-integration.json` | Implemented; integrated qualification pending |
| UX05 | Keep Gateway fallback policy and route identity intact | `execution-intelligence-2026-12-14-integration.json` | Implemented; integrated qualification pending |
| DG01 | Qualify typed emergency records | `execution-intelligence-2026-12-14-integration.json` | Implemented; integrated qualification pending |
| DG02 | Distinguish capture completion from evidence coverage | `execution-intelligence-2026-12-14-integration.json` | Implemented; integrated qualification pending |
| DG03 | Retain rejected operation provenance | `execution-intelligence-2026-12-14-evidence.json` | Implemented; integrated qualification pending |
| DG04 | Measure overhead without double-counting | `execution-intelligence-2026-12-14-integration.json` | Implemented; integrated qualification pending |
| DG05 | Group incidents by episode and source revision | `execution-intelligence-2026-12-14-integration.json` | Implemented; integrated qualification pending |
| TR01 | Make readiness failures actionable | `execution-intelligence-2026-12-14-integration.json` | Implemented; integrated qualification pending |
| TR02 | Preserve bounded circuit recovery | `execution-intelligence-2026-12-14-integration.json` | Implemented; integrated qualification pending |
| TR03 | Restore changed policy through explicit new admission | `execution-intelligence-2026-12-14-integration.json` | Implemented; integrated qualification pending |
| TR04 | Expose per-engine acquisition failures | `execution-intelligence-2026-12-14-integration.json` | Implemented; integrated qualification pending |
| QA01 | Add a complete diagnostic replay scenario | `execution-intelligence-2026-12-14-integration.json` | Pending complete qualification |
| QA02 | Test all evidence boundaries together | `execution-intelligence-2026-12-14-integration.json` | Pending complete qualification |
| QA03 | Qualify the actual release candidate | `execution-intelligence-2026-12-14-integration.json` | Pending complete qualification |
| QA04 | Measure answer quality and efficiency against the archive | `execution-intelligence-2026-12-14-integration.json` | Pending complete qualification |
| QA05 | Verify handset and Gateway behavior after installation | `execution-intelligence-2026-12-14-integration.json` | Pending complete qualification |
