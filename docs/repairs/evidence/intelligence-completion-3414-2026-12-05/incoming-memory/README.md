# Incoming Kotlin compiler memory integration

Incoming commit `9b023902d3caedc874ddd4235f80bb31acf740fb` raises the isolated
Debug unit compiler from 4,096 MiB heap / 1,024 MiB metaspace to 6,144 MiB heap /
768 MiB metaspace. Its unchanged 2,048 MiB reserve makes the required observed
RAM/cgroup headroom **8,960 MiB (9,395,240,960 bytes)**. Production compiler policy
is unchanged. The incoming diff affects five workflows and the unit-memory
adapter; it does not weaken the underlying memory observer.

## Hosted failure that supports the change

The prior `d6259e4acee530b5fd3f3d6bc023642f5373334a` Marketplace contracts job
145774948824, run 47552408031, failed in **Compile unit tests in a separate
process**. It started that phase at **13:33:09 EST on December 5, 2026** and failed
at **13:39:54 EST**. Its immediate unit preflight recorded 15,202,205,696 available
bytes, a 4 GiB heap, a 1 GiB metaspace cap, no swap, and SUFFICIENT admission. The
compiler subsequently reported heap exhaustion and insufficient memory to run
compilation. This is evidence of exhaustion within the admitted 4 GiB compiler
heap, not evidence of host memory admission failure.

That exact hosted observation exceeds the new 9,395,240,960-byte requirement.
Each future job must still produce its own sufficient observation. A larger
fixed heap is compatible with this captured runner, but successful compilation of
the full source at 6 GiB remains a hosted validation result, not a local claim.
Selected original log rows and the source URL are retained in
`hosted-failure-evidence.json`.

## Concrete integration gaps repaired

The immutable incoming commit reproduced eight failure records across four test
methods: stale unit budget expectations in three methods and the audit workflow
heap assertion in one method. The selected compile-boundary tests already
passed; no changes to those tests were necessary.

GenieX's enlarged isolated unit compiler had no immediate memory preflight.
An earlier production-phase measurement cannot establish headroom after that
process completes. Added the existing unit-memory check directly before the
GenieX unit compiler, retaining its receipt in
`build/geniex-validation/unit-memory.log`, covered by the existing always-uploaded
diagnostic directory. No admission status is rewritten, no reserve or limit is
reduced, and no retry begins after a failed memory check.

Updated the unit-memory tests to the measured 6,144 / 768 / 2,048 MiB policy while
retaining exact-threshold, one-byte-short cgroup, inherited ancestor, missing
observation, hidden ancestry, insufficient RAM, swap exclusion, and unchanged
production-policy checks. The old 7,168 MiB allowance now explicitly fails
admission. Updated the audit workflow's expected unit-compiler heap and corrected
the adapter's stale smaller-budget comment without changing adapter behavior.

## Validation

Command, run against both the archived incoming baseline and the integrated
working tree:

```text
python3 -m unittest scripts.tests.test_android_unit_compile_memory scripts.tests.test_android_compile_boundaries scripts.tests.test_delivery_pipeline.PipelineTest -v
```

| Qualification | Result |
| --- | --- |
| Exact incoming 9b baseline | 30 tests; 8 failure records across 4 methods |
| Repaired integrated source | 31 tests passed in 1.340 seconds |
| New guard regression over unchanged incoming workflows | 4 expected GenieX subcase failures |
| Whitespace/error check | `git diff --check` passed |

The new regression executes all five affected workflow step bodies using the
actual memory observer, CLI, retry policy and metrics wrapper. It substitutes
only host resource reads and the compiler executable. Across sufficient,
insufficient, unknown and compiler-failure cases, it verifies that an admission
receipt is retained, unknown/insufficient memory prevents dispatch, sufficient
memory dispatches once with the exact fixed heap/metaspace flags, and the original
compiler failure exits unchanged. It relies on each workflow's own pipefail
setting rather than supplying one in the test harness.

The negative control overlays the new test on unchanged incoming workflows;
both insufficient and unknown memory then incorrectly reach the stub compiler,
and both successful-admission scenarios lack the required receipt. The log
retains all four failures. `baseline/` has been restored to the original incoming
test file after this experiment; `missing-guard-overlay-test.py` preserves the
test overlay for reproduction.

Evidence: `baseline-tests.log`, `fixed-tests.log`,
`geniex-missing-guard-negative-control.log`, `hosted-failure-evidence.json` and
`receipt.json`. The receipt hashes the repaired files and logs. No Android build
was started locally; full hosted compilation, tests and release gates remain
required. No commits, pushes, workflow reruns or publication mutations were made
by this review/repair task.
