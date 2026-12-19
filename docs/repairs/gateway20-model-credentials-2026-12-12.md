# Credential handling for tool replies and replay

## What changed

On the integrated PR branch, Gateway MCP replies could reach shared reads and the action journal before filtering. Replaying a completed batch could also return retained results without consulting the managed GitHub suspension decision.

Gateway now snapshots recognized environment and header credentials at dispatch. It filters progress, tool replies and sensitive transport diagnostics before returning them. The same filter runs before immutable read sharing and durable action completion. Existing action and batch receipts are filtered on read. If a response cannot be inspected safely, the journal retains a withheld result so the original write cannot run twice. Agent reports use the common projection. Code candidates containing detected credentials are rejected instead of silently editing their contents.

Android projects recognized credential fields, header rows, signed URLs, private key material and token patterns in cloud messages, resource links, local tool envelopes and model-visible receipt data. The original dispatch arguments and native recovery controls stay local. The delivery proof excludes content when projection changes it.

## Suspension and recovery

A managed GitHub call pins the local policy revision. A suspension followed by a resume while the call is queued prevents that admission from dispatching. The journal distinguishes a proven rejection before I/O from an unknown external outcome. If the action ledger receives a confirmed write during a policy change, the filtered result remains recorded and the caller must regain access before reading it. A reply withheld by the transport before confirmation leaves the action uncertain. Recovery of an existing completed write does not send it again. The same revision check covers completed batches.

## Evidence and limits

The [host receipts](evidence/gateway20-model-credentials-2026-12-12/) include a 103-case Python run, a 29-case replay after integrating the managed credential changes in `e490fa01`, and seven new portable JVM projection tests. The two Python runs overlap. The Android adapter and delivery-proof integration test requires the application test harness. The portable tests do not establish execution on Android, Windows, a live provider or a GitHub account.

The filter does not identify arbitrary unlabeled opaque bytes or rewrite older databases. A managed suspension cannot recall requests already received by an external service or revoke tokens at their provider. The [managed credential and catalog report](gateway20-dispatch-2026-12-12.md) describes the implementation scope for AC01, AC10 and AH01. Seven end-to-end scenarios remain outstanding and the other eleven passes are historical. No qualification or signing outcome changed.
