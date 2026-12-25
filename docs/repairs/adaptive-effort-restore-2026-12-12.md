# Preserve deferred per-conversation Intelligence Effort

## Problem and scope

Adaptive Intelligence acceptance item 9 requires a conversation's explicit
Instant–Pro preference to survive backup, import, deletion and identity reuse.
The existing portable restore retained Combined settings when settings were
imported before the conversation, but discarded the corresponding Intelligence
Effort. A later conversation restore could consequently use an older choice or
no choice. Legacy conversation imports without a Combined policy also generated
a new identity even when the imported settings already supplied a stable one.

This repair changes the preference lifecycle only. It does not revise an active
run's accepted effort, permissions, selected provider, model, execution limits,
deadline or required acceptance work. The 15-item signed-publication hold remains
in force; this report does not qualify all of item 9 or authorize publication.

## Changes

- Persist unmatched preferences in `deferredConversationIntelligenceEffort`, keyed
  by stable conversation identity. Integer chat-ID equality never owns a
  settings-only import.
- On explicit conversation remapping, consume the deferred choice ahead of the
  older conversation payload. Partial imports retain the choices of conversations
  that have not arrived yet and preserve a newer deferred selection.
- Preserve a supplied legacy stable identity during explicit remapping and reject
  duplicate imported identities. An import with no supplied identity still
  receives a fresh identity; it cannot borrow a local owner's preferences.
- A newer settings-only choice for a single live matching identity consumes the
  stale deferred value. A normal explicit preference save does the same.
- Pending deletion fences discard matching deferred values and prevent their
  adoption. Deletion removes only the deleted owner's deferred choice; a stale
  deletion for a reused ID does not erase the replacement owner.
- Store deferred enum names as strings so an unknown future name can remain
  dormant and round-trippable. Only one of the five recognized names activates.
  The known field participates in the existing JSON merge, so removal survives
  persistence while unrelated future settings remain intact.

## Verification

The checked-in `ConversationCombinedPortableTest` and
`ConversationCombinedLifecycleTest` execute **37 JUnit tests**, all passing in the
focused Kotlin 2.4.20 / serialization 1.11.0 harness. They cover every effort level,
settings-first restoration, explicit ID remapping, reused and duplicate
identities, legacy imports, partial imports, newer selections, deletion fencing,
unknown future names and JSON merge preservation.

The same final tests with the earlier portable/lifecycle implementations from
`17cf8a4acb94cf2bacd31db069490fd68070a18e` compile successfully and produce **11
expected behavioral failures out of 37 tests**. This negative control uses the
same new serialization field and tests; only the two production implementations
are replaced with their earlier versions. It is not a compiler-failure test.

Evidence is retained in
[`evidence/adaptive-effort-restore-2026-12-12`](evidence/adaptive-effort-restore-2026-12-12):
passing and baseline receipts/logs, exact source SHA-256 values, dependency
SHA-256 values and publisher-checksum verification, and the explicitly scoped
feature-settings projection, retained verbatim as
`feature-settings-projection.kt.txt`. This is a captured compiler input, not an
application source file; its unchanged SHA-256 matches both execution receipts.
All recorded inputs remained unchanged during each
run. Kotlin formatting and whitespace checks pass for the changed sources.

Reproduce the passing check with verified dependencies:

```sh
python3 scripts/validation/qualify_conversation_effort_restore.py \
  --repo . --dependency-dir /path/to/verified/kotlin-jars \
  --output /tmp/conversation-effort-passing
```

Add `--baseline-ref 17cf8a4acb94cf2bacd31db069490fd68070a18e` and a different output
directory to reproduce the expected failing baseline. The harness returns the
JUnit exit code; the baseline's nonzero result is expected and retained.

## Qualification limits

The harness compiles the actual portable restore, lifecycle, Combined settings
serializer, JSON merge, checked-in tests and unchanged settings migration object.
It compiles only selected exact constructor fields of `AppFeatureSettings` to
avoid claiming qualification of its unrelated Android dependency graph. Its
projection and exclusions are explicit in the receipts.

The full `AppFeatureSettings` serializer, `CompleteBackupManager` integration,
Room/DataStore transaction, Android process death, UI interaction, physical-device
behavior and current-head Android build still require their normal qualification.
These 37 focused tests overlap the checked-in Android suite and must not be added
to it as unique coverage. No Android memory guard, CI assertion, release hold or
publication gate was weakened.
