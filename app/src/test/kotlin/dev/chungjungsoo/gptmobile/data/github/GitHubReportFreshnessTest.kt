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
