# Gateway 20 and Intelligence 10 branch revision review

This review starts from draft PR #2651 at `c107ad4fe`. The [architecture ledger](../architecture/gateway-20-intelligence-10.json) records 310 identified implementations and 90 partial requirements. The increase of 13 applies to source implementation. Deployment, physical devices, provider behavior and signed publication have separate gates.

| Requirements | Change | Limits of the evidence |
| --- | --- | --- |
| M07, S07 | Check both names in a rename, directory boundaries, case aliases, build policy and worker ownership. A proven disjoint advance drops source selections, graph context and stale candidate state. Retain the task, consumed budgets, prior protected paths and journal. | Controlled comparison responses. An incomplete or ambiguous comparison stops adoption. |
| T07, T08, J10 | Accept only a confirmed descendant for the same PR. Validate the published tree without applying the old patch again. Read the branch after validation and check fresh CI against the original acceptance cases. | The host exercises successful and interrupted transitions in SQLite. No live concurrent write was performed. |
| M09 | Bind CI and file inventories to the PR and both revisions. Recompute the authorized file inventory digest including prior names. Recheck the reviewed evidence before approval and before merge. | 2,500 synthetic check contexts. A bounded check preview does not determine completeness. |
| V06, V07, V09, V10 | Compare explicit scope or accepted paths. Link source locations and comparisons at the observed revisions. Distinguish missing test mappings from missing current behavior receipts. Track recurring and resolved structural findings only across comparable inventories. | Advisory review. Source path matching cannot infer every behavior. Findings include 32 examples at most. Partial scans and truncated results cannot establish that a missing example was resolved. No GitHub review threads are closed. |
| D02, W05, R10 | Preserve full validation scope when running independent commands concurrently. For admitted policies, independently compare the exact candidate, immutable image, command order, exit codes and captured test reports against the approved contract before a generated commit. | Fixture Git and local subprocesses exercise the host verifier with controlled container transport. Coverage depends on the host-approved test mapping. A model's opinion grants no qualification. |

## Evidence

The [revision tests](evidence/gateway20-branch-revision-2026-12-12/host.json) include 14 cases. [Requalification](evidence/gateway20-branch-refresh-2026-12-12/) reran 244 distinct tests covering 258 prior evidence records. Case and suite totals overlap. The ledger contains 698 current host records and 72 historical records. 261 requirements have links to evidence.

The release gate still reports 11 recorded scenario passes out of 18. Android process termination, thousands of live CI contexts, concurrent branch changes, lost mutation responses, rate exhaustion, original task continuation and resistance to instructions embedded in repository content still need end-to-end qualification. Revalidate every recorded pass against the release candidate before publication.
