package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompiledToolContractUnicodeTest {
    private val supplementary = "\uD83D\uDE00"

    @Test fun totalStringBoundsUseUnicodeCodePointsLikeTheSharedDialect() {
        val schema = buildJsonObject { put("type", "string") }
        assertTrue(ToolContractValidation.errors(JsonPrimitive(supplementary.repeat(100_000)), schema).isEmpty())
        assertFalse(ToolContractValidation.errors(JsonPrimitive(supplementary.repeat(100_001)), schema).isEmpty())
    }

    @Test fun schemaAndArgumentPropertyNamesHaveTheSameCodePointBound() {
        val key = supplementary.repeat(128)
        val schema = buildJsonObject {
            put("properties", JsonObject(mapOf(key to buildJsonObject { put("type", "string") })))
            put("additionalProperties", false)
        }
        assertTrue(ToolContractValidation.errors(JsonObject(mapOf(key to JsonPrimitive("valid"))), schema).isEmpty())
        assertFalse(ToolContractValidation.errors(JsonObject(mapOf(key + supplementary to JsonPrimitive("invalid"))), JsonObject(emptyMap())).isEmpty())
        val oversizedSchema = JsonObject(mapOf("properties" to JsonObject(mapOf(key + supplementary to JsonObject(emptyMap())))))
        assertTrue(runCatching { CompiledToolContracts.compile(oversizedSchema) }.isFailure)
    }

    @Test fun boundedPatternsUseCodePointsForPatternLengthAndExecutionWork() {
        val literal = supplementary.repeat(250)
        val schema = buildJsonObject {
            put("type", "string")
            put("pattern", "^$literal$")
        }
        assertTrue(ToolContractValidation.errors(JsonPrimitive(literal), schema).isEmpty())
        val tooLong = buildJsonObject { put("pattern", supplementary.repeat(257)) }
        assertTrue(runCatching { CompiledToolContracts.compile(tooLong) }.isFailure)
    }
}
