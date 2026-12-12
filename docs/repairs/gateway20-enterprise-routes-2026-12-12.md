# Gateway Enterprise route integration — December 12, 2026

- Repository: `tailscale-signin/GPT_Mobile_AI-improved`
- Base branch: `main`, observed base `6435462ac6f306d63b720205a9f2aafc33de1e4d`
- Parent PR: #2651, implementation source `822c45f13d36a2737d9d11a4a492002125c59a29`
- Working branch: `work/bottom-up-enterprise`
- Requirement: **AL02 — Support qualified GitHub Enterprise Server routes.**

## Implemented behavior

The previous Android direct client accepted Enterprise API origins, but Gateway engineering,
repository maps, artifact reads and native Git still selected GitHub.com. The Gateway now
resolves one immutable operator-selected host and carries its identity through those paths.
A task, pagination link, model argument or stored checkpoint cannot choose a different origin.

| Boundary | Implemented behavior |
| --- | --- |
| Configuration and credentials | `GATEWAY_ENGINEERING_GITHUB_HOST` selects one HTTPS host, optionally with a nonstandard port. A selected MCP credential must explicitly declare the same `GITHUB_HOST` or `--gh-host`. Cloud-only consumers cannot obtain its Enterprise token through the legacy unscoped accessor. |
| API routing | REST uses the selected `/api/v3` root, GraphQL `/api/graphql`, and Git the selected HTTPS web origin. Relative resource validation rejects origin changes and encoded path traversal. Redirect following remains disabled. |
| Runtime qualification | Enterprise preflight and authenticated graph admission verify `/meta` server version, REST `/user`, and a read-only GraphQL `viewer` against one captured credential. Actor disagreement, unsupported responses or rotation during the three observations reject admission. The resulting receipt explicitly carries `release_qualified: false`. |
| Durable identity | Job requests, original-target/recovery checks, conversation snapshots/receipts and approved local validation policies retain `github_host`. Actor permission and pacing namespaces include the host. Equivalent repository names and numeric user IDs on independent servers cannot share state or quota. |
| Repository graph | Host identity is retained by background index jobs, restartable maintenance watches, session-only graphs, private snapshots, source links and fingerprints. Public-host workflow evidence cannot qualify an Enterprise snapshot. |
| Collections and artifacts | REST continuation links must keep the selected API prefix and original query filters. Signed artifact/log storage receives no GitHub authorization header. Optional exact storage origins are operator configuration, never response-derived authority. |
| Native source | Approved mirrors must name the same host/repository. Immutable revision fetches use only that HTTPS Git URL and an origin-scoped `http.<origin>/.extraheader`. Existing redirect, hook, protocol, sandbox and source-integrity restrictions remain active. |
| Android | Admission compares the selected GitHub connection with the Gateway's advertised `github_host_protocol: 1` and host before dispatch. Graph requests, local graph checkpoints, preflight, saved jobs and returned receipts retain that identity. Legacy requests remain public-host requests. |

The basic runtime qualifier verifies availability and a common authenticated actor for the
configured REST and GraphQL routes. Repository access, exact source commits, branch checks,
permissions, CI evidence and publication gates retain their existing independent checks.

## Operator configuration

Set `GATEWAY_ENGINEERING_GITHUB_HOST` to a fixed Enterprise host, for example
`https://git.enterprise.example:8443`. A host URL or its `/api/v3` root is accepted; arbitrary
paths, credentials in URLs, query strings, fragments and ambiguous authorities are rejected.
The selection is fixed for the backend lifetime. Changing it requires a restart, and jobs
bound to the previous host then fail closed.

Use the existing explicitly selected MCP connection with the same host declaration, or the
host's dedicated `GATEWAY_ENGINEERING_GITHUB_TOKEN`. Token bytes are not stored in requests,
qualification receipts, source URLs or this evidence. Windows' existing saved GitHub.com
credential and cloud-specific Copilot/lifecycle consumers do not gain Enterprise authority.
They remain separate from this explicitly configured engineering route.

For native source validation, the approved repository policy must include a matching
`github_host`, for example `git.enterprise.example:8443`, and its dedicated bare mirror must
have that host's HTTPS repository origin. A legacy public policy cannot authorize an
Enterprise repository with the same owner/name. The host's normal image and command approval
requirements still apply.

If the Enterprise installation redirects Actions artifacts to its own object store,
`GATEWAY_ENGINEERING_GITHUB_STORAGE_ORIGINS` accepts a bounded comma-separated list of exact
HTTPS origins. These are unauthenticated storage hops; credentials are never forwarded.

Android selects the same Enterprise host through the existing GitHub connection endpoint.
An older Gateway that does not advertise the host protocol is rejected for Enterprise work;
public GitHub compatibility remains available.

## Observed verification

[Source-bound execution receipt](evidence/gateway20-enterprise-routes-2026-12-12/receipt.json)
records hashes for the executed owners, their Python dependencies, tests, runner and compiler
jars. It also hashes the Android integration changes while explicitly distinguishing the
portable classes that were compiled from Android-dependent classes that were not executed.

| Verification | Observed result |
| --- | --- |
| Python behavioral/regression scope | **320 tests passed**, including controlled HTTP qualification, host/credential rejection, quotas, collection continuation, signed storage, native Git preparation, graph snapshots, maintenance/restart and existing public-host behavior. |
| Portable Kotlin | **8 tests passed**, compiling complete `GitHubApiOrigins`, `GatewayGitHubHostPolicy` and `GatewayGraphRequestBinding` production owners. |
| Kotlin formatting | ktlint 1.3.1 completed for the changed Kotlin files. |
| Secret scan and whitespace | `scripts/scan_secrets.py` and `git diff --check` completed successfully. |
| Canonical fast validation | CI policy, architecture ownership, intelligence inventory and Gateway generation checks passed. It then stopped at the stale generated architecture index. The integration owner regenerates architecture/package/reference artifacts after combining the worktrees. |

Reproduction:

```bash
python scripts/validation/gateway_enterprise_routes_host.py \
  --dependencies /path/to/verified-kotlin-dependencies \
  --output /path/to/new-evidence-directory
```

The new regression coverage includes 28 Python behavior cases and seven portable Kotlin
cases. Four additional Android integration cases cover real repository dispatch and serialized
preflight behavior, but were **not run** by this portable host harness.

## Qualification still required

No live Enterprise server or installation credential was supplied in this task. Controlled
responses prove the transport and identity enforcement paths; they do not prove a deployed
server's version, account, permissions, TLS configuration or Git/Actions support. A live
Enterprise admission must generate its own host qualification and repository/source evidence.

Full Android compilation, Hilt/Room/device lifecycle execution, real native Git fetches,
Windows installer execution, current remote CI, merge, signing and release publication were
not performed by this change. No global architecture status or release gate was promoted.

Route references: [Enterprise GraphQL calls](https://docs.github.com/en/enterprise-server%403.20/graphql/guides/forming-calls-with-graphql)
and [Enterprise REST metadata](https://docs.github.com/en/enterprise-server%403.22/rest/meta/meta).

## Managed-launch follow-up

The Windows supervisor previously retained only the explicit token/server environment
settings and stripped the new host/storage settings. Its allowlist now preserves those
two origin selectors while still rejecting inherited listener, principal and consent
overrides. Two controlled configuration regressions passed; their independent
[source-bound receipt](evidence/gateway20-enterprise-routes-2026-12-12/managed-launch.json)
records this follow-up. No Windows service or Credential Manager migration was performed.
