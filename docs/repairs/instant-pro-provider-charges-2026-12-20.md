# Ordinary invocation provider-reported charges

This change closes the IP36 persistence gap between OpenRouter's native response
charge observer and ordinary invocation history. `InvocationRoundAccounting`
retains a bounded charge capture in `usageEvidenceJson`, and live terminal rows
carry the same evidence before final DAO persistence.

Each final charge must belong to an admitted physical attempt and a distinct
provider generation. Identical final frames do not multiply money. Conflicting
frames, a replayed generation, unknown attempt identity, an unreported retry,
or capture truncation prevent a complete total. Failed attempts remain in the
expected set unless transport evidence proves they were never sent. Decimal
strings retain their original precision; `upstream_inference_cost` remains a
separate component and is not added to `usage.cost`. The ordinary capture and
benchmark reducer share the existing source, currency, route, model, identity
and bounded-decimal validator.

`costMicros` and spending-budget enforcement retain their existing token-price
estimate. Final token counts no longer label that estimate as measured money.
`provider_reported_charges.completeTotal` and the separate
`provider_reported_cost_confirmed` flag represent complete response-reported
charges, not an invoice. Scalar `cost_confirmed` is reserved for an invocation
settled as not dispatched with an actual zero cost. Legacy records lacking that
explicit basis no longer export their price estimate as `cost_final`.

## Validation

The existing `benchmark_effort_host.py` runner passes 56 JVM tests against the
recorded source bytes. It compiles the complete native charge observer, capture,
benchmark reducer and ordinary export owner. Cases cover exact decimals, zero,
duplicate frames, missing/failed retries, unknown identities, conflicting
receipts, replayed generations, final/interim phase mismatch, bounded capture,
serialization, and separation from current and legacy price estimates.
The runner now includes the actual `ResponseDetail` and `GitHubRequestMaterial`
dependencies required by the current effort owner.

`InvocationProviderChargesTest` adds five canonical Android-suite cases for live
and persisted invocation rows, ignored foreign invocation events, incomplete
retry charges, token-price labels and release of a proven-unsent reservation.
The Combined accounting regression preserves the estimated amount while
checking its corrected label. These integration cases require resulting-head
Android CI; the host fixture does not execute Room or provider requests.

The compact host receipt and logs are under
`docs/repairs/evidence/instant-pro-provider-charges-2026-12-20/`.
Live billing, full Android execution, merged-main validation and signed
publication retain their independent qualification states.
