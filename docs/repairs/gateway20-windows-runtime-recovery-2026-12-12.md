# Windows runtime recovery and admission transaction

## Scope and original fault

AE10 runtime diagnosis/repair and AE08 transactional updates share the existing
desktop supervisor. Its boot exception handler previously covered both the
quiesced health check and the later admission request. If the admission response
was lost, the child could already have accepted work, but the handler could
terminate it as a failed startup and roll back its executable.

## Changes

Runtime health must now identify the expected version, original instance and
quiesced service before the installation pointer commits. The pointer commits
while the child is still quiesced. Admission follows this boundary. A missing,
malformed or lost admission response retains that same supervised process and
observes its management state. A different instance, unavailable health or an
ambiguous draining state cannot authorize admission, cleanup or rollback.

Only a confirmed quiesced observation can repeat the idempotent resume action;
an already admitted original instance needs no repeated mutation. Automatic
updates and settings restarts wait for admission confirmation. Status-file
publication failures retain the running child and retry observation. The local
management request also refuses redirects, keeping its process credential on
the intended endpoint.

Initial safe startup failures now enter the existing bounded exponential
watchdog, like later crashes. Typed port-conflict, timeout, file-access and
package diagnoses accompany the retained-runtime retry action. Successful
admission publishes a fresh version/instance/protocol/startup-reason receipt.
Backend availability is still independent of process/journal health. No active
work is cancelled and no remote mutation is replayed by this repair owner.

## Validation and limits

Ten new transition regressions exercise real atomic pointers/status files with
controlled process and management transports: lost requests and replies,
malformed/replaced observations, pre-admission pointer failure, status failure,
initial port recovery, startup quiescence and update isolation. Existing desktop
tests passed 58 executed cases with two Windows-only cases skipped on this Linux
host. The live local Gateway maintenance test starts the real engine with an
offline model backend and passes. All 13 update-cycle and five idle-maintenance
tests passed. Source manifests were regenerated locally before the engine test;
the integration owner owns the final generated manifest.

These results establish supervisor behavior, not physical Windows reboot,
native Credential Manager/file sharing, signed installer upgrade or Service
Control Manager qualification. A native SCM service is still absent; the
existing per-user supervisor and scheduled launch remain the runtime owner.
This change does not install a service, alter host settings, or authorize a
release.

## AE07: measured Windows CPU constraints

The shared validation pool previously used the machine's logical processor
count on Windows, bypassing process affinity. The existing pool now reads the
current process affinity and immediate Windows job CPU rate through typed,
pointer-width-safe Windows API calls. Hard caps and minimum/maximum rates reduce
the pool's allocation; a relative scheduling weight is not invented capacity.
Missing, malformed or inconsistent native observations block admission until
the next valid measurement. The pool retains the measured scope in its existing
resource receipt. No CPU affinity or Windows job setting is changed.

Eight portable contract/admission tests passed, along with the ten existing
shared-resource tests. One additional native API test is Windows-only and was
not executed on this Linux host. Native SDK contracts are linked in the source.
The observation covers the primary processor group and immediate job, not every
ancestor job, GPU memory or Docker Desktop VM capacity. Existing memory and
container limits keep their own measurement domains. This does not claim full
AE07 hardware qualification or a hard disk quota on validation bind mounts.

## Existing owner evidence for AE06, AE04 and AE03

Prepared environments already use a source-approved archive and host-generated
recipe, retain the returned immutable Docker image ID, and validate the same
base image and setup/environment recipe before reuse. Runtime validation uses
that frozen image with `--pull=never` and an offline network. The implementation
is in `desktop/development_profiles.py`, `desktop/repository_validation.py` and
`v14/engineering_validation.py`. The prepared-profile tests execute real Git
archive and shell-wrapper behavior with a controlled Docker boundary; they do
not assert a real Docker image build.

Independent provider HTTP workers already run as separate bounded child
processes. Only a positively exited read worker may restart, at most once,
under the original total deadline and a renewed parent authority check. Failed
writes retain their unknown result and never restart automatically. Recovery
does not stop a concurrent healthy worker. `v14/agent_cloud.py` owns this
transport; `v14/agent_runs.py` binds its authority and retains the recovery
receipt, and `desktop/entry.py` dispatches the frozen worker before desktop
settings/UI. Existing agent-adapter regressions launch actual isolated child
processes with controlled provider responses. Exact cases for the integration
ledger are listed in the task-specific proposed evidence JSON.
