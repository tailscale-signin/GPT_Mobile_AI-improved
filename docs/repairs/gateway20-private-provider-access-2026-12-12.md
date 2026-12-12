# Private repository provider adapters

Repository: `tailscale-signin/GPT_Mobile_AI-improved`.
Parent PR: #2651, `feature/windows-native-benchmark-kit`.
Inspected head: `822c45f13d36a2737d9d11a4a492002125c59a29`.
Target base: `main`, observed `6435462ac6f306d63b720205a9f2aafc33de1e4d`.
Implementation branch: `work/provider-adapters-20261212`.
Intent: work upward through AL04 (Bitbucket) and AL03 (GitLab), adding private
provider access without treating a provider principal as a GitHub account.

## Implemented production path

`RepositoryProviderAccess` is installed with the engineering HTTP routes. It
provides a principal-filtered connection catalog and bounded file/directory
reads for an immutable commit on Bitbucket Cloud or GitLab.com. The existing
anonymous source route remains anonymous and does not inherit private credentials.

The host selects the exact provider, repository, immutable account ID, allowed
Gateway principals and secret environment reference. Each operation requires the
current connection revision and a fresh caller UUID. The Gateway verifies the
provider account before and after reading source, checks current host policy,
credential value and principal authorization around every physical request,
refuses redirects and foreign origins, disables netrc credential inference, and
withholds source if the binding changes. File/blob digests and directory child
identities keep their existing validation. Private continuation cursors bind to
the selected connection, principal, policy and credential.

Physical request observations use the existing encrypted synchronous-request
journal with an explicitly private-provider schema. A consumed read UUID cannot
silently authorize a second dispatch. Error responses retain fixed codes only;
source, tokens and arbitrary upstream error text are not logged or returned as
diagnostics. Successful private responses use `Cache-Control: no-store`.

## Host configuration and API

Set `GATEWAY_REPOSITORY_PROVIDER_CONFIG` to a local JSON file containing secret
references only. It is bounded to 64 KiB, rejects symlinks, and is reread at each
authorization boundary. A connection is disabled by removing it or setting
`enabled` to `false`; there is no remote configuration mutation endpoint.

```json
{
  "schema_version": 1,
  "connections": {
    "work-gitlab": {
      "provider": "gitlab",
      "repository": "group/subgroup/project",
      "account_id": "1234",
      "principals": ["local:single-user"],
      "credential_reference": "env:WORK_GITLAB_ACCESS",
      "enabled": true
    }
  }
}
```

GitLab accepts a token for the configured `/api/v4/user` ID. Bitbucket uses a
Bearer token and the UUID returned by `/2.0/user`, with provider `bitbucket` and
an exact `workspace/repository` path. Bitbucket API tokens that require Basic
authentication, repository tokens that cannot resolve `/user`, self-hosted
GitLab and Bitbucket Data Center are not supported by this path.

- `GET /v1/gateway/engineering/repository-providers` returns permitted
  connection IDs, account/repository bindings, revisions and supported actions.
- `POST /v1/gateway/engineering/repository-providers/{connection_id}/source`
  accepts `action` (`file` or `directory`), `connection_revision`, a fresh UUID
  `request_id`, a full `commit_sha`, and `path`. File reads support `offset` and
  expected `blob_sha`; directory reads support the returned `result_cursor`.
- The normal engineering principal and installation identity rules apply. A
  public tools-only principal cannot use a private provider connection.

## Observed validation and remaining scope

`PYTHONPATH=gateway:gateway/tests python -m unittest
 test_gateway_private_repository_providers test_gateway_repository_providers
 test_gateway_public_tree -q`: **33 tests passed**, no skips. This includes both
provider transport formats, authenticated HTTP integration, private receipt
encryption, host/account/principal/credential change rejection, cursor scope,
no-redirect behavior, fixed error projections and existing anonymous regressions.

These are source-bound host tests with controlled provider HTTP responses.
No real private Bitbucket/GitLab credential was supplied or used. Live provider
qualification, provider-native mutation ownership, complete engineering-task
integration and Android provider selection remained separate work after that
first source-only change. AL03 and AL04 stayed `PARTIAL` in that tranche. The
follow-ups below add explicitly granted native mutations; read-only connections
still advertise `mutations_supported: false`.

Provider contract references inspected on 2026-12-12:

- <https://docs.gitlab.com/api/repository_files/>
- <https://docs.gitlab.com/api/repositories/>
- <https://developer.atlassian.com/cloud/bitbucket/rest/api-group-source/>
- <https://developer.atlassian.com/cloud/bitbucket/rest/>

## Follow-up: provider-native branch creation

An optional host `create_branch_prefix` grant enables creation below that exact
prefix (for example `gateway/`). The catalog advertises only granted operations.
`POST /v1/gateway/engineering/repository-providers/{connection_id}/branches`
accepts an `operation_id` UUID, current `connection_revision`, exact `branch`,
and immutable `commit_sha`. It checks the account, commit and branch absence,
persists the dispatch fence in the existing SQLite transaction owner, calls the
provider's native create-only branch API, and independently verifies the result.
This create-only endpoint never updates or deletes an existing branch.

Provider operations have their own encrypted records and authority scope;
GitHub task leases and bindings are never fabricated for another provider. An
operation UUID fixes its exact request. A repeat reads the retained outcome;
UNKNOWN results stay fenced even across an actual SQLite reopen. Status reads
return explicitly historical observations. The `/operations/{operation_id}/reconcile`
POST accepts a new read `request_id` and the connection revision and performs
only readback. A changed/missing branch cannot cause another mutation.

Production requests now use `requests.Session(trust_env=False)`. Managed Windows
installations select `data/repository-providers.json` for both supervisor and
frozen-engine starts. Ordinary secret references and explicitly selected
`GATEWAY_PROVIDER_CREDENTIAL_*` references survive these starts; unrelated
Gateway overrides remain stripped. A malformed saved provider config remains
an explicit unavailable selection rather than silently using another source.

The focused provider suite now passes **48 tests**, no skips. The additional
cases exercise both native branch bodies, persistent dispatch before the POST,
exact-operation replay rejection, lost-response reconciliation after reopening
SQLite, concurrent branch creation, encrypted-operation missing-key refusal,
historical-observation projection, strict malformed configuration handling,
ambient transport isolation, and managed/frozen environment continuity.

Private provider file commits and proposal creation were then implemented in
the next follow-up below. No AL03/AL04 status promotion was made solely from
these read and branch primitives.

Native branch contract references:
<https://developer.atlassian.com/cloud/bitbucket/rest/api-group-refs/> and
<https://docs.gitlab.com/api/branches/>.

## Follow-up: native commits and draft proposals

The provider mutation owner now also exposes actual accepted commit and draft
proposal operations. These remain provider-native operations with their own
retained exact intent, account, host policy revision and dispatch fence. They do
not create synthetic GitHub task leases or promote a larger engineering task.

A host can grant independent actions on a connection:

```json
{
  "create_branch_prefix": "gateway/",
  "commit_branch_prefix": "gateway/",
  "proposal_branch_prefix": "gateway/",
  "proposal_target_branches": ["main"]
}
```

Each field is optional; the two proposal fields must appear together. The
principal-filtered catalog reports the exact grants. Existing connection rows
without these fields remain read-only. Clients cannot select a provider host,
credential reference, source repository, arbitrary Git argument or a proposal
target outside the host policy.

### Commit operation

`POST /v1/gateway/engineering/repository-providers/{connection_id}/commits`
accepts `operation_id`, `connection_revision`, `branch`, the expected current
`commit_sha`, `message`, and `changes`. Each change has exactly `path`, `content`
and `expected_blob_sha`. A new file has a null expected blob; a deletion has null
content and the required old blob hash. The request supports at most 20 UTF-8
file changes with 64 KiB of outgoing content. Existing symlinks, submodules,
unsafe paths, detected secrets, the selected provider credential, no-op trees
and stale source blob identities are rejected.

The native engine creates a fresh temporary bare repository, fetches the exact
parent, verifies its commit identity, edits only the Git index, writes exact blob
and tree objects, and creates one commit with that parent. It never checks out
or executes repository files. The request's candidate SHA, tree SHA and changes
digest are durably retained before dispatch. The final push uses one explicit
branch refspec, `--atomic`, and `--force-with-lease=<ref>:<expected-head>`; the
candidate is a verified child of the expected head. A concurrent remote update
therefore prevents this push from overwriting another worker's commit.

The fixed HTTPS remote and repository-scoped authorization header use the
selected provider credential only in that Git child's environment. Hooks,
credential helpers, redirects, ambient proxies, inherited Git configuration,
lazy fetch and submodule recursion are disabled. The existing process runner
provides bounded output and process-group/Windows-Job cancellation, while the
candidate owner adds a 120-second deadline, 128-MiB per-candidate storage budget,
256-MiB aggregate budget and current-policy checks throughout execution. Native
Git must be installed; a server that cannot honor atomic push fails closed.

Before and after push the owner independently verifies the current provider
account and branch. A lost result retains `UNKNOWN` with the candidate identity.
Reconciliation uses provider reads only; it never rebuilds or pushes again.

### Draft proposal operation

`POST /v1/gateway/engineering/repository-providers/{connection_id}/proposals`
accepts `operation_id`, `connection_revision`, source `branch` and `commit_sha`,
`target_branch` and exact `base_sha`, `title` and `description`. It creates a
same-repository GitLab draft merge request or Bitbucket draft pull request.
GitLab's draft title and Bitbucket's draft flag are checked in the native
response and independent readback. Both source and target heads, repository ID,
author account, branch names, title, body and operation marker must match the
accepted request. Proposal creation does not merge, delete the source branch,
select reviewers, approve changes or grant release authority.

The owner checks the two live refs before dispatch and after independent
readback. These APIs do not provide an atomic transaction across both refs and
proposal creation, so a concurrent ref change can create a draft but yields an
unverified `UNKNOWN` outcome. It cannot become evidence of verified completion.
The retained operation marker supports lost-response lookup in at most 10 pages
of 20 proposals. Foreign pagination destinations, duplicate identities,
ambiguous markers or an incomplete bounded inventory fail closed. Read-only
reconciliation requires a unique exact matching draft and checks it again with
the native single-proposal endpoint. Its canonical web URL is constructed from
the verified provider/repository identity instead of trusting a response URL.

### Verification and limits

The focused suite is now **71 tests passed**, no skips:

```text
PYTHONPATH=gateway:gateway/tests python -m unittest \
  test_gateway_private_repository_providers \
  test_gateway_repository_provider_mutations \
  test_gateway_repository_provider_git \
  test_gateway_repository_provider_proposals \
  test_gateway_repository_providers test_gateway_public_tree -q
```

Ten native-Git cases execute actual Git objects and a local bare remote through
a test-only transport substitution. They verify exact outgoing content and
parentage, real lease rejection after a concurrent remote branch update,
successful remote push followed by lost-result reconciliation, expected blob
rejection, file creation/deletion, credential/environment isolation, policy
grant enforcement, cleanup and no repeated build/push. Thirteen proposal cases
exercise both native API formats, independent readback, retained dispatch,
SQLite reopen after a lost creation response, host grants, response identity,
current ref/repository changes, ambiguity, private pagination and no replay.

This is implementation and host-test evidence for the supported cloud adapter
operations. No private GitLab/Bitbucket account was supplied, no actual provider
repository was mutated, and no Windows-native Git run was performed. Live
credential/scope behavior, server push capabilities and frozen Windows transport
execution still need qualification. Full autonomous planner/engineering-task
orchestration and Android provider selection remain distinct integration work.
Binary/LFS edits, custom self-hosted origins, cross-repository proposals,
provider issue/CI administration, merge/delete and release publication are
outside these explicit grants. The ledger and qualification manifests are
maintained by the integrating change, not inferred from these test counts.

Additional primary provider contracts inspected on 2026-12-12:

- <https://git-scm.com/docs/git-push>
- <https://docs.gitlab.com/api/merge_requests/>
- <https://docs.gitlab.com/user/profile/personal_access_tokens/>
- <https://developer.atlassian.com/cloud/bitbucket/rest/api-group-pullrequests/>
- <https://support.atlassian.com/bitbucket-cloud/docs/use-oauth-on-bitbucket-cloud/>
