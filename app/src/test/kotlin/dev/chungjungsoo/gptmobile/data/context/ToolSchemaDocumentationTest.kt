package dev.chungjungsoo.gptmobile.data.context

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolSchemaDocumentationTest {
    private val schema = Json.parseToJsonElement(
        """{"type":"object","description":"Long schema guidance","required":["description","action"],"additionalProperties":false,"properties":{"description":{"type":"string","description":"Human supplied issue description","default":"preserve this default","minLength":1},"action":{"type":"string","enum":["read","update"],"description":"Select an action"},"nested":{"type":"array","items":{"type":"object","properties":{"title":{"type":"string","description":"An actual title property"}},"required":["title"]}}},"allOf":[{"if":{"properties":{"action":{"const":"update"}}},"then":{"required":["description"],"description":"Conditional guidance"}}]}"""
    ).jsonObject

    @Test fun removesOnlyAnnotationsWhilePreservingSchemaMeaningAndPropertyNames() {
        val compacted = ToolSchemaDocumentation.compact(schema)
        assertFalse(compacted.containsKey("description"))
        assertEquals(schema["type"], compacted["type"])
        assertEquals(schema["required"], compacted["required"])
        assertEquals(schema["additionalProperties"], compacted["additionalProperties"])
        val properties = compacted.getValue("properties").jsonObject
        assertTrue(properties.containsKey("description"))
        assertEquals(JsonPrimitive("preserve this default"), properties.getValue("description").jsonObject["default"])
        assertEquals(JsonPrimitive(1), properties.getValue("description").jsonObject["minLength"])
        assertEquals(schema.getValue("properties").jsonObject.getValue("action").jsonObject["enum"], properties.getValue("action").jsonObject["enum"])
        assertTrue(properties.getValue("nested").jsonObject.getValue("items").jsonObject.getValue("properties").jsonObject.containsKey("title"))
        val conditional = (compacted.getValue("allOf") as JsonArray).single().jsonObject
        assertEquals((schema.getValue("allOf") as JsonArray).single().jsonObject["if"], conditional["if"])
        assertEquals(JsonArray(listOf(JsonPrimitive("description"))), conditional.getValue("then").jsonObject["required"])
        assertFalse(conditional.getValue("then").jsonObject.containsKey("description"))
    }

    @Test fun compactsAllSupportedWireFormatsWithoutTouchingAuthorityOrExactProtocol() {
        val declaration = JsonObject(mapOf("name" to JsonPrimitive("github_issue"), "description" to JsonPrimitive("Updates require explicit authority."), "parameters" to schema))
        val variants = listOf(
            JsonObject(mapOf("type" to JsonPrimitive("function"), "function" to declaration)),
            JsonObject(mapOf("functionDeclarations" to JsonArray(listOf(declaration)))),
            JsonObject(mapOf("functionDeclarations" to JsonArray(listOf(JsonObject(declaration - "parameters" + ("parametersJsonSchema" to schema)))))),
            declaration,
            JsonObject(declaration - "parameters" + ("input_schema" to schema))
        )
        val exactMessages = Json.parseToJsonElement("""[{"role":"system","content":"Do not mutate without accepted approval."},{"role":"user","content":"Read issue 2836 at sha:abc. Source: receipt-1."},{"role":"assistant","tool_calls":[{"id":"pending-1","type":"function","function":{"name":"github_issue","arguments":"{\"action\":\"read\",\"number\":2836}"}}]},{"role":"tool","tool_call_id":"pending-1","content":"retained exact result"}]""")
        for (tool in variants) {
            val root = JsonObject(mapOf("messages" to exactMessages, "tools" to JsonArray(listOf(tool)), "tool_choice" to JsonPrimitive("auto")))
            val compacted = ToolSchemaDocumentation.wire(root)
            assertEquals(root - "tools", compacted - "tools")
            assertTrue(compacted.toString().contains("Updates require explicit authority."))
            assertFalse(compacted.toString().contains("Long schema guidance"))
            assertTrue(compacted.toString().contains("preserve this default"))
            assertEquals(compacted, ToolSchemaDocumentation.wire(compacted))
        }
    }
}
