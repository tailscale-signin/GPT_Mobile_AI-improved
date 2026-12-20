# OpenRouter routing and visible-output reserve

Automatic Instant, Pro and voice routes now require support for their serialized
parameters by default. Explicit `require_parameters: false`, provider order/sort,
route locks, model restrictions, disabled fallback and privacy filters retain
their existing precedence. Strict private-schema requests keep their existing
mandatory parameter filtering.

The catalog parser now distinguishes an omitted or empty effort selector from
`supported_efforts: null`, which accepts the documented gateway effort values.
The optional `supports_max_tokens` capability survives public catalog and disk
snapshots. Stale, unknown and explicitly overridden catalog observations do not
grant a token-budget capability.

For an exact Anthropic model with a fresh advertised token-budget capability,
the final output-preparation owner can convert the already selected reasoning
effort into a bounded `reasoning.max_tokens` request. It uses the documented
Anthropic effort proportion and 1,024–128,000 range and the existing native
Anthropic visible reserve: at least the useful-output minimum and up to 2,048
tokens or half the output allowance. Each context adjustment re-bounds the
reasoning budget; an already reduced budget cannot grow. The final body,
including required-parameter filtering, is remeasured before admission.
An allowance too small for both the minimum reasoning budget and visible
reserve fails before inference without increasing the output ceiling or
silently disabling the accepted reasoning preference.

Explicit manual budgets and parameter-filter opt-outs retain their authority.
Fallback-model requests, aliases, selected-model mismatches, custom endpoints
and missing capabilities do not acquire this optional budget. Numeric budgeting
is limited to the documented Anthropic family with the advertised capability.
OpenAI effort-only models, Gemini 3's mapped thinking levels, Qwen and other
unknown ranges keep their existing controls. Request receipts retain the
bounded `reasoning.max_tokens` setting but leave effective provider settings
unmeasured; a requested budget is not proof of backend compliance.

## Validation

The final formatted-source `profile_reasoning_host.py` run passed 164 JVM tests.
The receipt records 79 complete source/test owners and 13 extracted declarations;
all recorded hashes were checked against the isolated source and the expected
integrated working tree. The pinned ktlint 1.3.1 formatter passed for all 14
changed Kotlin files. Tests cover automatic route filtering and manual settings,
nullable catalog metadata, expiry and disk roundtrip, budget re-bounding,
insufficient visible reserve, exact-model/capability restrictions, numeric
bounds, contradictory controls and honest serialized-control evidence.

The host runner compiles whole routing, catalog, budget, snapshot and receipt
owners plus the source-exact `applyOutputAllowance` declaration. It does **not**
compile or execute the complete `ModelOutputPreparation` loop or
`ModelRequestPreparation` class. A new canonical regression in
`MeasuredModelOutputPreparationTest` checks final cap/budget remeasurement,
preserved messages, the final serving-token hash and admission. That integration
case still requires resulting-head Android CI. No live provider request,
provider-effectiveness measurement, Android device or release qualification is
claimed by the host receipt.

Retained logs normalize only trailing whitespace; the task record preserves the
raw log hashes. The compact receipt and logs are under
`docs/repairs/evidence/instant-pro-provider-routing-budget-2026-12-20/`.

## API basis

- [Provider routing and parameter filtering](https://openrouter.ai/docs/guides/routing/provider-selection).
- [Reasoning metadata and shared output allowance](https://openrouter.ai/docs/guides/best-practices/reasoning-tokens).
- [Anthropic budgets and Gemini 3 limitations](https://openrouter.ai/docs/guides/best-practices/reasoning-tokens-providers).
- [Default traffic weighting and explicit sorting](https://openrouter.ai/docs/guides/providers/traffic-routing).

Explicit price/latency sorting bypasses default adaptive traffic weighting.
Parameter filtering does not establish a universal context, health or quality
ranking guarantee; local request admission remains independently necessary.
