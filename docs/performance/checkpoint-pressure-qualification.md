# Checkpoint and pressure qualification

The checkpoint changes have host behavioral coverage. Same-device allocation,
frame-latency and sustained-runtime improvement remain **NOT_QUALIFIED** until a
bound physical-device run is retained. A cache-hit count or a shorter host test
does not establish an Android performance gain.

## Existing measurement owners

- `app`'s `benchmarkOptimized` build type inherits release R8/resource settings,
  is non-debuggable and uses the profileable benchmark manifest. The unminified
  `benchmark` type remains for profile collection. Record the actual variant,
  signing certificate and installed APK/split hashes in every comparison.
- `FrameTimingRecorder` installs and removes `Window` frame-metrics listeners
  through `AppLogRecorder`'s Activity callbacks. Its periodic records include
  deadline source, callback losses, histogram bounds, window identity, process
  memory/GC observations and sampled operation coverage. A lifecycle gap or a
  dropped callback is missing coverage, not a zero-latency sample.
- `GitHubEvidencePhase` keeps monotonic duration, completion and the actual cache
  outcome. Production owners also open the existing `CombinedOperationTrace`
  async slices named `github_evidence_<phase>` and
  `protected_checkpoint_<phase>`. Trace names contain fixed phase names only;
  source text, arguments, decrypted bodies and credentials are excluded.
- `CombinedOperationTrace` records enabled platform traces and bounded sampled
  operation coverage for frame windows. Its duration threshold and truncation
  flags must accompany any analysis. It observes overlap, not exclusive cause.
- `LocalRuntimeBenchmarkSuite`, `BenchmarkResourceRecorder` and
  `RuntimeReleaseGates` own cold/warm and sustained native-runtime observations.
  Keep actual model/backend/device/driver identity distinct from package
  availability or a requested backend.

## Controlled device procedure

1. Choose a reviewed baseline source revision and the candidate revision. Use the
   same physical device, OS/firmware, runtime flavor, model checksum, saved
   inference profile, task contract and diagnostics settings. Freeze the test
   input and its source generation. Record network and thermal conditions and
   distinguish cold from warm runs.
2. Build and install the exact `benchmarkOptimized` artifact using the existing
   Android pipeline. Bind installed identity before measurement with
   `scripts/qualify_device_performance.py --capture-before <receipt>
   --expected-apk <built-universal-apk>`. Use the existing
   `scripts/baseline_profiles.py measure-optimized --runtime <legacy-or-geniex>
   --output <new-directory>` for the optimized macrobenchmark fixture. These
   commands require the prepared device and build artifacts.
3. For the checkpoint workload, retain one authorized encrypted receipt generation
   large enough to exercise multiple chunks. Measure sequential reopen, a burst
   of concurrent reopen calls, a changed generation and publication of a terminal
   answer. Include an actual canceled writer and an authorization change while
   a reader is queued. Record exact fixture bytes and receipt counts without
   exporting their private contents.
4. Capture a system trace containing the app's async sections and actual frame
   metrics. In a separate matched run, use sampled Java/Kotlin allocation capture
   to identify allocating call stacks. Record profiler version, sampling mode,
   interval, recording duration and lost samples. Preserve instrumented and
   uninstrumented runs separately; allocation capture itself changes runtime
   work. Do not infer an allocating stack from concurrent GC totals.
5. Repeat each workload in alternating baseline/candidate order. Report complete
   sample counts, distributions and paired differences for phase duration,
   allocation bytes/counts, decrypt/parse invocation counts, frame latency,
   deadline misses and callback coverage. GC duration, GC pause duration and
   process heap deltas are different observations. Nested phase durations must
   not be summed as disjoint wall time.
6. Exercise normal, constrained and emergency heap bands with a bounded workload.
   Confirm new Research admissions stay at or below the accepted ceiling; active
   work retains its permit; completion remains ahead of queued discovery; capacity
   recovers after pressure clears. Verify the original profile, cloud cap,
   reserved charges, accepted deadline and task criteria are unchanged.
7. Bind the fresh benchmark output and post-run identity with
   `scripts/qualify_device_performance.py --before-identity <receipt>
   --measurements <fresh-output-directory> --output <candidate-receipt>`.
   Qualification additionally needs a compatible reviewed baseline under
   `docs/implementation/performance-baselines`. Missing identity, hardware,
   measurements or baseline must retain `NOT_QUALIFIED`.

## Behavioral evidence and promotion

`diagnostic_evidence_host.py` executes whole checkpoint codecs/readers and the
phase/cache owner. `checkpoint_coalescing_host.py` executes the whole writer and
shared gate; its immutable baseline option reproduces the lost-cancellation
flush bug. `research_runtime_host.py` executes root policy, budget, physical
admission and scheduler behavior. Each runner retains its source/dependency
hashes and states its excluded Android boundaries.

The repaired behavior is independently required: one valid generation can be
reused without skipping current ciphertext/authorization checks; a canceled
writer cannot report a durable drain; terminal publication remains fenced; a
pressure callback may discard derived cache entries but cannot delete evidence
or reset accepted authority. A performance claim additionally needs measured
same-device improvement with preserved behavioral results. Host success never
promotes device, native backend, physical UI or process-death qualification.
