# Native merge and rebase ownership

Repository: `tailscale-signin/GPT_Mobile_AI-improved`. Parent PR: **#2651**.
Base branch: `feature/windows-native-benchmark-kit`.
Base commit: `822c45f13d36a2737d9d11a4a492002125c59a29`.
Working branch: `remaining-native-20261212`.
Intent: implement requirement **S06**, authorized native merge and rebase, within
the existing durable task and publication owners.

## Runtime path

The accepted primary implementation owner can run local Git transformations
when the unchanged host policy already enables the local task workspace. Its
original scope, lease, source and retained restrictions apply; this reversible
work does not require another user click. A deterministic original action
identity survives retries. Source-scoped child workers cannot transform the
entire parent checkout.

The authenticated workspace command queue also admits `git_merge`, `git_rebase`,
`git_resolve`, `git_continue`, `git_abort` and `git_import` at the current task
revision. Its existing user-command provenance, selected execution binding and
lease apply. A model cannot manufacture either a user command or the host policy.
The workspace board advertises the actions and displays retained native
operations.

Android's Tools section and the Windows Local Git tab expose the exact target
branch/commit inputs, retained operations, bounded conflict source pages,
resolution, continuation, abort and candidate import. The conflict reader verifies
the current working-file hash and operation snapshot before and after returning
source. An unresolved command allows only retained status, conflict readback and
abort while the original task waits; starting or continuing a transformation
remains blocked. These controls use the same durable authenticated command queue.

`workspace_git.py` checks both the current source branch and exact selected
target branch. It copies bounded Git objects into private Git metadata with no
shared references, remotes, alternates or hooks. The configured source mirror is
never rewritten. Child processes have no inherited credentials, ignore global
and system Git configuration, cannot access a network protocol, and disable
repository filters, hooks, external diff and text conversion commands. Git
conflict style and marker width are pinned above untrusted source attributes.
Portable regular-file paths, complete ancestry, bounded source size and a clean
checkout are required. Native children own a POSIX process group or Windows Job
tree that is retired before returning to the workspace owner. The Windows
supervisor waits behind a host-owned gate until Job attachment is complete, so
Git cannot create descendants in the launch/attachment interval.
The waiting supervisor propagates the actual Git exit status; the Windows Job
helper and native presentation owner are included in required package inputs.

The command performs a real local merge or a real local rebase. Rebase currently
supports up to 128 linear source commits from the exact observed common ancestor.
It does not synthesize a successful result for merge histories, shallow ancestry
or unsupported filesystem objects. Conflict records retain index stage blob
identities, working-file hashes and a complete observed index/worktree digest.
Resolution, continuation and abort require that exact snapshot.

## Recovery and integration

Preparation intent and each physical dispatch are checkpointed in the existing
fenced engineering job row before execution. A lost response reuses its original
operation and command identities. It never automatically runs a merge, rebase,
resolution or continuation again. A merge result can be reconciled from both
retained ancestors and the clean local result. A rebase also needs its durable
successful child acknowledgement; absent that acknowledgement, it remains
unknown and may be explicitly aborted in its isolated checkout. An interrupted
preparation remains inspectable and abortable without recreating the same tree.

`git_import` retains a normal **UNVERIFIED** workspace candidate with its source
SHA, result SHA, patch identity and validation policy. Candidate import is bounded
to the existing 20 regular-file / 512 KiB text contract and checks retained task
restrictions. The ordinary review, full validation, branch-update and publication
owners still decide whether a candidate can leave the workspace. A local commit
and an exploratory result cannot authorize remote merging or publication.

## Verification scope

`gateway/tests/test_gateway_workspace_git.py` runs real Git repositories through
the production workspace dispatcher. It covers merge and rebase results,
conflicts, exact resolutions, continuation, abort, process-owner restart, lost
responses, interrupted preparation, immutable operation identity, source and
policy fences, revoked authority, source configuration isolation and the actual
authenticated command queue. Source-mirror refs remain unchanged, and imported
candidates remain unverified.

The final follow-up run passed **83 tests** across native Git, workspace commands,
board, progressive discovery, progress projection and bounded validation. The
native suite contains **25** behavior cases, including conflict source paging,
readback reauthorization and queued observation/abort while the task waits.
The existing portable Android workspace-observation harness passed **57 JVM
tests**, including the bounded native operation view and unresolved-command action
fences. All four changed Kotlin files passed ktlint 1.3.1. An earlier adjacent
run passed **73 tests** across workspace commands,
board, discovery, candidate checks, source materialization and validation; these
runs overlap and are not additive evidence counts. `git diff --check` passed.
Canonical `bash scripts/validate-local.sh fast` passed the CI/architecture owner
checks, then stopped at the expected stale repository-reference gate. Shared
generated files are left for the parent integration pass.

These are executable host regressions. They do not establish Windows native
qualification, Android presentation qualification, a live remote write, green
repository CI, merge approval or release publication. General merge-preserving
rebases, binary or mode-changing candidate import and secure removal of retained
native checkouts remain outside this implementation's supported contract.
