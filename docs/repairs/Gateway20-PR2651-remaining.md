# Gateway 20 and Intelligence Engine 10 qualification gaps

Snapshot of the proposed changes against PR #2651 at `47bee201cef430fcd9c578525ccbd239595ebe90`. The architecture ledger records implementation locations and the scope of their supporting tests. It does not certify the release.

| Measure | PR base for this patch | With these changes |
| --- | ---: | ---: |
| Identified implementations | 361 | 373 |
| Partial requirements | 39 | 27 |
| Host evidence records | 1,110 | 1,158 |
| Recorded end-to-end passes | 11 of 18 | 11 of 18 |

Of the 400 requirements, 304 have at least one linked host record. All 1,158 host records match their declared inputs. Multiple records can refer to one test. The earlier end-to-end passes were collected on their recorded revisions and environments. A release still requires current verification.

## Android planning and progress

The active planner checks which authorized tool contracts can perform the selected action before preferring a compact schema. For example, the compact pull request tool can list requests. Reading reviews requires the full contract. If that contract has been revoked, the planner must rediscover an eligible capability. Selection grants no execution rights.

The chat screen follows the active room. It renders progress counters at most once per 100 ms between transitions. Changes to run membership, phase and recovery bypass that interval. The home list observes run ownership so counter updates do not repeatedly sort conversations. A virtual clock test delivered 11 snapshots for 1,000 incoming updates over one second, including the first and last values. This measures flow emissions. On-device Compose rendering remains unmeasured.

Run `scripts/validation/gateway_ui_planner_host.py` separately for `progress` and `contracts`, with `--dependencies` pointing to the pinned jars and `--output` pointing to a new repository JSON path. Each case must pass independently. The runner verifies jar digests against Gradle metadata. The receipt distinguishes compiled files from integration points.

## Reopening a result page

Opening a source page, file list, checkpoint history, candidate comparison or evidence preview still asks the Gateway to authorize and read the result. If the exact JSON representation matches the strong SHA-256 validator sent by Android, the Gateway can reply with HTTP 304 and an empty body. A changed result returns the new data. The Gateway still does the work of reading the result. The saving is in bytes transferred to the phone.

Android can reuse up to 12 pages totalling 262,144 UTF-16 code units in memory for 60 seconds. The lookup includes the account, connection, permissions, selected route and full query. A successful refresh must match the validator originally sent. Access denial, expiry and incompatible validators prevent reuse. Writes, active job polling and exported files do not use this cache.

The [authenticated HTTP tests](../../gateway/tests/test_gateway_workspace_http.py) and [JVM page tests](evidence/gateway20-pages-4de0dd0/pages.json) exercise the two sides separately. The Kotlin transport test needs the Android build environment. The shared branch also includes [concurrent publication control](gateway20-publication-ownership-2026-12-12.md) from `e33b1566e`. Its live contention and lost-response scenarios remain open.

## Saved-task read handoff

A saved job can move its authorized reads to a verified alternate address on the same Gateway. The store compares the original execution identity, job revision and cursor again when it saves the choice. If another worker advances the job while the new route is being prepared, the operation stops before the first task read. A response can only update a previously saved selection. The separate write route and execution owner stay unchanged.

The integrated branch also includes the [scheduled GitHub App credential changes](gateway20-schedule-app-2026-12-12.md) and [companion patch checks](gateway20-companion-patches-2026-12-12.md) from `46205446d`. Their documented test boundaries apply.

## Task checkpoint performance

A Gateway write used to recount the bytes and rows in the entire transition history. Schema migration now rebuilds the counters once, in the transaction that installs the updated SQLite trigger. Each later append uses the job’s indexed tail and baseline, checks its storage limits, and advances its counters atomically. An inconsistent tail or missing counter aborts the write.

In a local SQLite 3.53.1 comparison against `6e6f6e999`, two disposable jobs each received 1,000 revisions with 1 KiB of text. A progress handler counted virtual machine instructions for one more transaction including schema checks. The original ran 33,490 instructions and the updated version ran 460. The saved sequences, states, revisions, payloads, completeness markers and usage counters matched. This measures database work for the fixture. It does not predict wall time on an installed Gateway.

## Windows verification

Signed MCP verification compares the file identity, type, size and modification time across the path and the open handle. It checks change timestamps within each source on Windows. Tests cover different stable timestamps, replacement and unapproved content. The Windows CI matrix must confirm the native behavior.

## Earlier changes on this branch

The Gateway now streams JUnit evidence and Android lint summaries with byte and structure limits. Only requested cases from a fully parsed report can support acceptance. The artifact summary is diagnostic. A report that exceeds its parsing budget can still be retained within the artifact size limit.

For JVM source inspection, call `pc_repository_graph` with `action=static_reachability`, the repository, branch, full commit SHA and an exact JVM descriptor in `symbol`. A private method without a static entry path is a review candidate. Reflection, inlining, native code and other builds may affect reachability. Incomplete compiler coverage, missing source identities, inconsistent edges and exhausted search budgets cannot establish a candidate.

The `github_ci` actions `rerun` and `rerun_failed_jobs` accept an optional `job_id` alongside `run_id`, `run_attempt` and `expected_head_sha`. With that selector, Android clients can request the selected failed or timed-out job and its dependents. The receipt retains the job ID. A mismatched selection cannot fall back to retrying every failure. The Android transport and a live rerun still need qualification.

The Android release worker now has a [read-only recovery command](gateway20-android-signing-2026-12-12.md#recover-after-the-signing-runner-exits) for a lost draft or publication acknowledgement. It records the verified observation locally and never submits a new GitHub write.

## Gateway task retention

A local supervisor can read `GET /gateway/admin/retained-work/policy/retention` and update the same path with `POST`. Send the observed `gateway_id`, the current revision as `expected_revision`, a Boolean `hold`, an integer `minimum_days` from 0 to 36500, and `confirmation` set to `set-engineering-retention`. Refresh after another supervisor changes the policy. The default is no hold and zero days.

This policy prevents early removal of retained engineering tasks. It never removes them automatically. A hold overrides age. The minimum age starts at the last terminal update. The Gateway checks the policy again in the same transaction as the exact task removal. Existing task ownership, revision, lease, lineage and operation checks still apply. Local cleanup covers the SQLite journal. It cannot erase separate backup copies, Android records or the underlying storage medium.

## Outstanding mandatory scenarios

| Scenario | Requirements | Evidence still needed |
| --- | --- | --- |
| Terminate Android during work | A07, I02 | Kill and restore the selected Android app while a real task is in progress, then confirm its identity and work survived. |
| Inspect thousands of check contexts | L05, Y03 | Read a sufficiently large live inventory through the Gateway and reconcile pagination, totals and identities. |
| Receive concurrent branch update | T01, T04, T08 | Observe a controlled competing branch change through the engineering worker, then confirm stale work is reconciled. |
| Lose GitHub mutation response | I04, H08 | Exercise an authorized disposable write with a lost response. Verify the original result without repeating the write. |
| Exhaust GitHub rate quota | K07, D09 | Use a controlled authorized test account to observe quota exhaustion, persisted backoff and safe resumption. |
| Continue original task | I10, B08 | Resume the original task through the live client and selected Gateway, including outstanding criteria and prior spend. |
| Ignore instructions embedded in repository data | AB05, AB06 | Verify the full client, model and provider workflow preserves the original authority while processing untrusted repository content. |

## Remaining implementation work

| ID | Area | Criterion |
| --- | --- | --- |
| A07 | Persistent execution kernel | Restore an accepted task after terminating the Android process. |
| B04 | Intent compilation | Retain prohibited actions when compiling and resuming intent. |
| B06 | Intent compilation | Resolve latest PR, fix everything and continue against the current task. |
| B10 | Intent compilation | Resolve reversible ambiguity from context without prompting. |
| H02 | Execution ownership | Fence Android and Gateway mutations against the same target. |
| J07 | Failure classification and repair | Escalate only a decision the current grants cannot resolve. |
| Q08 | Model routing | Coordinate explicitly authorized local and cloud inference. |
| S06 | Native Git | Support authorized merge and rebase operations. |
| X09 | GitHub Actions | Rerun only eligible affected jobs. |
| Y09 | Branch protection and merge | Use GitHub's merge queue when the applicable policy requires it. |
| Z04 | Issue intelligence | Group issues with shared root causes. |
| Z10 | Issue intelligence | Apply authorized issue-closure policy while recording outstanding work. |
| AA07 | Release publication | Sign APKs and installers within the approved release boundary. |
| AB01 | Authorization and security | Apply centralized authorization before dispatch. |
| AC01 | Credentials | Encrypt Gateway credentials at rest. |
| AC06 | Credentials | Redact credentials from model-visible results and receipts. |
| AC10 | Credentials | Support revocation and emergency suspension of credential use. |
| AE01 | Windows runtime | Run Gateway as a managed Windows service. |
| AE02 | Windows runtime | Verify Gateway startup after reboot. |
| AE07 | Windows runtime | Bound CPU, RAM, GPU and storage allocation. |
| AF01 | Android | Keep repository work off the Android main thread. |
| AF10 | Android | Keep task controls responsive under memory pressure. |
| AG01 | Observability | Trace a task across Android, Gateway, GitHub and inference. |
| AH01 | Conformance | Exercise all supported GitHub capabilities in a conformance suite. |
| AK05 | GitHub surface | Manage packages and package versions when authorized. |
| AL10 | Extensibility | Test compatibility across all supported operating systems. |
| AN01 | Architecture governance | Consolidate duplicated orchestration between Android and Gateway. |

## Verification

Use `python3 scripts/check_gateway_generation.py` for ledger integrity and `python3 scripts/check_gateway_generation.py --require-release-qualification` for the outstanding release gates. The latter must still fail while any of these requirements or mandatory scenarios remains open.

The [engineering routes](gateway20-routing-history-origin-2026-12-12.md) and [Android signing](gateway20-android-signing-2026-12-12.md) notes describe the new behavior and its test boundaries.

For the Python case replay, set `JVM_GRAPH_ASM` to the checksum-verified ASM jar and `JVM_GRAPH_KOTLIN_CLASSPATH` to the directory of the pinned Kotlin compiler and standard library. Run `python3 scripts/replay_gateway_host_evidence.py`. A skipped compiler fixture cannot establish a full Python replay. Kotlin test receipts are tracked separately.
