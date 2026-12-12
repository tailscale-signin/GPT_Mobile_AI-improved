package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProviderContractWireIdentityTest {
    private val arguments = Json.parseToJsonElement("""{"page":2}""").jsonObject
    private val call = ProviderEvent.ToolCall("call", "read", arguments)

    @Test fun captureUsesThePostAdapterSchemaRatherThanTheRunnerProjection() {
        val projected = Json.parseToJsonElement("""{"type":"object","oneOf":[{"required":["page"]}],"description":"Selected operation"}""").jsonObject
        val serialized = Json.parseToJsonElement("""{"type":"object","description":"Selected operation"}""").jsonObject
        val observed = ProviderWireEvidence.capture(call, serialized)
        val identity = requireNotNull(observed.contractWireIdentity())
        assertEquals(JsonPrimitive(ToolContractFingerprint.exact(serialized)), identity["advertised_schema_sha256"])
        assertNotEquals(JsonPrimitive(ToolContractFingerprint.exact(projected)), identity["advertised_schema_sha256"])
        assertEquals(JsonPrimitive(ToolContractFingerprint.exact(arguments)), identity["provider_arguments_sha256"])
    }

    @Test fun syntheticAndTamperedCallsCannotClaimAdvertisedSchemaEvidence() {
        assertNull(call.contractWireIdentity())
        val observed = ProviderWireEvidence.capture(call, Json.parseToJsonElement("""{"type":"object"}""").jsonObject)
        assertNull(observed.copy(originalInvocationFingerprint = "changed").contractWireIdentity())
        assertNull(observed.copy(wireEvidence = observed.wireEvidence!!.copy(exactSchemaHash = "f".repeat(64))).contractWireIdentity())
    }

    @Test fun oldWireEvidenceRetainsOnlyItsActuallyCapturedSemanticIdentity() {
        // Immutable v1 fixture generated before exact post-adapter schema capture existed.
        val wire = Json.decodeFromString<ProviderWireEvidence>(LEGACY_WIRE)
        val original = ProviderToolInvocation("read", arguments)
        val restored = call.copy(originalInvocation = original, originalInvocationFingerprint = original.fingerprint("call"), wireEvidence = wire)
        val identity = requireNotNull(restored.contractWireIdentity())
        assertEquals(JsonPrimitive(ToolContractFingerprint.schema(Json.parseToJsonElement("""{"type":"object"}""").jsonObject)), identity["provider_schema_semantic_sha256"])
        assertNull(identity["advertised_schema_sha256"])
    }

    companion object {
        private const val LEGACY_WIRE = """{"binding":"4c900c44ba9de0ece7c7f7448159df3f302a99ecdb1280bc8ca7c1b370d3c9c6","schemaHash":"a2c799262a3ce3c19ef5cdd983bf3d12b43ab3c426227091b909dcb7054738c0","format":"NATIVE_JSON"}"""
    }
}
