# Gateway device memory admission

Repository: `tailscale-signin/GPT_Mobile_AI-improved`. Parent PR: #2651,
`feature/windows-native-benchmark-kit`. Implementation started from
`822c45f13d36a2737d9d11a4a492002125c59a29`; the local integration branch is
`complete-remaining-20261212`. Main was observed at
`6435462ac6f306d63b720205a9f2aafc33de1e4d`.

## Problem and change

The inference scheduler already enforced a qualified device footprint against
fresh device observations. Production `MemoryObserver` only called an optional
runtime callback, so an ordinary installation had no device telemetry owner.
This left a configured device profile waiting for an unavailable observation.

`inference_device_memory.py` now supplies that production observation when the
operator-qualified memory profile names one full NVIDIA GPU UUID and the exact
model, endpoint and runtime configuration. It only runs for numeric-loopback
backends. A two-second read-only `nvidia-smi` command has a 4 KiB output bound,
an isolated environment and no shell. The returned UUID and integer memory
dimensions must match; the profile is rechecked after the native call. The
short observer cache is invalidated when that device/profile binding changes.

The scheduler still owns concurrent reservations and retains its existing slot
ceiling. Host RAM and device memory remain separate. Unknown telemetry does not
turn into zero allocation or unlimited capacity. Custom qualified host observers
retain precedence. Raw driver diagnostics, paths and GPU UUIDs do not enter the
observation returned to the scheduler.

## Validation

The targeted run executed 30 tests across device observation, existing memory
admission, physical dispatch fences and backend capability adapters. All passed.
Eight new cases have an immutable source-bound host receipt in
`evidence/gateway20-device-memory-2026-12-12/host.json` and its matching log.
They cover production observer installation, exact native command construction,
malformed/missing/wrong-device output, remote-route refusal, profile replacement,
driver failure, concurrent capacity reservations and an actual selected-request
HTTP boundary that sends no request when device memory is insufficient.

These tests substitute controlled driver output. They do not qualify an NVIDIA
driver, the user's GPU, a Windows installation or a model's peak footprint.
AE07 remains partial: GPU headroom admission cannot isolate unrelated GPU
clients, and complete storage enforcement for host-mounted validation checkouts
remains an implementation gap. No mandatory scenario or release gate is promoted.

The query format and stable device selectors follow the
[NVIDIA System Management Interface documentation](https://docs.nvidia.com/deploy/nvidia-smi/).
