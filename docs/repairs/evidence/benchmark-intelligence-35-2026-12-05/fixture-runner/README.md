# Fixture v3 and actual benchmark runner qualification

This harness compiles the checked-out production `BenchmarkRunner`, `BenchmarkCaseExecution`, `BenchmarkToolScenario`, `GitHubEngineeringScenario`, action contract, guard verifier, assisted final repair and reasoning receipt collector. Scripted provider sessions exercise the actual production runner, tool dispatch and accounting paths. The runner is not replaced by a stub.

The qualification is an offline JVM slice. It makes no HTTP, GitHub, Copilot or paid model requests. It does not establish Android lifecycle, database, native engine, hosted provider, serialization plugin or APK packaging correctness. The normal repository and hosted Android gates remain required.

The recorded final source slice passed **98 JUnit tests with zero failures**. The exact transcript and source hashes are in `observed/`.

## Reproduce

Supply an existing directory containing the Kotlin compiler and standard library, coroutines, kotlinx serialization and JUnit jars. The recorded run used Kotlin 2.4.20, coroutines 1.11.0 and JUnit 4.13.2. No binaries are bundled.

```sh
python docs/repairs/evidence/benchmark-intelligence-35-2026-12-05/fixture-runner/build.py \
  --repo /absolute/path/to/checkout \
  --tools /absolute/path/to/kotlin-junit-jars \
  --output /tmp/benchmark-fixture-qualification
```

`source-manifest.json` and `runtime-source-manifest.json` bind whole files and exact declaration slices to SHA-256. `receipt.json` records the base HEAD, test result, boundary ports and exclusions. Exact tested content is the source hash manifest, including any pending worktree changes; a base HEAD alone is not a tested-source claim. Generated source and classes are written to the output directory.

The fourteen boundary-port files explicitly enumerated in `build.py` supply unrelated Android and provider boundaries. Calculator execution and the GitHub operation facade validator throw if called. Three existing tests that require those owners are explicitly excluded here and remain ordinary repository unit tests:

- `GitHubProfileAuditSuiteTest.fullSuiteCoversEveryAdvertisedActionWithUniqueAndValidArguments`
- `GitHubProfileAuditSuiteTest.copilotUpdateFixtureKeepsExplicitMinimalRepairPermission`
- `BenchmarkRunnerTest.assistedArithmeticExecutesTheDeterministicCalculatorAndRecordsSeparateRounds`

The shared `ToolArgumentValidator`, `CompiledToolContracts` and `GitHubActionSchema` used by the tested fixture paths are actual production code. `HostJUnit.kt` runs every annotated method in the listed test classes except the three named exclusions; failures are fatal.

## Accepted item mapping

Production owners below are in `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/benchmark/`. Tests are in the corresponding `app/src/test/kotlin/.../benchmark/` package.

| Item | Production behavior | Behavioral qualification |
|---|---|---|
| 7 | `BenchmarkToolScenario.tools` and `valid` execute safe advertised metadata reads under v3. `relevantProgress` requires an engineering state transition. | `BenchmarkWorkflowV3Test.advertisedMetadataExecutesWithoutWorkflowCredit`; actual runner `completeReadonlyWorkflowWithExplorationKeepsTruthfulStrictAndOperationalResults`. |
| 8 | `BenchmarkWorkflowContract.schema` and `requiredFields` own action variants, field presence and issued identity descriptions. `GitHubEngineeringScenario` uses the same field requirements and checks exact values. | `actionSchemaAndHostRequireSameExactFields`; existing seven-family engineering sequence test; missing/extra field and changed SHA negatives. |
| 9 | `verifiedWorkflow` uses accepted operation receipts and terminal state. `strictContractPassed` additionally requires the exact final code, format and no contract violation. An extra read cannot erase an established workflow or turn into a strict pass. | `completedReadonlyWorkflowRetainsStrictFailureForExtraRead`; actual runner exploration and format-only tests; existing `BenchmarkToolAssessmentTest` preserves expected errors separately from successful execution. |
| 10 | Additive assessment fields retain first-pass, recovered and strict outcomes. `BenchmarkCaseExecution.fixtureAssessment` totals subsequent rounds after the first rejection or unhelpful call, with final-reported token confidence required. The cost scope explicitly includes necessary remaining work; it is not causal overhead. | Actual runner corrected arguments and extra-read recovery tests retain the first failure, two subsequent rounds and known input usage. Legacy missing fields remain unknown. |
| 11 | Every attempted call has a receipt with safe action, declared argument differences, schema result, state before/after and correction linkage. Unknown argument keys are counted, not exported verbatim. Values are never retained in these diagnostics. | `correctedExactArgumentsRetainEveryRedactedAttemptAndOriginalFailure`; `ordinaryTypedFixtureRetainsArgumentDifferencesForEveryAttempt`; existing safe-field diagnostic regression. |
| 12 | `benchmarkPrimaryToolFailure` separates selection, schema, value, order, receipt, authority, behavioral, strict and final-format failures. The earliest actionable cause remains primary; exhaustion is retained as the completion kind. | `earliestTypedCauseIsNotOverwrittenByNoProgressSymptom`; existing runner round-exhaustion regression; actual authentication-versus-length negative. |
| 13 | `BenchmarkFixtureProgressGuard` advances only on relevant state/evidence, clears repeated failures after progress and stops after the initial failure plus the bounded repair allowance. Accepted uncertain writes are not replayed. | Actual `harmlessReadsCannotKeepAnUnproductiveRunnerAlive` retires after three ineffective rounds; existing dispatch fence, repeated-error replay and independent-successor tests. |
| 14 | `BenchmarkFinalRepair` permits one no-tools format or length correction only for current v3 assisted policy, qualified remote ownership, terminal original output, remaining round allowance and remaining deadline. The raw grade, answer and timing remain unchanged. Separate repair receipts retain final or partial usage and cancellation. | Actual runner format and length repair, strict-policy/ownership rejection, output-limit rejection and canceled-repair usage tests. The original raw outcome stays failed while a successful assisted answer is separately reported. |
| 15 | Existing `BenchmarkGuardVerifier` evaluates the release truth table. `GitHubEngineeringScenario` requires the observed patch head, a successful test at the new SHA and verification of that tested SHA. | `BenchmarkGuardVerifierTest.equivalentGuardExpressionsAreAccepted` and unsafe/comment/unused-function negatives; action order and changed-receipt tests; seven-family valid workflow regression. This proves the bounded expression simulator, not Kotlin compilation. |
| 16 | Existing security truth-table checks reject administrator-only, token-only, permissive OR, non-administrator and constant-true conditions; revision/order checks bind the tested function. | `incorrectSecurityTruthTableFails`, equivalent safe expression tests and the security sequence in `engineeringWorkflowFixturesEnforceRealEvidenceOrdering`. |
| 17 | Fixture pagination consumes only issued continuation cursors and requires all three pages before verification. | `cursorMustBeIssuedAndEveryPageMustBeObserved` rejects guessed, repeated and incomplete pages. Actual durable cursor/journal restart qualification belongs to the production recovery tests integrated separately; this fixture test does not claim process-restart coverage. |
| 18 | The fixture accepts a task only after the matching session has produced the `copilot-agent` ready step. Bootstrap/startup or another session cannot authorize send. | `copilotRequiresMatchingSessionAndActualProducerReadiness` tests early send, bootstrap-only readiness and foreign session before a valid readiness/send/result sequence. |
| 19 | An uncertain dispatch retains the original job identity. Further dispatches are rejected; reconciliation and verification must refer to the original job. Accepted call identity cannot execute twice. | `originalUnknownDispatchReconcilesWithoutSecondWrite`, plus the existing duplicate unknown-write regression. Production persistence/restart proof remains in the separately integrated recovery-journal qualification. |
| 20 | `agent_merge_enable` requires the observed exact head and exactly `fix_ci`. The action schema never grants merge or a broader action list. | `fixCiAuthorityCannotBecomeMergeAuthorityOrMoveToDifferentHead` rejects expanded authority, another head and merge after successful CI repair. Actual changed-revision refresh belongs to production GitHub proof validation. |
| 21 | A valid status read completes disabled Copilot's read-only workflow. Harmless metadata exploration may precede it while strict optimal-call grading remains failed. Enable/dispatch/write actions are outside the contract. | Direct and actual runner default-off tests, unauthorized action negatives, and no-progress retirement for metadata-only attempts. |
| 31 | Independent negative controls cover seven engineering families plus typed/basic tool and output-starvation shapes. The manifest still contains seven engineering families; repeated variants are not described as additional live task families. | Boolean truth-table variants; changed SHA/cursor/session/job identities; authority expansion; code-only guessing rejection; raw versus assisted output cases; source-bound suite policy tests. Independent family aggregation and overlap replay are qualified by the metrics owner. |

## Historical boundaries

`BenchmarkCase.fixtureExecutionPolicy` defaults to `fixture-execution-v2`, so an older serialized manifest never silently opts into recovery. Historical factories explicitly select v2. The historical engineering wire schema stays broad, a rejected raw proposal retains the original v2 poisoned-state behavior, and the old metadata validation behavior remains selected. Current suite16 factories select v3.

`BenchmarkFixtureSchemasTest` qualifies v15/v16 policy selection, preserved historical JSON and manifest readback. `historicalV2KeepsOriginalSchemaAndRejectedAttemptSemantics` exercises the historical schema and rejected-state behavior. New assessment defaults remain nullable for old exports rather than inferring recovered success from a previously stored failed grade.

## Related integration evidence

The runner also collects the budget owner's physical reasoning controls from `RequestConfigured` and `Usage`. `BenchmarkReasoningEvidenceCollector` enriches matching admission observations with response identities without creating token counts or claiming backend compliance. Receipt-only configuration events cannot erase earlier request settings. A pre-response rejection retains the control observation even when dispatch is explicitly false and usage remains unknown.

The source slice verifies these observations and output-budget classification. Capability planning, all-in repair pricing, production orchestration, persisted GitHub recovery, Android execution and publication have separate owners and receipts in the encompassing 35-item repair.

## Formatting and source history

The ports were renamed and formatted after the historical 98-test run to satisfy the unchanged repository Kotlin lint policy. The [transformation receipt](../../intelligence-audit-30-2026-12-05/benchmark-fixture-port-transformation.json) binds every old/new path and hash, the recipe update and the verified formatter. The original 98-test receipt is unchanged and describes the original port bytes; the formatting-only check does not claim another test execution.
