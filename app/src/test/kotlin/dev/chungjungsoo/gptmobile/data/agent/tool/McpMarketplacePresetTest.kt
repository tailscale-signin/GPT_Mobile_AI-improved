package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.catalog.freeMcpPresets
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType
import dev.chungjungsoo.gptmobile.data.github.GitHubChatProfileOverride
import dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpMarketplacePresetTest {
    @Test fun overlappingProviderToolNamesKeepDistinctModelAliases() {
        val overlaps = mapOf(
            "get_weather" to listOf("clockcrest", "meteostat"),
            "find_stations" to listOf("meteostat", "eddy3d-climate"),
            "get_station" to listOf("meteostat", "eddy3d-climate"),
            "generate_palette" to listOf("colors-to", "colorbox"),
            "check_contrast" to listOf("colors-to", "colorbox")
        )
        val names = overlaps.flatMap { (operation, providers) ->
            providers.map { provider ->
                val preset = freeMcpPresets.single { it.id == provider }
                namespaceMcpToolName(preset.alias, operation)
            }
        }
        assertEquals(names.size, names.toSet().size)
        assertTrue(names.all { it.matches(Regex("[a-z0-9_]{1,64}")) })
    }

    @Test fun savedClockCrestContractRechecksOldRejectionAndRequiresValidArgumentsAndGrant() = runBlocking {
        val preset = freeMcpPresets.single { it.id == "clockcrest" }
        val connection = ToolConnection(
            "clock", preset.name, preset.alias, ToolConnectionType.MCP, preset.commandOrUrl, preset.suggestedAuthType,
            null, null, marketplaceOrigin = "MARKETPLACE", marketplaceProviderId = preset.id
        )
        val config = McpConnectionConfig(connection.connectionUid, requireNotNull(connection.endpointUrl), false)
        val source = ProfileInventorySource(
            ProfileInventoryKey("profile", "mcp/clock", "fixture"),
            connection.name,
            connection,
            emptySet(),
            GitHubChatProfileOverride.newProfile
        )
        val args = buildJsonObject { put("tz", "Etc/GMT+4") }
        var calls = 0
        LocalServiceHealth.networkChanged()
        HttpClient(
            MockEngine { request ->
                assertNull(request.headers["Authorization"])
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                val result = when (body["method"]) {
                    JsonPrimitive("server/discover") -> """{"resultType":"complete","supportedVersions":["2026-07-28"],"capabilities":{"tools":{}}}"""
                    JsonPrimitive("tools/list") -> """
                        {"resultType":"complete","tools":[{"name":"get_current_time","inputSchema":{
                            "type":"object","required":["tz"],"properties":{"tz":{"type":"string","pattern":"^[A-Za-z0-9_+\\-/]+$"}}
                        }}]}
                    """.trimIndent()
                    JsonPrimitive("tools/call") -> {
                        calls++
                        val params = body.getValue("params").jsonObject
                        assertEquals(JsonPrimitive("get_current_time"), params["name"])
                        assertEquals(args, params["arguments"])
                        """{"resultType":"complete","content":[{"type":"text","text":"12:00"}]}"""
                    }
                    else -> error("Unexpected RPC")
                }
                respond(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", body.getValue("id"))
                        put("result", Json.parseToJsonElement(result))
                    }.toString(),
                    headers = headersOf("Content-Type", "application/json")
                )
            }
        ).use { client ->
            val manager = McpClientManager(client, modern = ModernMcpTransport(client))
            try {
                val remote = manager.listTools(config, awaitCompletion = true).single()
                val declaration = manager.declarations(config.connectionUid, config.configurationRevision).getValue(remote.name)
                val original = ProfileToolIntelligence.entry(source, remote, declaration)
                assertFalse(original.assigned)
                val retained = original.copy(schemaDialectVersion = 1, unavailableReason = "UNSUPPORTED_TOOL_SCHEMA").compileAdmission()
                assertNull(retained.unavailableReason)
                assertFalse(retained.assigned)
                assertEquals("mcp__clockcrest__get_current_time", retained.alias)
                var granted = false
                val tool = McpAgentTool(
                    definition = mcpToolDefinition(connection.alias, remote),
                    authType = connection.authType,
                    config = { _, _ -> config },
                    remoteToolName = remote.name,
                    clientManager = manager,
                    connectionUid = connection.connectionUid,
                    expectedTool = remote,
                    expectedDeclaration = retained.declaration,
                    catalogUnavailableReason = retained.unavailableReason,
                    argumentAdmission = {
                        if (!granted) throw McpLocalToolRejection("TOOL_AUTHORITY_CHANGED", "Connection is not assigned")
                    }
                )
                assertEquals("TOOL_AUTHORITY_CHANGED", tool.execute("unassigned", args).errorCode)
                granted = true
                assertEquals("INVALID_ARGUMENTS", tool.execute("invalid", buildJsonObject { put("tz", "bad zone") }).errorCode)
                assertEquals(0, calls)
                val result = tool.execute("valid", args)
                assertFalse(result.isError)
                assertTrue(result.dispatched)
                assertEquals(1, calls)
            } finally {
                manager.closeAll()
                LocalServiceHealth.networkChanged()
            }
        }
    }
}
