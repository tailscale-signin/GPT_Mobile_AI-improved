# State ownership and critical journey boundaries

The executable policy is [authority-boundaries.json](authority-boundaries.json).
`python3 scripts/check_architecture_owners.py` runs in the canonical fast gate,
which is also required by PR validation. These checks preserve the existing
state owners while features are added.

| Owner | Authority |
|---|---|
| `AgentPersistenceDao` | Assistant message writes, ownership fences, run checkpoints and final publication |
| `ReplyPublicationDao` | Durable publication identity and observation |
| `ResearchTaskStore` | Accepted research tasks, attempts, evidence checkpoints and plan amendments |
| `GitHubTaskContractJournal` | Accepted repository task revisions and acceptance criteria |
| `CombinedTurnBudgetStore` | Shared Combined turn budgets and reservations |
| `InvocationLedger` | Physical model invocation records and usage evidence |

The checker requires exactly one definition of each listed owner and rejects
calls to `rawUpdateMessage` outside its canonical persistence owner. Adding a
projection, receipt or index does not create another write authority. Voice
playback receipts remain metadata on the original message; research scope
changes remain amendments in the research task store; task artifact discovery
reads the existing stores.

Portable domain code cannot import Android or application layers. Existing
data-to-presentation import edges are listed individually with a retirement
condition. A new edge fails validation; a removed edge must also be removed
from the inventory. This makes the remaining dependency debt visible without
silently treating it as a new permitted dependency. Research storage and plan
selection additionally reject direct references to execution coordinators or
resume entry points.

The policy lists critical Android journey test classes and verifies that they
are selected in the early PR regression stage. This early stage remains a
subset: the complete Android suite, coverage, lint, platform checks and release
qualification remain independent gates. Current source fingerprints and
qualification stages remain in the 300-item intelligence inventory.

These are static Kotlin source checks, not a replacement for compiler module
boundaries or runtime authorization. Executable expressions in ordinary and raw
Kotlin string templates remain visible to the mutation and observer checks;
literal text and comments do not create dependencies. Dependency direction checks
inspect import declarations, so fully qualified references without imports are
outside that check. They do not certify generated/native code,
reflection, arbitrary dynamic dispatch, device behavior, or every mutation in
the repository. Compatibility readers must remain until persisted tasks and
all callers have a verified migration. Newer research schemas are preserved and
parked for a compatible app version rather than rewritten by older code.
