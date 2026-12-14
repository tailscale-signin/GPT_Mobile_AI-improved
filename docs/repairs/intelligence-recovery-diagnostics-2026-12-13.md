# Bounded diagnostics and explicit conversation authority

This change implements DIAG-01 through DIAG-06 for the intelligence recovery patch. The observed reports establish allocation failures during diagnostic redaction and separate coroutine context failures. They do not establish a single original device cause. These tests inject controlled failures; they do not reproduce the reported device crashes.

## Runtime behavior

Diagnostic processing now has one admission owner, backed by the existing `IntelligenceMemoryPressure` observations and cache owners. Nested logging, redaction, structured event, incident capture, and export operations share the same allowance. Normal operation admits at most two concurrent producers; constrained operation admits one and omits arbitrary text. Emergency operation admits no optional formatter. Admission never waits for a producer slot. Ordinary optional-reporting failures return unavailable evidence; cancellation and fatal virtual-machine failures remain failures.

Inputs are bounded before regex replacement and parsing. Strings have character and UTF-8 limits; aggregate text, node count, nesting, producer count, and escaped output have independent limits. A bounded writer publishes a complete sanitized result or an omission marker. Oversized multiline messages are omitted whole: a newline is not evidence that a JSON string, credential, or private payload ended. Structured events retain bounded numeric and Boolean metadata and count omitted fields. Export omission records explicitly report unavailable evidence and do not assert an observed issue. Runtime history and provider-history projections enter the same admission path; provider DTO strings and collections are checked before serialization.

The existing diagnostic queue retains its count, character, and critical-lane bounds. Pending formatting also requires admission, and declined records increment the existing loss counters. Pressure callbacks only release registered disposable caches. No task journal, authoritative tool result, delivery receipt, or saved evidence is deleted by this change.

`ConversationPrivacyContext` now carries immutable conversation, policy revision, and task binding metadata, with distinct protected, unprotected, unknown, and system authority. A reusable thread-local slot avoids remove/recreate allocation on each suspension. A handled publication/restoration failure invalidates that bridge's conversation authority without logging inside the coroutine hook. A fatal VM failure still propagates for platform termination. Missing authority for a known conversation becomes restrictive UNKNOWN; it never becomes ordinary/system authority. Explicit non-conversation system authority remains identifiable independently of a failed bridge. The HTTP plugin rejects unknown authority before connection acquisition and rechecks the captured token and existing authorization guard at physical dispatch. Protected preparation refuses a token whose accepted protection revision has already changed.

The uncaught handler has preinitialized callbacks and a process-local fatal marker. Fatal allocator failures bypass normal incident JSON, regex, hashing, and stack projections. Reporting failure and reentrancy cannot replace the original throwable delivered to the prior platform handler. This is not a new durable crash database: existing earlier checkpoints and OS exit evidence retain their existing roles.

## Validation boundary

`scripts/validation/diagnostic_processing_host.py` compiles complete processing, redaction, structured event/export, memory-owner, privacy-context, privacy-boundary and HTTP bridge owners. It verifies all compiler/runtime dependencies against repository checksum pins. It executes existing regression tests plus injected allocation, hook, concurrency, boundary-secret, escaped-output, and queued-authority controls. The HTTP tests use the real Ktor/OkHttp plugin, native ticket bridge, and physical authorization check against a loopback server; rejected requests leave that server's request count at zero.

The receipt identifies exact working-tree hashes, declaration slices and narrow platform/type ports. Android recorder lifecycle, issue repositories, real preference/key-vault persistence, live provider TLS/DNS, physical-device behavior, and the full Android build are outside this host receipt. Parent integration owns the canonical repository gates and release qualification. The root task also wires the new context metadata at the chat/run owners and owns diagnostic schema regeneration and incident recurrence rules.

The neighboring source ownership agreements remain intact: no voice implementation or last-failure/last-cause incident suppression rule is changed here. There are no remote writes from this subtask.

## Peer review follow-up

The frozen follow-up run passes 74 tests, including five real HTTP controls. Cached request tokens are revalidated on every capture, so a publication failure between request construction and sending is also rejected by CIO. The production metadata gate is included in both engine controls. Pressure sampling performs primitive heap observations only; cache snapshots and owner callbacks occur after a producer slot and allowance are installed inside the failure guard. Saturated producers cannot start cache shedding. JSON preflight uses first/last non-whitespace offsets, so leading whitespace cannot bypass depth or node limits and no trim copy is required.

A failed ambient callback bridge remains unavailable until restart. Explicit SYSTEM tokens can authorize metadata requests directly; this does not assert that `withCaptured` repaired failed thread publication or restoration.
