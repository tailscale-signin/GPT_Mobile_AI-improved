package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticFailureEvidence
import dev.chungjungsoo.gptmobile.data.diagnostics.diagnosticFailureSummary
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubCheckpointCompactionTest {
    @Test fun integrationProgressEvaluatesRequirementsOnlyOnceForItsReceiptSnapshot() = runTest {
        val saved = linkedMapOf<String, JsonObject>()
        val task = "Test all GitHub tools"
        val tools = emptyList<AgentToolDefinition>()
        val book = GitHubEvidenceBook("binding", "owner/repo", "main", emptySet(), now = { 1_000L }, load = { saved[it] }, save = { id, value -> saved[id] = value })
        mockkObject(GitHubIntegrationAcceptance)
        try {
            book.retainProgress(task, tools)
            verify(exactly = 1) { GitHubIntegrationAcceptance.requirements(task, any(), tools, any(), any(), any()) }
        } finally {
            unmockkObject(GitHubIntegrationAcceptance)
        }
        val progress = saved.filterKeys { it.startsWith("verification_current_") }.values.single()
        val checkpoint = progress.getValue("test_checklist").jsonObject
        assertEquals(checkpoint["requirements"], progress["requirements"])
        assertEquals(JsonPrimitive(false), progress["completion_verified"])
        assertTrue((progress["requirements"] as JsonArray).isNotEmpty())
    }

    @Test fun checkpointDoesNotRebuildItsCatalogForTheConformanceProjection() {
        val receipts = emptyMap<String, JsonObject>()
        val tools = emptyList<AgentToolDefinition>()
        mockkObject(GitHubAuthorizedCatalog)
        try {
            val checkpoint = GitHubTestChecklist.checkpoint("Test all GitHub tools", receipts, tools)
            // Requirements make their own independent catalog assessment. The
            // checkpoint's catalog and conformance projection share one more.
            verify(exactly = 2) { GitHubAuthorizedCatalog.snapshot(receipts, tools) }
            val catalog = checkpoint.getValue("authorized_catalog").jsonObject
            val conformance = checkpoint.getValue("conformance_report").jsonObject
            assertEquals(JsonPrimitive("NOT_OBSERVED"), catalog["status"])
            assertEquals(catalog["denominator_final"], conformance["catalog_denominator_final"])
            assertEquals(JsonPrimitive(false), conformance["completion_verified"])
        } finally {
            unmockkObject(GitHubAuthorizedCatalog)
        }
    }

    @Test fun integrationProgressReevaluatesRequirementIdentityAndStateAfterReceiptAndAuthorizationChanges() = runTest {
        val saved = linkedMapOf<String, JsonObject>()
        val task = """
            Test all authorized GitHub integration tools with sampled pagination.
            Acceptance criteria:
            - Discover the authorized tool catalog
            - Keep device, live account and mocked test outcomes separate
            [github-workflow-preset:test_integration]
        """.trimIndent()
        val discovery = AgentToolDefinition(GitHubAuthorizedCatalog.TOOL, "Inventory", JsonObject(emptyMap()))
        fun operation(name: String, action: String) = AgentToolDefinition(name, name, Json.parseToJsonElement("""{"properties":{"action":{"enum":["$action"]}}}""").jsonObject)
        val originalTools = listOf(discovery, operation("github_context", "status"))
        val changedTools = listOf(discovery, operation("github_pr", "list"))
        fun current() = saved.filterKeys { it.startsWith("verification_current_") }.values.single()
        fun open(tools: List<AgentToolDefinition>, revision: String) = GitHubEvidenceBook(
            "binding", "owner/repo", "main", tools.map { it.name }.toSet(), now = { 1_000L },
            load = { saved[it] }, save = { id, value -> saved[id] = value },
            retainedIds = { saved.keys.filter { it.startsWith("ev_") } },
            latestVerdict = { saved.filterKeys { it.startsWith("verification_current_") }.values.singleOrNull() },
            currentToolContracts = tools.associate { it.name to it.inputSchema }, authorizationRevision = revision
        )
        suspend fun discover(book: GitHubEvidenceBook, tools: List<AgentToolDefinition>, id: String) {
            val call = ProviderEvent.ToolCall(id, discovery.name, JsonObject(emptyMap()))
            book.observe(
                call,
                AgentToolResult(
                    call.callId,
                    ToolResultContent.Json(
                        buildJsonObject {
                            put("inventory_version", id)
                            put("authorized_tool_count", tools.size)
                            put("inventory_offset", 0)
                            put("returned", tools.size)
                            put("has_more", false)
                            put(
                                "authorized_inventory",
                                JsonArray(
                                    tools.map { tool ->
                                        buildJsonObject {
                                            put("name", tool.name)
                                            put("schema_fingerprint", GitHubEvidenceBook.digest(tool.inputSchema.toString()))
                                        }
                                    }
                                )
                            )
                        }
                    ),
                    false
                )
            )
        }
        val ids = GitHubRequestCompletion.requirements(task).map { JsonPrimitive(GitHubRequestCompletion.id(it)) }
        fun assertState(catalogState: String, acceptanceState: String) {
            val progress = current()
            val checkpoint = progress.getValue("test_checklist").jsonObject
            val requirements = (progress.getValue("requirements") as JsonArray).map { it.jsonObject }
            val checkpointRequirements = (checkpoint.getValue("requirements") as JsonArray).map { it.jsonObject }
            val fields = setOf("id", "requirement", "required", "status", "acceptance_state", "blocker_code", "evidence_receipt_ids")
            assertEquals(ids, requirements.map { it["id"] })
            assertEquals(checkpointRequirements.map { it.filterKeys { key -> key in fields } }, requirements.map { it.filterKeys { key -> key in fields } })
            assertEquals(JsonPrimitive(acceptanceState), requirements.first()["acceptance_state"])
            val catalog = checkpoint.getValue("authorized_catalog").jsonObject
            assertEquals(JsonPrimitive(catalogState), catalog["status"])
            assertEquals(catalog["denominator_final"], checkpoint.getValue("conformance_report").jsonObject["catalog_denominator_final"])
            assertEquals(JsonPrimitive(false), progress["completion_verified"])
        }
        val original = open(originalTools, "policy-1")
        original.retainProgress(task, originalTools)
        assertState("NOT_OBSERVED", "NOT_TESTED")
        discover(original, originalTools, "inventory-1")
        original.retainProgress(task, originalTools)
        assertState("COMPLETE", "PASS")
        val originalReceipts = saved.filterKeys { it.startsWith("ev_") }

        val changed = open(changedTools, "policy-2")
        changed.restore()
        changed.retainProgress(task, changedTools)
        assertState("BLOCKED", "NOT_TESTED")
        discover(changed, changedTools, "inventory-2")
        changed.retainProgress(task, changedTools)
        assertState("COMPLETE", "PASS")
        originalReceipts.forEach { (id, receipt) -> assertEquals(receipt, saved[id]) }
        assertEquals(2, saved.keys.count { it.startsWith("ev_") })
    }

    @Test fun ordinaryProgressRetainsReceiptsAndRequirementsWithoutUnobservedCatalogRows() = runTest {
        val saved = linkedMapOf<String, JsonObject>()
        val schema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { put("action", buildJsonObject { put("enum", JsonArray((listOf("status") + (1..123).map { "unused_$it" }).map(::JsonPrimitive))) }) })
        }
        val tools = listOf(AgentToolDefinition("github_context", "Status and catalog fixture", schema))
        val book = GitHubEvidenceBook("binding", "owner/repo", "main", setOf("github_context"), load = { saved[it] }, save = { id, value -> saved[id] = value })
        val args = Json.parseToJsonElement("""{"action":"status"}""").jsonObject
        val data = Json.parseToJsonElement("""{"branch":"main","commit_sha":"${"a".repeat(40)}","repository":{"default_branch":"main"}}""").jsonObject
        val call = ProviderEvent.ToolCall("status", "github_context", args)
        book.observe(call, AgentToolResult(call.callId, ToolResultContent.Json(data), false))
        val receipts = book.snapshot().first
        val task = "Review the selected branch against its base."
        book.retainProgress(task, tools)
        val progress = saved.filterKeys { it.startsWith("verification_current_") }.values.single()
        val checkpoint = progress["test_checklist"] as JsonObject
        val capabilities = checkpoint["capabilities"] as JsonArray
        assertEquals(JsonPrimitive("OBSERVED_CAPABILITIES"), checkpoint["coverage_scope"])
        assertEquals(JsonPrimitive(124), checkpoint["catalog_capability_count"])
        assertEquals(JsonPrimitive(1), checkpoint["retained_capability_count"])
        assertEquals(JsonPrimitive(123), checkpoint["omitted_unobserved_capability_count"])
        assertEquals(JsonPrimitive("github_context:status"), capabilities.single().jsonObject["id"])
        assertEquals(JsonPrimitive(false), capabilities.single().jsonObject["required"])
        assertEquals(1, ((progress["acceptance_ledger"] as JsonObject)["capability_inventory"] as JsonArray).size)
        assertTrue((progress["requirements"] as JsonArray).isNotEmpty())
        assertEquals(progress["requirements"], progress["remaining_requirements"])
        assertEquals(JsonPrimitive(false), progress["completion_verified"])
        assertEquals(JsonPrimitive(false), (progress["acceptance_ledger"] as JsonObject)["completion_verified"])
        assertFalse(progress.toString().contains("unused_123"))
        assertTrue("Observed checkpoint should be smaller than the unrelated catalog rows alone", progress.toString().length < GitHubTestChecklist.rows(receipts, tools, task).toString().length)
        val restored = GitHubEvidenceBook("binding", "owner/repo", "main", setOf("github_context"), load = { saved[it] }, retainedIds = { saved.keys.filter { it.startsWith("ev_") } })
        restored.restore()
        assertEquals(receipts, restored.snapshot().first)
        assertEquals(data, restored.snapshot().first.values.single()["result"])
    }

    @Test fun compactAndFullVerificationPreserveTheSameOutputStopWithoutDraftContent() = runTest {
        val saved = linkedMapOf<String, JsonObject>()
        val book = GitHubEvidenceBook("binding", "owner/repo", "main", emptySet(), load = { saved[it] }, save = { id, value -> saved[id] = value })
        val failure = Json.parseToJsonElement(
            """{
                "task_outcome":"BLOCKED","completion_verified":false,"response_delivered":true,
                "failure_code":"OUTPUT_CONTINUATION_BUDGET_EXHAUSTED","verification_failure":"OUTPUT_CONTINUATION_BUDGET_EXHAUSTED",
                "stop_code":"OUTPUT_CONTINUATION_BUDGET_EXHAUSTED","stop_reason":{"code":"OUTPUT_LENGTH_CONTINUATION_LIMIT","detail":"private-detail"},
                "failed_stage":"final_synthesis","failed_stage_dispatched":false,"remote_acceptance":"UNKNOWN","continuations_used":2,"continuation_limit":2,
                "original_failure":{"code":"OUTPUT_CONTINUATION_BUDGET_EXHAUSTED","next_action":"UPDATE_OUTPUT_CAPACITY_OR_REMAINING_REQUEST"}
            }"""
        ).jsonObject
        book.retainVerdict(JsonObject(failure + ("draft" to JsonPrimitive("private-draft".repeat(3000)))))
        val full = saved.filterKeys { it.startsWith("verification_current_") }.values.single()
        val event = saved.filterKeys { it.startsWith("verification_event_") }.values.single()
        assertTrue(full.toString().length > 32 * 1024)
        assertTrue(event.toString().length < 32 * 1024)
        assertFalse(event.toString().contains("private-"))
        for ((source, row) in listOf("VERIFICATION_CURRENT" to full, "VERIFICATION_EVENT" to event)) {
            val evidence = DiagnosticFailureEvidence("checkpoint", source, row)
            val summary = diagnosticFailureSummary("run", "BLOCKED", null, "test", 153, "build", listOf(evidence))
            assertEquals(JsonPrimitive("OUTPUT_CONTINUATION_BUDGET_EXHAUSTED"), summary["failure_code"])
            assertEquals(JsonPrimitive("OUTPUT_LENGTH_CONTINUATION_LIMIT"), summary["stop_code"])
            assertEquals(JsonPrimitive("final_synthesis"), summary["failed_stage"])
            assertEquals(JsonPrimitive("UPDATE_OUTPUT_CAPACITY_OR_REMAINING_REQUEST"), summary["recovery_action"])
            assertEquals(JsonPrimitive(2), summary["continuations_used"])
            assertEquals(JsonPrimitive(2), summary["continuation_limit"])
            assertEquals(JsonPrimitive(false), summary["failed_stage_dispatched"])
            assertEquals(JsonPrimitive("UNKNOWN"), summary["remote_acceptance"])
            assertEquals(JsonPrimitive(false), summary["request_replay_allowed"])
            for (key in listOf("failed_stage", "recovery_action", "continuations_used", "continuation_limit", "failed_stage_dispatched")) {
                assertEquals(JsonPrimitive(source), summary.getValue("field_sources").jsonObject[key])
            }
            assertFalse(summary.toString().contains("private-"))
        }
    }

    @Test fun identicalCurrentSnapshotsDoNotAppendJournalWrites() = runTest {
        val saved = linkedMapOf<String, JsonObject>()
        var writes = 0
        val book = GitHubEvidenceBook("binding", "owner/repo", "main", emptySet(), load = { saved[it] }, save = { id, row ->
            writes++
            saved[id] = row
        })
        val checkpoint = Json.parseToJsonElement("""{"task_outcome":"PARTIAL","observed_at_ms":1,"capabilities":[]}""").jsonObject
        book.retainChecklist(checkpoint)
        val firstWrites = writes
        val firstSnapshot = saved.filterKeys { it.startsWith("checklist_current_") }.values.single()
        val recovery = firstSnapshot["task_recovery_checkpoint"] as JsonObject
        assertEquals(2, firstWrites)
        assertEquals(JsonPrimitive("github.task-recovery-checkpoint.v1"), recovery["schema"])
        assertEquals(firstSnapshot["observed_at_ms"], recovery["observed_at_ms"])
        repeat(5) { book.retainChecklist(JsonObject(checkpoint + ("observed_at_ms" to JsonPrimitive(it + 2)))) }
        assertEquals(firstWrites, writes)
        assertEquals(firstSnapshot, saved.filterKeys { it.startsWith("checklist_current_") }.values.single())
    }

    @Test fun nestedEvidenceTimesStillUpdateTheCurrentSnapshotWithoutDuplicatingTransitions() = runTest {
        val saved = linkedMapOf<String, JsonObject>()
        var writes = 0
        val book = GitHubEvidenceBook("binding", "owner/repo", "main", emptySet(), load = { saved[it] }, save = { id, row ->
            writes++
            saved[id] = row
        })
        val receipt = Json.parseToJsonElement("""{"receipt_id":"ev_original","observed_at_ms":10,"authority_digest":"original"}""").jsonObject
        val checkpoint = Json.parseToJsonElement("""{"task_outcome":"PARTIAL","observed_at_ms":1,"capabilities":[]}""").jsonObject
        book.retainChecklist(JsonObject(checkpoint + ("evidence_receipt" to receipt)))
        val firstWrites = writes
        val transitions = saved.filterKeys { it.startsWith("verification_event_") }
        val updatedReceipt = JsonObject(receipt + ("observed_at_ms" to JsonPrimitive(20)))
        book.retainChecklist(JsonObject(checkpoint + mapOf("observed_at_ms" to JsonPrimitive(2), "evidence_receipt" to updatedReceipt)))
        val current = saved.filterKeys { it.startsWith("checklist_current_") }.values.single()
        assertEquals(firstWrites + 1, writes)
        assertEquals(updatedReceipt, current["evidence_receipt"])
        assertEquals(JsonPrimitive(2), current["observed_at_ms"])
        assertEquals(JsonPrimitive(2), (current["task_recovery_checkpoint"] as JsonObject)["observed_at_ms"])
        assertEquals(transitions, saved.filterKeys { it.startsWith("verification_event_") })
    }

    @Test fun changedRecoveryAuthorityRetainsANewTransitionAndPreservesEarlierRows() = runTest {
        val saved = linkedMapOf<String, JsonObject>()
        var writes = 0
        val book = GitHubEvidenceBook("binding", "owner/repo", "main", emptySet(), load = { saved[it] }, save = { id, row ->
            if (!GitHubEvidenceBook.currentSnapshot(id) && id in saved) assertEquals("Immutable transition changed", saved[id], row)
            writes++
            saved[id] = row
        })
        val checkpoint = Json.parseToJsonElement("""{"task_outcome":"PARTIAL","observed_at_ms":1,"request_digest":"original","capabilities":[]}""").jsonObject
        book.retainChecklist(checkpoint)
        val firstWrites = writes
        val transitions = saved.filterKeys { it.startsWith("verification_event_") }
        book.retainChecklist(
            JsonObject(
                checkpoint + mapOf(
                    "observed_at_ms" to JsonPrimitive(2),
                    "task_outcome" to JsonPrimitive("CONFIGURATION_INVALIDATED"),
                    "failure_code" to JsonPrimitive("DISPATCH_POLICY_CHANGED"),
                    "request_digest" to JsonPrimitive("changed")
                )
            )
        )
        val current = saved.filterKeys { it.startsWith("checklist_current_") }.values.single()
        val recovery = current["task_recovery_checkpoint"] as JsonObject
        assertEquals(firstWrites + 2, writes)
        assertEquals(JsonPrimitive("CONFIGURATION_INVALIDATED"), current["task_outcome"])
        assertEquals(JsonPrimitive("changed"), current["request_digest"])
        assertEquals(JsonPrimitive("changed"), recovery["request_digest"])
        assertEquals(JsonPrimitive("REFRESH_AUTHORITY"), (recovery["effective_recovery"] as JsonObject)["kind"])
        assertEquals(JsonPrimitive(false), recovery["request_replay_allowed"])
        assertEquals(transitions.size + 1, saved.keys.count { it.startsWith("verification_event_") })
        transitions.forEach { (id, row) -> assertEquals(row, saved[id]) }
    }

    @Test fun independentRecoveryObservationTimesRemainSignificant() = runTest {
        val saved = linkedMapOf<String, JsonObject>()
        var writes = 0
        val book = GitHubEvidenceBook("binding", "owner/repo", "main", emptySet(), load = { saved[it] }, save = { id, row ->
            writes++
            saved[id] = row
        })
        val checkpoint = Json.parseToJsonElement("""{"task_outcome":"PARTIAL","observed_at_ms":1,"capabilities":[]}""").jsonObject
        book.retainChecklist(checkpoint)
        val firstWrites = writes
        val (id, original) = saved.entries.single { it.key.startsWith("checklist_current_") }
        val recovery = original["task_recovery_checkpoint"] as JsonObject
        saved[id] = JsonObject(original + ("task_recovery_checkpoint" to JsonObject(recovery + ("observed_at_ms" to JsonPrimitive(999)))))
        book.retainChecklist(checkpoint)
        assertEquals(firstWrites + 1, writes)
        assertEquals(original, saved[id])
    }

    @Test fun immediateStagePublicationIsRecordedAsARemoteMutationAndChangesTheEvidenceEpoch() = runTest {
        val book = GitHubEvidenceBook("binding", "owner/repo", "fixture", setOf("github_stage_patch"))
        for (immediate in listOf(false, true)) {
            val arguments = Json.parseToJsonElement("""{"commit_immediately":$immediate}""").jsonObject
            val call = ProviderEvent.ToolCall("stage-$immediate", "github_stage_patch", arguments)
            book.observe(call, AgentToolResult(call.callId, ToolResultContent.Json(JsonObject(emptyMap())), false))
        }
        val (receipts, epoch) = book.snapshot()
        assertEquals(listOf(JsonPrimitive(false), JsonPrimitive(true)), receipts.values.map { it["remote_mutation"] })
        assertEquals(1L, epoch)
    }

    @Test fun currentSnapshotsReplaceOnlyProjectionsWhileReceiptsAndCompactTransitionsRemain() = runTest {
        val saved = linkedMapOf<String, JsonObject>()
        val schema = Json.parseToJsonElement("""{"properties":{"action":{"enum":["status"]}}}""").jsonObject
        val tools = listOf(AgentToolDefinition("github_context", "Status", schema))
        val book = GitHubEvidenceBook("binding", "owner/repo", "main", setOf("github_context"), load = { saved[it] }, save = { id, value ->
            if (!GitHubEvidenceBook.currentSnapshot(id) && id in saved) assertEquals("Immutable receipt changed", saved[id], value)
            saved[id] = value
        })
        val args = Json.parseToJsonElement("""{"action":"status"}""").jsonObject
        val data = Json.parseToJsonElement("""{"branch":"main","commit_sha":"${"a".repeat(40)}","repository":{"default_branch":"main"}}""").jsonObject
        repeat(40) { index ->
            val call = ProviderEvent.ToolCall("status-$index", "github_context", args)
            book.observe(call, AgentToolResult(call.callId, ToolResultContent.Json(data), false))
            book.retainProgress("Test all GitHub tools read-only", tools)
            book.retainChecklist(GitHubTestChecklist.checkpoint("Test all GitHub tools read-only", book.snapshot().first, tools))
        }
        assertEquals(40, saved.keys.count { it.startsWith("ev_") })
        assertEquals(2, saved.keys.count(GitHubEvidenceBook::currentSnapshot))
        val events = saved.filterKeys { it.startsWith("verification_event_") }.values
        assertTrue(events.isNotEmpty())
        assertTrue("Repeated evidence must not duplicate unchanged acceptance transitions", events.size <= 4)
        assertTrue(events.all { it["schema"] == JsonPrimitive("github.verification-event.v1") })
        assertTrue(events.all { "capabilities" !in it && "test_checklist" !in it && "result" !in it })
        assertFalse(GitHubEvidenceBook.currentSnapshot("ev_current_" + "a".repeat(24)))
        val restored = GitHubEvidenceBook("binding", "owner/repo", "main", setOf("github_context"), load = { saved[it] }, retainedIds = { saved.keys.filter { it.startsWith("ev_") } })
        restored.restore()
        assertEquals(40, restored.snapshot().first.size)
        assertTrue(restored.snapshot().first.values.all { it["result"] == data })
    }
}
