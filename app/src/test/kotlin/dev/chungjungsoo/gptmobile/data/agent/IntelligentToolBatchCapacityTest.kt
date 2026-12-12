package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IntelligentToolBatchCapacityTest {
    private fun tool(name: String, coordinatesChildren: Boolean = false) = object : AgentTool {
        override val coordinatesChildWork = coordinatesChildren
        override val definition = AgentToolDefinition(name, "test", JsonObject(emptyMap()), schedulesChildBatches = coordinatesChildren)
        override suspend fun execute(callId: String, arguments: JsonObject) = result(callId)
    }

    private fun result(id: String) = AgentToolResult(id, ToolResultContent.Text(id), false)

    @Test fun saturatedParentCoordinatorsDoNotHoldCapacityNeededByTheirChildren() = runTest {
        val coordinator = tool("delegate_to_model", coordinatesChildren = true)
        val reader = tool("github_read")
        val parentsReady = CompletableDeferred<Unit>()
        var enteredParents = 0
        var activeReads = 0
        var peakReads = 0
        val dispatchedReads = mutableListOf<String>()
        val completedReads = mutableListOf<String>()
        val results = withTimeout(2_000) {
            coroutineScope {
                List(20) { parent ->
                    async {
                        val call = ProviderEvent.ToolCall("parent-$parent", coordinator.definition.name, buildJsonObject {})
                        IntelligentToolBatch(AdaptiveBatchWindow(1)).execute(
                            planIntelligentBatch(listOf(call), mapOf(coordinator.definition.name to coordinator)),
                            dispatch = { admitted ->
                                if (++enteredParents == 20) parentsReady.complete(Unit)
                                parentsReady.await()
                                val children = List(3) { child -> ProviderEvent.ToolCall("${admitted.callId}-child-$child", reader.definition.name, buildJsonObject {}) }
                                val childResults = IntelligentToolBatch(AdaptiveBatchWindow(3)).execute(
                                    planIntelligentBatch(children, mapOf(reader.definition.name to reader)),
                                    dispatch = { read ->
                                        dispatchedReads += read.callId
                                        activeReads++
                                        peakReads = maxOf(peakReads, activeReads)
                                        delay(10)
                                        activeReads--
                                        result(read.callId)
                                    },
                                    completed = { _, receipt -> completedReads += receipt.callId },
                                    progress = {}
                                )
                                assertEquals(children.map { it.callId }, childResults.map { it.callId })
                                result(admitted.callId)
                            },
                            completed = { _, _ -> },
                            progress = {}
                        ).single()
                    }
                }.awaitAll()
            }
        }
        assertEquals(20, enteredParents)
        assertEquals((0 until 20).map { "parent-$it" }, results.map { it.callId })
        assertEquals(60, dispatchedReads.size)
        assertEquals(60, dispatchedReads.distinct().size)
        assertEquals(60, completedReads.size)
        assertEquals(60, completedReads.distinct().size)
        assertEquals(dispatchedReads.toSet(), completedReads.toSet())
        assertTrue(results.none { it.isError })
        assertEquals(0, activeReads)
        assertEquals(20, peakReads)
    }

    @Test fun ordinaryCallsAcrossRunsKeepTheGlobalCeilingDespiteCallerSuppliedCoordinatorFields() = runTest {
        val reader = tool("github_read")
        var active = 0
        var peak = 0
        val results = coroutineScope {
            List(30) { index ->
                async {
                    val call = ProviderEvent.ToolCall(
                        "read-$index",
                        reader.definition.name,
                        buildJsonObject {
                            put("coordinatesChildWork", true)
                            put("schedulesChildBatches", true)
                        }
                    )
                    IntelligentToolBatch(AdaptiveBatchWindow(1)).execute(
                        planIntelligentBatch(listOf(call), mapOf(reader.definition.name to reader)),
                        dispatch = {
                            active++
                            peak = maxOf(peak, active)
                            delay(10)
                            active--
                            result(it.callId)
                        },
                        completed = { _, _ -> },
                        progress = {}
                    ).single()
                }
            }.awaitAll()
        }
        assertEquals((0 until 30).map { "read-$it" }, results.map { it.callId })
        assertEquals(0, active)
        assertEquals(20, peak)
    }
}
