# Adaptive intelligence: Instant to Pro — implementation checkpoint

Requested 2026-12-09. Target the existing draft PR #2651 (feature/windows-native-benchmark-kit) or a verified successor. This is a partial implementation checkpoint, **not** a qualification or release claim.

## Source delivered

- Five stable levels with illustrative latency ranges and safe optional resource calculations: IntelligenceEffort.kt. Existing hard budgets, explicit restrictions and required work take precedence.
- Compose chip and expandable five-stop slider near the shared chat composer. Save per-conversation preferences for saved chats; keep temporary chats ephemeral. New chats start at Balanced; legacy chats retain their existing profile settings until a level is explicitly applied.
- Accepted ChatMcpToolConfig and RequestConstraints carry the preference. The Combined accepted policy maps to its existing effort stops. GitHub admission maps to existing complexity-aware strategies without changing tool eligibility or grants; trivial lookups need not use maximum effort.
- Initial capability-aware OpenAI/OpenRouter and manual Claude effort handling. Existing mandatory engineering effort and explicit reasoning restrictions take precedence. No claim about provider adherence or exact latency.
- Regression sources: IntelligenceEffortTest and IntelligenceEffortIntegrationTest. Exact source blobs cd89f3b4652974d6f24abe0558fcaffd4eba9eef and 768fed8711cd30de2f59f03ddeb58a0a7f2abdaa passed three policy test methods using a Kotlin host harness with annotation/assertion stubs. This is not actual Android, serialization, JUnit or provider qualification.

## Remaining implementation and acceptance

| Requirement | Status / next work |
| --- | --- |
| 1. Adaptive time prediction | Initial bounded process-local successful-run estimator and advisory range wired to the active composer (adb00e74e). Complete benchmark correlation and qualify Combined, Research, GitHub, Gateway, queued and resumed runs separately. No guaranteed completion times. |
| 2. Early completion | Pure policy present; connect to actual optional-work owners; required work always wins. |
| 3. Finish now | Add an explicit active-run action that settles safe optional work and presents the best verified available result, preserving pending writes and verification obligations. |
| 4. Think deeper | Extend existing accepted task evidence with a new explicit effort revision; never replay unknown side effects. |
| 5. Dynamic allocation | Combined mapping present; integrate optional tools, specialists, research and review across Single, Multi, GitHub, Research and Gateway without spending above configured hard limits. |
| 6. Final-answer reserve | Existing reserves must survive every effort level; add exact regression evidence across provider routes. |
| 7. Persistent execution | Turn/queue/Combined snapshots carry the selection. Qualify non-Combined retry, restart, Gateway reconnect and accepted task lineage; do not substitute current UI preference for a frozen run. |
| 8. Intelligent routing | Add explicit opt-in selection among already authorized profiles using observed capability, privacy, cost and latency; never silently route to cloud or grant new access. |
| 9. Per-chat preference | Initial setting, new-chat default, restore and deletion/branch code present; test lifecycle, backup/import, races, legacy and temporary chats. |
| 10. Live progress | Connect truthful stage/status/ETA display to existing execution and recovery receipts; distinguish queued, thinking, tool and finalizing phases. |
| 11. Cost and battery awareness | Existing hard ceilings remain. Connect adaptive choices to measured cost and device power/thermal constraints. |
| 12. Complexity detection | GitHub strategy mapping present; add generalized request-complexity qualification and prevent unnecessary effort for simple prompts. |
| 13. Provider capability detection | Initial OpenAI/OpenRouter/manual Claude handling present. Complete Gemini, Claude adaptive, DeepSeek, Qwen, GLM, llama.cpp, LiteRT, NVIDIA, Gateway and other supported routes using capability negotiation and requested/serialized/observed receipts. |
| 14. Graceful timeout recovery | Preserve committed evidence, deliver useful partial results when safe, distinguish unfinished acceptance, cancellation and unknown writes. |
| 15. Benchmarking | Implement matched measured Instant/Fast/Balanced/Deep/Pro cases, latency and quality distributions, task completion, cost, battery and verified fallback. |

Also qualify shared composer access across modes, visual polish/accessibility and a provider-supported preference rather than a promised generation time. Do not label a missing provider control as applied. A plan or committed test source is not evidence that a requirement is implemented and passing.

## Release safety

Preserve concurrent commits; inspect live PR head/base and repository rules before every write, use expected-blob/expected-head fast-forward updates only. Do not ready or merge the draft until all requested implementation and relevant exact-head checks are green. After merge require independent exact-main Android/Windows/release verification and actual signed Android plus Gateway publication with assets, checksums and source provenance; never claim a release from an old head or CI artifact alone. The branch may contain concurrent workers' scopes: coordinate with their ledgers and do not bypass or weaken their required gates.

Direct Git checkout was unavailable in the initiating session. Connected GitHub file/object APIs were used; the full Android build, real provider integration, device behavior and release were not verified.

## Continued implementation and chat presentation request

- `adb00e74e9a280a338e6c0595e32d71ef8b0929a`: comparable completed-run timing range, bounded cohorts, sample minimum, expiry and unstable-cohort rejection. The configured cohort excludes attachments, multi-profile work, explicit research, GitHub, Combined, resumed execution and protected conversations. This is an initial observation-based estimate, not comprehensive adaptive routing or measured provider performance. Three regression methods were added; the local harness could not execute in the current session and no passing result is claimed.
- `6539e713cb2d680a06b5b4e9436dbea7f5fd3f06`: remove the persistent route summary and Execution details text button from normal conversation rendering. Retain route receipts and expose their explanation only in explicitly enabled, expanded debug diagnostics. Separate public progress visibility from diagnostic disclosure, remove two-line preview truncation and the preview expansion affordance, retain public progress on completion, and request expanded GitHub activity from the shared chat bubble. Normal public activity should have no Show activity control. Retain the existing bounded public history and redaction rules. Compose regression expectations were revised for untruncated preview text across live/history transitions and persistent public findings; route visibility is additionally covered in AssistantDebugVisibilityTest. These test changes are unexecuted in this session. Verify actual installed normal, GitHub, Combined, Research and Gateway conversations, including long summaries, re-opened history, light/dark modes, and accessibility. Do not infer success on all UI variants from the call-site change alone.
- Keep legitimate waiting, failure, verification and approval messages visible; do not hide an actionable Gateway rejection or discard diagnostic evidence.
- Release remains blocked pending completion of all requested intelligence features and required exact-head CI. The new UI changes must pass the same Android release gates before merge.
- Follow-up: suppress exact retained presentation-only controls (including old client/Gateway unsupported plus Execution details) from GitHub and universal public activity projections, their promoted summaries, direct preview rows and the generation header. Preserve any substantive finding that merely mentions such a label; keep the typed route diagnostics and actionable blocked/wait states. Added regression methods in GitHubActivityLinesTest and UniversalChatActivityFeedTest. Tests require the actual Android/JVM gates; no passing run is claimed.
