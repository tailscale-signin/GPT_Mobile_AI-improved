package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.DispatchPolicyChangedException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentPolicyInvalidationTest {
    private val args = JsonObject(emptyMap())

    @Test fun requiredActionUsesOneCurrentCatalogSnapshotBeforeSchemaFitting() = runTest {
        val call = ProviderEvent.ToolCall(
            "required",
            "github_pr__selected",
            buildJsonObject {
                put("action", "context")
                put("pull_number", 17)
            }
        )
        var catalogs = 0
        var plans = 0
        var executions = 0
        val read = object : AgentTool {
            override val definition = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_pr", call.name)
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                executions++
                assertEquals(call.arguments, arguments)
                return AgentToolResult(callId, ToolResultContent.Text("required evidence"), false)
            }
        }
        val provider = object : AgentProviderSession {
            override suspend fun requiredToolAction(authorized: () -> List<AgentToolDefinition>): ProviderEvent.ToolCall {
                plans++
                val first = authorized()
                assertSame(first, authorized())
                assertEquals(listOf(read.definition), first)
                return call
            }

            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
                assertEquals(1, catalogs)
                assertEquals(1, plans)
                assertEquals(listOf(read.definition.name), tools.map { it.name })
                emit(call)
                emit(ProviderEvent.Completed)
            }
        }
        val result = AgentRunner(AgentRunLimits(githubTask = true, maxRounds = 1))
            .run(provider, emptyList(), dynamicTools = {
                catalogs++
                listOf(read)
            })
            .first { it is AgentRunEvent.ToolFinished } as AgentRunEvent.ToolFinished
        assertFalse(result.result.isError)
        assertEquals(1, catalogs)
        assertEquals(1, plans)
        assertEquals(1, executions)
    }

    @Test fun privacyModeBlocksTheAnnouncedToolAndAnyFurtherRound() = runTest {
        val limits = AgentRunLimits(githubTask = true)
        val write = tool("write_fixture") { error("Privacy Mode must block the tool body") }
        val checkpoint = ToolBatchCheckpoint(null, "protected")
        var rounds = 0
        val session = session {
            check(++rounds == 1)
            listOf(ProviderEvent.ToolCall("private", write.definition.name, args), ProviderEvent.Completed)
        }
        io.mockk.mockkObject(dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.Companion) {
            io.mockk.every { dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active() } returns true
            val events = AgentRunner(limits, checkpoint).run(session, listOf(write)).toList()
            val failure = terminal(events)
            assertEquals("PRIVACY_SERVICE_UNVERIFIED", failure.errorCode)
            assertEquals(JsonPrimitive("tool_precheck"), failure.failureDetails?.get("failed_stage"))
            assertEquals(JsonPrimitive(false), failure.failureDetails?.get("dispatched"))
            assertEquals(1, checkpoint.recoverySnapshot().rejectedCount)
            assertEquals(0, checkpoint.recoverySnapshot().unknownCount)

            val budget = ToolExecutionBudget(limits)
            val result = budget.bind(write).execute("budgeted", args)
            assertEquals("PRIVACY_SERVICE_UNVERIFIED", result.errorCode)
            assertFalse(result.dispatched)
            assertEquals(JsonPrimitive(false), result.executionReceipt?.get("requires_reconciliation"))
        }
    }

    @Test fun precheckStopsQueuedWritesAndDiscoveryWhileKeepingCompletedReceipts() = runTest {
        var rounds = 0
        var invocations = 0
        var discoveries = 0
        var stale = false
        val limits = AgentRunLimits(githubTask = true, maxConcurrentTools = 1, maxToolCalls = 6)
        val budget = ToolExecutionBudget(limits)
        val read = budget.bind(
            tool("github_read__selected") { id ->
                invocations++
                AgentToolResult(id, ToolResultContent.Text("confirmed evidence"), false)
            }
        ) { _, _ ->
            if (stale) throw DispatchPolicyChangedException(listOf("profile.disableAllTools"))
            true
        }
        val write = budget.bind(tool("write_fixture") { error("A queued write cannot execute under changed authority") })
        val checkpoint = ToolBatchCheckpoint(null, "same-selected-profile")
        val session = session {
            when (rounds++) {
                0 -> {
                    assertEquals("No speculative discovery before the first ordinary read", 0, discoveries)
                    listOf(ProviderEvent.ToolCall("confirmed", read.definition.name, args), ProviderEvent.Completed)
                }
                1 -> {
                    assertEquals("Only post-read discovery is needed before the next round", 1, discoveries)
                    stale = true
                    listOf(ProviderEvent.ToolCall("stale", read.definition.name, args), ProviderEvent.ToolCall("queued-write", write.definition.name, args), ProviderEvent.Completed)
                }
                else -> error("No provider continuation or replacement profile")
            }
        }
        val events = AgentRunner(limits, checkpoint).run(session, listOf(read, write), dynamicTools = {
            assertFalse("Invalidated authority cannot trigger another inventory lookup", stale)
            discoveries++
            emptyList()
        }).toList()
        val failure = terminal(events)
        assertEquals("DISPATCH_POLICY_CHANGED", failure.errorCode)
        assertEquals("CONFIGURATION_INVALIDATED", failure.taskOutcome)
        assertEquals(JsonPrimitive("tool_precheck"), failure.failureDetails?.get("failed_stage"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("dispatched"))
        assertEquals(2, rounds)
        assertEquals(1, discoveries)
        assertEquals(1, invocations)
        assertEquals(1, budget.usedCalls())
        val retained = checkpoint.recoverySnapshot()
        assertEquals(1, retained.completedCount)
        assertEquals(2, retained.rejectedCount)
        assertEquals(0, retained.unknownCount)
        assertEquals("confirmed evidence", (retained.completedExchanges.first().results.single().content as ToolResultContent.Text).text)
        assertFalse(events.providerEvents().any { it is ProviderEvent.Completed })
    }

    @Test fun invokedUnmanagedMutationIsUnknownAndBothSchedulersStopQueuedSiblings() = runTest {
        for (github in listOf(false, true)) {
            var rounds = 0
            var writes = 0
            var discoveries = 0
            var stale = false
            val write = tool("write_fixture") {
                writes++
                stale = true
                throw DispatchPolicyChangedException(listOf("engineering"))
            }
            val checkpoint = ToolBatchCheckpoint(null, "same-profile-$github")
            val session = session {
                check(rounds++ == 0) { "No finalization using invalidated authority" }
                assertEquals("No speculative discovery before the mutation batch", 0, discoveries)
                // Distinct operations exercise the authority latch; identical writes
                // are already blocked by the independent unknown-outcome replay fence.
                (1..3).map { ProviderEvent.ToolCall("write-$it", write.definition.name, buildJsonObject { put("operation_id", it) }) } + ProviderEvent.Completed
            }
            val events = AgentRunner(AgentRunLimits(githubTask = github, maxConcurrentTools = 1), checkpoint)
                .run(session, listOf(write), dynamicTools = {
                    assertFalse("Invalidated authority cannot trigger another inventory lookup", stale)
                    discoveries++
                    emptyList()
                }).toList()
            val first = events.filterIsInstance<AgentRunEvent.ToolFinished>().first().result
            assertEquals("DISPATCH_OUTCOME_UNKNOWN", first.errorCode)
            assertTrue(first.dispatched)
            assertEquals("UNKNOWN_OUTCOME", ToolResultEnvelope.executionState(first))
            assertEquals(JsonPrimitive(true), first.executionReceipt?.get("requires_reconciliation"))
            assertEquals("DISPATCH_POLICY_CHANGED", ToolFailureMetadata.authorityCode(first))
            assertEquals(1, writes)
            assertEquals(1, rounds)
            assertEquals(0, discoveries)
            assertEquals("RECONCILIATION_REQUIRED", terminal(events).errorCode)
            assertEquals(1, checkpoint.recoverySnapshot().unknownCount)
            // The intelligent scheduler rejects dependent writes before invoking
            // the dispatch callback; the legacy queue reaches the authority latch.
            val blockedCode = if (github) "DEPENDENCY_FAILED" else "DISPATCH_POLICY_CHANGED"
            assertTrue(
                events.filterIsInstance<AgentRunEvent.ToolFinished>().drop(1).all {
                    !it.result.dispatched && it.result.errorCode == blockedCode && ToolResultEnvelope.executionState(it.result) == "PRECHECK_REJECTED"
                }
            )
        }
    }

    @Test fun aSecondaryEvidencePolicyFailureCannotReplaceTheObservedDomainOutcome() = runTest {
        for ((code, policy) in listOf(
            "DISPATCH_POLICY_CHANGED" to DispatchPolicyChangedException(listOf("engineering")),
            "POLICY_STALE" to dev.chungjungsoo.gptmobile.data.permissions.ToolAuthorizationRejected("POLICY_STALE", "Selected authority changed")
        )) {
            for (unknown in listOf(false, true)) {
                var writes = 0
                val original = AgentToolResult("write", ToolResultContent.Text("authoritative receipt"), unknown, errorCode = if (unknown) "TOOL_OUTCOME_UNKNOWN" else null)
                val budget = ToolExecutionBudget(AgentRunLimits(githubTask = true))
                val write = budget.bind(
                    tool("write_fixture") {
                        writes++
                        original
                    }
                )
                val checkpoint = ToolBatchCheckpoint(null, "receipt-$unknown")
                val events = AgentRunner(AgentRunLimits(githubTask = true, maxConcurrentTools = 1), checkpoint, onToolResult = { _, result ->
                    if (result.dispatched) throw policy
                }).run(session { listOf(ProviderEvent.ToolCall(original.callId, write.definition.name, args), ProviderEvent.ToolCall("queued", write.definition.name, args), ProviderEvent.Completed) }, listOf(write)).toList()
                val result = events.filterIsInstance<AgentRunEvent.ToolFinished>().first().result
                assertEquals(original.content, result.content)
                assertEquals(original.errorCode, result.errorCode)
                assertEquals(original.isError, result.isError)
                assertTrue(result.dispatched)
                assertEquals(if (unknown) "RECONCILIATION_REQUIRED" else code, terminal(events).errorCode)
                val retained = checkpoint.recoverySnapshot().completedExchanges.flatMap { it.results }.single { it.callId == original.callId }
                assertEquals(original.content, retained.content)
                assertEquals(original.errorCode, retained.errorCode)
                assertEquals(1, writes)
                if (!unknown) {
                    val queued = events.filterIsInstance<AgentRunEvent.ToolFinished>().single { it.call.callId == "queued" }.result
                    assertEquals(code, queued.errorCode)
                    assertFalse(queued.dispatched)
                    assertEquals("PRECHECK_REJECTED", ToolResultEnvelope.executionState(queued))
                }
            }
        }
    }

    @Test fun restoredUnknownReceiptOutranksLaterToolOrProviderPolicyRejection() = runTest {
        for (providerFailure in listOf(false, true)) {
            for (priorToolVisible in listOf(false, true)) {
                val checkpoint = ToolBatchCheckpoint(null, "retained-$providerFailure-$priorToolVisible")
                val prior = ProviderEvent.ToolCall("prior", "write_fixture", args)
                checkpoint.enqueue(listOf(prior))
                checkpoint.execute(prior) { AgentToolResult(prior.callId, ToolResultContent.Text("prior uncertain receipt"), true, errorCode = "TOOL_OUTCOME_UNKNOWN") }
                val write = tool(prior.name) { error("The earlier mutation cannot be repeated") }
                val read = ToolExecutionBudget(AgentRunLimits()).bind(tool("github_read__selected") { error("Admission rejected") }) { _, _ ->
                    throw DispatchPolicyChangedException(listOf("engineering"))
                }
                var rounds = 0
                val session = session {
                    check(rounds++ == 0)
                    if (providerFailure) {
                        listOf(
                            ProviderEvent.Failed(
                                "Connection reset while settings changed",
                                errorCode = "DISPATCH_POLICY_CHANGED",
                                failureDetails = buildJsonObject {
                                    put("failed_stage", "provider_admission")
                                    put("dispatched", false)
                                }
                            )
                        )
                    } else {
                        listOf(ProviderEvent.ToolCall("new-read", read.definition.name, args), ProviderEvent.Completed)
                    }
                }
                val events = AgentRunner(AgentRunLimits(githubTask = true), checkpoint).run(session, listOfNotNull(read, write.takeIf { priorToolVisible })).toList()
                val failure = terminal(events)
                assertEquals("RECONCILIATION_REQUIRED", failure.errorCode)
                assertEquals("PARTIAL", failure.taskOutcome)
                val classified = ProfileFailureRecord.fromProvider(failure.message, failure.errorCode, failure.failureDetails)
                assertEquals("TOOL_OUTCOME_UNKNOWN", classified.category)
                assertEquals(RemoteRequestAcceptance.UNKNOWN, classified.remoteAcceptance)
                assertFalse(classified.dispatched == false)
                assertFalse(classified.retryAllowed)
                assertEquals(1, checkpoint.recoverySnapshot().unknownCount)
                assertEquals("TOOL_OUTCOME_UNKNOWN", checkpoint.recoverySnapshot().completedExchanges.first().results.single().errorCode)
                assertEquals(1, rounds)
            }
        }
    }

    @Test fun staleInventoryAllowsExplicitCorrectedDiscoveryWithoutChangingAuthority() = runTest {
        val definitions = (1..20).map { AgentToolDefinition("selected_$it", "Selected tool", args) }
        val catalog = ProgressiveToolCatalog(definitions, "tools")
        var rounds = 0
        val session = session {
            when (rounds++) {
                0 -> listOf(
                    ProviderEvent.ToolCall(
                        "stale-page",
                        catalog.definition.name,
                        buildJsonObject {
                            put("inventory_cursor", 12)
                            put("inventory_version", "old-version")
                        }
                    ),
                    ProviderEvent.Completed
                )
                1 -> listOf(ProviderEvent.ToolCall("corrected-page", catalog.definition.name, args), ProviderEvent.Completed)
                2 -> listOf(ProviderEvent.TextDelta("The first inventory page was discovered; coverage remains incomplete."), ProviderEvent.Completed)
                else -> error("No repeated discovery repair")
            }
        }
        val events = AgentRunner(AgentRunLimits(githubTask = true)).run(session, listOf(catalog)).toList()
        val results = events.filterIsInstance<AgentRunEvent.ToolFinished>()
        assertEquals(listOf("stale-page", "corrected-page"), results.map { it.call.callId })
        val rejected = results.first().result
        assertFalse(rejected.dispatched)
        assertEquals("STALE_INVENTORY", rejected.errorCode)
        assertEquals(null, ToolFailureMetadata.authorityCode(rejected))
        assertEquals(JsonPrimitive("inventory_pagination"), rejected.executionReceipt?.get("failed_stage"))
        assertEquals(JsonPrimitive(false), rejected.executionReceipt?.get("permissions_changed"))
        assertFalse(results.last().result.isError)
        assertTrue(events.providerEvents().any { it is ProviderEvent.Completed })
        assertFalse(events.providerEvents().any { it is ProviderEvent.Failed })
        assertEquals(3, rounds)
    }

    @Test fun policyFailureWhileRestoringEvidenceRetainsUnknownOutcomeWithoutAnotherRound() = runTest {
        for (bulkRestore in listOf(false, true)) {
            for (policy in listOf(
                DispatchPolicyChangedException(listOf("engineering")),
                dev.chungjungsoo.gptmobile.data.permissions.ToolAuthorizationRejected("POLICY_STALE", "Selected authority changed")
            )) {
                val checkpoint = ToolBatchCheckpoint(null, "restored-observer")
                val prior = ProviderEvent.ToolCall("prior", "write_fixture", args)
                val original = AgentToolResult(prior.callId, ToolResultContent.Text("retained uncertain receipt"), true, errorCode = "TOOL_OUTCOME_UNKNOWN")
                checkpoint.enqueue(listOf(prior))
                checkpoint.execute(prior) { original }
                val runner = if (bulkRestore) {
                    AgentRunner(AgentRunLimits(githubTask = true), checkpoint, onToolResultsRestored = { retained ->
                        assertEquals(original.content, retained.single().results.single().content)
                        throw policy
                    })
                } else {
                    AgentRunner(AgentRunLimits(githubTask = true), checkpoint, onToolResult = { _, _ -> throw policy })
                }
                val events = runner.run(session { error("No provider round after restoration authority failure") }, listOf(tool(prior.name) { error("No replay") })).toList()
                val delivered = events.filterIsInstance<AgentRunEvent.ToolFinished>()
                if (bulkRestore) {
                    assertTrue(delivered.isEmpty())
                } else {
                    val restored = delivered.single().result
                    assertEquals(original.content, restored.content)
                    assertEquals(original.errorCode, restored.errorCode)
                    assertTrue(restored.dispatched)
                }
                assertEquals("RECONCILIATION_REQUIRED", terminal(events).errorCode)
                assertEquals("PARTIAL", terminal(events).taskOutcome)
                assertEquals(1, checkpoint.recoverySnapshot().unknownCount)
            }
        }
    }

    @Test fun typedPolicyFailureCannotEnterTransportRetryOrToolFreeFinalization() = runTest {
        for (github in listOf(false, true)) {
            for (code in listOf("DISPATCH_POLICY_CHANGED", "POLICY_STALE")) {
                var rounds = 0
                val events = AgentRunner(AgentRunLimits(githubTask = github)).run(
                    session {
                        rounds++
                        listOf(ProviderEvent.Failed("Connection reset; HTTP 502", errorCode = code))
                    },
                    emptyList()
                ).toList()
                assertEquals(1, rounds)
                assertEquals(code, terminal(events).errorCode)
                assertEquals("CONFIGURATION_INVALIDATED", terminal(events).taskOutcome)
                assertFalse(events.providerEvents().any { it is ProviderEvent.Completed })
            }
        }
    }

    @Test fun thrownProviderGuardKeepsPriorUncertaintyAndPreservesPreparationPropagationOtherwise() = runTest {
        for (unknown in listOf(false, true)) {
            for (github in listOf(false, true)) {
                val checkpoint = ToolBatchCheckpoint(null, "thrown-provider-$unknown-$github")
                val prior = ProviderEvent.ToolCall("prior", "write_fixture", args)
                if (unknown) {
                    checkpoint.enqueue(listOf(prior))
                    checkpoint.execute(prior) { AgentToolResult(prior.callId, ToolResultContent.Text("retained uncertain operation"), true, errorCode = "TOOL_OUTCOME_UNKNOWN") }
                }
                val policy = DispatchPolicyChangedException(listOf("profile"))
                var rounds = 0
                val provider = object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> {
                        rounds++
                        throw policy
                    }
                }
                val observed = runCatching { AgentRunner(AgentRunLimits(githubTask = github), checkpoint).run(provider, emptyList()).toList() }
                if (unknown) {
                    val failure = terminal(observed.getOrThrow())
                    assertEquals("RECONCILIATION_REQUIRED", failure.errorCode)
                    assertEquals("PARTIAL", failure.taskOutcome)
                    assertEquals(JsonPrimitive("DISPATCH_POLICY_CHANGED"), failure.failureDetails?.get("authority_invalidation_code"))
                    assertFalse(failure.failureDetails?.get("dispatched") == JsonPrimitive(false))
                    assertEquals(1, checkpoint.recoverySnapshot().unknownCount)
                } else {
                    assertSame(policy, observed.exceptionOrNull())
                }
                assertEquals(1, rounds)
            }
        }
    }

    @Test fun downstreamPolicyExceptionStillPropagatesWithPriorUncertainty() = runTest {
        val checkpoint = ToolBatchCheckpoint(null, "downstream-policy")
        val prior = ProviderEvent.ToolCall("prior", "write_fixture", args)
        checkpoint.enqueue(listOf(prior))
        checkpoint.execute(prior) { AgentToolResult(prior.callId, ToolResultContent.Text("retained uncertain operation"), true, errorCode = "TOOL_OUTCOME_UNKNOWN") }
        val policy = DispatchPolicyChangedException(listOf("engineering"))
        var rounds = 0
        val observed = runCatching {
            AgentRunner(AgentRunLimits(githubTask = true), checkpoint).run(
                session {
                    rounds++
                    listOf(ProviderEvent.TextDelta("delivery"), ProviderEvent.Completed)
                },
                emptyList()
            ).collect { event ->
                if (event is AgentRunEvent.Provider && event.event is ProviderEvent.TextDelta) throw policy
            }
        }
        assertSame(policy, observed.exceptionOrNull())
        assertEquals(1, rounds)
        assertEquals(1, checkpoint.recoverySnapshot().unknownCount)
    }

    private fun tool(name: String, execute: suspend (String) -> AgentToolResult) = object : AgentTool {
        override val definition = AgentToolDefinition(name, "Selected fixture operation", args)
        override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = execute(callId)
    }

    private fun session(events: () -> List<ProviderEvent>) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow { events().forEach { emit(it) } }
        override fun retainedFailureResponse(failure: ProviderEvent.Failed): Flow<ProviderEvent> = error("Invalid authority cannot generate another answer")
    }

    private fun List<AgentRunEvent>.providerEvents() = filterIsInstance<AgentRunEvent.Provider>().map { it.event }
    private fun terminal(events: List<AgentRunEvent>) = events.providerEvents().filterIsInstance<ProviderEvent.Failed>().single()
}
