# Intelligence reliability review — 2026-12-30

Scope: Build 156 (4721ed873d71); five successive public-status questions, one model. No personal diagnostic payloads or credentials are included. Runtime observations are not new-build acceptance evidence.

## Observed regressions

| Effort | Tokens | Seconds | Result |
|---|---:|---:|---|
| Instant | 1305 | 4 | Confirmed, year and cause, no exact day |
| Fast | 6779 | 11 | Exact date, age and cause |
| Balanced | 9567 | 16 | Exact date and age; cause omitted |
| PRO | 12336 | 20 | Date and age omitted |
| Ultra | 14395 | 21 | Year omitted; internal excerpt note |

34 tool receipts: 9/15 web searches successful, 7/15 page reads successful, 4/4 photo requests completed (photo availability is not proof of drawn pixels). Ultra's three advisory model invocations completed. All five runs reported completed; this is transport completion, not proof of evidence completeness. Ultra reported zero physical search dispatches and four logical follow-ups during provider cooldown.

## Changes on this PR

- SearchAnswerGuidance: remove the shallow default on focused Deep/PRO/Ultra answers; preserve relevant full dates, ages, outcomes, and explicit concise constraints.
- StatusAnswerPolicy and IntelligenceWorkflowSession: flag omitted unique supported event dates, reject supported date loss and prevent a consistent reviewer verdict from overriding this local defect. Conflicting dates are left for evidence reconciliation; no inferred dates or synthesized citations.
- ResearchAnswerPatch: reject introduced internal source-packet language.
- AppAssistedSearch: distinguish typed source denial from reader unavailability; count dispatched rather than preflight-rejected parallel queries.
- Regression tests for each of the above; full Android build/CI/device validation remains required.

## Open issue inventory at review

| Issue | Relationship and disposition |
|---|---|
| #4406 | Source HTTP 401; directly mitigated by typed refusal handling and regression test. Actual external access remains denied; never bypass. |
| #4347 | GitHub acceptance prerequisite blockers (operation identity/failed operation); keep open until separately addressed. |
| #4346 | GitHub PR HTTP 403; permissions diagnosis and read-only reconciliation needed; keep open. |
| #4345 | GitHub acceptance review missing matching CI evidence; not the same as public factual review; keep open. |
| #4344 | Required branch policy observation HTTP 403; mitigation committed in compact policy evidence and partial reporting. Closed under action-taken policy; authorized live policy evidence remains required for merge readiness. |
| #4343 | Unknown chat failure; causal evidence missing; keep open pending reproducible failure and typed capture. |
| #4342 | Research completion price unknown; keep open pending cost-policy and delivery validation. |

## Remaining intelligence system qualification

1. Carry claim-level evidence, including event dates and causes, across retrieval, writer, reviewer, correction and persisted display; preserve source/span provenance. Do not trust earlier assistant text as a primary source.
2. Allocate deeper mode work by missing objectives, distinct source gains and remaining time; avoid spending all provider dispatch capacity in one burst. Preserve existing lawful previews and page excerpts when a source refuses. Use independently authorized alternative providers when available; no challenge bypass.
3. Make Ultra's analytical, community, and photo work independently observable; distinguish completed model calls from accepted and consumed outputs. Keep opinions attributed and distinct from factual claims.
4. Separate answer transport completion, evidence coverage, repair acceptance, and visual draw confirmation. A missing local requirement must remain unresolved; no false independent verification.
5. Verify the branch's existing editorial photo ranking, face alignment, and placement against device screenshots. Use image diversity, useful captions and actual decode/draw receipts; never equate a photo tool result with a rendered image.
6. Repeat the five captured modes plus Extra High with a frozen fixture and cold/warm caches, explicit brevity and contradictory-date cases. Require no regression of supported material facts, no invented dates, no leaked internal prose, no redundant calls on cooldown, and no failed source counted as opened.
7. Independently validate all GitHub acceptance/permission/CI and research cost issues. Do not mark unrelated failures fixed merely because a public-search review changed.

No claim of production readiness: new tests must be compiled/run at the current exact PR head and visual acceptance verified on a device.

## Second implementation pass

- Corrected the Kotlin condition-wrapping defect reported by CI on the first-pass head.
- Event-date checks now distinguish publication dates from dates attached to death statements. Negated status answers are not treated as affirmative events. Explicit, uniquely supported ages are checked for omission and correction loss; ambiguous ages and unrelated numeric addresses are not inferred.
- Local event-age/date omissions reach both review and repair packets. A model's consistent verdict cannot override these local checks. This remains a bounded heuristic, not independent identity or factual verification.
- Portrait ranking penalizes promotional artwork, wallpaper, and group photographs and favors documentary portrait metadata before the preview limit. No claim of pixel-level identity validation.
- #4344: typed branch protection/rules observations, HTTP status, and recovery hints now survive bounded semantic summaries and appear as specific recovery guidance in partial reports. No policy is inferred absent from denied access.
- Added regression tests for all the new status, photo, and policy evidence cases. Compilation, tests, CI and installed-device rendering are still unverified on this pass.
- #4347, #4346, #4345, #4343 and #4342 remain open; no separate remediation of their root causes was established in this pass.
