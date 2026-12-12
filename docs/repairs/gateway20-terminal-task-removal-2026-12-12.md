# Gateway terminal-task removal controls

Repository: `tailscale-signin/GPT_Mobile_AI-improved`  
Branch: `feature/windows-native-benchmark-kit`  
Integrated parent: `d3ce6a5d1c91aa8b55cdbdd9ffedfaa4ab95ccf4`  
Product revision: `809448c2198403190d84a984a9865c3ba88729c6`

## Implemented behavior

The existing local-supervisor retained-work API now has an explicit removal action for terminal engineering tasks. It is separate from cancellation and requires a fresh exact control target plus the literal deletion confirmation. Active or leased work, changed owners or revisions, another Gateway installation, non-engineering kinds and unresolved operation outcomes are refused.

An accepted removal transaction deletes the exact task, state/event/evidence/ownership rows, artifacts and chunks, commands, catalog entries and related conversation projections. If another command shares the conversation, only the removed task's messages are deleted and the conversation is marked history-incomplete; unrelated turns remain. Append-only evidence and ownership guards are restored inside the transaction. A successful retry is fenced by a receipt containing hashes rather than raw job or principal identities. SQLite secure-delete is enabled for the purge, the database is compacted and WAL truncation is attempted under the durable journal lock.

## Observed qualification

The exact product revision passed 107 queue-control, evidence, ownership, conversation and incremental-backup cases with no skips or failures. Its canonical fast gate reported 1,443 cases: 1,436 passed, seven declared environment skips and none failed. The exact source-bound execution record is [host-receipt-v1.json](evidence/gateway20-terminal-task-removal-2026-12-12/host-receipt-v1.json).

The tests observed absent logical task content, no remaining free SQLite pages after compaction, an absent or empty WAL, idempotent retry, refusal of active/stale/uncertain targets, guard restoration, and preservation of unrelated shared-conversation turns.

## Qualification boundary

AM10 remains `PARTIAL`. The product still lacks generation/Copilot deletion adapters and scheduled retention controls. Existing backups are not rewritten. An exploratory raw-file assertion found a superseded marker in allocated SQLite page slack even after compaction, so neither raw-file sanitization nor physical SSD/media erasure is claimed. Windows storage, filesystem snapshots, Android storage and backup revocation remain unqualified.
