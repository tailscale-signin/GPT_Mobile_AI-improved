# GPT Mobile PR branch repair — 2026-12-06

The live open-PR inventory contained only PR #2651, on
`feature/windows-native-benchmark-kit`. Work starts at
`3379c65128c4cc7e25c0cc37f7d85c722f01f0e1`, with main at
`6435462ac6f306d63b720205a9f2aafc33de1e4d`.

## Verified CI failures and repairs

Three failed jobs completed annotation generation but refused the next compiler
because their immediate memory observations were below the existing 8,960 MiB
requirement:

| Job | Observed available bytes | Evidence |
| --- | ---: | --- |
| PR unit production compilation | 8,760,926,208 | [job 145954481564](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/47608091115/job/145954481564) |
| Review APK compilation | 8,039,464,960 | [job 145962310020](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/47608091264/job/145962310020) |
| Baseline profile compilation | 9,063,571,456 | [job 145952529064](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/47608091347/job/145952529064) |

The same source completed another profile build with adequate memory. The repair
reuses the existing bounded admission wait after successful generation. Each
measurement remains recorded. The required 9,395,240,960 bytes, heap limits,
swap exclusion and immediate refusal of unknown observations remain unchanged.
A persistent shortage still fails; compilation itself is not retried by this
handoff mechanism.

The [diagnostic audit job](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/47608091092/job/145951302530)
hit its 30-minute test limit while test events were still passing. Its APK stage
then succeeded, and lint was cancelled at the overall 135-minute job limit.
The complete test suite now has a 55-minute step and a 53-minute process deadline
that retires its descendants before artifact collection. The overall 245-minute
budget covers all 233 minutes of individually bounded stages plus setup and
evidence uploads. Test selection, lint scope and failure propagation are retained.

The first published repair, `7df87635b76b509b953025f999b1ab426feb856e`,
passed hosted production compilation in the diagnostic and review APK jobs.
The [scope gate](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/47649448980/job/146081903797)
then identified 12 repair files missing from the release manifest. The follow-up
adds those exact paths and the repair description to the scoped release metadata.
The base revision, version, qualification, required workflows, limitations and
scope checker remain unchanged. Full hosted qualification remains pending.

The [canonical unit job on that revision](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/47649448980/job/146081903741)
then passed production compilation in 7 minutes 5 seconds, but its next immediate
unit-compiler observation, about 209 milliseconds later, saw only 8,804,282,368
available bytes against the unchanged 9,395,240,960-byte requirement. The unit
compiler and tests did not start. The unit-memory adapter now uses the same
bounded admission mechanism, with its default remaining one observation; the
five workflows that invoke it after production compilation opt into 30 seconds.
Equivalent downstream production checks and the APK catalog's isolated unit
check also use that wait. Initial heavy-stage admission remains immediate,
and unavailable observations or persistent shortages still refuse compilation.

The [full preview suite at `b9fc2c0f`](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/47652939281/job/146092915264)
completed 18,775 tests with two failures and seven skips after both compilers
passed. The adapter test still expected the former missing-model wording; its
exact event expectation now matches the intended fixed guidance, retaining the
no-engine-load and no-send checks. The selection cancellation test assumed outer
exception identity, which coroutine stack-trace recovery legitimately changes.
The failure reproduced with assertions or coroutine debug mode enabled. The test
now requires the exact exception class and message, original cancellation identity
within a bounded cause chain containing only cancellations, and no download.
All seven selection tests pass in each of four assertion/debug modes. These are
test corrections; production behavior and coroutine configuration are unchanged.

## Runtime report repairs

Issue #3293 identified a generic local-selection exception whose specific
guidance was replaced by `UNKNOWN`. A typed selection failure now distinguishes
a missing download from an incompatible accelerator package, retaining fixed,
actionable user guidance. Cancellation and higher-priority memory failures keep
their existing behavior; no download is started automatically.

The repeat-limit reports in #3294–#3312 lost an earlier DNS cause as `OTHER`.
The two existing closed DNS codes now survive the owned repeat history and both
client/server diagnostic sanitizers. Repeat limits, dispatch accounting, network
access and URL validation are unchanged. The redacted reports do not establish
the failed hostname or the underlying DNS cause.

The new diagnostic values negotiate explicit service support. Older reports
retain their existing requirements; an older reporter cannot receive an
unsupported new enum silently. The server contract changes are source changes,
not a deployment receipt.

## Validation boundaries

The task checkpoint records final commands and counts. Local validation includes
the canonical host gate, actual shell execution of memory-admission branches,
compiler handoff/termination controls, mirrored server contract tests and focused
Kotlin tests. The Kotlin host suites compile the changed selection/readiness and
repeat-history source with explicitly limited storage/DTO/Android boundary ports.
They do not establish full Android, Room, network transport or native lifecycle
qualification.

A continuation run at `7df87635b76b509b953025f999b1ab426feb856e` also passed
11 focused JVM tests: all nine `ToolRepeatHistoryDiagnosticsTest` cases and the
two changed `IssueReportSubmissionTest` methods. This compiled the actual report
serializers, validators and submission class with exact vocabulary declarations.
Android build metadata, SQLite exception types and an unused manual-redaction
entry point were explicit host ports; the separate durable outbox worker was
excluded. These results verify selective capability negotiation and submission
ordering within that scope, without claiming Android or outbox integration.
The completed hosted preview also passed all 75 `IssueReportSubmissionTest`, nine
`ToolRepeatHistoryDiagnosticsTest` and 11 `ToolRepeatAdmissionHistoryTest` cases.

Full Android compilation is not run in this workspace because the unchanged
memory gate cannot establish complete cgroup headroom. New hosted checks must
qualify the actual published PR revision. This repair does not claim a merge,
release, deployed reporting service or physical-device validation.
