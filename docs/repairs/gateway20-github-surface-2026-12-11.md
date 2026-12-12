# Gateway 20 repository surface continuation

Repository: `tailscale-signin/GPT_Mobile_AI-improved`.
Parent PR: #2651, `feature/windows-native-benchmark-kit`.
Base commit: `904664ff1b8b04a4a67ea51f2cc4f1fa2df10a4e`.
Working branch: `work/gateway20-api-surface`.

## Accepted work

Extend the existing repository-bound engineering workspace with explicit GitHub
inspection operations, retaining the selected account, repository, task and
source identity. Use the existing transport, quota governor, encrypted artifact
store and workspace checkpoint; do not create a second mutation dispatcher.
Exercise real production dispatch with controlled transport responses, including
pagination, changed authority, malformed/incomplete responses and sensitive
security/webhook fields. This work does not establish live-provider, Android or
release qualification.

## Initial findings

The existing model workspace exposes source, checks and PR execution. Optional
GitHub MCP integrations allow six alert reads, but native Projects, Discussions,
environments, deployments and webhook delivery inspection are not exposed.
Public GitLab and Bitbucket source adapters already retain immutable revisions;
authenticated workflows, mutations and enterprise routes need separate work.

## Native repository inspections

The existing `workspace_action` dispatcher now supports `github_surface`.
`operation: capabilities` advertises the finite operation names, supported
filters and required record identifiers. Reads cover environments, deployments
and deployment statuses; milestones and both issue dependency directions;
Dependabot, code-scanning and secret-scanning alerts; webhooks and delivery
diagnostics. They cannot accept URLs, arbitrary GraphQL or mutation parameters.

Each capture retains its original task, principal, actor, credential digest,
repository identity, source, permission revision and filter set. Pagination
advances only after a validated response and durable checkpoint. Reopening the
SQLite store reuses an existing page and resumes its original continuation;
interrupted reads do not skip pages. Current account and repository access is
checked before returning a retained private page. Duplicates, changed totals,
cross-resource links and unobserved cursors are rejected. A page preview is at
most 12 KiB, and its immutable encrypted artifact retains all projected rows.

Security and webhook fields are projected before transport evidence is written.
Secret values, webhook configuration, request/response payloads and error bodies
never enter these result artifacts or model previews. Physical request identity,
HTTP status and timings remain separate transport evidence. Permission failures
remain failures; they cannot become a zero-alert result. Explicit read-only
GraphQL permits query documents and rejects mixed mutation/subscription documents.

Executed on this worktree with the repository's pinned Python runtime:

- 15 native surface/transport regressions passed, including real SQLite and
  encrypted artifact round trips under controlled HTTP responses.
- 64 existing backend tests and 60 workspace intelligence tests passed.
- Four existing workspace-discovery tests and ten REST-evidence tests passed.
  The first isolated discovery invocation omitted its required `PYTHONPATH` and
  failed import; the correctly configured invocation passed.

These populations cover distinct suites, but they are scoped host tests. Full
Android, live GitHub capability permission qualification and merged-head CI remain
separate. Repository-scoped query inspection does not implement project/package
mutations or account discovery. The later account-discovery section describes
its separate admission boundary. Paginated mutable collections do not claim an
atomic snapshot or acceptance completion.

Endpoint references: [environments](https://docs.github.com/en/rest/deployments/environments),
[issue dependencies](https://docs.github.com/en/rest/issues/issue-dependencies),
[webhook deliveries](https://docs.github.com/en/rest/repos/webhooks).

## GraphQL, complete preview access and atomic recovery

The same native action now inspects linked Projects, project items attached to
an issue in the selected repository, Discussions, discussion comments and
repository packages with their latest versions. Query documents and field
selections are application-owned. The model supplies only operation names and
the required issue/discussion numbers. Variables retain the selected owner,
repository, page size and observed cursor. Package reads additionally carry the
observed repository node ID, and every returned package must name that repository.
Partial GraphQL errors, missing connections, wrong repository/parent identities
and malformed pagination are rejected before evidence persistence.

Bounded previews now expose `next_result_offset`. Repeating the same capture and
page cursor with that `result_offset` reads the remaining rows from the original
artifact without fetching a new provider page. The complete 50-row page remains
available even when only a few rows fit the 12 KiB preview.

Both new encrypted artifacts, their pins and the durable pagination checkpoint
commit in one existing SQLite transaction. A failed checkpoint rolls back every
new artifact row and pin. The final delivery rechecks task ownership and the
selected credential after materializing the retained page. This closes both a
checkpoint-failure storage leak and a lease-turnover race during private readback.

Endpoint-specific pagination is explicit. Webhook delivery requests start without
an invented page number and follow the documented `cursor` parameter. Alert
endpoints retain `page`/`before`/`after` continuations. The common link validator
still requires the original resource and exact filters. Secret-scanning requests
include `hide_secret=true`; the local field allowlist remains effective even if
the server unexpectedly returns a literal secret.

The expanded suite passes **23 tests**, including 1,501 actual projected records
over 31 pages, reopening the real SQLite store before every continuation. The
rollback test checks artifacts, chunks and pins, then retries and proves replay
adds no storage. Additional cases retire the execution lease or rotate the
credential while a private artifact is being read. All 60 existing intelligence
and ten REST-evidence cases pass after the transaction and cursor integration.

Current primary references verified during implementation:

- [Repository GraphQL fields](https://docs.github.com/en/graphql/reference/repos)
- [Project objects](https://docs.github.com/en/graphql/reference/projects)
- [Issue projectItems and includeArchived](https://docs.github.com/en/graphql/reference/issues)
- [Discussions and comments](https://docs.github.com/en/graphql/reference/discussions)
- [Repository package filtering and version fields](https://docs.github.com/en/graphql/reference/packages)
- [Webhook delivery cursor contract](https://docs.github.com/en/rest/repos/webhooks?apiVersion=2022-11-28)
- [Code-scanning pagination](https://docs.github.com/en/rest/code-scanning/code-scanning?apiVersion=2022-11-28)
- [Dependabot alert contract](https://docs.github.com/en/rest/dependabot/alerts?apiVersion=2022-11-28)
- [Secret-scanning hide_secret and cursor options](https://docs.github.com/en/rest/secret-scanning/secret-scanning?apiVersion=2022-11-28)

Project/package mutations and full threaded Discussion-reply expansion remain
outside this implemented read surface. Organization discovery uses the separate
account context described below. These restrictions are explicit; this report
does not mark their broader requirements complete. The tested responses are
controlled HTTP fixtures, not live account permission qualification.

An additional multibyte regression brings the surface suite to **24 passing
tests**. When one projected row alone exceeds the model window, its preview
contains the exact bounded identity, original artifact row index and explicit
omitted-field names. Its continuation advances by one row instead of repeating
the same offset forever. The encrypted artifact retains the complete projected
row, and the next row remains readable without another GraphQL request.

## Exact-source external dependency inventory

The existing workspace now exposes `repository_assets` through native discovery
and dispatch. Its inventory identifies observed submodule gitlinks, `.gitmodules`,
LFS configuration and attributes, and common dependency manifests. Detail reads
use the existing exact-blob source loader. A submodule report distinguishes a
gitlink without configuration from configuration without a gitlink and preserves
the pinned submodule commit. LFS pointer inspection identifies the object digest
and declared size under the published pointer-size bound. Attribute reports are
explicitly lexical rules, not claims about resolved inheritance or matched files.

Static npm groups and PEP 621 dependencies retain package names and their groups.
Direct remote references remove URL credentials, queries and fragments from the
returned projection. Optional Python groups cannot overwrite the mandatory group
of the same name. Dynamic dependencies remain explicit; other manifest formats
are identified with `SOURCE_INSPECTION_REQUIRED`. This is declaration inspection,
not a dependency solver or proof that dependencies are installed. It never follows
submodule/LFS/dependency locations, runs custom update directives or invokes a
package manager. Every operation checks the existing execution lease before
inspection and immediately before delivery.

The new `test_gateway_repository_assets.py` suite passes **10 tests**, including
native discovery, 1,501 additional manifests with complete bounded pagination,
exact-blob corruption, cancelled/retired ownership, ambiguous declarations,
private URL components, LFS malformed/oversized pointers and dynamic metadata.
After this addition, the 24 surface, 60 intelligence and four discovery tests
also pass with the pinned runtime. No device or live-provider qualification is
claimed by these controlled source-transport tests.

Primary format references checked during implementation:

- [Git submodule declarations](https://git-scm.com/docs/gitmodules.html)
- [Gitlinks and submodule configuration](https://git-scm.com/docs/gitsubmodules)
- [Git LFS pointer specification](https://github.com/git-lfs/git-lfs/blob/main/docs/spec.md)
- [npm dependency declarations](https://docs.npmjs.com/cli/configuring-npm/package-json/)
- [Python project dependencies and dynamic metadata](https://packaging.python.org/en/latest/specifications/pyproject-toml/)

## Account-bound organization repository discovery (AK09)

This follow-up starts from `b0d0fe16f5bd6b6ed43fe84d39eba47d21d1fcbf` on
`work/gateway20-api-surface`, for the same parent PR #2651. The native Android
`github_context` contract now exposes `action=organization_repositories` with an
exact `organization` login. It uses the existing GitHub account connection and
request governor. An ordinary account context can discover an organization even
when it has a repository selected; a repository-bound engineering conversation
cannot use this action to widen its scope.

`GitHubOrganizationDiscovery` first reads the authenticated account and the exact
organization identity, then requests one bounded repository page. The projection
includes repository and owner IDs, names, visibility, default branch and the
permissions actually reported by GitHub. Account email, organization billing
metadata, unrelated repository fields and unknown permission fields are omitted.
Observed permissions do not grant write authority. Permission failures remain
failures and cannot become an empty inventory.

Every remote continuation carries the original account ID, organization ID,
organization login, page size and a digest binding the API origin, selected
connection, durable identity and credential. The live credential provider is
rechecked after each response and before delivery. A changed credential for the
same account therefore cannot resume or combine the previous inventory. The REST
link validator rejects changes in origin, organization, query filters, page size
or page sequence. Duplicate IDs or names within a response fail validation;
partial overlaps between pages invalidate the shared traversal's completeness
claim. The shared pagination owner retains query-specific checkpoints and
requires contiguous coverage through an observed terminal page. These mutable
observations explicitly retain `atomic_snapshot=false`.

Saved fragments and `view_query` results retain the original account binding in
the existing source-identity receipt. Their delivery compares that captured
binding against the refreshed connection and credential. A missing, malformed or
changed binding refuses the saved organization result. Fresh results are also
checked after persistence, so a credential change while saving cannot deliver
the former private repository inventory. This is scoped to organization discovery
and uses the existing saved-result path.

### Executed evidence and qualification limits

The [AK09 evidence index](evidence/gateway20-2026-12-11/ak09/validation-summary.json)
records exact owner/test bytes, runner and dependency hashes, compiler exits and
JUnit results. Both runners use the repository-pinned Kotlin 2.4.20 and
kotlinx.serialization 1.11.0 dependencies. The source revision identifies the
starting commit; recorded hashes identify the compiled working-tree bytes.

| Verification population | Result and scope |
| --- | --- |
| `GitHubOrganizationDiscoveryTest` | **11 passed.** Whole discovery and REST-pagination owners: identity checks, privacy projection, continuation safety, permission failures, token changes, missing saved binding, 1,501 repositories over 16 bounded pages and exhausted limits. |
| `GitHubOrganizationPaginationBoundaryTest` | **5 passed.** Whole discovery and shared traversal owners: initial resolution, page overlap, independent account/organization/credential/page-size coverage, exact checkpoint restoration and superseded in-flight continuations. Only the production digest and operation-family declarations are sliced from their Android-dependent files. |
| Mutation controls | **4 detected.** Removing the owner-ID guard, overlap invalidation, credential-bound traversal identity or saved-source binding guard causes the expected behavior regressions. All four mutation compiles succeeded; their expected JUnit failures are preserved. |
| Native facade and Ktor integration tests | **5 added, not executed here.** Cover ordinary-context dispatch and observed target admission, repository-scope rejection, credential rotation during the final HTTP response, saved-query reuse after same-account token rotation, and schema/argument projection. |
| Formatting and whitespace | `ktlint 1.3.1` and `git diff --check` passed on the changed Kotlin/source files. |
| Canonical fast validation | CI policy, authority, intelligence and Gateway inventory checks passed. The command then stopped at the stale generated architecture index caused by the added files; integration owns generated metadata and the complete rerun. |
| Full Android validation | **Not admitted.** The fixed 8,960 MiB unit-compiler gate reported `UNKNOWN` cgroup headroom and about 1.6 GiB available host RAM. No Android compilation was started or claimed. |

`scripts/validation/organization_discovery_host.py` reproduces the first owner
population and its owner/saved-binding controls.
`scripts/validation/organization_pagination_host.py` reproduces the second
population and its overlap/traversal-binding controls. Each takes `--out` and one
or more `--dependencies` directories containing the pinned JARs; neither runner
downloads dependencies or substitutes a simplified owner implementation.

These controlled JVM callbacks establish the named owner behavior. They do not
establish full Android compilation, actual credential-store behavior on a device,
live GitHub permissions, live enterprise compatibility or release qualification.
Primary contracts checked during implementation:
[organization repositories](https://docs.github.com/en/rest/repos/repos#list-organization-repositories)
and [organization identity](https://docs.github.com/en/rest/orgs/orgs#get-an-organization).

## Acceptance scope of these surfaces

The evidence supports identifying the implemented inspections separately from
broader management, compatibility and universal collection coverage. The global
architecture ledger remains the integration owner's responsibility.

| Requirement | Recommended interpretation of this work |
| --- | --- |
| K04 | Implementation identified for the finite application-owned GraphQL read builders in `workspace_github_surface.py`, including bound variables, documented field selections and rejection of partial/foreign responses. Runtime server schema/version negotiation is a separate K02/AL02 gap. |
| AK01 | Partial: inspect repository-linked Projects and project items attached to a selected repository issue. General project/item management and arbitrary organization-wide project inventories are not implemented. |
| AK02 | Partial: inspect milestones and both directions of issue dependencies. Milestone/dependency creation, updates and removal are not implemented by this read surface. |
| AK03 | Partial: inspect Discussions and top-level comments. Full threaded-reply expansion and Discussion/comment management remain outside this surface. |
| AK04 | Implementation identified for repository environment, deployment and deployment-status inspection. |
| AK05 | Partial: inspect repository packages and latest-version metadata. Package/version management remains unimplemented here. |
| AK06 / AK07 | Implementation identified for authorized Dependabot, code-scanning and secret-scanning alert observations, with projection before evidence retention and explicit permission failures. |
| AK08 | Implementation identified for webhook delivery state and bounded diagnostics; sensitive configuration and payloads are excluded. |
| AK09 | Implementation identified for the separate native account-discovery route described above, including credential-bound remote pages and saved results. Android/device/live-account qualification remains unmeasured. |
| AK10 | Implementation identified for pinned submodules, LFS declarations/pointers and static dependency declarations. Dynamic resolution, fetching external objects and installing dependencies are separate capabilities. |
| Broader K / L requirements | No blanket promotion: fixed endpoint selection is not server capability negotiation, and these named REST/GraphQL traversal tests do not prove a universal pagination contract, durable coverage or thousands-record qualification for every collection. Retain partial status wherever that broader criterion lacks its own complete evidence. |

## Final integrated compatibility corrections

The independent contract review found that Dependabot removed offset pagination
parameters in October 2025. The first `dependabot_alerts` request now emits only
`per_page` and accepted filters. Continuations accept `before` or `after`;
`page`, `first`, and `last` links are rejected before capture publication.
A retained unsupported position also stops before replay. Malformed operation
types reject before account or source reads.

The native surface suite now has **26 passing host cases**, including the actual
first-request query and continuation replay. These fixtures establish request
construction and persisted behavior, not a live authenticated server outcome.

Primary contract references:

- [GitHub retirement announcement](https://github.blog/changelog/2025-10-14-dependabot-alerts-api-pagination-parameters-deprecated/)
- [Repository Dependabot alert endpoint](https://docs.github.com/en/rest/dependabot/alerts?apiVersion=2022-11-28#list-dependabot-alerts-for-a-repository)

The asset review also corrected ambiguous URI authorities and Windows local
references, including drive-relative forms such as `C:private/path`. Those
references produce only a local-reference classification and digest. Direct
projection and the native submodule action are covered by the **12 passing
repository asset cases**. These counts overlap the full integrated Gateway run.
