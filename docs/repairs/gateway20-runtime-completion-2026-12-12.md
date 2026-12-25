# Gateway validation resource admission and worker recovery

## Source and intent

Repository: `tailscale-signin/GPT_Mobile_AI-improved`; PR #2651; task checkout
`gateway20-finish-20261212`; inspected parent
`a9992a9c6b5d51e7ab4143fc7764c2984318157d`. The base branch was `main` at
`6435462ac6f306d63b720205a9f2aafc33de1e4d`.

The existing validator limited each Docker container independently. Separate
engineering jobs and scheduled test runs could consequently reserve the same
host capacity. An interrupted Docker client could also lose its container ID
before cleanup, while the job had no independent resource reservation.

## Implemented behavior

- A shared process-local pool admits approved validation containers against
  fresh host RAM and effective CPU observations. Linux affinity and every
  available ancestor cgroup v2 CPU quota constrain the allocation. Windows uses
  the existing host memory observer and OS processor count.
- The approved memory limit stays intact. CPU allocations can decrease to fit
  measured capacity and existing reservations. Unknown, stale and impossible
  measurements produce a blocked validation receipt before container launch.
- Foreground checks receive priority. Scheduled validation uses a lower CPU
  weight and at most half the measured CPU capacity; aging permits bounded
  background progress without stopping another worker.
- Physical reservations remain held through command termination and container
  cleanup. Each container has a private generated name and ownership label.
  Cleanup checks the label before removing the observed container and can
  establish absence even when no cidfile was received.
- Unconfirmed cleanup retains its resource lease. Later admission attempts can
  reconcile it without holding the pool lock during Docker calls. Cancellation
  continues to report the original cancellation even if cleanup needs recovery.
- Successful command receipts record the actual CPU allocation, unchanged memory
  cap, scheduling lane and bounded host observation. A resource block never
  creates a passing command receipt or complete validation claim.

### Minimum Docker CPU allocation

Admission requires at least 10 milli-CPUs (`--cpus=0.010`). Docker documents
[`--cpus` using a 100 ms CPU period](https://docs.docker.com/engine/containers/resource_constraints/#configure-the-default-cfs-scheduler),
and the Linux kernel documents a
[1 ms minimum CFS quota](https://docs.kernel.org/scheduler/sched-bwc.html#management).
The floor applies after both existing reservations and the background lane's
half-capacity limit. A smaller residual waits within the original admission
deadline, then returns retryable `HOST_CPU_BELOW_MINIMUM_ALLOCATION`. Capacity is
never rounded upward. In particular, 1001 milli-CPUs with 1000 reserved cannot
launch an invalid `--cpus=0.001` container; releasing the existing owner permits
the waiting job to acquire its requested 1000 milli-CPUs.

### Independent HTTP worker recovery

The existing cloud-agent transport already runs each physical provider exchange
in its own killable subprocess. An unexpectedly exited read worker now gets one
replacement process within the original operation deadline. The replacement
rechecks the current parent lease, retained privacy policy, selected runtime and
credential identity. A policy or account change, expired deadline or cancellation
prevents the second dispatch.

Provider HTTP failures, malformed results and timeouts do not trigger this crash
restart. Writes retain their original durable mutation fence and are never
replayed. Terminal cleanup, which has separate authority without an active parent
lease, retains its existing single read. A recovered read records a bounded
attempt receipt in the existing agent run and status artifact; the receipt
contains no credentials, process arguments or provider body.

The regression suite starts real independent Python children, kills/crashes one
read child, and confirms that a separate healthy read can finish while recovery
waits. It separately verifies write non-replay, the shared deadline and authority
changes between attempts. It does not contact a real provider.

## Requirement mapping and limits

This supplies concrete runtime implementation for measured validation allocation
under D02, D10, AD08 and AD09. AE07 gains shared CPU/RAM admission but remains
partial: this work does not supply a global disk/GPU allocator, a Windows SCM
service, or distributed allocation across multiple Gateway processes. The pool
is local to the owning Gateway process; it does not claim durable cross-restart
resource reservations. Existing durable job and unknown-mutation fences remain
the authority for continuing work.

AE03, AE04 and AE10 gain a concrete transport-worker recovery path. General
coding-agent restart remains partial: an ended process does not establish that
its previous external work had no effect and therefore cannot authorize replay.

Host observations do not establish Docker Desktop VM headroom or GPU capacity.
The configured container memory limit, approved image, isolated network, existing
validation policy and application build-memory guards remain required. No host
test is Windows, Android, live-provider or installed-Docker qualification.

## Observed validation

- `test_gateway_workspace_resources.py`: 10 passing cases covering shared
  reservations, cancellation, reduced CPU quota, background priority/aging,
  unknown measurements, orphan reconciliation, exact cleanup ownership and
  minimum CPU admission without exceeding measured remaining capacity.
- `test_gateway_workspace_checks.py`: 16 passing cases, including actual
  validator integration with measured CPU flags, scheduled priority, no-dispatch
  capacity blocks and cancellation with unconfirmed cleanup. Docker dispatch and
  retirement are explicitly substituted; the pinned Git archive and approved
  host test commands execute.
- `test_gateway_v14_validation.py`: 18 passing cases.
- `test_gateway_operator_work.py`: 14 passing cases.
- `test_gateway_schedule_recovery.py`: 14 passing cases.
- `test_gateway_agent_adapters.py`: 76 passing cases, including eight additional
  worker crash, independent-process, durable authority and receipt regressions.

These scopes are recorded separately. Docker is unavailable on this host, and
none of the seven remaining mandatory end-to-end scenarios is promoted by these
results.
