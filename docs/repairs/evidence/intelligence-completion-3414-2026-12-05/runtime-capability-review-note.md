# Runtime diagnostic review and source-capability compatibility repair

Repository: `tailscale-signin/GPT_Mobile_AI-improved`

Branch: `feature/windows-native-benchmark-kit`

Integration base for this work: `8e49f5cf9e09f39162f2dfc7b9d1917a053a686d`; reviewed the shared uncommitted integrated candidate. No commit, push, workflow, release or feature-map change was made by this agent.

## Independent review

Reviewed `GitHubRunActivity`, `GitHubTerminalDelivery`, `VoiceMicrophoneLease`, `VoiceCaptureFailure`, the Moonshine capture catch/cleanup, `VoiceExecutionDiagnostics`, report capture/submission allowlists, corresponding Python contracts, authentication readiness, and the related new tests.

No concrete correctness, authority or privacy blocker remained in the reviewed activity/microphone changes. The activity snapshot contains only closed event stages and bounded counts; it does not infer dispatch, retry permission or task completion. The terminal boundary still propagates cancellation, fatal and authority failures. The microphone catch adds an observation to the original throwable before its recorder cleanup; the cause, stack and other capture fields are retained. Owner comparison is atomic; a released/replaced lease cannot be attributed to the prior run. The first available snapshot is retained. Owned capture observations do not claim the blocked-admission release prerequisite.

This is source review plus inspection of meaningful tests, not an independent Android execution claim.

Also independently reviewed the sibling's deterministic saved-page extraction and focused read scheduler. No concrete blocker found in their inspected scope. Extraction requires the exact native body/source hashes, known formats and unique selected calls/results. Real protocol failure, cancellation, privacy rejection or missing matching fresh provider completion cannot earn delivery. Quoted extraction is explicitly untrusted, incomplete excerpt evidence and shares the original note/metadata byte limit. Focused reads remain subject to current native acquisition decision, binding, repository/head, schema, read authority, remaining allowance, pending approval and unknown-outcome guards. The sibling owns the execution results for those tests.

## Confirmed compatibility issue and completed repair

The new `GITHUB_TASK_SOURCE_REQUIRED`, `GITHUB_TASK_SOURCE_MISMATCH` and `GITHUB_TASK_SOURCE_SCHEMA_REQUIRED` codes initially reused `REPOSITORY_READ_PROGRESS_V1`. An older receiver already advertises that capability while rejecting the new closed codes. That let Android pass readiness and submit a report the receiver would reject permanently.

Added the distinct `GITHUB_TASK_SOURCE_BINDING_V1` capability:

- The repository report JSON contract declares the marker and exact three-code subset. The generator emits the identical Kotlin/Python descriptor and rejects a capability code outside the public error vocabulary.
- Android submission requires the new marker for actual top-level failure codes, original interruption codes, validated event codes and nested tool/causal/voice failure fields. Tool reports retain the existing repository capability as well. Prose mentioning a code does not trigger negotiation.
- Authentication advertises the new marker only in bounded extended readiness. Plain readiness stays 1,022 bytes.
- The deployment readiness probe now requires the task-source marker plus `GITHUB_RUN_ACTIVITY_V1` and `VOICE_MICROPHONE_OBSERVATION_V1`, so a pre-change deployed reporter cannot be mistaken for a fully compatible receiver.
- Failed capability negotiation retains approved report bytes, returns `REPORT_SERVICE_UPDATE_REQUIRED` without automatic retry, and does not invoke the POST dispatch marker.

No activity, microphone, authorization, execution, acceptance or freshness semantics were changed by this compatibility repair.

## Changed files for this additional repair

- `docs/contracts/repository-operation-report-v1.json`
- `scripts/generate_diagnostic_schema.py`
- Generated `authentication/repository_operation_report_contract.py`
- Generated `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/RepositoryOperationReportContract.kt`
- `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/IssueReportDiagnostics.kt`
- `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/IssueReportSubmission.kt`
- `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/IssueReportSubmissionTest.kt`
- `authentication/issue_report_app.py`
- `authentication/test_app.py`
- `scripts/check_issue_reporting_configuration.py`
- `scripts/tests/test_issue_reporting_configuration.py`
- `scripts/tests/test_generate_diagnostic_schema.py`

`ToolReportDiagnostics` needed no additional change because its error vocabulary already consumes the generated contract. Gateway Kotlin/Python schemas remained synchronized with the same three source-error codes; the generator check passed.

## Validation actually executed

Command:

```text
python3 -m unittest authentication.test_app authentication.test_incident_report_contract scripts.tests.test_issue_reporting_configuration scripts.tests.test_generate_diagnostic_schema
```

Result: **252 tests passed**, 2.033 seconds. Log: `/tmp/gptmobile-audit-3414/source-report-capability-tests.log`.

The tests exercise actual authentication readiness/report HTTP boundaries, old capability inventory rejection, exact typed error-code acceptance, unknown code rejection, new required deployed capabilities and shared generation consistency. The service fixture advances its existing admission clock between independent reports; production rate limits are unchanged.

`python3 scripts/generate_diagnostic_schema.py --check` passed. Ktlint formatted the three changed Kotlin diagnostic/test owners with exit 0. `git diff --check` passed.

Added but **not executed here**: the real Android/OkHttp `IssueReportSubmissionTest` regression covering 3 codes across 6 approved report locations, no POST before the new capability, original byte delivery after upgrade, and a separate free-text non-trigger test. These are reserved for the hosted Android test gate; this note does not claim that gate passed.

All additional source files are ready for root integration and frozen at handoff.
