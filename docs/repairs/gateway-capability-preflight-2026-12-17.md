# Gateway capability preflight review

The retained diagnostic bundle identifies Android build 153, source
`6920f1c6ec55b4329306e91580294fd6eee92ba3`. The reviewed PR source is newer.
The bundle contains retained records only. It does not establish a live
Gateway installation version or the exact server-side cause of the timeout.

## Findings and repairs

| Finding | Action |
| --- | --- |
| Six retained model invocations were not dispatched; capability checks failed before inference. | Keep the selected route and privacy controls intact. A Gateway 503 now enters the existing bounded, identity-bound capability wait where its other prerequisites hold. |
| Metadata reads used the shared default Python executor, which can be occupied by unrelated state work. | Give capability reads a dedicated two-worker lane. Return 503 after a two-second observer deadline and retain physical ownership until the worker finishes. |
| A retained run was blocked by the PR REST inventory coverage limit. | Use the existing authorized Git/tree comparison or exact pinned source reads. Targeted reads cannot certify exhaustive PR coverage. |
| The retained failure summary reports persistence failure and no scheduled wait. | Inspect the provider-wait no-wait reason and current ownership/checkpoint evidence. Verify Room persistence and worker scheduling on-device; never replay an unknown write. |

The dedicated lane removes one source of server queue contention. The capture
does not prove this contention caused the observed network timeouts. Check
Gateway reachability, authentication, reverse-proxy routing and backend health
from the phone's network. A successful capability response alone does not
establish selected-model readiness.

## Verification

The Python regressions exercise default-executor saturation and physical
ownership after a capability timeout. Existing capability contract and shutdown
ownership tests cover compatibility and retirement. Android recovery has a
focused regression for 503 versus authorization, schema and isolation failures.
Full Android compilation, device behavior, live Gateway connectivity and
publication require the repository's normal qualification gates.
