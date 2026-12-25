package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.privacy.inPrivateConversation
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubCiExcerptProjectionTest {
    private val text = "##[error]dependency integrity check failed\nProcess exited with code 1"
    private val head = "a".repeat(40)
    private val source = "b".repeat(64)

    private fun receipt(tool: String = "github_ci", offset: Int = 5000) = buildJsonObject {
        put("receipt_id", "log")
        put("tool", tool)
        put("trusted", true)
        put("success", true)
        put("source_head_sha", head)
        put("arguments", buildJsonObject { put("action", "logs") })
        put(
            "result",
            buildJsonObject {
                put("schema", "github.operation.v1")
                put(
                    "data",
                    buildJsonObject {
                        put("head_sha", head)
                        put("run_attempt", 2)
                        put("job_id", 29)
                        put("source_sha256", source)
                        put("sanitizer_policy", "CI_CREDENTIAL_MASK_V1")
                        put("redaction_complete", true)
                        put(
                            "diagnostic_excerpts",
                            JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("line", 101)
                                        put("text", text)
                                        put("source_start_character", offset)
                                        put("source_end_character", 5000 + text.length)
                                    }
                                )
                            )
                        )
                    }
                )
            }
        )
    }

    @Test fun nativeSanitizedFailureMarkersKeepTheirOriginalCoordinatesAndReservedBundle() {
        val excerpts = GitHubEvidenceExcerpts.collect(receipt())
        val (pointer, excerpt) = excerpts.entries.single()
        assertTrue(pointer.endsWith("#L101-L102"))
        assertEquals(JsonPrimitive(text), excerpt["value"])
        assertEquals(JsonPrimitive("log"), excerpt["kind"])
        assertEquals(JsonPrimitive(5000L), excerpt["source_start_character"])
        assertEquals(JsonPrimitive(5000L + text.length), excerpt["source_end_character"])
        assertEquals(JsonPrimitive(source), excerpt["source_sha256"])
        val row = JsonObject(receipt() - "result" + mapOf("facts" to JsonObject(emptyMap()), "excerpts" to JsonObject(excerpts)))
        val reserved = GitHubVerificationCatalog.reserve(JsonArray(listOf(row)), listOf("Diagnose CI log failure"))
        assertTrue(reserved.entries.toString().contains("dependency integrity check failed"))
        assertTrue(reserved.entries.toString().contains(source))
        assertTrue(reserved.entries.toString().contains("source_start_character"))
    }

    @Test fun untrustedPolicyMarkersAndInvalidCoordinatesCannotBypassTheGenericBoundary() {
        for (row in listOf(receipt(tool = "github_read"), receipt(offset = 5001))) {
            val excerpt = GitHubEvidenceExcerpts.collect(row).values.single()
            assertFalse(excerpt.containsKey("sanitizer_policy"))
            assertFalse(excerpt.containsKey("source_start_character"))
        }
    }

    @Test fun reviewersReadCredentialShapedSourceExactlyUnlessTheChatIsPrivate() {
        val source = "val login = Login(password = \"fixture-value\")"
        val receipt = JsonObject(
            receipt(tool = "github_read") + (
                "result" to buildJsonObject {
                    put("commit_sha", head)
                    put("path", "Login.kt")
                    put("content", source)
                }
                )
        )
        fun excerpt() = GitHubEvidenceExcerpts.collect(receipt).values.single()["value"]
        assertEquals(JsonPrimitive(source), excerpt())
        assertFalse(inPrivateConversation { excerpt() }.toString().contains("fixture-value"))
    }
}
