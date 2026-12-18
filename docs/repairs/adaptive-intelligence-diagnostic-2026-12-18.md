# Adaptive intelligence diagnostic follow-up

This change starts from PR 2651 at 3d237086cbd93078c9e8dc68b535618ab45940eb.

## Changes

- PRO free-form research repairs now request bounded, exact replacements. The application checks the candidate digest, unique locations, overlap and output contract before applying them. Streamed corrections show the changed passages.
- Review excerpts prioritize evidence relevant to the draft as well as the question. Repeated identical passages are deduplicated.
- DNS failures cool the affected host immediately. Other healthy or new publishers remain eligible until correlated failures open the shared recovery gate.
- Search receipts include bounded candidate-cluster, page-support, publisher and conflict counts when the claim graph is available. These are acquisition observations and do not establish factual verification.
- Added regression cases for patch identity and overlap, evidence ranking, DNS isolation and graph coverage.

## Existing behavior retained

The ordinary chat policy already skips optional checks for direct tasks, skips planning for narrow status lookups, and streams eligible free-form PRO research when evidence is available. The search contract selects focused acquisition for Instant and expands relevant history and specialist evidence for PRO. The existing encrypted conversation-scoped cache checks current authorization and freshness on reuse. Local research admission failures are cached for the coordinator run, and configured fallback routes remain subject to authorization.

The crawler already uses bounded parallel workers and origin/reader circuits. Search receipts distinguish logical queries, engine evaluations and physical dispatch observations. Run diagnostics distinguish visible answers, progress, application reports and retained output. GitHub execution retains separate acceptance, action and continuation evidence.

## Qualification

The host fast gate passed before the final source updates. Generated references and inventory were regenerated after the changes. Android unit tests require the Gradle distribution and Android SDK; the wrapper download was unavailable in this environment. The new Kotlin regressions require Android CI qualification.

The suggested latency and failure-rate targets remain unmeasured. Live-provider, device and network benchmarks are needed to establish them. No release or merge is claimed.
