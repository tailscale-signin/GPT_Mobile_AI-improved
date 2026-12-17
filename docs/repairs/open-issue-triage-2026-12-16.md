# December 16 open issue repair and qualification ledger

Target: draft PR #2651, `feature/windows-native-benchmark-kit`. Starting revision: `4f06f53e503c60f7eb357a852c974d14fd0b8b5f`. Inventory: 32 open incident reports, #3850–#3881, observed across six installed revisions. Do not equate issue closure under the requested action-taken policy with live runtime verification. No diagnostic payloads or credentials are copied here.

| Reports | Observed failure | Action on current PR | Remaining qualification |
| --- | --- | --- | --- |
| #3881, #3879, #3878, #3877, #3876 | Provider privacy configuration refusal | Preserve current typed prerequisite through generic task failure (a893304a, eaaa65a8), regression 81b0dd18. Keep ZDR and no-replay protections; select a compatible authorized endpoint or explicitly repair configuration. | Live selected-profile privacy admission; no silent downgrade. |
| #3870 | ZDR catalog contains no matching model endpoint; repository target not verified | Same prerequisite projection now distinguishes repository from privacy and preserves explicit recovery guidance. | Confirm selected repository/ref and compatible authorized route on installed runtime. |
| #3880 | Groq HTTP 401, zero visible bytes | Explicit 401/403 response vetoes automatic replay even if provider body says retryable (a512d05e, 31fcb9fb). Existing provider rejection message handles credential repair. | User reconnects correct credential; run live smoke test. |
| #3872, #3871 | Effective context ceilings 8192 and 7284 despite advertised catalog 1048576 | Preserve typed context-budget action (a893304a, eaaa65a8, 81b0dd18); reviewed existing ProviderTokenCalibration, which isolates estimates by runtime and request shape. | Replan bounded request, verify measured provider capacity; never assume catalog maximum overrides configured cap. |
| #3875, #3862, #3861, #3860 | Missing acceptance capability (4/7 and 0/1 criteria) | Explicit prerequisite guidance in GitHubEffectiveRecovery; current verification and reconciliation fences remain. | Identify missing live capabilities and complete remaining criteria; no fabricated acceptance. |
| #3867 | Accepted task time window exhausted | Existing GitHubEffectiveRecovery deadline fence and savedStageDeadlineCannotAdvertiseContinuationOrVerification test retained. | Start an explicitly authorized new time window; do not reset deadline implicitly. |
| #3874, #3866 | Generic incomplete task, no typed cause | Reviewed incomplete-task projection; preserve original failure, no automatic replay. | **Unresolved:** obtain original run/checkpoint evidence before claiming root cause. |
| #3873 | One tracked unresolved dispatched operation | Regression 81b0dd18 preserves uncertain outcome precedence over typed admission failures. | **Unresolved remote operation:** reconcile original receipt in installed runtime; no automatic replay. |
| #3865 | CI evidence has no matching claims | Reviewed GitHubReplayRecovery exact saved-page identity and GitHubEffectiveRecovery publication guidance. | **Unverified:** reopen exact CI revision and match eligible evidence, then rerun acceptance. |
| #3864, #3863 | GitHub transient network failure | Reviewed GitHubTransportRecovery exact-read eligibility and GitHubTransportWaitTest deadline/cooldown and uncertain-write coverage. | Live transport recovery and completion of retained task. |
| #3859, #3858, #3857 | Comparison required; HTTP 304 APP_ERROR | Verified GitHubWorkspaceClient has one unconditional recovery read when body is missing; added direct regression 1c8187a1; explicit comparison recovery label in a893304a. | Execute current-head tests and revision-bound comparison on device. |
| #3856 | Source unavailable plus reconciliation required | Reviewed SearchFailureRecovery unknown-outcome veto and trusted-read partial evidence boundary, regression 81b0dd18 retains reconciliation priority. | **Unresolved:** inspect original outcome before further execution. |
| #3855, #3854, #3853, #3852 | Repeated search prechecks without source | Reviewed MultiEngineSearchTool bounded member recovery and TrustedSearchRecoveryTest coverage; source absence must remain distinct from successful zero-result search. | Restore authorized search connection and verify fresh sources on device. |
| #3851, #3850 | URL timeout and DNS failure | Reviewed ReadUrlToolTest transient precheck, DNS dispatch prevention and redirected timeout coverage. | Live DNS/route recovery; do not weaken private-IP or redirect protections. |
| #3868 | Android microphone permission denied | Preserve explicit permission evidence when native cause is generic; release-unconfirmed remains dominant (d1bea26c, 5198ac7f). | Grant OS microphone permission and explicitly retry. |
| #3869 | Audio focus denied after four attempts | Reviewed AndroidVoiceAudio focus retry and retained captions path; no automatic repeated synthesis or voice capture. | **Unverified:** actual MediaPipe/Pocket audio-focus contention needs device reproduction. |

## Qualification

New Kotlin source and regression changes were written directly to the current PR branch. Tests were added but not executed by this connector session. Existing test source was inspected, not run. No claims of Android compilation, CI success, production release, live provider connectivity, or resolved remote mutations. Main remains unchanged.

Reports closed after source action or verified existing mitigation should refer to this ledger and distinguish report disposition from incident recovery. Reports requiring the original unknown operation or missing evidence remain open until those prerequisites are resolved, unless separately documented as administratively dispositioned by the maintainer.


## Follow-up: remaining six reports

Starting head `0cc139c06233`. Subsequent source changes and regression tests:

- #3874 and #3866: typed acceptance diagnostics identify missing workflow/job, repository input, operation identity and continuation prerequisites; prioritize concrete acquisition blockers over generic evidence producer planning (`aeea290b`, `840f313e`) and show a specific prerequisite in incomplete-task responses (`14704575`, `2e5c9393`). No fabricated acceptance or new authorization.
- #3873 and #3856: unsupported observed-outcome records cannot settle operations; completion preserves explicit reconciliation action and false replay/retry/resume flags (`23aae50c`, `53e5c35e`). The original remote operations remain unresolved; do not replay them.
- #3865: zero eligible CI receipts with missing claims select targeted read-only CI proof acquisition at the accepted revision and latest attempt, without workflow rerun (`7e3f34cd`, `e5485625`). Approval gates still take precedence.
- #3869: one additional bounded 2.5-second focus settling interval on the normal route only, with stale terminal-denial guard; five attempts maximum on this route, no playback without Android focus grant (`8660ecb9`, `d0559971`). Actual device audio focus remains unverified.

All six have source action and regression coverage changes. Under the requested action-taken policy, incident reports may be closed administratively, without claiming original outcomes settled, CI passed, or a device release shipped. New tests not executed in this session; hosted exact-head qualification remains required.