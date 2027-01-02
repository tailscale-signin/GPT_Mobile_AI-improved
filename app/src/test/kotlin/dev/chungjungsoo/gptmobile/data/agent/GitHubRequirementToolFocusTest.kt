package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook
import dev.chungjungsoo.gptmobile.data.github.GitHubIssueRemediation
import dev.chungjungsoo.gptmobile.data.github.GitHubNextActionMode
import dev.chungjungsoo.gptmobile.data.github.GitHubRequestCompletion
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubRequirementToolFocusTest {
    @Test fun invalidInventoryCannotScheduleAmbiguousWorkOrAppearReadyForVerification() {
        val duplicate = checkpoint(row("github_pr:list"), row("github_pr:list"))
        val malformed = JsonObject(duplicate + ("acceptance_ledger" to JsonPrimitive("damaged")))
        val missingRows = JsonObject(duplicate + ("acceptance_ledger" to JsonObject(emptyMap())))
        for (report in listOf(duplicate, malformed, missingRows)) {
            val decision = GitHubNextActionPolicy.decide(report) { _, _ -> true }
            assertEquals(GitHubNextActionPolicy.Action.WAIT, decision.action)
            assertEquals("ACCEPTANCE_INVENTORY_INVALID", decision.reason)
            assertNull(decision.focus)
            val uncertain = JsonObject(report + ("execution_ledger" to buildJsonObject { put("unresolved_remote_outcomes", 1) }))
            assertEquals(GitHubNextActionPolicy.Action.RECONCILE, GitHubNextActionPolicy.decide(uncertain) { _, _ -> true }.action)
        }
        val valid = checkpoint(row("github_pr:list"))
        val decision = GitHubNextActionPolicy.decide(valid) { _, _ -> true }
        assertEquals(GitHubNextActionPolicy.Action.ACQUIRE, decision.action)
        val selected = decision.snapshot(GitHubNextActionMode.ACTIVE, null)
        assertNull(GitHubNextActionPolicy.selectedCriterion(listOf(row("github_pr:list"), row("github_pr:list")), selected))
    }

    @Test fun unavailableCompactReadUsesOnlyTheAuthorizedFullActionAndReturnsToCompactForList() {
        val tools = definitions("github_pr_inspect", "github_pr")
        val catalog = ProgressiveToolCatalog(tools, "Review the pull request", githubMode = true)
        val allowed = tools + catalog.definition
        val report = checkpoint(row("github_pr:reviews"))
        catalog.focusRequirement(report)
        val selected = catalog.selected(allowed)
        assertEquals("github_pr__native", catalog.focusedOperation(selected))
        assertEquals(GitHubActionSchema.project(tools.last(), "reviews"), selected.single { it.name == "github_pr__native" })
        assertNull(catalog.focusedOperation(listOf(tools.first(), catalog.definition)))
        catalog.focusRequirement(checkpoint(row("github_pr:list")))
        assertEquals("github_pr_inspect__native", catalog.focusedOperation(catalog.selected(allowed)))
        val limited = ProgressiveToolCatalog(tools.take(1), "Review the pull request", githubMode = true)
        assertEquals(GitHubNextActionPolicy.Action.DISCOVER, limited.nextAction(report).action)
    }

    @Test fun unfinishedCiProofSelectsItsReadAndPredicateInsteadOfTheParentContract() {
        val proof = buildJsonObject {
            put("acceptance_state", "NOT_TESTED")
            put("evidence_producer", "VALIDATION_JOBS")
        }
        val passed = JsonObject(proof + ("acceptance_state" to JsonPrimitive("PASS")) + ("evidence_producer" to JsonPrimitive("SOURCE_OBSERVATION")))
        for (state in listOf("BLOCKED", "NOT_TESTED")) {
            val item = JsonObject(
                row("review", state = state) + buildJsonObject {
                    put("criterion_contract", buildJsonObject { put("evidence_producer", "REQUEST_SPECIFIC") })
                    put("proof_obligations", JsonArray(listOf(passed, proof)))
                    put("acceptance_mismatch", "SUBORDINATE_PROOF_REQUIRED")
                    if (state == "NOT_TESTED") put("blocker_code", "MATCHING_EVIDENCE_MISSING")
                }
            )
            val decision = GitHubNextActionPolicy.decide(checkpoint(item)) { operation, action -> operation == "github_ci" && action == "runs" }
            assertEquals(GitHubNextActionPolicy.Action.ACQUIRE, decision.action)
            assertEquals(mapOf("github_ci" to "runs"), decision.focus?.actions)
            val packet = decision.snapshot(GitHubNextActionMode.ACTIVE, null)["proof_obligation"] as JsonObject
            assertEquals(JsonPrimitive("EXECUTED_VALIDATION_AT_REVISION"), packet["verification_predicate"])
            assertEquals(JsonPrimitive(false), packet["completion_authority"])
            val gated = JsonObject(item + ("waiting_for_approval" to JsonPrimitive(true)))
            assertNull(GitHubNextActionPolicy.decide(checkpoint(gated)) { _, _ -> true }.focus)
        }
    }

    @Test fun conditionalProofUsesBoundReadActionsAndDraftVerificationUsesItsOwnProducer() {
        fun target(phase: String, producer: String) = JsonObject(
            row("condition", state = "BLOCKED") + buildJsonObject {
                put("criterion_contract", buildJsonObject { put("evidence_producer", "REVISION_AND_TESTS") })
                put("acceptance_mismatch", "SUBORDINATE_PROOF_REQUIRED")
                val proof = buildJsonObject {
                    put("acceptance_state", "NOT_TESTED")
                    put("phase", phase)
                    put("evidence_producer", producer)
                }
                put("proof_obligations", JsonArray(listOf(proof)))
            }
        )
        val condition = target("CONDITIONAL_RESOLUTION", "REQUEST_SPECIFIC")
        val read = GitHubNextActionPolicy.decide(checkpoint(condition)) { tool, action -> tool == "github_issue" && action == "context" }
        assertEquals(GitHubNextActionPolicy.Action.ACQUIRE, read.action)
        assertEquals(mapOf("github_issue" to "context"), read.focus?.actions)
        val draft = target("ACCEPTED_CONDITIONS", "DRAFT_PULL_REQUEST")
        val verify = GitHubNextActionPolicy.decide(checkpoint(draft)) { tool, action -> tool == "github_pr" && action == "list" }
        assertEquals(GitHubNextActionPolicy.Action.ACQUIRE, verify.action)
        assertEquals(mapOf("github_pr" to "list"), verify.focus?.actions)
        val write = GitHubNextActionPolicy.decide(checkpoint(draft)) { _, action -> action == "create" }
        assertNull(write.focus)
    }

    @Test fun selectedActionCarriesItsAcceptedProofObligationWhilePrerequisitesStillGateWrites() {
        val catalog = ProgressiveToolCatalog(definitions("github_ci", "github_pr"), "Verify CI before merge", githubMode = true)
        val checks = JsonObject(row("github_ci:runs") + ("criterion_contract" to buildJsonObject { put("evidence_producer", "VALIDATION_JOBS") }))
        val merge = JsonObject(row("github_pr:merge") + ("pending_dependencies" to JsonArray(listOf(JsonPrimitive("github_ci:runs")))))
        val decision = catalog.nextAction(checkpoint(checks, merge))
        assertEquals("github_ci:runs", decision.focus?.criterion)
        val packet = decision.snapshot(GitHubNextActionMode.ACTIVE, null)["proof_obligation"] as JsonObject
        assertEquals(JsonPrimitive("EXECUTED_VALIDATION_AT_REVISION"), packet["verification_predicate"])
        assertEquals(JsonPrimitive(false), packet["completion_authority"])
        assertEquals(1, decision.deferredCount)
    }

    @Test fun missingResourcePrerequisitesChooseTheirReadBeforeTheBlockedOperation() {
        val catalog = ProgressiveToolCatalog(definitions("github_ci", "github_issue", "github_pr"), "Verify integration", githubMode = true)
        fun blocked(id: String, code: String) = JsonObject(row(id, state = "BLOCKED") + ("blocker_code" to JsonPrimitive(code)))
        val plan = catalog.nextAction(checkpoint(blocked("github_ci:logs", "WORKFLOW_RUN_OR_JOB_REQUIRED")))
        assertEquals(GitHubNextActionPolicy.Action.ACQUIRE, plan.action)
        assertEquals(mapOf("github_ci" to "runs"), plan.focus?.actions)
        assertEquals("PREREQUISITE", plan.focus?.stage)
        val gated = JsonObject(row("github_issue:update") + ("readiness" to buildJsonObject { put("authorization", "REVALIDATION_REQUIRED") }))
        val independent = catalog.nextAction(checkpoint(gated, blocked("github_ci:logs", "OPERATION_FAILED"), row("github_pr:list")))
        assertEquals("github_pr:list", independent.focus?.criterion)
        assertEquals(2, independent.deferredCount)
        val waiting = catalog.nextAction(checkpoint(gated, blocked("github_ci:logs", "OPERATION_FAILED")))
        assertEquals(GitHubNextActionPolicy.Action.WAIT, waiting.action)
        assertNull(waiting.focus)
    }

    @Test fun recoveryContractSurvivesAnUnrelatedFocusAndCannotAddAnUnauthorizedTool() {
        val definitions = definitions("github_ci", "github_issue", "github_context")
        val catalog = ProgressiveToolCatalog(definitions, "Review the repository", githubMode = true, contextCeilingTokens = 5632)
        val ci = definitions.single { it.name == "github_ci__native" }
        val exact = requireNotNull(catalog.admitRecoveryAction(ci, "jobs"))
        catalog.focusRequirement(checkpoint(row("github_issue:list")))
        val selected = catalog.selected(definitions + catalog.definition)
        assertEquals(exact, selected.first())
        assertEquals(ci.name, catalog.focusedOperation(selected))
        assertNull(catalog.admitRecoveryAction(GitHubOperationTool.definition("github_pr", "github_pr__foreign"), "list"))
        assertNull(catalog.admitRecoveryAction(ci, "cancel"))
        assertTrue(catalog.selected(listOf(catalog.definition)).none { it.name == ci.name })
    }

    @Test fun tightCiDiagnosisStartsWithItsRequiredReadContracts() {
        val definitions = definitions("github_context", "github_ci", "github_pr", "github_issue")
        val catalog = ProgressiveToolCatalog(definitions, "Diagnose CI failures", githubMode = true, contextCeilingTokens = 5632)
        val selected = catalog.selected(definitions + catalog.definition)
        assertEquals(GitHubActionSchema.project(definitions[0], "status"), selected.single { it.name == definitions[0].name })
        assertEquals(GitHubActionSchema.project(definitions[1], "runs"), selected.single { it.name == definitions[1].name })
    }

    @Test fun nextFocusSkipsPassedOptionalAndUnauthorizedCriteria() {
        val checkpoint = checkpoint(
            row("github_issue:context", state = "PASS"),
            JsonObject(row("github_commit:commit") + ("required" to JsonPrimitive(false))),
            JsonObject(row("github_issue:update") + ("readiness" to buildJsonObject { put("authorization", "NOT_AUTHORIZED") })),
            row("github_ci:jobs")
        )
        val focus = requireNotNull(GitHubRequirementToolFocus.next(checkpoint))
        assertEquals(listOf("github_ci"), focus.operations)
        assertEquals(mapOf("github_ci" to "jobs"), focus.actions)
        assertEquals(focus, GitHubRequirementToolFocus.next(JsonObject(checkpoint + ("completion_verified" to JsonPrimitive(true)))))
        assertNull(GitHubRequirementToolFocus.next(checkpoint(row("unrelated", "An unspecified observation"))))
    }

    @Test fun issueIntakeAndUnfinishedPhasesDriveSelectionWithoutChangingScope() {
        val inventory = row(GitHubRequestCompletion.id(GitHubIssueRemediation.INVENTORY_REQUIREMENT), GitHubIssueRemediation.INVENTORY_REQUIREMENT)
        assertEquals(mapOf("github_issue" to "list"), GitHubRequirementToolFocus.next(checkpoint(inventory))?.actions)
        val expected = mapOf("DIAGNOSIS" to "github_issue", "CHANGE" to "github_stage_patch", "TEST" to "github_ci", "CLOSURE" to "github_issue")
        for ((stage, first) in expected) {
            val focus = requireNotNull(GitHubRequirementToolFocus.next(checkpoint(row("broad", "Implement all repairs and verify the repository"), issuePhase(1, stage))))
            assertEquals(stage, first, focus.operations.first())
        }
        val unblocked = GitHubRequirementToolFocus.next(checkpoint(issuePhase(1, "TEST", "BLOCKED"), issuePhase(2, "DIAGNOSIS")))
        assertEquals("github_issue", unblocked?.operations?.first())
    }

    @Test fun aCompletedGroupNeverReentersTheNextRequirementFocus() {
        val completed = JsonObject(issuePhase(1, "TEST") + ("state" to JsonPrimitive("PASS")))
        val focus = GitHubRequirementToolFocus.next(checkpoint(completed, issuePhase(2, "CHANGE")))
        assertEquals("github_stage_patch", focus?.operations?.first())
    }

    @Test fun focusReusesExactContractsAndChangesOnlyTheAdvertisedWindow() {
        val definitions = definitions("github_issue", "github_read", "github_stage_patch", "github_commit", "github_ci", "github_context")
        var acquisitions = 0
        val catalog = ProgressiveToolCatalog(definitions, "Fix all open issues", acquireCold = { _, _ ->
            acquisitions++
            emptyList()
        }, githubMode = true)
        val checkpoint = checkpoint(row("github_ci:jobs"))
        assertTrue(catalog.focusRequirement(checkpoint))
        val selected = catalog.selected(definitions + catalog.definition)
        val ci = selected.first { it.name == "github_ci__native" }
        val original = definitions.single { it.name == ci.name }
        assertEquals(GitHubActionSchema.project(original, "jobs"), ci)
        assertEquals(ci, GitHubActionSchema.authorized(original, ci))
        assertEquals(original, definitions.single { it.name == ci.name })
        assertTrue(selected.any { it.name == ProgressiveToolCatalog.NAME })
        assertFalse(catalog.focusRequirement(checkpoint))
        assertEquals(0, acquisitions)
        assertTrue(catalog.selected(listOf(catalog.definition)).all { it.name == ProgressiveToolCatalog.NAME })
    }

    @Test fun implementationPhaseRetainsFocusWithoutAnExactActionProjection() {
        val definitions = definitions("github_read", "github_stage_patch", "github_commit", "github_ci")
        val catalog = ProgressiveToolCatalog(definitions, "Fix all open issues", githubMode = true)
        val stage = definitions.single { it.name == "github_stage_patch__native" }
        catalog.focusRequirement(checkpoint(issuePhase(1, "CHANGE")))
        val selected = catalog.selected(definitions + catalog.definition)
        assertEquals(stage.name, catalog.focusedOperation(selected))
        assertNull(catalog.focusedOperation(listOf(catalog.definition)))
        catalog.focusRequirement(JsonObject(checkpoint(issuePhase(1, "CHANGE")) + ("completion_verified" to JsonPrimitive(true))))
        assertEquals(stage.name, catalog.focusedOperation(catalog.selected(definitions + catalog.definition)))
    }

    @Test fun schedulerFavorsTheRootOfALongerUnresolvedDependencyChain() {
        val catalog = ProgressiveToolCatalog(definitions("github_ci", "github_issue", "github_pr"), "Inspect the repository", githubMode = true)
        fun depends(id: String, dependency: String) = JsonObject(row(id) + ("pending_dependencies" to JsonArray(listOf(JsonPrimitive(dependency)))))
        val plan = catalog.nextAction(
            checkpoint(
                row("github_ci:jobs"),
                row("github_issue:list"),
                depends("github_ci:logs", "github_ci:jobs"),
                depends("github_issue:context", "github_issue:list"),
                depends("github_pr:context", "github_issue:context")
            )
        )
        assertEquals("github_issue:list", plan.focus?.criterion)
        assertEquals(1, plan.dependentCount)
    }

    @Test fun focusedActionPrefetchesOnlyItsAuthorizedEvidenceSource() {
        val definitions = definitions("github_commit", "github_stage_patch", "github_issue")
        val catalog = ProgressiveToolCatalog(definitions, "Inspect the repository", githubMode = true)
        catalog.focusRequirement(checkpoint(row("github_commit:commit_staged_patch")))
        val selected = catalog.selected(definitions + catalog.definition)
        assertTrue(selected.any { it.name == "github_stage_patch__native" })
        assertTrue(catalog.selected(definitions.filter { it.name != "github_stage_patch__native" } + catalog.definition).none { it.name == "github_stage_patch__native" })
    }

    @Test fun currentCriterionExcludesDistractorsAndReleasesOnlyTheNewOutstandingPhase() {
        val distractions = listOf("github_archive_overview", "github_historical_status").map {
            AgentToolDefinition(it, "Historical repository archive overview", buildJsonObject { put("type", "object") }, capabilities = setOf(AgentToolCapability.GITHUB))
        }
        val definitions = definitions("github_ci", "github_issue") + distractions
        val catalog = ProgressiveToolCatalog(definitions, "Inspect repository issues and CI", githubMode = true)
        val allowed = definitions + catalog.definition
        catalog.focusRequirement(checkpoint(row("github_ci:jobs"), row("github_issue:list", state = "PASS")))
        assertEquals(setOf("github_ci__native", ProgressiveToolCatalog.NAME), catalog.selected(allowed).map { it.name }.toSet())
        assertEquals("OUTSIDE_CURRENT_REQUIREMENT", catalog.selectionOmissions(allowed)[distractions.first().name])
        catalog.focusRequirement(checkpoint(row("github_ci:jobs", state = "PASS"), row("github_issue:list")))
        assertEquals(setOf("github_issue__native", ProgressiveToolCatalog.NAME), catalog.selected(allowed).map { it.name }.toSet())
        assertEquals(GitHubActionSchema.project(definitions[1], "list"), catalog.selected(allowed).first { it.name == "github_issue__native" })
    }

    @Test fun fullyVerifiedAcceptanceRetiresOffersAndAReopenedCriterionRestoresOnlyItsOwnAction() {
        val definitions = definitions("github_ci", "github_issue")
        val catalog = ProgressiveToolCatalog(definitions, "Inspect repository issues and CI", githubMode = true)
        fun completed(vararg rows: JsonObject) = buildJsonObject {
            put("completion_verified", true)
            put(
                "acceptance_ledger",
                buildJsonObject {
                    put("completion_verified", true)
                    put("requirements", JsonArray(rows.toList()))
                }
            )
        }
        val allowed = definitions + catalog.definition
        val done = completed(row("github_ci:jobs", state = "PASS"), row("github_issue:list", state = "PASS"))
        assertEquals("DELIVER_VERIFIED_RESULT", catalog.nextAction(done).reason)
        assertTrue(catalog.focusRequirement(done))
        assertTrue(catalog.selected(allowed).isEmpty())
        assertFalse(catalog.focusRequirement(done))
        val contradictory = completed(row("github_ci:jobs", state = "PASS"), row("github_issue:list"))
        assertFalse(catalog.nextAction(contradictory).reason == "DELIVER_VERIFIED_RESULT")
        assertTrue(catalog.focusRequirement(contradictory))
        assertEquals(setOf("github_issue__native", ProgressiveToolCatalog.NAME), catalog.selected(allowed).map { it.name }.toSet())
        val unresolved = JsonObject(done + ("execution_ledger" to buildJsonObject { put("unresolved_remote_outcomes", 1) }))
        assertEquals(GitHubNextActionPolicy.Action.RECONCILE, catalog.nextAction(unresolved).action)
        catalog.focusRequirement(unresolved)
        assertTrue(catalog.selected(allowed).any { it.name == ProgressiveToolCatalog.NAME })
    }

    @Test fun dispatchedDiscoveryCannotPinAnObsoleteActionOverTheCurrentCriterion() = runTest {
        val definitions = definitions("github_ci")
        val catalog = ProgressiveToolCatalog(definitions, "Inspect repository CI", githubMode = true)
        catalog.execute(
            "discover-logs",
            buildJsonObject {
                put("names", JsonArray(listOf(JsonPrimitive(definitions.single().name))))
                put("action", "logs")
            }
        )
        val report = checkpoint(row("github_ci:jobs"))
        val allowed = definitions + catalog.definition
        catalog.focusRequirement(report)
        assertEquals(GitHubActionSchema.project(definitions.single(), "logs"), catalog.selected(allowed).first())
        catalog.recordObservation(definitions.single().name, AgentToolResult("read-logs", ToolResultContent.Text("Observed logs"), false), arguments = buildJsonObject { put("action", "logs") })
        catalog.focusRequirement(report)
        assertEquals(GitHubActionSchema.project(definitions.single(), "jobs"), catalog.selected(allowed).first())
    }

    @Test fun absentCheckpointAndChangedAuthorizedContractsInvalidateTerminalOffers() {
        val definition = definitions("github_ci").single().copy(githubSelectedRepository = "owner/repo", githubSelectedRef = "main")
        val done = buildJsonObject {
            put("completion_verified", true)
            put(
                "acceptance_ledger",
                buildJsonObject {
                    put("completion_verified", true)
                    put("requirements", JsonArray(listOf(row("github_ci:jobs", state = "PASS"))))
                }
            )
        }
        fun ready(): ProgressiveToolCatalog {
            val catalog = ProgressiveToolCatalog(listOf(definition), "Inspect repository CI", githubMode = true)
            catalog.focusRequirement(checkpoint(row("github_ci:jobs")))
            catalog.selected(listOf(definition, catalog.definition))
            catalog.focusRequirement(done)
            assertTrue(catalog.selected(listOf(definition, catalog.definition)).isEmpty())
            return catalog
        }
        val lost = ready()
        assertTrue(lost.selected(emptyList(), observeAuthorization = false).isEmpty())
        assertTrue(lost.selected(listOf(definition, lost.definition)).isEmpty())
        assertTrue(lost.focusRequirement(null))
        assertTrue(lost.selected(listOf(definition, lost.definition)).isNotEmpty())
        lost.focusRequirement(done)
        assertTrue(lost.selected(listOf(definition, lost.definition)).isNotEmpty())
        lost.focusRequirement(JsonObject(done + ("telemetry_note" to JsonPrimitive("new scheduling observation"))))
        assertTrue(lost.selected(listOf(definition, lost.definition)).isNotEmpty())
        val revoked = ready()
        assertEquals(listOf(revoked.definition), revoked.selected(listOf(revoked.definition)))
        val changed = ready()
        val newHead = definition.copy(githubSelectedRef = "b".repeat(40))
        changed.bindExecutionContracts(listOf(newHead))
        changed.focusRequirement(done)
        assertTrue(changed.selected(listOf(newHead, changed.definition)).isNotEmpty())
        changed.focusRequirement(checkpoint(row("github_ci:jobs")))
        assertEquals(GitHubActionSchema.project(newHead, "jobs"), changed.selected(listOf(newHead, changed.definition)).first())
    }

    @Test fun verifiedWorkStaysClosedDuringOutputRepairButUncertaintyStillWins() {
        val definitions = definitions("github_ci", "github_context")
        val catalog = ProgressiveToolCatalog(definitions, "Inspect repository CI", githubMode = true)
        val allowed = definitions + catalog.definition
        catalog.focusRequirement(checkpoint(row("github_ci:jobs")))
        catalog.selected(allowed)
        val pending = dev.chungjungsoo.gptmobile.data.github.outputValidationReport()
        val decision = catalog.nextAction(pending)
        assertEquals(GitHubNextActionPolicy.Action.VERIFY, decision.action)
        assertEquals("FINAL_OUTPUT_VALIDATION", decision.reason)
        val execution = pending.getValue("execution_ledger") as JsonObject
        val resumeVerification = JsonObject(pending + ("execution_ledger" to JsonObject(execution + ("recovery" to JsonPrimitive("RESUME_VERIFICATION")))))
        assertEquals("FINAL_OUTPUT_VALIDATION", catalog.nextAction(resumeVerification).reason)
        val userDecision = JsonObject(pending + ("execution_ledger" to JsonObject(execution + ("recovery" to JsonPrimitive("USER_INPUT_REQUIRED")))))
        assertEquals("USER_INPUT_REQUIRED", catalog.nextAction(userDecision).reason)
        catalog.focusRequirement(pending)
        assertTrue(catalog.selected(allowed).isEmpty())
        assertTrue(catalog.selected(emptyList(), observeAuthorization = false).isEmpty())
        assertEquals(JsonPrimitive(false), pending["completion_verified"])
        val unknown = JsonObject(pending + ("execution_ledger" to buildJsonObject { put("unresolved_remote_outcomes", 1) }))
        assertEquals(GitHubNextActionPolicy.Action.RECONCILE, catalog.nextAction(unknown).action)
        catalog.focusRequirement(unknown)
        assertEquals(setOf("github_context__native", ProgressiveToolCatalog.NAME), catalog.selected(allowed).map { it.name }.toSet())
        val expired = JsonObject(pending + ("stage_budget" to buildJsonObject { put("stop_reason", "ACCEPTED_TASK_DEADLINE_REACHED") }))
        assertEquals("AUTHORIZE_NEW_TIME_WINDOW", catalog.nextAction(expired).reason)
        val output = pending.getValue("final_output") as JsonObject
        val stale = JsonObject(pending + ("final_output" to JsonObject(output + ("verification_epoch" to JsonPrimitive(1)))))
        assertFalse(catalog.nextAction(stale).reason == "FINAL_OUTPUT_VALIDATION")
        catalog.focusRequirement(stale)
        assertTrue(catalog.selected(allowed).isNotEmpty())
    }

    @Test fun waitingOrVerificationRetiresTheOldCriterionProjectionAndCanResumeIt() {
        val definitions = definitions("github_ci", "github_issue")
        val catalog = ProgressiveToolCatalog(definitions, "Inspect the repository", githubMode = true)
        val active = checkpoint(row("github_ci:jobs"))
        val original = definitions.single { it.name == "github_ci__native" }
        for (terminal in listOf(
            JsonObject(active + ("execution_ledger" to buildJsonObject { put("recovery", "USER_INPUT_REQUIRED") })),
            JsonObject(active + ("stage_budget" to buildJsonObject { put("acquisition_allowed", false) })),
            JsonObject(active + ("observation_state" to JsonPrimitive("WAITING_FOR_CI")))
        )) {
            assertTrue(catalog.focusRequirement(active))
            val projected = catalog.selected(definitions + catalog.definition).single { it.name == original.name }
            assertEquals(GitHubActionSchema.project(original, "jobs"), projected)
            assertTrue(catalog.focusRequirement(terminal))
            assertEquals(GitHubActionSchema.initialRead(original), catalog.selected(definitions + catalog.definition).single { it.name == original.name })
            assertFalse(catalog.focusRequirement(terminal))
            assertTrue(catalog.selected(listOf(catalog.definition)).none { it.name == original.name })
        }
    }

    @Test fun reconciliationRetainsReadFocusWithoutAnOrdinaryOutstandingCriterion() {
        val definitions = definitions("github_context", "github_ci")
        val catalog = ProgressiveToolCatalog(definitions, "Inspect the repository", githubMode = true)
        val pending = JsonObject(checkpoint() + ("execution_ledger" to buildJsonObject { put("unresolved_remote_outcomes", 1) }))
        assertEquals(GitHubNextActionPolicy.Action.RECONCILE, catalog.nextAction(pending).action)
        assertTrue(catalog.focusRequirement(pending))
        val context = definitions.single { it.name == "github_context__native" }
        val selected = catalog.selected(definitions + catalog.definition)
        assertEquals(context.name, catalog.focusedOperation(selected))
        assertEquals(GitHubActionSchema.project(context, "recovery"), selected.single { it.name == context.name })
        val expired = JsonObject(pending + ("stage_budget" to buildJsonObject { put("stop_reason", "ACCEPTED_TASK_DEADLINE_REACHED") }))
        assertTrue(catalog.focusRequirement(expired))
        assertNull(catalog.focusedOperation(catalog.selected(definitions + catalog.definition)))
    }

    @Test fun explicitDiscoveryActionsAndRecoveryDependenciesSurviveLaterFocus() = runTest {
        val recovery = AgentToolDefinition("read_recovery_context", "Read saved receipts", buildJsonObject { put("type", "object") })
        val decision = AgentToolDefinition("user_decision", "Request an authorized decision", buildJsonObject { put("type", "object") }, capabilities = setOf(AgentToolCapability.USER_DECISION))
        val dependency = AgentToolDefinition("source_guard", "Read the selected source scope", buildJsonObject { put("type", "object") })
        val read = GitHubOperationTool.definition("github_read", "github_read__native").copy(dependsOn = setOf(dependency.name))
        val definitions = definitions("github_ci", "github_issue") + listOf(recovery, decision, dependency, read)
        val catalog = ProgressiveToolCatalog(definitions, "Fix all issues", githubMode = true)
        catalog.execute(
            "explicit-logs",
            buildJsonObject {
                put("names", JsonArray(listOf(JsonPrimitive("github_ci__native"))))
                put("action", "logs")
            }
        )
        catalog.focusRequirement(checkpoint(issuePhase(1, "DIAGNOSIS")))
        val selected = catalog.selected(definitions + catalog.definition)
        val original = definitions.single { it.name == "github_ci__native" }
        assertEquals(GitHubActionSchema.project(original, "logs"), selected.single { it.name == original.name })
        assertTrue(selected.any { it.name == recovery.name })
        assertTrue(selected.any { it.name == decision.name })
        assertTrue(selected.any { it.name == dependency.name })
        assertTrue(selected.indexOfFirst { it.name == dependency.name } < selected.indexOfFirst { it.name == read.name })
    }

    @Test fun changedSemanticContractsInvalidateFocusButDocumentationDoesNot() {
        val initial = GitHubOperationTool.definition("github_ci", "github_ci__native")
        val catalog = ProgressiveToolCatalog(listOf(initial), "Inspect workflow jobs", githubMode = true)
        val checkpoint = checkpoint(row("github_ci:jobs"))
        catalog.focusRequirement(checkpoint)
        val docs = initial.copy(description = "Updated documentation")
        catalog.bindExecutionContracts(listOf(docs))
        assertFalse(catalog.focusRequirement(checkpoint))
        val properties = initial.inputSchema.getValue("properties").jsonObject
        val bounded = JsonObject(properties.getValue("run_id").jsonObject + ("maximum" to JsonPrimitive(12345)))
        val changed = initial.copy(inputSchema = JsonObject(initial.inputSchema + ("properties" to JsonObject(properties + ("run_id" to bounded)))))
        catalog.bindExecutionContracts(listOf(changed))
        assertTrue(catalog.focusRequirement(checkpoint))
        val advertised = catalog.selected(listOf(changed, catalog.definition)).single { it.name == changed.name }
        assertEquals(GitHubActionSchema.project(changed, "jobs"), advertised)
        assertEquals(JsonPrimitive(12345), advertised.inputSchema.getValue("properties").jsonObject.getValue("run_id").jsonObject["maximum"])
        assertFalse(catalog.focusRequirement(checkpoint))
    }

    @Test fun scopedStatusAndUnavailableOperationsKeepTheirAuthorizedDiscoveryFallback() {
        val definitions = definitions("github_context", "github_pr")
        val status = ProgressiveToolCatalog(definitions, "status", githubMode = true)
        val before = status.selected(definitions + status.definition)
        assertFalse(status.focusRequirement(checkpoint(issuePhase(1, "CHANGE"))))
        assertEquals(before, status.selected(definitions + status.definition))
        val ordinary = ProgressiveToolCatalog(definitions, "Review the repository", githubMode = true)
        ordinary.focusRequirement(checkpoint(row("github_ci:jobs")))
        val selected = ordinary.selected(definitions + ordinary.definition)
        assertFalse(selected.any { it.name.startsWith("github_ci") })
        assertTrue(selected.any { it.name == ProgressiveToolCatalog.NAME })
    }

    @Test fun runnerRefreshesFocusBeforeInitialAndEverySubsequentProviderSelection() = runTest {
        var phase = "inspect"
        var selectedName = ""
        var preparations = 0
        val tools = listOf("inspect", "verify").map { name ->
            object : AgentTool {
                override val definition = AgentToolDefinition(name, "Test observation", buildJsonObject { put("type", "object") })
                override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(callId, ToolResultContent.Text("Observed"), false)
            }
        }
        var rounds = 0
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                rounds++
                assertTrue(preparations >= rounds + 1)
                assertEquals(listOf(phase), tools.map { it.name })
                if (rounds == 1) emit(ProviderEvent.ToolCall("inspection", "inspect", JsonObject(emptyMap()))) else emit(ProviderEvent.TextDelta("Finished with retained observations."))
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner(
            AgentRunLimits(maxRounds = 4, maxToolCalls = 4),
            onToolResultCommitted = { _, _ -> phase = "verify" },
            prepareToolSelection = {
                preparations++
                selectedName = phase
            }
        ).run(session, tools, selectDefinitions = { offered -> offered.filter { it.name == selectedName } }).toList()
        assertEquals(2, rounds)
        assertFalse(events.filterIsInstance<AgentRunEvent.Provider>().any { it.event is ProviderEvent.Failed })
        assertNotNull(events.filterIsInstance<AgentRunEvent.ToolFinished>().singleOrNull())
    }

    @Test fun readyIssueRepairPrecedesFurtherIndependentInvestigation() {
        fun phase(id: String, stage: String) = JsonObject(
            row(id) + (
                "issue_phases" to JsonArray(
                    listOf(
                        buildJsonObject {
                            put("stage", stage)
                            put("state", "NOT_TESTED")
                        }
                    )
                )
                )
        )
        val report = checkpoint(phase("issue-diagnosis", "DIAGNOSIS"), phase("issue-repair", "CHANGE"))
        val decision = GitHubNextActionPolicy.decide(report) { _, _ -> true }
        assertEquals("issue-repair", decision.focus?.criterion)
        assertEquals("CHANGE", decision.focus?.stage)
    }

    @Test fun activeChoosesAnAvailablePrerequisiteAndShadowRetainsLegacyChoice() {
        val definitions = definitions("github_ci", "github_issue")
        val report = checkpoint(
            row("github_ci:jobs"),
            row("github_pr:context"),
            row("github_issue:list"),
            JsonObject(row("github_issue:context") + ("pending_dependencies" to JsonArray(listOf(JsonPrimitive("github_issue:list")))))
        )
        val catalog = ProgressiveToolCatalog(definitions, "Inspect the repository and compare its results", githubMode = true)
        val planned = catalog.nextAction(report)
        assertEquals("github_issue:list", planned.focus?.criterion)
        assertEquals(1, planned.dependentCount)
        assertEquals(1, planned.unavailableCount)
        fun book(mode: GitHubNextActionMode) = GitHubEvidenceBook("task", "owner/repo", "main", emptySet(), nextActionMode = mode, chooseNextAction = catalog::nextAction)
        assertEquals(report, book(GitHubNextActionMode.LEGACY).withNextAction(report))
        val shadow = book(GitHubNextActionMode.SHADOW).withNextAction(report)
        assertEquals(JsonPrimitive(true), shadow.getValue("next_action_decision").jsonObject["legacy_choice_differs"])
        assertNull(GitHubNextActionPolicy.activeDecision(shadow))
        catalog.focusRequirement(shadow, GitHubNextActionMode.SHADOW)
        assertEquals("github_ci__native", catalog.selected(definitions + catalog.definition).first().name)
        val active = book(GitHubNextActionMode.ACTIVE).withNextAction(shadow)
        catalog.focusRequirement(active, GitHubNextActionMode.ACTIVE)
        assertEquals("github_issue__native", catalog.selected(definitions + catalog.definition).first().name)
        assertEquals(JsonPrimitive("UNBLOCKS_DEPENDENTS"), GitHubNextActionPolicy.activeDecision(active)?.get("reason"))
        assertFalse(active.getValue("next_action_decision").toString().contains("github_issue:list"))
    }

    @Test fun expiryAndRevocationSuspendReconciliationUntilAdmissionChanges() {
        val pending = JsonObject(checkpoint(row("github_ci:jobs")) + ("execution_ledger" to buildJsonObject { put("unresolved_remote_outcomes", 1) }))
        fun decision(report: JsonObject) = GitHubNextActionPolicy.decide(report) { _, _ -> true }
        val expired = JsonObject(pending + ("stage_budget" to buildJsonObject { put("stop_reason", "ACCEPTED_TASK_DEADLINE_REACHED") }))
        assertEquals(GitHubNextActionPolicy.Action.WAIT, decision(expired).action)
        assertEquals("AUTHORIZE_NEW_TIME_WINDOW", decision(expired).reason)
        val recorded = decision(expired).snapshot(GitHubNextActionMode.SHADOW, null).getValue("coordination") as JsonObject
        assertEquals(JsonPrimitive("github.intelligence-decision.v7"), recorded["schema"])
        assertEquals(JsonPrimitive("WAIT"), recorded["action"])
        assertEquals(JsonPrimitive(false), recorded["completion_authority"])
        assertEquals("RESTORE_AUTHORIZED_CONFIGURATION", decision(JsonObject(pending + ("task_outcome" to JsonPrimitive("CONFIGURATION_INVALIDATED")))).reason)
        assertEquals(GitHubNextActionPolicy.Action.RECONCILE, decision(pending).action)
        val contradictory = JsonObject(checkpoint(row("github_ci:jobs")) + ("completion_verified" to JsonPrimitive(true)))
        assertFalse(decision(contradictory).reason == "DELIVER_VERIFIED_RESULT")
    }

    @Test fun reconciliationBudgetAndRetainedEvidenceConstrainActiveAction() {
        val catalog = ProgressiveToolCatalog(definitions("github_context", "github_commit", "github_ci"), "Implement a GitHub repair", githubMode = true)
        val report = checkpoint(row("github_commit:commit_staged_patch"), row("github_ci:jobs"))
        val pending = JsonObject(report + ("execution_ledger" to buildJsonObject { put("unresolved_remote_outcomes", 1) }))
        val reconciliation = catalog.nextAction(pending)
        assertEquals(GitHubNextActionPolicy.Action.RECONCILE, reconciliation.action)
        assertEquals(mapOf("github_context" to "recovery"), reconciliation.focus?.actions)
        val exhausted = JsonObject(report + ("stage_budget" to buildJsonObject { put("acquisition_allowed", false) }))
        assertEquals("PRESERVE_VERIFICATION_RESERVE", catalog.nextAction(exhausted).reason)
        val saved = checkpoint(
            JsonObject(
                row("github_commit:commit_staged_patch") + buildJsonObject {
                    put("eligible_receipt_count", 1)
                    put("acceptance_mismatch", "NO_MATCHING_CLAIMS")
                }
            )
        )
        assertEquals(GitHubNextActionPolicy.Action.REUSE_EVIDENCE, catalog.nextAction(saved).action)
        assertTrue(catalog.nextAction(saved).focus?.operations?.isEmpty() == true)
    }

    @Test fun unclassifiedRequiredCriterionBlocksPrematureVerificationButDoesNotHideActionableWork() {
        val catalog = ProgressiveToolCatalog(definitions("github_ci", "github_issue"), "Complete the accepted work", githubMode = true)
        val unknown = buildJsonObject {
            put("id", "custom:device-acceptance")
            put("criterion", "Confirm a product-specific device behavior")
            put("state", "NOT_TESTED")
            put("required", true)
        }

        val blocked = catalog.nextAction(checkpoint(unknown))
        assertEquals(GitHubNextActionPolicy.Action.WAIT, blocked.action)
        assertEquals("UNCLASSIFIED_REQUIRED_CRITERION", blocked.reason)
        assertEquals(1, blocked.unclassifiedCount)
        assertEquals(JsonPrimitive(1), blocked.snapshot(GitHubNextActionMode.ACTIVE, null)["unclassified_criteria"])

        val actionable = catalog.nextAction(checkpoint(row("github_ci:jobs"), unknown))
        assertEquals(GitHubNextActionPolicy.Action.ACQUIRE, actionable.action)
        assertEquals("github_ci:jobs", actionable.focus?.criterion)
        assertEquals(1, actionable.unclassifiedCount)
    }

    @Test fun rejectedEvidenceAcquiresNewProofInsteadOfRepeatingClaimVerification() {
        val catalog = ProgressiveToolCatalog(definitions("github_ci", "github_read", "github_search"), "Diagnose and verify the repository", githubMode = true)
        fun rejected(criterion: JsonObject, mismatch: String) = JsonObject(
            criterion + buildJsonObject {
                put("eligible_receipt_count", 1)
                put("acceptance_mismatch", mismatch)
            }
        )
        for (mismatch in listOf("UNSUPPORTED_CLAIMS", "LINKED_RECEIPT_INELIGIBLE")) {
            val exact = catalog.nextAction(checkpoint(rejected(row("github_ci:jobs"), mismatch)))
            assertEquals(GitHubNextActionPolicy.Action.ACQUIRE, exact.action)
            assertEquals(mapOf("github_ci" to "jobs"), exact.focus?.actions)
            val source = JsonObject(row("source-proof") + ("criterion_contract" to buildJsonObject { put("evidence_producer", "SOURCE_OBSERVATION") }))
            val newProof = catalog.nextAction(checkpoint(rejected(source, mismatch)))
            assertEquals(GitHubNextActionPolicy.Action.ACQUIRE, newProof.action)
            assertEquals(listOf("github_search", "github_read"), newProof.focus?.operations)
        }
        val mapping = catalog.nextAction(checkpoint(rejected(row("github_ci:jobs"), "ACCEPTANCE_MAPPING_REQUIRED")))
        assertEquals(GitHubNextActionPolicy.Action.REUSE_EVIDENCE, mapping.action)
    }

    @Test fun blockedInformationalProofGapsRemainActionableAfterLedgerProjection() {
        val catalog = ProgressiveToolCatalog(definitions("github_read", "github_search", "github_ci"), "Review the repository", githubMode = true)
        for (mismatch in listOf("PINNED_SOURCE_ASSESSMENT_REQUIRED", "UNSUPPORTED_CLAIMS", "LINKED_RECEIPT_INELIGIBLE")) {
            val row = buildJsonObject {
                put("id", "source-proof")
                put("requirement", "Inspect pinned source")
                put("acceptance_state", "BLOCKED")
                put("acceptance_mismatch", mismatch)
                put("eligible_receipt_count", 1)
                put("criterion_contract", buildJsonObject { put("evidence_producer", "SOURCE_OBSERVATION") })
            }
            val ledger = dev.chungjungsoo.gptmobile.data.github.GitHubAcceptanceLedger.snapshot(JsonArray(listOf(row)))
            val report = buildJsonObject { put("acceptance_ledger", ledger) }
            val decision = catalog.nextAction(report)
            assertEquals(GitHubNextActionPolicy.Action.ACQUIRE, decision.action)
            assertEquals(listOf("github_search", "github_read"), decision.focus?.operations)
            val blocked = JsonObject(row + ("blocker_code" to JsonPrimitive("OPERATION_FAILED")))
            val blockedLedger = dev.chungjungsoo.gptmobile.data.github.GitHubAcceptanceLedger.snapshot(JsonArray(listOf(blocked)))
            assertEquals(GitHubNextActionPolicy.Action.WAIT, catalog.nextAction(buildJsonObject { put("acceptance_ledger", blockedLedger) }).action)
        }
    }

    @Test fun retainedCiObservationWithUnrelatedClaimsCanReadRunsButCannotRerunJobs() {
        val item = JsonObject(
            row("ci", "Inspect existing CI at the selected revision") + buildJsonObject {
                put("category", "CI_OBSERVATION")
                put("criterion_contract", buildJsonObject { put("evidence_producer", "REQUEST_SPECIFIC") })
                put("acceptance_evaluator_branch", "INFORMATIONAL_CLAIMS")
                put("acceptance_mismatch", "NO_MATCHING_CLAIMS")
                put("blocker_code", "MATCHING_EVIDENCE_MISSING")
                put("receipt_count_scope", "LINKED_CRITERION_EVIDENCE")
                put("eligible_receipt_count", 0)
                put("excluded_receipt_count", 0)
            }
        )
        val report = checkpoint(row("done", state = "PASS"), item)
        val decision = GitHubNextActionPolicy.decide(report) { tool, action -> tool == "github_ci" && action == "runs" }
        assertEquals(GitHubNextActionPolicy.Action.ACQUIRE, decision.action)
        assertEquals("ci", decision.focus?.criterion)
        assertEquals(mapOf("github_ci" to "runs"), decision.focus?.actions)
        assertNull(GitHubNextActionPolicy.decide(report) { _, action -> action == "rerun" }.focus)
        val gated = JsonObject(item + ("waiting_for_approval" to JsonPrimitive(true)))
        assertEquals(GitHubNextActionPolicy.Action.WAIT, GitHubNextActionPolicy.decide(checkpoint(gated)) { _, _ -> true }.action)
    }

    @Test fun incompleteTaskTargetsOnlyTheMissingCiReadAndPreservesOtherBlockers() {
        val missing = JsonObject(
            row("ci-proof", state = "BLOCKED") + buildJsonObject {
                put("criterion_contract", buildJsonObject { put("evidence_producer", "VALIDATION_JOBS") })
                put("acceptance_evaluator_branch", "INFORMATIONAL_CLAIMS")
                put("acceptance_mismatch", "NO_MATCHING_CLAIMS")
                put("eligible_receipt_count", 0)
                put("blocker_code", "REQUIRED_OPERATION_BLOCKED")
            }
        )
        val waiting = JsonObject(row("review") + ("pending_dependencies" to JsonArray(listOf(JsonPrimitive("ci-proof")))))
        val held = JsonObject(row("change") + ("waiting_for_approval" to JsonPrimitive(true)))
        val report = checkpoint(row("source", state = "PASS"), missing, waiting, held)
        val decision = GitHubNextActionPolicy.decide(report) { operation, action -> operation == "github_ci" && action == "runs" }
        assertEquals(GitHubNextActionPolicy.Action.ACQUIRE, decision.action)
        assertEquals("ci-proof", decision.focus?.criterion)
        assertEquals(mapOf("github_ci" to "runs"), decision.focus?.actions)
        assertEquals(2, decision.deferredCount)
        assertNull(GitHubNextActionPolicy.decide(report) { _, action -> action == "rerun" }.focus)
        for (change in listOf(
            buildJsonObject { put("blocker_code", "OPERATION_FAILED") },
            buildJsonObject { put("acceptance_mismatch", "UNKNOWN") },
            buildJsonObject { put("eligible_receipt_count", "0") },
            buildJsonObject { put("waiting_for_approval", true) }
        )) {
            assertEquals(GitHubNextActionPolicy.Action.WAIT, GitHubNextActionPolicy.decide(checkpoint(JsonObject(missing + change))) { _, _ -> true }.action)
        }
    }

    @Test fun staleReceiptsNeedFreshEvidenceAndHeldChildCannotHideIndependentWork() {
        val stale = JsonObject(
            row("ci-proof", state = "BLOCKED") + buildJsonObject {
                put("criterion_contract", buildJsonObject { put("evidence_producer", "VALIDATION_JOBS") })
                put("acceptance_mismatch", "NO_MATCHING_CLAIMS")
                put("eligible_receipt_count", 1)
                put("invalidation_reason", "MUTABLE_AGE_EXCEEDED")
            }
        )
        val decision = GitHubNextActionPolicy.decide(checkpoint(stale)) { _, _ -> true }
        assertEquals(GitHubNextActionPolicy.Action.ACQUIRE, decision.action)
        assertEquals(mapOf("github_ci" to "runs"), decision.focus?.actions)
        val staleWrite = JsonObject(stale + row("github_commit:commit_staged_patch"))
        val reconcile = GitHubNextActionPolicy.decide(checkpoint(staleWrite)) { _, _ -> true }
        assertEquals(mapOf("github_context" to "recovery"), reconcile.focus?.actions)
        val held = buildJsonObject {
            put("acceptance_state", "BLOCKED")
            put("evidence_producer", "VALIDATION_JOBS")
            put("waiting_for_approval", true)
        }
        val parent = JsonObject(stale - "invalidation_reason" + ("proof_obligations" to JsonArray(listOf(held))))
        assertEquals(GitHubNextActionPolicy.Action.WAIT, GitHubNextActionPolicy.decide(checkpoint(parent)) { _, _ -> true }.action)
        val next = GitHubNextActionPolicy.decide(checkpoint(parent, row("github_pr:list"))) { _, _ -> true }
        assertEquals("github_pr:list", next.focus?.criterion)
        assertEquals(1, next.deferredCount)
    }

    @Test fun recoverableProofGapsChooseExactComparisonCiAndDraftReads() {
        val cases = mapOf(
            "COMPARISON_OBSERVATION" to mapOf("github_pr" to "context", "github_context" to "changes"),
            "DIFF_REVIEW" to mapOf("github_pr" to "context", "github_context" to "changes"),
            "VALIDATION_JOBS" to mapOf("github_ci" to "runs"),
            "DRAFT_PULL_REQUEST" to mapOf("github_pr" to "list")
        )
        for ((producer, expected) in cases) {
            val catalog = ProgressiveToolCatalog(definitions(*expected.keys.toTypedArray()), "Inspect missing proof", githubMode = true)
            val missing = JsonObject(
                row("proof-$producer", state = "BLOCKED") + buildJsonObject {
                    put("criterion_contract", buildJsonObject { put("evidence_producer", producer) })
                    put("acceptance_mismatch", "ACCEPTANCE_EVIDENCE_MISSING")
                }
            )
            val report = checkpoint(missing)
            val decision = catalog.nextAction(report)
            assertEquals(GitHubNextActionPolicy.Action.ACQUIRE, decision.action)
            assertEquals(expected, decision.focus?.actions)
            val denied = JsonObject(missing + ("blocker_code" to JsonPrimitive("AUTHORIZATION_REQUIRED")))
            assertEquals(GitHubNextActionPolicy.Action.WAIT, catalog.nextAction(checkpoint(denied)).action)
        }
    }

    @Test fun rejectedWriteEvidenceReconcilesBeforeAnyAdditionalMutation() {
        val catalog = ProgressiveToolCatalog(definitions("github_context", "github_commit"), "Verify a published repair", githubMode = true)
        val rejected = JsonObject(
            row("github_commit:commit_staged_patch") + buildJsonObject {
                put("eligible_receipt_count", 1)
                put("acceptance_mismatch", "LINKED_RECEIPT_INELIGIBLE")
            }
        )
        val decision = catalog.nextAction(checkpoint(rejected))
        assertEquals(GitHubNextActionPolicy.Action.ACQUIRE, decision.action)
        assertEquals(mapOf("github_context" to "recovery"), decision.focus?.actions)
        val unavailable = ProgressiveToolCatalog(definitions("github_commit"), "Verify a published repair", githubMode = true)
        assertEquals(GitHubNextActionPolicy.Action.DISCOVER, unavailable.nextAction(checkpoint(rejected)).action)
    }

    @Test fun reservedCallsSelectMissingReadProofWithoutAdmittingWritesOrCleanupSpend() {
        val catalog = ProgressiveToolCatalog(definitions("github_ci", "github_commit"), "Implement and verify the repair", githubMode = true)
        val base = checkpoint(row("github_commit:commit_staged_patch"), row("github_ci:jobs"))
        fun reserved(allowed: Boolean) = JsonObject(
            base + (
                "stage_budget" to buildJsonObject {
                    put("remaining_calls", 1)
                    put("cleanup_reserve", if (allowed) 0 else 1)
                    put("acquisition_allowed", false)
                    put("verification_acquisition_allowed", allowed)
                }
                )
        )
        val selected = catalog.nextAction(reserved(true))
        assertEquals(GitHubNextActionPolicy.Action.ACQUIRE, selected.action)
        assertEquals("github_ci:jobs", selected.focus?.criterion)
        assertTrue(selected.verificationOnly)
        assertEquals("ACQUIRE_MISSING_VERIFICATION_EVIDENCE", selected.reason)
        assertEquals("PRESERVE_VERIFICATION_RESERVE", catalog.nextAction(reserved(false)).reason)
        val writesOnly = JsonObject(reserved(true) + ("acceptance_ledger" to checkpoint(row("github_commit:commit_staged_patch")).getValue("acceptance_ledger")))
        assertEquals(GitHubNextActionPolicy.Action.VERIFY, catalog.nextAction(writesOnly).action)
        val active = JsonObject(reserved(true) + ("next_action_decision" to selected.snapshot(GitHubNextActionMode.ACTIVE, null)))
        assertTrue(GitHubNextActionPolicy.verificationOnly(active))
        assertTrue(dev.chungjungsoo.gptmobile.data.github.GitHubExecutionContinuation.hasAcquisitionBudget(1, 1000, active))
        assertFalse(dev.chungjungsoo.gptmobile.data.github.GitHubExecutionContinuation.hasAcquisitionBudget(0, 1000, active))
        assertFalse(dev.chungjungsoo.gptmobile.data.github.GitHubExecutionContinuation.hasAcquisitionBudget(1, 0, active))
    }

    @Test fun sameCriterionReprioritizesWhenOnlyReadProofRoutesRemain() {
        val definitions = definitions("github_read", "github_stage_patch", "github_commit", "github_ci")
        val catalog = ProgressiveToolCatalog(definitions, "Fix all open issues", githubMode = true)
        val normal = checkpoint(issuePhase(1, "CHANGE"))
        val reserved = JsonObject(
            normal + (
                "stage_budget" to buildJsonObject {
                    put("remaining_calls", 1)
                    put("acquisition_allowed", false)
                    put("verification_acquisition_allowed", true)
                }
                )
        )
        val first = requireNotNull(catalog.nextAction(normal).focus)
        val narrowed = requireNotNull(catalog.nextAction(reserved).focus)
        assertEquals(first.identity, narrowed.identity)
        assertTrue("github_stage_patch" in first.operations)
        assertEquals(listOf("github_read"), narrowed.operations)
        assertTrue(catalog.focusRequirement(normal))
        val allowed = definitions + catalog.definition
        assertEquals("github_stage_patch__native", catalog.focusedOperation(catalog.selected(allowed)))
        assertTrue(catalog.focusRequirement(reserved))
        assertEquals("github_read__native", catalog.focusedOperation(catalog.selected(allowed)))
        assertFalse(catalog.focusRequirement(reserved))
        assertTrue(catalog.focusRequirement(normal))
        assertEquals("github_stage_patch__native", catalog.focusedOperation(catalog.selected(allowed)))
        // A focus transition cannot grant permission to an excluded tool.
        assertNull(catalog.focusedOperation(listOf(catalog.definition)))
    }

    @Test fun liveCiWatchYieldsOnlyToIndependentSourceWork() {
        val catalog = ProgressiveToolCatalog(definitions("github_ci", "github_commit", "github_read"), "Fix and verify the repository", githubMode = true)
        fun waiting(vararg rows: JsonObject) = JsonObject(checkpoint(*rows) + ("observation_state" to JsonPrimitive("WAITING_FOR_CI")))
        val ci = row("github_ci:jobs")
        val mutation = row("github_commit:commit_staged_patch")
        assertEquals(GitHubNextActionPolicy.Action.WAIT, catalog.nextAction(waiting(ci, mutation)).action)
        val independent = catalog.nextAction(waiting(ci, mutation, row("github_read:ranges")))
        assertEquals("INDEPENDENT_DURING_CI", independent.reason)
        assertEquals("github_read:ranges", independent.focus?.criterion)
    }

    @Test fun measuresOnlyTheExactAdmittedActionAndIgnoresSharedOrSingleSamples() {
        val catalog = ProgressiveToolCatalog(definitions("github_ci", "github_issue"), "Inspect jobs and issues", githubMode = true)
        val report = checkpoint(row("github_ci:jobs"), row("github_issue:list"))
        val args = buildJsonObject { put("action", "list") }
        fun result(id: String) = AgentToolResult(id, ToolResultContent.Text("OK"), false, measurement = ToolPayloadMetrics(durationMs = 75))
        catalog.recordObservation("github_issue__native", result("A"), arguments = args)
        catalog.recordObservation("github_issue__native", result("A"), arguments = args)
        catalog.recordObservation("github_issue__native", result("shared").copy(sharedResult = true), arguments = args)
        assertNull(catalog.nextAction(report).measurement)
        catalog.recordObservation("github_issue__native", result("B"), arguments = args)
        catalog.recordObservation("github_issue__native", result("C"), arguments = args)
        val decision = catalog.nextAction(report)
        assertEquals("github_issue:list", decision.focus?.criterion)
        assertEquals(3, decision.measurement?.samples)
        assertEquals(75L, decision.measurement?.latencyMillis)
        assertNull(catalog.nextAction(checkpoint(row("github_issue:context"))).measurement)
    }

    private fun definitions(vararg operations: String) = operations.map { GitHubOperationTool.definition(it, it + "__native") }
    private fun checkpoint(vararg rows: JsonObject) = buildJsonObject { put("acceptance_ledger", buildJsonObject { put("requirements", JsonArray(rows.toList())) }) }
    private fun row(id: String, criterion: String = "", state: String = "NOT_TESTED") = buildJsonObject {
        put("id", id)
        put("criterion", criterion)
        put("state", state)
        put("required", true)
    }
    private fun issuePhase(number: Int, stage: String, phaseState: String = "NOT_TESTED") = JsonObject(
        row("issue-$number", "Resolve issue #$number") + buildJsonObject {
            put("issue_group", "issue-$number")
            put(
                "issue_phases",
                JsonArray(
                    listOf("DIAGNOSIS", "CHANGE", "TEST", "CLOSURE").map { name ->
                        buildJsonObject {
                            put("stage", name)
                            put("state", if (name == stage) phaseState else "PASS")
                        }
                    }
                )
            )
        }
    )
}
