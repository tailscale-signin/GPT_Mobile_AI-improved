# Gateway 20: protected historical task graph on Android

## Gap and implementation scope

This implementation starts at `ff7fc91816fa1b1db8f722ba2736e5abe4ebbe10`
in the isolated `gateway20-offline-20261212` worktree. The Gateway already
retains its task graph. Android previously retained a job summary and an
activity window, while the full workspace graph existed only in a live view.
Opening that view after an app restart therefore required a responding Gateway.

The change adds an encrypted, bounded observation of that existing graph. It
does not introduce a second executor or use the observation to resume a task.
It addresses the concrete Android graph-retention gap in I02/AF03. Physical
process termination and original-task end-to-end continuation remain separate
qualification work. Search within the saved plan does not establish the broader
cross-job engineering-history requirement AI08.

## Production behavior

`GatewayWorkspaceObservationStore` uses the existing
`WorkspaceRepository.saveProtectedSynthesisCheckpoint` owner. Its encrypted
chunks and transactional metadata replacement remain the persistence boundary;
there is no new Room table, schema version or plaintext content index.

Each observation belongs to the original local conversation and request,
profile and endpoint, Gateway installation, principal, job, repository and
branch. Its identity also includes canonical digests of the complete serialized
request, original GitHub selection, execution binding, local message/run
identity and accepted definitions. The connection revision comes from
`GatewayJobRepository.originalRoute`, including the existing credential-record
revision and paired-identity machinery. No access-token hash is introduced.

Preparation checks the retained binding, original private Gateway route and
conversation retention policy. Those checks run before and after publication or
decryption. A removed binding, changed account/profile/credential record,
changed original GitHub selection, private or temporary conversation, or
concurrent source/revision replacement prevents publication of the view. The
normal job/activity metadata path does not read these encrypted graph records.

The portable codec retains the graph's static node IDs, worker roles,
requirement mapping, dependency edges, source SHA and observation revision. It
retains every accepted requirement ID, prerequisite relationship and canonical
definition digest. Supplied live requirement definitions must agree with the
accepted job definitions before capture. It retains the plan's own source SHA
and revision separately, so a plan that was already stale is still labeled
stale in history.

The observation envelope is limited to 512 KiB, 80 task nodes and 256 accepted
requirements. The full node and requirement topology use bounded integer
references. Definitions share a 128 KiB detail budget, node paths share 96 KiB,
and the objective has an 8,192-character excerpt plus its original length and
digest. Complete detail fields are omitted when their budget is exhausted;
identities and retained edges are not cut into incomplete strings. The view
reports missing source packages, unplanned work, incomplete upstream
projections, omitted requirement definitions and omitted path/objective details.
An invalid, cyclic or oversized graph does not replace an older valid record.
An older response cannot overwrite a newer revision, and conflicting topology
at the same revision is not silently adopted.

`GatewayEngineeringRepository.workspaceBound` captures only after verifying
the live principal, Gateway, source and unchanged connection. Both explicit and
automatic workspace reads can use that owner. `openWorkspace` attempts the
original job/workspace read and may return matching local history after a
transport outage. HTTP rejection, identity/source mismatch, TLS/certificate
failure, privacy failure and cancellation are not converted into historical
success. The saved-view read uses observation priority and contains no remote
mutation or command retry.

Restoration constructs a new historical-only workspace. It does not restore
passing acceptance verdicts, check receipts, worker progress, environment
qualification, release proof, pending commands or available actions. Both the
local historical marker and the serialized `HISTORICAL` state deny action
admission. No positive current authority survives a serialization round trip.
A historical source/revision may differ from the latest locally saved job;
that mismatch remains visible and grants no action permission.

The ViewModel handles both a poller-reported observation failure and a thrown
failure. It clears the current workspace's candidate, diff, source and command
receipt views, then exposes matching history only for an allowed transport
outage. Explicit-operation failure also removes current workspace authority.
Opening a historical workspace never reconciles or retries a pending command.

The workspace dialog's guard precedes all tabs, including the default Activity
tab and its cached verification details. A historical observation displays its
read-only banner, observed source/revision/time, task dependencies and accepted
identities. It offers local search and bounded pages of 20 tasks or requirements.
The only Gateway operation offered there is an explicit refresh. Without a
verified live view or matching protected observation, the dialog shows an
unavailable state rather than the old action/check panels.

## Verification and limits

The reproducible host runner is:

```sh
python scripts/validation/gateway_workspace_observation_host.py \
  --dependencies /workspace/scratch/511ebbc5a602/dependencies \
  --output /workspace/scratch/74e717271d70/offline-evidence/final-v2
```

It compiles the complete production observation codec/journal, store, transport
fallback, workspace model, admission classifier and access coordinator using
Kotlin 2.4.20 and its serialization compiler plugin. It executes exact source
slices of the repository's workspace/identity routes and immutable request,
job and binding declarations. Its receipts identify the starting Git commit,
exact source and compiled hashes, pinned dependency hashes, test names and log
hashes. Configuration/Room/HTTP services are declared host ports and are listed
as such, rather than presented as device or live-Gateway implementations.

The cases cover encrypted AES-GCM disk recreation at the journal port, full
80-node/256-requirement topology under detail pressure, accepted-definition
mismatch, stale and incomplete views, corruption or failed replacement,
credential rotation, request/account/Gateway changes, privacy/source changes
during decryption, observed-failure and thrown-failure downgrade, and the
actual repository caller's capture/fallback/identity-rejection paths. The
AES-GCM port test does not qualify Android Keystore or Room persistence.

Negative controls are available with `--mutation owner-rebind`,
`--mutation historical-action` and `--mutation decrypt-race`. They replace one
owner/authority/race check only in the runner's isolated compilation copies;
production files remain unchanged. A control succeeds only when its specified
behavioral regression tests fail.

Observed on the final source bytes in this worktree:

| Validation | Observed result |
| --- | --- |
| Kotlin host owner/route suite | 47 passed, no skips: 31 new cases and 16 existing workspace contract cases |
| Owner-rebinding negative control | Detected; five behavioral cases failed as expected |
| Historical-action negative control | Detected; the historical action-admission case failed as expected |
| Decryption-race negative control | Detected; publication after privacy revocation failed as expected |
| Ktlint 1.3.1 on changed Kotlin sources/tests/host ports | Passed |
| Python runner compilation and `git diff --check` | Passed |

The host receipts are in the sibling scratch evidence directories `final-v2`,
`owner-rebind-v2`, `historical-action` and `decrypt-race`. Integrated source-bound
evidence must be recorded again after replay onto the published PR parent;
these receipts identify the isolated starting commit and exact working-tree
bytes rather than pretending to qualify a later commit.

The full Android unit-compilation preflight returned `UNKNOWN`: the required
8,960 MiB of verified RAM/cgroup headroom was unavailable, and no Gradle
compilation was started. Two ViewModel regressions were added for historical
opening without command dispatch and clearing a live workspace after failed
explicit refresh; their Android test execution remains unobserved. Hilt
construction, Room-generated adapters, Android Keystore, real process death,
Compose navigation/rendering, device responsiveness and live Android/Gateway
HTTP integration are not qualified by the host runner.

## Integration points

Preserve the independent automatic/explicit observation routing introduced by
AF08: `observeWorkspace` and `observeWorkspaceCommand` keep their resource
admission and cancellation priority, while both live workspace paths call the
same `workspaceBound` capture owner. Preserve both appended repository
constructor dependencies. The observation result's `failure` field must invoke
`clearWorkspaceAuthority`, as must its thrown-failure path. The new dialog guard
belongs before the integrated plan/progress tabs. `GatewayAgentWorkspace` keeps
the integrated progress/projection fields, while the historical reconstruction
leaves their current-proof fields at empty defaults.

No architecture status, mandatory scenario, CI outcome, merge or publication
claim is advanced by this repair note.
