# Gateway Exclusive continuation

Repository tailscale-signin/GPT_Mobile_AI-improved, PR #2651.
Base and working branch feature/windows-native-benchmark-kit at
5eee1e4f7a3c4a79621c7773bf160a24ea55c69a.

Extend exclusive execution through the existing Gateway tool dispatcher and
durable job journal. Preserve hybrid behavior and the existing interface.
Qualification must distinguish host tests from physical Android and Windows
installation evidence.

## Delivered scope

The Android exclusive toggle negotiates the v3 contract. Older Gateways fail
negotiation before dispatch. Existing v2 clients remain supported. The Gateway
runs a bounded model/read-tool loop without a phone tool handoff. It binds each
tool to the operator-approved catalog, schema and connection configuration.
The existing MCP dispatcher validates arguments and records actions. Job
receipts retain tool identities and hashes alongside physical model receipts.
The intelligence levels use increasing tool and round ceilings. High through
Pro review evidence-bearing answers in a separate, tool-free model context,
with at most one revision. Review decisions and draft hashes are retained.
This is a model assessment and does not establish independent factual proof.
Extra High adds a scoped completeness specialist. Pro also adds an evidence
specialist. These isolated, tool-free passes use the selected model and run
sequentially before synthesis and final review. Their findings are advisory.

Configure `GATEWAY_EXCLUSIVE_READ_TOOLS` in the Gateway process environment as
a JSON array of exact names from its tool inventory. The default is empty.
Only reviewed read operations and explicitly selected web-search tools are
eligible. For example, `["github-official_get_issue"]` is valid only if that
exact name is present in the installed catalog. Configure credentials and
server permissions through the existing Gateway controls. A missing or changed
binding blocks the job. Restart the Gateway after changing its environment.

The optional Windows service update script is included in the installer.
Run it from the reviewed installation in an elevated PowerShell session with
`-ExpectedExecutableSha256` obtained from an independently verified release.
It preserves the service account and previous command, checks fresh runtime
health when restarting a running service, and attempts rollback on failure.
Use `-WhatIf` to preview. Service registration remains opt-in.

## Qualification and remaining work

Local tests exercise real Gateway HTTP and stdio MCP transport with a simulated
model, including a disconnected client stream. They cover tool authorization,
schema and connection changes, bounded execution and the original v2 path.
A scoped Kotlin JVM rerun also refreshed previously stale delegation evidence.
That run used extracted hash and role declarations and does not qualify Android.

This increment supports read-only tools. Gateway-owned writes and approval,
full GitHub engineering execution, explicit Combined workflows and general-purpose agent scheduling,
checkpoint recovery during inference, attachment workflows and complete
adaptive intelligence qualification remain open. An interrupted physical
inference is not automatically replayed. Physical Android, Windows service
migration, rollback, reboot, signing and full release qualification remain
unverified. The Gateway version remains 18.1.6 pending release qualification.
