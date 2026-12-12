# AF08 passive repository synchronization

## Work checkpoint

- Repository: `tailscale-signin/GPT_Mobile_AI-improved`, PR #2651.
- Working branch: `work/gateway20-passive-sync`.
- Starting revision: `8bb1e546b503ca4f22d0989d868d1daaac1e2818`.
- PR base: `main`, `6435462ac6f306d63b720205a9f2aafc33de1e4d`.
- Intent: gate the existing automatic Gateway repository-index transfer on observed network, battery and power conditions, preserving its durable cursor and current authority checks.
- Existing owners: `GatewayIndexSyncService`, `GatewayNetworkRecoveryMonitor`, `GatewayEngineeringSyncWorker`, `GatewayGraphRepository`, `DeviceHardwareGovernor` and `ReadinessSettings.warmMeteredNetworks`.
- Scope excludes admitted engineering jobs, saved-job recovery polling, explicit graph/task controls, model/voice governors and a new scheduler or settings screen.
- AF08 remains `PARTIAL`; this bounded change does not qualify Android process survival or all phone synchronization routes.

## Implemented behavior

`GatewayIndexSyncService` now checks live resource conditions before discovering automatic transfer candidates and before each subsequent logical repository read. Both existing callers, the network monitor and the periodic WorkManager observer, use this same service. The service returns a 90-second normal cadence or a five-minute deferred cadence to the existing monitor. WorkManager retains its existing schedule and its independent engineering-job observation behavior.

`GatewayIndexSyncConditions` reads the current default network and its capabilities, retains support for local Wi-Fi, Ethernet and VPN routes without requiring validated public Internet access, and reuses `DeviceHardwareGovernor.inspectHardwareState` with its existing bounded two-second observation cache. The shared policy reuses `DeviceHardwareState`'s optional-work battery and thermal thresholds. Battery Saver, moderate or greater device pressure, unavailable network observations and missing required hardware readings defer optional transfers. Missing readings remain explicit unknowns. Metered transfer admission uses the existing `ReadinessSettings.warmMeteredNetworks` preference; there is no additional setting or scheduler.

The new `beforeRead` callback in `GatewayGraphRepository.synchronize` is separate from `admissionAllowed`. Resource changes stop the next logical transfer read; a page already received can finish its local commit only while the existing account, repository, conversation and privacy checks still pass. Resource deferral does not consume the failed-transfer retry budget, change the accepted source revision, erase the saved cursor or acknowledge an unknown remote index outcome. The existing read transport may perform its own bounded retry inside a logical status operation; this change does not claim a new sensor check before every physical HTTP attempt.

The existing repository status result carries a closed local condition observation, rendered by `RepositoryGraphOverview`. It distinguishes Battery Saver, device pressure, metering restrictions and unknown readings from network or permission failures. Every response path strips the reserved `phone_index_sync_conditions` field from remote data before adding any local observation, including responses that reuse an active or completed saved index. This prevents a Gateway payload from impersonating phone sensor state. A fresh authority check follows settings observation before the result is returned.

Explicit graph and engineering controls, saved-job recovery polling, foreground workload preemption, received-page source authorization and model/voice governors retain their existing owners. No active engineering task receives new execution authority from the passive policy.

## Executed evidence

The complete replayable harness is `scripts/validation/gateway_passive_sync_host.py`. Its boundary ports are explicit files under `scripts/validation/fixtures/gateway_passive_sync`; none is an Android or remote-service implementation claim.

| Check | Result | Exact retained evidence |
| --- | --- | --- |
| Portable policy and caller-route cases | **26 passed**, zero skips | `evidence/gateway20-passive-index-sync-2026-12-11/positive-receipt.json` and `positive-junit.log` |
| Independent reviewer replay of the same cases | **26 passed**, zero skips | `independent-receipt.json` and `independent-junit.log` in the same directory |
| Negative control: bypass shared resource policy | **Detected**, 14 expected regression failures | `negative-policy-receipt.json` and `negative-policy-junit.log` |
| Negative control: remove the next-page resource gate | **Detected**, one expected checkpoint/cadence regression failure | `negative-page-receipt.json` and `negative-page-junit.log` |
| Pinned ktlint 1.3.1 | **Passed**, 31 changed Kotlin files | `ktlint-receipt.json` and `ktlint.log` |

The 26 cases comprise 13 policy cases and 13 portable caller-route cases. The independent replay repeats those identities; it is not 26 additional distinct tests. Deliberately mutated negative controls are also not positive architecture evidence.

`stdout-artifacts.json` records original and retained JUnit output hashes. Only redundant blank lines at the end of stdout were removed for repository whitespace checks; all test output is retained. Source receipts are unchanged.

The portable runner compiles 16 whole production files, one whole app test file, and the exact `GatewayGraphRepository.synchronize` declaration. Its 23 fixture files provide controlled boundary ports and focused route tests: 41 hashed compiled inputs in total. The receipt also binds five unexecuted source files and the runner itself. Kotlin 2.4.20, coroutines 1.11.0, serialization 1.11.0 and JUnit 4.13.2 dependencies are verified against the supplied pinned SHA-256 manifest. Compilation uses a 512 MiB JVM heap and tests use 256 MiB; neither is a full Android build.

The executed route cases establish, within those ports:

- Unmetered local network routes remain eligible; unknown network/sensor state stays explicit.
- Changing the existing metered-network preference affects the next service slice.
- Battery Saver defers the service before capability or graph requests, without consuming its retry budget.
- WorkManager still observes engineering jobs, and the monitor still reconciles saved jobs, while passive index transfer is deferred.
- Private, locked and temporary conversations remain excluded, and foreground work cancels an automatic pending read before checkpoint writes.
- A received page can commit under current authority after a resource change; the next page waits and later resumes the exact retained transfer identifier and offset.
- Revoking conversation privacy permission after a response prevents its page from committing.
- Resource diagnostics retain their distinct classification and cannot falsely report a completed transfer or a permission/network repair requirement.
- Remote condition fields cannot replace a local observation or survive when no local observation is available.

The checkpoint case reuses a controlled in-memory storage port across owner recreation. It demonstrates the actual mirror's continuation logic, not encrypted Android-disk or process-restart durability.

## Unexecuted application boundaries

Full Android compilation, Hilt construction, Android framework sensor behavior, real WorkManager scheduling, Compose rendering, live Android/Gateway HTTP integration and device process survival are **NOT_RUN**. Admission under the existing **8,960 MiB** full Android build gate has not been established; the gate was not lowered and a full build was not invoked.

The following app-dependent methods in `GatewayGraphRepositoryTest` are explicitly **NOT_RUN**:

- `optionalResourceDeferralRejectsTheTransferBeforeAnyHttpRequest`
- `activeSavedIndexCannotForgeLocalPhoneSynchronizationConditions`
- `completedSavedIndexCannotForgeLocalPhoneSynchronizationConditions`
- `cancelledSynchronizationObservesTheVerifiedMirrorWithoutPromotingTheTargetOrAcceptingTheRemoteIndex`
- `selectionRevokedDuringRecoveryReadCannotPublishTheRetainedCursor`

The first three methods are new regressions. The last two existing cancellation cases received the callback-count adjustment for the additional pre-status authorization check. The existing `GatewayGraphPrivacyDispatchTest` constructor fixture was updated for the injected condition reader; that app suite was not rerun here. Source hashes for these files and the UI, Android hardware reader and WorkManager schedule owner are retained separately from executed inputs.

The independent source review found and resolved the reserved-field provenance issue on the two saved-index early returns. Its reviewed six-production-file aggregate remained `58a3d218e49e8833852383317697b4b0a3b2dede428e640cf69a711c9a2df7da` after the independent replay. No remaining concrete blocking defect was reported within this bounded review.

## Completion boundary

AF08 remains **PARTIAL**. This implements resource adaptation for the existing automatic Gateway-to-phone repository mirror route; it does not claim that every Android synchronization path, device process-death scenario or live-provider integration is qualified. The global requirement ledger and generated architecture metadata are intentionally left to integration at the final source revision.
