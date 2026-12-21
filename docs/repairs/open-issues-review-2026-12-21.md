# Open issue review — 2026-12-21

Repository: tailscale-signin/GPT_Mobile_AI-improved. Draft PR #2651,
`feature/windows-native-benchmark-kit`, base `main` at
`6435462ac6f306d63b720205a9f2aafc33de1e4d`. Review started at
`3a0494da6b41e583b100eb1e8636a55eecd61691`.

The 33 open threads are diagnostic reports from older installed builds. Closure
records a repair or a reviewed recovery path on the draft branch. It does not
establish that the historical run completed, that external services recovered,
or that a new build is installed. Batch reports with omitted detail cannot be
independently attributed beyond their recorded error families.

| Reports | Action on the draft |
| --- | --- |
| #4128 | Tighten required-claim refresh mapping. Empty required mappings and malformed nested sources now fall back to conservative refresh selection. Include nested stale sources. Six focused JVM tests cover the owner. Existing stale evidence remains unverified until refreshed. |
| #4123, #4124, #4119, #4106, #4104, #4102, #4101 | Review GitHub read/acceptance recovery in `6dd14732` and `38c41d83`. Preserve revision-bound observations, retain completed work, and require matching current checks and review decisions. Changed heads trigger bounded fresh reads. Missing policy access remains explicit. |
| #4121 | Review interrupted replay ownership and saved-work recovery in `38c41d83` and `6dd14732`. An unknown remote outcome remains fenced pending reconciliation. |
| #4122 | Isolate superseded Research attempts and stage timeouts in `f4f0b392`; retain partial results when a source cannot be obtained. |
| #4127, #4126, #4125, #4114, #4113, #4112, #4111, #4099, #4098, #4097, #4096 | Review typed source failures and independent source recovery in `6dd14732` and `1d3b6b00`. Search exhaustion, timeouts, access denial and payment requirements remain distinct. Respect source access controls and preserve partial answers. |
| #4120, #4100 | Review interrupted conversation recovery and typed failure reporting in `38c41d83`. Legacy reports with no causal evidence remain unclassified. |
| #4118 | Review pre-dispatch configuration invalidation and saved-work recovery in `6e831e0c`. Changed tool authority requires revalidation before continuation. |
| #4117 | Review selected-profile enforcement in `6e831e0c`. Automatic routing cannot prove a fixed GitHub model identity; the profile must select a specific model. |
| #4116, #4107, #4105 | Review provider failure classification and bounded recovery in `1d3b6b00` and `6dd14732`. Retired or unavailable endpoints require a valid configured route. |
| #4115, #4103, #4112 | Review output continuation and context budgeting in `3780bd31`, `70a5510f` and `6e831e0c`. Preserve provider limits and avoid repeating reasoning-only output. |
| #4110, #4109, #4108 | Review Combined contributor recovery and endpoint rotation in `70a5510f`. Preserve distinct contributor results and report missing contributors. |
| #4121, #4118 | Review continuation admission and tool ownership in `6e831e0c`. No permission changes or unknown mutations are silently replayed. |
| #4117, #4116, #4107 | Review configuration guidance and provider cooldown recovery in `1d3b6b00` and `6dd14732`. External endpoint availability remains outside the app's control. |
| #4115, #4103, #4112 | Review unlimited platform default and matching budget regression in `3a0494da` alongside `6e831e0c`. Actual provider context limits still apply. |

## Qualification

The focused GitHub freshness owner and its six JVM tests pass. A separate
source-slice JVM check covers nested stale-source continuation. Repository
inventories are regenerated. The historical-object regression suites subsequently
passed 21 and 17 tests after fetching the referenced blobs. The first fast validation ran while the inventory
was being regenerated and on a shallow clone, producing one inventory race
failure and four missing historical-object errors. Full history was subsequently
fetched. Android device, live provider and installed-build qualification remain
separate from host tests. The draft stays open for exact-head CI.
