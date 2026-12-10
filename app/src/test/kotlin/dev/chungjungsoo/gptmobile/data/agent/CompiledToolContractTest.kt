package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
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

    @Test fun overweightOwnedPlanRemainsUsableWithoutPinningTheCache() {
        val value = JsonPrimitive("界".repeat(100_000))
        val schema = JsonObject(mapOf("enum" to JsonArray(List(24) { value })))
        val first = CompiledToolContracts.compile(schema)
        assertNotSame(first, CompiledToolContracts.compile(schema))
        assertTrue(ToolContractValidation.errors(value, schema).isEmpty())
        assertFalse(ToolContractValidation.errors(JsonPrimitive("different"), schema).isEmpty())
    }

    @Test fun weightedCacheEvictsOldPlansBeforeTheEntryCountLimit() {
        val small = JsonObject(mapOf("type" to JsonPrimitive("string")))
        val original = CompiledToolContracts.compile(small)
        val body = "界".repeat(100_000)
        val schemas = List(24) { index ->
            JsonObject(mapOf("const" to JsonPrimitive(body + index)))
        }
        schemas.forEach { schema ->
            val plan = CompiledToolContracts.compile(schema)
            assertSame(plan, CompiledToolContracts.compile(schema))
        }
        assertNotSame(original, CompiledToolContracts.compile(small))
        assertEquals(24, schemas.size)
    }

    @Test fun permissiveSchemasStillBoundTotalInputAndCompositionWork() {
        val value = JsonObject(mapOf("items" to JsonArray(List(2001) { JsonPrimitive(it) })))
        assertFalse(ToolContractValidation.errors(value, JsonObject(emptyMap())).isEmpty())
    }

    @Test fun structuralComparisonPreservesCanonicalIdentityAcrossJsonKinds() {
        val values = listOf("1", "1.0", "1e0", "-0", "0.0", "true", "null", "\"1\"", "\"true\"", "\"null\"", "[]", "{}", "[1,2]", "[1.0,2e0]", "[2,1]", "{\"x\":1,\"y\":[true,null]}", "{\"y\":[true,null],\"x\":1.0}", "{\"x\":null}", "{\"z\":null}").map(Json::parseToJsonElement)
        for (left in values) {
            for (right in values) {
                assertEquals(toolJsonIdentity(left) == toolJsonIdentity(right), toolJsonEquivalent(left, right))
            }
        }
    }

    @Test fun enumAndConstantValidateEquivalentNestedNumbersAndBoundOversizedDiagnostics() {
        val expected = Json.parseToJsonElement("""{"x":1,"y":[2.0,true]}""")
        val equivalent = Json.parseToJsonElement("""{"y":[2e0,true],"x":1.0}""")
        val schema = JsonObject(mapOf("enum" to JsonArray(listOf(expected)), "const" to expected))
        assertTrue(ToolContractValidation.errors(equivalent, schema).isEmpty())
        val large = JsonPrimitive("界".repeat(100_000))
        val largeSchema = JsonObject(mapOf("enum" to JsonArray(listOf(large))))
        assertTrue(ToolContractValidation.errors(large, largeSchema).isEmpty())
        val errors = ToolContractValidation.errors(JsonPrimitive("different"), largeSchema)
        assertEquals(1, errors.size)
        assertTrue(errors.single().contains("[large value omitted]"))
        assertTrue(errors.single().length < 550)
    }

    @Test fun uniqueItemDigestsPreserveLegacyCanonicalEquality() {
        val values = listOf(
            "1", "1.0", "1e0", "-0", "0.0", "true", "null", "\"1\"", "[]", "{}",
            "[1,2]", "[1.0,2e0]", "[2,1]", "{\"x\":1,\"y\":[true,null]}",
            "{\"y\":[true,null],\"x\":1.0}"
        ).map(Json::parseToJsonElement) + listOf(
            JsonPrimitive("FB"),
            JsonPrimitive("Ea"),
            JsonPrimitive("\uD800"),
            JsonPrimitive("\uDC00"),
            JsonPrimitive("?"),
            JsonPrimitive("🚀")
        )
        for (left in values) {
            for (right in values) {
                val pair = JsonArray(listOf(left, right))
                assertEquals(toolJsonIdentity(left) == toolJsonIdentity(right), toolJsonHasDuplicates(pair))
            }
        }
    }

    @Test fun uniqueItemsRejectsEquivalentNestedValuesWithoutSerializingLargeItems() {
        val schema = JsonObject(mapOf("type" to JsonPrimitive("array"), "uniqueItems" to JsonPrimitive(true)))
        val large = "界🚀".repeat(49_999)
        val first = JsonObject(mapOf("body" to JsonPrimitive(large), "number" to JsonPrimitive(1)))
        val duplicate = JsonObject(mapOf("number" to Json.parseToJsonElement("1.0"), "body" to JsonPrimitive(large)))
        val distinct = JsonObject(mapOf("body" to JsonPrimitive(large + "x"), "number" to JsonPrimitive(1)))
        assertTrue(ToolContractValidation.errors(JsonArray(listOf(first, distinct)), schema).isEmpty())
        assertEquals(listOf("$: duplicate items"), ToolContractValidation.errors(JsonArray(listOf(first, distinct, duplicate)), schema))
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
