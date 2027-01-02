# Unreleased

## 0.9.66.22 (156)

- Ask for an interactive preview to try a design offline. In expanded view, check a narrow layout, switch colour schemes or compare edits with the original. Scripts stay off unless you enable them. Native previews can show tools conditionally and adjust a reading sample as you move the sliders.
- Avoid repeating an oversized provider request after a size rejection, even when no maximum was reported.

- Ask for photos in your own words. The AI can now find photos while it writes, using the conversation for the subject, so "Could you show me photos?" after a question about Paris shows Paris. It also offers them for visual questions, such as what an animal looks like.
- Read photos beside the text they belong to. One set follows the opening paragraph, and several sets each follow their own section. Tap a photo for the full title, zoom and source link.
- Reopen recent answers with their photos already loaded. Photos stay on your phone for 24 hours, then the message keeps only their address and loads them when you open it. A favourite answer keeps its photos until you remove the star or delete the chat. They stay in private app storage and never appear in your photo gallery. Photos found by a Gateway follow the same 24 hours, but don't load again later, because the phone never contacts image sites for those chats.
- Keep a photo request open across replies. "Display it in the app" or "I can't see any" now opens the photo search for the same subject, and picture links in a draft are replaced by real photos.
- Give search and photo tools up to 1.5 seconds to load before an answer starts, or 5 seconds after a photo request. A slow phone no longer starts the answer without them.
- Leave photo results about something else out of a gallery and ask the next image source. Show a picture link as a tappable link instead of an empty space.
- Skip Pro's plan and check for a plain photo request or a one-line reply. Withdraw the page reader once the page limit is reached.
- Photo search still follows Web access, Free photo search and each message's web options. Search engines receive only short public subjects, and the AI receives the subjects and counts, never page titles, links or images.
- Show finished corrections. A better answer now replaces the draft even when an older citation mismatch remains, and one bad edit no longer discards the others.
- Run more different searches at Extra High, Pro and Ultra: 3, 6 and 8 after the first one, on separate topics and with crowded publishers left out.
- Keep reading other sites when one or two do not resolve, and choose the publisher that was read least next.
- Show Pro's draft while its check runs. Ultra adds an analyst that reports what the sources show so far, using only figures found in them.
- Name a search engine that needs a working API key once per app session.
- Accept a short question back when you ask for a dashboard or prototype. It no longer costs a second request and ends as an error.
- Find Ultra mode by name in Advanced settings while it is off, and keep its switch on screen when you turn it off there.
- Keep working when memory is tight. A small GitHub read now needs only its own size plus a 16 MB reserve, so it no longer waits for 32 MB and restarts the run.
- Search large repositories for app code first. The app asks GitHub which files mention the text, then checks those files in the selected revision, and reads up to 24 files per step instead of 4. It stops paging by itself when a search cannot finish.
- Name CI jobs that were cancelled, timed out or never got a machine, not only the one that failed afterwards.
- Keep checked findings when the answer check returns wrong claim numbers or one unusable record twice.
- Review the changed lines of large files. A comparison of big files with small edits no longer falls back to the first lines of each file.
- Fit several times more CI log text on each page, without losing line numbers.
- Report a used-up page allowance as a limit instead of a tool failure, skip build outputs when reading files named in CI logs, and include Android's own process exit reasons in diagnostics.
- Keep reading changed files in a branch review while time remains. An interim summary no longer ends the review with most changed lines unread.
- Show the model up to 32 KB of a GitHub result at first sight in PRO and Ultra when its context window is large enough, instead of 8 KB.
- Check and show a finished GitHub answer. Two complete CI diagnoses had been discarded because the app took the first one for a plan.
- Include forks when the app asks GitHub which files mention a text, and read files named after the text before README and build files.
- Put the text of a GitHub issue before its metadata and leave out fields that only address the API.
- Use the latest PR branch that the app has resolved instead of asking which branch to use.
- Show a pending GitHub question with its options in the reply. A typed number, option or PR number answers it, and Continue uses the recommended option.
- Merge identical recommendations, name listed pull requests by number and keep list levels in quoted drafts.

# 0.9.66.21 — 2026-12-26

- Create and edit images in chat with Image Studio. Choose the destination before sending a prompt or an image. Image-only conversations keep their own history.
- Browse 26 new optional integrations in the plugin marketplace. Amazon and Smartwatch Health Connect start off and require permission.
- Enable Virtual Assist in Voice Chat for greetings and spoken reminders. Turn on recurring topics in Memory to rank interests based on repeated questions.
- Restore lighter backups, browse saved answers by folder, and open Ultra settings on a dedicated screen. The welcome tour and chat controls have been updated.
- Keep drafts and queued messages when a chat's selected model or Gateway connection changes. Restore the original connection to resume.
- Resume eligible GitHub reads, recover missing workflow pages and distinguish an incomplete check from a missing result. Saved settings no longer erase recognized evidence.
- Keep citations when space is limited, skip sources in cooldown and recover interrupted page reads. The app checks tool compatibility before offering a connection.
- Prevent a Combined answer from crashing the reader when the display requests an invalid page size.
- Coordinate Android build 155, Windows Gateway 18.1.8 and the six independent 1.0.1 plugins. The stable Android build remains the Latest release.

# 0.9.66.17 — 2026-11-25

- Page the visible transcript independently of accepted model history. Open older message links within a bounded window.
- Trace GitHub evidence through provider dispatch, rank authorized reads by measured yield, replay real tasks on a pinned revision, and use compiled caller/test paths when the matching artifact is available.
- Measure cross-chat map reuse, flag changed Android behavior without linked regression evidence, and require verified destinations for private chats when selected.
- Keep recognition and synthesis language preferences independent, retain per-device speech receipts, and support the latest Kokoro accelerator packs.
- Coordinate Android build 151 with Windows Gateway 18.1.4.

# 0.9.66.15 — 2026-11-23 (integration candidate)

- Learn streaming speech refill reserves from audio delivery while a phrase is still being generated, retaining slow delivery history and excluding time blocked by the existing bounded queue; preserve captions, pause settings and prompt cancellation.
- Avoid the pinned emulator action's premature MENU unlock before acceptance readiness, using verified upstream source/runtime bytes while retaining the API34/API36 matrix, resource/time limits and all launcher/ANR health checks.
- Add verified LiteRT Kokoro, Phonon and Pocket voice packs with real incremental PCM playback, explicit native cancellation, bounded text/cache planning and estimated caption provenance.
- Apply Natural, Short and Minimal pause settings consistently to streaming speech across callback and phrase boundaries; keep captions aligned to retained audio and clear a completed word during a refill pause without starting an unplayed word or advancing through lost audio focus.
- Prepare local speech earlier, calibrate the selected native voice/rate across one through four threads, adapt pending phrase size to available audio, and prevent stale voice/rate previews and warmup generations.
- Add compatible binary Gateway speech transport and bounded native profile parsing; enforce TTS JNI retention and keep unverified processor requests separate from observed execution.
- Bind each Gateway PCM response to its exact admitted request, preserve replacement streams during stale cleanup, and retire cancelled or stalled sends within one fixed timeout-plus-audio-duration budget while preserving synthesis limits and exact binary framing.

- Combine the retained continuation, source-evidence and runtime-reporting repairs with the repository-recovery and speech-playback work from the preceding candidate.
- Preserve completed baseline decisions and required review questions while filtering unsupported answer-derived runtime claims; retain source-review, authorization and finite-budget controls.
- Run release compatibility and lint with a fixed 4 GiB heap/1 GiB metaspace, observed 7,168 MiB admission, dedicated diagnostics and the combined 65-minute/3,840-second limits.
- Recover once from the exact pinned CMake SDK non-ZIP preparation failure within the original build deadline, preserving verification and deterministic failures.
- Plan coordinated Android 0.9.66.15/code 149 and Gateway 18.1.3 publication after actual-main/privacy integration, final-source qualification and published-asset verification.

- Repair multi-name catalog lookup aliases without acquiring extra tools; retain precise verification-reserve stop reasons and the observed remaining allowance in approved reports.
- Preserve bounded catalog search queries and offer explicit scalar-name discovery corrections while keeping exact advertised-tool checks and caller choices intact.
- Improve contextual privacy masking and streamed local restoration; add content-free final-request evidence, redacted diagnostic exports with a separate forensic choice, accurate private-memory readiness and an offline fictional privacy/intent/timing check.
- Add an explicit paired provider comparison using four fixed fictional tasks, separate unscored warmups, counterbalanced privacy-off/on requests and the real private dispatch/restoration path. Keep detector misses, public-phrase preservation, exact task criteria, observed usage and grouped p50/p95 timings separate; retain incomplete evidence and exclude unverified or mismatched configurations from timing summaries.
- Cancel the fictional provider comparison when its screen lifecycle stops or its composition is disposed; retain recorded and partial results, wait for provider cleanup, and require an explicit new Run after resuming.
- Redact retained request and cited-source text in default exports, and recheck inherited authority before each restored fallback stream event.
- Close source-filename, terminal-detail and continuation-line privacy gaps in default exports, and preserve explicit colon forms for complete address separators.
- Recheck privacy and inherited request authority at the receiving side of the private stream handoff, stopping revoked pending events without changing producer completion evidence or replaying output.
- Retain the observed provider-completion fact in final accounting when receiving authority suppresses a private completion event, while keeping delivery partial, transport incomplete and replay disabled.

- Add explicit revision recovery and truthful normalization receipts, prioritize pinned source/test context, continue bounded review waves, and deliver admitted saved pages before further automatic reads.
- Preserve complete native saved pages requested by ordinary provider calls, account for app-added instructions within the unchanged replay ceiling and reserve, and retain exact delivery proof and matching-context admission.
- Clarify fixture-specific approval with an existing-repository read-only mode. Retain precise TLS phase/cause, memory-trim and startup evidence and bounded capture-local redaction reuse.
- Require CPU-reference audio consistency for speech ranking, fix exact-shape cache accounting and memory admission, and expose retained sample coverage and unmeasured voice evidence.

# 0.9.66.14 — 2026-11-23 (earlier branch candidate)

- Retain all benchmark, GitHub integration, context, speech, privacy and recovery changes from the prior 0.9.66.13 candidate.
- GitHub chat now follows a matching instruction file to its pinned source, continues independent work when a cached search cannot be refreshed, and reports the recorded tool allowance and available tools. Acceptance headings no longer count as tasks.
- Give release lint the fixed 4 GiB heap/1 GiB metaspace profile already used by debug lint, require current-memory admission including a 2 GiB native reserve, and retain dedicated process/GC diagnostics. Preserve every release check and the 45-minute outer gate.
- Request coordinated publication of Android 0.9.66.14 (version code 148) and Gateway 18.1.2 after current-head and main qualification.

# 0.9.66.13 — 2026-11-22 (prior candidate)

- Requalify speech acceleration after the native profile-lifecycle update; older capability results stay in history and cannot rank or disable the updated runtime.
- Preserve completed speech playback measurements when a cancellation request arrives after audio has already stopped.
- Retain preparation thermal evidence and interrupted speech-benchmark cost, keep unobserved playback routes and clocks unknown, and retire unfinished accelerator profiles before session reuse while preserving successfully qualified cached sessions.
- Run complete long speech benchmarks through bounded production phrases, retain exact failed-chunk context, and distinguish completed execution from a qualified comparison. Add separate native-phrase and changing-shape workloads with per-fixture statistics and versioned history.
- Bind Auto comparison receipts to the selected voice and rate, invalidate old broken workloads, and validate ordinary accelerator startup on its first requested phrase. Reuse a bounded exact-shape cache, require real GPU discovery, and report current preparation, available profiles and non-silent audio evidence.
- Add an audible production playback benchmark for first queued and presented audio, refills, underruns, cancellation acknowledgement and complete caption word coverage; preserve partial measurements without claiming acoustic latency or battery benefits.
- Add maintained revision-checked repository/feature references and automatic source-range/document context in GitHub mode, with independent encrypted phone index retention and incremental blob reuse.
- Expose context choices and source/coverage/cache receipts on Android and Gateway, exact-range private context exports, selected-tokenizer limits, bounded warm language-server reuse and run-scoped adaptive read feedback.
- Add structured feature/symbol discovery and controlled same-model context comparisons with frozen public fixtures, explicit semantic fallback and independent grading evidence.
- Avoid duplicate GitHub checkpoint writes when only the copied observation time changes; preserve receipt timestamps, recovery authority and immutable state transitions.
- Fit optional verification draft context within the original token budget without dropping the task or acceptance criteria, splitting Unicode characters or bypassing a later budget change.
- Protect original pending benchmark attempt identities referenced by legacy samples and events even when their separate attempt rows are absent from a backup.
- Retain exact admitted saved-page proof through replay compaction and recovery, release rejected cursor reservations, and count every automatic attempt within the existing 32-call limit.
- Retain successful saved-page reads with matching request context across replay compaction and recovery, preserving cursor authority and explicit rereads.
- Preserve the original benchmark request, usage, attempts and cleanup receipt when an enclosing task deadline interrupts remote verification.
- Count native coding candidates that start and exhaust a time or output limit as known failures after successful grader calibration; keep unavailable runtimes and uncertain cleanup unqualified.
- Require complete typed native benchmark results, SQLite observations and declared workflow jobs, with identical typed comparison in local and exported GitHub verification. Malformed receipts and unavailable runtimes cannot establish model success or failure.
- Prevent optional agent children from starting after a confirmed stop or being launched twice by concurrent startup requests.
- Confirm agent model/session startup before concurrent prompts, stop children after failed initialization, and retain completed cancellation or timeout state.
- Preserve operation-bound credential redaction across account rotation and persist cancellation dispatch atomically for truthful restart recovery.
- Bind resumed provider waits to a versioned complete journal covering original source identity, stored replay bytes, payload type, error state, budget flags and execution metadata; preserve settled writes and reject unproven legacy semantics.
- Make OpenRouter preview-cancellation coverage deterministic at the IO-to-caller boundary, retaining all four reusable session slots and the unchanged cancellation cleanup contract.
- Add four distinct engineering benchmark lanes, frozen two-profile comparisons, conservative family-based uncertainty and five-view Android/Gateway comparison workspaces.
- Add independent Python behavioral and input-preservation grading, distinct Kotlin/SQLite/CI defects, mandatory native controls and exact-revision disposable GitHub verification through Gateway or direct phone-to-Actions execution.
- Preserve original request and cancellation identities across interruptions; retain all failed and repaired attempts, physical-request usage ownership, immutable evidence and unknown costs.
- Retain unsettled GitHub benchmark ownership after Gateway restart or journal relocation, including legacy results already marked interrupted, and prevent Android history deletion until the original remote work is reconciled.
- Keep GitHub benchmark publication and cleanup bound to the verified account through credential rotation, recording dispatch only after account admission succeeds.
- Preserve pending benchmark ownership and original receipt bytes when restoring backups, including conflicting imported IDs; settled and unrelated results keep normal restore behavior.
- Check pending benchmark cleanup before wider backup changes; retain the complete current benchmark section and finish an already committed restore when late cleanup ownership appears, with a visible recovery notice.
- Serialize benchmark initialization during startup, preference refreshes and backup imports with canonical storage; preserve committed history if optional scores fail and keep unreadable ownership errors free of saved payload details.
- Check conversation privacy and exact integration permissions before discovering or calling optional workspace tools.
- Restrict optional workspace discovery to each admitted tool's configured connection, preserve other callers when discovery is cancelled, and isolate concurrent exact-route bindings without replacing the global tool cache.
- Add a source-bound Android/Windows agent workspace with actual optional SDK/API/ACP coding runtimes, scoped workers, dependency-ready task evidence, graph-ranked context, private review drafts, local next-edit validation and configured documentation/browser tools. Keep agent comparisons separate from model benchmarks and preserve unknown-command/cancellation evidence.

- Keep automatic phone-map checks within supported native actions, while retaining explicitly selected Gateway analysis and source-bound recovery.
- Record Gateway map privacy rejection from actual request evidence, clearing only a newly proven unsent index attempt and preserving earlier exchanges and unresolved jobs.
- Propagate cancellation wrapped by MCP transport failures before reconnect or replay, while retaining earlier observed responses and interrupted reads.
- Reject altered saved tool-result bytes with the typed recovery-integrity error, without fabricating observed receipt counts or digests.
- Apply the same evidence requirements to requests beginning with “Please,” preserving their original wording and source references.
- Preserve the selected Phone or Gateway source through repository-map status recovery, saved jobs and cursor continuation, keeping their evidence and pending work separate.
- Validate retained result bytes before reusing a saved journal projection hash, preserving legacy file decoding and settled-call deduplication while requiring protected replay and semantic proof before automatic provider recovery.
- Keep saved-conversation privacy admission, reporter capability negotiation, audit metadata and compact tool-schema limits aligned across the full-suite integration fixtures.

- Compile compound engineering requests into stable source-linked acceptance criteria with explicit dependencies and evidence producers; preserve original scope and budgets when refining saved contracts.
- Require actual pinned source content, complete instruction coverage, a changed regression at the tested revision, complete diff coverage and the matching live draft pull request before their individual obligations can pass.
- Bind provider cooldown recovery to the complete atomic durable tool journal independently of compacted provider replay; retain local projection identity, original failure provenance, settled-write replay and unknown-write reconciliation.
- Keep task acceptance, delivered responses and output attempts independent; reconcile same-task recovery refusals and require observed scheduler ownership instead of inferring a live executor from saved state.
- Execute every currently admissible GitHub checklist lane, discover exact missing schemas within the accepted budget, retain candidate admission reasons and correct a proven legacy invalid status recipe once.
- Route instruction discovery through native path search, replay exact saved continuation selectors, convert search receipts to pinned source reads and derive CI run/job selectors from observed identities.
- Request one bounded replan after three unproductive source rounds or sixty seconds of unproductive work while preserving exact incomplete search frontiers and useful source progress; continue eligible work beyond three correction rounds within the original finite budget.
- Accept an observed empty Copilot task collection without confusing it with malformed or incomplete responses, and preserve exact comparison, CI, reserve and optional-service evidence through full paged diagnostic export.

- Add a durable conversational voice system prompt for microphone and typed turns, concise spoken-answer display, optional visual details and explicit full-details replay; keep reasoning outside answer audio across streamed and restored responses.
- Improve contextual pronunciation and caption mapping for dates, times, signed quantities, units and IP addresses; add natural speech defaults and a preset without overwriting saved choices.
- Add Quick/Full CPU, GPU and NPU speech benchmarks with identical fixtures, cold/warm timing, first PCM, real-time factor, median/p95, thermal and actual mixed-kernel evidence, cancellation, saved reports and private JSON export.
- Preserve readable captions through the start of speech, isolate replay cursor ownership, keep literal reasoning delimiters out of answer audio, and prevent Auto from mixing incompatible comparison protocols.
- Preserve final answers after inline code and numeric inch marks in reasoning, and enforce Auto's ten percent improvement threshold using exact measured costs.
- Start playback when partial phrase tails fill the PCM queue, avoiding an unnecessary reserve wait without increasing memory or queue limits.
- Make Options enable the availability of private chats, with a separate permanent privacy choice for every profile selected in New Chat. Keep saved private chats protected when Options is disabled, across restart, retry, copy and restore; migrate existing privacy history conservatively with Room 54.
- Preserve existing permanent privacy locks when restoring an older conversation backup, including direct imports that clear current data, without inventing masking evidence for the restored content.
- Protect restored voice captions until the saved conversation's privacy policy finishes loading after app restart.
- Allow ordinary memories to move between personal and project scopes while keeping private and unshared memories permanently restricted.
- Scope provider, background, local-tool and voice transport to the originating conversation, preserving ordinary chats during concurrent private work. Retain screen protection and clear private-chat labels independently of feature availability.
- Isolate private memories, documents and legacy mixed-source evidence through edits, deletion and restore; keep private content out of shared research indexes and unsupported external workflows. Preserve responsive profile selection, New Chat and asynchronous settings saves.
- Complete comparison coverage when GitHub pages arrive out of order; retain the original failed page receipts and exact remaining fragment obligations, and honor the requested bounded comparison page size.
- Distinguish full tool-result delivery from compacted evidence summaries. Use exact delivered-content proof to resume saved pages across restarts without skipping unread fragments or changing an explicit reread.
- Plan stage-aware output capacity with a visible-output target and allow one materially changed empty-output repair. Preserve explicit reasoning choices, accepted context limits, durable provider waits and unknown-operation reconciliation; effort-only provider APIs cannot guarantee a fixed visible-token reserve.
- Split oversized finite source reads into exact windows of at most 2,000 lines within the eight-range contract, preserving the requested tail and original invocation. Invalid actions and unsupported search fields receive schema-specific correction guidance.
- Separate complete authorized catalogues from missing representative live reads, keep unobserved verification reserves unknown, classify application guards separately from provider failures, and preserve hash-only identity for original uncertain operations.
- Report a complete empty failure query for the selected commit as zero observed failed workflow runs. Keep historical failure observations distinct from the latest workflow and do not infer passing required checks or newly executed tests.
- Allow trusted calculator, date and supplied-text slicing tools in Privacy Mode while masking model continuations and preserving permissions; keep external service tools behind their existing privacy checks.
- Distinguish local privacy rejection from GitHub/MCP network failure, preserve earlier uncertain operations and genuine cooldowns, and retain bounded audit assertion, transport, policy and recovery evidence with exact-connection repair guidance.
- Make the repository map work directly on the phone without Gateway, with immediate revision-bound structure, progressive resumable source indexing, source navigation, search and explicitly qualified relationship candidates. Preserve native GitHub permissions and encrypted cache identity; retain Gateway as an explicit optional analysis source.
- Clarify first-chat readiness, phone/cloud/network processing routes, actual local processor receipts, research adapter availability and backup recovery guidance.
- Centralize provider session dispatch and reduce optional preparation for routine tasks only within explicitly enabled automatic/adaptive choices, preserving accepted participants, reviews and budgets.
- Add per-success benchmark effort and configured API cost reporting with failed-attempt inclusion, immutable price evidence, explicit unknowns and exportable measurement scope.
- Add a private numeric voice measurement export and correct fractional caption edge overlap while preserving the concurrent audio-clock and accelerator work.
- Keep a continuous five-line caption view with stable line identities, smooth position/scale/opacity changes, manual scrolling and Return to live, while retaining text selection, accessibility and reduced-motion behavior.
- Fade spoken words into the theme colour over 250 ms and release their colour over 120 ms; keep only the current word bold and reuse glyph geometry so emphasis does not shift or rewrap neighbouring words.
- Drive captions from monotonic presented-audio frames using validated AudioTrack timestamps with playback-head fallback; freeze progress during pause/refill, bound interpolation by accepted audio and retain route and reply-generation fences.
- Reserve accepted PCM against measured next-phrase synthesis time within a bounded 5.9-second reserve inside the existing six-second PCM queue, preserve natural first clauses, and align follow-up phrase targets to Quality 24 words, Balanced 16 and Fast 12 with adaptive Auto pacing.
- Separate first visible text, publishable phrase, queued speech, prepared PCM and presented audio timings; distinguish warm-at-request from engine reuse and show measured buffering, refill and effective-provider evidence.
- Repair Kokoro QNN partition proposals with a convex, static-interface graph adapter; select the concrete GPU or NPU device and keep dynamic duration/alignment sections on CPU within the same audio-and-timing inference.
- Qualify backend execution from valid PCM, aligned durations and actual kernel profiles for each prepared token shape; retain bounded device/model/runtime/lexicon/thread-scoped capability receipts and explicit rechecks. Auto retains CPU unless measured accelerator cost, including preparation, is at least 10% lower.
- Retire a failed accelerator and retry only its current unplayed phrase on CPU; preserve typed source, target, outcome and original failure when CPU or permitted Android system speech recovery occurs, including optional Gateway CUDA failures. Fence duplicate and stale fallback callbacks.
- Move deferred speech preference reads off the UI path and retain explicit cancellation origins, bounded cleanup and separate synthesis/playback ownership.
- Separate immutable approval, classification and recheck records and preserve typed local persistence conflicts with safe correlation.
- Correlate provider retry checkpoints and permit one durable bounded repair for reasoning-only or empty completions while preserving unknown-write reconciliation.
- Issue larger exact source-page alternatives, retain path/query/branch facts through compaction, and move repeated exploration toward implementation milestones.
- Preserve exact review-comparison page chains and explicit deadline-renewal evidence; correct invalid fuzzy-search requests.
- Use conservative reasoning effort for mechanical issued-cursor rounds while retaining selected behavior for coding, review and explicit choices.
- Classify HTTP and streamed provider failures consistently, make exhausted credits action-required, and preserve transport and upstream error identity.
- Share local Gateway transport cooldown across aliases, support explicit reconnect, and scope MCP catalogue invalidation with actionable cache-miss evidence.
- Keep one compact active GitHub decision above the composer, support queued detail, and answer notification choices through durable identity-checked actions.
- Remove the overlapping red unread badge, add themed Gateway cloud indicators, and improve bounded Markdown/cache rendering with capture allocation evidence.
- Retain explicit provider-wait refusal and scheduler outcomes, non-overlapping work/wait timing, and closed diagnostic evidence across restart and report submission.
- Make immutable evidence writes atomic with explicit stored, duplicate, rejected-owner and conflict results; preserve completed comparison coverage across duplicate reads.
- Retain exact search frontiers and typed rule failures, match replanning to task intent, and explain missing acceptance contracts without treating zero-of-zero as complete.
- Isolate transcript row updates, profile per-row layout, index diagnostic paging with Room migration 52, and retain query/hydration/redaction/serialization/write/checkpoint timings.
- Split saved Gateway job recovery and the main run execution coroutine into bounded phases; enforce packaged ART code-unit limits for the coordinator and generated classes while preserving ownership, cancellation and terminal publication.
- Coalesce exact-service TCP probes per network generation, show actionable offline guidance, and add read-only Gateway host connectivity observations.
- Unify operation incident aliases within their process/session context and distinguish owned metadata deadlines from expected observer cancellation.
- Keep nested GitHub payload text from becoming the current operation's failure code; require genuine top-level failure provenance and preserve explicit success or unknown observations.
- Prevent duplicate built-in tool entries, retain existing settings when replacement fails, and restore older backups with equivalent duplicate bindings safely.
- Android build 147 and Gateway 18.1.1 retain scoped qualification and all required release checks. Host HTP emulator evidence demonstrates mixed QNN/CPU graph execution; physical Adreno/Hexagon acceleration and audio-route performance remain unqualified. See [release notes and limitations](RELEASE_NOTES.md).

# 0.9.66.7 — Gateway continuity and diagnostic reliability

- Add persistent gateway conversations, a gateway-wide Jobs tab, durable queued commands and reconnection to the original saved work.
- Repair gateway capability/model readiness, strict reasoning admission, exact execution identity and client-tool handoff recovery.
- Keep the full authorized GitHub catalog available, add explicitly approved repository creation/transfer, and preserve interrupted work and native approval recovery.
- Improve bounded evidence recovery, owned-fixture cleanup, independent acceptance criteria, public progress presentation and complete resumable exports.
- Add durable App audit checks, measured scores with explicit coverage, exact-connection repair controls and prerequisite-bound qualification worklists.
- Fix the Gateway frame-timing crash, redact multiline chat diagnostics, correlate crash evidence and preserve explicit provider/output origins.
- Bound speech/TTS lifecycle recovery, reduce rendering/checkpoint work and repair Android method-size and regression failures without weakening validation guards.
- Add direct native issue-report submission, retained delivery status/retry, bounded causal context and report-to-capture correlation; wire the configured reporting origin into review/debug builds and preserve explicit service-update requirements.
- Build 141; scoped qualification and all unmeasured device/deployment boundaries are retained in [RELEASE_NOTES.md](RELEASE_NOTES.md). Versioned-candidate and exact-main release checks remain mandatory.

# 0.9.66.6 — Diagnostic reliability

- Verified task completion, stale-ref recovery, protected result retention, gateway recovery and correlated diagnostics.
- Off-main startup/workspace persistence, reduced rendering churn and additional regression/benchmark coverage.
- Durable ready-for-review mutation recovery and exact remote readback without replaying uncertain writes.
- Payload-bound REST write claims, protected legacy recovery, acceptance-ledger reconciliation and deterministic workflow-error blocking.
- Build 140; scoped qualification and all unmeasured device/deployment boundaries are retained in RELEASE_NOTES.md.

# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [0.9.66.5] - 2026-11-05

- Prevent an empty protected cache-key file after secure entropy fails, preserving encryption and lost-key safeguards; isolate Windows semantic-test settings without removing OS runtime variables and close every fixture SQLite connection.

- Preserve GitHub tasks, objective evidence and review state across branch changes and approved operations; improve workspace admission, bounded final review, task history, recovery presentation and the Status dashboard.
- Add and repair bounded repository graph navigation and cumulative audit evidence, while retaining explicit limitations for external Graphify and compiler-resolved semantics.
- Improve event-driven GitHub chat progress, prompt anchoring, workflow budgets, voice ownership/preferences and reproducible self-test/retry routing.
- Normalize provider DNS, abort, EOF, timeout, HTTP and admission failures; preserve partial output, typed failure phases and dispatch receipts without replaying ambiguous gateway effects.
- Keep response-flow completion distinct from verified task completion; preserve durable tool receipts, explicit read-only replay authorization, pending work and progressive tool discovery under schema budgets.
- Retain dispatch evidence across URL redirects and MCP remote errors, so later precheck failures cannot refund consumed operations or authorize replay of a completed write.
- Preserve search provider, aggregation and refill failure receipts and successful authorized sibling evidence; coordinate bounded provider health and connectivity recovery.
- Validate MCP catalogs before publishing tool readiness, separate connection/catalog/gateway/inference evidence and add explicit bounded generation probes.
- Stream URL retrieval into bounded buffers or complete temporary documents; continue PDFs with page/text offsets and pinned source identity, and disclose incomplete coverage and exhausted budgets.
- Choose style-compatible PDF font substitutes with separate symbol and dingbat coverage checks.
- Retain speech transcript review during cooldown, clean up composer focus and frame-observer ownership, and reduce diagnostic hot-path allocations.
- Group interleaved diagnostic continuations and preserve incident/correlation links, safe structured failure fields and redacted exports.
- Add a source-backed disposition for all 92 supplied findings, meaningful regressions, independent full-suite and API 34/API 36 emulator validation and a release with a new version/build identity.
- Stabilize CI and release validation by isolating source generation, compilation and lint in bounded processes.

See [release notes and qualification](RELEASE_NOTES.md) and the [92-finding implementation report](docs/repairs/diagnostic-reliability-completion-2026-11-05.md).

## [0.9.60.0] - 2026-10-24

- Integrate Research reliability fixes with free-provider activation and recipient-scoped personal-tool consent.
- Retire PorchLM/OpenCode executable routes while retaining historical conversations.
- Persist request/token reservations, credential-specific health and fenced provider waits; resume the exact deferred Research stage with its retained evidence and current authority.
- Carry the original provider-wait authorization through asynchronous resume and renewed quota waits; preserve durable scheduling across wall/monotonic clock sampling differences.
- Preserve Combined contributor rows and canonical final identities; add opt-in append continuation, content-addressed document pages, bounded source inspection and complete export/backup.
- Share claim-to-answer attribution across delivery, colours, inspection and coverage; retain historical qualifiers, disputed claims and original editorial ranges.
- Attribute dated event mentions from the original France export without overstating coverage, and show completed saved answers needing correction as an explicit revision instead of unfinished transport.
- Add recipient/category/range/expiry transfer grants, downstream provenance checks, and an Accept / Decline consent dialog for the requested paper examination.
- Record native engine, generation, execution and cleanup facts; improve GGUF GPU selection, memory admission, deadlines, negative-cache verification and controlled CPU experiments.
- Keep cancelled GPU samples in diagnostics while requiring productive native generation evidence before they can qualify a higher offload setting.
- Bind explicit answer revision to the displayed current or archived answer, rejecting stale selections and preserving saved originals.
- Keep LiteRT memory replanning valid when progress delivery is interrupted, while preserving downstream cancellation and bounded pre-load retries.
- Compress release APK DEX and split oversized dispatch methods while retaining supported runtimes, ABIs and the existing verification budgets.
- Version benchmark grading and metric populations, continue independent healthy cases, preserve skipped/dependency states, and export reproducible coverage and validation evidence.
- Add identity-bound LiteRT inspection caching, typed constrained-decoding failures, unmodified structured-output validation and durable exact-schema readiness probes with separately retained fallback evidence.
- Introduce benchmark suite 10, nullable semantic grades for malformed answers, independent tool dimensions, eight intelligence domains with recorded rotations, and separate deterministic/profile-settings policies.
- Add explicit cold/warm, prefill, decode, first-visible, sustained and cleanup trials, descriptive statistics/history, observed backend comparisons and expandable deadline/settings/cleanup evidence; preserve unknown and provisional states.
- Replace whole-history benchmark export copies with streaming canonical records and staged file saving; retain complete redacted evidence for retry after destination failure or interruption and add a large-history 256 MiB regression.
- Export cold benchmark history without hydrating all saved answers, rewriting scores or reviving a stale preference mirror; preserve complete per-run grading and cover oversized SQLite records in the 256 MiB gate.
- Move identified storage reads off UI paths, coalesce model inspection, and group diagnostics by causal incidents with explicit process-exit evidence.
- Add Room schema 47 through an additive 46→47 migration, preserving published schema 46. See [release scope and qualification](docs/releases/0.9.60.0.md).

## [0.9.52.0] - 2026-10-13

- Repair delegation admission, durable evidence recovery, coverage/review states and scoped permissions.
- Ship the independent GGUF CPU runtime in the normal application with native usage accounting and repeatable Local Assist sessions.
- Add opt-in unified execution policies and shared budgets, Research archive/appraisal/statistics, encrypted research backups and a compact accessible profile picker.
- Preserve runtime qualification boundaries and unknown cost/publication/coverage states.

## [Unreleased]

- Improve multi-web search with deterministic source interleaving, explicit total limits, conservative URL identities, bounded guarded content grouping, deadline-aware refill and expandable source attribution.

- Load Amazon preview and popup photos from provider galleries, retry failed image reads, and retain cached photos while detail metadata is refreshed.
- Preserve embedded map pan and pinch gestures, use a dark basemap with theme colours, and add place, travel-mode and recenter controls.
- Combine the latest completed responses from all active profiles, retain helper contributions after retries, and use the originating profile for result-card media permissions.
- Add a unified News plugin with Google News, Google Trends and Hacker News, including an authenticated bridge for the three requested MCP backends.
- Add hosted and self-hosted Airbnb presets, deduplicated listing cards, photo galleries, date/guest-aware price and fee summaries, and review evidence.
- Add Google Places nearby search and details, Maps Grounding MCP API-key authentication, and embedded place markers.
- Stop repeated calls to unavailable or unconfigured tools and finalize with the findings already collected.

## [0.9.33.0] - 2026-10-06

- Move Archive after active conversations and use a dismissible half-screen bottom sheet.
- Match platform filters to profile-label shapes and colours.
- Open existing chats immediately at the bottom, preserve favourite-response entry, and keep model-tab viewports stable.
- Raise the upper fade, stabilize the bottom scroll anchor, use 60% transparency for grey combined-profile content, and fix the inverted generation icon.
- Align equivalent combined-response sections and merge matching timelines chronologically while retaining unique evidence and disjoint periods.
- Preserve protobuf-lite reflection fields, bound embedding initialization retries, route authorized aggregate search aliases, and improve gateway/reviewer failure handling.
- Release version `0.9.33.0`, version code `102`.

## [0.9.19.1] - 2026-09-27

- Budget local system instructions, history, tool definitions and results against the effective engine context; reject oversized current input before native allocation.
- Disclose omitted history/tools, bound native tool results and close conversations whose hidden tool state cannot be safely reused.
- Omit unsupported sampling parameters for fixed-sampling Claude models, including benchmarks with reasoning disabled.
- Preserve Anthropic stream errors and downstream collector failures without Flow exception-transparency violations.
- Validate installed local packages before benchmark runs so missing or incompatible downloads do not generate failed ratings.
- Add a diagnostic review with ten prioritized runtime and performance upgrades, primary sources and device acceptance checks.
- Release version `0.9.19.1`, version code `77`.

## [0.9.19.0] - 2026-09-27

- Consolidate benchmarking beside Usage in Debug and Statistics, with debug-mode AI profile shortcuts.
- Add controlled Quick and Full suites, weighted ratings, progress/cancellation, comparison charts and persistent run history.
- Measure speed, latency, reliability, consistency, task accuracy, JSON correctness and safe fixture-tool success; keep everyday observations separate.
- Distinguish local and remote profiles with labeled teal memory-chip and purple cloud icons, separate rankings and explicit rating targets.
- Preserve profile settings while running bounded benchmark requests and compare only matching configurations.
- Fix local package/chipset detection, GPU edition resolution, known broken MiniCPM5 NPU selection and native session cleanup.
- Improve opt-in runtime failure diagnostics and NPU startup guidance.
- Release version `0.9.19.0`, version code `76`.

## [0.9.17.0] - 2026-09-26

- Name Free profiles automatically and enable approved LLM7 integration.
- Improve anonymous Pollinations transport, bounded recovery, outage diagnostics and fresh connection testing.
- Fade assistant backgrounds and timestamps with activity; refine themed conversation controls, input and history.
- Open conversations at the bottom and align Favourite links to the selected response.
- Rebuild live diagnostics and usage with scatter/trend/outcome charts, profile rankings and request detail.
- Track actual profile attribution and terminal outcomes; migrate database 30 to 31 without losing backup compatibility.
- Acquire fresh native locations across enabled providers with a bounded cold-start window and reliable cancellation cleanup.

## [0.9.16.0] - 2026-09-26

- Rebuild backups against the current schema using named columns and safe defaults.
- Separate chipset-specific NPU downloads from GPU/CPU packages and filter compatible marketplace results.
- Add local-model and tool Settings tabs, existing-profile navigation, and saved theme profiles.
- Simplify delegation and refine themed conversation controls, loading text and error visibility.
- Improve Free provider availability handling and response-limit continuation.

## [0.9.13.0] - Release branch

### Added
- Colour wheel, hue/saturation/brightness sliders, presets and full palette preview.
- Shared provider API key editor with add/remove controls and round robin across new requests.
- Friendly animated tool activity with status icons, expandable details and technical debug output.
- Nearby OpenStreetMap place markers, tap-to-route walking/driving paths, distances and estimated travel times.
- Fact Vault learning/recall, cloud sharing, chat scope, review, category, capacity and retention controls.
- Local model performance controls, actual backend/hardware status, lazy catalog and direct AI profile creation.
- Reasoning is visible without debug mode; Advanced Settings can hide it independently.

### Changed
- Provider groups collapse; profile enable/delete controls remain on the profile page.
- Home back gestures dismiss selection/search or return to Chats, then keep the app open.
- Matching conversation icons, a local/server icon, half-sized profile labels and softer profile names.
- CPU thread/cache changes invalidate warm native engines; idle cleanup respects the configured interval.
- Release branches validate optimized unsigned APKs/AABs in CI before publishing.

### Release
- Version `0.9.13.0`, version code `68`. Retains the fixes merged in #496 and #497.
- This branch does not create a release tag or publish signed assets automatically.

## [0.9.12.0] - 2026-09-25

### Added
- Queued prompts, redesigned model controls, profile activation, themes, conversation statistics, document attachments, and expanded MCP marketplace branding.
- Shared read-only tool calls across concurrent models, configurable in Advanced Settings.
- Inline tool execution metrics and encrypted opt-in Fact Vault with cloud and LiteRT recall.

### Fixed
- Queue completion, input-draft preservation, shared-call JSON keys, location-map initialization, provider integration, and cumulative token usage.
- False fact extraction, contextual recall limits, and clearing unreadable vault data.
- Release bundle failures are fatal; bundle signing avoids copying a file onto itself; release updates use the tag name.

### Release
- Version `0.9.12.0`, version code `67`.
- Require persistent repository signing credentials and publish SHA-256 checksums with APK/AAB assets.

## [0.9.11.0] - 2026-09-25

### Added & Improved
- **App-wide Architecture, UX & Diagnostics Redesign**:
  - Live tool context tracking and active execution telemetry via `LiveToolContext`.
  - Comprehensive provider adapter hardening and normalized OpenRouter model routing.
  - Native device location freshness and live capability providers (`DeviceLocationProvider`, `LocationFreshness`).
  - Granular complete backup and restore framework (`CompleteBackupOptions`, `CompleteBackupSelection`, `CompleteBackupDatabase`).
  - Native Hugging Face model search and repository exploration (`HuggingFaceModelSearchClient`).
  - Local runtime router enhancements and hardware acceleration routing.
  - Granular application feature settings (`AppFeatureSettings`) controlling smart suggestion actions and foreground execution.
- **Creativity Slider & Custom Profile Labels**:
  - Unified single Creativity slider smoothly mapping temperature and top-p sampling.
  - Reusable colored profile badges across conversation cards, model pickers, and settings.
- **Version Bump**:
  - Bumped version name to `0.9.11.0` (versionCode `66`).

## [0.9.9.0] - 2026-09-24

### Added & Improved
- **Creativity Slider & Colored Profile Labels**:
  - Unified Creativity slider for model profiles with smooth sampling parameter translation.
  - Colored profile badges and quick filtering in new conversation model selection.
- **Reusable Provider Connections & Remote Agent Flight Recorder**:
  - Separated provider connection credentials from profile configurations.
  - Live remote tool telemetry and structured execution traces in Agent Flight Recorder.
- **Version Bump**:
  - Bumped version name to `0.9.9.0` (versionCode `65`).

## [0.9.8.0] - 2026-09-24

### Added & Improved
- **Agent Flight Recorder & Gateway Efficiency**:
  - Live tracking of active Gateway and agent execution state directly within chat.
  - Work-state UI: Starting, Exploring, Focused, Using Tools, Recovering, Synthesizing, Finalizing.
- **Combined Multi-Model Mode**:
  - Parallel multi-model conversation synthesis and Room schema v24 migration.
- **Passwordless Encrypted Complete Backup (GPTFULL2)**:
  - AES-256-GCM authenticated archives protected by Android Keystore.
- **Remote Streaming Longevity**:
  - Inactivity timeouts extended to 5 minutes with unbounded request deadlines.
- **Version Bump**:
  - Bumped version name to `0.9.8.0` (versionCode `64`).

## [0.9.7.0] - 2026-09-22

### Added & Improved
- **Persistent Mobile Agent Progress**:
  - Routed structured Gateway progress into the Android agent runtime.
  - Added Gateway stage, message, checkpoint, round, and tool-call tracking for active runs.
  - Added Android 16 progress-centric foreground notifications with milestone-style progress and indeterminate fallback.
- **Gateway Network Recovery**:
  - Added validated-network monitoring to reconcile durable Gateway jobs when connectivity returns.
  - Preserved the existing Gateway-owned job model without replaying the original user prompt.
  - Started recovery only after startup persistence reconciliation to avoid recovery/interruption races.
  - Hardened Wi-Fi/cellular handoffs by tracking the validated Android Network instance.
- **Verification**:
  - Added unit coverage for Gateway notification text and stage-to-progress mapping.
  - Existing APK build, PR validation, Kotlin lint, UI validation, CodeQL, and debug build checks passed before release stamping.
- **Version Bump**:
  - Bumped version name to `0.9.7.0` (versionCode `62`).


## [0.9.6.1] - 2026-09-21

### Added & Improved
- **Suggestion Button Hold-to-Highlight**:
  - Implemented `SuggestionHighlightManager` allowing users to press and hold suggestion buttons to highlight matching sentences in AI response markdown.
  - Added sentence matching algorithm and smooth transition progress in `ChatMarkdown`.
  - Added unit test suite covering highlight selection, matching, and clearing.
- **Interaction Source Handling**:
  - Fixed suggestion and chip click/hold interactions using dedicated `MutableInteractionSource` instances on `AssistChip` and `SuggestionChip`.
- **Gateway Progress SSE & Activity Bar**:
  - Added `GatewayProgress` DTO and `GatewayProgressUpdate` provider event for SSE progress streams from OpenAI-compatible gateways.
  - Persisted gateway-owned tool traces in `ChatRepositoryImpl` with explicit `GATEWAY` visual identity.
  - Added `GatewayActivityBar` composable in `ChatBubble` for live progress tracking during execution.
- **Location MCP Tools**:
  - Added built-in tools for IP geolocation, reverse geocoding, forward geocoding, address lookup, and distance calculation (`calculate_distance`).
- **Version Bump**:
  - Bumped version name to `0.9.6.1` (versionCode `60`).

## [0.9.6.0] - 2026-09-21

### Added & Improved
- **Release Automation & Stabilization**:
  - Version bump to 0.9.6.0 with optimized signed release distribution pipeline.

## [0.9.5.6] - 2026-09-20

### Added & Improved
- **Chat UI Opacity Tuning**:
  - Tuned chat bubble container, timestamp, and details toggle opacity tokens in `ChatAlphaTokens`.
- **OpenRouter Batch Processing**:
  - Persistent background execution via `OpenRouterBatchWorker` (WorkManager) with Room database cache eviction.
- **LiteRT-LM v0.16.1**:
  - Upgraded Google LiteRT-LM to v0.16.1 with Qualcomm Hexagon NPU acceleration.

## [0.9.5.3] - 2026-09-19

### Added & Improved
- **Message Queuing During Generation**:
  - Implemented `GenerationQueueManager` with FIFO message sequencing, max capacity limits (50 items), and overflow protection.
  - Users can compose and queue up messages while assistant responses are actively generating.
  - Added queue badge counters, stop-confirmation dialogs, and automated dequeueing.
- **Shared Platform Labels**:
  - Added `PlatformLabel` entity and `PlatformLabelManager` utility supporting cross-platform labels.
  - 12-color predefined palette, format validation (2–50 characters, hex colors), and platform usage count tracking.
- **Llama Model Selection in Router Mode**:
  - Implemented `LlamaModelInfo`, `LlamaModelStatus`, `LlamaRouterConfig`, and `LlamaModelMapper`.
  - Parses parameter counts (millions), quantization codes, context window tokens, and dynamic server load metrics.
- **MCP Tool Manifest & Structure**:
  - Created standardized `mcp/` directory structure with `mcp/tools/manifest.json`, `mcp/resources/manifest.json`, `mcp/index.html`, and `assets/mcp-downloads/`.
  - Added triple-verification process checking manifest schema, SHA digests, and read-after-write consistency.
- **Version Bump**:
  - Bumped version name to `0.9.5.3` (versionCode `55`).

## [0.9.5.2] - 2026-09-19

### Added & Improved
- **UI Gestures & Interaction Polish**:
  - Restored chat pinning on long-press with spot glow and haptic feedback.
  - Allowed active user typing during generation without fading or blocking input composers.
  - Hid static archive icon and revealed only on right swipe.
  - Added `FancySwipeChatCard` with smooth spring transitions and color badges.
- **Backup & Encryption Enhancements**:
  - Added favorites backup, advanced settings backup (UI preferences, local runtimes), and granular selection options.

## [0.9.5.1] - 2026-09-19

### Added & Improved
- **Build & Compilation Fixes**:
  - Resolved generic `TypeToken` type inference issue in `AdvancedSettingsViewModel`.
  - Fixed Material 3 button styles in `fragment_advanced_llama_settings.xml`.
  - Cleaned deprecated `extractNativeLibs` attribute in `AndroidManifest.xml`.

## [0.9.5.0] - 2026-09-19

### Added & Improved
- **Llama Platform Integration**:
  - Added Llama model platform with configurable router endpoint, GPU offloading, and advanced options.

## [0.9.4.6] - 2026-09-17

### Added & Improved
- **Core Performance & ViewModel Optimizations**:
  - Application startup, activity lifecycle, and viewmodel dispatch optimizations merged from core refactoring.
  - Reduced memory churn and background thread allocations during chat streaming.
- **Qualcomm QNN HTP & NPU Acceleration**:
  - Fixed operator precedence in `QnnEnvironment.kt` probe environment readiness verification.
  - Resolved double-handling and redundant engine allocation in `LocalRuntimeQnnImpl.kt` fallback path.
- **Conversation Pinning & Gesture Integration**:
  - Production verification of swipe-to-dismiss, archive gestures, and 1-second conversation hold-to-pin.
  - Integrated Circuit Breaker user error classification across `ChatRepository` and `AgentRunner`.
- **Build & Packaging Details**:
  - Bumped version to `0.9.4.6` (versionCode `51`).

## [0.9.4.5] - 2026-09-17

### Added & Improved
- **Conversation Pinning & Swipe-to-Dismiss Gestures**:
  - `SwipeableChatRow` with spring-physics swipe gestures: swipe right to archive, swipe left to delete/pin.
  - Threshold haptic feedback and 1-second long-press interaction to pin/unpin conversations with elevation spot glow.
  - Added conversation sorting by favorite/pinned status, draft indicators, and pinned badges.
- **Android Runtime Services & Assist Integration**:
  - Added `GptTileService` for Quick Settings tile control.
  - Added `VoiceInteractionService` and `VoiceInteractionSessionService` for system assistant invocation.
  - Added `VoiceAssistantActivity` handling `android.intent.action.ASSIST`.
  - Added vector drawable `ic_gpt_mobile`.
- **UI Contrast & Polish**:
  - Increased `ToolTraceBlock` opacity to `0.15f` for improved dark-theme visibility and contrast.
- **Version Bump**:
  - Bumped version to `0.9.4.5` (versionCode `49`).

## [0.9.4.4] - 2026-09-17

### Added & Improved
- **Ollama Auto-Continue for Truncated Generations**:
  - Native auto-continuation when Ollama responses truncate due to length limits.
- **Local Runtime & Hardware Acceleration**:
  - Qualcomm QNN NPU detection, OpenCL GPU, and multi-threaded CPU fallback optimizations.
- **Version Bump**:
  - Bumped version to `0.9.4.4` (versionCode `48`).

## [0.9.4.3] - 2026-09-16

### Added & Improved
- **OpenRouter Credits & Balance Card Integration**:
  - Fully integrated `FancyOpenRouterCreditsCard` into `PlatformSettingScreen`.
  - Added reactive credit retrieval and caching in `PlatformSettingViewModel`.
  - Polished error states for network and authentication failure modes.
- **Local Runtime & Hardware Acceleration**:
  - Restored `LocalAccelerators` and `LocalModelValidator` classes.
  - Verified Qualcomm QNN NPU runtime stability alongside OpenCL GPU and CPU fallback pathways.
- **UI & Presentation Polish**:
  - Refined layout, touch targets, and spacing in `HomeTopBar`.
- **Version Bump**:
  - Bumped version to `0.9.4.3` (versionCode `46`).

## [0.9.4.2-pre] - 2026-09-16

### Added & Improved
- **UI Cleanups & Presentation Polish**:
  - `HomeTopBar`: Cleaned up navigation bar layout and action item spacing.
  - Comprehensive documentation updates covering RAG architecture, Sandboxed Artifact rendering, and full-duplex Voice Session lifecycle.
- **CI / CD Pipeline Resilience**:
  - Automated pre-release generation and build artifact uploads for pre-release tags.
- **Version Bump**:
  - Bumped version code to `45` (`0.9.4.2-pre`).

## [0.9.4.1] - 2026-09-15

### Added & Improved
- **OpenRouter Account Balance & Credits Widget**:
  - Real-time balance and usage queries with animated UI card on Platform Settings.
  - Cached balance repository to avoid unnecessary network queries and rate-limit hits.
  - Graceful handling of network timeouts, credential errors, and invalid API keys.

## [0.9.4.0] - 2026-09-14

### Added & Improved
- **Qualcomm QNN NPU Hardware Acceleration**:
  - Runtime verification and detection for Qualcomm Neural Processing Unit (`QNN`) libraries.
  - Hardware diagnostics probe view under Debug Mode displaying SoC architecture and NPU acceleration availability.
  - Automatic fallback hierarchy: QNN (NPU) → OpenCL (GPU) → Multi-threaded CPU.

## [0.9.3.0] - 2026-09-13

### Added & Improved
- **Debug Mode & Diagnostics HUD**:
  - `SettingDataSource` and `SettingRepository`: Added `observeDebugMode()`, `getDebugMode()`, and `updateDebugMode(enabled: Boolean)` with full DataStore persistence.
  - SettingScreen: Added toggles for Debug Mode and real-time Diagnostics HUD.
  - ChatBubble & ChatScreen: Renders Diagnostics HUD for assistant responses, tracking generation latency, TTFT, token statistics, and memory/thermal state.
  - Test suites: Parity across all test fakes and repositories (`FakeSettingDataSource`, `BackupFakeSettingDataSource`, `PlatformSettingViewModelTest`).
- **Thinking UI Contrast Polish**:
  - `ThinkingBlock`: Refined background alpha from `0.5f` to `0.25f` for improved legibility and seamless integration with dynamic Material 3 surfaces.
- **Release Version Bump**:
  - Version bump to `0.9.3.0` (versionCode `40`).

## [0.9.2.4] - 2026-09-13

### Added & Improved
- **Voice Session Coordination (Full-Duplex Conversations)**:
  - `VoiceSessionCoordinator`: State machine managing full-duplex voice conversation lifecycle (`IDLE → LISTENING → TRANSCRIBING → THINKING → SPEAKING`).
  - User interruption handling with graceful state transitions and audio resource management.
  - Low-latency voice interaction pipeline for real-time conversational AI.
- **Sandboxed Artifact Previewing**:
  - `SandboxedArtifactView`: Safe interactive HTML/SVG artifact previewing with sandboxed WebView isolation.
  - Prevents XSS and malicious script execution while allowing rich interactive content display.
- **Multi-Step Agent Workflow Display**:
  - `AgentPlanCard`: Composable UI component for displaying multi-step autonomous agent workflows.
  - `AgentPlan` and `AgentTaskStep` models for structured multi-step task planning and execution tracking.
  - Visual progress indicators for agent task steps with status tracking.
- **Local Document RAG Engine**:
  - `DocumentRagEngine`: On-device document chunking, keyword retrieval (BM25), and vector retrieval (cosine similarity).
  - Local document indexing and retrieval without external API dependencies.
  - Supports document ingestion, chunking, and semantic search capabilities.
- **Resilient Streaming Client**:
  - `ResilientStreamingClient`: Enhanced streaming with automatic retry, exponential backoff, and connection recovery.
  - Improved reliability for long-running streaming sessions with graceful degradation.
- **Streaming Diff Parser**:
  - `StreamingDiffParser`: Real-time diff parsing for streaming responses with incremental updates.
  - Supports live code diff visualization and progressive content rendering.
- **Thermal & Memory Governor**:
  - `ThermalAndMemoryGovernor`: Dynamic thermal and memory management for sustained performance.
  - Adaptive throttling based on device thermal state and available memory.
  - Prevents thermal throttling and memory pressure during intensive AI workloads.

## [0.9.0] - 2026-09-10

### Added & Improved
- **LiteRT-LM Hardware Acceleration & Dynamic Inference Engine**:
  - Phase-split scheduling (`LocalInferencePhase.PREFILL` / `GENERATING`) with foreground notification updates displaying "Processing prompt…" and "Generating response…".
  - Cooperative thread yielding (`yield()`) during conversation creation and message evaluation to eliminate UI thread hitches.
  - DeviceHardwareGovernor: dynamic thermal and battery throttling adjusting context token clamps, stream intervals, and top-k sampling.
  - High-refresh 120Hz/144Hz token dispatching with 8ms frame budgets on capable hardware.
  - Idle memory auto-unloading (`unloadIfIdle`) in `LocalEngineHolder` to protect device memory after periods of inactivity.
  - Rolling Context Window Compactor (`RollingContextWindowCompactor`): Turn 0 anchor prefix preservation and rolling turn truncation preventing context ceiling exhaustion.
  - Real-time generation telemetry (`LocalInferenceMetrics`) exposing tok/s, TTFT, token counts, and thermal badges in the chat action row (`TelemetryBadge`).
  - Tier-aware context scaling up to 8,192 tokens on >=12GB/16GB devices, with SoC variant clamping for NPU targets.
- **OpenRouter Advanced Provider Routing & Reasoning**:
  - Configure provider ordering, fallback providers, sorting strategy (`price`, `throughput`, `latency`), data collection policies (`allow`, `deny`), and quantizations (`fp16`, `int8`, `int4`, `bf16`).
  - Added custom max reasoning tokens configuration.
  - Interactive UI with `OpenRouterAdvancedSettingsDialog` inside Platform Settings.
  - Added Room Schema 15 and `MIGRATION_14_15` (`open_router_routing` column on `platform_v2`).
- **Chat Presentation & Responsiveness**:
  - Instant bottom anchoring via `rememberChatListState` keyed on message counts with target message protection for favorites and deep links.
  - Collapsible details toggle button (`DetailsButton`) with accessible spring animations (`fastEffectsSpec`).
  - Continuous streaming heartbeat pulse (`●`) during response generation and tool execution.
- **Google Gemini Tool Calling Reliability**:
  - Recursive tool parameter sanitization (`geminiToolParameters`) stripping transport metadata (`x-mcp-header`, `x-mcp-param`) and unsupported schema keywords (`$schema`, `propertyNames`, `additionalProperties`).
  - Immediate detection of tool schema rejection errors (`throwIfToolDefinitionsRejected`) to prevent multi-API retry loops and timeouts.

## [0.8.9.1] - 2026-09-09

### Added & Improved
- **OpenRouter Advanced Provider Routing & Reasoning**:
  - Configure provider ordering, fallback providers, sorting strategy (`price`, `throughput`, `latency`), data collection policies (`allow`, `deny`), and quantizations (`fp16`, `int8`, `int4`, `bf16`).
  - Added custom max reasoning tokens configuration.
  - Interactive UI with `OpenRouterAdvancedSettingsDialog` inside Platform Settings.
  - Added Room Schema 15 and `MIGRATION_14_15` (`open_router_routing` column on `platform_v2`).
- **Chat Presentation & Responsiveness**:
  - Instant bottom anchoring via `rememberChatListState` keyed on message counts.
  - Collapsible details toggle button with accessible spring animations (`Motion.kt`).
  - Continuous streaming heartbeat pulse (`●`) during response generation and tool execution.

## [0.8.9] - 2026-09-09

### Added & Improved
- **Favorites Management & Deep Navigation**:
  - Rich Favorite Detail View with custom category groups ("All", user groups, "+ Add Group"), assignment dropdowns, Markdown/LaTeX/code rendering, and confirmation dialog for unfavoriting.
  - Reliable In-Chat Navigation: Tapping "View" in the favorite detail dialog seamlessly resolves chat rooms and navigates directly to the target favorited message.
  - Platform Tab Auto-Switching: Switching automatically to the favorited message's provider tab when navigating into multi-platform chat rooms.
  - Taller Highlight Container: `OpponentResponseContainer` with an animated cyan highlight surrounding the entire assistant response block (avatar, loading indicators, platform selection pills, and chat bubble).
  - Haptic feedback when favoriting messages.
- **Autonomous Agent Tooling & Line Slicing**:
  - Built-in `read_file_slice` tool for extracting bounded text line slices with 1-based indexing, range validation, and line count metadata.
  - MCP line slicing (`start_line`, `end_line`) for remote file-reading tools (e.g. GitHub `get_file_contents`) to prevent context window overflow and minimize token overhead.
  - Prebundled `droid-mcp-web` Online Search (`web_search`, `fetch_webpage`).
  - Restyled `ToolTraceBlock` with dark card backgrounds, brand icons, and collapsible tool outputs.
- **Multi-Key API Credential Rotation**:
  - `ApiCredentialRotator` with high-availability round-robin failover across multiple keys per provider.
  - Automatic fallback on HTTP 429, 402, 401, and quota exhaustion without interrupting streaming sessions.
  - Dynamic `+API` key management UI across Platform Settings, Setup Wizard, and MCP Tool Connections.
- **Architecture & Persistence**:
  - Room Database Schema v14 with full migrations supporting tool connections, timeline items, agent run persistence, agent tool bindings, and configurable platform tool-call limits (`max_tool_calls`).
  - Target Android 16 (API 36), Java 21 bytecode, and modern 64-bit ABIs (`arm64-v8a`, `x86_64`).
  - Local LiteRT-LM runtime integration with hardware acceleration selection (NPU, GPU, CPU) and background model downloading via WorkManager.

## [0.8.2] - 2026-09-05

### Added & Improved
- **Separate Application ID (`dev.chungjungsoo.gptmobile.improved`)**:
  - Allows direct, side-by-side installation alongside the original repository's app without signature conflicts or needing to uninstall.
  - Custom deep-linking scheme updated to `dev.chungjungsoo.gptmobile.improved://oauth/mcp/` for MCP OAuth callbacks.
- **Deterministic & Persistent Release Signing**:
  - Replaced ephemeral per-build keystores with a deterministic, consistent release signing pipeline.
  - All future releases and updates will install in-place over previous builds without prompting for uninstallation.
- **Uncapped Autonomous Agent Execution Limits**:
  - Uncapped execution loop: `maxRounds = Int.MAX_VALUE`, `maxToolCalls = Int.MAX_VALUE`.
  - Uncapped execution timeouts: `runTimeoutMillis = Long.MAX_VALUE`, `toolTimeoutMillis = Long.MAX_VALUE`.
  - Concurrency expanded to 32 parallel tool executions with uncapped buffer output (`Int.MAX_VALUE`).
- **Web Search & URL Tool Enhancements**:
  - `ReadUrlTool`: Body limit expanded to 100 MB, output limit to 50 MB, and redirect hops to 50.
  - `WebSearchTool`: Result ceiling expanded to 100 search results across Firecrawl, Perplexity, and Exa.
- **Model Context Protocol (MCP) Scalability**:
  - Uncapped discovery limits (`MAX_DISCOVERED_TOOLS` and `MAX_TOOL_PAGES` to `Int.MAX_VALUE`).
  - Expanded endpoint length limits to 32 KB and Authorization headers to 128 KB.

## [0.8.1] - 2026-09-04

### Added
- Configuration Backup & Restore in Settings:
  - Export and restore platform configurations, customized model parameters, URLs, prompts, and theme preferences via formatted JSON.
  - Integrated with `SecretVault` for secure credential persistence and re-encryption.
  - Interactive UI dialogs for backup export (with one-tap clipboard copy) and validated configuration restore.

## [0.8.0] - 2025-02-17

### Added
- Support for favorites in chat rooms (`is_favorite` flag and Room migration 11 to 12).
- Agent tools per provider profile (native tool calling with OpenAI, Groq, Anthropic, Gemini).
- Web search tool support via Firecrawl, Perplexity, or Exa.
- MCP (Model Context Protocol) Streamable HTTP server integration with bearer token and OAuth authentication.
- Zero-allocation SSE streaming parser (`SseUtils`).
- Edge-to-edge layout support with `WindowInsetsCompat`.
- Automated CI/CD release build pipeline for APK and AAB artifacts.
