# Conformance changes: focused host validation

The source-bound JVM tests passed **45 tests**: 22 receipt, feasibility and pagination cases, and 23 scheduler cases. The manifests contain exact current source hashes, extracted-declaration scopes, compiled source hashes, dependency hashes and the compiler command. `source_changed_after_snapshot` is empty in both runs. These are focused behavioral checks; they do not replace the repository's Android build, full unit tests, required verification or device qualification.

## Reproduce

Run from the repository root with a Java runtime capable of running the listed Kotlin compiler. Generated sources, binaries and logs go to the supplied temporary directory.

```sh
python3 docs/repairs/evidence/diagnostic-intelligence-2026-12-05/conformance-core.py --repo . --deps /path/to/kotlin-jvm-dependencies --out /tmp/conformance-core
python3 docs/repairs/evidence/diagnostic-intelligence-2026-12-05/conformance-planner.py --repo . --deps /path/to/kotlin-jvm-dependencies --out /tmp/conformance-planner
```

The dependency directory must contain Kotlin compiler embeddable, stdlib, script-runtime and reflect 2.4.20; coroutines-core-jvm 1.11.0; serialization-core-jvm and serialization-json-jvm 1.11.0; annotations 26.0.2; JUnit 4.13.2; and Hamcrest core 1.3. Each exact JAR name and SHA-256 is retained in the manifests. The classpath deliberately excludes the ktlint executable JAR, which bundles a different compiler. Host test bytecode targets JVM 17; this is not Android SDK or JDK 21 release-build qualification.

## Core scope

The core runner compiles the complete current implementations of `GitHubReceiptLedger`, `GitHubConformanceFeasibility`, `GitHubPaginationBoundary`, `GitHubComparisonPage`, `GitHubInventoryQuery`, `GitHubPullRequestQuery`, `GitHubPullFileInventory` and `GitHubPaginationJournal`, plus the three full test classes named in its manifest. It exercises append and replacement invalidation across 114 receipts, nested caller mutation isolation, restart digest equivalence, reusable immutable page projections, preparation budget uncertainty and reserve accounting, persisted pagination, source-generation rejection, immutable versus mutable TTLs, conflicting selectors and in-flight response expiry.

The normal operation-family function and state-store digest are exact extracted declarations. State-store load/update/retention methods are explicit throwing ports and are not invoked; journal merge is the actual implementation. No durable repository-state I/O, Android lifecycle, full `GitHubEvidenceBook` integration, live GitHub call or device memory behavior is qualified by this runner.

## Planner scope

The planner runner compiles the complete changed `GitHubChecklistSchedule` and `GitHubReceiptLedger`, actual workflow-job selection and workflow-run observation helpers, the actual compiled validation engine, native operation schemas, and explicitly listed supporting declaration slices. The changed pending-page snapshot cache and complete pending-page calculation, receipt identity checks, saved-read and native-gap correction bodies are extracted unchanged from the current `GitHubTestChecklist`. The fixtures' actual read-retirement/cleanup projection and current authorization-read classification are retained. Unrelated content-fixture mutation handlers are throwing ports, and unexercised nullable provider metadata fields use explicit type aliases.

It executes 23 complete methods from `GitHubChecklistScheduleTest`, including expiring issued-page priority over a recently acquired schema, exact recipe preservation after expiry, rejection of untrusted issuance, stale budget/reserve invalidation, bounded discovery, selected-connection facade matching, retry-loop prevention and cleanup/verification reserve admission. Two existing methods requiring the broader `GitHubSelfTestReads.available` closure are omitted only from this host runner: `sixPreparedIndependentReadsContinueAfterUnrelatedOperationFailures` and `completedFacadeReadDoesNotReappearAsAFullToolCandidate`. Both remain in the unchanged full repository test class for Android CI.

## Remaining integration gates

`GitHubScopedStatusAdmissionTest` exercises measured scoped-status staging at 4096, 5632 and 8192 tokens, retained recovery access and the explicitly selected output allowance using the real native schemas. It is not part of these two focused host runners and must run in the full unit-test gate. The whole evidence-book snapshot hook, `GitHubIntegrationPreparation` feasibility wiring, terminal report admission snapshot and current-budget invalidation also need the full application compile and integration tests. The receipt hash tests establish bounded incremental hashing behavior, not a measured physical-device heap or latency improvement. Immutable coverage remains bounded at 24 hours; mutable or conflicting selectors and in-flight response tokens retain their five-minute windows, with original revision, source generation, query and completeness checks preserved.

## Additional task presentation check

The complete current `TaskProgressPresentation` and `ProviderWaitDeadline` source compiled with all six `TaskProgressPresentationTest` methods and passed. The memory wait remains paused even with an old failure, approval/provider/transport/remote-job waits are distinct, and unknown/interrupted/partial states do not become successful completion. `AgentRunStatus` is the exact full production status object extracted from the Room entity file. The only environment port constructs the unused Compose CompositionLocal default slot; actual Compose rendering, recomposition and lifecycle are not exercised. The source hashes and port scope are in `task-presentation-host.json`.

```sh
python3 docs/repairs/evidence/diagnostic-intelligence-2026-12-05/task-presentation-host.py --repo . --deps /path/to/kotlin-jvm-dependencies --out /tmp/task-presentation
```

These six tests are additional to the 45 conformance tests above. Combined response/failure projection and complete task lifecycle compilation remain covered by the full application gates; no truncated versions of those bodies were substituted here.
