# Gateway 20 issue inventory, triage and resolution evidence

Repository: `tailscale-signin/GPT_Mobile_AI-improved`.
Integration target: PR #2651, `feature/windows-native-benchmark-kit`.
Starting PR revision: `a9992a9c6b5d51e7ab4143fc7764c2984318157d`.
Starting main revision: `6435462ac6f306d63b720205a9f2aafc33de1e4d`.
Work checkout: `gateway20-finish-20261212`; integration retains concurrent commits.

## Runtime changes

`GitHubWorkspaceClient` now retains issue-list observations in
`GitHubIssueInventory`, using the existing encrypted repository state store. The
scope includes the API host, account, connection, conversation and task. Each
scan binds its state, ordering, page size and continuation. Atomic store updates
prevent concurrent duplicate pages from replacing accumulated rows, and disk
reopen preserves the original continuation. A partial or inconsistent refresh
keeps the prior completed scan. Only a complete scan replaces membership; added,
changed and absent issue numbers remain separate. Absence from a query never
proves closure or deletion.

The mirror holds up to 512 issues and 2 MiB of projected state. It retains compact
metadata and bounded derived observations, not issue bodies. Capacity exhaustion
is reported without replacing a complete inventory. A failed retention write
does not discard a successful GitHub read. Observations remain explicitly
non-atomic and cannot authorize mutations; mutation flows still require their
existing current reads and guards.

Authenticated GraphQL issue discovery now requests database IDs and up to 32
labels. Previously the issue-intelligence advisory received neither labels nor
body on that route, making its priority information empty. Label truncation is
explicit. An `issue_context` read enriches a retained row only when issue ID,
update time and state match. A newer or foreign detail cannot silently rewrite
an older scan. Cross-page triage consumes the completed scan, retaining unknown
dependency states and treating missing bodies as requiring a detail read.

Prioritization uses reported dependency state, explicit priority labels and
explicit risk labels. Impact categories include security, data loss,
availability, accessibility and performance when a matching label is present.
Missing or truncated reports retain their uncertainty. Matching error signatures
remain candidate groups; the system does not claim that they establish a shared
root cause.

`GitHubIssueTriage` now emits a revision-bound reported contract. It preserves
reproduction steps, groups explicit acceptance bullets and their continuation
lines, and falls back to an explicitly reported expected result. Fenced examples,
quoted instructions and empty template placeholders cannot become criteria.
The issue update time and bounded-body digest identify the input. Checked boxes
do not establish passing verification, and report prose obtains no authority
beyond the already accepted task. Truncation and missing verification definitions
remain visible.

`GitHubIssueRemediation.assess` now regenerates `GitHubIssueResolution` from its
revalidated per-issue phases and linked receipts. The result contains:

- Source locations with the exact commit, blob and actually captured line range.
- Published change receipts and matching PR observations, with links using the
  native receipt's recorded origin, including GitHub Enterprise origins.
- Verified test receipt IDs and outstanding required phases.
- A deterministic resolution-comment draft that distinguishes source changes,
  tests, closure, publication and installed-runtime evidence.

The existing acceptance ledger carries this projection through persisted
checkpoints. Revoked source evidence, missing change receipts or absent tests
remove the corresponding positive statements when the assessment runs again.
Repair-only tasks retain the keep-open constraint; closure-only tasks cannot
acquire claims about fixes or passing tests. No comment is posted by this change,
and a drafted comment never supplies mutation authority.

## Requirement mapping

| Requirement | Implementation evidence and limits |
| --- | --- |
| Z01 | Durable, query-bound issue inventory is connected to both list transports and detail reads; restart, refresh, capacity and concurrent update behavior are exercised on the host. This is a bounded observation mirror, not a continuous background watcher or an atomic upstream snapshot. |
| Z05 | Accepted issue diagnosis maps actual pinned source receipts to commit/blob/range locations. Reported source links alone cannot become verified reads. |
| Z06 | Structured report-derived reproduction and acceptance candidates retain source identity, boundaries and missing-definition state. Semantic acceptance of arbitrary prose and actual execution remain separate. |
| Z07 | The runtime prioritizes issues by explicit impact/risk/priority signals and observed dependency state, with missing reports and unknown dependencies disclosed. Labels do not prove exploitability or severity. |
| Z08 | Per-issue assessments link published fix receipts, matching PR heads and exact-revision test evidence. This does not establish merge, release or device success. |
| Z09 | Resolution drafts are generated from independently rechecked stages and preserve remaining work, including runtime qualification. Posting uses the existing separately authorized comment path. |
| Z04 | Still partial: cross-page shared-failure candidates exist, but semantic shared-root-cause verification is not established. |
| Z10 | Existing guarded closure and keep-open policies are preserved. No new generalized issue-closure policy or claim of physical resolution is introduced. |

AK02 milestone and dependency mutation owners are unchanged by this patch.

## Verification scope

The actual-source issue-intelligence harness executes the complete inspection,
triage, intelligence, inventory and encrypted store owners with controlled remote
responses. Its 20 cases include disk reopen, duplicate/concurrent pages, cursor
and account mismatch, incomplete refresh, unknown dependencies, reported risk,
capacity, source-bound contract extraction and exact-revision detail enrichment.

The actual-source issue-remediation harness executes the complete remediation,
resolution, operation-acceptance and repair-verification owners with exact
production declaration dependencies. Its 10 cases include repair-only,
closure-only, revoked proof, missing test/commit evidence, source-origin handling
and rejection of ranges outside the captured source window.

Run with the pinned compiler/dependency bundle:

```bash
python3 scripts/validation/issue_intelligence_host.py --dependencies <pinned-dependencies> --out <evidence-directory>
python3 scripts/validation/issue_remediation_host.py --dependencies <pinned-dependencies> --out <evidence-directory>
```

The harnesses record tested source and dependency hashes with their output. These
are scoped host tests; Android networking, UI integration, Android Keystore,
physical process termination and the seven remaining end-to-end qualification
scenarios are not established by these results. Current-head CI and the existing
full validation, merge and publication gates remain required.

Observed results: **20/20 issue-intelligence tests** and **10/10 remediation tests**
passed. Changed Kotlin files pass ktlint. Exact tested-source receipts and logs:
[inventory/triage evidence](evidence/gateway20-issue-intelligence-2026-12-12/receipt.json)
and [resolution evidence](evidence/gateway20-issue-resolution-2026-12-12/receipt.json).
The latter compiler log includes two existing unnecessary-safe-call warnings in
production declaration slices; neither scope reports a failure or skip.
