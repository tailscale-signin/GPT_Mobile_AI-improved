# Local qualification scopes

These receipts qualify the stated source behavior. They do not qualify a complete
Android binary, physical device, provider execution or release. Test output logs
retain their observed content with a single final newline. No supplied private
diagnostic capture is included.

## Observed checks

| Scope | Fixed source | Negative control |
| --- | --- | --- |
| Issue inventory progress | 8 tests passed | Prior production owner: 5 failures in 8 tests |
| Diagnostic projection/redaction and catalog canonicalization | 26 tests passed | Prior source: 8 failures in 26 tests |
| Retained nested-string character budget | Included in the preceding 26 | Disconnect only budget charging: exactly 2 failures |
| CI selector policy | 25 tests passed | Existing policy failure controls remain intact |
| Android production/unit compiler admission | Not admitted | Verified RAM/cgroup headroom unavailable; guards unchanged |

The progress runner compiles the whole progress owner and its progress/query
collaborators, with exact declared data/classifier/payload/digest slices. Unrelated
search, replanning and CI reuse ports throw if entered. The discovery runner
compiles complete diagnostic files and the archive codec, plus exact catalog
definition/candidate/normalization and validation declarations. It does not
compile the full catalog executor. Receipts identify every parent source digest,
slice and boundary.

`ProgressiveToolCatalogRecoveryTest` and the new real Room-to-ZIP export case in
`DiagnosticDatabaseSourceTest` use the complete Android test runtime in hosted CI.
Those integration cases are not counted among the portable tests above.

## Reproduction

Use JDK 21 and the repository's pinned Kotlin 2.4.20, serialization 1.11.0,
coroutines 1.11.0 and JUnit 4.13.2 dependencies. Provide their directory explicitly;
the runners do not fetch dependencies or alter the repository.

```bash
python3 issue-progress-evidence/run.py --repo /absolute/checkout --deps /absolute/jars --out /absolute/results/progress
python3 issue-progress-evidence/run.py --repo /absolute/checkout --deps /absolute/jars --out /absolute/results/progress-before --baseline-progress 8be2fb0298c038efd6ac506fda2bc6568310f4fe
python3 tool-contract-validation/run.py --repo /absolute/checkout --tools /absolute/jars --out /absolute/results/contracts
python3 tool-contract-validation/run.py --repo /absolute/checkout --tools /absolute/jars --out /absolute/results/contracts-before --baseline --baseline-ref 8be2fb0298c038efd6ac506fda2bc6568310f4fe
python3 tool-contract-validation/run-budget-negative.py --repo /absolute/checkout --tools /absolute/jars --out /absolute/results/budget-negative
```

The three negative controls are expected to exit unsuccessfully with assertion
failures after successful compilation. An inability to compile is not the expected
negative result. These commands should run from this evidence directory; output
directories must be separate from the checkout and each other.
