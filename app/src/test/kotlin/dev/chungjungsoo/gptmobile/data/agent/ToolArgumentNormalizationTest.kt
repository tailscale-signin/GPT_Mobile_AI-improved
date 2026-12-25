package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test

class ToolArgumentNormalizationTest {
    @Test fun onlyUnambiguousCompleteMcpArgumentsAreCorrected() {
        val schema = kotlinx.serialization.json.Json.parseToJsonElement("""{"type":"object","required":["page","enabled"],"properties":{"page":{"type":"integer","minimum":1},"enabled":{"type":"boolean"},"name":{"type":"string"},"selector":{"type":["string","integer"]}}}""") as JsonObject
        val definition = AgentToolDefinition("read", "Read", schema, normalizeMcpScalars = true)
        val args = kotlinx.serialization.json.Json.parseToJsonElement("""{"page":"2","enabled":"false","name":"007","selector":"3"}""") as JsonObject
        val canonical = ToolArgumentNormalization.declaredScalars(args, definition)
        org.junit.Assert.assertEquals(kotlinx.serialization.json.JsonPrimitive(2), canonical["page"])
        org.junit.Assert.assertEquals(kotlinx.serialization.json.JsonPrimitive(false), canonical["enabled"])
        org.junit.Assert.assertEquals(args["name"], canonical["name"])
        org.junit.Assert.assertEquals(args["selector"], canonical["selector"])
        for (bad in listOf("00", "-1", "1.0", "two")) {
            val invalid = JsonObject(args + ("page" to kotlinx.serialization.json.JsonPrimitive(bad)))
            org.junit.Assert.assertEquals(invalid, ToolArgumentNormalization.declaredScalars(invalid, definition))
        }
        org.junit.Assert.assertEquals(args, ToolArgumentNormalization.declaredScalars(args, definition.copy(normalizeMcpScalars = false)))
    }

    @Test fun rejectedRevisionRemainsFailedAfterRepositoryBinding() {
        val arguments = buildJsonObject {
            put("owner", "selected")
            put("repo", "repository")
            put("commit_sha", "c".repeat(40))
            put("evidence_id", "retained-source")
        }
        val rejected = AgentToolResult("read", ToolResultContent.Text("Revision choice required"), true, errorCode = "EVIDENCE_REVISION_MISMATCH", dispatched = false)
        val observed = ToolArgumentNormalization.retain(rejected, arguments, ToolArgumentNormalization.Kind.REPOSITORY_BINDING)
        assertEquals(rejected.errorCode, observed.errorCode)
        assertEquals(rejected.content, observed.content)
        assertFalse(observed.dispatched)
        assertFalse(observed.executionReceipt.orEmpty().containsKey("corrected_arguments"))
        assertEquals(arguments, observed.executionReceipt?.get("canonical_arguments"))
        val normalization = requireNotNull(observed.executionReceipt?.get("argument_normalization")).jsonObject
        assertEquals(JsonPrimitive(rejected.callId), normalization["call_id"])
        assertEquals(JsonPrimitive(false), normalization["semantic_repair"])
        assertEquals(JsonPrimitive("FAILED"), normalization["outcome"])
    }

    @Test fun canonicalTypesAndNormalizationIdentityStayBoundToEachResult() {
        val canonical = Json.parseToJsonElement("""{"names":["github_ci"],"page":"1","per_page":100,"flag":false,"optional":null}""").jsonObject
        for (id in listOf("first-call", "second-call")) {
            val result = AgentToolResult(id, ToolResultContent.Text("local precheck"), true, dispatched = false)
            val retained = ToolArgumentNormalization.retain(result, canonical, ToolArgumentNormalization.Kind.SCHEMA_CANONICALIZATION)
            val receipt = requireNotNull(retained.executionReceipt)
            assertEquals(canonical, receipt["canonical_arguments"])
            val metadata = requireNotNull(receipt["argument_normalization"]).jsonObject
            assertEquals(JsonPrimitive(id), metadata["call_id"])
            assertEquals(JsonPrimitive(false), metadata["dispatched"])
            assertEquals(JsonPrimitive("FAILED"), metadata["outcome"])
            assertFalse(receipt.containsKey("corrected_arguments"))
        }
    }

    @Test fun outerBindingCannotReplaceTheInnerExecutorsCorrectedOrCanonicalArguments() {
        for (key in listOf("corrected_arguments", "canonical_arguments")) {
            val inner = AgentToolResult(
                "read",
                ToolResultContent.Text("Retained inner outcome"),
                false,
                executionReceipt = buildJsonObject {
                    put(key, buildJsonObject { put("commit_sha", "a".repeat(40)) })
                }
            )
            assertSame(inner, ToolArgumentNormalization.retain(inner, buildJsonObject { put("commit_sha", "c".repeat(40)) }, ToolArgumentNormalization.Kind.SCHEMA_CANONICALIZATION))
        }
    }
}
