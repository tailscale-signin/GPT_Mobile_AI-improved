package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryArgumentsHostTest {
    private val reader = AgentToolDefinition(
        "read_recovery_context",
        "Read retained evidence",
        buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { put("offset", buildJsonObject { put("type", "integer") }) })
        }
    )
    private fun request(names: JsonElement, action: String = "names") = buildJsonObject {
        put("action", action)
        put("names", names)
    }

    @Test fun capturedStringArrayHasAValidLocalDiscoveryRecipe() {
        val catalog = ProgressiveToolCatalog(listOf(reader))
        val names = JsonArray(listOf(JsonPrimitive(reader.name)))
        val expected = buildJsonObject {
            put("names", names)
            put("catalog_only", true)
        }
        for (input in listOf(request(JsonPrimitive(names.toString())), request(names))) {
            assertEquals(expected, catalog.canonicalArguments(input))
            assertTrue(ToolArgumentValidator.errors(expected, catalog.definition.inputSchema).isEmpty())
        }
        assertTrue(ToolArgumentValidator.errors(request(JsonPrimitive(names.toString())), catalog.definition.inputSchema).isNotEmpty())
    }

    @Test fun completeLocalNonActionInventoryCanBeSelectedWithoutLosingAnyNames() {
        val second = reader.copy(name = "retained_reader")
        val catalog = ProgressiveToolCatalog(listOf(reader, second))
        val names = JsonArray(listOf(JsonPrimitive(reader.name), JsonPrimitive(second.name)))
        val input = request(JsonPrimitive(names.toString()))
        val normalized = catalog.canonicalArguments(input)
        assertEquals(names, normalized["names"])
        assertEquals(JsonPrimitive(true), normalized["catalog_only"])
        assertFalse("action" in normalized)
        assertTrue(ToolArgumentValidator.errors(normalized, catalog.definition.inputSchema).isEmpty())
    }

    @Test fun malformedUnknownHiddenAndExplicitAcquisitionRemainUnchanged() {
        val catalog = ProgressiveToolCatalog(listOf(reader, reader.copy(name = "hidden", modelVisible = false)))
        val bad = listOf("[\"unknown\"]", "[\"hidden\"]", "[\"read_recovery_context\",\"unknown\"]", "[\"read_recovery_context\",\"read_recovery_context\"]", "[[\"read_recovery_context\"]]", "[1]", "[]", "[\"read_recovery_context\"", JsonArray(List(13) { JsonPrimitive("reader_$it") }).toString())
        for (name in bad) {
            val input = request(JsonPrimitive(name))
            assertEquals(input, catalog.canonicalArguments(input))
        }
        val valid = request(JsonPrimitive("[\"read_recovery_context\"]"))
        for ((k, v) in listOf("catalog_only" to JsonPrimitive(false), "query" to JsonPrimitive(12), "inventory_cursor" to JsonPrimitive(1), "repository_hint" to JsonObject(emptyMap()), "unrecognized" to JsonPrimitive(true), "action" to JsonPrimitive("status"))) {
            val input = JsonObject(valid + (k to v))
            assertEquals(input, catalog.canonicalArguments(input))
        }
    }

    @Test fun declaredAndComposedActionContractsAreNeverReinterpreted() {
        val action = buildJsonObject {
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
        val schemas = listOf(action) + listOf("allOf", "anyOf", "oneOf", "if", "then", "else", "\$ref").map { JsonObject(reader.inputSchema + (it to JsonArray(listOf(action)))) }
        for (schema in schemas) {
            val catalog = ProgressiveToolCatalog(listOf(reader.copy(inputSchema = schema)))
            for (names in listOf(JsonPrimitive("[\"read_recovery_context\"]"), JsonArray(listOf(JsonPrimitive(reader.name))))) {
                val input = request(names)
                assertEquals(input, catalog.canonicalArguments(input))
            }
        }
    }
}
