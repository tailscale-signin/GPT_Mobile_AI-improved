# GitHub intelligence, choices and issue recovery

## Scope and source

This repair continues PR #2651 on `feature/windows-native-benchmark-kit`, starting
at `78c717167212226d8a1903518a24625a95b0b843`, with main observed at
`6435462ac6f306d63b720205a9f2aafc33de1e4d`. The app reports originated from an
earlier installed build, `d8b3ea460d2c5d26d62b37938fa768d56e97791e`.
The [task record](github-intelligence-issue-recovery-2026-11-28-task.json) retains
the repair's validation receipts and limits.
Before publication, the work was integrated onto the concurrently advanced PR
head `bd44c96d19aa81a94fbff3413c460b2a31745d6f`, preserving its first-run voice
language setup and native-memory lifecycle changes.
Later admission reports #2848 and #2849 came from the earlier PR merge build
`059ba19df004d6463df16cdf30fbd5a649bc4293`; their follow-up is based on the first
published repair commit, `72a96a85b99f7c91f98c6b5e41df06d08d3bec18`.
Reports #2850 through #2854 came from that same earlier merge build. Their
follow-up starts from the published child-selection repair,
`168747e7d19e65e2a9db4b707b5cfa5ca7821f2e`.
Before publication, this follow-up also incorporated concurrent commit
`af47042702433fd7b667d7f4b6f42976a8227fd4`, retaining its stricter native read
evidence checks, partial-read progress handling and serialized task refinement
publication. The affected host validation was refreshed against that combined
source.

The owner requested implementation on the latest PR branch, examination of every
open issue, and closure after a concrete engineering action. Closure under that
policy records the action taken. It does not establish that an external provider
account, a network outage, or an Android device has recovered.

## GitHub choices

An accepted answer now immediately leaves the unanswered prompt queue. Its saved
receipt remains visible while the owning task receives it. A small saved-choice
row provides Continue and Stop controls if delivery is still pending.

The ViewModel retains independent continuation requests for multiple answers,
waits for the active runner to park, and restores saved undelivered answers after
reopening the conversation. It resolves the original reply by profile identity,
instead of assuming the global profile order matches the original reply row.
When the original turn is outside the loaded transcript, it loads a bounded page
around that turn before continuing it.

For ordinary GitHub chats using Gateway, Continue obtains a fresh observation of
the original handoff and queues recovery with its exact account, conversation,
profile, model, job, run and root task. A choice on a later Continue turn must
match the owning run and source message. Repeated Continue taps reuse the durable
recovery entry. New instructions remain behind that recovery until a fresh read
proves the original remote job terminal. Completed or uncertain writes are not
replayed.

## Immutable task evidence

Issue #2847 exposed a second interruption path affecting task and Choice recovery.
The original task contract was correctly stored as immutable evidence, but three
callers later attempted to overwrite it with refined acceptance criteria or
decision wait timing. The protected store rejected those changed bytes.

The original contract now remains unchanged. Derived fields are saved in an
immutable version before a current pointer is published. Restoration validates
the original and version SHA-256 digests, binding and repository. Only acceptance
criteria, their compiled contract, semantic criteria and decision wait timing can
overlay the original; request, source, revision, deadline, tool authority and
limits remain fixed. Both writes retain the existing ownership fence. A remaining
workspace conflict is reported as `WORKSPACE_EVIDENCE_CONFLICT` at
`application_persistence`, rather than an unexplained `CHAT_FAILED`.

The integrated concurrent repair also distinguishes unreadable retained records
from absent legacy state. Refinement writers serialize publication and merge
accepted criteria and completed Choice wait timing so a stale writer cannot
reopen an answered choice or discard another writer's saved state.

## Request capacity and continuation

Final request admission now reserves useful output for tool-driven and synthesis
tasks. The default floor is 512 tokens with verified reasoning disabled, or 1024
when reasoning may run, while respecting an explicitly smaller output ceiling.
On constrained routes, AUTO can select verified nonthinking mode; explicit
reasoning choices and maximum-effort preferences remain authoritative.

One bounded replan may remove JSON Schema annotations before remeasuring the
actual serialized request, including its inserted output cap. It retains tool
names and descriptions, validation keywords, property names, required protocol
messages, user/source text and authorization instructions. Authorization accepts
only the same contract with permitted annotation removal. Oversized mandatory
content still fails before inference.

Continuation keeps unresolved tool calls and results, accepted choices, findings
and goals. A capacity failure no longer makes a later unbound run hide the
original job-bound Gateway handoff.

The later required-schema report exposed an earlier admission layer that could
reject the request before final serialization had a chance to compact schema
documentation. The round gate now tries that same annotation-only projection
once, then repeats its unchanged fit. A focused fixture reproduces the report's
5632-token context, 2297-token input, 1372-token reply reserve, 852-token safety
allowance and 1111-token schema allowance. Its 1574-token required schema becomes
535 tokens after optional annotations are removed. The resulting 5056-token total
fits the existing ceiling. An irreducible 7374-token validation contract still
fails at the same gate. Tool identity, action, validation and authorization remain
unchanged. This fixture matches the reported arithmetic; the report does not
contain the original schema bytes.

Reports #2850 and #2852 exposed a replay accounting mismatch: raw result bodies
could fit while their final serialized envelopes, escaping and annotations added
another 1 or 10 estimated tokens. Replay selection and final projection now
measure each complete serialized result consistently. A bounded fitter can remove
whole optional historical call/result pairs from the provider projection, while
leaving their saved receipts intact. It preserves the latest real pending batch,
owed source pages, priority evidence, saved choices, task control instructions and
reading notes, and remeasures after moving mandatory context to its retained
carrier. It does not cut retained bodies or raise the allowance.

Delivery bookkeeping follows the final projection. An omitted successful result
cannot receive a new body acknowledgement, while an exact error response that
was actually retained remains consumed. Irreducible mandatory content still
blocks admission, and ordinary envelope pressure no longer gets mislabeled as an
oversized saved page when no saved-page obligation exists.

## Investigation and feature use

Recovery chooses from the full executable authorized inventory, then admits and
retains the exact action schema needed for dispatch. A schema omitted from a
context window no longer looks like an unavailable capability.

CI diagnosis prioritizes relevant, revision-pinned runs, jobs and log ranges.
Notification, scoreboard and observability history remains evidence but does not
satisfy build or test investigation progress. Prerequisite scheduling gives an
observed job or log dependency priority over more utility pagination.

Incomplete PR and commit reads can use the exact retained first-missing-page
recipe. This advances traversal coverage without converting partial evidence to
success or claiming a requirement is verified. Changed PR heads still invalidate
old evidence; the required refresh action can be rediscovered from the full
authorized inventory. Existing retry and task budgets remain in force.

Repository maps expose readiness at the selected commit and reuse an identified
active background index job. Indexing permission is not inferred from readiness.
Local Assist diagnostics distinguish configured, ready, selected, executed and
verified-in-request observations.

## Explicit child tool selection

The two late reports show zero authorized and advertised GitHub operations, with
no discovery catalog. That is a valid pre-dispatch capability block. The reports
do not identify the missing configuration input, so the app must not enable a
connection or bypass a denial to continue.

The source review separately reproduced an allowlist defect: selecting one
qualified GitHub operation could cause `GitHubChatPolicy.tools()` to insert an
unrequested denial for its parent connection. Candidate matching then rejected
the selected child. The correction preserves the available parent's neutral
absence without adding a parent grant. Explicit parent/tool denials, plugin and
profile opt-outs, workspace opt-outs, all-tools-off, and unselected siblings
continue to block execution. This is a confirmed policy repair, not proof that
the same configuration caused either late report.

The subsequent incomplete-synthesis report #2851 provides neither the original
causal invocation nor unmet criterion counts. Report #2853 identifies one
remaining criterion and missing capability prerequisites, but omits the specific
missing capability or configuration. Both were reviewed against the published
recovery work. Acceptance verification still retains incomplete work, and the
missing-prerequisite result still disallows continuation until its existing
setup, access or approval requirements are met. Their issue closure follows the
owner's action-based policy and does not declare the captured tasks complete.

## Diagnostics and external failures

Small heaps capture diagnostic rows cooperatively and choose reduced capture
earlier when headroom is low. Frozen log snapshots avoid repeated JSON parsing
and redaction after content-mode identity and checksums have been verified. Each
record still passes authorization, cancellation, memory/byte limits and chained
hash checks. This is an allocation reduction, not physical-device performance
qualification.

Cached provider-quota refusals now retain their original budget cause, original
HTTP status and configuration-change recovery action. They remain undispatched
local refusals. No paid request, billing change or automatic quota retry is
introduced. The DNS report retains the existing three-attempt read limit.
Recognition cooldown reports were reviewed against the existing shared start
gate and its seven passing host behavioral tests; physical service recovery has
not been observed.

Four later voice reports, #2855 through #2858, also came from the earlier
`059ba19d` build. The two local microphone reports match the existing shared-lease
admission refusal, but do not identify the owner or a successful release/retry.
The complete lease implementation passed its existing ownership and stale-release
regression. The reviewed local capture and handoff sources are unchanged from
that installed build; no new microphone repair is claimed. The two SYSTEM
precheck reports match the existing 15/30-second app cooldown. That pacing is
separate from an observed Android quota reset, and a rejected recognition capture
does not imply that no support/binding request reached Android. Those reports
were closed after source review and guard validation under the requested policy.

## Validation boundaries

Focused host JVM slices use the repository-pinned Kotlin 2.4.20 compiler and JDK
21. They exercise production implementations, with platform boundaries recorded
where a slice requires them. The durable Choice suite uses the complete decision
and repository state store implementations with real temporary-directory
persistence. It does not qualify Android UI, Keystore or notification delivery.
The refreshed journal suite exercises the complete journal and persistence
exception; its failure event uses the exact production declaration with unused
nullable deadline/provider-limit type boundaries.

The canonical Android compile preflight returned `UNKNOWN`: cgroup headroom was
unavailable and observed free memory was below the required 8960 MiB. No production
Android compile was started and no memory setting or validation gate was relaxed.
Added Android, Room, Compose and full-runner regressions remain subject to the
normal CI lane. The task record contains the final host results and their limits.

| Focused host JVM suite | Passed test executions |
| --- | ---: |
| Request admission, schema preservation and continuation | 26 |
| Choice queue, map readiness, capture memory and recognition start gate | 16 |
| Original Gateway selection and queue policy | 9 |
| Tool and investigation planning, including integrated native partial-read proof | 31 |
| Complete durable Choice and state store suite | 12 |
| Complete integrated immutable task contract journal | 12 |
| Explicit child selection and denial precedence | 4 |
| Inner required-schema admission and strict irreducible rejection | 3 |
| Serialized replay fitting and exact delivery proofs | 13 |
| Existing shared microphone ownership regression | 1 |

Book, Room, full-runner and Compose integration regressions are included in the
normal test sources. Added tests are not counted as passed unless they were
actually executed in the qualified scope above.

## Feature-map reference maintenance

The maintained map keeps every production path, test candidate and routing
fixture while grouping contract recovery, saved choices and missing-page reads
with their existing feature owners. Repair references from the starting revision
are retained in the [feature-map history index](../architecture/feature-map-history.json),
with their original feature associations and Git blob/SHA-256 identities. The
source documents remain at their original paths. This repair's task/report and
stable architecture documents stay directly mapped; the existing 32-entry list limits,
512 KiB runtime cap and reference validation remain unchanged.
