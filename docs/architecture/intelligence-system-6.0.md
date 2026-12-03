# GitHub Intelligence System 6.0

A branch review and a release have different completion criteria. A branch review needs source evidence for its accepted comparison. A release needs observed publication of the tested revision. A successful tool call can contribute to either task only when its result satisfies an accepted requirement.

## Execution and evidence

| Boundary | Runtime behavior | Evidence that qualifies it |
|---|---|---|
| PR inventory | Read bounded groups of pages for an exact repository, PR, base and head. Serialize concurrent collectors for the same scoped comparison and validate saved pages on resume. | Terminal unique path count matches the declared count. An intermediate page or metadata-only timeout recovery leaves comparison coverage incomplete. |
| Status evidence | Project check identities and states before display truncation. Track check runs and commit statuses separately. Record missing observations against their accepted requirement IDs. | Contiguous pages with valid identities, consistent totals and a matching commit. A reported zero differs from an unavailable result. |
| Proof scheduling | Calculate the minimum remaining page reads from the largest outstanding inventory and the observed page size. A directly affordable last window may go to a pinned continuation. | The selected connection exposes the read, the bound criterion needs it and the caller still has allowance. Changed inventory or unavailable totals leave the cost unknown. |
| Local rejection | A subsequent direct repository observation can reopen one exact pinned read after three local revision prechecks. | Earlier attempts were unsent and their identities are unique. The later status or resolution confirmed the repository, connection and SHA. |
| Index recovery | Distinguish response decoding, record decoding, page validation, cache reads, shard writes, manifest writes and cleanup. | An original index acceptance or a verified local manifest has its own receipt. A successful HTTP response alone supplies neither. |
| Voice install | Bind worker failures to their attempt. Preserve their first stage across repeated scheduler callbacks. Negotiate the closed diagnostic field with the report service. | Transfer progress, install completion, first presented PCM and device inference remain separate observations. |

An explicit Resume after a second transient inventory failure uses a fresh read identity tied to the user turn and the selected PR pair. The existing allowance, schema, access and cooldown still apply. The earliest diagnostic stage includes a run-scoped index of public report IDs, call or invocation hashes, and retained failure codes. Repeated or ambiguous report identities supply no additional evidence.

A recovered PR read becomes historical guidance only after two independent runs show a live terminal file inventory directly linked to each run's own deadline receipt. The operation, authorization revision and exact PR comparison must agree. A terminal read must have fetched at least one file page from the service. The guidance carries the two terminal receipt IDs. It cannot satisfy the current task or grant access.

## Rollout

The existing next-action settings control eligibility. Legacy mode keeps its existing status read order. Shadow mode records a candidate and the read selected from the same snapshot. For Active mode, the Android build property `githubReadProofCohortPercent` selects a percentage of stable task bindings for read-only proof scheduling. The default of zero starts in shadow. Changing this percentage does not authorize a write or increase a task's allowance.

Shadow decision records contain read hashes, remaining allowance, epoch and commit. They describe a choice. Dispatch receipts and terminal observations measure its outcome. Prioritize an uncertain mutation's existing reconciliation path before a dependent write. On branch movement, obtain fresh PR, CI and release evidence for the new head.

## Qualification

From a clean checkout, run `python3 scripts/benchmark_github_engine5.py --engine 6 --output /tmp/github-engine6.json`. Supply `--pr-number`, `--pr-base-sha` and `--pr-head-sha` together to bind the result to a PR. The suite extends the existing JVM cases with interrupted and concurrent inventory reads, 1,001 checks, shadow scheduling, local rejection recovery, graph failures and voice worker ownership.

Review original observations at the candidate SHA and freeze the roster of eligible units before scoring. Use `python3 scripts/qualify_github_engine51.py manifest.json --tested-sha SHA` with the `github.engine6.cohort.v1` schema and `github.engine6.review.v1` records. The scorer separates missing observations, excluded units, examined units and positive outcomes. A stale-head qualification, duplicate remote effect or false verification fails its gate. Eligible interrupted reads must resume at their recorded boundary. A genuine permission or user stop must persist until its condition changes.

For the resource scorecard, a 6.0 cohort can declare `resource_strata`. Each stratum names a scenario and a device class and freezes a map of task unit IDs to reviewed observation digests. Resource records use `github.engine6.resources.v1`, bind the stratum, task and tested SHA, and reference the original evidence hashes. Counts are per completed or incomplete task. Report observed units for each measure. Compute calls and tokens per verified requirement by summing over the entire stratum and p95 latency by nearest rank. An unobserved cost or timing keeps its aggregate unknown.

The full PR and main JVM jobs publish each named 6.0 regression in the app audit qualification artifact with its actual tested checkout, PR merge parents when applicable, and source JUnit digest. Missing, stale, duplicated or skipped tests leave the gate unmet. The offline replay reader accepts database coverage footers separately from data rows and checks referenced bodies before using them.

During opt-in capture, protected checkpoint writes record elapsed time up to entering the Room transaction, inside its body, and during finalization. Queue scheduling and lock acquisition can both affect the first interval. Use the export phase counters and frame-window denominators alongside these intervals.

Device qualification requires a matched run on Android 16 with the ASUS ROG Phone 9 Pro. Record effective inference provider, cold and interrupted install outcomes, input silencing, fallback before first PCM, and captions on/off using the same voice and sentence. Preserve device, build, test conditions and measurement denominators. Keep the PR, merged-main and signed-release revisions alongside their respective results.

### Paired host restart trial

The same 2,271 synthetic PR files were passed to the production Kotlin collector at baseline `4379e01d` and candidate `c4f0a581`. Each JVM was forcibly halted when fetching page 17. Sixteen committed page files survived. A new JVM opened the same directory and started two concurrent reviewers. The test adapter used atomic file replacement, a two-millisecond simulated page delay and a fixed authorized comparison. This exercises process death and the collector, with Android storage and GitHub network behavior outside the trial.

| Observed per trial, three paired repetitions | Baseline | 6.0 |
|---|---:|---:|
| File page requests before interruption, including the interrupted call | 17 | 17 |
| Metadata requests before interruption | 17 | 25 |
| File page requests after restart | 60 | 30 |
| Duplicate file page requests after restart | 30 | 0 |
| Metadata requests after restart | 64 | 48 |
| Unique paths verified by each reviewer | 2,271 | 2,271 |
| Restart process wall time, including JVM startup, in trial order (ms) | 614, 548, 625 | 732, 962, 1,097 |

Both versions reused the first 16 pages. The concurrent reviewers duplicated the 30 remaining reads on the baseline. The 6.0 reviewers shared those reads, while more frequent checkpoint boundaries cost eight additional metadata requests before interruption. The candidate took longer in all three local timing samples. Device latency, network latency and token usage need independent measurement.
