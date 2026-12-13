# Adaptive chat startup

The launcher opens the normal chat destination with `startup=true`. A new
conversation starts in Single, with the last-used AI profile (updated on selection and accepted single-profile turns).
History, notifications, shares and a restored activity retain their own
destination. The chat list remains the navigation graph anchor and is available
through the startup menu. The tablet/foldable conversation rail follows the allocated
room ID as soon as the startup draft is persisted.

## One composer and one conversation owner

`ChatScreen` keeps the existing `ChatInputBox`, `TextFieldState`, attachment
drafts, voice controls and Instant–PRO settings mounted. The startup content is
an overlay in the space above that composer. Choosing modes or profiles changes
the empty conversation through `ChatViewModel`; it never transfers a prompt to
the older text-only new-chat form.

`StartupChatSelectionPolicy` restores Single for a fresh destination, preserves
explicit selection after recreation and keeps an unavailable remembered profile
visible. It does not silently replace a deleted or disabled provider. Multi and
Combined require at least two explicit participants. Research uses its existing
profile, tool, provider and consent checks. Mode availability comes from the
existing `availableNewChatTypes` registry.

The startup controller persists profile choices immediately. Draft text and
ready attachments use the existing encrypted Room storage once edited, with a
saved conversation ID for recreation. `configureEmptyChat` changes only an
empty draft, in a transaction that rejects any accepted message and preserves
the database's current privacy and draft fields. Startup configuration and
admission use the same configuration lock.

GitHub selection opens `ChatStartupGitHubSheet` over the current composer. The
sheet reuses explicit account selection, GitHub App installations, repository
and branch pagination. Cached repository metadata does not enable confirmation:
the current workspace must be ready and its account and observed commit must
match. The selected context is saved against the same conversation. Selection
does not approve tool actions or start inference. After acceptance, the header
shows the repository and branch; Workspace opens the existing repository tools
through the saved conversation, after checkpointing the current draft.

## Rendering and motion

`ChatStartupContent` uses the existing themed conversation icons and Material
colors. It renders a welcome emblem, a profile dropdown and centered mode cards.
Soft radial gradients blend into the selected application background. It has no
continuous idle animation. The actual available pane determines the grid's
three, two or one columns; the compact layout and scrolling keep controls
reachable with the keyboard, enlarged text, landscape, split windows and folds.

The exit starts only when the existing persistence boundary accepts the first
turn. A tap on Send, optimistic transcript row or failed validation cannot start
it. Acceptance is latched, so history paging and restoration cannot replay the
welcome screen. Generation does not await animation.

The normal transition is 420 ms. The central controls fade and the profile
travels between measured dropdown and toolbar bounds. Its source rectangle is
frozen on acceptance. Placement uses physical top-left coordinates for RTL;
empty or clipped bounds fall back to a toolbar fade. Only one profile rendering
is visible during the transfer. The destination is not interactive until it is
visible. The existing Multi/Combined dock reveals upward within reserved bounds,
and the Research chip also reserves its footprint. The composer remains mounted
and anchored. Animation reads are kept in the chrome, overlay and graphics
layers rather than driving transcript recomposition on every frame.

System motion scale and the app's animation preference control motion. Reduced
motion completes immediately. Hidden controls have no active click handlers or
accessibility traversal. Mode cards expose selected radio semantics, profile
rows expose selected state, notices are polite live regions, and interactive
targets have at least 48 dp height. Startup does not request keyboard focus.

## Requirement map

The table records implementation locations, not a claim that device acceptance
or performance measurements have already passed. `ChatStartupContent` below
means its file in `presentation/ui/chat`; all paths are relative to the project.

| ID | Requirement | Implementation |
| --- | --- | --- |
| UI-01 | Open directly into new chat | `MainActivity`, `StartupChatNavigation`, `Route.STARTUP_CHAT` |
| UI-02 | Remove the intermediate landing flow | Home New Chat and setup/restore completion enter `STARTUP_CHAT` |
| UI-03 | Reusable startup layout | `ChatStartupContent`, `ChatStartupExperience` |
| UI-04 | Centered welcome heading | `ChatStartupContent` |
| UI-05 | Subtle animated emblem | One-shot themed emblem entrance |
| UI-06 | Soft layered gradients | `ChatStartupBackdrop` |
| UI-07 | Translucent mode cards | Theme surface/outline/accent treatment in `StartupModeCard` |
| UI-08 | Existing theme icons | `ThemeIcon`, `ThemedAppIcon`, `conversationTypeIcon` |
| UI-09 | Existing theme colors | Material color scheme and `startupModeAccent` |
| UI-10 | Registered mode availability | `availableNewChatTypes` drives the displayed mode list |
| UI-11 | Single selected by default | `StartupChatSelectionPolicy.restore` |
| UI-12 | Selected border and glow | Selected card semantics, accent, border and check indicator |
| UI-13 | Selection haptics | Existing Compose haptic feedback on mode change |
| UI-14 | Animated selection | Press spring and accent color transition |
| UI-15 | Profile dropdown | `StartupProfileDropdown` |
| UI-16 | Persist last profile | Startup selection uses `SettingRepository.mutateFeatureSettings` |
| UI-17 | Restore last profile | Exact remembered UID; explicit recreation state wins |
| UI-18 | Provider/model information | Profile row subtitle and local/cloud icon |
| UI-19 | Unavailable profile recovery | Visible missing selection and profile-management action |
| UI-20 | Mode/profile compatibility | Count, plugin, current profile and provider/research checks |
| UI-21 | Preserve standard composer | Same `ChatInputBox` and `ChatViewModel` instance |
| UI-22 | Preserve Instant–PRO | Existing `IntelligenceEffortControls` and persisted conversation policy |
| UI-23 | Preserve attachments/voice | Existing attachment drafts and voice callbacks |
| UI-24 | Preserve draft across modes | State changes do not replace the text field or attachment list |
| UI-25 | Welcome fades after acceptance | `startupFirstTurnAccepted`, `ChatStartupOverlay` |
| UI-26 | Unselected cards fade | Same accepted-turn overlay exit |
| UI-27 | Profile moves to toolbar | `ChatStartupProfileFlight`, frozen measured source and destination |
| UI-28 | Multi controls reveal upward | Existing `ChatProfileDock` in `ChatStartupControlReveal` |
| UI-29 | Combined controls reveal upward | Same dock and actual Combined response controls |
| UI-30 | GitHub controls appear | Repository/branch header and existing Workspace action |
| UI-31 | Research controls appear | Existing Research chip, options and result/source panels |
| UI-32 | Shared profile transition | One visible profile owner across selector/flight/header |
| UI-33 | Inference independent of animation | Existing durable dispatch callback never awaits motion |
| UI-34 | Prevent duplicate submissions | Existing send-preparation guard plus startup admission lock |
| UI-35 | Failed validation retains startup | Only accepted durable turns set the exit latch |
| UI-36 | New Chat restores startup | Direct startup action and active-chat overflow action |
| UI-37 | History bypasses startup | Existing chat routes default `startup=false` |
| UI-38 | Background return preserves state | One-use launcher predicate and existing saved navigation |
| UI-39 | Portrait support | Bounded responsive grid |
| UI-40 | Landscape support | Compact short-height layout and scroll |
| UI-41 | Tablets and foldables | Existing measured `ConversationViewport`; maximum content width |
| UI-42 | Keyboard awareness | Consumed parent IME space; available-height compaction |
| UI-43 | Dark/light support | Existing Material theme tokens |
| UI-44 | AMOLED/custom themes | Existing selected background and palette; no fixed theme override |
| UI-45 | Reduced motion | `startupMotionEnabled` and immediate exit policy |
| UI-46 | Screen reader support | Heading, radio/selection semantics, notices and hidden-control removal |
| UI-47 | Minimum touch targets | 48 dp interactive targets; oversized-text scrolling test |
| UI-48 | Bounded recomposition | Static idle background; motion state read in isolated chrome/layers |
| UI-49 | Animation performance tests | Rendering fixture and `StartupChatPerformanceBenchmark` with `FrameTimingMetric` |
| UI-50 | Startup/conversation regressions | Selection, navigation, workspace, ViewModel, Room and Compose tests |

## Verification and remaining device qualification

Portable tests exercise selection, navigation and the exact GitHub workspace
selection policy. The ViewModel/Room regression tests cover controller and
transaction behavior. Compose instrumentation covers selection, missing profiles,
disabled controls, narrow RTL/large-text layouts, clipped flight bounds, physical
RTL positioning and reduced motion. These Android suites must run on the actual
integrated branch; portable policy tests do not qualify Compose or Room.

The benchmark-only `startup-chat` screen invokes the real startup components and
standard composer. Its accepted-turn event is synthetic so that frame timings
can be measured without a provider or network. It measures rendering only; it
does not qualify persistence, inference latency, visual quality on a specific
handset or live GitHub access.

PR Validation's unfiltered `:app:testDebugUnitTest --rerun` step includes the
startup ViewModel, Room, selection, navigation, workspace and exit-work tests.
The automatic API 34/API 36 acceptance runner invokes both startup Compose
classes and requires successful instrumentation packets for all six test cases.
Missing or skipped packets fail acceptance, as does either class's process exit.
The two draft autosave fixtures explicitly publish Compose snapshot changes
before advancing coroutine time, so simulated typing reaches `snapshotFlow`
without requiring a running composition.

The manual `device-validation.yml` workflow selects the startup frame benchmark
alongside the existing app benchmarks and ART Baseline Profile generator. It
requires the startup benchmark's successful result packet. Dispatching on a
runner labeled `self-hosted, android-device` with `performance_baseline` blank
collects the expanded workload and uploads `performance-candidate.json` in the
`physical-device-evidence` artifact, with status `NOT_QUALIFIED`. Review the
candidate, store an approved comparison baseline under
`docs/implementation/performance-baselines/`, and dispatch again with that path
on the same device, build type, animation settings and workload revision.
Existing baselines for another workload do not qualify these measurements.
ART Baseline Profiles and reviewed performance comparison baselines are separate.

The local fixed Android compiler memory gate remains in force. No build pass,
APK, emulator result, 60/120 Hz smoothness or physical-device result is implied
by these implementation and measurement hooks. See the dated task checkpoint
for actual commands, counts and pending checks.
