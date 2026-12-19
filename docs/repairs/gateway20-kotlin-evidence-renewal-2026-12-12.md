# Gateway and Intelligence host verification

The [architecture ledger](../architecture/gateway-20-intelligence-10.json) identifies 319 implementations and 81 partial requirements. The seven end-to-end scenarios listed in the [branch review](gateway20-branch-revision-review-2026-12-12.md) remain open. The release gate also requires fresh results for earlier passes.

## Current source bindings

I reran the 72 historical JVM cases selected below. All 793 host records now match the recorded source hashes. This is a measure of source freshness. There are still 133 requirements without a linked case. Shared cases, wider suite totals and individual reruns overlap.

| Scope | Suite passes | Individually verified records |
| --- | ---: | ---: |
| [Android task observation](evidence/gateway20-kotlin-renewal-2026-12-12/gateway_android_observation.json) | 93 | 3 |
| [Passive synchronization](evidence/gateway20-kotlin-renewal-2026-12-12/gateway_passive_sync.json) | 31 | 26 |
| [Issue triage and investigation](evidence/gateway20-kotlin-renewal-2026-12-12/issue_intelligence.json) | 20 | 9 |
| [Issue planning](evidence/gateway20-kotlin-renewal-2026-12-12/issue_planning.json) | 16 | 16 |
| [Issue remediation](evidence/gateway20-kotlin-renewal-2026-12-12/issue_remediation.json) | 10 | 6 |
| [Workflow policy](evidence/gateway20-kotlin-renewal-2026-12-12/runtime_action.json) | 27 | 2 |
| [Failure recovery](evidence/gateway20-kotlin-renewal-2026-12-12/recovery.json) | 32 | 10 |

The production workflow-policy suite passed. Its separate negative control removed the exact source-head check and produced the expected failure. Only production classes were used for the recorded cases.

Each receipt names its host harness, compiled inputs, declaration excerpts, substituted interfaces, dependency hashes and log. The first six suites were compiled from the validated inputs at the earlier revision recorded by each harness. Their source hashes were checked again before and after the individual reruns. The recovery harness includes a new optional mode, `--gateway-recovery`, whose exact source hash is recorded. The individual reruns used `8ad6b3721` with the two validation runner files in the working tree. Absolute build and test commands have been omitted from the embedded suite records. The receipts retain the original suite receipt digests.

To repeat an individual check, run the recorded harness with the verified dependencies and the same mode. Compile [GatewayLedgerCases.java](../../scripts/validation/GatewayLedgerCases.java) against JUnit 4.13.2. On the harness's production classpath with the runner added, pass a fully qualified test class and its method name as two arguments. Each selection must run exactly once without a failure, assumption failure or skip. These tests exercise portable JVM behavior. Physical Android recovery, the installed Windows runtime, Docker and authorized GitHub failure scenarios have separate qualification gates.

## Pocket CI follow-up

The [native speech job](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/49023319442/job/150790998174) passed publisher recordings but failed the generated French sample `fr_fr-1.wav`. The three observed non-final crops ended at frames 12,780, 18,780 and 24,780. The final known word began at frame 28,380 in the full-window control. The regular 30,780-frame check would fall outside the allowed window.

The [capture change](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/commit/8ad6b3721e6f533ee172be278e6f208aaa2d1d0f) adds an opportunity for an idle worker to retry at the midpoint following a rejection. Replaying the recorded PCM with the original failure notifications and withholding the new results produced exact additional sample prefixes at 21,780 and 27,780. The caption host suite passed 279 tests, the receipt runner passed 23 tests, and native CTC contract checks passed. A successful schedule replay provides no acoustic verdict for either new crop. That requires the real pinned model run.
