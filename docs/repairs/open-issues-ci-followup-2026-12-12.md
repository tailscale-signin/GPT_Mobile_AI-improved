# Issue-repair CI continuation — December 12, 2026

The original 16 issue records remain closed under the user's action-taken policy.
The continuation began at `73885483456d17cb16625412daed437cf920032e` on draft
PR #2651 and found no new open issues. It addresses current qualification blockers
without changing the recorded outcomes of the original incidents.

## Confirmed findings and corrections

### Benchmark formatting

Diagnostic preflight job `150878679984` and Kotlin formatting job `150878715004`
reported the same `standard:condition-wrapping` error in
`BenchmarkAcceptanceTargets.kt`. The resource and provenance preflight had passed.
The exact error was reproduced with ktlint 1.3.1, corrected, and checked again.
The file's non-whitespace bytes did not change.

Concurrent commit `1f6bda526b7ba2bf86af184d0c50ba2a33f50378` published the
identical correction while this review was running. The blob identities were
compared before preserving that commit, so this continuation does not add a
duplicate source repair. Its diagnostic preflight job `150880601170` passed.

### A delayed older environment job could cancel a newer candidate

Development environment run `49050646814` passed Python and Node preparation.
Android job `150878780666` was cancelled one second after creation, with no runner
or executed steps. The live annotation identifies replacement by another waiting
request in the same recipe/profile concurrency group. It does not show an Android
build failure.

The preparation concurrency group now includes the exact candidate head as well
as the profile and recipe. A delayed earlier workflow therefore cannot replace a
different candidate's waiting job. Duplicate requests for the same candidate keep
the existing bounded pending slot and do not cancel active work. Checkout refs,
offline execution, artifact identities, permissions and qualification assertions
remain unchanged. Distinct candidates can consume additional runner capacity.

Four tests evaluate the checked-in YAML expressions and model the documented
default one-running/one-pending admission. The old configuration fails the
out-of-order-arrival regression for nine combinations of event and profile. The
new configuration passes all four tests. Other controls cover duplicate candidates,
independent recipes/profiles, exact checkout and artifact identity, and mandatory
offline execution. This models admission; it is not a hosted Android execution.

GitHub's [concurrency documentation](https://docs.github.com/en/actions/how-tos/write-workflows/choose-when-workflows-run/control-workflow-concurrency)
describes default pending-slot replacement separately from cancellation of active
work. The fix uses existing candidate expressions and does not require a newer
queue property or a different workflow validator.

### Exact release scope omitted recent authorized files

At `1f6bda526`, the strict scope checker found 116 changed paths absent from
`release-scope.json`: ten production paths, twelve tests, six host runners,
three report/task files, and 85 evidence files. These include the original issue
repairs and concurrent service, merge-queue, package and inference-admission work.
The candidate also needs exact entries for this CI follow-up's files.

The reviewed paths are enumerated individually. The exact base commit, scoped
qualification mode, required workflow list and all existing limitations remain
unchanged. No directory or wildcard allowance is added. Release notes describe
the added work and its qualification limits, including the independent review of
the concurrent production paths.

The concurrent service scope covers optional Windows supervision through the
existing runtime owner, protected Gateway-owned MCP settings, approval-bound queue
submission with destination confirmation, locally reviewed private-package
administration, and request-time Android helper/reviewer admission. The installer
and PowerShell registrar are not described as host-qualified. Native Windows,
live protected GitHub operations and provider/device execution still need their
own evidence. Service registration uses an operator-selected installation-owning
account; no broader administrator-group exclusion is inferred from SID checks.

### Concurrent publication work preserved before publication

The guarded update detected concurrent commit `b9dbfeb11baa0c7896ffff6b8ffcdafdba340d40`.
It was preserved by fast-forwarding before rebuilding this candidate. Review covered
Android callers and the publication fence, Gateway admission and authentication,
operator reconciliation, and retained source-bound receipts. No material blocker
was found in that scoped review.

Add repository publication reservations shared by configured Android native GitHub writes and engineering publication through the same Gateway. Bind attempts to their original owner and target, retain uncertain outcomes, prevent delayed acquisition from reviving withdrawn attempts, and support exact local operator reconciliation.

The December 12 shared-publication control coordinates one configured Gateway and reserves the entire GitHub host/repository; separate installations and Android sessions without a configured Gateway remain independent. Configured phones require compatible Gateway support. Scoped SQLite and JVM policy evidence does not qualify Android HTTP transport, physical process-death recovery or simultaneous live GitHub writes. Local operator reconciliation retires only an exactly reviewed reservation and does not clear the Android execution journal.

That concurrent commit contributes 22 additional previously unlisted paths. The
final scope repair enumerates 155 exact paths: the original 116 omissions,
17 follow-up paths including the final validation receipt, and those 22 concurrent
paths. All 87 prior limitations, the exact base, publication request and ten required
workflows remain unchanged. Three additional limitations describe the reviewed scope.

## Verification and publication boundaries

The adjacent task record and `evidence/open-issues-ci-followup-2026-12-12/` contain
the reproduction, fixed configuration, source hashes and observed validation results.
Copied log lines omit trailing whitespace; their substantive output is retained.
The old-group failures are negative controls and are not passing test counts.

The final focused runs passed 20 tests: four development-environment admission
cases, nine release-scope policy tests, two local operator-reconciliation tests
and five Gateway phone-publication tests. The earlier focused run also passed
its original 13 development-environment and release-scope cases. Pinned actionlint 1.7.7, CI policy, staged scope validation and
whitespace checks passed. The complete canonical fast run was interrupted by a
session interruption before its terminal summary; its partial log is retained
and no whole-suite pass is claimed for this continuation.

Hosted APK job `150880590439` passed full production Kotlin compilation on parent
`1f6bda526`; APK assembly and the other required checks were still running or
pending at observation. That compilation predates the concurrent `b9dbfeb` runtime
changes and does not qualify this candidate. This follow-up changes workflows and
release metadata, and current-head hosted qualification remains required.

The current branch's Android, CodeQL and complete integration jobs must qualify
their actual source revisions. An older successful job or a cancelled job cannot
replace those results. The active main ruleset requires the exact current
`Required verification` and `Analyze (java-kotlin)` checks, with base freshness.

The existing fifteen-item Adaptive Intelligence signed-publication hold remains
unchanged. This CI correction does not promote those acceptance items, any
physical-device scenario, or the entire Gateway architecture to qualified status.
It neither merges the draft PR nor publishes a signed application or installer.
