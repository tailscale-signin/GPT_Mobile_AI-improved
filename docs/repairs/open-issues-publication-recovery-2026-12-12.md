# Publication ownership recovery — December 12, 2026

This continues the closed-issue repair on draft PR #2651,
`feature/windows-native-benchmark-kit`, from `2c7e6b904` against main
`6435462ac6f306d63b720205a9f2aafc33de1e4d`. No new open issue was present.
Concurrent changes are preserved; the adjacent task records the integrated parent.

## Confirmed defects and repairs

### A rejected request retained branch ownership

The local publication gate treated every saved engineering binding without a job
as uncertain. A definitively rejected admission therefore continued blocking
native writes after repository recovery had already classified it as rejected.

`GitHubTool` now reads the retained admission state for a binding without an
observed job. The gate releases that local claim only for a valid retained
`REJECTED:<status>` state or an observed terminal job. Pending, dispatching,
missing and unknown states still hold ownership. An observed active job continues
to block even when an older admission record says rejected.

The stored rejection is evidence of a confirmed admission outcome; the helper
does not classify raw HTTP responses. Raw 408/499 and unqualified server errors
retain uncertain outcomes upstream. Earlier uncertain attempts also override a
later rejection. A confirmed non-dispatch rejection may legitimately carry a
server error code. No shared Gateway reservation or execution journal is cleared
by this local ownership decision.

### Qualified PR heads bypassed the local branch comparison

For a same-repository pull request, `Owner:topic/A` and `topic/A` name the same
head branch. The previous literal comparison allowed the qualified selector to
miss a saved claim for that branch.

The conflict comparison now removes the matching repository-owner qualifier for
`create_pull_request`. Repository owner matching ignores case; branch matching
preserves case. Other fork owners remain distinct. Actual HTTP arguments,
credential admission and the shared Gateway publication reservation are unchanged.

## Verification

The [retained evidence](evidence/open-issues-publication-recovery-2026-12-12/validation.json)
identifies the source and boundaries of each run. Nine final JVM cases pass:
four publication-gate cases and five existing route cases. These compile the
actual portable production units. The Android caller, repository, store and
resolver are inspected and hash-bound; they are not compiled by this harness.

The historical negative control has two expected failures and two passing
controls. It uses the original gate and the original caller's terminal projection
at the portable seam. Its test revision predates additional raw-status negative
cases in the final suite. It is not full Android execution.

The clean starting revision completed canonical host validation: 1,523 tests ran,
1,514 passed and nine were skipped, with exit zero. An earlier focused Gateway
review at `9cb32d86d` passed 131 distinct cases. Later concurrent credential changes
are recorded separately; these historical counts are not added to later reruns.
The integrated Gateway source at `37c21142b` passed 142 distinct cases, including
the earlier 131 plus eleven credential-projection regressions. Its receipt binds
165 imported or related source hashes. External boundaries are substituted.
The integrated repair candidate completed the canonical host run with exit zero:
1,525 tests ran, 1,516 passed and nine were skipped. Its staged input tree and bound
sources remained unchanged throughout execution. The final receipt metadata was
then recorded without changing the tested implementation. Source identity and
full output are retained in the adjacent task and validation receipt.

Kotlin formatting and whitespace checks passed for the three implementation/test
files. Generated source inventories are refreshed from actual source. Historical
architecture receipts retain their original input hashes; a changed source does
not become qualified by rewriting those hashes.

## Publication boundary

This repair remains on the existing draft PR. The exact current required checks,
base freshness and all existing acceptance conditions remain required for merge
and release. Host tests do not establish full Android/Room integration, physical
process recovery, native Windows behavior or simultaneous live GitHub publication.
The original signed-publication hold is retained.
