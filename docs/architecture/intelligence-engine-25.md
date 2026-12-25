# Intelligence Engine 25: one read frontier

**Status:** implemented, 24 December 2026. Checked with host tests, not on a phone.
**Builds on:** [Intelligence Engine 23](intelligence-engine-23.md) and [24](intelligence-engine-24.md), on the integration branch of PR #2651.
**Sources:** diagnostics of one read-only "test github tools" run, and the 11 open issues #4190 to #4205.

## 1. What went wrong

The run ended after 18 minutes and 116 calls with "The GitHub investigation stopped making progress."
40 of 74 checks were verified, and 15 reads were still waiting. No call had failed. Five parts of the
app disagreed about what could still be read:

| Part | What it did |
|---|---|
| Schema window | The planner's next step was the phone map's `index`. That is not a read, so the app reserved no schema at all. Every other read then needed its own lookup: 35 of 116 calls |
| Planner | It never asked for the schema of `index`, so the map was never built. 10 checks depended on it |
| Sampling | Path search pages come from the phone's own index and did not count as samples. The search asked for page after page |
| Stall guard | After four search pages without a new file it asked for other work. The planner offered a lookup that had already run, and the runner refused it |
| Acceptance | An operation that runs on the phone could never count as executed. The checklist said 51 passed, the report said 43 |

Planning also became slower with every call, from 4.8 to 9.0 seconds between a result and the next
call. The cache for the check matrix held 512,000 characters and one matrix has about a million, so it never kept one.

## 2. Rules

1. **One frontier.** The planner, the schema window and the stall guard use the same list of reads. A
   step that needs a lookup, a preparation or a wait never hides the other reads.
2. **Every read runs once.** The guard may continue only for a read that has not run. Each extra round
   therefore costs a new read, and the run always ends.
3. **A sample is a sample.** A page counts, whether GitHub or the phone delivered it.
4. **Proof is about the operation.** "The index is still partial" is a complete answer to "what is the
   state of the index". The state stays visible, but it does not fail the read.
5. **A missing resource needs proof.** Only a complete, live and unfiltered list with no rows shows that
   the repository has none.
6. **A missing connection is not a missing resource.** Checks that need a Gateway stay required. *Replaced by
   [Engine 27](intelligence-engine-27.md), rule 7: they are listed as not run.*

## 3. What changed

### 3.1 Planning

`GitHubChecklistSchedule.Plan` now carries `read`: the best read that can run in this round, next to the
preferred step. `GitHubTestChecklist.focusRead` reserves the schema of that read. `github_watch_checks`
has no action selector and is now reserved like every other read.

The phone map gets one lookup for `index`, right after its first status. Its result opens nine more
checks. If the preparation is interrupted, for example by a diagnostics export, the app reads the
status and tries once more.

`GitHubReadFrontier` holds the rules for reads, samples and grants. When the guard steps in, the session
offers the next read itself instead of a lookup for it.

### 3.2 Proof

| Class | Decides |
|---|---|
| `GitHubConformanceSummary.operationObserved` | A phone operation ran when its handler completed. A saved or shared result, a refusal or a write never counts, and an operation that needs GitHub still needs a live request |
| `GitHubBoundedObservation` | A finished read passes while its subject is incomplete: a partial index, running checks, a resumable tree comparison. A search needs one following page that starts where the last one ended |
| `GitHubInapplicableChecks` | A repository without milestones, issues, pull requests or Copilot tasks. The report names each excluded check |

The check wait asked GitHub, but its request was missing from the receipt, so it could not pass either.
It now reports its reads, waits up to 5 seconds instead of 1, and stops after one verified look.

### 3.3 Speed

- The check matrix is evaluated once for a set of receipts. The plan is added afterwards.
- A saved record stays readable for its writer without decryption. Every read still checks access and
  the stored ciphertext.
- A read-only run saves the second copy of the matrix every 15 seconds and at every stop, not in every
  round. Each receipt and the checklist itself are still saved in every round. *The checklist now follows
  the same 15 second rule, see the [note on the tool test](github-tool-test-accuracy-2026-12-24.md).*
- The request text is masked once instead of hundreds of times.

### 3.4 Clear causes

- A text-only model route that sends an unreadable tool request now gets the same single, visible repair
  as other routes. If that fails too, the error names the kind of problem.
- A broken Combined answer record names its stage. Both used one public code without any detail.
- OpenRouter replies that start with "No endpoints" all mean that no provider matches. The app knew two
  of the wordings and told the user to check the model ID for the others.
- A model that its provider retired (HTTP 410) and a pull request that moved while it was read are no
  longer filed as public issues. An unexplained 404 still is.

## 4. Issues

| Issue | Symptom | Resolution |
|---|---|---|
| #4190 | Three search engines failed | Open. No cause was recorded, and no newer report names one |
| #4196 | 22 failures in one report | Answered by Engine 23, 3.5 and 3.6. Three `TOOL_FAILURE` entries have no recorded cause |
| #4197 | A Combined answer failed 13 checks | Open. The report does not name the kind of check |
| #4198 | OpenRouter answered 404 in 8 chats | Open. It came back on a build with Engine 23, with a wording the app did not know. 3.4 now recognizes every reply that starts with "No endpoints" |
| #4199 | Unreadable output, no detail | 3.4. The most likely source is repaired. The report cannot prove which of two it was |
| #4200 | Six failures: two incomplete tasks, missing evidence, two calls with invalid arguments, one failed model request | 3.1 and 3.2 for the GitHub tasks. The other three have no recorded cause |
| #4201 | The run described above | 3.1 to 3.3 |
| #4202 | The phone map's `index` reached a deadline | 3.1: a test run reads the status and tries once more. The report does not say what interrupted it |
| #4203 | NVIDIA retired a model (410), and a custom address answered 404 | 3.4 for the first. The second gave no reason besides 404 |
| #4204 | The Gateway for a local model could not be reached | Outside the app. Nothing was sent to the model |
| #4205 | A Combined answer failed 701 checks, a pull request moved, a GitHub task stayed incomplete | 3.4 and 3.1 for the last two. The Combined part is open, see 6 |

## 5. Evidence

`GitHubWholeReadRunTest` runs a complete read-only test with the real runner, session, tool directory,
evidence book and phone map. Only GitHub's replies are synthetic, and GitHub always offers another page.

| Check | Before | After |
|---|---|---|
| The synthetic run | Stops with "stopped making progress" | Ends when nothing is left to read |
| Replies recorded on the phone, replayed on the build host | 116 calls, 35 lookups, 40 of 74 checks verified | 78 calls, 2 lookups, 63 of 72 verified. The other 9 need a Gateway |
| Planning work in that replay | 1,987 samples | 1,039 samples |
| Saves of the 1.2 MB progress record in that replay | 82 | 10 |
| Repeated reads | | None |
| The map preparation is interrupted once | | Two attempts, all other checks unchanged |

The first row was checked by running the new test against the old code. `GitHubReadFrontierTest` and
`GitHubBoundedProofTest` hold one case that qualifies and several that must not for each rule in 3.1
and 3.2.

Two of the 74 checks are now excluded, because the repository has no milestones and no Copilot tasks. The
replay uses the app's own phone map on five small files and one synthetic check wait, because the phone
never built the map and its check waits returned too early.

The "before" numbers of the second row come from the phone. The "after" numbers come from the build
host, so they show what the app decides, not how fast a phone is.

## 6. Still open

- **Nine map checks need a Gateway:** `diff`, `diagnose`, `contracts`, `prs`, `notes`, `requirements`,
  `wiki`, `federated` and `unreachable`. Without one the run ends as blocked and names them. An existing
  test requires them to stay required, so this engine did not exclude them. Engine 27 lists them as
  not run instead.
- **Combined, #4197 and #4205.** This document first suspected the conflict scan. That was wrong. The
  recorded turn shows 623 missing wording links and 78 unmatched points, and
  [Engine 26](intelligence-engine-26.md) fixes the cause.
- **Phone check.** The time per call has to be measured on a phone.
