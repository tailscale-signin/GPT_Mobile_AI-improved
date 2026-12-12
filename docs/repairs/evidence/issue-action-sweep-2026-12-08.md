# December 8, 2026 issue-action sweep

Scope: the 16 open debug reports #3466–#3481 from build 153, inventoried on December 8. All new changes are on draft PR #2651 (`feature/windows-native-benchmark-kit`). Reviewed starting head a070473cfd69fe40c32ccf87ef32b6c931a713f3; current implementation head 02be0312f3098278a78100787b6dfa9c18c5a606. No forced updates or merge.

The owner requested closure once a report has received concrete action. "Actioned" here includes a targeted repair, regression, or documented mitigation for an intentional guardrail; it does not mean a fresh device run or every acceptance criterion passed.

| Issue | Evidence and action | Remaining validation |
| --- | --- | --- |
| #3466 | Search-call ceiling 24/24. ff6dafa6 improves retained-evidence continuation; a1dad0e7 adds exact 24-call regression. | Run the bounded continuation test. |
| #3467 | Second search-call ceiling report from the same run; same guardrail and regression. | Check reuse, not extra uncontrolled dispatch. |
| #3468 | 68 unmet criteria, 23 continuation blockers, 9 ready reads, 6/7 verified claims. Existing branch recovery preserves scope; 02be0312 adds outstanding required count, blocker grouping and prioritized resume policy. | Obtain missing exact-revision receipts; do not mark 68 rows passed. |
| #3469 | Phone index deadline after successful HTTP response. c72e54f1 clarifies local interruption, authorized status, issued cursor and incomplete coverage. Existing RepositoryGraphTool cancellation accounting remains authoritative. | Test on device; no proof of completed indexing from HTTP 200. |
| #3470 | 68 unmet, 8 continuation blockers, 9 ready reads, 4/5 verified claims; operation failure and unconfirmed graph index. c72e54f1 and 02be0312 preserve partial evidence and expose missing required work. | Reconcile graph status and finish authorized remaining reads. |
| #3471 | Latest branch contains bounded, scope-preserving expired traversal restart and single-grace handling; GitHubPaginationRuntimeResumeTest covers restart. | Reproduce actual workflow runs pagination on device. |
| #3472 | 68 unmet, one continuation blocker, zero ready reads, 3/4 verified claims; graph input required, precheck rejected. 02be0312 distinguishes blocked from ready work; latest branch pagination recovery is retained. | Obtain graph inputs and grants before attempting work. |
| #3473 | 68 unmet, 23 continuation blockers, 9 ready reads, 3/4 verified claims. Fixture minimum 27 calls and zero cleanup reserve. 02be0312 makes blocker count and safe completion order explicit. | Do not create a fixture until call allowance and cleanup reserve are sufficient. |
| #3474 | Delivery-time GitHub dispatch policy changed. Preserve completed receipts, invalidate stale dispatch decisions, re-evaluate against current policy, and rebuild the checklist only after validation. Existing DispatchPolicyRecoveryTest and PreparationReplayFence guard against silently replaying stale permissions. This documented mitigation is the action; do not disable the policy guard. | Reproduce policy change during delivery and confirm durable recovery. |
| #3475 | Multi-name selector used for single-action discovery. 70b68fdd clarifies corrections are local schema lookups, not repository calls; reuse contracts. Existing selector recovery tests exercise split lookups. | Verify actual provider follows the corrected calls. |
| #3476 | Missing issue number in context action. f12369dc preserves issue list filters and page size and resets page to 1; 7689ae57 adds regression. | Execute test and verify remote issue discovery. |
| #3477 | OS silenced audio despite granted focus, normal mode, and local ownership. ada7e135 improves specific guidance; f0eb1fcc adds persistent silencing test. | Real-device check; OS mic policy not bypassed. |
| #3478 | 2839 prompt + 1221 safety/reserve + 253 output = 4313 > 4096; 36 tokens remain after prompt/reserve. 07b3d055 improves compaction guidance; 68fe249e adds exact regression. | Run test and test compacted request; no arbitrary removal of reserve. |
| #3479 | 24576/24576 result bytes with 14/24 calls consumed. ff6dafa6 and a1dad0e7 improve evidence/cursor retention guidance and boundary coverage. | Continue with adequate explicit byte allowance. |
| #3480 | Issued unexpired saved issue-view cursor blocked by output limit. ff6dafa6 preserves continuation guidance; existing saved-page admission recovery tests cover this family. | Replay actual saved page under sufficient allowance. |
| #3481 | 19 claims, three verified, ten unmet criteria. 02be0312 exposes required blocker counts and policy requiring exact-revision matching receipts. | Acquire matching live evidence; do not waive verification. |

## Verification status

Source inspection and successful repository writes only. New regression tests have not been executed in this session. Hosted CI and physical-device validation must be checked against the exact resulting commit. These repairs improve recovery and diagnostics but do not certify that every reported runtime failure is eliminated or that a full GitHub integration acceptance run passes. Reopen any reproduced incident on a validated build.
