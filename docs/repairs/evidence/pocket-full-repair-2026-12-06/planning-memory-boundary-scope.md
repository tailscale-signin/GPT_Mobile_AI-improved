# Planning memory boundary: issue #3318

## Source review

The issue reports `JavaHeapWorkDeferred` as `APP_ERROR`, with stage `planning`,
`dispatched=false`, no recovery allowance, and capture site `AGENT_ROUND_CATCH`.
`AgentRunner.prepareReplay` uses `JavaHeapWorkGate.run("tool_replay")` before
`collectRound` marks its provider invocation started. The round's generic catch
previously classified that typed local resource pause as a terminal application
failure instead of allowing the existing memory-wait owner to receive it.

The repair rethrows a recognized memory deferral only while
`invocationStarted=false`. After invocation begins, the existing failure
classification and uncertainty boundary remain active. `memoryDeferred` follows
bounded exception causes, so wrappers retain the original exception and its
typed memory requirement. Source review of the outer run/repository paths and
`AgentRunCoordinator.failRun` found the existing deferral owner: it drains
checkpoints, saves the current message, and requests `deferMemory`; this catch
change adds no request replay grant.

The first two new `AgentRunnerFailureBoundaryTest` cases exercise the intended
whole-runner boundaries: actual replay memory refusal after round initialization
with zero provider calls, and memory failure after partial provider output with
one request and replay explicitly denied. The headroom override is restored in
`finally`. No correctness blocker was found in read-only peer review.

## Executed host evidence

`planning-memory-boundary-host.py` compiles the **exact unmodified catch body**
from `AgentRunner.collectRound` inside a controlled flow owner. It also compiles
the complete production `JavaHeapWorkGate`, `HeapReservations`, memory-pressure
and preparation policies, diagnostic memory sampling, `ErrorClassification`,
network-failure classifier, provider-contract classifier, and exact memory-cause,
tool-classification and Gateway-uncertainty helpers.

Seven behavioral cases passed against the current catch:

1. Real zero-headroom replay admission propagates the typed resource pause before
   provider entry, retains its authority and resource measurements, and releases
   all reservations.
2. A wrapped memory cause propagates the original exception unchanged.
3. Successful preparation releases capacity and invokes the provider once.
4. Direct and wrapped post-invocation memory failures retain partial output,
   become `PROVIDER_INVOCATION_FAILED`, deny replay/retry/continuation, and do not
   fabricate `dispatched=false`.
5. A memory cause cannot erase an uncertain Gateway outcome after invocation.
6. An unrelated preparation exception remains an undispatched application failure.
7. Cancellation and fatal errors retain their outer ownership.

Against intake revision `3a45e9e61682704f2ea4fcb0f8bd3f81755d3910`, the same
fixture compiled, ran all seven cases, and failed the two pre-invocation memory
propagation cases. The remaining five passed. This negative control detects the
reported terminalization defect while exercising the unchanged post-invocation
behavior.

This fixture does not compile or run the entire `AgentRunner`, the two new
whole-runner tests, the durable checkpoint/coordinator scheduler, or an Android
provider. Those remain CI/integration qualification. The controlled owner supplies
the upstream preparation/invocation transitions and event collection. Typed
backend rejection adapters, platform exception types and incident persistence
are explicit ports. The existing Android `ThreadDeath` catch is retained; the
host wrapper/test alone suppress JDK 21's deprecation of that API. Neither the
catch body nor the production tests are changed by the harness.

Sources, slices, ports, harness and dependency hashes are retained in
`planning-memory-current-receipt.json` and
`planning-memory-baseline-receipt.json`. Every jar is checked against the
repository's Gradle verification metadata. Compiler and JUnit logs accompany
both receipts.

## Reproduction

```bash
python docs/repairs/evidence/pocket-full-repair-2026-12-06/planning-memory-boundary-host.py \
  --tools "$HOST_JARS" --output "$HOST_OUTPUT/planning-memory-current"

python docs/repairs/evidence/pocket-full-repair-2026-12-06/planning-memory-boundary-host.py \
  --tools "$HOST_JARS" --output "$HOST_OUTPUT/planning-memory-baseline" \
  --baseline 3a45e9e61682704f2ea4fcb0f8bd3f81755d3910
```

The baseline command is expected to exit nonzero after successful compilation
and two regression failures. No network request or native provider is exercised.
