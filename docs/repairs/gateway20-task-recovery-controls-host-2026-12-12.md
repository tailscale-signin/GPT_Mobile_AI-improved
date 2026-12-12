# Source-bound task recovery control regression runner

Repository: `tailscale-signin/GPT_Mobile_AI-improved`, PR #2651.
Accepted branch: `feature/windows-native-benchmark-kit`.
Integration base: `c9e95d2b5`, isolated branch `kotlin-final-harness-20261212`.
Intent: refresh the two historical continuation cases and execute the two new
frozen-remaining-work recovery cases against the integrated Kotlin source.

The earlier continuation records named exact tests but did not retain a reusable
compiler recipe. `scripts/validation/task_recovery_controls_host.py` now copies
the complete production `GitHubTaskContinuity`, `TaskRecoveryAction`, and
`CurrentRequestContract` owners. It executes these four unchanged test methods:

- `completionWordingResumesTheSavedContractWithoutDroppingAdditionalInstructions`
- `remainingWorkReportsAndAppendedConstraintsRemainSubstantiveTurns`
- `fixEverythingPreservesTheAcceptedRootRestrictionsAndBudget`
- `quotedPastedNegatedAndExtendedFixEverythingCannotBecomeAControl`

The runner first verifies the current source hashes and generated compiler input
hashes from a successful `issue_planning_host.py` run. Those inputs supply the
actual request, lookup, review, repository, and issue classifiers. Additional
native acceptance, integration, renewal and continuation declarations are copied
from current production source, with their parent-file and declaration hashes
recorded. Test methods and their helper are exact slices from the production test
file. All selected code is recompiled; an earlier compiled jar is not accepted as
evidence that changed owners passed.

Message values use an explicit host data port. The unused answer-format object
contains no formatting result; accessing its formatting behavior throws. UI
selection, selected-workspace reconstruction and accepted queue transfer ports
cannot be instantiated and throw if reached. No authorization classifier is
replaced with a permissive result. The receipt discloses these boundaries.

The four methods passed on the integrated source. Their result covers task text,
source-message identity, unchanged budget flags, retained restrictions, and
whole-turn control classification. It does not qualify the other recovery tests,
Room, full `GitHubEvidenceBook` persistence, `ChatRepository` composition, native
dispatch, or physical Android process recovery. The two historical records should
be refreshed in place; running them again does not add two new evidence cases.

## Reproduce

Use the verified Kotlin 2.4.20/JUnit dependency directory with its
`pinned-sha256.json`. Both output directories must be outside the source checkout.

```sh
python3 scripts/validation/issue_planning_host.py \
  --repo . --dependencies /path/to/pinned-kotlin-dependencies \
  --out /tmp/current-issue-planning
python3 scripts/validation/task_recovery_controls_host.py \
  --repo . --dependencies /path/to/pinned-kotlin-dependencies \
  --planning-host /tmp/current-issue-planning \
  --out /tmp/current-task-recovery
```

The new runner refuses a changed planning recipe, stale source files, altered
compiler inputs, dependency mismatches, and an existing nonempty output
directory. It verifies source, fixture, recipe and compiler-input hashes again
before recording a passing receipt.
