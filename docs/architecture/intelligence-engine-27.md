# Intelligence Engine 27: evidence that keeps its answer

**Status:** implemented, 24 December 2026. Checked with host tests, not on a phone.
**Builds on:** [Intelligence Engine 25](intelligence-engine-25.md) and [26](intelligence-engine-26.md), on the integration branch of PR #2651.
**Sources:** one diagnostic bundle with four GitHub tasks on a phone, and the open issues #4190 to #4210.

## 1. What went wrong

All four tasks ran on a build with Engine 25. None of them ended as finished, although GitHub had answered
nearly every question. The app read the answer, and then lost it, aged it or could not use it.

| Task | Result on the phone | Cause |
|---|---|---|
| Review branch | Stopped with a question after 23 seconds | The default branch has no base. The question had one concrete answer: the commit before |
| Diagnose CI, #4208 | 0 of 4 requirements after 365 seconds | The log of a finished job counted as too old after two minutes. The job itself had not changed and cannot change |
| Diagnose CI, #4208 | The cause was not named, the log was read three times | GitHub gives step times in whole seconds. The lines that name the failure came in the last second, after the reported end of the step |
| Diagnose CI, #4207 | One refused call | The model asked to "inspect" a tool in the tool directory. That is what the directory does, but not a value it knew |
| Repository status, #4209 | 6 of 7 requirements after 70 seconds | GitHub answered that no review is required. The review copy of 32 KB was filled with repository links before that field was reached, so the same 39 second read ran again, with the same result |
| Repository status, #4209 | Five commits and five failed runs were each read twice | Older ones exist, so the list is not complete. The app took that for a damaged page |
| Test all tools, #4210 | Blocked after 22 minutes and 159 calls, 55 of 72 checks | See 1.1 |

### 1.1 The tool test

| Observation | Cause |
|---|---|
| 63 of 159 calls asked for the same schema, the preparation of the phone map | The app reserved room for the schema of the next read. On this context size the map schema did not fit beside it, was dropped, and was asked for again before every read |
| `github_pr context` took 187 seconds in 6 calls | Every call read the names of up to 3,000 changed files, about 30 requests, to count them. The pull request already reports the number |
| `github_pr context` read the same page four times | A tool has a full and a read-only name. The page was issued under one and sent under the other, so it never counted as read |
| Two lists stayed open after their second page | Two issues were filed and the list of checks moved between page one and page two. A list that had changed counted as contradictory |
| Nine calls read all 34 workflow files. The files of a commit and three map lists stayed partial | The rule "one following page is a sample" did not cover these lists, or asked the second page to be the last one. The map has 8,141 rows |
| Every map question took about 14 seconds | The search index of the map was written until the 12 second limit ended the read, and thrown away. The next question started again |
| The test could never pass | Nine map operations exist only on a Gateway. Without one they stayed required |

## 2. Rules

1. **The answer comes first.** When a result does not fit, its decision is kept before the lists that
   support it, and short fields before long ones.
2. **What is over does not age.** The log, the job and the job list of one finished attempt stay valid. A
   list of runs, "the latest run" and anything still running expire as before.
3. **A lookup that led nowhere is not repeated.** Two tries, then the plan goes on.
4. **Do not count what is already counted.** Names that no rule reads are not fetched.
5. **A living list may grow.** The next page proves itself with a record that was not there before. It
   never proves that the list is complete.
6. **Work that ran out of time continues.** Finished parts stay, and the next read adds the rest.
7. **What cannot run is named, not failed.** This replaces rule 6 of Engine 25: a check that needs a Gateway
   is listed as not run, with the reason, when the phone's own map answered. It never counts as passed. A
   Gateway that is connected and fails is still a failure, and a check that the request names stays required.
8. **A preset decides what it can.** It says which choice it made and how to change it. A written request is
   still asked.

## 3. What changed

| Part | Class | Change |
|---|---|---|
| Review copy | `GitHubEvidenceProjection` | Smallest fields first inside each class. For a pull request, merge and review state come before its feeds |
| Status reads | `GitHubStatusRequest` | A page is repeated only when it is damaged, not because the history goes on |
| Pull request sides | `GitHubPullSides` | Keeps revision, branch, repository and owner of both sides, without about fifty repeated links |
| File names | `GitHubPrQualification.countedFiles` | Above 300 files the reported number is used. The names stay available through the file pages |
| Finished attempts | `GitHubSettledAttempt` | Decides what does not age. The request must name the same attempt that the result describes |
| CI log | `GitHubCiLogPage` | The last second belongs to the step. `failure_output` names the lines that the step printed before its error marker |
| Schema window | `GitHubTestChecklist.focusRead`, `GitHubChecklistSchedule` | The map preparation gets the reserved room, once. A lookup without its operation is tried twice |
| Paging | `GitHubPaginationConformance`, `GitHubBoundedObservation`, `GitHubSelfTestGraph` | Rule 5, and one following page for workflow files, files of a commit, branch uses and map lists |
| Tool names | `GitHubOperationFamily`, `GitHubTestChecklist.sameCall` | A page counts under both names of the same connection |
| Checks that cannot run | `GitHubInapplicableChecks` | Rule 7. The report has one line per reason with the names |
| Map index | `PhoneGraphQueryIndex` | Rule 6. A finished index is not written again by a question that does not use it |
| Tool directory | `ProgressiveToolCatalog` | "inspect", "describe", "schema" and similar words mean the lookup itself. An operation that the tool has keeps its meaning, and any other unknown name is still refused |
| Review preset | `GitHubReviewComparison` | Rule 8. Without a named base it compares the default branch with the state before its latest change |

### 3.1 Lists that expire or end while they move

Rule 5 covers a list that still has more pages. Two more cases left lists open in the same way:

| Case | Before | Now |
|---|---|---|
| The moving list ends on its second page. The app then calls the inventory incomplete | The operation counted as failed | The page proves itself with a new record. The inventory stays incomplete |
| More than five minutes pass between both pages, for example because the phone sleeps | The app drops the first page. The second one stands alone and never counts. An issue list restarts, and then skips the second page as "already tried" | The saved record identities of both pages decide. Where the app saves none, it reads both pages once more, never a third time |

`GitHubPaginationConformance.answeredNextPage` and `reissued` hold these rules. They apply to samples only.
A request for a complete inventory still needs all pages from one unchanged list.

### 3.2 Sign in when GitHub asks for an account

Without an account, GitHub allows only a few requests per hour. The plugin uses a connected account as
soon as there is one. Without one, a used-up limit left the chat waiting. `GitHubSignInNotice` now offers
the existing GitHub sign-in above the composer, once per run, when a read without an account was stopped by
the hourly limit or by an answer that needs an account. It never appears for a refused grant or while an
account is connected. After sign-in the app returns to the chat.

A Gateway host can give its public repository maps a read-only sign-in with `GATEWAY_PUBLIC_GITHUB_TOKEN`.
The hosted index qualification uses the read-only access of its own run in the same way. See
[Intelligent engineering](../../gateway/INTELLIGENT_ENGINEERING.md) for what the sign-in may be used for.

## 4. Issues

| Issue | Finding | Action |
|---|---|---|
| #4210 | The tool test in 1.1 | Fixed |
| #4209 | The review decision was dropped from the review copy, and the same read ran again | Fixed |
| #4208 | Statements about a finished job expired after two minutes. The lines with the cause were outside the failed step | Fixed |
| #4207 | "inspect" was sent as an action of the tool directory | Fixed |
| #4202 | The preparation of the phone map was interrupted. It keeps its progress. A chat and a test both read the status and continue once, and a test no longer loses the step to another schema | Handled |
| #4206 | A tool test on a build before Engine 25 | Same fault as #4201. Later findings are in #4210 |
| #4200 | Two incomplete GitHub tasks and one without evidence: Engine 25 and rules 1 to 7. Two calls with invalid arguments: the report does not name the tool, #4207 is one known case. One failed model request without a code | Partly open |
| #4196 | Three tool failures without details | Open |
| #4190 | Three search engines failed without a recorded cause | Open |
| #4198, #4203 | OpenRouter and a custom address answered 404 | [Engine 26](intelligence-engine-26.md), 3.4. Open until the profile is checked |
| #4197, #4199, #4204, #4205 | Combined answers, an unreadable reply and an unreachable Gateway | [Engine 25](intelligence-engine-25.md) and [26](intelligence-engine-26.md) |

## 5. Evidence

The recorded replies were replayed on a build host against the new rules. The data is private and not part of
the repository.

| Replay of the recorded phone run | Before | After |
|---|---|---|
| Tool test: checks that passed | 55 of 72 | 63 of 63. Nine more are listed as not run |
| Status: review decisions | Missing after two reads | Complete after the first read |
| CI: statements about the finished job | Expired | Verified |

`GitHubWholeReadRunTest` runs a complete read-only test with the real runner, session, evidence book and phone
map. Only GitHub's replies are synthetic. The new cases fail on the code before this change.

| Synthetic run | Before | After |
|---|---|---|
| Small context | 101 calls, 28 lookups, the map was never built, 19 checks open | 84 calls, 2 lookups, none open |
| A repository that changes while it is read | 394 calls until the limit, 24 checks open | 85 calls, one following page of each list, none open |
| A moving list that ends on its second page | 77 calls, several lists open | None open |
| A pause of ten minutes after call 12, 30 or 60 | Several lists open | None open |

The other rules have their own tests, each with cases that must not qualify: `GitHubDecisionEvidenceTest`,
`GitHubSettledAttemptTest`, `GitHubBoundedProofTest`, `GitHubBoundedConformanceTest`, `GitHubSelfTestGraphTest`,
`GitHubReviewBaselineTest`, `PhoneGraphQueryIndexTest` and `ProgressiveToolCatalogRecoveryTest`.

Three older tests asserted the opposite and now assert the new rule: Gateway checks stayed required, the review
preset always asked for a base, and a page counted only under the name that issued it.

## 6. Still open

- **Phone check.** Nothing here was measured on a phone or with a live provider. The times in section 1 come
  from the phone, the results in section 5 from a build host.
- **Search failures, #4190.** The report has no cause. The app now records it, but no newer report exists.
  Sending a question to an engine that the person did not select is not a repair, so none was added.
- **#4196 and #4200.** Three tool failures and one provider failure have no recorded cause.
- **macOS contract jobs.** GitHub had no macOS runner for them ("The job was not acquired by Runner of type
  hosted"). They pass in 41 seconds when they get one. Nothing in the repository can change that.
