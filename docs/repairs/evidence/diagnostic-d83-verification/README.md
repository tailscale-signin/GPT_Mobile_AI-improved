# D83 verification and execution observations evidence

This is local source-bound JVM evidence for the D03–D08/D17 checkpoint policies and the D14 observation assembler. It does not qualify the whole Android application, repository workflow, Room storage, provider integration or physical LiteRT runtime.

## Source identity and scope

The checkpoint positive run compiles the whole `GitHubVerificationCheckpoint`, `GitHubCausalFailure`, `GitHubEffectiveRecovery`, `GitHubAcceptanceExplanation`, `GitHubAcceptancePublicationEvidence`, `AgentRunTerminalDiagnostics` and 12-test `GitHubVerificationCheckpointTest` files. Its dependency declarations are extracted directly from the current sources and documented individually in each receipt. The only unused authorization renderer port throws if reached. Durable session/store behavior and `GitHubRunAcceptance.capture` remain covered by ordinary repository tests, which require hosted qualification.

These exact source snapshots were mechanically compared by SHA-256 against commit `7fb2906d0` after the runs. Each receipt records the resolved full commit and hash for every source input. The parent revision recorded at compilation time is preserved, so a run made before committing edits is not misrepresented as a run against a clean committed tree.

The D14 positive run compiles the whole `ExecutionRequestObservations`, `ExecutionRequestDetails` and 5-test `ExecutionRequestObservationsTest` files. DTO declaration slices and unused opaque optional-type ports are explicit in its receipt. Its non-native source inputs were mechanically compared against commit `07dc3bc31`. The `RequestRejectionReceipt` DTO came from the native worktree before native integration: the precise source and compiled slice hashes are retained, but this is not evidence for the final native admission implementation. Repeat this scope on the integrated revision without `--rejections-repo` after native integration.

All paths inside published receipts are normalized to `$OUT`, `$TOOLS` and repository placeholders. Dependency hashes use a list of `{artifact, sha256}` objects. No generated dependency verification metadata is changed.

JUnit logs retain their output lines with a single terminal newline. `log-normalization.json` records the original and normalized byte hashes and the original reachable Git blobs; source receipts and test outcomes are unchanged.

## Results

| Scope | Compilation | JUnit result | Meaning |
|---|---|---|---|
| Checkpoint policies, unchanged production sources | Passed | 12 tests passed | Accepted criteria restoration, useful-input prerequisite, causal identity and stronger blockers |
| Remove useful-input prerequisite | Passed | 3 expected failures of 12 | The suite detects verification enabled without trustworthy input or matching native contract |
| Remove accepted-criteria restoration | Passed | 3 expected failures of 12 | The suite detects empty and partial accepted obligation loss, including seven-to-one shrinkage |
| Remove terminal causal identity | Passed | 1 expected failure of 12 | The suite detects a generic acceptance code replacing the original verification failure |
| Execution observations, unchanged production sources | Passed | 5 tests passed | Actual rejection/admission ordering, cancellation, sparse settings and invocation isolation |
| Replace sparse settings merge with wholesale replacement | Passed | 1 expected failure of 5 | The suite detects loss of the configured output preference after a tool-mode-only update |

A mutation control is successful only when the modified production source compiles and JUnit detects the intended regression. The nonzero JUnit exits in negative directories are expected evidence, not uncorrected production failures.

## Reproduction

Supply a repository checkout and the pinned tool artifacts listed in each receipt. The host runners take explicit directories and do not modify production sources:

```bash
python3 scripts/validation/verification_checkpoint_host.py --repo "$REPO" --tools "$TOOLS" --out "$OUT"
python3 scripts/validation/verification_checkpoint_host.py --repo "$REPO" --tools "$TOOLS" --out "$OUT" --mutation remove-input-prerequisite
python3 scripts/validation/verification_checkpoint_host.py --repo "$REPO" --tools "$TOOLS" --out "$OUT" --mutation drop-accepted-criteria
python3 scripts/validation/verification_checkpoint_host.py --repo "$REPO" --tools "$TOOLS" --out "$OUT" --mutation drop-terminal-cause
python3 scripts/validation/execution_request_observations_host.py --repo "$REPO" --tools "$TOOLS" --out "$OUT"
python3 scripts/validation/execution_request_observations_host.py --repo "$REPO" --tools "$TOOLS" --out "$OUT" --negative-sparse-settings
```

The D14 runner is introduced by `07dc3bc31`; the checkpoint follow-up is `7fb2906d0`. Use a checkout containing both commits and the native rejection receipt. For reproducing the historical pre-integration observation snapshots only, pass the corresponding native snapshot as `--rejections-repo "$NATIVE_REPO"`.

## Remaining qualification

Full-session tests were added for zero-receipt finalization, explicitly disabled tools, genuine renderer faults, retained criteria across restart, bounded corrective preparation, final-explanation metadata delivery, AgentRunner propagation and ordinary unbudgeted InvocationLedger visibility. Those tests were not executed by these focused runners. The local full Android build remains gated by insufficient verified memory headroom. Required hosted checks, exact integrated source identity, and physical-device native execution remain separate gates. No passing local subset is merge or release approval.
