# Component engineering instructions

Inherit root AGENTS.md. Preserve existing contracts, package identity and supported configurations. Verify native ABI compatibility, image generation cancellation, bounded memory, output integrity and model/download provenance.

Add focused regression and negative tests. Verify integration with the Android caller, missing/disabled dependency behavior where applicable, and relevant packaging checks. Never bypass permission, integrity or memory admission controls. Report exact revision and unverified device behavior.
