# Intelligence Engine 28: use the room that the model has

**Status:** implemented, 24 December 2026. Checked with host tests, not on a phone.
**Builds on:** [Intelligence Engine 27](intelligence-engine-27.md) and the
[accuracy of the tool test](github-tool-test-accuracy-2026-12-24.md), on the integration branch of PR #2651.
**Sources:** one diagnostic bundle with four GitHub tasks on a phone, and all open issues, #4190 to #4219.

## 1. What went wrong

The phone ran a build with Engine 27. The model was `openai/gpt-5.6-luna` over OpenRouter, the level was Pro.

| Task | Result on the phone | Cause |
|---|---|---|
| Test all tools | 63 of 63 checks, 83 calls, 9 minutes | Nothing failed |
| Review branch, #4214 | Blocked after 268 seconds and 60 calls | The private notes about the pages shrank from 1,334 to 7 bytes, because each new page had to share one small space with all earlier ones. An empty note then ended the whole review |
| Diagnose CI, #4215 | Failed after 180 seconds | After 29 seconds every fact was there. The log was then read three more times, because older results had been dropped to make room. The secure connection broke while the last answer was due, and that was final |
| Repository status, #4216 | 6 of 7 requirements, "399 of unknown" checks | A commit on `main` has 999 checks. A new one arrived while page four was read. It moved every later row down by one, and the app took the repeated row for a damaged list |

The first two tasks have one cause in common. OpenRouter publishes 1,050,000 tokens for this model. The app
gave the task 32,768, because the request contained the word "review" or "diagnose". The size of the model and
the chosen level had no influence.

## 2. Rules

1. **The wording chooses the kind of work, not the size of the window.** The size comes from what the provider
   published and from the level that the person chose.
2. **A page that adds nothing is not read.** When a new note would be too short to name a finding, the task
   answers from the notes it has and says that the other pages were not read.
3. **A list that grows at the top can be read to its end.** Each page has to prove that it follows the page
   before it. New rows are counted, named, and not included.
4. **A refused repeat gives the answer back.** The app does not ask GitHub again, and it does not tell the
   model only that it asked too often.
5. **A connection that breaks after it was verified is an interruption.** The saved task may continue once. The
   request itself is never sent twice. A certificate or handshake failure stays final.
6. **Every failure names its operation, its stage and its cause.** What another service or a setting caused is
   explained in the chat and not filed as a fault of the app.

## 3. What changed

| Part | Class | Change |
|---|---|---|
| Working window | `EngineeringWorkingWindow`, `EngineeringAdaptivePolicy` | Rule 1, see 3.1 |
| Results beside the prompt | `ReplayAllowance` | A window above 65,536 tokens keeps up to a third of it for results, and up to 8,192 tokens for one page |
| Reading notes | `SavedPageReading`, `SavedPageDeliveryRound`, `AgentRunner` | Rule 2. The longest notes are shortened first and every page keeps a line. A page whose note does not fit no longer ends the task |
| Check list | `GitHubMovingCheckList`, `GitHubStatusEvidence`, `GitHubPaginationBoundary` | Rule 3, see 3.2 |
| Failed checks | `GitHubEvidencePolicy` | The status names the checks whose newest run did not succeed. A repaired older failure is not one |
| Repeated reads | `AnsweredReadMemory`, `ToolRepeatAdmissionHistory` | Rule 4. The last answer of each GitHub read stays until the response ends or something is written |
| Broken connection | `ProviderTransportFailure`, `GitHubTaskRecovery` | Rule 5 |
| Search causes | `SearchFailureNotice`, `SearchTransportFailure` | A refused connection, a failed secure connection and an HTTP error are conditions of the engine. A cause that nobody knows is named in the report |
| Custom address | `ProviderRejectionDiagnostics.notFoundCause` | Tells a wrong model name from a wrong address, and the chat names the setting |
| Grouped reports | `IssueReportBatch`, `IssueReportContext.outline` | Operation, stage and reason of every own failure come before the complete evidence of one of them |
| Automatic reports | `IssueReportAutomaticPolicy` | A refused repeat after three good answers, an unknown model name at a custom address and an account without credit stay on the phone |

### 3.1 The window

| Level | Factor on the preset of the task |
|---|---|
| Instant, Fast, or no level | 1 |
| Balanced | 2 |
| Deep | 3 |
| Pro, Ultra | 4 |

The window is never more than half of the published size and never more than 131,072 tokens. It is never
smaller than before. Nothing changes for a model whose size is not published, for a fixed engineering mode and
for a limit that the person set.

**This has a price.** A larger window can send more tokens in each request, so a long GitHub task at Deep, Pro
or Ultra can cost more per call. It should need fewer calls. Fast and Instant keep the old size.

### 3.2 The moving list

GitHub lists the checks of a commit newest first. A check that starts while the list is read pushes every later
row down. The next page then begins with the last rows of the page before it.

- Repeated rows at exactly this border prove that nothing between the pages was skipped.
- Without repeated rows the total has to be the same as before.
- The last page has to end at the position that GitHub reports as the total.
- Any other order, a missing page, or a page without a new row leaves the list open, as before.

The result says "settled", not "complete": it is all that existed when the reading began.

## 4. Issues

| Issue | Finding | Action |
|---|---|---|
| #4219 | A tool test on a local Llama model ended twice with 4 of 7 requirements | Open. The report does not name the missing checks, and no log of this run exists |
| #4218 | A merged answer finished, but failed one of its final checks | Open. The report does not say which check. The app's own log does |
| #4217 | A custom address answered 404, as in #4203. The Anthropic account has no credit left | The chat names the setting in the first case and the credit in the second. Neither can be changed in the app |
| #4216 | The moving check list | Fixed |
| #4215 | Repeated log reads and the broken connection | Fixed. A connection can still break. The task now continues once |
| #4214 | The reading notes | Fixed |
| #4212 | A fourth identical read was refused without the answer, and filed as a tool failure | Fixed |
| #4213 | The same refusal, 15 times. Two more entries hold only an error code | The refusal is fixed. The two entries have no recorded cause |
| #4211, #4190 | All search engines failed. The reports do not name the code. The app did not know "connection refused", for example, and took the blame for it | Fixed: known causes are sorted correctly and an unknown one is named. The engines themselves can still be unreachable |
| #4203 | NVIDIA retired the model. A custom address answered 404 | The chat now names the wrong setting. The profile still has to be checked |
| #4200, #4196 | Entries that held only an error code | New reports name operation, stage and reason. The causes of these old entries were never recorded |
| #4198 | OpenRouter excluded every provider of the model because of the account settings | The chat says so since Engine 26. Only the account can change it |

## 5. Evidence

All tests of the agent, GitHub, network, context, repository, diagnostics and audit packages ran on a build host:
14,161 tests. Two failed, because they expected the old rule that a page without room for a note ends the task.
The new exception was too broad and is now limited to less than 64 bytes of room. One of the two tests now
expects the marker for that case. The reading tests passed after this correction. The complete suite runs on
GitHub for the pull request.

| Recorded case | Test |
|---|---|
| 999 checks, one arrives before page four | `GitHubMovingCheckListTest`, `GitHubStatusEvidenceRecoveryTest`. 4,000 random lists never hid a skipped check |
| A note with 7 bytes of room | `SavedPageDeterministicRecoveryTest`, `GitHubSavedPageCapacityTest` |
| The same read asked six times | `AnsweredReadMemoryTest`, with the real runner |
| A secure connection that breaks before the answer | `TlsTransportFailureTest`, `GitHubTaskRecoveryTest` |
| Search engines that refuse the connection | `SearchFailureNoticeTest` |

The build used less memory than the project's own memory check asks for, so that check did not run here.

## 6. Still open

- **Phone check.** Nothing here was measured on a phone or with a live provider. The times in section 1 come
  from the phone, the tests from a build host.
- **#4218 and #4219** need the diagnostic file of these two runs. Without it any cause would be a guess.
- **#4198, #4203 and #4217** need a look at the OpenRouter and Anthropic accounts and at the custom profile.
- **#4196, #4200 and #4213.** Some entries hold only an error code: two tool failures and one provider failure have no recorded cause. The next report will
  have one.
- **macOS contract jobs.** GitHub still has no macOS runner for them.
