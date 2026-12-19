# JVM index bound diagnostics

## Scope and ownership

Repository: `tailscale-signin/GPT_Mobile_AI-improved`.
Base: `cd01e10b791844e94d66e092f46dc73291a98efa` from `release-qualification-published-20261212`.
Working branch: `jvm-index-diagnostics-20261213`.
Intent: identify the exact rejected JVM table on the next real CI build, without changing admission limits or claiming that the production index now fits.

The observed predecessor PR Validation run `49065553294`, job `150927041696`, failed during `:app:writeJvmCallIndex` with `Invalid compact JVM bounds`. The retained current and earlier validation artifacts contain no rejected index, compiled class inventory or table counts. The producer removes its temporary candidate after rejection. The earlier 284,650,296-byte JSON failure does not identify which current compact table exceeds its limit.

The large-repository production qualification therefore remains **unresolved**. This change makes its next rejection actionable.

## Preserved bounds and diagnostics

| Table | Unchanged maximum entries |
| --- | ---: |
| `symbol_owners` | 300,000 |
| `symbol_signatures` | 1,550,000 |
| `symbols` | 1,550,000 |
| `methods` | 350,000 |
| `invocations` | 1,200,000 |
| `classes` | 100,000 |

Every failed table is named with its actual count and effective configured bound. A non-list container is distinguished from a count overflow without rendering its contents. The existing `Invalid compact JVM bounds` exception prefix remains stable, and the error remains a `ValueError` for existing consumers.

The producer now checks the three invariant source-row counts before allocating its unique symbol maps. This is an earlier application of the same limits: lossless packing cannot reduce the number of methods, invocations or classes. The three derived symbol-table counts are explicitly `NOT_BUILT` at this point. Their sizes are not estimated. Once packed, all six table bounds are checked before reference expansion as before.

No rows or edges are dropped. Identity, duplicate, reference, parent, unique-symbol expansion and final 128 MiB JSON checks remain unchanged. Schema compatibility and source/run validation remain unchanged.

## Retained failure metadata

A table-bound rejection writes `app/build/reports/jvm-call-index-diagnostic.json`, a separate atomic metadata file capped at 4 KiB. It records fixed table names, counts, limits, admission phase and validated commit/analyzed/tree/run/attempt fields. Unknown or invalid identities are null and the binding is marked incomplete. It contains no symbols, source paths or source text.

The existing validation-log upload retains this exact diagnostic path even when compilation fails. The success-only canonical index artifact remains separate. A new producer invocation clears an earlier diagnostic before extraction, and a new writer attempt clears it before admission. A later failure replaces it with the current identity; a successful write leaves no failure sidecar.

The last complete index is unchanged on rejection. Failure still exits before success messages or GitHub source-index outputs. If disk I/O prevents retaining the diagnostic, the original detailed bound error remains visible and publication still fails.

## Validation

The final run executed 33 tests: **32 passed and one conditional JaCoCo execution case skipped**. CI policy and whitespace checks passed. The independent review also ran all 15 wire/diagnostic cases successfully; that is an overlapping subset.

The focused tests exercise each of the six overflows independently, simultaneous overflows, malformed containers, source-row preflight before key parsing, unknown derived counts, source/run rebinding, metadata redaction/size, stale-report cleanup, preservation of complete output, and diagnostic I/O failure without success output. Existing real Java/Kotlin compiler and provenance fixtures continue to check direct and virtual reverse impact, generated origins, partial source visibility, runtime-report identity and compact round trips.

Reproduce with the selected verified ASM and Kotlin compiler jars:

```bash
JVM_GRAPH_ASM=/path/to/asm.jar \
JVM_GRAPH_KOTLIN_CLASSPATH=/path/to/kotlin-jars \
python -S -m unittest discover -s scripts/tests -p 'test_jvm*.py' -v
python scripts/check_ci_policy.py
git diff --check
```

The source-bound receipt and logs are retained in `docs/repairs/evidence/jvm-index-bound-diagnostics-2026-12-13/`. The real JaCoCo execution case requires its agent and CLI; fixture report validation is not a substitute for that execution. Full repository compilation, the actual large index, current-head CI, shared inventory regeneration and the canonical integrated host gate remain separate qualifications.
