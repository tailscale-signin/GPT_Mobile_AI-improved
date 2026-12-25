package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FreePromptToolSessionTest {
    private val tool = AgentToolDefinition("web_search", "Search selected public engines", JsonObject(emptyMap()))
    private val command = """{"type":"tool_call","name":"web_search","arguments":{"query":"public research"}}"""
    private fun session(block: suspend FlowCollector<ProviderEvent>.() -> Unit) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
            assertTrue(tools.isEmpty())
            assertTrue(exchanges.isEmpty())
            block()
        }
    }

    @Test fun chunkedCommandsAreHiddenAndBecomeAuthorizedTypedCallsOnlyAfterCompletion() = runTest {
        val bridge = FreePromptToolSession { instruction, _ ->
            assertTrue(instruction.contains("web_search"))
            session {
                command.chunked(3).forEach { emit(ProviderEvent.TextDelta(it)) }
                emit(ProviderEvent.Completed)
            }
        }
        val events = bridge.streamRound(listOf(tool), emptyList()).toList()
        assertEquals("web_search", events.filterIsInstance<ProviderEvent.ToolCall>().single().name)
        assertFalse(events.any { it is ProviderEvent.TextDelta })
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test fun interruptedOrFailedCommandsNeverExecuteAndAreNeverPublishedAsProse() = runTest {
        for (explicitFailure in listOf(false, true)) {
            val bridge = FreePromptToolSession { _, _ ->
                session {
                    emit(ProviderEvent.TextDelta(command))
                    if (explicitFailure) emit(ProviderEvent.Failed("Rate limited", errorCode = "PROVIDER_RATE_LIMITED"))
                }
            }
            val events = bridge.streamRound(listOf(tool), emptyList()).toList()
            assertFalse(events.any { it is ProviderEvent.ToolCall || it is ProviderEvent.TextDelta || it == ProviderEvent.Completed })
            assertEquals(1, events.filterIsInstance<ProviderEvent.Failed>().size)
        }
    }

    @Test fun unknownCommandsCannotEscapeTheAllowlistOrTriggerHiddenRetries() = runTest {
        var attempts = 0
        val bridge = FreePromptToolSession { _, _ ->
            session {
                attempts++
                emit(ProviderEvent.TextDelta(command.replace("web_search", "delete_files")))
                emit(ProviderEvent.Completed)
            }
        }
        val events = bridge.streamRound(listOf(tool), emptyList()).toList()
        assertEquals(1, attempts)
        assertFalse(events.any { it is ProviderEvent.ToolCall || it is ProviderEvent.TextDelta || it == ProviderEvent.Completed })
        assertEquals("OUTPUT_PROTOCOL_INVALID", events.filterIsInstance<ProviderEvent.Failed>().single().errorCode)
    }

    @Test fun aRejectedDecisionNamesItsCauseWithoutTheModelText() = runTest {
        suspend fun failure(text: String, tools: List<AgentToolDefinition> = listOf(tool), block: suspend FlowCollector<ProviderEvent>.() -> Unit = { emit(ProviderEvent.Completed) }) =
            FreePromptToolSession { _, _ ->
                session {
                    emit(ProviderEvent.TextDelta(text))
                    block()
                }
            }.streamRound(tools, emptyList()).toList().filterIsInstance<ProviderEvent.Failed>().single()
        val unknown = failure(command.replace("web_search", "delete_files"))
        assertEquals("UNKNOWN_TOOL", unknown.kind())
        assertEquals("UNFINISHED_STREAM", failure(command) {}.kind())
        assertEquals("UNEXPECTED_NATIVE_CALL", failure("") { emit(ProviderEvent.ToolCall("id", "web_search", JsonObject(emptyMap()))) }.kind())
        assertFalse(unknown.failureDetails.toString().contains("delete_files"))
        assertTrue(ToolDecisionFailure.matches(unknown.errorCode, unknown.failureDetails))
        assertFalse(ToolDecisionFailure.matches(unknown.errorCode, null))
        assertFalse(ToolDecisionFailure.matches("STREAM_DEGRADED", unknown.failureDetails))
        assertEquals("MALFORMED_JSON", ToolDecisionFailure.reportedKind("AMBIGUOUS_CALL"))
    }

    /** One visible repair asks for the decision again. A second rejection ends the run with its cause. */
    @Test fun theRunnerRepairsOneRejectedDecisionAfterAPreamble() = runTest {
        for (repaired in listOf(true, false)) {
            val executed = mutableListOf<String>()
            var requests = 0
            val search = object : dev.chungjungsoo.gptmobile.data.agent.AgentTool {
                override val definition = AgentToolDefinition("web_search", "Search", kotlinx.serialization.json.Json.parseToJsonElement("""{"type":"object","properties":{"query":{"type":"string"}}}""") as JsonObject)
                override suspend fun execute(callId: String, arguments: JsonObject): dev.chungjungsoo.gptmobile.data.agent.AgentToolResult {
                    executed += callId
                    return dev.chungjungsoo.gptmobile.data.agent.AgentToolResult(callId, dev.chungjungsoo.gptmobile.data.agent.ToolResultContent.Text("one result"), false, dispatched = true)
                }
            }
            val bridge = FreePromptToolSession { _, exchanges ->
                object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, unused: List<AgentToolExchange>) = flow {
                        requests++
                        when {
                            exchanges.isNotEmpty() -> emit(ProviderEvent.TextDelta("The answer uses one result."))
                            requests > 1 && repaired -> emit(ProviderEvent.TextDelta(command))
                            else -> {
                                emit(ProviderEvent.TextDelta("<progress_update> I will look this up. </progress_update>"))
                                emit(ProviderEvent.TextDelta(command.replace("\"web_search\"", "\"unknown_search\"")))
                            }
                        }
                        emit(ProviderEvent.Completed)
                    }
                }
            }
            val events = dev.chungjungsoo.gptmobile.data.agent.AgentRunner().run(bridge, listOf(search)).toList()
            val failures = events.filterIsInstance<dev.chungjungsoo.gptmobile.data.agent.AgentRunEvent.Provider>().mapNotNull { it.event as? ProviderEvent.Failed }
            assertEquals(events.toString(), 1, events.count { it is dev.chungjungsoo.gptmobile.data.agent.AgentRunEvent.Notice && "tool" in it.message.lowercase() })
            if (repaired) {
                assertEquals(events.toString(), 0, failures.size)
                assertEquals(1, executed.size)
                assertEquals(3, requests)
            } else {
                assertEquals(0, executed.size)
                assertEquals(2, requests)
                assertEquals("UNKNOWN_TOOL", failures.single().kind())
                assertEquals("TOOL_RETRY_EXHAUSTED", (failures.single().failureDetails?.get("tool_protocol_recovery_outcome") as kotlinx.serialization.json.JsonPrimitive).content)
            }
        }
    }

    private fun ProviderEvent.Failed.kind() = (failureDetails?.get(ToolDecisionFailure.KIND) as? kotlinx.serialization.json.JsonPrimitive)?.content

    @Test fun toolsDisabledNeverRepairsOrExecutesACommand() = runTest {
        var attempts = 0
        val bridge = FreePromptToolSession { _, _ ->
            session {
                attempts++
                emit(ProviderEvent.TextDelta(command))
                emit(ProviderEvent.Completed)
            }
        }
        val events = bridge.streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, attempts)
        assertFalse(events.any { it is ProviderEvent.ToolCall || it is ProviderEvent.TextDelta })
        assertTrue(events.any { it is ProviderEvent.Failed })
    }

    @Test fun ordinaryAnswersStillStreamWithoutARepairRequest() = runTest {
        var attempts = 0
        val bridge = FreePromptToolSession { _, _ ->
            session {
                attempts++
                emit(ProviderEvent.TextDelta("Hello"))
                emit(ProviderEvent.TextDelta(" there"))
                emit(ProviderEvent.Completed)
            }
        }
        val events = bridge.streamRound(listOf(tool), emptyList()).toList()
        assertEquals("Hello there", events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
        assertEquals(1, attempts)
    }

    @Test fun cancellationPropagatesWithoutExecutingOrRepairing() = runTest {
        val bridge = FreePromptToolSession { _, _ ->
            session {
                emit(ProviderEvent.TextDelta(command))
                throw CancellationException("stopped")
            }
        }
        val events = mutableListOf<ProviderEvent>()
        val error = runCatching { bridge.streamRound(listOf(tool), emptyList()).collect { events += it } }.exceptionOrNull()
        assertTrue(error is CancellationException)
        assertFalse(events.any { it is ProviderEvent.ToolCall || it is ProviderEvent.TextDelta })
    }
}
