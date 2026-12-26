package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.privacy.PrivateConversationRule
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Privacy Mode is the only place where a credential is hidden from the model. */
class ModelCredentialProjectionTest {
    @get:Rule val privateConversation = PrivateConversationRule()

    @Test
    fun nestedReceiptAndHeaderRowsAreFilteredWithoutChangingAuthority() {
        val source = Json.parseToJsonElement(
            """{"execution":{"receipt":{"access_token":"sensitive","dispatched":true}},"data":[{"name":"Authorization","value":"private-value"},{"key":"set-Cookie","values":["session-id"]}],"assist":{"count":2}}"""
        ) as JsonObject
        val result = ModelCredentialProjection.document(source).toString()
        for (secret in listOf("sensitive", "private-value", "session-id")) {
            assertFalse(result.contains(secret))
            assertTrue(source.toString().contains(secret))
        }
        assertTrue(result.contains(""""dispatched":true"""))
        assertTrue(result.contains(""""count":2"""))
    }

    @Test
    fun serializedToolOutputAndDiscardedDuplicateDoNotLeak() {
        val text = """{"data":{"password":"first","password":"second"},"source":"useful"}"""
        val model = ModelCredentialProjection.project(JsonArray(listOf(JsonPrimitive(text)))).toString()
        assertFalse(model.contains("first"))
        assertFalse(model.contains("second"))
        assertTrue(model.contains("useful"))
    }

    @Test
    fun cleanSourceEvidenceAndPaginationAreUnmodified() {
        val value = buildJsonObject {
            put("token_count", 219)
            put("page_token", "next-page")
            put("next_cursor", "alpha")
            put("content", "fun issue() = 42")
            put("requires_reconciliation", true)
        }
        assertSame(value, ModelCredentialProjection.project(value))
        val text = """  {"answer": 42}  """
        assertEquals(text, ModelCredentialProjection.text(text))
    }

    @Test
    fun preMaskedCheckoutLogKeepsItsDeliveryDigestButMixedOrRealCredentialsAreWithheld() {
        val prefix = "2026-12-01T05:29:11.8834942Z   token: "
        fun page(line: String) = AgentToolResult(
            "ci",
            ToolResultContent.Json(
                buildJsonObject {
                    put("schema", "github.operation.v1")
                    put("operation", "github_ci")
                    put("fragments", JsonArray(listOf(buildJsonObject { put("text", line) })))
                }
            ),
            false
        )
        val masked = page(prefix + "***")
        assertEquals(ToolResultDeliveryProof.digest(masked.content), ToolResultDeliveryProof.capture(listOf(masked))["ci"])
        for (line in listOf(prefix + "fixture", prefix + "***fixture", prefix + "***\npassword: fixture", "fixture " + prefix + "***")) {
            val source = page(line)
            assertFalse(ModelCredentialProjection.text(line).contains("fixture"))
            assertTrue(ToolResultDeliveryProof.capture(listOf(source)).isEmpty())
        }
    }

    @Test
    fun multilineCheckoutProofRequiresEveryCredentialAssignmentToBeAlreadyMasked() {
        val timestamp = "2026-12-21T05:29:11.1000000Z "
        val trace = listOf(
            timestamp + "  GITHUB_TOKEN: ***",
            timestamp + "[command]/usr/bin/git config --local http.https://github.com/.extraheader AUTHORIZATION: basic ***",
            timestamp + "e: Example.kt:27: unresolved reference"
        ).joinToString("\r\n")
        assertEquals(trace, ModelCredentialProjection.text(trace))
        val result = AgentToolResult("trace", ToolResultContent.Text(trace), false)
        assertEquals(ToolResultDeliveryProof.digest(result.content), ToolResultDeliveryProof.capture(listOf(result))["trace"])
        for (unsafe in listOf(trace + "\npassword: secret", trace + "\npassword:\nsecret", trace.replaceFirst("***", "***secret"), trace.replace("basic ***", "basic secret"))) {
            assertFalse(ModelCredentialProjection.text(unsafe).contains("secret"))
            assertTrue(ToolResultDeliveryProof.capture(listOf(result.copy(content = ToolResultContent.Text(unsafe)))).isEmpty())
        }
    }

    @Test
    fun signedUrlsUserInfoAndPartialAssignmentsAreWithheld() {
        val values = listOf(
            "https://host/path?a=2&X-Amz-Signature=fixture",
            "https://user:fixture@host/path",
            "API_KEY = 'fixture suffix",
            "Bearer fixture",
            "-----BEGIN " + "PRIVATE KEY-----\nfixture",
            "github_" + "pat_fixture"
        )
        for (value in values) assertFalse(ModelCredentialProjection.text(value).contains("fixture"))
    }

    @Test
    fun dangerousKeysCannotMergeOrKeepCredentialNames() {
        val value = buildJsonObject {
            put("Bearer sensitive-a", 1)
            put("Bearer sensitive-b", 2)
        }
        val model = ModelCredentialProjection.document(value)
        assertTrue("withheld" in model)
        assertFalse(model.toString().contains("sensitive"))
    }

    @Test
    fun environmentNamesAndHeaderPairsAreProtected() {
        val value = Json.parseToJsonElement(
            """{"headers":[["Authorization","opaque-value"]],"env":{"GITHUB_APP_PRIVATE_KEY":"opaque-value","GEMINI_API_KEY":"opaque-value","AWS_SESSION_TOKEN":"opaque-value"}}"""
        )
        val projected = ModelCredentialProjection.project(value)
        assertFalse(projected.toString().contains("opaque-value"))
        assertEquals(projected, ModelCredentialProjection.project(projected))
    }

    @Test
    fun excessiveNestingWithholdsTheUninspectedBranch() {
        var value: JsonElement = JsonPrimitive("uninspected")
        repeat(60) { value = JsonArray(listOf(value)) }
        assertFalse(ModelCredentialProjection.project(value).toString().contains("uninspected"))
    }
}
