# Local gateway 18.0.0

For reviewed 3D Studio imports, see [Nexus Link for Unreal Editor](../docs/nexus-link.md).
On Windows, open **3D Studio → Nexus Link**, enable paired owners, match
the local MCP port, choose **Apply settings**, then **Check editor**. The
connection is off by default. Each import requires approval in Unreal Editor.

Optional [CUDA voice synthesis](VOICE-CUDA.md) supports the Android voice screen
through the existing Gateway connection. The published Windows package includes
a setup helper and a private GPU worker; CUDA is enabled only after a measured
warmup proves that the selected model executed GPU nodes.

Gateway 17 preserves the existing state schema, installation identity, accepted job IDs, conversations and explicit execution budgets. It adds native Chat and Saved views, searchable message bookmarks, a graphical durable benchmark workspace, and paired request-scheduling comparisons. See [Gateway 17 desktop and benchmark contracts](V17_DESKTOP.md) for evidence scope and setup. `/gateway/v17` and `/v1/gateway/v17` advertise the current contract; v14/v15/v16 aliases remain available.

For an existing v15 Windows installation, install the reviewed v16 package in the existing installation directory after accepted work reaches a safe stopping point. The already-installed v15 updater may filter out major 16; it cannot discover this change until its manager is upgraded. Keep the state directory. The managed trial backs it up, checks the new process and rolls back an unhealthy candidate; an unavailable model backend does not erase saved work. A source branch is not a published installer release.

`gateway.py` is the stable launcher for Gateway 17 (the `v14/` module name is retained for compatibility). Install the complete reviewed package, including `manifest-v14.json`, the `v14/` package, the retained v13 runtime and transport modules, `gateway_multisearch.py`, `gateway_security.py`, and the pinned requirements. See [V14_UPGRADE.md](V14_UPGRADE.md) for installation, validation, upgrades and rollback. `gateway_v13.py` is a retained compatibility runtime, not the current launcher.

Use Python 3.12 or newer and an isolated environment:

```powershell
cd gateway
python -m venv .venv
.\.venv\Scripts\Activate.ps1
python -m pip install -r requirements.txt
python -m unittest discover -s tests
```

The server defaults to `127.0.0.1:8090`. Select a PC interface IP or `0.0.0.0` in Gateway Settings to open key-free network access. Android connects directly to `http://192.168.1.100:8090/v1` (replace the address with your PC IP or hostname); leave its API key empty. No Tailscale installation or identity setup is required. Anyone who can reach the listener can use its enabled models, its reviewed read tools and shared network jobs. They cannot run tools that change something; pair the phone for that (see [Tool access](OWNER_CONTROLS.md#tool-access)). Keep this mode on a trusted LAN or private VPN; public access needs a separately authenticated HTTPS proxy. HTTPS alone does not restrict who can connect.

For Windows, use the bundled installer and [desktop setup and update guide](desktop/README.md). The listener, backend, performance, optional LAN firewall rule, engineering scope, startup and updates are configurable. Existing installations retain their backend/settings and default to localhost; old Tailscale settings migrate to localhost and remain recorded for recovery. The runtime retains its legacy loopback proxy mode only for manual-install compatibility; it is not a requirement or a desktop setting.

For manual Python installations set `GATEWAY_HOST=0.0.0.0`, `GATEWAY_PORT=8090`, `GATEWAY_AUTH_MODE=open_network`, and `GATEWAY_ALLOWED_ORIGINS=[]`, then run `python gateway.py serve`. Exact destination IPs are accepted; to use a hostname, add its authority to the JSON `GATEWAY_ALLOWED_HOSTS` list, e.g. `["127.0.0.1:8090","my-pc:8090"]`. The Windows manager includes the PC hostname automatically and offers additional hostname aliases. Engineering is automatic for a verified same-account Tailscale device and requires its verified identity and approved repository. Set `GATEWAY_ACCOUNT_ENGINEERING=false` to revoke this connection method. Admin/configuration/debug routes remain local-only; native Android access does not require browser origins or identity headers.

Open-network clients share the `network:shared` principal. Existing local or legacy private jobs are retained under their old owner and are not silently transferred to the network. Legacy optional bearer/proxy modes keep their existing ownership rules.

In network mode, opening the Gateway address (with or without `/v1`) in a browser shows a read-only connection page with a link to the liveness check. Use the Gateway app on the host PC for its desktop dashboard and settings. The proxied llama.cpp web UI is available in loopback mode.

Environment options: `GATEWAY_HOST`, `GATEWAY_PORT`, `GATEWAY_AUTH_DB`, `GATEWAY_JOB_DB`, `LLAMA_BASE` (default localhost:8080), `MEMORY_BASE` (default localhost:8765), and `MCP_CONFIG_PATH`. The gateway token is stripped from backend proxy requests. Configure backend authentication independently if needed.

### Signed external MCP manifests

Set `GATEWAY_MCP_MANIFEST_PUBLIC_KEY` on the Gateway host to the 64 hexadecimal characters of your trusted Ed25519 public key. With this setting every enabled external MCP server must carry a valid `signedManifest` entry before Gateway will open its session. Existing unsigned configurations work when the host has no signing policy. A manifest-bearing server always requires the host key.

To prepare an entry offline, review the server configuration and the complete array of tool definitions you approve. In a Python environment with the Gateway package on the import path, use the following with your existing Ed25519 signing key. Keep that private key on the signing machine.

```python
from v14.signed_mcp_manifest import FIELD, SCHEMA, catalog_digest, signing_payload

digest = catalog_digest(reviewed_tool_definitions)
signature = private_key.sign(signing_payload(server_name, server_config, digest))
server_config[FIELD] = {"schema": SCHEMA, "catalog_sha256": digest, "signature": signature.hex()}
```

The operator CLI can create this manifest from a reviewed JSON array of complete tool definitions. Run `python scripts/sign_gateway_mcp_manifest.py --server NAME --config mcp_config.json --tools reviewed-tools.json --key operator.pem` from the checkout. Add `--encrypted` for a passphrase-protected key. The command prints the public key and signed manifest. Verify the public key through the operator's trusted channel.

For a locally installed plugin, use an absolute `command` and add `--pin-command`
or repeated `--pin-file PATH` arguments for the reviewed entry script and package
files. The CLI returns `signedFiles` alongside `signedManifest`; copy both into
the same server entry. The signature covers the exact executable/file inventory.
Set `GATEWAY_MCP_REQUIRE_SIGNED_FILES=true` on the host to require that inventory
for every external MCP connection. Gateway verifies the command and explicit
files before process creation and physical protocol writes. Changed, missing,
unreadable, replaced or oversized files prevent dispatch. These checks cover the
listed files; dependencies outside the inventory, in-memory integrity and races
by a privileged host administrator remain installation responsibilities.

Save the resulting server entry under its signed name in `mcpServers`. Gateway checks the name and configuration on load, compares the complete paginated tool list with the signed digest before exposing tools, and checks the verified catalog on dispatch. Changing the command, configuration, tool description or input schema requires a new signature. The signature covers the configured launch command and advertised capabilities. Executable distribution and binary verification have their own trust requirements.

Signature and catalog admission are checked again inside the actual protocol
writer lock. Revocation while waiting therefore prevents transmission. If a
manifest is revoked while an operation is already executing, its response is
withheld and the original operation remains recorded as dispatched; the check
does not grant a retry or claim that external work was cancelled.

Bounded context, explicit failover, output caps, cancellation, durable recovery, progress events and delegation diagnostics remain available. This server is optional; Android's local memory has no gateway dependency.

To update dependencies, edit `requirements.in`, resolve in a clean environment, test, and regenerate the pinned `requirements.txt`. CI imports the real application and tests the HTTP admission boundary with backend/MCP startup stubbed. Pure contract tests alone do not validate installation.

### Independent delegation retries and reviewer isolation

Install the complete Gateway 17 package on the server, validate its manifest, then restart using `gateway.py`. Each new delegated generation sends an `X-Gateway-Attempt-ID`; reconnects within that attempt retain it, while retries and output repairs receive new IDs. Singleflight now includes the attempt ID, completion budget, reasoning configuration, and tool policy, so a failed 768-token completion cannot be replayed as the next inference or a larger repair.

The app sends worker isolation headers even when reasoning is enabled. Reviewer requests have no tool catalog and explicitly disable gateway-local tools. Page crawling is app-owned; reviewers assess completed delegate evidence only. External Perplexity authentication failures and MCP initialization 404s still require correcting the configured key or endpoint; the app stops automatic repeated attempts and reports those configuration errors.

GitHub-focused routing, bounded immutable reads and new diagnostics are documented in [GITHUB_UPGRADE_14_3.md](GITHUB_UPGRADE_14_3.md).

App-launched engineering jobs that continue after Android closes, reconnectable updates, adaptive read batches, CI repair and exact-commit merge approval are documented in [INTELLIGENT_ENGINEERING.md](INTELLIGENT_ENGINEERING.md).

## Integrated Copilot cloud task supervision

Copilot cloud tasks support both **Android direct** and **Gateway** supervision. Choose the Copilot execution owner in the app's GitHub profile. Android direct uses the selected app GitHub connection without a Gateway; GitHub runs an accepted cloud task independently, and Android reconnects to its saved receipt when the app opens again. Gateway uses this PC's GitHub connection and durable journal, submits the approved task once, and keeps observing it while Android is closed or disconnected. The inference model's location does not determine the Copilot execution owner. This REST integration does not require Copilot CLI or the Copilot SDK on the PC.

Copilot is available by default in the app and in a correctly bound GitHub conversation. A versioned one-time upgrade enables the former default-off configuration; later explicit off choices remain saved. Gateway supervision has the same default in **Gateway Settings → GitHub → Connection**. The selected account, repository, execution owner and tool permissions still apply. If Android uses a LAN listener, the existing **Allow network devices to run GitHub engineering tasks** grant is also required. The host uses its existing saved GitHub credential; Android does not upload its token to the PC.

For a manual Python installation, start `python gateway.py serve` with durable jobs enabled and the normal host GitHub credential selected. Copilot defaults to enabled; an explicit `GATEWAY_COPILOT_ENABLED=false` remains an off override. `GATEWAY_ENGINEERING_GITHUB_SERVER` selects an existing host GitHub connection, or `GATEWAY_ENGINEERING_GITHUB_TOKEN` supplies a dedicated host credential when no connection is selected. The managed Windows installation reads its versioned saved configuration. Missing GitHub eligibility or an unsupported credential is reported as unavailable, not as an executed task.

The [GitHub Agent Tasks REST API](https://docs.github.com/en/rest/agent-tasks/agent-tasks) is a preview, using API version `2026-03-10`. Task creation requires an eligible Copilot plan and a supported user credential with repository **Agent tasks: write** permission; observation requires **Agent tasks: read**. GitHub App installation tokens are not supported by this API. Base/head checks additionally need access to the selected repository's contents. A successful host connection check identifies the account; the task API determines that account's current subscription and repository eligibility.

The authenticated endpoints below also have `/v1` aliases. Creation requires both `X-Gateway-Installation-ID` and `X-Gateway-Principal-ID`, explicit `execution_owner: "GATEWAY"`, both Copilot consent flags, a stable `request_id`, the verified numeric GitHub actor ID, and the selected base branch and exact commit. A selected work branch also requires its exact head commit.

| Endpoint | Purpose |
| --- | --- |
| `GET /gateway/engineering/copilot/capabilities` | Read effective host availability, installation/principal identity and configured GitHub actor. |
| `POST /gateway/engineering/copilot/tasks` | Durably accept an explicitly authorized cloud task. |
| `GET /gateway/engineering/copilot/tasks?request_id=…&repository=…` | Recover the original receipt after a lost Android response without repeating a creation request. |
| `GET /gateway/engineering/copilot/tasks/{gateway_job_id}` | Read the saved checkpoint scoped to the admitted owner. |

Receipts distinguish the local `cp_…` Gateway job ID from GitHub's upstream task ID. The desktop **GitHub jobs** view shows bounded task metadata. Existing tasks remain readable if Copilot is disabled; disabling delegation does not cancel an accepted GitHub task. A Gateway restart resumes known upstream tasks with GET requests. The installed credential identity stays pinned to the accepted receipt, so changing credentials pauses observation rather than silently transferring ownership.

GitHub chat previews identify **GitHub Copilot**, the bounded task purpose and the observed phase. Preparing a request is intent; a confirmed receipt establishes acceptance. Accepted, running, waiting, completed and unavailable states remain distinct, including when a task finishes before the next ordinary preview tick. A named MCP Copilot request identifies the action requested without treating an opaque response as verified completion.

The journal records the submission fence before sending POST. A lost response or crash after that fence becomes `RECONCILE_REQUIRED`; it is never automatically submitted again. Inspect GitHub's task history to establish the remote result. GitHub documents neither an idempotency key nor a task cancellation endpoint for this preview. Disconnecting Android, stopping polling or shutting down Gateway does not claim to cancel the remote worker.

Exact base/head commits are checked immediately before submission, but GitHub's creation API has no commit comparison precondition. Receipts therefore label this check `PREFLIGHT_ONLY`. A task marked `COMPLETED` is not proof of passing CI, the current pull-request head, or merge authorization. Existing exact-head review, verification and explicit merge controls remain separate.


## Readiness, diagnostics and live status

`GET /gateway/ready?model=<selected-model>` (also under `/v1`) uses the normal configured transport identity. Its versioned response separates a reachable connection, an available selected model, generation readiness, and administrative metadata access. A model catalog returning HTTP 200 does not establish inference readiness; restricted `/health` or `/props` responses remain distinct from a failed model. Readiness never starts a model or sends a completion. It caches each exact backend/model probe for three seconds and bounds network waits. Responses include a process instance ID so Android can discard stale capability results after a gateway restart.

The app's Status tab can read `GET /gateway/dashboard` or `/v1/gateway/dashboard` using the same connection. This returns `schema: "gptmobile.gateway.dashboard.v1"`, `schemaVersion: 1`, measured usage, worker load, observed socket devices, recent activity, and authorized job history. Device/activity/history are scoped to the admitted identity; aggregate provider-reported usage and worker load are explicitly scoped to this installation. `availability` flags and nullable `openJobs` distinguish missing measurements. The open-job count comes from the active inventory, separately from the bounded history rows; inventories above the bounded inspection limit remain unmeasured. Status polling does not create fake connected-device activity. The management dashboard remains restricted to the desktop supervisor.
The mobile status poll requests a 24-tool preview with `inventory_preview=true`. Opening the inventory requests `inventory_page_size=128` on the same dashboard endpoint and follows each `nextCursor` using `inventory_cursor`. Each page is scoped to the admitted caller and catalog revision. A 409 starts a fresh read so removed tools are discarded. Older clients can still request the original dashboard response.


For an exportable local diagnostic history, enable **Settings → Advanced → Debug mode**, save, and restart when work finishes. **Export debug log** defaults to a ZIP bundle containing transport records, retained diagnostic events and a build/coverage manifest. JSONL remains available as a transport-only option. Manual installations can set `GATEWAY_DEBUG_MODE=true`; `GATEWAY_DEBUG_LOG` optionally chooses its path. The default is `gateway-debug.jsonl` beside the job database, and the desktop uses its managed `logs/` directory. Both transport memory and disk retain at most 5,000 lines. Logging uses a coalesced background writer; disk errors never replay or fail a model request. See [DIAGNOSTICS.md](DIAGNOSTICS.md) for backend failure codes, exact-model checks, timing and export coverage.

With Android Debug mode enabled outside a temporary conversation, the app sends a negotiated metadata header containing the Android SDK version, app version code, network revision, request role, and digests of the selected profile/model. The gateway acknowledges accepted metadata and sends its instance/request identity back; the phone records the acknowledgement when local log tracking is enabled. Physical dispatch rechecks the Debug and temporary-conversation gates, including for requests prepared earlier. The exported gateway log contains status codes, timings and byte counts, including restricted endpoint responses. It excludes prompt/response bodies, source text, API credentials, device identifiers and raw profile/model names. The app's full log is never uploaded. Turning gateway Debug mode off stops new records and retains the existing bounded history for export.

Capability discovery distinguishes a definite unsupported endpoint (HTTP 404/501) from a timeout, authentication failure or malformed response. A failed gateway-control check stops before inference; required tool-isolation controls are never silently removed from a known gateway. Direct inference routes retain harmless tool-isolation headers while optional gateway performance/debug headers remain negotiated. Adaptive sampling repairs do not replay a dispatched request that may already have executed gateway-local tools.

## Saved conversations and gateway jobs

Gateway 16 exposes a scoped Jobs catalog and a browser of conversations stored on the gateway. Android can reopen the original user-facing transcript and reconnect to accepted work after its process closes. Ordinary generations and engineering jobs retain their existing executors, selected model and explicit stop/approval rules. See [GATEWAY_CONVERSATIONS.md](GATEWAY_CONVERSATIONS.md) for the admission receipts, API contract, private-chat behavior, queue/restart boundaries and regression coverage.

Engineering is now a built-in Gateway capability. GitHub chat has no persistent engineering toggle card, and settings show readiness or the missing setup action. Old disable requests are rejected; owner grants, revocation, exact repository access and runtime prerequisites remain effective. Individual jobs can still be cancelled.

The Windows **Jobs** view pages through retained host work, including jobs from an old device identity. The authenticated PC supervisor can request cancellation through the original engine, with separate administrative receipts and revision checks. Pending cancellation remains visible until confirmed. Terminal entries can be removed from the current view and restored from **Removed**; their durable evidence remains intact. Failed engineering jobs and interrupted generations are terminal for open-work counts. No local action claims to cancel a Copilot worker when the GitHub preview API provides no such endpoint.

### Protected engineering history backup

From the Gateway directory on the host, use `python -m v14.engineering_backup backup <jobs.db> <archive.enc>` to create a password-encrypted offline snapshot, then `python -m v14.engineering_backup verify <archive.enc>` to authenticate it and check SQLite integrity without restoring or running any job. The verification receipt contains only the snapshot digest, byte and record counts, and terminal/nonterminal/leased job totals. It does not qualify remote operations or prove cleanup. Restore requires a new directory and a stopped Gateway. Verification never deletes the live journal or frees admission capacity by itself.

To retain only changed database blocks after a full backup, supply its archive with `--parent`. Further increments name every preceding archive in chronological order. All archives in a chain use the same password and Gateway encryption identity. Keep the full backup and every parent: an incremental archive cannot be restored by itself.

```powershell
python -m v14.engineering_backup backup jobs.db full.enc
python -m v14.engineering_backup backup jobs.db first.enc --parent full.enc
python -m v14.engineering_backup backup jobs.db second.enc --parent full.enc --parent first.enc
python -m v14.engineering_backup verify second.enc --parent full.enc --parent first.enc
python -m v14.engineering_backup restore second.enc restored --parent full.enc --parent first.enc
```

Changed 64 KiB blocks, their positions, the exact parent identity and the complete resulting snapshot are authenticated. Verification rejects missing, reordered or corrupted parents, incomplete final frames and an altered encryption identity. Chain reconstruction retains at most two private snapshot files and uses bounded memory; each snapshot is limited to 64 GiB and a chain to 32 archives. Create a new full backup to start another chain. Restore publishes the database and protected key together into a new directory only after successful verification. It preserves task identities and uncertain-operation records without starting tasks. History registration and compaction continue to require a standalone full backup.

For admission relief, stop the Gateway, create and verify the encrypted backup, and explicitly run `python -m v14.engineering_backup register <archive.enc> <jobs.db>`. The registration checks the installation identity and encryption key, then credits only exact, unleased terminal job records present in that backup. Changed, active and leased jobs remain uncredited. Repeating registration cannot create duplicate credit. Original job rows, request identities, receipts, transcripts and artifacts remain available. The limit is 4,096 uncredited jobs and 16,384 total retained jobs; registration is not physical disk reclamation, and reaching the absolute limit still stops new admissions.

### Development workspace output

Open a saved engineering job in Android and select **Workspace → Tests**. Each retained APK or test report shows its path and SHA-256. Use **Save** to verify all its pages and copy it to a document you choose.

On the paired PC, the same retained file can be exported from the installed configuration directory. When several commands produced the same path, add `--revision`, `--patch` and `--command` from the job receipt.

```powershell
python export_workspace_output.py --root $GatewayConfigurationDirectory --job $EngineeringJobId --path app/build/outputs/apk/debug/app-debug.apk --output candidate.apk
```

### Replaying Gateway 20 qualification

With the Gateway Python dependencies installed, run `python scripts/replay_gateway_host_evidence.py` from the repository root. It executes the Python cases whose source and test hashes match the architecture ledger. It reports historical and other-runtime receipts separately and returns a failure for skipped or missing selected cases.

### Source inspection on Gateway

Use `POST /v1/gateway/engineering/graph` with `action: "unreachable"`, a repository, branch, full commit SHA and one indexed Python path in `paths`. Each finding identifies the exit statement and the following unreachable range in the same block. An empty result covers that check in that file. Use `next_cursor` as `result_cursor` for another page.

When public repository maps are enabled, the same endpoint accepts `action: "public_source"`, `provider` (`github`, `gitlab` or `bitbucket`), `repository`, `commit_sha`, `path` and a caller-generated UUID in `public_request_id`. GitLab project names can include subgroups. The Gateway reads a public file up to 1 MiB without account credentials and retains owner-bound physical-request receipts. The response identifies the revision, Git blob and byte range. Decode `content` as Base64. For the next page, supply the returned `next_offset` as `offset`, the returned `blob_sha` to verify continuity, and a fresh `public_request_id`.

For GitLab and Bitbucket, use the same endpoint with `action: "public_tree"`, `provider`, `repository`, a full `commit_sha` and a fresh caller-generated `public_request_id` for every page. Omit `path` for the root or supply a directory path. Each response lists eligible immediate children and reports how many entries were omitted on that page. Pass `next_cursor` as `result_cursor` until it is null, including after an empty filtered page. A cursor belongs to its original provider, repository, revision and directory. Use a returned file path with `public_source`; a GitLab file entry also supplies the Git blob identity in `object_sha`.

Engineering PR inspections expose a `change_review` for the reviewed base and head. The review counts changed files by module, directory and file kind. Large groups include an explicit remainder count. An engineering request may supply `review_scope_paths` with literal file paths or directory prefixes ending in `/`. Both sides of a rename are compared against that scope. The review describes observed paths and preserves the inventory completeness flag.

### Inspecting a historical Actions failure

An engineering-authorized client can POST `repository`, `head_sha`, `run_id`, and `attempt` to `/v1/gateway/engineering/ci/diagnosis`. The Gateway uses its configured GitHub connection with read-only access. It reports the observed run conclusion, the first failed step in each selected job, and a bounded diagnostic from that job’s log. The response includes up to five failures and the count omitted. A missing or expired log preserves the failed step and its availability status. A different repository, revision, run, or attempt is rejected. These historical observations do not authorize reruns or merges.

Set `verify_source` to `true` to verify a repository-relative compiler location against the GitHub file content at the selected commit. A verified location includes the blob SHA and a line that exists in that blob. The column comes from the compiler. Unavailable, unsupported, and mismatched source data leave the job diagnosis available.

The incremental `--base` commands (`incremental-backup`, `verify-incremental`,
and `restore-incremental`) remain supported for archives created by the
full-base delta writer. Ordered `--parent` verification and restore also read
those archives, including mixed-format chains. A receipt's `archive_format`
identifies the encoding. Do not combine `--base` and `--parent`; both writers
require the same Gateway installation identity and protected encryption key.

### Read-only comparisons of authorized mirrors

Set `GATEWAY_READ_ONLY_COMPARE=1` on the host and restart Gateway to opt in. Unset it and restart to roll back. Check `features.read_only_compare_v1` in `GET /v1/gateway/engineering/capabilities` independently of general service health. This flag advertises the protocol. Each read still needs an existing engineering job, its owner, current GitHub Contents access to both commits and a host-approved bare mirror for that repository. The authenticated GitHub connection verifies access. Git receives no credentials, performs no fetch and runs no repository code.

Request `GET /v1/gateway/engineering/jobs/{job_id}/workspace/comparison` with the job’s full lowercase `base_sha` and `head_sha`. The default `mode=merge_base` compares the unique merge base to the head. Use `mode=direct` to include changes on the base side. A literal `prefix` narrows tree traversal. The default `scope=all` includes generated files. The optional `generated` and `exclude_generated` scopes classify a change by either path under build, dist, generated, node_modules, .gradle or out directories.

The first page has `offset=0`. Pass the response’s `next_offset` and `manifest_sha256` to continue. A page has at most 100 rows. The temporary SQLite index is reconstructed for each authorized read and removed on exit. `inventory_complete` describes the local comparison, while `files_complete` indicates whether the response contains every selected row. A retained PR count is comparable only for the same verified PR revision and full merge-base scope. A local comparison cannot certify current PR state.

The default `detail=inventory` sends metadata only. Use `detail=tree` with an optional directory prefix for up to 200 immediate children, or `detail=stat` and `detail=patch` for separate output on the first selected row, capped at 64 KiB. Submodule IDs and Git LFS pointers remain references. Incomplete or inconsistent reads fail without returning a partial inventory. An unsupported comparison returns 501, denied access 403, unverified inputs or history 409, saturated capacity 429 and unavailable storage 503.
