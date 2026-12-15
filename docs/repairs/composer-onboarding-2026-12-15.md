# Composer and onboarding redesign — 15 December 2026

This change implements the latest composer, conversation-menu, voice-introduction and first-launch requirements on PR #2651, `feature/windows-native-benchmark-kit`. The original source-audit baseline remains `f1f5572915d09a52a883c67fdf4b5f925b971d4b`. Concurrent work from integration parent `1010a980fa621e68389dca0d9fd6f80533dd9dba` is being preserved through the active rebase; final integrated-source qualification is recorded separately from the baseline evidence below.

The [complete requirements ledger](composer-onboarding-2026-12-15-requirements.json) accounts for every original requirement from 1 through 158. Each row resolves to actual production files and symbols, relevant test sources, executed checks where available, and remaining qualification.

## Accepted interaction

- **Selected input:** the text remains above a controls row, even when empty or only one line long. The row places the intelligence trigger immediately after **+**, with **Send/Stop** at the right. The trigger becomes available once the row has settled.
- **Deselected input:** a nominal **1,000 ms** transformation makes the viewport one line tall, moves **+** to its left and **Send/Stop** to its right, and hides the intelligence trigger. The complete draft and its editor state remain owned by the same input.
- **Intelligence overlay:** explicit activation covers the measured composer rectangle, including multiline size. A **220 ms** fade darkens the remaining app window to a **60%** scrim. Dragging or tapping a level previews it; tapping outside commits once, closes the overlay and consumes that tap.
- **Theme:** the composer, slider and attachment menu share an opaque theme-derived surface darker than the surrounding background. Focus brightens the outline without brightening the surface. Pure-black backgrounds remain black, using the outline for separation.
- **Conversation Settings:** the standalone toolbar wrench is removed. Both the expanded header and overflow open the same existing settings dialog; opening either menu closes the other. Exactly one **Intelligence** tab retains optional advanced answer-length overrides outside the composer.
- **Answer length:** selecting a mode resets `answerDetail` to `null` (**Automatic**). A fresh text submission resolves Automatic from the effort, while a saved explicit advanced override survives conversation reload. The accepted value is frozen for running, queued and retried turns. Explicit current-prompt length takes precedence; voice Automatic retains its voice-specific presentation policy.

The earlier panel-above-input proposal (**4**), immediate persisted slider selection (**7**) and return-inline-on-one-row proposal (**114**) are explicitly superseded. No automatic slider, Message Settings popup or independent standard-composer answer-length selector remains. Android reduced-motion settings take precedence over nominal animation durations.

The existing enum identities are preserved: `INSTANT`, `FAST`, `BALANCED`, `DEEP`, `PRO` display as **Instant, Fast, High, Extra High, PRO**. Every text chat mode uses the shared `ChatScreen` / `ChatInputBox`: Single, Multi, Combined, GitHub, Research and Gateway.

## Production owners

| Area | Owners and resulting behaviour |
|---|---|
| Composer | [ChatScreen.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ChatScreen.kt), `AdaptiveComposerLayout`, `ComposerGeometry`, `ComposerColors`, `IntelligenceEffortControls` and `ComposerIntelligenceOverlay` own the stable editor, measured wrapping, shared action movement, palette and exact overlay. Expanded text is bounded by roughly 40% of available height and then scrolls internally. |
| Conversation menus | `ChatTopBar` and `ChatDropdownMenu` share the settings callback. [ChatDialogs.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ChatDialogs.kt) retains grouped Models/Tools/Privacy controls and exactly one Intelligence tab. `ChatResponsePreferences` wires `ConversationResponseSettings` for optional advanced length overrides and profile previews outside the composer, with readiness, send-preparation and Combined-save guards. |
| App introduction | [StartScreen.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/startscreen/StartScreen.kt) offers Restore immediately, then optional connections, appearance, intelligence practice, chat modes, data/tools and ready pages. `OnboardingProgress`, `OnboardingStore` and `OnboardingViewModel` persist progress, preserve prior completion, support Skip/Advanced and route to existing setup or startup chat. Settings replay stays separate from first-run completion. |
| Restore | [CompleteBackupManager.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/backup/CompleteBackupManager.kt), `CompleteBackupArchive.inspect` and `BackupRestorePreview` inspect supported archives, validate compatibility and show actual available contents before confirmation. Restore rechecks the reviewed source digest. Existing encryption, credentials, migration and transaction owners are reused. |
| Voice introduction | [VoiceEntryScreen.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/voice/VoiceEntryScreen.kt), `VoiceIntroductionPersonalization` and `VoiceIntroductionProgress` provide a minimal welcome, optional advanced setup, language/caption choices, candidate voice samples, Skip/resume and replay. Existing verified plans, catalog sizes, backend readiness and automatic compute resolution remain authoritative. Permission is requested on actual conversation start. |
| Automatic detail | [ResponseDetail.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ResponseDetail.kt) resolves a fresh submission through `forNewMessage`; `AcceptedIntelligenceSettings` freezes the result. `ChatViewModel` resets detail only on a new mode choice and restores saved explicit advanced overrides through `ConversationCombinedLifecycle.restoreAnswerDetail`. `ChatRepositoryImpl` preserves explicit prompt precedence and voice-specific Automatic presentation. Existing search, context, output, reasoning, routing and evidence limits continue to enforce the five effort levels. |

Compact overlays preserve their exact anchor instead of enlarging it: separate descriptions appear at heights of at least 136 dp, and the label row requires sufficient width/height. Slider semantics and keyboard adjustment remain available. The soft keyboard and system UI are OS-owned surfaces; outside-tap confirmation covers app content.

## Traceability result

| Classification | Requirements |
|---|---:|
| New or modified production behaviour | 115 |
| Existing production behaviour retained and reused | 39 |
| Superseded by later user corrections | 3 |
| Required measured result still unavailable | 1 |
| Total | **158** |

No unfilled production item remains identified in this source audit. The integration trace preserves the concurrent advanced settings without adding a second composer control or a duplicate Intelligence tab; focused source-bound checks and the final canonical integration gate pass. **Requirement 96 remains an empirical qualification gap:** `BenchmarkEffortComparison` already defines matching five-arm campaigns, independent physical work, paired repeats and explicit unknown costs, but this change did not run a new live campaign demonstrating latency, cost, evidence-depth and answer-quality differences. Existing benchmark definitions are not measured results.

## Integrated focused verification

The [verification receipts](evidence/composer-onboarding-2026-12-15/index.json) have been refreshed for changed integrated sources. Earlier receipts for unchanged files remain valid because their whole-file hashes still match. All recorded whole-file hashes were checked against the working tree after integration parent `1010a980fa621e68389dca0d9fd6f80533dd9dba`; each receipt's exact declaration slices and boundary ports still limit its qualification. Original validation paths in commands identify the observed environment.

| Receipt | Current receipt-bound result | Actual scope |
|---|---:|---|
| `composer-colors-geometry-final/receipt.json` | 16 passed | Production colour/geometry calculations and exact focus-state declaration using pinned Compose value types. |
| `onboarding-host/receipt.json` | 34 passed | App/voice progress, voice-plan presentation, plugin recommendation and display-name cases. Includes the eight voice-progress tests. |
| `backup-preview-host/receipt.json` | 4 passed | Archive inspection, invalid-archive rejection, available-section selection and resource bounds. |
| `intelligence-length-final/receipt.json` | 16 passed | Automatic/advanced detail resolution, explicit-request precedence, accepted-turn freezing, voice-specific policy, reset/reload and portable settings identity. |
| `intelligence-routing/receipt.json` | 99 passed | Provider-control serialization, routing policy and frozen-dispatch cases. |
| `intelligence-search/receipt.json` | 73 passed | Actual search/acquisition owners with callback engines/readers and declared boundary ports, retaining the concurrent branch's 12 added acquisition cases. |
| **Distinct host cases** | **242 passed** | Current integrated result; earlier reruns and the historical 227-case baseline are excluded from this total. |

The ledger preserves the earlier **227-case host baseline** separately. Before integration, the canonical fast gate reported **1,700 total Python tests, 10 skips and a passing suite**. The final integrated gate also passed: **1,700 total Python tests, 1,690 passed and 10 skipped**, with zero failures/errors. The committed [canonical receipt](evidence/composer-onboarding-2026-12-15/canonical-fast-integrated.json) binds this result to published implementation commit `0de0001a26f4942f06b3343d8ec8b44599e3468a` through its identical Git tree. The receipt retains the original locally validated commit and records the GitHub transport mapping. Fixture log lines mentioning instrumentation are Python test data, not evidence of live Android execution.

Two narrow compile checks pass for the current integrated source: `composer-ui-compile/receipt.json` covers unchanged helpers, and the refreshed `composer-integration-compile/receipt.json` additionally compiles the exact `ChatInputBox`, action/effort controls and advanced `ConversationResponseSettings` declarations with the helpers, diagnostics, focus-recovery and actual response-policy types. It uses official Android 37 and pinned Compose/Kotlin APIs. Resource IDs and neighbouring app/UI-service edges are declared ports; **`ChatResponsePreferences` VM wiring and the full `ChatModelDialog` are outside this compile scope**. These checks are not an Android application build or rendered UI tests. All **60 changed Kotlin files** pass the pinned linter on the integrated implementation; the canonical resource preflight also passes all **46 XML files**.

The complete `VoiceEntryScreen.kt` and `StartScreen.kt` UI files also retain passing narrow API compilation evidence with the real pinned Android/Compose/Hilt APIs and declared neighbouring service ports. Their unchanged whole-file hashes match the integrated tree. These checks do not execute navigation, storage, audio or device rendering.

## Remaining integration qualification

The ledger keeps the following separate from host results:

- **Android/Compose and device:** authored composer/toolbar/onboarding tests still need execution, including exact overlay bounds, no click-through, the full one-second transition, Stop while collapsed, draft/cursor/IME preservation, hardware keyboards, RTL, large fonts, all six chat modes, theme changes and reduced motion.
- **Restore:** Android URI access, encrypted-archive authentication, isolated Room migration, stale-preview cancellation and actual transaction/rollback tests remain unexecuted locally. The four archive-host cases do not qualify those systems.
- **Voice:** model installation, real acceleration eligibility, microphone permission states, audible samples and caption/audio synchronization remain physical-device checks.
- **Execution quality:** no live cloud, local-model or Windows Gateway request was made for this verification; provider speed, price, failover effectiveness and answer quality are not inferred from serialized policy tests.

The existing Android build guard reported unknown cgroup ancestry in this environment; it was not bypassed. Integration CI/device results must be recorded independently before describing any of these gates as passed.

## Final concurrent update

The later native benchmark commit `b80f5163f6b76edc916fad999f38aac20a7c3abd` was retained unchanged. The composer and introduction code remained identical; generated source inventories were refreshed. The [post-concurrency verification](evidence/composer-onboarding-2026-12-15/post-concurrency.json) records another passing canonical run with **1,700 total tests, 1,690 passed and 10 skipped**, and successful lint for all **60** changed Kotlin files. The focused host total remains **242**; this does not add duplicate runs or imply new device qualification.
