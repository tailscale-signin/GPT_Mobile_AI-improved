# Progressive answer delivery — 2026-12-23

Follow-up to the six-mode review of build 153. PR #2651 already contained fixes
for several findings. This record covers only what was added afterwards.

| Finding | Change |
| --- | --- |
| Supported answers stayed hidden during the optional review | `IntelligenceWorkflowSession` streams a supported free-form research draft and then checks it. A correction goes through `ReviewedAnswerRevision` to `AnswerValidationSession`, which replaces the visible draft behind the existing digest and ownership fence. It is never appended below the draft. |
| A slow Ultra advisor delayed one that had finished | The first usable brief starts a grace period of 1.5 seconds for short questions or 3 seconds for others. A late advisor is canceled and reported. |
| Preparation time was not recorded | `ANSWER_PREPARATION` log records cover the wait from prepared dispatch to first text: `search_setup_ready`, `search_results_ready`, `page_reads_finished`, `evidence_ready`, writer admission and `first_answer_chunk`. |
| Instant waited for a slow search provider to time out | If the first read-only provider has not answered in about 0.7 seconds (0.5 to 1 second when its speed is known), one backup starts. The first usable result wins and the other search is stopped, reported as `superseded` and still counted as sent. The provider that lost is tried later next time. The three-search limit and total deadline are unchanged. |
| Log names differed from the slider | `ACCEPTED_WORK_POLICY` includes the visible mode name. Persisted enum names are unchanged. |

## When a draft still waits for its check

- No source evidence, or an unresolved evidence gap.
- A constrained format such as JSON, a word limit or a required graph.
- A health decision covered by `SafetyCriticalIntent`.
- A spoken response, because speech cannot be withdrawn.
- GitHub, Combined and Deep Research turns, which own their own publication.
- Any round after a tool exchange.

If the replacement is refused because message ownership changed, the draft stays
visible and the turn does not claim completion.

## Not changed

- The search and page-reading limits. Use the new timing records to choose the
  next reduction.
- No latency improvement is claimed. Live-provider and device timing are pending.
