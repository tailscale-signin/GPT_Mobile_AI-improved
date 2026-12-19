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

## Managed-credential and catalog follow-up

Source `954f39ade13a3637483d513fa5731aea8eefb671` extends the earlier checkpoint. The ledger now identifies an implementation for each of the 400 requirements. The [74-case run](evidence/gateway20-dispatch-2026-12-12/managed.json) binds new and affected cases to their execution inputs. Overall, 1,480 scoped host records have receipts. Several records can refer to the same method.

| Requirement | Implementation and test boundary |
| --- | --- |
| AC01 | Gateway-owned desktop add-ons use AES-GCM. Windows wraps keys with the account's DPAPI identity. On POSIX the managed file uses a separate 0600 key in a 0700 account-owned directory. A missing, substituted, linked or shared key cannot silently replace encrypted data. The runtime requires a sealed document for the managed path. Externally configured MCP files remain operator-owned. |
| AC10 | The native host's revocation command suspends access before deleting its saved token. A failed removal keeps the host suspended. Queued MCP operations now check the original policy revision again under the write lock and after receiving results. A response crossing a policy change is withheld and remains dispatched. Local revocation cannot invalidate a token at GitHub or recall an already delivered external operation. |
| AH01 | The Android checklist enumerates authorized actions and retains prior operations. The live host acceptance runner separates read-only cases from explicitly authorized fixtures and grades missing prerequisites. The portable suite now dispatches all 12 REST operations, eight GraphQL operations and five composite workflows advertised by the Gateway inspection catalog. It checks the bound parent resources and rejects unexpected writes. Fixture tests also cover setup, mutation, interrupted work, CI and cleanup. Live GitHub and Android results are separate. |

Back up the POSIX key separately from the encrypted configuration. Restore the original private permissions, owner and location. The key lives at `data/.gateway-credentials/addons.aes256` beneath the managed desktop root. Anyone who can read both the key and ciphertext can decrypt the configuration. The Windows key format has not changed.

The [Linux compatibility run](evidence/gateway20-dispatch-2026-12-12/portable-linux.json) passed 117 cases using Python 3.12 with unchanged inputs. An earlier run failed at initial signed plug-in discovery. The next complete run passed without changing that check. A focused desktop and credential run executed 148 cases with two skips. These suites overlap.

The release check still blocks on the seven unqualified scenarios. The other 11 passes are historical. This source has no end-to-end claim for the complete set.
