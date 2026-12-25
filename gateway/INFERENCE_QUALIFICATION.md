# Inference memory and private prefix qualification

## Defaults and observations

All production model admissions reserve a nonzero conservative bound for retained
request bytes, JSON/UTF-8 transport copies and decoded output. Bound engineering
requests recheck that reservation against the physical payload before each POST,
including a permitted transport repair. Legacy chat, private local inference and
the optional context encoder use the same capacity scheduler. Private inference
does not create a job, conversation, prompt artifact or execution receipt.

The host observer reads Windows `GlobalMemoryStatusEx`, or Linux `MemAvailable`
with applicable cgroup v2 limits. A measured host value is **not** backend VRAM or
remote-server RAM. Unsupported host observation is `UNKNOWN`. Backend/KV memory
is `UNKNOWN` until an exact qualified footprint exists; unknown memory permits
one active request even when a higher slot count was configured. Queue progress
reports `memory_capacity` when the available slot is blocked by memory.
Positive host reservations require fresh host headroom. A known device footprint
also requires a fresh observation bound to that exact endpoint, model and
profile, including the first request; unknown device headroom never authorizes a
known device allocation.

The scheduler snapshot exposes host observation status, available/reserve bytes,
active host reservations, and an explicit unknown backend allocation. Model
attempt receipts contain `memory_reservation`; no estimated KV allocation is
presented as a measurement. Releasing/cancelling a lease returns its reservation.
Resident model/VRAM bytes reported by the provider are retained separately and
are never charged again per request. Provider-reported KV or placement hints
alone do not qualify a profile or prove a device has free memory.

Queue admission and every physical POST compare the profile and allocation
evidence again, including hardware changes that leave the model capability
revision unchanged. A changed profile/allocation rejects that admission before
dispatch. Physical transport payload growth updates the same held ticket under
the scheduler lock and must fit current capacity; there is no release/reacquire
gap. A smaller fitting request may pass a blocked large request only up to the
configured burst/aging bound, after which the older request keeps its turn.

## Optional measured memory profile

`GATEWAY_INFERENCE_MEMORY_PROFILE` is a JSON object in the Gateway process
environment (or the same-named runtime attribute). It is an operator-qualified
worst-case footprint, **not** a model-name/parameter-count estimate. Required
fields are:

| Field | Required value |
| --- | --- |
| `schema_version` | Integer `1` |
| `origin` | `QUALIFIED_RUNTIME_MEASUREMENT` |
| `backend_endpoint_identity`, `requested_model_id`, `model_revision`, `template_digest`, `backend_build`, `context_tokens`, `runtime_config_revision` | Exact corresponding fields from the selected backend capability observation returned by binding preparation |
| `memory_domain` | `HOST` or `DEVICE` |
| `kv_bytes_per_token` | Measured conservative positive integer, at most 64 MiB/token |
| `workspace_bytes` | Measured conservative nonnegative per-request workspace bound |

Any identity/configuration mismatch disables the profile. `HOST` requires a
numeric loopback backend address; DNS aliases or a private-network address do
not prove shared RAM. Its KV/workspace requirement joins the request-buffer
reservation against fresh host availability. Device allocation remains unknown
unless the host integration also supplies `runtime.inference_backend_memory_snapshot()`
with all of:

| Field | Meaning |
| --- | --- |
| `origin` | `MEASURED` |
| `observed_monotonic` | `time.monotonic()` timestamp, no more than five seconds old and not in the future |
| `available_bytes`, `reserve_bytes` | Nonnegative integer bytes in the qualified backend device memory domain |
| `backend_endpoint_identity`, `requested_model_id`, `profile_digest` | Exact reservation identity; `profile_digest` is the SHA-256 fingerprint of the canonical complete profile |

The built-in NVIDIA observer supplies this callback contract for a qualified
single-device runtime on the same host. Add `device_uuid` (the full `GPU-...`
UUID from the qualified runtime) and optionally `device_reserve_bytes` (defaults
to 256 MiB) to the complete measured profile. The profile must still match the
configured endpoint and runtime revision. The backend address must be numeric
loopback; remote and DNS-aliased backends need their own qualified observer.

Gateway uses a bounded, read-only `nvidia-smi` query for that exact UUID and
checks identity, total/free memory, freshness, and configuration again after the
query. Device indexes are not stable identities. Missing drivers, unsupported
telemetry, multiple devices, changed profiles and malformed results keep device
status unknown. Host RAM never substitutes for device memory. A supplied host
callback retains precedence for other qualified devices. The command contract
is documented in [NVIDIA System Management Interface](https://docs.nvidia.com/deploy/nvidia-smi/).

This is admission against measured headroom, not a GPU allocator or isolation
from unrelated GPU clients. Qualify the model/device association and peak
per-request memory on the actual deployment before enabling overlap. Unqualified
backend allocation stays serial, while a known device footprint waits for its
matching observation.
The qualified slot ceiling remains the lower of `LLAMA_SLOT_COUNT` and
`GATEWAY_QUALIFIED_LOCAL_SLOTS`, clamped to the supported range 1–8. Neither a
memory profile nor a free-memory report increases that ceiling.

## Optional private stable-prefix reuse

Default behavior is a full cold request (`cache_prompt=false`). Unbound requests
cannot enable reuse by submitting cache flags. Bound requests keep the trusted
engineering protocol instructions before the role/task/evidence suffix; every
message is still transmitted, tokenized, and charged to its full context budget.

Before enabling this optimization, qualify a dedicated numeric-loopback
llama.cpp backend with one slot, no other clients, `--cache-ram 0`, and
`--cache-reuse 0`. A slot erase alone is not proof that an independent global RAM
prompt cache was cleared. Keep the exact loaded model/build/template/context
identity and a digest of your host qualification evidence. Qualification must
have observed zero reused tokens for a cold request and a measured hit for a
warm request with the same trusted prefix, while checking accepted response
behavior. Cached and uncached numeric results need not be bit-for-bit identical.
The automated repository fixtures do not qualify a real model or hardware.

Set `GATEWAY_PREFIX_CACHE_QUALIFICATION` to a JSON object in the Gateway process
environment (or the same-named runtime attribute). Required fields are:

| Field | Required value |
| --- | --- |
| `schema_version` | Integer `1` |
| `protocol` | `LLAMA_CPP_PREFIX_V1` |
| `backend_endpoint_identity`, `requested_model_id`, `model_revision`, `template_digest`, `backend_build`, `context_tokens`, `runtime_config_revision` | Exact capability/route values from the qualified selected binding |
| `exclusive_gateway` | Boolean `true` |
| `total_slots`, `slot_id` | Integers `1`, `0` respectively |
| `cache_ram_mib`, `cache_reuse` | Integer `0` for each |
| `cold_cache_zero_verified`, `warm_cache_hit_verified` | Boolean `true` for each, backed by the host qualification |
| `evidence_digest` | Lowercase SHA-256 hex digest of the qualification evidence |
| `qualified_at_ms`, `expires_at_ms` | Actual UTC Unix milliseconds; the record must be currently valid and cover no more than seven days |

Missing/expired/mismatched qualification stays cold. The current `/props` must
independently report exactly one slot, and current `/slots` must report idle slot
zero with the same context allocation. A cold completion can prime eligibility
only after response identity, zero-cache telemetry, a changed slot task ID, and
the durable response receipt are verified. A subsequent warm POST additionally
requires the same slot task ID and an unexpired in-memory eligibility record.

The private identity includes the selected binding/profile, principal, job,
owner epoch, execution lease, privacy scope, repository/branch, source SHA,
permission revision, Gateway boot ID, runtime qualification, slot and trusted
prefix. Source/permission/owner changes, a restart, an intervening unbound
request, cancellation, unknown dispatch outcome, missing metadata/measurement,
or receipt persistence failure forces a cold start. Eligibility expires after
120 seconds. This optimization stores no additional prompt bytes or on-disk slot
images and adds no cache restore requests or automatic inference retries. The
normal encrypted engineering input/output artifacts remain authoritative.

Receipts distinguish intent (`enabled`) from evidence (`cache_hit`,
`cached_tokens`, `observation_origin`, `processed_prompt_tokens`, `prefill_ms`).
Missing or inconsistent counters remain unmeasured. A positive reused-token
counter on a qualified cold request withholds that response and quarantines that
qualification until the host is requalified; it is not silently accepted as a
performance win.

## Verification

Focused suites are `test_gateway_inference_resources.py`,
`test_gateway_prefix_cache.py`, `test_gateway_selected_execution.py`,
`test_gateway_scheduler_recovery.py`, `test_private_inference.py`, and
`test_gateway_context_semantic.py`. They exercise actual admission, durable
receipts and local HTTP protocol fixtures, without paid or live-model inference.
Run the repository's `python gateway/check_gateway.py` gate after regenerating
the candidate package manifest through its normal release tooling.

Provider protocol references:

- [llama.cpp server request controls, slot state and response timings](https://github.com/ggml-org/llama.cpp/blob/master/tools/server/README.md)
- [Global RAM cache versus slot erase upstream report](https://github.com/ggml-org/llama.cpp/issues/32048)
