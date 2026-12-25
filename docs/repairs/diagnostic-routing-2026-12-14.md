# Diagnostics routing and delivery implementation

## Revision and intent

Repository: `tailscale-signin/GPT_Mobile_AI-improved`. Parent: draft PR #2651, `feature/windows-native-benchmark-kit`. This isolated implementation branch is `audit/diagnostic-routing-ui-20261214`, based on `5b5d1e2a13fabcf72b47c5a48da4921365f2f886`. The parent integrator is preserving concurrent PR updates, most recently reported as `c8a5df329d42966e72c1482d437134d7ace311ee`, and will regenerate revision-bound maps after combining sibling changes.

Intent recorded for this work: implement audit items R01–R06 and H08, using the existing selected-profile dispatcher, invocation ledger, retained explanation reservation, provider-wait owner, and fenced answer publication. No branch was pushed and no PR, issue, or external message was changed from this worktree.

## Production changes

| ID | Behavior and wiring | Qualification |
| --- | --- | --- |
| R01 | The integration workflow dialog offers **Application checks** and **AI-assisted checks**, stores an explicit accepted-task mode, and states that the app chooses and runs the authorized API checks. AI-assisted mode requires a separate selected-profile, no-tools result analysis. The retained task verdict stays incomplete until a completed, same-profile invocation receipt proves generation and inference. API work success and AI participation remain separate. | Mode/receipt gates, collector completion, UTF-8 limits and stage budgets execute in the host fixture. A complete `GitHubVerifiedSessionTest` scenario was added for the full suite. |
| R02 | `RequestDispatchContext` captures prepared route identity without claiming sending. `InvocationRoundAccounting` persists the actual provider receipt in invocation evidence. The diagnostics UI distinguishes requested identity/purpose, route digest, HTTP dispatch, inference dispatch, remote acceptance, generation, reported model/runtime, server request ID, and failure stage. App-generated reports have separate output ownership. | The host fixture checks unresolved, undispatched and completed observations, request ownership, and missing/invalid receipts. Full ledger persistence regressions were added. |
| R03 | Gateway metadata probes retain source profile/route digests, probe identity/purpose, network epoch and cooldown scope/age. A selected request that encounters a shared TCP/DNS failure keeps its own identity and the original probe's identity. Cached capability failures rebind only the requester. Existing endpoint-specific authentication/protocol behavior and bounded same-route read retry remain. | Real health/cache policy and negotiation code execute with simulated HTTP boundaries. Existing metadata retry tests verify one retry, shared read identity, caller context, and refusal to replay TLS/deterministic failures. |
| R04 | `openPrimarySession` checks both the request platform and final prepared platform against the selected UID, model, provider, URL and provider-connection UID. Prompt and sampling adjustments remain allowed. Existing dispatcher selection is exercised for primary, narrator, analysis, reviewer, continuation and repair purposes using factories that fail if another provider opens. | Prepared-identity tests and dispatcher spy tests pass. This proves the app factory boundary; it is not packet capture from a physical Gateway. |
| R05 | Blank LLAMA/OLLAMA model configuration displays as **Gateway default**, with runtime/model unresolved until observed. Served-model identity comes from validated provider text/tool lineage and is retained in that invocation's terminal receipt; conflicting IDs remain unresolved. On-device inference has a selected-profile identity without inventing HTTP dispatch. | Receipt/default-model and invalid model-ID tests pass. Full ledger tests cover terminal persistence and the on-device path. |
| R06 | The existing capability wait stays an initial, never-dispatched, bound-model recovery mechanism. It now explicitly excludes auxiliary and continuation purposes; new checkpoints additionally bind the selected profile UID. Original deadline, route/revision, fresh capabilities, and existing unstarted-tool-journal/remote-job protections remain. Blank default and nonprimary-purpose prerequisites are retained in failure evidence. | Eligibility, deadline, route/profile change, fresh network admission, concurrent refresh, TLS/authentication/isolation refusal and checkpoint schema tests pass. Full WorkManager/Room restart and physical connectivity recovery remain device qualification. |
| H08 | A fenced terminal answer receipt now retains a bounded manifest of exact-byte output owners and whether it covers the persisted body. Response diagnostics joins matching invocation generation, message/fence/content commit, and same-process exact-part measured draw. Missing or mismatched evidence stays unverified and cannot authorize regeneration. Existing answer-only synthesis eligibility is unchanged. | Receipt/manifest bounds, mismatched run/fence/body, missing generation, wrong draw identity/process/bytes, and app-report attribution tests pass. Existing synthesis eligibility tests explicitly keep LLAMA unsupported. No successful Android frame is inferred. |

### Required analysis budget and durable completion

Required AI-assisted analysis has a maximum **60-second** stage allowance. Optional explanations keep the existing **20-second** allowance. Both are capped by the remaining original task deadline and any active worker deadline; the selected provider's own deadline behavior remains in force. The stage uses at most **768 output tokens**, reduced by the selected profile's current allowance, and requires at least 256 tokens and five seconds before starting. The budget is recomputed immediately before opening the selected session and retained in its analysis diagnostic. Nothing renews the accepted task deadline.

The existing explanation reservation owns retries and reuse. A saved completed explanation is reused with its invocation proof. A generation failure retains the stage's invocation ID and typed failure code when observed. Its failure cannot erase the app's API receipts or turn an unsuccessful API criterion into success.

The no-tools collector now drains a normal `Completed` event through the invocation ledger. Previously terminating `transformWhile` at that event cancelled the upstream ledger and could record a successful response as `CANCELED`. The collector still stops invalid/tool-producing streams, bounds output by UTF-8 bytes, rejects mixed invocation ownership, and leaves final evidence validation with the existing explanation validator.

### Integration with sibling changes

The workflow UI consumes `GitHubIntegrationBudgetView` from the scheduling change and `GitHubFixtureTestMode.prompt(original, effectiveToolCalls)`. Unknown or zero effective allowance disables integration Run; runtime authorization and budget checks remain authoritative.

`GitHubVerifiedSession` calls the persistence owner's `GitHubEvidenceBook.checklist(...)` with the exact schedule plan and calls `recoverMissingProof(report)` before evidence planning while original task time remains. The latter only restores authenticated retained originals; it neither issues HTTP nor renews a deadline. These shared APIs must be integrated with this commit.

## Validation performed

Both reproducible scripts verify cached compiler/test dependencies against their pinned checksums and retain source hashes and explicit boundary ports in their receipts.

```bash
python3 scripts/validation/gateway_answer_delivery_host.py --dependencies <verified-jars> --out <new-output-directory>
python3 scripts/validation/profile_reasoning_host.py --dependencies <verified-jars> --out <new-output-directory>
```

- Gateway, execution-mode, receipt, health and delivery fixture: **49 tests passed**. It executes whole production helpers and source-exact declarations. Android message/HTTP/provider-event boundaries and the external DNS correlation gate are declared ports; no physical socket is opened by these tests.
- Provider reasoning/dispatcher fixture: **59 tests passed**, including the selected LLAMA child-purpose factory test and existing provider-limited synthesis tests. Its frozen dispatcher source hashes still match the implementation checkout.
- **ktlint 1.3.1 passed** on all changed and new Kotlin files after formatting. `git diff --check` passed.
- `bash scripts/validate-local.sh fast`: CI policy passed, then architecture validation stopped because this sparse checkout lacks `caption-core/src/commonMain/kotlin/dev/chungjungsoo/gptmobile/caption/CaptionSession.kt`. Gradle and Android tests were not reached. The parent integration must rerun the canonical command with complete architecture paths and regenerated maps.

The added full `GitHubVerifiedSessionTest` and `InvocationLedgerTest` cases were **not executed in this environment**. No Android SDK/device, Room restart, Compose frame, user Gateway availability, physical inference POST, or served 27B-model result is claimed. The code is implemented; those integration and runtime qualifications remain distinct from the successful host fixtures.

The per-ID source/test ledger is [diagnostic-routing-2026-12-14.json](diagnostic-routing-2026-12-14.json). Machine-readable receipts and exact logs are under [evidence/diagnostic-routing-2026-12-14](evidence/diagnostic-routing-2026-12-14).
