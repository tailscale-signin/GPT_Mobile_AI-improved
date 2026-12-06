# Intelligence discovery, progress and diagnostic fidelity

## Source and scope

This repair follows a supplied December 5 diagnostic capture and source review of
PR #2651, `feature/windows-native-benchmark-kit`. Review began at
`5bd61b52627c5bee03ec41769d804ed88c9774a1`; integration preserves the concurrent
benchmark/intelligence work through
`8be2fb0298c038efd6ac506fda2bc6568310f4fe`, the documentation cleanup at
`7faafff7d8c899179c49c299c1c8acd337f1a1ad`, and the Android-source ktlint workflow
update at `4cd29b85255df2c95af5b4cfe0fc218ed7562fcd`. Integration also retains the
concurrent tool-registry compile corrections at
`5817428af44d6ca735fa5b73a715bf776f292423`. Main was observed at
`6435462ac6f306d63b720205a9f2aafc33de1e4d`.

The installed capture is older than this source. The fixes below address gaps
reproduced against the current implementation. Historical diagnostic findings,
implemented source, scoped host checks, hosted Android qualification and physical
device behavior remain separate observations. Private conversations, credentials,
raw provider payloads and the supplied archive are not included in this change.

## 1. Recover an exact local discovery selector

Some provider proposals encode the `names` array as a JSON string and also add
`action: "names"`. The existing bounded encoded-array repair only handled calls
without an action. Consequently, the recovery reader could already be present in
the authorized catalog while successive discovery proposals exhausted argument
repair without selecting its schema.

`ProgressiveToolCatalog.canonicalArguments` now recognizes this precise local
selector form. It accepts only a small, unique list of exact visible tools already
in the catalog, whose simple object contracts do not declare an action. The
canonical request uses an actual array and `catalog_only: true`. Real backend
actions, composed or referenced schemas, hidden/unknown names, malformed lists,
extra selectors and explicit cold-acquisition requests remain unmodified and
subject to normal validation.

Selection does not execute a tool, acquire another connection, grant permission,
expand the available inventory, or reuse a previously rejected mutation. Current
availability and the original executor continue to govern the eventual read.

Behavioral coverage: `ProgressiveToolCatalogRecoveryTest` exercises the captured
shape, native array selection, hidden/unknown/mixed/duplicate/nested/oversized
names, invalid selector types, cold acquisition, and genuine backend action
contracts. Its full catalog execution assertions run in the normal Android unit
suite and the early regression subset.

## 2. Count changed issue evidence as progress

Re-reading an unchanged issue inventory can produce a new local pagination
operation ID, expiration time, saved-view identifier and whole-result digest.
Previously, the investigation progress key could treat these new capture
identities as useful evidence and continually reset its no-progress allowance.

`GitHubInvestigationProgress` now builds a scoped semantic progress identity for
native issue-list observations. It preserves repository, connection, query,
complete issue fields and coverage facts, while excluding local pagination lease
metadata and presentation controls. Object-key ordering does not create new
progress. A changed body, title, labels, comments, state, query, repository,
connection, page or coverage can still advance the investigation.

This key controls only investigation progress. It does not replace the original
result digest, alter a cursor, suppress a required live read, assert completeness,
or qualify a task. Saved-view pages retain their existing source/offset identity.
Restoring the same durable observations does not renew their progress allowance.
The existing bounded replan and terminal explanation can therefore activate after
repeated unchanged inventory results.

Behavioral coverage: `GitHubIssueInventoryProgressTest` covers empty and populated
inventories, source changes without an updated timestamp, scope isolation,
pagination, restoration, and saved-page identities. The original source-progress
and exhaustive-search contracts remain required.

## 3. Preserve nested diagnostic argument types

The diagnostic projector recursively inspected JSON-looking strings and returned
their parsed arrays or objects. A provider argument that was actually a string
could therefore appear in the exported record as a genuine array, contradicting
the validator and provider-wire type receipts. This made the wrong failure cause
appear plausible during review.

`DiagnosticValueProjector` now preserves the string boundary of nested values
after bounded inspection, retaining unchanged whitespace and escaped text.
`ChatDebugRedactor` preserves unchanged strings after inspecting their embedded
content. Top-level stored JSON still becomes a structured diagnostic record.
Embedded archives remain decoded before credential redaction;
depth, node, parse, character and expansion allowances remain enforced. Actual
array/object arguments retain their actual types. Retained string characters,
including whitespace, escapes and punctuation, share the aggregate row allowance
without charging already-counted traversal twice.

Behavioral coverage: `DiagnosticStoredValueTest` exercises encoded versus typed
arrays, nested object strings, redaction, archive expansion, malformed text, dense
values, recursion limits and aggregate budgets. The Room-to-staged-ZIP regression
`DiagnosticDatabaseSourceTest.stagedForensicToolArgumentsPreserveEncodedAndTypedArrays`
asserts the same exact string and actual array in both relevant export sections.
That integration test remains hosted qualification. These are diagnostic
projections, not permission to execute encoded content.

## Integration and qualification

The three regression classes are selected in the existing early Android step.
Its timeout, separate JUnit evidence, full-suite rerun, coverage and aggregate
required-verification gate remain intact. CI policy tests verify the selectors.
Generated source references and app inventory must match the integrated source.

The concurrent ktlint update introduced a workflow path absent from the scoped
release manifest. This repair registers that exact path and describes the
diagnostic fixes in the release metadata. The qualification mode, required
workflows and existing limitations remain unchanged.

Validation results and exact source hashes are recorded in the adjacent task
checkpoint and evidence directory. Scoped JVM checks use their declared source
and dependency boundaries; they cannot establish full Android lifecycle, Room,
WorkManager, provider, Windows or physical-device behavior.

| Observed local scope | Result |
| --- | --- |
| Canonical fast gate | 1,239 tests reported; 1,232 passed, seven conditional skips; regex and resource checks passed |
| Actual issue-progress owner and collaborators | 8 tests passed; the previous owner fails five of the same eight cases |
| Diagnostic files and exact discovery declarations | 26 tests passed; previous source fails eight; disconnecting only retained-string charging fails exactly two |
| CI policy tests | 25 passed; included in the canonical host population, not an additional distinct total |
| Complete Android compiler admission | Not admitted: verified memory/cgroup headroom is unknown |

Independent review identified a shared-character-accounting gap during development;
the final fix and targeted mutation control resolve it. The reviewer found no
remaining concrete blocker in the scoped patch. This is source review and scoped
qualification, not a claim that every repository defect is fixed.

The production and isolated unit-compiler memory gates remain unchanged. If the
environment cannot establish their required headroom, hosted CI must supply full
Android qualification. Passing a portable scope is not a substitute.

## Remaining design work identified by the audit

These are follow-up solutions, not claims of completed runtime repair:

1. **Task-scoped PR resolution for implementation requests.** The current latest-PR
   comparison path supports advisory reviews. An implementation request should
   resolve an eligible PR explicitly and bind its head to the accepted task before
   source reads or edits. Preserve account, repository and mutation authority;
   merely inspecting a branch must not silently change the saved workspace.
2. **Executable proof for compound requests.** Preserve conditions and the original
   user request while deriving subordinate diagnosis, implementation, validation
   and issue-resolution obligations. An unresolved generic clause should expose a
   concrete next proof step. Listing issues is not evidence of fixing them.
3. **Focused source acquisition.** Resume exact search frontiers and prioritize
   relevant source/test paths. A partial zero-match search must retain its
   incomplete status and must not displace an unfinished diagnosis with inventory
   refreshes.
4. **Saved-page note recovery.** Keep the current source-bound resize, delivery and
   checkpoint controls. Prefer bounded deterministic extraction for known result
   formats, and return a concrete alternative after an empty or invalid private
   reading response. A tool-free reading phase must never execute text markup.
5. **Draft and progress separation.** Exclude recognized progress from final-answer
   synthesis and diagnose unexpected text envelopes at the typed provider boundary.
   Preserve intentional JSON/code examples. The supplied evidence establishes
   contamination of an internal draft, not a user-visible raw-frame leak.
6. **Freshness-aware reporting.** Keep historical observations time-qualified and
   refresh only the mutable claims needed for a current-state conclusion. Preserve
   useful findings when another claim needs refresh.
7. **Scope-aware recovery explanations.** Distinguish provider-output completion,
   unfinished task acceptance, missing proof, note-reading limits and physical
   request allowances. A terminal provider response must not be interpreted as a
   completed engineering task.
8. **Runtime qualification.** Existing memory admission, durable waits, capability
   readiness and microphone ownership controls require exact-source integration
   and physical-device evidence where appropriate. Historical report counts alone
   cannot establish their current causal defects or successful repair.

No issue closure, main-branch merge or release publication is established by this
repair record. Shared-branch updates must retain concurrent commits and use an
expected-head update. Publication, if separately requested, still requires the
actual current PR and merged-main gates and signed asset verification.
