# Android decision handling and Gateway evidence checks

Reviewed draft #2651 at `d767fb462`. Android compilation failed because the resolved decision path omitted the required `AgentToolResult.isError` argument. The host fixture had supplied an extra default. The resolved path now returns a successful shared result without dispatch, and the fixture requires the same argument as the app. The decision suite passed all 10 tests. Kotlin lint passed on the 48 changed Kotlin and Gradle files checked after fixing the objective ranking condition.

Artifact and workspace HTTP tests still used the earlier identity and lifecycle interfaces. Their fixtures now supply a numeric actor and cancellation state. The conditional tests check that authorization uses read-only inspection with the original job identity, state and expected actor. The four focused Gateway suites passed 31 tests. Production access checks were unchanged.

## Evidence

- [Python receipts](evidence/gateway20-integration-renewal-2026-12-12) cover 487 ledger entries across 466 distinct test methods.
- [JVM receipts](evidence/gateway20-integrated-host-2026-12-12) cover 53 methods, including the eight records affected by the decision fixture correction.
- The ledger now links 307 requirements to 1,316 current host evidence records. Multiple records can refer to the same test. Counts overlap with the focused suites.

The review leaves the implementation classification at 377 of 400, with 23 partial. The 11 of 18 end-to-end passes are unchanged. Host fixtures cannot establish physical Android recovery, installed Windows execution or live GitHub mutation behavior.
