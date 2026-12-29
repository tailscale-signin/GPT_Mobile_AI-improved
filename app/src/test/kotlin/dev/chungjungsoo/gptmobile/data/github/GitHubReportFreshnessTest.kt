package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReportFreshnessTest {
    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject
    private val stale = json("""{"status":"STALE","reason":"MUTABLE_EVIDENCE_EXPIRED_OR_REVISION_CHANGED","receipt_id":"r","pointer":"/count","resource_type":"issue","field_type":"issue.count","observed_at_ms":1000}""")
    private val historical = JsonObject(stale + mapOf("status" to JsonPrimitive("HISTORICAL"), "reason" to JsonPrimitive("HISTORICAL_OBSERVATION"), "observed" to JsonPrimitive(3)))

    @Test fun expiredCurrentValueHasASeparateTimeQualifiedPresentationWithoutChangingItsVerdict() {
        val value = GitHubReportFreshness.retainedHistorical(stale, historical, 200_000)!!
        assertEquals(JsonPrimitive(3), value["observed"])
        assertEquals(JsonPrimitive(false), value["current_state_verified"])
        assertEquals(JsonPrimitive("TIME_QUALIFIED_OBSERVATION"), value["presentation_scope"])
        assertEquals(JsonPrimitive("STALE"), stale["status"])
        assertFalse("observed" in stale)
    }

    @Test fun historicalPresentationRequiresTheSameReverifiedSourceIdentityAndRealTime() {
        for ((field, value) in listOf(
            "status" to JsonPrimitive("NOT_MEASURED"),
            "reason" to JsonPrimitive("AUTHORIZATION_REVALIDATION_REQUIRED"),
            "receipt_id" to JsonPrimitive("other"),
            "pointer" to JsonPrimitive("/another"),
            "resource_type" to JsonPrimitive("pull_request"),
            "observed_at_ms" to JsonPrimitive(0)
        )) {
            assertNull(field, GitHubReportFreshness.retainedHistorical(stale, JsonObject(historical + (field to value)), 200_000))
        }
        assertNull(GitHubReportFreshness.retainedHistorical(stale, JsonObject(historical - "observed"), 200_000))
        assertNull(GitHubReportFreshness.retainedHistorical(stale, historical, 500))
        assertNull(GitHubReportFreshness.retainedHistorical(JsonObject(stale + ("reason" to JsonPrimitive("OBSERVATION_TIME_UNKNOWN"))), historical, 200_000))
    }

    private val oldRead = json(
        """{"binding":"task","repository":"owner/repo","branch":"feature","tool":"github_issue","trusted":true,"success":true,"verification_eligible":true,"immutable":false,"remote_mutation":false,"observed_at_ms":1000,"epoch":1,"arguments":{"action":"get","issue_number":42},"result":{"state":"open"}}"""
    )
    private val refreshedRead = JsonObject(
        oldRead + json(
            """{"call_id":"freshness-0123456789abcdef01234567","observed_at_ms":199000,"epoch":2,"arguments":{"action":"get","issue_number":42,"verify_live":true},"shared_result":false,"dispatched":true,"evidence_origin":"LIVE","result":{"state":"closed"}}"""
        )
    )

    @Test fun successfulLiveReadInvalidatesOnlyExpiredCitationsForItsExactRequest() {
        val other = JsonObject(oldRead + json("""{"arguments":{"action":"get","issue_number":43}}"""))
        val records = mapOf("expired" to oldRead, "different" to other, "refreshed" to refreshedRead)
        assertEquals(setOf("expired"), GitHubReportFreshness.refreshedCitations(records, 2, 200_000))
        assertTrue(GitHubReportFreshness.refreshedCitations(records, 3, 200_000).isEmpty())
        assertTrue(GitHubReportFreshness.refreshedCitations(records, 2, 400_000).isEmpty())
        assertTrue(GitHubReportFreshness.refreshedCitations(records, 2, 198_999).isEmpty())
        val sameEpoch = JsonObject(oldRead + ("epoch" to JsonPrimitive(2)))
        assertEquals(setOf("expired"), GitHubReportFreshness.refreshedCitations(records + ("expired" to sameEpoch), 2, 200_000))
        val newer = JsonObject(sameEpoch + ("observed_at_ms" to JsonPrimitive(198_000)))
        assertTrue(GitHubReportFreshness.refreshedCitations(records + ("expired" to newer), 2, 200_000).isEmpty())
        val previousEpoch = JsonObject(newer + ("epoch" to JsonPrimitive(1)))
        assertEquals(setOf("expired"), GitHubReportFreshness.refreshedCitations(records + ("expired" to previousEpoch), 2, 200_000))
        assertEquals(JsonPrimitive("open"), (records.getValue("expired")["result"] as JsonObject)["state"])
        assertEquals(JsonPrimitive("closed"), (records.getValue("refreshed")["result"] as JsonObject)["state"])
    }

    @Test fun localCachedUntrustedFailedOrDifferentlyScopedReadsCannotInvalidateSavedWork() {
        val variants = listOf(
            """{"dispatched":false}""", """{"success":false}""", """{"shared_result":true}""", """{"evidence_origin":"CACHED"}""",
            """{"trusted":false}""", """{"verification_eligible":false}""", """{"immutable":true}""", """{"remote_mutation":true}""",
            """{"branch":"other"}""", """{"tool":"github_issue__other"}""", """{"repository":"owner/other"}""", """{"binding":"changed"}""",
            """{"authorization_revision_sha256":"changed"}""", """{"call_id":"ordinary"}""", """{"arguments":{"action":"get","issue_number":42}}"""
        )
        for (variant in variants) {
            val records = mapOf("old" to oldRead, "new" to JsonObject(refreshedRead + json(variant)))
            assertTrue(variant, GitHubReportFreshness.refreshedCitations(records, 2, 200_000).isEmpty())
        }
    }

    private val sourceHash = "a".repeat(64)
    private val source = JsonObject(
        oldRead + json("""{"receipt_id":"original","call_id":"request","shared_result":false,"source_result_sha256":"$sourceHash","execution":{"saved_view_id":"saved"}}""")
    )
    private val page = JsonObject(
        oldRead + json(
            """{"receipt_id":"page","arguments":{"view_cursor":"saved:100:8192"},"shared_result":true,"dispatched":false,"source_observation_receipt_id":"original",
                "execution":{"saved_view_source_sha256":"$sourceHash","saved_view_source_call_id":"request"},"result":{"schema":"github.operation.v1","source_sha256":"$sourceHash"}}"""
        )
    )

    @Test fun refreshingTheOriginalAlsoInvalidatesCitationsOfItsVerifiedSavedPage() {
        val records = mapOf("original" to source, "page" to page)
        assertTrue(GitHubReportFreshness.refreshedCitations(records, 2, 200_000).isEmpty())
        val refreshed = records + ("new" to refreshedRead)
        assertEquals(setOf("original", "page"), GitHubReportFreshness.refreshedCitations(refreshed, 2, 200_000))
        val projected = JsonObject(source + json("""{"source_result_sha256":"${"b".repeat(64)}","execution":{"saved_view_id":"saved","saved_view_source_sha256":"$sourceHash"}}"""))
        val legacy = JsonObject(
            page + json("""{"execution":{"saved_view_source_sha256":"$sourceHash"},"result":{"state":"open"}}""") + ("view" to page.getValue("result"))
        )
        val restored = refreshed + mapOf("original" to projected, "page" to legacy)
        assertEquals(setOf("original", "page"), GitHubReportFreshness.refreshedCitations(restored, 2, 200_000))
        val otherCursor = JsonObject(legacy + json("""{"arguments":{"view_cursor":"other:100:8192"}}"""))
        assertEquals(setOf("original"), GitHubReportFreshness.refreshedCitations(restored + ("page" to otherCursor), 2, 200_000))
    }

    @Test fun refreshCannotFollowUntrustedMismatchedOrTransitiveSavedPageLinks() {
        val records = mapOf("original" to source, "new" to refreshedRead)
        for (change in listOf(
            """{"trusted":false}""", """{"verification_eligible":false}""", """{"success":false}""", """{"dispatched":true}""", """{"shared_result":false}""",
            """{"branch":"other"}""", """{"binding":"other"}""", """{"repository":"owner/other"}""", """{"tool":"github_ci"}""",
            """{"authorization_revision_sha256":"other"}""", """{"epoch":0}""", """{"observed_at_ms":900}""",
            """{"receipt_id":"other"}""", """{"source_observation_receipt_id":"missing"}""", """{"source_observation_receipt_id":"page"}""",
            """{"execution":{"saved_view_source_sha256":"$sourceHash","saved_view_source_call_id":"other"}}""",
            """{"view":{"schema":"github.operation.v1","source_sha256":"${"b".repeat(64)}"}}""",
            """{"result":{"schema":"github.operation.v1","source_sha256":"${"b".repeat(64)}"}}"""
        )) {
            val rows = records + ("page" to JsonObject(page + json(change)))
            assertEquals(change, setOf("original"), GitHubReportFreshness.refreshedCitations(rows, 2, 200_000))
        }
        val next = JsonObject(page + json("""{"receipt_id":"next","source_observation_receipt_id":"page"}"""))
        val rows = records + mapOf("page" to page, "next" to next)
        assertEquals(setOf("original", "page"), GitHubReportFreshness.refreshedCitations(rows, 2, 200_000))
        for (change in listOf("""{"trusted":false}""", """{"receipt_id":"other"}""", """{"shared_result":true}""", """{"source_result_sha256":"${"b".repeat(64)}"}""")) {
            val altered = rows + ("original" to JsonObject(source + json(change)))
            assertFalse(change, "page" in GitHubReportFreshness.refreshedCitations(altered, 2, 200_000))
        }
    }

    @Test fun completeRequirementMappingRefreshesOnlyItsStaleFactsAndInferenceSources() {
        val required = JsonObject(stale + ("receipt_id" to JsonPrimitive("required")))
        val optional = JsonObject(stale + ("receipt_id" to JsonPrimitive("optional")))
        val inferred = json("""{"status":"NOT_MEASURED","sources":[{"status":"STALE","receipt_id":"source"},{"status":"VERIFIED","receipt_id":"fresh"}]}""")
        val scope = GitHubReportFreshness.requiredRefresh(listOf(required, optional, inferred), listOf("criterion"), json("""{"criterion":[0,2]}"""))!!
        assertEquals(JsonPrimitive("COMPLETE_REQUIRED_CLAIM_MAPPING"), scope["refresh_scope"])
        assertEquals(JsonArray(listOf(JsonPrimitive("required"), JsonPrimitive("source"))), scope["refresh_required_receipt_ids"])
        assertEquals(JsonPrimitive("STALE"), optional["status"])
    }

    @Test fun incompleteOrMalformedRequirementMappingCannotSuppressNeededRefreshes() {
        for (mapping in listOf(null, json("""{}"""), json("""{"a":["0"]}"""), json("""{"a":[-1]}"""), json("""{"a":[1]}"""), json("""{"a":"0"}"""))) {
            assertNull(GitHubReportFreshness.requiredRefresh(listOf(stale), listOf("a"), mapping))
        }
        assertNull(GitHubReportFreshness.requiredRefresh(listOf(stale), listOf("a", "b"), json("""{"a":[0]}""")))
        assertNull(GitHubReportFreshness.requiredRefresh(listOf(stale), emptyList(), json("""{}""")))
    }

    @Test fun emptyRequiredMappingCannotSuppressCurrentRefresh() {
        assertNull(GitHubReportFreshness.requiredRefresh(listOf(stale), listOf("a"), json("""{"a":[]}""")))
        assertEquals(JsonPrimitive("STALE"), stale["status"])
    }

    @Test fun nestedSourcesAreIncludedAndMalformedSourcesUseConservativeFallback() {
        val nested = json("""{"status":"INFERRED","sources":[{"status":"INFERRED","sources":[{"status":"STALE","receipt_id":"deep"}]}]}""")
        val mapping = json("""{"a":[0]}""")
        val scope = GitHubReportFreshness.requiredRefresh(listOf(nested), listOf("a"), mapping)!!
        assertEquals(JsonArray(listOf(JsonPrimitive("deep"))), scope["refresh_required_receipt_ids"])
        for (malformed in listOf("""{"sources":[null]}""", """{"sources":"bad"}""", """{"status":"STALE"}""")) {
            assertNull(GitHubReportFreshness.requiredRefresh(listOf(json(malformed)), listOf("a"), mapping))
        }
        assertTrue("completion_verified" !in scope)
    }
}
