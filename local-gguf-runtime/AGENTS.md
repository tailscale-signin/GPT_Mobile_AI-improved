# Component engineering instructions

Inherit root AGENTS.md. Preserve existing contracts, package identity and supported configurations. Verify native ABI, model loading, context admission, cancellation, memory and GPU fallback; benchmark equivalent workloads.

Add focused regression and negative tests. Verify integration with the Android caller, missing/disabled dependency behavior where applicable, and relevant packaging checks. Never bypass permission, integrity or memory admission controls. Report exact revision and unverified device behavior.
