# Gateway Exclusive V2 implementation

Base repository `tailscale-signin/GPT_Mobile_AI-improved`, PR #2651,
branch `feature/windows-native-benchmark-kit`, head
`151a427648112921ba1f24828fe635211a364c07`.

Intent is to integrate exclusive execution into the existing durable conversation
journal and dispatch boundaries, preserving hybrid behavior. Qualification and
Windows service installation remain separate release gates. No capability may
be advertised before its implementation and applicable tests exist.

## Implemented scope

This change introduces an opt-in, experimental **text-only** capability,
`gptmobile.gateway.exclusive-text.v2`. It is distinct from the complete
Gateway 20 release capability. Existing installations retain hybrid execution.
The Android setting is per saved Gateway connection. An exclusive chat retains
its connection binding and rejects unsupported workflows or capability
downgrades. Existing chat presentation is preserved.

The Gateway validates the paired principal and durable journal before admission,
creates a hashed server-owned policy snapshot, and binds it to the canonical
conversation job. The worker revalidates that snapshot and isolates text
execution from the shared tool loop. Physical model dispatch is restricted to
the selected model without tools. Invocation reservations, observed model
responses and available token counts are persisted in the job journal.
Successful responses without physical invocation evidence are rejected.
Missing provider measurements remain unknown. The dashboard job summary displays
the accepted execution mode, policy hash and requested intelligence level.

## Limits and qualification

This is an incremental implementation. It does not implement the full V2
autonomous tool and repository execution graph, Combined or multi-agent
execution, comprehensive intelligence scheduling and recovery, shared
connectivity supervision, full incremental synchronization, or the unattended
Windows service and installer upgrade. Provider mappings and real model
behavior need further qualification. Process-crash continuation for an
in-flight exclusive inference is not certified. No Gateway 20 production release
or signed installer is advertised by this change.

The Gateway tests exercise policy validation, duplicate admission, downgrade
rejection, invocation evidence and a real local HTTP Gateway with a simulated
model backend. Android tests were added but require an Android build environment.
Physical Android power-off, Windows service identity, installer migration,
rollback and signing remain unverified. The 37-item release checklist remains
open until the corresponding evidence is retained.
