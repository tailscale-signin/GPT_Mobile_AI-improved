# Component engineering instructions

Inherit root AGENTS.md. Preserve existing contracts, package identity and supported configurations. Verify native ABI, voice model provenance, audio resource ownership, cancellation and streaming latency.

Add focused regression and negative tests. Verify integration with the Android caller, missing/disabled dependency behavior where applicable, and relevant packaging checks. Never bypass permission, integrity or memory admission controls. Report exact revision and unverified device behavior.
