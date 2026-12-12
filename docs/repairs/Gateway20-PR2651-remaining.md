# Gateway 20 and Intelligence Engine 10 qualification gaps

Snapshot of the proposed changes against PR #2651 at `ed63f7748145838744bcd0fb0d33512a1342d0f6`. The architecture ledger records implementation locations and the scope of their supporting tests. It does not certify the release.

| Measure | PR base for this patch | With these changes |
| --- | ---: | ---: |
| Identified implementations | 345 | 347 |
| Partial requirements | 55 | 53 |
| Host evidence records | 893 | 907 |
| Recorded end-to-end passes | 11 of 18 | 11 of 18 |

Of the 400 requirements, 282 have at least one linked host record. All 907 host records match their declared inputs. Multiple records can refer to one test. The earlier end-to-end passes were collected on their recorded revisions and environments. A release still requires current verification.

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
| C09 | Task planning | Select an authorized alternative when an operation is unavailable. |
| F01 | Gateway connections | Coordinate Gateway transport through a central connection owner. |
| F04 | Gateway connections | Reuse authenticated connections across sequential healthy requests. |
| F06 | Gateway connections | Authenticate the selected LAN and Tailscale routes. |
| F08 | Gateway connections | Recover transport without resubmitting accepted work. |
| F09 | Gateway connections | Retain qualified alternate Gateway routes by identity. |
| H02 | Execution ownership | Fence Android and Gateway mutations against the same target. |
| H06 | Execution ownership | Migrate authorized read-only work across execution routes. |
| H07 | Execution ownership | Preserve execution identity across a route handoff. |
| J07 | Failure classification and repair | Escalate only a decision the current grants cannot resolve. |
| Q08 | Model routing | Coordinate explicitly authorized local and cloud inference. |
| S06 | Native Git | Support authorized merge and rebase operations. |
| T10 | Concurrent workers | Coordinate publication across simultaneously active workers. |
| U06 | Coding engine | Update affected tests along with implementation changes. |
| U07 | Coding engine | Update dependencies when required by an accepted patch. |
| X09 | GitHub Actions | Rerun only eligible affected jobs. |
| Y09 | Branch protection and merge | Use GitHub's merge queue when the applicable policy requires it. |
| Z04 | Issue intelligence | Group issues with shared root causes. |
| Z10 | Issue intelligence | Apply authorized issue-closure policy while recording outstanding work. |
| AA07 | Release publication | Sign APKs and installers within the approved release boundary. |
| AB01 | Authorization and security | Apply centralized authorization before dispatch. |
| AB02 | Authorization and security | Limit GitHub App permissions to the selected operations. |
| AC01 | Credentials | Encrypt Gateway credentials at rest. |
| AC02 | Credentials | Support short-lived GitHub installation tokens. |
| AC03 | Credentials | Renew expiring credentials within their existing account scope. |
| AC05 | Credentials | Retain explicit account and installation identity. |
| AC06 | Credentials | Redact credentials from model-visible results and receipts. |
| AC10 | Credentials | Support revocation and emergency suspension of credential use. |
| AE01 | Windows runtime | Run Gateway as a managed Windows service. |
| AE02 | Windows runtime | Verify Gateway startup after reboot. |
| AE06 | Windows runtime | Reuse approved build environments. |
| AE07 | Windows runtime | Bound CPU, RAM, GPU and storage allocation. |
| AE08 | Windows runtime | Apply and roll back Gateway updates transactionally. |
| AE10 | Windows runtime | Diagnose and repair Gateway runtime failures. |
| AF01 | Android | Keep repository work off the Android main thread. |
| AF06 | Android | Avoid downloading unchanged tool results repeatedly. |
| AF09 | Android | Reduce UI recompositions during rapid progress updates. |
| AF10 | Android | Keep task controls responsive under memory pressure. |
| AG01 | Observability | Trace a task across Android, Gateway, GitHub and inference. |
| AH01 | Conformance | Exercise all supported GitHub capabilities in a conformance suite. |
| AK05 | GitHub surface | Manage packages and package versions when authorized. |
| AL02 | Extensibility | Support qualified GitHub Enterprise Server routes. |
| AL03 | Extensibility | Implement a GitLab repository-provider adapter. |
| AL04 | Extensibility | Implement a Bitbucket repository-provider adapter. |
| AL07 | Extensibility | Support multiple registered Gateway instances. |
| AL08 | Extensibility | Qualify distributed engineering workers. |
| AL09 | Extensibility | Authenticate signed plugin and capability manifests before loading. |
| AL10 | Extensibility | Test compatibility across all supported operating systems. |
| AN01 | Architecture governance | Consolidate duplicated orchestration between Android and Gateway. |

## Verification

Use `python3 scripts/check_gateway_generation.py` for ledger integrity and `python3 scripts/check_gateway_generation.py --require-release-qualification` for the outstanding release gates. The latter must still fail while any of these requirements or mandatory scenarios remains open.

The [engineering routes](gateway20-routing-history-origin-2026-12-12.md) and [Android signing](gateway20-android-signing-2026-12-12.md) notes describe the new behavior and its test boundaries.

For the Python case replay, set `JVM_GRAPH_ASM` to the checksum-verified ASM jar and `JVM_GRAPH_KOTLIN_CLASSPATH` to the directory of the pinned Kotlin compiler and standard library. Run `python3 scripts/replay_gateway_host_evidence.py`. A skipped compiler fixture cannot establish a full Python replay. Kotlin test receipts are tracked separately.
