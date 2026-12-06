# Natural summary descriptions and activity previews

The summary should explain what matters to the person following the work: the
current purpose, a useful finding, a blocker, or a result that has actually been
established. A retrieved response is an activity event; it does not by itself
mean that the code was reviewed, fixed, or tested.

## What prompted the change

The supplied diagnostic conversation contained an application-written opening
that inserted a clipped imperative into another sentence. One retained turn
repeated its revision-lookup notice 12 times and its pull-request result notice
11 times. Another repeated the repository inspection/result pair 10 times.
These were automatic notices, not model-authored explanations.

The primary model already receives instructions to write brief, natural updates
when something material changes. The correction therefore changes the automatic
fallback wording and the way the app selects visible progress, without adding
another model request.

## Communication rules

- Start with the useful action, finding, or limitation. Use ordinary sentences
  and concrete references such as a file, issue, pull request, or workflow.
- Use a recognized task purpose for the opening. If the purpose is unclear,
  give a modest description of the initial inspection. Never paste a shortened
  user prompt into a fixed sentence.
- Keep a routine summary to one or two sentences. A heading and bullet list
  are optional structures for information that benefits from them.
- Change the update when the observed state changes. Repeating a lookup does
  not need a new announcement or a different synonym.
- Use first person for an actual action or limitation, without invented emotion,
  reassurance, certainty, or causes.
- Preserve the difference between retrieved, inspected, proposed, applied,
  tested, and verified. Keep unknown, pending, skipped, and failed states distinct.
- Preserve a model-authored public explanation as written. Presentation does
  not convert it into independent verification evidence.

## Examples

| Situation | Previous automatic text | Updated presentation |
| --- | --- | --- |
| Workflow lookup opening | I’ll work through Show recent workflow runs in the current branch and check the result against what you requested. | I’ll look up the recent workflow runs and check their current status. |
| Revision lookup | Resolving exact review comparison revisions | Checking which revisions to compare |
| PR response | Pull request inspection result received · PR #2651 | Pull request details are ready to review · PR #2651 |
| Issue lookup failed | The issue inspection for Issue #3203 failed. | I couldn’t load issue #3203. |
| Source lookup failed | The source read for Reader.kt failed. | I couldn’t read Reader.kt. |
| Merge rule lookup unavailable | Required-check policy for branch main is unavailable; merge readiness cannot be established. | I can’t confirm merge readiness for branch main because the required-check rules aren’t available. |

These are examples of exact, application-owned observations. Quoted issue
titles, saved-result caveats, negations, and unrecognized descriptions are not
rewritten using broad word substitutions.

## Compact presentation

The default progress view presents the newest summary paragraph and the latest
activity beneath it. The paragraph uses the existing body typography and full
text wrapping; the smaller activity retains its two-line preview and expansion
control. Only a genuinely active row receives the existing animated accent.

**Show earlier activity** reveals retained findings and activities. Opening the
full activity view starts with up to 20 entries and keeps its existing history
expansion. Counters and the latest activity retain their sequence identities.
The compact two-entry selection pins the current activity, not its predecessor.

A recognized automatic opening retires once a substantive summary exists.
Old saved openings are repaired only during display; their stored records are
unchanged. Known repeated revision, PR, repository, and commit-history activity
uses one row per semantic action and exact target. Distinct PRs, case-sensitive
targets, failures, findings, and meaningful state transitions remain distinct.

## Implementation boundaries

`GitHubProgressPresentation` owns task-aware openings, exact legacy recognition,
typed activity wording, and semantic activity identities. It does not authorize
an operation or infer task completion.

`GitHubRichSummaryPresentation` renders routine approved observations as prose.
`GitHubChatProgress` uses that same display formatter for immediate blockers
and recoveries while retaining the original observation text for evidence keys,
deduplication, publication identity, and state transitions. Three or more
simultaneous transitions may still use bullets for readability.

`GitHubActivityLines` projects retained public activity and selects the compact
view. `GitHubLiveProgressCard` exposes the latest summary/action with expandable
history. Neither modifies the persisted tool evidence.

Structured check tables keep their existing format because the chart and export
parsers validate their counts, source, and captured coverage. Natural wording
does not loosen evidence admission, request authorization, privacy filtering,
or the separation between public commentary and private reasoning.

## General-chat integration

The concurrent product update in `f9304322` reuses the summary renderer in general
chat. Promoted summaries and the remaining activity history use the same identity
as checkpoint coalescing, so equivalent spacing and terminal punctuation do not
repeat a finding in two places. Generic finding identities preserve case because
paths, branch names and model identifiers can differ only by capitalization. The
latest selected summary retains its own model/app authorship, preview redaction
and source-owned chart eligibility. Distinct findings and tool activity keep
their existing history behavior.

## Verification

Regression cases cover the malformed diagnostic opening, alternating repeated
lookup pairs, distinct targets and failures, unchanged model-authored text,
saved-state caveats, newest activity selection, and expansion of earlier history.
Existing summary/admission tests also check result identity, changed state,
counter chronology, check-table integrity, and public/private boundaries.

The task checkpoint records the actual source revision and completed validation:
[`natural-summary-previews-2026-12-04-task.json`](../repairs/natural-summary-previews-2026-12-04-task.json).
Host logic checks are separate from the full Android/Compose rendering suite.
