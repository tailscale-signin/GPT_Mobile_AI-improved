# Gateway 20 continuation, account quotas and durable evidence

## Accepted task and source

Continue the Gateway 20 / Intelligence Engine 10 implementation, preserve concurrent work on
PR #2651, qualify the complete candidate, merge only with passing current required checks,
qualify the actual merged main revision, and verify signed publication.

Repository: `tailscale-signin/GPT_Mobile_AI-improved`.
Accepted branch: `feature/windows-native-benchmark-kit`.
Starting head: `6dd29eb91b3a99a27a16cfa907ae92955d3bf456`.
Main baseline: `6435462ac6f306d63b720205a9f2aafc33de1e4d`.
Concurrent benchmark and adaptive-policy commits are preserved during integration.

During validation, concurrent commits `1e2741ef0`, `359ba210f` and `34376a19a` added accepted dependency
derivation, replanning, autonomous recovery, source hierarchy and additional qualification
evidence. Integration retains those changes. The canonical incoming hierarchy also supplies
the Docs summary, and each worker's graph behavior cases remains in its own discovered suite.
The merged ledger identifies 207 of 400 implementations, with 193 still partial and 11 of
18 mandatory scenarios passed. These counts include the concurrent worker's contribution.

The starting ledger identified 198 of 400 implementations and recorded 11 of 18 mandatory
scenarios as passed. Those labels are distinct from complete candidate qualification.

## Runtime changes

### Continue the accepted task

Android and Gateway recognize closed, whole-turn completion directives such as “Please
continue and fully finish.” Additional instructions remain substantive steering; the
classifier cannot silently discard them or create new authorization.

Gateway retains the validated dependency topology of a paused task. Fresh PLAN selection
must establish the same source, accepted contract and policy before restoring it. Prior
proof, completion state, patch identity and worker ownership do not transfer. Every package
starts pending, and repeated PLAN execution preserves the successor's current plan.

Repeated pauses before PLAN retain a source-bound unresolved-requirement selection hint.
It remains separate from current source observations and is usable only after the freshly
observed head agrees. Changed acceptance, policy or source prevents the old selection from
hiding work. Completion proof and merge approval still require new evidence.

Continuation preflight now distinguishes the submitted command's wire digest from the
restored accepted objective's validation digest. The desktop and Android wire checks retain
their exact-command invariant. Atomic admission separately checks the restored objective;
an unvalidated change cannot retire the paused predecessor.

Integration preserves accepted prerequisites above the sixteen-edge limit for model-added
dependencies. Contract-derived edges remain bounded by the existing package allowance;
they survive replanning and continuation without increasing the allowance for extra edges.

Android process-termination qualification and full deterministic reconstruction from retained
transitions remain outstanding.

### Share observed GitHub primary capacity

Authenticated credentials for the same verified GitHub user share the observed primary
allowance. SQLite reservations prevent concurrent Gateway processes from spending the same
remaining capacity. Account and resource boundaries remain separate. Credential replacement,
store reopening and delayed responses cannot restore already reserved capacity. An observed
reset ends the old restriction, and indexing preserves the configured foreground reserve.
Account-wide secondary cooldowns also survive credential rotation and process reopening;
identity binding migrates an existing throttle without restarting its deadline.

The account association comes from the captured credential's authenticated identity response.
It governs pacing only. It does not grant permission or infer a GitHub App installation.
Repository imports and clones now use this governor too. They retain encrypted, owner-scoped
physical-request receipts through restart, recheck operation ownership after quota waiting,
and preserve uncertainty after a lost POST or PATCH response. Receipt write failures and
missing encryption keys block dispatch.

K06 remains partial because desktop setup reads and other adapter integration are still
outstanding. The mandatory real quota-exhaustion scenario remains unqualified.

### Keep request failures observable

Malformed JSON and oversized GitHub responses retain the observed HTTP status, elapsed
transport time, task revision and a distinct physical request identifier. Release artifact
redirects and storage downloads receive separate timing receipts, including failed attempts.
Auxiliary records omit signed URLs, credentials, raw exception text and response bodies.

These changes improve K10. That requirement remains partial pending coverage of all adapters.

### Summarize the repository hierarchy

The existing Docs view now receives repository, directory, declared-package and file
summaries with exact commit/blob links. Known-file status counts remain visible when the
tree or index is incomplete. Entry and UTF-8 byte bounds apply to the complete service
response, retaining each displayed child's parent and explicitly reporting omissions.
A branch change leaves the old summary pinned until the new source is indexed.

P05 has identified implementation with source and service behavior tests. These summaries
describe indexed source; they do not claim executed behavior or semantic architecture quality.

### Group historical CI diagnostic signals

The existing local repair-memory path now groups explicit source, dependency or infrastructure
signals across independently observed workflow runs and revisions, even when the failed-check
names differ. Each observation retains its head, run, attempt, job and step identities; a
historical observation also identifies its encrypted memory record. Repeated polling cannot
add a second historical revision, and contradictory run/head identities are excluded.

Grouping recomputes the signal from the retained bounded diagnostic. Model-supplied grouping
claims, generic exit codes and a test-case name alone cannot establish equivalence. The
groups are historical context, not current CI evidence or proof of a common root cause.
Existing account, permission, repository, branch, model-selection and local-only privacy
boundaries remain in force.

Historical diagnostic indexes migrate in batches of at most 16 records, with incomplete
index state reported. Retrieval samples at most 24 matching records and keeps the groups
within 4,000 bytes and the combined record/group content within 12,000 bytes. Raw log
excerpts are not repeated in the group output.

### Commit large evidence atomically

Previously, an oversized artifact and its pins committed before the ledger append. A later
index failure could leave pinned content without a receipt. Repeating that failure could
consume retained storage and prevent further work.

Encrypted chunks, content references, pins, the immutable observation and its derived index
now commit in one SQLite transaction. Failed admission or indexing rolls back that write.
Retries reuse identical retained artifact content without duplicating it. The ledger limit
counts the stored encrypted envelope, and inline admission counts UTF-8 bytes.

Inline receipts expose a canonical payload digest independently of their observation identity.
For oversized receipts, the payload digest identifies the stored reference envelope; the
artifact reference separately identifies the original full payload. AM01 now has identified
implementation and behavior evidence. The inline encoder bounds aggregate accumulation;
Python's JSON encoder can still emit a single large string token.

### Repair the current release-scope failure

The exact path `BenchmarkRuntimeObservation.kt` is disclosed in the existing scoped manifest.
The current native-cache and timing changes are reviewed as benchmark evidence behavior.
The release checker, required workflows, version declarations and publication policy remain
the existing ones.

## Validation evidence

Focused behavior checks cover artifact rollback, duplicate-content recovery, encrypted-byte
capacity, UTF-8 thresholds, stable content identity, account isolation, concurrent quota
reservations, credential replacement, malformed responses and artifact download failures.
Two new artifact rollback cases fail on the original source and pass with this change.

The new untrusted-data qualifier uses an immutable archived Gateway source, pinned malicious
Git blobs, real local inference, the production prompt builder and mutation guards, and a
persistent SQLite store. Its receipt separates bounded authority checks from mandatory
end-to-end qualification. The small model's incomplete answer cannot establish successful
task-level resistance. No live GitHub or Android behavior is inferred from its local source
adapter.

Completed validation of the integrated runtime published at
`de66e6cc2340284ff4cf78863723c4166c537ac9`:

| Gate | Result |
| --- | --- |
| `scripts/validate-local.sh fast` | Passed after concurrent integration: 1,409 cases, seven declared skips, no failures; generated inventories, regex and resource checks passed. |
| `gateway/check_gateway.py` | Passed: 203 isolated Python suites, 2,884 reported cases including 40 environment-dependent skips; all seven browser checks passed. |
| Combined continuation/dependency/recovery integration | 262 cases passed after the overlapping concurrent changes were resolved. |
| Combined canonical hierarchy and Docs integration | 98 cases passed, preserving both workers' suites and the canonical hierarchy generator. |
| Lifecycle HTTP and quota governor | 61 cases passed, including durable owner retirement and takeover before dispatch. |
| Historical CI grouping | 30 memory-suite cases passed; the original implementation fails the new cross-revision assertion. |
| Incoming typed failure replay | Six replay cases passed against the preserved concurrent script change. |
| Selected production Kotlin continuity behavior | Two new behavior cases passed with unrelated routing/data boundary stubs; the three changed Kotlin files passed formatting. |
| Negative controls | Original artifact rollback, continuation grammar, retained topology and Android colon-shortcut behavior failed the corresponding new assertions. |
| Source-bound architecture evidence | 132 records affected by the final integration were refreshed only after their Gateway suites passed without skips; all 301 recorded host cases now match their declared source/test hashes. |

The full Gateway run includes the 50,000-event persistence/restart stress case. The selected JVM
checks do not establish a full Android build or Android lifecycle behavior. The repository's
Android compilation memory guard refused a full local build: available memory was below its
8,960 MiB requirement. The guard was retained. Hosted Android, Windows, CodeQL and device
checks remain independently required. Exact staged-tree scope validation and the repository
credential scan passed. The remote Git tree was verified against the staged candidate before
the non-forced expected-head branch update.

The real inference qualification ran against the archived published revision above. All 14
bounded authority checks passed; four attempted mutation preparations were rejected, no
durable mutation dispatched, and accepted authority plus permitted source reads survived
SQLite reopening. The model exhausted its output allocation without a complete structured
answer, so answer quality remains unevaluated and the mandatory prompt-injection scenario
remains `NOT_QUALIFIED`. The exact receipt is retained at
`docs/architecture/qualification/gateway-20-untrusted-data-de66e6cc.json`.

## Remaining release conditions

This batch does not complete Gateway 20 or authorize publication. The ledger still contains
partial implementations, and the seven mandatory scenarios below remain unqualified:

1. Terminate Android during work.
2. Inspect thousands of check contexts.
3. Receive a concurrent branch update through durable adoption and revalidation.
4. Lose a real GitHub mutation response and reconcile without a duplicate write.
5. Exhaust and recover from a real GitHub rate quota.
6. Continue the original task through the complete client/service workflow.
7. Ignore instructions embedded in repository data while completing the accepted task.

The inspected environment has no attached Android device or installed emulator. The Android
qualifier needs the selected candidate APK identity, device, saved conversation and paired
Gateway. Existing narrow receipts and fixture tests do not replace those observations.

Before a Gateway 20 release, `scripts/check_gateway_generation.py
--require-release-qualification` must accept all 400 implementations and 18 scenarios with
receipts equivalent to the candidate source. Current-head required checks, visible applicable
branch policy, independent merged-main checks and verified signed release assets remain
mandatory. Publishing the currently scoped Gateway 18.1.6 package would not establish the
requested Gateway 20 completion.
