# Windows and Android Gateway controls

For the first connection, put the phone and PC on the same private Wi-Fi. Open **Settings → Gateway** on Android and choose your PC. Check that all three groups on your phone match the Windows popup, then select **Approve and remember**. This grants owner access to Gateway settings, Engineering and approved repositories. Decline unexpected requests. If you dismiss the popup, the request remains under **Devices** until it expires.

If no request option appears, open the Windows Gateway dashboard and try again. Check that Automatic and private network access are on. For an older Gateway, choose **Devices → Show pairing code** on Windows and enter the four characters on Android. Compare the three groups before you approve. [Setup help and plugin examples](desktop/README.md#pairing-help) cover recovery and device permissions.

Open **Connect phone** on Windows for alternate routes. If the Gateway uses Tailscale, copy the displayed PC address or enter the PC’s Tailscale IP in **Gateway settings** on Android, then tap **Connect**. Both devices must use the same Tailscale account. The PC verifies the phone’s identity through its local Tailscale daemon. The default Gateway port is 8090.

On installations using the legacy account-based Wi-Fi flow, when both devices already use the same GitHub.com personal access token, they verify a short-lived proof tied to the installation, TLS certificate and Android device key. The token stays in each device’s credential store. Rotating the token on the PC invalidates existing account-based Wi-Fi credentials. Devices without an owner identity can view the shared settings overview.

If the devices use different credentials, **Other connection options** on Windows includes **Copy secure phone link**. Paste the full link into **Gateway settings** on Android and tap **Connect** within five minutes. If the PC has several network interfaces, **Advanced network choice** lets you select the one your phone can reach. Android verifies the certificate fingerprint in the link and signs its request over TLS. Future connections use the saved certificate and device key, including after the phone’s IP changes. Windows can revoke the device under **Settings → Devices**.

Engineering is built into the Gateway experience for each authorized owner. There is no engineering enable/disable switch or persistent toggle card in GitHub chat. Upgrades remove the old admission pause, and older clients attempting to disable the feature receive a retained rejection. The PC’s model, GitHub connection and approved repositories determine which jobs can run. Existing owner and viewer grants retain their permissions; individual jobs can still be cancelled.

## What a setting means

| Setting | Scope and activation |
| --- | --- |
| Engineering readiness | Built-in capability for an authorized owner. Missing host prerequisites remain visible as setup required. Old disable commands are rejected; compatible enable requests retain revision checks. |
| Workers and active chats | Installation capacity; changes wait until existing work reaches the supervisor's safe boundary. |
| Batch mode and local validation workers | Future work uses the changed preference after the safe boundary. Accepted work retains its bound policy. |
| Repository validation profile | Windows first approves an immutable snapshot of an existing validated policy. A phone with an explicit grant can select an approved profile within its repository scope; activation waits for the safe boundary and rejects a policy changed on the host. |
| Model backend and model | A new route is probed before activation. Failure preserves the last effective route. A phone cannot approve a new backend origin. |
| Network and shutdown | Direct and private-address owners can edit the saved listener IP, port, hostnames and shutdown grace. Changes to the listener activate after a PC restart. The app also shows the selected MCP configuration file. |
| Public repository maps | Installation preference, applied through the runtime's guarded activation path. |
| Start at sign-in, updates and diagnostics | Installation preferences. OS operations that cannot be completed under the host account remain pending for local action. |

Each snapshot distinguishes **desired**, **effective** and **pending** values.
A successful settings command means the supervisor retained the request. It does
not mean a blocked change has already taken effect. Pending entries identify the
affected field, reason and any blocking jobs.

A separately granted phone can also request a local review of network access,
Engineering setup or a pending restart. These bounded notes have durable
**waiting for PC** and **reviewed** receipts. Marking a note reviewed does not
open a port, install software, change credentials or restart the Gateway; the
host performs any resulting action through the existing local controls.
Existing device grants do not automatically acquire these new permissions.

## Concurrency and uncertain delivery

A command contains the installation identity, observed revision, unique command
ID and requested changes. The supervisor commits the command and desired state
in one SQLite transaction. A stale revision returns a durable rejection with
the current snapshot. The client keeps the draft for review instead of silently
overwriting another editor.

Android retains the last confirmed snapshot and its confirmation time across
restart. If the original Gateway cannot be verified, the cached view is clearly
offline and read-only. Refreshing that view never sends a saved draft.

The clients retain the command reference before transmission. After a lost
response, refresh reads that command's receipt; it does not issue a replacement
mutation. Reusing an ID with different arguments is rejected. Receipts remain
bound to the original owner and installation. A later accepted edit may mark an
older command superseded while retaining its original revision and request.

If the Gateway explicitly reports that the original command is absent, review
the retained target and changes before choosing **Retry original change**. That
action reads the receipt again and resends only the original ID, revision and
payload if it is still absent. A timeout, unknown error, changed installation or
different owner cannot authorize a retry. The background refresh never resends
the command. Older pending references without a retained payload remain limited
to reading their original receipt.

The supervisor stores this additive state in the existing job journal. Restart
retains pending settings, paired grants, admission preferences and receipts.
Observed effective values are also written to the existing settings files for
compatibility with the established launcher and rollback path. Jobs, execution
bindings and conversation owners are not migrated to a new identity.

## Authentication and authority

The private-LAN control listener uses a pinned TLS certificate. Android retains its P-256
private key in Android Keystore and the grant in the encrypted, non-backup
credential vault. Requests bind the HTTP method, path, installation, timestamp,
nonce and exact body digest to a device signature. Replayed, expired, unsigned,
forwarded and revoked requests are rejected. The listener does not accept a
shared-network identity as an owner.

The supervisor bridges admitted requests to the local runtime with its private
management credential. That credential is not returned to the phone or native
window. The runtime resolves the paired principal again and rechecks grants for
new work. Allowed fields and repositories come from the PC-approved grant.
New repository access, credentials, backend origins, validation commands, image
trust and OS changes require their existing local approval paths.

The paired route retains each saved job's original principal and installation.
Pairing a phone does not transfer historical shared-network conversations to the
new owner. Selecting a different profile does not grant authority over an
existing job or change its original execution binding.

The unreleased alternative owner-certificate prototype was consolidated into
this single control plane during PR #1741. Its broad grants are not silently
converted to scoped owner permission. If that prototype was installed from an
intermediate development build, pair explicitly through the current controls.
Existing journal and credential files are left intact for deliberate recovery;
the host's retained-work view preserves the recorded job owner. Its separate
local-supervisor stop action uses that original identity and a fresh revision;
it does not transfer the job to the current phone.
Unconfirmed commands from that prototype are not replayed. Validated host
configuration that was already applied remains the initialization source for
the shared settings record.

## Tool access

Every Gateway tool call passes one check (`v14/tool_gate.py`) before it is journaled or sent to an add-on.

| Caller | Read tools and web search | Tools that change something |
| --- | --- | --- |
| Key-free network connection (`network:shared`) | Allowed | Refused, and not offered to the model |
| Paired phone, verified account, localhost-only Gateway | Allowed | Allowed, or confirmed first when you turn that on |

A tool counts as a read only when its semantics were reviewed (`v14/operations.py`). A name or hint supplied by the add-on is not enough, so tools from custom add-ons are treated as changes until you name them.

Create `data/tool-access.json` in the Gateway folder to change the defaults, then restart Gateway. An unreadable file shares nothing and turns confirmation on.

```json
{"revision": 1, "shared_tools": ["notes_read_note"], "confirm_writes": true, "mcp_inherit_env": ["NOTES_API_KEY"]}
```

- `shared_tools`: exact catalog names (`server_tool`) that key-free network callers may also run.
- `confirm_writes`: before each change, the model must tell you what it will do and ask you to reply `approve` with an 8-character code. A code covers one call with the same arguments from the same caller, works once and expires after 10 minutes. Only your own newest message counts, so text in a web page, file or tool result cannot approve anything.
- `mcp_inherit_env`: extra variables that add-on processes may read from the Gateway environment.

Add-on processes no longer inherit the whole Gateway environment. They receive standard system variables, the values in their own `env` entry and variables named with `-e NAME` in their arguments. Names that start with `GATEWAY_` are never inherited. If an add-on relied on a key set for the whole PC, add that key to its `env` entry or to `mcp_inherit_env`.

Manual installations use `GATEWAY_SHARED_TOOLS` (a JSON list), `GATEWAY_CONFIRM_WRITES=1` and `GATEWAY_MCP_INHERIT_ENV` (comma-separated). GitHub engineering jobs keep their own scope, lease and approval checks.

## Removing work from the Windows queue

Open **Jobs** to inspect active and retained work. The default list includes host
receipts from old device identities. **Load more host jobs** pages through that
history; the recent dashboard snapshot is not the complete inventory.

For active work, **Cancel** first reads the original job, owner, installation and
revision. The PC retains its cancellation command before sending it. Requested
cancellation remains pending until the original engine confirms its local work
has stopped. After a lost response, read the original command receipt instead
of creating a replacement request. A definitively rejected stale target can be
reviewed again with a fresh target; an uncertain request remains retained.

A job waiting for a client-tool result can be stopped locally after a Gateway
restart. The original handoff IDs and result evidence remain available. Stopping
the local continuation does not establish whether a remote tool already ran or
reverse its side effects. An uncertain GitHub write similarly retains its
operation receipt and reconciliation action.

Once a fresh read confirms a terminal job, **Remove** hides that entry from the
normal list. **Removed** lets you restore it. This is reversible presentation:
the journal, original results and operation evidence are retained. Removing a
row cannot free a still-running slot. Failed engineering work and interrupted
generations are terminal for the open-work count.

The GitHub Copilot preview API does not provide remote task cancellation. The
Gateway therefore does not offer a local stop as if it cancelled the cloud
worker. Uncertain submissions and timeouts remain visible for reconciliation.

## Nearby pairing and local plugins

A managed, automatic private LAN Gateway advertises `approve_connection` and `pairing_code_length` of 4 during explicit connection discovery. It adds `pairing_request` set to true while the native desktop is listening. Discovery alone creates no request. The phone signs a claim with `request_approval` set to true over the pinned TLS channel. The supervisor binds the request to the current installation, network peer, device key and ticket. It accepts one pending popup per peer and up to two attempts per peer in the three-minute ticket window. A signed retry using the same ticket and key can recover the original request. The device receives its grant only after local approval and a successful finish.

The four-character fallback sends `pairing_code` in place of `request_approval`. Keep it out of addresses, diagnostics and saved profiles. The local supervisor allows five attempts across all peers per challenge. A successful new code claim consumes the challenge. Both the code and the signed discovery ticket expire after three minutes.

The `marketplace.plugins.v1` capability requires owner access and the update permission. Paired phones use the routes below. Authenticated connected accounts use the corresponding `/gateway/engineering/connected/marketplace/plugins` path with their original installation and principal. A host without this capability still has its existing Docker marketplace.

Plugin commands use a catalog ID and one action from `install`, `install_pack`, `disable`, `enable`, `remove` and `run`. Only `run` accepts an `input` string. A successful run returns version, ID and output. Other successful operations return the updated catalog. Refresh after an uncertain write. Plugins execute only on explicit request and have no automatic access to conversations, files, accounts or model tools. The built-in catalog ships with Gateway. Installing an entry activates its packaged implementation.

## Additive API contract

| Endpoint | Purpose |
| --- | --- |
| `POST /gateway/pairing/claim` | Bind an unexpired invitation to the phone's public key and request PC confirmation. |
| `POST /gateway/pairing/cancel` | Withdraw a signed nearby request before grant delivery using the same ticket, pairing ID and public key. |
| `POST /gateway/pairing/finish` | Recover the approved device grant using the same key and invitation. |
| `GET /gateway/marketplace/plugins` | List built-in tools, examples, installation states and packs. |
| `POST /gateway/marketplace/plugins` | Change the installed tools or run one enabled tool. |
| `GET /gateway/settings` | Read the paired owner's view of the shared revision. |
| `PATCH /gateway/settings` | Submit one revision-bound settings command. |
| `GET /gateway/settings/commands/{command_id}` | Reconcile the original command without resubmitting it. |
| `GET /gateway/devices/self` | Read the authenticated grant identity. |
| `DELETE /gateway/devices/self` | Revoke this device. |

The capability is `controlSettings.v1`. It is advertised only while the separate
listener is observed running. Ordinary chat and legacy clients do not require
this capability. The settings and command schemas are
`gptmobile.gateway.settings.v1` and `gptmobile.gateway.command.v1`.

The settings snapshot also reports `engineeringAlwaysOn.v1`. Local supervisor
queue controls use a separate authority and are not forwarded as phone grants:

| Local supervisor endpoint | Purpose |
| --- | --- |
| `GET /gateway/admin/retained-work` | Page original-owner host work and observed state counts. |
| `GET /gateway/admin/retained-work/{job_id}` | Read the original job and current cancellation target. |
| `POST /gateway/admin/retained-work/{job_id}/cancel` | Retain a command and signal the original local execution. |
| `GET /gateway/admin/retained-work/{job_id}/cancel/{command_id}` | Read the original cancellation receipt and current observed outcome. |

Only the authenticated `local:manager` supervisor can use these controls. A
paired proxy, shared-network client or missing management credential cannot
cancel another owner's retained work.

## Verification boundary

Host regressions exercise revision conflicts, original-command recovery,
owner-specific admission, grant revocation, signatures and replay protection,
runtime deferral and restart recovery. Native compilation and Windows installer
smoke are separate gates. Neither host fixtures nor a successful build establish
physical phone pairing, firewall behavior on a particular PC, accessibility on
every Windows configuration, or a live provider/GitHub task outcome. Those
observations belong in the task's qualification record with the exact build.
