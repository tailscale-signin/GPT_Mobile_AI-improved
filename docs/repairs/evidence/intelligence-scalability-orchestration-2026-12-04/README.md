# Orchestration source-bound host verification

Run from any location with a JDK and the dependency directory used by the recorded compiler command:

```sh
python3 docs/repairs/evidence/intelligence-scalability-orchestration-2026-12-04/build.py \
  --repo /absolute/path/to/checkout \
  --deps /absolute/path/to/kotlin-tools \
  --out /absolute/path/to/temporary-output
```

Required jars are Kotlin compiler/stdlib/script-runtime/reflect and serialization compiler plugin 2.4.20; kotlinx serialization core/json and coroutines core/test 1.11.0; annotations 26.0.2; JUnit 4.13.2; and Hamcrest 1.3. `build.py` lists their exact filenames. The default output is a new temporary directory.

`manifest.json` records every production/test source hash, exact declaration slices, and explicit environment-port hashes. `compile.log` and `junit.log` record the compiler and JUnit outcomes. The harness copies the selected current sources before compilation; it does not use handwritten substitutes for the changed checkpoint, journal, research index/store, replay preparation or compaction implementations.

The Android file boundary uses a declared JVM fsync/rename port, and the runner port executes JUnit without an Android runtime. Surrounding heap/retry and unrelated UI, transport and research-corpus boundaries are identified in the manifest and repair note. The real Android and integrated release gates remain separate.
