# GitHub tool test: accurate results with less work per call

**Status:** implemented, 24 December 2026. Checked with host tests, not on a phone.
**Builds on:** [Intelligence Engine 25](intelligence-engine-25.md) and [27](intelligence-engine-27.md), on the integration branch of PR #2651.
**Source:** one partial diagnostic export of a read-only tool test on a phone (85 calls, 11 minutes). The data is private and not part of the repository.

## 1. What went wrong

| Observation | Cause |
|---|---|
| The CI failure reader named `digest-mismatch: error`. That line is a setting of an action, not an error | The failed step started and ended in the same whole second, so its lines were not found. The search then took the first line with "error", which was in a step header |
| `changes`, `callers`, `callees` and `impact` passed without showing a change or a call | An unfinished comparison returned no file, and the map question used a Gradle variable that nothing calls |
| `agent_merge_status` passed on a 404 | GitHub answers 404 both for "not enrolled" and for "not allowed to see" |
| Saved values were cut: `COMMENTED` became `C` | The size limit shortened every string, also states, identifiers and links |
| Reading saved reviews took hundreds of tiny pages | Each fragment of 48 characters was returned as its own record |
| The report contradicted itself: "0 excluded" beside 79, "Calls used: not recorded" beside 85, a Gateway credited for the phone's map, and no word about the failing check of the pull request | The report read other fields than the ones that the run had filled |
| The time between two calls was about half of the run | After every read the app hashed the same arguments and tool contracts again, and rewrote the complete matrix (over 1 MB) |

## 2. What changed

| Part | Class | Change |
|---|---|---|
| Failed step | `GitHubCiLogPage`, `GitHubWorkspaceClient`, `GitHubCiDiagnosis` | A step inside one second is found by its error marker and its `Run` header. Headers list settings and never name an error. `failure_output` and `step_output` carry the printed lines |
| Cut values | `ToolObservationRetention` | A state, identifier, number or link is complete or `[omitted]`. Shortened prose ends with `[cut]` |
| Saved text | `GitHubSavedFragments`, `GitHubResultViews` | Neighbouring fragments are returned as one record. Issued cursors stay valid |
| Changed files | `GitHubPinnedTreeComparison`, `GitHubRepositorySession`, `GitHubBoundedObservation` | An unfinished comparison names up to 20 files that it confirmed. `files` stays empty until the list is complete. Without a named file, the check is not proven |
| Map questions | `GitHubSelfTestGraph` | `callers`, `callees` and `impact` start at a symbol with an observed call. An empty answer proves nothing when a call was seen before |
| Unclear answers | `GitHubInapplicableChecks` | `agent_merge_status` with 404 is listed as "No clear answer" and never as passed |
| Report | `GitHubIntegrationReport`, `GitHubObservedCheckFailures`, `GitHubIntegrationAcceptance` | Counts come from the run. The phone's map has its own line. Failing checks of the repository are named |
| Work per call | `GitHubActionIdentity`, `AgentToolDefinition`, `GitHubIntegrationRunContext`, `GitHubVerifiedSession` | See 3 |

## 3. Work per call

- Two calls are compared directly. Before, both sides were written as text and hashed for each comparison.
- A tool definition computes the digest of its contract once.
- An execution context that already passed its check is not hashed again for each receipt.
- In a read-only run the matrix is saved every 15 seconds and at every stop. Each receipt is still saved in
  every round, and the matrix follows from the receipts. This replaces the last sentence of the second copy
  rule in Engine 25, 3.3. Runs that write save the matrix in every round as before.

| Synthetic read-only run on a build host | Before | After |
|---|---|---|
| Calls | 82 | 82 |
| Saved data | 95 MB | 23 MB |
| Time in the app | about 22 seconds | about 15 seconds |

The values are from one build host. The gain on a phone was not measured.

## 4. What stays open

- Nine map operations need a Gateway, and the test does not write. Both stay listed as not run.
- GitHub limits the file list of a pull request. A pull request with thousands of files stays a sample.

## 5. Steps only the owner can take

The same run was limited by four things that no code can change for the owner. The report now names them in
one section, "Steps only you can take". `GitHubOwnerSteps` adds a step only with proof from the run.

| Step | Shown when | Proof |
|---|---|---|
| Limit the GitHub sign-in | The current sign-in has rights beyond the repository, for example to delete repositories | The access that GitHub reported with its answers. Fine-grained tokens and app sign-ins report none |
| Select the branch of this app | The test read another branch than the one that this app was built from | `APP_SOURCE_BRANCH` of the build and the locked context of the run |
| Assign a Gateway | Checks were left out because they run only on a Gateway | The exclusion reason of each check |
| Turn on app logs | A required check failed and app logging is off | The state of the switch. A private conversation is never logged and gets no step |

- A step changes neither the result nor a count, and the app never carries it out.
- Only builds from CI know their branch. A pull request build carries a merge commit that is on no branch, so
  the app compares branches and not commits. Local builds and tags show no such step.
- A build for a pull request from a fork names the branch of the fork.

## 6. One Mac machine for the Gateway matrix

The Gateway matrix needs both Python versions on macOS. Each check needs a machine for less than a minute, but
GitHub had few Mac machines. In 22 finished runs on 23 and 24 December 2026 the two separate jobs never both
got one in the same attempt. In 7 of these runs one of them did. Both versions now run in one job, which leaves
the same two receipts. The job can still wait for a machine. Intel machines are no way out, because the pinned
`cryptography` version has no package for them.

## 7. Tests

`GitHubWholeReadRunTest` runs a complete read-only test and checks how often the matrix is saved and that its
last copy describes the finished run. `GitHubActionIdentityTest` compares the direct comparison with the
digest for every pair of variants. The other rules are in `GitHubSettledAttemptTest`, `GitHubCiDiagnosisTest`,
`GitHubSchedulerAndPaginationTest`, `ToolObservationRetentionTest`, `GitHubSavedFragmentPagingTest`,
`GitHubBoundedProofTest`, `GitHubPinnedTreeComparisonTest`, `GitHubSelfTestGraphTest` and
`GitHubIntegrationReportTest`.
`GitHubOwnerStepsTest` holds the proof that each step needs, and `GitHubWholeReadRunTest` checks the published
report of a complete run.
