# Nexus AI for Android 0.9.66.20 (154) and Windows Gateway 18.1.7

## First launch, plugins and chat

- Restore a backup before the introduction, or choose Free models and review where prompts go. Cancelling first-use consent leaves a fresh install unchanged.
- Use Web Search to manage engines, page reading and crawling. Pausing the group keeps individual choices. Amazon can use public pages without a SerpApi key. Connected searches still need permission.
- Turn on Memory for eligible conversations. Virtual Assist can prepare reminders and follow public topics with separate permission. Open the Home bubble or notification to continue in a saved chat.
- Search Advanced for individual controls, including blur and charts. Find Ultra mode in Settings. Transparent dialogs and inline elements now sample separate backgrounds.
- High through Ultra prefer diagrams and charts for explanations when the available facts support them. Chat also reads compact chart data and supported Mermaid flows, pie charts and single-series plots.

## Windows Gateway and Android controls

- Approve a new phone with a short pairing code. Browse 101 bundled utilities in 14 packs. The Web and PDF tools can install on a paired PC with Docker. Both clients show the same installation state.
- Windows installation, live Docker downloads, hardware blur and phone notification delivery still need device qualification.

## Gateway inference and GitHub checks

- New integration checks default to AI assistance when the selected profile is a recognized Gateway. GitHub API checks still run in the app. The selected model analyzes the available results, and missed checks stay visible. Existing tasks retain their accepted mode.
- Review the model for new messages when a saved chat and profile disagree. Tap the execution label to inspect the provider, model and request. A completed report can contain only application output.
- Enable **Local-only inference** on a compatible Gateway profile to block other model routes. The updated Gateway must verify the local backend and the selected model. GitHub and other authorized online tools can still connect.
- Inspect measured token counts and rates when the backend supplies them. Windows and authenticated connections can show NVIDIA host measurements when available. Shared LAN connections omit host readings. These readings do not establish which model layers ran on the GPU.
- Recover abandoned queue work and report stalled indexing. Requests that may have started stay protected from automatic replay.

## Modular Lite and task recovery

- Start with Modular Lite and add Local AI, Image Studio, Voice, Offline Memory, Document Studio or Maps from Plugin Marketplace. Pause and resume downloads, inspect storage and keep models when removing a companion.
- Review multiple GitHub pull request branches against their own revisions, continue past skipped workflow pages and see verified requirement counts in exported conversations.
- Keep paused decisions separate from failures. Share duplicate Ultra advisory notes once and retain incomplete checks when a provider reaches its output limit.
- Check diagnostic recording before export and inspect sampled Java and native heap use for a recorded run.

Physical device migration, independent plugin inference and the 20-trial completion campaign must pass before Modular Lite can be promoted. GenieX and specialized voice backends still require their compatible builds.

## Virtual Assist highlights

Choose team scores, topic news and neighbourhood updates in Virtual Assist. Open a highlight to start a chat, or dismiss it from Home. Automatic team follows and local searches require separate opt-ins.

Sports and local highlights depend on public sources and can be delayed or incomplete. Team detection covers supported teams only. Live accuracy, background timing and notification delivery still need verification on a physical phone.

## December 25 · Welcome, plugins and Gateway Marketplace

- Restore a backup or turn on a free starter model from Welcome. Browse Advanced by category and adjust Ultra mode from Settings.
- Manage search engines, readers, crawlers and specialist sources under Web Search. Amazon offers public search without an API key and can use an authorized SerpApi connection.
- Enable Memory to recall relevant details across eligible conversations. Virtual Assist can schedule reminders and public follow-up searches, with a briefing in a regular chat.
- Install and verify Gateway web tools from the Windows Marketplace or an authorized Android owner connection. Home separates everyday actions from hardware details.
- Show supported chart data and simple flow diagrams in chat. High through Ultra prefer visual explanations when the evidence supports them.
- Keep the translucent tint when blur is switched off. Paused or overloaded windows use a solid surface for readability.
- Turn specialist access back on in Ultra settings and choose which profiles can make requests. Each profile keeps its own permissions.
- Retry a reminder after making room for it. Chat also accepts standalone timeline and chart data and preserves more words across interrupted replies.
- Virtual Assist keeps a blocked reminder or search available for review. Chat recognizes timeline data that has already been rendered.

Virtual Assist uses Android background scheduling, so delivery times can vary. Search briefings summarize public results and can miss updates. Gateway add-ons need Docker Desktop. Windows installation, physical phone pairing, notifications and live blur performance still need device qualification.

## December 25 · Chat controls and voice setup

- Pull up the message field to see queued prompts. In GitHub chat, typing replaces Workflows with Send in the same spot.
- Reopen pending questions from the preview and review saved choices. Adjust how often Nexus asks in Advanced → Questions. The default is More.
- Choose language support on first use and tap a pack to download it. Speech defaults to 1.0× and keeps your chosen speed. Unread replies have a bright dot after the conversation title until the reply appears on screen.
- Host tests covered the twelve chat interaction scenarios. Physical keyboard and touch behaviour, live voice downloads, microphone input, audio playback and device performance still need on-device verification.

## December 25 · Answer delivery and GitHub recovery

- Explain missing checks and changes to tool access in GitHub chat. An unknown review decision can trigger one live refresh for the same pull request and revisions.
- Keep GitHub review reads tied to the selected revision. Recover verified findings if an answer reaches its length limit and show what remains to be checked.
- Recover long timeline panels locally, bound short Instant follow-ups, preserve continuation boundaries and distinguish visible draws, provider outcomes and GitHub qualification. Fall back to pinned metadata and workflow directory reads when GitHub responses exceed the inspection limit.
- Live provider latency, device frame presentation, process restart and repository-wide GitHub conformance still require qualification on the selected build.

## December 24 · Safer Gateway tools and repaired app parts

- **Changed behavior:** a phone that reaches the Gateway over the network without a key can no longer merge, write or delete. It keeps the reviewed read tools and web search. To allow more, pair the phone, or list the exact tools in `data/tool-access.json`.
- **Changed behavior:** add-on servers no longer receive the Gateway's tokens. An add-on that relied on a key set for the whole PC needs it in its own `env` entry.
- With `confirm_writes`, the Gateway asks for an approval code before each change. This is optional.
- The sign-in to an MCP server also returns from browsers without Auth Tab. Runs longer than an hour keep the processor awake.
- Upgrades from conversation database versions 1 to 9 work. Canceled work stops at 36 places that used to continue.
- App and Gateway files that nothing can reach are gone.

The combined branch of December 24 was checked with host tests, not on a phone. The full Gateway suite of the audit branch was not repeated after its last corrections.

## December 24 · GitHub tasks use the room of the model

- Reviews and CI diagnoses use a larger part of a model whose size is known. How much depends on the level: twice the old size at Balanced, up to four times at Pro and Ultra. Instant and Fast stay as they were. A larger request can cost more.
- A long review no longer ends with "no usable notes". When its notes are full, it answers from them and says what was not read.
- The status of a busy branch reads all checks, also when new ones start meanwhile. It names the checks that failed.
- A question that GitHub has already answered gets that answer again instead of only a refusal.
- A secure connection that breaks before the answer starts no longer ends a saved GitHub task. It continues once.
- When a custom address answers "not found", the chat says whether to check the model name or the address.
- Problem reports name the tool, the step and the cause of each failure. Failures of a search engine are no longer filed as faults of the app.

Checked with host tests, not on a phone.

## December 24 · Sign in to GitHub from the chat

- When GitHub's limit for requests without an account is reached, or GitHub asks for an account, the chat offers "Sign in to GitHub" and "Not now". After you sign in, you return to your chat.
- A GitHub account that is already connected is used as before, and the offer does not appear.
- The Gateway can use a read-only GitHub login for public repository maps when one is configured. The login goes only to GitHub's API, never to file downloads. If GitHub rejects it, the Gateway continues without it.

Checked with host tests and signed-in server runs of the packaged Gateway. The offer in the chat was not tried on a phone.

## December 24 · Tool tests say what only you can change

- The report of a GitHub tool test has a new section, "Steps only you can take". It appears only when the run shows a reason.
- It warns when your GitHub sign-in can do more than a repository chat needs, such as delete repositories.
- It says when the test read another branch than the one your app was built from, how many checks need a Gateway, and when app logs were off although a check failed.
- For development: the Gateway check on macOS needs one machine instead of two.

Checked with host tests. Not checked on a phone.

## December 24 · Ultra works wider, with fewer helpers

- Ultra searches up to four topics side by side and opens up to twelve pages at once. PRO searches one topic at a time and opens four pages. Each topic asks two engines, so Ultra sends no more search requests than PRO.
- Ultra uses only the helpers a request needs: none for an easy request, one for a single question with sources, and two for larger work. There are never more than two. They read at most the two latest exchanges, and they think briefly where the model allows it.
- The answer appears right away and is checked while you read. A wrong passage is corrected in place. This now covers code, documents and reasoning as well as research. Strict formats, health questions and voice replies keep their earlier path.
- Ultra stops opening pages when the answer has enough. For a single question, PRO and Extra High do the same.

In a simulation with equal delays, Ultra gathered five topics in 0.8 seconds where PRO gathered three in 1.4 seconds, with the same number of search requests. Answer quality, token use and speed with live models were not measured.

## December 24 · Accurate GitHub tool tests

- When a CI job fails, the app names the lines that the failed step printed. A setting such as `digest-mismatch: error` is no longer taken for the cause.
- The tool test counts a check as passed only when the result shows it. An unfinished file comparison names files that it confirmed, map questions start at a symbol that is really called, and "not found or not visible" is listed as "No clear answer".
- The test report uses the numbers of the run: calls used, checks left out and the phone's own repository map. It also names the failing checks of your repository.
- Long saved results keep every state, number and link complete, or mark it as left out. Saved reviews open in far fewer pages.
- The tool test does less work between two reads. Each result is still saved at once.

Checked with host tests and one simulated tool test. The shorter time was not measured on a phone.

## December 24 · Higher levels find more sources and context

- From High up, a short question about a person or an event also gets background: what happened, when and what came before or after. Instant and Fast keep the short answer, and "answer in one sentence" still works at every level.
- High, Extra High, Pro and Ultra ask every working search engine and look for missing topics, even when Instant already saved a few results for the same question.
- An extra search in Pro adds to the sources already found. The answer is then rewritten with the new sources before its last check. Earlier, the new sources could be lost.
- Ultra's helper models can point at a missing topic from a fixed list, and the app searches for it before the answer is written. Research questions in Ultra now get a check like in Pro.
- Links in an answer are compared with the sources that were found. A miscopied address is corrected. An address that was never seen is removed and its text stays.
- Source lists show which pages were opened and which are only search previews, so the answer no longer spends its space on that.
- When a page cannot be reached, Jina Reader gets one attempt from High up, only if you turned it on for that chat. Pages that refuse access are never opened this way.
- Share buttons, archive photo captions and similar clutter no longer fill the page excerpts.
- Instant can reach a fourth search engine when the first three fail.
- A model that only has thinking on or off now says so in the status line. Its levels differ by searches, pages and checks.

High and above take longer because they search and read more. This was checked with host tests, not on a phone or with live providers.

## December 24 · Summaries while a task runs

- An answer that takes several steps now starts with a short text that names your request and what happens first.
- Each preview row is one task. Searching and reading are separate rows, and a row still opens the same timeline when you tap it.
- After about three finished tasks, a summary of two to five lines says what was found so far.
- Your selected model writes up to four of these summaries for each answer. Each one is a small extra request to your provider. The app writes them itself, without a request, in GitHub tasks, Instant answers and Privacy Mode, and for free, on-device and local-network models.
- The active row shows its moving gradient again, and finished rows turn dark grey.

Checked with host tests. The wording of live models and the extra token use were not measured.

## December 24 · GitHub tasks that keep their answers

- A tool test without a Gateway can finish. Checks that run only on a Gateway are listed as "Not run" with the reason and never count as passed.
- The tool test no longer asks for the same tool details before every read, and it reads one following page of each list instead of all of them.
- Lists that change while they are read, such as issues and checks, no longer block the result.
- A repository status includes the review decision of large pull requests after the first read. The names of thousands of changed files are no longer loaded only to count them.
- Statements about a finished CI job stay valid while the answer is written. The lines that a failed step printed last are now part of its excerpt, so the cause is visible.
- "Review branch" on the default branch compares it with the state before its latest change and says so. To use another base, send `Baseline: <commit, tag or branch>`.
- Questions to the phone's repository map reuse a search index that is completed step by step, instead of starting it again each time.

Engine 28 was checked with host tests, not on a phone or with live providers. At Deep, Pro and Ultra a GitHub task can send more tokens per request.
Engine 27 was checked with host tests and a private replay of four recorded GitHub tasks. The shorter runs were not measured on a phone or with live providers.

## December 24 · Combined answers that arrive

- A finished Combined answer is no longer marked as failed because it uses its own words. The app checks whether the answer deals with the replies, and names the reason in one sentence when it does not.
- The answer is ready sooner after its last word. The app saves only the newest draft and does each comparison once.
- When a model no longer exists, the merge starts without it as soon as at least two replies are complete. The answer names the models that gave no reply.
- "Model not available" now tells you which profile needs another model.
- Contributors get the full output length of the Combined plan, so long replies need fewer extra requests.
- The merging model reads each reply once instead of twice.
- A wrong source number inside a reply no longer discards the finished text.
- Automatic issue reports leave out models that a provider removed, a Gateway that is not running and pull requests that changed while they were read.

Engine 26 was checked with host tests and a private replay of one recorded Combined turn. The shorter wait, the larger reply allowance and the merge without a tap were not measured on a phone or with live providers.

## December 23 · Privacy Mode and GitHub tasks that finish

- Passwords and other credentials are hidden from the AI only in Privacy Mode. In every other chat the AI reads tool results, code and logs exactly, so a file that mentions `password: String` is no longer blanked out. The app's own GitHub sign-in is always removed, and issue reports and diagnostics keep their masking.
- Gateway chats, Gateway jobs and the short progress lines follow the same rule. The Gateway removes only its own sign-ins, and still checks commits for credentials before publishing them. This needs the updated Gateway on your computer.
- Privacy Mode is available in Single, Multi and Combined chats. Combined now works in Privacy Mode: every contribution and the merge send masked text, and the answer is restored on your device. GitHub and Research can no longer switch it on.
- Private text inside structured prompts and local tool receipts is now masked reliably next to line breaks and quotes.
- Private Combined chats use local masking only. They do not add a provider's zero-retention routing and do not open web pages to verify the answer.
- GitHub tasks no longer stop because a saved log mentions a credential.
- Read-only GitHub audits use tool details the app already holds instead of looking them up before each check. Very long histories are sampled, and the report says what remains.
- Tool order stays the same between AI requests, which helps providers reuse cached input.
- Paused, rate-limited and unfinished GitHub tasks now say so instead of showing a general failure.

Engine 22 stage 1 was checked with host tests and a simulated GitHub audit. Handset completion rate, latency and cached-token savings are not measured.

## December 23 · Clearer task previews

- Each task has one row with an animated icon and a short text that changes as the work moves on. Finished tasks keep a grey icon that shows what kind of work it was.
- Tap a row to open its timeline: every step in order, with its duration, attempts and any failure. You can keep reading earlier steps while the task continues.
- Finished tasks with published findings get a short summary.
- Ordinary, GitHub, Gateway, Research, Multi and Combined chats now show progress the same way.

Engine 24 was checked with host tests. Frame rate, battery use and TalkBack speech were not measured on a phone.

## December 23 · Tasks that finish what they started

- Repository status now finishes on projects with hundreds of checks. Its own readings stay valid until the collection is complete, and the report states the period it covers.
- A lost connection no longer uses up a GitHub task. The app waits for a working network and continues, or keeps the task's saved wait.
- Pull request reviews keep the review decision when a project has many checks.
- GitHub tasks and chats that need a tool can start on a hosted model whose size is unknown or was last checked more than an hour ago.
- When your OpenRouter privacy, guardrail or provider settings exclude a model, the app says so instead of asking you to check the model ID.
- When no search engine answers, the result says which ones refused and whether another engine can take over.
- Automatic issue reports contain only failures of the app itself. Pages, search engines and connections that failed elsewhere, and settings you can change, stay in your local diagnostics. You can still report them yourself.

Engine 23 was checked with host tests, including a replay of the 999-check status run. Lost connections, website refusals and search failures were not reproduced on a phone.

## December 23 · Faster first answers

Research answers with source support now appear while the optional check runs. If the check finds a mistake, the answer is replaced in place and marked as corrected. Answers without enough evidence, health decisions, fixed formats and spoken replies still wait for the check. Ultra no longer waits out a slow advisor once another has finished. Instant asks a second search provider when the first is slow, which can use an extra paid search. Timing on a live provider and a physical device remains pending.

## December 22 · GitHub verification

GitHub audits now follow the open PR revision and show when merge rules have been retrieved. The Gateway splits large workflow histories into date ranges and retries interrupted pages. A merge needs independent confirmation from the pull request and target branch.

This candidate also includes search recovery, simpler error messages and Ultra workspace tests. Live verification of large workflow histories, merge readback and Windows Gateway restart remains pending.

## December 21 · Modular Lite candidate

Modular Lite Android integration, physical inference, migration, performance targets and signed publication remain unverified. Image Studio and Document Studio have independent companion packages; other plugins require matching-version splits. The signed modular workflow requires a matching physical smoke receipt.

## December 20 · Historical scan findings

Record exact commit, path, rule and line exceptions for the reviewed synthetic Stripe fixture and Git/SHA-256 digests. Other findings remain subject to the full-history scan.

## December 20 · Tool default regression

Update the platform default regression test for unlimited tool calls. Explicit user limits remain enforced.

## December 20 · Tool execution and intelligence

GitHub tool calls default to unlimited authorized execution. Explicit request and conversation limits, permissions and deadlines remain in effect. Schema discovery hands off to executable operations, and ordinary context planning can use available output headroom. Regression tests are included. Android qualification remains pending. The release scope also includes 102 inherited changed paths previously omitted from its exact-path inventory.

## December 20 · Combined diagnostic recovery

- Allow append-enabled contributors to fit a useful response within the available context when the user has no explicit output cap. Bound repeated reasoning-only output and keep continuation tool-free.
- Classify a current provider HTTP 410 as a retired endpoint, retain the route block until explicit recheck, and permit an eligible accepted writer to be considered.

Regression source is included. Live-provider behavior and full exact-head Android and release qualification remain subject to the existing gates.

## December 20 · Interrupted delivery and tool ownership

Disclose the five exact Android source and regression paths for bounded interrupted reply delivery, local-owner startup restoration and cross-exchange tool result ownership.

The December 20 interrupted-reply and tool ownership paths are scoped candidate changes only. Full integrated Android tests, current architecture replay, physical-device recovery and signed publication remain unqualified.

## December 20 · Instant–Pro evidence and request reliability

- Reserve useful search evidence before optional conversation history consumes the working context. Preserve required history, explicit answer length and existing authorization limits.
- Give acquisition one shared deadline while keeping individual query timeouts separate. Fresh presets allow 3, 6, 30, 60 and 120 seconds across Instant through Pro; focused questions can finish earlier. Timeouts retain useful sources and disclose remaining gaps.
- Keep private planning formats separate from final-answer instructions, use supported strict schemas, and build fresh helper messages from the selected text while preserving local-only restrictions. This adds no multi-stage claim verifier.
- Give each private helper one bounded evidence view. The same view is used for request admission and dispatch, while the answer keeps its selected sources.
- Bind permitted OpenRouter session affinity to the selected mode and routing objective, preserving the selected model, privacy settings and manual provider choices.
- Require supported parameters by default on automatic OpenRouter routes. Preserve nullable model capabilities and reserve visible output for exact Anthropic models that advertise a reasoning token budget, rebounding after context adjustments. Other models keep their supported controls; provider effectiveness remains separately observed.
- Retain source/span identity and compare complete selected records with the final serialized writer request. Diagnostics distinguish source preparation, serialization and actual transmission without retaining source text in the receipt.
- Preserve exact provider-reported charges separately from token-price estimates, including missing or conflicting retry charges. Distinguish input-to-model receipt, measured answer draw, successful run end and unsuccessful terminal duration.

These changes have focused source-bound regression coverage. Live quality and latency improvements, the complete latest APK/device study and held-out preset qualification require their own execution evidence.

## December 20 · Privacy Mode and Temporary Chat

- Choose Privacy Mode above Send at the bottom right. Privacy Options groups common switches and keeps provider details inside an expandable section. A saved private conversation stays locked when you change defaults or switch profiles.
- Temporary Chat controls deletion. Select both options to get private sending and temporary storage. Saved private chats keep their local transcript until you delete them.
- OpenRouter checks use the normal profile key without changing your account. When the check is unavailable, private text still uses local masking. A provider may retain masked text. Connected tools, research, delegation and attachments remain off in private text chats.
- Routine diagnostics for private and temporary chats omit conversation content. A full forensic export requires a separate review and can reveal the original text.
- Private Gateway chat requires matching Android and Gateway builds. Live provider settings, physical Android behavior and Windows inference still need hands-on verification. Previously shared diagnostic archives cannot be recalled.

## December 19 · Comparison recovery and intelligence diagnostics

- Interaction reviews start with a file inventory. If a large response fails, the reviewer can traverse changed directories at the saved revisions. Partial observations keep their scope and outstanding criteria.
- Simple factual questions use smaller review budgets. Research can reuse eligible public evidence within the same project when memory and route permissions allow. Clearing memory invalidates pending reuse.
- ULTRA remains off by default. AI Profile Settings can assign specialists or use the selected profile. Independent checks still require independent reviewers.
- The Status dashboard separates measured work from missing usage. Diagnostic exports report whether critical logs and invocation records are readable.
- The optional Gateway mirror comparison requires an authorized local checkout and explicit server enablement. It does not fetch missing objects.
- These are candidate changes. Test Android installation, private Gateway access, signed upgrades and local inference on supported hardware before release. The host trials do not establish live latency improvements or device readiness.

## December 19 · ULTRA, research and response controls

- Assign a planner, analyst and critic in AI Profile Settings. ULTRA checks model access and spending limits before dispatch and sends specialist findings to the primary model for synthesis.
- Tap a response to reveal actions, select text to highlight it and choose whether to export the visible chart data or all rows. Private and temporary highlights stay in memory.
- Preserve partial responses after a stream interruption. When a search budget runs out, use the evidence already collected. GitHub checks keep track of which revision and pages they cover.
- Show queued work during Gateway model loading and restore the remaining wait after a restart. Voice replies now recognize French and Portuguese prompts.

Android device testing, live provider checks and Windows installation and update testing remain open. The Gateway 20 qualification ledger still requires ten scenario passes. The Windows release candidate remains 18.1.6.

## Adaptive execution and research follow-up

Retain tool and research evidence, deduplicate repeated acquisition, report unavailable connections, preserve composer and activity previews, and repair offline GitHub benchmark fixtures. The scoped release inventory includes the exact related source, test and documentation paths. Hosted CI, device interaction, live providers and signed publication remain unqualified.

## Gateway Exclusive V2 development

Add opt-in exclusive text execution, durable policy and invocation receipts,
safe recovery before physical inference, and a 37-item qualification report.
Gateway 20 exclusive autonomy and Windows/Android release certification remain
incomplete. The existing Gateway 18 release and hybrid behavior remain unchanged.

## December 14 chat controls and recovery

Keep the themed editing slider and the hardware-keyboard settings dialog. Allow a return to profile defaults, show each selected profile, retain partial retrieval outcomes, and report GitHub requirements separately from API activity. Match the saved attempt before allowing recovery.

Include the December 14 choice receipts, scoped GitHub tool access, grouped issue reports, Gateway queue and chat updates, restore-first onboarding, voice setup and related host tests and design records.

The December 14 chat and recovery changes have scoped host coverage. Android assembly, device interaction, live provider behavior and end-to-end recovery remain unverified for this patch.

## December 13 Crawler Intelligence

Add dedicated Crawler Intelligence profiles, independent Fast/Adaptive/Deep processing, shared eight acquisition workers and two inference slots, HTTP-aware source and semantic caches, durable USD 0.50 research-request reservations, original-operation recovery, source-grounded comparisons, settings/progress/source views and matched synthetic validation. Managed companion acquisition avoids duplicate AI processing.

Retain stable capture identifiers and timestamps across restarts, isolate findings per job, and apply HTTP cache rules to search-stage and completed-job reuse. Duplicate saved-profile identities are shown as unavailable and cannot silently select another Gateway.

Bind remote crawler reuse to the current MCP configuration and credential revision, including after a resolver restart. Keep pending or failed crawler metadata out of completed page evidence. Negotiate the exact crawler policy-field reporting capability before submitting approved diagnostics to older servers.

Repair the observed early Android regression fixtures while retaining receipt, privacy, routing and caption assertions. Fresh user stops now block receipt-based success; explicit reasoning ON/OFF retains precedence; Gemini reserves only admitted thinking controls. The source-bound repair inventory records local coverage and the remaining hosted Android gates.

Crawler Intelligence has source-bound JVM/Python and synthetic matched-corpus evidence. These tests do not establish live model accuracy, provider latency or paid-provider bills, physical handset behavior, native GPU scheduling, full Android/Compose/Hilt execution or signed publication. Exact-source hosted workflows, independent main checks and verified release artifacts remain required.

See `docs/repairs/crawler-ai-workforce-2026-12-13.md` for the requirement map, retained test evidence and configuration boundaries.

The history-scan repair classifies five exact public metadata declarations using their source roles and narrowly bound scanner exceptions. Additional credential-substitution and path controls retain secret detection; repository history and the default scanner rules remain intact. See `docs/repairs/secret-history-release-153-2026-12-13.json` for the classification evidence and its limits. Gateway CI fixtures now include the enabled local retrieval capability, and the delegate regression harness executes both production function definitions. The 92-test followup retains complete response parity, route denial checks and package hash validation.

## December 13 retrieval intelligence

- Assign a dedicated saved retrieval profile to Web Search, URL reading and file reading; the generic crawler path remains available when the dedicated Crawler Intelligence owner is disabled. New defaults are Gateway, no fallback, Adaptive, eight acquisition workers, two requested inference slots, 100 maximum pages, USD 0.50 cloud inference budget, caching and verification. Existing explicit limits and disabled grants remain intact.
- Coordinate query planning, source fusion, semantic reranking, passage extraction, claim checks and gap resolution with bounded logical workers. The active chat retains final-answer ownership. Preserve source citations, unknown freshness and same-model verification distinctions.
- Reserve every physical helper attempt, including retries, against shared durable turn accounting. Unknown costs fail cloud admission; uncertain outcomes keep their reservation. Profile/permission changes revoke access rather than silently selecting another model.
- Require the new Gateway local-route capability before classifying inference as local, enforce loopback exact-model GGUF serving without proxy/redirect escape, and route retrieval/review through the existing qualified background/verification scheduler.
- Repair cache freshness for identical refetches, preserve immutable capture identities, apply live reader authorization, and expose progress from execution receipts even when display output is clipped. Compare actual exported trial receipts with unknown measurements retained.

Retrieval Intelligence host and Gateway regression checks establish the recorded source-bound policy behavior only. Live provider quality, comparative cost savings, physical-device throughput and two-slot backend performance require actual matched trial receipts; requested concurrency and missing usage are never counted as measured results. Older Gateways without the enforced retrieval_local_only capability cannot qualify as the default zero-cloud-cost retrieval route.

## December 13 intelligence recovery and delivery

Add bounded diagnostic processing and explicit privacy authority, trusted read-member recovery, original/current attempt lineage, fenced Gateway capability waits, scoped answer-delivery recovery, typed microphone recovery, recurrence observations and matched qualification manifests.

The December 13 intelligence recovery and delivery patch retains scoped JVM/Python fault-injection evidence. These tests do not qualify physical ASUS Android 16 microphone or heap behavior, the actual Windows Gateway, real provider recovery, Room power-loss semantics or rendered background delivery. All 42 requirements retain independent implementation, canonical Android, target-device and publication states; administrative issue closure is not repair qualification.


## December 13 open-issue repairs (#3739–#3754)

The latest PR branch repairs approved-read search composition, progress-only answer completion, microphone permission loss during input silencing, allocation pressure in privacy callbacks and diagnostic redaction, and stale Gateway capability observations after an explicit recheck. The issue owner requested closure after concrete action; closure is not device or release qualification. See `docs/repairs/open-issues-3739-3754-2026-12-13.md` for the per-issue map, observed host checks and limits.

The scope inventory also includes the exact thirty-two startup-screen source/test/evidence paths introduced by commit `39a5dfdaa65fe62572723a5ecf5ea5d938aa4304`. Existing Room, ViewModel, Compose, benchmark and full Android qualification boundaries remain unchanged.


## December 13 open-issue repairs on draft PR #2651

- Preserve the original answer until a private rewrite completes and satisfies its output contract. Retain typed answer failures, original causal evidence, and per-call authorization-denial receipts without inventing dispatch or retry authority.
- Negotiate the separate `ANSWER_VALIDATION_CAUSES_V1` reporter capability before submitting approved payloads with new answer-failure codes. The receiver changes must be deployed before those reports can be sent; established reports retain their compatibility.
- Recover exact catalog selections bound to the current issued inventory, offer guarded live page-one issue-inventory proposals for missing continuations, and separate URL-reader retry policy from actual response-body evidence.
- Keep explicit action-based issue resolution alongside latest-branch placement instructions, preserving the full accepted request and any additional closure restrictions.

The [66-issue action record](docs/repairs/open-issues-2026-12-13.md) distinguishes new repairs, verified existing behavior, intentional guards, and unavailable historical causes. Action-based issue closure does not establish release, full Android/device, or live-provider qualification. Existing scoped limitations and publication gates remain authoritative.

## December 13 Instant–PRO release-scope reconciliation

- Explicitly reconcile the 78 existing files from the December 12 authorized Instant–PRO effective-execution implementation: accepted policy and checkpoint lineage, reasoning permission and applied controls, evidence acquisition, profile routing, benchmark observations, focused tests and scoped validation receipts. Every added path is exact and unchanged from the reviewed implementation revision ff05f217; this scope correction does not qualify its behavior.

The December 12 Instant–PRO effective-execution host receipts describe their recorded source and boundary ports only. The 78-path scope reconciliation is not acceptance or a fresh test run. Full Android integration, matched live-provider quality, physical-device replays, benchmark acceptance, all applicable diagnostic requirements and exact-head signed publication remain unqualified until the corresponding gates actually pass.

## December 12 Adaptive qualification follow-through

- Add Finish now and Think deeper for an accepted, persisted single-profile
  STANDARD run on a supported prose route. Exact owned revisions retain current
  privacy and authorization, original limits and unfinished obligations. One
  no-tools review may follow a validated original answer; refusal or timeout
  preserves that answer. Excluded modes and complete Android integration remain
  unqualified.
- Preserve explicit conversation effort across settings-first imports and later
  conversation restoration using stable identities. Retain newer deferred
  choices, reject ambiguous ownership, fence deletion and reused IDs, and keep
  unknown future values dormant. Existing accepted runs are unchanged.
- Bind Android Research optional planning and reader concurrency to the accepted
  effort in its durable root ledger. Required sources, verification, final-answer
  reserves, deadlines and configured hard ceilings remain authoritative.
- Let installed-Windows smoke validation use the existing bounded idle-stop
  operation for a confirmed busy refusal, while keeping uncertain outcomes and
  unrelated errors non-retryable. Keep read-only publication review independent
  of server-only diagnostic imports; runtime diagnostic availability is still
  checked before a journal write.
- Retain a bounded metadata-only JVM index rejection report with exact failed
  table counts and unchanged admission limits. This diagnoses a remaining
  hosted-index failure; it does not establish that the full index now fits.

Focused preference restore and Research policy tests pass with behavioral failing
controls. Full Android compilation, complete backup transactions, native Windows,
live providers and physical-device acceptance remain separately required. All
fifteen Adaptive acceptance items and the coordinated signed-publication hold
remain open. Historical CI and fixture receipts do not qualify this final
combined candidate.

## December 12 publication ownership recovery

- Repair native GitHub publication recovery by releasing definitively rejected saved admissions without jobs or observed terminal jobs, and normalize same-repository owner-qualified pull-request heads for conflict checks. Preserve unknown-outcome fences, active-job ownership, fork distinction, branch case and actual request arguments.

The December 12 publication-ownership repair has portable gate/route JVM regressions and reviewed caller wiring. Host canonical and Gateway regressions do not qualify full Android compilation or Room integration, physical process recovery, simultaneous live GitHub writes, native Windows behavior or signed publication. Historical runs retain their original source identities and counts; later reruns are not added to overlapping totals.

## December 12 issue recovery and qualification follow-up

- Filter recognized credentials from Android model responses and Gateway tool, agent and replay results. Recheck the managed GitHub credential policy across queued actions and completed batch reads.

- Credential filtering covers recognized fields, patterns and configured Gateway values. Previously stored records are filtered at the covered replay boundaries. Managed host suspension does not revoke a token at its provider or recall an in-flight request.

- Correct exact URL-origin denial and cooldown caching, endpoint-bound GitHub transport admission, typed HTTP and quota failures, and native-receipt pagination restarts. Add source-bound saved-page, quota, voice and transport regressions and record action-taken closure of the sixteen December 12 issue reports with their external and device limits.

- Bind development-environment preparation concurrency to the exact candidate head, profile and recipe so a delayed older recipe cannot replace a different pending candidate. Preserve bounded same-candidate deduplication, exact checkout, offline execution and artifact identities; add out-of-order admission controls.

- Integrate optional Windows service supervision through the existing runtime owner, protected Gateway-owned MCP settings, exact-approval merge-queue submission with destination confirmation, locally reviewed private-package administration, and request-time Android helper/reviewer grant, profile, memory and destination checks. Preserve separate advice and read consent and all live-environment qualification limits.

The December 12 issue and CI follow-up records corrective or verification action, not restoration of provider quota, device DNS or Android audio focus. Its historical host cases and modeled development-job admission do not establish current Android/device execution, complete integration acceptance or signed publication.

The December 12 service, protected-key, package, merge-queue and inference-admission additions have scoped host evidence. Windows service registration, drain/reboot/uninstall, native DPAPI, live protected queues and private-package authority/retention, real Android/provider execution and signed assets require their corresponding live environments. Service registration and installer scripts are not qualified by the retained host receipts.

- Add repository publication reservations shared by configured Android native GitHub writes and engineering publication through the same Gateway. Bind attempts to their original owner and target, retain uncertain outcomes, prevent delayed acquisition from reviving withdrawn attempts, and support exact local operator reconciliation.

The December 12 shared-publication control coordinates one configured Gateway and reserves the entire GitHub host/repository; separate installations and Android sessions without a configured Gateway remain independent. Configured phones require compatible Gateway support. Scoped SQLite and JVM policy evidence does not qualify Android HTTP transport, physical process-death recovery or simultaneous live GitHub writes. Local operator reconciliation retires only an exactly reviewed reservation and does not clear the Android execution journal.

## December 12 integrated controls, offline graphs and schedules

- Restore an encrypted, owner-bound saved task graph after repository recreation and show it as historical while disconnected. Omitted details stay visible; saved state grants no current CI, acceptance or action authority.
- Add durable Pause, Keep running and Resume with one pending-decisions interface. Preserve original work, deadline and budgets; uncertain writes, delegated work and unfinished validation resources prevent false pause confirmation.
- Refresh Android control eligibility from the exact current observation, expire it locally and invalidate it on network loss. Keep automatic polling resource-aware and explicit controls immediate.
- Schedule authorized PR watches, repository health checks, dependency/security monitoring, metadata triage and approved tests/benchmarks through the existing operator scheduler. Preserve current account/source access, bounded encrypted receipts and physical validation ownership.
- Retain authenticated prior restrictions through recovery and paused follow-ups. Prevent deleting an instruction source needed by active accepted work, and authenticate the scheduler's complete startup import closure.

The third December 12 feature batch identifies 262 of 400 implementations, with 138 still partial and 11 of 18 recorded mandatory scenario passes. Its source-bound host evidence does not qualify full Android/Room/Hilt/Compose, physical process death or sleep, real Docker isolation, installed Windows behavior, live authorized GitHub mutations, current-head CI, signed release or publication.

## December 12 remaining-feature implementation

Gateway now supports source-bound syntax edits across multiple files and selects
affected tests using repository dependencies and available compiler evidence.
Concurrent validation shares measured CPU and RAM reservations, with lower-priority
background allocations and ownership retained until container retirement. Failed
read-only HTTP worker processes can recover without replaying mutations.

Android engineering activity uses bounded 200-event pages with offline history
navigation, accurate unread totals and per-request observer coordination. Issue
intelligence retains scoped inventories across restart, extracts reported
acceptance criteria and generates resolution drafts from revalidated source,
published change and test receipts.

The December 12 remaining-feature batch identifies 241 of 400 implementations, with 159 still partial. Its host cases and existing recorded 11/18 scenario passes do not establish full Android/Windows runtime qualification, current-head CI or publication.

Implementation and execution boundaries are recorded in
[the remaining-feature checkpoint](docs/repairs/gateway20-remaining-features-2026-12-12.md).

- Preserve the explicitly selected Combined participant cohort in compound requests without expanding profile authority; disclose the exact production source path. The standalone source harness is not Android or provider qualification.

## December 11 intelligence design and Suite 19

- Select the next tool offers from the accepted workflow state, preserve issued source/session/job identities, and retire acquisition only after a consistent complete acceptance ledger. Pending uncertain writes continue through reconciliation.
- Persist requested final-answer formats across continuation, ground exact public fields in current eligible receipts, and apply narrow deterministic finite-answer verification. A failed or unchanged repair retains its measured outcome.
- Introduce Suite 19 box-label and rain controls while preserving Suite 17/18 prompts and grades. Keep argument validity, workflow order, actual execution and final-answer compliance independent, and show score denominators.
- Explain saved reasoning settings, serialized controls, route capabilities and observed provider evidence separately. Controlled repeats use the user's saved setting; they do not switch reasoning on implicitly.
- Record enclosing timing spans and detailed interval unions, expose unattributed time and report efficiency alongside valid output. Label raw fixtures, assisted fixtures, production and device evidence separately.
- Bind comparisons, Quick retest reuse and schema caches to their actual policy/source identities. Keep original failure records as regression fixtures without turning fixture success into a live-provider score.
- Verify recorded execution hashes before reusing architecture evidence. A hash-only refresh cannot manufacture a new pass, and reruns preserve immutable receipts.
- Allow an explicitly resumed Gateway action to retry when a durable local admission receipt proves it never reached MCP dispatch. Preserve unknown-write fences and original action identities, including across legacy journal migration.

The December 11 intelligence design has source-bound host and scoped JVM regression evidence. Suite 19 grading, workflow projection, output contracts and reasoning/timing diagnostics do not establish fresh live-model accuracy, physical-device behavior, all mandatory Gateway scenarios, exact-head CI success or signed publication; historical Suite 17/18 outcomes remain unchanged.

Implementation and exact validation scope: [December 11 intelligence design](docs/repairs/intelligence-design-28-2026-12-11.md). Existing coordinated release conditions remain in force.

## Gateway 20 qualification

Gateway 20 and GitHub Intelligence Engine 10 have 400 identified implementations, with seven mandatory end-to-end scenarios still outstanding and eleven historical passes requiring candidate-specific qualification. The scoped Android and Gateway version declarations do not qualify those architecture generations for publication.

Engineering job status now reports time spent waiting for an eligible worker and time spent executing each phase. A recovered lease records only the work performed by its new owner.

## Gateway regression qualification

- Make the signed MCP held-session catalogue expiry regression use explicitly aged evidence instead of relying on monotonic clock resolution between adjacent calls; preserve positive dispatch and revoked-configuration assertions. No production authentication or freshness policy is relaxed.

## Adaptive Intelligence (partial implementation)

- Stop optional Local Assist record and passage chunk traversal once the accepted effort window or physical attempt allowance is exhausted. Preserve validated evidence and exact unprocessed identifiers in bounded receipts; do not change acquisition, permissions, hard caps, or mandatory work. Actual JVM/Android qualification remains outstanding.

- Protect a complete first Combined writer input/output allocation before reserving input for a later pass under a tight accepted total-token ceiling. Preserve the accepted output guidance, mandatory work, existing hard caps and frozen plan semantics; hosted integration and all fifteen Adaptive Intelligence acceptance items remain unqualified.

- Disclose the thirteen exact reviewed Adaptive Intelligence source, test and ledger paths; restrict optional Claude adaptive effort to native HTTPS Messages API bases with default/TLS port and no encoded/custom path, userinfo, query or fragment. Existing explicit controls, schemas and hard caps retain precedence; regression source does not establish live-provider behavior.
- The December 9 Adaptive Intelligence Instant–Pro request is incomplete: shared composer, timing estimates, lifecycle, optional assistance and provider-specific controls have partial implementation only. Finish now, Think deeper, universal recovery, authorized routing, matched benchmarks and exact Android, Windows, live-provider and physical-device qualification remain outstanding; no signed release is authorized until all fifteen acceptance items and the coordinated release gates pass.

## Targeted benchmark workload retest

- Retest only positively unstarted Standard workloads blocked by retained readiness evidence, with fresh readiness and request identities. Prior results remain unchanged; targeted diagnostics are excluded from ranking and Quick Retest setup reuse. Initially scoped to the existing remote capability-readiness routes; hosted regression, device and live-provider qualification remain required.

## Benchmark visible-answer qualification and assisted recovery

- Record repeated client native allocator observations and separate Java/native heap peaks and counts from client and isolated-worker PSS. Preserve unknown legacy values and retain the associated mixed-observation regression. Hosted regression execution and physical-device memory qualification remain outstanding.
- Benchmark client native allocator bytes are not total native PSS or isolated-worker heap; physical handset memory measurements and the December 7 fifty-item acceptance remain unverified.

- Retain every positively retired readiness attempt and its measured cost; perform at most three independent allowance adjustments within the original configured ceiling. Quick retests remain single-canary and scored answers are never replayed or regraded.
- Revoke retained setup after a scored visible-answer cutoff; expose workload-specific readiness blockers and exact per-probe allowance evidence.
- Report positive reasoning usage despite serialized disable only for uniquely attributed terminal provider rounds. Zero usage and missing identity do not establish effective reasoning settings.
- In the assisted fixture lane, explain action-inapplicable, missing and mismatched declared fields without rewriting tool calls, granting authorization, exposing argument values or changing strict-lane feedback.

Regression tests are added; exact-head hosted compilation and tests, live provider qualification, device checks and signed publication remain unverified. This is a partial implementation of the December 7 benchmark repair request, not evidence that all 50 recommendations are complete.

### Existing scoped limitations

- Issue closure is action-taken intake disposition only. Provider billing/reachability and evidence-limited historical runs are not certified fixed; the enlarged writer-handoff regression and exact-head release qualification require hosted rerun.

## Task continuity, recovery and retained artifacts

- Bind accepted objectives, descendant requests and invocation accounting to their original task. Apply explicit tool, search and browsing exclusions at provider preparation and native tool admission, and carry the current requested response detail into supported answer policies.
- Preserve historical Combined v4 policies and frozen input bytes during recovery while checking newly prepared v5 policies exactly. Retain archived response bodies when playback metadata changes and keep current instructions stronger than retrieved memory.
- Add research source requirements, replay metadata, source-diversity planning and bounded plan narrowing. Project the accepted scope into new delivery preparation while preserving frozen writers, and expose recovery guidance for newer stored schemas without rewriting those records.
- Revalidate selected connected-memory consent, scope, connector access and provider authority at physical dispatch, including revoke/regrant changes while queued. Add paged artifact history with original task attribution, current privacy checks and manifest-digest verification before opening a saved reference.
- Retain observed voice playback progress on the original message and report conversation-deletion outcomes by cleanup owner. Keep generation completion, playback acknowledgement and incomplete cleanup distinguishable.
- Add delegated-worker input, evidence, stopping and disagreement contracts, recoverable scheduled publications, and resumable Gateway output downloads. Keep partial exports bound to the original job, artifact, account and conversation, and revalidate access before destination writing.
- Record the first admitted GitHub source finding and changed persisted criterion states as separate typed diagnostic observations. Use monotonic clocks within the matching process and run; show absent or unavailable timing explicitly. Add observer-only policy comparisons and lexical architecture checks while retaining the finite inventory of existing reverse dependencies.

Implementation, source-bound regressions and remaining work: [Intelligence continuation record](docs/repairs/intelligence-completion-2026-12-06-task.json). The IE-001 through IE-300 reconciliation retains concrete production gaps as well as independent qualification stages. This draft continuation does not establish completion of every requirement, comparative model quality, or full acceptance. Useful-finding and criterion telemetry currently covers the GitHub owners; other adapters require their own admitted observations.

Current-head Android compilation, Room and Compose regressions, device behavior, live-provider quality, Windows-to-phone operation and signed publication retain their existing gates. Portable fixtures establish only their recorded source and boundary coverage. Unified Reliability v2 is not complete; the release remains scoped, with its version, release base, required workflows and qualification limitations preserved.

## Reviewed intelligence continuation and native conversation visuals

- Integrate accepted objective and attempt lineage, current response-detail precedence, local-memory fallback, reviewed research-question narrowing and schema recovery, Gateway artifact/schedule/worker contracts, bound voice playback receipts, privacy deletion outcomes and diagnostic interval coverage.
- Elect viable Combined writers from accepted participants using durable route health and provider cooldowns. Prepare complete envelopes before larger-context selection, retain explicit primary choices, and use current configured prices only to break comparable observed-delivery ties. An off-by-default majority option seals the completed contribution set and visibly discloses its limits.
- Present known data through the existing native answer renderer: responsive metric and overview cards, signed comparison bars, distribution bars, and compact tables with captions, units, notes and source links. Preserve unknown values, exact accessible text, plain-text requests, readable copy/export and speech fallback. Partial or invalid visual blocks retain ordinary code fallback.
- Repair saved-tool discovery and retained-source recovery, preserve current-head merge conflicts when other health evidence is incomplete, reduce repeated research-source hashing, retain small diagnostic metadata beside bounded large-field fragments, wait for actual heap capacity, and back off Gateway index transfers without losing their identity or verified snapshot.
- Preserve narrowly bound public-source digest scanner controls and frame each generated digest declaration with its field identity. Keep adjacent-credential negative controls, the canonical history scan and all existing scanner limits.
- Preserve the concurrent canonical archived-revision reader repair for playback-proof persistence. Regeneration keeps its blank new answer while historical revisions use the existing private validation path. Retain version-4 frozen-policy compatibility without changing saved contracts or digests. Restore exact hash-verified archived host boundary inputs outside the checkout, and keep historical receipts alongside fresh packaged-input reruns.

Implementation scope and evidence: [Intelligence Engine 8 and visual replies](docs/repairs/intelligence-engine-8-2026-12-06.md), [concurrent intelligence continuation](docs/repairs/evidence/intelligence-completion-2026-12-06/README.md), and [native visual contract](docs/architecture/visual-replies.md). The release manifest adds only the individually reviewed changed paths, including tests, evidence and renamed ports; its immutable base, version, required workflows, publication intent and prior limitations are retained.

Source-bound host receipts do not establish full Android/Room/Compose integration, physical-device behavior, live-provider quality, full-history secret-scan success or release readiness. Unified Reliability v2 is not complete. Current-head hosted checks and the existing release gates remain required.

## Intelligence architecture continuation

- Preserve requested conversation and attachment sources through visible-message selection, context admission and writer preparation; expose missing-source recovery and retain quoted delivery diagnostics.
- Carry conversation diagnosis and repository work as independent deliverables. Add bounded local saved-evidence queries, typed findings and public diagnosis records, independent CI check identities, incremental criterion proofs and revocable recovery procedures.
- Diversify research reads and distinguish missing, omitted, empty and retained invocation evidence. Preserve privacy, authority, output ownership and existing resource limits.
- Add a versioned 240-case architecture corpus, strict matched-packet comparisons and per-family coverage/confidence reports. Maintain the complete numbered 300-requirement implementation and qualification ledger with exact-source evidence checks.
- Compact repository reference metadata using existing exact blob bindings while preserving its 512 KiB admission limit.

Implementation and validation scope: [Intelligence architecture continuation](docs/repairs/intelligence-architecture-upgrade-2026-12-06.md). The IE-001 through IE-300 ledger records implementation separately from host, Android, device, live-provider, quality and release qualification. Synthetic architecture corpus controls and source-bound portable harnesses do not establish ChatGPT equivalence or full acceptance.

## Pocket caption continuity and bounded repository-health planning

- Validate caption source and ranges before changing the visible word. Keep valid captions through malformed callbacks, preserve Unicode boundaries, and fence retired output callbacks across replay.
- Reset caption mapping at an explicitly authorized native-to-Android fallback, preserving concatenated streaming text and preventing cancelled fallback startup.
- Prioritize a complete Pocket phrase over its queued partials while retaining failure/yield fallback and original queue eviction. Erase covered PCM after accepted final alignment; the controlled fixture uses two aligner calls instead of four, without a device-performance claim.
- Complete more accepted repository-health observations within the original 32 calls in both default and active modes. Share strict review inventory validation, invalidate refreshed PR suffixes, and preserve honest incomplete check coverage and continuation.
- Fix the hosted JSON test compilation error and evidence whitespace, and classify only exact approved dependency checksum declarations with positive and negative history-scanner controls.

Implementation, regressions and qualification limits: [Pocket enhancement](docs/repairs/pocket-enhancement-2026-12-06.md). Host evidence does not establish device synchronization, full Android qualification or elimination of all existing compiler warnings. Unified Reliability v2 is not complete; current-head CI and release gates remain required.

## Pocket streaming captions and recognition recovery

- Keep available Pocket SDK word highlights visible while optional acoustic timing is cold, missing, late or failing. Preserve multilingual/replay word cues and exact phrase fallback for cue-less output, with explicit estimated-versus-acoustic status.
- Retry the final acoustic window once after a speech-reserve yield under its original playback and privacy ownership; keep speech uninterrupted and cancelled/superseded PCM cleared.
- Drain and finalize healthy recognition before declaring no speech, retaining native/capture errors and cancellation. Split prepared tool execution into bounded methods with one-shot dispatch and unchanged authority, reconciliation and settlement rules; include its continuations in the packaged ART size gate.
- Bind latest-PR source reads independently of optional review work, preserve observed immutable comparison baselines and PR creation times, and retain cleanup/new-suite recovery after revision invalidation.
- Preserve temporary replay-memory admission pauses for the durable wait owner before any provider dispatch. Retain the existing no-replay boundary once invocation has started.
- Separate exact native model/debug-logging metadata from app failures without dropping raw evidence or hiding runtime permission, fatal or unconfirmed-cleanup problems.

Implementation, issue actions and test limits: [Pocket full repair](docs/repairs/pocket-full-repair-2026-12-06.md). Host regression tests do not establish physical handset synchronization or complete live capability qualification. Existing Android, main and release gates remain required; Unified Reliability v2 is not complete.

## PR branch validation and runtime diagnostics

- Reuse the existing bounded memory-admission wait after successful source generation or production compilation before starting the next production or unit compiler. Preserve initial admission, heap limits, physical-memory requirements and refusal of unknown observations.
- Give the complete diagnostic audit suite and its lint and evidence stages compatible process and job deadlines while retaining test selection and failure propagation.
- Preserve actionable guidance when a local model download is missing or its accelerator package is incompatible. Keep cancellation and higher-priority memory failures unchanged.
- Retain the closed DNS failure cause in owned repeat history and negotiate support for the new diagnostic values before report submission. Existing reports retain their capability requirements, and network security, repeat limits and retry authority remain unchanged.

This scoped repair includes its runtime sources, focused regressions and source-bound repair evidence. Full Android and exact-revision hosted and release checks remain required. Redacted reports do not establish the underlying DNS cause, and reporting-service source changes do not establish deployment. Unified Reliability v2 is not complete. See `docs/repairs/pr-branch-repair-2026-12-06.md` for the implementation and validation boundaries.

## Task-scoped intelligence and diagnostic follow-through

- Bind mixed latest-PR review and implementation requests to one durable task selection and exact observed head. Preserve explicit compatible base reads and authorized upstream reads; reject conflicting or changed prepared-operation selectors before dispatch.
- Retain original acceptance text, IDs and conditions while adding subordinate diagnosis, report, change, validation and conditional proof obligations. Preserve evaluated proof steps and the selected PR observation through saved checkpoints so resumed work can find the next unfinished proof. Plans and reports cannot substitute for verified implementation and tests.
- Continue exact pending search frontiers and ranked unread source windows under current authority and original budgets, with a durable focused-read limit. Partial source traversal cannot prove repository-wide absence.
- Recover bounded untrusted notes from recognized exact delivered saved pages after a completed private read; retain deterministic provenance and the original reader outcome. Failed transport retains its failure and an existing scoped recovery option.
- Separate progress from substantive candidates and decode exact text-only presentation envelopes only after complete logical response. Preserve requested JSON, code, plans and split output continuations.
- Keep stale current claims unqualified while rendering independently verified historical findings. Refresh only required stale receipts when their complete mapping validates; explain the concrete recovery resource and provider/task state scope.
- Retain bounded interruption activity and capture-time microphone ownership without changing exception identity, captured samples, retry rules or device-success claims. Negotiate new report fields and task-source errors with receiving-service capabilities.

Implementation and exact regression boundaries: `docs/repairs/intelligence-completion-3414-2026-12-05.md`. Scoped host evidence does not replace current-head Android checks, independent merged-main checks or signed publication verification. Existing physical-device and Unified Reliability limitations remain in force.

## D83 intelligence and recovery repairs

Implement all eighteen D83 intelligence repairs: complete native-round admission and useful first reads; durable accepted criteria, causal failures, meaningful verifier recovery and zero-receipt finalization; rejected-round receipts and shared catalog budgets; authority-bound failure learning; repairable FTS; complete tool-decoder recovery regressions; measured execution details; typed warmup deferrals and sync stages; and separate incident, repair, tested, installed and device source identities. Preserve concurrent compiler changes and qualify the integrated source through existing CI and release gates.

Implementation and regression map: [D83 intelligence repair](docs/repairs/diagnostic-d83-intelligence-2026-12-05.md).

D83 focused host receipts do not establish reproduction on the captured Gemma 4 E2B handset. Complete Android CI and release checks qualify the pushed build; device-specific inference and tool execution require the corresponding device/runtime evidence.


## Diagnostic-driven intelligence recovery

- Recover the exact local discovery selector when a provider encodes an authorized tool-name array as text and adds `action: "names"`; retain current inventory, schema and execution authority.
- Count changes to issue facts and coverage as investigation progress, so regenerated pagination leases cannot indefinitely renew unchanged inventory reads.
- Preserve nested diagnostic argument types and unchanged text while retaining archive redaction and shared depth, parse, character and expansion limits. Add source-bound regressions and a real staged-export integration case.
- Preserve concurrent benchmark and CI work, and register the existing Android-source ktlint workflow path in the scoped release manifest without changing required workflows or qualification limits.

The local fast gate and focused JVM regressions pass. Full Android compilation, the complete catalog executor, staged Room-to-ZIP integration and physical-device behavior still require their own qualification. See `docs/repairs/intelligence-diagnostics-3414-2026-12-05.md` for exact scopes and remaining design work.

## Benchmark suite 16 and tool intelligence — 35-item audit

- Plan visible output within the saved profile and advertised model ceilings; retain actual physical reasoning-control receipts and separate output starvation from quality failure. Readiness uses distinct unscored workload canaries and preserves every original failed attempt.
- Share action-specific fixture contracts between schemas and execution. Separate strict, first-pass, workflow-complete, recovered and assisted results; retain redacted all-call diagnostics, original failures and every additional request. Bound no-progress rounds and the optional no-tools final-format repair.
- Strengthen exact-revision release/security fixtures, issued pagination, Copilot session readiness, original-job reconciliation and fix_ci-only scope. Require the production restart/journal regressions without inferring live capability from offline fixtures.
- Retain expiring action-specific failure lessons in the encrypted tool registry. Bind current profile, credential, route, source, authority and tool contract; distinguish unavailable history from an untested setup and qualify only recent observed tool executions.
- Compile next-action proof obligations from accepted criteria. Give the configured recovery helper bounded verified context and current tool qualification while retaining consent, privacy, original budgets and all uncertain-write fences.
- Display strict planned success with its denominator, separate conditional quality and raw/qualified timing, bind comparison cohorts to actual source/model/route/cache policies, measure bookkeeping phases, and normalize overlapping exports without changing arbitrary provider metadata.
- Keep repeated samples bound to their original model and route while comparing verified speed and latency across compatible workloads. Preserve distinct sample histories, evidence-quality requirements and historical suite policies.
- Record all 35 implementations and their exact tests in `docs/repairs/benchmark-intelligence-35-2026-12-05-task.json`. Keep old suites and scores readable with their original contracts.

Benchmark suite 16 and intelligence recovery have source-bound deterministic and host regression evidence. These fixtures do not establish live-provider quality, reasoning-control compliance, complete engineering ability, handset speed or battery gains. Full exact-source Android, main and signed-publication gates remain required; historical suite scores retain their original policies.

## Shared Pocket word timing repair

- Use the installed shared alignment pack for CPU and compiled English Pocket, with legacy-only English compatibility and factory replacement when pack readiness changes.
- Give shared English the surrounding audio required by the CTC aligner. Retain bounded known neighboring text in rolling windows, require every central target word, and recover source drift from accepted acoustic evidence.
- Apply corrections to the currently presented audio without holding speech, rewriting PCM or reviving cancelled replies. Preserve native-entry cancellation, memory admission, privacy and model leases.
- Include shared alignment in compiled benchmark continuation identity; unchanged model and vocabulary bytes need no new download.
- At confirmed end of a short source phrase, allow one complete-source alignment using its actual retained audio and mandatory text. Keep the existing eight-word, 128-character and eight-second bounds, queue ownership, cancellation and zeroization. A rejected final refinement preserves earlier verified captions.
- Disable optional ONNX Runtime telemetry before creating the CTC session. Retain original crop failures, bounded retry results and separately qualified complete-source reconciliation in the native receipts.

Source and validation boundaries are recorded in `docs/repairs/pocket-word-timing-2026-12-05.md`. Actual CPU model and focused Kotlin checks do not establish physical handset synchronization, annotated boundary accuracy or GPU/NPU placement; full Android checks remain required.

Complete-source caption reconciliation is limited to a confirmed complete, untruncated source of at most eight words, 128 characters and eight seconds whose full audio remains retained. It is a final optional refinement; short rolling crops can still reject, and no immediate recovery, physical handset timing accuracy or latency improvement is established by host fixtures.

## Thirty-item diagnostic intelligence audit

- Recovery projection preserves explicit approval requirements, keeps retained nonresumable review failures inspect-only, and restores value equality for immutable receipt snapshots after checkpoint restoration.
- Recover an oversized saved result through smaller native-issued ranges. Preserve the original body identity, require exact child delivery receipts and contiguous source coverage, and carry the reading stage's actual allowance into recovery. Source recovery retains the pinned revision and current authorization after a view expires.
- Preserve the planned next-tool-result space through every remote adapter, output-cap decision and final serialized admission. Count already serialized replay once; release future-result space for synthesis and private saved-page reading. Reject a request before dispatch when its input, safety margin, next result and useful answer cannot fit together. Protected prompt-tool requests use the same eligibility for result space and the useful-answer minimum; closed, disabled and private-reading rounds release it.
- Calibrate text token estimates from complete independent provider observations for the same route, model, template, serializer and request shape. Preserve measured tokenizer precedence, a conservative safety reserve and the existing context ceiling. Retries, partial usage, saved results and Gateway followers cannot train the estimator.
- Keep verified completed sections visible when a later analysis batch exhausts its output allowance. Resume from the durable batch boundary, deduplicate published findings, and preserve the task's incomplete status until its remaining criteria are verified.
- Render recovery actions and controls from one typed task decision. Keep original failures and historical recovery actions without allowing them to override current resume or verification permissions. Current failures remain primary over older approvals; an expired task requests a new time window without granting one. Preserve typed cooldowns, uncertain-write reconciliation and verified completion.
- Give changed implementation files priority over generated inventory during review and graph preparation. Preserve pinned source receipts and partial-coverage labels in bounded independent reviewer packets. Invalidate learned recovery advice when its runtime, API, schema, permission or request shape changes.
- Split retained evidence into bounded incident and source work packages for an approved worker, then challenge the returned claims with a separately approved verifier. Share finite input, output, physical-request and deadline limits; retain centralized repository ownership and current receipt-based publication checks.
- Retain delivered page-resize outcomes and failed alternatives as expiring recovery lessons. Match the current provider route, permissions, app/API/schema and source shape before ordering current issued page choices. Historical lessons provide advice and cannot create a cursor, authorize an operation or establish current delivery.
- Use one complete/truncated/unavailable patch state across repository tools and UI. A present patch cannot also carry an unavailable reason, and bounded excerpts preserve exact UTF-8 prefixes.
- Qualify visible Gateway ownership with its execution receipt; retain the fallback reason. Export complete validated criterion and reference pages as bounded child records with source and parent identity. Read overflow through the authorized diagnostic continuation reader, with current credential redaction and source-change checks on every page. Reuse protected hydration only after fresh authority and ciphertext checks. Preserve causal output provenance and incremental report rendering. Legacy exports without matched attribution retain their exact selected answer; verified model, application, retained and Gateway metadata remain attached.
- Announce microphone readiness after the first captured PCM frame. Recover capture independently of inference, retaining a decoder only while no decoder fault has been observed.
- Map all thirty recommendations to production paths and behavior tests in `docs/repairs/intelligence-audit-30-2026-12-05-task.json`. Add the captured saved-page and budget cases to early Android regressions, retain the full suite, and require the persistent tool-registry tests on both acceptance emulators.

Provider token calibration remains an expiring empirical estimate. It does not verify an unknown context limit or guarantee live-provider token savings. Cold starts, changed shapes, multimodal input and ambiguous usage retain the conservative fallback. Physical microphone behavior, frame timing and live model quality still require measurements on the target devices and services.

## Retained voice, backup and pagination repairs

- Preserve the captured memory-observation timestamp when serializing an admission receipt. Select valid communication devices even when their optional display names are absent or unreadable.
- Restore older backups without requiring derived conversation-search tables, and avoid recreating FTS shadow tables during export. Keep canonical schema validation, encryption, privacy and rollback boundaries intact.
- Request privacy-sensitive capture for explicit voice input. Confirm capture and interruption-monitor retirement before changing an owned communication route; stale callbacks cannot change a successor's route, and releasing a route does not acquire another application's audio mode.
- Preserve remote-read sample allowance after an undispatched pagination rejection. Keep its exact recovery pending until a matching fresh read succeeds.
- Retain the observed response-stream stage and partial-text boundary for an output-limit failure, without granting another request or weakening stronger error evidence.
- Refresh generated references and the exact release path list for these earlier branch repairs and the thirty-item audit. Requalify the combined revision through the existing hosted gates.

## Integration and recovery repairs

- Preserve the original physical-request allowance and deadline when an interrupted read resumes. A missing retry ledger or unbound legacy dispatch requires recovery before another request can be sent.
- Let delegated agents schedule their children without holding the global leaf-work capacity. Direct tool aggregators retain admission, and nested unknown or write operations keep their prerequisite barriers.
- Recover intact research executions when navigation files or a chat index directory disappear. New tasks cannot hide an older missing pointer, and normal warm lookups retain their bounded record reads.
- Restore navigation to the latest transcript after accepting a turn from an older message window.
- Require fresh full benchmark setup after an interrupted Quick retest, including interruption before its first readiness receipt; retain invalidation across restart and deletion.
- Keep the current voice benchmark recommendation visible when expanded history shows a different or older report; suppress duplicate presentation only for equivalent report content.
- Add the integration regressions to the bounded early Android gate. Keep complete unit, coverage, lint, credential-history and publication checks; narrowly recognize the fixed public token-estimator label in its exact offline fixture while preserving adversarial credential detection.

## Conversation, performance and benchmark improvements

- Search titles and retained conversation content together, including historical answers, archives, Combined responses and contributor sources. Use bounded pages, source snippets and stable answer identities; stale or ambiguous hits show a changed-result notice. Indexing stays inside the encrypted database and removes deleted or temporary-chat content transactionally.
- Page Starred replies and attachment collections. Bound transcript state to a moving window, preserve navigation in both directions and update active streaming rows through a separate live overlay.
- Cancel queued caption preparation before native entry, recheck speech priority at actual admission and keep native resource ownership until retirement. Unsupported native calls are never reported as stopped merely because their caller was cancelled.
- Bound retained shared tool results by per-result bytes, aggregate idle bytes and entry count. Evict idle results in LRU order and on memory pressure while preserving active subscribers, permissions and complete delivered results.
- Complete required database and durable recovery before opening the app, then prepare optional local models and downloads independently. Show each feature's status and retry action; operations wait for their own preparation owner. Memory-admission receipts and retry backoff use the same captured Java reservation and effective headroom as the admission decision, while retaining the raw observed memory.
- Persist source-bound repository term frequencies, postings and corpus statistics. Reconcile changed records incrementally, use bounded warm queries and expose ranking explanations without claiming loaded source or execution authority.
- Generate real Baseline and Startup Profiles from the exact source/runtime, require their manifest and packaged profile assets for release delivery, and measure paired profile-compilation arms on the same optimized APK. GenieX capture requires a compatible trusted ARM64 device.
- Add separate Full qualification and Quick retest controls. Quick retest may reuse recent exact-bound setup only after fresh text/schema canaries and tool checks; every scored task runs again. Configuration changes, expiry, import and failed canaries invalidate reuse, including after deletion or restart.
- Add Fast conversation, Long spoken replies, Battery saving and Balanced recommendation views using compatible measured evidence. Sustained and energy-dependent choices require actual eligible observations; unknown values and explicit processor selections remain intact.
- Give conversation history/search, transcript state, native preparation, startup preparation, benchmark reuse, payload accounting and repository ranking focused owners while retaining durable recovery boundaries.

Source changes and host tests do not establish physical handset speedups, battery savings, native processor execution or live-provider quality. Quick retests remain provisional diagnostics; optimized A/B measurements share Startup Profile DEX layout. Exact-revision hosted and release gates remain required.

## Intelligence performance and stability improvements

This update implements the ten reviewed intelligence scalability improvements:

- Incremental execution journals and indexed task recovery reduce repeated full-record work while retaining invocation, delivery and uncertain-operation evidence.
- Independent tool scheduling lanes and reserved Gateway control capacity keep status and cancellation responsive during queued work.
- Weighted Android heap admission and qualified Gateway memory reservations retain capacity through physical completion and reject stale allocation assumptions before dispatch.
- Paged phone repository graph indexes narrow supported queries before shard decoding while retaining canonical ordering, cursors and source progress.
- Incremental replay preparation reuses unchanged evidence measurements and exact projections under the current context budgets.
- Shared bounded compiled tool contracts align Android and Gateway validation, cache admitted plans and expose unsupported declarations before execution.
- Persistent declaration catalogs support cheap warm reads, atomic recovery manifests, authority-aware retention and targeted MCP change notifications with TTL recovery.
- Durable physical read retry accounting retains aggregate allowance, deadlines and server cooldown across HTTP retry, continuation and restart.
- Shared event-driven Gateway observation resumes from bounded cursor pages, applies stream backpressure before headers and recovers through reconnect or polling.
- Streaming authenticated archives support explicit verified offline compaction of terminal history while preserving evidence pins, operation tombstones and authenticated cold reads.
- Keep coordinating parent tools from occupying every physical child-call slot. Preserve the global child-call ceiling and original operation identities.
- Reject a missing checkpoint snapshot when committed journal or atomic-file markers remain; recover the original snapshot before resuming unsettled operations or spent round allowances.
- Publish owned copies of the exact stored tool declarations so later provider-side mutations cannot change warm catalogues or their fingerprints.
- Preserve recovery links, capture-scoped diagnostics, retained queue controls and dashboard summaries after cold-history compaction. Authenticate records before read-through or metadata updates.

## Conversation search and saved-page ownership

- Apply Archived, Starred replies and Attachments filters to blank and historical-outcome searches. Keep ordinary blank All unchanged, retain original outcome message anchors, and include archived outcome candidates without exposing temporary conversations.
- Bind favorites pagination to its exact group, query and membership. Reject stale Next/Previous actions while replacement pages load, reset pagination on selection changes, and prevent canceled reads from publishing obsolete results.
- Preserve the shared accepted-turn transcript correction: return from historical windows to the newest reply while retaining an expanded current window.

## Integration and lifecycle stability

- Ignore delayed history-load errors after leaving their original chat or page. Reset per-query ranking diagnostics when the indexed corpus becomes empty.
- Restore the accepted-turn connection from historical transcript navigation to the live tail. Show the selected voice workload recommendation once when benchmark history is expanded.
- Validate successful MCP structured output against the live declared contract before recording execution success. Preserve the original response on a contract failure and require reconciliation for an uncertain write.
- Read compacted Gateway jobs through their authenticated history for supervisor lists, desktop details, diagnostics and recovery. Preserve legacy archive lookups, original ownership and portable backup integrity.
- Keep benchmark foreground starts, Stop notifications and failure callbacks bound to a fresh execution token, including when resuming the same saved batch. Retain original ownership until bounded Stop/Skip writes settle, including worker cancellation, before the same saved batch can resume. Delayed callbacks cannot cancel or relabel its successor.
- Split GitHub continuation, review and verified-answer preparation into smaller compiler stages while preserving session order, authority checks, saved checkpoint identity and publication callbacks. Separate deferred batch receipts from the agent dispatch coroutine. Keep the existing packaged bytecode size limits.
- Require every unconditional first-party Gateway startup module in the validated package manifest. Reject incomplete updates before loading the composition root; optional platform integrations retain their existing requirements.

## Diagnostic intelligence continuation and recovery

- Resume successful partial PR reviews across schema-window changes and process restarts. Use 100-file pages for new inventories while retaining exact legacy page boundaries and pinned base/head identities.
- Produce incident-scoped source analysis without claiming complete PR coverage. Restore the exact next authorized action before tool-schema fitting and preserve separate call, context, result-byte and final-answer allowances.
- Persist typed GitHub transport waits with exact read receipts, original deadlines, spent round/output allowances and a single durable wake owner. Revalidate authority and the complete result journal before resuming; display GitHub connection waits separately from provider quotas. Exact saved reads can proceed during a model quota pause, while subsequent generation still checks the original provider gate.
- Coordinate diagnostic export, optional repository hydration and background warmup through shared heap admission. Retain interrupted index checkpoints and prioritize relevant incident sources.
- Keep a claimed GitHub read on its original task when Gateway capabilities change during a wait. Reconcile any original accepted or uncertain command before resuming; preserve its journal, deadline and remaining allowances.
- Admit compact cached-source loading and parsing through the shared preparation lease. A diagnostic export that wins admission keeps compact metadata hints available while deferring source hydration.
- Enlarge progressing saved-page reads only through issued cursors that fit the admitted context. Reject source requests with unusable result-byte capacity before network dispatch, and continue CI verification through actual observed run/job prerequisites.
- Preserve output authorship, version-bound repair verification, benchmark admission corrections and honest physical-device qualification boundaries.
- Keep full tool-contract audit chains in retained diagnostics while fitting model-visible results to their existing context allowance. Preserve source hashes, execution ownership and reconciliation requirements in the compact result.

## Adaptive evidence execution

- Preserve a previously interrupted logical tool-call charge when a resumed read ends in a local retry or budget refusal. Keep the current no-dispatch receipt truthful, retain the charge across journal/snapshot recovery, and keep fresh pre-dispatch refusals zero-cost.
- Check the repaired Android failure cases and new review-wave integration cases in the bounded early validation step, followed by the complete unit suite and coverage gates. Keep per-profile readiness exports and concrete baseline recovery under explicit assertions.
- Alternate bounded, revision-pinned source waves with evidence synthesis. Admit every read against verification and cleanup reserves, scale source windows to context, and preserve a no-tools reasoning path when acquisition is exhausted.
- Continue independent reads after a wholly failed source wave before requesting model synthesis. Preserve synthesis for successful observations and the original connection wait when remaining reads are exhausted.
- Use retained search and symbol locations, paired before/after hunks and related tests to inspect relevant implementation bodies. Use smaller header probes when metadata is absent and retain failed exact cursors without automatic repeat loops.
- Query encrypted retained Gateway evidence with scoped filters and authenticated snapshot cursors. Recover dependency proof beyond the recent workspace context while rechecking source, policy, patch and actual behavior-test outcomes.
- Reuse current successful checks even when imported unverified candidates precede them in the evidence map. Keep the original lookup and execution limits.
- Retain structured working hypotheses, exact supporting/refuting receipts and expected next observations. Surface repeated-immutable-read guidance without granting additional tools or completion authority.
- Lead partial review answers with the pinned scope, observed source coverage, validation evidence and concrete recovery action. Keep full ledgers available, omit source code from the optional explanation input, and preserve interpretation and recommendation labels.
- Add an offline 64-call large-PR fixture using production retrieval and cache paths. Report target coverage, logical calls, bytes and blob loads without assigning an unmeasured model-quality score.
- Adaptive evidence execution has scoped host regression and deterministic fixture coverage; live-provider precision, latency, restart reliability, physical handset behavior and end-to-end quality improvements remain unmeasured by those fixtures.

## Gateway responses, recovery and intelligence upgrades

- Allow the native build up to 30 seconds after annotation processing to meet its existing measured-RAM requirement. Unknown or persistently insufficient memory still stops compilation before dispatch.
- Distinguish model authorship, application reports, retained history and Gateway participation. Add saved selected-profile, Gateway-preferred and Gateway-required policies with per-turn route decisions and scope-safe admission.
- Add one optional no-tools final model explanation from immutable findings, preserve the authoritative verdict, reserve a complete tool cycle and final answer, and checkpoint explanation attempts and canonical saved pages for restart recovery.
- Prioritize exact pending inventory/page continuations; recognize natural latest-PR review requests and share typed recovery actions across ordinary and Combined chat.
- Coalesce per-profile source discovery failures, retain revision-bound configuration quarantine and transient backoff, and record selected, advertised, validated and executed tool contracts with normalized argument digests.
- Retain complete tool-contract audit chains in durable receipts while keeping them outside model-visible result allowances. Preserve execution identity, source delivery and the remaining budget for a later read or retry.
- Stabilize inventory pagination across health changes, persist background index priorities, report failed/paused maps accurately, recover bounded cursor races with typed failures, and store encrypted graph fragments incrementally with atomic legacy migration.
- Reserve inference memory from measured host capacity and exact qualified backend evidence. Add isolated stable-prefix reuse only for explicitly qualified model/runtime/template/slot identities, with cold fallback and measured cache receipts.
- Keep source fixes, exact-revision tests, release publication, issue closure and installed-runtime scenario verification as separate evidence stages.
- Gateway response and intelligence upgrades retain conservative unknown-memory admission and cold prompt caching without exact qualification. Physical handset execution, installed Windows-to-phone behavior and live-model answer quality or token-saving measurements remain separate qualification.

## Top-eight product improvements

- Confirm durable provider-wait scheduling with Android, recheck its saved owner after acknowledgement, and expose missing/unconfirmed scheduler ownership with an actionable recovery card. Saved status alone no longer claims a live runner.
- Pin an immutable candidate in Builds, refresh exact-revision evidence, detect branch movement, and distinguish implemented, tested, merged, published and installed states. Add Stable and Preview release filters while retaining workflow artifacts separately.
- Extend the existing encrypted tool registry with exact-contract execution health, two-generation schema changes, connection guidance and authorized per-source repair.
- Preview affected paths and test candidates in proposal review using the existing phone/Gateway maps and compiler call evidence. Preserve partial coverage, stale revisions and unexecuted-test status; expand bounded semantic candidates through retained references using exact declared symbol names.
- Add metadata-only benchmark setup checks, honest plan/history estimates, causal repair and new frozen-plan repeats with strict comparison identities. Keep the linked repair action available after correcting profile settings while labeling the saved result as historical.
- Observe live acoustic cue arrival against presented audio, isolate replays/routes, expose caption timing health and export numeric-only diagnostics. Preserve PCM and existing alignment behavior.
- Review phone optimization candidates before measuring, require explicit broader processor comparison, recheck exact artifact/runtime identity and preserve unknown hardware readings. Optional local work waits for a known available-memory reading. GGUF offload-layer settings now belong to qualification identity.
- Share natural task/outcome headings across ordinary and Combined chat and research, retain the latest public finding, and preserve expandable attempt history and safe recovery.
- Top-eight product improvements have focused source-bound host regression coverage. Full Android/Compose, WorkManager and SQLite integration, fresh live-provider benchmarks, physical handset performance and speech accuracy remain separate qualification; source changes and host tests do not establish merge, publication or installation.

## Natural GitHub summary previews

- Keep promoted summaries out of the remaining general-chat activity history when repeated wording differs only in spacing or trailing punctuation. Preserve the selected summary’s authorship and distinct case-sensitive targets.
- Open with the purpose of the current task instead of repeating a truncated request. Describe new findings and blockers in direct, concise sentences.
- Show the latest substantive summary and current activity in the compact preview. Keep earlier activity available on expansion, and fold repeated read notices while preserving distinct targets.
- Preserve model-authored wording, source identities, uncertainty, failures and structured check tables. A read response is described as a response until its source content is verified.
- Natural GitHub summary previews have focused production-source JVM and host validation; full Android/Compose execution and physical-device presentation remain separate qualification.

## Benchmark startup and saved-run recovery

- Release remote inference reservations after each provider round so tool, approval and continuation waits cannot indefinitely block a benchmark. Preserve local runtime ownership and isolated benchmark measurements; conflicting requests enter in queue order.
- Bound preparation, readiness and case admission waits to 30 seconds, show the recorded wait limit and retain a retryable scheduler blocker when resources stay occupied. Unstarted cases remain unscored, and cancellation never releases another task's active lease.
- Bound saved-run recovery waits to 10 seconds and readiness metadata to 60 seconds. A stalled startup releases its launch for retry while saved-state recovery continues; metadata expiry retains a terminal cause without dispatching a probe.
- Retain nested inference ownership until each stream actually finishes, reject expired inherited ownership and keep concurrent wait observations distinct. Readiness shows its current phase, and the integration fixture supplies the same schema-format evidence required from real adapters.
- Preserve Combined malformed-answer recovery through asynchronous provider admission, including coroutine debug builds, while collector and storage failures still stop publication and continuation.
- Validate explicit suite 15 JSON fixture contracts before dispatch. Preserve historical suite manifests and add **Run current suite** for a fresh retest with linked run identities.
- Send the schema through OpenRouter, OpenAI Responses, Anthropic and Gemini request formats. Record the actual format, schema and serialized-format digests; separate verified prompt-only/JSON-mode behavior from native schema requests.
- Retain the original setup failure and causal identifiers, mark unstarted checks honestly, exclude harness configuration faults from provider availability and leave unmeasured scores unknown. Independent capabilities may continue only after a proven rejected schema request with no possible ongoing work.
- Preserve optional benchmark tool parameters on Responses by disabling implicit strict normalization for those tool definitions.
- Benchmark startup repairs have focused JVM contract and host validation; full Android/Compose execution and a fresh live provider benchmark from the rebuilt app remain separate qualification.

## Pocket caption timing and diagnostic recovery

- Start bounded caption analysis after source/frame mapping and before playback queue waits; preserve speech PCM, rate and cancellation. Declare neighboring-audio context to the forced aligner so copied edge speech does not invalidate correctly matched target words.
- Preserve unresolved microphone-silencing failures until actual PCM arrives. Background repository indexing yields during playback, capture and native voice work, including cancelled workers awaiting retirement.
- Fix the generic JSON benchmark response format rejected by Azure and stop automatic MCP inventory initialization from bypassing configuration quarantine and transport backoff. Review stops retain their concrete baseline or PR selection recovery action.
- Pocket context-window alignment and early-analysis handoff have host/native regression coverage; physical handset acoustic accuracy and full Android/JVM qualification of this repair remain pending.

## Saved-page context recovery

- Saved-page context fitting may shorten prior model-derived notes with an explicit ellipsis when bounded replay space is exhausted; source receipt identities remain preserved, but reread the original source when exact wording or omitted detail is needed.

## GitHub tool diagnostics

- A proven no-mutation GitHub read failure can now receive one exact retry for typed DNS, timeout, disconnect, EOF and service-unavailable errors, alongside the existing transient GitHub transport failures. Authorization, retry identity and task budgets remain enforced.
- A blocked saved-page reopen now records schema availability, round admission and remaining call ceilings to identify whether recovery stopped on missing authority, context admission or exhausted budget.
- Active schema selection now honors wait, verification-only and unavailable-route decisions instead of reviving legacy acquisition focus. Pending remote-outcome reconciliation can retain its authorized read focus even when ordinary criteria are empty; regression coverage includes expiry, CI waiting and reserved verification calls.

- Incident reports can identify the argument types from a decoded provider call, the schema advertised to that provider, and the schema and validator implementation used on the phone. An alias or a privacy redaction can change the execution view without overwriting the provider observation. Reports carry allowlisted field names, types and fingerprints.
- When the only missing repository-health observation is commit checks, the recovery message identifies the check-run and commit-status reads for that revision.

## Intelligence 7.0 integration and release qualification

- Record the concurrent Intelligence 7.0 planning snapshot, task-call allowance reconciliation, diagnostic database/export regressions and architecture document as seven exact scope paths. Restore the three malformed Kotlin line separators that prevented Android compilation, without changing catalog policy. Full hosted qualification of the combined source is required.

## GitHub Intelligence System 6.0

- Capture resolved GitHub argument types before redaction, bind the receipt to the exact call and model tool, reject missing or stale receipts, and reuse the existing redacted diagnostic fields. Add facade and projection regression fixtures; hosted qualification remains pending.

- GenieX preview and signed release validation use the existing guarded 6 GiB isolated KAPT compiler budget after hosted 4 GiB heap failures. Both retain the original deadlines and release gates; memory admission and bounded GC evidence are archived. Hosted requalification is pending.

- The saved check receipt retains the original response and digest. Replay uses a bounded check inventory. Bulk issue completion verifies the phases for every issue in the accepted list. Visible answers survive a message-only provider stream error without replay.

- Explicitly repository-bound workflow run reads can continue when the initial context lookup fails. Commit-check and workflow-run retries recognize full SHA aliases after the same connection confirms the requested revision.
- Microphone diagnostics count Android read attempts and exclude audio rejected during a route change from the captured-sample totals.

- Each compiled requirement records its proof and evidence types. Unmapped clauses retain their original conditions. Repository index failures include a competing cause and a read-only observation that can rule out the initial explanation.

- Large PR reviews save validated file pages against the exact base and head. A resumed review starts from the first missing page. A new user turn can reopen a timed-out read after its cooldown.
- Commit status retains check identities before compacting verbose output. The status report shows remaining proof and the minimum number of additional page reads.
- Read-only scheduling starts in shadow mode. Versioned regression and cohort reports measure false verification, stale revisions, interrupted reads and resource costs.
- Repository indexing distinguishes response or record decoding from page validation, storage and manifest cleanup. Voice installation preserves its first worker failure and the stage where it occurred.
- Historical advice for a timed-out PR inventory requires independently recovered reads from two runs on the same revision pair.
- Diagnostic exports include a compact index of reports for the selected run, with original failure codes when available.
- Full PR and main test reports identify the 6.0 regression results at the tested checkout. Diagnostic capture records protected checkpoint transaction timing and replay reads the database coverage footer.

## Pocket Multilingual speech and captions

Captions now follow the audio from the same synthesis stream at the selected speaking rate. The Portugal voice can download independently. Multilingual setup verifies every selected pack, including Portuguese speech and optional acoustic alignment. A persistently silenced microphone returns control after its recorder retries. Interrupted provider replies retain partial text, and an inconsistent filtered workflow page gets one fresh read.

An installed voice stays available while the other language pack downloads. Tugão warms its own native playback library.

A timed-out pull request review can now obtain its base and head with a smaller request before reading changed files or checks. A second timeout preserves its specific cause.

## Call-bound argument normalization

Bind retained canonical argument normalization metadata to the exact result call ID without changing canonical JSON types, dispatch state, semantic-repair classification or existing inner receipts. Add a two-call regression with mixed JSON types and a rejected precheck; hosted execution and diagnostic receiver qualification remain outstanding.

## Pocket checkpoint voice identity

Separate the pinned MediaPipe multilingual JNI smoke voice inventory from the independently routed Tugão ONNX voice after run 47116713878 job 144328110228 failed on [tugao]. Require every original checkpoint voice and retain the real PCM, cancellation, caption and receipt assertions; separate Portuguese runtime and acoustic qualification remain outstanding.

## Android acceptance compiler recovery

Apply the existing guarded 6 GiB isolated compiler budget to Android acceptance KAPT after exact-head API 34 job 144348495587 exhausted its 4 GiB Java heap. Retain the 8960 MiB RAM/cgroup admission, unchanged deadlines, worker limit, instrumentation checks and failure propagation; archive bounded GC and memory logs. Hosted qualification remains required.

## Concurrent Pocket Portuguese and reliability scope

Register the exact concurrent Portuguese Pocket Tugão CPU playback and phrase-caption sources, bundled reference and attribution, and the GitHub capability recovery, transport/status evidence, Gateway API governor and Engine 5.1 qualification sources and tests. This scope reconciliation does not qualify their runtime behavior or change required release workflows.

The new Tugão Pocket Portuguese CPU route and experimental São Miguel readings have source-declared recording/model provenance; independent redistribution-rights verification, executed current-head runtime tests, native-listener accent accuracy and physical handset acoustic, thermal and battery qualification remain outstanding.

## Local Portuguese voices and experimental São Miguel pronunciation

- Add an optional verified 21,373,686-byte Portuguese CPU voice pack with Female F3 and Male M1 voices for ordinary spoken replies and the Portuguese destination of paired translation. The complete local frontend preserves normal written Portuguese and plans the model's phonemes, stress, numbers and source spans.
- Offer Mainland, Light and Expanded pronunciation settings for Azores / São Miguel. Light removes the final rhotic in final-stressed `comer` and `passear`; Expanded applies the supported final-rhotic rule to final-stressed words. Other islands keep their regional text preferences and the base Portuguese phoneme plan.
- Capture the accepted speaker, output mode, region, island, strength and translation source for queued sends, retry and replay. Missing packs and explicit text-only choices still deliver readable answers without preparing an unrelated voice.
- Use actual model durations for captions and one pitch-preserving playback-rate processor. Preserve cancellation, reset, bounded phrase output, verified model leases, exact CPU-thread residency and distinct Portuguese diagnostics with report-receiver capability negotiation.
- Retain the independent desktop Piper bridge, public-source pronunciation research and paired evaluation tools. Include reproducible actual-model, frontend-parity, app-adapter and routing evidence, and execute both Portuguese voices through the required production-JNI CI check.

Portuguese speech uses a designed mainland European Portuguese model. São Miguel pronunciation is experimental final-R control; it cannot reproduce the unsupported [y]/[ø] vowels or establish a complete native Azorean accent. Other islands retain base Portuguese pronunciation.

Portuguese host and CI native execution establish the tested model path. Full Android packaging, physical-phone playback, microphone accuracy, memory/thermal behavior and native-listener accent qualification remain separate requirements. Fully offline translation also requires an installed local AI model and supported local recognition.

The desktop Piper bridge is a separate experimental evaluation tool, not the Android Portuguese speech backend. Its synthesis and rule checks do not establish native accent quality or physical-phone playback.

## GitHub conformance, transport and repository preparation

- Refresh committed SQLite GitHub cooldowns before new request admission, including already-running Gateway governors. Keep account and resource restrictions independent, preserve the longest deadline, and avoid reopening an unchanged elapsed monotonic wait. The two-governor regression covers committed restrictions, mutation fencing and expiry; simultaneous cross-process dispatch and full hosted qualification remain unverified.

- Retry transient QAIRT SDK HTTP responses for an individual bounded header range, retaining previously cached ranges and exact publisher-pinned header verification. Exhausted retries, nontransient errors, invalid ranges and offline cache misses still fail closed.

- Report whole-task model token cost per distinct verified acceptance criterion in Gateway production qualification snapshots only when the accepted criteria, current-head verdict receipts, terminal checkpoint and complete fenced provider usage agree. Missing or ambiguous usage stays unmeasured; observed measured and unmeasured attempts remain separate. This ratio is not individual criterion token attribution or evidence of improved live model efficiency.

Fourth-attempt audio-focus diagnostics require VOICE_FOCUS_RETRY_COUNT_V2 and fifth-attempt diagnostics require VOICE_FOCUS_RETRY_COUNT_V3. Android holds the approved report if the receiver lacks the required feature. Physical handset testing remains outstanding.

- Register authenticated offline snapshots of exact terminal engineering jobs to release admission slots without deleting original identities or evidence; reject active, changed, leased, foreign-installation and duplicate archival credit.
- Archive registration is local stopped-host maintenance and admission accounting only. It preserves live records, does not reclaim physical disk space, and enforces an absolute 16,384 retained-job ceiling alongside the 4,096 uncredited-job ceiling.

- Provide read-only authenticated Gateway history backup verification, preserve original request reconciliation at the hard history limit, and identify the admission-capacity blocker without deleting retained execution identities.
- Offline backup verification authenticates the archive and SQLite integrity, not remote outcomes or all inner encrypted records. It does not reclaim live storage capacity or authorize journal pruning.

- Allow one persisted claim-extraction recovery on an explicit resume with a larger admitted output allowance, while preserving completed evidence, the original request and uncertain-dispatch restrictions.

- Persist confirmed minimum-claim output exhaustion with its specific recovery guidance, preserve completed claim batches across restart, and prevent unchanged continuation from submitting the exhausted extraction again.

- Recover verification-reserve criterion types from the immutable accepted task when integration checkpoints omit them; preserve low-budget authorized reads without staged proof and reject unaccepted report criteria.

- Qualify bounded pagination from exact successful retained dispatch progress, and require live consistent first-page evidence before reporting no remote continuation.

- Bind all dependent self-test reads to the selected task and repository, including whether a prior action has already run. A continuation must follow its issuing page; repeated issuers do not multiply one attempt.
- Serve full-detail source ranges through the existing code-first immutable pages. Preserve meaningful structural replay summaries, original source identity and exact retained continuation handles, with projected delivery kept distinct from full-source delivery.
- Fit graph and search observations before repeated explanatory prose. Keep path-preview completeness separate from metadata omission and preserve actual replay limits.
- Reserve verification and cleanup calls after concrete work creates those obligations. Read-only discovery and unstarted implementation requests retain their available source-acquisition budget.
- Persist full-SHA comparison pages in encrypted source storage with capacity limits, original observation timestamps, page identity and authorization invalidation. Mutable comparison refs continue to use conditional HTTP reads; explicit live verification bypasses cached bodies.
- Prioritize PR/task paths, entrypoints and dependency injection before implementation and auxiliary source. Parse cached blobs without a network constraint, reuse unchanged blob indexes across commits and hydrate missing source in bounded connected batches.
- Return compact cached-first task context with pinned ranges for deferred source and an authorized background hydration path. Full/verbose diagnostics and explicit synchronous hydration remain available; the source-rich 12 KB fixture retains at least 8.4 KB of source.
- Default graph queries to indexed nonhidden nodes, rank by relevance and edge degree, project requested fields and paginate nodes and relationships independently without dropping source qualifications.
- Replace opaque oversized-record omission with useful structural outlines or projected rows and exact available recovery handles. Pass native remaining-byte allowances into adapters and debit admitted bytes after projection.
- Resolve lightweight Kotlin/Java package/import/alias and extension candidates, and rank path/declaration/KDoc fields with BM25F. Optional bounded on-device summary embeddings can introduce nonlexical candidates before hydration; unavailable semantics and unmeasured tokenizer counts remain explicit.

On-device preparation and graph improvements have scoped host regressions; live repository-wide index coverage, an 80 percent reference-resolution gain, native embedding quality and sub-500 ms device latency are not yet measured. Exact snippet tokenizer counts remain unknown without an authorized selected tokenizer.

The existing full Android, provider/device and live-fixture qualification limits still apply. The original diagnostic session is not claimed as rerun or as 129 of 129 passing.

The additional branch review completes the previously missing source inspection at `9b6a92b4`, records later CI failures and the accessible required-check ruleset, and identifies the unmeasured successful Windows upgrade into Gateway 18.1.6. Narrow test-fixture and native-schema corrections retain the existing correctness and size limits; fresh hosted results are still required.

### Concurrent Portuguese speech integration

The concurrent `35d7dc5d242` commit is preserved, including its local European Portuguese speech frontend, model integration, paired-translation/reply routing and experimental São Miguel pronunciation option. Its exact added source, license, test and evidence paths are declared in the release scope alongside this GitHub update.

The concurrent Portuguese speech implementation retains its own scoped host/native evidence. This GitHub follow-up does not qualify its combined Android package, physical-device behavior, latency or native-listener accent authenticity.

### Incoming experimental voice-tool scope

The existing standalone mainland-to-Azorean comparison scripts and research profiles are now listed explicitly in the release scope. Their implementation is unchanged by this GitHub follow-up.

The standalone mainland-to-Azorean bridge is an experimental CPU research workflow, not an installed or qualified Android accent voice. Front-vowel candidates unsupported by the pinned voice training evidence remain rejected; native-listener accent validation and Android voice import remain unqualified.

## Current issue sweep and integrated candidate scope

- Reject repository graph comparisons missing an exact base commit before scope refresh, with actionable correction guidance.
- Keep terminal TLS/cancellation evidence and incomplete exception chains from advertising automatic request replay.
- Verify current pagination repairs across tags, releases, branches and commits, including gap recovery and checkpoint restoration. Preserve proof, call-budget and explicit configuration boundaries when resolving reports.
- Include the existing optional Portuguese CPU backend and its experimental Sao Miguel pronunciation in the candidate scope. See `docs/android/portuguese-android-speech.md` for installation, supported pronunciation and pending qualification.

The optional Portuguese CPU voice pack and experimental Sao Miguel rules have host/native evidence from their implementation work; this issue sweep does not qualify physical handset playback, a complete native Azorean accent, or full current-head Android execution.

## GitHub conformance, source delivery and background preparation

- Use bounded read-only health checks with a small first page and one verified continuation per collection. Keep complete inventory as an explicit selection and preserve previously accepted scopes and unfinished pages.
- Resolve dependent PR, workflow, run, job, tag and source reads from observed identifiers with receipt provenance. Count real prerequisite, page, source-interval and graph-frontier progress across Continue.
- Accept verified canonical repository-ID pagination links and retain response pagination metadata through cache hits, conditional requests and coalesced reads.
- Advance source pages from acknowledged immutable intervals, preserve small current source reads when replay capacity permits, and retain useful revision-bound graph summaries for later questions.
- Reserve calls for concrete outstanding proof and owned cleanup. Freeze exact synthetic patches and fixture child resources in one lifecycle approval, rechecking current permissions before publication. Retain legacy and changed-patch review requirements.
- Verify owned PR/issue closure and dedicated synthetic workflow identity, terminal state and complete jobs evidence. Exclude unneeded cancellation after verified cleanup, preserve partial CI proof, and retain ambiguous mutations for reconciliation.
- Use encrypted exact candidate filters to reduce unnecessary pinned-source downloads. Warm the phone repository map in bounded background batches when existing cache settings permit it, yielding to foreground work and honoring privacy, permission and source changes.

GitHub conformance and background preparation have focused production-source JVM and host regression coverage. Full Android, provider/device and live fixture execution are not qualified by these checks; the unchanged Android compilation memory gate remains required.

## GitHub test workflow reliability

- Default new integration checks to read-only, with separate disposable-fixture, exact-mutation and protected-resource modes. Persist prerequisite plans and exact fixture approval/cleanup scope before dependent work.
- Restore query-bound pagination progress across task reconstruction and apply bounded retry handling to GraphQL reads. Preserve earlier pages, detect cursor/page repetition and source changes, and report exact resumable failure states.
- Run host read-only qualification without requiring a fixture repository. Persist independent branch, commit, issue, PR, release, tag, workflow and search traversals, with explicit page-batch resumption and plan-bound mutation approval.
- Lead reports with a compact status summary, separate test-mode denominators and independent capability-domain health. Preflight blocks, explicit authorization denials, cached results and executed failures retain distinct meanings.
- Address all 11 open reports (#2887–#2897): normalize valid catalog selectors before runner validation, explain unavailable local GitHub tools without alleging remote authorization failure, complete the read-only acceptance contract, retain release/tag pagination diagnostics, and align report-receiver validation with the app's search-readiness metadata.

GitHub workflow reliability is covered by hermetic host and scoped JVM regressions. Full Android compilation and physical-device, live-fixture and Gateway end-to-end qualification remain separate requirements; no live disposable resources were created by this implementation task.

Issue resolution follows the requested action-taken criterion. The profile-tools-disabled report retains its explicit user configuration requirement; neither issue closure nor a local admission check establishes repaired external access or physical-device qualification.

## Pocket captions, speech flow and simpler voice settings

- Let English-only CPU Pocket use the same installed acoustic word-alignment pack as seven-language Pocket. Both new setup choices include that pack. Existing legacy English-only installations remain usable; shared-pack availability refreshes the selected runtime without replacing its voice or restarting a download.
- Recalculate audio reserves while waiting for slower CPU packets, retaining the original first-audio deadline, bounded queue and cancellation behavior. Disable idle spinning in the background alignment pool so it yields CPU time to speech synthesis. Natural punctuation and audio/caption frame mappings stay intact.
- Give speech priority over optional caption refinement: defer cold alignment loading until synthesis finishes, admit warm alignment against the live audio reserve and measured work, and cancel it as that reserve falls. Keep slow caption callbacks outside the audio producer's lock and reduce caption-copy overhead. Text-arrival gaps do not count as completed synthesis; turning captions off cancels optional work without stopping speech.
- Organize voice settings into **Voice**, **Languages** and **Setup** tabs with remembered scroll positions. Keep rate, volume, voice preview and output selection together; make reply and translation choices inline; place processing, timing and diagnostics under **Advanced**.
- Give the first-launch welcome, settings surfaces and model cards explicit theme text/background pairs. Remove duplicate voice selectors and the settings-only audio-route popup while keeping the conversation's quick controls.
- Add a themed AI-caption toggle beside Text chat. It hides spoken-reply captions while keeping recognition and translation-source text visible, and it does not interrupt the microphone or reply. Keep speech volume in the Voice tab.
- Show Stop while listening with a 24% size pulse, three times the previous 8% amplitude. Reserve space for the pulse; other active phases remain static and reduced-motion preferences are respected.
- Treat earlier playback measurements as historical under playback protocol 10. They remain readable and cannot qualify the changed reserve policy; English benchmark continuation also checks the shared alignment pack.

Focused host, Compose and native-reference checks establish the tested routing, layout and buffering behavior. Full Android packaging, physical-phone caption synchronization and audible speech naturalness still require current-revision device validation.

ONNX session construction cannot be interrupted once started after synthesis completion and can overlap a quickly started next reply. Legacy Moonshine alignment has no native inference cancellation. The fixes address reproducible caption interference paths; they do not establish freedom from all device resource contention.

## Portugal and Azores language preferences

- Separate the requested reply language from the installed speaking voice. Portugal keeps `pt-PT`, Brazil keeps `pt-BR`, and unavailable Portugal output remains visible text-only without selecting a Brazilian or Android system voice.
- Add Portugal/Azores region and island choices. New Azores selections start with São Miguel; existing unspecified islands remain unspecified. Replies retain European Portuguese spelling and grounded regional vocabulary, while the preference makes no claim of an installed accent voice.
- Preserve the requested variety through recognition, direct translation, saved preferences and replay. Portugal/Brazil translation requires an explicit source variety. Migrate the legacy Azores pronunciation dictionary without discarding saved entries.
- Keep active conversation ownership for admitted text-only replies, with stop, mute and lifecycle cancellation respected. Skip unrelated speech preparation and show the answer even when speech captions are off.
- Add an offline CPU Pocket Portuguese candidate/export and blinded listening-review workflow for separately supplied permitted speech, plus supplied-corpus ASR evaluation with per-island coverage and exact locale, processor, recording and run identities.

Jorge Ferreira and Starlight's Tony de Melo are recorded as spoken-interview reference leads for São Miguel and diaspora evaluation.

Portugal/Azores app output is text-only until a compatible speaking voice is installed. Artist interview links are reference leads, not acoustic observations or voice presets. No consented recording, real Pocket candidate, native-listener accent qualification or Android custom-state conversion was executed for this change.

Azorean evaluation tools validate supplied file identities and declared permissions/recording provenance; they do not authenticate speakers, execute recognition, establish physical NPU placement or grant model-quality qualification. Missing, failed, cancelled and skipped observations remain explicit.

## Voice volume, defaults and activity

- Add saved speech volume from 0% to 200%, with 100% as the original level. Local and Gateway speech apply smooth live gain without changing speech rate, pitch, audio frames or captions. Android system speech applies its supported 0–100% level when the next utterance is queued.
- Keep fresh, invalid and reset speech rates at 1.00x while preserving explicit saved rates.
- Make Nemotron 3.5 ASR Streaming 0.6B the default recognition model for English and multilingual setup. Automatic processing selects NPU on the exact supported device/runtime, or CPU otherwise. Install only the selected recognition pack and report NPU failures without retrying on CPU; preserve manual processor choices.
- Start admitted microphone capture while a cold recognition model prepares. Preserve early words and interruption pre-roll in bounded memory, keep cancellation and release ownership, and remove the startup-sound wait from microphone admission.
- Fade the voice background and central text between idle grayscale and active theme colors over two seconds. Show Stop during listening and active preparation/speech, with a stronger button pulse only while listening.
- Intensify the main visualization during microphone speech and audible AI output, with quiet/refill behavior and reduced-motion support retained.

Host and Compose checks cover the new controls, ownership, processor selection and animation paths. Physical microphone startup time, speaker loudness, real NPU execution, acoustic quality and device performance remain unmeasured; full Android and current-revision hosted validation are still required.

## Uninterrupted voice captions

- Preserve continuous Pocket synthesis and its original text boundaries with captions enabled. Send audio immediately instead of holding up to eight seconds for SDK timestamps or pausing between short alignment phrases.
- Refine English and multilingual captions on a bounded background CPU worker. Late results update current/future highlights on the presented-audio clock, while finished words and cancelled replies stay finished.
- Keep synthesis estimates, phrase fallbacks and acoustic results distinct. Caption backlog discards obsolete analysis without dropping, stretching or inserting audio; native model retirement and observed memory admission remain enforced.
- Publish Nemotron/Sherpa timing revisions even when the recognized text is unchanged, including late timing and previously unavailable boundaries that become valid as real input audio arrives.

Host continuity and cancellation regressions validate these code paths. Physical handset synchronization, naturalness, latency and resource contention still require device measurements; no flawless acoustic or accelerator claim is made.

## Open issue diagnostic follow-up

- Apply the accepted request projection to continuation searches, instruction reads and implementation replanning. Preserve literal quoted selectors and instruction filenames while excluding commands from pasted reports and fenced examples.
- Preserve bounded GitHub review failure identity in sanitized incident reports through the existing review-input category. Input versus output exhaustion and remote acceptance remain unknown unless separately observed.
- Add regression coverage for the reported 824-token replay envelope against a 704-token allowance, retaining mandatory control and honest delivery proof. Uncertain writes remain blocked when they cannot fit safely.

The issue sweep records the action and evidence for all 24 reports in `docs/repairs/open-issue-sweep-2863-2886-2026-11-28.json`. Diagnostic or regression actions do not establish affected-device recovery, restored provider quota or authorization, a completed live fixture campaign, or full Android qualification.

## Review requests and saved answer recovery

- Keep pasted implementation reports, quoted examples, elapsed-time captions and separators separate from the user's requested work. Preserve adopted checklists and explicit follow-up instructions.
- Keep implementation assessments read-only and require pinned source evidence. Planning and presentation use the same request projection, so report text cannot introduce new write, merge or release steps.
- Retain bounded claim-format repair state and completed batches across restart. Report exhausted, unsettled or input-limited verification with a matching recovery action instead of repeating the same failed repair sequence.
- Present answer coverage separately from implementation work and keep unrequested workflow-definition states out of the receipt-only assessment summary.

Scoped request, presentation and claim-recovery regressions do not establish full Android orchestration or physical-device behavior. Required current-revision Android CI and application qualification remain necessary.

Extended claim-repair diagnostics require a receiver advertising CLAIM_EXTRACTION_REPAIR_EVIDENCE_V1; reports containing the new values are held before submission to an older receiver.

## GitHub capability conformance and diagnostic repair

- Freeze repository, branch, exact SHA, account/authorization binding and tool/API versions for integration qualification. Invalidate changed targets while preserving owned cleanup.
- Follow full integration pagination within the original budget, reject cursor cycles, retain partial coverage and recognize explicit GitHub integration test wording from the diagnostic.
- Emit one operation-level conformance report with distinct terminal states, exact prerequisites, resource/cleanup proof and bounded secret-redacted HTTP observations.
- Require a dedicated private fixture repository for new self-test resources. Add durable host issue, PR, comment, label, commit, release/tag and workflow fixtures through the existing live acceptance entry point, including interruption reconciliation and safe duplicate handling.
- Reject wrong-revision repository context bundles before preparation and verify returned source identity; use observed branch/SHA provenance in coverage rows.

GitHub conformance host and scoped Kotlin regressions do not establish live fixture-account permissions, full Android execution or physical-device behavior. No live fixture repository was mutated during implementation; full current-revision Android and required CI qualification remain necessary.

## Intelligent execution and diagnostic ownership

- Separate observed physical HTTP attempts from logical invocations and correlated incidents. Count explicit acceptance dependencies by the latest retained task snapshot; partial or missing evidence stays unknown.

- Freeze selected schemas and replay into a prepared turn, then bind admission to the exact final provider bytes, selected runtime and permissions. Count complete requests on verified private llama.cpp runtimes; retain explicit estimates when serving counts are unavailable.
- Reuse identical authorized schema projections and clear stale acquisition focus when the remaining requirement moves to verification or waiting.
- Share bounded passive Gateway identity/contract observations while keeping mutation admission fresh. Coordinate repository maps by repository/ref, preserve resumable transfers and retain typed prerequisite and coverage evidence.
- Expose retained job heartbeat/progress ages and observation deadlines. Use bounded supported event replay with the original shared result reader; preserve cooldowns and selected authority. Report actual last-good map and pending-transfer identities.
- Coalesce unchanged validated metadata with bounded omission counts while retaining individual transitions, unknowns and physical HTTP records.
- Distinguish source-change, behavior-verification, remote-action, physical-device and release-publication requirements. Unchanged verified behavior can pass without an artificial edit; device and publication proof is bound to approved producers and verified packaged bytes.
- Preserve pre-readiness recognition uncertainty and microphone lease ownership. Correlate shared speech preparation cancellation once and retain the selected backend identity.
- Record compact network exchanges by default. Optional sanitized headers belong to the original capture lifetime; tracking, privacy and setting changes reject late observations.
- Prepare live Markdown syntax in the bounded background queue and add a release benchmark for streaming rich text while typing and changing font/theme settings.

These changes do not establish the audit's proposed discovery, passive-request or frame-latency targets. Physical-device voice, accelerator and acoustic-caption qualification still requires the matching device measurements described below.

## Multilingual acoustic word alignment

- Add a separate verified 313 MiB CPU alignment pack for all seven Pocket Multilingual languages. Align known spoken text with actual generated audio, preserving accented words, repeated words, source spans, speech-rate changes and playback-clock ownership.
- Include the pack in a fresh explicit multilingual setup. Keep existing queued downloads and saved configurations unchanged; offer an explicit upgrade in voice and translation settings, with progress, cancellation, retry and removal.
- Require complete valid acoustic intervals before a refinement is labeled acoustically aligned. Missing models, unsupported text, memory refusal and rejected matches retain native synthesis estimates or timed phrase captions with explicit evidence. Caption-disabled streaming skips alignment.
- Report forced alignment independently from ASR/SDK timing and hardware execution. Preserve legacy report hashes and introduce Unicode caption manifests for current playback evidence.

Real CPU JNI checks pass 14 public recordings across seven languages, plus mismatch, silence, sample-rate, warm reuse and cancellation controls. Learned CTC boundaries remain estimates on a 20 ms grid; human-annotated word-boundary accuracy and physical Android synchronization, latency, thermal and battery behavior remain unmeasured. Acoustic preparation and refinement run independently of audio delivery. Full Android and current-revision CI qualification are still required.

## Translation and Pocket caption device follow-up

- Keep automatic bilingual recognition on the selected Nemotron model instead of forcing Android speech recognition. Offer **Use local translation** or its recognition download directly from the translation settings and Android service recovery screen, preserving the selected languages, voices and reviewed draft.
- Keep Pocket CPU, multilingual and compiled GPU/NPU captions on the emitted-audio timeline while preserving native synthesis boundaries and incremental input. Missing or mismatched alignment keeps synthesis timing or a whole-phrase caption.
- Offer the optional English word timing pack for CPU Pocket as well as compiled Pocket. Keep phrase cues separate from per-word benchmark evidence and preserve legacy report imports.

Pocket Caption Sync never promotes SDK estimates to precise words. Missing acoustic or clock evidence uses exact phrase ownership or static text. A single resident-aligner startup allowance is limited to 250 ms; analysis does not delay mid-stream audio. Physical word-boundary accuracy, all-audible-word coverage, long-session drift, Bluetooth latency and GPU/NPU execution remain unmeasured by host regressions.

## First-run voice language choices

- Offer English-only and multilingual setup before downloading voice models. Both choices select Nemotron 3.5 ASR Streaming 0.6B with one processor chosen before download: supported NPU or CPU. English uses Pocket streaming CPU; multilingual uses Pocket Multilingual CPU.
- Download the chosen recognition and Pocket packages, plus the acoustic word-alignment pack for new multilingual selections. Reuse verified files, show progress and provide cancel/resume. Preserve old two-pack selections and exact selected identities across Android scheduling; reject stale cancellation or incompatible saved manifests.
- Save recognition and speech settings together with recoverable pending operations. Preserve existing configurations, keep supported recognition locales and choose matching Pocket reply voices where available. Display recognition and reply languages separately.
- Automatic Nemotron selection checks the exact supported SoC and trusted prepared QNN libraries. Supported devices select the NPU pack even when it still needs downloading; other devices select CPU. Accepted setup plans retain their exact processor across restart, and execution never switches processors automatically. First-run host checks do not qualify handset microphone accuracy, speech quality or accelerator execution.

## Streaming recognition integration

- Add selectable Moonshine Streaming Small/Medium, streaming Zipformer English/French and Nemotron 3.5 recognition, with verified processor-specific packs, persistent model/language/thread selection, cancellation, prewarming and safe native retirement.
- Implement real Nemotron CPU, supported Qualcomm Adreno GPU and SM8750 HTP routes, observed provider receipts and direct mapping of published NPU contexts; retain failure or mixed execution instead of claiming unobserved acceleration.
- Carry native word intervals or token starts through Voice Mode and translation-source captions, with immutable timing inspection, exact stream/revision admission and no invented token endings or playback-clock substitution.
- Extend the resumable voice suite after quick Pocket/LiteRT screening with paced recognition fixtures, matched automatic CPU calibration and explicit whole-device thermal/battery evidence boundaries.
- Repair the current-head investigation-tracker compilation failure by passing the existing run-owned tracker, and restore complete secret-history fixture inputs while retaining every real scanner control.

### Recognition qualification boundaries

- Expanded streaming recognition has no physical Adreno/SM8750 HTP, acoustic boundary, sustained thermal or battery qualification from host tests. Nemotron NPU requires its exact SM8750 context pack; GPU uses a distinct large FP32 pack and may include CPU operations.
- Recognizers supplying token starts do not establish acoustic word endings. Unsupported timing stays unknown, and the pinned Sherpa packs do not provide dictionary recognition bias; output pronunciations retain their existing behavior.
- Large model-install diagnostic counts require the updated VOICE_LARGE_MODEL_INSTALL_EVIDENCE_V1 report receiver. Clients preserve approved reports and reject unsupported destinations before sending those extended counts.

The expanded recognition request remains subject to its exact-head CI and target-device qualification before merge or publication. See `docs/repairs/streaming-recognition-integration-2026-11-28-task.json` for observed checks and outstanding evidence.

## Translation and Pocket playback repair

- Include the interruption recorder in microphone retirement and share one cleanup-observation deadline across handoffs. Failed destruction retains its recorder and lease; late or stale confirmations cannot restart capture.
- Reuse the qualified Android speech service after quiet recognition turns, preserve rate-limit and service recovery reasons, and wait for confirmed microphone release when switching recognition engines.
- Prepare the multilingual voice model while listening and retain it when the accepted translation selects another voice from the same model. Stop still cancels the owner performing preparation.
- With captions enabled, release Pocket PCM as it arrives and apply delayed metadata independently. Keep caption timing through supported playback recovery and verify with blocked-timestamp continuity regressions. SDK estimates remain separate from acoustic alignment.
- Stage verified Qualcomm dependencies beside Pocket's private NPU compiler and dispatch libraries, and enable the context-backed LiteRT compiler cache. GPU/NPU preparation failures identify the failing component and remain failures; native status codes not exposed by the pinned SDK remain unavailable.
- These repairs do not establish successful physical Pocket GPU/NPU playback, microphone or acoustic accuracy, sustained thermal behavior, or battery qualification. Full checks for the changed revision remain required.

## Conversation intelligence diagnostic follow-up

- Preserve bound recovery schemas during description compaction, keeping their underlying API contract and invocation identity exact.
- Reserve serialized result framing before replay preparation and retain mandatory choices and runner instructions through source compaction and private saved-page reads.
- Fit replay using complete serialized result envelopes, including escaped content and retained task context. Keep pending calls, owed pages and priority evidence intact, and acknowledge only results included in the final request.
- Give oversized required tool schemas one annotation-only compaction attempt at the round admission gate. Validation, authorized actions, reply space and safety reserves remain unchanged; irreducible requests still explain their shortfall before dispatch.
- Continue recovering missing GitHub pages when native receipts prove new files or records were received. Incomplete coverage stays incomplete, with the original source fences and task allowances intact.
- Preserve the original accepted GitHub task while saving later criteria and decision timing separately. Resume validates those versions, retains answered choices, and reports unreadable or conflicting saved evidence without replaying work.
- Retain unfinished acceptance details alongside the actual runner stop, and preserve typed local checkpoint failures in incident reports.
- Count fresh CI results before shortening them for the next prompt, and give hidden GitHub tools a bounded discovery turn during all-tools verification.
- Recover a completely rejected oversized tool batch once within the accepted allowance, without dispatching a rejected prefix.
- Settle blocked and missing-evidence Combined stages correctly, preserve approval-wait reserves, and stop optional page opening after the shared work allowance is exhausted.
- Preserve exact known local admission and application failure codes in diagnostic reports, and skip background repository synchronization for currently unconfigured or disabled profiles.

New diagnostic cause values require an updated report receiver; clients verify support before sending them.

## Pocket default and benchmark follow-up

- Use English Pocket streaming CPU by default and in first-launch setup while preserving explicit saved engines and cancelled installations.
- Add separate pinned English Pocket GPU/NPU graph packs, LiteRT CompiledModel streaming, per-pack voice controls and exact benchmark identity with requested hardware kept separate from observed execution.
- Run essential Pocket/LiteRT playback, interruption recovery and speed trials before long native and language sweeps; export explicit coverage and measurement scopes.
- Recover one timed-out Android language support probe with a fresh on-device client inside the existing deadline; preserve unavailable reasons and late-callback fencing.
- Measure detected speech end to presented answer audio once per accepted captured turn, excluding replay and acknowledgment cues and preserving diagnostics privacy.
- Retain typed size limits and compact diagnostic summaries for oversized checkpoints, preserve resumable capacity deferrals, and correct stale CI assertions while preserving failure and receipt checks.
- Keep Pocket captions synchronized through word-end corrections, speech-rate changes, trimmed pauses and updated playback clocks. Require complete lexical cue coverage in native smoke checks. Corrections that move behind playback retain observed timing boundaries; unusable caption intervals are omitted without interrupting valid audio.
- Add local final-audio caption alignment for compiled Pocket GPU/NPU with an explicitly installed caption pack, a bounded background analysis copy and separate alignment provenance. Unmatched words remain untimed instead of receiving invented durations.

Android build **154** and Windows Gateway **18.1.7** use the Gateway 18 contract.

This version pair supersedes Android 0.9.66.18 (build 152) and Gateway 18.1.5 for the intelligence upgrade in PR #2651. PR #2646 requested the earlier versions from main commit `6435462ac6f306d63b720205a9f2aafc33de1e4d`. This release keeps its sixteen build-151 runtime repairs and adds the changes listed below.

## Changes

- Translate each voice utterance to the opposite side of a saved language pair, with independent streaming voices, local direction detection and cancellation-safe preparation before submission. English translates to French with Estelle; French translates to English with Azelma by default. Both languages and voices can be changed.

- Preserve application-owned unknown Combined append recovery causes in public diagnostics, retaining saved-cursor review requirements and preventing uncertain request replay.

- Voice Mode shows a neutral microphone while idle, a fading theme highlight while listening, and a steady highlighted Stop while generating or speaking. The same states appear in the transcript view and respect reduced-motion settings.
- A new voice chat begins listening once its profile, audio and microphone permission are ready. Completed spoken replies return to listening with one microphone cue; Stop, errors and leaving the foreground cancel that continuation. Button sounds default on for new settings while saved off choices remain off.

- Reopen saved GitHub conversations only after their original room identity and privacy are verified, preserving the completed transcript and run history. Missing or incompatible rooms show recovery guidance; failed storage restoration can retry the same room, and an explicit new-chat request still creates a separate conversation.
- Preserve the actual stopping reason in a GitHub integration report when execution reaches its limit or stops making progress, retaining completed evidence and unfinished checks.
- Preserve diagnostic size and shape limit reasons, resumable protected-read deferrals, completed pagination correction chains, and blocked report outcomes. Run the focused Android regressions before the full qualification suite with separate result artifacts.
- Bound isolated benchmark resource queues, validate profile configuration before admission, and retain preparation phases, queue deadlines and privacy-safe blocker identities.
- Separate run-level preparation and explicit stop causes from fixture attempts; preserve unstarted fixture identities and link dependent dispositions to one causal incident.
- Keep manifest-based warmup denominators stable, separate cancellation and not-started coverage, exclude setup from task effort, and distinguish progress, score eligibility and observed quality.
- Explain Standard benchmark coverage, retain honest dispatch and validator provenance, redact endpoint addresses in friendly profile labels, and distinguish root incidents from affected cases.
- Share GitHub account-repository discovery scope, prioritize exact tool names, and preserve typed diagnostic size limits and resumable capacity deferrals.
- Voice benchmark campaigns prioritize quick engine comparisons, retain and resume compatible checkpoints, correctly record microphone and Moonshine probes, isolate recognition discovery per locale, and honor Auto CPU calibration without changing manual thread sweeps.
- Native Kokoro rejects the benchmark-observed long all-minimum GPU duration pattern; compact HTP can retain five exact shapes with at least 4 GiB observed free memory and a 2 GiB estimated retention ceiling, with pressure-driven eviction and versioned native receipts.
- Translate every voice utterance directly into the selected language, including questions and commands. Translation excludes conversation history, persona, tools and task controls; literal translated text cannot become a tool call or progress message.
- Preserve voice pitch when changing streaming speech speed, map captions to the adjusted audio, and revise future estimated word timings without moving words already heard.
- Expand pronunciation dictionaries with regional profiles, technical readings, a correction form, spoken-text previews and reviewed import/export.
- Expose eight English Pocket voices, fourteen voices in an optional multilingual Pocket pack, and five Phonon voices. Keep model installation explicit and show the packaged CPU-only capability accurately.
- Bind caption offsets and streaming comparisons to observed output devices, retain timing provenance, and separate measured latency from independent acoustic quality qualification.
- Keep orphaned Gateway workers single flight until the physical worker exits, so cancellation and reconnect cannot dispatch a second generation for the same job.
- Recover malformed local catalog lookups without selecting an action or identifier for the user; preserve independently admitted repository reads after a discovery failure and report missing source selectors explicitly.
- Verify complete large GitHub plans across durable bounded windows, retaining every criterion, exact receipt and authorization binding across interruption.
- Preserve accepted controls, pending tool protocols and native saved-page reading evidence through continuation; reserve proof-acquisition calls consistently with the shared task allowance.
- Fit automatically allocated output to small-model context capacity while retaining required inputs and read schemas; explicit output limits and hard result budgets remain enforced.
- Return owner-bound recovery guidance for Gateway jobs awaiting client results, including the original job and pending handoff; resume exact retained results without replaying uncertain work.
- Retain typed research, dispatch and upstream provider failure evidence, and explain settings changes without claiming that an already dispatched request was unsent.
- Keep dictated words after rejected voice admission and explain read-only or uncertain Gateway conversations; preserve primary and fallback playback causes with bounded CUDA readiness guidance.

- Reopen unread retained CI logs locally, preserve their authorized recovery cursors through reuse and compaction, and distinguish downloaded evidence from evidence actually delivered to the model.
- Fit exact whole-line source excerpts into small Gateway context windows while keeping omitted lines ineligible for edits.
- Preserve accepted task authority across a compatible intelligence-level increase after restart, and use the original verification reserve to collect missing CI results for the exact published commit and run attempt.
- Preserve deadline provenance through recovery and diagnostic reports. Deliver checkpointed, validated Gateway text before slower diagnostic persistence.
- Require an observed positive caption-renderer count before voice playback or restored benchmark reports can qualify successfully.
- Keep older saved user-choice waits neutral in session audits by checking their original receipts, while preserving genuine failures and the complete visible failure-group window.
- Voice translation reserves space for the first line of dictation at the selected text size. Long control labels stay within two lines, and the reply-language list scrolls with its explanation.
- Recover saved GitHub pages displaced by chat history, fit required read schemas to small models, name missing evidence in partial reports, and cite CI failures beyond the first log page.
- Translation mode shows your words at the top and the translated reply below. The prompt fades in as you speak, stays through playback, and fades away when the microphone starts listening again.
- GitHub chat answers questions about problems experienced in the conversation from earlier run outcomes. Interrupted branch reviews show revision-bound coverage and remaining files. Private page reads retain bounded notes, and claim verification resumes at the smaller request after an output limit.
- Gateway GitHub chats honor the saved reasoning preference and request the CI tools needed for the current task. Continue keeps the accepted request and verified evidence within the selected model’s context limit, and can restore a displaced tool after verified progress.
- Gateway keeps the completed answer and any received usage when its stream watchdog closes a Windows connection after the finish marker.
- While the microphone is active, Voice Mode prepares authorized tool catalogues and searches saved memory locally as words settle. Later turns reuse session metadata and exact matching recall. Translation skips these preparations.
- Tap the central microphone to listen or finish speaking. Stop cancels the current voice turn and playback. Choose a reply language beside Text chat to switch the written and spoken reply together, or select Translate only to hear a direct translation.
- Carry issue-intake evidence through Android and the report service. Android checks for service support before sending a report containing this evidence. When a truncated tree omits a file, read it only after verifying each directory identity and preserve successful ranges in the same request.
- Session reports use earlier turns in the same chat. A resumed Gateway job keeps its original owner, and attached evidence or an explicit repair follows the selected workflow.
- Use a fresh empty issue inventory to complete issue-only repair requests. Base session reports and progress previews on retained tool events and carry verified obligations into continuation.
- Open GitHub mode directly for one eligible account, require an explicit account and host when several are available, restore later-page installation access without losing drafts, and identify unavailable explicit Gateway routes.
- Fit pinned repository excerpts to the actual remaining request capacity while preserving bounded memory capture, source identity, whole-line ranges and explicit unread pointers.
- Reuse identical retained evidence at capacity and pause a Gateway job durably when a new stage result cannot be saved, preserving original operation receipts without automatic replay.
- Make engineering a built-in Gateway experience, remove the persistent GitHub chat toggle card, reject old disable commands and show exact readiness while preserving owner, repository and revocation checks.
- Enable integrated GitHub Copilot through a versioned default migration, preserve later explicit off choices and exact conversation bindings, and show its task purpose and observed phase in progress previews.
- Recover full-queue follow-ups transactionally, release model slots when admission callbacks fail, and exclude terminal failures from open-work counts.
- Add Windows supervisor cancellation for retained jobs from old device identities, durable command readback, paginated host history and reversible removal of confirmed terminal entries.
- Default new Gateway tasks to evidence-guided next actions while retaining accepted request, conversation, recovery and rejection identities.

- GitHub mode preserves pinned source lines through prompt preparation and records exact citation links. Windows bridge commands, XAML handlers and current-session source are available to structural search. Oversized repository trees can be continued.
- Jobs projects only the visible page of full records and shows shared pending capacity. Copilot uses the same prompt and branch constraints on Android and Gateway. Windows Native products can grade 30 independently labeled source questions across Kotlin, Python and C#.

- Embed matched native-product benchmark campaigns in the Windows Gateway app, with editable preregistered controls, original capture imports, independent supplied-answer grading, original-request recovery and unknown-preserving scoreboards.

- Streaming voice replies preload the selected local speech library, keep nearby sentence endings together, and play completed words while additional reply text is pending.
- Voice settings now have one **Run full voice benchmark** button and one JSON export. It measures microphone input, recognition accuracy, multilingual pronunciation and word timing, native and LiteRT processor routes, offline Android voices, and a selected CUDA Gateway. The run includes warm and cold synthesis, interruptions, Auto CPU thread calibration, and 1-, 5- and 10-minute playback tests. Completed and interrupted measurements survive reopening the app.
- Voice Mode can play French and other installed voices through standard Kokoro when an optimized GPU or Snapdragon pack is missing. Driver startup and clipped output are checked before playback, and accelerator caches and voice verification are renewed after firmware or app updates.
- Voice Mode can speak one brief acknowledgment in the selected language while an answer is pending. A running lookup gets a search cue, and quick answers take priority. Speech model preparation overlaps audio setup, and stable opening words can play during a provider pause.
- A spoken acknowledgment now hands off to the complete answer even when the app is in the background. French punctuation spacing is respected. Switching chats preserves the playing reply until you explicitly select another, and tapping its notification returns to the original message.
- Voice Mode now keeps an active spoken reply playing after you switch chats or leave the app. Its notification opens the source chat and includes Stop. The selected speech language reaches Kokoro's phonemizer, and each language has its own pronunciation dictionary. French supports accented terms, elisions and multiword names. Compatible GPU and NPU routes retain their accelerator when switching to multilingual Kokoro. Native CPU speech can use up to 16 threads, within the device's available processor count.
- Recover missing pull-request list and changed-file pages at their verified revision, restart implicit traversals when the head changes, and report deadlines with the remaining work.
- Use one capacity-bound context plan before optional repository context, with a usable tool replay reserve, current-request protection, compact schema staging and retention of the previous user request.
- Keep compact GitHub overflow compact, bound recent-commit reporting to observed rows, advance repeated saved cursors only from proven progress, and preserve evidence identity through review projections.
- Bind CI discovery and summaries to the selected commit, scope and freshness window; require complete pagination before reporting a complete inventory.
- Support commit-SHA all-checks watches, recover invalid watch selections before dispatch, and let independent pinned reads complete while preserving write ordering.
- Use bounded visible-output recovery for automatic mechanical GitHub work while preserving explicit Deep/Maximum reasoning choices and existing output ceilings.
- Prioritize first-party source and tests over vendored trees, version index cursors, and qualify bounded graph samples with honest partial-coverage reports.
- Isolate settled transcript rows from unrelated progress changes, avoid redundant layout updates, and report delivered frame callbacks and observation gaps.
- Reuse identical redacted diagnostic bodies without losing event envelopes; verify body references and record detailed protected-export phase durations.
- Classify quota failures including HTTP 200 error envelopes, retain bounded credential-scoped recovery delays, offer verified provider billing links, and group repeated pending quota incidents with immutable approval identities.
- Retry passive MCP discovery after a saved connection revision repairs configuration, while preserving per-connection backoff and native GitHub isolation.
- Qualify the recognized ChatML reasoning toggle with exact synthetic-turn boundaries, distinguish unrecognized controls from unsupported controls, preserve explicit Off, and provide selected-model load/recheck recovery with stale-selection cancellation.
- Unify repository scope in ordinary and GitHub chat; preserve verified Gateway owner grants and revocations, avoid unchanged-settings database writes, and keep profile/model selection fixed through foreground and queued preparation.
- Carry one effective context ceiling and provenance through GitHub planning, replay admission, continuation and provider serialization, reserving a usable evidence envelope.
- Refresh and restore exact OpenRouter alias metadata with its original observation age, and use the lowest advertised compatible reasoning effort for AUTO visible delivery while retaining explicit fixed settings.
- Complete trusted direct lookups and current-revision CI observations through the existing verification gate before another provider round; retain selected source identity and canonical CI evidence coverage.
- Separate durable provider waits, tool handoffs, transport recovery and output/no-progress allowances, retaining original failure details and useful partial reports across restart.
- Reuse immutable repository source and lexical reference catalogs across tasks, select bounded caller/test/configuration neighborhoods, and show prepared excerpt coverage.
- Expose accepted qualification scope and distinct passed, blocked, untested, failed and excluded capability counts with exact prerequisite groups.
- Apply the same request-scoped GitHub planning and verification to native plugin chat and GitHub mode. Stage schemas and replay within verified model limits, recover from bounded output and provider waits, and watch checks at a specified commit.
- Use built-in engineering for verified Gateway owners, restore the route and wake the selected local model on send. Preserve grants and individual job controls and avoid database writes when polling unchanged owner settings.
- Add behavioral regression coverage for the recorded budget, completion, repeated-wait, evidence-reuse, source-selection and qualification scenarios.

## Unified intelligence and interface update

- Saved choices show a waiting state in tool history, do not trigger automatic failure reports, and retain their original receipts when resumed.
- Persist GitHub decisions before presentation, park waiting invocations without occupying model workers, retain original task and profile identity, and exclude user waits only from relative active-time allowances.
- Collapse the full GitHub header to one saved arrow control, use standard report modal ownership, match startup surfaces to supported theme colors, and engage the conversation anchor on manual bottom arrival.
- Show Resume and Discard for persisted interrupted runs, preserving existing original-job reconciliation, tool receipts and provider-aware checkpoint recovery.
- Maintain Gateway repository branches between conversations and reconcile verified compressed structural deltas on Android connection, preserving the previous valid snapshot until a complete transfer validates.
- Prioritize essential repository source and reuse immutable blobs on Android, with bounded parallel retrieval and resumable discovery of truncated trees.
- Route general questions and research in GitHub chat without unnecessary repository work; reuse captured same-conversation research findings under current authorization and source verification.
- Precache authorized tool definitions and exact schema costs in the existing encrypted store while retaining current executor permissions, selected profile restrictions and bounded model-facing schema admission.
- Provide a one-button Standard profile benchmark with nine weighted categories, coverage-aware scores, history and export, while retaining native campaigns and diagnostics under Advanced.

## Qualification and remaining limits

- Voice turn-cycle host tests and Android API compilation do not establish physical microphone/speaker behavior or full Android qualification; exact-revision hosted gates remain required.

- Compiled Pocket GPU/NPU graphs have no native word timestamps. Optional English final-audio alignment runs in the background and may arrive after a word has played; other captions use observed audio at phrase granularity. Inferred word timings do not establish perfect acoustic alignment.
- GPU duration rejection is a conservative fallback guard, not proof that the underlying driver/model precision defect is repaired. Five-shape compact HTP admission requires fresh physical-device performance and memory qualification; estimated residency is not a hard allocator limit.
- MediaPipe Pocket and Phonon packs remain CPU-only. Experimental compiled Pocket GPU/NPU uses a separate English graph pack; physical processor placement, audio quality and speed still require target-device qualification.
- SDK caption timestamps remain estimates. Forced acoustic alignment, physical-device pitch/naturalness, translation faithfulness across providers, and output-route latency require independent device measurements.
Publication requires successful validation of the final PR head, main revision and signed artifacts. The release workflow records source identity, checksums, signing/provenance evidence and publication receipts.

- Unified Reliability v2 is not complete; this scoped release does not certify the broader milestone or unexecuted scenarios.
- Physical Android frame timing, export latency, model behavior and Windows-to-phone networking still require measurements on the target device and services. Automated regressions establish their tested behavior only.
- Provider balances, account/project/key limits, external rate limits and unavailable servers remain external conditions. Recovery controls do not replenish quota or override a provider rejection.
- Explicit local reasoning On/Off remains blocked unless the exact selected model and runtime provide a recognized, fresh template-control proof. Auto must be selected explicitly when that proof is unavailable.
- Bounded graph qualification demonstrates the selected first-party sample; it does not claim that every file or repository integration was exercised.
- French pronunciation, sustained background audio, GPU/NPU performance and end-to-end speech latency still require physical handset qualification. Host regressions exercise language selection, streaming and service ownership, acknowledgment handoff, parallel audio preparation, CPU thread scheduling and accelerator fallback.
- Unified Reliability v2 is not complete. This release qualifies the scoped GitHub mode and repository-context changes; broader program acceptance remains independent.
- Live provider answer quality, remote token savings and physical-phone latency require matched measurements. Deterministic and hosted regressions do not establish a measured intelligence score or superiority over another coding product.
- Repository caller, import, test and configuration relationships are bounded lexical candidates. Prepared source excerpts may be trimmed by final request admission and do not establish exhaustive repository coverage, compiler resolution or executed tests.
- OpenRouter capabilities are bound to the observed exact model ID and freshness window. Unsupported or custom-route capabilities remain unknown; explicit fixed reasoning settings retain their selected behavior.
- Qualification prerequisites, uncertain writes and missing source or execution evidence remain explicit. Recovery does not expand permissions, replay uncertain mutations or convert unfinished acceptance criteria into success.
- The repository and gateway regressions include simulated transports. Physical handset execution and live side-by-side model quality have not been measured for these changes. Provider quota and explicit reasoning-off support depend on the selected backend.

- The native campaign controller has no measured product-quality results. Synthetic fixtures and portable presentation checks do not establish Windows installation, native product execution or comparative superiority.
- Full voice benchmark measurements depend on the installed models, Android speech services, physical output route and device thermal state. Synthetic speech recognition and waveform measurements cannot rate human-perceived pronunciation.

Published tags remain immutable, and a passing earlier revision does not qualify a later commit.

- Source retrieval measurements and host fixtures do not establish handset performance, an upstream Copilot entitlement, or an installed-product quality score.

- The Standard nine-category benchmark uses original synthetic reasoning and offline engineering fixtures. It is not an official SWE-bench score or proof of live production performance; missing evidence prevents a comparable overall score.
- Theme variants, process-death recovery, predictive-back dismissal, 24-hour choices, physical handset performance targets and final installed Windows-to-phone synchronization still need device qualification. No improvement percentage is claimed from source changes.
- Gateway synchronization transfers bounded structural source identities and lexical candidates. A completed transfer can still have partial source coverage; cached schemas and historical research never grant current execution authority.

### Diagnostic follow-up qualification

Reports #2794–#2827 were individually actioned under the requested closure rule. Guard validation and diagnostic repair do not establish recovery of external DNS, unavailable content, provider quota or intentionally disabled profile tools; retained Android receipts remain baseline evidence.

### Two-way translation qualification

Android-service automatic bilingual recognition requires Android 14 or later, a compatible on-device service and both installed language packs. Selected Nemotron supports local automatic pair capture. Pocket Multilingual is installed explicitly for paired voices; host checks do not establish physical recognition or acoustic playback accuracy.

### Repository graph and engineering intelligence follow-up

- Reconcile exact previously implemented GitHub check-pagination, Gateway task scheduling and specialist context propagation, bounded graph traversal, and encrypted historical repair retrieval paths with the scoped candidate.
- Bind JVM compiler evidence and cached projections to the admitted source manifest, report partial comparison coverage without inventing method additions or removals, and bound selected-method expansion.
- Index literal CMake target, source, include and link relationships, recognize native test paths, and refresh existing graph manifests while retaining compatible exact-blob source fragments.

Gateway CMake relationships remain literal build candidates, not resolved conditional configurations or executed native builds. JVM impact uses the observed compiler artifact and admitted source manifest; incomplete comparisons do not establish changes outside that coverage. Hosted and physical-device qualification remain separate.

### Gateway source-sharing and verification clarity

- Expose explicit Gateway source-sharing readiness for the selected repository, account, AI model and host; block repeated automatic source acquisition after an exact pre-dispatch sharing rejection; separate verified, failed and not-verified conformance counts.

The source-sharing check respects explicit consent and Privacy Mode. A blocked or incomplete graph does not establish a source-level defect; the updated report does not certify live mutation, CI execution, cleanup or physical-device behavior without corresponding observed evidence.

### Benchmark execution and evidence

- Separate intelligent engineering reasoning from raw capability and saved-profile benchmark cohorts, retain tool attempt evidence, and continue independent fixtures after confirmed retirement.

Offline benchmark fixture recovery and the intelligent execution policy require current-head Android and provider qualification; no new live provider score, resolved model revision, physical device performance or release qualification is established by source changes.

- Keep original fixture grades while separately reporting verified assisted delivery, bound known pre-dispatch repair, and project only redundant rejected error bodies while retaining all original call identities and exact successful evidence. Projection character counts are not provider token savings; live execution remains unqualified.

- Resume an interrupted remote Standard benchmark only from a verified between-case checkpoint on the exact source and unchanged profile; retain committed receipts, never replay uncertain attempts, and keep resumed results unranked. Local, live engineering and interrupted-in-flight cases keep their existing recovery rules.

- Report eight independently qualified offline benchmark capability tiers, separate observed progress and final-answer arrival, preserve bounded provider transport timing and model identifiers, and flag sampled low battery, thermal and memory conditions without claiming live qualification. Provider-reported model names do not establish immutable model revisions; PSS observations do not diagnose leaks.

- For hosted remote Standard benchmarks, scope positively retired JSON/tool readiness failures to their exact dependent fixtures, preserve all probe evidence, continue independent cases, and keep full readiness unverified. Native, live engineering, audit-bound, uncertain and provider-wide failures retain their existing hard gates.

- Validate frozen case identities and dependency ordering before benchmark dispatch; retain per-round adapter settings, cache observations, and positive provider confirmations without inferring an immutable serving revision. Unobserved confirmations and provider revisions remain unknown.

### Additional scoped qualification limits

- The registered Sopro candidate remains disabled. Tokenizer, reference/session wiring, actual LiteRT execution, waveform parity and physical/acoustic qualification remain outstanding; registration is not runtime acceptance.
- The diagnostic replay and pagination regressions are source-bound; live build-153 incident reproduction, complete conformance and exact-head CI remain required.
- Shared tool-call retention now enforces both entry and conservative byte budgets. Active results retain their request ownership; physical-device memory behavior still requires measurement.

The Sopro publisher-tokenizer parity host check is distinct from Android runtime tokenizer and reference/session integration; a passing host check does not enable the candidate or qualify LiteRT playback.

The Sopro emulator smoke uses a disposable x86-64 emulator and synthetic eSpeak audio only; it does not qualify physical handset playback, human pronunciation quality, native Azorean accent authenticity, or GPU/NPU execution.

### Additional Sopro host DSP qualification limitation

The Sopro DSP oracle and Kotlin parity harness use deterministic synthetic host inputs; they do not establish human-perceived speech quality, reference-voice fidelity, physical handset execution, or Azorean accent authenticity.

- Intelligence scalability has source-bound host regressions and controlled work-count/allocation evidence. Full Android, exact-source hosted workflows and signed publication remain gates; physical handset latency, installed Windows-to-phone behavior and live-model GPU throughput are not established by host fixtures. Cold compaction is explicit and offline, and unsupported backend memory telemetry remains unknown.

## Diagnostic intelligence recovery (December 5)

- Preserve supported GitHub work through durable local-memory waits with owned resume, unchanged task deadlines and receipt reconciliation.
- Coordinate optional cache release and avoid repeatedly rebuilding the full receipt corpus while planning.
- Save a bounded active/latest-terminal incident envelope before bulk diagnostics; park ordinary collectors under pressure and resume committed cursors.
- Retain conformance feasibility, selected-action budget/reason and page-expiry evidence; preserve workflow and fixture cleanup prerequisites.
- Keep healthy required tools and targeted source reads independent of optional connection discovery and background indexing.
- Show waiting work consistently in chat and Combined Mode, and add constrained 256 MiB receipt/recovery coverage to the existing CI gate.

Qualification uses exact source identities. Controlled host memory-pressure regressions do not establish physical-device or QNN/GPU performance. Unsupported continuation owners remain blocked with their specific saved-recovery requirement.

## Additional scoped qualification limitations

- Open-issue cohort disposition is administrative action; the check-inventory regression is added but not executed in this sweep. External provider, privacy, device and original run outcomes are not certified.


### Gateway 20 retained intent and workspace progress

- Retain source-bound compound task intent and covered physical mutation restrictions; add artifact-backed JVM hierarchy/possible dispatch, shared adaptive Android observation and verified workspace dependency, acceptance and CI progress. Preserve concurrent branch work, exact source identity and existing authority, memory, signing, CI and publication gates.

The second December 12 feature batch identifies 253 of 400 implementations, with 147 still partial. Its portable owner, compiler and caller-route evidence does not establish full Android/Compose/Room/WorkManager integration, physical Android or Windows behavior, current-head CI, the seven remaining mandatory scenarios or signed publication.

## Pocket Caption Sync plugin

- Replace Pocket's live caption owner with a deterministic session driven by final PCM and successfully written output frames. SDK estimates cannot become word highlights; uncertain clocks use explicit phrase or text precision.
- Add true open-prefix acoustic alignment for incomplete Pocket audio, bounded rolling capture, one active/one pending analysis window, exact replay/source identities, and direct recovery from late results without catch-up animation.
- Keep five-line captions, hold the last supported word through natural pauses, retain subdued explicit completion, use fixed 140 ms line motion, and preserve manual Follow and reduced motion.
- Record protocol-12 plugin counters and provider capability separately from acoustic accuracy. Add the portable core to required PR/release test jobs.

Implementation contract and physical targets: [Pocket Caption Sync](docs/architecture/pocket-caption-sync.md). Regression receipts are source-bound and do not establish physical-device synchronization, real-model accuracy or release readiness. The existing exact-head Android, main, signing and scoped-publication gates remain unchanged.

### Concurrent evidence scope

The retained December 12 diagnostic and Gateway receipts describe their recorded sources and declared host boundaries. Historical baseline failures are intentional controls. The desktop receipt-v3 has source inputs that differ from the combined release candidate and is not current-head qualification. These records do not establish full Android, installed Windows-to-phone, live authorized GitHub/provider, or physical-device qualification; exact-head required workflows remain mandatory.

### Preserved earlier Pocket evidence boundary

The earlier native-host results retain this original qualification limit:

Pocket output without an available, accepted alignment keeps native synthesis estimates or audio-timed phrase captions. Optional English and multilingual alignment runs in the background and never gates speech delivery. Native host and regression results do not qualify physical handset microphone capture, audible synchronization, or GPU/NPU execution.

### Release qualification repairs — December 12

- Compact JVM compiler evidence using a lossless shared-symbol schema while preserving all methods, calls, hierarchy, source and runtime provenance and the existing transport and expansion bounds. Isolate pure compiler readers from optional network dependencies and require their runtime modules in package integrity checks.
- Extract GitHub evidence metadata into four non-inline stages to address the observed DEX method-size failure, preserving original authorization, task identity, ordering and persistence fences. Current packaged Android measurement remains required.
- Retry one additional 20 ms encoder frame of retained Pocket PCM after an unanchored early prefix rejection, including when a busy request retires without a later audio callback. Preserve the regular 250 ms cadence, first-two-second limit, accepted-anchor, cancellation and ownership fences, and native acoustic thresholds. Retain positive and failing-control Kotlin evidence and offline native results for 28 source-bound recordings.

The December 12 release-qualification repairs have source-bound host, compiled Kotlin and production JNI evidence. Cached Pocket-generated PCM is not a new synthesis capture; host results do not establish full Android packaging, physical-device caption synchronization, Windows installation, live GitHub/model qualification or signed publication. The full Android JVM index size and DEX method size require current-candidate hosted measurement.

- Repair Windows regression fixtures to preserve exact source and output bytes, close receipt-inspection SQLite connections, resolve native executable paths and select the measured platform explicitly. Keep the Linux-container process prerequisite visible. Partition all 39 original native Git cases across unchanged per-module deadlines, with discovery controls rejecting missing, duplicated or unassigned coverage.

- Remove read-only Git object files only inside the original retired native workspace using verified Windows handles and atomic read-only deletion. Preserve attributes, captured root and full file identities, lock and journal ownership, physical-absence confirmation and original failed-cleanup retries; unsupported native capabilities remain failed without a permission-changing fallback.

- Preserve the concurrent GitHub resumed-execution policy extraction and include its helper, generated continuation and access bridge in the existing DEX method-size guard. Retain the exclusive 16,383-unit bound and source-bound metadata, ordering, cancellation and execution-admission regressions.

## December 14 diagnostic and selected-profile routing repairs

- Implement the December 14 diagnostic/profile-routing backlog: distinguish application and AI-assisted GitHub checks, require selected-profile inference evidence, preserve route/cooldown identity and join generation, durable answer and draw ownership.
- Correct scoped discovery and operation reservations, operative call ceilings, schema reuse, CI pagination/fairness, representative acceptance, canonical graph effects, typed fixture intent and retained-proof recovery without expanding authority or deadlines.
- Keep independent bounded source projections through dynamic/MCP discovery and runner finalization while preserving ordinary cumulative bytes, finite call limits, mandatory context, unknown-outcome fences and first-cause authorization diagnostics.
- Normalize protected evidence bodies with scoped content addressing and reference-aware cleanup; add authenticated semantic export, exact-input checklist reuse, phase measurements and safe crash/capture diagnostics.
- Repair actual analysis reserve/finish persistence, saved-report recovery and receiver compatibility; negotiate the closed C1 causal-identity contract within the unchanged 4096-byte readiness limit and expose opaque LiteRT required-analysis unavailability.

The December 14 diagnostic and selected-profile routing changes have source-bound host and receiver regression evidence. Full resulting-head Android CI, Room/keystore/process-death behavior, actual Compose drawing, physical microphone transitions and candidate phone-to-selected-server inference remain independently required. LiteRT required AI-assisted analysis is unavailable until its native no-tools contract is qualified; Application checks remain available. New silence causes and permission hashes require a receiver advertising C1.

Implementation and exact-source evidence: `docs/repairs/diagnostic-routing-implementation-2026-12-14.md` and `docs/repairs/diagnostic-routing-validation-2026-12-14.json`. These changes retain the existing scoped qualification and required workflows.

## Execution intelligence and shared December 14 fixes

The integrated changes repair deterministic retrieval attachment, preserve bounded CI failure evidence and source coordinates, and bind saved reads to their original evidence kind and authority. Mechanical continuations reuse native cursors, while exact claim limits and semantic answer blocks preserve requested coverage. Qualified partial findings survive local refusal without claiming task completion.

CI health now retains independent check/status feeds, exact page identity and current traversal generations. Source reads use known pinned locations, oversized comparisons retain explicit coverage limits, and user decisions stay bound to the accepted task and revision. Result-budget debt survives restoration. Effective effort, reasoning, streaming and configured route are shown together; diagnostic phase intervals and incident grouping retain observed source identity.

Release inventory includes the exact shared search/crawler and diagnostic-intelligence paths already committed by other workers. The existing authority, memory, secret-scanning, Android, device and release gates are unchanged.

Execution-intelligence implementation and scoped host replays do not qualify the complete Android application, matched live-provider answer quality, physical handset/Gateway behavior or the seven outstanding Gateway 20 end-to-end scenarios. Exact-candidate hosted checks, independent merged-main checks and all mandatory publication gates remain required.

Modular Lite staging and streaming DEX repair remain subject to exact-head Android and device qualification. No lightweight signed release is certified.
