# Diagnostics and recovery host qualification

Run `python run.py --repo <checkout> --tools <verified Kotlin/JUnit/serialization jars> --extra-tools <verified Gson and coroutines-test jars> --out <scratch-output>`.

The checked-in receipt records 28 passing focused tests under a 256 MiB JVM heap. The pipeline compiles complete production fragment/redaction/archive/heap/observer/grouping/backoff files and complete tests. It extracts unchanged AppLogEntry, diagnosticFields and Gateway observation declarations from their current Android owners; those owner files must retain the named boundaries. Platform getter, SQLite interface, storage entity, vault, logger and authority ports are explicit. DiagnosticDatabaseFields is compile checked, while the three new DiagnosticDatabaseSourceTest cases require the integrated Android/Room suite. No SQLite execution, provider, physical-device or full Gradle qualification is claimed.

Gson 2.14.0 and kotlinx-coroutines-test-jvm 1.11.0 were retrieved from their Maven Central artifact coordinates and verified against the repository Gradle verification metadata. Other dependencies reuse the previously verified Kotlin 2.4.20 / serialization 1.11.0 / JUnit 4.13.2 host toolchain. No dependencies or binaries are included here.
