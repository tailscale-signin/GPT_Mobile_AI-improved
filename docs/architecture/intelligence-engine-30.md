# Intelligence Engine 30: finish the check, widen the search

**Status:** implemented, 29 December 2026. Checked with host tests, not on a phone.
**Builds on:** [Intelligence Engine 29](intelligence-engine-29.md)
**Source:** one diagnostic bundle from version 0.9.66.21 (155). It holds the same short status question, asked
once at each of the six levels.

## 1. What went wrong

| Level | Result on the phone | Cause |
|---|---|---|
| Fast | The check asked for changes. None were made | The level had one advisory call, so nothing was left for the correction |
| High | The same | The correction rewrote the whole answer and passed its 12 second limit |
| Extra High, Ultra | A finished correction was thrown away | One older citation mismatch remained. The app then rejected the whole correction and kept the draft, which had more of them |
| Pro | Two corrections were refused. No text for 37 seconds | The first had more than four edits, the second had one edit that changed nothing. The draft was held back because a source gap was open |
| Extra High, Pro, Ultra | Few different searches | Two previews that agreed ended the search. They often came from the run before. The later queries repeated the whole question |
| All levels | Every page that was opened came from one publisher | Two sites did not resolve. The app took that for a lost connection and skipped every site that had not already answered |
| Pro, Ultra | Almost no reasoning while writing, 5 to 21 tokens | Reasoning was on. The request gave the model nothing to work through |
| Ultra | Only fixed status lines while the helpers worked | No helper wrote for the person |

## 2. Rules

1. **A correction only has to be better than the draft.** It may leave an older mismatch. It may not take the
   citation from a claim that had one, use a source that nobody supplied, or add a statement or figure that no
   source contains.
2. **One bad edit does not discard the others.** An edit that changes nothing is dropped. On the last attempt
   an edit whose passage cannot be found is skipped.
3. **A higher level owes its own searches.** Agreeing previews and saved results do not replace them.
4. **A failed site is only a failed site** while another one still resolves.
5. **The person sees text early.** A draft that can be corrected in place is shown while the check runs.
6. **An interim summary contains no figure that is missing from the collected text.**

## 3. What changed

| Part | Class | Change |
|---|---|---|
| Correction | `ClaimCitationCheck.acceptableCorrection`, `IntelligenceWorkflowSession` | Rule 1. The notice says "Answer updated · some citations still unmatched" when a mismatch remains |
| Citations | `ClaimCitationCheck` | A link after the last clause covers its whole sentence. A link at the end of a paragraph covers an earlier sentence if its source supports it. "9:51 a.m." and "Gov." do not end a sentence. The publication year of a report completes a full date |
| Edits | `ResearchAnswerPatch` | Rule 2. Up to 12 edits. An edit may not start to talk about a draft or about retained passages |
| Time and calls | `IntelligenceExecutionPolicy`, `IntelligenceEffort` | Fast to Extra High correct passages instead of rewriting the answer. Fast gets a second advisory call. At Fast, High and Extra High a correction may finish up to 14, 30 or 45 seconds after the request |
| Searches | `SearchTopicPlan`, `SearchEvidenceContract`, `AppAssistedSearch` | Rule 3, see 3.1 |
| Pages | `ResearchConnectivityGate`, `ReadUrlTool`, `AppAssistedSearch` | Rule 4. The next page comes from the publisher that was read least. Pro stops after about 20 pages, as Ultra does, unless the request asks for more |
| First text | `IntelligenceWorkflowSession` | Rule 5, for High, Extra High and Pro. Ultra already did this |
| Reasoning | `SearchAnswerGuidance` | Extra High, Pro and Ultra are asked to compare dates, figures and places before they write, and to keep that work out of the answer |
| Ultra | `UltraAdvisoryTeam`, `UltraPreview`, `UltraConcurrentSession` | Three helpers work side by side: a reader, a gap finder that chooses the next search, and an analyst. Rule 6 applies to the analyst |
| Progress | `SearchProgressText` | Counts of searches, sources and pages after each round. An engine without a working key is named once |

### 3.1 The searches

| Level | Different searches after the first one | Side by side |
|---|---|---|
| Instant, Fast, High | as before | 1 |
| Extra High | 3 | 3 |
| Pro | 6 | 3 |
| Ultra | 8 | 4 |

- Every research question reaches these numbers. Before, a "how" or "why" question got at
  most five, and a question that the app did not recognize got none.
- A question with one plain fact gets 2, 3 and 5. A live value, such as the weather, and a request for a short
  answer get none.
- For a status question the query holds the subject and the topic. It no longer repeats the question.
- Topics that share three quarters of their words count as one.
- A publisher with three results is left out of later searches. In the first round only every second search
  leaves it out, so that the strongest publisher stays available.
- A level that reuses saved previews searches only the topics that they do not cover.
- The searches stop early when a round finds no new page, when time or calls run out, or when the person asked
  to save searches.

In a host test with four engines that answer after a fixed delay, Pro ran 7 searches and Ultra 9, first search
included, in about the same time. The total allowance of each level did not change. Each of these searches asks two engines, so Ultra still stays
within the allowance of Pro. Queries still contain only the request and topics that the app owns.

**This has a price.** Extra High, Pro and Ultra now use more of the search allowance on short questions. Ultra
makes one more model call of up to 512 output tokens.

## 4. Evidence

The two corrections that the phone had thrown away were replayed on a build host with the drafts and the pages
from the bundle. The old rule rejects both. The new rule accepts both. The first version of the new rule still
rejected them, because it only counted gaps. It now compares the claims. The bundle holds article text, so the
replay is not part of the repository. The tests use invented text of the same shape.

| Recorded case | Test |
|---|---|
| A finished correction with an older gap | `ClaimCitationCheckTest`, `IntelligenceWorkflowSessionTest.aBetterAnswerIsShownEvenWhenAnOlderCitationGapRemains` |
| Six edits, and an edit that changes nothing | `ResearchAnswerPatchTest` |
| Two sites that do not resolve | `ResearchConnectivityGateTest` |
| Higher levels after an earlier run that agreed | `AppAssistedSearchAcquisitionTest.higherLevelsRunTheirOwnDifferentSearchesAfterAnEarlierTurnAgreed` |
| One publisher that fills the list | `AppAssistedSearchAcquisitionTest.laterSearchesLeaveOutPublishersThatAlreadyFillTheList` |
| A summary with a wrong figure, or one that never ends | `UltraPreviewTest` |

Some older tests held the behavior that this change replaces. They now expect the new numbers: one round of
side-by-side searches at Extra High and Pro instead of one search, a second call at Fast, both helpers at Ultra
for a short question, and more engine calls at Ultra than at Pro within the same allowance.

## 5. Still open

- **Phone check.** Nothing here was measured on a phone or with a live provider.
- **Perplexity** answered 401 in every run. It needs a new key. **Firecrawl** failed after about 78 ms without
  an answer. Its address or connection has to be checked. The app cannot repair either.
- **WWE and BBC** did not resolve on the phone while other sites did. A filter, a private DNS or a VPN can cause
  this.
- **Reasoning.** The new request asks for the comparison. Whether the model spends more on it has to be measured
  with the real provider.
- **Feature map.** Its size limit leaves 28 bytes, so the new classes are not listed there yet.
