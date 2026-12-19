# Gateway credential boundary review — 2026-12-11

Repository: `tailscale-signin/GPT_Mobile_AI-improved`, PR #2651.
Working branch: `work/gateway20-credential-guards`.
Implementation base: `7114a13d14c6c4dc5d1ab64d7fedd1508ca16e7f`, the exact
generated-source publication scanner change on the PR continuation branch.

## Generated publication scanner corrections

An independent review reproduced two gaps using inert placeholder content:
mixed-case protected basenames such as `.ENV` and `LOCAL.PROPERTIES` passed the
new publication scanner, and the DSA/encrypted PKCS#8 PEM headers were absent
from its shared high-confidence rules.

The scanner now compares protected basenames case-insensitively, matching its
existing suffix behavior and Windows workspace semantics. Explicit environment
templates remain permitted in any casing. The PEM rule recognizes DSA and
encrypted private-key headers as well as the existing forms. The repository
scanner imports the same functions, so these corrections also apply to its
tracked-file and history-name checks.

The COMMIT tests exercise the actual backend publication boundary. They assert
that blocked candidates perform no GitHub source upload or branch read, and
that exceptions contain no credential values. A repository CLI behavior test
uses temporary mixed-case configuration files and inert PEM content to confirm
that it reports locations and does not print file contents.

Validation on this worktree:

- `/tmp/gateway20-venv/bin/python -m unittest discover -s gateway/tests -p test_gateway_generated_secret_scan.py`
  — **11 passed**. This is the original nine cases plus two new behavior cases;
  the credential corpus in the existing boundary/parity cases also exercises
  both newly recognized PEM forms.
- Before these corrections, independent runs against the integrated parent
  source passed its **11 incremental-backup cases** and **9 publication-scanner
  cases**. Those earlier counts are separate source observations, not additional
  cases on this revision.

These rules remain a bounded high-confidence scan of outgoing generated text,
filenames and commit prose. They do not prove absence of every secret format,
validate credential liveness, scan all historical commits, or qualify a live
provider. Canonical integration validation and generated manifests are owned by
the root integration worktree.

## Credentials requirement audit

This is a source-based audit, not live-provider qualification. The architecture
ledger's `auth` component currently names `account_connection.py`, which resolves
Tailscale peers; that component alone does not establish GitHub token lifecycle
support. GitHub credential decisions also require the production files below.

| Requirement | Recommended status | Located behavior and remaining gap |
| --- | --- | --- |
| AC01: encrypt Gateway credentials at rest | PARTIAL | `gateway/desktop/github_credentials.py` uses Windows Credential Manager for the managed GitHub token and does not copy it into desktop settings. `gateway/gateway_v13.py:load_mcp_config` still loads token-bearing MCP JSON, and `gateway/desktop/addons.py:save_addons` preserves its plaintext credential fields. The real Credential Manager regression is Windows-only; this Linux run cannot qualify it. `EngineeringCipher` protects private records but is not a general credential vault. |
| AC02: short-lived GitHub installation tokens | PARTIAL | `engineering_backend.py:configured_credential`, `connection_token`, `identity`, and `api` select static Windows, environment or MCP strings and verify a `/user` actor. There is no explicit GitHub App installation identity, token expiration record, minting owner or installation-specific authentication flow. Accepting arbitrary bearer strings alone does not implement this contract. |
| AC03: renew within the existing account scope | PARTIAL | The backend rereads configured tokens and verifies account identity at dispatch; rotation does not freely select another account. `github_api_governor.py` binds confirmed rotated credentials to observed account capacity. These are rotation guards, not an expiring-token renewal protocol. |
| AC04: distinguish authentication from permission failures | IMPLEMENTATION_IDENTIFIED | `engineering_recovery.py:classify_failure` separates HTTP 401 `AUTHENTICATION` from HTTP 403/`PermissionError` `AUTHORIZATION`. Quota and unknown mutation outcomes take precedence. `engineering.py:EngineeringSupervisor.tick` persists distinct `ENGINEERING_AUTHENTICATION_REQUIRED` and `ENGINEERING_ACCESS_DENIED` stop reasons, without retrying definitive failures. The executed behavior case below covers both states and retained evidence. |
| AC05: explicit account and installation identity | PARTIAL | `engineering_backend.py:identity` verifies and retains the PAT account's actor ID and permission namespace. `execution_binding.py:ExecutionBindings.prepare/bound_route` persists and validates the Gateway installation, principal, model connection and optional credential-account reference. This proves the current PAT/Gateway identity subset; it does not supply the missing GitHub App installation ID and repository/permission scope from AC02. |
| AC06: redact model-visible results and receipts | PARTIAL | `engineering_ci_failure.py:log_excerpt/read_log` redact GitHub/Bearer signatures. `agent_runs.py:redact` covers resolved agent credentials, including credentials rotated during an active operation. Reviewed security-collection projections run before evidence persistence. Ordinary source and evidence are still serialized by `engineering_backend.py:_model_once`; `inference_execution.py:before_dispatch` does not provide a common credential-redaction boundary for those contents. Sanitized metadata and encrypted storage do not by themselves redact model-visible source. |
| AC08: isolate signing credentials from ordinary workers | PARTIAL | `engineering_validation.py:_run_bounded` and `validation_host.py:environment` strip the inherited host environment, and local agent adapters constrain credential references. Release signing is still configured before compilation in `.github/workflows/release-build.yml`; `scripts/setup_release_keystore.sh` exports the signing path/passwords through `GITHUB_ENV` for subsequent build steps. This is not evidence of a separately isolated signing worker. |
| AC10: revocation and emergency suspension | PARTIAL | `desktop/control_store.py:revoke`, `execution_binding.py:revoke`, and supervisor dispatch guards deny revoked device/binding authority. An explicitly disabled selected MCP connection cannot silently fall through to another configured connection. A persistent credential-wide emergency suspension covering managed Windows token use, configured fallback routes, queued reads and all agent credentials is not implemented by these separate controls. Unknown mutations must retain their reconciliation requirement across any future suspension. |

### Executed host evidence

After regenerating this worktree's source package manifest (excluded from this
documentation commit), **12 existing behavior tests passed** on implementation
commit `9199f940e` and its parent `7114a13d1`:

- `test_gateway_v14_engineering.DurableEngineeringTests.test_definitive_http_failures_pause_without_repeating_the_backend_request`
  is the primary AC04 evidence case. It executes PLAN and CI for HTTP
  400/401/402/403/404/409/422, confirms distinct reasons, preserves prior evidence,
  excludes exception text and signed URLs, and observes no repeated backend call
  after five future scheduling attempts.
- The same class's
  `test_permission_validation_and_interruption_pause_after_one_stage_attempt`,
  `test_worker_matches_admission_and_revoked_permissions_stop_execution`, and
  `test_unknown_mutation_stops_for_reconciliation` passed.
- `test_gateway_autonomous_recovery.SubstantiveProgressTests.test_classification_never_turns_transient_unknown_write_into_retry`
  passed, including precedence of unknown mutation outcomes over authentication,
  authorization, quota, storage and transport causes.
- `test_gateway_selected_execution.SelectedExecutionTests.test_revoked_binding_and_cancelled_lease_stop_before_dispatch`
  passed.
- `test_gateway_v14_engineering_backend.EngineeringCredentialTests` passed
  `test_default_does_not_select_arbitrary_mcp_or_process_credentials`,
  `test_conflicting_credentials_do_not_choose_an_arbitrary_account`,
  `test_graph_reader_rechecks_current_credentials_for_each_page_and_stops_after_revocation`,
  and `test_authenticated_identity_joins_rotated_credential_to_exhausted_account`.
- The same module's `EngineeringBackendTests` passed
  `test_token_rotation_preserves_account_memory_namespace` and
  `test_token_account_change_blocks_mutation_before_dispatch`.

No external credential was fetched or changed, no live GitHub mutation was sent,
and no installation-token, Windows vault, isolated signer or full credential
renewal qualification is implied by these host fixtures.
