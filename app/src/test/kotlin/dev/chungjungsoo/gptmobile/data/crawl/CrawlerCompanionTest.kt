package dev.chungjungsoo.gptmobile.data.crawl

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CrawlerCompanionTest {
    @Test fun signatureMatchesThePythonCompanionCanonicalContract() {
        val payload = buildJsonObject {
            put("principal", "profile")
            put("root_run_id", "turn")
            put("ephemeral", true)
            put("expires_at", 1000)
        }
        assertEquals(JsonPrimitive("80a80b51cabb1ceee24ede11a924723521a24211ed57307b1449ff2fe5bfddda"), CrawlerCompanionGrant.sign(payload, ByteArray(32) { it.toByte() })["signature"])
    }

    @Test fun companionProtocolAndMissingEvidenceNeverBecomeArticleText() {
        assertThrows(IllegalArgumentException::class.java) { CrawlerCompanionEvidence.normalize(Json.parseToJsonElement("""{"schemaVersion":1,"operation":"fetch","data":{"job":{"state":"completed"}}}"""), "https://example.org") }
        assertThrows(IllegalArgumentException::class.java) { CrawlerCompanionEvidence.normalize(Json.parseToJsonElement("""{"schemaVersion":1,"operation":"fetch","error":{"code":"PERMISSION_DENIED"}}"""), "https://example.org") }
    }

    @Test fun discoveryIndexCannotBeImportedAsCompleteArticleEvidence() {
        val body = "<rss/>"
        val hash = crawlHash(body)
        val payload = Json.parseToJsonElement("""{"schemaVersion":1,"operation":"fetch","data":{"evidence":{"outputTruncated":false,"chunks":[{"document":{"sourceId":"index","documentRevision":"revision","requestedUrl":"https://example.org/feed","resolvedUrl":"https://example.org/feed","storedCharacters":6,"retrievalStatus":"readable","coverage":{"discoveryOnly":true}},"text":"$body","textHash":"$hash","startOffset":0,"endOffset":6,"offsetUnit":"UNICODE_CODE_POINT_V1"}]}}}""")
        val normalized = CrawlerCompanionEvidence.normalize(payload, "https://example.org/feed") as kotlinx.serialization.json.JsonObject
        assertEquals(JsonPrimitive(true), normalized["truncated"])
        val metadata = normalized["citationMetadata"] as kotlinx.serialization.json.JsonObject
        assertEquals(JsonPrimitive(true), metadata["discoveryOnly"])
        assertEquals(JsonPrimitive(body), normalized["content"])
    }

    @Test fun nestedIntelligencePolicyUsesTheSameUnicodeCanonicalSignature() {
        val payload = buildJsonObject {
            put("principal", "profile")
            put(
                "intelligence",
                buildJsonObject {
                    put("verification", true)
                    put("profileUid", "Açores 😀")
                    put(
                        "limits",
                        buildJsonObject {
                            put("slots", 2)
                            put("pages", 100)
                        }
                    )
                }
            )
            put("ephemeral", false)
        }
        assertEquals(JsonPrimitive("38a336c68e459c9c60f4da02291a49dade4a0af090c6333a73a5a0df0e5818a2"), CrawlerCompanionGrant.sign(payload, ByteArray(32) { it.toByte() })["signature"])
    }

    @Test fun managedResumeKeepsOriginalCompanionRootAndEpochSecondExpiry() = runBlocking {
        val original = CrawlScope("profile", 42, "42:9:1800000000", "policy", true)
        val later = original.copy(turnId = "42:10:1800086000")
        val accepted = CrawlerCompanionGrant.researchIdentity(original)
        val resumed = withContext(CrawlerRunContext(original)) { CrawlerCompanionGrant.researchIdentity(later) }
        assertEquals(accepted, resumed)
        assertEquals(crawlHash("profile:42:9:1800000000"), resumed.root)
        assertEquals(1_800_086_400L, resumed.expiresAt)
        val fresh = CrawlerCompanionGrant.researchIdentity(later)
        assertNotEquals(accepted.root, fresh.root)
        assertEquals(1_800_172_400L, fresh.expiresAt)
    }

    @Test fun companionResumeRejectsDifferentPrincipalConversationPolicyOrPrivacy() = runBlocking {
        val original = CrawlScope("profile", 42, "42:9:1800000000", "policy", true)
        val later = original.copy(turnId = "42:10:1800086000")
        for (changed in listOf(later.copy(profileUid = "other"), later.copy(chatId = 43), later.copy(revision = "new-policy"), later.copy(persistent = false))) {
            assertTrue(runCatching { withContext(CrawlerRunContext(original)) { CrawlerCompanionGrant.researchIdentity(changed) } }.isFailure)
        }
        assertTrue(runCatching { CrawlerCompanionGrant.researchIdentity(original.copy(turnId = "43:9:1800000000")) }.isFailure)
    }
}
