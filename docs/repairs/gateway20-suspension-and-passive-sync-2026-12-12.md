# Gateway credential suspension and passive phone synchronization

This follow-up extends the delivered PR #2651 checkpoint `34500ad4d520d255c05493f2325a8f54dd1faec7`. It preserves the five subsequent shared-branch commits through `d0ef56d930b47e0ab94cb967843b4b0621a1a0bb`. It is an implementation checkpoint, not a qualified release. Runtime versions remain Gateway 18.1.6 and app 0.9.66.19, build 153.

## Durable host control of GitHub credential use

The existing host ControlStore now accepts exact local suspend/resume commands bound to the installation, observed revision and durable command identity. Suspension becomes effective immediately even when jobs are busy. A stale or replayed resume cannot undo a later suspension. A remote principal with a locally suggestive name does not become host authority.

The current policy is rechecked at saved-token and environment/MCP fallback resolution, PAT-derived host account admission, native HTTP and Git dispatch, retained current-result admission, signed artifact/log download hops, lifecycle/Copilot calls and GitHub MCP startup and writes. The actual MCP writer checks inside its write lock immediately before writing. Independent review also added the check after a graph-observation callback and before a signed-download second hop, closing waits during which suspension could change.

The existing WPF Tools view exposes Suspend GitHub connections and Resume GitHub connections. Paired/local recovery controls, protocol cancellation and replies remain available. A local refusal does not count as a transport circuit failure. Resuming admission cannot settle or replay uncertain mutations or automatically resume jobs that require input.

AC10 remains **PARTIAL**. This implementation does not revoke a token at GitHub, recall dispatched work, suspend arbitrary external child processes, or implement Android-direct and all-provider credential lifecycle control. WPF and native Windows credential-manager execution remain separate qualification requirements.

## Passive phone synchronization under resource pressure

Both existing automatic callers reach the shared GatewayIndexSyncService gate. It reads current network capabilities, the saved metered-network preparation preference and the existing hardware governor's bounded battery, charging, power-saving and thermal observations. Missing observations defer optional work. The normal monitor cadence remains 90 seconds and resource deferral requests five minutes; no independent scheduler was introduced.

The repository synchronization owner checks resource conditions before logical reads. Source/privacy authority remains independently checked. A page already received can commit while that authority remains valid; changed resource conditions stop the next page without discarding its accepted cursor or consuming transfer-failure backoff. Explicit graph operations and durable engineering-job observation/recovery retain their existing owners.

The existing repository UI exposes a typed local reason for deferral. Every graph result path strips remotely supplied `phone_index_sync_conditions` before attaching locally observed conditions. Saved active and completed index responses cannot impersonate local battery or network observations. The portable policy and route checks execute the shared synchronization declaration; the two full application saved-status route tests remain unexecuted.

AF08 remains **PARTIAL**. The 26 portable cases use explicit Android, HTTP, work scheduling and storage ports. Their mirror store is in memory. They do not establish full Android compilation, Hilt construction, physical sensors, actual WorkManager scheduling, Compose rendering, encrypted disk persistence, process-death survival or live transport. Resource checks occur before logical reads; already admitted bounded transport retries are unchanged.

## Validation and the packaging defect

The full Gateway selection initially exposed a real package-composition omission: the new unconditional startup module `v14/github_credential_use.py` was not in `package.REQUIRED`. The required-module inventory was corrected, rather than weakening its regression. The failure is retained in `suspension-package-guard-failure.json` and its log.

The package manifest's source commit is `38e88bb70916ffd41c15f67cbd01239333d421a5`, an actual Git object containing the exact committed Gateway production source including this correction. Delivery retains that source checkpoint in its ancestry. The manifest is generated from and bound to that code; it does not claim the whole later Android/documentation tree was executed as Gateway code.

| Executed check | Result and boundary |
| --- | --- |
| Complete canonical Gateway selection | 3,019 passed, 40 skipped, 3,059 reported across 212 Python test files |
| Browser bridge | 7 passed |
| Frozen Gateway inputs | 664 hashes unchanged before/after and after Android integration |
| Focused credential suspension | 71 passed: 47 new methods and 24 existing methods |
| Independent credential review | Nine targeted regressions passed; these overlap the retained methods |
| Passive-sync policy and route selection | 26 passed: 13 policy and 13 caller-route methods |
| Independent passive-sync replay | Same 26 cases passed, not 26 additional cases |
| Passive-sync negative controls | Policy bypass produced 14 expected failures; removing next-page admission produced one |
| Signed MCP and opaque-token adapter refresh | Two existing methods rerun successfully with current source hashes; no additional unique cases |
| Changed Kotlin formatting | All 112 extant changed Kotlin/fixture files passed pinned ktlint 1.3.1 |
| Canonical host fast | 1,411 passed and seven skipped; all metadata, secret, regex and resource gates passed |

The credential owner's earlier affected-owner selection recorded 357 passes, one Windows skip, two signed-MCP method errors and a class setup error leaving 17 MCP methods unrun. Those startup failures came from the old package manifest. The subsequent complete run passed all three signed-manifest methods and all 31 stability methods, resolving the 19 affected method executions. The failed scoped attempt remains intact. The Windows credential-manager roundtrip remains skipped.

The new full-run receipt is `docs/repairs/evidence/gateway20-completion-2026-12-11/gateway-suspension-validation.json`; its SHA-256 is `3172bf61b144d18663dfec2a9d09dc05dd63a08d5e4a48e5c567e47c843c628c`. Focused test counts overlap the complete population and must not be added to it. Host fixtures do not qualify installed Windows, Android or live provider behavior.

The current host-fast receipt records the validation entry point and replay inputs before/after, not every transitive input to every host test. Its resource/regex scan checked 2,857 literal expressions with 190 dynamic expressions excluded and zero errors. The complete authentication receipt retains 277 passing methods and all its recorded source hashes remain unchanged.

The AF08 positive receipt binds 17 whole source files, one exact synchronization declaration and 23 explicit fixture/test ports, plus the runner. Five unexecuted application source files are separately retained and excluded from passed-source bindings. Its first three new application regressions and two changed cancellation/recovery methods in GatewayGraphRepositoryTest remain NOT_RUN, as does the updated GatewayGraphPrivacyDispatchTest suite. Full method names and qualification exclusions are retained in the AF08 report and receipt.

Two older standalone sync receipts were already historical before this patch. The complete old GatewayIndexSyncObservation declaration changed, so it cannot receive declaration-equivalence treatment. A narrower old diagnostics DTO slice remains byte-identical; neither comparison is a new execution. No historical receipt was restamped.

## Architecture progress

| Measure | Current checkpoint |
| --- | --- |
| Identified implementations | 222 / 400 (55.5%) |
| Partial requirements | 178 / 400 |
| Scoped host evidence records | 586 |
| Records matching current bound source | 577 |
| Historical records | 9 |
| Requirements linked to evidence | 205 / 400 (51.25%) |
| Navigation components | 122 |
| New mandatory scenario passes | 0 |
| Historical mandatory passes | 11 / 18 |

Forty-seven credential cases and 26 passive-sync cases were added once. A peer added one anonymous-request observation case after the earlier 512-record checkpoint. Another 127 existing Gateway records were refreshed only after their complete canonical test files passed without skips and their declared source inputs were captured. Two separately observed boundary reruns refreshed the signed-CLI and opaque-token adapter records. The nine older issue-intelligence bindings remain historical.

## Qualification and remaining work

The generation release gate was actually evaluated again and remains BLOCKED on 178 partial implementation requirements and seven scenarios without passing outcomes. Historical scenario results do not qualify this changed integrated candidate. All original requirements and the existing gate remain intact.

The Android compiler admission observation remains UNKNOWN: cgroup headroom is unavailable and observed MemAvailable was 8,807,440,384 bytes, below the unchanged 9,395,240,960-byte requirement (8,960 MiB). No full Android compilation or device test was started. Portable Kotlin scopes do not replace this gate.

There are substantive code gaps as well as missing qualification. A read-only Windows audit confirmed that configuration backup and trial rollback do not yet restore settings/MCP configuration and trial-mutated databases as one version-bound state. That follow-up is isolated from this validated checkpoint. Managed Windows service installation, unattended reboot verification, broader credentials/intent/GitHub capabilities and the remaining partial ledger criteria still require implementation or route review.

Current-head required workflows, policy/review checks, qualified main and signed publication remain outstanding. The prior delivered head's workflows were superseded by peer commits; cancelled or old successful runs cannot qualify the next head. No merge or publication is claimed.
