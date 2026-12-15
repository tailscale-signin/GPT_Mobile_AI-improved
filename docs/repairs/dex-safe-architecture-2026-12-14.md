# DEX method headroom and APK build repair

## Failure and scope

PR #2651, `feature/windows-native-benchmark-kit`, was inspected at
`ce9c5ffb868d2e48cd9b7515d3d74db983a9defa`, with main at
`6435462ac6f306d63b720205a9f2aafc33de1e4d`.

The completed APK and UI Review jobs for `0cacda900c` rejected
`ChatScreenContent` at 16,962 DEX code units before native compilation.
The repository's unchanged exclusive maximum is 16,383 code units. This is
the repository's ART compilation headroom gate, not the DEX file-format limit.

| Prior measured method | DEX code units | Repair boundary |
| --- | ---: | --- |
| `ChatScreenContent` | 16,962 | Shared screen observations, lifecycle/review/pending dialogs |
| `VoiceChatSessionScreen` | 15,965 | Session effects and preference/translation effects |
| `AgentToolResolver.resolve` | 15,860 | MCP group acquisition and authorized catalog assembly |
| LiteRT `streamPlannedRound` coroutine | 15,576 | Media input, native capacity/evidence, planned tool registration |
| `ChatRepositoryImpl.delegateToProfile` | 15,510 | Delegated authority, tool, prompt and provider preparation |
| `CombinedSynthesisPlanner.freezeAndPersist` | 14,226 | Authorized evidence freezing and immutable snapshot serialization |
| Primary `openPrimarySession` | 14,204 | Private/local/remote provider routing and metadata binding |
| `prepareGitHubTaskEvidence` | 12,732 | Pure catalog identity and definition projections |

Sources: [APK job](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/49457877487/job/152247350888)
and [UI Review job](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/49457877445/job/152247349749).
These are measurements of the earlier failed candidate, not post-refactor sizes.

Concurrent chat extractions in `5d9db3a160`, `572d6d65d2` and `dbccf12200`
are retained. The latter extraction left inline approval/input cards referring
to state collected only inside the pending-dialog helper. The screen and dialog
now share the same lifecycle-scoped state, preserving the approval callback.

## Behavioral constraints

Extraction preserves the original operations and ordering. Delegated requests
retain parent authorization, current profile authority, accepted objectives,
tool exclusions, budgets, accounting, and one-attempt restrictions. Primary
sessions retain local-only memory checks, private routing, source translation,
Gateway job ownership, failure receipts and invocation accounting.

Combined evidence remains partitioned by the accepted turn and the primary
contributor's transfer authority. Snapshot fields, writer election, cancellation
checks, persistence ownership and local-only fallback behavior are unchanged.
The caller continues to hold the chat gate through the handoff.

LiteRT retains its outer streaming coroutine, native lease, physical dispatch
checks, callback limits, cancellation and recovery. UI state/effect extraction
preserves lifecycle owners, saved/transient state, effect keys and live state
reads by suspended callbacks.

## Build protections

The pre-native merged-project DEX check remains in APK, UI Review and canonical
PR validation. Packaged and optimized audits remain separate required gates.
All extracted planner and provider stages remain inside scanner scope.

Headroom reporting distinguishes the below-12,000 target, refactoring advice at
12,000, critical advice at 14,000 and rejection at 16,383. Advisory tiers do not
weaken the rejection threshold. Baseline comparison must identify the exact
qualified source; absence of a baseline must remain explicit.

## Integration repairs

### Measured build result

[APK run 49466090202](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/49466090202/job/152277598120)
passed compilation, native builds, packaging and packaged method audits for
`c1a89ae45431fb1caeadc8a8ce4749e6aa5f5063` (CI merge checkout
`815e8b1cdd83c405d0be843ed31e43cef935f1de`). The audit artifact SHA-256 is
`82752954f4668530188dcfa3c27dc001c3681d8c397dbccab5cf1fb221ca62e4`.

| Entry point | Earlier failed build | Refactored build |
| --- | ---: | ---: |
| Chat screen content | 16,962 | 13,333 |
| Voice session screen | 15,965 | 13,970 |
| Tool resolution | 15,860 | 12,074 |
| LiteRT planned streaming round | 15,576 | 8,524 |
| Profile delegation | 15,510 | 8,632 |
| Combined evidence freezing/persistence | 14,226 | 8,470 |
| Primary session opening | 14,204 | 12,058 |
| GitHub task evidence preparation | 12,732 | 12,346 |

Values are 16-bit DEX code units. The intermediate audit measured 32,766 scoped
methods: 32,753 below the target, 13 advisory, zero critical and zero oversized.
The narrower packaged audit measured 28,576 methods in each ARM64, x86-64 and
universal APK; each passed with two advisory methods and no critical or oversized
methods. The earlier failed measurements are a descriptive comparison, not a
qualified baseline supplied to the new baseline-comparison gate. Later branch
revisions still require their own CI; these are static size measurements rather
than device-performance results.

The follow-up review on `445d2f18ac` found four more references left outside
their declaration scope by the earlier dialog extraction: reasoning recovery,
delegation recovery, free-tool consent and the profile billing callback. These
now remain available to both inline controls and dialogs. The Combined profile
dock and its dialog share the same lifecycle observation. A removed-declaration
audit found no remaining root-scope references to the moved declarations; this
source audit does not replace hosted compilation.

A later concurrent benchmark change, `8253d7acb7`, strengthened native-context
qualification and advanced its evidence policy to version 5. Its retained
version assertion is synchronized with that policy; all 128 benchmark
qualification tests pass, including the new driver/backend context regression.
The production qualifier and acceptance gates remain unchanged by this repair.

### Credential-history false positives

The [repository-contract job](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/49466090129/job/152281719178)
completed its credential scan with 84 findings across 42 complete source lines.
Each finding was traced to approved dependency checksums, an independently
verified Git source-object identity, compiled-class metadata bound to its
immutable original receipt and hashing producer, or a list of public JAR names.
The class bytes were not reproduced; that evidence establishes the metadata's
role, rather than a new binary qualification.

The generic-key rule now has 42 exact-path and complete-line exceptions. Default
rules and history options remain enabled. Changed fields, values or paths and
adjacent credential text remain subject to detection. Pinned Gitleaks 8.30.1
passed all 4,415 scanner controls, including 420 new cases and both retained
unproven negative controls. All 21 direct provenance/configuration tests passed,
and the changed-source snapshot had zero findings. The history-integrity fixture
passed its intact, missing-blob and restored-blob cases; missing history still
stops before the scanner. The full local scan was interrupted while hydrating
historical blobs in the partial clone. Its hosted, final-commit history scan
remains a required qualification; no full local history pass is claimed.

### Hosted composer and glass regressions

The same compiled candidate subsequently reached real instrumentation on
[Android 14](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/49466090135/job/152274960673)
and [Android 16](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/49466090135/job/152274960947).
Both exposed the same four glass-test failures. The composer applied a second
0.42-alpha surface over the glass effect's 0.85-alpha tint, reducing ideal
backdrop transmission from 0.15 to 0.087; observed transmission was about 0.0845.
Its no-blur fallback was fully opaque. The glass effect now owns the active
tint, and the fallback applies the same requested 0.85 opacity. Existing pixel,
restoration, blur-detail and pressure-recovery assertions remain unchanged.

The slider test also tapped the right edge of Material3's expanded accessibility
bounds, which extends beyond its physical touch track. It now starts a real
drag inside the slider and moves to the Pro endpoint. The editor tap waits for
observed window focus and uses physical touch; the Android 14 panel-opening
timeout's relationship to early focus/IME delivery remains an inference until
the device rerun. Production slider logic is unchanged. Assertions still require
the exact Pro/Instant callback sequence, retained editor focus, no message send,
and byte-for-byte preservation of the Unicode draft. These repairs require
fresh hosted instrumentation; source review and formatting do not establish
rendered-pixel or touch-input qualification.

The [next Android 14 replay](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/49475583341/job/152307414121)
passed all five conversation-glass cases. Two composer cases still timed out
while waiting for the editing panel, before the slider gesture. The device log
recorded the keyboard as shown before both timeouts. The same revision's
[Android 16 job](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/49475583341/job/152307414468)
passed all 169 terminal test cases, including the nine composer and five glass
tests, establishing the physical slider repair on that Android version.
Production `MainActivity`
enables edge-to-edge layout and `SOFT_INPUT_ADJUST_RESIZE`, whereas the bare
Compose test activity did neither. The composer fixture now applies the same
window configuration before installing content. Its existing five-second waits
and all visibility, focus, gesture, callback and draft assertions remain intact.
Timeout diagnostics report the observed window/editor focus, editing-group focus,
IME visibility and foreground state. The updated fixture still requires a fresh
device replay; the window mismatch is established by source and device evidence,
but that evidence alone does not qualify the correction.

The staged release inventory also omitted 118 exact paths already present in the
inspected branch: the accepted OpenRouter host-routing/search-failure changes,
their tests and qualification scripts, and retained repair evidence. Those exact
paths are reconciled without directory wildcards, changing the declared release
limits, or claiming they passed current-head verification.

## Qualification and delivery

The pre-submission checkpoint records the validation and pending delivery gates.
The canonical host gate passed 1,691 tests with 10 skips. Its 56 focused DEX and
127 benchmark-qualification cases overlap that count. Two separately compiled
chat-interaction regressions also passed. Pinned Kotlin formatting and staged
release scope checks passed. Local source comparison,
formatting and host checks do not establish Android runtime qualification or
compiled method sizes. The unchanged local production-compiler memory gate
reported unknown complete cgroup headroom and refused compilation. It was not
bypassed.

The candidate must pass actual hosted Kotlin compilation, relevant existing unit
and device regressions, intermediate and packaged DEX checks, canonical required
verification and CodeQL before merging. A concurrent branch advance requires
reconciliation and fresh qualification. Merge must name the expected PR head.
