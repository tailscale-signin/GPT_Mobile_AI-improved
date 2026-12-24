package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ToolContractFingerprintTest {
    @Test fun descriptionsOrderAndExamplesDoNotChangeInvocationIdentity() {
        val first = Json.parseToJsonElement("""{"type":"object","description":"head old","properties":{"branch":{"type":"string","description":"old"},"description":{"type":"string"}},"required":["branch","description"]}""").jsonObject
        val second = Json.parseToJsonElement("""{"required":["description","branch"],"properties":{"description":{"type":"string","examples":["hello"]},"branch":{"description":"head new","type":"string"}},"description":"new live context","type":"object"}""").jsonObject
        assertEquals(ToolContractFingerprint.schema(first), ToolContractFingerprint.schema(second))
    }

    /** A definition keeps its digest, and a copy with another schema never inherits it. */
    @Test fun aCopiedDefinitionComputesItsOwnContractDigest() {
        val first = Json.parseToJsonElement("""{"type":"object","properties":{"branch":{"type":"string"}}}""").jsonObject
        val second = Json.parseToJsonElement("""{"type":"object","properties":{"branch":{"type":"number"}}}""").jsonObject
        val original = AgentToolDefinition("github_read", "Read", first)
        assertEquals(ToolContractFingerprint.schema(first), ToolContractFingerprint.definition(original))
        val changed = original.copy(inputSchema = second)
        assertEquals(ToolContractFingerprint.schema(second), ToolContractFingerprint.definition(changed))
        val projected = original.copy(inputSchema = second, schemaProjection = AgentToolSchemaProjection(contract = first, wire = second))
        assertEquals(ToolContractFingerprint.schema(first), ToolContractFingerprint.definition(projected))
        assertEquals(ToolContractFingerprint.schema(first), ToolContractFingerprint.definition(original))
    }

    @Test fun changedValidatorCannotReuseAPreviousVersionedRejection() {
        assertEquals(true, ToolArgumentValidator.compatibleSource(JsonObject(emptyMap())))
        assertEquals(false, ToolArgumentValidator.compatibleSource(buildJsonObject { put("argument_validator_source", "f".repeat(64)) }))
        assertEquals(true, ToolArgumentValidator.compatibleSource(buildJsonObject { put("argument_validator_source", dev.chungjungsoo.gptmobile.data.audit.AppAuditSourceInventory.VALIDATOR_SOURCE_DIGEST) }))
    }

    @Test fun validatorOwnsTheSchemaThatProducedTheRejection() {
        val loose = Json.parseToJsonElement("""{"type":"object"}""").jsonObject
        val strict = Json.parseToJsonElement("""{"type":"object","required":["page"]}""").jsonObject
        val presented = AgentToolDefinition("read", "", loose)
        val executor = presented.copy(inputSchema = strict)
        val (failed, errors) = ToolArgumentValidator.admission(JsonObject(emptyMap()), presented, executor)
        assertEquals(strict, failed.inputSchema)
        assertEquals(ToolArgumentValidator.errors(JsonObject(emptyMap()), strict), errors)
        assertNotEquals(emptyList<String>(), errors)
        assertEquals(executor, ToolArgumentValidator.admission(JsonObject(emptyMap()), executor, presented).first)
        assertEquals(emptyList<String>(), ToolArgumentValidator.admission(buildJsonObject { put("page", 1) }, presented, executor).second)
    }

    @Test fun realPropertyAndPermissionConstraintChangesRemainSignificant() {
        val first = Json.parseToJsonElement("""{"type":"object","properties":{"description":{"type":"string"},"action":{"enum":["read"]}}}""").jsonObject
        val changedProperty = Json.parseToJsonElement("""{"type":"object","properties":{"description":{"type":"number"},"action":{"enum":["read"]}}}""").jsonObject
        val changedAction = Json.parseToJsonElement("""{"type":"object","properties":{"description":{"type":"string"},"action":{"enum":["read","write"]}}}""").jsonObject
        assertNotEquals(ToolContractFingerprint.schema(first), ToolContractFingerprint.schema(changedProperty))
        assertNotEquals(ToolContractFingerprint.schema(first), ToolContractFingerprint.schema(changedAction))
    }

    @Test fun recoveryMetadataPreservesBaseIdentityButCannotHideAChangedApiContract() {
        val schema = Json.parseToJsonElement("""{"type":"object","properties":{"action":{"enum":["read"]}},"required":["action"]}""").jsonObject
        val original = object : AgentTool {
            override val definition = AgentToolDefinition("github_read", "Read", schema)
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = error("Fingerprinting never executes a tool")
        }
        val recovery = ResponseRecoveryContext(emptyList(), emptyList(), emptyList(), rootWorkId = "saved-work")
        val wrapped = recovery.reuseCompletedTool(original, original.definition.name, "connection").definition
        assertEquals(ToolContractFingerprint.definition(original.definition), ToolContractFingerprint.definition(wrapped))
        assertNotEquals(ToolContractFingerprint.schema(schema), ToolContractFingerprint.schema(wrapped.inputSchema))
        val changed = wrapped.copy(inputSchema = JsonObject(wrapped.inputSchema + ("required" to Json.parseToJsonElement("""["action","new_required_field"]"""))))
        assertNotEquals(ToolContractFingerprint.definition(wrapped), ToolContractFingerprint.definition(changed))
        val realApiProperty = original.definition.copy(inputSchema = JsonObject(schema + ("properties" to buildJsonObject { put("_recovery_effect_id", buildJsonObject { put("type", "integer") }) })))
        assertNotEquals(ToolContractFingerprint.definition(original.definition), ToolContractFingerprint.definition(realApiProperty))
    }
}
