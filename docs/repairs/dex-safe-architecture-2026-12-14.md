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
