# Gateway chat admission, queue observations and icons

Implementation base: `42aec14f5b24277463490b40c4347a298992ecb7`. Work branch: `work/ux-gateway-20261214`. Scope: UX07.01–UX07.11 and UX09.01–UX09.04. This work does not change the remote branch or generated repository maps/package manifest; integration owns those updates.

## Behavior and ownership

Gateway **New chat** now opens the common startup composer with the chosen Gateway profile selected. It validates that the saved profile is still the same supported destination, but choosing a profile does not allocate a special Gateway room or start a job. The common draft can use the normal startup modes. Accepted Single Gateway Send freezes the selected profile/model and saves the Gateway conversation boundary before using the durable prompt API. Combined, GitHub and research continue through their established workflow owners.

Every accepted prompt still crosses Room before dispatch. A request ID now supplies the durable deduplication key even when the caller did not supply a separate continuation key. Repeated delivery of that request therefore keeps the first row and its original snapshot, including after the row transfers atomically into its run. An explicit wake starts the eligible dispatcher immediately. A coordinator handoff is **Sending**, model qualification/loading is **Preparing model**, actual scheduler waiting is **Queued**, and execution is **Running**. Connection, configuration, decisions, reply delivery and uncertain command outcomes keep distinct states and attributable original task identities. The unconditional claim that a previous job must finish has been removed.

Model preparation requests one coalesced readiness refresh for its accepted route/revision when it completes. It wakes the observer instead of waiting for the normal polling cadence; existing failure backoff remains authoritative. A completion cannot reset a network failure's retry timer or dispatch another load. Fresh exact-model readiness and the same saved lease still gate execution.

The queue presentation owns optional position and blocker metadata. Local rank is computed from the persisted dispatcher order of **eligible heads across chats**, with one head per chat. Per-chat pending counts remain counts, never positions. Paused, invalid, offline, busy-chat and reply-delivery heads do not acquire a guessed rank. A local rank identifies the device dispatcher explicitly.

Remote positions come from three actual scheduling owners:

| Scope | Owner and observed order | Limits |
| --- | --- | --- |
| `generation_workers` | `ServiceState.pending`, in exactly the order used for worker admission | A durable receipt that has not yet reached the physical queue has no rank. Draining publishes no rank. |
| `engineering_workers` | The supervisor's occupied branches plus the same shared `engineering_due` query used for dispatch | Future retry/CI deadlines and decision waits are not relabeled as FIFO entries. |
| `inference_lane` | `FairInferenceScheduler` tickets within their actual lane | Aging, memory fitting and bypasses do not promise a global execution order. Multiple waiting tickets for one task have no single rank. A task with active inference is not relabeled wholly queued. |

Each server observation includes scope, resource identity, lane where applicable, observation time and an ordering revision. Catalog state/counts use the same observation. Android preserves measured request transit time and expires rank after at most 20 seconds of evidence age. Chat, Gateway history/local rows and Jobs use the same scope labels and show **Position unavailable** when the observation is unknown or stale. Reading rank never starts inference or grants authority to replay a mutation.

Original endpoint/account/model/run/command fences remain intact. A lost acknowledgement is still reconciled with the original command. No absence of a receipt or cached rank allows resubmission. Terminal execution releases the execution lease through the existing verified-terminal path, while saved-reply delivery continues to fence only its own chat.

## Resource scope qualification

The local durable lease remains **global to device Gateway admission**. A profile UID, display name, endpoint URL, Gateway installation ID or process ID does not prove that two connections own independent hardware. The new scheduler resource IDs describe observations; they do not assert physical backend independence and are never used to weaken the local lease.

Independent Android dispatch remains unqualified because the current authenticated capability contract has no stable, verified backend/resource-domain identity and shared reservation proof across aliases or Gateway processes. The new Room regression checks both an alias of the same endpoint and an apparently different endpoint: both retain accepted input behind the existing lease. Unknown writes, imported nonterminal jobs and unconfirmed old commands continue to fence all unqualified domains.

The server's existing independent-branch engineering concurrency remains bounded by its supervisor and shared inference scheduler. Its occupied-branch regression was executed. Before narrowing Android leases, qualification must establish canonical alias equivalence, actual independent resource domains, shared host/backend memory accounting, cancellation/restart behavior and unknown-outcome ownership across those domains. This change makes no claim of increased inference concurrency.

## Requirement coverage

| Requirements | Implementation / regression |
| --- | --- |
| UX07.01 | Shared Gateway startup navigation, current-profile validation, updated ViewModel startup-selection regressions. |
| UX07.02, UX07.10 | Explicit dispatcher wake; request-ID deduplication; retained atomic prompt/run and original-command fences; new public enqueue/Room regression. |
| UX07.03, UX07.05 | Sending/preparing states, original task/chat/job/profile blocker metadata, shared labels, actionable Open/check/retry/stop hooks. ChatScreen hookup is integrated from the composer branch. |
| UX07.04 | Coalesced post-preparation demand, fresh readiness gate, retry-backoff regression. |
| UX07.06 | Existing verified-terminal release and per-chat reply-delivery fence preserved; related queue/journal tests retained. |
| UX07.07 | Shared eligible-head ordering helper and cross-chat rank/cancellation/eligibility regressions. |
| UX07.08, UX07.09 | Live worker/lane observations, engineering catalog state/count parity, generation HTTP rank, cancellation/expiry/unknown-rank tests, transit-aware Android freshness, history parity. |
| UX07.11 | Conservative global lease retained; alias/unqualified-endpoint Room regression added; qualification boundary recorded above. |
| UX09.01–UX09.04 | Shared `ConversationIcon` uses the normal 24dp mode glyph, 12dp cloud at absolute bottom-right, privacy at top-right for Gateway, familiar unread glyphs and existing motion/lifecycle/accessibility handling. Ordinary, Gateway, search/favorite list rows and remote history share this owner. Navigation and row hit targets stay with their existing owners. |

## Verification and remaining qualification

The final Python run executed **137 tests successfully** against an isolated copy of the current Gateway sources, with only that copy's package manifest regenerated. Suites cover queue observations, scheduler recovery, queue controls, saved-work admission, scalability admission, admission diagnostics, conversations, engineering pause, CI wake and occupied-branch concurrency. The interpreter's relevant dependency versions match the repository lock. The production worktree manifest was left for integration.

The bounded JVM harness compiles complete queue presentation/order and availability-demand source owners, with explicitly declared Android/transport/profile DTO ports and dependencies checked against repository hashes. Its **6 tests passed**. The harness does not qualify Room, Hilt, full Kotlin application compilation or physical Gateway transport. The new/updated Room, ViewModel and model-preparation tests are committed for the Android test gate.

The mandatory Android unit-compile memory admission returned **UNKNOWN** and did not establish the required **8960 MiB** of RAM/cgroup headroom. No Android compilation, instrumentation test, handset screenshot or end-to-end device dispatch is claimed. Ktlint 1.3.1 and whitespace checks are run on the changed Kotlin sources. Evidence receipts are under `docs/repairs/evidence/ux-gateway-2026-12-14/`.

### Device qualification matrix

| Scenario | Required observation |
| --- | --- |
| Idle, ready Gateway; Send once | One accepted request/run, Sending → Running without another tap. |
| Unloaded exact model | Preparing model; one preparation identity; coalesced readiness check; same run starts once. |
| Offline / denied / draining | Correct connection/configuration reason; retained draft or accepted queue; no invented position. |
| Two eligible chats plus 12 messages in one chat | Local rank follows eligible dispatcher heads, never the 12-message count. |
| Server generation, engineering, model-lane waits | Same scope/rank in chat, Gateway tab and Jobs; cancellation/finish changes rank. |
| Stale/disconnected catalog | Rank expires and becomes unavailable; no cached position one. |
| Lost acknowledgement, app restart, unknown write | Original identity reconciled; no duplicate inference or mutation. |
| Terminal execution with delayed saved reply | Another eligible chat can proceed; original chat waits for its reply. |
| Shared backend alias / unqualified alternate endpoint | Existing local lease remains authoritative. |
| Light/dark, RTL, privacy/unread/working, reduced motion | Normal mode glyph; bottom-right cloud; distinct privacy badge; existing row navigation and accessibility remain usable. |
