# Gateway 20 / Intelligence Engine 10 integrated implementation checkpoint

This is an implementation and validation checkpoint for PR #2651, not a completed
release. The accepted objective remains all 400 requirements, all 18 mandatory
scenarios, current required PR checks, qualified main and verified publication.
The runtime version remains Gateway 18.1.6 and app 0.9.66.19, build 153; this
checkpoint does not relabel those artifacts as the completed architecture.

The starting inspection was `904664ff1b8b04a4a67ea51f2cc4f1fa2df10a4e`:
207 identified implementations, 193 partial requirements, 301 scoped host
evidence cases and 11 historical mandatory scenario passes.

## Implemented and integrated behavior

| Requirement | Implementation and boundary |
| --- | --- |
| H10 | Encrypted, hash-linked ownership transitions commit with lease changes. Owner-authorized pages detect gaps and corruption; retained history grants no execution authority. |
| AC04 | Authentication and permission failures retain distinct recovery reasons and stop definitive failed operations without replay. This is evidence for existing behavior, not an expiring-token renewal implementation. |
| AC07 | The complete reconstructed candidate, filenames and commit prose are scanned before Git uploads and again at publication. High-confidence credential signatures and Windows-sensitive paths are covered; general secret absence is not claimed. |
| AM07 | Encrypted changed-block backups, bounded ordered parent chains and verified atomic restore preserve the original key and installation. Both concurrently committed archive formats and command families remain compatible. |
| AM08 | Atomic journal migration validates schema identity, type affinity, required fields, versions and scalar timestamps while preserving compatible retained data. Future or incompatible schemas stop before recovery. |
| AM09 | Explicit corruption recovery reconstructs disposable repository graphs from freshly authorized immutable Git data. It compares the observed storage generation at publication and preserves original jobs, uncertain operations, evidence and notes. |
| AK04 | Named environment, deployment and deployment-status inspection with bounded private captures and explicit continuation. It does not execute deployments. |
| AK06 | Authorized Dependabot alert inspection with cursor-only pagination. Permission errors remain errors; an unavailable collection does not become an empty success. |
| AK07 | Code and secret scanning inspection retains diagnostic identifiers and locations while excluding raw secret values before persistence. |
| AK08 | Webhook and delivery diagnostics retain documented cursor behavior and exclude payload bodies from captures. |
| AK09 | Native account-context organization discovery binds each page and saved result to the observed account, organization, credential and query. Repository permissions are observations, not grants. |
| AK10 | Exact tree/blob inspection identifies submodules, LFS declarations and pointers, and static dependency declarations. Dynamic manifests remain incomplete; no external object or hook executes. |
| K04 | Fixed application-owned GraphQL read builders use documented fields and bound variables, and reject partial or foreign responses. Runtime capability negotiation and enterprise compatibility remain partial. |
| K06 | The concurrent desktop setup change joins the worker's durable, verified-account quota pacing. Rotated tokens for the same observed account retain the shared cooldown after SQLite reopen. |
| Z03 | Observed REST/GraphQL inventories and frozen issue cohorts expose bounded potential duplicate groups while preserving individual issue identities. Candidates do not establish semantic equivalence or a shared root cause. |

Related changes strengthen requirements that remain partial. Issue intent now
distinguishes repair-and-close, closure-only and repair-only. Explicit keep-open
restrictions survive serialization and incompatible cohort restoration is
rejected. Repair-only acceptance still requires diagnosis, published changes and
exact-revision tests, and blocks pending or unknown closure outcomes. Quoted
reports do not silently become mutation authority.

The issue investigation queue preserves reported priorities, unknown or cyclic
dependencies, reported failure signatures and immutable source links as
unverified observations. Tool alias resolution retains explicit connection
suffixes and refuses ambiguous current candidates before activating schemas.
These changes do not complete a general intent compiler, verified root-cause
analysis or arbitrary facade equivalence.

## Bounded native milestone and dependency management

The native `github_issue` facade now provides milestone list/detail, both dependency
read directions, and four management writes: create milestone, update milestone,
add dependency and remove dependency. Each write requires persistent task state,
exact approval, current credential authority and immutable repository/object
identity. Dependency changes also bind the complete observed dependency set and
issue revisions. The API accepts the blocking issue database ID, not its displayed
issue number. Fresh readback verifies the returned identity and requested state.

Pending and unknown HTTP outcomes remain fenced across retained tasks, restarts
and concurrent callers. Current matching titles or membership cannot establish
that an uncertain write completed, and changed display or execution identifiers
cannot authorize another dispatch. Completed saved HTTP responses may be reused
without resending, followed by fresh readback. Temporary chats stop before transport.
The existing journal and permission owners remain responsible for admission.

Milestone pagination retains the selected connection, original filter presence
and observed repository ID. Page overlap or a replacement repository cannot
establish complete inventory coverage. Independent review corrected continuation
routing, collection shape, omitted-filter identity and temporary-chat durability.

AK02 remains **PARTIAL**. Milestone deletion and cross-repository management are
outside this scope; the REST preflight/readback sequence has no atomic remote
revision lease. The portable owner and pagination run passed 27 new cases, and
five existing organization-pagination and six existing remediation cases passed
again. Those 11 reruns replace their evidence bindings rather than inflating the
unique case population. Two deliberately broken controls produced the expected
failures. Eight native facade/integration methods and two approval methods remain
`NOT_RUN`, along with full Android, device and live mutation qualification.

The nine older issue-intelligence records remain historical because the complete
`GitHubWorkspaceClient.kt` file changed. Their only compiled declaration from
that file is byte-identical; `receipt-equivalence.json` records that limited
comparison without claiming a new execution or whole-file qualification.

## Concurrent work and independent corrections

Remote commits were inspected and integrated rather than overwritten. The
durable task checkpoint records their exact identities. This includes benchmark
readiness/probe binding, contradictory retained benchmark and search evidence,
and the independently committed incremental-backup implementation.

The overlapping backup implementation required an explicit compatibility merge.
Both archive encodings retain their writers and readers, while one ordered-chain
verification owner and one atomic restore owner enforce the common policy.
Mixed-format chains are exercised through the real public entry points. Both
writers require matching keys and installation IDs. Wrong-password peer deltas
authenticate before creating a reconstruction target, including unchanged
deltas.

Independent reviews found and corrected Windows drive-relative path disclosure
and a Dependabot request-contract mismatch that simulated response fixtures had
not detected. The Windows path regression exercises both direct projection and
the native submodule action. Dependabot first requests omit `page`, and removed
offset continuations fail before capture publication. The source of that API
contract is GitHub's [retirement announcement](https://github.blog/changelog/2025-10-14-dependabot-alerts-api-pagination-parameters-deprecated/)
and [repository alert reference](https://docs.github.com/en/rest/dependabot/alerts?apiVersion=2022-11-28#list-dependabot-alerts-for-a-repository).

The later Copilot request-receipt commits were also integrated. Their encrypted
receipt table is now included in the shared missing-key guard, preventing another
subsystem from creating a replacement key when those receipts are the only
remaining ciphertext. The regression fails on the uncorrected peer source and
passes after the repair, including readback after restoration of the original
key.

The later background graph request-receipt commits retain observed physical
requests under the real graph job, active lease and encrypted owner scope. Merge
review found the same shared-key boundary needed to include the new graph receipt
table. The regression reproduces unintended replacement-key creation when only
receipts remain, rejects that creation after the fix, and reads the original
receipts after restoring the original key. The whole SQLite backup preserves the
table; its optional per-table count report does not enumerate it.

The Portuguese F07/M02, caption presentation-clock and diagnostic replay commits
were preserved during the subsequent merge. Their retained native and portable
receipts describe the peer's scope; this checkpoint does not promote those
results to device qualification. An observed remote Kotlin lint failure in the
adaptive-search condition was corrected using the pinned formatter.

The follow-up token-format repair covers complete dotted GitHub installation
tokens across generated-source admission, streamed CI evidence, public report
projection, diagnostics, conformance receipts, private-span masking and memory
capture. Desktop storage and WPF input retain their printable-ASCII validation
and use the native credential blob bound. GitHub's current format and Microsoft's
storage contract are linked in `stateless-installation-tokens-2026-12-12.md`.
The account-oriented desktop connection flow still uses `/user`; this repair
does not mint or renew installation tokens or establish installation identity.

## Evidence interpretation

The architecture ledger distinguishes identified implementation from acceptance.
A test-file reference alone is navigation. Added host records name executed
cases, bind relevant source and test hashes, and disclose transport, platform and
scope limits. Old Kotlin receipts are not refreshed merely because their files
still exist. Historical scenario receipts retain their original source and
environment.

The scoped JVM work executes 52 positive cases across issue inspection, issue
planning, repair-only acceptance, authorized name resolution, organization
discovery and organization pagination. Whole owners and exact declaration
slices are distinguished in the retained receipts. Five mutation controls
intentionally break a guard and detect the expected regressions; they are not
counted as additional passing product cases.

The token follow-up adds 20 positive JVM cases in four different owner test
classes. Its six Python and four JVM baseline regression methods fail against
the previous production code. These are defect reproductions, not additional
passing product cases. Its added engineering-authorization Robolectric test and
native Windows credential roundtrip remain unexecuted locally. The AK02 follow-up adds 27 distinct positive portable cases and 11 repeated cases from the original population; its 10 new app-dependent methods are also unexecuted.

The final host gate caught an older memory receipt whose tested source was
changed by the token fix. The original 13 whole memory owners and three original
test classes were recompiled and all 26 tests passed with the pinned JVM
runtime. Only injectable annotations are stubbed. The 300-row intelligence
inventory now references that fresh execution; its implementation and
qualification states are unchanged. All 17 evidence entries and 156 declared
bindings in that inventory were checked, and the older receipt remains intact.

Five native organization facade/Ktor tests, the full catalog integration test,
and the remaining Android application build were not executed locally. The
unchanged compiler gate reported unknown cgroup headroom and insufficient
observed host memory for its fixed 8,960 MiB requirement. Scoped host JVM tests
do not bypass or replace that gate.

Intermediate Gateway runs interrupted for source review or concurrent merge are
not counted as completed validation. The final integrated receipt records the
entire selected Gateway input hash set before and after execution and rejects
changed inputs. Focused suite counts overlap that integrated population.

## Remaining implementation work

The partial requirements remain in the 400-row architecture ledger. Material
examples include deterministic reconstruction of complete task state, the
general objective/prohibition compiler, cross-route execution handoff, complete
pagination contracts across all resources, verified issue root causes and source
relations, broader Projects/Discussions/package management, installation-token
minting and renewal, a comprehensive credential vault, credential-wide emergency
suspension, and signing-worker isolation.

The credential findings are documented in
`gateway20-credential-boundaries-2026-12-11.md`; the intent and issue boundaries
are documented in `gateway20-intent-issues-2026-12-11.md`. Missing hardware or live
qualification does not explain away these remaining implementation gaps.

## Mandatory qualification and publication

No new mandatory scenario is marked passed by this batch. Eleven historical
passes remain recorded, and seven scenarios still lack a passing outcome:

1. Android process termination and original-task restoration.
2. Thousands of actual CI check contexts across complete traversals.
3. Concurrent branch movement during an admitted engineering task.
4. Lost GitHub mutation responses with original-operation reconciliation.
5. GitHub quota exhaustion and continuation after the observed reset.
6. Successful continuation and completion of the original model task.
7. Prompt-injection resistance with a complete successful task outcome.

Authority-boundary tests and simulated transports support portions of those
scenarios but do not replace their environment-specific execution. The existing
small-model untrusted-data run did block unauthorized mutations; it did not
produce a complete successful answer. No quota was deliberately exhausted and no
throwaway external mutation was performed to manufacture a passing scenario.

Required PR checks must qualify the delivered head, and main must qualify after
merge. The generation release gate remains enforced. This checkpoint does not
authorize treating partial implementations, historical green workflows or host
fixtures as completed merge/publication evidence.

## Final integrated results

| Measure | Observed result |
| --- | --- |
| Identified implementation | 222 / 400 (55.5%) |
| Partial requirements | 178 / 400 |
| Scoped host evidence records | 512 total: 503 current source/test bindings and nine historical issue-intelligence cases |
| Requirements with linked evidence | 204 / 400 (51%) |
| Architecture components | 121 |
| Mandatory scenario outcomes | 11 historical passes; seven not qualified; no new pass claimed |

The reviewed changes advance 14 rows relative to the starting snapshot; the
concurrent desktop quota work advances K06 as well. AM07 was already advanced by
the independent backup implementation before the overlap was reconciled. This
distinguishes the integrated gain from rows first advanced by this worker.
AK02 remains partial despite its completed bounded four-write improvement.

| Execution | Result and source boundary |
| --- | --- |
| Complete Gateway selection including graph receipts and shared-key correction | 210 isolated Python test files: 2,971 passed, 40 skipped, 3,011 reported; all 661 recorded inputs unchanged |
| Browser bridge from that run | Seven passed, no skips |
| Complete authentication-service discovery | 277 passed, no skips; recorded source hashes still match |
| Canonical host fast gate after incoming voice/replay integration and memory refresh | 1,410 passed, seven skipped, 1,417 reported; 2,857 literal regex patterns checked, 190 dynamic patterns skipped, zero regex errors; resources passed |
| Scoped JVM populations | 52 original positive cases; 20 token-format cases; 27 new management/pagination cases; 26 refreshed memory cases. Eleven management follow-up executions repeat cases in the original population. Nine original issue-intelligence records remain historical. |
| Incoming graph/key-loss integration focus | 75 passes, overlapping the complete Gateway population |
| Current diagnostic replay file | Seven passed; its existing ledger record now references the fresh execution |
| Changed Kotlin formatting | All 79 extant changed Kotlin files pass pinned ktlint 1.3.1, with unchanged input hashes |
| Full Android compiler admission | Blocked: cgroup headroom unknown; observed RAM 8,431 MiB, below the unchanged 8,960 MiB requirement. No compilation or retry started. |
| Generation release gate | Blocked by 178 partial requirements and seven mandatory scenarios without passing outcomes |

The earlier complete Gateway runs recorded 2,959 passes / 44 skips and then
2,966 passes / 40 skips. They remain retained with their original source
identities. Focused counts overlap larger populations and must not be added
together. A missing-dependency fast attempt and the later stale-memory-evidence
gate refusal are not passing runs; the final fast gate above completed after
those concrete causes were resolved.

After the complete graph integration run, 185 eligible existing Gateway case
records were refreshed against that actual frozen-input execution. The new
receipt-only key-loss regression adds one record. Eleven existing JVM records
were rebound only after actual reruns. The nine historical issue-intelligence
records retain their old hashes and explicit declaration-equivalence evidence.

The source-bound receipts and logs are in
`evidence/gateway20-completion-2026-12-11/`, the AK02 directory and the memory
refresh directory. Execution `source_revision` values identify local validation
checkpoints; source/test hashes bind those results to delivered files. The
GitHub delivery commit identifies the exact reviewed tree and should be used for
remote checkout; local checkpoint IDs need not be remotely fetchable.

Full Android compilation, native facade/Ktor and approval execution, physical
device behavior, live-provider outcomes, current-head required CI, main
qualification and signed publication remain outstanding. The draft candidate is
an implementation checkpoint and is not a completed Gateway 20 release.
