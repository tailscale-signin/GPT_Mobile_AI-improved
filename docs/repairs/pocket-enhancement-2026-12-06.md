# Pocket caption and repository-health enhancement — 2026-12-06

This follow-up continues the authorized full repair on PR [#2651](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/pull/2651), branch `feature/windows-native-benchmark-kit`. Its intake head is `a55cedeaccaecaee49dff6c6c5951d7543e5c845`; the observed main/base is `6435462ac6f306d63b720205a9f2aafc33de1e4d`. The earlier repair and its 26 issue actions remain recorded in [the first report](pocket-full-repair-2026-12-06.md). This report qualifies new source changes independently.

## Caption behavior

### Preserve a valid highlight when metadata is malformed

`VoiceSession` previously changed its current utterance and monotonic range cursor before validating an incoming caption callback. An invalid range could clear the current highlight and place that cursor beyond every remaining legitimate word. A foreign string for an already mapped utterance could also reuse the old source offset.

The session now validates the known source identity, queued segment index, range bounds and UTF-16 boundaries before changing caption state. An unmappable or malformed callback leaves the valid word in place. Later real cues, legitimate silence, acoustic corrections and new playback generations retain their existing behavior.

### Preserve captions through an authorized output fallback

The producer review found that streamed native speech and Android fallback can use different utterance boundaries: the plugin collects the source for Android to speak as one fallback operation. Strict source validation therefore needs a real handoff signal.

`VoiceAudio.bindCaptionSourceReset` supplies that optional producer-owned signal. `VoicePluginAudio` invokes it only at the existing authorized fallback boundary; the session resets that playback's caption mapping to its original source start. Native and Android caption observers are captured under their playback operation and route, so retired callbacks cannot change fallback or replay captions. Both fallback paths recheck ownership after the reset callback, preventing a synchronous Stop from launching speech afterward.

The fallback permission and strict-local-output rules are unchanged. In particular, native output's existing restriction on fallback after queued audio remains intact. A stronger synthetic callback sequence tests fallback after a mapped native cue; this does not authorize replaying already spoken audio or assert that the native engine emits that sequence.

### Finish short Pocket phrases with less redundant alignment

Capture-authorized complete-source requests now run before pending partial requests from the same caption attempt. Priority is applied when the worker chooses its next request; the submission queue and oldest-copy eviction order remain intact. Running native work is not preempted by this optimization, and other phrases retain their ordering.

After a nonempty final alignment is successfully published, covered pending PCM copies are removed and erased. They do not emit a misleading backlog failure. Rejection, native failure, an empty result or a speech-reserve yield retains the partial fallback path. Cancellation, replay ownership, bounded queues and speech admission continue to apply.

The controlled short-phrase fixture records:

| Measurement | Intake behavior | Enhanced behavior |
| --- | ---: | ---: |
| Aligner calls | 4 | 2 |
| Analyzed PCM frames | 180,000 | 108,000 |
| Producer PCM | Exact original | Exact original |
| Producer waits for held alignment | No | No |

This is a 40% reduction in analyzed frames in that fixture. It is not a device latency, acoustic accuracy, battery or voice-quality measurement. The implementation identity is now `pocket-playback-pcm-v13-final-coalescing`, keeping older qualification distinguishable.

## Repository-health follow-through: issue #3319

The only open issue observed during intake was [#3319](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/3319). Its report records a Repository Health task using all 32 calls, three of seven criteria verified, and one pending continuation. The original call sequence is unavailable. The current-source regressions below demonstrate affected scheduling and coverage defects; they are not an exact replay of that historical incident.

The planner now protects ready accepted health observations from a check inventory that would consume the entire remaining allowance. A cheaper complete review cohort can run first when every required read is currently admissible, its known cost fits, and both obligations cannot fit together. Schema acquisition counts toward that cost. This health behavior applies in the normal default/shadow mode as well as active proof mode; the experimental checks-only protection and cohort configuration remain unchanged.

Planning and acceptance now share the same validated PR review inventory. Positive PR numbers, complete head/base SHAs, matching page sizes and fresh matching review evidence are required. Refreshing a page invalidates its old suffix. Explicit incomplete, inconsistent, truncated or malformed refreshed pages cannot borrow completeness from old trailing pages.

The fixture uses the actual seven-requirement health preset, 3,100 exact-head checks and two observed open PRs:

| Mode | Intake criteria verified | Enhanced criteria verified | Enhanced calls |
| --- | ---: | ---: | ---: |
| Active proof | 3/7 | 6/7 | 32 |
| Default/shadow | 5/7 | 6/7 | 32 |

Both enhanced runs retain the observed failed check and 2,500 of 3,100 check rows. The final criterion remains explicitly incomplete; its checkpoint retains the exact next page and requires a new allowance. The repair does not increase the 32-call ceiling, invent a verification reserve, erase failures or convert partial coverage into success. The issue action is the implemented scheduling and pagination repair, consistent with the user's requested action-based closure convention.

## Hosted CI failures repaired

Six failed jobs on the intake head reduced to three causes, recorded in [the CI follow-up](evidence/pocket-enhancement-2026-12-06/ci-followup.json).

1. Four Android jobs encountered the same compile error in the new `GitHubWorkspaceClientTest`: `execute` returns `JsonElement`, while the test indexed it as an object. The test now explicitly selects `.jsonObject`. A fixture compiles the exact failed access region against the actual production signature; the original test fails compilation and the corrected test passes. Its fixed transport port is explicit: it is not a full Ktor/client integration run.
2. Preflight rejected a trailing blank line in 17 saved JUnit logs. Those stored copies now end with one newline. A before/after manifest binds the exact storage-only transformation. The two receipts that hash their logs retain the original raw hashes and update stored hashes; historical source identities and test results are unchanged.
3. The full-history scanner flagged the approved Kotlin build-tools API checksum in five repair receipts at two commits. Its exception is limited to the exact receipt paths, exact artifact field, approved digest and complete line under the existing generic-key rule. New enhancement receipts receive the same individually tested boundary. Changed fields, paths, values, surrounding content and neighboring credentials still scan. No rule, whole-file or generic checksum exemption was added.

The actual pinned scanner passes 472 positive/negative declaration controls. After fetching complete history, the local history scan reports zero findings across 10,393 commits. The first direct scan of the shallow checkout was unsuitable for that claim; full-history admission and credential detection were not relaxed. Final new content is also checked independently before publication.

## Verification

| Scope | Current-source result | Negative control |
| --- | --- | --- |
| Pocket capture/worker/cue scheduling | 165/165 passed | Seven expected failures among 15 cases |
| Complete selected Session/plugin/presentation classes | 123/123 passed | Historical Session: nine failures; historical plugin: four failures, each among 123 cases |
| Health planner and coverage | 23/23 passed | Historical production compiles; 11 intended failures, 12 passes |
| Exact JSON type boundary | 1/1 passed | Historical test fails at the original two compiler errors |
| Pinned scanner declaration boundaries | 472/472 passed | Changed identity/content and adjacent-credential controls remain detected |

The integrated canonical fast gate ran 1,276 tests with seven skips and no failures. Ktlint 1.3.1 passed the exact CI comparison of 1,862 Kotlin files against the PR base. The [source audit](evidence/pocket-enhancement-2026-12-06/enhancement-source-audit.json) matched 207 recorded file identities across 191 unique paths, preserving its three provenance qualifications. See [local validation](evidence/pocket-enhancement-2026-12-06/local-validation.json).

The four Kotlin host scopes total 312 passing test executions; this is not a count of unique tests across disjoint suites. Historical behavioral controls must compile before their expected assertion failures count. The JSON compile control deliberately tests the compilation failure itself.

Reproduction commands, full source/slice/port identities and limitations are in [Pocket scope](evidence/pocket-enhancement-2026-12-06/caption-scope.md), [Session/fallback scope](evidence/pocket-enhancement-2026-12-06/session-caption-scope.md), [health scope](evidence/pocket-enhancement-2026-12-06/github-status-budget-scope.md) and the adjacent receipts. The integrated source audit checks current compiled boundaries without rewriting historical parent-file provenance.

New classes and the affected complete status/session tests are registered in early Android CI. Reviewed navigation contracts and generated metadata are refreshed within the existing 512 KiB runtime map limit; concise prose preserves the existing constraints. Release scope lists exact changed paths. The canonical local fast gate, Kotlin formatting, source correspondence and final staged whitespace/content checks are recorded in the task ledger and validation receipt.

## Remaining qualification boundaries

Local Android compiler admission reports unknown cgroup headroom. No refused compilation was started, and no heap or admission requirement was lowered. Exact-head hosted Android compilation, full JVM/Android integration tests, packaging and release checks remain authoritative.

The host suites do not execute physical AudioTrack timing, real CTC inference, handset speech quality, battery behavior or native-device lifecycle. The new health fixture does not exercise a live provider, persistent task store or end-to-end GitHub account operation. Full `GitHubStatusCorrectnessTest` is selected for hosted CI; the host runs its seven relevant original methods plus the complete new planning test class.

The intake Android compiler also reported existing nonfatal warnings outside these changes; reused health-host dependency slices retain three unchanged warnings. This report does not claim that every repository compiler warning is cleared. No test log or diagnostic failure was hidden to produce a clean result. Unified Reliability v2 is not complete; current-head Android, independent main and signed-publication gates remain required.
