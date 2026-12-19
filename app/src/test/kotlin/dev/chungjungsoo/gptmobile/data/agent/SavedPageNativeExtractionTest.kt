package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubResultViews
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedPageNativeExtractionTest {
    @Test fun actualNativeRangePagesRecoverEmptyNotesWithoutChangingTheirSourceDeliveryIdentity() = runBlocking {
        val views = GitHubResultViews(pageBytes = 4096)
        val name = "github_read__selected"
        val commit = "a".repeat(40)
        val args = buildJsonObject {
            put("commit_sha", commit)
            put(
                "ranges",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("path", "src/Parser.kt")
                            put("start_line", 1)
                            put("end_line", 1000)
                        }
                    )
                )
            )
        }
        val source = buildJsonObject {
            put("commit_sha", commit)
            put(
                "items",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("path", "src/Parser.kt")
                            put("sha", "b".repeat(40))
                            put("start_line", 1)
                            put("end_line", 1000)
                            put("content", "fun boundedRead() = sourceRange()\n".repeat(1000))
                            put("range_complete", true)
                        }
                    )
                )
            )
        }
        val initialCall = ProviderEvent.ToolCall("native-source", name, args)
        val first = views.present("selected-scope", "github_read", name, AgentToolResult(initialCall.callId, ToolResultContent.Json(source), false), args)
        val firstBody = (first.content as ToolResultContent.Json).value as JsonObject
        val next = requireNotNull(firstBody["continuation_call"] as? JsonObject)
        val nextArgs = next["arguments"] as JsonObject
        val laterCall = ProviderEvent.ToolCall("native-source-page", name, nextArgs)
        val later = views.read("selected-scope", "github_read", name, (nextArgs["view_cursor"] as JsonPrimitive).content, laterCall.callId)
        for ((call, result) in listOf(initialCall to first, laterCall to later)) {
            val exchange = AgentToolExchange(listOf(call), listOf(result))
            val proofs = ToolResultDeliveryProof.capture(exchange.results)
            val sources = SavedPageReading.sources(listOf(exchange), proofs)
            var recovery: JsonObject? = null
            var reading: JsonObject? = null
            val session = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) =
                    SavedPageDeliveryRound.providerRound(exchanges, flowOf(ProviderEvent.Completed))
            }
            val events = SavedPageDeliveryRound.read(session, listOf(exchange), sourceCallIds = setOf(call.callId), retainRecovery = { recovery = it }) { notes ->
                reading = SavedPageReading.append(null, sources, notes, recovery)
            }.toList()
            assertEquals(listOf(ProviderEvent.Completed), events)
            assertNotNull(recovery)
            val retained = requireNotNull(reading)
            SavedPageReading.validate(retained, mapOf(call.callId to ToolHandoffReceipt.fingerprint(call)), proofs)
            assertTrue(retained.toString().contains("src/Parser.kt"))
            assertEquals(proofs, ToolResultDeliveryProof.capture(exchange.results))
        }
    }
}
