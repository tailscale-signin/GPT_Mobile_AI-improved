# Instant–Pro source delivery and answer timing

Repository: `tailscale-signin/GPT_Mobile_AI-improved`, draft PR #2651,
`feature/windows-native-benchmark-kit`. The task checkpoint records the initial
reviewed head and authorization. Concurrent commits through `4742f8577974a0333beefe67b081aa897138d588`
were incorporated without replacing their changes.

## Changes

- Keep each selected search source's URL identity, captured-content digest,
  complete selected spans and exact rendered record together. Separate observed
  preview/fetched-body completeness from coverage of retained text and selected-span
  identity. Unknown capture completeness stays unknown. Discovery-only
  records have no supporting passage spans. Blank page bodies retain the existing
  preview fallback; partial text remains marked partial.
- Merge adjacent Pro evidence sentences with their original whitespace. An
  omission marker is reserved for a real gap, and its actual rendered size is
  included in the same excerpt limit.
- Carry the prepared manifest to public writer invocations. At the final
  serializer, compare complete records inside actual prompt-bearing fields.
  Metadata, schemas, detached URLs and text from separate messages cannot prove
  delivery. Changed negation, dates or truncated records remain unmatched.
- Retain bounded content-free observations per physical request. Request and
  manifest hashes, source/span identity, matched counts and omitted-attempt counts
  stay separate from HTTP body transmission. Serialization cannot prove factual
  accuracy, citation entailment or that a provider used a source. Private chats
  and private helper passes do not acquire this diagnostic trace.
- Measure retained-input-to-model-text, measured answer draw and terminal duration
  from the same run/process clock. Preserve invocation lineage and ownership
  fencing. Progress messages, error text, private review output, hidden format
  repairs and cross-process timestamps cannot become useful-answer latency.
  The first received primary draft is labeled as received model text; successful
  terminal timing is labeled as run completion. Only an independently linked draw
  establishes visible model-text delivery. Failed durations stay separate.

This work adds no multi-stage claim verifier and no new generation stop. It does
not change the selected model, grant tool permissions or claim that the latest
APK is faster or more accurate on a physical handset.

## Validation and limits

The search host suite exercises whole acquisition/compaction owners and eight
new final-serialization regressions. The timing harness executes the complete
production timing file, exact event declarations and 19 regression cases;
unrelated diagnostic payload types are explicit boundary ports. The canonical
`RequestDispatchContextTest` also covers per-attempt transmission state and
bounded receipt retention; its Android-module execution remains a hosted gate.

Source hashes in retained receipts identify the exact tested bytes. A host
receipt does not establish Android/Compose execution, live provider behavior,
APK installation, paid-provider costs or release publication. Required current
PR/main checks and the established signing/publication workflow remain mandatory.

The current source IDs bind writer records to their URL/content/span identities.
Renderer-level handling of bare citation labels is a separate tracked IP17
integration; this receipt does not infer it from the Sources picker.

The adjacent changes are documented in
`instant-pro-evidence-budget-deadline-2026-12-20.md` and
`instant-pro-provider-charges-2026-12-20.md`. Private helper isolation and
objective-bound host affinity are tracked by
`instant-pro-advisory-contract-2026-12-20-task.json`.
