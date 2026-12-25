package dev.chungjungsoo.gptmobile.data.privacy

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterAccountClient
import io.mockk.Called
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.verify
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenRouterPrivacyDiscoveryTest {
    private val profile = PlatformV2(
        name = "Fixture",
        compatibleType = ClientType.OPENROUTER,
        apiUrl = "https://eu.openrouter.ai/api/v1",
        model = "example/model",
        token = "inference-fixture",
        systemPrompt = "Private canary"
    )

    private class Read(url: URL, val body: String, val status: Int) : HttpURLConnection(url) {
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getInputStream() = ByteArrayInputStream(body.toByteArray())
    }

    private val authority = mockk<ProviderApprovalSource>()
    private val reads = mutableListOf<Read>()
    private var keyPolicy = """{"zdr_required":{"other":true}}"""
    private var management = false
    private var safety = "false"
    private var catalogStatus = 200
    private val client = OpenRouterAccountClient { url ->
        val body = when (url.path) {
            "/api/v1/key" -> """{"data":{"label":"fixture","is_free_tier":false,"usage":0,"is_management_key":$management,"data_policy":$keyPolicy}}"""
            "/api/v1/model/example/model" -> """{"data":{"id":"example/model","canonical_slug":"example/model-v2","endpoints":["/api/v1/chat/completions"]}}"""
            "/api/v1/endpoints/zdr" -> """{"data":[{"model_id":"example/model-v2","tag":"example/eu","safety_retention":$safety}]}"""
            "/api/v1/models/example/model/endpoints" -> """{"data":{"id":"example/model","endpoints":[{"model_id":"example/model","tag":"example/eu"}]}}"""
            else -> throw AssertionError("Unexpected verification request")
        }
        Read(url, body, if (url.path.endsWith("/zdr")) catalogStatus else 200).also { reads += it }
    }
    private val verifier = PrivacyProviderVerifier(mockk(relaxed = true), mockk(), authority, client, mockk())

    @Test fun maskedChatCanProceedWhenCatalogIsOfflineAndNeverReusesAnOldRoute() = runBlocking {
        assertEquals("example/eu", privateChatRoute(verifier, profile)?.upstream)
        catalogStatus = 429
        assertNull(privateChatRoute(verifier, profile))
        assertTrue(reads.all { it.requestMethod == "GET" })
        verify { authority wasNot Called }
    }

    @Test fun unavailableMetadataDoesNotSwallowUserCancellation() = runBlocking {
        val unavailable = mockk<PrivacyProviderVerifier>()
        coEvery { unavailable.verify(any()) } throws java.io.IOException("offline")
        assertNull(privateChatRoute(unavailable, profile))
        coEvery { unavailable.verify(any()) } throws kotlinx.coroutines.CancellationException("stopped")
        assertTrue(runCatching { privateChatRoute(unavailable, profile) }.exceptionOrNull() is kotlinx.coroutines.CancellationException)
    }

    @Test fun ordinaryKeyAndReadOnlyRegionalMetadataPinThePrivateRequest() = runBlocking {
        val result = verifier.verify(profile)
        assertTrue(result.decision.explanation, result.decision.eligible)
        assertEquals("OPENROUTER_ZDR_ROUTE_AVAILABLE", result.decision.code)
        assertTrue(result.decision.explanation.contains("Key requires ZDR"))
        assertTrue(result.decision.explanation.contains("Actual retention is unverified"))
        val route = requireNotNull(result.route)
        assertNull(route.approval)
        assertEquals(4, reads.size)
        reads.forEach { read ->
            assertEquals("GET", read.requestMethod)
            assertEquals("eu.openrouter.ai", read.url.host)
            assertEquals("Bearer inference-fixture", read.getRequestProperty("Authorization"))
            assertFalse(read.doOutput)
            assertFalse(read.instanceFollowRedirects)
            assertFalse(read.useCaches)
            assertFalse(read.url.toString().contains("Private canary"))
        }
        val body = PrivateInferenceSession.wireBody(route, profile.model, JsonArray(emptyList()), 64)
        val options = body.getValue("provider").jsonObject
        assertEquals(JsonArray(listOf(JsonPrimitive("example/eu"))), options["only"])
        assertEquals(options["only"], options["order"])
        assertEquals(JsonPrimitive(false), options["allow_fallbacks"])
        assertEquals(JsonPrimitive(true), options["zdr"])
        assertEquals(JsonPrimitive("deny"), options["data_collection"])
        assertTrue(verifier.accountUnchanged(profile, route))
        assertFalse(verifier.accountUnchanged(profile.copy(token = "rotated"), route))
        assertFalse(verifier.accountUnchanged(profile.copy(model = "other/model"), route))
        assertTrue(verifier.routingUnchanged(profile, route))
        assertFalse(verifier.routingUnchanged(profile.copy(openRouterRouting = """{"ignore":["example"]}"""), route))
        verify { authority wasNot Called }
    }

    @Test fun absentOrNonBooleanKeyPolicyDoesNotClaimAnAccountGuarantee() = runBlocking {
        for (policy in listOf("null", "{}", """{"zdr_required":{"other":false}}""", """{"zdr_required":{"other":"true"}}""")) {
            keyPolicy = policy
            val result = verifier.verify(profile)
            assertTrue(result.decision.explanation, result.decision.eligible)
            assertFalse(result.decision.explanation.contains("Key requires"))
            assertTrue(result.decision.explanation.contains("request ZDR"))
        }
        verify { authority wasNot Called }
    }

    @Test fun catalogChangeAndTemporaryFailureNeverReuseAFormerRoute() = runBlocking {
        assertTrue(verifier.verify(profile).decision.eligible)
        safety = "true"
        val revoked = verifier.verify(profile)
        assertFalse(revoked.decision.eligible)
        assertEquals("NO_STRICT_ZDR_ENDPOINT", revoked.decision.code)
        assertNull(revoked.route)
        catalogStatus = 429
        val unavailable = verifier.verify(profile)
        assertEquals("VERIFICATION_RATE_LIMITED", unavailable.decision.code)
        assertNull(unavailable.route)
        assertFalse(unavailable.decision.explanation.contains("management", ignoreCase = true))
        verify { authority wasNot Called }
    }

    @Test fun onlyAnInferenceCredentialOnAnOfficialOriginCanQualify() = runBlocking {
        assertNull(verifier.verify(profile.copy(apiUrl = "https://example.invalid/api/v1")).route)
        assertTrue(reads.isEmpty())
        management = true
        assertEquals("KEY_UNAVAILABLE", verifier.verify(profile).decision.code)
        assertEquals("/api/v1/key", reads.single().url.path)
        verify { authority wasNot Called }
    }
}
