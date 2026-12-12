# Explicit terminal deletion of retained native Git workspaces

## Scope and revision

Repository: `tailscale-signin/GPT_Mobile_AI-improved`. Parent PR: #2651 on
`feature/windows-native-benchmark-kit`. Implementation base:
`e45b148c2f9583cb7126638dd742fd9897c5da30`. Isolated working branch:
`retained-native-cleanup-20261212`.

The existing local-manager `delete-terminal-task` API purged the task's SQL rows
and compacted SQLite, but retained private native Git checkouts beside the source
mirror. Those directories contain copied source objects and candidate changes.
This change completes physical cleanup within that same explicit deletion action.
It does not introduce automatic task deletion or remote repository mutation.

## Native ownership

`gateway/v14/workspace_git_retention.py` journals each native workspace through
the existing engineering store before its first directory is created. The host
captures the original configured mirror, parent directory identity, deterministic
principal/job/operation directory name, source binding, validation policy digest,
and execution claim. The created directory's filesystem identity is then retained.
Neither model arguments nor the later validation policy can choose a deletion
path. A policy move cannot redirect cleanup into a different mirror.

The native callable enters `ACTIVE` before filesystem work. Each isolated Git
process records `DISPATCH_PENDING` before launch through the existing bounded
runner. Its original producer records retirement only after that runner's child
cleanup completes. The callable retires after its physical scope returns. The
producer can deliver that exact retirement receipt after cancellation; its old
claim cannot start another process. A changed call, lease, epoch or source binding
cannot settle a different producer's receipt.

An available filesystem lock does not establish physical retirement following a
Gateway crash. An unfinished callable, lost process retirement receipt, or
unresolved native operation remains a deletion blocker. Old native operations
without an original host-location journal are also refused. This change does not
invent a process-absence proof or provide automatic recovery for those cases.

## Deletion and retry

`RetainedWorkControl.remove` still requires the exact Gateway, original principal,
terminal revision, explicit confirmation, and deletion command identity. It
rechecks task termination, absence of an execution lease, accepted-intent
dependents, remote-operation reconciliation, and original validation-resource
retirement before physical removal.

A private deletion intent commits the bounded original workspace plan before any
directory is removed. The subsequent transaction rechecks that plan and all task
fences. Every captured root must pass original directory identity and path checks;
all present roots acquire their native locks before any payload is removed.
Filesystem links in an ancestor or root are rejected. Links inside a checkout
are removed without traversing their external targets. Other jobs' directories,
the source mirror, and repository refs remain outside this deletion plan.

SQL purge begins only after every captured native root is confirmed absent.
A filesystem failure leaves the task, native ownership journal and original
deletion plan retained. The supervisor read exposes `removal_cleanup` with the
original command and `FAILED` or `PENDING` state. Retrying that same command can
finish partial removal or confirm that an interrupted earlier attempt already
removed the roots. A different command cannot replace a pending deletion plan.

The successful hash-only receipt includes `native_workspace_cleanup` with
`COMPLETE`, registered workspace count, and confirmed-absent workspace count. It
includes no host paths or private task content. The private intent is removed
with the task. The existing SQLite compaction/WAL cleanup retry remains in place.
Logical deletion and observed path absence do not guarantee storage-media erasure
and do not cover external backups.

## Host verification

Real Git fixtures in `gateway/tests/test_gateway_workspace_git.py` exercise the
production workspace dispatcher and `RetainedWorkControl.remove`. Ten new cases
cover original-path removal after policy removal, preservation of another job's
root and source mirror, partial filesystem failure, crash after physical deletion
before SQL purge, unresolved physical ownership with a free OS lock, original
validation-resource and live-lock fences, root/child symlink boundaries, capture
before directory creation, legacy provenance refusal, lost retirement receipts,
and producer retirement after cancellation without renewed dispatch authority.
An eleventh regression kills a real POSIX Gateway producer while its isolated
child remains alive, observes the released OS lock, and verifies that retained
physical ownership still blocks deletion. That case is skipped on hosts without
POSIX fork support.

The final focused run passed **140 tests**, including these eleven new cases,
the existing native Git and engineering queue controls, bounded validation,
validation-resource pause, process observation, and recovery-intent boundaries:

```sh
PYTHONPATH=gateway:gateway/tests python3 -m unittest -q \
  test_gateway_workspace_git \
  test_gateway_queue_controls.EngineeringQueueControlTests \
  test_gateway_v14_validation \
  test_gateway_validation_pause_resources \
  test_gateway_engineering_pause \
  test_gateway_pause_process_observation \
  test_gateway_recovery_intent_lineage
```

The canonical `bash scripts/validate-local.sh fast` was invoked in the isolated
worktree. It stopped at the stale generated repository reference, as expected
before the parent branch regenerates integration metadata. No generated maps,
package manifest or architecture qualification ledger were modified here.
This host evidence does not establish Windows hardware execution or release
qualification.
