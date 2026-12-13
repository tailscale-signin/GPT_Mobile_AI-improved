# Gateway dispatch and publication checks

The original source was PR #2651 at `1f6bda52`. The integrated checkout at `a398a38b` includes the concurrent shared publication work in `b9dbfeb1`. The [execution records](evidence/gateway20-dispatch-2026-12-12/) identify the inputs for each run. A requirement link identifies a tested behavior within that requirement. It cannot establish every behavior, physical Android execution or production readiness.

## Implementations located

* H02 and AN01 use one durable Gateway job for delegated engineering and one publication owner for competing phone writes. Android serializes local registration with its saved-job check. On a configured Gateway, the common SQLite reservation also covers other connected phones. Local claims preserve pending and paused work. A Gateway reservation can block unrelated branches in the same repository. Independent, unconfigured installations cannot coordinate with each other.
* AB01 checks the account, accepted scope, stage, method, repository and target before engineering mutations. Benchmark writes require separate authorization at dispatch. Android rechecks the configured route. The boundary does not authorize arbitrary third-party tools.
* AC06 applies the shared credential projection to nested header pairs, environment values and terminal engineering reports. Opaque unlabelled values cannot be recognized reliably.
* AE07 adds per-volume checkout growth reservations to existing CPU, RAM and inference GPU admission. Physical cleanup retains a reservation when necessary. File growth is sampled. The process cannot enforce an operating system disk quota or control unrelated GPU users.
* AL10 runs a common portable suite across Linux, macOS and Windows with Python 3.12 and 3.13. The expanded local run passed 99 cases on Linux with Python 3.12. Other matrix cells and native Windows integration require their own runs.

## Verification limits

The Python receipt records 441 distinct passing tests for 448 entries. The first workspace run passed 72 JVM tests. After integration, the 72 workspace tests ran again and the 21 mapped methods passed individually. Six phone reservation and 19 retry tests also passed after integration. The JVM suites compile selected sources and use host boundary implementations. Some passed cases inform several requirements. Counts from overlapping runs must not be added.

AC01, AC10 and AH01 retain partial status in this checkpoint. Windows add-on protection now verifies the wrapped key before replacement. A managed credential policy change invalidates a pending request even after resume. The GitHub operation catalog exercises the advertised inspection contracts. Other credential stores, provider-level revocation and live capability coverage remain separate work.

The seven unqualified scenarios and the earlier historical passes still require candidate-specific qualification. No scenario status, signing control or release requirement was relaxed.
