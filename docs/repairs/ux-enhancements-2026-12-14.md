# Chat, Gateway and welcome enhancements

## Scope and source

Implements the thirteen requested enhancements and their seventy-five-item design backlog on the existing draft PR #2651, `feature/windows-native-benchmark-kit`. Implementation began at `42aec14f5b24277463490b40c4347a298992ecb7`; concurrent commits through `74f9989577c82c38d78bb56cf0e5a6bfc4f6398c` are preserved. The complete requirement list is in [the implementation ledger](ux-enhancements-2026-12-14-backlog.csv). This is an implementation record, not an Android release or device qualification receipt.

## Implemented behavior

| Request | Result |
|---|---|
| 1. Saved GitHub choices | A compact themed receipt aligns with the message content. Opening it shows the original question, options and exact saved answer without repeating the action. Transcript receipts remain available beyond the bounded live-decision window and retain repository revision identity. |
| 2. GitHub tool prompts | GitHub mode uses a shared automatic policy for native and verified GitHub MCP tools. Account, connection, repository, task-intent, replay and explicit-revocation checks remain authoritative. Other chat modes retain their existing permission behavior. |
| 3. Persistent status text | The persistent PRO / Running / ETA-unavailable strip is removed from above the composer. |
| 4. Repeated error reports | A two-second quiet window, capped at fifteen seconds, collects a burst for one review and one submission. Each child incident retains its ID, code, count, first/last observation and evidence fingerprint. Run/job joins are reserved before optional diagnostic detail. |
| 5. Composer theme | The input surface, outline, cursor, selection and effort controls use the theme. Effort labels are bold. |
| 6. Editing-only effort range | The Instant–PRO band appears during focused editing with an actual visible IME, using a 280 ms reveal. Selection remains retained when the band closes; secondary Message settings preserve access for other input methods. Existing Instant/Fast/Balanced/Deep/PRO identities remain. |
| 7. Gateway new chat | Gateway opens the shared startup composer with its profile selected. Accepted work is durably persisted and immediately wakes eligible admission. Sending, preparing, waiting and blocked states are distinct. Local rank and server lane/scheduler observations have explicit scope and freshness; unknown positions remain unknown. |
| 8. Profile names | New-chat profile selectors show saved AI profile names, with a neutral unnamed-profile fallback. Selected Multi/Combined names and selection treatments use theme colors. UID selection and participant ordering remain unchanged. |
| 9. Gateway icons | Chats use the standard mode glyph with a small bottom-right cloud badge. Privacy is a separate indicator. |
| 10. Welcome introduction | Restore is available on the first screen. Existing recoverable data enables backup before restore. The optional tour has Skip, durable progress, committed-restore recovery and Help replay. Existing-install migration runs only when the journal is absent; saved incomplete progress is not completed merely because a profile exists. |
| 11. Voice introduction | English and Multi language cards preview their actual supported speech locales. Continue accepts the exact displayed install plan. Progress counts every accepted pack, including Portugal and optional word alignment. Sample playback is explicit and stops with the screen lifecycle. |
| 12. BETA and settings | GitHub and Combined carry themed BETA badges; the GitHub plugin displays `GitHub (BETA)` with its internal identity preserved. Settings prioritize connections and behavior, with technical limits under Advanced. Recommended defaults are scoped and have Undo. |
| 13. Startup plus | The extra plus action is removed from the new-chat startup toolbar. |

### Error-report durability and compatibility

The approved public payload, full original redacted incidents and selected route share one atomic outbox record. WorkManager is scheduled after that record exists. A retry reuses the same batch UUID, exact public bytes and route; an uncertain direct GitHub create follows the existing read-only reconciliation path. A review is frozen when it becomes visible. Later arrivals and newer grouped revisions cannot mutate it or be discarded by dismissing the earlier snapshot.

The public request limit remains 8192 UTF-8 bytes. At most 24 incidents enter a batch. Common app/device metadata is written once, causal hashes are reserved across the manifest, and complete diagnostic capsules are included while space remains. Omitted detail remains in the local outbox and the existing diagnostic export. A separate `capabilities=incident-batch` readiness view negotiates `ISSUE_REPORT_BATCH_V1` without expanding the 1024-byte legacy or 4096-byte extended views. Unsupported receivers retain a single saved batch with an update-required result; the client never converts it to a burst of individual requests.

The local atomic record is bounded at 512 KiB to hold the original redacted incidents. Pending and uncertain entries retain the existing outbox capacity and pruning rules. Private-session and diagnostics capture gates remain. Crash evidence is retained before its spool is consumed. The export picker retains the requested UUID and full-snapshot digest across activity recreation; it aborts if that exact snapshot is unavailable. It never substitutes a later incident. Saving also prevents the review sheet from hiding before a failure can be shown.

The reporting suite exposed an existing mismatch between `ProfileBehaviorSettings.crawlerSelectionInitialized` and the native/receiver policy-field vocabulary. Both closed vocabularies now recognize that field; arbitrary policy values and unknown fields remain rejected.

### Gateway queue meaning

Durable local acceptance is separate from remote execution. Eligible work receives an immediate wake; readiness observations refresh without erasing provider backoff. Same-chat unsettled replies, retained command identity and unknown remote write outcomes still block conflicting dispatch. A local position describes eligible local dispatcher heads; a server observation describes its actual scheduler or engineering queue. Neither is presented as a global FIFO estimate.

Profile aliases cannot bypass shared backend capacity. The conservative local lease remains until independent backend resource domains are explicitly qualified. This change does not claim increased parallel inference capacity.

### Welcome and speech scope

Introduction completion has its own versioned journal. A committed restore identity handles interruption without treating a selected file or cancelled restore as success. Deleting the last profile after completion opens setup, and Help replay does not reset stored choices.

Spoken locale flags come from the accepted synthesis catalog, independently of recognition capabilities. The current multilingual plan can include en-US, fr-FR, de-DE, es-ES, it-IT, pt-BR, nl-NL and pt-PT; Portugal appears only when that plan includes its pack. A different processor/catalog invalidates a stale preview before Continue. Ready requires verified pack states and the applied backend, not merely a completed download counter.

## Validation and limits

The evidence directory and per-workstream task checkpoints record exact source inputs, test methods, tool dependencies and declared host ports. Independent reviews covered permission admission, first Gateway Send, Compose/Hilt call sites, restore routing and report lifecycle boundaries. Portable counts are separate test populations and are not a full Android test total.

- Reporting: 292 Python authentication/receiver tests passed; nine scoped Kotlin batching/outbox/transport tests passed. A Kotlin-generated 12-incident payload was accepted by the production Python receiver with 24 hashed run/job joins under the unchanged wire limit.
- Welcome/profile/voice/settings policy: 24 source-bound JVM tests passed, zero skips. Android backup, ViewModel and Compose regressions are added separately.
- Gateway: 137 Python tests and six source-bound JVM tests passed. Queue ranks, admission identity, recovery and scoped availability are covered; first-Send ViewModel/Room execution remains a separate Android gate.
- Composer/choices/permissions: 38 source-bound JVM tests passed. Selected actual composer and choice UI declarations also compiled against the verified Compose APIs; this does not qualify Android rendering or device interaction.
- Integrated formatting passed for 134 changed Kotlin files. The canonical host gate passed: 1,660 script tests passed and 10 were skipped; generated references, source owners, package hashes, secret scan, 42 resource XML files and regex preflight passed. The test log contains mocked Gradle and instrumentation fixture messages; those do not establish Android execution.
- The canonical run caught a missing CI registration for the new startup profile/BETA instrumentation method. The acceptance list now includes it, with its strict coverage assertion retained. Three other initial fixture errors came from absent historical Git blobs in this shallow checkout. Exact hash- and size-verified object recovery restored those inputs without changing refs, tests or scanner pins; all 30 focused integrity tests and the complete host rerun passed.

The unchanged Android production compile gate requires 8960 MiB of verified RAM/cgroup headroom. This host reported `UNKNOWN` and less available physical RAM; no production compile or smaller-heap retry was started. Full Android compilation, Room/WorkManager process behavior, IME interaction, TalkBack, rendered layout, physical audio, Windows installation and live phone-to-Gateway execution remain hosted/device qualification. Tests and source implementation do not establish a published APK or receiver deployment.

## Traceability

- [All 75 requirements](ux-enhancements-2026-12-14-backlog.csv)
- [Integration checkpoint](ux-enhancements-2026-12-14-task.json)
- [Composer, choices and permission checkpoint](ux-composer-2026-12-14-task.json)
- [Gateway queue and icon checkpoint](ux-gateway-2026-12-14-task.json)
- [Welcome, voice, profiles and settings checkpoint](ux-onboarding-2026-12-14-task.json)
- [Source-bound validation evidence](evidence/ux-enhancements-2026-12-14)
