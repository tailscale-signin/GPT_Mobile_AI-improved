# Source-bound qualification for diagnostic3414 completion

These are focused host results for the implementation described in
`docs/repairs/intelligence-completion-3414-2026-12-05.md`. Source SHA-256 values
identify the exact inputs. Whole production owners, exact declarations selected
from larger owners and declared boundary ports are distinguished in each receipt.
Generated host sources, compiled jars, private diagnostics and credentials are
not included.

| Scope | Recorded result | Boundary |
| --- | --- | --- |
| Acceptance, task source and proof reserve | 31 passing tests, including the earlier 22-test acceptance scope; two earlier compiling mutation controls fail 8 and 6 cases | Actual contract/work/criterion/request/ChecklistBudget/ProofObligations owners plus declared exact slices and boundary ports; full EvidenceBook persistence and Android dispatch remain hosted |
| Focused source, saved native pages and pending CI reserve | 29 passing tests; four compiling negative controls fail 5, 3, 3 and 1 cases | Whole native result allocator/readers and proof owner, exact orchestration declarations and declared nonpermissive ports; full Android runner remains hosted |
| Presentation, progress, historical freshness and recovery | 26 passing tests | Whole helper/test files and exact lineage/TextDelta declarations; full output-session and verification-policy integration remain hosted |
| Runtime activity, microphone lease snapshot and capture exception | 16 passing tests | Whole production and test files without replacement dependencies; actual Android capture and terminal provider flow remain hosted |
| Repository wrapper | 12 passing tests; a compiling dispatch-recheck control fails one case | Whole wrapper and whole test class with real admission/normalization/read-reference/native translation; observer callback and full Android integration remain hosted |
| Report compatibility | 252 passing tests | Python authentication, incident contract, deployment readiness and schema generator; new Android/OkHttp submission regressions remain hosted |

The populations overlap other repository checks and are not an aggregate
distinct-test total. Mutation controls modify a named behavior only in generated
host sources. Their expected test failures demonstrate sensitivity; they do not
qualify a historical full application or change any production gate.

## Reproduce the declared JVM scopes

Use Java 21 and a dependency directory containing Kotlin compiler/stdlib 2.4.20,
coroutines core/test 1.11.0, serialization core/json 1.11.0, JUnit 4.13.2,
Hamcrest 1.3 and their compiler/runtime dependencies. The receipt records source
hashes; `toolchain.json` records the locally used dependency hashes. Each runner
accepts an explicit repository, dependency directory and disposable output path.

```bash
python3 docs/repairs/evidence/intelligence-completion-3414-2026-12-05/acceptance_binding_host.py --repo . --deps /path/to/dependencies --out /tmp/acceptance-binding --budget
python3 docs/repairs/evidence/intelligence-completion-3414-2026-12-05/presentation_recovery_host.py --repo . --deps /path/to/dependencies --out /tmp/presentation-recovery
python3 docs/repairs/evidence/intelligence-completion-3414-2026-12-05/runtime_observation_host.py --repo . --deps /path/to/dependencies --out /tmp/runtime-observation
python3 docs/repairs/evidence/intelligence-completion-3414-2026-12-05/source_recovery_host.py --repo . --tools /path/to/dependencies --out /tmp/source-recovery
python3 -m unittest authentication.test_app authentication.test_incident_report_contract scripts.tests.test_issue_reporting_configuration scripts.tests.test_generate_diagnostic_schema
bash scripts/validate-local.sh fast
```

Acceptance mutation options are `--mutation execution-selector` and
`--mutation missing-proof`. Their recorded JUnit failures are intentional. The
normal invocation must pass. The budget-only mutation is `--budget --mutation
top-level-proof-only` and fails the three added budget integration cases. Source
recovery controls use `--negative focused`, `extraction`, `reserve-head` or
`reserve-binding`. Do not treat an import, compilation, environment or
port failure as a successful negative control.

The normal Android tests remain mandatory. The early regression workflow retains
separate XML/artifacts and is followed by the complete unit suite and coverage;
none of these host entrypoints replace it. Current PR-head qualification,
independent merged-main checks, exact-source profiles and actual release asset
verification are separate requirements.

## Draft checkpoint follow-up

`acceptance-binding/legacy-ledger-baseline` records the immutable published
`cefd285e79890eb9a969f341b05cc946e3e32e83` source with the first new round-trip
test overlaid: 79 tests, 78 passing, and the expected missing-proof failure.
`acceptance-binding/legacy-ledger-fixed` records 81 passing cases, including
six whole legacy classes and the added shape/source-binding regressions.
The actual complete Ledger and its dependencies replace no authority owner:
59 whole inputs, 47 exact declarations and nine declared ports are compiled.
Omitted authority paths continue to throw when reached. Use `--budget --legacy`
with the acceptance runner to reproduce this expanded fixed scope; its
`--revision` and `--overlay-tests` options document immutable source/fixture
separation for the baseline.

`acceptance-proof-report` records 255 passing receiver, parity, readiness and
schema tests for the five additional closed values and their value-specific
capability gate. Native Android/OkHttp cases remain hosted. The independent
read-only review found no additional compatibility defect.

`source-recovery/published-compatibility` records eight passing existing
saved-page capacity and frontier cases using the prior actual-source compilation
after all 70 unique parent hashes matched the published revision. No new ports
or broader Android execution are claimed. These counts overlap earlier scopes.
