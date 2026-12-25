# Bound repository wrapper qualification

The current working-tree `GitHubBoundRepositoryTool.kt` and the entire existing
`GitHubBoundRepositoryToolTest.kt` compiled successfully with portable Kotlin/JVM.
All **12 tests passed** (JUnit execution time: **0.193 seconds**). The compiler
produced no warnings or errors. No production or repository test file was changed
by this qualification.

The observed Git HEAD was `d6259e4acee530b5fd3f3d6bc023642f5373334a`. These results
qualify the working-tree source hashes in `fixed/receipt.json`, including the
uncommitted integration changes; they do not assert that those changes already
exist in that commit. All captured source parents were rechecked after testing
and still matched the receipt.

## Behavior covered

The complete test class exercises source binding after repository admission,
retention of the actual dispatched arguments, rejection when a PR head changes
between preparation and dispatch, and typed source-resolution rejection through
direct, prepared and child-tool boundaries. Existing negative cases cover foreign
repositories and URL aliases, numbered read-reference write/retarget denial,
incorrect connection ownership, unauthorized lifecycle/source operations,
account-discovery scope transitions, malformed targets and cursor-based scope
bypass. Authorized upstream reads preserve their exact foreign revision while
the selected write destination remains bound.

The compiler inputs include the entire wrapper, entire test class, and complete
repository target policy, action identity, repository-input normalization,
operation-family, argument-normalization and search/inventory validation owners.
Other dependencies use exact production declarations for native facade argument
translation, read-reference admission, coroutine receipt observation, schema
validation, authority-stop classification and closed action vocabularies. The
receipt describes and hashes every extraction. Only uninstantiated ancillary DTO
slots use opaque type aliases; no permission predicate, evidence-producing
operation or security admission rule is replaced with a permissive stub.

## Negative-control result

A separate temporary compilation changed only the prepared-dispatch source
recheck condition to `false`. The same complete 12-test class then produced
**11 passes and 1 expected failure** (0.186 seconds):

`preparedOperationRejectsAPrHeadChangedBeforeItsDispatch`

The failure reported expected `GITHUB_TASK_SOURCE_MISMATCH` but actual `null`.
This establishes that the regression detects removal of the intended source-head
recheck. The mutation affected only `mutation/sources/GitHubBoundRepositoryTool.kt`,
never the repository source.

## Reproduction and evidence

Run `python3 /tmp/gptmobile-audit-3414/bound-repository-validation/run.py` for the
unchanged production qualification. Run the same command with
`--out /tmp/gptmobile-audit-3414/bound-repository-validation/mutation --mutation omit-source-recheck`
for the intentionally failing negative control.

The runner uses the existing dependency jars under `/tmp/gptmobile-d7a45-tools`,
Kotlin 2.4.20, JVM target 17, a 768 MiB compiler heap and a 512 MiB JUnit heap.
It does not modify `/tmp/gptmobile-audit-3414/latest-pr-acceptance-validation/run.py`.

Evidence is recorded in `fixed/receipt.json`, `fixed/compile.log`,
`fixed/junit.log`, `mutation/receipt.json` and `mutation/junit.log`.

## Qualification boundary

This is a full-wrapper portable unit qualification with real admission and
normalization declarations. It does not qualify Android, Room, HTTP execution,
live current-grant admission or full AgentRunner integration. The real coroutine
receipt observer compiles, but this test class does not explicitly exercise an
installed observer callback. Existing wrapper tests supply their source-binding
callbacks; the task-source resolver itself is qualified separately. Hosted full
application checks remain necessary.
