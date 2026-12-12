# Resolve routine questions from the accepted task

Repository: `tailscale-signin/GPT_Mobile_AI-improved`. Parent PR: **#2651**.
Integration reference: `318c0d536`; local synchronization commit: `659709c1f`.
Working branch: `remaining-native-20261212`.
Fresh pre-commit remote observations: PR head
`432cb5bd1c0995278ddb7afde57911bb2bb7e115`; base `main`
`6435462ac6f306d63b720205a9f2aafc33de1e4d`. The integration owner must
reconcile that newer remote head; it is not included in this isolated change.
Intent: address concrete **B10/J07** runtime gaps without creating a second task,
permission owner, or publication route.

## Existing owner and new behavior

`GitHubDecisionTool` already retained consequential questions through
`GitHubChatDecisions`. Saved answers and the user-selected suggestion preference
had owners, but routine questions had no typed way to consult the accepted task
or existing tool authority before creating another pending question.

The optional `resolution` object now selects one of four host-defined facts:
`CURRENT_REPOSITORY`, `CURRENT_BRANCH`, `CURRENT_REVISION`, or
`EXISTING_TOOL_AUTHORITY`. The first three return the captured workspace identity.
The revision is expressly labeled as the accepted workspace binding, not a newly
observed remote head. The permission selector names one concrete native tool and
its arguments; the installed descriptor and live owners determine its scope.

`AgentToolResolver` only supplies native tools that survived the ordinary tool
filters. The resolver checks the conversation identity, original source message,
selected profile, connection, repository, branch, captured head and request
digest. It verifies the actual schema and execution liveness before invoking the
existing permission owner. Model labels, recommendations, repository prose and
a claimed `reversible` flag cannot create an approval.

`ToolApprovalManager.inspectRoutineAuthority` is a read-only observation method.
It accepts the compiled native read boundary or a nonpublishing local patch in an
implementation task. It checks the selected destination and source, original
intent restrictions, active run/chat/message/profile, unchanged connection,
revocation generation, existing workspace/read/tool/scoped policy, scoped grant
expiry, and the prior-operation guard for local staging. Removed connections,
foreign branches, scoped schema mismatches, expired grants and unresolved prior writes
cannot release this path. Destructive operations, commits, remote mutation,
repository lifecycle changes and publication stay outside it.

A resolved question returns a source-bound observation through the ordinary tool
result/checkpoint path. It does not fabricate `user_answer`, create an approval
row, claim an operation, or dispatch a repository action. The next actual tool
still runs through its normal budget, original intent, permission and operation
owners. Context and grant liveness are checked again before delivering the
observation. An unresolved typed authority probe cannot fall through to an
enabled suggestion; its reason is retained with the ordinary pending question.
Consequential design choices retain the existing decision flow.

## Verification

The source-bound host runner
`scripts/validation/github_decision_context_host.py` passed **10 cases**:
eight full-file resolver tests and two exact production decision-tool test
methods. It compiles and executes the complete new resolver,
`GitHubDecisionTool`, and `GitHubChatDecisions`. The two integration cases prove
that a current captured branch continues without offering a question or
inventing a user answer, and that unavailable typed authority cannot be accepted
through the suggestion preference. Changed context, revocation during an
observation, input bounds and unsupported selectors are covered.

The runner declares workspace/transport DTOs and an in-memory persistence port.
It does **not** execute Android settings, Room, SharedPreferences,
`ToolApprovalManager`, actual catalog composition, notification delivery,
AgentRunner, or repository transport. Its first integration compilation found a
missing host boundary for the unrelated `ToolRunContext` wrapper; the runner now
compiles the exact provenance declaration and reports that slice explicitly.

Six additional behavior regressions in `GitHubRepositoryApprovalTest` exercise
the real permission observer with the existing Android test fixture: no approval
or execution side effects, scoped schema/expiry, revocation/deletion/replacement,
run and workspace identity changes, original read-only restrictions and uncertain
local writes, and publication/destructive boundaries. They are checked in but
were **not run on this Linux host**, which lacks that Android/Robolectric test
environment. The normal Android unit-test gate must execute them. Kotlin lint
and `git diff --check` pass; full Android build qualification remains pending.
The canonical `bash scripts/validate-local.sh fast` passed CI policy, ownership,
intelligence and Gateway inventory checks, then stopped with a stale generated
architecture index. Regeneration and the remaining canonical checks belong to
the integration owner so concurrent source changes are represented together.

## Remaining scope

This implements context-derived routine resolution for the supported selectors.
It does not prove that every possible feature/design question can be resolved,
nor does it promote an unsupported or denied operation to an approved one.
Questions with insufficient context still use the retained decision owner.

**B06 remains incomplete**: current latest-PR and continuation owners already
exist, but `fix everything` still needs a frozen inventory of the current task's
accepted unresolved defects and a source-current completion mapping. This change
does not create that inventory or expand the task to unrelated findings. The
architecture ledger and generated inventories are left to the integration owner.
