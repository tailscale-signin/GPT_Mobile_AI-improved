# Memory wait host qualification

This receipt covers the complete production `JavaHeapWorkGate`, `IntelligenceMemoryPressure`, `IntelligencePreparationMemory`, `DiagnosticExportMemory`, and `LocalMemoryWait` source files and the complete three test classes named in the receipt. The host run passes 12 JUnit tests with Kotlin 2.4.20. No production function or test body is extracted, truncated, or rewritten.

The three explicitly listed host ports replace only dependency types: captured authority/context, `MessageV2`, and the checkpoint type held by a coroutine context. They do **not** exercise real authority validation, Room persistence, physical tool ownership, the Android lifecycle, or the full MessageV2 serialized schema. Their exact bytes and every compiled source/test file are SHA-256 bound in `receipt.json`. The wider changed file list is also hashed but is explicitly **not** claimed as compiled by this receipt.

Run from any directory with the repository's checksum-verified dependency jars (Kotlin/compiler/plugin 2.4.20, coroutines 1.11.0, serialization 1.11.0, JUnit 4.13.2, Hamcrest 1.3, annotations):

```bash
python3 docs/repairs/evidence/diagnostic-intelligence-2026-12-05/memory-host/run.py --tools /path/to/verified-jars --output /tmp/memory-host-result
```

The runner rejects the wrong compiler version and excludes ktlint's bundled compiler. The unmodified repository Gradle memory guard remains in force; these host tests are a focused supplement, not a substitute for `Required verification`, the Android unit suites, or compatible-device memory/native qualification.

Full Android regression classes added or extended by this work cover durable same-owner claims/restarts, cancellation, authority/input/deadline changes, malformed wait payloads, storage failures, genuine provider preflight after a memory wake, typed propagation through terminal/API/output continuation boundaries, no terminal failure on durable pause, exact journal hashes and unknown-write fences, shared physical read retention, and portable-backup quarantine. Those classes must be run by the full build pipeline.

Automatic memory continuation is deliberately refused with concrete retained reasons for Combined stages, Research stages, unsupported tool checkpoint owners, remote jobs/commands, or a previously known uncertain remote outcome. These remain typed local resource failures with `REVIEW_SAVED_RECOVERY` or `RECONCILE_TOOL_RECEIPTS`, never an advertised automatic wake. A successful memory wait uses the existing wait table and WorkManager worker, keeps `decision=null`, and does not establish provider request replay permission.
