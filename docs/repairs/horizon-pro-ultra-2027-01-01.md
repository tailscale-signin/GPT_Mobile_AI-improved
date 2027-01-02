# Horizon for PRO and Ultra

## Scope and revision

- User selection: use Horizon for both modes and retain live preview text lines and preview summaries.
- Repository: `tailscale-signin/GPT_Mobile_AI-improved`.
- Integration target: existing draft PR #4432, `fix/gateway-sleep-aware-readiness-20261231`.
- Initial remote head: `aca3892f86aef6ce17c72caadc7a553a249a7491`.
- Initial main/base: `654d0de2e860e0597dfd079f1f850698c5a9a6bc`.
- Concurrent head integrated: `e27eb6013d7efcde18d707ad731f34d45d02e922`, including the parallel Horizon changes in `49c989709`.
- Latest integration head: `07822fc9bc804d82c97c1a3b5900bac5568f6cbd`; subsequent GitHub, Gateway, seven-mode research and Image Studio fixes retained.
- Isolated implementation branch: `work/horizon-pro-ultra`; all remote updates remain fast-forward only.
- Owners: slider/overlay presentation; reply icon and prompt presentation; existing preview projector and renderer.

## Implemented behavior

| Requirement | Production path | Regression coverage |
| --- | --- | --- |
| Selected PRO slider has a navy Horizon surface, breathing blue glow and fading outline | UltraSlider, UltraSliderTrack, ComposerIntelligenceOverlay | IntelligenceSliderTest; native selected-track frames in UltraPromptTrailTest |
| Selected Ultra slider has violet aurora clouds and fading purple outline | Same slider; existing seven stops, geometry, pointer/keyboard and RTL behavior retained | Existing six/seven-stop density coverage and seven-mode geometry checks |
| PRO retains its original logo, stays visibly blue at rest and pulses only during generation | ModeGlyph, ChatReplyPresentation | Idle negative control uses a deliberately ticking clock; generation must change rendered pixels |
| Ultra retains its original logo over a cosmos; active 8-second cycle eases into a 64-second idle cycle | HorizonCosmosMotion, ModeGlyph | Six pure phase tests; active/idle/paused native pixel coverage |
| Preview text, grounded summaries and concurrent public Ultra agent lines remain available | Existing PreviewTaskGroups and withAgentPreviews | PreviewTaskFeedViewTest covers real projector output, handoffs, reduced motion and retained summaries |
| Scrolling the logo away does not freeze visible preview lines | Independent icon and preview viewport clocks in ChatReplyPresentation | ChatReplyMotionTest uses a real scroll container and compares visible text frames |
| Accepted mode survives later slider selection and completed history | Existing promptPresentationEffort snapshot; expanded LocalReplyTint scope | Existing PromptPresentationTest plus source integration review |
| Reduced motion, hidden/background content and frame pressure gate decorative loops | PreviewClock, icon/slider visibility and reading comfort | Existing lifecycle tests plus new native pause/resume coverage |

The outline fades over 650 ms; the selected PRO slider breathes over 3.2 seconds and Ultra aurora drifts over 12 seconds. Ultra idle drawing is limited to one update per 80 ms. Its phase integrator owns the slowdown; the shared clock retains real elapsed time, avoiding compounded slowdowns. Prompt backgrounds retain opaque text over restrained navy or violet Horizon light. The unfocused composer continues using its theme outline.

## Concurrent-work reconciliation

Retained the parallel worker's star placement for all enabled stops, composer chip foreground/visibility gates, six/seven-stop density coverage, and native selected-track/delivered-icon tests. Combined these with one Horizon renderer, the smooth cosmos phase integrator and independent preview visibility clocks. The existing Image Studio and emulator-readiness commits are retained unchanged.

## Observed validation

- **Passed:** six host Kotlin/JUnit tests compiled against the exact production HorizonCosmosMotion source, including active/idle cycle lengths, eased slowdown, frame-cadence independence, pause/resume and backward-time protection.
- **Passed:** ktlint 1.3.1 checked all 20 changed Kotlin files; final whitespace checks passed.
- **Passed on the pre-integration source tree `e633d55b3583988ca9449e45dff98250f119027b`:** canonical `PYTHONPATH=/tmp/horizon-python-deps bash scripts/validate-local.sh fast`: 1860 Python tests, 10 skipped; metadata/ownership/CI policy, secret scanning, Android regex and resource checks passed. The initial exact-selector contract mismatch was corrected. The locally missing `requests` package was supplied from existing system packages through the isolated path; repository dependency versions and gates remain unchanged.
- **Blocked before compilation:** local online and offline focused Android attempts could not resolve pinned `org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.20`. Dependency versions and checksums were not changed. Compose/native tests are not reported as executed.
- Added HorizonCosmosMotionTest, ChatReplyMotionTest, IntelligenceSliderTest, PreviewTaskFeedViewTest and PromptPresentationTest to the existing early PR Android acceptance selection, alongside existing UltraPromptTrailTest and PreviewTaskMotionTest coverage.
- Regenerated architecture/reference/app-audit metadata. Related feature prose was shortened without dropping existing owner/test bindings or increasing the 512 KiB runtime manifest limit.

Host-only tests and source review do not qualify installed-device appearance, frame time, battery behavior, Android compilation, merge or release. Required PR CI remains the Android gate.

Final integration note: the newer Image Studio commits changed no Horizon production or test source. Regenerated metadata is reconciled with that head. The published-commit results are recorded below.

## Published qualification

- Implementation commit: `a63ead42e7fc0589b6b0f8c0ec2461981b23032a`; uploaded tree `5a4c32379f1f9196f77b401673f5dcdd49f77efd` matched the local source exactly. All 26 uploaded blobs were individually verified before the fast-forward branch update.
- The complete canonical host lane was rerun on that exact published commit and exited 0: **1860 tests, 10 skipped**, with the Python suite completing in 183.295 seconds. CI policy, generated references, app audit inventory, secret scanning, Android regex and resource preflight also passed. ktlint checked all 20 changed Kotlin files and exited 0 on the published commit.
- Retained shared-branch follow-up `ad39bb6d08bc6883a1e3e15531b013c897c04632`: explicit cached draw origin for the Ultra sky, refreshed audit metadata, and Horizon source/test inclusion in release scope. Reviewed that delta and reran ktlint on all 20 Horizon Kotlin files, CI policy, app-audit and feature-reference checks, and whitespace validation; all exited 0. This follow-up is not represented as a new full host-suite run.
- The pure phase source and its six passing Kotlin/JUnit tests remain unchanged. Existing preview rendering and public summary paths remain in use, including the independent viewport clock regression and concurrent agent-line coverage.
- Delivery: integrated into existing draft PR #4432. Android/Compose execution is still unverified locally because the pinned Kotlin Gradle plugin could not resolve. This record claims no Android acceptance, merge, release or installed-device qualification; those require current PR results.

## Native visual qualification follow-through

- Continuation starts from `c638853b9970694c2d06cf54a63283f88da27561`, retaining the shared preview repair in `59a2c5ac89bb433de1d06292383b5124b305efc1`. Older Android run `53128470378` at `6d96387a8ae6205063cd59ad88da1485a0334455` finished its emulator jobs but failed both final verifiers: raw instrumentation included stale six-position expectations and an incoming preview summary clipped on its first frame. The shared repair updates seven-position assertions and removes the preview container's size animation when an opening or summary arrives. Preview projection, independent row clocks, public summaries and concurrent agent rows remain intact.
- Integrated later shared work through `53f109ea34cff23e5be6ec025a827c6d9ff95b6b`, including revision-bound GitHub reviews/evidence, OpenRouter response-limit handling, exact CI continuation fixtures and legacy-backup restore repairs. Rebase preserved those updates; generated audit files were rebuilt for the combined source rather than taking either side's stale inventory.
- Added `HorizonVisualInstrumentedTest` to qualify the production logo, seven-position slider and reply presentation together in the default dark theme. Its three methods cover steady idle/generating/completed PRO, active-to-idle Ultra, and a real lifecycle owner's STARTED/CREATED/STARTED pause and resume. This is a native component fixture, not a whole-screen or physical-device performance claim.
- The interface shard runs the class with system motion enabled. Final verification requires each exact test receipt and all eleven PNG files from `files/ui-review/horizon/`, retained as `horizon-visual.tar`: four PRO frames, four active/completed Ultra frames and three Ultra lifecycle frames. Missing/invalid captures, skipped methods, incomplete packets and collection failures fail acceptance.
- Host checks exercise the real shell failure paths and extracted final verifier. Existing feature receipts and release gates remain required. The new Android file is explicitly mapped in release scope and the architecture index; related chat-rendering prose is compacted without removing existing source/test bindings or raising the 512 KiB manifest bound.
- Regenerated the reviewed feature inventory, source audit and reference bindings. The generated feature map is 524,259 bytes, within the unchanged 524,288-byte reader limit; related chat/preview navigation prose is shorter and all prior bindings remain.
- Passed locally: all 79 tests in `scripts.tests.test_native_memory_smoke` and `scripts.tests.test_prepare_emulator_ui`, including omitted/skipped Horizon receipts, missing/invalid/symlink captures, fatal collection errors and retained diagnostics. These are host gate checks, not executed Android instrumentation. The new Kotlin fixture passed ktlint 1.3.1; shell syntax and whitespace checks passed.
- The full canonical host lane on source candidate `0cc1e60e0a6e8026ac8a551254d61e56cd0d0455` passed metadata/ownership/reference/audit/secret checks, then its Python test process was terminated with exit 137 before a suite result. No assertion failure was recorded before termination. This attempt is not a full host pass; the retained log is `horizon-native-fast-validation.log` in the task workspace. All three Kotlin files changed by this continuation passed ktlint.
- Local Android execution remains blocked by the existing pinned Gradle dependency resolution failure. The new native assertions and screenshots require execution by the API 34 and API 36 acceptance jobs before they can be reported as passed.
