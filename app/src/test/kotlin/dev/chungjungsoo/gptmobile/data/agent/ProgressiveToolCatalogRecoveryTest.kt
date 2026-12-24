package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.test.runTest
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

class ProgressiveToolCatalogRecoveryTest {
    private val recovery = AgentToolDefinition(
        "read_recovery_context",
        "Read retained authorized evidence",
        buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { put("offset", buildJsonObject { put("type", "integer") }) })
        }
    )
    private val names = JsonArray(listOf(JsonPrimitive(recovery.name)))
    private val encodedSelector = buildJsonObject {
        put("action", "names")
        put("names", names.toString())
    }

    @Test fun capturedEncodedRecoveryNameSelectsItsLocalContractWithoutOpeningConnections() = runTest {
        var acquisitions = 0
        val catalog = ProgressiveToolCatalog(listOf(recovery), "continue", acquireCold = { _, _ ->
            acquisitions++
            error("Local discovery cannot acquire a connection")
        })
        val expected = buildJsonObject {
            put("names", names)
            put("catalog_only", true)
        }
        assertTrue(ToolArgumentValidator.errors(encodedSelector, catalog.definition.inputSchema).isNotEmpty())
        for (request in listOf(encodedSelector, JsonObject(encodedSelector + ("names" to names)))) {
            assertEquals(expected, catalog.canonicalArguments(request))
            assertTrue(ToolArgumentValidator.errors(expected, catalog.definition.inputSchema).isEmpty())
            val result = catalog.execute("local-recovery", request)
            assertFalse(result.isError)
            assertFalse(result.dispatched)
            assertEquals(JsonArray(emptyList()), (result.content as ToolResultContent.Json).value.jsonObject["unknown_names"])
            assertTrue(catalog.selected(listOf(recovery)).any { it.name == recovery.name })
        }
        assertFalse(catalog.selected(emptyList()).any { it.name == recovery.name })
        assertEquals(0, acquisitions)
    }

    /** A model asked to "inspect" a tool. That is what this lookup does, so it must not fail the call. */
    @Test fun aVerbForTheLookupItselfIsNotAnUnknownOperation() = runTest {
        val ci = recovery.copy(
            name = "github_ci",
            inputSchema = kotlinx.serialization.json.Json.parseToJsonElement("""{"type":"object","properties":{"action":{"type":"string","enum":["jobs","logs","describe"]}},"required":["action"]}""").jsonObject
        )
        val catalog = ProgressiveToolCatalog(listOf(ci), "continue")
        fun request(action: String, vararg names: String = arrayOf("github_ci")) = buildJsonObject {
            put("names", JsonArray(names.map(::JsonPrimitive)))
            put("action", action)
        }
        val lookup = buildJsonObject { put("names", JsonArray(listOf(JsonPrimitive("github_ci")))) }
        assertEquals(lookup, catalog.canonicalArguments(request("inspect")))
        assertFalse(catalog.execute("inspect", request("inspect")).isError)
        // A declared operation keeps its meaning, and any other unknown name is still refused.
        for (action in listOf("describe", "logs", "download")) assertEquals(request(action), catalog.canonicalArguments(request(action)))
        assertTrue(catalog.execute("unknown", request("download")).isError)
        assertEquals(request("inspect", "missing"), catalog.canonicalArguments(request("inspect", "missing")))
    }

    @Test fun recoverySelectorDoesNotRepairUnknownHiddenMixedOrMalformedNames() = runTest {
        var acquisitions = 0
        val hidden = recovery.copy(name = "hidden_recovery", modelVisible = false)
        val catalog = ProgressiveToolCatalog(listOf(recovery, hidden), "continue", acquireCold = { _, _ ->
            acquisitions++
            emptyList()
        })
        val invalidNames = listOf(
            "[\"unknown_recovery\"]",
            "[\"hidden_recovery\"]",
            "[\"read_recovery_context\",\"unknown_recovery\"]",
            "[\"read_recovery_context\",\"read_recovery_context\"]",
            "[[\"read_recovery_context\"]]",
            "[1]",
            "[]",
            "[\"read_recovery_context\"",
            JsonArray(List(13) { JsonPrimitive("reader_$it") }).toString()
        )
        for (raw in invalidNames) {
            val request = JsonObject(encodedSelector + ("names" to JsonPrimitive(raw)))
            assertEquals(request, catalog.canonicalArguments(request))
            val result = catalog.execute("invalid-recovery", request)
            assertTrue(result.isError)
            assertFalse(result.dispatched)
        }
        for ((field, value) in listOf(
            "catalog_only" to JsonPrimitive(false),
            "query" to JsonPrimitive(12),
            "inventory_cursor" to JsonPrimitive(1),
            "repository_hint" to JsonObject(emptyMap()),
            "unrecognized" to JsonPrimitive(true),
            "action" to JsonPrimitive("status")
        )) {
            val request = JsonObject(encodedSelector + (field to value))
            assertEquals(request, catalog.canonicalArguments(request))
            val result = catalog.execute("invalid-selector", request)
            assertTrue(result.isError)
            assertFalse(result.dispatched)
        }
        assertEquals(0, acquisitions)
    }

    @Test fun namesSelectorNeverReinterpretsDeclaredOrComposedBackendActions() {
        val actionSchema = buildJsonObject {
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    put(
                        "action",
                        buildJsonObject {
                            put("type", "string")
                            put("enum", JsonArray(listOf(JsonPrimitive("names"))))
                        }
                    )
                }
            )
        }
        val schemas = listOf(actionSchema) + listOf("allOf", "anyOf", "oneOf", "if", "then", "else", "\$ref").map { key ->
            JsonObject(recovery.inputSchema + (key to JsonArray(listOf(actionSchema))))
        }
        for (schema in schemas) {
            val catalog = ProgressiveToolCatalog(listOf(recovery.copy(inputSchema = schema)), "continue")
            for (request in listOf(encodedSelector, JsonObject(encodedSelector + ("names" to names)))) {
                assertEquals(request, catalog.canonicalArguments(request))
            }
        }
    }
}
