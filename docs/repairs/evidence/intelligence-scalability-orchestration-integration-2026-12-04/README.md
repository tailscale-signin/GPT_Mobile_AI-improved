# Source-bound Android integration test evidence

Run the harness from an integrated checkout:

    python3 docs/repairs/evidence/intelligence-scalability-orchestration-integration-2026-12-04/build.py \
      --repo /absolute/path/to/checkout \
      --deps /absolute/path/to/kotlin-tools \
      --out /absolute/path/to/output

The optional --contracts argument selects the directory containing the latest
canonical tool-schema-v1.json when the integrating checkout already has newer
shared fixtures. It never modifies that resource. The recorded run used 32 rows.

Dependencies are Kotlin compiler/stdlib/script-runtime/reflect 2.4.20,
serialization compiler plugin 2.4.20, kotlinx serialization core/json JVM 1.11.0,
coroutines core/test JVM 1.11.0, annotations 26.0.2, JUnit 4.13.2 and Hamcrest 1.3.
The compiler's Java heap is capped at 750 MiB; the test JVM at 500 MiB.

The harness compiles complete changed production implementations, existing
regressions, and full native execution schema declarations, with exact source
and generated-slice hashes in manifest.json. Additional environment ports are
identified by name/hash and description. They include an AtomicFile JVM
implementation with real fsync/atomic rename, a JUnit runner alias for Android
annotations, inert diagnostics recording and unexercised HTTP/constructor
boundaries. The native schema test compiles the exact source declaration; it
does not execute a native HTTP client.

The full AgentRunner regression remains for Android CI. The manifest expressly
lists it as unexecuted here. A source hash for AgentRunner represents its replay
log-gate declaration slice and does not claim complete runner compilation.

The recorded result is **180 passing JUnit tests**, including all shared fixture
rows within their JUnit test method, plus successful ktlint and diff checks.
No live credential, paid request or remote mutation is used.
