# Gateway first-Send integration regression

Repository: `tailscale-signin/GPT_Mobile_AI-improved`, PR #2651.
Initial task base: `c8b891c14eda2cc9c920ba43858f9ee30d5300ba`.
Final reviewed base: `ac8ffc0cecca912f351baf69662eb24fad61a204`.
Worker branch: `work/ux-gateway-startup-regression-20261215`.

## Recorded gap

The earlier Gateway change covered startup navigation and durable queue owners separately. Review requested a regression through the actual `ChatViewModel.askQuestion()` entry point proving that the first accepted Single Gateway message saves the correct room mode, profile and model, then enqueues exactly once even if observable feature settings arrive later than the durable write.

## Added coverage

`app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ChatViewModelStartupTest.kt` now contains two Robolectric methods:

- `firstSingleGatewaySendPersistsItsExactRoomAndSelectionBeforeQueueAcceptance`
- `firstSingleGatewaySendSurvivesDelayedFeatureEmissionAndRepeatedSend`

Both reuse the existing ViewModel fixture and its serialized-Main pattern for real Room callbacks. The fixture runs the real `ChatViewModel`, `AgentPersistenceDao.configureEmptyChat`, `SettingRepositoryImpl` with Preference DataStore, and `DurablePromptQueue.enqueue` with its actual Room transaction. `ChatRepository.configureEmptyChat` forwards to the same DAO used by its production implementation. Provider readiness, unrelated repository reads and physical queue dispatch remain test boundaries; these tests do not claim live inference or scheduling qualification.

The test explicitly selects the second of three profiles, while saved startup preferences name the first. It overrides the selected profile's model before Send. Assertions read the Room room/model rows, persisted settings and decoded pending prompt, checking:

- Single mode retains the explicit Gateway profile rather than falling back to saved preferences.
- The room becomes persistent `GATEWAY` with exactly that active profile, no Combined primary and the selected model override.
- The durable Gateway selection and queued payload agree on profile UID, model, normalized endpoint, provider and configuration revision.
- Before enqueue commits, the draft stays visible, first-turn acceptance is false, and no queue row exists.
- Repeated Send and profile-selection attempts during startup checking and queue saving cannot create another submission or change the accepted binding.
- After the real enqueue transaction completes, exactly one queue entry exists, the draft is cleared, and startup is accepted. No direct provider/coordinator admission substitutes for queue ownership.
- The delayed-observation case accepts while the UI feature flow still lacks the saved Gateway selection. Delivering that flow later and pressing Send with the cleared composer does not enqueue again.

The ViewModel helper gained optional queue/known-profile dependencies, a feature flow and a dependency-configuration callback. Existing tests retain their prior defaults. No production, workflow, generated reference or pinned inventory file was changed by this worker.

## Validation and limits

Changed Kotlin was formatted and checked with the repository-pinned ktlint 1.3.1 artifact; its SHA-256 was verified before use. `git diff --check` was also run. These are source/style checks, not Kotlin type checking or test execution.

An independent read-only review found no concrete Kotlin API or fixture issue in the real repository/DAO delegation, queue boundary, delayed feature delivery, shared test scheduler or cleanup ordering. That review did not compile or execute the tests.

The required isolated Android unit-compile gate returned `UNKNOWN`, with no complete cgroup headroom observation. Its fixed budget is 8960 MiB and swap is excluded. No Android compilation or Robolectric execution was attempted, and neither new test is reported as passed.

Evidence:

- `docs/repairs/evidence/ux-gateway-startup-regression-2026-12-15/ktlint-receipt.json`
- `docs/repairs/evidence/ux-gateway-startup-regression-2026-12-15/android-unit-memory-gate.json`

The c8-to-ac8 production diff was reviewed explicitly. It changes startup preference persistence to `ConversationCombinedLifecycle.saveComposerSettings`; the regression delegates to the current real settings owner and does not call any removed composer setter. Queue and repository API signatures used here were unchanged. The worker branch was advanced to ac8 while retaining only its test/evidence changes.

## Integration

After memory admission on a qualified runner, execute both methods through `:app:testDebugUnitTest`:

```text
--tests dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModelStartupTest.firstSingleGatewaySendPersistsItsExactRoomAndSelectionBeforeQueueAcceptance
--tests dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModelStartupTest.firstSingleGatewaySendSurvivesDelayedFeatureEmissionAndRepeatedSend
```

The full unit-test task discovers both methods. Both are now registered beside the existing Gateway startup method in the selected PR Android command. Its strict selector protocol includes both names, and shared references were regenerated. The nine focused protocol/gate checks and complete canonical host gate passed. Runtime qualification remains pending until CI compiles and executes the real fixture; host checks do not establish that execution.
