# Instant–Pro private helper contracts and routing

Date: 2026-12-20. PR #2651, `feature/windows-native-benchmark-kit`.
Starting source was `6dd14732fda3368ea3b8f569d1341f8d549bce14`; the final host
receipts below identify `4742f8577974a0333beefe67b081aa897138d588` plus exact
working-tree file hashes. They describe the tested files, not an Android build
or permission to merge a later revision.

## Changes

- **IP22:** Ordinary and benchmark helpers receive a private role/output
  contract. Original profile, project and answer-only instructions are JSON
  source data. `IntelligenceHelperMessages` constructs fresh messages from the
  selected `effectiveContent()`, so active revisions, attachments, reasoning,
  timeline/tool artifacts and stale source metadata cannot restore active
  instructions. Original local-only privacy restrictions travel separately
  to the existing dispatch guard.
- **IP23:** A fresh exact global OpenRouter model capability can select a
  closed native planner/reviewer schema. Review schemas bind both immutable
  packet digests. Private schemas require compatible serving hosts. Missing,
  stale, unresolved, custom-endpoint and unsupported capabilities remain typed
  prompt-validated fallbacks. Final public answer schemas do not leak into
  private JSON roles. This does not qualify every provider/host.
- **IP24–26:** Existing typed outcomes, checkpoint ownership, bounded
  digest validation, single shared-budget JSON syntax repair and honest
  correction-without-recheck status remain the execution owners. No new
  multi-stage claim-verification architecture was added.
- **IP27:** Bare coordinated fact subjects such as salt and pepper and short
  work titles retain the existing direct-response path. Explicit explanation,
  multiple questions, ambiguity and consequential requests keep their guards.
- **IP35:** Allowed explicit OpenRouter sessions on automatic latency/price
  routes are scoped to model, mode, objective, endpoint and effective routing
  controls. Privacy/session suppression and manual routing precedence remain
  unchanged. Omission of `session_id` alone is not treated as proof that a
  provider discarded implicit affinity. The provider documents both mechanisms
  in its [prompt-caching guide](https://openrouter.ai/docs/guides/best-practices/prompt-caching).

## Verification

| Host suite | Result | Evidence |
|---|---|---|
| Workflow, policy, retry/restore, helper projection, actual message revision/attachment behavior and source-exact repository projection expressions | 228 tests passed; inputs unchanged | [workflow receipt](evidence/instant-pro-advisory-contract-2026-12-20/workflow/receipt.json) |
| Profile reasoning, schema selection, provider serialization and automatic routing affinity | 149 tests passed; compile and test exits 0 | [profile receipt](evidence/instant-pro-advisory-contract-2026-12-20/profile/receipt.json) |
| Independent rehash of all profile whole-file owners, declaration sources and runner | All unchanged | [source check](evidence/instant-pro-advisory-contract-2026-12-20/profile/post-run-source-check.json) |

Both runners verify dependency JARs against Gradle's pinned verification
metadata. The workflow runner compiles actual `MessageV2`, `ChatAttachment`,
`ConversationTurn` and helper projection; unused Android annotations and
nested transport containers are explicit fixture boundaries. Its repository
fixture compiles the two actual projection expressions, not the entire
Android repository. The profile suite likewise identifies every whole owner,
source slice and shape-only port.

An earlier concurrent workflow compiler was externally killed with exit -9
before tests. It did not qualify anything. The preserved sequential retry
produced the 228-test passing receipt above. A prior salt-and-pepper regression
was reproduced and corrected before that passing run.

Full Android compilation, installed-APK/device behavior, paid live-provider
quality, latency, serving-host affinity and held-out improvements were not
observed by these host tests. Subsequent integration/IP28 edits to the shared
repository or helper projection require a new affected-source receipt; the
archived hashes must not be relabeled as evidence for later bytes.
