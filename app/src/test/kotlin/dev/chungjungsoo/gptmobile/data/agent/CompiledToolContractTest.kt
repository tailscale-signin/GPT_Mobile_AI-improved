package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CompiledToolContractTest {
    @Test fun elicitationEnumDisplayNamesDoNotChangeAllowedValues() {
        val schema = Json.parseToJsonElement("""{"type":"string","enum":["one"],"enumNames":["First choice"]}""") as JsonObject
        assertTrue(ToolContractValidation.errors(JsonPrimitive("one"), schema).isEmpty())
        assertFalse(ToolContractValidation.errors(JsonPrimitive("First choice"), schema).isEmpty())
        assertFalse(ToolContractValidation.errors(JsonPrimitive("other"), schema).isEmpty())
    }

    @Test fun sharedGatewayDialectFixturesHaveIdenticalAdmissionAndExecutionOutcomes() {
        val text = requireNotNull(javaClass.classLoader?.getResourceAsStream("tool-schema-v1.json")).bufferedReader().use { it.readText() }
        for (raw in Json.parseToJsonElement(text) as JsonArray) {
            val row = raw as JsonObject
            val schema = row.getValue("schema") as JsonObject
            val accepted = (row.getValue("accepted") as JsonPrimitive).booleanOrNull == true
            val result = ToolContractValidation.errors(row.getValue("arguments"), schema)
            assertEquals(row.getValue("name").toString() + ": " + result, accepted, result.isEmpty())
        }
    }

    @Test fun immutableSchemaIdentityReusesItsCompiledPlanAndPattern() {
        val schema = Json.parseToJsonElement("""{"properties":{"sha":{"type":"string","pattern":"^[a-f0-9]{40}$"}}}""")
        val first = CompiledToolContracts.compile(schema)
        assertSame(first, CompiledToolContracts.compile(schema))
        assertSame(first.patterns.values.first(), CompiledToolContracts.compile(schema).patterns.values.first())
    }

    @Test fun permissiveSchemasStillBoundTotalInputAndCompositionWork() {
        val value = JsonObject(mapOf("items" to JsonArray(List(2001) { JsonPrimitive(it) })))
        assertFalse(ToolContractValidation.errors(value, JsonObject(emptyMap())).isEmpty())
    }

    @Test fun admittedPlanOwnsMutableCallerBackedEnumAndConstantContainers() {
        val choices = mutableListOf<kotlinx.serialization.json.JsonElement>(JsonPrimitive("allowed"))
        val fields = linkedMapOf<String, kotlinx.serialization.json.JsonElement>("id" to JsonObject(mapOf("enum" to JsonArray(choices))))
        val schema = JsonObject(mapOf("properties" to JsonObject(fields)))
        val plan = CompiledToolContracts.compile(schema)
        choices.clear()
        fields.clear()
        val properties = plan.schema.getValue("properties") as JsonObject
        assertEquals(JsonArray(listOf(JsonPrimitive("allowed"))), (properties.getValue("id") as JsonObject)["enum"])
        assertSame(plan, CompiledToolContracts.compile(schema))
    }
}
