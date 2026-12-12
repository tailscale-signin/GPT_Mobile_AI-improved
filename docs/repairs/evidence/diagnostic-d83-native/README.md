# Native request admission and diagnostic regressions

This patch addresses the native-path findings D01, D02, D09, D12 and D13 from the December 5 diagnostics audit, adds D17 behavioral regressions, and adds the capture-side app revision needed by D18. It is based on `d6259e4acee530b5fd3f3d6bc023642f5373334a`; integration owns the common execution-details contract and generated reference updates.

## Production changes

| Finding | Existing owner and change |
|---|---|
| D01 | `LiteRtLmAdapter` passes the complete frozen native envelope to `LocalNativeRequestAdmission` for each model message, discovered schema candidate, and native callback result before delivery. System instructions, retained history, current input, schemas, results, images, response schema, output allowance and future result reserve are charged together. A schema is bound only after this admission succeeds. The existing execution budget and physical dispatch boundary remain authoritative. |
| D02 | `LocalPromptSchemaPlanner` uses the existing GitHub lookup and operation intent owners to prefer a single applicable read action. When discovery is available, a supplied first-read contract can be phased with discovery and recovery; it never expands the upstream advertised set. A name-only discovery response tries one useful schema instead of appending every returned schema. Exact selected GitHub actions are projected through `GitHubActionSchema`; invalid projections do not fall back to a broader GitHub contract. |
| D09 | `PromptBudgets` accepts application-owned native content origins. The accepted request, mounted schemas, result replay and application continuation retain distinct component counts. `RequestDispatchContext` keeps rejected candidates separately from admitted request receipts. Rejected component and compaction collections are immutable snapshots. A separate latest receipt remains current after the first 64 retained candidates fill, and any earlier dispatch remains a sticky observation. Rejections are journaled with a physical round, candidate ordinal, prior-dispatch flag, hashes, authority, capacity provenance and complete budget. The journal event schema is 9; no raw prompt or tool arguments are added. |
| D12 | `LocalPromptToolBridge.projectResult` budgets the complete serialized result envelope, including control metadata and optional failure guidance. Names and selected actions take priority. Full original content and receipt detail remain on the retained observation. Essential unknown-outcome and authorization controls cannot be removed to fit optional metadata. Malformed native argument failures use that same projection path. Concurrent native result projections atomically spend the same remaining result allowance. |
| D13 | The existing `ProfileToolFailureKnowledge` owner now contains an instance-owned planning memory: at most 32 observations, expiring after 24 hours or a backward clock change. It stores hashes and a bounded component category. Its key includes task, retained context, connection/profile, runtime/template/capacity, output and remaining result allowances, base envelope size, current authority and exact current schema presentation plus repository/ref. It skips an unchanged failed candidate and tries another valid presentation. It supplies no source facts or execution grant and never resets budgets. Process restart discards these observations. |
| D18 | `RunDiagnosticJournal` captures a validated full `BuildConfig.APP_COMMIT` on each new event. Historical events without that field decode to `null`; export does not backfill a current revision. |

The native conversation's reusable callback now forwards to the current request executor. Its counters, remaining result allowance, transcript and admission closure therefore belong to the current request while the warm conversation and engine may still be reused.

## Focused host verification

`run.py` compiles source-bound owners with Kotlin 2.4.20, serialization/coroutines 1.11.0 and JUnit 4.13.2. Every receipt lists full source hashes, exact declaration slices, explicit boundary ports, compiler command and test command. It does not modify production files for negative controls. Retained console logs normalize trailing blank lines.

```bash
python3 docs/repairs/evidence/diagnostic-d83-native/run.py \
  --repo /path/to/repository \
  --tools /path/to/verified-kotlin-jars \
  --out /tmp/d83-native-fixed

# Each negative control is expected to return nonzero at its targeted assertion.
python3 docs/repairs/evidence/diagnostic-d83-native/run.py \
  --repo /path/to/repository --tools /path/to/verified-kotlin-jars \
  --out /tmp/d83-native-negative-origins --negative origins
```

The other independent mutations are `--negative envelope`, `--negative learning` and `--negative rejection_snapshot`. They respectively remove native input-origin accounting, bypass the complete result-envelope limit, disable failed-plan reuse, and remove the immutable rejected-budget snapshot. The full-envelope regression also checks an explicit old-planner counterexample: a continuation-only estimate fits, while the same schema with retained conversation, system instructions and result reserve is rejected.

The fixed host run executes 12 tests. The host suite uses the actual native admission owner, checked request admission, prompt budget attribution, bridge, schema selection, failure-memory owner, UTF-8 projection and physical dispatch boundary. The diagnostic sink is a passive in-memory port. Unused Combined, Research, provider-tokenizer and GitHub classification/execution paths throw if entered. This is not an Android, durable-storage, GitHub transport or handset qualification.

## Required hosted checks

The repository tests additionally exercise:

- `LiteRtLmAdapterTest.nameOnlyGitHubDiscoveryMountsOneReadAgainstTheComplete8192TokenEnvelope`: the actual adapter and fake local runtime receive a name-only GitHub catalog with a large retained metadata body, then dispatch a real fixture status read and finish within the 8,192-token budget. Only the compact model-facing result is charged; retained diagnostic bytes are not treated as dispatched prompt bytes.
- `LocalPromptSchemaPlannerTest`: typed lookup/action narrowing, ambiguous connection exclusion, complete-envelope admission, scope/contract/authority invalidation and expiration.
- `LocalNativeRequestAdmissionTest`: candidate planning does not consume a physical attempt; a rejected follow-up preserves an earlier dispatched round; revoked authority prevents another dispatch.
- `RequestDispatchContextTest`: rejection retention is bounded, content-free and separate from admitted receipts and whole-invocation unsent proofs.
- `RunDiagnosticJournalTest`: new events capture their own source revision and legacy events retain unknown revision.

The complete Android compile, unit-test and minified DEX method-size gates remain required. No local heap/headroom gate is weakened. Native token counts remain estimates under the existing uncertainty policy until a serving tokenizer is available; GPU/QNN prompt compliance still requires physical artifact qualification.
