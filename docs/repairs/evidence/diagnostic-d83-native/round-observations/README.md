# Collected round observation peer review

Read-only review of root source at base commit `698fca6ac59c1004d2c5e60cee1c939db27d0058` plus its pending round-observation changes. Exact complete source hashes and compiled declaration hashes are recorded in each receipt. No root files were changed by this review.

## Result

No compiler or wiring blocker was found in the reviewed boundary. `ProviderRoundObservations` starts the callback lazily inside a collected `streamRound`. In `ChatRepositoryImpl`, `singleGeneration` wraps the observed session, so a denied additional call never enters that callback. Sparse `RequestConfigured` events preserve child counters and previously observed caps; the serialized output cap takes precedence when present. The existing receipt-only completion method remains delegated.

Both `InvocationLedger` observation paths now supply `latestRejectedRequestReceipt`. The UI therefore sees the latest rejected candidate after the first 64 retained candidates fill the diagnostic history. The bounded history and sticky earlier-dispatch evidence in `RequestDispatchContext` are unchanged by that wiring.

## Executed evidence

| Case | Compile | Behavioral result |
| --- | --- | --- |
| `fixed` | Pass | 4 tests passed |
| `negative-eager` | Pass | 3 expected assertion failures after moving start to wrapper construction |
| `negative-single` | Pass | 1 expected assertion failure after disabling the single-generation gate: expected one delegate call, observed two |

The fixed suite includes the entire new `ProviderRoundObservationsTest` (2 tests) and two peer fixtures that exercise the exact single-generation owner with the observer and the exact three child cap merge statements. It verifies cold-flow creation, repeat collection, cumulative usage, sparse settings, retained completion, and denial of an additional call without resetting output.

The root `execution_request_observations_host.py` suite was also independently rerun against the same source snapshot: 5 tests passed. That existing recipe and root-owned evidence remain the source of record for execution-detail projection; this folder does not duplicate their receipts.

## Reproduce

```bash
python3 docs/repairs/evidence/diagnostic-d83-native/round-observations/run.py --repo /path/to/integrated/repository --tools /path/to/verified/toolchain --out /tmp/d83-round-observations-fixed
python3 docs/repairs/evidence/diagnostic-d83-native/round-observations/run.py --repo /path/to/integrated/repository --tools /path/to/verified/toolchain --out /tmp/d83-round-observations-negative-eager --negative eager-start
python3 docs/repairs/evidence/diagnostic-d83-native/round-observations/run.py --repo /path/to/integrated/repository --tools /path/to/verified/toolchain --out /tmp/d83-round-observations-negative-single --negative single-generation
```

The toolchain artifact names and SHA-256 values are retained as a list in each receipt. Compiler and test JVM caps were 512 MiB and 256 MiB. The incidental parallel JVM performance-data lock warning in the fixed log did not prevent the test run. Committed logs preserve output with redundant trailing blank lines removed.

## Qualification boundary

Whole production round helper and whole existing helper test are compiled. `AgentProviderSession`, exercised event declarations, the tool-mode enum, and the single-generation function are exact source declarations. The three child cap merge statements are extracted exactly into a narrow execution wrapper. Optional, unexercised payload types are explicit opaque ports; only empty tool/exchange lists are used. Source and compiled hashes distinguish these scopes.

This proves these portable behavior boundaries, not a whole `ChatRepositoryImpl` or `InvocationLedger` compile, durable Room/journal behavior, Android integration, minified DEX size, or physical native runtime qualification. The hosted gates remain required for those claims. No admission, memory, CI or permission gate was changed.
