package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.workspace.WorkspaceEvidenceConflict
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubTaskContractPersistenceTest {
    private val durable = mutableMapOf<String, JsonObject>()
    private val unreadable = mutableSetOf<String>()
    private var clock = 1000L
    private var failPointer = false
    private fun book() = GitHubEvidenceBook(
        "task",
        "owner/repo",
        "main",
        emptySet(),
        now = { clock },
        load = { key -> durable[key].takeUnless { key in unreadable } },
        retainedRecordExists = { durable.containsKey(it) },
        save = { key, value ->
            check(!failPointer || !key.startsWith("task_refinement_current_")) { "Pointer save failed" }
            check(GitHubEvidenceBook.currentSnapshot(key) || durable[key] == null || durable[key] == value) { "Immutable task or evidence was overwritten" }
            durable[key] = value
        }
    )

    @Test fun freshExecutionPolicyKeepsItsAcceptedEffortAndHardLimitsOnResume() = runBlocking {
        val task = "Inspect the source and implement the repair"
        val initial = book()
        initial.retainTaskContract(task, 2, emptyList(), 17, 13, "a".repeat(40), dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO)
        val accepted = durable.getValue("task_contract")
        val policy = accepted[GitHubVerificationExecution.POLICY] as JsonObject
        assertEquals(JsonPrimitive("PRO"), policy["effort"])
        assertEquals(JsonPrimitive(false), policy["optional_specialists"])
        val resumed = book()
        resumed.retainTaskContract(task, 2, emptyList(), 999, 999, "b".repeat(40), dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.ULTRA)
        assertEquals(accepted, durable.getValue("task_contract"))
        assertEquals(policy, resumed.acceptedPromptContract()?.get(GitHubVerificationExecution.POLICY))
        assertEquals(JsonPrimitive(13), resumed.acceptedPromptContract()?.get("effective_tool_call_limit"))
    }

    @Test fun legacyResumeDoesNotInstallNewExecutionPolicyOrShrinkItsAcceptedAllowance() = runBlocking {
        val task = "Inspect the source and implement the repair"
        book().retainTaskContract(task, 2, emptyList(), 17, 13)
        val legacy = durable.getValue("task_contract")
        val resumed = book()
        resumed.retainTaskContract(task, 2, emptyList(), 1, 1, intelligenceEffort = dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT)
        assertEquals(legacy, durable.getValue("task_contract"))
        assertFalse(GitHubVerificationExecution.POLICY in requireNotNull(resumed.acceptedPromptContract()))
        assertEquals(null, resumed.executionProgress(null))
    }

    @Test fun optionalExecutionStopSurvivesAProtectedStoreReloadWithoutRenewingAllowance() = runBlocking {
        val task = "Inspect the source and explain the result"
        val initial = book()
        initial.retainTaskContract(task, 2, emptyList(), 0, intelligenceEffort = dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO)
        val progress = requireNotNull(initial.executionProgress(null))
        assertEquals(JsonPrimitive(false), progress["optional_work_allowed"])
        val key = "execution_progress_current_" + GitHubEvidenceBook.digest("task").take(24)
        assertTrue(GitHubEvidenceBook.currentSnapshot(key))
        assertEquals(progress, durable[key])
        val resumed = book()
        resumed.retainTaskContract(task, 2, emptyList(), 999, intelligenceEffort = dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.ULTRA)
        assertEquals(progress, resumed.executionProgress(null))
        assertEquals(JsonPrimitive(true), resumed.executionProgress(null)?.get("required_verification_allowed"))
    }

    @Test fun unreadableOptionalProgressCannotBecomeAFreshAllowance() = runBlocking {
        val task = "Inspect the source and explain the result"
        val initial = book()
        initial.retainTaskContract(task, 2, emptyList(), 17, intelligenceEffort = dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO)
        initial.executionProgress(null)
        val key = "execution_progress_current_" + GitHubEvidenceBook.digest("task").take(24)
        unreadable += key
        val failure = runCatching { book().executionProgress(null) }.exceptionOrNull()
        assertEquals("GITHUB_VERIFICATION_EXECUTION_UNREADABLE", failure?.message)
    }

    @Test fun savedSampleSurvivesFinalVerificationAndExecutionMarkersNeverCountAsUserCriteria() = runBlocking {
        val preset = GitHubFixtureTestMode.EXISTING_READ_ONLY.prompt(GitHubWorkflowPreset.selected("test_integration").prompt(), 64)
        val task = GitHubIntegrationExecutionMode.AI_ASSISTED.prompt(preset) + "\nAcceptance criteria\n- Check my additional requirement"
        book().retainTaskContract(task, 2, emptyList(), 64, 64, "a".repeat(40))
        val restored = book()
        val contract = requireNotNull(restored.acceptedPromptContract())
        val selected = requireNotNull(GitHubRepresentativeScope.operations(task))
        assertEquals(10, selected.size)
        assertEquals(JsonPrimitive("READ_ONLY"), contract["integration_test_mode"])
        assertEquals(JsonPrimitive(GitHubChecklistScope.BOUNDED_CONFORMANCE), contract["integration_pagination_mode"])
        val effective = restored.effectiveIntegrationTask(task)
        val scoped = GitHubRepresentativeScope.effectiveTask(effective, contract)
        assertEquals(selected, GitHubRepresentativeScope.operations(scoped))
        assertEquals(GitHubIntegrationExecutionMode.AI_ASSISTED, GitHubIntegrationExecutionMode.from(scoped))
        val criteria = GitHubRequestCompletion.requirements(scoped)
        assertEquals(6, criteria.size)
        assertTrue("Check my additional requirement" in criteria)
        assertTrue(criteria.none { "github-integration-" in it || "GitHub integration execution" in it })
        assertEquals(JsonArray(criteria.map(::JsonPrimitive)), contract["acceptance_criteria"])
        val checkpoint = GitHubTestChecklist.checkpoint(effective, emptyMap(), acceptedContract = contract)
        assertEquals(JsonPrimitive("REPRESENTATIVE_SAMPLE_WITH_FULL_CATALOG_INVENTORY"), checkpoint["coverage_scope"])
        assertEquals(JsonArray(selected.map(::JsonPrimitive)), checkpoint["selected_sample_operations"])
    }

    @Test fun legacySampleRefinesOnlyMetadataAndPreservesTheFrozenTask() = runBlocking {
        val sample = GitHubFixtureTestMode.EXISTING_READ_ONLY.prompt(GitHubWorkflowPreset.selected("test_integration").prompt(), 64)
        val task = GitHubIntegrationExecutionMode.APPLICATION_CHECKS.prompt(sample)
        book().retainTaskContract(task, 2, emptyList(), 64)
        val expected = durable.getValue("task_contract")
        val original = GitHubRequestCompletion.requirements(task)
        assertEquals(5, original.size)
        val old = original + listOf(GitHubRepresentativeScope.marker(64), GitHubIntegrationExecutionMode.APPLICATION_CHECKS.marker)
        val legacy = JsonObject(
            expected + mapOf(
                "acceptance_contract" to GitHubAcceptanceContract.json(task, old),
                "acceptance_criteria" to JsonArray(old.map(::JsonPrimitive))
            )
        )
        durable["task_contract"] = legacy
        val restored = book()
        restored.retainTaskContract(task, 2, emptyList(), 999)
        val current = requireNotNull(restored.acceptedPromptContract())
        assertEquals(expected["acceptance_criteria"], current["acceptance_criteria"])
        assertEquals(expected["integration_sample_scope"], current["integration_sample_scope"])
        assertEquals(expected["effective_tool_call_limit"], current["effective_tool_call_limit"])
        assertEquals(legacy, durable.getValue("task_contract"))
    }

    @Test fun legacyCompilationAppendsDerivedStateWithoutMigratingTaskPermissionsOrLimits() = runBlocking {
        val task = "Inspect the source and implement the repair"
        book().retainTaskContract(task, 2, emptyList(), 17, 13, "a".repeat(40))
        val legacy = JsonObject(durable.getValue("task_contract") - "acceptance_contract")
        durable["task_contract"] = legacy
        val restored = book()
        restored.retainTaskContract(task, 2, emptyList(), 99, 99, "b".repeat(40))
        assertEquals(legacy, durable["task_contract"])
        val effective = requireNotNull(restored.acceptedPromptContract())
        assertNotNull(effective["acceptance_contract"])
        assertEquals(JsonPrimitive(17), effective["tool_call_limit"])
        assertEquals(JsonPrimitive(13), effective["effective_tool_call_limit"])
        assertEquals(JsonPrimitive("a".repeat(40)), effective["accepted_head_sha"])
        assertEquals(effective, book().acceptedPromptContract())
        assertFalse(GitHubEvidenceBook.currentSnapshot("task_contract"))
        assertTrue(durable.keys.filter { it.startsWith("task_refinement_") && !it.startsWith("task_refinement_current_") }.all { !GitHubEvidenceBook.currentSnapshot(it) })
    }

    @Test fun onlyCompleteLiteralSemanticClausesBecomePersistedDerivedCriteria() = runBlocking {
        val left = "The parser should log missing symbols"
        val right = "the settings should show the selected profile"
        val task = "$left and $right"
        val active = book()
        active.retainTaskContract(task, 2, emptyList(), 17)
        val original = durable.getValue("task_contract")
        fun plan(vararg clauses: String) = buildJsonObject {
            put("steps", JsonArray(clauses.map { buildJsonObject { put("criterion", it) } }))
        }
        active.retainSemanticSteps(task, plan(left, "publish the change"))
        assertEquals(setOf("task_contract"), durable.keys)
        active.retainSemanticSteps(task, plan(left, right))
        val effective = requireNotNull(active.acceptedPromptContract())
        assertEquals(JsonArray(listOf(left, right).map(::JsonPrimitive)), effective["acceptance_criteria"])
        assertNotNull(effective["semantic_criteria"])
        assertEquals(original, durable["task_contract"])
        assertEquals(effective, book().acceptedPromptContract())
        assertEquals(task, book().acceptedTaskRequest())
    }

    @Test fun aFailedWaitPointerCannotAdvanceTheInMemoryTaskBeyondDurableState() = runBlocking {
        val active = book()
        active.retainTaskContract("Implement the change. Budget: 10 minutes and 17 tool calls.", 2, emptyList(), 17)
        val original = durable.getValue("task_contract")
        val context = GitHubConversationContext("connection", "owner", "repo", "main", "a".repeat(40), "profile")
        val choice = GitHubChatDecision(
            "choice", 1, 2, "profile", GitHubChatDecisions.workspaceKey(context), "Which layout?", "",
            listOf(GitHubDecisionOption("Compact"), GitHubDecisionOption("Spacious")), persistent = true,
            offeredAtMillis = 11000L, answeredAtMillis = 86411000L
        )
        clock = 86411000L
        failPointer = true
        assertTrue(runCatching { active.retainDecisionWaits(listOf(choice), 1, context) }.isFailure)
        assertEquals("WINDOW_EXPIRED", active.executionAdmission().observation)
        assertEquals("WINDOW_EXPIRED", book().executionAdmission().observation)
        assertEquals(original, durable["task_contract"])
        failPointer = false
        active.retainDecisionWaits(listOf(choice), 1, context)
        assertEquals(590000L, active.executionAdmission().remainingMillis)
        assertEquals(590000L, book().executionAdmission().remainingMillis)
        assertEquals(original, durable["task_contract"])
    }

    @Test fun staleWriterKeepsAcceptedSemanticsAndCannotReopenAnAnsweredChoice() = runBlocking {
        val left = "The parser should log missing symbols"
        val right = "the settings should show the selected profile"
        val task = "$left and $right\nBudget: 10 minutes and 17 tool calls."
        val active = book()
        active.retainTaskContract(task, 2, emptyList(), 17)
        val stale = book()
        stale.retainTaskContract(task, 2, emptyList(), 17)
        val original = durable.getValue("task_contract")
        active.retainSemanticSteps(task, plan(left, right))
        val context = context()
        val choice = choice(context)
        clock = 21000L
        active.retainDecisionWaits(listOf(choice.copy(answeredAtMillis = clock)), 1, context)
        stale.retainDecisionWaits(listOf(choice), 1, context)
        clock = 31000L
        assertEquals(580000L, stale.remainingTaskMillis())
        assertEquals(580000L, book().remainingTaskMillis())
        assertEquals(active.acceptedPromptContract(), stale.acceptedPromptContract())
        assertEquals(original, durable["task_contract"])
        // Repeating exactly the stale callback must not use a cached open wait.
        stale.retainDecisionWaits(listOf(choice), 1, context)
        assertEquals(580000L, stale.remainingTaskMillis())
    }

    @Test fun hashConsistentInvalidInterpretationsFailBeforeAnyNewVersionOrPointerIsPublished() = runBlocking {
        val invalidFields = listOf(
            buildJsonObject { put("semantic_criteria", buildJsonObject { put("request_digest", "invalid") }) },
            buildJsonObject { put("decision_waits", buildJsonObject { put("choice", buildJsonObject { put("offered_at_ms", -1) }) }) },
            buildJsonObject { put("acceptance_criteria", JsonArray(listOf(JsonPrimitive("Publish an unrelated change")))) },
            buildJsonObject { put("acceptance_contract", buildJsonObject { put("original_request", "Unrelated accepted request") }) }
        )
        val left = "The parser should log missing symbols"
        val right = "the settings should show the selected profile"
        val task = "$left and $right"
        for (invalid in invalidFields) {
            durable.clear()
            val cached = book()
            cached.retainTaskContract(task, 2, emptyList(), 17)
            val original = durable.getValue("task_contract")
            publishDerived(original, JsonObject(original.filterKeys { it in setOf("acceptance_criteria", "acceptance_contract") } + invalid))
            val before = durable.toMap()
            assertTrue(runCatching { book().acceptedPromptContract() }.exceptionOrNull() is WorkspaceEvidenceConflict)
            assertTrue(runCatching { cached.retainSemanticSteps(task, plan(left, right)) }.exceptionOrNull() is WorkspaceEvidenceConflict)
            assertEquals(before, durable)
            assertEquals(original, durable["task_contract"])
        }
    }

    @Test fun unreadableCurrentPointerCannotSilentlyDropPublishedCriteriaOrBeReplaced() = runBlocking {
        val active = book()
        val left = "The parser should log missing symbols"
        val right = "the settings should show the selected profile"
        val task = "$left and $right"
        active.retainTaskContract(task, 2, emptyList(), 17)
        active.retainSemanticSteps(task, plan(left, right))
        val before = durable.toMap()
        unreadable += durable.keys.single { it.startsWith("task_refinement_current_") }
        val failure = runCatching { book().acceptedPromptContract() }.exceptionOrNull() as WorkspaceEvidenceConflict
        assertEquals(JsonPrimitive("RETAINED_PAYLOAD_UNAVAILABLE"), failure.event().failureDetails?.get("evidence_conflict_reason"))
        assertTrue(runCatching { active.retainDecisionWaits(listOf(choice(context())), 1, context()) }.exceptionOrNull() is WorkspaceEvidenceConflict)
        assertEquals(before, durable)
    }

    @Test fun unreadableOriginalCannotBeRecreatedByAResumedTask() = runBlocking {
        val task = "Implement the change. Budget: 10 minutes and 17 tool calls."
        val active = book()
        active.retainTaskContract(task, 2, emptyList(), 17)
        val before = durable.toMap()
        unreadable += "task_contract"
        assertTrue(runCatching { book().retainTaskContract(task, 2, emptyList(), 99) }.exceptionOrNull() is WorkspaceEvidenceConflict)
        assertTrue(runCatching { active.retainDecisionWaits(listOf(choice(context())), 1, context()) }.exceptionOrNull() is WorkspaceEvidenceConflict)
        assertEquals(before, durable)
    }

    @Test fun temporaryConversationKeepsDerivedCriteriaAndClosedWaitsWithoutDurableRows() = runBlocking {
        val temporary = GitHubEvidenceBook("task", "owner/repo", "main", emptySet(), now = { clock })
        val left = "The parser should log missing symbols"
        val right = "the settings should show the selected profile"
        val task = "$left and $right\nBudget: 10 minutes and 17 tool calls."
        temporary.retainTaskContract(task, 2, emptyList(), 17)
        temporary.retainSemanticSteps(task, plan(left, right))
        clock = 21000L
        temporary.retainDecisionWaits(listOf(choice(context()).copy(answeredAtMillis = clock)), 1, context())
        clock = 31000L
        temporary.retainDecisionWaits(listOf(choice(context())), 1, context())
        assertEquals(580000L, temporary.remainingTaskMillis())
        assertEquals(JsonArray(listOf(left, right).map(::JsonPrimitive)), temporary.acceptedPromptContract()?.get("acceptance_criteria"))
        assertNotNull(temporary.semanticSteps())
    }

    private fun plan(vararg clauses: String) = buildJsonObject {
        put("steps", JsonArray(clauses.map { buildJsonObject { put("criterion", it) } }))
    }

    private fun context() = GitHubConversationContext("connection", "owner", "repo", "main", "a".repeat(40), "profile")

    private fun choice(context: GitHubConversationContext) = GitHubChatDecision(
        "choice", 1, 2, "profile", GitHubChatDecisions.workspaceKey(context), "Which layout?", "",
        listOf(GitHubDecisionOption("Compact"), GitHubDecisionOption("Spacious")), persistent = true, offeredAtMillis = 11000L
    )

    private fun publishDerived(original: JsonObject, derived: JsonObject) {
        val originalDigest = GitHubEvidenceBook.digest(original.toString())
        val version = buildJsonObject {
            put("schema", "github.task-refinement.v1")
            put("binding", "task")
            put("repository", "owner/repo")
            put("accepted_contract_sha256", originalDigest)
            put("derived", derived)
        }
        val hash = GitHubEvidenceBook.digest(version.toString())
        val id = "task_refinement_" + hash.take(24)
        durable[id] = version
        durable["task_refinement_current_" + GitHubEvidenceBook.digest("task").take(24)] = buildJsonObject {
            put("schema", "github.task-refinement-pointer.v1")
            put("binding", "task")
            put("accepted_contract_sha256", originalDigest)
            put("version_id", id)
            put("version_sha256", hash)
        }
    }
}
