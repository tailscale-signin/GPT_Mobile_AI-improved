# Intelligence Engine 23: let a started task finish

**Status:** implemented, 23 December 2026. Checked with host tests, not on a phone.
**Builds on:** [Intelligence Engine 22](intelligence-engine-22.md), on the same branch (PR #4192).
**Sources:** a diagnostic bundle from build 153 (commit `45acd1373`) and the 13 open issues #4181 to #4194.

## 1. What went wrong

The bundle holds five runs. One greeting completed and four GitHub tasks did not. GitHub had
answered every question those tasks needed. The app then discarded, refused or outlived the answers.

| Run | Result | Cause |
|---|---|---|
| Test all GitHub tools | 13 of 74 capabilities, then 14 catalog lookups in a row | The planner asked for tool details while pages were still waiting |
| Repository status | 5 of 7 checks after 32 calls | All 999 check runs had been read by call 16. The first reading then turned two minutes old, and the whole inventory started again |
| Diagnose CI failures | Blocked | A credential filter changed the saved log page, so its delivery could never be confirmed |
| Review `main` against its base | Waiting for a choice | Working as designed. `main` is the default branch, so the app asked which commit to compare with |

## 2. Rules

1. **A reading belongs to the work that made it.** It expires for a later task, not halfway through
   its own.
2. **Charge a task only for what was sent.** A request that never left the phone costs no retry.
3. **Wait for a cause, not for a clock.** Continue when Android reports a network, not after a guess.
4. **Name who refused.** A website, a search engine, the connection and the app are different
   failures with different next steps.
5. **Side information never displaces the answer.** Optional detail is bounded before it travels
   beside a required fact.

## 3. What changed

### 3.1 One collection stays current until it finishes

`GitHubCollectionWindow` keeps live readings of the current run comparable for up to 15 minutes. The
lease is a timestamp on the evaluated copy and lapses by itself. Saved receipts keep their original
time. Readings from an earlier run, another branch state, a cache or a failed request still expire
after two minutes.

A collection that took longer than two minutes checks the branch once more before it reports. If the
branch moved, the pages are read again for the new commit when the allowance permits. The report
states the period it covers.

### 3.2 A lost connection waits instead of failing

A name lookup that finds no address was never sent to GitHub. `GitHubRetryAllowance.neverSent`
returns that attempt, the shared GitHub circuit stays closed for other reads, and
`ConnectivityWait` continues as soon as Android reports a working network. If the connection stays
away, the task keeps enough allowance to use its saved wait: 15 seconds, one minute, then four
minutes, each only while a network exists. An earlier request without an answer keeps its debt.

### 3.3 Review decisions are not crowded out

GitHub repeats the reporting app's complete permission and event lists with every check. On a pull
request with 25 checks that filled the reading and cut off the review decision. Check details now
keep the app's identity only, stay within 32 KB, show unsuccessful checks first and state how many
were left out.

### 3.4 Failed searches explain themselves

When no engine answers, the result names each outcome, says when another try makes sense, and says
when only one engine is selected so that nothing can take over. A reply the app could not read is
reported as `PARSING_ERROR` instead of an unavailable source.

### 3.5 Automatic issues are about the app

With automatic reports on, every page that timed out or asked for payment became a public issue.
`IssueReportAutomaticPolicy.publishable` now leaves a batch local when it holds only ordinary
outside outcomes, or a task waiting for the user to choose a repository. It is still in the diagnostics and can be reported by hand. A batch that also
contains a failure of the app is sent whole.

### 3.6 GitHub work can start on every hosted model

When a model's size was unknown, planning assumed 4,096 tokens. GitHub work needs about 4,300 before
its first read, so it could never start. OpenRouter sizes became unknown whenever its list was more
than an hour old and could not be refreshed. GitHub work now uses the size published within the last
30 days, limited to 65,536 tokens, or plans for 32,768. It is still marked as an assumption, and the
user's own limit still wins. On-device models, unlisted free models and Ollama keep the small one.

## 4. Issues

| Issue | Symptom | Resolution |
|---|---|---|
| #4181 | Page reading timed out | Outside the app. The reader already offers another source. No longer filed automatically, 3.5 |
| #4182 | Page needs a login | Same as #4181 |
| #4183 | The only search engine asked for a challenge | 3.4 and 3.5 |
| #4184 | The next search was refused during its cooldown | 3.4 and 3.5 |
| #4185 | A live comparison was rejected although GitHub answered | A response over 4 MB counted as unanswered. Fixed in `d35881120a`, merged here |
| #4186 | Name lookup failed three times | 3.2 |
| #4187 | The same loss opened the circuit and ended the task | 3.2 |
| #4188 | Saved page did not match | Engine 22, 3.1: credentials are hidden only in Privacy Mode |
| #4189 | Status ended with 0 of 7 checks after 32 readings | 3.1 |
| #4190 | Three search engines failed for an unknown reason | Open. The report did not record why. The next one will separate unreadable replies from outside failures, 3.4 |
| #4191 | One timeout and one page behind payment | Same as #4181 |
| #4193 | Incomplete tool test and status, blocked CI diagnosis | `d35881120a`, 3.1, 3.3 and Engine 22, 3.1 |
| #4194 | Tool details did not fit 4,096 tokens, and a chat without a confirmed repository | 3.6. The second asks the user to choose a repository, which is intended |

## 5. Evidence

| Check | Before | Now |
|---|---|---|
| Status with 999 checks and 14 seconds per read, through the real session | 32 calls, inventory restarted, incomplete | At most 20 calls, one pass of 10 pages, complete |
| The same with a branch that moves during collection | Not detected | Pages read again for the new commit |
| Three failed name lookups | 3 attempts in about 3 seconds, no retries left | 3 attempts across 12 seconds, both retries left |
| Six failed lookups, then a working request | Circuit open, request refused | Request sent |
| Pull request with 25 checks | Reading clipped, decision lost | Complete, under 16 KB |
| GitHub task on a hosted model of unknown size | 4,096 tokens, always refused | 32,768 tokens, or the last published size |

The tests are `GitHubCollectionWindowTest`, `ConnectivityWaitTest`, `GitHubReadRetryTest`,
`GitHubRetryAllowanceTest`, `GitHubTransportWaitTest`, `GitHubRequestSchedulerStressTest`,
`GitHubPrQualificationTest`, `SearchFailureNoticeTest`, `IssueReportAutomaticPolicyTest`,
`ProviderRouteCapacityTest` and `OpenRouterModelRepositoryCacheTest`.

Engine 23 was checked with host tests, including a replay of the 999-check status run. Lost connections, website refusals and search failures were not reproduced on a phone.

## 6. Still open

- **Atomic check totals.** Engine 22, stage 2 item 1 would replace ten pages with one request.
- **Skipped checks on `main`.** `CI status notification` adds one skipped check to the newest `main`
  commit each time PR Validation ends, even while its webhook is switched off. Those are nearly all
  of the 999 checks. The owner can disable that workflow until the webhook is used.
- **Working context.** The CI diagnosis reread one log in ten small pages because the Deep preset
  limits a request to 32,768 tokens on a model that accepts far more. Raising it costs more per
  request, so it stays a setting.
