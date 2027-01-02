package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class IntelligentToolBatchTest {
    private fun call(id: String, name: String = "github_read", action: String? = null) = ProviderEvent.ToolCall(id, name, buildJsonObject { action?.let { put("action", it) } })
    private fun tool(name: String, repo: String? = null) = object : AgentTool {
        override val definition = AgentToolDefinition(name, "test", JsonObject(emptyMap()), githubSelectedRepository = repo)
        override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(callId, ToolResultContent.Text(callId), false)
    }

    @Test fun questionOnlyAllowsBoundIndependentReadsAndKeepsWritesBehindTheBarrier() {
        val question = call("ask", "github_decide")
        val read = ProviderEvent.ToolCall(
            "read",
            "github_read",
            buildJsonObject {
                put("owner", "owner")
                put("repo", "repo")
                put("commit_sha", "a".repeat(40))
            }
        )
        val tools = listOf(tool(read.name, "owner/repo"), tool("github_commit", "owner/repo")).associateBy { it.definition.name }
        assertTrue(independentQuestionReads(listOf(question, read), question, tools))
        assertFalse(independentQuestionReads(listOf(read, question), question, tools))
        assertFalse(independentQuestionReads(listOf(question, read, call("write", "github_commit")), question, tools))
        assertFalse(independentQuestionReads(listOf(question, read.copy(arguments = JsonObject(read.arguments - "commit_sha"))), question, tools))
        assertFalse(independentQuestionReads(listOf(question, read), question, mapOf(read.name to tool(read.name, "other/repo"))))
        val consent = question.copy(arguments = buildJsonObject { put("resolution", JsonObject(emptyMap())) })
        assertFalse(independentQuestionReads(listOf(consent, read), consent, tools))
    }

    @Test fun globalLeafCapacityLetsCoordinatorsRunTheirChildBatches() = runTest {
        var parentsEntered = 0
        var childrenExecuted = 0
        val allParentsEntered = CompletableDeferred<Unit>()
        val finished = withTimeoutOrNull(1_000L) {
            coroutineScope {
                repeat(20) { index ->
                    launch {
                        val owner = object : AgentTool {
                            override val definition = AgentToolDefinition("delegate_to_model", "Coordinate child work", JsonObject(emptyMap()), schedulesChildBatches = true)
                            override val managesExecutionBudget = true
                            override val coordinatesChildWork = true
                            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                                assertTrue(currentCoroutineContext()[ChildBatchSchedulingScope] != null)
                                parentsEntered++
                                if (parentsEntered == 20) allParentsEntered.complete(Unit)
                                allParentsEntered.await()
                                val child = call("child-$index")
                                IntelligentToolBatch(AdaptiveBatchWindow(1)).execute(
                                    listOf(ToolBatchNode(child, emptySet(), true)),
                                    dispatch = {
                                        childrenExecuted++
                                        AgentToolResult(it.callId, ToolResultContent.Text("Observed source"), false)
                                    },
                                    completed = { _, _ -> },
                                    progress = {}
                                )
                                return AgentToolResult(callId, ToolResultContent.Text("Child work complete"), false)
                            }
                        }
                        val parent = call("owner-$index", owner.definition.name)
                        IntelligentToolBatch(AdaptiveBatchWindow(1)).execute(
                            planIntelligentBatch(listOf(parent), mapOf(owner.definition.name to owner)),
                            dispatch = { owner.execute(it.callId, it.arguments) },
                            completed = { _, _ -> },
                            progress = {}
                        )
                    }
                }
            }
            true
        }
        assertEquals(20, parentsEntered)
        assertEquals("Every coordinator must let its child obtain execution capacity", true, finished)
        assertEquals(20, childrenExecuted)
    }

    @Test fun globalLeafCapacityStillBoundsSeparateLiveBatches() = runTest {
        assertGlobalCapacity(directCoordinator = false)
    }

    @Test fun globalCapacityStillBoundsCoordinatorsWhoseChildrenDispatchDirectly() = runTest {
        assertGlobalCapacity(directCoordinator = true)
    }

    private suspend fun assertGlobalCapacity(directCoordinator: Boolean) {
        var active = 0
        var peak = 0
        var entered = 0
        val atCapacity = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        withTimeout(1_000L) {
            coroutineScope {
                val batches = (1..24).map { index ->
                    async {
                        val leaf = call("leaf-$index", if (directCoordinator) "multi_search" else "github_read")
                        val executor = object : AgentTool {
                            override val definition = AgentToolDefinition(leaf.name, "Execute owned work", JsonObject(emptyMap()))
                            override val coordinatesChildWork = directCoordinator
                            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                                assertTrue(currentCoroutineContext()[ChildBatchSchedulingScope] == null)
                                active++
                                entered++
                                peak = maxOf(peak, active)
                                if (active == 20) atCapacity.complete(Unit)
                                try {
                                    release.await()
                                    return AgentToolResult(callId, ToolResultContent.Text("Observed source"), false)
                                } finally {
                                    active--
                                }
                            }
                        }
                        IntelligentToolBatch(AdaptiveBatchWindow(1)).execute(
                            planIntelligentBatch(listOf(leaf), mapOf(leaf.name to executor)),
                            dispatch = { executor.execute(it.callId, it.arguments) },
                            completed = { _, _ -> },
                            progress = {}
                        )
                    }
                }
                atCapacity.await()
                delay(1)
                assertEquals(20, entered)
                assertEquals(20, active)
                release.complete(Unit)
                batches.awaitAll()
            }
        }
        assertEquals(20, peak)
        assertEquals(24, entered)
        assertEquals(0, active)
    }

    @Test fun failedCatalogSelectionDoesNotBlockAlreadyAdmittedSearchAndGraphReads() = runTest {
        val discovery = call("catalog", ProgressiveToolCatalog.NAME)
        val search = call("search", "github_search", "search")
        val graph = call("graph", "repository_graph", "query")
        val calls = listOf(discovery, search, graph)
        val tools = calls.map { tool(it.name) }.associateBy { it.definition.name }
        val plan = planIntelligentBatch(calls, tools)
        for (read in plan.drop(1)) {
            assertEquals(setOf(discovery.callId), read.dependencies)
            assertTrue(read.failureDependencies.isEmpty())
        }
        val dispatched = mutableListOf<String>()
        val results = IntelligentToolBatch(AdaptiveBatchWindow(3)).execute(
            plan,
            dispatch = {
                dispatched += it.callId
                if (it == discovery) ToolResultEnvelope.error(it.callId, "INVALID_ARGUMENTS", "No action was selected") else tools.getValue(it.name).execute(it.callId, it.arguments)
            },
            completed = { _, _ -> },
            progress = {}
        )
        assertEquals(calls.map { it.callId }.toSet(), dispatched.toSet())
        assertEquals("INVALID_ARGUMENTS", results.first().errorCode)
        assertTrue(results.drop(1).none { it.isError })
    }

    @Test fun catalogFailureIsolationKeepsEarlierWorkspaceWritesAndUnknownToolsAsPrerequisites() = runTest {
        val write = call("write", "github_commit")
        val discovery = call("catalog", ProgressiveToolCatalog.NAME)
        val search = call("search", "github_search", "search")
        val calls = listOf(write, discovery, search)
        val tools = calls.map { tool(it.name) }.associateBy { it.definition.name }
        val plan = planIntelligentBatch(calls, tools)
        assertEquals(setOf(write.callId), plan.last().failureDependencies)
        val dispatched = mutableListOf<String>()
        val results = IntelligentToolBatch(AdaptiveBatchWindow(3)).execute(
            plan,
            dispatch = {
                dispatched += it.callId
                if (it == write) ToolResultEnvelope.error(it.callId, "WRITE_FAILED", "Write did not complete") else tools.getValue(it.name).execute(it.callId, it.arguments)
            },
            completed = { _, _ -> },
            progress = {}
        )
        assertEquals(listOf(write.callId, discovery.callId), dispatched)
        assertEquals("DEPENDENCY_FAILED", results.last().errorCode)
        assertFalse(results.last().dispatched)
        val unknown = call("unknown", "github_read__unregistered")
        assertEquals(setOf(discovery.callId), planIntelligentBatch(listOf(discovery, unknown), tools).last().failureDependencies)
        val saved = search.copy(arguments = buildJsonObject { put("view_cursor", "issued-cursor") })
        assertEquals(setOf(discovery.callId), planIntelligentBatch(listOf(discovery, saved), tools).last().failureDependencies)
    }

    @Test fun failedWatchDoesNotCancelAnIndependentPinnedCommitRead() = runTest {
        val watch = ProviderEvent.ToolCall(
            "watch",
            "github_watch_checks",
            buildJsonObject {
                put("commit_sha", "a".repeat(40))
                put("all_checks", false)
            }
        )
        val read = ProviderEvent.ToolCall(
            "commits",
            "github_context",
            buildJsonObject {
                put("action", "commits")
                put("commit_sha", "a".repeat(40))
                put("per_page", 10)
            }
        )
        val tools = listOf(tool(watch.name), tool(read.name)).associateBy { it.definition.name }
        val plan = planIntelligentBatch(listOf(watch, read), tools)
        assertEquals(setOf("watch"), plan[1].dependencies)
        assertTrue(plan[1].failureDependencies.isEmpty())
        val dispatched = mutableListOf<String>()
        val results = IntelligentToolBatch(AdaptiveBatchWindow(2)).execute(
            plan,
            dispatch = { call ->
                dispatched += call.callId
                if (call == watch) {
                    ToolResultEnvelope.error(call.callId, "INVALID_ARGUMENTS", "Missing run selector")
                } else {
                    AgentToolResult(call.callId, ToolResultContent.Text("commits"), false)
                }
            },
            completed = { _, _ -> },
            progress = {}
        )
        assertEquals(listOf("watch", "commits"), dispatched)
        assertFalse(results.last().isError)

        val write = call("write", "github_commit")
        val guarded = planIntelligentBatch(listOf(write, watch, read), tools + (write.name to tool(write.name)))
        assertEquals(setOf("watch", "write"), guarded.last().dependencies)
        assertEquals(setOf("write"), guarded.last().failureDependencies)
        val afterWriteFailure = IntelligentToolBatch(AdaptiveBatchWindow(2)).execute(
            guarded,
            dispatch = { call ->
                assertEquals(write, call)
                ToolResultEnvelope.error(call.callId, "WRITE_FAILED", "Write did not complete")
            },
            completed = { _, _ -> },
            progress = {}
        )
        assertTrue(afterWriteFailure.drop(1).all { it.errorCode == "DEPENDENCY_FAILED" && !it.dispatched })
    }

    @Test fun scopedWorkflowRunsSurviveAFailedInitialLookupOnlyForTheirBoundRepository() = runTest {
        val context = call("context", "github_context__one", "resolve")
        val head = "a".repeat(40)
        val runs = ProviderEvent.ToolCall(
            "runs",
            "github_ci__one",
            buildJsonObject {
                put("action", "runs")
                put("owner", "owner")
                put("repo", "repo")
                put("head_sha", head)
                put("branch", "main")
            }
        )
        fun plan(read: ProviderEvent.ToolCall, select: ProviderEvent.ToolCall = context, repository: String = "owner/repo") = planIntelligentBatch(
            listOf(select, read),
            mapOf(select.name to tool(select.name, "owner/repo"), read.name to tool(read.name, repository))
        )
        val nodes = plan(runs)
        assertEquals(setOf(context.callId), nodes.last().dependencies)
        assertTrue(nodes.last().failureDependencies.isEmpty())
        val results = IntelligentToolBatch(AdaptiveBatchWindow(2)).execute(
            nodes,
            dispatch = {
                if (it == context) ToolResultEnvelope.error(it.callId, "READ_DEADLINE", "Context read timed out") else tool(it.name).execute(it.callId, it.arguments)
            },
            completed = { _, _ -> },
            progress = {}
        )
        assertTrue(results.first().isError)
        assertFalse(results.last().isError)
        val foreignContext = context.copy(
            arguments = buildJsonObject {
                put("action", "resolve")
                put("repo", "elsewhere")
            }
        )
        val guarded = listOf(
            plan(runs.copy(arguments = JsonObject(runs.arguments - "head_sha"))),
            plan(runs.copy(arguments = JsonObject(runs.arguments - "owner"))),
            plan(runs.copy(name = "github_ci__two")),
            plan(runs, repository = "owner/elsewhere"),
            plan(runs, select = foreignContext)
        )
        for (case in guarded) assertEquals(setOf(context.callId), case.last().failureDependencies)
    }

    @Test fun admissionNeverRunsADependentWhosePrerequisiteWasDeferred() {
        val read = call("read")
        val write = call("write", "github_commit")
        val nodes = listOf(ToolBatchNode(read, emptySet(), true), ToolBatchNode(write, setOf("read"), false))
        val partial = ToolBatchPlan(listOf(write), listOf(read), emptySet(), emptySet(), emptySet(), mapOf(toolRepeatKey(write) to 1))
        val closed = dependencyClosedPlan(partial, nodes)
        assertTrue(closed.executable.isEmpty())
        assertEquals(setOf("write"), closed.dependencyDeferredIds)
        assertEquals(0, closed.acceptedByName.getValue(toolRepeatKey(write)))
        val complete = dependencyClosedPlan(partial.copy(executable = listOf(read, write), deferred = emptyList()), nodes)
        assertEquals(listOf("read", "write"), complete.executable.map { it.callId })
    }

    @Test fun pinnedSourceCanUseRemainingAllowanceWhenInitialContextIsDeferred() {
        val context = call("context", "github_context", "resolve")
        val read = ProviderEvent.ToolCall("read", "github_read", buildJsonObject { put("commit_sha", "a".repeat(40)) })
        val unpinned = call("unpinned", "github_read")
        val tools = listOf(tool("github_context"), tool("github_read")).associateBy { it.definition.name }
        val nodes = planIntelligentBatch(listOf(context, read, unpinned), tools)
        assertEquals(setOf("context"), nodes[1].dependencies)
        assertTrue(nodes[1].failureDependencies.isEmpty())
        assertEquals(setOf("context"), nodes[2].failureDependencies)
        val partial = ToolBatchPlan(listOf(read, unpinned), listOf(context), emptySet(), emptySet(), emptySet(), emptyMap())
        val closed = dependencyClosedPlan(partial, nodes)
        assertEquals(listOf(read), closed.executable)
        assertEquals(setOf("unpinned"), closed.dependencyDeferredIds)
    }

    @Test fun prioritizeBlockingReadButReturnReceiptsInRequestOrder() = runTest {
        val started = mutableListOf<String>()
        val nodes = listOf(
            ToolBatchNode(call("unrelated"), emptySet(), true),
            ToolBatchNode(call("dependent"), setOf("baseline"), true),
            ToolBatchNode(call("baseline"), emptySet(), true)
        )
        val result = IntelligentToolBatch(AdaptiveBatchWindow(1)).execute(
            nodes,
            dispatch = {
                started += it.callId
                AgentToolResult(it.callId, ToolResultContent.Text(it.callId), false)
            },
            completed = { _, _ -> },
            progress = {}
        )
        assertEquals("baseline", started.first())
        assertEquals(nodes.map { it.call.callId }, result.map { it.callId })
    }

    @Test fun sameToolReadsOverlapAndReceiptsRemainInModelOrder() = runTest {
        val calls = List(10) { call(it.toString()) }
        val nodes = planIntelligentBatch(calls, mapOf("github_read" to tool("github_read")))
        var active = 0
        var peak = 0
        val progress = mutableListOf<ToolBatchProgress>()
        val result = IntelligentToolBatch(AdaptiveBatchWindow(6), { testScheduler.currentTime }).execute(
            nodes,
            dispatch = {
                active++
                peak = maxOf(active, peak)
                delay(100)
                active--
                AgentToolResult(it.callId, ToolResultContent.Text(it.callId), false)
            },
            completed = { _, _ -> },
            progress = { progress += it }
        )
        assertTrue(peak in 5..6)
        assertEquals(calls.map { it.callId }, result.map { it.callId })
        assertEquals(10, progress.last().completed)
        assertEquals(0, progress.last().active)
    }

    @Test fun schedulingAWatchDoesNotMakeCommitsDependOnTheSubscription() = runTest {
        val watch = call("watch", "github_watch_checks")
        val commits = call("commits", "github_context", "commits")
        val write = call("write", "github_commit")
        val calls = listOf(watch, commits, write)
        val tools = calls.map { tool(it.name) }.associateBy { it.definition.name }
        val planned = planIntelligentBatch(calls, tools)
        assertFalse(planned.first().parallelRead)
        assertEquals(setOf("watch"), planned[1].dependencies)
        assertTrue(planned[1].failureDependencies.isEmpty())
        val results = IntelligentToolBatch(AdaptiveBatchWindow(3)).execute(
            planned,
            dispatch = { if (it == watch) ToolResultEnvelope.error(it.callId, "INVALID_ARGUMENTS", "Missing target") else tools.getValue(it.name).execute(it.callId, it.arguments) },
            completed = { _, _ -> },
            progress = {}
        )
        assertFalse(results[1].isError)
        assertEquals("DEPENDENCY_FAILED", results.last().errorCode)
        val afterWrite = planIntelligentBatch(listOf(write, watch, commits), tools)
        assertEquals(setOf("write"), afterWrite.last().failureDependencies)

        val inline = watch.copy(arguments = buildJsonObject { put("wait_timeout_seconds", 2) })
        val bounded = planIntelligentBatch(listOf(inline, commits), tools)
        assertTrue(bounded.first().parallelRead)
        assertTrue(bounded.last().dependencies.isEmpty())
    }

    @Test fun failedReadPreventsDependentWriteAndLaterReads() = runTest {
        val calls = listOf(call("read"), call("write", "github_commit"), call("later"))
        val tools = listOf(tool("github_read"), tool("github_commit")).associateBy { it.definition.name }
        val dispatched = mutableListOf<String>()
        val results = IntelligentToolBatch(AdaptiveBatchWindow(6)).execute(
            planIntelligentBatch(calls, tools),
            dispatch = {
                dispatched += it.callId
                ToolResultEnvelope.error(it.callId, "READ_FAILED", "failed", dispatched = true)
            },
            completed = { _, _ -> },
            progress = {}
        )
        assertEquals(listOf("read"), dispatched)
        assertTrue(results.drop(1).all { it.errorCode == "DEPENDENCY_FAILED" && !it.dispatched })
        assertTrue(results.drop(1).all { it.executionReceipt?.get("native_dependency_state") == kotlinx.serialization.json.JsonPrimitive("FAILED") })
        assertTrue(results.drop(1).all { it.executionReceipt?.get("dependency_failed_count") == kotlinx.serialization.json.JsonPrimitive(1) })
    }

    @Test fun catalogDiscoveryRunsAfterAnUnrelatedPermissionRejection() = runTest {
        val calls = listOf(call("location", "device_location"), call("discovery", ProgressiveToolCatalog.NAME))
        val tools = calls.map { tool(it.name) }.associateBy { it.definition.name }
        val dispatched = mutableListOf<String>()
        val results = IntelligentToolBatch(AdaptiveBatchWindow(2)).execute(
            planIntelligentBatch(calls, tools),
            dispatch = {
                dispatched += it.callId
                if (it.callId == "location") {
                    ToolResultEnvelope.error(it.callId, "PERMISSION_DENIED", "Permission missing")
                } else {
                    AgentToolResult(it.callId, ToolResultContent.Text("catalog"), false)
                }
            },
            completed = { _, _ -> },
            progress = {}
        )
        assertEquals(listOf("location", "discovery"), dispatched)
        assertEquals("PERMISSION_DENIED", results.first().errorCode)
        assertFalse(results.last().isError)
    }

    @Test fun restoredFailedReadBlocksQueuedDependentWithoutReemittingItsReceipt() = runTest {
        val read = call("read")
        val write = call("write", "github_commit")
        val calls = listOf(read, write)
        val tools = listOf(tool("github_read"), tool("github_commit")).associateBy { it.definition.name }
        val retained = ToolResultEnvelope.error(read.callId, "READ_FAILED", "Saved failure", dispatched = true).copy(sharedResult = true)
        val completions = mutableListOf<Pair<ProviderEvent.ToolCall, AgentToolResult>>()

        val results = IntelligentToolBatch(AdaptiveBatchWindow(6)).execute(
            planIntelligentBatch(calls, tools),
            dispatch = { error("Neither the restored prerequisite nor its queued dependent may dispatch") },
            completed = { call, result -> completions += call to result },
            progress = {},
            restored = mapOf(read.callId to retained)
        )

        assertEquals(calls.map { it.callId }, results.map { it.callId })
        assertSame(retained, results.first())
        val blocked = results.last()
        assertEquals("DEPENDENCY_FAILED", blocked.errorCode)
        assertTrue(blocked.isError)
        assertFalse(blocked.dispatched)
        assertEquals(listOf(write to blocked), completions)
    }

    @Test fun cancelledWorkerStopsTheCollectorAndLeavesQueuedCallsUndispatched() = runTest {
        val calls = listOf(call("interrupted"), call("queued"))
        val dispatched = mutableListOf<String>()
        try {
            withTimeout(1_000) {
                IntelligentToolBatch(AdaptiveBatchWindow(1)).execute(
                    planIntelligentBatch(calls, mapOf("github_read" to tool("github_read"))),
                    dispatch = {
                        dispatched += it.callId
                        throw CancellationException("Interrupted tool")
                    },
                    completed = { _, _ -> error("A cancelled operation has no completed receipt") },
                    progress = {}
                )
            }
            error("Expected cancellation")
        } catch (cancelled: CancellationException) {
            assertFalse("The collector must stop without waiting for its deadline", cancelled is TimeoutCancellationException)
            assertEquals("Interrupted tool", cancelled.message)
        }
        assertEquals(listOf("interrupted"), dispatched)
    }

    @Test fun contextChangesAndUnknownOperationsAreBarriers() {
        val calls = listOf(call("a"), call("context", "github_context", "resolve"), call("b"), call("unknown", "custom"), call("c"))
        val tools = calls.map { tool(it.name) }.associateBy { it.definition.name }
        val plan = planIntelligentBatch(calls, tools)
        assertFalse(plan[1].parallelRead)
        assertFalse(plan[3].parallelRead)
        assertEquals(setOf("context"), plan[2].dependencies)
        assertTrue(plan[3].dependencies.containsAll(setOf("a", "context", "b")))
        assertEquals(setOf("unknown"), plan[4].dependencies)
    }

    @Test fun invalidGraphIsRejectedBeforeAnyDispatch() = runTest {
        var dispatched = false
        try {
            IntelligentToolBatch(AdaptiveBatchWindow(5)).execute(
                listOf(ToolBatchNode(call("a"), setOf("b"), true), ToolBatchNode(call("b"), setOf("a"), true)),
                dispatch = {
                    dispatched = true
                    error("must not dispatch")
                },
                completed = { _, _ -> },
                progress = {}
            )
            error("Expected graph rejection")
        } catch (_: IllegalArgumentException) {
            assertFalse(dispatched)
        }
    }

    @Test fun adaptiveWindowHonorsProfileCapAndBacksOff() {
        val window = AdaptiveBatchWindow(8)
        repeat(100) { window.observe(false, 100) }
        assertEquals(8, window.concurrency)
        window.observe(true, 100)
        assertEquals(4, window.concurrency)
        window.observe(false, 20_000)
        assertEquals(2, window.concurrency)
        assertEquals(1, AdaptiveBatchWindow(1).concurrency)
    }

    @Test fun congestionAndLatencyFeedbackAreIsolatedFromSemanticErrorsAndOtherLanes() {
        val window = AdaptiveBatchWindow(8)
        val success = AgentToolResult("call", ToolResultContent.Text("ok"), false)
        repeat(30) { window.observe("healthy", success, 50) }
        val healthy = window.capacity("healthy")
        val limited = success.copy(isError = true, errorCode = "PROVIDER_RATE_LIMITED")
        repeat(4) { window.observe("limited", limited, 50) }
        assertEquals(1, window.capacity("limited"))
        assertEquals(healthy, window.capacity("healthy"))
        repeat(10) { window.observe("healthy", success.copy(isError = true, errorCode = "INVALID_ARGUMENTS"), 60_000) }
        assertEquals(healthy, window.capacity("healthy"))
    }

    @Test fun checkpointResumesInterruptedReadButNeverRepeatsUnknownWrite() = runTest {
        for (read in listOf(true, false)) {
            val checkpoint = ToolBatchCheckpoint(null, "scope")
            val call = call("call", if (read) "github_read" else "github_commit")
            checkpoint.enqueue(listOf(call))
            try {
                checkpoint.execute(call, replayableRead = read) { throw IllegalStateException("lost process") }
            } catch (_: IllegalStateException) {
                // Dispatch intent remains, with no invented receipt.
            }
            var dispatched = false
            val result = checkpoint.execute(call, replayableRead = read) {
                dispatched = true
                AgentToolResult(call.callId, ToolResultContent.Text("retained result"), false)
            }
            assertEquals(read, dispatched)
            assertEquals(!read, result.isError)
        }
    }
}
