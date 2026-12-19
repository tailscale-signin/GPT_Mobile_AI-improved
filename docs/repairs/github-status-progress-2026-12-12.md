# GitHub Status progress report

## Problem and resulting behavior

The GitHub integration's Status tab previously showed repository connectivity,
workflow tiles and activity, but it did not show the architecture implementation,
evidence, qualification and measured performance report requested by the user.

The tab now starts with a live progress dashboard. Its main cards summarize
implementation identified, partial and missing requirements, newly advanced
requirements, host evidence, linked evidence and recorded qualification. Eleven
expandable sections show progress statistics, newly advanced requirements,
commit summaries, performance measurements, architecture categories, current CI,
evidence integrity, mandatory scenarios, a completion scorecard, repository
statistics and progress since the first observation. Existing repository maps,
Gateway status, workflow actions and activity remain available below the report.

The layout adapts to compact screens and increased font scale. Long labels and
unknown values wrap. Disclosure state follows the selected report; source links
have 48 dp minimum height. The report uses the Status screen's existing vertical
scroll container.

## Data and refresh

- Prefer the pull request for the selected branch, including its closed/merged
  state. Otherwise show the latest open repository PR and explicitly name the
  differing report branch. If there is no PR, show the selected branch.
- Read detailed PR metadata and pin all source reads to its immutable head.
  Re-read the PR head before publishing a snapshot. A concurrent branch update
  triggers a fresh observation instead of combining revisions.
- Read `docs/architecture/gateway-20-intelligence-10.json` with the authenticated
  GitHub raw-file media type. This supports the ledger's current size above
  GitHub's normal 1 MiB Contents response threshold while retaining the existing
  4 MiB response budget, fixed origin, cancellation and rate-limit handling.
  Raw receipts bypass JSON reserialization so their byte hashes remain exact.
- Parse the actual requirement inventory and categories. No example counts,
  percentages, PR numbers, versions or scenario results are baked into the UI.
- Read workflow runs for the inspected head, up to ten 100-record pages. Detect
  missing totals, overlap and incomplete inventories. Group the latest run and
  attempt by workflow, event and branch. Skipped, cancelled and unknown outcomes
  remain separate from passed, running, pending, queued and failed.
- Read indexing/inventory qualification paths from the ledger. Compare raw
  receipt bytes with their recorded SHA-256 and validate their tested revision.
  Preserve the benchmark's environment, source/input revisions and coverage
  limitations. Cache valid immutable receipts individually and retry missing
  receipts on subsequent refreshes.
- Read recent commit subjects on the first observation and an explicit commit
  comparison on later revisions, with a source link and bounded-result notice.

The read-only observer runs every minute while the Status screen is started,
supports manual refresh, and backs off after failures/rate limits. It performs
no GitHub mutation and does not ask a language model to generate metric values.

## Retained comparisons and authority

The existing encrypted repository state store retains compact First observed,
Previous and Latest snapshots. Keys include the durable account/connection
authority, endpoint, repository, workspace branch, PR identity, source repository
and report branch. History is loaded only after current target access succeeds.
Connection changes and rejected authorization clear visible retained report data.
Before reusing source reports, the observer revalidates Contents access to the
exact commit in its source repository, including forked PRs. PR metadata access
alone cannot authorize cached source content.

Repeated polling of the same source revision refreshes CI without consuming the
previous comparison. A failed source read cannot inherit architecture numbers
from another revision. A changed generation, baseline or requirement inventory
starts a new comparable history. The first column means the first observation
saved for this report; it does not claim to reconstruct the original investigation.

## Evidence interpretation

Implementation identification, recorded host evidence, recorded end-to-end
qualification, current CI, merge and publication are separate metrics. Declared
source-hash bindings do not claim that the app independently checked every input.
Receipt metadata does not claim that tests were rerun. Historical benchmark
numbers keep their original revision/environment. Missing ledgers, malformed
data, incomplete CI and unverified publication remain explicitly unavailable.

This report does not authorize merge or release. Publication remains **Not
verified** without a separately verified release result for this source.

## Validation and limits

Focused parser/history/loader tests exercise the actual current ledger, source
and receipt validation, first/previous/latest transitions, incompatible
inventories, current-head CI, pagination overlap, refresh cancellation,
authorization/rate-limit failures, moving heads, missing reports and Enterprise
source links. Raw-file tests execute the complete production engineering API
and its cache/scheduler owners against controlled real OkHttp responses.

The new production dashboard and widgets are compiled with the pinned Kotlin
serialization and Compose compilers and actual Android/Compose APIs. Three
Compose/Robolectric render tests cover compact large-font output, source actions,
scope changes and unknown progress. Runtime render execution, full Android
compilation and physical-device qualification remain separate hosted/device
checks; the existing local Android memory gate is unchanged.

Reproduce the focused source scopes with:

```bash
python3 scripts/validation/github_progress_host.py --help
python3 scripts/validation/github_progress_raw_api_host.py --help
bash scripts/validate-local.sh fast
```

Exact executed checks and source identities are retained in the companion task
checkpoint and evidence directory. Host boundary ports are declared in those
receipts; no full Android or live-account pass is inferred from a subset.

## Source navigation

The existing `github-chat-workflow` reference entry links this report and its
observer without expanding the bounded feature manifest beyond its reader cap.
All paths below are relative to the repository root.

| Responsibility | Source |
| --- | --- |
| Status screen integration | `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/setting/GitHubRepositoryStatusPanel.kt` |
| Lifecycle, authority and encrypted history | `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/setting/GitHubProgressViewModel.kt` |
| Report and responsive widgets | `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/setting/GitHubProgressDashboard.kt`, `GitHubProgressWidgets.kt` |
| Typed snapshots, parsing and comparisons | `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubProgressModels.kt`, `GitHubProgressParser.kt`, `GitHubProgressHistory.kt` |
| Source reads, current-head CI and receipt reconciliation | `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubProgressLoader.kt` |
| Fixed-origin source links | `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubProgressLinks.kt` |
| Bounded authenticated raw-file transport | `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubEngineeringApi.kt` |

The corresponding `GitHubProgressParserTest`, `GitHubProgressHistoryTest` and
`GitHubProgressLoaderTest` classes are under
`app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/`.
`GitHubEngineeringRawFileTest` is under the `data/agent/tool/` test package;
`GitHubProgressDashboardRenderTest` is under `presentation/ui/setting/`.
