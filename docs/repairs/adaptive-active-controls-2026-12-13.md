# Active intelligence controls: bounded implementation and qualification

Isolated implementation commit before parent integration: `7660bfba6e18da98f437c58fec591f4ce594dcf6`.
Base: `2ea5869e93bef085a0e321c9971ed03ab6f1f36d`.
Isolated branch: `repair/adaptive-active-controls-20261212`.

## Implemented route

Finish now and Think deeper are wired from the active chat row through ChatViewModel, AgentRunCoordinator, a persisted encrypted accepted revision, the actual AgentRunner safe boundary, the original metered provider session, and the existing output/answer validation wrappers.

Availability requires the accepted launch roster to contain exactly the original profile, a persisted STANDARD conversation with that single active profile, a supported synchronous HTTP adapter, the complete metered wrapper chain, and an unrestricted prose output contract. The accepted roster is populated before provider-wait filtering. Availability does not depend on the number of jobs still running. Current conversation mode/profile, privacy, original request authority, task/message/fence and ownership are revalidated. The output validator must retain its original visible draft through its existing fenced replacement owner.

GitHub, Research, Combined, Gateway/LLAMA, FREE/queued providers, opaque/native tools, strict output contracts, provider-wait and memory-resume paths, temporary/private chats, and multi-profile launches do not expose these actions. The Instant–Pro composer remains a future-admission preference; these actions own a particular existing execution.

## Behavior

- Every request binds run, chat, user message, assistant message, profile, ownership fence and exact expected revision. Encrypted storage uses first-write absence and subsequent exact prior-digest compare-and-set. Stale taps, duplicates, retirement during a suspended write and privacy/authority changes cannot activate another run.
- Finish now waits until the current provider/tool batch retires. It does not interrupt a mutation or replay a call. It may request one no-tools explanation from existing evidence if the original allowance permits it. Its terminal report remains PARTIAL with checkpoint/unfinished obligations retained; the tap never certifies accepted-work completion.
- Think deeper waits for the original validated complete answer, then makes at most one additional no-tools physical provider attempt through the original metered profile and its original owner. The child physical-request budget also charges an inherited request owner and clips its deadline; existing rounds, total tokens, output/context limits, spend and original deadline remain in force. Added prompt tokens are included in accounting. No continuation, repair writer, automatic source read or new tool selection may be introduced by the optional review.
- Required unread saved-page evidence, restored calls and unknown mutation outcomes block completion. The guard also covers exhausted-round and oversized-answer refusals. The original checkpoint is retained instead of silently closing its obligations.
- Successful optional review uses the existing ordinary completion boundary and records REVIEW_COMPLETED. Provider/budget/truncation refusal preserves the already validated original answer with REVIEW_DECLINED. Timeout during the optional review records the declined revision and retains the original answer status without a new request or checkpoint.finish. A lost authority or unresolved original obligation cannot be promoted to success.
- The generic outer timeout of an ordinary run without a retained validated optional-review original remains unchanged. This does not qualify all timeout/partial-delivery acceptance behavior.

## Executed verification

| Verification | Result | Scope |
| --- | --- | --- |
| Exact production control, output wrapper, answer wrapper, prompt and request-budget sources | 22/22 passed | Controlled provider/semantic/Android ports; real wrapper guards and output checks |
| Exact extracted AgentRunner boundary, preparation, ordinary completion and timeout blocks | 12/12 passed | Controlled surrounding loop-state, provider collection, saved-page, transport and checkpoint ports |
| Independent peer execution of those same runner blocks | 12/12 passed | Repeats the preceding cases; not additional unique coverage |
| Remove exact owner guard | 1/22 fails as expected | Stale identity/revision regression detects it |
| Bypass bounded wrapper path | 1/22 fails as expected | Truncated optional review attempts forbidden continuation |
| Remove required-page boundary predicate | 2/12 fail as expected | Exhausted-round and oversized-original cases detect improper completion |
| Restore ordinary automatic preparation for a control round | 9/12 fail as expected | Actual executeLoopRound routing is exercised |
| Kotlin formatting | Passed | All 22 owned Kotlin files |
| Full owned patch whitespace check against recorded base | Passed | All 23 staged paths, including new files |

All four negative variants compiled successfully before producing their expected test failures. They modify only copied harness inputs; production files were not altered by the negative runs. Text logs have exactly one final LF. JSON receipts retain verbatim test stdout, source hashes, dependency hashes and declared ports/exclusions. These suites overlap in behavior and must not be added as unique production coverage.

## Explicitly unqualified

The full Android build and DEX size, complete AgentRunner/tool-batch/coordinator scheduling, actual network transport, Compose/device interaction and Room/SecretVault integration have not been executed in this host qualification. The nine full AgentRunner integration tests, four Room revision tests and two new InvocationLedger tests are committed for the Android/hosted test environment; they are not reported as passed here. Source review traced the real PlatformTimeout physical-request admission, but the runner harness uses controlled transport ports.

The existing Android compiler memory/admission gate was not bypassed. No release-scope, architecture status, source inventory, acceptance ledger or generated file is changed by this commit. Universal items 3/4, the complete 15-item adaptive acceptance set and signed publication remain unqualified. The source implements the supported route; this evidence is not an Android/device or final release acceptance claim.

## Reproduction

Use the repository checkout and the exact compiler/runtime dependencies identified in the receipts:

```sh
python qualify.py REPOSITORY DEPENDENCY_DIRECTORY OUTPUT_DIRECTORY
python qualify_runner.py REPOSITORY DEPENDENCY_DIRECTORY OUTPUT_DIRECTORY
```

The optional fourth argument selects the recorded negative variant. The wrapper variants are `ignore_owner` and `bypass_control_round`; runner variants are `ignore_pending_pages` and `automatic_preparation`. No jars or compiled classes are included in this evidence bundle.

Retained evidence and both reproduction scripts are in
[`evidence/adaptive-active-controls-2026-12-13`](evidence/adaptive-active-controls-2026-12-13/).
