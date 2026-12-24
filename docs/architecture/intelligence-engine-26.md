# Intelligence Engine 26: Combined answers that arrive

**Status:** implemented, 24 December 2026. Checked with host tests, not on a phone.
**Builds on:** [Intelligence Engine 25](intelligence-engine-25.md), on the integration branch of PR #2651.
**Sources:** one diagnostic bundle of a Combined turn with seven profiles, and the open issues #4190 and
#4196 to #4205.

## 1. What went wrong

The recorded turn asked a short history question. Four profiles answered, three had no working model. The
writer finished a complete answer of 1,990 words. The app then marked it as failed.

| Observation | Cause |
|---|---|
| A finished answer failed with 701 failed checks. None of them was marked as material | Every point that the writer named had to keep its original wording. A merge rewords, so no long merge could pass |
| 31 seconds between the last word and the verdict, and another minute until the run ended | Every paragraph saved the whole draft again and compared it with all 690 points. 29 drafts waited in a queue. The final check did the same comparison three times |
| The merge started only after a tap | Three profiles pointed to models that their providers no longer offer. The app asked about them in every turn |
| Three of four replies were cut at 4,096 tokens and needed two to four calls | The plan allowed 12,288. A fixed reserve for ordinary chats replaced it when the size of the model was known |
| The writer read 66,000 tokens and needed a second call | Every reply was sent in full, and then every sentence again as a listed point |
| One mistyped ID could discard a finished answer | An unknown ID counted as an unreadable reply |
| "May 1968" and "limited rights" counted as doubt | The words "may" and "limited" were matched without their meaning |

## 2. Rules

1. **An answer fails for what it lacks, not for how it is worded.** A missing wording link limits the
   source colours. It never limits or fails the answer.
2. **Covered means dealt with.** It never means true, and the app never says so.
3. **The person's request decides what is required.** Length, format, topics, periods and checked sources
   are enforced as before. Unverified statements are shown as a limit, and they block the answer only when
   the request asks for current or official facts.
4. **Text outranks metadata.** A wrong ID beside a paragraph is dropped. The paragraph stays.
5. **Nobody is asked about something they cannot change now.** A model that no longer exists does not hold
   back the other replies. Every other failure stays the person's decision.
6. **Saved turns stay what they were.** New reading rules apply to new turns only.

## 3. Parts

| Part | Class | Responsibility |
|---|---|---|
| Coverage | `CombinedCoverageModel` | Compares the names, dates and rare words of each point with a short stretch of the answer |
| Verdict | `CombinedVerdict` | Names the first gap, explains it in one sentence and keeps the list for the chat short |
| Reading | `CombinedClaimSemantics`, `CombinedSourceClaims` | Extraction version 6: prose, lists and tables only, with dates and rights read correctly |
| Collection | `CombinedCollectionPolicy` | Decides when a merge may start without a question |
| Records | `CombinedRecordProtocol` | Drops unknown IDs, keeps text, order and identity strict |
| Drafts | `CombinedDraftPacer` | Saves only the newest draft while an earlier save is still running |
| Links | `CombinedAnswerMappings` | Compares each point once for one answer |

### 3.1 Coverage

A point is covered when one stretch of three neighbouring sentences, together with its heading, holds at
least 40% of the point's weighted words and at least two of them. Rare words weigh more than common ones.

A point is not covered when the stretch

- states the opposite, reverses who did what, or gives the same event another year,
- drops a denial, a null finding or a stated doubt.

A merge of six points or fewer needs half of them and something from every contributor. A larger merge
needs a tenth of its points, at least three, and something from every contributor with eight or more
points. A requested length lowers the number to what fits. This is a floor against answers that ignore the
replies. Length, topic and period checks decide how complete an answer must be.

### 3.2 Verdicts

| Verdict | When | What the person sees |
|---|---|---|
| Completed | Nothing is open | The answer |
| Delivered with limits | Something could not be checked | The answer, and what is open |
| Needs correction | Length, format, topic, period, coverage, a contradiction or required evidence is missing | The draft, one reason, and the correction action |

### 3.3 Prompt

The writer still receives every reply in full. Up to 160 points it also receives the complete list. Above
that it receives a selected guide and is asked to name at most eight IDs in one paragraph.

### 3.4 Models that no longer exist

HTTP 404 from a generation address is now "Model not available" instead of "Reply incomplete". HTTP 410
stays "Endpoint retired". When every open failure is one of these and at least two replies are complete,
the merge starts by itself. The answer names the models that gave no reply. A request that asks for all
models keeps waiting for the person.

## 4. Issues

| Issue | Finding | Action |
|---|---|---|
| #4197, #4205 (Combined entry) | The verdict rule above. The entry in #4205 is the recorded turn: 718 issues, 701 failed and 14 open checks. 623 of the failed checks were missing wording links and 78 were unmatched points. The conflict scan, which Engine 25 suspected, found nothing | Fixed |
| #4199 | The report has no details. It fits the ID rule, which had none to report, or an unreadable tool request | The ID rule is fixed here, the tool request in Engine 25. A new report names its stage |
| #4198, #4203 | Twelve reports about models that their providers no longer offer | Outside the app. Named in the profile and no longer shown as incomplete. OpenRouter 404 and every 410 stay out of automatic issues. A 404 from another address is still reported |
| #4204 | Connection refused: no Gateway program answered at its address | Outside the app. Kept out of automatic issues |
| #4200, #4201, #4202, #4205 (pull request and task entries) | GitHub tasks and the phone map | [Engine 25](intelligence-engine-25.md) |
| #4196 | Three tool failures without details | Open |
| #4190 | Three search engines failed without a recorded cause | Open |

## 5. Evidence

The recorded turn was replayed on a build host with the replies and the answer of the bundle. The data is
private and not part of the repository.

| Replay | Before | After |
|---|---|---|
| The recorded answer | Failed, 701 failed checks | Delivered with limits, 3 open statements |
| Points covered | Not measured | 257 of 653, from all four replies |
| The same answer cut after a third or a half | Failed | Failed. The missing periods are named |
| An unrelated answer, and an overview of 46 words | Failed | Failed, with the reason |
| Final checks on the build host | 3.6 s | 1.8 s |
| Characters sent to the writer | 231,000 | 144,000 |
| Listed points | 677 | 145 |
| Words read as doubt | 23 sentences | 7 sentences |

The tests use invented replies: `CombinedCoverageModelTest`, `CombinedVerdictTest`,
`CombinedCurrentExtractionTest`, `CombinedCollectionPolicyTest`, `CombinedDraftPacerTest` and
`CombinedRecordProtocolTest`. Three older tests asserted that a reworded answer must fail. They now assert
that it is delivered with its limits.

## 6. Still open

- **Phone check.** The shorter wait after the last word, the larger reply allowance and the merge without a
  tap were not measured on a phone or with live providers.
- **Meaning.** Coverage compares words, not meaning. A point retold with entirely different words counts as
  missing, and the limits above are chosen for that.
- **Languages.** The rules for doubt and denial are English. In other languages coverage relies on names,
  numbers and shared words.
- **Report details.** The feature list of the report service is full, so new reasons stay in the app's own
  log and reports keep their four existing names.
