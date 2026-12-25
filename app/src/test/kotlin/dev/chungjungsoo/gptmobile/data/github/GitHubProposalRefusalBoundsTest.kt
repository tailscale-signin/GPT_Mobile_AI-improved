package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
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

class GitHubProposalRefusalBoundsTest {
    private fun refusal(args: JsonObject) = requireNotNull(GitHubProposalRefusal.failure(GitHubProposalRefusal.Reason.INVALID_ARGUMENTS, ProviderEvent.ToolCall("rejected", "github_ci", args)).failureDetails)

    @Test fun normalizedReferenceIsStableWithoutPublishingPrivateArguments() {
        val a = buildJsonObject {
            put("action", "rerun")
            put("run_id", 17)
            put("token", "private-credential")
        }
        val b = JsonObject(a.entries.reversed().associate { it.toPair() })
        val first = refusal(a)
        assertEquals(first["normalized_arguments_sha256"], refusal(b)["normalized_arguments_sha256"])
        assertEquals(JsonPrimitive("AVAILABLE"), first["normalized_arguments_state"])
        assertFalse(first.toString().contains("private-credential"))
    }

    @Test fun excessiveDepthWidthOrTextStillProducesABoundedPartialDecision() {
        var deep: JsonElement = JsonPrimitive("private-leaf")
        repeat(5000) { deep = JsonObject(mapOf("nested" to deep)) }
        val cases = listOf(
            deep as JsonObject to "DEPTH_LIMIT_EXCEEDED",
            JsonObject((1..257).associate { "key$it" to JsonPrimitive(it) }) to "FIELD_LIMIT_EXCEEDED",
            buildJsonObject { put("items", JsonArray((1..257).map(::JsonPrimitive))) } to "ARRAY_LIMIT_EXCEEDED",
            buildJsonObject { put("secret", "x".repeat(20_000)) } to "CHARACTER_LIMIT_EXCEEDED"
        )
        for ((arguments, reason) in cases) {
            val details = refusal(arguments)
            assertEquals(JsonPrimitive(reason), details["normalized_arguments_state"])
            assertFalse(details.containsKey("normalized_arguments_sha256"))
            assertEquals(JsonPrimitive(false), details["dispatched"])
            assertEquals(JsonPrimitive("PUBLISH_RETAINED_EVIDENCE"), details["next_action"])
            assertTrue(details.toString().length < 1500)
        }
    }
}
