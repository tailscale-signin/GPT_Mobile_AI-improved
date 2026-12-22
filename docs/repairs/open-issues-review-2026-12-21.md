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

## Follow-up review of the next open cohort

Reviewed PR #2651 at `1f93f69f1cd1ee1cb2a850567d06f36047fc6510`. These reports describe older installed revisions. Closure records the action taken on the draft and the remaining qualification limits. It does not establish that the original run or an external service succeeded.

| Issues | Action and remaining evidence |
| --- | --- |
| #4155, #4144, #4133, #4148 | Review the retained acceptance ledger and exact-revision reads in [GitHub recovery](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubAcceptanceWork.kt), [status recovery](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/commit/bc12fbda) and [contract binding](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/commit/317bbe33). Add explicit graph, release and check prerequisite planning and regression cases. Missing fixture authorization, selectors and untested capabilities remain blocked until observed. |
| #4154 | Review [reconciliation evidence](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolReconciliationEvidence.kt) and [execution recovery](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/commit/6e831e0c). Preserve unknown outcomes and reconcile before repeating a write. |
| #4153, #4131 | Review [answer validation](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AnswerValidationSession.kt) and [bounded correction](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/commit/1a3ed726). Preserve the owned draft when replacement is rejected and report unmet checks. The historical owner transition needs a device trace to reproduce. |
| #4150, #4141, #4146, #4143, #4142 | Review [URL failure receipts](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ReadUrlFailureReceipt.kt) and [reader recovery](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/commit/6dd14732). Separate access/payment denial, DNS and timeout failures, retain evidence and use independent authorized sources. The generic APP_ERROR lacks an unredacted cause. |
| #4147 | Review [Gateway capability recovery](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/commit/50c2bfc3) and the [wait checkpoint](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/GatewayCapabilityWait.kt). Resume only a bound, never-dispatched request after fresh capability verification. Gateway availability requires a live check. |
| #4138, #4130, #4129 | Review [context and provider recovery](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/commit/70a5510f), [request budgeting](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/commit/a3f7bd23) and [output-limit continuation](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/commit/3780bd31). Retain partial output and actual route limits. Provider HTTP errors without detail remain unclassified. |
| #4137, #4135, #4136 | Review [fresh evidence recovery](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/commit/21ce982a) and [GitHub contract binding](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/commit/317bbe33). Require matching current observations and preserve the original task scope. |
| #4134 | Review [argument validation](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolArgumentValidator.kt) and [bounded argument repair](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/commit/6e831e0c). Reject invalid arguments before dispatch and retain the schema reason. |
| #4132 | Review [PR qualification recovery](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/commit/50c2bfc3). Refresh moved heads within the read budget and keep pinned evidence immutable. |
| #4152, #4151, #4149, #4145, #4140, #4139, #4136 | Review the constituent reported families using the paths above. Batch evidence may omit causal details, so no individual root cause or successful external recovery is inferred. |

Focused regression coverage for the new planner cases is in `GitHubAcceptanceWorkTest`. Hosted Android and device qualification remain required.
