# Retrieval Intelligence receipt comparison

Run the same research task with the same source snapshot and effective permission,
page, budget, and verification policy through `baseline`, `cloud_multiagent`, and
`gateway_multiagent` (or `device_multiagent` for the Android local model). Export the actual coordinator receipt from each invocation
as one JSON object per line, then run:

```bash
PYTHONPATH=gateway python -m benchmarks.retrieval_comparison measured-receipts.jsonl --output comparison.json
```

This command summarizes supplied measurements. It does not run a provider, invent
measurements, recover missing provider usage, or independently grade the final
answer. No measured benchmark campaign is bundled with this implementation.

The production tool wrapper emits one `executionReceipt.retrievalTrial` per
completed invocation and sends a matching progress record. Interrupted invocations
send cancellation/failure through the progress callback, but some current UI paths
retain only an activity summary and do not persist the raw trial. Extract only
actually recorded final receipts or typed progress records from an app JSON or
JSONL tool trace export with:

```bash
PYTHONPATH=gateway python -m benchmarks.retrieval_comparison tool-traces.json --extract-traces --export-receipts measured-receipts.jsonl --output comparison.json
```

Identical progress and final copies are deduplicated by invocation ID; conflicting
copies are rejected. Room tool-event exports with a `CHECKPOINT_V1` result are
supported: only the checkpoint's `execution` receipt is decoded. The extractor
does not interpret arbitrary webpage/content strings or checkpoint payloads as
measurement receipts. The exporter is not an authenticity verifier.
An absent interrupted trial is missing evidence, never a zero-cost or successful
run. A campaign must account for its expected invocations; this importer cannot
infer the outcomes or costs of missing receipts.

## Receipt schema, version 1

All fields below are required. Additional diagnostic fields are retained by the
exporter but do not affect comparison. Unknown identities and usage must be JSON
`null`, never a guessed value or zero standing in for missing data.

| Field | Contract |
| --- | --- |
| `schemaVersion` | Integer `1`. |
| `trialId` | Unique invocation identity. Re-importing it is rejected. |
| `scenarioId` | Stable operator scenario name or identifier. |
| `taskHash` | Digest of the exact requested task and input. |
| `policyHash` | Digest of effective limits, budget, caching, verification, strategy and source authority. Selected helper profiles and the intelligence enablement switch are excluded so that route-only changes can be compared. |
| `route` | `baseline`, `cloud_multiagent`, `gateway_multiagent`, or `device_multiagent`. Admitted failed/unknown cloud attempts still classify as cloud work. `routesUsed` exposes mixed routes and explicit fallbacks. No admitted attempt or completed helper means baseline. |
| `sourceIdentity` | Digest of the observed returned URL/content snapshot, or `null`. Different live returned evidence creates different groups; the digest does not establish that the entire Web corpus was frozen. |
| `modelIdentity` | Observed model/profile revision identity, or `null`. Configured identity alone must not be described as independently verified. |
| `runtimeIdentity` | Observed runtime/build identity, or `null`. |
| `startedAtUtc`, `completedAtUtc` | UTC RFC3339 instants for this invocation. |
| `acquiredPages`, `uniqueSources`, `workerCalls` | Measured nonnegative integer counts for this invocation. Production page counts are successful returned page evidence, including cache reuse. Worker calls are scope-owned admitted physical attempts; reservations outside this invocation are excluded. The explicit basis fields retain those meanings. |
| `inputTokens`, `outputTokens` | Measured nonnegative integer usage, or `null` when any included call has unknown usage. |
| `cloudCostMicros` | Measured total cloud cost in millionths of the campaign's common currency, or `null`. The campaign must use one currency; the command cannot infer or convert it. |
| `wallMillis` | Measured nonnegative elapsed milliseconds, preferably from a monotonic clock. |
| `verification` | `passed`, `failed`, `disabled`, or `unavailable`. This records the workflow verification outcome, not independent answer quality. |
| `cancelled` | Boolean cancellation outcome. |
| `budgetStop` | Actual budget stop reason, or `null`. |

Production `costScope` and `usageScope` are `RETRIEVAL_HELPER_INFERENCE_ONLY`.
They exclude the active chat's final answer and acquisition-provider fees.
Consequently these records cannot establish total-task cost or final-model token
savings. Reserved money and unknown attempts are exported separately; only usage
settled for the invocation's exact physical attempts can produce known totals.
Configured model identities stay separate from observed model/runtime identities.
Current settled costs use measured provider usage at the admitted price quote,
identified by `costMeasurementBasis=SETTLED_USAGE_AT_ADMITTED_QUOTE`; these are
accounting observations and do not independently authenticate a provider bill.

Production receipts also retain `configurationHash`, `requestedRoutes`, and
`authorityIdentity`. The configuration hash includes the selected route/model
configuration; requested routes describe intent while `route` describes actual
admitted helper work. A no-helper invocation remains `baseline` even if Gateway
was requested. Authority binds the active chat/source profile, privacy and
retention scope, provider permission revision, effective tool/cloud grants,
acquisition settings, and resolved acquisition authorization identities. Missing
connection authorization, legacy permission revisions or absent scope metadata
produce an unknown authority. Legacy schema-v1 receipts remain importable, but
unknown or different authorities cannot support a cross-route ratio.

`observedWorkerCacheHits` counts actual app helper-cache reuse within the trial;
`observedAcquisitionCacheHits` counts reuse reported by the app reader/page stage
or the current crawler invocation. Lifetime job counters are not subtracted from
an unrelated run. These observations are not complete backend cache telemetry.
`cachePhase` is `OBSERVED_REUSE` when a hit was observed and `UNKNOWN` otherwise;
zero observed hits never claim a cold runtime. Every comparison leaves
`cacheEffectsMatched` unknown.

The comparator groups exact scenario, task, policy, source, authority, usage/cost scopes, and
counter bases. It
shows per-route trial IDs, identity availability, failures, cancellations,
budget stops, usage coverage, sums, and medians. Any missing metric in a group
makes that metric's aggregate unknown. Null is not converted to a free cloud
call. A zero cost is accepted only as the supplied observation and must be
exported only when the runtime can establish no billable cloud work occurred.

Observed median speed and cloud cost ratios require known matching source and
authority snapshots and no failed verification, cancellation, or budget stop in either
route. Zero denominators and incomplete usage remain unknown. These are sample
summaries; they do not establish causal speedups, provider price accuracy, or
equivalent final-answer quality. Model and runtime differences are shown because
the intended comparison changes the helper route. Independently grade answers
and freeze cache state, ordering, repetitions, currency, and acquisition policy
for a controlled campaign.

## Cache and acquisition boundaries

The Android crawler uses a bounded acquisition pool independently of qualified
model slots. Captures retain their original acquisition time and content digest.
Expired, future-dated, truncated, disallowed-engine, changed-permission, or
changed-privacy captures cannot satisfy a reusable cache read. Identical content
fetched again receives a new acquisition identity, so an older immutable capture
cannot silently replace the fresh timestamp. The existing native reader does
not expose ETag or Last-Modified conditional requests: stale pages currently
require an actual full fetch. HTTP conditional revalidation is not claimed.
