# Thirty-item implementation evidence

The [task ledger](../../intelligence-audit-30-2026-12-05-task.json) maps all thirty
recommendations to production source and named tests. Each receipt identifies
the actual tested source and environment. A historical pass does not qualify a
later changed source tree.

## Integration follow-up

`combined-followup-evidence-index.json` records SHA-256 hashes of the copied
receipts, test logs and original host recipes. Those files are preserved byte
for byte; absolute local paths identify the original execution layout, not an
external dependency that the application or CI needs to access.

| Evidence | Scope |
| --- | --- |
| `second-hosted-unit-failures.json` | Exact befe PR checkout and 18,398-test hosted run, its two failures and uploaded artifact identities. Artifact hashes are log-reported; those archives were not downloaded for this follow-up. |
| `second-recovery-receipt.json` and manifests | Current recovery object, selected exact lifecycle functions and both unchanged failing methods: 32 passing tests. Earlier compiling recovery code fails the two original methods and two new controls. Unrelated Android and persistence paths are explicitly unexercised. |
| `receipt-value-semantics.json` | Complete production ledger/snapshot and six complete tests, without source slices or boundary ports. The original snapshot implementation fails the new equality test. |
| `pocket-completion-receipt.json` and handoff | Nine complete focused classes and actual capture/worker/engine/aligner code: 107 passing tests. The receipt lists Android model-store and native-loading ports. |
| `pocket-completion-control-receipt.json` | Removing only the final capture-to-engine completion handoff compiles and fails five of eight completion tests. |
| `pocket-completion-ktlint.json` | Verified pinned CLI validation of seven changed files, including the receipt ledger pair. |
| `native-complete-source-qualification.json` and observations | Real CPU JNI replay: 28 whole sources, 104 planned crops, all 54 public crops directly aligned. 3 generated crop rejections remain visible and reference 1 separately executed complete-source alignments with 1 rejected wrong-word controls. |
| `native-receipt-validation.json` | Nineteen receipt-validator tests with 91 subcases; deliberately disconnected complete-source admission and external source binding produce their expected failures. |
| `historical-native-before-concurrent-*` | Prior retry-endpoint source and acoustic observations. They preserve the original 104 initial attempts for comparison; they do not qualify the final combined source. |

The host recipes retain their original source/cache locations and are historical
execution records. To repeat a host scope elsewhere, supply the same verified
toolchain and declared boundary ports, then verify every source hash. They are
not invoked as production code or substitutes for the normal Android test graph.

Real native acoustic observations are recorded separately from receipt-validator
tests and caption-worker behavior. A complete-source refinement cannot relabel a
failed crop as aligned. Public recording crops remain direct positive gates;
only an eligible complete generated Pocket source can receive a separately
recorded full-source reconciliation and mandatory-word negative control.

No host record claims physical handset latency, calibrated acoustic boundary
accuracy or live-provider quality. Exact pushed-head checks, merged-main checks,
signed assets and release provenance supply publication qualification.
