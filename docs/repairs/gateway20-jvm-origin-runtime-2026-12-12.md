# JVM generated origins and observed runtime source mapping

## Scope

Repository: `tailscale-signin/GPT_Mobile_AI-improved`; parent draft PR: `#2651`.
Base branch: `feature/windows-native-benchmark-kit`.
Base commit: `822c45f13d36a2737d9d11a4a492002125c59a29`.
Working branch: `remaining-jvm-20261212`.

O08 now has a production owner for generated Java/Kotlin build origins in the
existing `writeJvmCallIndex` producer and compiler artifact ingestion. O10 now
has a production owner for measured JVM source-line execution in the same
revision-bound artifact. These changes do not establish Android process-death,
Windows, distributed-worker or release qualification.

## Generated source ownership

The Gradle task records executed generator task identities and declared inputs
and outputs. The Python producer admits generated `.java` and `.kt` files from
those output roots only when their tracked inputs and build definitions match
Git at the compiled commit. It retains the generated content's Git blob digest,
its owning build task and the committed input blobs. Shared generator input sets
are stored once, with references from their output files.

Paths that escape the repository, symlinks, dirty committed inputs, oversized
manifests and ambiguous output ownership are rejected or excluded. A generated
method is visible in a graph query only when every retained input is in the
current authorized manifest with the matching blob. Changing a build file or
schema invalidates cached compiler evidence even if the snapshot commit field
has not changed. The output records task ownership and tracked input coverage;
it does not claim a complete external processor/classpath provenance chain.

## Observed runtime source mapping

The bytecode reader emits exact debug line tables for each compiled JVM method.
After successful unit tests, the validation workflow adds fresh JaCoCo executed
instruction/branch lines to the existing compiler artifact. The producer checks
the report timestamp and session times against the current test invocation and
binds the observation to the existing analyzed commit, tree, workflow run and
attempt. The consumer checks those identities, the workflow/artifact digest and
source blobs before exposing observations.

The producer also retains SHA-256 digests of its compiled class files and
rechecks them before attaching the later runtime report. Recompilation or
generation at the same Git commit cannot silently rebind an earlier source
index to different runtime bytecode. The consumer checks the compiled-file
set digest carried by the runtime receipt.

`impact` can report measured source lines and their compiler-method mappings.
`diagnose` maps JVM stack frames using class, method, source filename and actual
compiler line tables, so overloads and invalid line numbers remain distinct.
Caller-supplied stack text remains explicitly unverified; independent workflow
coverage is the evidence of execution at the selected revision. Neither path
infers a runtime receiver or dynamic call edge from static calls or line coverage.
Missing coverage remains `NOT_OBSERVED`, and inaccessible generated inputs keep
their generated methods and runtime lines out of results.

## Integrated origin routes

The independent `build_origin` and `runtime_origin` routes merged at
`318c0d536` now use this same generated-task provenance and compiler line data.
Build lookup retains descriptors and build inputs even when debug positions are
absent. Runtime lookup requires an actual emitted line for the requested method;
a line that merely falls within its source file is insufficient. An overloaded
method is selected only when that line uniquely identifies its descriptor.

The CI run/job log identity remains separate from the compiler artifact's
workflow identity. `runtime_origin` labels the CI text as unverified and exposes
qualified JaCoCo coverage separately, including when those two workflows differ.
An output budget cannot split the build receipt, log identity or source identity
into apparently complete mappings. Unavailable/malformed artifacts fail closed,
and authorization is checked again after retrieval.

## Validation

Focused behavior coverage includes the existing compiler artifact/hierarchy
suite, affected-test selection, real javac/kotlinc fixtures, and the new producer
and consumer regressions. New regressions exercise exact source/attempt identity,
manifest cache invalidation, hidden inputs, source paths, stale reports/sessions,
legacy artifacts, overloads, the normal graph diagnostic entry point, and
post-retrieval authorization changes. A generated Java class was compiled and
executed, then a separate run with the real JaCoCo agent produced a report that
mapped its executed instructions back to its generated source and build inputs.

Commands:

```sh
PYTHONPATH=gateway python3 -m unittest discover -s gateway/tests -p 'test_gateway_jvm*.py' -v
PYTHONPATH=gateway python3 -m unittest discover -s gateway/tests -p 'test_gateway_affected_tests.py' -v
python3 -m unittest discover -s scripts/tests -p 'test_jvm_call_index.py' -v
python3 -m unittest discover -s scripts/tests -p 'test_jvm_provenance.py' -v
python3 scripts/check_ci_policy.py
python3 scripts/check_gateway_generation.py
```

The real compiler tests require `JVM_GRAPH_ASM` and Kotlin compiler availability.
The measured execution regression additionally requires `JVM_GRAPH_JACOCO_AGENT`
and `JVM_GRAPH_JACOCO_CLI`. Host verification used JDK 21, ASM 9.7.1, Kotlin
2.4.20 and JaCoCo 0.8.13. Test-only JaCoCo artifacts were checked against Maven
Central's published SHA-1 checksums; they are not added to the app dependencies.

Kotlin lint passes for the changed Gradle script. Full Android compilation and
the modified GitHub Actions workflow must still execute on the integrated head.
Generated repository references are refreshed once by the integration owner.
