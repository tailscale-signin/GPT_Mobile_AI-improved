# Gateway 20 / Intelligence Engine 10 remaining implementation

Repository: `tailscale-signin/GPT_Mobile_AI-improved`.
Target: draft PR #2651, `feature/windows-native-benchmark-kit`.
Original inspected head: `a9992a9c6b5d51e7ab4143fc7764c2984318157d`.
Integrated upstream head: `a18c4e42584bf5fe01cd420b58fe59c6886fcf03`.

## First integrated implementation batch

This patch connects new behavior to the existing production owners. It advances
14 architecture rows to implementation identified, from 227 to 241 of 400. The
remaining 159 partial rows still require work. Identification is not full runtime
qualification, and none of the seven outstanding mandatory scenarios is promoted
by these host tests.

| Area | Production change | Advanced rows |
| --- | --- | --- |
| Coding | Pinned syntax declarations, exposed-source guards, full-result parsing and atomic multi-file proposals | U03, U05 |
| Test selection | Source dependency and compiler-call impact feed existing test discovery and approved checks, with explicit incomplete coverage | W02, W03 |
| Runtime | Measured shared CPU/RAM admission, exact reservation retirement and lower-priority scheduled validation | D10, AD08, AD09 |
| Android | Bounded SQL activity pages, stable history navigation and accurate independent unread counts | AF07 |
| Issues | Durable scoped inventory, report-derived contracts, impact/risk ordering and receipt-derived resolution drafts | Z01, Z05, Z06, Z07, Z08, Z09 |

Additional improvements remain part of partial requirements: independent recovery
of read-only HTTP worker subprocesses; per-request Android observer cancellation;
off-main storage access; and cross-page issue investigation candidates. The patch
does not claim durable host-global resource allocation, physical Android recovery,
verified shared issue causes or installed-runtime repair.

Implementation details and limitations:

- [Structured edits and affected tests](gateway20-structured-edits-and-test-selection-2026-12-12.md)
- [Runtime admission and worker recovery](gateway20-runtime-completion-2026-12-12.md)
- [Android observation and activity history](gateway20-android-continuation-2026-12-12.md)
- [Issue inventory, triage and resolution](gateway20-issue-intelligence-2026-12-12.md)

## Evidence and integration

The architecture ledger contains 28 new explicitly scoped evidence records, for
630 total records and 224 requirements linked to evidence. Seventeen selected
Python cases have an immutable actual-execution receipt that binds their working
source hashes, runner and log. The Kotlin receipts bind complete production
owners or identified declaration slices and describe substituted boundaries.
Historical evidence remains historical when its source changes.

The implementation was reviewed across independent work tracks. Review corrected
restricted-graph coverage metadata and a CPU allocation edge: a residual smaller
than Docker's minimum default-period quota now waits or reports a retryable
capacity block. It never rounds upward beyond measured available capacity.

Two concurrent upstream commits were incorporated before integration validation:
owner-bound public provider receipts and atomic profile-check receipt batches.
Their changes remain intact. The latter upstream state also changed the oversized
output qualifier without refreshing its recorded execution; integration runs the
real current qualifier again instead of relabeling the old receipt.

## Remaining completion gates

The recorded qualification baseline is 11 of 18 scenarios. Android process
termination, thousands of CI contexts, concurrent branch updates, lost GitHub
mutation responses, rate-limit exhaustion, original-task continuation and prompt
injection resistance still require their designated end-to-end evidence.

Full Android compilation could not run here because the unchanged guard could
not establish the required 8,960 MiB of verified RAM/cgroup headroom. Portable
Kotlin and exact-query SQLite tests do not replace Room, Compose or physical
device execution. Docker and Windows are unavailable in this environment.

The PR must retain its existing current-source CI, acceptance, signing, merge and
publication gates. This implementation checkpoint is not release completion.

## Observed integration validation

| Gate | Result |
| --- | --- |
| Canonical fast host gate | 1,456 passed; 7 declared skips |
| Complete Gateway Python gate | 3,096 passed; 40 declared skips |
| Browser bridge | 7 passed |
| New source-bound selected Python cases | 17 passed; unchanged executed inputs |
| Issue intelligence / resolution host JVM | 20 + 10 passed |
| Android observation / activity host JVM | 10 passed |
| Production DAO queries against SQLite | 3 passed |

These test populations overlap. The fast gate initially caught the upstream
qualifier mismatch, which was repaired by real re-execution. A subsequent
immutable Git-object provenance check failed once, then passed in isolation and
on the full canonical rerun without changing its verification policy. The two
later integrated commits changed only ledger/receipt data; the production files
executed by the full gates remain identical. The merged ledger preserves their
public-provider evidence and failed paging attempt, together with the newer
actual successful paging execution.
