# Adaptive intelligence search recovery

Baseline was PR #2651, branch `feature/windows-native-benchmark-kit`,
commit `8e359372677e835545262b9a3ca719221d0a8c9c`, based on `main`.
The change extends the existing assisted-search, multi-engine, diagnostics and
execution-policy owners. It preserves current authority checks and mutation fences.

## Implemented

- A failed read can produce a limitations-only answer even when its receipt
  prohibits replay or the search allowance is exhausted. Unknown mutation
  outcomes still require reconciliation. The search aggregate owns provider
  substitution and cooldown enforcement.
- Eligible source snapshots are retained in the Android encrypted vault per
  conversation. Keys bind the profile, policy, selected engines and current
  authority revision. Reuse rechecks current authority and freshness. Temporary
  conversations and private turns are excluded. Deletion and conversion to
  temporary storage remove retained snapshots.
- Narrow status queries share a case-normalized identity across effort levels.
  Other queries retain their exact identity. Expired, insufficient and
  contradictory evidence cannot become a verified cached answer.
- Search diagnostics record the recovery disposition and original failure code.
  The GitHub intelligence section and diagnostics screen display retained
  observations with selectable effort levels and interactive measurements.
- Added regression fixtures for read vetoes, unresolved mutations, encrypted
  storage lifecycle and an eight-turn cross-effort evidence replay.

## Qualification boundaries

The replay uses synthetic sources and does not establish live-provider quality.
The status panel reports retained measurements when available. It does not infer
server reasoning computation or present historical failures as current health.
Full Android compilation, device tests and exact-head CI remain required.

The broader proposed independent specialist coordination, claim-level
verification, provider-health simulation, durable task-graph enhancements and
randomized live quality benchmarks require additional integration and
qualification. Existing orchestration and provider capability policies remain
in place. The eight-turn fixture does not establish all 50 acceptance items.

## Report references

Issues #3927–#3932 describe related source-access and chat failures. The shared
repair addresses the search-to-answer boundary and evidence reuse. Keep the
original reports available for exact-build qualification.
