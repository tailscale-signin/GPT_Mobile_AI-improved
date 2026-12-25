# Dedicated crawler inference protocol

The Gateway exposes `crawler-intelligence-v1` through its normal authenticated
chat/tools authority. Durable Gateway storage must be enabled. Managed Android
crawlers and the optional signed companion use the same service and ledger.

| Route | Purpose |
| --- | --- |
| `GET /gateway/crawler/capabilities` | Protocol, limits, registered cloud profile UIDs and live queue counters |
| `POST /gateway/crawler/inference` | One source-bound, idempotent extraction/comparison operation |
| `GET /gateway/crawler/inference/{operationId}` | Read the original result or unresolved state without inference |
| `POST /gateway/crawler/inference/{operationId}/cancel` | Cancel the original queued or active response |

Each route also accepts the existing `/v1` prefix. Authentication is the same as
other Gateway requests, and both chat and tools scope are required. The unauthenticated
shared-network principal cannot use paid profiles.

## Accepted request

The complete request has schema version 1, a durable `operationId`, the parent
`rootRunId`, `policyFingerprint`, selected `profileUid` and `model`, `strategy`
(`fast`, `adaptive`, `deep`), the research `query`, and a source containing its
`url`, `sourceId`, SHA-256 `contentHash` and retained `text`. Optional source
timestamps preserve the caller's original time units. Integer
`maxInputTokens`, `maxOutputTokens`, `cloudBudgetMicrousd` and explicit
`allowCloud` bound every operation. Optional controls include caching,
verification, deterministic-only processing, a bounded freshness ceiling,
credential scope and `expectedRouteKind` (`local` or `cloud`).

The source limit is 512 KiB. Selection ranks original 1,600-character spans and
fits their actual serialized UTF-8 bytes plus framing under the input allowance.
This conservative bound is an admission estimate, never a claimed measured token
count. A useful late passage can be selected without sending all preceding text.
Only the provider's returned token counts are reported as usage; absent counts
remain null.

Responses bind the operation, profile, model, source ID and hash. Claims contain
the exact source passage, code-point offsets, passage hash and source URL.
Invented quotations are rejected. Source matching validates provenance, not
factual truth or scientific quality. The primary model remains responsible for
the final answer.

Adaptive and Deep may receive up to four previously committed sources and eight
passages from the same principal, research root, policy, profile, credential and
route scope. These consume the same input ceiling. Semantic comparisons carry
both source IDs, hashes and exact passages, with `supports`, `contradicts` or
`unresolved` and the explicit `MODEL_COMPARISON` label. Invalid source references
are rejected. Comparison source identities are part of the cache key, so an
answer cannot reuse an older verdict after relevant evidence changes.

## Resource ownership and cancellation

At most two crawler inference operations hold active service slots, with a
bounded queue of 32. The production local adapter additionally enters the
existing selected-model scheduler's background lane. Interactive chat priority,
measured RAM/device admission and lower qualified slot counts remain effective.
No additional model process is started.

Cancellation signals the original worker and closes its active upstream response
before releasing the local lease. A lost connection does not prove a paid request
was unbilled. Once dispatched, an uncertain operation retains its reservation and
cannot be replayed by POST. GET returns its durable state. A completed GET returns
the original bound result directly. Error envelopes distinguish
`error.dispatchState=not_dispatched` from `unknown`; an application must not turn
the latter into an automatic retry or fallback.

## Shared cloud budget

The default maximum is 500,000 microdollars ($0.50) per authenticated principal
and research root. The first accepted ceiling persists; later settings can lower
it but cannot replenish it. Every paid operation reserves its conservative
maximum before physical dispatch, including concurrent reservations. Returned
usage releases only a confirmed unused amount. Missing or interrupted usage
retains the maximum. A new job, operation, policy revision or process restart
does not reset that root's spending. The ledger reports observed spending and
held reservations separately.

The default adapter verifies the configured loopback LLAMA/Ollama model and
refuses remote/cloud aliases. A selected cloud profile never falls through to
this local adapter. To enable a paid profile deliberately, the host owner may
set `GATEWAY_CRAWLER_PROFILES_FILE` to a private JSON file with this shape:

```json
{
  "schemaVersion": 1,
  "profiles": [{
    "profileUid": "the-exact-saved-profile-uid",
    "model": "the-exact-provider-model-id",
    "enabled": true,
    "kind": "cloud",
    "provider": "OPENAI_COMPATIBLE",
    "endpoint": "https://provider.example/v1",
    "tokenEnvironment": "CRAWLER_PROVIDER_TOKEN",
    "hardOutputLimit": true,
    "outputParameter": "max_completion_tokens",
    "pricing": {
      "currency": "USD",
      "inputMicrousdPerMillion": 500000,
      "outputMicrousdPerMillion": 1000000,
      "expiresAt": 0
    }
  }]
}
```

The example prices are illustrative, not provider quotes. Its expired timestamp
deliberately disables paid work until the owner enters reviewed, current pricing
and a validity deadline. The output parameter must enforce the selected provider's
total billable output limit. The credential is read from the named environment
variable and is never included in app responses or source evidence. Missing
credentials, expired/unknown prices, unsupported limits or route changes stop
processing. The client must also send `expectedRouteKind=cloud` and
`allowCloud=true`; registry presence alone grants no cloud permission.

## Validation

`python3 -m unittest discover -s tests -p test_gateway_crawler_intelligence.py -v` from
the Gateway directory exercises the production contracts, ledger, service,
bounded scheduler, cancellation and HTTP endpoints with explicitly synthetic
provider responses. The matched fixture benchmark under
`scripts/validation/crawler_intelligence_benchmark.py` records its exact adapter
and source scope. These tests do not establish live model quality, actual model
latency, GPU throughput or measured provider invoices.
