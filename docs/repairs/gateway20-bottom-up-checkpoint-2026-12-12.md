# Bottom-up implementation checkpoint — December 12, 2026

PR #2651, feature/windows-native-benchmark-kit. Work began at live revision 822c45f13 (319 identified/81 partial), after the user's 315/85 snapshot. Concurrent changes through 20c3e1400 were integrated without replacing shared commits.

## Current scope

The integrated ledger identifies 357 of 400 implementations (89.25%), with 43 partial requirements. Fourteen requirements advanced in this bottom-up work relative to the concurrent 343/400 checkpoint: AL07/08/09/02/03/04, AE06/08/10, and F01/04/06/08/09. The order of work began with extensibility and Windows, then credentials, connections and intent. Other concurrent changes remain attributed to their original commits.

## Production changes and reasoning

- Distributed workers qualify against their retained original task, immutable source, authenticated candidate and independent validation. Provider completion alone cannot establish completion; corrupt encrypted artifacts remain unqualified.
- Signed external MCP manifests cover configured executable/script bytes and complete tool catalogs. The physical writer lock rechecks authority, and revoked responses are withheld without replay.
- GitLab.com and Bitbucket Cloud adapters now support account-bound private source/tree reads, create-only branches, bounded UTF-8 commits using an exact native Git push lease, and draft MR/PR proposals. Their encrypted operation journal reconciles uncertain outcomes by readback. Real local Git tests preserve a competing update. No remote repository mutation was performed during these tests.
- Enterprise GitHub origins are bound through account qualification, Android requests, task receipts, REST/GraphQL, native Git, graph/cache namespaces, artifacts and managed Windows configuration. Merge review also fixed new compound GitHub inspection workflows to use their retained job's credential owner.
- The Windows supervisor commits its validated version pointer before admitting work. A lost resume response keeps the original engine supervised and prevents rollback, duplicate spawn or update until its state is reconciled. Safe initial/runtime failures enter the bounded watchdog. Windows CPU observation now considers native process affinity and the immediate job's rate cap, preserving unknown capacity as unknown.
- Signing secrets and aliases are rejected or omitted at ordinary agent, workspace, private-provider, language-server and external MCP launch boundaries. Ordinary explicitly selected provider credentials remain usable. Real subprocess and HTTP tests cover these boundaries.
- Android connections share a bounded owner with authenticated leases, healthy socket reuse and network-epoch retirement. Multi-Gateway observation is fair across registered installations and bounds a stalled peer inside the original total budget.
- Saved tasks can select a qualified alternate HTTPS route for reads. The registry retains at most eight aliases for 24 hours. PREPARED/OBSERVED handoff checkpoints preserve original task, account, execution binding, source, immutable request and cursor. Writes retain their original route; a handoff grants no executor or mutation authority.

## Executed validation

- 146 source-bound Python cases passed with unchanged inputs, including actual subprocesses, SQLite state and local Git operations.
- 42 connection cases passed using real loopback TLS sockets and JVM signatures.
- 66 workspace/store cases passed after adding the actual Enterprise host/origin owners to the portable compilation, preserving host checks rather than replacing them with stubs.
- 103 observer Kotlin cases and 3 SQLite query cases passed.
- 36 compound GitHub/Enterprise integration cases passed after merging the concurrent workflow additions.

These suites overlap earlier focused runs; their counts are not added as a unique global test total. The ledger contains 1073 host records, with 473 current declared source bindings and 600 historical bindings at this checkpoint. Source changes invalidate older evidence conservatively. Historical results are preserved and are not claimed as current passes.

The bounded runtime feature map remains below 512 KiB. Only duplicate or unchanged secondary navigation was moved to its source-bound archive; owners, routing fixtures, invariants, source/tests and gates remain available.

The canonical `bash scripts/validate-local.sh fast` gate passed: 1503 script tests ran with 8 explicit skips, Android regex validation reported no errors, and resource/package/ledger/owner/secret-scan checks passed. The skips do not establish their platform-specific behavior. The full Android/device and release gates were not run by this command.

## Open work and release limits

Windows SCM service lifecycle, short-lived GitHub App identity/renewal, and context-based intent decisions are being implemented in isolated worktrees for the next integration. Cross-platform compatibility now has a six-cell CI matrix, but local Linux controls do not establish Windows/macOS matrix passes.

All 18 mandatory scenarios remain tracked; 11 recorded passes retain their original revision/environment. Seven still need the prescribed Android/live Gateway/provider evidence. No merge or release qualification is inferred from these host fixtures. Live Enterprise/private-provider accounts, native Windows service/reboot and signing hardware, full Android/Room/Keystore/Compose integration, physical LAN/Tailscale transitions and release publication remain separately qualified.

## Partial requirements at this checkpoint

| ID | Criterion |
| --- | --- |
| A07 | Restore an accepted task after terminating the Android process. |
| B04 | Retain prohibited actions when compiling and resuming intent. |
| B06 | Resolve latest PR, fix everything and continue against the current task. |
| B10 | Resolve reversible ambiguity from context without prompting. |
| C09 | Select an authorized alternative when an operation is unavailable. |
| H02 | Fence Android and Gateway mutations against the same target. |
| H06 | Migrate authorized read-only work across execution routes. |
| H07 | Preserve execution identity across a route handoff. |
| J07 | Escalate only a decision the current grants cannot resolve. |
| O09 | Detect unreachable or obsolete source with evidence. |
| Q08 | Coordinate explicitly authorized local and cloud inference. |
| S06 | Support authorized merge and rebase operations. |
| T10 | Coordinate publication across simultaneously active workers. |
| U06 | Update affected tests along with implementation changes. |
| U07 | Update dependencies when required by an accepted patch. |
| X09 | Rerun only eligible affected jobs. |
| Y09 | Use GitHub's merge queue when the applicable policy requires it. |
| Z04 | Group issues with shared root causes. |
| Z10 | Apply authorized issue-closure policy while recording outstanding work. |
| AA07 | Sign APKs and installers within the approved release boundary. |
| AA10 | Recover or roll back a release within its authorization. |
| AB01 | Apply centralized authorization before dispatch. |
| AB02 | Limit GitHub App permissions to the selected operations. |
| AC01 | Encrypt Gateway credentials at rest. |
| AC02 | Support short-lived GitHub installation tokens. |
| AC03 | Renew expiring credentials within their existing account scope. |
| AC05 | Retain explicit account and installation identity. |
| AC06 | Redact credentials from model-visible results and receipts. |
| AC10 | Support revocation and emergency suspension of credential use. |
| AD05 | Stream results through bounded parsers. |
| AE01 | Run Gateway as a managed Windows service. |
| AE02 | Verify Gateway startup after reboot. |
| AE07 | Bound CPU, RAM, GPU and storage allocation. |
| AF01 | Keep repository work off the Android main thread. |
| AF06 | Avoid downloading unchanged tool results repeatedly. |
| AF09 | Reduce UI recompositions during rapid progress updates. |
| AF10 | Keep task controls responsive under memory pressure. |
| AG01 | Trace a task across Android, Gateway, GitHub and inference. |
| AH01 | Exercise all supported GitHub capabilities in a conformance suite. |
| AK05 | Manage packages and package versions when authorized. |
| AL10 | Test compatibility across all supported operating systems. |
| AM10 | Enforce secure task deletion and retention controls. |
| AN01 | Consolidate duplicated orchestration between Android and Gateway. |

## Concurrent branch reconciliation

Before publication, the checkpoint incorporated shared branch commit `ed63f7748145838744bcd0fb0d33512a1342d0f6`, preserving its history search, bounded build reports, JVM reachability, selected failed-job retry, composer layout, and refreshed live read receipts. This brings the combined implementation ledger to **359/400 identified and 41 partial**. The earlier checkpoint figures remain a dated observation. Mandatory qualification remains separately gated; integrating source does not establish platform or live-provider execution.

The subsequent shared commit `432cb5bd1c0995278ddb7afde57911bb2bb7e115` was also incorporated before publication, including interrupted Android release reconciliation and Gateway retention holds. The resulting ledger records **361/400 identified and 39 partial**. The canonical fast gate on the preceding integrated tree passed (1,503 script tests, eight explicit skips); the additional release and retention changes passed 14 targeted cases. The source manifest and architecture owner/ledger gates were regenerated and checked after reconciliation.
